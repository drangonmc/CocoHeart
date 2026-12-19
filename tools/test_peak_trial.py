import unittest

from peak_trial import intervals, trial_names


class PeakTrialTest(unittest.TestCase):
    def test_player_boundaries(self):
        names = trial_names(200, 4)
        self.assertEqual(len(set(names)), 200)
        self.assertEqual(names[-1], "CocoPeak199")
        for size, sites in [(0, 1), (201, 1), (2, 4), (3, 2)]:
            self.assertRaises(ValueError, trial_names, size, sites)

    def test_reject_partial_or_shared_regions(self):
        lines = ["PEAK_CLOCK site=%d owner=%d count=60 median=50000000 p95=60000000 p99=90000000 max=110000000 slow=1"
                 % (i, 7+i) for i in range(4)]
        valid = "\n".join(lines)
        self.assertEqual(intervals(valid, 4, 60)[3]["intervalMs"], [50, 60, 90, 110])
        for bad in ("\n".join(lines[:-1]), valid.replace("owner=7", "owner=8"),
                    valid.replace("count=60", "count=59"), valid.replace("p95=60000000", "p95=100")):
            self.assertRaises(ValueError, intervals, bad, 4, 60)
