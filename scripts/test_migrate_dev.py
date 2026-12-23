# 이행 실행기의 승인, JAR/source 동등성 및 실제 ready 출력 계약을 합성 입력으로 검사한다.
import contextlib
import io
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import migrate_dev


class MigrationRunner(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        sql = root / "src/main/resources/db/migration/V1__fixture.sql"
        sql.parent.mkdir(parents=True)
        sql.write_text("select 1;")
        self.sql = sql
        jar = root / "build/libs/roomaround.jar"
        jar.parent.mkdir(parents=True)
        with zipfile.ZipFile(jar, "w") as archive:
            archive.write(sql, "BOOT-INF/classes/db/migration/" + sql.name)
        self.runtime = root / "runtime.py"
        self.runtime.write_text(
            "from contextlib import nullcontext\n"
            "PATH = '/usr/bin:/bin'\n"
            "def fetch(scope, account, user, version):\n"
            "    assert (scope, account, user, version) == ('migrate', 'account', 'migration', '2')\n"
            "    return {'FLYWAY_USER': user}\n"
            "defer_termination = nullcontext\n"
        )
        for fake in (patch.object(migrate_dev, "ROOT", root),
                     patch.dict(os.environ, {"DEV_AUTO_MIGRATE": "approved"}),
                     patch("migrate_dev.subprocess.run",
                           return_value=subprocess.CompletedProcess([], 0, stdout="schema=1\n"))):
            self.process = fake.start()
            self.addCleanup(fake.stop)

    def invoke(self):
        with contextlib.redirect_stdout(io.StringIO()) as output:
            migrate_dev.main(self.runtime, "account", "migration", "2")
        return output.getvalue()

    def test_migrate_then_ready(self):
        self.assertEqual(self.invoke(), "schema=1\n")
        self.assertEqual([call.args[0][-1] for call in self.process.call_args_list], ["migrate", "ready"])
        self.assertEqual(self.process.call_args.kwargs["env"]["FLYWAY_USER"], "migration")

    def test_reject_source_mismatch(self):
        self.sql.write_text("select 2;")
        with self.assertRaises(ValueError):
            self.invoke()
        self.process.assert_not_called()

    def test_branch_jar_must_match_develop_before_migration(self):
        candidate = migrate_dev.ROOT / "candidate.jar"
        with zipfile.ZipFile(candidate, "w") as archive:
            archive.write(self.sql, "BOOT-INF/classes/db/migration/" + self.sql.name)
            archive.writestr("BOOT-INF/classes/db/migration/V2__branch.sql", "select 2;")
        with self.assertRaisesRegex(ValueError, "migration source mismatch"):
            migrate_dev.check_jar(migrate_dev.ROOT, candidate)
        self.process.assert_not_called()

    def test_reject_duplicate_migration_even_when_last_entry_matches(self):
        candidate = migrate_dev.ROOT / "candidate.jar"
        name = "BOOT-INF/classes/db/migration/" + self.sql.name
        with zipfile.ZipFile(candidate, "w") as archive:
            archive.writestr(name, "select 2;")
            with self.assertWarns(UserWarning):
                archive.write(self.sql, name)
        with self.assertRaisesRegex(ValueError, "migration source mismatch"):
            migrate_dev.check_jar(migrate_dev.ROOT, candidate)

    def test_reject_unapproved(self):
        with patch.dict(os.environ, {"DEV_AUTO_MIGRATE": ""}):
            with self.assertRaises(ValueError):
                self.invoke()
        self.process.assert_not_called()

    def test_failed_migration_stops_ready(self):
        self.process.side_effect = subprocess.CalledProcessError(1, [])
        with self.assertRaises(subprocess.CalledProcessError):
            self.invoke()
        self.process.assert_called_once()


if __name__ == "__main__":
    unittest.main()
