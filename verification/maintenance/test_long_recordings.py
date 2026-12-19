"""旧记录、异常退出、超长等待和备份复制必须各自显示，不能影响正常记录。"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import logout_report as report


def span(name, start, end, thread=1):
    return report.Span(name, thread, start * 1_000_000, end * 1_000_000)


def duration(value):
    return report.parse({"type": "jdk.FileForce", "values": dict(startTime="2026-12-19T10:00:00Z",
                                                                  duration=value)}).ms()


class LongRecordings(unittest.TestCase):
    def test_minutes_hours_and_malformed(self):
        self.assertEqual(duration("PT1M5.2S"), 65200)
        self.assertEqual(duration("PT2H"), 7200000)
        self.assertEqual(duration("PT1H4M0.000123S"), 3840000.123)
        for value in ("PT", "PT-1S", "P1M", "PT20S99S"):
            with self.assertRaises(ValueError):
                duration(value)

    def test_partial_does_not_destroy_complete_rows(self):
        events = [span(report.TICK, 0, 100), span(report.LEAVE, 0, 90), span(report.SAVE, 10, 50),
                  span("playerForce", 14, 20), span(report.LEAVE, 120, 180),
                  span(report.TICK, 200, 290), span(report.LEAVE, 210, 240)]
        result = report.summarize(events, False, expected=None)
        self.assertEqual(len(result), 3)
        self.assertEqual(result[0]["players"][0]["saveMs"], 40)
        self.assertNotIn("saveMs", result[1]["players"][0])
        text = report.readable(result)
        self.assertIn("未找到连接时段", text)
        self.assertIn("未记录到完整保存", text)
        self.assertNotIn("玩家档 0.00", text)
        with self.assertRaises(ValueError):
            report.summarize(events, True, expected=3)

    def test_per_write_backup_fallback_and_time_outside_writes(self):
        events = [span(report.TICK, 0, 520), span(report.LEAVE, 0, 500),
                  span(report.SAVE, 10, 110), span("Files.createTempFile", 10, 15), span("FileChannel.open", 16, 21),
                  span("playerForce", 22, 27), span("SaveFile.rotate", 28, 70),
                  span("Files.createTempFile", 29, 35), span("FileChannel.open", 35, 42),
                  span("playerForce", 42, 46), span("Files.move", 46, 50),
                  span("SaveFile.confirmDirectory", 50, 69), span("FileChannel.open", 50, 54),
                  span("playerDirectoryForce", 54, 65), span("Files.move", 70, 73),
                  span("SaveFile.confirmDirectory", 73, 100), span("FileChannel.open", 74, 79),
                  span("playerDirectoryForce", 79, 96), span(report.SAVE, 360, 460), span("playerForce", 400, 416)]
        result = report.summarize(events, True, expected=1)
        row = result[0]["players"][0]
        self.assertEqual((row["saveMs"],row["betweenSaveMs"],row["afterSaveMs"]), (200,250,40))
        self.assertEqual([s["forceMs"] for s in row["writes"]], [5,16])
        self.assertEqual((row["tempMs"],row["channelOpenMs"],row["playerMoveMs"]), (5,5,3))
        self.assertEqual((row["directoryForceMs"],row["backupDirectoryForceMs"],row["directoryCount"]), (17,11,1))
        self.assertEqual((row["backupTempMs"],row["backupMoveMs"],row["backupChannelOpenMs"]), (6,4,7))
        self.assertEqual(row["backupForceMs"], 4)
        self.assertIn("两次之间",report.readable(result))

    def test_missing_confirmation_is_not_proof_of_a_failure(self):
        events = [span(report.TICK, 0, 60), span(report.LEAVE, 0, 40), span(report.SAVE, 10, 20)]
        self.assertIn("无法确认", report.readable(report.summarize(events, False, expected=None)))
        with self.assertRaises(ValueError):
            report.summarize(events, True, 1)
