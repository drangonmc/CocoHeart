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
        if "/players/data/" in path:
            name = "playerForce"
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
        save, = direct or [c for c in calls if c.name == SAVE and leave.contains(c)]
        parts = [c for c in calls if save.contains(c)]

        def total(*names, spans=None):
            selected = sorted((x for x in (parts if spans is None else spans) if x.name in names), key=lambda c: (c.start, -c.end))
            # writeCompressed 的多个重载会彼此调用，只计算并集。
            end = elapsed = 0
            for part in selected:
                elapsed += max(0, part.end - max(part.start, end))
                end = max(end, part.end)
            return round(elapsed / 1e6, 4)

        count = sum(c.name == "playerForce" for c in parts)
        if core and count != 1:
            raise ValueError(f"玩家档磁盘确认次数异常 {count}")
        row = dict(leaveMs=leave.ms(), saveMs=save.ms(), playerForces=count,
                   forceMs=total("playerForce"), encodeWriteMs=total("NbtIo.writeCompressed"),
                   collectMs=total("PlayerDataStorage.cocoheart$collect"),
                   snapshotMs=total("PlayerDataStorage.cocoheart$snapshot"),
                   receiptsMs=total("ItemHandoffs.beforePlayer", "ItemHandoffs.completePlayer"),
                   rotateMs=total("SaveFile.rotate"), otherForceMs=total("jdk.FileForce"))
        if any(c.name == "SaveFile.trialWait" for c in parts):
            row["simulatedMs"] = total("SaveFile.trialWait")
        stats = [c for c in calls if c.name == "ServerStatsCounter.save" and leave.contains(c)]
        if stats:
            children = [c for c in calls if any(s.contains(c) for s in stats)]
            row["statisticsMs"] = total("ServerStatsCounter.save", spans=stats)
            for part, key in [("Files.newBufferedWriter", "statisticsOpenMs"), ("BufferedWriter.close", "statisticsCloseMs")]:
                if any(c.name == part for c in children):
                    row[key] = total(part, spans=children)
        advances = [c for c in calls if c.name == "PlayerAdvancements.save" and leave.contains(c)]
        if advances:
            row["advancementsMs"] = total("PlayerAdvancements.save", spans=advances)
        row["beforeSaveMs"] = round((save.start - leave.start) / 1e6, 4)
        groups.setdefault(tick, []).append(row)
    result = []
    for tick, rows in groups.items():
        pauses = sum(max(0, min(tick.end, p.end) - max(tick.start, p.start))
                     for p in calls if p.name == "jdk.GCPhasePause")
        result.append(dict(connectionMs=tick.ms(), gcOverlapMs=round(pauses / 1e6, 4), players=rows))
    return result


def measure(path, core, expected=3):
    raw = subprocess.check_output(["jfr", "print", "--json", "--events", "jdk.MethodTrace,jdk.FileForce,jdk.GCPhasePause",
                                   "--stack-depth", "0", path])
    return summarize([parse(e) for e in json.loads(raw)["recording"]["events"]], core, expected)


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
    args = parser.parse_args()
    # 只读复盘，不限制人数或假定核心。缺少嵌套记录就报错，不补零。
    print(json.dumps(measure(args.recording, False, expected=None), indent=2))
