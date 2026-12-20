"""原版五次开服使用同一份世界。复核计划、物品来源和每地实测结果。"""
import json
from pathlib import Path
import unittest

import machine_reference
import reference
import wave_plan


class WavePlanTest(unittest.TestCase):
    def test_reference_and_four_sites_share_the_same_operations(self):
        data = json.loads((Path(__file__).resolve().parents[1] / "docs/evidence/wave-reference.json").read_text("utf8"))
        self.assertEqual(data["plan"], wave_plan.signature())
        self.assertEqual(data["program"], reference.BASE["mojang"]["serverSha256"])
        self.assertTrue(data["testWorld"])
        self.assertFalse(data["targetAccepted"] or data["sameProcess"])
        self.assertEqual(list(data["phases"]), ["1-build", "2-refill", "3-store", "4-refill", "5-verify"])
        total = 0
        for label, row in data["phases"].items():
            self.assertTrue(row["passed"])
            self.assertEqual(row["markers"], [1] * 4)
            self.assertEqual(row["mismatchCount"], 0)
            self.assertEqual(row["firstMismatches"], [])
            stage = label.split("-")[1]
            self.assertEqual(len(row["checked"]), 4)
            for site, checks in enumerate(row["checked"]):
                steps = wave_plan.plan(site, stage)
                self.assertEqual(checks, machine_reference.expected(steps))
                self.assertEqual(checks, 30 if stage == "verify" else 135)
                self.assertEqual(max(steps), 40 if stage == "verify" else 240)
                total += checks
        self.assertEqual(total, data["total"])
        self.assertEqual(total, 2280)

    def test_no_material_replacement_or_duplicate_mechanism_after_build(self):
        for site in range(4):
            left = 1536 * (site + 1) + 15
            self.assertEqual((left % 16, (left+1) % 16), (15, 0))
            seed = [item for group in wave_plan.plan(site, "build").values() for item in group if item[0] == "seed"]
            self.assertEqual(seed, [("seed", f"{left} 78 1544", f"0 diamond {site+5}")])
            for stage in ("refill", "store", "verify"):
                plan = wave_plan.plan(site, stage)
                for operations in plan.values():
                    for kind, pos, value in operations:
                        self.assertNotEqual(kind, "seed")
                        if kind == "put":
                            self.assertNotEqual(stage, "verify")
                            self.assertIn(value, ("redstone_block", "air"))
        self.assertRaises(ValueError, wave_plan.plan, 4, "build")
        self.assertRaises(ValueError, wave_plan.plan, 0, "unknown")
