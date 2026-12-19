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
        if ("/" + path).rstrip("/").endswith("/players/data"):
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
    duration = re.fullmatch(r"PT(\d+)(?:\.(\d+))?S", value["duration"])
    nanos = int(duration[1]) * 10**9 + int((duration[2] or "0").ljust(9, "0"))
    return Span(name, (value.get("eventThread") or {}).get("javaThreadId", -1), start, start + nanos)


def summarize(calls, core, expected=3):
    leaves = sorted((c for c in calls if c.name == LEAVE), key=lambda c: c.start)
    if not leaves or (expected is not None and len(leaves) != expected):
        raise ValueError(f"离线次数不符 {len(leaves)}")
    groups = {}
    for leave in leaves:
        tick, = [c for c in calls if c.name == TICK and c.contains(leave)]
        # 新版退出走最终存档专用入口，旧版仍有 save。不要把外层入口和内部实现相加。
        direct = [c for c in calls if c.name == "PlayerDataStorage.cocoheart$save" and leave.contains(c)]
        saves = sorted(direct or [c for c in calls if c.name == SAVE and leave.contains(c)], key=lambda s: s.start)
        if not saves or any(a.end > b.start for a, b in zip(saves, saves[1:])):
            raise ValueError("找不到完整、独立的玩家保存")
        parts = [c for c in calls if any(save.contains(c) for save in saves)]
        # 如果硬链接不可用，轮换备份时还会复制并确认一次。这不算第二次提交主文件。
        rotations = [s for s in parts if s.name == "SaveFile.rotate"]
        main_forces = [s for s in parts if s.name == "playerForce" and not any(r.contains(s) for r in rotations)]
        backup_forces = [s for s in parts if s.name == "playerForce" and s not in main_forces]

        def total(*names, spans=None):
            selected = sorted((x for x in (parts if spans is None else spans) if x.name in names), key=lambda c: (c.start, -c.end))
            # writeCompressed 的多个重载会彼此调用，只计算并集。
            end = elapsed = 0
            for part in selected:
                elapsed += max(0, part.end - max(part.start, end))
                end = max(end, part.end)
            return round(elapsed / 1e6, 4)

        if core and any(sum(save.contains(s) for s in main_forces) != 1 for save in saves):
            raise ValueError("玩家档磁盘确认次数异常")
        row = dict(leaveMs=leave.ms(), saveMs=total(SAVE, "PlayerDataStorage.cocoheart$save", spans=saves),
                   saveCount=len(saves), lastSaveMs=saves[-1].ms(), priorSaveMs=round(sum(s.ms() for s in saves[:-1]), 4),
                   playerForces=len(main_forces), forceMs=total("playerForce", spans=main_forces),
                   encodeWriteMs=total("NbtIo.writeCompressed"),
                   collectMs=total("PlayerDataStorage.cocoheart$collect"),
                   snapshotMs=total("PlayerDataStorage.cocoheart$snapshot"),
                   receiptsMs=total("ItemHandoffs.beforePlayer", "ItemHandoffs.completePlayer"),
                   rotateMs=total("SaveFile.rotate"), otherForceMs=total("jdk.FileForce"))
        if backup_forces:
            row["backupForceMs"] = total("playerForce", spans=backup_forces)
        for name, key in [("playerDirectoryForce", "directoryForceMs"), ("Files.move", "playerMoveMs"),
                          ("Files.createTempFile", "tempMs"), ("FileChannel.open", "channelOpenMs"),
                          ("SaveFile.replaceKeepingBackup", "publishMs")]:
            if any(c.name == name for c in parts):
                row[key] = total(name)
        # writeCompressed 同时包含打开、编码和实际写入。只算它内部同线程的操作。
        encodes = [c for c in parts if c.name == "NbtIo.writeCompressed"]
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
                              ("Files.move", "statisticsMoveMs")]:
                if any(c.name == part for c in children):
                    row[key] = total(part, spans=children)
        advances = [c for c in calls if c.name == "PlayerAdvancements.save" and leave.contains(c)]
        if advances:
            row["advancementsMs"] = total("PlayerAdvancements.save", spans=advances)
            children = [c for c in calls if any(s.contains(c) for s in advances)]
            for name, key in [("Files.newBufferedWriter", "advancementOpenMs"), ("BufferedWriter.close", "advancementCloseMs"),
                              ("advancementWrite", "advancementWriteMs")]:
                if any(c.name == name for c in children):
                    row[key] = total(name, spans=children)
        row["beforeSaveMs"] = round((saves[0].start - leave.start) / 1e6, 4)
        groups.setdefault(tick, []).append(row)
    result = []
    for tick, rows in groups.items():
        pauses = sum(max(0, min(tick.end, p.end) - max(tick.start, p.start))
                     for p in calls if p.name == "jdk.GCPhasePause")
        result.append(dict(connectionMs=tick.ms(), gcOverlapMs=round(pauses / 1e6, 4), players=rows))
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
    longest = max(groups, key=lambda g: g["connectionMs"])
    lines = [
        f"共 {len(players)} 次退出，涉及 {len(groups)} 个连接处理时段。耗时单位均为毫秒。",
        f"最长连接处理时段 {longest['connectionMs']:.2f}，含 {len(longest['players'])} 次退出，"
        f"与内存回收暂停重叠 {longest['gcOverlapMs']:.2f}。",
        "以下按单人退出耗时排列，最多列出 10 次。缺少记录的项目显示未测。",
    ]
    def amount(row, key):
        return "未测" if key not in row else f"{row[key]:.2f}"
    for index, row in enumerate(rows[:10], 1):
        lines.append(f"{index}. 退出 {amount(row, 'leaveMs')}，进入保存前 {amount(row, 'beforeSaveMs')}，"
                     f"玩家档 {amount(row, 'saveMs')}，统计 {amount(row, 'statisticsMs')}，"
                     f"进度 {amount(row, 'advancementsMs')}。")
        lines.append(f"   玩家档共 {row['saveCount']} 次，前面各次合计 {row['priorSaveMs']:.2f}，最后一次 {row['lastSaveMs']:.2f}。")
        lines.append(f"   收集数据 {amount(row, 'collectMs')}，准备临时文件 {amount(row, 'tempMs')}，打开文件通道 {amount(row, 'channelOpenMs')}，"
                     f"移动文件 {amount(row, 'playerMoveMs')}。")
        lines.append(f"   备份确认 {amount(row, 'backupForceMs')}，目录确认 {amount(row, 'directoryForceMs')}，其他确认 {amount(row, 'otherForceMs')}。")
        lines.append(f"   进度文件的打开 {amount(row, 'advancementOpenMs')}，写入 {amount(row, 'advancementWriteMs')}，关闭 {amount(row, 'advancementCloseMs')}。")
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
        except (OSError, subprocess.CalledProcessError, KeyError, ValueError) as failure:
            parser.exit(2, "未能读取完整退出记录。请核对 JDK 25 的 jfr 命令、文件与采样范围。\n")
    else:
        print(json.dumps(measure(args.recording, False, expected=None), indent=2))
