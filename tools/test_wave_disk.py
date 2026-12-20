"""检查读盘入口只使用本次的文件和已核对的程序，不接受别人的备份。"""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import longrun
import longrun_report as report
from trial_protocol import profile
import wave_disk


class WaveDiskTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)

    def test_no_other_library_path_or_changed_dependency(self):
        libraries = self.root / "libraries"
        libraries.mkdir()
        file = libraries / "local.jar"
        file.write_bytes(b"original")
        self.assertEqual(wave_disk.child(self.root, "libraries", file.name), file)
        for name in ("../other.jar", "a//other.jar", "/absolute.jar", "./a.jar", "x\\other.jar",
                     "file.txt", "bad.jar:tail.jar", "C:/absolute.jar"):
            self.assertRaises((report.Invalid, OSError), wave_disk.child, self.root, "libraries", name)
        before = report.digest(file)
        target = self.root / "verified.jar"
        file.write_bytes(b"changed")
        self.assertRaises(report.Invalid, wave_disk.copy_verified, file, target, before)
        self.assertFalse(target.exists())

    def test_current_and_backup_required_for_each_actor(self):
        world = self.root / longrun.WORLD
        region = world / "dimensions/minecraft/overworld/region"
        players = world / "players/data"
        players.mkdir(parents=True)
        region.mkdir(parents=True)
        for i in (3, 6, 9, 12):
            (region / f"r.{i}.3.mca").write_bytes(bytes([i]))
        for i in range(4):
            stem = str(profile(f"CocoMill{i:03d}"))
            (players / (stem + ".dat")).write_bytes(bytes([i, 1]))
            (players / (stem + ".dat_old")).write_bytes(bytes([i, 0]))
        dest = self.root / "copy"
        wave_disk.copy_inputs(self.root, dest, 4)
        self.assertEqual(len(list((dest / "players").iterdir())), 8)
        self.assertEqual(len(list((dest / "region").iterdir())), 4)
        original = next(players.glob("*.dat_old"))
        (dest / "players" / original.name).write_bytes(b"altered")
        self.assertNotEqual(original.read_bytes(), b"altered")
        original.rename(players / "unexpected.dat_old")
        self.assertRaises(report.Invalid, wave_disk.copy_inputs, self.root, self.root / "missing", 4)

    @unittest.skipUnless(hasattr(os, "symlink"), "没有链接支持")
    def test_linked_parent_is_refused(self):
        (self.root / "outside").mkdir()
        try:
            (self.root / "versions").symlink_to(self.root / "outside", target_is_directory=True)
        except OSError:
            self.skipTest("当前账号不能建立测试链接")
        self.assertRaises(report.Invalid, wave_disk.child, self.root, "versions", "game.jar")

    def test_only_complete_result_from_a_clean_process(self):
        with patch.object(wave_disk.subprocess, "run") as java:
            java.return_value = Mock(returncode=0, stdout=b"WAVE_DISK_OK 4 3\n")
            data = wave_disk.check(self.root, "trial", 4)
            self.assertEqual((data["storedInBackup"], data["returnedInBackup"]), (3, 1))
            for code, result in ((0, b""), (0, b"WAVE_DISK_OK 4 5\n"), (0, b"WAVE_DISK_OK 3 0\n"),
                                 (0, b"WAVE_DISK_OK 4 1\n" * 2), (70, b"WAVE_DISK_OK 4 4\n")):
                java.return_value = Mock(returncode=code, stdout=result)
                self.assertRaises(report.Invalid, wave_disk.check, self.root, "trial", 4)

    def test_copy_matches_both_player_generations_and_real_controls(self):
        data = json.loads((Path(__file__).resolve().parents[1] / "docs/evidence/wave-disk.json").read_text("utf8"))
        self.assertTrue(data["beforeStopRejected"] and data["disk"]["originalUnchanged"])
        self.assertFalse(data["targetAccepted"] or data["linuxVerified"])
        self.assertEqual(data["builds"], 2)
        self.assertEqual(data["disk"]["libraries"], 105)
        self.assertEqual(set(data["disk"]["controls"]), {"owner", "hopper", "backups"})
        for control in data["disk"]["controls"].values():
            self.assertTrue(control["rejected"])
            self.assertEqual(control["exit"], 1)
        for mode, row in data["disk"]["sessions"].items():
            self.assertEqual((row["mainFiles"], row["returnedInMain"], row["backups"]), (4, 4, 4))
            self.assertEqual(row["storedInBackup"] + row["returnedInBackup"], 4)
            self.assertEqual(row["storedInBackup"], 4 if mode == "load" else 0)
            self.assertEqual((row["left"], row["right"]), ([5, 6, 7, 8], [0] * 4))
            self.assertEqual(row["run"], data["sessions"][mode]["run"])
        self.assertEqual(data["disk"]["sessions"]["load"]["world"], data["copy"]["sha256"])
