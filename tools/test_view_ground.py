"""同一块地的颜色、缓存与转发中断必须分别判断。"""
import unittest

from avatar_trial import LinkStatus, ground_report


class GroundChecks(unittest.TestCase):
    def test_separate_signal_and_exclude_edges(self):
        lines = "\n".join([
            "GROUND 1 905 8 air false false 0 20",
            "GROUND 2 896 8 air false false 0 20",
            "GROUND 3 970 8 absent false false 0 20",
            "GROUND 4 971 8 lime false false 0 20",
            "GROUND 5 972 8 lime true true 6 20",
            "GROUND 6 973 8 lime true true 45 20",
            "GROUND 7 974 8 lime true true 0 20",
        ])
        rows = ground_report(lines, 1, 6, True)
        self.assertEqual(rows["samples"], 6)
        self.assertEqual(rows["controlDetected"], 1)
        for key in ("edge", "missing", "pending", "different", "clear"):
            self.assertEqual(rows[key], 1)
        self.assertEqual([e[0] for e in rows["exceptions"]], [2, 3, 4])

    def test_only_requested_teardown_allows_peer_close(self):
        link = LinkStatus()
        link.failed(ConnectionAbortedError())
        link.shutdown.set()
        link.failed(ConnectionAbortedError())
        link.failed(TimeoutError())
        self.assertEqual(link.closed, ["ConnectionAbortedError"])
        self.assertEqual(link.failures, ["ConnectionAbortedError", "TimeoutError"])
