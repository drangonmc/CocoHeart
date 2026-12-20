"""按同一场开服的原始记录，逐批复核存取、四地机器和空服窗口。"""
import hashlib
import json
import os
from pathlib import Path
import re

import base_actors
import base_samples
import longrun
import longrun_report as report
from longrun_report import Invalid, integer, require
from trial_protocol import ADDRESS, profile

PLUGIN = "CocoHeartWaves-1.0.0.jar"
STEPS = {"build": (135, 240), "refill": (135, 240), "store": (135, 240), "verify": (30, 40)}
PREFIX = "[CocoHeartWaves] "
LOG_LIMIT = 8 * 1024 ** 3


def options(value):
    require(isinstance(value, dict), "缺少试验参数")
    base_actors.roster(integer(value, "players"))
    for key, low, high in (("minutes", 1, 21600), ("pairs", 1, 10000), ("full", 3, 360),
                           ("idle", 2, 360), ("heap", 1024, 262144)):
        require(integer(value, key, low) <= high, "试验参数超出范围")
    return value


def stage(mode, wave):
    require(mode in ("load", "read") and wave > 0, "场次或批次无效")
    if mode == "read":
        require(wave == 1, "读回复核只能进场一次")
        return "verify"
    return "build" if wave == 1 else "refill" if wave % 2 == 0 else "store"


def enough(plan, mode, wave, span_ms):
    return mode == "read" or (wave % 2 == 0 and wave >= plan["pairs"] * 2 and span_ms >= plan["minutes"] * 60_000)


def actors(text, mode, wave, count):
    name = stage(mode, wave)
    lines = text.splitlines()
    require(lines[0] == f"{PREFIX}WAVE_BEGIN {wave} {name} {count}" and
            lines[-1] == f"{PREFIX}DRILL_LEFT {count}", "本批进退标志不符")
    require(text.count("WAVE_BEGIN ") == text.count("WAVE_RELEASE ") == 1
            and lines[-2] == f"{PREFIX}WAVE_RELEASE {wave}", "本批未获准退出或重复退出")
    require(text.count("BASE_RESULT ") == 4 and text.count("BASE_DONE ") == 1, "机器结果重复或缺项")
    machines = base_samples.inspect(text, name, expected=STEPS[name])
    return base_actors.inspect(text, name, count, machines=machines, plugin="CocoHeartWaves")


def messages(path, begin, mode, count):
    """只保留一批的插件事件。允许多日控制台超过普通摘要文件的上限。"""
    report.regular(path, LOG_LIMIT)
    run = begin["run"]
    address = f"Starting Minecraft server on {ADDRESS}:{begin['port']}"
    state = []
    lines = []
    number = 0
    with path.open("rb") as stream:
        for raw in iter(lambda: stream.readline(65537), b""):
            require(len(raw) <= 65536 and raw.endswith(b"\n"), "日志过长或末行不完整")
            line = raw.decode("utf8", errors="replace").rstrip("\r\n")
            if line.startswith(("RUN ", "EXIT ")):
                state.append(line)
            match = longrun.PREFIX.fullmatch(raw.rstrip(b"\r\n"))
            if not match:
                continue
            level, content = match.groups()
            message = content.decode("utf8", errors="replace")
            require(level not in (b"ERROR", b"FATAL") and "keepalive timeout" not in message.lower()
                    and "generated an exception" not in message, "日志中有报错、心跳超时或任务异常")
            if message.startswith("Starting Minecraft server on "):
                state.append(message)
            if message.startswith("Done ("):
                state.append("ready")
            if message.startswith("[CocoHeartRecorder] COCO_RECORD_START "):
                state.append(message)
            require(len(state) <= 6, "开服信号重复")
            if not message.startswith(PREFIX):
                continue
            marker = message.removeprefix(PREFIX)
            if marker.startswith("WAVES_READY "):
                state.append(marker)
                continue
            if not marker.startswith(("WAVE_", "DRILL_", "BASE_")):
                continue
            require(level == b"INFO" and len(message) <= 512 and len(lines) < 512,
                    "机器或角色试验有差异，参看本机日志")
            if not lines:
                require(len(state) == 5 and state[-1] == "ready" and marker.startswith("WAVE_BEGIN "),
                        "批次起点或开服次序不符")
            lines.append(message)
            if marker.startswith("DRILL_LEFT "):
                number += 1
                yield actors("\n".join(lines), mode, number, count)
                lines = []
    require(not lines and state == [f"RUN {run}", address, "[CocoHeartRecorder] COCO_RECORD_START " + run,
            f"WAVES_READY {mode} {count}", "ready", f"EXIT 0 RUN {run}"], "日志不完整或不是同一场开服")


