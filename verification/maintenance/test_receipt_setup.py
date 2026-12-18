import sqlite3
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import receipt_setup


class ReceiptSetup(unittest.TestCase):
    def test_unusable_input_never_claims_the_final_name(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work) / "data"
            schema = Path(work) / "trial.sql"
            correct = Path(__file__).resolve().parents[2] / "extensions/receipts/src/main/resources/schema.sql"
            for sql in ["CREATE TABLE broken(", "CREATE TABLE cocoheart_receipts (space_id TEXT)"]:
                schema.write_text(sql, "utf8")
                with self.assertRaises((ValueError, sqlite3.Error)):
                    receipt_setup.initialize(folder, schema)
                self.assertEqual(list(folder.iterdir()), [])
            with patch("receipt_setup.os.link", side_effect=OSError("full")):
                with self.assertRaises(OSError):
                    receipt_setup.initialize(folder, correct)
            self.assertEqual(list(folder.iterdir()), [])
            path = receipt_setup.initialize(folder, correct)
            original = path.read_bytes()
            with self.assertRaises(FileExistsError):
                receipt_setup.initialize(folder, correct)
            self.assertEqual(path.read_bytes(), original)
            self.assertEqual(list(folder.iterdir()), [path])
