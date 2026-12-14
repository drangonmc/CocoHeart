"""防止总数正确、归属错误的结果误报为通过。"""
import unittest
from copy import deepcopy

from item_trial import MATERIAL, compare


def fixture():
    slots = {"race": ("chest", 0), "swap": ("chest", 1), "cursor": ("chest", 2),
             "denied": ("chest", 3), "hotbar": ("CocoA", 4), "death": ("CocoC", 6),
             "cart": ("cart", 0), "boat": ("boat", 0), "hopper": ("source", 0),
             "boatStay": ("boat", 5), "cartStay": ("cart", 5)}
    initial = {k: [[owner, slot, *MATERIAL[k]]] for k, (owner, slot) in slots.items()}
    moved = deepcopy(initial)
    for key, target in {"race": ["CocoB", 8], "swap": ["CocoA", 4], "cursor": ["CocoBCursor", 0],
                        "hotbar": ["chest", 1], "death": ["ground", 0], "boat": ["CocoA", 7],
                        "cart": ["CocoA", 8]}.items():
        moved[key][0][:2] = target
    moved["hopper"] = [["source", 0, "COPPER_INGOT", 16], ["target", 0, "COPPER_INGOT", 1]]
    read = deepcopy(moved)
    read["cursor"][0][0] = "CocoB"
    worlds = {"CocoA": "THE_END", "CocoB": "NORMAL", "CocoC": "NORMAL"}
    return {"seed": {"items": initial}, "players": {"worlds": worlds, "items": moved},
            "read": {"items": read, "worlds": worlds.copy()}}


class ItemTrialTests(unittest.TestCase):
    def test_correct(self):
        self.assertEqual(compare(fixture(), "players"), [])

    def test_wrong_owner_or_slot(self):
        for key, col, new in [("race", 0, "CocoA"), ("cursor", 0, "CocoA"), ("cartStay", 0, "boat"),
                              ("hotbar", 1, 0), ("swap", 2, "EMERALD"), ("hopper", 3, 17)]:
            with self.subTest(key=key):
                data = fixture()
                data["read"]["items"][key][0][col] = new
                self.assertIn(key, compare(data, "players"))

    def test_missing_and_duplicated(self):
        data = fixture()
        del data["read"]["items"]["death"]
        data["read"]["items"]["race"].extend(data["seed"]["items"]["race"])
        self.assertEqual(compare(data, "players"), ["death", "race"])

    def test_wrong_arrival_and_cursor(self):
        data = fixture()
        data["read"]["worlds"]["CocoA"] = "NORMAL"
        data["read"]["items"]["cursor"][0][1] = 8
        self.assertEqual(compare(data, "players"), ["cursor", "world"])

    def test_did_not_transfer(self):
        data = fixture()
        data["players"]["items"]["boat"] = data["seed"]["items"]["boat"]
        with self.assertRaises(ValueError):
            compare(data, "players")


if __name__ == "__main__":
    unittest.main()
