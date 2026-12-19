"""两地同时创建地图，等游戏自己保存后直接结束隔离进程，重新核对图案和下一张编号。"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import time

import reference
import region_trial
import world_trial


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="map-save-", dir=reference.WORK))
    print(root, flush=True)
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "atlas")
    (home / "bukkit.yml").write_text("ticks-per:\n  autosave: 60\n", "utf8")
    log = root / "create.log"
    with log.open("wb") as out:
        child = subprocess.Popen(["java", "-Xmx2200M", "-XX:ActiveProcessorCount=5",
                                  "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true",
                                  "-Dterminal.jline=false", "-Dterminal.ansi=false", "-jar", jar, "--nogui"],
                                 cwd=home, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 100
            while time.monotonic() < deadline and child.poll() is None:
                lines = log.read_text("utf8", errors="replace")
                if "generated an exception" in lines or "ERROR]" in lines:
                    raise RuntimeError("地图保存过程中报错")
                if "ATLAS_DONE created=8" in lines:
                    files = list((home / "cocoheart_trial_atlas").rglob("maps/*.dat"))
                    if {x.name for x in files} == {"last_id.dat", *(f"{n}.dat" for n in range(8))}:
                        before = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in files}
                        time.sleep(.5)
                        if before == {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in files}:
                            break
                time.sleep(.2)
            else:
                raise TimeoutError("没有自动写出八张地图和编号")
        finally:
            if child.poll() is None:
                child.kill()
                child.wait(timeout=20)
    if "Stopping server" in log.read_text("utf8", errors="replace") or not child.returncode:
        raise RuntimeError("没有命中进程中断")
    (home / "read.trial").touch()
    text = region_trial.launch(home, jar, brand, "atlas", False, marker="ATLAS_DONE eight-restored next=8")
    if text.count("ATLAS_DONE eight-restored next=8") != 1:
        raise ValueError("地图读回不完整")
    info = dict(program=hashlib.sha256(jar.read_bytes()).hexdigest(), maps=before,
                nextId=8, verifiedPixels=16, readLog=hashlib.sha256((root / "atlas.log").read_bytes()).hexdigest())
    (root / "report.json").write_text(json.dumps(info, indent=2), "utf8")
    print("ATLAS_OK maps=8 pixels=16 next=8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
