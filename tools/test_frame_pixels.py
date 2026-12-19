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
