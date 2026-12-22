# 검증한 IaC 자격 증명 조회 계약으로 승인된 개발 DB 이행과 완료 검사를 실행한다.
import importlib.util
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile


ROOT = Path("/opt/roomaround")


def main(runtime_path, account, user, version):
    root = ROOT
    if os.environ.get("DEV_AUTO_MIGRATE") != "approved":
        raise ValueError("migration not approved")
    with zipfile.ZipFile(root / "build/libs/roomaround.jar") as jar:
        prefix = "BOOT-INF/classes/db/migration/"
        packaged = {name.removeprefix(prefix): jar.read(name) for name in jar.namelist()
                    if name.startswith(prefix) and not name.endswith("/")}
    source = {path.name: path.read_bytes() for path in (root / "src/main/resources/db/migration").iterdir()
              if path.is_file()}
    if not source or packaged != source:
        raise ValueError("migration source mismatch")
    spec = importlib.util.spec_from_file_location("runtime", runtime_path)
    runtime = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(runtime)
    values = runtime.fetch("migrate", account, user, version)
    with runtime.defer_termination():
        for mode in ("migrate", "ready"):
            result = subprocess.run([str(root / "scripts/dev_db.sh"), mode], check=True,
                                    capture_output=True, text=True, cwd=root, timeout=600, start_new_session=True,
                                    env={"PATH": runtime.PATH, **values, "DEV_AUTO_MIGRATE": "approved"})
        schema = result.stdout.strip()
        if not re.fullmatch(r"schema=[1-9][0-9]*", schema):
            raise ValueError("migration readiness unavailable")
        print(schema)


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    except Exception:
        sys.exit("development migration failed")
