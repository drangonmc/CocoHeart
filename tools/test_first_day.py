"""首日只认同一角色真实游戏步骤。服务发现告警单列，缺动作或存盘证据不能通过。"""
import unittest

import first_day as day


class FirstDayTest(unittest.TestCase):
    def sample(self, phase="return"):
        server = "\n".join(f"[00:00:0{i} INFO]: [FirstDayWitness] DAY {phase} {1000+i*100} {s}"
                           for i, s in enumerate(["join 3 64 9", "open FURNACE", "open CHEST",
                                                  "quit 0 0 0", day.STOCK]))
        client = "\n".join(f"[Render thread/INFO]: [STDOUT]: DAY_CLIENT {1020+i*50} {s}"
                           for i, s in enumerate(["ready 3 64 9", "ok home 2", "ok use 0", "ok furnace_empty 9",
                                                  "ok use 0", "ok verify_chest 6", "ok ready_to_leave 0", "done"]))
        return server, client

    def test_services_unavailable_does_not_erase_a_successful_local_session(self):
        server, client = self.sample()
        client = "[11:00:00] [Minecraft Services Discovery/WARN]: Failed to connect\n" + client
        evidence = day.analyze(server, "return", 900, client)
        self.assertEqual(evidence["serviceDiscoveryWarnings"], 1)
        self.assertEqual(evidence["joinToControlMs"], 20)
        self.assertEqual(evidence["stock"], day.STOCK)

    def test_reject_incomplete_return_or_wrong_inventory(self):
        server, client = self.sample()
        for malformed in (server.replace("quit 0", "quit 1"), server.replace("stock chest=2", "stock chest=3"),
                          server.replace("open FURNACE", "open CHEST"), server.replace("open CHEST", "break STONE"),
                          server + "\n" + server, server.replace("join 3", "join 9"),
                          server + "\n[FirstDayWitness] DAY return 2000 quit 1 0 0",
                          server + "\n[FirstDayWitness] DAY return 2000 stock chest=3"):
            self.assertRaises(ValueError, day.analyze, malformed, "return", 900, client)
        for bad in (client.replace(" done", " abort"), client.replace("verify_chest", "skip"),
                    client.replace("furnace_empty", "skip"), client + "\nDAY_ERROR premature leave",
                    client + "\n[Render thread/ERROR]: Failed to connect to the server"):
            self.assertRaises(ValueError, day.analyze, server, "return", 900, bad)

    def test_reopening_cannot_supply_missing_first_day_actions(self):
        server, client = self.sample("play")
        self.assertRaises(ValueError, day.analyze, server, "play", 900, client)

    def test_readback_must_be_a_revisit_to_the_first_day(self):
        stats = {
            "minecraft:mined": {"minecraft:oak_log": 7, "minecraft:stone": 8},
            "minecraft:picked_up": {"minecraft:oak_log": 7, "minecraft:cobblestone": 8},
            "minecraft:crafted": {"minecraft:charcoal": 2, "minecraft:wooden_pickaxe": 1, "minecraft:stick": 4,
                                  "minecraft:furnace": 1, "minecraft:crafting_table": 1, "minecraft:oak_planks": 20,
                                  "minecraft:chest": 1},
            "minecraft:used": {"minecraft:wooden_pickaxe": 8},
            "minecraft:custom": {"minecraft:open_chest": 2, "minecraft:interact_with_furnace": 2},
        }
        story = {name: {"done": True} for name in ("minecraft:story/root", "minecraft:story/mine_stone")}
        self.assertEqual(day.progress("play", stats, story)["chestOpens"], 2)
        self.assertRaises(ValueError, day.progress, "return", stats, story)
        stats["minecraft:custom"] = {"minecraft:open_chest": 3, "minecraft:interact_with_furnace": 3}
        self.assertEqual(day.progress("restore", stats, story)["chestOpens"], 3)
        self.assertRaises(ValueError, day.progress, "restore", stats, {})
        stats["minecraft:crafted"]["minecraft:charcoal"] = 4
        self.assertRaises(ValueError, day.progress, "restore", stats, story)

    def test_refuse_a_revisit_without_a_use_or_with_new_crafting(self):
        server, client = self.sample()
        self.assertRaises(ValueError, day.analyze, server, "return", 900, client.replace("ok use ", "ok skip "))
        self.assertRaises(ValueError, day.analyze, server, "return", 900, client.replace("ok home ", "ok make "))

    def test_separate_fuel_from_fire_and_output(self):
        moves = [(30, "ok oven 1"), (120, "fuel"), (217, "burning"),
                 (10190, "ok first_charcoal 1"), (20175, "ok second_charcoal 1")]
        self.assertEqual(day.smelt_times(moves), dict(fuelToLitMs=97, fuelToFirstMs=10070, fuelToSecondMs=20055))
        for wrong in (moves[1:], moves[:2] + moves[3:], moves + [(20200, "fuel")],
                      moves[:2] + [(20, "burning")] + moves[3:]):
            self.assertRaises(ValueError, day.smelt_times, wrong)
