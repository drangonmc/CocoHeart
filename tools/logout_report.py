"""读取隔离服的 JDK 25 记录。按同线程的实际包含关系归组，绝不把并发的等待相加。"""
import argparse
from dataclasses import dataclass
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import subprocess

TICK = "RegionizedWorldData.tickConnections"
LEAVE = "ServerGamePacketListenerImpl.removePlayerFromWorld"
SAVE = "PlayerDataStorage.save"


@dataclass(frozen=True)
class Span:
    name: str
    thread: int
    start: int
    end: int

    def contains(self, call):
        return self.thread == call.thread and self.start <= call.start and call.end <= self.end

    def ms(self):
        return round((self.end - self.start) / 1e6, 4)


def parse(event):
    value = event["values"]
    name = event["type"]
    if name == "jdk.MethodTrace":
        method = value["method"]
        name = method["type"]["name"].split("/")[-1] + "." + method["name"]
    if name == "jdk.FileForce":
        path = (value.get("path") or "").replace("\\", "/")
        if ("/" + path).rstrip("/").endswith("/cocoheart-trade-checks"):
            name = "tradeDirectoryForce"
        elif "/cocoheart-trade-checks/" in "/" + path:
            name = "tradeFileForce"
        elif ("/" + path).rstrip("/").endswith("/players/data"):
            name = "playerDirectoryForce"
        elif "/players/data/" in "/" + path:
            name = "playerForce"
    if name == "jdk.FileWrite" and value.get("path"):
        path = "/" + value["path"].replace("\\", "/")
        if "/players/data/" in path:
            name = "playerWrite"
        elif "/players/advancements/" in path:
            name = "advancementWrite"
        else:
            name = "otherWrite"
    # 保留纳秒精度，尤其在嵌套调用相距不到一微秒时。
    raw = value["startTime"]
    stamp = datetime.fromisoformat(raw.replace("Z", "+00:00"))
    fraction = re.search(r"\.(\d+)", raw)
    start = int(stamp.replace(microsecond=0).timestamp()) * 10**9
    if fraction:
        start += int(fraction[1].ljust(9, "0"))
    duration = re.fullmatch(r"PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)(?:\.(\d{1,9}))?S)?", value["duration"])
    if not duration or not any(duration.groups()):
        raise ValueError("无效的事件时长")
    hours, minutes, seconds, fraction = duration.groups()
    nanos = (int(hours or 0) * 3600 + int(minutes or 0) * 60 + int(seconds or 0)) * 10**9
    nanos += int((fraction or "0").ljust(9, "0"))
    return Span(name, (value.get("eventThread") or {}).get("javaThreadId", -1), start, start + nanos)


def union_ms(spans):
    end = None
    nanos = 0
    for part in sorted(spans, key=lambda c: (c.start, -c.end)):
        nanos += max(0, part.end - (part.start if end is None else max(part.start, end)))
        end = part.end if end is None else max(end, part.end)
    return round(nanos / 1e6, 4)


def file_costs(parts):
    rotations = [s for s in parts if s.name == "SaveFile.rotate"]
    folders = [s for s in parts if s.name == "SaveFile.confirmDirectory"]
    guards = [s for s in parts if s.name == "TradeGuard.confirm"]
    result = {}
    labels = {"playerForce": ("forceMs", "backupForceMs"),
              "playerDirectoryForce": ("directoryForceMs", "backupDirectoryForceMs"),
              "Files.createTempFile": ("tempMs", "backupTempMs"),
              "Files.move": ("playerMoveMs", "backupMoveMs"),
              "FileChannel.open": ("channelOpenMs", "backupChannelOpenMs"),
              "SaveFile.confirmDirectory": ("directoryMethodMs", "backupDirectoryMethodMs")}
    for part in parts:
        if part.name not in labels or any(g.contains(part) for g in guards):
            continue
        if part.name == "FileChannel.open" and any(d.contains(part) for d in folders):
            continue
        backup = any(r.contains(part) for r in rotations)
        key = labels[part.name][int(backup)]
        result.setdefault(key, []).append(part)
    values = {key: union_ms(spans) for key, spans in result.items()}
    if guards:
        values["tradeCheckMs"] = union_ms(guards)
        proof = [s for s in parts if s.name == "tradeFileForce" and any(g.contains(s) for g in guards)]
        parents = [s for s in parts if s.name == "tradeDirectoryForce" and any(g.contains(s) for g in guards)]
        values["tradeForces"] = len(proof)
        values["tradeDirectoryForces"] = len(parents)
        if proof:
            values["tradeForceMs"] = union_ms(proof)
        if parents:
            values["tradeDirectoryMs"] = union_ms(parents)
    # confirm 嵌套的凭据读取只计一次。旧模板没采集读取，不能把缺失当作零。
    proof_reads = [s for s in parts if s.name == "TradeGuard.read"]
    disk_reads = [s for s in parts if s.name == "TradeGuard.diskState"]
    if proof_reads:
        values["tradeReadMs"] = union_ms(proof_reads)
        values["tradeReads"] = len(proof_reads)
    if disk_reads:
        values["oldPlayerReadMs"] = union_ms(disk_reads)
    if proof_reads and guards:
        values["tradeObservedMs"] = union_ms([*proof_reads, *disk_reads, *guards])
    values["playerForces"] = len(result.get("forceMs", []))
    values["directoryCount"] = len(result.get("directoryForceMs", []))
    values["backupDirectoryCount"] = len(result.get("backupDirectoryForceMs", []))
    return values


