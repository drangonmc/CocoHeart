"""离线记录的归组和计时不能把别的线程或嵌套方法重复加进来。"""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
from logout_report import LEAVE, SAVE, TICK, Span, parse, readable, summarize


def samples():
    events = [Span(TICK, 7, 0, 40_000_000), Span(TICK, 9, 0, 40_000_000)]
    for i in range(3):
        base = i * 10_000_000
        events += [Span(LEAVE, 7, base, base + 9_000_000), Span(SAVE, 7, base, base + 8_000_000),
                   Span("playerForce", 7, base + 5_000_000, base + 8_000_000),
                   Span("playerForce", 9, base, base + 7_000_000)]
    return events


class LogoutTiming(unittest.TestCase):
    def test_same_thread_and_outermost_encoding(self):
        events = samples() + [Span("NbtIo.writeCompressed", 7, 0, 4_000_000),
                              Span("NbtIo.writeCompressed", 7, 500_000, 3_000_000)]
        group, = summarize(events, True)
        self.assertEqual(40, group["connectionMs"])
        self.assertEqual([3, 3, 3], [p["forceMs"] for p in group["players"]])
        self.assertEqual(4, group["players"][0]["encodeWriteMs"])

    def test_readable_excludes_other_regions_and_does_not_fill_missing_values(self):
        events = samples() + [Span("ServerStatsCounter.save", 7, 8_000_000, 9_000_000),
                              Span("BufferedWriter.close", 9, 8_200_000, 8_800_000)]
        text = readable(summarize(events, True))
        self.assertIn("共 3 次退出", text)
        self.assertIn("统计 1.00", text)
        self.assertIn("关闭 未测", text)
        self.assertIn("磁盘确认 3.00", text)
        with self.assertRaises(ValueError):
            readable([])

    def test_write_nested_open_and_slow_disk_by_thread(self):
        records = samples() + [
            Span("NbtIo.writeCompressed", 7, 0, 5_000_000),
            Span("NbtIo.writeCompressed", 7, 2_000_000, 5_000_000),
            Span("Files.newOutputStream", 7, 0, 1_500_000),
            Span("jdk.FileWrite", 7, 2_000_000, 4_000_000),
            Span("jdk.FileWrite", 9, 0, 5_000_000),
            Span("jdk.FileWrite", 7, 5_000_000, 7_000_000),
            Span("ServerStatsCounter.save", 7, 8_000_000, 9_000_000),
            Span("Files.move", 7, 8_000_000, 8_600_000),
            Span("Files.move", 7, 1_000_000, 2_000_000),
        ]
        group, = summarize(records, True)
        first, second, _ = group["players"]
        self.assertEqual((5, 1.5, 2, .6), (first["compressedTotalMs"], first["playerOpenMs"],
                                         first["playerLongWriteMs"], first["statisticsMoveMs"]))
        self.assertNotIn("playerLongWriteMs", second)
        self.assertIn("打开 未测", readable([group]))

    def test_two_complete_saves_and_directory_confirmation(self):
        direct = "PlayerDataStorage.cocoheart$save"
        events = [Span(TICK, 4, 0, 55_000_000), Span(LEAVE, 4, 0, 51_000_000),
                  Span(SAVE, 4, 500_000, 18_000_000), Span(direct, 4, 1_000_000, 17_000_000),
                  Span("playerForce", 4, 2_000_000, 4_000_000),
                  Span("SaveFile.rotate", 4, 6_000_000, 10_000_000),
                  Span("playerForce", 4, 7_000_000, 8_000_000),
                  Span("playerDirectoryForce", 4, 12_000_000, 15_000_000),
                  Span(direct, 4, 21_000_000, 49_000_000),
                  Span("playerForce", 4, 24_000_000, 28_000_000)]
        group, = summarize(events, True, expected=1)
        row, = group["players"]
        self.assertEqual((2, 44, 16, 28), (row["saveCount"], row["saveMs"], row["priorSaveMs"], row["lastSaveMs"]))
        self.assertEqual((2, 6, 1, 3), (row["playerForces"], row["forceMs"], row["backupForceMs"], row["directoryForceMs"]))
        self.assertIn("玩家档共 2 次", readable([group]))
        with self.assertRaises(ValueError):
            summarize(events[:-1], True, expected=1)
        with self.assertRaises(ValueError):
            summarize(events + [Span(direct, 4, 5_000_000, 40_000_000)], False, expected=1)

    def test_directory_path_is_not_a_player_or_ledger_file(self):
        for path in ["/srv/world/players/data", "players/data/", r"w\players\data"]:
            event = dict(type="jdk.FileForce", values=dict(path=path, startTime="2026-12-17T10:00:00Z", duration="PT0.2S"))
            self.assertEqual(parse(event).name, "playerDirectoryForce")
        event = dict(type="jdk.FileWrite", values=dict(path="/test/other.dat", startTime="2026-12-17T10:00:00Z", duration="PT0.004S"))
        self.assertEqual(parse(event).name, "otherWrite")

    def test_missing_or_double_confirmation(self):
        for events in [samples()[:-2], samples() + [samples()[4]]]:
            with self.assertRaises(ValueError):
                summarize(events, True)

    def test_simulated_latency_and_overlapping_pause_are_not_disk_io(self):
        group, = summarize(samples() + [Span("SaveFile.trialWait", 7, 0, 2_000_000),
                                        Span("jdk.GCPhasePause", -1, 39_000_000, 42_000_000)], True)
        self.assertEqual(1, group["gcOverlapMs"])
        self.assertEqual(2, group["players"][0]["simulatedMs"])
        self.assertEqual(3, group["players"][0]["forceMs"])

    def test_guard_confirmation_does_not_count_again_as_other_disk_time(self):
        for path, name in [("/root/cocoheart-trade-checks", "tradeDirectoryForce"),
                           (r"C:\world\players\cocoheart-trade-checks\1.nbt", "tradeFileForce")]:
            call = parse({"type": "jdk.FileForce", "values": {"path": path,
                          "startTime": "2026-12-19T00:00:00Z", "duration": "PT0.003S"}})
            self.assertEqual(call.name, name)
        group, = summarize(samples() + [
            Span("TradeGuard.confirm", 7, 500_000, 4_000_000),
            Span("tradeFileForce", 7, 1_000_000, 2_000_000),
            Span("tradeDirectoryForce", 7, 2_000_000, 3_000_000),
            Span("jdk.FileForce", 7, 3_000_000, 3_500_000),
            Span("jdk.FileForce", 7, 4_000_000, 5_000_000)], True)
        row = group["players"][0]
        self.assertEqual((3.5, 1, 1, 1), (row["tradeCheckMs"], row["tradeForceMs"],
                                         row["tradeDirectoryMs"], row["otherForceMs"]))
        self.assertEqual(row["tradeForces"], 1)
        self.assertEqual(row["tradeDirectoryForces"], 1)

    def test_trade_encoding_and_statistics_path_are_separate(self):
        group, = summarize(samples() + [
            Span("NbtIo.writeCompressed", 7, 0, 1_000_000),
            Span("TradeGuard.confirm", 7, 1_000_000, 4_500_000),
            Span("NbtIo.writeCompressed", 7, 1_000_000, 3_000_000),
            Span("ServerStatsCounter.save", 7, 8_000_000, 9_000_000),
            Span("FileUtil.createDirectoriesSafe", 7, 8_000_000, 8_700_000)], True)
        row = group["players"][0]
        self.assertEqual((row["encodeWriteMs"], row["tradeCheckMs"], row["statisticsPathMs"]), (1, 3.5, .7))

    def test_old_player_and_proof_reads_exclude_nested_confirmation(self):
        extra = [Span("TradeGuard.read", 7, 100_000, 300_000),
                 Span("TradeGuard.diskState", 7, 300_000, 600_000),
                 Span("TradeGuard.confirm", 7, 4_000_000, 7_000_000),
                 Span("TradeGuard.read", 7, 4_100_000, 4_700_000),
                 Span("TradeGuard.diskState", 9, 0, 7_000_000)]
        group, = summarize(samples() + extra, True)
        row = group["players"][0]
        self.assertEqual((row["tradeReads"], row["tradeReadMs"], row["oldPlayerReadMs"]), (2, .8, .3))
        self.assertEqual((row["tradeCheckMs"], row["tradeObservedMs"]), (3, 3.5))
        self.assertNotIn("tradeObservedMs", group["players"][1])
        self.assertIn("读取并解压旧档 未测", readable([group]))

    def test_partial_recording_never_passes_as_zero(self):
        with self.assertRaises(ValueError):
            summarize([], False, expected=None)
        with self.assertRaises(ValueError):
            summarize(samples()[2:], True)

    def test_distinct_rounds(self):
        events = [e for e in samples() if e.name != TICK]
        events.extend(Span(TICK, 7, base, base + 10_000_000) for base in range(0, 30_000_000, 10_000_000))
        self.assertEqual([1, 1, 1], [len(g["players"]) for g in summarize(events, True)])

    def test_distinguish_recovery_ledger_from_player_file(self):
        for path, expected in [("w/players/data/.cocoheart-1.tmp", "playerForce"),
                               (r"w\players\data\.cocoheart-2.tmp", "playerForce"),
                               ("w/data/.cocoheart-3.tmp", "jdk.FileForce")]:
            call = parse({"type": "jdk.FileForce", "values": {
                "path": path, "startTime": "2026-12-17T19:36:44.000000123+08:00",
                "duration": "PT0.000000456S", "eventThread": {"javaThreadId": 2}}})
            self.assertEqual(expected, call.name)
            self.assertEqual(123, call.start % 1000000000)
            self.assertEqual(456, call.end - call.start)
