import io
import unittest
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

import launcher


class StableArchive(unittest.TestCase):
    def build(self, reverse=False):
        source, output = io.BytesIO(), io.BytesIO()
        entries = ["META-INF/MANIFEST.MF", "dir/", "dir/玩家.class"]
        with ZipFile(source, "x") as archive:
            for name in reversed(entries) if reverse else entries:
                entry = ZipInfo(name, (2026 if reverse else 2025, 7, 2, 3, 4, 6))
                entry.extra = b"\x55\x54\x05\x00\x01" + (b"\x01"*4 if reverse else b"\x02"*4)
                entry.compress_type = ZIP_DEFLATED
                archive.writestr(entry, b"Main-Class: io.papermc.paperclip.Main\r\n" if name.endswith(".MF")
                                 else b"" if name.endswith("/") else b"unchanged")
        with ZipFile(source) as original, ZipFile(output, "x") as assembled:
            launcher.copy_paperclip(original, assembled)
        with ZipFile(output) as archive:
            self.assertEqual(archive.namelist(), entries)
            self.assertIsNone(archive.testzip())
            self.assertEqual(archive.read(entries[2]), b"unchanged")
            self.assertTrue(archive.getinfo("dir/").is_dir())
            self.assertIn(b"cn.hotcoco.cocoheart.launch.Launcher", archive.read(entries[0]))
        return output.getvalue()

    def test_archive_ignores_input_order_and_times(self):
        self.assertEqual(self.build(), self.build(True))
