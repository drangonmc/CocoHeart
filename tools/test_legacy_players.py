"""核对实际由 26.2 存储器生成的角色档与普通角色两次回执，不使用私人档案。"""
import json
from pathlib import Path
import tempfile
import unittest

import legacy_player_trial as trial


class LegacyPlayersTest(unittest.TestCase):
    def test_fixtures_are_copied_without_touching_the_old_players(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            origin = root / "seed"
            trial.files(origin).mkdir(parents=True)
            for who in trial.PLAYERS:
                f = trial.player(origin, who)
                f.write_bytes(who.encode())
                f.with_name(f.name + "_old").write_bytes(b"old")
            before = trial.calendar.inventory(origin / trial.WORLD)
            trial.restore_copy(origin, root / "copy", {"CocoSatchel"})
            self.assertEqual(before, trial.calendar.inventory(origin / trial.WORLD))
            self.assertEqual(len(list(trial.files(root / "copy").iterdir())), 4)
            self.assertFalse(trial.player(root / "copy", "CocoSatchel").exists())

    def test_protection_and_rejoining_have_distinct_receipts(self):
        evidence = Path(__file__).resolve().parents[1] / "docs/evidence"
        data = json.loads((evidence / "legacy-players.json").read_text("utf8"))
        protection = json.loads((evidence / "legacy-content.json").read_text("utf8"))
        self.assertEqual(data["program"], protection["program"])
        self.assertTrue(data["passed"] and data["sourceIntact"])
        self.assertFalse(data["targetAccepted"])
        self.assertEqual(data["oldConnections"], 0)
        self.assertEqual(len(set(data["players"])), 3)
        self.assertEqual(data["players"], data["restored"])
        self.assertEqual(data["actors"], [[7, 19], [11, 13], [17, 23]])
        stages = data["stages"]
        for label in ("create", "read", "rollback"):
            self.assertEqual(stages[label]["reports"], 3)
            self.assertEqual(stages[label]["exitCode"], 0)
        for i, label in enumerate(("inventory", "ender")):
            self.assertEqual(stages[label]["player"], data["players"][i])
            self.assertEqual(stages[label]["exitCode"], 70)
            self.assertTrue(stages[label]["unchanged"] and stages[label]["missing"] and stages[label]["stopped"])
            self.assertFalse(stages[label]["started"] or stages[label]["saved"])
        for label in ("join", "again"):
            self.assertTrue(stages[label]["saved"])
            self.assertEqual(stages[label]["players"], 1)
            self.assertEqual(stages[label]["inventory"], [7, 17])
            self.assertEqual(stages[label]["ender"], [17, 23])

    def test_pocket_storage_and_custom_data_control(self):
        evidence = Path(__file__).resolve().parents[1] / "docs/evidence"
        record = json.loads((evidence / "legacy-pockets.json").read_text("utf8"))
        self.assertFalse(record["targetAccepted"])
        runs = record["runs"]
        self.assertEqual(runs["direct"]["probeDigests"], runs["nested"]["probeDigests"])
        for mode, names in (("nested", trial.PACKED), ("direct", trial.DIRECT)):
            data = runs[mode]
            self.assertTrue(data["passed"] and data["sourceIntact"])
            self.assertEqual(data["program"], record["program"])
            self.assertEqual(data["players"], data["restored"])
            self.assertEqual(len(set(data["players"])), len(names) + 1)
            for index, key in enumerate(names):
                denied = data["stages"][key]
                self.assertEqual(denied["player"], data["players"][index])
                self.assertTrue(denied["unchanged"] and denied["missing"] and denied["stopped"])
                self.assertEqual(denied["exitCode"], 70)
                self.assertFalse(denied["started"] or denied["saved"])
            for label in ("join", "again"):
                self.assertTrue(data["stages"][label]["saved"])
        nested = runs["nested"]["fields"]
        self.assertEqual({k for k, row in nested.items() if row["explicitCount"]}, {"offhand", "note"})
        self.assertEqual(set(nested), set(trial.PACKED) | {"note"})
