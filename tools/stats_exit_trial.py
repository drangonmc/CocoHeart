"""在新白名单世界核对统计保存、同区等待和两个远区的进度。时间注入仅用于独立试验进程。"""
import argparse
from contextlib import ExitStack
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

ACTORS = ["StatTrial" + str(i) for i in range(4)]
SOURCE = "net/minecraft/stats/ServerStatsCounter.java"


def build_probe(folder, jar, manifest, root):
    source = folder.resolve() / "source" / candidate.MC / "java" / SOURCE
    if not source.resolve().is_relative_to(reference.WORK.resolve()) or not source.is_file():
        raise ValueError("需要包含源码的本机隔离构建目录")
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


def interact(home, log, proc, port, phase, delayed):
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
        for name in ACTORS:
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
                sock = next(iter(clients))
                clients.pop(sock)
                sock.shutdown(socket.SHUT_RDWR)
                departed = True
            if departed and "StatTrial0 lost connection" in lines:
                if delayed and "STATS_WAIT_END" not in lines:
                    continue
                time.sleep(.7)
                break
    while not all(name + " lost connection" in status() for name in ACTORS):
        time.sleep(.1)
    time.sleep(.6)


def session(home, jar, phase, overlay):
    port = player_trial.configure_port(home)
    log = home.parent / (phase + ".log")
    options = ["java", "-Xmx2300M", "-XX:ActiveProcessorCount=5", "-Dterminal.ansi=false", "-Dterminal.jline=false",
               "-Dtrial.phase=" + phase, "-Dtrial.player=" + str(item_trial.profile(ACTORS[0])) + ".json"]
    if sys.platform == "win32":
        options.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    if phase == "stall":
        options.append("-XX:StartFlightRecording=settings=logout.jfc,filename=leave.jfr,dumponexit=true")
    program = ["-cp", overlay, "org.bukkit.craftbukkit.Main"] if overlay else ["-jar", jar]
    with log.open("wb") as output:
        proc = subprocess.Popen([*options, *program, "--nogui"], cwd=home, stdin=subprocess.PIPE, stdout=output,
                                stderr=subprocess.STDOUT)
        try:
            interact(home, log, proc, port, phase, bool(overlay))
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
    jar, meta = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="stats-logout-", dir=reference.WORK))
    print(root, flush=True)
    reference.compile_checks()
    overlay = build_probe(args.candidate, jar, meta, root) if args.delay else None
    home = root / "test"
    world_trial.prepare(home, "stats")
    (home / "whitelist.json").write_text(json.dumps([dict(name=n, uuid=str(item_trial.profile(n))) for n in ACTORS]), "utf8")
    shutil.copyfile(reference.ROOT / "verification/logout.jfc", home / "logout.jfc")
    session(home, jar, "seed", None)
    stats = home / "cocoheart_trial_stats/players/stats" / (str(item_trial.profile(ACTORS[0])) + ".json")
    old = stats.stat().st_size
    if json.loads(stats.read_text("utf8"))["stats"]["minecraft:custom"]["minecraft:jump"] != 30:
        raise ValueError("初始统计不符")
    text = session(home, jar, "stall", overlay)
    measurements = logout_report.measure(home / "leave.jfr", True, expected=4)
    data = dict(program=legacy_trial.sha(jar), simulated=args.delay, before=old, measurements=measurements)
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
    session(home, jar, "read", None)
    data["verified"] = True
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("STATS_OK", data.get("during"), data.get("ticks"), [g["connectionMs"] for g in measurements])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--delay", action="store_true", help="只在中间轮的一个角色插入 10.31 秒可识别等待")
    parser.add_argument("--accept-eula", action="store_true")
    options = parser.parse_args()
    if not options.accept_eula:
        parser.error("先确认游戏使用协议")
    run(options)
