# 저장소의 온보딩 안내, ADR 본문과 작업 기록 목록을 Wiki 페이지로 변환한다.
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO = "https://github.com/roomaround/roomaround-be"


def documents(directory, pattern):
    for path in sorted(directory.glob("*.md"), reverse=True):
        if path.name == "README.md":
            continue
        if not re.fullmatch(pattern, path.stem) or path.is_symlink():
            raise ValueError(f"문서 이름과 경로를 확인하세요: {path}")
        body = path.read_text(encoding="utf-8")
        title = body.partition("\n")[0]
        if not title.startswith("# ") or not title[2:].strip():
            raise ValueError(f"첫 줄에 제목이 필요합니다: {path}")
        yield path.stem, title[2:], body, f"{REPO}/blob/develop/{path.relative_to(ROOT)}"


def issue_records():
    kinds = {"spec": "명세", "design": "설계", "plan": "계획"}
    tasks = ROOT / "docs/tasks"
    folders = [path for path in tasks.iterdir() if path.is_dir()]
    for folder in folders:
        if folder.is_symlink() or not re.fullmatch(r"[1-9][0-9]*", folder.name):
            raise ValueError(f"작업 폴더는 GitHub 이슈 번호를 사용하세요: {folder}")
    for folder in sorted(folders, key=lambda path: int(path.name), reverse=True):
        links = []
        docs = {stem: (title, url) for stem, title, _, url in documents(folder, "|".join(kinds))}
        for stem, kind in kinds.items():
            if stem in docs:
                title, url = docs[stem]
                links.append(f"[{kind} · {title}]({url})")
        if not links:
            raise ValueError(f"spec.md, design.md 또는 plan.md가 필요합니다: {folder}")
        yield f"- [#{folder.name}]({REPO}/issues/{folder.name}) · " + " · ".join(links)


def render(output):
    pages = {"Home": (ROOT / "docs/wiki/Home.md").read_text(encoding="utf-8")}
    index = [f"[시작하기]({REPO}/wiki)", "## 아키텍처 결정 기록"]
    for stem, title, body, url in documents(ROOT / "docs/decisions", r"\d{4}-[a-z0-9-]+"):
        page = "ADR-" + stem[:4]
        if page in pages:
            raise ValueError(f"ADR 번호가 중복됩니다: {page}")
        pages[page] = f"{body.rstrip()}\n\n---\n\n[원본]({url}) · [전체 기록]({REPO}/wiki/Records)\n"
        index.append(f"- [{title}]({REPO}/wiki/{page})")

    index.append("## 이슈별 명세·설계·계획")
    index.extend(issue_records())
    index.append("## 초기 작업 기록")
    for stem, title, _, url in documents(ROOT / "docs/tasks", r"\d{4}-\d{2}-\d{2}-[a-z0-9-]+"):
        index.append(f"- {stem[:10]} · [{title}]({url})")
    index.append(f"[작업 기록 작성법]({REPO}/tree/develop/docs/tasks)")
    pages["Records"] = "\n\n".join(index) + "\n"

    output.mkdir(parents=True, exist_ok=True)
    for page, content in pages.items():
        (output / f"{page}.md").write_text(content, encoding="utf-8")


if __name__ == "__main__":
    if os.getenv("GITHUB_ACTIONS") == "true":
        sys.exit("Wiki 게시는 develop에서 check_docs.py로 실행하세요.")
    render(Path(sys.argv[1]))
