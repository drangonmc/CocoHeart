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

    def test_shelves_release_and_intermediate_records(self):
        root = Path(__file__).resolve().parents[1] / "docs/evidence"
        current = json.loads((root / "shelves-build.json").read_text("utf8"))
        self.assertEqual(set(current["evidence"]), {"build-replay", "shelves", "restore-targets",
                                                   "pending-deposits", "startup-refusal", "peak-capacity"})
        for name, expected in current["evidence"].items():
            self.assertEqual(hashlib.sha256((root / (name + ".json")).read_bytes()).hexdigest(), expected, name)
        for sample in ("shelf", "full", "startup", "topics"):
            self.assertEqual(current["program"], current[sample]["program"], sample)
        self.assertFalse(current["targetAccepted"])
        self.assertEqual(current["targetPlayers"], 200)

    def test_import_build_and_archives(self):
        root = Path(__file__).resolve().parents[1] / "docs/evidence"
        release = json.loads((root / "import-build.json").read_text("utf8"))
        self.assertEqual(set(release["evidence"]), {"legacy-world-import", "import-cut", "import-plan",
                                                   "local-diagnosis", "delivery-diagnosis"})
        for name, expected in release["evidence"].items():
            self.assertEqual(hashlib.sha256((root / (name + ".json")).read_bytes()).hexdigest(), expected, name)
        diagnostic = json.loads((root / "delivery-diagnosis.json").read_text("utf8"))
        self.assertEqual(diagnostic["program"], release["program"])
        migration = release["migration"]
        self.assertEqual(migration["program"], release["program"])
        self.assertEqual(migration["again"]["imports"], 0)
        self.assertEqual(migration["first"], migration["second"])
        self.assertEqual(sum(info["extras"] for info in migration["first"].values()), 10)
        for label in ["seed", "migrate", "again"]:
            self.assertEqual(migration[label]["barrels"], [["NETHER", "2", "17"], ["THE_END", "21", "29"]])
        for key in ["conflict", "interrupted"]:
            self.assertEqual(migration["refusals"][key]["code"], 70)
            self.assertFalse(migration["refusals"][key]["saved"])

    def test_metadata_and_capacity_sources(self):
        root = Path(__file__).resolve().parents[1] / "docs/evidence"
        release = json.loads((root / "metadata-build.json").read_text("utf8"))
        self.assertEqual(set(release["evidence"]), {"import-metadata", "peak-linux-195", "peak-readers", "metadata-diagnosis"})
        for name, expected in release["evidence"].items():
            self.assertEqual(hashlib.sha256((root / (name + ".json")).read_bytes()).hexdigest(), expected, name)
        imported = json.loads((root / "import-metadata.json").read_text("utf8"))
        self.assertEqual(imported["program"], release["program"])
        for k in ("checked", "extra", "custom"):
            self.assertEqual(imported[k]["program"], release["program"])
        cases = {**imported["checked"]["cases"], **imported["extra"]["cases"]}
        self.assertEqual(set(cases), {"empty", "broken", "no-data", "truncated", "checksum", "newer", "fallback", "only-old"})
        for name, case in cases.items():
            self.assertTrue(case["originalMatches"])
            if name not in ("fallback", "only-old"):
                self.assertFalse(case["targetExists"] or case["pending"] or case["archives"])
                self.assertTrue(case["planBlocked"])
                self.assertEqual(case["boot"]["code"], 70)
            else:
                self.assertEqual(case["boot"]["code"], 0)
                self.assertEqual(case["boot"]["finished"], 2)
        cloud = json.loads((root / "peak-linux-195.json").read_text("utf8"))
        self.assertFalse(cloud["targetAccepted"])
        self.assertFalse(cloud["rawCloudLogsAvailable"])
        self.assertEqual(len(cloud["cases"]), 8)
        self.assertEqual([(r["players"], r["sites"], r["timeoutCount"]) for r in cloud["cases"]
                          if not r["readPassed"]], [(200, 1, 2)])

    def test_travel_build_and_longrun(self):
        root = Path(__file__).resolve().parents[1] / "docs/evidence"
        build = json.loads((root / "travel-build.json").read_text("utf8"))
        self.assertEqual(len(build["evidence"]), 12)
        for name, expected in build["evidence"].items():
            raw = (root / (name + ".json")).read_bytes()
            self.assertEqual(hashlib.sha256(raw).hexdigest(), expected, name)
            if name.startswith("travel-") or name in ("player-teleport", "confirmed-spawn", "rider-fixture"):
                self.assertEqual(json.loads(raw)["program"], build["program"], name)
        self.assertFalse(build["targetAccepted"])
        record = json.loads((root / "travel-recording.json").read_text("utf8"))
        self.assertFalse(record["targetAccepted"])
        self.assertFalse(record["linuxVerified"])
        self.assertEqual(record["syntheticReplay"]["realGameSeconds"], 0)
        self.assertEqual([r["wrapper"] for r in record["sessions"]], [0, 0, 3, 0])
        self.assertEqual([r["selectedEvents"]["teleports"] for r in record["sessions"]], [3, 2, 2, 0])
        trial = json.loads((root / "player-teleport.json").read_text("utf8"))
        self.assertEqual(len(trial["windows"]), 8)
        for key in ("official", "previous", "current"):
            live = trial[key]["phases"]["live"]["cases"]
            self.assertEqual(len(live), 14)
            self.assertTrue(all(row["atExpected"] for row in live.values()))
            for name in ("cancel-local", "cancel-far", "cancel-world", "cancel-async"):
                self.assertEqual(live[name]["events"], 1 if key == "current" else 0)
                self.assertEqual(live[name]["accepted"], key != "current")
