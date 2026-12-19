"""保留真实的 26.2 反例、候选拒启和原版物品对照。"""
import json
from pathlib import Path
import unittest


class LegacyEvidence(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = Path(__file__).resolve().parents[1] / "docs/evidence/legacy-content.json"
        cls.results = json.loads(path.read_text("utf8"))

    def test_normal_exit_is_not_evidence_of_a_readable_calendar(self):
        record = self.results
        self.assertFalse(record["targetAccepted"])
        past = record["before"]
        self.assertFalse(past["passed"])
        self.assertTrue(past["sourceIntact"])
        self.assertEqual(past["disk"]["seed"]["values"], [10, 10, 7, 23, 0, 4903])
        for branch in ("official", "candidate"):
            for stage in ("read", "again"):
                row = past["phase"][branch + "-" + stage]
                self.assertEqual(row["exit"], 0)
                self.assertTrue(row["ready"] and row["saved"])
            self.assertEqual(past["disk"][branch]["values"], [0, 0, 0, 23, 0, 5023])
        self.assertEqual(past["disk"]["rollback"]["values"], past["disk"]["seed"]["values"])

    def test_block_and_barrel_must_both_stop_before_conversion(self):
        for scenario, cells in (("item", 0), ("placed", 10)):
            row = self.results["guarded"][scenario]
            self.assertEqual(row["program"], self.results["program"])
            self.assertTrue(row["passed"] and row["sourceIntact"])
            denied = row["tests"]["candidate"]
            self.assertEqual(denied["code"], 70)
            self.assertFalse(denied["ready"] or denied["saved"] or denied["observations"])
            self.assertTrue(denied["unchanged"] and denied["missing"] and denied["diagnosed"])
            disk = row["disk"]
            self.assertEqual(disk["candidate"], disk["original"])
            self.assertEqual(disk["official"]["values"], [0, 0, 0, 23, 0, 5023])
            for name in ("original", "rollback"):
                self.assertEqual(disk[name]["values"], [cells, cells, 7, 23, 0, 4903])

    def test_old_and_new_palette_formats(self):
        r = self.results
        self.assertEqual(r["order"]["touched"], ["save-world.patch"])
        self.assertEqual(r["storageChecks"], 60)
        self.assertEqual(r["apiIdentical"], 2435)
        wrong = r["misreadPalette"]
        self.assertEqual(wrong["block"], "minecraft:weeping_vines")
        for old in wrong["controlFailures"]:
            replay = r["corrected"]["replayed"][old["case"]]
            self.assertEqual(old["region"], replay["originalNether"])
            self.assertTrue(replay["oldFilesIntact"])
            self.assertEqual(replay["migrate"]["finished"], 2)
            self.assertEqual(replay["again"]["imports"], 0)
            for phase in ("migrate", "again"):
                self.assertEqual(replay[phase]["barrels"], [["NETHER", "2", "17"], ["THE_END", "21", "29"]])
        for stopped in r["corrected"]["stopped"].values():
            self.assertTrue(stopped["unchanged"] and stopped["recognizedContentStop"] and stopped["reasonMatched"])
            self.assertFalse(stopped["ready"] or stopped["marker"] or stopped["target"] or stopped["archives"])

    def test_unusual_directories_and_player_files(self):
        r = self.results
        self.assertNotEqual(r["earlierCandidate"]["program"], r["program"])
        self.assertEqual(r["edgeCases"]["program"], r["program"])
        self.assertEqual(r["additional"]["program"], r["program"])
        cases = {**r["edgeCases"]["tests"], **r["additional"]["tests"]}
        self.assertEqual(len(cases), 14)
        for key, trial in cases.items():
            if key in ("plain", "empty-main"):
                self.assertEqual(trial["exit"], 0)
                self.assertTrue(trial["saved"])
            else:
                self.assertEqual((trial["exit"], trial["changedFiles"], trial["diagnostic"]), (70, 0, 3))
                self.assertTrue(trial["hidden"] and trial["classified"])
        for key in ("mixed", "missing-main", "nested-region", "nested-entities"):
            self.assertTrue(r["earlierCandidate"]["tests"][key]["ready"])
            self.assertFalse(cases[key]["ready"])
