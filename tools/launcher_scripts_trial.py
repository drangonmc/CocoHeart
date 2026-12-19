"""在 Windows 上复测自检和启动诊断，绝不在用户的开服目录执行脚本。"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

import candidate
import reference


def script(home, name, flags):
    source = reference.ROOT / "launcher" / name
    (home / name).write_bytes(source.read_bytes().replace(b"\r\n", b"\n").replace(b"\n", b"\r\n"))
    return subprocess.run(["cmd.exe", "/d", "/c", name], cwd=home, creationflags=flags,
                          input=b"\r\n", timeout=35, capture_output=True)


def run(folder):
    if os.name != "nt":
        raise RuntimeError("本试验用于 Windows")
    jar, _ = candidate.verified_jar(folder)
    root = Path(tempfile.mkdtemp(prefix="windows-check-", dir=reference.WORK))
    print(root, flush=True)
    for mode, flags in [("normal", 0), ("background", subprocess.CREATE_NO_WINDOW)]:
        home = root / mode
        home.mkdir()
        shutil.copyfile(jar, home / jar.name)
        outcome = script(home, "Check-CocoHeart.cmd", flags)
        if outcome.returncode != 2 or "缺失 105" not in outcome.stdout.decode("utf8", errors="replace"):
            raise ValueError("空目录自检没有正确报告 " + mode)
        if {p.name for p in home.iterdir()} != {jar.name, "Check-CocoHeart.cmd"}:
            raise ValueError("自检不应写入文件")
        # 只破坏本轮新副本，触发启动错误，确认仍然能写出诊断信息。
        (home / jar.name).write_bytes(b"invalid")
        error = script(home, "Start-CocoHeart.cmd", flags)
        files = list(home.glob("CocoHeart-start-*.log"))
        if error.returncode != 1 or len(files) != 1 or jar.name not in files[0].read_text("utf8", errors="replace"):
            raise ValueError("未保留损坏文件诊断 " + mode)
        print("SCRIPT_OK", mode, "missing=2 invalid=1 log=1")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args().candidate)
