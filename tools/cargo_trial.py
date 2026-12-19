"""载货矿车跨区块、运输船跨维度，在只写一边后中断并重新载入。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile

import reference
import region_trial
import storage_trial


def run_phase(home, launcher, brand, phase, *, pig=False, board_later=False, leave_first=False, after=None, near=False, label=None):
    path = home.parent / ((label or phase) + ".log")
    command = ["java", "-Xmx2500M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false",
               "-Dterminal.ansi=false", "-Dcocoheart.cargo=" + phase]
    if pig:
        command.append("-Dtrial.pig=true")
    if board_later:
        command.append("-Dtrial.boardLater=true")
    if leave_first:
        command.append("-Dtrial.leaveFirst=true")
        if after:
            command.append("-Dtrial." + after + "=true")
    if near:
        command.append("-Dtrial.nearBoat=true")
    if sys.platform == "win32":
        command.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    interrupted = phase in ("source", "target", "flight", "shuttle", "cross", "local")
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
    result = {"vehicles": cargos, "logSha256": hashlib.sha256(path.read_bytes()).hexdigest()}
    if pig:
        result["duplicateWarnings"] = text.lower().count("entity uuid already exists")
        result["aboard"] = re.findall(r"CARGO_RIDER ([0-9a-f-]{36}|absent)", text)
        result["after"] = re.findall(r"CARGO_(WALKED|REMOVED) ([0-9a-f-]{36})", text)
        result["newMounts"] = re.findall(r"CARGO_NEW_MOUNT ([0-9a-f-]{36})", text)
        result["ashore"] = re.findall(r"CARGO_ASHORE ([0-9a-f-]{36})", text)
        result["left"] = re.findall(r"CARGO_LEFT ([0-9a-f-]{36})", text)
        result["waiting"] = re.findall(r"CARGO_WAITING ([0-9a-f-]{36})", text)
        result["boarded"] = re.findall(r"CARGO_BOARDED ([0-9a-f-]{36})", text)
        result["pigs"] = re.findall(r"CARGO_PIG ([0-9a-f-]{36}) (\w+) (\d+) (true|false)", text)
    return result


def on_disk(root, home, phase, cp, boat, pig):
    copy = root / ("disk-" + phase)
    copy.mkdir()
    world = home / "cocoheart_trial_cargo/dimensions/minecraft"
    for dimension in ("overworld", "the_end"):
        dest = copy / dimension
        dest.mkdir()
        source = world / dimension / "entities/r.0.0.mca"
        if source.is_file():
            shutil.copyfile(source, dest / source.name)
    result = subprocess.run(["java", "-cp", cp, reference.BASE["package"] + ".verify.CargoDiskCheck", boat, pig],
                            cwd=copy, check=True, capture_output=True, timeout=25)
    text = result.stdout.decode("utf8", errors="replace")
    if "CARGO_DISK_OK" not in text:
        raise ValueError("未能核对实体文件")
    positions = [[float(x), float(z)] for x, z in re.findall(r"CARGO_PIG_POS (\S+) (\S+)", text)]
    (copy / "rider-position.json").write_text(json.dumps(positions, allow_nan=False), "ascii")
    return sorted(re.findall(r"CARGO_DISK (\w+) (\d+) (boat|riding|loose)", text))


def replay_copy(root, home, cp, boat, pig):
    trial = root / "before-ticks"
    trial.mkdir()
    (trial / "copy.trial").touch()
    original = home / "cocoheart_trial_cargo"
    target = trial / original.name
    for name in ("overworld", "the_end"):
        relative = Path("dimensions/minecraft") / name / "entities"
        if (original / relative).is_dir():
            shutil.copytree(original / relative, target / relative)
    journal = original / "cocoheart-items.dat"
    if journal.is_file():
        shutil.copyfile(journal, target / journal.name)
    result = subprocess.run(["java", "-Xmx1500M", "-XX:ActiveProcessorCount=4", "-cp", cp,
                             reference.BASE["package"] + ".items.CargoReplay"], cwd=trial, timeout=60, capture_output=True)
    if result.returncode or not (trial / "replayed.trial").is_file():
        (root / "replay.log").write_bytes(result.stdout + result.stderr)
        raise ValueError("恢复入口未运行")
    return on_disk(root, trial, "before-ticks", cp, boat, pig)


def run(args):
    launcher, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="cargo-", dir=reference.WORK))
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    if args.pig and args.candidate:
        manifest = json.loads((args.candidate / "candidate.json").read_text("utf8"))
        cp = reference.unpack_classpath(launcher, root / "runtime", manifest["serverSha256"], "CocoHeart")
    else:
        cp = reference.classpath()
    sources = [reference.SOURCES / "java/cn/hotcoco/cocoheart/verify/CargoTrial.java",
               reference.ROOT / "verification/cargo/CargoDiskCheck.java"]
    if args.pig and args.candidate:
        sources.append(reference.ROOT / "verification/cargo/CargoReplay.java")
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", cp,
                    "-d", reference.CLASSES, *sources], check=True)
    cp = str(reference.CLASSES) + os.pathsep + cp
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
    for phase in (("seed", args.mode, "read", "again") if args.pig else ("seed", args.mode, "read")):
        if phase == "shutdown":
            config = home / "config/paper-global.yml"
            saved = config.read_text(encoding="utf8")
            config.write_text(saved.replace("\n  threads: -1", "\n  threads: 3"), encoding="utf8")
        data[phase] = run_phase(home, launcher, brand, "read" if phase == "again" else phase, pig=args.pig,
                                board_later=args.board_later, leave_first=args.leave_first, after=args.after, near=args.near_boat, label=phase)
        if args.pig:
            rider, = data["seed"]["waiting" if args.board_later else "aboard"]
            boat, = [v for v in data["seed"]["vehicles"] if v[0] == "OAK_CHEST_BOAT"]
            data[phase]["disk"] = on_disk(root, home, phase, cp, boat[1], rider)
            data[phase]["positions"] = json.loads((root / ("disk-" + phase) / "rider-position.json").read_text("ascii"))
            if args.candidate and phase == args.mode:
                data[phase]["beforeTicks"] = replay_copy(root, home, cp, boat[1], rider)
                data[phase]["recoveredPositions"] = json.loads((root / "disk-before-ticks/rider-position.json").read_text("ascii"))
        (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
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
    elif args.mode in ("cross", "local"):
        expected = [initial[0], (*initial[1][:3], "1", *initial[1][4:])]
        if data[args.mode]["vehicles"] != expected[1:]:
            raise ValueError("运输船没有进入相邻区块")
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
    if args.pig:
        rider, = data["seed"]["waiting" if args.board_later else "aboard"]
        aboard = ["absent"] if args.leave_first else [rider]
        if args.leave_first and data[args.mode]["left"] != [rider]:
            raise ValueError("没有核对原乘客正常下船")
        if rider == "absent" or (args.mode in ("source", "target", "cross", "local") and data[args.mode]["aboard"] != aboard):
            raise ValueError("初始乘客或移动时的乘客不符")
        boat, = [v for v in expected if v[0] == "OAK_CHEST_BOAT"]
        world = "the_end" if boat[2] == "THE_END" else "overworld"
        if args.board_later and (data["seed"]["aboard"] != ["absent"] or data[args.mode]["boarded"] != [rider]):
            raise ValueError("没有核对乘客从独立的原档登船")
        initial_rider = "loose" if args.board_later else "riding"
        if args.after and data[args.mode]["after"] != [("WALKED" if args.after == "walk" else "REMOVED", rider)]:
            raise ValueError("未命中下船后的移动或移除")
        if data["seed"]["disk"] != [("overworld", "0", kind) for kind in ("boat", initial_rider)]:
            raise ValueError("船或原始乘客没有完整落盘")
        # 没有真正命中单边写入的窗口，不能当做恢复成功。独立乘客和编号冲突都算失败。
        written = data[args.mode]["disk"]
        if args.mode in ("source", "cross", "local", "flight"):
            data["passed"] &= written == ([("overworld", "0", "loose")] if args.leave_first and not args.after else [])
        elif args.mode == "target":
            moved = ["boat"] if args.leave_first else ["boat", "riding"]
            previous = data["seed"]["disk"] + [("the_end", "8", kind) for kind in moved]
            if args.after == "walk":
                previous.append(("overworld", "1", "loose"))
            data["passed"] &= written == sorted(previous)
        data["passed"] &= not any(data[p]["duplicateWarnings"] for p in ("seed", args.mode, "read", "again"))
        disk = [(world, boat[3], "boat")]
        if args.after == "remove":
            pigs = []
        elif args.leave_first:
            where = "1" if args.after == "walk" else "0"
            disk.append(("overworld", where, "loose"))
            pigs = [(rider, "NORMAL", where, "false")]
        else:
            disk.append((world, boat[3], "riding"))
            pigs = [(rider, boat[2], boat[3], "true")]
        if args.candidate:
            data["passed"] &= data[args.mode]["beforeTicks"] == sorted(disk)
        if args.leave_first and not args.after:
            data["passed"] &= data[args.mode]["ashore"] == [rider]
            if args.mode in ("source", "flight"):
                expected_pos = [[4.5, 8.5]] if args.near_boat else [[9.5, 11.5]]
                data["passed"] &= data[args.mode]["positions"] == expected_pos
                if args.candidate:
                    data["passed"] &= data[args.mode]["recoveredPositions"] == expected_pos
                if not args.near_boat:
                    data["passed"] &= all(data[k]["positions"] == expected_pos for k in ("read", "again"))
        if args.near_boat:
            data["passed"] &= data["read"]["newMounts"] == [rider]
            disk = [("overworld", "0", "boat"), ("overworld", "0", "riding")]
            pigs = [(rider, "NORMAL", "0", "true")]
            aboard = [rider]
        for phase in ("read", "again"):
            data["passed"] &= data[phase]["disk"] == sorted(disk)
            data["passed"] &= (data[phase]["vehicles"] == expected and data[phase]["aboard"] == aboard
                               and data[phase]["pigs"] == pigs)
        print("CARGO_ANIMAL", args.mode, data["passed"], flush=True)
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", encoding="utf8")
    return 0 if data["passed"] else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--pig", action="store_true", help="让一只猪坐在载货船上，另核对乘客、原编号以及二次重开")
    timing = parser.add_mutually_exclusive_group()
    timing.add_argument("--leave-first", action="store_true", help="正常下船再移走船，乘客应独立留在原地")
    timing.add_argument("--board-later", action="store_true", help="先分开保存动物和船，重开后让原动物上船再移动")
    parser.add_argument("--near-boat", action="store_true", help="回滚到原地时，另核实动物与船重叠后自然重新乘坐")
    parser.add_argument("--after", choices=("walk", "remove"), help="下船后继续跨区块或移除，不能恢复旧乘客")
    parser.add_argument("--mode", choices=("source", "target", "flight", "shutdown", "shuttle", "cross", "local"), required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需同意游戏使用协议")
    if (args.board_later or args.leave_first) and (not args.pig or args.mode not in ("source", "target", "flight")):
        parser.error("改变登船时机需要 --pig 和 source、target 或 flight")
    if args.near_boat and (not args.leave_first or args.mode != "flight" or args.after or not args.candidate):
        parser.error("--near-boat 只用于候选 --pig --leave-first --mode flight")
    if args.after and not args.leave_first:
        parser.error("--after 需要 --leave-first")
    raise SystemExit(run(args))
