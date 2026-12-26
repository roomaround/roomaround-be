# 합성 상태로 배포 성공과 실패, 복구 범위 및 HTTPS 버전 확인을 검증한다.
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import release

CONFIG = dict(account="0" * 12, user="fixture", host="dev.example.org", version="2")
NEW = "sha256:" + "a" * 64
OLD = "sha256:" + "b" * 64
REV = "a" * 40


class Deployment(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.state = Path(tmp.name, "last-good.json")
        self.good = dict(digest=OLD, revision="b" * 40, schema="8")
        self.state.write_text(json.dumps(self.good))
        for fake in (patch.object(release, "STATE", Path(tmp.name)),
                     patch("release.prepare", return_value=(REV, "8")),
                     patch("release.preflight", return_value="2"),
                     patch("release.activate")):
            mock = fake.start()
            self.addCleanup(fake.stop)
        self.activate = mock

    def test_success(self):
        release.deploy(CONFIG, NEW)
        self.assertEqual(
            json.loads(self.state.read_text()),
            dict(digest=NEW, revision=REV, schema="8", version="2"),
        )
        self.activate.assert_called_once()

    def test_latest_records_resolved_version(self):
        latest_config = {**CONFIG, "version": "latest"}
        with patch("release.preflight", return_value="5") as preflight:
            release.deploy(latest_config, NEW)
        self.assertEqual(
            json.loads(self.state.read_text()),
            dict(digest=NEW, revision=REV, schema="8", version="5"),
        )
        preflight.assert_called_once()
        self.assertEqual(preflight.call_args.args[0]["version"], "latest")
        self.activate.assert_called_once()
        self.assertEqual(self.activate.call_args.args[0]["version"], "latest")

    def test_failed_latest_rolls_back_to_previous_version(self):
        latest_config = {**CONFIG, "version": "latest"}
        previous = {**self.good, "version": "3"}
        self.state.write_text(json.dumps(previous))
        self.activate.side_effect = [RuntimeError(), None]
        with patch("release.preflight", side_effect=["5", "3"]) as preflight:
            with self.assertRaises(RuntimeError):
                release.deploy(latest_config, NEW)
        self.assertEqual(previous, json.loads(self.state.read_text()))
        self.assertEqual(["latest", "3"], [call.args[0]["version"] for call in preflight.call_args_list])
        self.assertEqual(["latest", "3"], [call.args[0]["version"] for call in self.activate.call_args_list])
        self.assertEqual([NEW, OLD], [call.args[1]["digest"] for call in self.activate.call_args_list])
        self.assertEqual(2, len(self.activate.call_args_list[1].args))

    def test_verify_failure_after_latest_switch_uses_five_arg_rollback(self):
        latest_config = {**CONFIG, "version": "latest"}
        previous = {**self.good, "version": "1"}
        self.state.write_text(json.dumps(previous))
        self.activate.side_effect = [release.VerifyError("verify failed"), None]
        with patch("release.preflight", side_effect=["2", "1"]) as preflight:
            with self.assertRaises(release.VerifyError):
                release.deploy(latest_config, NEW)
        self.assertEqual(previous, json.loads(self.state.read_text()))
        self.assertEqual(["latest", "1"], [call.args[0]["version"] for call in preflight.call_args_list])
        self.assertEqual(
            dict(version="2", user=CONFIG["user"], digest=NEW),
            self.activate.call_args_list[1].args[2],
        )

    def test_first_latest_uses_runtime_version_when_last_good_has_no_version(self):
        latest_config = {**CONFIG, "version": "latest"}
        with tempfile.TemporaryDirectory() as root_tmp:
            Path(root_tmp, "runtime-version").write_text("1\n")
            self.activate.side_effect = [release.VerifyError("verify failed"), None]
            with patch.object(release, "ROOT", Path(root_tmp)), \
                    patch("release.preflight", side_effect=["2", "1"]) as preflight:
                with self.assertRaises(release.VerifyError):
                    release.deploy(latest_config, NEW)
        self.assertEqual(["latest", "1"], [call.args[0]["version"] for call in preflight.call_args_list])
        self.assertEqual(
            dict(version="2", user=CONFIG["user"], digest=NEW),
            self.activate.call_args_list[1].args[2],
        )

    def test_same_digest_version_change_rolls_back(self):
        latest_config = {**CONFIG, "version": "latest"}
        previous = dict(digest=NEW, revision=REV, schema="8", version="1")
        self.state.write_text(json.dumps(previous))
        self.activate.side_effect = [release.VerifyError("verify failed"), None]
        with patch("release.preflight", side_effect=["2", "1"]) as preflight:
            with self.assertRaises(release.VerifyError):
                release.deploy(latest_config, NEW)
        self.assertEqual(["latest", "1"], [call.args[0]["version"] for call in preflight.call_args_list])
        self.assertEqual(
            dict(version="2", user=CONFIG["user"], digest=NEW),
            self.activate.call_args_list[1].args[2],
        )

    def test_failed_preflight_keeps_running_api(self):
        with patch("release.preflight", side_effect=RuntimeError()):
            with self.assertRaises(RuntimeError):
                release.deploy(CONFIG, NEW)
        self.activate.assert_not_called()
        self.assertEqual(self.good, json.loads(self.state.read_text()))

    def test_failed_release(self):
        self.activate.side_effect = [RuntimeError(), None]
        with self.assertRaises(RuntimeError):
            release.deploy(CONFIG, NEW)
        self.assertEqual(self.good, json.loads(self.state.read_text()))
        self.assertEqual([NEW, OLD], [call.args[1]["digest"] for call in self.activate.call_args_list])

    def test_incompatible_and_first(self):
        self.activate.side_effect = RuntimeError()
        self.state.write_text(json.dumps({**self.good, "schema": "5"}))
        for _ in range(2):
            with self.assertRaises(RuntimeError):
                release.deploy(CONFIG, NEW)
            self.activate.assert_called_once()
            self.activate.reset_mock()
            self.state.unlink(missing_ok=True)

    def test_reject_before_pull(self):
        for value in ["latest", NEW + ";", NEW + "\n"]:
            with self.assertRaises(RuntimeError):
                release.deploy(CONFIG, value)
        release.prepare.assert_not_called()

    @patch("release.http.client.HTTPSConnection")
    def test_sha_alone_cannot_confirm_activation(self, connection):
        response = connection.return_value.getresponse.return_value
        response.status = 401
        for saved in ["0", "900", "invalid"]:
            response.getheader.side_effect = [REV, saved]
            with self.assertRaises(RuntimeError):
                release.verify(CONFIG["host"], REV, 0, 1000)
        response.getheader.side_effect = [REV, "1001"]
        release.verify(CONFIG["host"], REV, 0, 1000)

    @patch("release.http.client.HTTPSConnection")
    def test_https_requires_actual_schema(self, connection):
        response = connection.return_value.getresponse.return_value
        response.status = 401
        response.getheader.side_effect = [REV, "7"]
        with self.assertRaises(RuntimeError):
            release.verify(CONFIG["host"], REV, 0, schema="8")
        response.getheader.side_effect = [REV, "8", "1001"]
        release.verify(CONFIG["host"], REV, 0, 1000, "8")

    @patch("release.http.client.HTTPSConnection")
    def test_https_requires_revision_and_401(self, connection):
        response = connection.return_value.getresponse.return_value
        for status, revision in [(200, REV), (401, None), (401, "b" * 40)]:
            response.status = status
            response.getheader.return_value = revision
            with self.assertRaises(RuntimeError):
                release.verify(CONFIG["host"], REV, 0)
        response.getheader.return_value = REV
        release.verify(CONFIG["host"], REV, 0)


class Activation(unittest.TestCase):
    def test_activate_wraps_verify_failure_and_passes_five_args(self):
        with patch("release.run") as run, patch("release.verify", side_effect=RuntimeError("bad")):
            with self.assertRaises(release.VerifyError):
                release.activate(CONFIG, dict(digest=NEW, revision=REV, schema="8"),
                                 dict(version="2", user="fixture", digest=OLD))
        self.assertEqual(
            ["/usr/bin/python3", "-I", str(release.ROOT / "runtime.py"), "api",
             CONFIG["account"], CONFIG["user"], CONFIG["version"], NEW, CONFIG["host"],
             "2", "fixture", OLD],
            list(run.call_args.args),
        )


if __name__ == "__main__":
    unittest.main()
