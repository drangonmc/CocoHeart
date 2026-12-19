"""两名测试角色实际进退、重开读档、停用和独立记录复核。所有进程均在本次试验内收回。"""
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
from zipfile import ZipFile

import item_trial
import legacy_trial
import longrun
import longrun_kit
import longrun_report as report
import recorder_build
import reference
import status_build

ACTORS = ("CocoWest", "CocoEast")


def check(ok, reason):
    if not ok:
        raise RuntimeError("长跑工具试验 " + reason)


def test_jar(root, cp, recorder):
    classes = root / "probe"
    src = reference.ROOT / "verification/recorder"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", str(recorder)+os.pathsep+cp,
                    "-d", classes, *sorted(src.glob("*.java"))], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join((str(classes), str(recorder), cp)),
                    "cn.hotcoco.cocoheart.recorder.RecorderCheck"], cwd=root, check=True, timeout=30)
    fixture = root / "probe.jar"
    with ZipFile(fixture, "x") as bundle:
        bundle.writestr("plugin.yml", "name: CocoRecordTrial\nversion: '1'\nmain: cn.hotcoco.cocoheart.verify.RecorderTrial\n"
                        "api-version: '26.3'\nfolia-supported: true\nsoftdepend: [CocoHeartRecorder]\ncommands:\n  recorddisable: {}\n")
        for cls in classes.rglob("RecorderTrial*.class"):
            bundle.write(cls, cls.relative_to(classes).as_posix())
    return fixture


