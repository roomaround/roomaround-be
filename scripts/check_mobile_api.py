# 모바일 OpenAPI의 예시, 상태와 실제 인증 경로를 대조한다.
import argparse
import json
import re
from collections import Counter
from pathlib import Path

import yaml
from jsonschema import Draft202012Validator, FormatChecker
from openapi_spec_validator import validate


from generate_mobile_api import HTTP_METHODS, build_spec


def referenced_schemas(api, compared):
    # 구현 연산에서 시작해 중첩 참조를 한 번씩만 따라간다. 예시의 값은 참조가 아니다.
    pending = [api["paths"][route][method] for route, method in compared]
    seen = set()
    while pending:
        value = pending.pop()
        if isinstance(value, list):
            pending.extend(value)
        elif isinstance(value, dict):
            ref = value.get("$ref")
            if isinstance(ref, str) and ref.startswith("#/components/") and ref not in seen:
                seen.add(ref)
                target = api
                for key in ref.split("/")[1:]:
                    target = target[key.replace("~1", "/").replace("~0", "~")]
                pending.append(target)
                if ref.startswith("#/components/schemas/"):
                    yield ref.removeprefix("#/components/schemas/"), target
            pending.extend(v for k, v in value.items() if k not in {"example", "examples"})


def check(path, actual):
    spec = build_spec() if path is None else yaml.safe_load(path.read_text(encoding="utf-8"))
    validate(spec)
    validator = Draft202012Validator(spec, format_checker=FormatChecker())
    seen = set()
    counts = Counter()
    names = set()
    compared = set()
    api = json.loads(actual.read_text()) if actual is not None else None
    if actual is not None and (not isinstance(api, dict) or not isinstance(api.get("paths"), dict)):
        raise ValueError("서버 springdoc JSON에 paths 누락")
    live_validator = Draft202012Validator(api, format_checker=FormatChecker()) if api is not None else None

    def expand(obj):
        if "$ref" not in obj:
            return obj
        value = spec
        for key in obj["$ref"].split("/")[1:]:
            value = value[key]
        return value

    def check_examples(wrapper, context, live=None, status=None):
        content_map = wrapper.get("content", {})
        if live is not None:
            if content_map.keys() != live.get("content", {}).keys():
                raise ValueError(f"{context} 본문 형식 불일치")
            if wrapper.get("required", False) != live.get("required", False):
                raise ValueError(f"{context} 본문 필수 여부 불일치")
            headers = wrapper.get("headers", {})
            live_headers = live.get("headers", {})
            if headers.keys() != live_headers.keys():
                raise ValueError(f"{context} 헤더 누락 또는 추가")
            for key, header in live_headers.items():
                if headers[key]["schema"].get("type") != header["schema"].get("type"):
                    raise ValueError(f"{context} {key} 헤더 불일치")
        for mime, content in content_map.items():
            schema = content["schema"]
            if live is not None:
                live_schema = live["content"][mime]["schema"]
                if schema.get("$ref") != live_schema.get("$ref"):
                    raise ValueError(f"{context} 모델 불일치")
                checker = live_validator.evolve(schema=live_schema)
            else:
                checker = validator.evolve(schema=schema)
            examples = [v["value"] for v in content.get("examples", {}).values()]
            if "example" in content:
                examples.append(content["example"])
            if not examples:
                raise ValueError(f"{context} 예시 누락")
            for example in examples:
                for err in checker.iter_errors(example):
                    raise ValueError(f"{context} {err.json_path} {err.message}")
                counts["examples" if live is None else "live_examples"] += 1
            if live is not None and mime == "application/problem+json" and status is not None:
                codes = {code.strip() for code in live["description"].split(",")}
                if {example["code"] for example in examples} != codes:
                    raise ValueError(f"{context} 오류 코드 예시 불일치")
                if status.isdigit() and any(str(example["status"]) != status for example in examples):
                    raise ValueError(f"{context} 오류 상태 예시 불일치")

    for route, methods in spec["paths"].items():
        for method, op in methods.items():
            if method not in HTTP_METHODS:
                continue
            name = op["operationId"]
            state = op["x-status"]
            if name in names or state not in {"develop", "design"}:
                raise ValueError(name)
            names.add(name)
            counts[state] += 1
            params = methods.get("parameters", []) + op.get("parameters", [])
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
            if api is None or state != "develop":
                continue
            live = api["paths"].get(route, {}).get(method)
            if live is None:
                raise ValueError(f"{name} {method.upper()} {route} 구현 경로 누락")
            compared.add((route, method))
            security = op.get("security", spec.get("security", []))
            live_security = live.get("security", api.get("security", []))
            if live["operationId"] != name or live_security != security:
                raise ValueError(f"{name} 이름 또는 인증 불일치")
            for requirement in security:
                for key in requirement:
                    expected = spec["components"]["securitySchemes"][key]
                    scheme = api.get("components", {}).get("securitySchemes", {}).get(key, {})
                    if any(expected.get(field) != scheme.get(field) for field in ("type", "scheme", "in", "name")):
                        raise ValueError(f"{name} {key} 인증 방식 불일치")
            if set(live["responses"]) != set(op["responses"]):
                raise ValueError(f"{name} 상태 코드 불일치")
            for status, item in live["responses"].items():
                expected = expand(op["responses"][status])
                if not status.startswith("2") and item["description"] != expected["description"]:
                    raise ValueError(f"{name} {status} 오류 코드 불일치")
                check_examples(expected, f"{name} {status}", item, status)
            check_examples(op.get("requestBody", {}), name, live.get("requestBody", {}))
    if api is not None:
        implemented = {
            (p, m)
            for p, item in api["paths"].items()
            for m in item
            if p.startswith("/api/v1/") and m in HTTP_METHODS
        }
        if implemented - compared:
            routes = ", ".join(f"{m.upper()} {p}" for p, m in sorted(implemented - compared))
            raise ValueError(f"서버 구현 경로의 develop 상태 누락: {routes}")
        schemas = spec.get("components", {}).get("schemas", {})
        for key, schema in referenced_schemas(api, compared):
            if key not in schemas:
                continue
            expected = schemas[key]
            if (
                schema.get("properties", {}).keys() != expected.get("properties", {}).keys()
                or set(schema.get("required", [])) != set(expected.get("required", []))
            ):
                raise ValueError(f"{key} 필드 불일치")
    print(f"{len(names)} operations, {len(compared)} compared, {dict(counts)}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("spec", type=Path, nargs="?", help="통합 OpenAPI YAML (생략하면 기능별 원본 조립)")
    parser.add_argument("--actual", type=Path, help="비교할 서버의 springdoc JSON")
    options = parser.parse_args()
    check(options.spec, options.actual)
