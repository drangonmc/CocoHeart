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

    def test_cargo_riders_both_reopens_and_retained_failures(self):
        evidence = Path(__file__).resolve().parents[1] / "docs/evidence/cargo-riders.json"
        proof = json.loads(evidence.read_text("utf8"))
        self.assertFalse(proof["targetAccepted"])
        old = {v["case"]: v for v in proof["older"]}
        self.assertEqual(old["source"]["gameBothReopens"]["diamonds"], 0)
        self.assertEqual(old["target"]["gameBothReopens"]["diamonds"], 34)
        self.assertTrue(old["first-flight"]["originalProbePassed"])
        self.assertFalse(old["first-flight"]["accepted"])
        self.assertGreater(old["first-flight"]["duplicateWarnings"], 0)
        self.assertEqual(len(old["second-board"]["gameBothReopens"]["pigLocations"]), 2)
        self.assertEqual(old["third-leave"]["gameBothReopens"]["pigLocations"], [])
        samples = {v["case"]: v for v in proof["current"]}
        expected = {"source", "target", "flight", "shutdown", "cross", "local"}
        expected.update(prefix + "-" + mode for prefix in ("board", "leave") for mode in ("source", "target", "flight"))
        expected.update(prefix + "-" + mode for prefix in ("walk", "remove") for mode in ("source", "target"))
        self.assertEqual(set(samples), expected)
        self.assertEqual(len(proof["current"]), len(expected))
        self.assertEqual(proof["seating"]["beforeTicks"], [["overworld", "0", "boat"], ["overworld", "0", "loose"]])
        self.assertTrue(proof["seating"]["newBoardingEventMatchesOriginal"])
        self.assertEqual(proof["seating"]["afterTicks"], proof["seating"]["second"])
        self.assertEqual(proof["seating"]["recoveredPosition"], [[4.5, 8.5]])
        self.assertEqual(samples["leave-flight"]["recoveredPigPositions"], [[9.5, 11.5]])
        self.assertNotEqual(proof["beforeWorldTicks"]["previousSaved"], proof["beforeWorldTicks"]["previousRecovered"])
        for name, sample in samples.items():
            with self.subTest(name=name):
                self.assertEqual(sample["program"], proof["program"])
                self.assertTrue(sample["accepted"])
                self.assertEqual(sample["duplicateWarnings"], 0)
                self.assertEqual(len(sample["logs"]), 4)
                current = sample["gameBothReopens"]
                self.assertEqual((current["diamonds"], current["minecartEmeralds"]), (17, 23))
                self.assertEqual(len(current["boats"]), 1)
                expected_boat = "NORMAL/0" if name.endswith("flight") else (
                    "NORMAL/1" if name in ("cross", "local") else "THE_END/8")
                self.assertEqual(current["boats"], [expected_boat])
                if name.startswith("remove-"):
                    self.assertFalse(current["pigLocations"])
                elif name.startswith("walk-"):
                    self.assertEqual(current["pigLocations"], ["NORMAL/1/loose"])
                elif name.startswith("leave-"):
                    self.assertEqual(current["pigLocations"], ["NORMAL/0/loose"])
                else:
                    self.assertEqual(current["pigLocations"], [expected_boat + "/aboard"])
                    self.assertEqual(current["riderOnBoat"], 1)
                self.assertEqual(len(current["disk"]), 1 + len(current["pigLocations"]))
                self.assertEqual(sample["beforeTicks"], current["disk"])
                if name == "flight":
                    self.assertEqual(sample["diskBeforeRecovery"], [])
                if name == "target":
                    self.assertEqual(len(sample["diskBeforeRecovery"]), 4)

    def test_cargo_kit_and_counters(self):
        root = Path(__file__).resolve().parents[1] / "docs/evidence"
        build = json.loads((root / "cargo-build.json").read_text("utf8"))
        self.assertFalse(build["targetAccepted"])
        self.assertEqual(set(build["evidence"]), {
            "cargo-riders", "two-counters", "drift-pickup", "cargo-diagnosis", "cargo-recording",
            "cargo-database", "cargo-regression"})
        evidence = {}
        for name, digest in build["evidence"].items():
            raw = (root / (name + ".json")).read_bytes()
            self.assertEqual(hashlib.sha256(raw).hexdigest(), digest, name)
            evidence[name] = json.loads(raw)
            self.assertEqual(evidence[name]["program"], build["program"], name)
        self.assertEqual(build["order"]["byteDifferences"], 0)
        self.assertEqual([r["wrapper"] for r in evidence["cargo-recording"]["sessions"]], [0, 0, 3, 0])
        self.assertEqual(evidence["cargo-recording"]["earlyExit"]["phases"]["refused"]["exposedCode"], 70)
        self.assertEqual(len(evidence["drift-pickup"]["runs"]), 5)
        for data in evidence["two-counters"]["runs"].values():
            phases = data["phases"]
            self.assertEqual(list(phases), ["sell", "empty", "wrong", "claim", "recover", "again"])
            self.assertEqual([phases[k]["buyer"][0] for k in phases], ["PAID", "HOLD", "HOLD", "RECEIVED", "ALREADY", "ALREADY"])
            self.assertTrue(phases["claim"]["oldLoginRejected"] and phases["claim"]["interrupted"])
            self.assertEqual([r["mainReceiptRows"] for r in phases.values()], [2, 2, 2, 2, 3, 3])
            for row in phases.values():
                self.assertEqual(row["ledger"], {"paid": 1, "seller": 11250, "buyer": 8750, "intake": 0})
        pair = evidence["cargo-database"]["paired"]
        self.assertTrue(pair["swappedActorsRejected"])
        self.assertEqual(pair["amounts"], [12500, 8750, 8750])
        self.assertTrue(all(not item["enteredDelivery"] for item in pair["rejectedDatabases"].values()))

    def test_legacy_protection_release(self):
        folder = Path(__file__).resolve().parents[1] / "docs/evidence"
        build = json.loads((folder / "guard-build.json").read_text("utf8"))
        self.assertFalse(build["targetAccepted"])
        self.assertEqual(build["order"]["touched"], ["save-world.patch"])
        self.assertEqual(build["order"]["byteDifferences"], 0)
        self.assertEqual(len(build["evidence"]), 10)
        evidence = {}
        for name, expected in build["evidence"].items():
            data = (folder / (name + ".json")).read_bytes()
            self.assertEqual(hashlib.sha256(data).hexdigest(), expected, name)
            evidence[name] = json.loads(data)
            self.assertEqual(evidence[name]["program"], build["program"])
            self.assertFalse(evidence[name]["targetAccepted"])
        recorder = evidence["guard-recording"]
        self.assertEqual(recorder["finalKit"], build["recordingKit"])
        self.assertEqual(recorder["contentKit"], build["contentKit"])
        self.assertEqual(recorder["firstKit"], evidence["guard-drill"]["kitSha256"])
        self.assertEqual([s["wrapper"] for s in recorder["longrun"]], [0, 0, 3, 0])
        self.assertEqual(recorder["simulated"]["realGameSeconds"], 0)
        self.assertEqual(len(evidence["guard-diagnosis"]["replays"]), 8)
        self.assertEqual(len(evidence["guard-worlds"]["metadata"]["cases"]), 8)
        runs = evidence["guard-drill"]["runs"]
        self.assertEqual([r["players"] for r in runs], [4, 8, 50, 100, 200])
        self.assertEqual(sum(r["samples"] for t in runs for r in t["phases"].values()), 117)
        for run in runs:
            self.assertEqual(len(run["phases"]), 3)
            for name, phase in run["phases"].items():
                self.assertEqual(phase["playersChecked"], run["players"])
                self.assertEqual(phase["playerFiles"], run["players"])
                self.assertEqual(phase["clicks"], 0 if name == "verify" else run["players"])
                self.assertEqual(phase["replies"], phase["beats"])
                self.assertEqual(phase["process"]["exitCode"], 0)
                self.assertTrue(phase["machines"]["passed"])
        self.assertEqual([t["compressed"] for t in evidence["guard-routes"]["tests"]], [True, False])
        for row in evidence["guard-routes"]["tests"]:
            self.assertEqual(row["homes"], 4)
            self.assertEqual(len(row["samples"]), 8)
            for key in ("missing", "ahead", "front3", "serverMissing", "serverAhead"):
                self.assertEqual(row["totals"][key], 0)
        commerce = evidence["guard-commerce"]
        self.assertEqual(commerce["single"]["restored"]["files"], 219)
        self.assertEqual(commerce["paired"]["files"], 225)
        self.assertEqual(commerce["paired"]["amounts"], [12500, 8750, 8750])
        for backend in ("sqlite", "mysql-redis"):
            stages = commerce["counters"][backend]["phases"]
            self.assertEqual(len(stages), 6)
            self.assertTrue(stages["claim"]["interrupted"])
            self.assertEqual(stages["again"]["ledger"], dict(seller=11250, buyer=8750, paid=1, intake=0))