def run_one(kit, home, port, phase, *, timeline=False):
    local = phase != "public-settings"
    if local:
        command = [sys.executable, "-B", "-X", "utf8", "-c",
                   "from pathlib import Path;import longrun,sys;sys.exit(longrun.foreground("
                   "Path.cwd(),Path(sys.argv[1]),2200,test=True))", str(home)]
    else:
        command = [sys.executable, "-B", "-X", "utf8", "longrun.py", "start", str(home), "--heap-mib", "2200"]
    log = home.parent / (phase + ".log")
    clients = {}
    session = None
    with ExitStack() as stack:
        output = stack.enter_context(log.open("wb"))
        process = subprocess.Popen(command, cwd=kit, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)

        def send(value):
            process.stdin.write((value + "\n").encode("ascii"))
            process.stdin.flush()

        def wait(label, condition, timeout=35):
            until = time.monotonic() + timeout
            while time.monotonic() < until and process.poll() is None:
                lines = log.read_text("utf8", errors="replace")
                if "generated an exception" in lines or "ERROR]" in lines:
                    raise RuntimeError("检查隔离服错误 " + str(log))
                if condition(lines):
                    print("OBSERVED", phase, label, flush=True)
                    return lines
                if clients:
                    for conn in select.select(list(clients), [], [], .06)[0]:
                        who, reader = clients[conn]
                        who.receive(reader)
                else:
                    time.sleep(.1)
            raise TimeoutError(f"{phase} {label} {log}")

        def connect(name):
            conn = stack.enter_context(socket.create_connection(("127.0.0.1", port), timeout=10))
            reader = stack.enter_context(conn.makefile("rb", buffering=0))
            client = legacy_trial.Client(conn, port, name)
            clients[conn] = (client, reader)
            return client

        def measured(online, stage, joins):
            file = session / "samples.tsv"
            if not file.is_file():
                return False
            rows = file.read_bytes().splitlines(keepends=True)
            if len(rows) < 3 or not rows[-1].endswith(b"\n"):
                return False
            row = report.decode(rows[-1], report.metadata(session / "begin.json"))
            return (row["online"] == online and row["phase"] == stage and row["joins"] == joins
                    and (not local or row["opens"] >= joins))

        def disconnect(client):
            _, reader = clients.pop(client.connection)
            reader.close()
            client.connection.close()

        def hold(seconds):
            end = time.monotonic() + seconds
            wait("hold-" + str(seconds), lambda _: time.monotonic() >= end, seconds + 12)

        try:
            text = wait("ready", lambda t: "Done (" in t and "COCO_RECORD_START " in t and
                        f"Starting Minecraft server on 127.0.0.1:{port}" in t, 140)
            token = re.search(r"(?m)^RUN ([0-9a-f]{32})\r?$", text).group(1)
            session = home / "observations" / token
            if local:
                send("cocophase bases")
                west, east = [connect(name) for name in ACTORS]
                expected = "seed" if phase == "seed" else "read"
                wait("two-regions", lambda t: all(f"RECORD_ACTOR {expected} slot={n}" in t for n in (3, 19))
                     and west.confirmations and east.confirmations)
                wait("event-counts", lambda t: measured(2, "bases", 2))
                if phase == "seed":
                    send("cocostatus report")
                    wait("status", lambda t: "中心区块" in t)
                    if timeline:
                        hold(13)
                    disconnect(east)
                    wait("quit", lambda t: "CocoEast left the game" in t)
                    if timeline:
                        wait("one-online", lambda t: measured(1, "bases", 2))
                        hold(12)
                    send("cocophase mixed")
                    east = connect("CocoEast")
                    wait("return", lambda t: "RECORD_ACTOR read slot=19" in t and east.confirmations)
                    wait("return-counts", lambda t: measured(2, "mixed", 3))
                    if timeline:
                        hold(12)
                        disconnect(west)
                        wait("one-left", lambda t: measured(1, "mixed", 3))
                        disconnect(east)
                        send("cocophase idle")
                        wait("empty", lambda t: measured(0, "idle", 3))
                        hold(12)
                        send("cocophase recovery")
                        west, east = [connect(name) for name in ACTORS]
                        wait("both-returned", lambda t: measured(2, "recovery", 5))
                        hold(18)
                if phase == "disable":
                    send("recorddisable")
                    wait("disabled", lambda t: "RECORD_DISABLED" in t)
                    before = report.digest(session / "samples.tsv")
                    send("cocostatus report")
                    wait("other-still-works", lambda t: "中心区块" in t)
                    check(before == report.digest(session / "samples.tsv"), "停用后仍在写入")
            else:
                wait("empty-whitelist", lambda t: measured(0, "idle", 0))
            live = subprocess.run([sys.executable, "-B", "-X", "utf8", "longrun_report.py", session, "--live", "--json"],
                                  cwd=kit, capture_output=True, timeout=15)
            check(live.returncode == (3 if phase == "disable" else 2) and
                  not json.loads(live.stdout)["finished"], "进行中报告误算完成")
        finally:
            if process.poll() is None:
                # 启动报错时也等控制台可用，避免把停止命令交给尚未初始化的世界。
                deadline = time.monotonic() + 120
                while process.poll() is None and time.monotonic() < deadline:
                    if "Done (" in log.read_text("utf8", errors="replace"):
                        break
                    time.sleep(.15)
                try:
                    process.communicate(b"stop\n" if process.poll() is None else None, timeout=120)
                except subprocess.TimeoutExpired:
                    # 不向按编号猜测的其他进程发信号。
                    raise RuntimeError(f"隔离服停止超时，请查 {log}") from None
        check(process.returncode == (3 if phase == "disable" else 0), f"{phase} 启动器返回 {process.returncode} {log}")
    summary = report.analyze(session)
    check(summary["process"]["exitCode"] == 0 and not summary["targetAccepted"], "退出或验收判断错误")
    check(summary["intact"] == (phase != "disable"), "停用判断错误")
    if local:
        check(summary["peak"]["online"] == 2 and summary["peak"]["regions"] >= 2, "地区/人数")
        check(summary["totals"]["joins"] == (5 if timeline and phase == "seed" else 3 if phase == "seed" else 2), "进入次数")
        check(summary["totals"]["teleports"] == summary["totals"]["joins"], "每次进场的插件传送只应触发一次事件")
    html = home.parent / (phase + ".html")
    draw = subprocess.run([sys.executable, "-B", "-X", "utf8", "longrun_report.py", session, "--html", html],
                          cwd=kit, capture_output=True, timeout=30)
    check(draw.returncode == process.returncode and html.is_file(), "时间图状态")
    clean = html.read_bytes() + b"\n".join(p.read_bytes() for p in session.iterdir())
    check(all(word not in clean for word in (b"CocoWest", b"CocoEast", b"127.0.0.1", b"jdbc:", b"cocoheart_trial_")),
          "匿名范围")
    result = dict(phase=phase, samples=summary["samples"], observedMs=summary["observedMs"], measured=summary["measured"],
                  phases=summary["phases"], selectedEvents={k: summary["totals"][k] for k in ("joins", "quits", "opens", "teleports")},
                  maxGapMs=summary["maxGapMs"], peak=summary["peak"], process=summary["process"],
                  warnings=summary["warnings"], intact=summary["intact"], wrapper=process.returncode,
                  hash=report.digest(session / "samples.tsv"), serverLog=report.digest(log))
    print("RESULT", phase, summary["intact"], result["samples"], flush=True)
    return session, result


