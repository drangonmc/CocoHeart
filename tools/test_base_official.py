"""切换官方对照时，不采纳另一种核心的保存完成信号，也不变更其他设置。"""
import json
from pathlib import Path
import unittest

import base_official
import longrun


class OfficialTest(unittest.TestCase):
    def test_only_control_has_a_spare_slot_and_folia_log_format(self):
        src = Path(longrun.__file__).read_bytes()
        self.assertEqual(base_official.adapt_launcher(src, official=False, limit=200), src)
        spare = base_official.adapt_launcher(src, official=False, limit=201)
        self.assertEqual(spare.replace(b'"max-players": "201"', b'"max-players": "200"'), src)
        for limit in (200, 201):
            expected = base_official.adapt_launcher(src, official=True, limit=limit)
            self.assertIn(b'elif message == b"[RegionShutdownThread] Saved all worlds":', expected)
            self.assertNotIn(b'elif message == b"Saved all worlds":', expected)
            self.assertIn(b"folia-26.3-31.jar", expected)
            self.assertIn(f'"max-players": "{limit}"'.encode("ascii"), expected)
            self.assertEqual(len(expected.splitlines()), len(src.splitlines()))

    def test_unreviewed_launcher_does_not_match(self):
        src = Path(longrun.__file__).read_bytes()
        for wrong in (src + src, src.replace(b"Saved all worlds", b"New marker"),
                      src.replace(b"max-players", b"max-online"), src.replace(b"CORE =", b"JAR =")):
            self.assertRaises(ValueError, base_official.adapt_launcher, wrong, official=True, limit=200)

    def test_full_failure_and_spare_slot_are_separate(self):
        root = Path(__file__).resolve().parents[1] / "docs/evidence"
        record = json.loads((root / "base-controls.json").read_text("utf8"))
        candidate = json.loads((root / "base-drill.json").read_text("utf8"))
        for field in ("program", "plugin", "plan"):
            self.assertEqual(record[field], candidate[field])
        for trial in (record["firstOfficial"][0], record["fullRecheck"]):
            self.assertEqual((trial["players"], trial["playerLimit"]), (200, 200))
            self.assertFalse(trial["passed"])
            self.assertGreater(trial["clientFull"], 0)
            first = trial["phases"]["build"]
            self.assertEqual([first[k] for k in ("joined", "completeRoster", "windows")], [198, 0, 0])
        self.assertEqual(record["fullRecheck"]["phases"]["build"]["consoleSaved"], 1)
        old = record["firstOfficial"][1]["phases"]["build"]
        self.assertEqual((old["originalSaveLine"], old["consoleSaved"]), (1, 0))
        self.assertEqual(record["half"]["players"], 100)
        self.assertTrue(record["half"]["passed"])
        self.assertEqual({r["brand"] for r in record["admissionSpare"]}, {"CocoHeart", "Folia"})
        for trial in record["admissionSpare"]:
            self.assertEqual((trial["players"], trial["playerLimit"]), (200, 201))
            self.assertEqual(trial["clientFull"], 0)
            self.assertTrue(trial["passed"])
            self.assertEqual([row["clicks"] for row in trial["phases"].values()], [200, 200, 0])
            for row in trial["phases"].values():
                self.assertEqual(row["playerFiles"], 200)
                self.assertEqual(row["gameExit"], 0)
                self.assertEqual(row["beats"], row["replies"])
