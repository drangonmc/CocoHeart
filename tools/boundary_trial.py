"""只在独立的平坦白名单世界中切断单侧保存，再重开两次清点。"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

import candidate
import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import rejoin_trial
import world_trial


def interrupted(home, jar, options):
    port = player_trial.configure_port(home)
    log = home.parent / "cut.log"
    cmd = ["java", "-Xmx2300M", "-XX:ActiveProcessorCount=5", "-Dterminal.ansi=false", "-Dterminal.jline=false"]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as out:
        proc = subprocess.Popen([*cmd, *options, "-jar", jar, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                stdout=out, stderr=subprocess.STDOUT)
        try:
            rejoin_trial.login(log, proc, port, "BOUNDARY_CUT", interrupt=True)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    text = log.read_text("utf8", errors="replace")
    if "Stopping server" in text or text.count("BOUNDARY_CUT") != 1:
        raise RuntimeError("没有完成预定中断")
    return text


def count_pending(root, folder):
    jar, manifest = candidate.verified_jar(folder)
    jars = reference.unpack_classpath(jar, root / "check", manifest["serverSha256"], "CocoHeart")
    source = reference.ROOT / "verification/commerce/DepartureLedger.java"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", jars,
                    "-d", root, source], check=True)
    command = ["java", "-cp", str(root) + os.pathsep + jars, "cn.hotcoco.cocoheart.items.DepartureLedger"]
    result = subprocess.run(command, check=True, cwd=root, capture_output=True, timeout=60)
    match = re.search(rb"DEPARTURE_LEDGER rows=(\d+) removed=(\d+)", result.stdout)
    if not match:
        raise RuntimeError("读取旧区块记录失败")
    return dict(rows=int(match[1]), removed=int(match[2]))


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix=args.case + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, args.case)
    (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]), "utf8")
    result = dict(action=args.action, program=legacy_trial.sha(jar), case=args.case, save=args.save, eject=args.eject)
    for phase in ("seed", "cut", "read", "again"):
        options = ["-Dtrial.action=" + args.action, "-Dtrial.phase=" + phase, "-Dtrial.save=" + args.save, "-Dtrial.eject=" + str(args.eject).lower()]
        if phase == "cut" and not (args.case == "departure" and args.save == "target"):
            text = interrupted(home, jar, options)
        else:
            _, text, _ = plugin_trial.session(home, jar, brand, phase, options,
                    lambda log, proc, port: rejoin_trial.login(log, proc, port, "BOUNDARY_DONE"), set())
        if args.case == "departure" and phase == "cut":
            if "BOUNDARY_UNLOADED source=96 target=116" not in text:
                raise RuntimeError("出发区块没有完全卸载")
            if args.candidate and args.save == "target":
                ledger = home / "cocoheart_trial_departure/cocoheart-items.dat"
                shutil.copyfile(ledger, root / "after-cut.dat")
                result["ledger"] = count_pending(root, args.candidate)
                print("after shutdown", result["ledger"], flush=True)
        marks = re.findall(r"BOUNDARY_ITEMS ([^\r\n]+)", text)
        if len(marks) != 1:
            raise ValueError("缺少清点结果 " + phase)
        if phase == "again" and args.case == "devices":
            result["pulse"], = re.findall(r"BOUNDARY_PULSE ([^\r\n]+)", text)
            print("pulse", result["pulse"])
        result[phase] = marks[0]
        print(phase, marks[0], flush=True)
    result["passed"] = result["read"] == result["again"] == result["cut"] and result["cut"] != result["seed"]
    if "ledger" in result:
        result["passed"] &= result["ledger"]["rows"] == 0
    if args.case == "devices":
        result["passed"] &= result["pulse"] == "1/2 1/8 3/0 3/0"
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    return 0 if result["passed"] else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--candidate", type=Path)
    target.add_argument("--official", action="store_true")
    parser.add_argument("--case", choices=("breakage", "devices", "departure", "custody"), required=True)
    parser.add_argument("--action", choices=("chain", "touch", "desk"), default="chain")
    parser.add_argument("--save", choices=("source", "target"), required=True)
    parser.add_argument("--eject", action="store_true", help="让前两台机器直接向隔壁区块吐出物品")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if args.eject and args.case != "devices":
        parser.error("只有机械试验支持喷出掉落物")
    if not args.accept_eula:
        parser.error("请先确认游戏协议")
    raise SystemExit(run(args))
