# 실제 합성 병합 커밋에서 문서 범위, 파일 이동과 기준 불일치를 검증한다.
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

from verification_scope import full_verification


class VerificationScopeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        previous = Path.cwd()
        os.chdir(directory.name)
        self.addCleanup(os.chdir, previous)
        self.git("init", "-q", "-b", "develop")
        self.write("src/main/App.kt", "baseline")
        self.base = self.commit("base")
        self.git("checkout", "-q", "-b", "feature")

    @staticmethod
    def git(*args):
        return subprocess.check_output(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.org", *args], text=True).strip()

    @staticmethod
    def write(path, content):
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)

    def commit(self, message):
        self.git("add", "-A")
        self.git("commit", "-q", "--allow-empty", "-m", message)
        return self.git("rev-parse", "HEAD")

    def merge(self):
        head = self.commit("feature")
        self.git("checkout", "-q", "develop")
        self.git("merge", "-q", "--no-ff", "feature", "-m", "fixture merge")
        return self.git("rev-parse", "HEAD"), head

    def test_docs_only_merge(self):
        self.write("docs/tasks/100/plan.md", "progress")
        self.write("README.md", "readme")
        merge, head = self.merge()
        self.assertFalse(full_verification("pull_request", self.base, merge, head))
        self.assertTrue(full_verification("push", self.base, merge))
        with self.assertRaises(ValueError):
            full_verification("pull_request", self.base, merge, self.base)
        with self.assertRaises(ValueError):
            full_verification("pull_request", self.base, head, head)
        with self.assertRaises(ValueError):
            full_verification("push", "0" * 40, merge)

    def test_rename_source_to_docs_is_not_docs_only(self):
        self.write("docs/tasks/100/plan.md", "baseline")
        Path("src/main/App.kt").unlink()
        merge, head = self.merge()
        self.assertTrue(full_verification("pull_request", self.base, merge, head))

    def test_mobile_contract_changes_require_full_verification(self):
        self.write("docs/api/mobile/party.yaml", "contract")
        merge, head = self.merge()
        self.assertTrue(full_verification("pull_request", self.base, merge, head))

    def test_non_markdown_file_requires_full_verification(self):
        self.write("docs/tasks/100/example.py", "script")
        merge, head = self.merge()
        self.assertTrue(full_verification("pull_request", self.base, merge, head))

    def test_no_changed_files_requires_full_verification(self):
        merge, head = self.merge()
        self.assertTrue(full_verification("pull_request", self.base, merge, head))


if __name__ == "__main__":
    unittest.main()
