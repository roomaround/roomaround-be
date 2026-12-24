# 수동 배포에서 브랜치 이름 해석과 커밋 변경 시 중단을 확인한다.
import json
import subprocess
import unittest
from unittest.mock import patch

from dev_target import resolve


REPO = "example/api"
BASE = "a" * 40
FEATURE = "b" * 40


def response(branch, sha):
    return json.dumps({"ref": f"refs/heads/{branch}", "object": {"type": "commit", "sha": sha}})


@patch("dev_target.subprocess.check_output")
class DevTargetTest(unittest.TestCase):
    def test_develop_uses_the_dispatch_commit(self, api):
        api.return_value = response("develop", BASE)
        self.assertEqual(resolve(REPO, BASE, "develop"), BASE)
        api.assert_called_once_with(["gh", "api", f"repos/{REPO}/git/ref/heads/develop"])

    def test_feature_branch_has_an_independent_revision(self, api):
        branch = "feat/be-114#api"
        api.side_effect = [response("develop", BASE), response(branch, FEATURE)]
        self.assertEqual(resolve(REPO, BASE, branch, FEATURE), FEATURE)
        api.assert_called_with(["gh", "api", f"repos/{REPO}/git/ref/heads/feat/be-114%23api"])

    def test_reject_moved_workflow_or_target(self, api):
        api.return_value = response("develop", FEATURE)
        with self.assertRaises(ValueError):
            resolve(REPO, BASE, "develop")
        api.side_effect = [response("develop", BASE), response("feature", BASE)]
        with self.assertRaises(ValueError):
            resolve(REPO, BASE, "feature", FEATURE)

    def test_no_fallback_for_missing_or_invalid_branch(self, api):
        api.side_effect = [response("develop", BASE), subprocess.CalledProcessError(1, "gh")]
        with self.assertRaises(subprocess.CalledProcessError):
            resolve(REPO, BASE, "missing")
        for branch in ("", "../tags/v1", "feature\nrevision=other"):
            api.side_effect = [response("develop", BASE)]
            with self.assertRaises(subprocess.CalledProcessError):
                resolve(REPO, BASE, branch)

    def test_reject_tag_or_malformed_revision(self, api):
        for result in (response("other", FEATURE).replace("heads/", "tags/"), response("other", "bad")):
            api.side_effect = [response("develop", BASE), result]
            with self.assertRaises(ValueError):
                resolve(REPO, BASE, "other")


if __name__ == "__main__":
    unittest.main()
