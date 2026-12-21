# 로컬 Worktree 사이에서 Flyway 순번 충돌과 기존 이행 변경을 검사한다.
import fcntl
import os
import re
import subprocess
from pathlib import Path

SQL = Path("src/main/resources/db/migration")


def git(root, *args):
    env = os.environ.copy()
    if Path(root).resolve() != Path.cwd().resolve():
        for key in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_PREFIX"):
            env.pop(key, None)
    return subprocess.check_output(["git", "-C", root, *args], text=True, env=env).rstrip("\n")


def manifest(root, ref=None):
    if ref:
        lines = git(root, "ls-tree", "-r", ref, "--", SQL).splitlines()
    else:
        lines = git(root, "ls-files", "-s", "--", SQL).splitlines()
    return {Path(line.split("\t")[1]).name: line.split()[2 if ref else 1]
            for line in lines if line.endswith(".sql")}


def files(root):
    return {p.name: git(root, "hash-object", "--", p)
            for p in (root / SQL).glob("*.sql") if p.is_file()}


def versions(names):
    result = {}
    for name in sorted(names):
        match = re.fullmatch(r"V([1-9][0-9]*)__.+\.sql", name)
        if not match:
            raise ValueError(f"연속 정수 버전 V번호__설명.sql 형식만 허용합니다: {name}")
        number = int(match[1])
        if number in result:
            raise ValueError(f"V{number} 중복: {name}, {result[number]}")
        result[number] = name
    return result


def check(root, staged=False, new=None):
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
        if any(current.get(k) != v for k, v in previous.items()):
            raise ValueError("기존 마이그레이션은 수정하거나 삭제할 수 없습니다.")
        if any(current.get(k) != v for k, v in base.items()):
            raise ValueError("origin/develop의 최신 이행을 먼저 반영하세요.")
        numbers = versions(current)
        if sorted(numbers) != list(range(1, len(numbers) + 1)):
            raise ValueError("Flyway 순번이 비었습니다. 선행 이행을 먼저 반영하세요.")
        if not new and current == base:
            return
        for line in git(root, "worktree", "list", "--porcelain", "-z").split("\0"):
            if not line.startswith("worktree "):
                continue
            other = Path(line[9:]).resolve()
            if other == root or not other.is_dir():
                continue
            names = {p.name for p in (other / SQL).glob("V*__*.sql")}
            names.update(manifest(other))
            names.update(manifest(other, "HEAD"))
            pending = sorted(n for n in names if n.startswith("V") and n not in base)
            if pending:
                raise ValueError(f"다른 Worktree의 선행 이행을 확인하세요: {other} {pending}")
        if new:
            if not re.fullmatch("[a-z][a-z0-9_]*", new):
                raise ValueError("이름에는 영문 소문자, 숫자, 밑줄만 사용하세요.")
            path = root / SQL / f"V{len(numbers) + 1}__{new}.sql"
            with path.open("x") as out:
                out.write("-- 신규 데이터베이스 변경을 정의한다.\n")
            print(path)
        else:
            print("로컬 Flyway 순서 확인 완료. PR 게시 전 원격 기준은 별도 검사합니다.")
