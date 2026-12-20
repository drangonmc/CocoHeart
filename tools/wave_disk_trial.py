"""仅用已完成的试验包和新建临时副本构造错档、错人、错格对照。原场次在检查前后均须通过。"""
import argparse
from contextlib import redirect_stdout
import io
import os
from pathlib import Path
import subprocess
import tempfile

import longrun
import longrun_report as report
from longrun_report import require
import reference
from trial_protocol import profile
import wave_disk
import waves


def run(kit, root):
    with redirect_stdout(io.StringIO()):
        baseline = wave_disk.inspect(kit, root)
    spec = waves.verify(kit)
    home = root / "load"
    count = baseline["sessions"]["load"]["mainFiles"]
    out = Path(tempfile.mkdtemp(prefix="wave-disk-result-", dir=reference.WORK)).resolve()
    print(out, flush=True)
    results = {}
    with tempfile.TemporaryDirectory(prefix="wave-control-", dir=reference.WORK) as temp:
        work = Path(temp).resolve()
        cp = wave_disk.runtime(kit, home, work, spec)
        controls = work / "classes"
        build = work / "build"
        build.mkdir()
        subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none", "-cp", cp, "-d", controls,
                        reference.ROOT / "verification/bases/WaveDiskControl.java"], cwd=build, check=True, timeout=60)
        java = ["java", "-Xmx512M", "-XX:ActiveProcessorCount=3", "--enable-native-access=ALL-UNNAMED"]
        for kind, expected in (("owner", "item"), ("hopper", "item"), ("backups", "player")):
            copy = work / kind
            wave_disk.copy_inputs(home, copy, count)
            (copy / "new-copy.trial").write_text(copy.name, "ascii")
            require(wave_disk.check(copy, cp, count) == {
                key: val for key, val in baseline["sessions"]["load"].items() if key not in ("run", "world")
            }, "初始副本不符")
            if kind == "backups":
                first, second = [copy / "players" / (str(profile(f"CocoMill{i:03d}")) + ".dat_old") for i in (0, 1)]
                a, b = first.read_bytes(), second.read_bytes()
                require(a != b, "两份备份未区分")
                first.write_bytes(b)
                second.write_bytes(a)
            else:
                change = subprocess.run(java + ["-cp", str(controls) + os.pathsep + cp,
                                                "cn.hotcoco.cocoheart.verify.WaveDiskControl", kind],
                                        cwd=copy, capture_output=True, check=True, timeout=60)
                marker = b"CONTROL_OWNER 1 2 2 1" if kind == "owner" else b"CONTROL_HOPPER 0 1 5"
                require(change.stdout.splitlines().count(marker) == 1, "对照设置未被读回")
            wrong = subprocess.run(java + ["-cp", cp, wave_disk.MAIN, str(count)], cwd=copy,
                                   capture_output=True, timeout=60)
            require(wrong.returncode != 0 and b"WAVE_DISK_OK" not in wrong.stdout and
                    ("wave file mismatch: " + expected).encode("ascii") in wrong.stderr, "应在指定项目发现差异")
            results[kind] = dict(rejected=True, exit=wrong.returncode, mismatch=expected)
            print("DISK_REJECTED", kind, expected, flush=True)
    with redirect_stdout(io.StringIO()):
        require(wave_disk.inspect(kit, root) == baseline, "原场次意外变化")
    longrun.create_json(out / "disk.json", dict(baseline, controls=results, originalUnchanged=True))
    print("WAVE_DISK_CONTROL_OK", len(results), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kit", type=Path)
    parser.add_argument("folder", type=Path)
    args = parser.parse_args()
    run(args.kit.absolute(), args.folder.absolute())
