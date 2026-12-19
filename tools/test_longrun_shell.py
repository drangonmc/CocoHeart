"""Shell 可以在版本检查失败时换解释器，绝不能在一次试验退出后重开。"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import longrun_kit


SHELL = shutil.which("sh")
if not SHELL and os.name == "nt" and shutil.which("git"):
    candidate = Path(shutil.which("git")).resolve().parents[1] / "bin/sh.exe"
    if candidate.is_file():
        SHELL = str(candidate)


@unittest.skipUnless(SHELL, "需要 POSIX Shell")
class ShellEntryTest(unittest.TestCase):
    def execute(self, python3, python, msys=""):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "space here"
            root.mkdir()
            for name, status in (("python3", python3), ("python", python)):
                # 用临时命令记录每个参数，不会碰本机解释器或启动 Java。
                wrapper = root / name
                wrapper.write_text('#!/bin/sh\n'
                                   f'if [ "$1" = "-I" ]; then echo "probe {name}"; exit {status}; fi\n'
                                   f'echo "run {name}"\n'
                                   'for arg in "$@"; do echo "arg=$arg"; done\nexit 70\n',
                                   encoding="ascii", newline="\n")
                wrapper.chmod(0o700)
            script = root / "Longrun.sh"
            raw = longrun_kit.shell_entry("longrun.py").replace("set -eu", 'set -eu\nMSYSTEM=' + msys)
            raw = raw.replace('cd "$(dirname "$0")"', 'cd "$(dirname "$0")"\nPATH="$PWD:$PATH"; export PATH')
            script.write_text(raw, encoding="ascii", newline="\n")
            p = subprocess.run([SHELL, script.name, "start", "two words"], cwd=root, capture_output=True,
                               text=True, encoding="utf8", errors="replace", timeout=12)
            return p.returncode, p.stdout.splitlines()

    def test_missing_first_interpreter_or_both_missing(self):
        code, lines = self.execute(49, 0)
        self.assertEqual(code, 70)
        self.assertEqual(lines[:3], ["probe python3", "probe python", "run python"])
        self.assertEqual(lines[-3:], ["arg=longrun.py", "arg=start", "arg=two words"])
        self.assertEqual(self.execute(1, 1), (3, ["probe python3", "probe python"]))

    def test_preserve_game_exit_without_second_run(self):
        for system, first in (("", "python3"), ("MINGW64", "python")):
            code, lines = self.execute(0, 0, system)
            self.assertEqual(code, 70)
            self.assertEqual([line for line in lines if not line.startswith("arg=")], ["probe " + first, "run " + first])
