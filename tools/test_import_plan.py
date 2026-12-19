import gzip
import struct
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from import_plan import inspect


def level(version=5023):
    return gzip.compress(b"\x0a\0\0\x0a\0\x04Data\x03\0\x07version" + struct.pack(">i", 19133)
                         + b"\x03\0\x0bDataVersion" + struct.pack(">i", version) + b"\0\0", mtime=0)


class ImportPlan(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.world = self.root / "生存"
        self.nether = self.root / "生存_nether"
        self.end = self.root / "生存_the_end"
        for folder in (self.world, self.nether, self.end):
            folder.mkdir()
            (folder / "level.dat").write_bytes(level())
            (folder / "session.lock").write_bytes(b"ignore")
        data = self.nether / "未知插件"
        data.mkdir()
        (data / "prices.dat").write_bytes(b"1234567")

    def test_count_and_read_only(self):
        before = [(x, x.stat().st_mtime_ns) for x in sorted(self.root.rglob("*"))]
        result = inspect(self.world)
        self.assertFalse(result["blocked"])
        self.assertEqual(result["minimumBytes"], len(level()) * 2 + 7)
        self.assertEqual([d["files"] for d in result["dimensions"]], [2, 1])
        self.assertEqual(before, [(x, x.stat().st_mtime_ns) for x in sorted(self.root.rglob("*"))])

    def test_short_disk(self):
        with patch("import_plan.shutil.disk_usage", return_value=SimpleNamespace(free=len(level()) * 2 + 7)):
            self.assertTrue(inspect(self.world)["blocked"])

    def test_preserve_conflicts(self):
        target = self.world / "dimensions/minecraft/the_nether"
        target.mkdir(parents=True)
        (target / "keep").write_bytes(b"current")
        (self.end / ".cocoheart-importing").write_bytes(b"stop")
        report = inspect(self.world)
        self.assertTrue(report["blocked"])
        self.assertIn("非空", report["dimensions"][0]["problem"])
        self.assertIn("未完成", report["dimensions"][1]["problem"])
        self.assertEqual((target / "keep").read_bytes(), b"current")

    def test_reject_unknown_and_linked(self):
        (self.end / "level.dat").unlink()
        self.assertTrue(inspect(self.world)["blocked"])
        try:
            (self.nether / "link").symlink_to(self.root / "missing")
        except (OSError, NotImplementedError):
            self.skipTest("没有创建链接的权限")
        self.assertIn("链接", inspect(self.world)["dimensions"][0]["problem"])
        self.assertFalse((self.root / "missing").exists())

    def test_metadata_before_copy(self):
        primary = self.nether / "level.dat"
        older = self.nether / "level.dat_old"
        for broken in (b"", b"corrupt", level()[:-4], gzip.compress(b"\x0a\0\0\0"),
                       gzip.compress(b"\x0a\0\0\x0a\0\x04Data\0\0")):
            primary.write_bytes(broken)
            self.assertTrue(inspect(self.world)["blocked"])
            older.write_bytes(level())
            report = inspect(self.world)
            self.assertFalse(report["blocked"])
            self.assertEqual(report["dimensions"][0]["metadata"], "level.dat_old")
            self.assertEqual(primary.read_bytes(), broken)
            older.unlink()
        primary.write_bytes(level(6000))
        older.write_bytes(level())
        self.assertTrue(inspect(self.world)["blocked"])

    def test_unknown_sibling_and_explicit_dimension(self):
        legacy = self.root / "生存_trial_sky"
        legacy.mkdir()
        (legacy / "level.dat").write_bytes(level())
        (legacy / "extra").write_bytes(b"custom")
        uncertain = inspect(self.world)
        self.assertTrue(uncertain["blocked"])
        self.assertEqual(uncertain["minimumBytes"], len(level()) * 3 + 13)
        declared = inspect(self.world, ["trial:sky"])
        self.assertFalse(declared["blocked"])
        self.assertEqual(declared["dimensions"][2]["dimension"], "trial:sky")
        target = self.world / "dimensions/trial/sky"
        target.mkdir(parents=True)
        (target / "keep").touch()
        self.assertTrue(inspect(self.world, ["trial:sky"])["blocked"])
        self.assertRaises(ValueError, inspect, self.world, ["trial:../sky"])
        self.assertRaises(ValueError, inspect, self.world, ["a_b:c", "a:b_c"])

    def test_archive_and_stale_sibling(self):
        held = self.root / "生存_nether.cocoheart-archive-123"
        (held / "original").mkdir(parents=True)
        self.assertFalse(inspect(self.world)["blocked"])
        (held / "level.dat").write_bytes(level())
        self.assertTrue(inspect(self.world)["blocked"])

    def test_optional_content_scan_preserves_estimates_and_existing_conflicts(self):
        clear = dict(finding="CLEAR", blocked=False)
        missing = dict(finding="BLOCK", blocked=True)
        baseline = inspect(self.world)
        self.assertIsNone(baseline["mainContent"])
        seen = []

        def scan(path):
            seen.append(path)
            return missing if path == self.nether else clear

        trial = inspect(self.world, review=scan)
        self.assertEqual(seen, [self.world, self.nether, self.end])
        self.assertEqual(trial["minimumBytes"], baseline["minimumBytes"])
        self.assertTrue(trial["blocked"])
        self.assertEqual(trial["dimensions"][0]["content"], missing)
        self.assertIn("定义", trial["dimensions"][0]["problem"])
        self.assertTrue(inspect(self.world, review=lambda p: missing if p == self.world else clear)["blocked"])
        (self.end / ".cocoheart-importing").touch()
        seen.clear()
        trial = inspect(self.world, review=scan)
        self.assertNotIn(self.end, seen)
        self.assertIn("上次迁移", trial["dimensions"][1]["problem"])
