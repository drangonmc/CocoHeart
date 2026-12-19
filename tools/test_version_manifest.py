import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import reference


class ManifestPair(unittest.TestCase):
    def test_exact_file_and_matching_index(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "version.json"
            index = path.with_name("index.json")
            locked = reference.BASE["mojang"]
            def version(i):
                body = {"id": reference.VERSION, "downloads": {"server": {"sha1": locked["serverSha1"]}},
                        "assetIndex": {"id": i}}
                return json.dumps(body).encode()

            old, new = version(1), version(2)
            def digests(data):
                return hashlib.sha1(data).hexdigest(), hashlib.sha256(data).hexdigest()

            a, b = digests(old)
            c, d = digests(new)
            with patch.dict(locked, manifestSha1=a, manifestSha256=b, manifestUpdates={c: d}):
                for data, key in [(old, a), (new, c)]:
                    path.write_bytes(data)
                    index.write_text(json.dumps({"versions": [{"id": reference.VERSION, "sha1": key}]}), "utf8")
                    self.assertEqual(reference.version_manifest(path, index), json.loads(data))
                    path.write_bytes(old if data == new else new)
                    self.assertRaises(ValueError, reference.version_manifest, path, index)
                path.write_bytes(version(3))
                self.assertRaises(ValueError, reference.version_manifest, path)
                path.write_bytes(new)
                with patch.dict(locked, manifestUpdates={c: b}):
                    self.assertRaises(ValueError, reference.version_manifest, path)
                with patch.dict(locked, serverSha1="0"*40):
                    self.assertRaises(ValueError, reference.version_manifest, path)
