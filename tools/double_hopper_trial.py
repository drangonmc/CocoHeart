"""两个跨区块双箱通过真实漏斗搬运，只保存一边再中断新建试验进程，重开两次核对。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import reference
import region_trial
import storage_trial


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def run(candidate):
    server, brand = region_trial.select_server(candidate)
    root = Path(tempfile.mkdtemp(prefix="double-hopper-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    source = reference.SOURCES / "java/cn/hotcoco/cocoheart/verify/DoubleHopperTrial.java"
    classes = root / "classes"
    subprocess.run(["javac", "-proc:none", "--release", "25", "-encoding", "utf8", "-cp", reference.classpath(),
                    "-d", classes, source], check=True, timeout=90)
    plugin = root / "double-hopper.jar"
    with ZipFile(plugin, "x") as jar:
        jar.writestr(ZipInfo("plugin.yml"), "name: DoubleHopperTrial\nversion: '1'\napi-version: '26.3'\n"
                     "main: cn.hotcoco.cocoheart.verify.DoubleHopperTrial\nfolia-supported: true\n")
        for cls in sorted(classes.rglob("*.class")):
            jar.writestr(ZipInfo(cls.relative_to(classes).as_posix()), cls.read_bytes())
    world = "cocoheart_trial_double_hopper"
    result = dict(program=sha(server), plugin=sha(plugin), runs={}, passed=False, targetAccepted=False)
    for side, disk in (("source", [25, 0, 0]), ("target", [24, 16, 16])):
        folder = root / side
        home = folder / "test"
        storage_trial.new_server(home, world)
        (home / "plugins").mkdir()
        (home / "plugins" / plugin.name).write_bytes(plugin.read_bytes())
        rows = result["runs"][side] = {}
        for step in ("seed", side, "read", "repeat"):
            phase = "recover-" + step
            marker = f"DOUBLE_OK {phase} slots=113"
            text = region_trial.launch(home, server, brand, phase, False, marker=marker, interrupt=step == side)
            if text.count(marker) != 1 or result["program"] != sha(server):
                raise RuntimeError("程序指纹或双箱检查次数不符")
            record = rows[step] = dict(log=sha(folder / (phase + ".log")), slots=113, interrupted=step == side)
            if step == side:
                found = re.findall(r"DOUBLE_DISK (\d+) (\d+) (\d+)", text)
                journal = home / world / "cocoheart-items.dat"
                if len(found) != 1 or list(map(int, found[0])) != disk or not journal.stat().st_size:
                    raise RuntimeError("未确认仅落盘一侧及交接账本")
                record.update(saved=disk[0], source=disk[1], target=disk[2], journal=sha(journal))
            if step in ("read", "repeat"):
                record.update(source=0, hopper=0, target=16)
            print("DOUBLE_HOPPER", side, step, record, flush=True)
            result["passed"] = side == "target" and step == "repeat"
            (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args().candidate)