def summarize(calls, core, expected=3):
    leaves = sorted((c for c in calls if c.name == LEAVE), key=lambda c: c.start)
    if not leaves or (expected is not None and len(leaves) != expected):
        raise ValueError(f"离线次数不符 {len(leaves)}")
    groups = {}
    for leave in leaves:
        ticks = [c for c in calls if c.name == TICK and c.contains(leave)]
        strict = core or expected is not None
        if len(ticks) != 1 and strict:
            raise ValueError("无法确定退出所属时段")
        tick = ticks[0] if len(ticks) == 1 else leave
        # 新版退出走最终存档专用入口，旧版仍有 save。不要把外层入口和内部实现相加。
        direct = [c for c in calls if c.name == "PlayerDataStorage.cocoheart$save" and leave.contains(c)]
        saves = sorted(direct or [c for c in calls if c.name == SAVE and leave.contains(c)], key=lambda s: s.start)
        if not saves or any(a.end > b.start for a, b in zip(saves, saves[1:])):
            if strict:
                raise ValueError("找不到完整、独立的玩家保存")
            groups.setdefault(tick, []).append(dict(leaveMs=leave.ms(), incomplete=True))
            continue
        parts = [c for c in calls if any(save.contains(c) for save in saves)]
        def total(*names, spans=None):
            return union_ms(c for c in (parts if spans is None else spans) if c.name in names)

        writes = [dict(durationMs=save.ms(), **file_costs([c for c in parts if save.contains(c)])) for save in saves]
        if core and any(part["playerForces"] != 1 for part in writes):
            raise ValueError("玩家档磁盘确认次数异常")
        row = dict(leaveMs=leave.ms(), saveMs=union_ms(saves), writes=writes, saveCount=len(saves),
                   lastSaveMs=saves[-1].ms(), priorSaveMs=union_ms(saves[:-1]),
                   collectMs=total("PlayerDataStorage.cocoheart$collect"),
                   snapshotMs=total("PlayerDataStorage.cocoheart$snapshot"),
                   receiptsMs=total("ItemHandoffs.beforePlayer", "ItemHandoffs.completePlayer"),
                   rotateMs=total("SaveFile.rotate"), otherForceMs=union_ms(
                       s for s in parts if s.name == "jdk.FileForce" and
                       not any(g.name == "TradeGuard.confirm" and g.contains(s) for g in parts)))
        row.update(file_costs(parts))
        row.setdefault("forceMs", 0.0)  # 旧数据接口，展示时必须配合确认次数。
        if any(c.name == "SaveFile.replaceKeepingBackup" for c in parts):
            row["publishMs"] = total("SaveFile.replaceKeepingBackup")
        # writeCompressed 同时包含打开、编码和实际写入。只算它内部同线程的操作。
        guards = [c for c in parts if c.name == "TradeGuard.confirm"]
        encodes = [c for c in parts if c.name == "NbtIo.writeCompressed" and not any(g.contains(c) for g in guards)]
        row["encodeWriteMs"] = union_ms(encodes)
        if encodes:
            io = [c for c in parts if any(parent.contains(c) for parent in encodes)]
            row["compressedTotalMs"] = row["encodeWriteMs"]  # 兼容旧报告，表示同一时间。
            if any(c.name in ("playerWrite", "jdk.FileWrite") for c in io):
                row["playerLongWriteMs"] = total("playerWrite", "jdk.FileWrite", spans=io)
            if any(c.name == "Files.newOutputStream" for c in io):
                row["playerOpenMs"] = total("Files.newOutputStream", spans=io)
        if any(c.name == "SaveFile.trialWait" for c in parts):
            row["simulatedMs"] = total("SaveFile.trialWait")
        stats = [c for c in calls if c.name == "ServerStatsCounter.save" and leave.contains(c)]
        if stats:
            children = [c for c in calls if any(s.contains(c) for s in stats)]
            row["statisticsMs"] = total("ServerStatsCounter.save", spans=stats)
            for part, key in [("Files.newBufferedWriter", "statisticsOpenMs"), ("BufferedWriter.close", "statisticsCloseMs"),
                              ("Files.move", "statisticsMoveMs"), ("FileUtil.createDirectoriesSafe", "statisticsPathMs")]:
                if any(c.name == part for c in children):
                    row[key] = total(part, spans=children)
        advances = [c for c in calls if c.name == "PlayerAdvancements.save" and leave.contains(c)]
        if advances:
            row["advancementsMs"] = total("PlayerAdvancements.save", spans=advances)
            children = [c for c in calls if any(s.contains(c) for s in advances)]
            for name, key in [("Files.newBufferedWriter", "advancementOpenMs"), ("BufferedWriter.close", "advancementCloseMs"),
                              ("advancementWrite", "advancementWriteMs"), ("FileUtil.createDirectoriesSafe", "advancementPathMs")]:
                if any(c.name == name for c in children):
                    row[key] = total(name, spans=children)
        row["beforeSaveMs"] = round((saves[0].start - leave.start) / 1e6, 4)
        row["betweenSaveMs"] = round(sum(b.start - a.end for a, b in zip(saves, saves[1:])) / 1e6, 4)
        row["afterSaveMs"] = round((leave.end - saves[-1].end) / 1e6, 4)
        groups.setdefault(tick, []).append(row)
    result = []
    for tick, rows in groups.items():
        pauses = sum(max(0, min(tick.end, p.end) - max(tick.start, p.start))
                     for p in calls if p.name == "jdk.GCPhasePause")
        result.append(dict(connectionMs=tick.ms() if tick.name == TICK else None,
                           gcOverlapMs=round(pauses / 1e6, 4), players=rows))
    return result


