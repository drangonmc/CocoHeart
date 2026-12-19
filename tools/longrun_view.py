"""把已核对的单场记录导出为离线时间图。不保存玩家、绝对日期、机器路径或原始日志。"""
from pathlib import Path
import json

from longrun_report import GAP, Invalid, PHASES, require

# 时间跨度自适应。短测保留每份样本，长场次只聚合绘图，核验、峰值与告警始终由逐行分析器计算。
LIMIT = 4096
MEASURES = ("online", "heapBytes", "directBytes", "threads", "intervalMaxNs", "interval95Ns",
            "maxNs", "p95Ns", "gcDelta", "queueMs", "regions", "missing", "openFiles")
SLOTS = {key: index for index, key in enumerate(MEASURES)}
PEAK = SLOTS["intervalMaxNs"]


class Bucket:
    def __init__(self, row, start, gc, broken):
        self.left = self.right = row["elapsedMs"] - start
        self.values = [row[k] if k != "gcDelta" else gc for k in MEASURES]
        self.count = 1
        self.missing = int(row["intervalMaxNs"] < 0)
        self.phase = PHASES.index(row["phase"])
        self.event = row["seq"]
        self.region = row["intervalId"]
        self.broken = broken

    def combine(self, other):
        if self.values[PEAK] < other.values[PEAK]:
            self.event = other.event
            self.region = other.region
        self.values = [max(a, b) for a, b in zip(self.values, other.values)]
        if self.phase != other.phase:
            self.phase = len(PHASES)
        self.broken |= other.broken
        self.count += other.count
        self.missing += other.missing
        self.right = other.right

    def export(self):
        data = []
        for key, value in zip(MEASURES, self.values):
            if value < 0:
                data.append(None)
            elif key.endswith("Bytes"):
                data.append(round(value / 1048576, 2))
            elif key.endswith("Ns"):
                data.append(round(value / 1e6, 3))
            else:
                data.append(value)
        return dict(t=self.left, end=self.right, phase=self.phase, n=self.count, missing=self.missing,
                    cut=self.broken, seq=self.event, region=str(self.region) if self.region >= 0 else None, v=data)


class Timeline:
    def __init__(self):
        self.rows = []
        self.width = 1
        self.start = None
        self.prev = None
        self.breaks = 0
        self.notices = []

    def add(self, row):
        prev = self.prev
        if prev is None:
            self.start = row["elapsedMs"]
        gap = row["elapsedMs"] - prev["elapsedMs"] if prev else 0
        lost = row["seq"] != (prev["seq"] + 1 if prev else 1)
        clock = bool(prev and abs(row["wallMs"] - prev["wallMs"] - gap) > 5000)
        broken = gap > GAP or lost or clock
        if broken:
            self.breaks += 1
            if len(self.notices) < 100:
                self.notices.append(dict(t=row["elapsedMs"] - self.start, seq=row["seq"], gap=gap,
                                         lost=lost, clock=clock))
        gc = -1
        if prev and not broken and 0 <= prev["gcMs"] <= row["gcMs"]:
            gc = row["gcMs"] - prev["gcMs"]
        item = Bucket(row, self.start, gc, broken)
        self.prev = row
        if self.rows and self.rows[-1].left // self.width == item.left // self.width:
            self.rows[-1].combine(item)
        else:
            self.rows.append(item)
        while len(self.rows) > LIMIT:
            self.width *= 2
            merged = []
            for row in self.rows:
                if merged and merged[-1].left // self.width == row.left // self.width:
                    merged[-1].combine(row)
                else:
                    merged.append(row)
            self.rows = merged

    def display(self):
        return dict(samples=[item.export() for item in self.rows], slots=SLOTS, breaks=self.breaks, gaps=self.notices)


def export(destination, session, result, timeline):
    target = destination.absolute()
    require(target.suffix.lower() == ".html", "请给时间图指定新的 .html 文件")
    require(not target.resolve().is_relative_to(session.resolve()), "时间图请放在本场记录目录外")
    # 只有经过分析器白名单检查的数值和固定分类会进入页面。文件损坏时不展示部分指标。
    graph = {} if "error" in result else timeline.display()
    payload = json.dumps(dict(result=result, graph=graph), ensure_ascii=True, allow_nan=False,
                         separators=(",", ":")).replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026")
    template = Path(__file__).with_name("longrun_view.html").read_text("utf8")
    require(template.count("@@COCOHEART_DATA@@") == 1, "时间图模板不完整")
    try:
        with target.open("x", encoding="utf8", newline="\n") as output:
            output.write(template.replace("@@COCOHEART_DATA@@", payload))
    except FileExistsError:
        raise Invalid("时间图文件已存在，请另选新文件名") from None
