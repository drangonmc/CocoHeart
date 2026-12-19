from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from import_plan import inspect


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
            (folder / "level.dat").write_bytes(b"world")
            (folder / "session.lock").write_bytes(b"ignore")
        data = self.nether / "未知插件"
        data.mkdir()
        (data / "prices.dat").write_bytes(b"1234567")

    def test_count_and_read_only(self):
        before = [(x, x.stat().st_mtime_ns) for x in sorted(self.root.rglob("*"))]
        result = inspect(self.world)
        self.assertFalse(result["blocked"])
        self.assertEqual(result["minimumBytes"], 17)
        self.assertEqual([d["files"] for d in result["dimensions"]], [2, 1])
        self.assertEqual(before, [(x, x.stat().st_mtime_ns) for x in sorted(self.root.rglob("*"))])

    def test_short_disk(self):
        with patch("import_plan.shutil.disk_usage", return_value=SimpleNamespace(free=17)):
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
