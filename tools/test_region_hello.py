"""检查离线示例构建的输入。插件是否工作另由两地真实回环服验证。"""
import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

import developer_kit
import reference

SOURCE = reference.ROOT / "examples/region-hello"
SPEC = importlib.util.spec_from_file_location("region_hello_build", SOURCE / "build.py")
example = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(example)


class RegionHelloBuildTest(unittest.TestCase):
    def libraries(self, folder, *, corrupt=False, duplicate=False, missing=False):
        jar = folder / "test.jar"
        entries = []
        with ZipFile(jar, "x") as z:
            for index, name in enumerate(sorted(example.API)):
                if index == 0 and missing:
                    continue
                body = name.encode()
                value = hashlib.sha256(body).hexdigest()
                entries.append(f"{value}\t{name}:1\ttest-{index}.jar")
                z.writestr(f"META-INF/libraries/test-{index}.jar", b"wrong" if corrupt else body)
            if duplicate:
                entries.append(entries[0])
            entries.append("not-used\tother:private:1\tserver.jar")
            z.writestr("META-INF/libraries.list", "\n".join(entries))
        return example.libraries(jar, folder)

    def test_ignores_unrelated_libraries_and_never_compiles_against_server(self):
        with tempfile.TemporaryDirectory() as tmp:
            got = self.libraries(Path(tmp))
            self.assertEqual(sorted(f.read_text("ascii") for f in got), sorted(example.API))
            self.assertNotIn("server.jar", [f.name for f in got])

    def test_mismatch_duplicate_and_missing_api_do_not_pass(self):
        for change in ("corrupt", "duplicate", "missing"):
            with self.subTest(change=change), tempfile.TemporaryDirectory() as tmp:
                self.assertRaises(ValueError, self.libraries, Path(tmp), **{change: True})

    def test_export_does_not_overwrite_a_project_directory(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            self.libraries(folder)
            output = folder / "api"
            example.export_api(folder / "test.jar", output)
            self.assertEqual({p.name for p in output.iterdir()}, {n.split(":")[1] + ".jar" for n in example.API})
            self.assertRaises(FileExistsError, example.export_api, folder / "test.jar", output)
            old = (output / "folia-api.jar").read_bytes()
            self.assertEqual(old, b"dev.folia:folia-api")

    def test_local_docs_do_not_depend_on_a_full_checkout(self):
        data = b"[built](evidence/release-1.0.0.json) [other](../CONTRIBUTING.md#api)"
        files = {"docs/evidence/release-1.0.0.json": b"{}"}
        resolved = developer_kit.link_sources("docs/release-build.md", data, files).decode()
        self.assertIn("[built](evidence/release-1.0.0.json)", resolved)
        self.assertIn("https://github.com/drangonmc/CocoHeart/blob/", resolved)
        self.assertTrue(resolved.endswith("/CONTRIBUTING.md#api)"))
