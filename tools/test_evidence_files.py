"""发布记录必须能直接用仓库中的文件复核，不能使用提交前的 Windows 换行指纹。"""
from pathlib import Path
import hashlib
import json
import unittest


class PublishedEvidence(unittest.TestCase):
    def test_matched_restore_files(self):
        root = Path(__file__).resolve().parents[1] / "docs/evidence"
        release = json.loads((root / "matched-build.json").read_text("utf8"))
        self.assertEqual(set(release["evidence"]), {"restore-guards", "paired-ledger", "exit-windows",
                                                   "lamp-readiness", "restore-mix", "flight-surfaces"})
        for name, expected in release["evidence"].items():
            with self.subTest(name=name):
                raw = (root / (name + ".json")).read_bytes()
                self.assertEqual(hashlib.sha256(raw).hexdigest(), expected)
                self.assertEqual(json.loads(raw)["program"], release["program"])
