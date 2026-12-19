"""在真实的独立地区里排队、合并、执行和存盘。仅操作本次新建的世界。"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile

import candidate
import reference
import storage_trial


def select_server(folder):
    reference.check_inputs()
    if folder is None:
        return reference.SERVER, "Folia"
    server, _ = candidate.verified_jar(folder)
    return server, "CocoHeart"


def prepare(home, unload=False):
    storage_trial.new_server(home, "cocoheart_trial_regions")
    config = home / "config"
    config.mkdir()
    if unload:
        (config / "paper-world-defaults.yml").write_text(
            "_version: 31\nchunks:\n  delay-chunk-unloads-by: 0s\n", encoding="utf-8")
    # 缩小测试所需的载入范围。仍由 Folia 决定哪些地区合并、何时合并。
    (config / "paper-global.yml").write_text(
        "_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", encoding="utf-8")
    plugins = home / "plugins"
    plugins.mkdir()
    with ZipFile(plugins / "region-check.jar", "w") as jar:
        jar.writestr("plugin.yml", "name: CocoHeartRegionTrial\nversion: '1'\n"
                     f"main: {reference.BASE['package']}.verify.RegionTrial\n"
                     f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        for file in sorted(reference.CLASSES.rglob("RegionTrial*.class")):
            jar.write(file, file.relative_to(reference.CLASSES).as_posix())


def launch(home, server, brand, phase, reverse, *, marker="REGION_TRIAL_DONE ", session=None,
           record_allocations=False, interrupt=False, timeout=120):
    if interrupt and (phase not in ("recover-source", "recover-target") or brand != "CocoHeart" or session):
        raise ValueError("只允许中断仓库单边保存测试")
    log = home.parent / (phase + ".log")
    cmd = ["java", "-Xms512M", "-Xmx2500M", "-XX:ActiveProcessorCount=5",
           "-Dterminal.jline=false", "-Dterminal.ansi=false",
           f"-Dcocoheart.regionTrial={phase}", f"-Dcocoheart.reverse={str(reverse).lower()}"]
    if phase == "live" and (home / "merge-clock.trial").is_file():
        gap = int((home / "merge-clock.trial").read_text("ascii") or "45")
        cmd.extend(["-javaagent:clock.jar", "-Dcocoheart.trialGap=" + str(gap)])
        if (home / "ready-first.trial").is_file():
            cmd.append("-Dcocoheart.readyFirst=true")
    if phase in ("boundary", "haul", "haul-read", "fair", "outage-free", "outage-full", "outage-shared", "outage-read"):
        cmd.append("-Dcocoheart.requiredContainerRules=CocoHeartBoxRule")
    if phase == "flights" and (home / "logout.jfc").is_file():
        cmd.append("-XX:StartFlightRecording=settings=logout.jfc,filename=exit.jfr,dumponexit=true")
    if record_allocations:
        cmd += ["-XX:FlightRecorderOptions=stackdepth=96",
                "-XX:StartFlightRecording=filename=warehouse.jfr,settings=profile,dumponexit=true"]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as output:
        process = subprocess.Popen([*cmd, "-jar", server, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                   stdout=output, stderr=subprocess.STDOUT)
        try:
            if session is not None:
                session(log, process)
            deadline = time.monotonic() + timeout
            lines = ""
            # 长测按增量读，避免每次轮询都重新读几个小时的日志。
            with log.open("r", encoding="utf-8", errors="replace") as stream:
                pending = ""
                while time.monotonic() < deadline and process.poll() is None:
                    chunk = pending + stream.read()
                    lines, _, pending = chunk.rpartition("\n")
                    if marker in lines or "generated an exception" in lines or storage_trial.has_errors(lines):
                        break
                    time.sleep(0.2)
            if interrupt and process.poll() is None and marker in lines and not storage_trial.has_errors(lines):
                process.kill()
                process.wait(timeout=15)
            else:
                process.communicate(b"stop\n", timeout=90)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
    lines = log.read_text(encoding="utf-8", errors="replace")
    for line in lines.splitlines():
        if "REGION_TRIAL" in line:
            print(line, flush=True)
    if ((not interrupt and (process.returncode or "Saved all worlds" not in lines))
            or (interrupt and (marker not in lines or "Stopping server" in lines or "Saved all worlds" in lines))
            or storage_trial.has_errors(lines) or "generated an exception" in lines
            or f"Loading {brand} {reference.VERSION}-" not in lines
            or "Starting Minecraft server on 127.0.0.1:" not in lines or "Done (" not in lines):
        raise RuntimeError(f"测试服异常 {log}")
    return lines


def clock_events(log):
    return [match.group() for match in re.finditer(
        r"(?:REDSTONE_CLOCK |SCHED_CLOCK |EARLY_SITE |LAMP_EVENT |CLOCK_READY |CLOCK_DELIVERY |"
        r"REGION_TRIAL x=|new earliest tick not delivered once|wrong execution time)[^\r\n]*", log)]


def inspect(lines, phase):
    ids = re.findall(rf"REGION_TRIAL_DONE {phase} ([a-f0-9-]{{36}})", lines)
    if len(ids) != 1:
        raise ValueError("两端没有完成或重复报告完成")
    snapshots = {}
    for x, owner, now, stage, due, lamps, water in re.findall(
            r"REGION_TRIAL x=(-?\d+) owner=(\d+) time=(\d+) (\w+) due=(\d+) lamps=(\d+) water=(\d+)", lines):
        side = snapshots.setdefault(x, {})
        if stage in side:
            raise ValueError("重复队列记录")
        side[stage] = dict(owner=int(owner), time=int(now), due=int(due), lamps=lamps, water=water)
    if set(snapshots) != {"-40", "40"}:
        raise ValueError("缺少两端队列")
    for side in snapshots.values():
        if phase == "read":
            if set(side) != {"RELOAD"}:
                raise ValueError("没有读回队列")
            continue
        expected = {"BEFORE", "MERGED", "EARLY_OK"}
        if phase == "unload":
            if lines.count("REGION_TRIAL_UNLOADED both") != 1:
                raise ValueError("区块并未真正卸载")
            expected.add("RELOAD")
        if set(side) != expected:
            raise ValueError("交接或新插入的动作没有完成")
        first, last = side["BEFORE"], side["MERGED"]
        if first["lamps"] != "6543210" or first["water"] != "6543210" or first["due"] - first["time"] != 220:
            raise ValueError("交接前的样本不完整")
        early = side["EARLY_OK"]
        if (last["time"] >= early["time"] or early["time"] >= early["due"]
                or any(last[k] != early[k] for k in ("owner", "due", "lamps", "water"))):
            raise ValueError("插入更早的任务后原定动作被改变")
        side["shift"] = last["due"] - first["due"]
    if phase != "read":
        west, east = snapshots["-40"], snapshots["40"]
        if west["BEFORE"]["owner"] == east["BEFORE"]["owner"] or west["MERGED"]["owner"] != east["MERGED"]["owner"]:
            raise ValueError("未观察到两个独立地区合并")
        if not any(s["shift"] and s["BEFORE"]["owner"] != s["MERGED"]["owner"] for s in snapshots.values()):
            raise ValueError("未命中非零时间调整")
    if phase != "save":
        results = re.findall(r"REGION_TRIAL x=(-?\d+) owner=\d+ time=\d+ RESULT lamps=(\[.*?\]) water=(\[.*?\])", lines)
        if len(results) != 2 or {item[0] for item in results} != set(snapshots):
            raise ValueError("缺少实际执行记录")
        for x, lamps, water in results:
            orders = dict(lamps=json.loads(lamps), water=json.loads(water))
            if any(sorted(order) != list(range(7)) for order in orders.values()):
                raise ValueError("观察到重复、缺失或未知动作")
            snapshots[x]["result"] = orders
    return {"world": ids[0], "sites": snapshots}


def ordered(report):
    """区分已知的丢失优先级和其他错误。没有真实交接的样本不能佐证修复。"""
    before = after = next(iter(report.values()))
    if "save" in report:
        before, after = report["save"], report["read"]
    if before["world"] != after["world"]:
        raise ValueError("读回了另一个世界")
    passed = True
    for x, site in before["sites"].items():
        final = after["sites"][x]
        if "RELOAD" in final:
            old, new = site["EARLY_OK"], final["RELOAD"]
            if not 0 < new["due"] - new["time"] <= old["due"] - old["time"]:
                raise ValueError("重启后的剩余时间超出原定范围")
        for kind in ("lamps", "water"):
            priorities = site["MERGED"][kind]
            if "RELOAD" in final and final["RELOAD"][kind] != priorities:
                raise ValueError("存盘前后优先级不同")
            order = final["result"][kind]
            if priorities == "6543210" and order == list(range(6, -1, -1)):
                continue
            if site["shift"] and priorities == "3333333" and order == list(range(7)):
                passed = False
                continue
            raise ValueError(f"未预期的执行顺序 {x} {kind} {priorities} {order}")
    return passed


def run(args):
    server, brand = select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="regions-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    prepare(home, args.unload)
    if args.clocks:
        probe = reference.ROOT / "verification/scheduler/MergeObservation.java"
        compiled = root / "probe"
        subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-d", compiled, probe], check=True)
        with ZipFile(home / "clock.jar", "x") as jar:
            jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n"
                         "Premain-Class: cn.hotcoco.cocoheart.verify.MergeObservation\r\n\r\n")
            for cls in compiled.rglob("MergeObservation*.class"):
                jar.write(cls, cls.relative_to(compiled).as_posix())
        (home / "merge-clock.trial").write_text(str(args.gap), "ascii")
        if args.ready_first:
            (home / "ready-first.trial").touch()
    phases = ("save", "read") if args.restart else ("unload" if args.unload else "live",)
    report = {}
    for phase in phases:
        try:
            report[phase] = inspect(launch(home, server, brand, phase, args.reverse), phase)
        finally:
            if args.clocks and (root / "live.log").is_file():
                # 即使游戏服或试验提前退出，也保留不含角色与路径的事件时间线。
                text = (root / "live.log").read_text("utf8", errors="replace")
                records = clock_events(text)
                (root / "clock-events.json").write_text(json.dumps(records, indent=2) + "\n", "utf8")
    passed = ordered(report)
    if args.clocks:
        log = (root / "live.log").read_text("utf8", errors="replace")
        points = [list(map(int, match)) for match in re.findall(r"SCHED_CLOCK (-?\d+) (-?\d+) (-?\d+)", log)]
        if not any(third != 0 for _, _, third in points):
            raise ValueError("未命中有时间差的地区合并")
        callbacks = sorted((int(x), int(pulses)) for x, pulses in
                           re.findall(r"CLOCK_DELIVERY x=(-?\d+) pulses=(\d+) merged=true", log))
        if [x for x, _ in callbacks] != [-40, 40] or not all(t in (119, 120) for _, t in callbacks):
            raise ValueError("两侧的延时任务未按期在合并后各执行一次")
        report["earlyReady"] = [[int(side), int(now), int(due), ready == "true", int(owner)] for side, now, due, ready, owner in
                                re.findall(r"EARLY_SITE x=(-?\d+) time=(\d+) due=(\d+) ready=(\w+) owner=(\d+)", log)]
        # 红石与地区任务各有自己的时钟，不能假设两者的时差相同。
        report["requestedGap"] = args.gap
        report["readyFirst"] = args.ready_first
        report["waited"] = [[int(x), int(waited)] for x, waited in
                            re.findall(r"CLOCK_READY x=(-?\d+) waited=(\d+)", log)]
        if args.ready_first and sorted(x for x, _ in report["waited"]) != [-40, 40]:
            raise ValueError("未确认两处都在方块可运行后起步")
        report["redstoneClocks"] = [list(map(int, row)) for row in
                                   re.findall(r"REDSTONE_CLOCK (-?\d+) (-?\d+) (-?\d+)", log)]
        events = re.findall(r"LAMP_EVENT x=(-?\d+) due=(\d+) actual=(\d+) ready=(\w+) entities=(\w+)", log)
        report["lampEvents"] = [[int(x), int(due), int(at), ready == "true", entities == "true"]
                                for x, due, at, ready, entities in events]
        report["entityReady"] = [v == "true" for v in re.findall(r"EARLY_SITE .*? entities=(\w+)", log)]
        if (not report["redstoneClocks"] or sorted(x for x, *_ in report["lampEvents"]) != [-40, 40]
                or len(report["entityReady"]) != len(report["earlyReady"])):
            raise ValueError("缺少合并时钟或两端的红石事件")
        for x, due, at, ready, _ in report["lampEvents"]:
            samples = [row[1] for row in report["earlyReady"] if row[0] == x and row[2] == due]
            if due != at or not ready or not samples or samples[0] != due - 5 or due - 1 not in samples:
                raise ValueError("没有取得起步、到期前及正确的实际执行刻")
        report["delivered"] = callbacks
        report["clocks"] = points
        report["sameOffsets"] = all(target - source == offset for source, target, offset in points)
        report["redstoneOrder"] = passed
        print("CLOCK_RESULT", len(points), report["sameOffsets"], "REDSTONE", passed)
        if not report["sameOffsets"]:
            passed = False
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    return 0 if passed else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--restart", action="store_true")
    mode.add_argument("--unload", action="store_true")
    mode.add_argument("--clocks", action="store_true", help="只在本机测量合并时的两个调度时钟")
    parser.add_argument("--ready-first", action="store_true", help="额外对照组，等待两侧各自可推进方块再开始")
    parser.add_argument("--gap", type=int, choices=(34, 45, 48), default=45, help="试验两端开始强载的间隔，实际时差另记")
    parser.add_argument("--reverse", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    options = parser.parse_args()
    if (options.ready_first or options.gap != 45) and not options.clocks:
        parser.error("--gap 和 --ready-first 只用于 --clocks")
    if not options.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    raise SystemExit(run(options))
