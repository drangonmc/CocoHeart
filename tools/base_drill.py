"""四地生电和个人末影箱演练。只连接本次创建并已确认回环地址的独立游戏进程。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import re
import select
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time
from zipfile import BadZipFile

import base_samples
import longrun
import longrun_report as report
import longrun_view
from longrun_report import Invalid, digest, require
from peak_reader import Monitor, PeakClient
from trial_protocol import ADDRESS, PROTOCOL, number, profile

PLUGIN = "CocoHeartBases-1.0.0.jar"
EXTRAS = {PLUGIN, "base_drill.py", "base_samples.py", "Bases.sh", "Bases.cmd", "BASES.md",
          "trial_protocol.py", "peak_reader.py", "drill.json", "SHA256SUMS"}
COUNTS = (4, 8, 50, 100, 200)
PHASES = ("build", "refill", "verify")
LABEL = {"build": "建造并存入末影箱", "refill": "重开补料并取回", "verify": "再次重开核对"}
MENU = re.compile(r"\[CocoHeartBases\] DRILL_MENU (\d+) (\d+) (\d+)")
OK = re.compile(r"\[CocoHeartBases\] DRILL_OK (\d+) (\d+) (\d+) (\d+)")


def verify(kit):
    longrun.verify_kit(kit)
    listing = kit / "BASES-SHA256SUMS"
    report.regular(listing, 65536)
    missing = EXTRAS.copy()
    for line in listing.read_text("ascii").splitlines():
        expected, sep, name = line.partition("  ")
        require(sep and name in missing and digest(kit / name) == expected, "四地试验文件与清单不符")
        missing.remove(name)
    require(not missing, "四地清单缺项")
    spec = report.metadata(kit / "drill.json")
    require(report.integer(spec, "format") == 1 and report.integer(spec, "protocol") == PROTOCOL,
            "四地试验协议版本不符")
    for key in ("program", "plugin", "plan", "cache"):
        report.fingerprint(spec, key)
    require(spec["program"] == longrun.check_files(kit)["program"] and spec["plugin"] == digest(kit / PLUGIN),
            "试验用的核心或插件已变更")
    return spec


def roster(count):
    require(type(count) is int and count in COUNTS, "人数需要使用指定档位")
    return [f"CocoMill{i:03d}" for i in range(count)]


def percentiles(times):
    if not times:
        return None
    ordered = sorted(times)
    return [round(ordered[(p * len(times) - 1) // 100] / 1e6, 3) for p in (50, 95, 99, 100)]


def inspect(text, phase, count, *, machines=None):
    if machines is None:
        machines = base_samples.inspect(text, phase)
    require(machines["passed"], "四地机器有不符项，请保留日志中的 BASE_DIFF")
    start = max(row["startNs"] for row in machines["sites"])
    end = min(row["endNs"] for row in machines["sites"])
    for event in ("ARRIVED", "ALL", "LEFT"):
        require(re.findall(r"DRILL_" + event + r" (\d+)", text) == [str(count)], "进退或在场人数不符")
    require("DRILL_EARLY_LEAVE" not in text and "keepalive timeout" not in text.lower(), "提前离开或心跳超时")
    replies = [tuple(map(int, entry)) for entry in OK.findall(text)]
    target = list(range(count))
    require(sorted(entry[0] for entry in replies) == target, "重开时角色重复或缺少物品核对")
    require(sorted(int(i) for i, _, _ in MENU.findall(text)) == ([] if phase == "verify" else target),
            "窗口数与角色名单不符")
    waits = []
    for _, opened, received, checked in replies:
        if phase == "verify":
            require(opened == received == 0 and start <= checked <= end, "末次读档混入操作或错过四地窗口")
        else:
            require(start <= opened <= received <= checked <= end, "点击或物品检查未处于四地同时运转的窗口")
            waits.append(received - opened)
    return dict(machines=machines, playersChecked=len(replies), clicks=len(waits), menuToEventMs=percentiles(waits))


def last_sample(folder, begin):
    path = folder / "samples.tsv"
    if not path.is_file():
        return None
    rows = path.read_bytes().splitlines(keepends=True)
    if len(rows) < 2 or not rows[-1].endswith(b"\n"):
        return None
    return report.decode(rows[-1], begin)


def plateau(row, size):
    return (row["phase"] == "bases" and row["online"] == row["joins"] == size and row["quits"] == 0
            and row["kicks"] == 0 and row["regions"] - row["missing"] >= 4)


def confirm_samples(folder, first, size):
    begin = report.metadata(folder / "begin.json")
    lines = (folder / "samples.tsv").read_bytes().splitlines(keepends=True)[1:]
    rows = [report.decode(raw, begin) for raw in lines]
    full = [row for row in rows if first <= row["seq"] < first + 3]
    require(len(full) == 3 and all(plateau(row, size) for row in full), "缺少到齐后连续三次四地在线采样")
    require(rows[-1]["online"] == 0 and rows[-1]["quits"] == size, "未记录全部退出")
    return [row["seq"] for row in full]


def click(client, menu, state, phase):
    require(phase in ("build", "refill") and 0 < menu < 128 and 0 <= state <= 32767, "试验窗口不符")
    # 上方 27 格，下面 27 格主背包，再下面为快捷栏。真实结果交由服务器计算。
    slot = 56 if phase == "build" else 0
    client.send(18, number(menu) + number(state) + struct.pack(">hb", slot, 0) + number(1) + bytes([0, 0]))


def interact(log, process, home, phase, port, names, monitor, row):
    size = len(names)
    order = list(range(size))
    if phase == "refill":
        order.reverse()
    limit = time.monotonic() + 240 + size * 2
    clients, sockets, sent = {}, {}, set()
    first = next_io = next_connection = 0
    recording = begin = None
    leaving = False
    lines = ""
    with ExitStack() as handles, log.open("r", encoding="utf8", errors="replace") as output:
        while process.poll() is None and time.monotonic() < limit:
            now = time.monotonic()
            if sockets:
                monitor.tick()
            if now >= next_io:
                next_io = now + .05
                lines += output.read()
                require(not any(s in lines for s in (" ERROR]:", " FATAL]:", "generated an exception",
                        "Could not pass event", "DRILL_EARLY_LEAVE")), "服务器或试验任务报错，请看本场日志")
                if begin is None:
                    if "Done (" not in lines:
                        time.sleep(.08)
                        continue
                    require(f"Starting Minecraft server on {ADDRESS}:{port}" in lines
                            and f"DRILL_READY {phase} {size}" in lines, "未确认隔离地址或四地试验插件")
                    match = re.search(r"(?m)^RUN ([0-9a-f]{32})\r?$", lines)
                    require(match and "COCO_RECORD_START " + match[1] in lines, "未识别本场记录")
                    row["run"] = match[1]
                    recording = home / "observations" / match[1]
                    begin = report.metadata(recording / "begin.json")
                    process.stdin.write(b"cocophase bases\n")
                    process.stdin.flush()
                for who, menu, state in MENU.findall(lines):
                    i = int(who)
                    if i not in sent:
                        require(i in clients and clients[i].confirmations > 0, "角色尚未载入")
                        click(clients[i], int(menu), int(state), phase)
                        sent.add(i)
                sample = last_sample(recording, begin)
                if sample is not None:
                    if (not first and f"DRILL_ARRIVED {size}" in lines and len(clients) == size
                            and all(c.confirmations >= (2 if phase == "build" else 1) for c in clients.values())):
                        first = sample["seq"] + 1
                        row["firstFullSampleRequired"] = first
                        print("  全员载入，检查四地机器和物品", flush=True)
                    if (first and sample["seq"] >= first + 2 and not leaving and
                            f"DRILL_ALL {size}" in lines and "BASE_DONE " + phase in lines):
                        require(len(sent) == (0 if phase == "verify" else size), "缺少试验角色点击")
                        leaving = True
                        next_connection = now
                    if leaving and not sockets and f"DRILL_LEFT {size}" in lines and sample["online"] == 0 and sample["quits"] == size:
                        return recording, first
            if begin is None:
                time.sleep(.05)
                continue
            if not leaving and len(clients) < size and now >= next_connection:
                i = order[len(clients)]
                conn = handles.enter_context(socket.create_connection((ADDRESS, port), timeout=10))
                actor = PeakClient(conn, port, names[i])
                clients[i] = sockets[conn] = actor
                monitor.clients.append(actor)
                next_connection = now + .2
                if len(clients) % 25 == 0:
                    print("  已连接", len(clients), flush=True)
            if leaving and sockets and now >= next_connection:
                conn = next(iter(sockets))
                sockets.pop(conn)
                conn.close()
                next_connection = now + .22
            if sockets:
                for conn in select.select(list(sockets), [], [], .02)[0]:
                    monitor.receive(sockets[conn], None)
            else:
                time.sleep(.05)
    raise Invalid("本场未完成，检查日志、运行资源和退出记录")


def run_id(log):
    report.regular(log, 32 * 1024 * 1024)
    runs = re.findall(rb"(?m)^RUN ([0-9a-f]{32})\r?$", log.read_bytes())
    require(len(runs) == 1, "未找到唯一的开服编号")
    return runs[0].decode("ascii")


def collect(root, phase, row):
    """启动器可能在首个样本前退出。只认本次输出中的一条 RUN 和相符的起止记录。"""
    log = root / (phase + ".log")
    row["log"] = digest(log)
    token = run_id(log)
    require(row.get("run", token) == token, "本场编号与启动时不符")
    row["run"] = token
    folder = root / "test/observations" / token
    timeline = longrun_view.Timeline()
    try:
        summary = report.analyze(folder, timeline=timeline)
    except (OSError, Invalid) as error:
        summary = report.incomplete(folder, error)
    row["recording"] = summary
    html = root / (phase + ".html")
    longrun_view.export(html, folder, summary, timeline)
    row["html"] = digest(html)
    return summary


def session(kit, root, phase, port, names, heap, row):
    home = root / "test"
    log = root / (phase + ".log")
    size = len(names)
    (home / "base-drill.trial").write_text(f"{phase} {size}\n", "ascii")
    monitor = Monitor("buffered", False)
    # 仅此处能启动新建的离线短测目录。普通长跑入口始终要求在线验证。
    command = [sys.executable, "-B", "-X", "utf8", "-c",
               "from pathlib import Path;import longrun,sys;sys.exit(longrun.foreground("
               "Path.cwd(),Path(sys.argv[1]),int(sys.argv[2]),test=True))", str(home), str(heap)]
    with log.open("xb") as output:
        proc = subprocess.Popen(command, cwd=kit, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        try:
            folder, first = interact(log, proc, home, phase, port, names, monitor, row)
        finally:
            monitor.stop()
            if proc.poll() is None:
                proc.communicate(b"stop\n", timeout=150)
            row["launcherExit"] = proc.returncode
            row["connections"] = len(monitor.clients)
            row["beats"] = sum(c.beats for c in monitor.clients)
            row["replies"] = sum(c.replies for c in monitor.clients)
            summary = collect(root, phase, row)
    require(proc.returncode == 0, "启动器或记录器未正常结束")
    text = log.read_text("utf8", errors="replace")
    # 先保留独立的机器计数。业务失败时仍要看出是哪几地未达标。
    machines = base_samples.inspect(text, phase)
    if not machines["passed"]:
        row["machineDifferences"] = [s["differences"] for s in machines["sites"]]
        row["machineChecks"] = [s["checks"] for s in machines["sites"]]
        raise Invalid("机器产量、格位或状态与预期不符，请查看各地差异次数")
    row.update(inspect(text, phase, size, machines=machines))
    require(len(monitor.clients) == size and all(c.beats > 0 and c.beats == c.replies for c in monitor.clients),
            "各连接的心跳与回复未配对")
    files = home / longrun.WORLD / "players/data"
    require({p.stem for p in files.glob("*.dat")} == {str(profile(n)) for n in names}, "落盘玩家名单不符")
    row["playerFiles"] = size
    require(summary["intact"] and summary["mode"] == "fixture" and summary["peak"]["online"] == size
            and summary["process"]["exitCode"] == 0 and summary["totals"]["joins"] == summary["totals"]["quits"] == size
            and summary["totals"]["opens"] == row["clicks"] and not summary["totals"]["kicks"],
            "开窗、进退或保存与记录器不符")
    row["fullSamples"] = confirm_samples(folder, first, size)
    row["passed"] = True
    print(f"  {size} 份玩家档，{row['clicks']} 次点击，记录完整。{phase}.html", flush=True)


def run(kit, args):
    spec = verify(kit)
    names = roster(args.players)
    require(1024 <= args.heap_mib <= 262144, "请核对可用内存，最大堆至少 1024 MiB")
    require(digest(args.cache) == spec["cache"], "需要锁定的 Mojang 26.3 原版服务端缓存")
    root = Path(tempfile.mkdtemp(prefix="four-bases-", dir=kit)).resolve()
    print("本场目录", root, flush=True)
    trial = dict(spec, players=args.players, reader="buffered", phases={}, targetAccepted=False, passed=False)
    home = root / "test"
    with socket.socket() as probe:
        probe.bind((ADDRESS, 0))
        port = probe.getsockname()[1]
    longrun.prepare(kit, home, port, fixture=True)
    (home / "cache").mkdir()
    target = home / "cache" / "mojang_26.3.jar"
    shutil.copyfile(args.cache, target)
    require(digest(target) == spec["cache"], "游戏缓存复制不完整")
    (home / "whitelist.json").write_text(json.dumps([dict(name=n, uuid=str(profile(n))) for n in names]), "ascii")
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text(
        "_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "ascii")
    shutil.copyfile(kit / PLUGIN, home / "plugins" / PLUGIN)
    for phase in PHASES:
        print(LABEL[phase], flush=True)
        row = trial["phases"][phase] = dict(passed=False)
        try:
            require(digest(home / "plugins" / PLUGIN) == spec["plugin"], "试验插件变化")
            session(kit, root, phase, port, names, args.heap_mib, row)
            require(row["recording"]["program"] == spec["program"], "记录对应的程序不符")
            ids = [v["run"] for v in trial["phases"].values()]
            require(len(ids) == len(set(ids)), "混用多次开服记录")
            trial["passed"] = phase == PHASES[-1]
        except Exception as error:
            row["passed"] = False
            trial.update(failedPhase=phase, failure=type(error).__name__)
            if isinstance(error, Invalid):
                trial["reason"] = str(error)
            process = row.get("recording", {}).get("process", {})
            report.show_process(process)
            if process.get("invalidLists"):
                trial["reason"] = "试验服名单读取失败，原件请保留"
            raise
        finally:
            tmp = root / "report.tmp"
            tmp.write_text(json.dumps(trial, ensure_ascii=False, indent=2) + "\n", "utf8")
            tmp.replace(root / "report.json")
    print("四地、每人存取与两次读回均已核对。三场单独计时，未验收长期运行。", flush=True)


def same_summary(saved, measured):
    # JSON 字段中的天数会由整数转成字符串。严格区分 0、false 和缺项。
    def canonical(data):
        return json.dumps(json.loads(json.dumps(data, allow_nan=False)), sort_keys=True)
    return canonical(saved) == canonical(measured)


def review(kit, root):
    """重新从单场控制台和记录器复盘。没有成功完成的三次开服一律报缺项。"""
    spec = verify(kit)
    report.directory(root)
    home = root / "test"
    report.directory(home)
    report.directory(home / "observations")
    trial = report.metadata(root / "report.json")
    require(all(same_summary(trial.get(k), v) for k, v in spec.items()), "汇总与这份试验包不符")
    size = report.integer(trial, "players")
    roster(size)
    phases = trial.get("phases")
    require(isinstance(phases, dict) and list(phases) == list(PHASES)[:len(phases)]
            and trial.get("reader") == "buffered" and trial.get("targetAccepted") is False, "阶段或试验范围异常")
    expected_plugins = longrun.group_hash([kit / PLUGIN, kit / longrun.PLUGIN])
    seen = set()
    for phase, saved in phases.items():
        require(isinstance(saved, dict), "阶段明细无效")
        log = root / (phase + ".log")
        token = run_id(log)
        require(token not in seen and token == saved.get("run") and digest(log) == saved.get("log"),
                "场次或控制台文件已变化")
        seen.add(token)
        folder = home / "observations" / token
        try:
            summary = report.analyze(folder)
        except (OSError, Invalid) as error:
            summary = report.incomplete(folder, error)
        require(same_summary(saved.get("recording"), summary), "采样、退出单或保存结果与汇总不符")
        require(digest(root / (phase + ".html")) == saved.get("html"), "对应的时间图已变化")
        print(LABEL[phase])
        report.show_process(summary["process"])
        require(saved.get("passed") is True and summary["intact"] and summary["process"]["exitCode"] == 0
                and summary["program"] == spec["program"] and summary["plugins"] == expected_plugins
                and summary["mode"] == "fixture" and summary["pluginCount"] == 2, "本阶段未完整通过")
        text = log.read_text("utf8", errors="replace")
        require(text.count(f"DRILL_READY {phase} {size}") == 1 and text.count("DRILL_READY ") == 1
                and text.count(f"EXIT 0 RUN {token}") == 1, "场次、人数或进程结束标志不符")
        facts = inspect(text, phase, size)
        require(all(same_summary(saved.get(k), v) for k, v in facts.items()), "角色动作、四地机器或计时与汇总不符")
        require(report.integer(saved, "connections") == report.integer(saved, "playerFiles") == size
                and report.integer(saved, "beats", size) == report.integer(saved, "replies", size)
                and report.integer(saved, "launcherExit") == 0, "连接、心跳、人数或退出状态有缺项")
        require(summary["peak"]["online"] == summary["totals"]["joins"] == summary["totals"]["quits"] == size
                and summary["totals"]["opens"] == facts["clicks"] and not summary["totals"]["kicks"], "采样与操作不符")
        samples = confirm_samples(folder, report.integer(saved, "firstFullSampleRequired", 1), size)
        require(same_summary(saved.get("fullSamples"), samples), "全员到齐记录有误")
        print(f"  {size} 人，点击 {facts['clicks']} 次，四地同时运行 {facts['machines']['overlapMs']/1000:.2f} 秒。")
    require(len(seen) == 3 and trial.get("passed") is True and "failedPhase" not in trial, "三场未完成")
    print("三场记录与本机文件相符。没有合计运行时长，未重新连接玩家或读取存档内容。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("verify", help="只读检查程序和工具")
    audit = sub.add_parser("report", help="只读复核三场日志、采样与时间图")
    audit.add_argument("folder", type=Path)
    test = sub.add_parser("run", help="新建回环试验，三场结束后退出")
    test.add_argument("--players", type=int, choices=COUNTS, default=4)
    test.add_argument("--heap-mib", type=int, default=2400)
    test.add_argument("--cache", type=Path, required=True, help="本机已核对的 mojang_26.3.jar")
    test.add_argument("--accept-eula", action="store_true", required=True)
    args = parser.parse_args()
    kit = Path(__file__).resolve().parent
    try:
        if args.command == "verify":
            verify(kit)
            print("四地试验包校验完成。未开服，未读取存档。")
        elif args.command == "report":
            review(kit, args.folder.absolute())
        else:
            run(kit, args)
        return 0
    except (OSError, RuntimeError, EOFError, ValueError, BadZipFile, subprocess.SubprocessError) as exc:
        print("四地试验未完成。", str(exc) if isinstance(exc, Invalid) else "请核对本机缓存、资源及本场日志。", file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
