# 저장소 안의 링크, Wiki 출력, 작업 계획과 실행 환경 안내를 배포 전에 검사한다.
import re
import sys
from datetime import date, timedelta
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import unquote, urlsplit

from render_wiki import REPO, ROOT, render


def without_code(body):
    lines = []
    fence = ""
    for line in body.splitlines():
        line = re.sub(r"^(?:[ \t]*>[ \t]?)+", "", line)
        if fence:
            if line.strip().startswith(fence) and not line.strip().strip(fence[0]):
                fence = ""
        elif opening := re.match(r"^[ \t]*(`{3,}|~{3,})", line):
            fence = opening[1]
        else:
            lines.append(re.sub(r"`[^`\n]+`", "", line))
    return "\n".join(lines)


def check_plan(path, body):
    body = without_code(body)
    status = re.search(r"^상태: (진행 중|보류|완료) · 갱신: (\d{4}-\d{2}-\d{2})$", body, re.M)
    if not status:
        raise ValueError(f"{path}: 상태와 갱신일을 확인하세요.")
    try:
        updated = date.fromisoformat(status[2])
    except ValueError as error:
        raise ValueError(f"{path}: 잘못된 갱신일 {status[2]}") from error
    if status[1] == "진행 중" and date.today() - updated >= timedelta(days=30):
        print(f"::warning file={path.relative_to(ROOT)}::30일 이상 지난 계획입니다. 진행 상태를 확인하세요.")
    if status[1] == "완료" and re.search(r"^[ \t]*(?:[-+*]|\d+[.)])\s+\[ \](?:\s|$)", body, re.M):
        raise ValueError(f"{path}: 완료한 계획에 미완료 항목이 남았습니다.")


def check_links(path, body, pages):
    prose = without_code(body)
    links = re.findall(r"\]\(\s*(<[^>\n]+>|[^)\s]+)", prose)
    links += re.findall(r"^ {0,3}\[[^\]\n]+\]:[ \t]*(<[^>\n]+>|\S+)", prose, re.M)
    for link in links:
        link = link.removeprefix("<").removesuffix(">")
        url = urlsplit(link)
        target = unquote(url.path)
        if link.startswith(REPO + "/"):
            relative = target.removeprefix(urlsplit(REPO).path + "/")
            if relative.startswith(("blob/", "tree/")):
                branch, _, local = relative.partition("/")[2].partition("/")
                if branch != "develop":
                    raise ValueError(f"{path}: 저장소 파일은 develop 또는 상대 경로로 연결하세요. {link}")
                dest = ROOT / local
            elif re.fullmatch(r"wiki/(Home|Records|ADR-.+)", relative):
                dest = pages / (relative[5:] + ".md")
            else:
                continue
        elif url.scheme or url.netloc or not target:
            continue
        else:
            dest = path.parent / target
        if not any(dest.resolve().is_relative_to(base) for base in (ROOT, pages)) or not dest.exists():
            raise ValueError(f"{path}: 연결 대상이 없습니다. {link}")


def value(path, pattern):
    match = re.search(pattern, (ROOT / path).read_text(encoding="utf-8"))
    if not match:
        raise ValueError(f"{path}: 버전 설정을 확인하세요. {pattern}")
    return match[1]


def require(path, expected):
    if not re.search(re.escape(expected) + r"(?![0-9])", (ROOT / path).read_text(encoding="utf-8")):
        raise ValueError(f"{path}: 실행 환경과 일치하는 값이 필요합니다. {expected}")


def check_environment():
    jdk = value("build.gradle.kts", r"JavaLanguageVersion\.of\((\d+)\)")
    postgres = value("compose.yaml", r"image:\s*postgres:(\d+)")
    for guide in ("README.md", "docs/wiki/Home.md"):
        require(guide, f"JDK {jdk}")
    require(".github/workflows/verify.yml", f"java-version: '{jdk}'")
    require("README.md", f"PostgreSQL {postgres}")
    require("src/test/kotlin/com/roomaround/TestcontainersConfiguration.kt", f"postgres:{postgres}-")


def verify(pages):
    render(pages)
    check_environment()
    for directory in (ROOT / "docs", ROOT / ".github", pages):
        for path in directory.rglob("*.md"):
            body = path.read_text(encoding="utf-8")
            if path.name == "plan.md" and path.parent.parent == ROOT / "docs/tasks":
                check_plan(path, body)
            check_links(path, body, pages)
    for path in ROOT.glob("*.md"):
        check_links(path, path.read_text(encoding="utf-8"), pages)


if __name__ == "__main__":
    if len(sys.argv) == 2:
        verify(Path(sys.argv[1]).resolve())
    else:
        with TemporaryDirectory() as output:
            verify(Path(output).resolve())
