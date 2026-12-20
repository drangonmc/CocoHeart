"""匿名合成样本仅用于验证判断规则，绝不计作实机时长。"""
from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import longrun
import longrun_report as report


class LongrunReportTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name) / ("a" * 32)
        self.folder.mkdir()
        start = 1_800_000_000_000
        self.begin = dict(format=1, run=self.folder.name, periodMs=10_000, pid=71, startedMs=start,
                          platform="Linux", mode="fixture", pluginCount=1, freeBytes=9898989898, heapMiB=2000)
        for key in ("program", "server", "recorder", "plugins", "settings"):
            self.begin[key] = "d" * 64
        self.row = dict.fromkeys(report.COLUMNS, 0)
        self.row.update(run=self.folder.name, phase="bases", pid=71, jvmStartMs=start+10, threads=23, heapBytes=64000,
                        regions=1, slowSamples=20, slowId=14, p95Ns=5000, p99Ns=7000, maxNs=10000, directBytes=-1,
                        interval95Ns=50000000, interval99Ns=69990000, intervalMaxNs=101000000, intervalId=15)
        self.rows = [dict(self.row, seq=i+1, elapsedMs=10_000*i, wallMs=start+1000+10_000*i,
                          joins=i, online=200 if i else 10) for i in range(3)]
        self.closed = dict(run=self.folder.name, pid=71, jvmStartMs=start+10, attempted=3, dropped=0,
                           elapsedMs=21000, wallMs=start+22000)
        self.end = dict(run=self.folder.name, pid=71, finishedMs=start+25000, runtimeMs=25000,
                        freeBytes=9876543210, exitCode=0, ready=1, start=1, closed=1, stop=1, saved=1,
                        ordered=True, saveErrors=0, errors=0, warnings=0, exceptions=0, timeouts=0,
                        shutdownMs=3500, saveMs=1800)

    def write(self, *, exited=True, shutdown=True):
        def store(name, obj):
            path = self.folder / name
            path.write_text(json.dumps(obj) + "\n", "utf8")
            return report.digest(path)
        self.end["begin"] = store("begin.json", self.begin)
        sample = self.folder / "samples.tsv"
        with sample.open("wb") as data:
            data.write(("\t".join(report.COLUMNS) + "\n").encode("ascii"))
            for row in self.rows:
                data.write(("\t".join(str(row[k]) for k in report.COLUMNS) + "\n").encode("ascii"))
        self.end["samples"] = report.digest(sample)
        if shutdown:
            self.end["marker"] = store("closed.json", self.closed)
        if exited:
            store("exit.json", self.end)

    def read(self):
        self.write()
        return report.analyze(self.folder)

    def test_empty_reopen_keeps_failure_status_but_explains_missing_regions(self):
        for row in self.rows:
            row.update(phase="idle", regions=0, missing=0, online=0, joins=0, quits=0, slowSamples=0)
            row.update({key: -1 for key in report.REGION_VALUES})
        self.write()
        result = report.analyze(self.folder)
        self.assertFalse(result["intact"] or result["targetAccepted"])
        self.assertEqual(result["warnings"], ["没有有效地区统计"])
        self.assertEqual(result["durationTier"], "未确认")
        for fault in ("none", "player", "save", "partial"):
            with self.subTest(fault=fault):
                self.rows[-1]["joins"] = int(fault == "player")
                self.end["saveErrors"] = int(fault == "save")
                self.rows[-1].update(regions=int(fault == "partial"), missing=int(fault == "partial"))
                self.write()
                out = io.StringIO()
                with redirect_stdout(out):
                    self.assertEqual(report.main([str(self.folder)]), 3)
                self.assertEqual("所有采样均未见活跃地区" in out.getvalue(), fault == "none")
                self.assertIn("没有有效地区统计", out.getvalue())

    def test_short_clean_read_only(self):
        self.write()
        before = {p: (report.digest(p), p.stat().st_mtime_ns) for p in self.folder.iterdir()}
        data = report.analyze(self.folder)
        self.assertTrue(data["intact"])
        self.assertFalse(data["targetAccepted"])
        self.assertEqual(data["durationTier"], "短测")
        self.assertEqual((data["samplesAt200"], data["consecutive200SampleSpanMs"]), (2, 10000))
        self.assertNotIn("directBytes", data["peak"])
        self.assertEqual(data["windowsOver100ms"], 3)
        self.assertEqual(data["longestInterval"]["intervalId"], 15)
        self.assertEqual(before, {p: (report.digest(p), p.stat().st_mtime_ns) for p in self.folder.iterdir()})

    def test_duration_thresholds_are_not_signoff(self):
        for days, label in ((1, "24 小时"), (10, "10 天"), (15, "15 天")):
            self.assertNotEqual(report.tier(days * report.DAY - 1), label)
            self.assertEqual(report.tier(days * report.DAY), label)
        self.rows[-1]["elapsedMs"] += 15 * report.DAY
        self.rows[-1]["wallMs"] += 15 * report.DAY
        data = self.read()
        self.assertEqual(data["durationTier"], "未确认")
        self.assertFalse(data["targetAccepted"])
        self.assertEqual(data["longGaps"], 1)
        self.assertEqual(data["consecutive200SampleSpanMs"], 0)

    def test_interruption_and_live_status(self):
        self.write(exited=False, shutdown=False)
        with patch("longrun_report.utc_now", return_value=self.rows[-1]["wallMs"]+50):
            self.assertTrue(report.analyze(self.folder)["warnings"])
            latest = report.analyze(self.folder, live=True)
            self.assertFalse(latest["finished"] or latest["warnings"] or latest["intact"])
            with redirect_stdout(io.StringIO()):
                self.assertEqual(report.main([str(self.folder), "--live"]), 2)
        with patch("longrun_report.utc_now", return_value=self.rows[-1]["wallMs"]+31000):
            self.assertTrue(report.analyze(self.folder, live=True)["warnings"])

    def test_first_live_sample_and_early_missing_region(self):
        self.rows = self.rows[:1]
        self.rows[0].update(missing=1, slowSamples=0, **dict.fromkeys(report.REGION_VALUES, -1))
        self.write(exited=False, shutdown=False)
        with patch("longrun_report.utc_now", return_value=self.rows[0]["wallMs"]+1000):
            row = report.analyze(self.folder, live=True)
            self.assertEqual(row["measured"], 0)
            self.assertFalse(row["intact"] or row["warnings"])
        self.assertFalse(self.read()["intact"])

    def test_before_recorder_retain_matching_exit_never_invent_sample(self):
        self.end.update(exitCode=70, ready=0, start=0, closed=0, saved=0, invalidLists=1, incomplete=1,
                        errors=3, saveErrors=1, ordered=False, secret="never-print-this")
        self.write(shutdown=False)
        (self.folder / "samples.tsv").unlink()
        record = report.incomplete(self.folder, FileNotFoundError("secret path"))
        self.assertEqual(record["process"]["exitCode"], 70)
        self.assertEqual(record["durationTier"], "未确认")
        self.assertNotIn("observedMs", record)
        self.assertTrue(record["finished"])
        self.assertFalse(record["intact"])
        stream = io.StringIO()
        with redirect_stdout(stream):
            self.assertEqual(report.main([str(self.folder)]), 3)
        self.assertIn("退出码 70", stream.getvalue())
        self.assertIn("名单读取失败", stream.getvalue())
        self.assertNotIn("never-print-this", stream.getvalue())
        self.assertNotIn("never-print-this", json.dumps(record))

    def test_foreign_exit_and_broken_fingerprint_are_not_claimed(self):
        for key, value in (("pid", 99), ("begin", "0"*64), ("run", "b"*32), ("exitCode", "private")):
            with self.subTest(key=key):
                self.write(shutdown=False)
                (self.folder / "samples.tsv").unlink()
                wrong = dict(self.end)
                wrong[key] = value
                (self.folder / "exit.json").write_text(json.dumps(wrong), "utf8")
                out = io.StringIO()
                with redirect_stdout(out):
                    self.assertEqual(report.main([str(self.folder), "--json"]), 3)
                data = json.loads(out.getvalue())
                self.assertTrue(data["processUnverified"])
                self.assertFalse(data["finished"] or data["process"] or data["intact"])

    def test_invalid_list_marker_in_chat_is_not_an_error(self):
        capture = longrun.Console(self.folder.name)
        line = b"java.lang.IllegalStateException: CocoHeart: invalid user list filename-private"
        capture.observe(b"[10:20:30 INFO]: System chat: " + line)
        self.assertEqual(capture.summary()["invalidLists"], 0)
        capture.observe(line)
        self.assertEqual(capture.summary()["invalidLists"], 1)
        self.assertNotIn("filename-private", str(capture.summary()))

    def test_no_close_or_nonzero_exit(self):
        self.end["exitCode"] = 70
        self.end["saved"] = 0
        self.end["saveErrors"] = 2
        self.write(shutdown=False)
        data = report.analyze(self.folder)
        self.assertFalse(data["intact"])
        self.assertEqual(data["process"]["exitCode"], 70)
        self.assertEqual(data["process"]["saveErrors"], 2)
        self.assertFalse(self.read()["intact"])

    def test_different_run_pid_or_vm_and_backwards_time(self):
        for key, new in (("pid", 72), ("run", "b"*32), ("jvmStartMs", self.row["jvmStartMs"]+1),
                         ("elapsedMs", 1), ("p99Ns", 1), ("slowSamples", 0), ("intervalMaxNs", -1), ("missing", 2), ("phase", "arbitrary")):
            with self.subTest(field=key), self.assertRaises(report.Invalid):
                old = self.rows[-1][key]
                self.rows[-1][key] = new
                try:
                    self.read()
                finally:
                    self.rows[-1][key] = old

    def test_missing_sequence_or_clock_splits_peak_span_and_gc_delta(self):
        import longrun_view
        for issue in ("lost", "duplicate", "clock", "long-gap", "clean"):
            with self.subTest(issue=issue):
                self.rows = [dict(self.row, seq=i + 1, elapsedMs=i * 10000,
                                  wallMs=self.begin["startedMs"] + 1000 + i * 10000, online=200,
                                  gcMs=0 if i == 0 else 60000 + i) for i in range(3)]
                for row in self.rows[1:]:
                    if issue == "lost":
                        row["seq"] += 1
                    if issue == "duplicate":
                        row["seq"] -= 1
                    if issue in ("clock", "long-gap"):
                        row["wallMs"] += 60000
                    if issue == "long-gap":
                        row["elapsedMs"] += 60000
                self.write()
                timeline = longrun_view.Timeline()
                result = report.analyze(self.folder, timeline=timeline)
                clean = issue == "clean"
                self.assertEqual(result["intact"], clean)
                self.assertEqual(result["samplesAt200"], 3)
                self.assertEqual(result["consecutive200SampleSpanMs"], 20000 if clean else 10000)
                self.assertEqual(result["peak"].get("gcDeltaMs"), 60001 if clean else 1)
                self.assertEqual(timeline.breaks, 0 if clean else 1)
                self.assertEqual(timeline.rows[1].broken, not clean)

    def test_repeated_wall_time_breaks_chart_and_count_together(self):
        import longrun_view
        self.rows = self.rows[:2]
        self.rows[0]["online"] = 200
        self.rows[1].update(elapsedMs=4000, wallMs=self.rows[0]["wallMs"], gcMs=789)
        self.write()
        timeline = longrun_view.Timeline()
        result = report.analyze(self.folder, timeline=timeline)
        self.assertFalse(result["intact"])
        self.assertEqual(result["consecutive200SampleSpanMs"], 0)
        self.assertNotIn("gcDeltaMs", result["peak"])
        self.assertEqual(timeline.breaks, 1)
        self.assertTrue(timeline.display()["gaps"][0]["clock"])

    def test_missing_rows_and_wrong_order(self):
        for target, key, value in ((self.rows[-1], "seq", 4), (self.rows[-1], "joins", 0),
                                   (self.rows[-1], "wallMs", self.rows[-2]["wallMs"] - 1),
                                   (self.closed, "attempted", 4), (self.closed, "dropped", 1),
                                   (self.closed, "elapsedMs", 99000), (self.end, "ordered", False),
                                   (self.end, "saved", 2), (self.end, "timeouts", 1),
                                   (self.end, "errors", 1), (self.end, "exceptions", 1)):
            with self.subTest(field=key):
                old = target[key]
                target[key] = value
                self.assertFalse(self.read()["intact"])
                target[key] = old

    def test_empty_missing_and_corrupt(self):
        self.write()
        with self.assertRaises(report.Invalid):
            report.analyze(self.folder.parent)
        sample = self.folder / "samples.tsv"
        raw = sample.read_bytes()
        for body in (b"", raw.splitlines(keepends=True)[0], raw[:-1], raw + b"\xff\n", raw + b"X" * 3000):
            with self.subTest(length=len(body)), self.assertRaises(report.Invalid):
                sample.write_bytes(body)
                report.analyze(self.folder)
        sample.write_bytes(raw.replace(b"bases", b"trade"))
        self.assertFalse(report.analyze(self.folder)["intact"])

    def test_no_player_or_unknown_text_on_error(self):
        self.write()
        with (self.folder / "samples.tsv").open("ab") as out:
            out.write(b"internal-secret-name 127.0.0.1\n")
        stream = io.StringIO()
        with redirect_stdout(stream):
            self.assertEqual(report.main([str(self.folder), "--json"]), 3)
        self.assertFalse(json.loads(stream.getvalue())["targetAccepted"])
        self.assertNotIn("secret", stream.getvalue())
        self.assertNotIn("127.0.0.1", stream.getvalue())
        self.assertNotIn(str(self.folder), stream.getvalue())

    def test_no_regions_not_invented(self):
        for row in self.rows:
            row.update(missing=1, slowSamples=0, **dict.fromkeys(report.REGION_VALUES, -1))
        data = self.read()
        self.assertEqual(data["measured"], 0)
        self.assertNotIn("maxNs", data["peak"])
        self.assertFalse(data["intact"])
        self.rows[-1]["maxNs"] = 0
        with self.assertRaises(report.Invalid):
            self.read()

    def test_duplicate_json_and_invalid_type(self):
        self.end["exitCode"] = False
        with self.assertRaises(report.Invalid):
            self.read()
        (self.folder / "exit.json").write_text('{"exitCode":0, "exitCode":1}', "utf8")
        with self.assertRaises(report.Invalid):
            report.analyze(self.folder)

    def test_console_needs_order_and_real_prefix(self):
        console = longrun.Console(self.folder.name)
        for text in ["[CocoHeartRecorder] COCO_RECORD_START " + self.folder.name, 'Done (11.0s)! For help, type "help"',
                     "Stopping server", "[CocoHeartRecorder] COCO_RECORD_CLOSED " + self.folder.name,
                     "[RegionShutdownThread] Saving all worlds", "Saved all worlds"]:
            console.observe(("[23:59:59 INFO]: " + text + "\n").encode())
        console.observe(b"[23:59:59 INFO]: System chat: Saved all worlds\n")
        console.observe(b"[23:59:59 INFO]: [Another] Saving all worlds\n")
        console.observe(b"[23:59:59 ERROR]: CocoHeart: failed to save player data for user\n")
        console.observe(b"[23:59:59 ERROR]: CocoHeart: shutdown incomplete\n")
        console.observe(b"[23:59:59 WARN]: Example generated an exception\n")
        console.observe(b"[23:59:59 INFO]: Example was kicked due to keepalive timeout!\n")
        result = console.summary()
        self.assertTrue(result["ordered"])
        self.assertEqual((result["saved"], result["saveErrors"], result["errors"], result["warnings"],
                          result["exceptions"], result["timeouts"]), (1, 2, 2, 1, 1, 1))
        self.assertNotIn("user", str(result))
        console.observe(b"[23:59:59 INFO]: Saved all worlds\n")
        self.assertFalse(console.summary()["ordered"])

    def test_properties_ambiguous_and_escape(self):
        path = self.folder / "server.properties"
        for text in ("server-ip=127.0.0.1\nserver-ip=\n", "setting=1\\\nserver-ip=127.0.0.1\n",
                     "server\\-ip=127.0.0.1\n", "server-ip:127.0.0.1\n"):
            path.write_text(text, "ascii")
            with self.assertRaises(report.Invalid):
                longrun.properties(path)

    def test_locked_program_and_kit_defaults(self):
        from zipfile import ZipFile
        kit = self.folder / "kit"
        kit.mkdir()
        with ZipFile(kit / longrun.CORE, "x") as launcher:
            launcher.writestr("META-INF/versions.list", "d"*64 + "\t26.3\t26.3/folia-26.3.jar\n")
        (kit / longrun.PLUGIN).write_bytes(b"fixture")
        longrun.create_json(kit / "kit.json", dict(format=1, server="d"*64, program=report.digest(kit / longrun.CORE),
                                                   recorder=report.digest(kit / longrun.PLUGIN)))
        home = self.folder / "home"
        longrun.prepare(kit, home, 25576)
        self.assertEqual(longrun.inspect(kit, home)["mode"], "online")
        with self.assertRaises(report.Invalid):
            longrun.prepare(kit, home, 25576)
        with self.assertRaises(report.Invalid):
            longrun.foreground(kit, home, 2000, test=True)
        path = home / "server.properties"
        normal = path.read_text("ascii")
        for setting in ("white-list=true", "server-ip=127.0.0.1", "enable-rcon=false", "online-mode=true",
                        "management-server-enabled=false", "server-port=25576", "pause-when-empty-seconds=-1"):
            with self.subTest(setting=setting):
                path.write_text(normal.replace(setting, setting + "x"), "ascii")
                with self.assertRaises(report.Invalid):
                    longrun.inspect(kit, home)
        path.write_text(normal, "ascii")
        (home / "plugins" / longrun.PLUGIN).write_bytes(b"changed")
        with self.assertRaises(report.Invalid):
            longrun.inspect(kit, home)
        (kit / longrun.CORE).write_bytes(b"changed")
        with self.assertRaises(report.Invalid):
            longrun.check_files(kit)

    def test_links_are_not_samples(self):
        self.write()
        path = self.folder / "samples.tsv"
        copy = self.folder / "elsewhere"
        path.rename(copy)
        try:
            path.symlink_to(copy)
        except OSError:
            self.skipTest("系统不允许创建测试链接")
        with self.assertRaises(report.Invalid):
            report.analyze(self.folder)


if __name__ == "__main__":
    unittest.main()
