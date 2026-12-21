# 독립 Git 사본의 두 Worktree에서 번호 배정과 커밋 보호를 검증한다.
import subprocess
import tempfile
import unittest
from pathlib import Path

from migrations import SQL, git


class Versions(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.other = self.root / "other"
        git(self.root, "init", "-qb", "develop")
        (self.root / SQL).mkdir(parents=True)
        (self.root / SQL / "V1__first.sql").write_text("-- 최초 테이블\n")
        git(self.root, "add", ".")
        git(self.root, "-c", "user.email=test@example.org", "-c", "user.name=Test",
            "-c", "commit.gpgsign=false", "commit", "-qm", "test")
        git(self.root, "update-ref", "refs/remotes/origin/develop", "HEAD")
        git(self.root, "worktree", "add", "-q", "-b", "test/b", self.other)

    def launch(self, path, *args):
        return subprocess.Popen([Path(__file__).resolve().with_name("ra-dev"), *args],
                                cwd=path, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)

    def test_race(self):
        both = [self.launch(root, "new", "change") for root in (self.root, self.other)]
        outputs = [p.communicate()[0] for p in both]
        self.assertEqual(sorted(p.returncode for p in both), [0, 1], outputs)
        self.assertIn("다른 Worktree", "".join(outputs))
        self.assertIn("V2__change.sql", "".join(outputs))

    def test_duplicate_gap_and_edit(self):
        for name, message in [("V1__other.sql", "중복"), ("V02__bad.sql", "정수"),
                              ("V2_0__bad.sql", "정수"), ("V3__gap.sql", "비었"),
                              ("V1__first.sql", "기존")]:
            path = self.root / SQL / name
            path.write_text("-- 변경\n")
            result = self.launch(self.root, "check")
            self.assertIn(message, result.communicate()[0])
            self.assertNotEqual(result.returncode, 0)
            path.unlink()

    def test_staged_and_non_migration(self):
        added = "V2__same.sql"
        for root in [self.other, self.root]:
            (root / SQL / added).touch()
        self.assertEqual(self.launch(self.root, "staged").communicate()[0], "")
        git(self.root, "add", SQL / added)
        (self.root / SQL / added).unlink()
        self.assertIn("다른 Worktree", self.launch(self.root, "staged").communicate()[0])


if __name__ == "__main__":
    unittest.main()
