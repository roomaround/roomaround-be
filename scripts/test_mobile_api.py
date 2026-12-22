# 서버 계약 불일치와 모바일 화면 사이의 권한, 예약 버전 및 응답 예시를 검증한다.
import io
import json
import tempfile
import shutil
import unittest
from contextlib import redirect_stdout
from copy import deepcopy
from pathlib import Path

import yaml
from jsonschema import Draft202012Validator

from check_mobile_api import HTTP_METHODS, check
from generate_mobile_api import SOURCE, build_spec, write_spec


class ServerContract(unittest.TestCase):
    def setUp(self):
        # 구현 하나와 설계 하나로 상태 전환 및 서버 계약 변경을 독립적으로 재현한다.
        self.route = "/api/v1/example"
        self.planned = "/api/v1/planned"
        body = {"content": {"application/json": {"schema": {"type": "string"}, "example": "demo"}}}
        response = deepcopy(body)
        response["content"]["application/json"]["schema"] = {"$ref": "#/components/schemas/Example"}
        self.op = {
            "operationId": "example",
            "x-status": "develop",
            "requestBody": {**deepcopy(body), "required": True},
            "responses": {
                "200": {**response, "description": "성공"},
                "401": {
                    "description": "AUTH_REQUIRED",
                    "headers": {"WWW-Authenticate": {"schema": {"type": "string"}}},
                    "content": {
                        "application/problem+json": {
                            "schema": {
                                "type": "object",
                                "required": ["status", "code"],
                                "properties": {"status": {"type": "integer"}, "code": {"type": "string"}},
                            },
                            "example": {"status": 401, "code": "AUTH_REQUIRED"},
                        },
                    },
                },
            },
        }
        self.spec = {
            "openapi": "3.1.1",
            "info": {"title": "Synthetic mobile API", "version": "1.0.0"},
            "security": [{"serviceToken": []}],
            "components": {
                "securitySchemes": {"serviceToken": {"type": "http", "scheme": "bearer"}},
                "schemas": {"Example": {"type": "string"}},
            },
            "paths": {
                self.route: {"post": self.op},
                self.planned: {
                    "get": {
                        "operationId": "planned",
                        "x-status": "design",
                        "responses": {"200": {**deepcopy(body), "description": "성공"}},
                    },
                },
            },
        }
        self.actual = deepcopy(self.spec)
        del self.actual["paths"][self.planned]
        self.live = self.actual["paths"][self.route]["post"]
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)

    def compare(self):
        spec = self.directory / "mobile.yaml"
        actual = self.directory / "actual.json"
        spec.write_text(yaml.safe_dump(self.spec), encoding="utf-8")
        actual.write_text(json.dumps(self.actual), encoding="utf-8")
        with redirect_stdout(io.StringIO()) as output:
            check(spec, actual)
        return output.getvalue()

    def test_only_develop_operations_are_compared(self):
        self.actual["paths"]["/actuator/health"] = {"get": {}}
        self.actual["paths"][self.route]["parameters"] = []
        self.assertIn("2 operations, 1 compared", self.compare())

    def test_unrelated_internal_model_cannot_block_a_design_operation(self):
        media = self.spec["paths"][self.planned]["get"]["responses"]["200"]["content"]["application/json"]
        media["schema"] = {"$ref": "#/components/schemas/Preview"}
        self.spec["components"]["schemas"]["Preview"] = {"type": "string"}
        self.actual["components"]["schemas"]["Preview"] = {"type": "object", "properties": {"other": {"type": "string"}}}
        self.actual["paths"]["/internal/example"] = {"get": deepcopy(self.spec["paths"][self.planned]["get"])}
        self.assertIn("1 compared", self.compare())

    def test_nested_references_still_compare_optional_fields(self):
        for doc in (self.spec, self.actual):
            schemas = doc["components"]["schemas"]
            schemas["Example"] = {"type": "object", "properties": {"item": {"$ref": "#/components/schemas/Item"}}}
            schemas["Item"] = {"type": "object", "properties": {"parent": {"$ref": "#/components/schemas/Example"}}}
        self.op["responses"]["200"]["content"]["application/json"]["example"] = {}
        self.assertIn("1 compared", self.compare())
        self.actual["components"]["schemas"]["Item"]["properties"]["extra"] = {"type": "string"}
        with self.assertRaisesRegex(ValueError, "Item 필드 불일치"):
            self.compare()

    def test_missing_develop_path(self):
        del self.actual["paths"][self.route]
        with self.assertRaisesRegex(ValueError, "POST /api/v1/example 구현 경로 누락"):
            self.compare()

    def test_wrong_http_method(self):
        self.actual["paths"][self.route] = {"get": self.live}
        with self.assertRaisesRegex(ValueError, "POST /api/v1/example 구현 경로 누락"):
            self.compare()

    def test_promoted_design_needs_server_implementation(self):
        self.spec["paths"][self.planned]["get"]["x-status"] = "develop"
        with self.assertRaisesRegex(ValueError, "GET /api/v1/planned 구현 경로 누락"):
            self.compare()

    def test_server_route_requires_develop_status(self):
        self.actual["paths"][self.planned] = deepcopy(self.spec["paths"][self.planned])
        with self.assertRaisesRegex(ValueError, "develop 상태 누락: GET /api/v1/planned"):
            self.compare()

    def test_undocumented_server_route(self):
        self.actual["paths"]["/api/v1/unknown"] = {"get": deepcopy(self.live)}
        with self.assertRaisesRegex(ValueError, "develop 상태 누락: GET /api/v1/unknown"):
            self.compare()

    def test_empty_server_document_fails(self):
        self.actual = {}
        with self.assertRaisesRegex(ValueError, "springdoc JSON에 paths 누락"):
            self.compare()

    def test_security_override(self):
        self.live["security"] = []
        with self.assertRaisesRegex(ValueError, "인증 불일치"):
            self.compare()
        self.op["security"] = []
        self.assertIn("1 compared", self.compare())
        del self.live["security"]
        with self.assertRaisesRegex(ValueError, "인증 불일치"):
            self.compare()

    def test_missing_http_status(self):
        del self.live["responses"]["401"]
        with self.assertRaisesRegex(ValueError, "상태 코드 불일치"):
            self.compare()

    def test_security_scheme_changed(self):
        self.actual["components"]["securitySchemes"]["serviceToken"]["scheme"] = "basic"
        with self.assertRaisesRegex(ValueError, "serviceToken 인증 방식 불일치"):
            self.compare()

    def test_error_code_changed_on_server(self):
        self.live["responses"]["401"]["description"] = "INVALID_TOKEN"
        with self.assertRaisesRegex(ValueError, "401 오류 코드 불일치"):
            self.compare()

    def test_error_code_example_changed(self):
        example = self.op["responses"]["401"]["content"]["application/problem+json"]["example"]
        example["code"] = "INVALID_TOKEN"
        with self.assertRaisesRegex(ValueError, "401 오류 코드 예시 불일치"):
            self.compare()

    def test_error_status_example_changed(self):
        example = self.op["responses"]["401"]["content"]["application/problem+json"]["example"]
        example["status"] = 400
        with self.assertRaisesRegex(ValueError, "401 오류 상태 예시 불일치"):
            self.compare()

    def test_error_header_removed_on_server(self):
        del self.live["responses"]["401"]["headers"]
        with self.assertRaisesRegex(ValueError, "401 헤더 누락 또는 추가"):
            self.compare()

    def test_request_example_against_server_schema(self):
        self.live["requestBody"]["content"]["application/json"]["schema"]["format"] = "uuid"
        with self.assertRaisesRegex(ValueError, "example .* is not a 'uuid'"):
            self.compare()

    def test_response_example_against_server_schema(self):
        self.actual["components"]["schemas"]["Example"]["type"] = "integer"
        with self.assertRaisesRegex(ValueError, "example 200 .* is not of type 'integer'"):
            self.compare()

    def test_design_example_still_checked_locally(self):
        media = self.spec["paths"][self.planned]["get"]["responses"]["200"]["content"]["application/json"]
        media["example"] = 123
        with self.assertRaisesRegex(ValueError, "planned 200 .* is not of type 'string'"):
            self.compare()