def full(row, mode, wave, size):
    return (row["phase"] == "bases" and row["online"] == size and row["joins"] == wave * size
            and row["quits"] == (wave - 1) * size and row["kicks"] == 0
            and row["opens"] == (0 if mode == "read" else wave * size)
            and row["regions"] - row["missing"] >= 4)


def idle(row, mode, wave, size):
    return (row["phase"] == "idle" and row["online"] == row["kicks"] == 0
            and row["joins"] == row["quits"] == wave * size and row["opens"] == (0 if mode == "read" else wave * size))


def samples(folder, begin):
    with (folder / "samples.tsv").open("rb") as stream:
        require(stream.readline(2049) == ("\t".join(report.COLUMNS) + "\n").encode("ascii"), "表头不符")
        for raw in iter(lambda: stream.readline(2049), b""):
            yield report.decode(raw, begin)


def window(rows, previous, event, mode, wave, plan):
    size = plan["players"]
    first = integer(event, "full", previous["seq"] + 1)
    rest = integer(event, "idle", first + plan["full"])
    last = rest + plan["idle"] - 1
    require(last - previous["seq"] <= 2000, "本批范围异常")
    hot = cold = hot_ms = None
    for seq in range(previous["seq"] + 1, last + 1):
        row = next(rows, None)
        require(row is not None and row["seq"] == seq and not row["kicks"], "本批缺采样或有人被踢出")
        require((wave - 1) * size <= row["quits"] <= row["joins"] <= wave * size
                and 0 <= row["online"] <= size and row["phase"] in ("idle", "bases"), "进退人数或负载标记异常")
        if seq < first:
            require(row["quits"] == (wave - 1) * size, "全员核对前有人退出")
        elif seq < first + plan["full"]:
            require(full(row, mode, wave, size), "全员连续在场、开箱或四地采样不完整")
            if seq == first:
                hot = row["elapsedMs"]
            hot_ms = row["elapsedMs"] - hot
        elif seq >= rest:
            require(idle(row, mode, wave, size), "没有连续的空服记录")
            if seq == rest:
                cold = row["elapsedMs"]
        previous = row
    return previous, hot_ms, previous["elapsedMs"] - cold


def log_hash(path):
    report.regular(path, LOG_LIMIT)
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def world_hash(home, size):
    """停机后清点整份试验世界。仅在复制前后比较，不要求重开保存后的字节仍相同。"""
    world = home / longrun.WORLD
    report.directory(world)
    files = 0
    fingerprint = hashlib.sha256()
    players = set()

    def failed(error):
        raise error

    for parent, dirs, names in os.walk(world, onerror=failed):
        dirs.sort()
        for directory in dirs:
            report.directory(Path(parent) / directory)
        for name in sorted(names):
            path = Path(parent) / name
            label = path.relative_to(world).as_posix()
            if path.parent == world / "players/data" and path.suffix == ".dat":
                players.add(path.stem)
            fingerprint.update(label.encode("utf8") + b"\0" + bytes.fromhex(report.digest(path)))
            files += 1
    require(players == {str(profile(name)) for name in base_actors.roster(size)}, "落盘玩家档与名单不符")
    return dict(files=files, playerFiles=len(players), sha256=fingerprint.hexdigest())

def clients(event, size, name):
    readings = event.get("clients")
    require(isinstance(readings, list) and len(readings) == size, "缺少连接逐人记录")
    beats = frames = 0
    for row in readings:
        require(isinstance(row, list) and len(row) == 4 and all(type(v) is int and 0 < v < 2**63 for v in row),
                "缺少心跳或载入确认")
        received, sent, count, confirmations = row
        require(received == sent <= count and confirmations >= (2 if name == "build" else 1),
                "心跳未配对或角色未载入")
        beats += received
        frames += count
    return beats, frames


def ledger(path, *, live=False):
    report.regular(path)
    with path.open("rb") as stream:
        for line in iter(lambda: stream.readline(16385), b""):
            if live and len(line) <= 16384 and not line.endswith(b"\n"):
                return
            require(len(line) <= 16384 and line.endswith(b"\n"), "批次清单损坏")
            item = json.loads(line, object_pairs_hook=report.unique)
            require(isinstance(item, dict), "无法读取本批记录")
            yield item


