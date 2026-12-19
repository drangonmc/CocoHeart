"""四地压测不能拿缺人、错位点击、断档及旧退出单当作通过。"""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import base_drill as drill
import base_plan
import base_samples
import longrun_report
import machine_reference


def transcript(phase="build"):
    checks, ticks = base_samples.EXPECTED[phase]
    lines = [f"BASE_RESULT {i} region={i} warm=40 ticks={ticks} checks={checks} diff=0 first={100+i} last={800+i}"
             " median=4 p95=6 p99=7 max=8 over=0" for i in range(4)]
    lines += ["DRILL_ARRIVED 4", "DRILL_ALL 4", "DRILL_LEFT 4", "BASE_DONE " + phase]
    for i in range(4):
        if phase == "verify":
            lines.append(f"[CocoHeartBases] DRILL_OK {i} 0 0 150")
        else:
            lines.append(f"[CocoHeartBases] DRILL_MENU {i} 1 3")
            lines.append(f"[CocoHeartBases] DRILL_OK {i} 150 200 240")
    return "\n".join(lines)


class TestDrill(unittest.TestCase):
    def test_roster_slots_and_expected_ticks(self):
        self.assertEqual(drill.PHASES, base_plan.STAGES)
        for stage in drill.PHASES:
            for site in range(base_plan.SITES):
                plan = base_plan.plan(site, stage)
                self.assertEqual(base_samples.EXPECTED[stage], (machine_reference.expected(plan), max(plan)))
        for size in drill.COUNTS:
            self.assertEqual(len(set(drill.roster(size))), size)
        for size in (1, 3, 4.0, 51, 201):
            self.assertRaises(drill.Invalid, drill.roster, size)
        actor = Mock()
        drill.click(actor, 9, 3, "build")
        actor.send.assert_called_once_with(18, bytes([9, 3, 0, 56, 0, 1, 0, 0]))
        actor.reset_mock()
        drill.click(actor, 9, 3, "refill")
        actor.send.assert_called_once_with(18, bytes([9, 3, 0, 0, 0, 1, 0, 0]))
        self.assertRaises(drill.Invalid, drill.click, actor, 9, 3, "verify")

    def test_require_actor_actions_during_the_four_machine_windows(self):
        for phase in drill.PHASES:
            result = drill.inspect(transcript(phase), phase, 4)
            self.assertEqual(result["playersChecked"], 4)
            self.assertEqual(result["clicks"], 0 if phase == "verify" else 4)
        lines = transcript()
        for changed in (lines.replace("DRILL_OK 1", "DRILL_OK 2"), lines.replace("DRILL_MENU 1", "DRILL_MENU 2"),
                        lines.replace("DRILL_LEFT 4", "DRILL_LEFT 3"), lines + "\nDRILL_EARLY_LEAVE 3",
                        lines.replace("150 200 240", "102 200 240"), lines.replace("150 200 240", "150 200 801"),
                        lines.replace("150 200 240", "150 149 240"), lines.replace("diff=0", "diff=1"),
                        lines.replace("region=2", "region=3")):
            self.assertRaises(ValueError, drill.inspect, changed, "build", 4)
        self.assertRaises(ValueError, drill.inspect, transcript("verify") + "\n[CocoHeartBases] DRILL_MENU 0 1 5",
                          "verify", 4)

    def test_three_consecutive_full_samples_and_complete_exit(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            (folder / "begin.json").write_text('{"run":"test","pid":71}', "ascii")
            common = dict.fromkeys(longrun_report.COLUMNS, 0)
            common.update(run="test", pid=71, phase="bases", regions=4, threads=12, online=8, joins=8, slowSamples=2)
            rows = [dict(common, seq=i) for i in range(1, 5)]
            rows.append(dict(common, seq=5, quits=8, online=0))

            def save():
                fields = longrun_report.COLUMNS
                data = ["\t".join(str(row[f]) for f in fields) for row in rows]
                (folder / "samples.tsv").write_bytes(("\n".join(["\t".join(fields)] + data) + "\n").encode("ascii"))

            save()
            self.assertEqual(drill.confirm_samples(folder, 2, 8), [2, 3, 4])
            for key, value in [("online", 7), ("missing", 1), ("kicks", 1), ("quits", 1), ("phase", "idle")]:
                rows[2][key] = value
                save()
                self.assertRaises(drill.Invalid, drill.confirm_samples, folder, 2, 8)
                rows[2][key] = common[key]
            rows.pop()
            save()
            self.assertRaises(drill.Invalid, drill.confirm_samples, folder, 2, 8)

    def test_cannot_reuse_a_different_process_or_duplicate_run(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            output = root / "build.log"
            output.write_bytes(b"RUN " + b"d" * 32 + b"\r\n")
            self.assertRaises(drill.Invalid, drill.collect, root, "build", dict(run="c" * 32))
            output.write_bytes(output.read_bytes() * 2)
            self.assertRaises(drill.Invalid, drill.collect, root, "build", {})
            self.assertFalse((root / "build.html").exists())

    def test_review_missing_or_changed_run_cannot_pass(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "test/observations").mkdir(parents=True)
            token = "d" * 32
            log = root / "build.log"
            log.write_text("RUN " + token + "\n", encoding="ascii")
            trial = dict(players=4, reader="buffered", passed=True, targetAccepted=False,
                         phases={"build": dict(passed=True, run=token, log=drill.digest(log), recording={})})
            with patch("base_drill.verify", return_value={}), patch("base_drill.longrun.group_hash", return_value=""):
                for case in (trial, dict(trial, phases={}), dict(trial, targetAccepted=True)):
                    (root / "report.json").write_text(json.dumps(case), "ascii")
                    self.assertRaises(drill.Invalid, drill.review, root, root)
                (root / "report.json").write_text(json.dumps(trial), "ascii")
                log.write_text("RUN " + token + "\nchanged\n", encoding="ascii")
                with self.assertRaisesRegex(drill.Invalid, "控制台"):
                    drill.review(root, root)

    def test_compare_typed_summary_and_daily_buckets(self):
        self.assertTrue(drill.same_summary({"days": {"1": {"samples": 7}}}, {"days": {1: {"samples": 7}}}))
        for source in (False, None, "0", True):
            self.assertFalse(drill.same_summary({"n": source}, {"n": 0}))

    def test_published_five_tiers_are_separate_and_match_the_plan(self):
        path = Path(__file__).resolve().parents[1] / "docs/evidence/base-drill.json"
        record = json.loads(path.read_text("utf8"))
        self.assertFalse(record["targetAccepted"] or record["linuxVerified"])
        self.assertEqual(record["plan"], base_plan.signature(batch_fuel=True))
        self.assertEqual(record["refused"]["phases"]["build"]["recording"]["process"]["exitCode"], 70)
        self.assertEqual([run["players"] for run in record["runs"]], list(drill.COUNTS))
        found = set()
        for run in record["runs"]:
            n = run["players"]
            self.assertEqual(list(run["phases"]), list(drill.PHASES))
            for phase, row in run["phases"].items():
                found.add(row["run"])
                self.assertEqual(row["playerFiles"], n)
                self.assertEqual(row["playersChecked"], n)
                self.assertEqual(row["clicks"], 0 if phase == "verify" else n)
                self.assertEqual(row["beats"], row["replies"])
                self.assertEqual(row["process"]["exitCode"], 0)
                self.assertEqual(len(row["windows"]), row["samples"])
                self.assertEqual(row["samplesAt200"], 3 if n == 200 else 0)
                samples = [w for w in row["windows"] if w["seq"] in row["fullSamples"]]
                self.assertEqual(len(samples), 3)
                self.assertTrue(all(x["online"] == n and x["regions"] - x["missing"] >= 4 for x in samples))
                self.assertTrue(row["machines"]["passed"])
            if n >= 100:
                disk = record["disk"][str(n)]
                self.assertEqual(disk["plan"], record["plan"])
                self.assertEqual([(r["cactus"], r["greenDye"]) for r in disk["furnaces"]], [(0, 2)] * 8)
        self.assertEqual(len(found), 15)
