# 기능별 모바일 OpenAPI 조각을 하나의 명세로 조립한다.
import argparse
import re
from collections import Counter
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "docs/api/mobile"
OUTPUT = ROOT / "docs/api/mobile.yaml"
HTTP_METHODS = {"get", "put", "post", "delete", "options", "head", "patch", "trace"}
STATUS_LABELS = {"develop": "[구현]", "design": "[설계]"}


class UniqueLoader(yaml.SafeLoader):
    def construct_mapping(self, node, deep=False):
        mapping = {}
        for key_node, value_node in node.value:
            key = self.construct_object(key_node, deep=deep)
            if key in mapping:
                raise ValueError(f"중복 YAML 키: {key} ({key_node.start_mark})")
            mapping[key] = self.construct_object(value_node, deep=deep)
        return mapping


class ContractDumper(yaml.SafeDumper):
    pass


def represent_string(dumper, value):
    return dumper.represent_scalar("tag:yaml.org,2002:str", value, style="|" if "\n" in value else None)


ContractDumper.add_representer(str, represent_string)


def load_mapping(path):
    with path.open(encoding="utf-8") as reader:
        result = yaml.load(reader, Loader=UniqueLoader)
    if not isinstance(result, dict):
        raise ValueError(f"{path}: YAML 매핑이 필요합니다.")
    return result


def merge(target, incoming, source, section):
    for key, value in incoming.items():
        if key in target:
            raise ValueError(f"{source}: {section} 중복 키 {key}")
        target[key] = value


def merge_components(target, incoming, source):
    for section, values in incoming.items():
        merge(target.setdefault(section, {}), values, source, f"components/{section}")


def build_spec(directory=SOURCE, revision=None):
    spec = load_mapping(directory / "base.yaml")
    if {"paths", "tags", "components", "x-source-revision"} & spec.keys():
        raise ValueError("base.yaml에는 공통 명세 정보만 정의하세요.")
    common = load_mapping(directory / "common.yaml")
    if common.keys() != {"components"}:
        raise ValueError("common.yaml에는 공통 components만 정의하세요.")
    spec.update(tags=[], paths={}, components=common["components"])
    fragments = sorted(directory.glob("*.yaml"))
    tags = set()
    operations = set()
    counts = Counter()
    for path in fragments:
        if path.name in ("base.yaml", "common.yaml"):
            continue
        if not re.fullmatch(r"[0-9]{2}-[a-z][a-z0-9-]*\.yaml", path.name):
            raise ValueError(f"기능 파일 이름 오류: {path.name}")
        fragment = load_mapping(path)
        if fragment.keys() != {"tags", "paths", "components"}:
            raise ValueError(f"{path}: tags, paths, components를 정의하세요.")
        tag, = fragment["tags"]
        name = tag["name"]
        if name in tags or not name.startswith(path.name[:2] + " "):
            raise ValueError(f"{path}: 태그 이름 중복 또는 번호 불일치 {name}")
        tags.add(name)
        spec["tags"].append(tag)
        for route, methods in fragment["paths"].items():
            for method, operation in methods.items():
                if method not in HTTP_METHODS:
                    continue
                if operation["tags"] != [name]:
                    raise ValueError(f"{path}: {route} 태그 불일치")
                op_id = operation["operationId"]
                if op_id in operations:
                    raise ValueError(f"{path}: operationId 중복 {op_id}")
                operations.add(op_id)
                state = operation["x-status"]
                if state not in STATUS_LABELS:
                    raise ValueError(f"{path}: {op_id} 상태 오류 {state}")
                counts[state] += 1
                operation["summary"] = f"{STATUS_LABELS[state]} {operation['summary']}"
        merge(spec["paths"], fragment["paths"], path, "paths")
        merge_components(spec["components"], fragment["components"], path)
    if not operations:
        raise ValueError("모바일 연산 누락")
    spec["info"]["description"] = (
        f"**총 {len(operations)}개   ·   develop 구현 {counts['develop']}개   ·   설계 {counts['design']}개**\n\n"
        + spec["info"]["description"]
    )
    if revision is not None:
        if not re.fullmatch(r"[0-9a-f]{40}", revision):
            raise ValueError("40자리 원본 Git SHA가 필요합니다.")
        spec["x-source-revision"] = revision
    return spec


def write_spec(spec, output):
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(
        "# 기능별 명세에서 생성한 파일입니다. 원본은 docs/api/mobile/에서 수정하세요.\n"
        + yaml.dump(spec, Dumper=ContractDumper, allow_unicode=True, sort_keys=False, width=120),
        encoding="utf-8",
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--revision", help="검증한 원본 Git 커밋 SHA")
    args = parser.parse_args()
    write_spec(build_spec(revision=args.revision), args.output)