class FeatureAssembly(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root / "source"
        shutil.copytree(SOURCE, self.source)

    def update(self, filename, change):
        path = self.source / filename
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
        change(document)
        path.write_text(yaml.safe_dump(document, allow_unicode=True), encoding="utf-8")

    def test_output_reproducible_and_matches_check_input(self):
        spec = build_spec(self.source)
        first = self.root / "first.yaml"
        second = self.root / "second.yaml"
        for file in (first, second):
            write_spec(build_spec(self.source), file)
        self.assertEqual(first.read_bytes(), second.read_bytes())
        self.assertEqual(yaml.safe_load(first.read_text(encoding="utf-8")), spec)
        operations = [op for methods in spec["paths"].values() for method, op in methods.items()
                      if method in HTTP_METHODS]
        self.assertIn(f"총 {len(operations)}개", spec["info"]["description"])
        self.assertIn(f"develop 구현 {sum(op['x-status'] == 'develop' for op in operations)}개", spec["info"]["description"])
        with redirect_stdout(io.StringIO()) as output:
            check(first, None)
        self.assertIn(f"{len(operations)} operations", output.getvalue())

    def test_status_change_updates_summary_and_counts(self):
        before = build_spec(self.source)
        operations = [op for methods in before["paths"].values() for method, op in methods.items()
                      if method in HTTP_METHODS]
        implemented = sum(op["x-status"] == "develop" for op in operations)
        def change_status(document):
            document["paths"]["/api/v1/auth/attempts"]["post"]["x-status"] = "design"
        self.update("01-auth.yaml", change_status)
        spec = build_spec(self.source)
        self.assertIn(f"develop 구현 {implemented - 1}개", spec["info"]["description"])
        self.assertIn(f"설계 {len(operations) - implemented + 1}개", spec["info"]["description"])
        self.assertTrue(spec["paths"]["/api/v1/auth/attempts"]["post"]["summary"].startswith("[설계] "))

    def test_duplicate_yaml_key_rejected(self):
        path = self.source / "common.yaml"
        with path.open("a", encoding="utf-8") as file:
            file.write("components: {}\n")
        with self.assertRaisesRegex(ValueError, "중복 YAML 키"):
            build_spec(self.source)

    def test_duplicate_component_rejected(self):
        def duplicate(document):
            document["components"]["schemas"]["ApiProblem"] = {}
        self.update("01-auth.yaml", duplicate)
        with self.assertRaisesRegex(ValueError, "components/schemas 중복 키 ApiProblem"):
            build_spec(self.source)

    def test_duplicate_path_rejected(self):
        def duplicate(document):
            document["paths"]["/api/v1/auth/attempts"] = {
                "get": {"tags": ["02 회원과 취향"], "operationId": "other", "x-status": "design", "summary": "예시"},
            }
        self.update("02-member.yaml", duplicate)
        with self.assertRaisesRegex(ValueError, "paths 중복 키 /api/v1/auth/attempts"):
            build_spec(self.source)

    def test_duplicate_operation_id_rejected(self):
        def duplicate(document):
            document["paths"]["/api/v1/members/me"]["get"]["operationId"] = "start"
        self.update("02-member.yaml", duplicate)
        with self.assertRaisesRegex(ValueError, "operationId 중복 start"):
            build_spec(self.source)

    def test_revision_metadata(self):
        self.assertEqual(build_spec(self.source, "a" * 40)["x-source-revision"], "a" * 40)
        with self.assertRaisesRegex(ValueError, "Git SHA"):
            build_spec(self.source, "develop")


class MobileFlows(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.doc = build_spec()
        cls.paths = cls.doc["paths"]
        cls.ops = {
            op["operationId"]: op
            for path in cls.paths.values()
            for method, op in path.items()
            if method in HTTP_METHODS
        }

    def examples(self, name):
        responses = self.ops[name]["responses"]
        success = next(v for k, v in responses.items() if k.startswith("2"))
        media = success["content"]["application/json"]
        if "example" in media:
            return [media["example"]]
        return [case["value"] for case in media["examples"].values()]

    def error_codes(self, name, status):
        key = self.ops[name]["responses"][status]["$ref"].split("/")[-1]
        response = self.doc["components"]["responses"][key]
        return response["content"]["application/problem+json"]["examples"]

    def test_routes_and_access(self):
        self.assertNotIn("/api/v1/members/me/posts", self.paths)
        self.assertNotIn("delete", self.paths["/api/v1/reviews/{postId}"])
        self.assertNotIn("get", self.paths["/api/v1/parties/{partyId}/booking"])
        for name in ("listPosts", "deletePost", "getParty"):
            self.assertEqual(self.ops[name].get("security", self.doc["security"]), [{"serviceToken": []}])
        posts = self.paths["/api/v1/posts"]["get"]
        mine = next(p for p in posts["parameters"] if p["name"] == "mine")
        self.assertEqual((mine["in"], mine["schema"]["type"]), ("query", "boolean"))
        self.assertFalse(mine["required"] or mine["schema"]["default"])
        self.assertIn("INVALID_CURSOR", self.error_codes("listPosts", "400"))
        delete = self.paths["/api/v1/posts/{postId}"]["delete"]
        self.assertNotIn("requestBody", delete)
        self.assertNotIn("content", delete["responses"]["204"])
        self.assertIn("FORBIDDEN", self.error_codes("deletePost", "403"))
        self.assertIn("NOT_FOUND", self.error_codes("getParty", "404"))

    def test_post_ids_keep_their_category_across_screens(self):
        categories = {}

        def remember(post_id, category):
            self.assertEqual(categories.setdefault(post_id, category), category, post_id)

        for name in ("review", "writeManualReview", "writePartyReview", "editReview"):
            for detail in self.examples(name):
                remember(detail["review"]["postId"], "REVIEW")
        for name in ("publishPost", "getPost", "editPost"):
            for detail in self.examples(name):
                post = detail["post"]
                remember(post["id"], post["category"])
        for name, key in (("listPosts", "items"), ("home", "recruitments")):
            for page in self.examples(name):
                for post in page[key]:
                    remember(post["id"], post["category"])

    def test_booking_recovery(self):
        parties = self.examples("getParty")
        current = [p["booking"] for p in parties if p["booking"]]
        for name in ("confirmBooking", "reviseBooking"):
            response = self.examples(name)[0]
            self.assertIn(response, current)
            media = self.ops[name]["requestBody"]["content"]["application/json"]
            request = media["example"] if "example" in media else next(iter(media["examples"].values()))["value"]
            self.assertEqual(response["revision"], request["requestId"])
        for p in parties:
            booking = p["booking"]
            if p["party"]["stage"] == "SELECTED":
                self.assertIsNone(booking)
            if booking:
                self.assertEqual(booking["partyId"], p["party"]["id"])
                self.assertEqual(booking["themeId"], p["selectedThemeId"])
        for name in ("confirmCompletion", "writePartyReview", "writePartyRecord", "reviseBooking", "cancelBooking"):
            revision = next(p for p in self.ops[name]["parameters"] if p["name"] == "revision")
            self.assertTrue(revision["required"])
            booking = next(b for b in current if b["revision"] == revision["schema"]["example"])
            if name == "confirmCompletion":
                self.assertIsNone(booking["endsAt"])
            self.assertIn("STALE_BOOKING", self.error_codes(name, "409"))

    def test_private_votes(self):
        for name in ("startPoll", "castVote", "selectTheme", "roundDetail"):
            for vote in self.examples(name):
                progress = vote["voteProgress"]
                if vote["status"] == "VOTING":
                    self.assertIsNone(vote["totals"])
                    self.assertEqual(vote["leaders"], [])
                    self.assertIsNone(vote["selectedThemeId"])
                    self.assertLess(progress["votedCount"], progress["eligibleCount"])
                elif vote["totals"] is None:
                    self.assertIsNone(progress)
                else:
                    self.assertEqual(sum(t["votes"] for t in vote["totals"]), progress["votedCount"])
                    self.assertLessEqual(progress["votedCount"], progress["eligibleCount"])
        for name, key in (("home", "parties"), ("myParties", "items")):
            for page in self.examples(name):
                for card in page[key]:
                    preview = card["memberPreview"]
                    self.assertIn(card["ownerId"], {m["id"] for m in preview})
                    self.assertLessEqual(len(preview), min(3, card["memberCount"]))
                    if card["stage"] in {"VOTING", "TIED"}:
                        self.assertIsNotNone(card["voteProgress"])

    def test_theme_preview(self):
        previews = [v["recentReviews"] for v in self.examples("themeDetail")]
        self.assertIn({"items": [], "nextCursor": None}, previews)
        first = next(v for v in previews if v["nextCursor"])
        schema = {"$ref": "#/components/schemas/ReviewPreview"}
        validator = Draft202012Validator(self.doc).evolve(schema=schema)
        card = first["items"][0]
        self.assertFalse(validator.is_valid({"items": [card] * 4, "nextCursor": None}))
        for field in ("body", "partyId"):
            self.assertFalse(validator.is_valid({"items": [{**card, field: "private"}], "nextCursor": None}))
        self.assertIn("INVALID_CURSOR", self.error_codes("themeReviews", "400"))
        for detail in self.examples("themeDetail"):
            for review in detail["recentReviews"]["items"]:
                self.assertEqual(review["themeId"], detail["theme"]["id"])


if __name__ == "__main__":
    unittest.main()
