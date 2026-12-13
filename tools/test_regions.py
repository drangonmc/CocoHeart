"""验证地区测试的判断规则。以下是合成记录，实机记录另存。"""
from copy import deepcopy
import unittest

from region_trial import inspect, ordered


def log():
    lines = []
    for x, owner, due in ((-40, 1, 183), (40, 2, 228)):
        prefix = f"REGION_TRIAL x={x}"
        lines.append(f"{prefix} owner={owner} time=8 BEFORE due=228 lamps=6543210 water=6543210")
        lines.append(f"{prefix} owner=2 time=20 MERGED due={due} lamps=6543210 water=6543210")
        lines.append(f"{prefix} owner=2 time=30 EARLY_OK due={due} lamps=6543210 water=6543210")
        lines.append(f"{prefix} owner=2 time=240 RESULT lamps=[6,5,4,3,2,1,0] water=[6,5,4,3,2,1,0]")
    lines.append("REGION_TRIAL_DONE live 11111111-1111-1111-1111-111111111111")
    return "\n".join(lines)


class RegionTests(unittest.TestCase):
    def test_ordered_and_known_loss_are_different(self):
        report = {"live": inspect(log(), "live")}
        self.assertTrue(ordered(report))
        # 只破坏水流。方块正确不能掩盖水流错误。
        side = report["live"]["sites"]["-40"]
        for stage in ("MERGED", "EARLY_OK"):
            side[stage]["water"] = "3333333"
        side["result"]["water"] = list(range(7))
        self.assertFalse(ordered(report))

    def test_invalid_observations(self):
        for name, invalid in {
            "没有移交": log().replace("owner=1", "owner=2"),
            "没有调整时间": log().replace("due=183", "due=228"),
            "漏掉新队首": log().replace("EARLY_OK", "MISSING"),
            "只观察一端": log().replace("x=40", "x=1"),
            "重复执行": log().replace("6,5,4", "6,6,4"),
            "没有完成": log().replace("REGION_TRIAL_DONE", "timeout"),
        }.items():
            with self.subTest(name=name):
                with self.assertRaises(ValueError):
                    inspect(invalid, "live")

    def test_restart_must_not_hide_data_changes(self):
        saved = inspect(log(), "live")
        read = deepcopy(saved)
        for site in read["sites"].values():
            site["RELOAD"] = site["EARLY_OK"]
        self.assertTrue(ordered({"save": saved, "read": read}))
        for key, value in (("lamps", "3333333"), ("water", "3333333"), ("due", 999)):
            bad = deepcopy(read)
            bad["sites"]["40"]["RELOAD"][key] = value
            with self.assertRaises(ValueError):
                ordered({"save": saved, "read": bad})
        read["world"] = "different"
        with self.assertRaises(ValueError):
            ordered({"save": saved, "read": read})

    def test_unload_requires_both_holders_to_disappear(self):
        lines = log().replace("DONE live", "DONE unload")
        for x in (-40, 40):
            lines += (f"\nREGION_TRIAL x={x} owner=6 time=10 RELOAD "
                      "due=100 lamps=6543210 water=6543210")
        with self.assertRaises(ValueError):
            inspect(lines, "unload")
        valid = inspect(lines + "\nREGION_TRIAL_UNLOADED both", "unload")
        self.assertTrue(ordered({"unload": valid}))


if __name__ == "__main__":
    unittest.main()
