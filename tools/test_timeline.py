"""检查漏样、并发条件、时钟匹配和重叠范围。"""
import unittest
from timeline import summarize
from stability_trial import retention
import check_cadence


def fixture():
    lines = []
    for region, site in enumerate((24, 104, 184, 264), start=1):
        for i in range(160):
            start = i * 50_000_000
            length = 80_000_000 if i == 159 else 50_000_000
            row = f"gap {start} {length} {region} 1 {site} {region} {str(i == 159).lower()} {length}"
            lines.append(row)
    return lines


class TimelineTests(unittest.TestCase):
    def test_first_check_can_move_earlier_but_period_cannot(self):
        header = {"mode": "trace", "rounds": 1, "interval": 80}
        slots = {"1/" + str(x): [79, 159] for x in (24, 104, 184, 264)}
        obs = {"scanTicks": slots, "scan": {"count": 8}}
        self.assertEqual(check_cadence.check(header, obs), 4)
        for pair in ([81, 161], [74, 155], [74, 153], [73], [73, 153, 154]):
            slots["1/24"] = pair
            with self.assertRaises(ValueError):
                check_cadence.check(header, obs)

    def test_long_window_requires_actual_scans(self):
        rows = []
        for i, site in enumerate((24, 104, 184, 264)):
            for tick in range(6080):
                scan = "true" if tick == 5980 else "false"
                rows.append(f"gap {tick * 50000000} 50000000 {i} 1 {site} {i} {scan} 50000000")
        data = "\n".join(rows)
        report = summarize(data, 1, 6080)
        self.assertTrue(report["sites"]["264"]["control"])
        self.assertEqual(report["scan"]["count"], 4)
        self.assertEqual(report["scanTicks"]["1/24"], [5981])
        with self.assertRaises(ValueError):
            summarize(data.replace(" true ", " false ", 1), 1, 6080)

    def test_retention_requires_a_completed_collection_and_unload(self):
        rows = [f"round={i} elapsedMs={i * 100} holders=0 weakLive=0 collections=1 "
                "requested=1 after=4194304 direct=2097152 threads=3 over75=2 worstNs=90000000"
                for i in (1, 2)]
        report = retention(rows, 2, 1)
        self.assertEqual(report["afterMiB"], [4, 4])
        self.assertEqual(report["over75"], 4)
        for invalid in ("collections=0", "holders=1", "requested=0", "round=1"):
            key = invalid.split("=")[0]
            bad = [rows[0], " ".join(invalid if s.startswith(key + "=") else s for s in rows[1].split())]
            with self.assertRaises(ValueError):
                retention(bad, 2, 1)

    def test_overlap_and_thread_scope(self):
        rows = fixture() + ["gc 7945000000 10000000 -1", "record-JavaMonitorEnter 8010000000 50000000 1"]
        stats = summarize("\n".join(rows), 1)
        self.assertEqual(stats["scan"]["over75"], 4)
        self.assertEqual(stats["regular"]["count"], 636)
        self.assertEqual(stats["slow"][0]["overlapMs"], {"gc": 5.0, "record-JavaMonitorEnter": 20.0})
        self.assertEqual(stats["slow"][1]["overlapMs"], {"gc": 5.0})

    def test_truncated_or_wrong_sites(self):
        rows = fixture()
        for bad in (rows[:-1], rows + rows[:1], [line.replace(" 264 4 ", " 264 1 ") for line in rows]):
            with self.assertRaises(ValueError):
                summarize("\n".join(bad), 1)

    def test_windows_must_overlap(self):
        rows = fixture()
        for i in range(160):
            row = rows[i].split()
            row[1] = str(9_000_000_000 + int(row[1]))
            rows[i] = " ".join(row)
        with self.assertRaises(ValueError):
            summarize("\n".join(rows), 1)
