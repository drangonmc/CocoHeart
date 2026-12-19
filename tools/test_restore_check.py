"""只核验独立目录，不把清单创建当作验收。"""
import os
from pathlib import Path
import shutil
import sqlite3
from contextlib import closing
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

    def test_reject_mixed_ledger_before_manifest(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            folder = root / "closed"
            folder.mkdir()
            file = root / "manifest.json"
            name = "交易 #1.sqlite"
            proof = folder / (name + ".checkpoint")
            for target, rev in [(folder / name, "2" * 32), (proof, "1" * 32)]:
                with closing(sqlite3.connect(target)) as db:
                    db.execute("CREATE TABLE ledger_checkpoint (slot INTEGER PRIMARY KEY, revision TEXT)")
                    db.execute("INSERT INTO ledger_checkpoint VALUES(1, ?)", (rev,))
                    db.commit()
            first = proof.read_bytes()
            with self.assertRaisesRegex(ValueError, "版本"):
                inspect(folder, file, True, [name])
            self.assertEqual(proof.read_bytes(), first)
            self.assertFalse(file.exists())
            with closing(sqlite3.connect(proof)) as db:
                db.execute("UPDATE ledger_checkpoint SET revision=?", ("2" * 32,))
                db.commit()
            residue = folder / (name + "-journal")
            residue.touch()
            with self.assertRaisesRegex(ValueError, "日志"):
                inspect(folder, file, True, [name])
            residue.unlink()
            self.assertRaises(ValueError, inspect, folder, file, True, ["../other"])
            self.assertEqual(inspect(folder, file, True, [name]), 2)
            self.assertEqual(inspect(folder, file), 2)
            proof.unlink()
            with self.assertRaisesRegex(ValueError, "交易"):
                inspect(folder, file)
            self.assertFalse(proof.exists())

    def test_clean_wal_and_orphan_master_log_cannot_establish_trust(self):
        with TemporaryDirectory() as d:
            root = Path(d)
            frozen = root / "closed"
            frozen.mkdir()
            book = frozen / "store.sqlite"
            proof = frozen / "store.sqlite.checkpoint"
            for path in (book, proof):
                with closing(sqlite3.connect(path)) as db:
                    db.execute("CREATE TABLE ledger_checkpoint (slot INTEGER PRIMARY KEY, revision TEXT)")
                    db.execute("INSERT INTO ledger_checkpoint VALUES(1, ?)", ("a" * 32,))
                    db.commit()
            for path in (book, proof):
                with self.subTest(path=path.name, case="no live WAL files"):
                    with closing(sqlite3.connect(path)) as db:
                        self.assertEqual(db.execute("PRAGMA journal_mode=WAL").fetchone(), ("wal",))
                    self.assertEqual(set(frozen.iterdir()), {book, proof})
                    before = path.read_bytes()
                    manifest = root / (path.name + ".wal.json")
                    with self.assertRaisesRegex(ValueError, "WAL"):
                        inspect(frozen, manifest, True, [book.name])
                    self.assertEqual(before, path.read_bytes())
                    self.assertFalse(manifest.exists())
                    self.assertEqual(set(frozen.iterdir()), {book, proof})
                with closing(sqlite3.connect(path)) as db:
                    db.execute("PRAGMA journal_mode=DELETE")
                with self.subTest(path=path.name, case="master journal"):
                    log = frozen / (path.name + "-mj00000001")
                    log.write_bytes(b"interrupted")
                    manifest = root / (path.name + ".master.json")
                    with self.assertRaisesRegex(ValueError, "日志"):
                        inspect(frozen, manifest, True, [book.name])
                    self.assertEqual(log.read_bytes(), b"interrupted")
                    self.assertFalse(manifest.exists())
                if log.exists():
                    log.unlink()
            (frozen / "other.sqlite-mj00000001").touch()
            self.assertEqual(inspect(frozen, root / "clean.json", True, [book.name]), 3)
