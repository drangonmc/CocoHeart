"""只用合成差异验证补丁清单，不依赖 Java 或真实游戏文件。"""
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'tools'))
import patch_review


class PatchReview(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.folder = Path(root.name)
        self.index = self.folder / 'README.md'
        self.index.write_text('', encoding='utf8')

    def add(self, theme, path):
        file = self.folder / (theme + '.patch')
        file.write_text(f'diff --git a/{path} b/{path}\n--- a/{path}\n+++ b/{path}\n@@ -1 +1 @@\n-a\n+b\n',
                        encoding='utf8')
        with self.index.open('a', encoding='utf8') as index:
            index.write(f'| [{theme}]({file.name}) | 修复 | — | — | 复查 |\n')
        return file

    def test_different_directories_can_share_basename(self):
        self.add('one', 'x/A.java')
        self.add('two', 'y/A.java')
        self.assertEqual(len(patch_review.checked_patches(self.folder)), 2)

    def test_same_file_is_rejected_even_with_disjoint_edits(self):
        self.add('one', 'x/A.java')
        second = self.add('two', 'x/A.java')
        second.write_text(second.read_text('utf8').replace('@@ -1 +1 @@', '@@ -20 +20 @@'), encoding='utf8')
        with self.assertRaisesRegex(ValueError, '重复修改'):
            patch_review.checked_patches(self.folder)

    def test_mixed_up_headers_are_rejected(self):
        file = self.add('one', 'x/A.java')
        file.write_text(file.read_text('utf8').replace('+++ b/x/A', '+++ b/x/B'), encoding='utf8')
        with self.assertRaisesRegex(ValueError, '文件头'):
            patch_review.checked_patches(self.folder)

    def test_stale_or_unclassified_index_is_rejected(self):
        self.add('one', 'x/A.java')
        row = self.index.read_text('utf8')
        for body in ('', row + row, row.replace('修复', '—'), row.replace('复查', ''), row.replace('one.patch', 'two.patch')):
            with self.subTest(body=body):
                self.index.write_text(body, encoding='utf8')
                with self.assertRaises(ValueError):
                    patch_review.checked_patches(self.folder)

    def test_parent_path_is_rejected(self):
        self.add('one', '../A.java')
        with self.assertRaisesRegex(ValueError, '源码目录'):
            patch_review.checked_patches(self.folder)
