"""离线检查必须拒绝读错程序、拼接输出或在存档里创建临时目录。"""
from contextlib import redirect_stdout
import hashlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

import content_check as review


class ContentCheckTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.base = Path(folder.name)
        self.world = self.base / "do-not-echo-player"
        self.world.mkdir()
        self.core = self.base / review.CORE
        self.core.write_bytes(b"test")
        self.spec = dict(sha256=hashlib.sha256(b"test").hexdigest(), serverSha256="f" * 64)
        (self.base / "candidate.json").write_text(json.dumps(self.spec), "utf8")
        for folder in ("versions", "libraries"):
            (self.base / folder).mkdir()

    def call(self, raw):
        output = io.StringIO()
        with (patch.object(review, "classpath", return_value="verified"),
              patch.object(review, "process", return_value=raw) as invoked,
              patch.object(sys, "argv", ["content_check.py", str(self.world), "--candidate", str(self.base), "--json"]),
              redirect_stdout(output)):
            code = review.main()
        text = output.getvalue()
        self.assertNotIn("do-not-echo-player", text)
        self.assertNotIn(str(self.base), text)
        self.assertFalse(list(self.world.iterdir()))
        return code, json.loads(text), invoked

    def test_findings_preserve_scope(self):
        for finding in review.MESSAGES:
            status, data, run = self.call(b"do-not-echo-player\nCONTENT_CHECK " + finding.encode() + b" 2200000\r\n")
            self.assertEqual(status, 0 if finding == "CLEAR" else 2)
            self.assertEqual(data["finding"], finding)
            self.assertEqual(data["blocked"], status != 0)
            self.assertFalse(data["targetAccepted"])
            self.assertEqual(data["scanMs"], 2.2)
            command, temp = run.call_args.args
            self.assertNotIn("-jar", command)
            self.assertNotEqual(temp, self.world)
            self.assertFalse(temp.exists())

    def test_release_and_dev_in_same_folder_use_declared_program(self):
        release = "CocoHeart-1.0.0-MC26.3.jar"
        (self.base / release).write_bytes(b"test")
        self.core.write_bytes(b"old dev")
        info = dict(self.spec, file=release, release="1.0.0", build=1, sourceDate="2026-12-20T14:48:38Z")
        manifest = self.base / "candidate.json"
        manifest.write_text(json.dumps(info), "utf8")
        self.assertEqual(self.call(b"CONTENT_CHECK CLEAR 10\n")[0], 0)
        for bad in (dict(info, file=review.CORE), dict(info, file="../" + release),
                    dict(info, release="1.0.1"), dict(info, build=True), dict(self.spec, file=release)):
            manifest.write_text(json.dumps(bad), "utf8")
            code, data, invoked = self.call(b"CONTENT_CHECK CLEAR 10\n")
            self.assertEqual(code, 1)
            self.assertTrue(data["blocked"])
            invoked.assert_not_called()
        manifest.write_text(json.dumps(info), "utf8")
        self.core.write_bytes(b"test")
        (self.base / release).write_bytes(b"wrong release")
        code, _, invoked = self.call(b"CONTENT_CHECK CLEAR 10\n")
        self.assertEqual(code, 1)
        invoked.assert_not_called()

    def test_reject_bad_or_ambiguous_output(self):
        for raw in (b"", b"CONTENT_CHECK CLEAR 123\nCONTENT_CHECK ITEM 4\n",
                    b"probe CONTENT_CHECK CLEAR 123\n", b"CONTENT_CHECK UNHANDLED 0\n",
                    b"CONTENT_CHECK CLEAR 0 extra\n"):
            status, data, _ = self.call(raw)
            self.assertEqual(status, 1)
            self.assertTrue(data["blocked"])

    def test_invalid_inputs_do_not_launch(self):
        with patch.object(review.tempfile, "gettempdir", return_value=str(self.world)):
            status, data, run = self.call(b"")
            self.assertEqual(status, 1)
            run.assert_not_called()
        self.core.write_bytes(b"other-version")
        status, data, run = self.call(b"")
        self.assertTrue(data["blocked"])
        self.assertEqual(status, 1)
        run.assert_not_called()

    def test_missing_explicit_cache_never_silently_replaced(self):
        with patch.object(review, "process") as process:
            with self.assertRaisesRegex(review.Invalid, "指定的缓存"):
                review.check(self.world, self.base, self.base / "missing")
            process.assert_not_called()

    def test_archived_world_and_combined_reviews(self):
        evidence = Path(__file__).resolve().parents[1] / "docs/evidence"
        report = json.loads((evidence / "legacy-review.json").read_text("utf8"))
        guard = json.loads((evidence / "legacy-content.json").read_text("utf8"))
        self.assertEqual(report["program"], guard["program"])
        self.assertEqual(report["offline"]["program"], guard["program"])
        cases = report["offline"]["cases"]
        self.assertEqual(len(cases), 14)
        for k in ("plain", "valid-nether", "valid-end"):
            self.assertEqual((cases[k]["finding"], cases[k]["code"]), ("CLEAR", 0))
        self.assertEqual(cases["items"]["finding"], "ITEM")
        self.assertEqual(cases["calendar"]["finding"], "BLOCK")
        for name, row in cases.items():
            self.assertGreater(row["unchanged"], 0)
            self.assertEqual(row["code"], 0 if row["finding"] == "CLEAR" else 2, name)
        data = report["combined"]
        self.assertTrue(data["sibling"]["blocked"])
        self.assertFalse(data["main"]["blocked"])
        self.assertEqual([data[k] for k in ("directoryOnly", "withContent", "wrongCache", "oldProgram")], [0, 2, 1, 1])
        self.assertEqual(data["minimumBytes"], 6602159)
