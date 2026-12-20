"""两个人的物品格位分开核对。允许不同获胜者，不接受合计正确却在重开后换了人。"""
import hashlib
import json
import unittest

import shared_chest as trial


class SharedChestTest(unittest.TestCase):
    def test_one_charcoal_can_have_either_winner(self):
        for owner, guest in ((1, 1), (0, 2)):
            pair = [{"coal": owner, "plank": 0}, {"coal": guest, "plank": 1}]
            trial.verify_stock(pair, pair)
        for owner, guest in ((2, 0), (1, 2), (0, 1)):
            pair = [{"coal": owner, "plank": 0}, {"coal": guest, "plank": 1}]
            self.assertRaises(ValueError, trial.verify_stock, pair, pair)

    def test_losing_a_plank_or_changing_owners_on_restart_fails(self):
        original = [{"coal": 1, "plank": 1}, {"coal": 1, "plank": 0}]
        for other in ([{"coal": 1, "plank": 0}, {"coal": 1, "plank": 0}],
                      [{"coal": 0, "plank": 1}, {"coal": 2, "plank": 0}],
                      [{"coal": 1, "plank": 1, "slot": 3}, {"coal": 1, "plank": 0}]):
            self.assertRaises(ValueError, trial.verify_stock, original, other)
        self.assertRaises(ValueError, trial.verify_stock, other[:1], other[:1])

    def test_early_or_incomplete_competition_cannot_pass(self):
        home = {"two": 2, "empty": 101, "one": 410, "claim": 801, "placed": 2301, "gone": 5321}
        guest = {"two": 4, "take": 80, "replace": 380, "claim": 816, "saw": 2355, "start": 3001, "broke": 5311}
        result = trial.waits(home, guest)
        self.assertEqual(result["otherSawTakenMs"], 21)
        self.assertEqual(result["claimGapMs"], 15)
        for altered in (dict(guest, claim=920), dict(guest, take=102), dict(guest, saw=2300), dict(guest, start=5325)):
            self.assertRaises(ValueError, trial.waits, home, altered)

    def test_no_mixed_backups(self):
        manifest = {"one": "a"}
        report = {"backupFiles": 1, "backup": hashlib.sha256(json.dumps(manifest, sort_keys=True).encode()).hexdigest()}
        trial.check_origin(report, manifest)
        self.assertRaises(ValueError, trial.check_origin, report, {"one": "b"})
        self.assertRaises(ValueError, trial.check_origin, dict(report, backupFiles=2), manifest)

    def test_mutation_on_restart_or_extra_event_is_refused(self):
        events = ["at_home", "together", "view_friend", "verified_empty", "inventory", "view_end", "wait_leave"]
        trial.check_steps(events, "again", True)
        for wrong in (events + ["take"], events + ["inventory"], events[:-1], events + ["claim"]):
            self.assertRaises(ValueError, trial.check_steps, wrong, "again", True)

    def test_both_cannot_claim_the_last_piece_even_temporarily_at_close(self):
        after = [{"coal": 1, "plank": 0, "slots": {"0": "minecraft:charcoal 1 0"}},
                 {"coal": 1, "plank": 1, "slots": {"0": "minecraft:charcoal 1 0"}}]
        first = [dict(after[0], plank=1), dict(after[1], plank=0)]
        trial.check_closed(first, after)
        for changed in (dict(first[1], coal=2), dict(first[1], slots={"1": "minecraft:charcoal 1 0"})):
            self.assertRaises(ValueError, trial.check_closed, [first[0], changed], after)
