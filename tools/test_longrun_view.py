"""单场时间图只包含已核过的摘要和匿名数值。"""
from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import re
import tempfile
import unittest

import longrun_report as report
import longrun_view as view


def sample(i, interval=51_000_000):
    row = dict.fromkeys(report.COLUMNS, 0)
    row.update(seq=i+1, wallMs=1_800_000_000_000+i*10000, elapsedMs=i*10000, phase="idle", gcMs=i,
               heapBytes=10485760, directBytes=-1, threads=3, online=0, regions=1, slowSamples=10, p95Ns=3000000,
               interval95Ns=50000000, interval99Ns=51000000, intervalMaxNs=interval, intervalId=27,
               slowId=27, maxNs=5000000, p99Ns=4000000)
    return row


class TimelineTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        self.folder = self.home / ("b" * 32)
        self.folder.mkdir()

    def test_merge_preserves_positions_and_peak(self):
        timeline = view.Timeline()
        size = view.LIMIT * 5 + 137
        for i in range(size):
            row = sample(i)
            if i == 10:
                row.update(online=199, phase="trade", intervalMaxNs=474000000, intervalId=64)
            timeline.add(row)
        data = timeline.display()
        rows = data["samples"]
        self.assertLessEqual(len(rows), view.LIMIT)
        self.assertEqual(sum(x["n"] for x in rows), size)
        self.assertEqual(rows[0]["t"], 0)
        self.assertEqual(rows[-1]["end"], (size-1)*10000)
        peak = max(rows, key=lambda x: x["v"][view.PEAK])
        self.assertEqual((peak["seq"], peak["region"], peak["v"][view.PEAK]), (11, "64", 474))
        self.assertEqual(peak["v"][view.SLOTS["online"]], 199)
        self.assertEqual(peak["phase"], len(report.PHASES))
        self.assertIsNone(peak["v"][view.SLOTS["directBytes"]])
        self.assertFalse(data["gaps"] or data["breaks"])

    def test_gap_clock_and_null_are_visible(self):
        timeline = view.Timeline()
        for i in (0, 1, 6, 7):
            row = sample(i)
            if i == 1:
                row.update(missing=1, **dict.fromkeys(report.REGION_VALUES, -1))
            if i == 7:
                row["wallMs"] += 60000
            timeline.add(row)
        data = timeline.display()
        self.assertEqual(data["breaks"], 2)
        self.assertTrue(data["gaps"][0]["lost"] and data["gaps"][1]["clock"])
        self.assertIsNone(data["samples"][1]["v"][view.PEAK])
        for row in data["samples"][2:]:
            self.assertTrue(row["cut"])
            self.assertIsNone(row["v"][view.SLOTS["gcDelta"]])

    def test_export_failure_does_not_plot_incomplete_samples(self):
        timeline = view.Timeline()
        timeline.add(sample(0))
        output = self.home / "night.html"
        view.export(output, self.folder, dict(error="无法核实", process={"exitCode": 70}), timeline)
        page = output.read_text("utf8")
        tag = re.search(r'<script type="application/json" id="data">(.*?)</script>', page, re.S)[1]
        self.assertFalse(json.loads(tag)["graph"])
        self.assertNotIn(str(self.home), page)
        self.assertIn("connect-src 'none'", page)
        self.assertEqual(list(self.folder.iterdir()), [])

    def test_no_overwrite_or_record_directory(self):
        target = self.home / "first.html"
        target.write_bytes(b"keep")
        for name in (target, self.folder / "preview.html", self.home / "wrong.txt"):
            with self.assertRaises(report.Invalid):
                view.export(name, self.folder, {}, view.Timeline())
        self.assertEqual(target.read_bytes(), b"keep")
        self.assertEqual(list(self.folder.iterdir()), [])

    def test_missing_record_anonymous(self):
        output = self.home / "查看.html"
        with redirect_stdout(io.StringIO()):
            self.assertEqual(report.main([str(self.folder), "--html", str(output)]), 3)
        html = output.read_text("utf8")
        self.assertNotIn(str(self.folder), html)
        self.assertNotIn("@@COCOHEART_DATA@@", html)
        self.assertNotIn("http://127.0.0.1", html)


if __name__ == "__main__":
    unittest.main()
