"""交付前从成品确认版本。开发入口仍能构建原来的开发包。"""
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import candidate
import first_day_package
import launcher
import longrun_kit
import reference


class ReleaseTest(unittest.TestCase):
    def manifest(self, release, more=b""):
        source, output = io.BytesIO(), io.BytesIO()
        with ZipFile(source, "x") as jar:
            jar.writestr("META-INF/MANIFEST.MF",
                         b"Manifest-Version: 1.0\r\nMain-Class: io.papermc.paperclip.Main\r\n" + more + b"\r\n")
            jar.writestr("META-INF/versions.list", b"exact input")
        with ZipFile(source) as original, ZipFile(output, "x") as jar:
            launcher.copy_paperclip(original, jar, release=release)
        with ZipFile(output) as jar:
            self.assertEqual(jar.read("META-INF/versions.list"), b"exact input")
            return jar.read("META-INF/MANIFEST.MF").split(b"\r\n\r\n")[0].splitlines()

    def test_product_and_game_versions_are_distinct(self):
        fields = self.manifest(True)
        self.assertIn(b"Implementation-Version: 1.0.0", fields)
        self.assertIn(b"Specification-Version: 31", fields)
        self.assertIn(b"Minecraft-Version: 26.3", fields)
        self.assertNotIn(b"Implementation-Version: 1.0.0", self.manifest(False))
        self.assertRaises(ValueError, self.manifest, True, b"Implementation-Version: other\r\n")

    def test_build_number_is_numeric_and_dev_stays_independent(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            folder = root / "folia-server"
            folder.mkdir()
            script = folder / "build.gradle.kts"
            raw = '''"Brand-Name" to "Folia"
"Brand-Id" to "papermc:folia"
"Implementation-Title" to "Folia"
"Implementation-Version" to implementationVersion
"Build-Number" to (build ?: "")
"Build-Time" to buildTime.toString()
'''
            for release in (True, False):
                script.write_text(raw, "utf8")
                candidate.identify_build(root, {"input": "abc"}, release=release)
                result = script.read_text("utf8")
                self.assertIn('"Brand-Name" to "CocoHeart"', result)
                self.assertIn('"CocoHeart-Patches"', result)
                self.assertEqual('"Build-Number" to "1"' in result, release)
                self.assertEqual('"Implementation-Version" to "1.0.0"' in result, release)
            script.write_text(raw.replace("Build-Number", "Unknown"), "utf8")
            self.assertRaises(ValueError, candidate.identify_build, root, {}, release=True)

    def test_saved_name_is_pinned_to_the_matching_build(self):
        self.assertEqual(candidate.jar_name({}), "CocoHeart-26.3-dev.jar")
        release = {"release": "1.0.0", "build": 1, "sourceDate": reference.BASE["release"]["sourceDate"]}
        self.assertEqual(candidate.jar_name(release), "CocoHeart-1.0.0-MC26.3.jar")
        for mismatch in (dict(release, release="1.0.1"), dict(release, build=3),
                         dict(release, file="../arbitrary.jar"), {"file": "CocoHeart-1.0.0-MC26.3.jar"}):
            self.assertRaises(ValueError, candidate.jar_name, mismatch)

    def test_release_identity_covers_inner_manifest_and_time(self):
        data = dict(release="1.0.0", build=1, sourceDate=reference.BASE["release"]["sourceDate"], patches={"sample": "abc"})
        current = hashlib.sha256(json.dumps(data["patches"], sort_keys=True).encode()).hexdigest()
        attrs = ("Manifest-Version: 1.0\r\nBrand-Id: hotcoco:cocoheart\r\nBrand-Name: CocoHeart\r\n"
                 "Implementation-Title: CocoHeart\r\nImplementation-Version: 1.0.0\r\nBuild-Number: 1\r\n"
                 f"Build-Time: {data['sourceDate']}\r\nCocoHeart-Patches: {current[:42]}\r\n {current[42:]}\r\n\r\n")
        candidate.check_inner(attrs.encode(), data)
        for wrong in (attrs.replace("1.0.0", "DEV"), attrs.replace(data["sourceDate"], "1970-01-01T00:00:00Z"),
                      attrs.replace("Number: 1", "Number: 2"), attrs.replace(current[:42], "0" * 42),
                      attrs.replace("Brand-Name: CocoHeart", "Brand-Name: Folia")):
            self.assertRaises(ValueError, candidate.check_inner, wrong.encode(), data)
        self.assertRaises(ValueError, candidate.jar_name, dict(data, sourceDate="2000-01-01T00:00:00Z"))

    def test_only_matching_scripts_can_ship(self):
        name = "CocoHeart-1.0.0-MC26.3.jar"
        for file in first_day_package.SCRIPTS:
            body = launcher.script(file, name)
            self.assertIn(name.encode(), body)
            self.assertNotIn(b"-dev.jar", body)
        with tempfile.TemporaryDirectory() as d, patch.object(candidate, "verified_jar",
                return_value=(Path(d) / name, {"release": "1.0.0"})):
            self.assertRaises(ValueError, longrun_kit.assemble, Path(d) / "out", Path(d), Path(d) / "recorder")
