"""核对每个地区相邻两次实际存档检查的距离，检查四地和程序指纹，不对缺失样本求平均。"""
import argparse
import json
from pathlib import Path

import performance


def check(report, timeline):
    if report["mode"] != "trace" or report["interval"] != 80:
        raise ValueError("需要 80 刻计时场")
    intervals = timeline["scanTicks"]
    expected = {f"{i}/{x}" for i in range(1, report["rounds"] + 1) for x in (24, 104, 184, 264)}
    if set(intervals) != expected or timeline["scan"]["count"] != len(expected) * 2:
        raise ValueError("有地区或保存记录缺失")
    for site, ticks in intervals.items():
        if len(ticks) != 2 or not (0 < ticks[0] <= 80) or ticks[1] - ticks[0] != 80:
            raise ValueError(f"存档检查时间不符 {site} {ticks}")
    return len(expected)


def read(root):
    report = json.loads((root / "result.json").read_text(encoding="utf8"))
    timeline = json.loads((root / "timeline.json").read_text(encoding="utf8"))
    if (report["log"] != performance.digest(root / f"trace-{report['rounds']}.log")
            or report["jfr"] != performance.digest(root / "server/stability.jfr")):
        raise ValueError("运行日志或录制已变化")
    check(report, timeline)
    return report, timeline


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folders", type=Path, nargs="+")
    folders = [path.resolve() for path in parser.parse_args().folders]
    if len(set(folders)) != len(folders):
        parser.error("不能重复计算同一场")
    data = [read(path) for path in folders]
    if len({report["sha256"] for report, _ in data}) != 1:
        parser.error("请将不同版本分开核对")
    total = sum(t["scan"]["count"] for _, t in data)
    slow = sum(t["scan"]["over100"] for _, t in data)
    print(f"共 {len(data)} 场，{total} 次保存检查，每处相邻两次相隔 80 刻。"
          f"其中 {slow} 次推进间隔超过 100 毫秒。")
