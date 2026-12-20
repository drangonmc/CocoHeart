"""进退试验的误判反例。这里的短样本和合成时长不能算作服务器验收。"""
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock

import base_actors
import longrun_report as report
import machine_reference
import wave_drive
import wave_evidence as ev
import wave_plan

PLAN = dict(players=4, minutes=1, pairs=1, full=3, idle=2, heap=2400)
TOKEN = "a" * 32


def events(mode, wave):
    name = ev.stage(mode, wave)
    checks, ticks = ev.STEPS[name]
    lines = [f"WAVE_BEGIN {wave} {name} 4", "DRILL_ARRIVED 4"]
    for i in range(4):
        if name == "verify":
            lines.append(f"DRILL_OK {i} 0 0 210")
        else:
            lines.extend([f"DRILL_MENU {i} 1 1", f"DRILL_OK {i} 180 200 210"])
    lines.append("DRILL_ALL 4")
    for i in range(4):
        lines.append(f"BASE_RESULT {i} region={i} warm=40 ticks={ticks} checks={checks} diff=0 first={100+i}"
                     f" last={500+i} median=4 p95=6 p99=7 max=8 over=0")
    lines.extend([f"BASE_DONE {name}", f"WAVE_RELEASE {wave}", "DRILL_LEFT 4"])
    return "\n".join(ev.PREFIX + s for s in lines)