def reconcile(folder, begin, mode, plan, result):
    """逐批对应控制台、控制器记录和原始 TSV，不依赖汇总中的通过标记。"""
    root = folder.parents[2]
    log = root / (mode + ".log")
    index = root / (mode + ".jsonl")
    size = plan["players"]
    actions = messages(log, begin, mode, size)
    rows = samples(folder, begin)
    previous = next(rows, None)
    require(previous and previous["seq"] == 1 and idle(previous, mode, 0, size), "缺少初始空服观察")
    start = previous["elapsedMs"]
    stats = dict(waves=0, checks=0, clicks=0, beats=0, frames=0, minOverlapMs=None, maxClickMs=None,
                 fullSampleSpansMs=0, idleSampleSpansMs=0, maxIntervalMs=0, maxClientLoopMs=0, stages={})
    for wave, event in enumerate(ledger(index), 1):
        name = stage(mode, wave)
        require(event.get("run") == begin["run"] and integer(event, "wave") == wave and event.get("stage") == name,
                "混入其他进程、漏批或存取顺序不对")
        facts = next(actions, None)
        require(facts is not None, "缺少对应批次的控制台事件")
        previous, hot_ms, cold_ms = window(rows, previous, event, mode, wave, plan)
        beats, frames = clients(event, size, name)
        stats["waves"] = wave
        stats["stages"][name] = stats["stages"].get(name, 0) + 1
        stats["fullSampleSpansMs"] += hot_ms
        stats["idleSampleSpansMs"] += cold_ms
        stats["clicks"] += facts["clicks"]
        stats["beats"] += beats
        stats["frames"] += frames
        stats["maxClientLoopMs"] = max(stats["maxClientLoopMs"], integer(event, "maxLoopUs") / 1000)
        if facts["clicks"]:
            stats["maxClickMs"] = max(stats["maxClickMs"] or 0, facts["menuToEventMs"][-1])
        machines = facts["machines"]
        for site in machines["sites"]:
            stats["checks"] += site["checks"]
            stats["maxIntervalMs"] = max(stats["maxIntervalMs"], site["intervalMs"][-1])
        overlap = machines["overlapMs"]
        stats["minOverlapMs"] = min(overlap, stats["minOverlapMs"] or overlap)
    require(next(actions, None) is None, "有未归档的批次")
    waves = stats["waves"]
    require(waves > 0 and enough(plan, mode, waves, previous["elapsedMs"] - start), "未完成规定时长和完整存取")
    require(all(idle(row, mode, waves, size) for row in rows), "最后一批退出后又有活动")
    require(result["peak"]["online"] == size and not result["totals"]["kicks"]
            and result["totals"]["joins"] == result["totals"]["quits"] == waves * size
            and result["totals"]["opens"] == stats["clicks"], "记录器和进退操作不一致")
    return dict(stats, lastIdle=previous["seq"], connections=size * waves, log=log_hash(log), ledger=report.digest(index))


def verify_session(kit, root, mode, token, plan, spec, *, write=False):
    require(isinstance(token, str) and report.RUN.fullmatch(token), "缺少独立运行编号")
    home = root / mode
    report.directory(home)
    report.directory(home / "observations")
    folder = home / "observations" / token
    report.directory(folder)
    begin = report.metadata(folder / "begin.json")
    expected = longrun.group_hash([kit / PLUGIN, kit / longrun.PLUGIN])
    require(begin.get("plugins") == expected and begin.get("program") == spec["program"]
            and begin.get("server") == spec["server"] and begin.get("recorder") == spec["recorder"]
            and integer(begin, "pluginCount") == 2 and integer(begin, "heapMiB") == plan["heap"]
            and begin.get("mode") == "fixture", "场次的核心、插件或运行设置不一致")
    import longrun_view
    graph = longrun_view.Timeline() if write else None
    result = report.analyze(folder, timeline=graph)
    require(result["intact"] and result["process"]["exitCode"] == 0, "发现采样断点、保存失败或退出异常")
    detail = reconcile(folder, begin, mode, plan, result)
    html = root / (mode + ".html")
    if write:
        longrun_view.export(html, folder, result, graph)
    return dict(run=token, pid=begin["pid"], recording=result, batches=detail, html=report.digest(html),
                save=world_hash(home, plan["players"]), exit=report.digest(folder / "exit.json"))
