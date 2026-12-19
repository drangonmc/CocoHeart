from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from plugin_check import conflicts, descriptor, details


class PluginInventory(unittest.TestCase):
    def test_names_permissions_and_cycle(self):
        a = details({"name": "A", "depend": ["B", "Missing"], "permissions": {"sample.use": {}}}, False)
        b = details({"name": "B", "depend": ["A"], "permissions": {"Sample.Use": {}}}, False)
        text = "\n".join(conflicts([a, b]))
        self.assertIn("缺少声明依赖 missing", text)
        self.assertIn("同名权限", text)
        self.assertIn("循环", text)

    def test_optional_alias_and_true_value(self):
        first = details({"name": "One", "provides": ["Alias"], "folia-supported": "true"}, False)
        second = details({"name": "Two", "dependencies": {"server": {
            "Optional": {"required": False}, "Alias": {"load": "BEFORE"}}}}, True)
        self.assertEqual(conflicts([first, second]), [])
        self.assertEqual(first["folia"], "未确认")
        self.assertIn("名称或别名重复", conflicts([first, first])[0])

    def test_descriptor_precedence_and_size(self):
        class Parser:
            @staticmethod
            def safe_load(text):
                return {"name": text}

        with TemporaryDirectory() as d:
            file = Path(d) / "test.jar"
            with ZipFile(file, "w") as z:
                z.writestr("plugin.yml", "Older")
                z.writestr("paper-plugin.yml", "Current")
            self.assertEqual(descriptor(file, Parser)["name"], "Current")
            with ZipFile(file, "w") as z:
                z.writestr("plugin.yml", b"x" * 524289)
            self.assertRaises(ValueError, descriptor, file, Parser)