def trial(args):
    root = Path(tempfile.mkdtemp(prefix="longrun-test-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    cp = reference.classpath()
    recorder = recorder_build.build(cp, root)
    fixture = test_jar(root, cp, recorder)
    kit = root / "package"
    longrun_kit.assemble(kit, args.candidate, recorder, manual=False)
    if args.kit:
        for name in (longrun.CORE, longrun.PLUGIN, "longrun.py", "longrun_report.py",
                     "longrun_view.py", "longrun_view.html", "kit.json"):
            check(report.digest(kit / name) == report.digest(args.kit / name), "交付件与源码不符")
        kit = args.kit.resolve()
    info = longrun.check_files(kit)
    info.update(sessions=[], targetAccepted=False)
    sessions = []
    for local in ([False] if args.settings_only else [True] if args.fixture_only else [True, False]):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        home = root / ("test" if local else "普通 白名单")
        if local:
            longrun.prepare(kit, home, port, fixture=True)
            (home / "whitelist.json").write_text(json.dumps(
                [dict(name=p, uuid=str(item_trial.profile(p))) for p in ACTORS]), "utf8")
            (home / "config").mkdir()
            (home / "config/paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "utf8")
            for plugin in (fixture, status_build.build(cp, root)):
                shutil.copyfile(plugin, home / "plugins" / plugin.name)
        else:
            subprocess.run([sys.executable, "-B", "-X", "utf8", "longrun.py", "init", home, "--port", str(port),
                            "--accept-eula"], cwd=kit, check=True, timeout=25)
            # 只在本机试跑限制视距，不把低视距写入服主的试验模板。
            with (home / "server.properties").open("a", encoding="ascii") as props:
                props.write("view-distance=3\nsimulation-distance=3\n")
        (home / "cache").mkdir()
        shutil.copyfile(reference.VANILLA, home / "cache" / reference.VANILLA.name)
        for phase in (("seed", "read", "disable") if local else ("public-settings",)):
            session, result = run_one(kit, home, port, phase, timeline=args.timeline)
            check(session.name not in sessions, "场次混用")
            sessions.append(session.name)
            info["sessions"].append(result)
            (root / "report.json").write_text(json.dumps(info, ensure_ascii=False, indent=2) + "\n", "utf8")
            if phase == "seed":
                (home / "expect-items.trial").touch()
    print("LONGRUN_TRIAL_OK", len(sessions), info["program"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--kit", type=Path)
    parser.add_argument("--timeline", action="store_true", help="在首场另加两人交替进退和重新入场，校验时间图")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--settings-only", action="store_true")
    modes.add_argument("--fixture-only", action="store_true")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    trial(parser.parse_args())
