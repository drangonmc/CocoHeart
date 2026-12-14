"""不让缺少的场次、重复数据或不重叠的地区样本产生性能结论。"""
import unittest

import performance


def sample_lines():
    result = []
    for name in ("local", "cross"):
        for metric in ("ns", "bytes", "cpu"):
            result.append(f"PERF_BATCH {name} {metric}=" + str([100] * 48))
    result.append("PERF_DONE warehouse lanes=96 moves=12288")
    return "\n".join(result)


def region_lines():
    lines = []
    for scene in performance.SCENES:
        players = 1 if scene == "SOLO" else 4
        lines.append(f"PERF_START 0 {scene} players={players} generated=0 readyNs=100000")
        for site in range(players):
            region = 0 if scene == "CROWD" else site
            lanes = 24 if scene == "PARALLEL" else 96 if site == 0 and scene in ("LOCAL", "CROSS", "BLOCKED") else 0
            lines.append(f"PERF_SITE 0 {scene} {site} region={region} mspt=1.2 tps=20.0 "
                         f"first=0 end=6000000000 lanes={lanes} scans=10,")
            lines.append(f"PERF_GAPS 0 {scene} {site}=" + str([50_000_000] * 120))
        lines.append(f"PERF_END 0 {scene} heap=1200000 gc=1 gcMs=2 processNs=100000 timeNs=6000000000")
    lines.append("PERF_DONE regions cycles=1 lanes=384")
    return "\n".join(lines)


class PerformanceChecks(unittest.TestCase):
    def test_percentile_and_rotation(self):
        stats = performance.distribution(list(range(1, 101)))
        self.assertEqual((stats["median"], stats["p95"], stats["p99"]), (50.5, 95, 99))
        self.assertEqual(list(performance.sequence(["a", "b"], 2)), ["a", "b", "b", "a"])
        for values in ([], [-1], [float("nan")]):
            with self.assertRaises(ValueError):
                performance.distribution(values)

    def test_warehouse(self):
        sample = sample_lines()
        self.assertEqual(performance.warehouse(sample)["cross"]["bytesPerBatch"]["n"], 48)
        for bad in (sample.replace("moves=12288", "moves=1"), sample + "\n" + sample.splitlines()[0],
                    sample.replace("[100, ", "["), sample.replace("[100,", "[0,")):
            with self.assertRaises(ValueError):
                performance.warehouse(bad)

    def test_local_control_is_distinct(self):
        sample = sample_lines()
        with self.assertRaises(ValueError):
            performance.warehouse(sample, local_only=True)
        local = "\n".join(sample.splitlines()[:3]) + "\nPERF_DONE local lanes=96 moves=24576"
        self.assertEqual(set(performance.warehouse(local, local_only=True)), {"local"})
        with self.assertRaises(ValueError):
            performance.warehouse(local)

    def test_wrong_program_is_not_a_baseline(self):
        import tempfile
        from pathlib import Path
        import reference
        from unittest.mock import patch

        with tempfile.TemporaryDirectory() as directory, patch.object(reference, "check_inputs"):
            folder = Path(directory)
            (folder / f"CocoHeart-{reference.VERSION}-dev.jar").write_bytes(b"unrelated build")
            with self.assertRaises(ValueError):
                performance.programs(folder, None, False)

    def test_fault_injection_requires_the_dedicated_phases(self):
        import region_trial

        for brand, phase in [("Folia", "recover-source"), ("CocoHeart", "recover-read"),
                             ("CocoHeart", "recover-auto"), ("CocoHeart", "warehouse")]:
            with self.assertRaises(ValueError):
                region_trial.launch(None, None, brand, phase, False, interrupt=True)

    def test_windows(self):
        sample = region_lines()
        report = performance.regions(sample, 1)[0]
        self.assertEqual((report["CROWD"]["regions"], report["SPREAD"]["regions"]), (1, 4))
        self.assertEqual(report["CROSS"]["sites"][0]["autoSaveScanIntervalsMs"], [50.0])
        for current, changed in (("SPREAD 1 region=1", "SPREAD 1 region=0"), ("CROWD 3 region=0", "CROWD 3 region=3"),
                                 ("lanes=24", "lanes=0"), ("players=4", "players=3"), ("end=6000000000", "end=6"),
                                 ("first=0 end=6000000000", "first=4000000000 end=10000000000"),
                                 ("PERF_GAPS", "MISSING"), ("PERF_DONE", "MISSING")):
            with self.subTest(change=changed), self.assertRaises(ValueError):
                performance.regions(sample.replace(current, changed, 1 if changed != "first=4000000000 end=10000000000" else 2), 1)


if __name__ == "__main__":
    unittest.main()
