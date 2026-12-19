"""故意让模拟升级读档失败，仍需在独立副本演练回退，不能把失败写成成功。"""
from pathlib import Path
from contextlib import ExitStack
import json
import tempfile
import unittest
from unittest.mock import patch

import migration_trial as trial


class MigrationTest(unittest.TestCase):
    def exercise(self, refusal=None, *, official=False):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        work = Path(temp.name)
        old = work / "legacy-original.jar"
        old.write_bytes(b"old")
        new = None if official else work / "candidate"
        sample = work / "migration-sample"
        sample.mkdir()
        phases = []
        world = "cocoheart_trial_sample"

        def prepare(home, name):
            self.assertEqual(name, world)
            home.mkdir()

        def run(home, log, op, *, legacy_jar=None, candidate_dir=None):
            path = home / world / "marker.mca"
            phases.append(log.name)
            log.write_bytes(op.encode("ascii"))
            if legacy_jar is not None:
                self.assertEqual(legacy_jar.read_bytes(), b"old")
                self.assertNotEqual(legacy_jar, old)
                self.assertIsNone(candidate_dir)
                if op == "write":
                    path.parent.mkdir()
                    path.write_bytes(b"original")
                self.assertEqual(path.read_bytes(), b"original")
            else:
                self.assertEqual(candidate_dir, new)
                if log.name.startswith("02"):
                    self.assertEqual(path.read_bytes(), b"original")
                    path.write_bytes(b"converted")
                self.assertEqual(path.read_bytes(), b"converted")
            if log.name == refusal:
                raise RuntimeError("simulated failure")
            return "world-id"

        with ExitStack() as scope:
            for key in ("check_file", "check_inputs", "compile_checks"):
                scope.enter_context(patch.object(trial.reference, key))
            scope.enter_context(patch.object(trial.tempfile, "mkdtemp", return_value=str(sample)))
            scope.enter_context(patch.object(trial.build, "verified_jar", return_value=(None, {"sha256": "a" * 64})))
            scope.enter_context(patch.object(trial, "new_server", side_effect=prepare))
            scope.enter_context(patch.object(trial, "run_server", side_effect=run))
            scope.enter_context(patch.object(trial, "install_test_plugin"))
            if refusal:
                with self.assertRaises(RuntimeError):
                    trial.migrate(old, new)
            else:
                trial.migrate(old, new)
        self.assertEqual(phases[-1], "04-rollback.log")
        self.assertEqual((sample / "old" / world / "marker.mca").read_bytes(), b"original")
        self.assertEqual((sample / "rollback" / world / "marker.mca").read_bytes(), b"original")
        self.assertEqual(old.read_bytes(), b"old")
        return json.loads((sample / "result.json").read_text("utf8"))

    def test_both_programs_identified(self):
        for official in (True, False):
            result = self.exercise(official=official)
            self.assertEqual(result["to"], trial.reference.FOLIA["sha256"] if official else "a" * 64)
            self.assertTrue(result["passed"] and result["sourceUnchanged"])
            self.assertEqual(result["steps"], ["old-write", "upgrade-read", "restart-read", "old-backup-read"])

    def test_failed_upgrade_still_reopens_a_copy_of_the_original(self):
        for label in ("02-upgrade.log", "03-restart.log"):
            result = self.exercise(label)
            self.assertFalse(result["passed"])
            self.assertTrue(result["sourceUnchanged"])
            self.assertEqual(result["steps"][-1], "old-backup-read")
            self.assertEqual(result["failures"], {label: "RuntimeError"})

    def test_failed_rollback_is_not_accepted(self):
        result = self.exercise("04-rollback.log")
        self.assertFalse(result["passed"])
        self.assertNotIn("old-backup-read", result["steps"])
        self.assertEqual(result["failures"], {"04-rollback.log": "RuntimeError"})
