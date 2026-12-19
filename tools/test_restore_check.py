"""只核验独立目录，不把清单创建当作验收。"""
import os
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
import unittest

from restore_check import inspect


class BackupFiles(unittest.TestCase):
    def test_mismatch_and_read_only(self):
        with TemporaryDirectory() as d:
            folder = Path(d) / "backup"
            folder.mkdir()
            for name in ["交易库.sqlite", "玩家.dat", "region.mca", "回执.tsv"]:
                (folder / name).write_text(name, encoding="utf8")
            file = Path(d) / "store.json"
            self.assertEqual(inspect(folder, file, True), 4)
            self.assertRaises(FileExistsError, inspect, folder, file, True)
            clone = Path(d) / "clone"
            shutil.copytree(folder, clone)
            self.assertEqual(inspect(clone, file), 4)
            wrong = clone / "玩家.dat"
            wrong.write_bytes(b"older")
            self.assertRaises(ValueError, inspect, clone, file)
            self.assertEqual(wrong.read_bytes(), b"older")
            wrong.unlink()
            self.assertRaises(ValueError, inspect, clone, file)
            shutil.copyfile(folder / "玩家.dat", wrong)
            (clone / "unknown").touch()
            self.assertRaises(ValueError, inspect, clone, file)
            self.assertEqual(inspect(folder, file), 4)

    def test_empty_inside_and_dangling_link(self):
        with TemporaryDirectory() as d:
            folder = Path(d) / "backup"
            folder.mkdir()
            path = Path(d) / "check.json"
            self.assertRaises(ValueError, inspect, folder, path, True)
            self.assertRaises(ValueError, inspect, folder, folder / "internal", True)
            try:
                os.symlink(folder / "absent", folder / "broken")
            except (OSError, NotImplementedError):
                self.skipTest("系统未允许当前用户创建链接")
            self.assertRaises(ValueError, inspect, folder, path, True)
            self.assertFalse(path.exists())
