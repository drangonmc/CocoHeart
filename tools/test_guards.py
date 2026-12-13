"""检查验收程序本身能否拒绝看似成功的错误结果。这里不启动服务端。"""
from pathlib import Path
import tempfile
import unittest

import reference
import reliability
from storage_trial import inventory, verify_log


class GuardTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.log = self.folder / "trial.log"
        self.world_id = "11111111-2222-3333-4444-555555555555"
        self.receipt = f"[CocoHeartStorageCheck] COCOHEART_STORAGE_OK read {self.world_id}"
        self.valid = "\n".join([
            f"Loading Folia {reference.VERSION}-{reference.FOLIA['build']}-ver",
            "Starting Minecraft server on 127.0.0.1:0",
            "Done (1s)", self.receipt, "Stopping server", "Saved all worlds",
        ])

    def test_control(self):
        self.log.write_text(self.valid, encoding="utf-8")
        self.assertEqual(verify_log(self.log, "read", 0), self.world_id)

    def test_reject_false_success(self):
        for problem, changed in {
            "旧版冒充新版": self.valid.replace("Folia", "Lophine"),
            "对外监听": self.valid.replace("127.0.0.1", "0.0.0.0"),
            "未完成启动": self.valid.replace("Done (1s)", ""),
            "保存未完成": self.valid.replace("Saved all worlds", ""),
            "读回时重新写入": self.valid.replace(" read ", " write "),
            "重复回执": self.valid + "\n" + self.receipt,
            "无回执": self.valid.replace(self.receipt, ""),
            "其他插件回执": self.valid.replace("CocoHeartStorageCheck", "OtherPlugin"),
            "先成功再报错": self.valid + "\n[12:00:00 ERROR]: save failed",
            "地区任务异常只记为警告": self.valid + "\n[WARN]: [CocoHeartStorageCheck] task generated an exception",
        }.items():
            with self.subTest(problem=problem):
                self.log.write_text(changed, encoding="utf-8")
                with self.assertRaises(RuntimeError):
                    verify_log(self.log, "read", 0)

    def test_reject_abnormal_exit(self):
        self.log.write_text(self.valid, encoding="utf-8")
        with self.assertRaises(RuntimeError):
            verify_log(self.log, "read", 1)

    def test_reject_incomplete_backup(self):
        (self.folder / "level.dat").write_bytes(b"test")
        with self.assertRaises(ValueError):
            inventory(self.folder)

    def test_reject_wrong_file(self):
        self.log.write_bytes(b"wrong file")
        with self.assertRaises(ValueError):
            reference.check_file(self.log, reference.FOLIA["sha256"])

    def test_suite_rejects_missing_ambiguous_and_unrelated_reports(self):
        sample = str(reference.WORK / "regions-test")
        self.assertEqual(reliability.trial_directory(sample, "regions-"), Path(sample))
        for output in ("", sample + "\n" + sample, sample + "/other", str(reference.WORK / "player-test")):
            with self.subTest(output=output):
                with self.assertRaises(ValueError):
                    reliability.trial_directory(output, "regions-")


if __name__ == "__main__":
    unittest.main()
