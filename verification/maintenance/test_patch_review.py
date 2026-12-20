"""只用合成差异验证补丁清单，不依赖 Java 或真实游戏文件。"""
from pathlib import Path
import subprocess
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
        self.add('one', 'folia-server/src/minecraft/java/x/A.java')
        self.add('two', 'paper-server/src/main/java/y/A.java')
        self.assertEqual(len(patch_review.checked_patches(self.folder)), 2)

    def test_same_file_is_rejected_even_with_disjoint_edits(self):
        self.add('one', 'folia-server/src/minecraft/java/x/A.java')
        second = self.add('two', 'folia-server/src/minecraft/java/x/A.java')
        second.write_text(second.read_text('utf8').replace('@@ -1 +1 @@', '@@ -20 +20 @@'), encoding='utf8')
        with self.assertRaisesRegex(ValueError, '重复修改'):
            patch_review.checked_patches(self.folder)

    def test_mixed_up_headers_are_rejected(self):
        file = self.add('one', 'folia-server/src/minecraft/java/x/A.java')
        file.write_text(file.read_text('utf8').replace('+++ b/folia-server/src/minecraft/java/x/A', '+++ b/folia-server/src/minecraft/java/x/B'), encoding='utf8')
        with self.assertRaisesRegex(ValueError, '文件头'):
            patch_review.checked_patches(self.folder)

    def test_stale_or_unclassified_index_is_rejected(self):
        self.add('one', 'folia-server/src/minecraft/java/x/A.java')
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

    def test_reject_unparsed_second_target_and_missing_hunk(self):
        file = self.add('one', 'folia-server/src/minecraft/java/x/A.java')
        old = file.read_text('utf8')
        for dangerous in ['"a/other path" "b/other path"\n--- "a/other path"\n+++ "b/other path"',
                          'a/other path b/other path\n--- a/other path\n+++ b/other path',
                          'a/x.java b/x.java\nold mode 100644\nnew mode 100755']:
            with self.subTest(header=dangerous):
                extra = 'diff --git ' + dangerous + '\n@@ -1 +1 @@\n-a\n+b\n'
                file.write_text(old + extra, 'utf8')
                with self.assertRaises(ValueError):
                    patch_review.checked_patches(self.folder)
        for wrong in (old.split('@@')[0], old.replace('-1 +1', '-1,3 +1'), old + 'junk\n',
                      old.replace('\n-a\n+b', '\n a'), old.replace('diff --git ', 'diff --cc ')):
            with self.subTest(bad=wrong):
                file.write_text(wrong, 'utf8')
                with self.assertRaises(ValueError):
                    patch_review.checked_patches(self.folder)

    def test_file_markers_in_content_are_plain_java_lines(self):
        file = self.add('one', 'paper-api/src/main/java/x/Title.java')
        file.write_text(file.read_text('utf8').replace('\n-a\n+b\n', '\n--- a/old\n+++ b/note\n'), 'utf8')
        self.assertEqual(patch_review.checked_patches(self.folder), [file])

    def test_restrict_real_source_roots_and_case_collisions(self):
        for name in ('README.md', 'unlisted/Thing.java', 'folia-server/src/minecraft/resources/Thing.java',
                     'paper-api/src/main/java/x/data.txt', 'paper-server/src/main/java/x/../A.java'):
            file = self.add('one', name)
            with self.subTest(path=name):
                with self.assertRaises(ValueError):
                    patch_review.checked_patches(self.folder)
            file.unlink()
            self.index.write_text('', 'utf8')
        self.add('one', 'paper-api/src/main/java/x/Foo.java')
        self.add('two', 'paper-api/src/main/java/x/foo.java')
        with self.assertRaises(ValueError):
            patch_review.checked_patches(self.folder)

    def test_apply_both_orders_against_pristine_sources(self):
        file = self.add('one', 'folia-server/src/minecraft/java/x/A.java')
        source = {'folia-server/src/minecraft/java/x/A.java': b'a\n'}
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaises((ValueError, subprocess.CalledProcessError)):
                patch_review.verify_application([file], {next(iter(source)): b'changed\n'}, Path(temp))
            self.assertEqual(patch_review.verify_application([file], source, Path(temp))['paths'], 1)
