"""乘客交接要求双方各有已确认的交易状态。选错样本时不得开服。"""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import item_trial
import legacy_trial
import reference
import rider_boundary_trial


class RiderFixtureTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        work = Path(temporary.name)
        patched = patch.object(reference, "WORK", work)
        patched.start()
        self.addCleanup(patched.stop)
        self.root = work / "mixed-trade-fixture"
        self.home = self.root / "test"
        self.world = self.home / "cocoheart_trial_trade"
        self.proofs = []
        files = [self.home / name for name in ("buyerBefore.copy", "buyerAfter.copy", "sellerBefore.copy",
                                               "trial.sqlite", "trial.sqlite.checkpoint", "plugins/world-check.jar")]
        for name in legacy_trial.ACTORS:
            ident = str(item_trial.profile(name))
            self.proofs.append(self.world / "cocoheart-trade-checks" / (ident + ".nbt"))
            files.append(self.world / "players/data" / (ident + ".dat"))
        for f in files + self.proofs:
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_bytes(b"sample")
        self.data = dict(program="test", emptyJournal=True, runs={"again": {"status": "already"}})
        self.report = self.root / "report.json"
        self.report.write_text(json.dumps(self.data), "utf8")

    def test_complete_after_reopen(self):
        (self.home / "empty-allowed.txt").touch()
        self.assertEqual(rider_boundary_trial.fixture(self.root, "test"), self.root.resolve())
        with self.assertRaises(ValueError):
            rider_boundary_trial.fixture(self.root, "older")

    def test_payment_report_fails_before_copy_or_launch(self):
        self.report.write_text(json.dumps(dict(program="test", cut="payment", events=[])), "utf8")
        with self.assertRaisesRegex(ValueError, "mixed_trade_trial"):
            rider_boundary_trial.fixture(self.root, "test")

    def test_each_proof_and_reopen_are_required(self):
        for proof in self.proofs:
            proof.write_bytes(b"")
            with self.assertRaises(ValueError):
                rider_boundary_trial.fixture(self.root, "test")
            proof.write_bytes(b"restored")
        self.data["runs"] = {}
        self.report.write_text(json.dumps(self.data), "utf8")
        with self.assertRaises(ValueError):
            rider_boundary_trial.fixture(self.root, "test")

    def test_reject_nested_link(self):
        other = self.root / "outside"
        other.mkdir()
        try:
            (self.home / "borrowed").symlink_to(other, target_is_directory=True)
        except OSError:
            self.skipTest("本账号不允许创建测试链接")
        with self.assertRaises(ValueError):
            rider_boundary_trial.fixture(self.root, "test")


if __name__ == "__main__":
    unittest.main()
