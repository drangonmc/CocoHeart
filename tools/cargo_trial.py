"""载货矿车跨区块、运输船跨维度，在只写一边后中断并重新载入。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile

import reference
import region_trial
import storage_trial


def run_phase(home, launcher, brand, phase):
    path = home.parent / (phase + ".log")
    command = ["java", "-Xmx2500M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false",
               "-Dterminal.ansi=false", "-Dcocoheart.cargo=" + phase]
    if sys.platform == "win32":
        command.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    interrupted = phase in ("source", "target", "flight", "shuttle")
    with path.open("wb") as output:
        proc = subprocess.Popen([*command, "-jar", launcher, "--nogui"], cwd=home,
                                stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 110
            while proc.poll() is None and time.monotonic() < deadline:
                text = path.read_text(encoding="utf8", errors="replace")
                if "generated an exception" in text or storage_trial.has_errors(text):
                    raise RuntimeError(f"服务端报告异常 {path}")
                if "CARGO_DONE " + phase in text:
                    if interrupted:
                        proc.kill()
                        proc.wait(timeout=15)
                    break
                time.sleep(0.1)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=90)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    text = path.read_text(encoding="utf8", errors="replace")
    if (text.count("CARGO_DONE " + phase) != 1 or "Starting Minecraft server on 127.0.0.1:" not in text
            or f"Loading {brand} {reference.VERSION}-" not in text or storage_trial.has_errors(text)
            or interrupted == ("Stopping server" in text)
            or (not interrupted and (proc.returncode or "Saved all worlds" not in text))):
        raise RuntimeError(f"未完成 {path}")
    if phase == "read" and sorted(re.findall(r"CARGO_READ (\w+ \d+)", text)) != ["NORMAL 0", "NORMAL 1", "THE_END 8"]:
        raise ValueError("未核对所有位置")
    if phase == "shutdown" and text.count("Completed teleportation to target position") != 1:
        raise ValueError("关服没有实际接手在途船只")
    if phase == "flight" and text.count("CARGO_BETWEEN_WORLDS") != 1:
        raise ValueError("未停在出发地已写空、目的地尚未接手的时刻")
    cargos = sorted(re.findall(r"\[CargoTrial\] CARGO (\w+) ([0-9a-f-]{36}) (\w+) (\d+) (\w+) (\d+)", text))
    print(phase, cargos, flush=True)
    return {"vehicles": cargos, "logSha256": hashlib.sha256(path.read_bytes()).hexdigest()}


def run(args):
    launcher, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="cargo-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_cargo")
    (home / "plugins").mkdir()
    with ZipFile(home / "plugins/cargo.jar", "w") as jar:
        jar.writestr("plugin.yml", "name: CargoTrial\nversion: '1'\n"
                     f"main: {reference.BASE['package']}.verify.CargoTrial\n"
                     f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        cls = next(reference.CLASSES.rglob("CargoTrial.class"))
        jar.write(cls, cls.relative_to(reference.CLASSES).as_posix())
    data = {"sha256": hashlib.sha256(launcher.read_bytes()).hexdigest()}
    for phase in ("seed", args.mode, "read"):
        if phase == "shutdown":
            config = home / "config/paper-global.yml"
            saved = config.read_text(encoding="utf8")
            config.write_text(saved.replace("\n  threads: -1", "\n  threads: 3"), encoding="utf8")
        data[phase] = run_phase(home, launcher, brand, phase)
    initial = data["seed"]["vehicles"]
    if [(a, world, pos, item, count) for a, _, world, pos, item, count in initial] != [
        ("CHEST_MINECART", "NORMAL", "0", "EMERALD", "23"),
        ("OAK_CHEST_BOAT", "NORMAL", "0", "DIAMOND", "17")]:
        raise ValueError("起始车船或货物错误")
    expected = [(kind, number, "NORMAL" if kind == "CHEST_MINECART" else "THE_END",
                 "1" if kind == "CHEST_MINECART" else "8", item, count)
                for kind, number, _, _, item, count in initial]
    if args.mode == "flight":
        expected = initial
    elif args.mode == "shuttle":
        expected[0] = (*expected[0][:-1], "21")
        expected[1] = initial[1]
        if data[args.mode]["vehicles"] != expected[:1]:
            raise ValueError("矿车中途改货没有完成")
    elif args.mode == "shutdown":
        expected[0] = initial[0]
    elif data[args.mode]["vehicles"] != expected:
        raise ValueError("车船移动未完成")
    data["passed"] = data["read"]["vehicles"] == expected
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", encoding="utf8")
    return 0 if data["passed"] else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--mode", choices=("source", "target", "flight", "shutdown", "shuttle"), required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需同意游戏使用协议")
    raise SystemExit(run(args))
