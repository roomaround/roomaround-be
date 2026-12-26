#!/usr/bin/env python3
# 지정된 개발 이미지의 상태와 공개 HTTPS 버전을 확인하고 같은 스키마에서만 복구한다.
import fcntl
import http.client
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import uuid

ROOT = Path("/opt/roomaround")
STATE = ROOT / "deploy-status"
DIGEST = r"sha256:[a-f0-9]{64}"
REVISION = r"[a-f0-9]{40}"
HOST = r"([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}"


class VerifyError(RuntimeError):
    pass


def require(condition):
    if not condition:
        raise RuntimeError("release check failed")


def verify(host, revision, seconds, issued=None, schema=None):
    require(schema is None or re.fullmatch(r"[1-9][0-9]*", schema))
    require(re.fullmatch(HOST, host) and re.fullmatch(REVISION, revision))
    deadline = time.monotonic() + seconds
    while True:
        conn = http.client.HTTPSConnection(host, timeout=5)
        try:
            conn.request("GET", "/api/v1/members/me", headers={"Cache-Control": "no-cache"})
            response = conn.getresponse()
            if (response.status == 401 and response.getheader("X-Roomaround-Revision") == revision
                    and (schema is None or response.getheader("X-Roomaround-Schema") == schema)):
                saved = response.getheader("X-Roomaround-Completed", "0")
                if issued is None or (saved.isdecimal() and int(saved) >= issued):
                    return
        except (OSError, http.client.HTTPException):
            pass
        finally:
            conn.close()
        if time.monotonic() >= deadline:
            raise RuntimeError("revision unavailable")
        time.sleep(5)


def run(*args, data=None, timeout=15):
    return subprocess.run(args, input=data, capture_output=True, timeout=timeout, check=True).stdout.strip()


def prepare(registry, digest):
    with tempfile.TemporaryDirectory(dir="/run") as config:
        docker = ["docker", "--config", config]
        token = run("aws", "ecr", "get-login-password", "--region", "ap-northeast-2")
        run(*docker, "login", "--username", "AWS", "--password-stdin", registry, data=token)
        image = f"{registry}/roomaround-dev-api@{digest}"
        run(*docker, "pull", image, timeout=60)
        revision = run(*docker, "image", "inspect", "--format",
                       '{{index .Config.Labels "org.opencontainers.image.revision"}}', image).decode()
        require(re.fullmatch(REVISION, revision))
        schema = run(*docker, "image", "inspect", "--format",
                     '{{index .Config.Labels "org.roomaround.schema"}}', image).decode()
        require(re.fullmatch(r"[1-9][0-9]*", schema))
        return revision, schema


def preflight(config, release):
    spec = importlib.util.spec_from_file_location("runtime", ROOT / "runtime.py")
    runtime = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runtime)
    values = runtime.fetch("api", config["account"], config["user"], config["version"])
    registry = config["account"] + ".dkr.ecr.ap-northeast-2.amazonaws.com"
    image = f"{registry}/roomaround-dev-api@{release['digest']}"
    name = "roomaround-preflight-" + uuid.uuid4().hex
    with tempfile.TemporaryDirectory(dir="/run") as tmp:
        path = Path(tmp, "db.env")
        path.write_text("".join(f"{key}={values[key]}\n" for key in (
            "SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME", "SPRING_DATASOURCE_PASSWORD")))
        path.chmod(0o600)
        try:
            result = run("docker", "run", "--rm", "--name", name, "--pull", "never",
                         "--read-only", "--cap-drop", "ALL", "--memory", "256m",
                         "--security-opt", "no-new-privileges", "--env-file", str(path),
                         "--mount", f"type=bind,src={ROOT / 'db-ca.crt'},dst=/opt/roomaround/db-ca.crt,readonly",
                         image, "--check-dev-schema", timeout=40)
            require(result.decode().splitlines()[-1] == "schema=" + release["schema"])
            return values["ROOMAROUND_CONFIG_VERSION"]
        finally:
            # Docker CLI 시간 제한 뒤에도 해당 일회용 컨테이너만 정리한다.
            subprocess.run(["docker", "rm", "-f", name], capture_output=True, timeout=10)


def running_version(previous, config):
    if previous and "version" in previous:
        return previous["version"]
    if config["version"] == "latest":
        path = ROOT / "runtime-version"
        if path.exists():
            value = path.read_text().strip()
            if re.fullmatch(r"[1-9][0-9]*", value):
                return value
    return config["version"]


def activate(config, release, previous=None):
    require(re.fullmatch(DIGEST, release["digest"]) and re.fullmatch(REVISION, release["revision"]))
    command = ["/usr/bin/python3", "-I", str(ROOT / "runtime.py"), "api", config["account"],
               config["user"], config["version"], release["digest"], config["host"]]
    if previous is not None:
        command.extend([previous["version"], previous["user"], previous["digest"]])
    run(*command, timeout=None)
    try:
        verify(config["host"], release["revision"], 10, schema=release["schema"])
    except Exception as error:
        raise VerifyError("verify failed") from error


def deploy(config, digest):
    require(re.fullmatch(DIGEST, digest) and re.fullmatch(HOST, config["host"]))
    require(re.fullmatch("[0-9]{12}", config["account"]))
    registry = config["account"] + ".dkr.ecr.ap-northeast-2.amazonaws.com"
    previous_file = STATE / "last-good.json"
    previous = json.loads(previous_file.read_text()) if previous_file.exists() else None
    revision, schema = prepare(registry, digest)
    candidate = dict(digest=digest, revision=revision, schema=schema)
    candidate["version"] = preflight(config, candidate)
    rollback_version = running_version(previous, config)
    activated = False
    try:
        activate(config, candidate)
        activated = True
        temp = STATE / "candidate.json"
        temp.write_text(json.dumps(candidate))
        temp.chmod(0o600)
        os.replace(temp, previous_file)
    except Exception as error:
        if previous and previous["schema"] == candidate["schema"] and (
                previous["digest"] != digest or rollback_version != candidate["version"]):
            rollback_config = {**config, "version": rollback_version}
            preflight(rollback_config, previous)
            if (activated or isinstance(error, VerifyError)) and rollback_version != candidate["version"]:
                prev_arg = dict(version=candidate["version"], user=config["user"], digest=candidate["digest"])
                activate(rollback_config, previous, prev_arg)
            else:
                activate(rollback_config, previous)
        raise


def main(args):
    if len(args) == 5 and args[0] == "verify":
        require(re.fullmatch("[0-9]{13}", args[3]))
        verify(args[1], args[2], 920, int(args[3]), args[4])
        return
    require(len(args) == 1 and os.geteuid() == 0)
    os.umask(0o077)
    STATE.mkdir(exist_ok=True)
    STATE.chmod(0o711)
    with open(STATE / "deploy.lock", "a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        deploy(json.loads((ROOT / "release.json").read_text()), args[0])


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except Exception:
        sys.exit("release failed")
