# 로컬 Worktree 사이에서 Flyway 순번 충돌과 기존 이행 변경을 검사한다.
import argparse
import fcntl
import os
import re
import subprocess
from pathlib import Path

SQL = Path("src/main/resources/db/migration")
VERSION = re.compile(r"V([1-9][0-9]*)__[^/]+\.sql")


def git(root, *args):
    env = os.environ.copy()
    if Path(root).resolve() != Path.cwd().resolve():
        for key in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_PREFIX"):
            env.pop(key, None)
    return subprocess.check_output(["git", "-C", root, *args], text=True, env=env).rstrip("\n")


def manifest(root, ref=None):
    if ref:
        records = git(root, "ls-tree", "-rz", ref, "--", SQL)
    else:
        records = git(root, "ls-files", "-sz", "--", SQL)
    result = {}
    for record in records.split("\0"):
        if not record.endswith(".sql"):
            continue
        metadata, path = record.split("\t", 1)
        name = Path(path).relative_to(SQL).as_posix()
        result[name] = metadata.split()[2 if ref else 1]
    return result


def paths(root):
    return (p for p in (root / SQL).rglob("*.sql") if p.is_file())


def files(root):
    return {p.relative_to(root / SQL).as_posix(): git(root, "hash-object", "--", p)
            for p in paths(root)}


def versions(names):
    result = {}
    for name in sorted(names):
        match = VERSION.fullmatch(name)
        if not match:
            raise ValueError(f"연속 정수 버전 V번호__설명.sql 형식만 허용합니다: {name}")
        number = int(match[1])
        if number in result:
            raise ValueError(f"V{number} 중복: {name}, {result[number]}")
        result[number] = name
    return result


def immutable(base, current, message):
    if any(current.get(name) != checksum for name, checksum in base.items()):
        raise ValueError(message)


def contiguous(numbers, last):
    for expected, actual in enumerate(sorted(n for n in numbers if n <= last), 1):
        if expected != actual:
            raise ValueError("Flyway 순번이 비었습니다. 선행 이행을 먼저 반영하세요.")


def verify_refs(root, base_ref, candidate_ref):
    """배포할 Git 트리는 다른 Worktree의 예약에 의존할 수 없다."""
    base = manifest(root, base_ref)
    current = manifest(root, candidate_ref)
    if not base or not current:
        raise ValueError("기준과 대상 Git 트리의 이행 파일을 확인하세요.")
    base_numbers = versions(base)
    contiguous(base_numbers, max(base_numbers))
    immutable(base, current, "기존 마이그레이션은 수정하거나 삭제할 수 없습니다.")
    numbers = versions(current)
    contiguous(numbers, max(numbers))
    print("배포 대상 Flyway 순서 및 기존 파일 확인 완료.")


def reservations(root, latest):
    reserved = {}
    for line in git(root, "worktree", "list", "--porcelain", "-z").split("\0"):
        if not line.startswith("worktree "):
            continue
        other = Path(line[9:]).resolve()
        if other == root or not other.is_dir():
            continue
        names = {p.relative_to(other / SQL).as_posix() for p in paths(other)}
        names.update(manifest(other))
        names.update(manifest(other, "HEAD"))
        for name in names:
            match = VERSION.fullmatch(name)
            if match and int(match[1]) > latest:
                reserved.setdefault(int(match[1]), []).append((other, name))
    return reserved


def check(root, staged=False, new=None, ready=False):
    common = Path(git(root, "rev-parse", "--path-format=absolute", "--git-common-dir"))
    with (common / "roomaround-migration.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if staged and not git(root, "diff", "--cached", "--name-only", "--", SQL):
            return
        ref = "refs/remotes/origin/develop"
        base = manifest(root, ref)
        previous = manifest(root, git(root, "merge-base", ref, "HEAD"))
        current = manifest(root) if staged else files(root)
        if not base or not previous:
            raise ValueError("origin/develop과 작업 브랜치의 이행 기준을 확인하세요.")
        immutable(previous, current, "기존 마이그레이션은 수정하거나 삭제할 수 없습니다.")
        immutable(base, current, "origin/develop의 최신 이행을 먼저 반영하세요.")
        base_numbers = versions(base)
        latest = max(base_numbers)
        contiguous(base_numbers, latest)
        numbers = versions(current)
        if not new and current == base:
            return
        reserved = reservations(root, latest)
        for number in sorted(set(numbers) & reserved.keys()):
            raise ValueError(f"V{number} 다른 Worktree 순번 충돌: {reserved[number]}")
        # 로컬 개발에서는 다른 Worktree의 예약을 하위 번호로 인정한다.
        # 배포 후보에는 실제 이행 파일만 포함되어야 한다.
        available = set(numbers) if ready else set(numbers) | reserved.keys()
        contiguous(available, max(numbers))
        if new:
            if not re.fullmatch("[a-z][a-z0-9_]*", new):
                raise ValueError("이름에는 영문 소문자, 숫자, 밑줄만 사용하세요.")
            number = latest + 1
            while number in available:
                number += 1
            path = root / SQL / f"V{number}__{new}.sql"
            with path.open("x") as out:
                out.write("-- 신규 데이터베이스 변경을 정의한다.\n")
            print(path)
        elif ready:
            print("배포 순서 확인 완료. 최신 원격 브랜치와 열린 PR도 게시 전에 대조하세요.")
        else:
            print("로컬 Flyway 순서 확인 완료. 배포 전에 ready 및 원격 기준 검사를 실행하세요.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Git 기준과 배포 대상의 Flyway 이행 파일 검사")
    parser.add_argument("base")
    parser.add_argument("candidate")
    args = parser.parse_args()
    root = Path(git(".", "rev-parse", "--show-toplevel")).resolve()
    try:
        verify_refs(root, args.base, args.candidate)
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        parser.exit(1, str(exc) + "\n")
