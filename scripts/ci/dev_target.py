# 수동 배포 대상과 실행 기준을 실제 원격 브랜치의 커밋으로 확인한다.
import json
import os
import re
import subprocess
import sys
from urllib.parse import quote


def head(repo, branch):
    ref = f"refs/heads/{branch}"
    subprocess.run(["git", "check-ref-format", ref], check=True)
    data = json.loads(subprocess.check_output(
        ["gh", "api", f"repos/{repo}/git/ref/heads/{quote(branch)}"]
    ))
    obj = data["object"]
    if data["ref"] != ref or obj["type"] != "commit" or not re.fullmatch("[a-f0-9]{40}", obj["sha"]):
        raise ValueError("대상 브랜치의 커밋을 확인할 수 없습니다.")
    return obj["sha"]


def resolve(repo, workflow_sha, branch, expected=None):
    if head(repo, "develop") != workflow_sha:
        raise ValueError("develop이 변경되었습니다. 새로 실행하세요.")
    revision = workflow_sha if branch == "develop" else head(repo, branch)
    if expected is not None and revision != expected:
        raise ValueError("배포 대상이 변경되었습니다. 새로 실행하세요.")
    return revision


if __name__ == "__main__":
    revision = resolve(os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_SHA"],
                       os.environ["BRANCH"], *sys.argv[1:])
    print(f"revision={revision}")
