# 저장소의 온보딩 안내, ADR 본문과 작업 기록 목록을 Wiki 페이지로 변환한다.
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO = "https://github.com/roomaround/roomaround-be"


def documents(folder, pattern):
    for path in sorted((ROOT / "docs" / folder).glob("*.md"), reverse=True):
        if path.name == "README.md":
            continue
        if not re.fullmatch(pattern, path.stem) or path.is_symlink():
            raise ValueError(f"문서 이름과 경로를 확인하세요: {path}")
        body = path.read_text(encoding="utf-8")
        title = body.partition("\n")[0]
        if not title.startswith("# ") or not title[2:].strip():
            raise ValueError(f"첫 줄에 제목이 필요합니다: {path}")
        yield path.stem, title[2:], body, f"{REPO}/blob/main/{path.relative_to(ROOT)}"


def render(output):
    pages = {"Home": (ROOT / "docs/wiki/Home.md").read_text(encoding="utf-8")}
    index = [f"[시작하기]({REPO}/wiki)", "## 아키텍처 결정 기록"]
    for stem, title, body, url in documents("decisions", r"\d{4}-[a-z0-9-]+"):
        page = "ADR-" + stem[:4]
        if page in pages:
            raise ValueError(f"ADR 번호가 중복됩니다: {page}")
        pages[page] = f"{body.rstrip()}\n\n---\n\n[원본]({url}) · [전체 기록]({REPO}/wiki/Records)\n"
        index.append(f"- [{title}]({REPO}/wiki/{page})")

    index.append("## 태스크별 작업 기록")
    for stem, title, _, url in documents("tasks", r"\d{4}-\d{2}-\d{2}-[a-z0-9-]+"):
        index.append(f"- {stem[:10]} · [{title}]({url})")
    index.append(f"[작업 기록 작성법]({REPO}/tree/main/docs/tasks)")
    pages["Records"] = "\n\n".join(index) + "\n"

    output.mkdir(parents=True, exist_ok=True)
    for page, content in pages.items():
        (output / f"{page}.md").write_text(content, encoding="utf-8")


if __name__ == "__main__":
    render(Path(sys.argv[1]))
