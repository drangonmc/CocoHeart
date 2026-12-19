"""四地试验不接受少一处、重复地区、错序计时或只看总量的结果。"""
import json
from pathlib import Path
import unittest

import base_plan
import bases_trial
import machine_reference


class BasesTest(unittest.TestCase):
    def test_plan_is_distinct_per_site_and_lane(self):
        self.assertEqual([sum(machine_reference.expected(base_plan.plan(i, stage)) for i in range(4))
                          for stage in base_plan.STAGES], [1632, 2416, 1600])
        for site in range(4):
            tasks = base_plan.plan(site, "verify")
            self.assertEqual(list(tasks), [0, 30])
            self.assertEqual(tasks[0], tasks[30])
            self.assertTrue(all(action in ("slot", "empty", "block") for action, _, _ in tasks[0]))
            for lane, offset in enumerate((14, 30)):
                self.assertIn(("slot", f"{base_plan.start(site) + offset} 78 1544",
                               f"0 diamond {11 + site + lane}"), tasks[0])
        self.assertRaises(ValueError, base_plan.plan, 4, "build")
        self.assertRaises(ValueError, base_plan.plan, 0, "unknown")

    def test_only_wrong_expectation_changes(self):
        self.assertNotEqual(base_plan.signature(), base_plan.signature(expect_extra=True))
        changes = []
        for stage in base_plan.STAGES:
            for i in range(4):
                before = base_plan.as_text(i, stage).splitlines()
                after = base_plan.as_text(i, stage, expect_extra=True).splitlines()
                self.assertEqual(len(before), len(after))
                changes.extend((stage, i, a, b) for a, b in zip(before, after) if a != b)
        self.assertEqual(changes, [("verify", 2, b"0 slot 4638 75 1552 0 green_dye 2",
                                   b"0 slot 4638 75 1552 0 green_dye 3")])

    def test_require_complete_simultaneous_regions(self):
        rows = [f"BASE_RESULT {i} region={7+i} warm=40 ticks=30 checks=400 diff=0 first={10+i} last=100"
                " median=6 p95=7 p99=8 max=9 over=0" for i in range(4)]
        valid = "\n".join(rows + ["BASE_DONE verify"])
        self.assertTrue(bases_trial.inspect(valid, "verify")["passed"])
        for text in (valid.replace("region=7", "region=8"), valid.replace("first=10 last=100", "first=10 last=12"),
                     valid.replace("ticks=30", "ticks=29"), valid.replace("p95=7", "p95=9"),
                     valid.replace("checks=400", "checks=399"), valid.replace("BASE_DONE", "NO"),
                     valid.replace(rows[0], ""), valid + "\n" + rows[2]):
            self.assertRaises(ValueError, bases_trial.inspect, text, "verify")
        for text in (valid.replace("diff=0", "diff=1", 1), "BASE_DIFF 2 wrong slot\n" + valid):
            self.assertFalse(bases_trial.inspect(text, "verify")["passed"])

    def test_archived_controls_and_two_reopens(self):
        record = json.loads((Path(__file__).resolve().parents[1] / "docs/evidence/four-bases.json").read_text("utf8"))
        self.assertFalse(record["targetAccepted"])
        self.assertEqual(record["vanilla"]["plan"], base_plan.signature())
        for pair in (record["firstPass"], record["withPercentiles"]):
            self.assertEqual({r["brand"] for r in pair}, {"CocoHeart", "Folia"})
            for stage in base_plan.STAGES:
                self.assertEqual(pair[0]["phases"][stage]["plugin"], pair[1]["phases"][stage]["plugin"])
                reference = record["vanilla"]["phases"][stage]
                self.assertTrue(reference["passed"])
                for trial in pair:
                    self.assertEqual(trial["plan"], record["vanilla"]["plan"])
                    if trial["brand"] == "CocoHeart":
                        self.assertEqual(trial["program"], record["program"])
                    phase = trial["phases"][stage]
                    self.assertTrue(phase["passed"] and phase["overlapMs"] > 0)
                    self.assertEqual(len({row["region"] for row in phase["sites"]}), 4)
                    self.assertEqual([r["checks"] for r in phase["sites"]], reference["checked"])
                    self.assertEqual([r["differences"] for r in phase["sites"]], [0] * 4)
        bad = record["negativeControl"]
        self.assertFalse(bad["passed"])
        self.assertEqual(bad["failedPhase"], "verify")
        self.assertEqual(bad["plan"], base_plan.signature(expect_extra=True))
        self.assertEqual(bad["phases"]["verify"]["firstMismatches"], ["2 0 slot 4638 75 1552 0 green_dye 3"])

    def test_batch_fuel_changes_only_the_fuel_slot(self):
        self.assertNotEqual(base_plan.signature(), base_plan.signature(batch_fuel=True))
        for stage in base_plan.STAGES:
            for site in range(4):
                def split(batch):
                    plans = base_plan.plan(site, stage, batch_fuel=batch)
                    fuel, rest = [], []
                    for tick, actions in plans.items():
                        for action, pos, text in actions:
                            if action == "seed" and pos.endswith(" 77 1552"):
                                fuel.append((tick, pos, text))
                            else:
                                rest.append((tick, action, pos, text))
                    return fuel, rest
                old, check = split(False)
                batch, repeated = split(True)
                self.assertEqual(check, repeated)
                slots = [f"{base_plan.start(site) + x} 77 1552" for x in (14, 30)]
                self.assertEqual(old, [(0, p, "1 coal") for p in slots] if stage == "build" else [])
                self.assertEqual(batch, [(20, p, "1 oak_planks") for p in slots] if stage != "verify" else [])

    def test_cold_furnace_control_preserves_the_unfinished_input(self):
        path = Path(__file__).resolve().parents[1] / "docs/evidence/base-fuel.json"
        proof = json.loads(path.read_text("utf8"))
        self.assertFalse(proof["failed"]["passed"])
        self.assertEqual(proof["failed"]["phase"], "refill")
        self.assertEqual(len(proof["failed"]["differences"]), 16)
        self.assertEqual(proof["failed"]["checkFiles"]["furnaces"], proof["coldVanillaDisk"]["furnaces"])
        self.assertEqual(len(proof["oldVanilla"]), 2)
        for old in proof["oldVanilla"]:
            self.assertEqual(old["idleBuildTicks"], 1600)
            self.assertEqual(old["plan"], base_plan.signature())
            self.assertEqual(old["phases"]["refill"]["mismatchCount"], 16)
        current = proof["batchVanilla"]
        self.assertEqual(current["plan"], base_plan.signature(batch_fuel=True))
        self.assertEqual(current["idleBuildTicks"], 1600)
        self.assertTrue(all(p["passed"] for p in current["phases"].values()))
        for key, burn, raw in (("coldVanillaDisk", 1600, 1), ("shorterWait", 1600, 0), ("batchVanillaDisk", 300, 0)):
            rows = proof[key]["furnaces"]
            self.assertEqual([(r["site"], r["lane"]) for r in rows], [(i, j) for i in range(4) for j in range(2)])
            for row in rows:
                self.assertEqual([row[k] for k in ("burnDuration", "remaining", "cooking", "cactus", "greenDye")],
                                 [burn, 0, 0, raw, 2 - raw])