def read_events(path):
    raw = subprocess.check_output(["jfr", "print", "--json", "--events", "jdk.MethodTrace,jdk.FileForce,jdk.FileWrite,jdk.GCPhasePause",
                                   "--stack-depth", "0", path])
    return [parse(e) for e in json.loads(raw)["recording"]["events"]]


def measure(path, core, expected=3):
    return summarize(read_events(path), core, expected)


def readable(groups):
    """仅展示计时。不会输出玩家身份、保存路径或原始调用栈。"""
    players = [row for group in groups for row in group["players"]]
    if not players:
        raise ValueError("没有完整的退出记录")
    rows = sorted(players, key=lambda p: p["leaveMs"], reverse=True)
    complete = [g for g in groups if g.get("connectionMs") is not None]
    lines = [f"共 {len(players)} 次退出，涉及 {len(complete)} 个完整连接处理时段。耗时单位均为毫秒。"]
    if complete:
        longest = max(complete, key=lambda g: g["connectionMs"])
        lines.append(f"最长连接处理时段 {longest['connectionMs']:.2f}，含 {len(longest['players'])} 次退出，"
                     f"与内存回收暂停重叠 {longest['gcOverlapMs']:.2f}。")
    if len(groups) != len(complete):
        lines.append(f"{len(groups)-len(complete)} 次未找到连接时段，单独列出，不参与最长时段比较。")
    lines.append("以下按退出用时排列，最多展示 10 次。保存记录属于同一线程和时段，无法区分插件代存的其他角色。")

    def amount(row, key):
        return "未测" if row.get(key) is None else f"{row[key]:.2f}"
    for index, row in enumerate(rows[:10], 1):
        lines.append(f"{index}. 退出 {amount(row, 'leaveMs')}，进入保存前 {amount(row, 'beforeSaveMs')}，"
                     f"玩家档 {amount(row, 'saveMs')}，统计 {amount(row, 'statisticsMs')}，"
                     f"进度 {amount(row, 'advancementsMs')}。")
        if row.get("incomplete"):
            lines.append("   未记录到完整保存。请检查是否禁用了保存、发生写入错误或记录提前结束。")
            continue
        if any(w["playerForces"] != 1 for w in row["writes"]):
            lines.append("   无法确认每次写入是否落盘，请结合服务端错误日志和记录设置核查。")
        lines.append(f"   保存间隔（两次之间）合计 {amount(row, 'betweenSaveMs')}，最后一次保存后 {amount(row, 'afterSaveMs')}（含统计和进度）。")
        for number, w in enumerate(row["writes"], 1):
            lines.append(f"   第 {number} 次 {w['durationMs']:.2f}，主文件确认 {amount(w, 'forceMs')}，"
                         f"创建 {amount(w, 'tempMs')}，打开通道 {amount(w, 'channelOpenMs')}，移动 {amount(w, 'playerMoveMs')}，"
                         f"目录确认 {amount(w, 'directoryForceMs')}，备份目录确认 {amount(w, 'backupDirectoryForceMs')}，"
                         f"交易核对 {amount(w, 'tradeCheckMs')}（确认步骤，内含文件确认 {amount(w, 'tradeForceMs')}、"
                         f"目录确认 {amount(w, 'tradeDirectoryMs')}）。")
            lines.append(f"   读取凭据 {amount(w, 'tradeReadMs')}，读取并解压旧档 {amount(w, 'oldPlayerReadMs')}，"
                         f"所测读取和确认去重后 {amount(w, 'tradeObservedMs')}。")
        lines.append(f"   玩家档共 {row['saveCount']} 次，前面各次合计 {row['priorSaveMs']:.2f}，最后一次 {row['lastSaveMs']:.2f}。")
        lines.append(f"   收集数据 {amount(row, 'collectMs')}，准备临时文件 {amount(row, 'tempMs')}，打开文件通道 {amount(row, 'channelOpenMs')}，"
                     f"移动文件 {amount(row, 'playerMoveMs')}。")
        lines.append(f"   备份确认 {amount(row, 'backupForceMs')}，目录确认 {amount(row, 'directoryForceMs')}，其他确认 {amount(row, 'otherForceMs')}。")
        lines.append(f"   统计目录准备 {amount(row, 'statisticsPathMs')}，进度目录准备 {amount(row, 'advancementPathMs')}。"
                     f"进度文件的打开 {amount(row, 'advancementOpenMs')}，写入 {amount(row, 'advancementWriteMs')}，关闭 {amount(row, 'advancementCloseMs')}。")
        force = amount(row, 'forceMs') if row.get('playerForces') else '未测'
        lines.append(f"   玩家档内压缩和写入共 {amount(row, 'compressedTotalMs')}，其中打开 {amount(row, 'playerOpenMs')}，"
                     f"已记录的较慢写入 {amount(row, 'playerLongWriteMs')}。")
        lines.append(f"   玩家档内的磁盘确认 {force}，统计内的打开 {amount(row, 'statisticsOpenMs')}，"
                     f"关闭 {amount(row, 'statisticsCloseMs')}，替换 {amount(row, 'statisticsMoveMs')}。")
    lines.append("统计文件的打开、关闭与替换均包含在统计里。玩家档包含压缩写入和磁盘确认。默认只记录至少 1 毫秒的写入。"
                 "不要重复相加，也不要把多个地区的耗时加成一次全服停顿。")
    return "\n".join(lines)


def report(root):
    data = json.loads((root / "trial.json").read_text("utf8"))
    data["measurements"] = {}
    for phase in ["seed", *data["order"], "reopen"]:
        path = root / "test" / (phase + ".jfr")
        groups = measure(path, data["server"] == "CocoHeart")
        data["measurements"][phase] = dict(recording=hashlib.sha256(path.read_bytes()).hexdigest(), groups=groups)
        print("QUIT_MS", phase, [(g["connectionMs"], [row["forceMs"] for row in g["players"]]) for g in groups])
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path, help="用 verification/logout.jfc 取得的短时离线记录")
    parser.add_argument("--summary", action="store_true", help="只显示中文计时摘要")
    args = parser.parse_args()
    # 只读复盘，不限制人数或假定核心。缺少嵌套记录就报错，不补零。
    if args.summary:
        try:
            groups = measure(args.recording, False, expected=None)
            print(readable(groups))
        except (OSError, subprocess.CalledProcessError, KeyError, ValueError, TypeError, OverflowError) as failure:
            parser.exit(2, "未能读取完整退出记录。请核对 JDK 25 的 jfr 命令、文件与采样范围。\n")
    else:
        print(json.dumps(measure(args.recording, False, expected=None), indent=2))
