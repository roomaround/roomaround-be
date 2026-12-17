# 모바일 OpenAPI의 예시, 상태와 실제 인증 경로를 대조한다.
import argparse
import json
import re
from collections import Counter
from pathlib import Path

import yaml
from jsonschema import Draft202012Validator, FormatChecker
from openapi_spec_validator import validate


def check(path, actual):
    spec = yaml.safe_load(path.read_text())
    validate(spec)
    validator = Draft202012Validator(spec, format_checker=FormatChecker())
    seen = set()
    counts = Counter()
    names = set()
    compared = set()
    api = json.loads(actual.read_text()) if actual else None

    def expand(obj):
        if "$ref" not in obj:
            return obj
        value = spec
        for key in obj["$ref"].split("/")[1:]:
            value = value[key]
        return value

    def check_examples(wrapper, context):
        for content in wrapper.get("content", {}).values():
            examples = [v["value"] for v in content.get("examples", {}).values()]
            if "example" in content:
                examples.append(content["example"])
            if not examples:
                raise ValueError(f"{context} 예시 누락")
            for example in examples:
                for err in validator.evolve(schema=content["schema"]).iter_errors(example):
                    raise ValueError(f"{context} {err.json_path} {err.message}")
                counts["examples"] += 1

    for route, methods in spec["paths"].items():
        for method, op in methods.items():
            name = op["operationId"]
            state = op["x-status"]
            if name in names or state not in {"develop", "pr-16", "design"}:
                raise ValueError(name)
            names.add(name)
            counts[state] += 1
            params = op.get("parameters", [])
            if set(re.findall(r"\{(\w+)\}", route)) != {p["name"] for p in params if p["in"] == "path"}:
                raise ValueError(route)
            check_examples(op.get("requestBody", {}), name)
            for status, wrapper in op["responses"].items():
                key = wrapper.get("$ref")
                if key and key in seen:
                    continue
                if key:
                    seen.add(key)
                check_examples(expand(wrapper), f"{name} {status}")
            if not api or state == "design":
                continue
            live = api["paths"][route][method]
            compared.add((route, method))
            if live["operationId"] != name or live.get("security", api.get("security")) != op.get("security", spec["security"]):
                raise ValueError(f"{name} 이름 또는 인증 불일치")
            if set(live["responses"]) != set(op["responses"]):
                raise ValueError(f"{name} 상태 코드 불일치")
            for status, item in live["responses"].items():
                expected = expand(op["responses"][status])
                if not status.startswith("2") and item["description"] != expected["description"]:
                    raise ValueError(f"{name} {status} 오류 코드 불일치")
                if item.get("content", {}).keys() != expected.get("content", {}).keys():
                    raise ValueError(f"{name} {status} 응답 형식 불일치")
                for mime, value in item.get("content", {}).items():
                    if value["schema"].get("$ref") != expected["content"][mime]["schema"].get("$ref"):
                        raise ValueError(f"{name} {status} 응답 모델 불일치")
            for obj in (live, op):
                if "requestBody" not in obj:
                    continue
                body = obj["requestBody"]["content"]["application/json"]["schema"]
                if any(v["requestBody"]["content"]["application/json"]["schema"].get("$ref") != body.get("$ref") for v in (live, op)):
                    raise ValueError(f"{name} 입력 모델 불일치")
    if api:
        implemented = {(p, m) for p, item in api["paths"].items() for m in item if p.startswith("/api/v1/")}
        if implemented != compared:
            raise ValueError(implemented ^ compared)
        for key, schema in api["components"]["schemas"].items():
            if key not in spec["components"]["schemas"]:
                continue
            expected = spec["components"]["schemas"][key]
            if schema["properties"].keys() != expected["properties"].keys() or set(schema.get("required", [])) != set(expected.get("required", [])):
                raise ValueError(f"{key} 필드 불일치")
    print(f"{len(names)} operations, {len(compared)} compared, {dict(counts)}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("spec", type=Path, nargs="?", default=Path("docs/api/mobile.yaml"))
    parser.add_argument("--actual", type=Path, help="PR #16 기준 springdoc JSON")
    options = parser.parse_args()
    check(options.spec, options.actual)
