#!/usr/bin/env python3
# 지정된 개발 이미지의 상태와 공개 HTTPS 버전을 확인하고 같은 스키마에서만 복구한다.
import fcntl
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

ROOT = Path("/opt/roomaround")
STATE = ROOT / "deploy-status"
DIGEST = r"sha256:[a-f0-9]{64}"
REVISION = r"[a-f0-9]{40}"
HOST = r"([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}"


def require(condition):
    if not condition:
        raise RuntimeError("release check failed")


def verify(host, revision, seconds, issued=None):
    require(re.fullmatch(HOST, host) and re.fullmatch(REVISION, revision))
    deadline = time.monotonic() + seconds
    while True:
        conn = http.client.HTTPSConnection(host, timeout=5)
        try:
            conn.request("GET", "/api/v1/members/me", headers={"Cache-Control": "no-cache"})
            response = conn.getresponse()
            if response.status == 401 and response.getheader("X-Roomaround-Revision") == revision:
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
        return revision


def activate(config, release):
    require(re.fullmatch(DIGEST, release["digest"]) and re.fullmatch(REVISION, release["revision"]))
    run("/usr/bin/python3", "-I", str(ROOT / "runtime.py"), "api", config["account"],
        config["user"], config["version"], release["digest"], config["host"], timeout=None)
    verify(config["host"], release["revision"], 10)


def deploy(config, digest):
    require(re.fullmatch(DIGEST, digest) and re.fullmatch(HOST, config["host"]))
    require(re.fullmatch("[0-9]{12}", config["account"]) and config["schema"] == "5")
    registry = config["account"] + ".dkr.ecr.ap-northeast-2.amazonaws.com"
    previous_file = STATE / "last-good.json"
    previous = json.loads(previous_file.read_text()) if previous_file.exists() else None
    revision = prepare(registry, digest)
    candidate = dict(digest=digest, revision=revision, schema=config["schema"])
    try:
        activate(config, candidate)
        temp = STATE / "candidate.json"
        temp.write_text(json.dumps(candidate))
        temp.chmod(0o600)
        os.replace(temp, previous_file)
    except Exception:
        if previous and previous["schema"] == candidate["schema"] and previous["digest"] != digest:
            activate(config, previous)
        raise


def main(args):
    if len(args) == 4 and args[0] == "verify":
        require(re.fullmatch("[0-9]{13}", args[3]))
        verify(args[1], args[2], 620, int(args[3]))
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
