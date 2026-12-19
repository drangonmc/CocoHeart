"""在新白名单世界核对统计保存、同区等待和两个远区的进度。时间注入仅用于独立试验进程。"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack, contextmanager
import threading
import json
import os
from pathlib import Path
import re
import select
import shutil
import socket
import subprocess
import sys
import tempfile
import time

import candidate
import item_trial
import legacy_trial
import logout_report
import player_trial
import reference
import world_trial

def actors(layout):
    return ["StatTrial" + str(i) for i in range(4 if layout == "single" else 7)]

SOURCE = "net/minecraft/stats/ServerStatsCounter.java"


def build_probe(folder, jar, manifest, root):
    source = folder.resolve() / "source" / candidate.MC / "java" / SOURCE
    if not source.resolve().is_relative_to(reference.WORK.resolve()) or not source.is_file():
        raise ValueError("需要包含源码的本机隔离构建目录")
    other = json.loads((folder / "candidate.json").read_text("utf8"))
    if other["serverSha256"] != manifest["serverSha256"] or other["patches"] != manifest["patches"]:
        raise RuntimeError("候选内层程序与试验源码版本不符")
    code = source.read_text("utf8")
    point = "GSON.toJson(this.toJson(), GSON.newJsonWriter(writer));"
    if code.count(point) != 1:
        raise RuntimeError("统计写入位置发生变化")
    # 只等已指定的一个角色。三个对照角色仍在运行，全部由各自所属地区计数。
    delay = """
        if (this.file.getFileName().toString().equals(System.getProperty("trial.player"))
                && Files.isRegularFile(Path.of("stats-delay.trial"))) {
            LOGGER.info("STATS_WAIT_BEGIN oldBytes={}", Files.size(this.file));
            try {
                Thread.sleep(10310);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IOException(failure);
            }
            LOGGER.info("STATS_WAIT_END");
        }
    """
    cp = reference.unpack_classpath(jar, root / "check", manifest["serverSha256"], "CocoHeart")
    overlay = root / "stats-probe"
    overlay.mkdir()
    file = overlay / "ServerStatsCounter.java"
    file.write_text(code.replace(point, delay + point), "utf8")
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp,
                    "-d", overlay, file], check=True)
    return str(overlay) + os.pathsep + cp


@contextmanager
def busy_disk(home, enabled, samples):
    """在同一试验目录轮换写一份 4 MiB 文件，最多 128 MiB。只记录确认的起止时刻。"""
    if not enabled:
        yield
        return
    stop = threading.Event()

    def writer():
        block = os.urandom(512 * 1024)
        with (home.parent / "competing-write.bin").open("xb") as target:
            for i in range(256):
                if stop.is_set():
                    return
                target.seek((i % 8) * len(block))
                target.write(block)
                target.flush()
                start = time.time_ns()
                os.fsync(target.fileno())
                samples.append((start, time.time_ns()))

    with ThreadPoolExecutor(max_workers=1) as executor:
        task = executor.submit(writer)
        try:
            yield
        finally:
            stop.set()
            task.result()


def region_times(calls, site):
    name = "StatsTrial." + ("tickOne", "tickTwo", "tickThree")[site - 1]
    times = sorted(c.start for c in calls if c.name == name)
    if len(times) < 2:
        raise ValueError("缺少同源时钟的地区记录")
    return times


def compare_clocks(calls, samples):
    # 同一主机的系统时钟。只比较指定角色离开所在的实际时段，不能把几个地区的时间相加。
    leaves = sorted((s for s in calls if s.name == logout_report.LEAVE), key=lambda s: s.start)
    leave = leaves[0]
    if any(other.start <= leave.end for other in leaves[1:]):
        raise ValueError("首位玩家尚未退出，其余角色已离开")
    forces = [s for s in calls if s.name == "playerForce" and leave.contains(s)]
    rotations = [s for s in calls if s.name == "SaveFile.rotate" and leave.contains(s)]
    forces = sorted((s for s in forces if not any(r.contains(s) for r in rotations)), key=lambda s: s.start)
    force = forces[0] if forces else None
    stats = sorted((s for s in calls if s.name == "ServerStatsCounter.save" and leave.contains(s)), key=lambda s: s.start)
    if not stats:
        raise ValueError("无统计记录")
    result = {}
    for index, label in enumerate(("same", "remoteA", "remoteB"), 1):
        times = region_times(calls, index)
        if not (times[0] < leave.start < leave.end < times[-1]) or any(b < a for a, b in zip(times, times[1:])):
            raise ValueError("地区时钟范围不足或倒退")
        gaps = [(b - a) / 1e6 for a, b in zip(times, times[1:]) if a < leave.end and b > leave.start]
        result[label] = dict(largestGapMs=max(gaps), ticksInside=sum(leave.start < t < leave.end for t in times))
    spans = [(a, b) for a, b in samples if a < leave.end and b > leave.start]
    overlap = sum(max(0, min(f.end, b) - max(f.start, a)) for a, b in spans for f in forces)
    return dict(leaveMs=leave.ms(), playerForceMs=sum(f.ms() for f in forces) if force else None,
                statisticsMs=sum(s.ms() for s in stats), regionClock="JFR",
                forceStartMs=round((force.start - leave.start) / 1e6, 3) if force else None,
                statsStartMs=round((stats[0].start - leave.start) / 1e6, 3),
                competingForces=len(spans), competingVsPlayerForceMs=round(overlap / 1e6, 3) if force else None, regions=result)


def group_clock(calls, samples):
    # 前四人发出退出请求，确认三个留下来的玩家都恢复推进，再让他们离开。
    leaves = sorted((s for s in calls if s.name == logout_report.LEAVE), key=lambda s: s.start)
    first = leaves[:4]
    start = first[0].start
    end = max(s.end for s in first)
    if len(leaves) != 7 or leaves[4].start <= end:
        raise ValueError("对照角色提前离开")
    intervals = {}
    for site in (1, 2, 3):
        times = region_times(calls, site)
        if not times[0] <= start < end < times[-1] or times != sorted(times):
            raise ValueError("对照地区计时不完整")
        intervals[str(site)] = max((b - a) // 1_000_000 for a, b in zip(times, times[1:]) if a < end and b > start)
    groups = {}
    for item in first:
        group, = [x for x in calls if x.name == logout_report.TICK and x.contains(item)]
        groups[group] = groups.get(group, 0) + 1
    overlap = sum(1 for a, b in samples if a < end and b > start)
    return dict(regionClock="JFR", elapsedMs=round((end - start) / 1e6, 2), playersMs=[x.ms() for x in first],
                batchSizes=sorted(groups.values(), reverse=True), largestIntervalMs=intervals,
                connectionMs=[g.ms() for g in groups],
                competingForces=overlap, overlap=any(x.start < y.end and y.start < x.end
                                                    for i, x in enumerate(first) for y in first[i + 1:]))


def interact(home, log, proc, port, phase, delayed, pressure, samples, layout):
    until = time.monotonic() + 150
    def status():
        text = log.read_text("utf8", errors="replace")
        if (proc.poll() is not None or time.monotonic() >= until or "generated an exception" in text
                or "Could not pass event" in text or "FATAL]" in text):
            raise RuntimeError(f"统计试验中断 {log}")
        return text

    while "Done (" not in status():
        time.sleep(.1)
    if f"Starting Minecraft server on 127.0.0.1:{port}" not in status():
        raise RuntimeError("未确认本机端口")
    clients = {}
    departed = False
    with ExitStack() as stack:
        for name in actors(layout):
            sock = stack.enter_context(socket.create_connection((player_trial.ADDRESS, port), timeout=20))
            reader = stack.enter_context(sock.makefile("rb", buffering=0))
            clients[sock] = (player_trial.LocalPlayer(sock, port, name=name, player_id=item_trial.profile(name)), reader)
        while True:
            for sock in select.select(list(clients), [], [], .05)[0]:
                client, reader = clients[sock]
                client.receive(reader)
            lines = status()
            if (not departed and "STATS_READY " + phase in lines and lines.count("STATS_PROGRESS") >= 3
                    and all(c.confirmations >= 2 for c, _ in clients.values())):
                if phase != "stall":
                    break
                if delayed:
                    (home / "stats-delay.trial").touch()
                stack.enter_context(busy_disk(home, pressure, samples))
                peers = list(clients)
                for sock in [peers[0], *peers[4:]]:
                    clients.pop(sock)
                    sock.shutdown(socket.SHUT_RDWR)
                departed = True
            if departed and "StatTrial0 lost connection" in lines:
                if delayed and "STATS_WAIT_END" not in lines:
                    continue
                if all(f"STATS_RESUMED {site}" in lines for site in (1, 2, 3)):
                    break
    while not all(name + " lost connection" in status() for name in actors(layout)):
        time.sleep(.1)
    time.sleep(.6)


def session(home, jar, phase, overlay, layout, pressure=False, samples=None):
    port = player_trial.configure_port(home)
    log = home.parent / (phase + ".log")
    options = ["java", "-Xmx2300M", "-XX:ActiveProcessorCount=5", "-Dterminal.ansi=false", "-Dterminal.jline=false",
               "-Dtrial.phase=" + phase, "-Dtrial.layout=" + layout, "-Dtrial.player=" + str(item_trial.profile(actors(layout)[0])) + ".json"]
    if sys.platform == "win32":
        options.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    if phase == "stall" and (home / "quit-save.trial").is_file():
        options.append("-Dtrial.saveOnQuit=true")
    if phase == "stall":
        options.append("-XX:StartFlightRecording=settings=logout.jfc,filename=leave.jfr,dumponexit=true")
    program = ["-cp", overlay, "org.bukkit.craftbukkit.Main"] if overlay else ["-jar", jar]
    with log.open("wb") as output:
        proc = subprocess.Popen([*options, *program, "--nogui"], cwd=home, stdin=subprocess.PIPE, stdout=output,
                                stderr=subprocess.STDOUT)
        try:
            interact(home, log, proc, port, phase, bool(overlay), pressure, samples, layout)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=100)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    text = log.read_text("utf8", errors="replace")
    if proc.returncode or "Saved all worlds" not in text or "STATS_READY " + phase not in text:
        raise ValueError("未正常保存 " + str(log))
    watching = False
    for line in text.splitlines():
        if "ERROR]" not in line:
            continue
        if overlay and "FoliaWatchdogThread" in line and "Tick region located" in line:
            watching = True
        elif not (watching and re.search(r"ERROR\]:\s+(?:---|Current Thread:|PID:|Stack:|[\w.$/@:-]+\()", line)):
            raise RuntimeError("未知异常 " + line)
    return text


def run(args):
    layout = args.layout
    if args.official:
        reference.check_inputs()
        jar, meta = reference.SERVER, None
    else:
        jar, meta = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="stats-logout-", dir=reference.WORK))
    print(root, flush=True)
    reference.compile_checks()
    overlay = build_probe(args.source or args.candidate, jar, meta, root) if args.delay else None
    if args.traded:
        cp = reference.unpack_classpath(jar, root / "trade-runtime", meta["serverSha256"], "CocoHeart")
        subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp",
                        str(reference.CLASSES) + os.pathsep + cp, "-d", reference.CLASSES,
                        reference.ROOT / "verification/commerce/StatsTrialTrades.java"], check=True)
    home = root / "test"
    world_trial.prepare(home, "stats", traded=args.traded)
    (home / "whitelist.json").write_text(json.dumps([dict(name=n, uuid=str(item_trial.profile(n))) for n in actors(layout)]), "utf8")
    shutil.copyfile(reference.ROOT / "verification/logout.jfc", home / "logout.jfc")
    if args.save_on_quit:
        (home / "quit-save.trial").touch()
    session(home, jar, "seed", None, layout)
    stats = home / "cocoheart_trial_stats/players/stats" / (str(item_trial.profile(actors(layout)[0])) + ".json")
    old = stats.stat().st_size
    if json.loads(stats.read_text("utf8"))["stats"]["minecraft:custom"]["minecraft:jump"] != 30:
        raise ValueError("初始统计不符")
    samples = []
    try:
        text = session(home, jar, "stall", overlay, layout, args.pressure, samples)
    except (ValueError, RuntimeError, TimeoutError):
        # 不降低失败标准。若计时完整，另外保存可复盘的等待明细，不能混入通过样本。
        recording = home / "leave.jfr"
        if recording.is_file():
            try:
                partial = logout_report.measure(recording, False, expected=None)
                (root / "incomplete.json").write_text(json.dumps(dict(verified=False, measurements=partial),
                                                                indent=2), "utf8")
            except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as failure:
                print("退出记录不完整，保留原始文件", type(failure).__name__)
        raise
    calls = logout_report.read_events(home / "leave.jfr")
    measurements = logout_report.summarize(calls, not args.official, expected=len(actors(layout)))
    data = dict(program=legacy_trial.sha(jar), simulated=args.delay, before=old, measurements=measurements)
    data["layout"] = layout
    data["timeline"] = (compare_clocks if layout == "single" else group_clock)(calls, samples)
    if layout != "single":
        # 单列前四名，绝不混入稍后才退出的三名对照角色。
        first = sorted((s for s in calls if s.name == logout_report.LEAVE), key=lambda s: s.start)[:4]
        selected = [c for c in calls if c.name != logout_report.LEAVE or c in first]
        data["firstFour"] = logout_report.summarize(selected, not args.official, expected=4)
    data["pressure"] = args.pressure
    data["saveOnQuit"] = args.save_on_quit
    if args.save_on_quit:
        counts = [p["saveCount"] for group in measurements for p in group["players"]]
        if counts.count(2) != len(actors(layout)) - 3:
            raise ValueError("退出时额外保存次数不符")
    if args.pressure and not data["timeline"]["competingForces"]:
        raise ValueError("压力文件的实际写入时段没有重叠")
    if args.delay:
        segment = text.split("STATS_WAIT_BEGIN oldBytes=")[1].split("STATS_WAIT_END")[0]
        counts = [list(map(int, row)) for row in re.findall(r"STATS_PROGRESS (\d+) (\d+) (\d+)", segment)]
        if len(counts) < 2:
            raise ValueError("缺少等待期间的进度")
        delta = [b - a for a, b in zip(counts[0], counts[-1])]
        data.update(during=int(segment.splitlines()[0].strip()), ticks=delta)
        if delta[0] != 0 or min(delta[1:]) < 1:
            raise ValueError("地区等待情况不符")
    if json.loads(stats.read_text("utf8"))["stats"]["minecraft:custom"]["minecraft:jump"] != 31:
        raise ValueError("统计没有更新")
    recovered = session(home, jar, "read", None, layout)
    if args.traded:
        for phase, lines in [("stall", text), ("read", recovered)]:
            if sorted(re.findall(r"TRADED_BARREL " + phase + r" (\d+)", lines)) != ["0", "4", "5", "6"]:
                raise ValueError("交接试验四只桶不完整")
        writes = [w for group in data["firstFour"] for row in group["players"] for w in row["writes"]]
        data["tradeUpdates"] = sum(w.get("tradeForces", 0) for w in writes)
        if data["tradeUpdates"] != 4:
            raise ValueError("应有四次真实核对文件写入")
    data["verified"] = True
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("STATS_OK", data.get("during"), data.get("ticks"), [g["connectionMs"] for g in measurements])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    version = parser.add_mutually_exclusive_group(required=True)
    version.add_argument("--candidate", type=Path)
    version.add_argument("--official", action="store_true")
    parser.add_argument("--traded", action="store_true", help="先真实领取，再在退出前转入木桶")
    parser.add_argument("--save-on-quit", action="store_true", help="模拟插件在退出事件中主动要求另存一次")
    parser.add_argument("--source", type=Path, help="仅用于模拟等待，提供同一份内部核心的源码目录")
    parser.add_argument("--layout", choices=["single", "same", "spread"], default="single",
                        help="单人、四人同区退出或四人分散在三个地区退出")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--pressure", action="store_true", help="在真实退出时刻对同一磁盘上的独立试验文件做限量写入")
    mode.add_argument("--delay", action="store_true", help="只在中间轮的一个角色插入 10.31 秒可识别等待")
    parser.add_argument("--accept-eula", action="store_true")
    options = parser.parse_args()
    if options.traded and (options.official or options.layout == "single"):
        parser.error("--traded 需要带交易接口的候选和四人退出")
    if options.delay and options.layout != "single":
        parser.error("人为等待只用于单人对照")
    if options.official and (options.delay or options.source):
        parser.error("官方对照只允许实际运行，不接受修改程序的参数")
    if not options.accept_eula:
        parser.error("先确认游戏使用协议")
    run(options)
