"""候选构建不应使用错误版本的清单，也不应为离线模式向已有存档或缓存写入替代文件。"""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import upstream


class OfflineInputs(unittest.TestCase):
    def test_bound_files(self):
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            store = folder / "folia-server/.gradle/caches/paperweight"
            data, cache = store / "data", store / "taskCache"
            data.mkdir(parents=True)
            cache.mkdir()
            content = b"local input"
            jar = cache / "downloadServerJar.jar"
            jar.write_bytes(content)
            sha = hashlib.sha1(content).hexdigest()
            version = data / "McVersion.json"
            version.write_text(json.dumps({"id": upstream.VERSION, "downloads": {"server": {"sha1": sha}}}), "utf8")
            stamp = hashlib.sha1(version.read_bytes()).hexdigest()
            index = data / "McManifest.json"
            index.write_text(json.dumps({"versions": [{"id": upstream.VERSION, "sha1": stamp}]}), "utf8")
            locked = dict(manifestSha1=stamp, manifestSha256=hashlib.sha256(version.read_bytes()).hexdigest(),
                          manifestUpdates={}, serverSha1=sha, serverSha256=hashlib.sha256(content).hexdigest())
            with patch.dict(upstream.BASE, mojang=locked), patch.object(upstream, "gradle_launcher", return_value="gradle"), \
                    patch.object(upstream.subprocess, "run") as run:
                upstream.run_gradle(folder, ["assemble"], offline=True)
                command = run.call_args.args[0]
                self.assertIn("--offline", command)
                self.assertEqual(command.count("-x"), 3)
                for file in (version, jar, index):
                    original = file.read_bytes()
                    file.write_bytes(b'{"versions":[]}')
                    with self.assertRaises(ValueError):
                        upstream.run_gradle(folder, ["assemble"], offline=True)
                    file.write_bytes(original)
                self.assertEqual(run.call_count, 1)
                upstream.run_gradle(folder, ["assemble"])
                self.assertNotIn("-x", run.call_args.args[0])
