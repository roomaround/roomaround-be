# 실제 검증 커밋과 변경 파일을 대조해 PR 문서 검사 범위를 결정한다.
import re
import subprocess
import sys


DOC_FILES = {"README.md", "AGENTS.md", "CONTRIBUTING.md"}
DOC_DIRECTORIES = ("docs/tasks/", "docs/wiki/", "docs/decisions/")


def git(*args):
    return subprocess.check_output(["git", *args])


def full_verification(event, base, candidate, head=""):
    for revision in (base, candidate):
        if not re.fullmatch(r"[0-9a-f]{40}", revision) or revision == "0" * 40:
            raise ValueError("검증 커밋을 확인할 수 없습니다.")
    if git("rev-parse", "HEAD").decode().strip() != candidate:
        raise ValueError("검증 대상과 체크아웃 커밋이 다릅니다.")
    # 실제 이전 커밋의 존재를 확인한 뒤에만 비교한다.
    git("cat-file", "-e", base + "^{commit}")
    if event == "push":
        return True
    if event != "pull_request":
        raise ValueError("알 수 없는 검증 이벤트입니다.")
    parents = git("rev-list", "--parents", "-n", "1", candidate).decode().split()
    if parents != [candidate, base, head]:
        raise ValueError("PR의 실제 병합 커밋과 기준/소스 커밋이 다릅니다.")
    changed = git("diff", "--name-only", "--no-renames", "-z", base, candidate)
    paths = changed.decode("utf-8", errors="surrogateescape").split("\0")[:-1]
    # 빈 변경과 알 수 없는 경로, API 명세, 런타임 정책, 설정은 전체 검증한다.
    return not paths or any(
        path not in DOC_FILES and not (path.startswith(DOC_DIRECTORIES) and path.endswith(".md"))
        for path in paths
    )


if __name__ == "__main__":
    print(str(full_verification(*sys.argv[1:])).lower())
