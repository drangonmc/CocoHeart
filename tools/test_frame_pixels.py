import unittest
from avatar_trial import frame_report, ground_report


def sample(frame, spot, kind="lime", colors="25 40 160 30", fade=100, edge=False):
    return f"FRAME_PROBE {frame} 200 {spot} 52 0 {kind} true true {fade} 15 {str(edge).lower()} {colors} 18 750"


class FramePixels(unittest.TestCase):
    def test_group_and_label(self):
        lines = [sample(10, 0, "ridge"), sample(10, 1, edge=True), sample(10, 2, "occluded", "0 147 40 44"),
                 sample(10, 3, "lime", "0 100 120 130", 41), sample(10, 4, "absent", "0 180 192 223")]
        r = frame_report("\n".join(lines), 100, 300)
        self.assertEqual([r[n] for n in ("frames","raised","boundary","redConfirmed","fading","absent")], [1]*6)
        self.assertRaises(ValueError, frame_report, "\n".join(lines[:-1]), 100, 300)
        self.assertRaises(ValueError, frame_report, "\n".join(lines + lines[:1]), 100, 300)
        self.assertEqual(ground_report("GROUND 42 80 8 lime true true 50 10", 0, 100, False)["clear"], 1)

    def test_frame_submission_precedes_end_state(self):
        # 旧记录会把第一项看作已准备好。新记录有实际绘制列表，可和末尾状态分开。
        sky = "0 179 207 255"
        lines = [sample(10, 0, colors=sky) + " 5 -1", sample(10, 1, colors=sky) + " 8 42",
                 sample(10, 2, colors=sky) + " 8 100", sample(10, 3, edge=True) + " 7 -1",
                 sample(10, 4) + " 8 100"]
        r = frame_report("\n".join(lines), 100, 300)
        self.assertEqual((r["drawSamples"], r["drawn"]), (5, 3))
        self.assertEqual([r[k] for k in ("pending", "fading", "other", "boundary", "clear")], [1]*5)
        self.assertEqual(r["anomalies"][0][-2:], [5, -1])
        for suffix in [" 9 100", " 5 -3", " 4", " 5 101"]:
            lines[0] = sample(10, 0) + suffix
            self.assertRaises(ValueError, frame_report, "\n".join(lines), 100, 300)

    def test_edge_does_not_hide_missing_sections(self):
        labels = [("absent", 0), ("ridge", 5), ("lime", 8), ("air", 8), ("outside", 0)]
        lines = [sample(11, i, kind, "0 170 201 248", edge=True) + f" {near} -1"
                 for i, (kind, near) in enumerate(labels)]
        r = frame_report("\n".join(lines), 100, 300)
        self.assertEqual((r["boundary"], r["pending"], r["absent"]), (5, 0, 0))
        self.assertEqual(r["missingDraw"], {"absent": 1, "missingNeighbours": 1, "waiting": 1,
                                             "air": 1, "outside": 1})
        self.assertEqual(r["edgeMissingDraw"], r["missingDraw"])
        self.assertEqual(r["drawn"] + sum(r["missingDraw"].values()), r["drawSamples"])
        self.assertEqual(r["missingDrawFrames"], 1)
        self.assertEqual(len(r["anomalies"]), 5)
        self.assertRaises(ValueError, frame_report, "\n".join(lines[:-1]+[sample(11, 4)]), 100, 300)

    def test_natural_ground_has_no_expected_colour(self):
        lines = [sample(9, 0, "natural", "0 33 33 33") + " 8 100",
                 sample(9, 1, "natural") + " 8 50", sample(9, 2, "natural") + " 8 -1",
                 sample(9, 3, "unresolved") + " 0 -1", sample(9, 4, "natural", edge=True) + " 8 100"]
        r = frame_report("\n".join(lines), 100, 300)
        self.assertEqual([r[k] for k in ("natural", "fading", "pending", "unresolved", "boundary")], [1]*5)
        self.assertEqual(r["missingDraw"], {"waiting": 1, "unresolved": 1})
        self.assertEqual(r["absent"], 0)