class WavesTest(unittest.TestCase):
    def test_only_first_wave_installs_materials_and_readback_never_operates(self):
        for stage in wave_plan.STAGES:
            for site in range(4):
                plan = wave_plan.plan(site, stage)
                self.assertEqual((machine_reference.expected(plan), max(plan)), ev.STEPS[stage])
                fixture = [act for group in plan.values() for act in group if act[0] == "seed"]
                self.assertEqual(len(fixture), int(stage == "build"))
                if fixture:
                    self.assertEqual(fixture[0][2], f"0 diamond {5+site}")
                if stage == "verify":
                    self.assertFalse(any(a[0] == "put" for group in plan.values() for a in group))
        actor = Mock()
        for name, slot in (("build", 56), ("refill", 0), ("store", 61)):
            base_actors.click(actor, 1, 3, name)
            self.assertEqual(actor.send.call_args.args, (18, bytes([1, 3, 0, slot, 0, 1, 0, 0])))
        self.assertRaises(report.Invalid, base_actors.click, actor, 1, 2, "verify")

    def test_no_half_pair_or_joined_durations(self):
        for minutes in (1, 1440, 14400, 21600):
            plan = ev.options(dict(PLAN, minutes=minutes, pairs=2))
            goal = 60000 * minutes
            self.assertFalse(ev.enough(plan, "load", 2, goal))
            self.assertFalse(ev.enough(plan, "load", 4, goal-1))
            self.assertFalse(ev.enough(plan, "load", 5, goal+1000000))
            self.assertTrue(ev.enough(plan, "load", 4, goal))
        for key, value in (("players", 201), ("full", 2), ("idle", 1), ("minutes", True), ("minutes", 21601),
                           ("heap", 900), ("pairs", 0), ("idle", 361)):
            self.assertRaises(report.Invalid, ev.options, {**PLAN, key: value})
        self.assertRaises(report.Invalid, ev.stage, "read", 2)
        self.assertEqual([ev.stage("load", w) for w in range(1, 6)], ["build", "refill", "store", "refill", "store"])

    def test_split_log_reads_remember_the_incomplete_line(self):
        text = io.BytesIO(b"line one\r\nmid")
        tail = wave_drive.Tail(text, 10)
        self.assertEqual(list(tail.lines()), [b"line one\r\n"])
        self.assertEqual(list(tail.lines()), [])
        pos = text.tell()
        text.write(b"dle\n")
        text.seek(pos)
        self.assertEqual(list(tail.lines()), [b"middle\n"])
        self.assertRaises(report.Invalid, list, wave_drive.Tail(io.BytesIO(b"a"*11), 10).lines())

    def test_only_released_and_fully_matched_batches(self):
        good = events("load", 3)
        self.assertEqual(ev.actors(good, "load", 3, 4)["clicks"], 4)
        self.assertEqual(ev.actors(events("read", 1), "read", 1, 4)["clicks"], 0)
        for old, new in (("WAVE_RELEASE 3", "WAVE_RELEASE 2"), ("store", "build"), ("DRILL_MENU 2", "DRILL_MENU 0"),
                         ("DRILL_OK 3", "DRILL_OK 1"), (" 180 200 210", " 180 200 501"), ("region=1", "region=2"),
                         ("diff=0", "diff=1"), ("DRILL_LEFT 4", "DRILL_LEFT 3")):
            self.assertRaises(ValueError, ev.actors, good.replace(old, new), "load", 3, 4)

    def test_confirm_every_connection(self):
        event = dict(clients=[[9, 9, 2300, 2] for _ in range(4)])
        self.assertEqual(ev.clients(event, 4, "build"), (36, 9200))
        for wrong in ([8, 9, 2300, 2], [0, 0, 20, 2], [1, 1, 200, 1], [True, True, 10, 2]):
            self.assertRaises(report.Invalid, ev.clients, dict(clients=event["clients"][:3]+[wrong]), 4, "build")

    def test_reconcile_log_ledger_and_cumulative_counters(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            folder = root / "load/observations" / TOKEN
            folder.mkdir(parents=True)
            begin = dict(run=TOKEN, pid=32, port=26630)
            summary = dict(totals=dict(joins=8, quits=8, kicks=0, opens=8), peak=dict(online=4))
            sample = dict.fromkeys(report.COLUMNS, 0)
            sample.update(run=TOKEN, pid=32, phase="idle", regions=4, threads=17, slowSamples=4)
            rows = [sample.copy()]
            markers = ["Starting Minecraft server on 127.0.0.1:26630", "[CocoHeartRecorder] COCO_RECORD_START " + TOKEN,
                       ev.PREFIX + "WAVES_READY load 4", "Done (1s)! For help"]
            ledger = []
            for wave in (1, 2):
                markers.extend(events("load", wave).splitlines())
                first = len(rows) + 1
                ledger.append(dict(wave=wave, stage=ev.stage("load", wave), run=TOKEN, full=first, idle=first+3,
                                   clients=[[6, 6, 111, 2]]*4, maxLoopUs=123))
                rows.extend(dict(sample, phase="bases", online=4, joins=4*wave, opens=4*wave, quits=4*(wave-1))
                            for _ in range(3))
                rows.extend(dict(sample, joins=4*wave, opens=4*wave, quits=4*wave) for _ in range(2))
            transcript = ("RUN " + TOKEN + "\n" + "".join("[09:10:11 INFO]: " + line + "\n" for line in markers)
                          + "EXIT 0 RUN " + TOKEN + "\n")
            for i, row in enumerate(rows, 1):
                row.update(seq=i, elapsedMs=i*10000)

            def read(log=transcript, index=None, data=None):
                (root / "load.log").write_text(log, "ascii")
                (root / "load.jsonl").write_text("".join(json.dumps(w)+"\n" for w in (index or ledger)), "ascii")
                values = ["\t".join(str(s[k]) for k in report.COLUMNS) for s in (data or rows)]
                (folder / "samples.tsv").write_bytes(("\n".join(["\t".join(report.COLUMNS)]+values)+"\n").encode())
                return ev.reconcile(folder, begin, "load", PLAN, summary)

            stats = read()
            self.assertEqual((stats["clicks"], stats["checks"], stats["beats"], stats["lastIdle"]), (8, 1080, 48, 11))
            for key, wrong in (("run", "b"*32), ("wave", 1), ("stage", "build"), ("full", 6), ("idle", 9)):
                self.assertRaises(ValueError, read, index=[ledger[0], {**ledger[1], key: wrong}])
            for i, key, wrong in ((3, "online", 3), (2, "kicks", 1), (6, "opens", 5), (8, "quits", 5),
                                  (7, "missing", 1), (10, "phase", "bases"), (0, "joins", 1)):
                changed = rows.copy()
                changed[i] = {**rows[i], key: wrong}
                with self.subTest(index=i, field=key):
                    self.assertRaises(ValueError, read, data=changed)
            cold = rows.copy()
            cold[9] = {**rows[9], "missing": 1}
            self.assertEqual(read(data=cold)["checks"], 1080)
            for wrong in (transcript + transcript, transcript.replace("RUN " + TOKEN, "RUN " + "b"*32),
                          transcript.replace("EXIT 0", "EXIT 70"), transcript.replace("WAVES_READY", "OTHER_READY"),
                          transcript.replace("WAVE_BEGIN 2", "WAVE_BEGIN 3"), transcript.replace("127.0.0.1", "127.0.0.2")):
                self.assertRaises(ValueError, read, log=wrong)
            self.assertRaises(ValueError, read, data=rows[:-1])
            self.assertRaises(ValueError, read, index=ledger[:1])
            self.assertRaises(ValueError, read, data=rows[:3]+rows[4:])

    def test_live_only_skips_last_partial_record(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "load.jsonl"
            path.write_bytes(b'{"wave":1}\n{"wave"')
            self.assertEqual(list(ev.ledger(path, live=True)), [dict(wave=1)])
            self.assertRaises(ValueError, list, ev.ledger(path))
            path.write_bytes(b'{"wave":1}\n!\n{"wave"')
            self.assertRaises(ValueError, list, ev.ledger(path, live=True))

    def test_recorded_copies_and_early_stop(self):
        path = Path(__file__).resolve().parents[1] / "docs/evidence/waves.json"
        data = json.loads(path.read_text("utf8"))
        self.assertEqual(data["program"]["plan"], wave_plan.signature())
        self.assertFalse(data["targetAccepted"] or data["linuxVerified"] or data["initialParsingFailure"]["passed"])
        self.assertEqual(data["initialParsingFailure"]["gameExit"], 0)
        self.assertTrue(data["originalFilesUnchanged"] and data["restoredCopiesPassed"])
        self.assertEqual(len(set(data["negativeCasesPerRun"])), 16)
        halt = data["stopAfterDeposit"]
        self.assertFalse(halt["passed"] or halt["readStarted"])
        self.assertEqual((halt["gameExit"], halt["controlExit"]), (0, 3))
        self.assertEqual(halt["checks"], {"report": 3, "status": 3})
        runs = set()
        for expected, trial in zip((4, 8), data["runs"], strict=True):
            self.assertEqual(trial["settings"]["players"], expected)
            self.assertEqual(trial["sessions"]["load"]["files"], trial["worldCopy"])
            for mode in ("load", "read"):
                session = trial["sessions"][mode]
                runs.add(session["run"])
                batches = session["batches"]
                self.assertEqual(session["files"]["playerFiles"], expected)
                self.assertEqual(session["peakOnline"], expected)
                self.assertEqual(session["process"]["exitCode"], 0)
                self.assertEqual(session["process"]["timeouts"], 0)
                self.assertEqual(batches["waves"], 4 if mode == "load" else 1)
                self.assertEqual(batches["checks"], 2160 if mode == "load" else 120)
                self.assertEqual(batches["clicks"], 4 * expected if mode == "load" else 0)
                self.assertEqual(sum(w["paired"] for w in session["windows"]), batches["beats"])
        self.assertEqual(len(runs), 4)
