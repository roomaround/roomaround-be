# 독립 Git 사본의 두 Worktree에서 번호 배정과 커밋 보호를 검증한다.
import subprocess
import tempfile
import unittest
from pathlib import Path

from migrations import SQL, git, verify_refs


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
        self.assertEqual([p.returncode for p in both], [0, 0], outputs)
        self.assertIn("V2__change.sql", "".join(outputs))
        self.assertIn("V3__change.sql", "".join(outputs))
        for root in (self.root, self.other):
            self.assert_success(root, "check")
        first, second = sorted((self.root, self.other),
                               key=lambda root: not (root / SQL / "V2__change.sql").exists())
        self.assert_success(first, "ready")
        self.assert_failure(second, "ready", "선행 이행")
        git(second, "add", SQL)
        self.assert_success(second, "staged")

    def assert_success(self, root, command):
        process = self.launch(root, command)
        output = process.communicate()[0]
        self.assertEqual(process.returncode, 0, output)

    def assert_failure(self, root, command, reason):
        process = self.launch(root, command)
        output = process.communicate()[0]
        self.assertNotEqual(process.returncode, 0, output)
        self.assertIn(reason, output)

    def commit(self, root):
        git(root, "add", SQL)
        git(root, "-c", "user.email=test@example.org", "-c", "user.name=Test",
            "-c", "commit.gpgsign=false", "commit", "-qm", "migration")
        return git(root, "rev-parse", "HEAD")

    def test_distinct_numbers_and_deployment_order(self):
        base = git(self.root, "rev-parse", "HEAD")
        first = self.root / SQL / "V2__first_change.sql"
        second = self.other / SQL / "V3__second_change.sql"
        first.write_text("-- 첫 번째 변경\n")
        second.write_text("-- 두 번째 변경\n")
        self.assert_success(self.root, "check")
        self.assert_success(self.other, "check")
        self.assert_success(self.root, "ready")
        self.assert_failure(self.other, "ready", "선행 이행")
        candidate = self.commit(self.other)
        with self.assertRaisesRegex(ValueError, "선행 이행"):
            verify_refs(self.other, base, candidate)

        # 선행 PR이 병합되기 전에는 실제 배포 대상 검사가 실패한다.
        first_ref = self.commit(self.root)
        verify_refs(self.root, base, first_ref)
        git(self.root, "update-ref", "refs/remotes/origin/develop", first_ref)
        self.assert_failure(self.other, "check", "최신 이행")
        git(self.other, "-c", "user.email=test@example.org", "-c", "user.name=Test",
            "-c", "commit.gpgsign=false", "merge", "--no-edit", first_ref)
        self.assert_success(self.other, "ready")
        verify_refs(self.other, first_ref, "HEAD")

    def test_different_filenames_same_number(self):
        (self.root / SQL / "V2__first_change.sql").touch()
        other = self.other / SQL / "V2__other_change.sql"
        other.touch()
        self.assert_failure(self.root, "check", "V2 다른 Worktree 순번 충돌")
        # 파일이 사라져도 다른 Worktree 인덱스와 커밋에 있으면 예약된 번호다.
        git(self.other, "add", SQL)
        other.unlink()
        self.assert_failure(self.root, "check", "V2 다른 Worktree 순번 충돌")
        git(self.other, "checkout", "--", other)
        self.commit(self.other)
        other.unlink()
        git(self.other, "add", SQL)
        self.assert_failure(self.root, "check", "V2 다른 Worktree 순번 충돌")

    def test_git_tree_immutable_and_valid_names(self):
        base = git(self.root, "rev-parse", "HEAD")
        # 파일명을 유지한 SQL 본문 수정도 Git 트리 검사에서 거절한다.
        path = self.root / SQL / "V1__first.sql"
        original = path.read_text()
        path.write_text("-- 변경\n")
        self.commit(self.root)
        with self.assertRaisesRegex(ValueError, "기존"):
            verify_refs(self.root, base, "HEAD")
        path.write_text(original)
        (self.root / SQL / "V2__same.sql").touch()
        (self.root / SQL / "V2__different.sql").touch()
        self.commit(self.root)
        with self.assertRaisesRegex(ValueError, "중복"):
            verify_refs(self.root, base, "HEAD")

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
