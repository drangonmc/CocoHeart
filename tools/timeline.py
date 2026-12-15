"""按记录的真实时间关联间隔、保存检查和暂停，不把同一线程上的重叠直接归为因果。"""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import statistics
import subprocess

import performance


def summarize(rows, rounds, ticks=160):
    samples = []
    work = defaultdict(list)
    for line in rows.splitlines():
        kind, *fields = line.split()
        if kind == "gap":
            start, length, thread, cycle, site, region, scan, gap = fields
            samples.append((int(start), int(start) + int(length), int(thread), int(cycle),
                            int(site), int(region), scan == "true", int(gap)))
        elif kind != "heap":
            start, duration, thread = map(int, fields)
            work[kind].append((start, start + duration, thread))
    active = defaultdict(list)
    for start, end, thread, cycle, site, region, scan, gap in samples:
        if end < start or gap <= 0:
            raise ValueError("非法时间戳")
        active[cycle, site].append((region, start, end, scan))
    positions = {}
    for cycle in range(1, rounds + 1):
        owners, windows = set(), []
        for site in (24, 104, 184, 264):
            data = active[cycle, site]
            if len(data) != ticks or len({row[0] for row in data}) != 1:
                raise ValueError("记录有缺失或地区发生变化")
            owners.add(data[0][0])
            windows.append((min(r[1] for r in data), max(r[2] for r in data)))
            scans = [i for i, row in enumerate(data, 1) if row[3]]
            positions[f"{cycle}/{site}"] = scans
        if len(owners) != 4 or min(b for a, b in windows) - max(a for a, b in windows) < 5_000_000_000:
            raise ValueError("四个独立地区未同时运行")
    if len(samples) != 4 * ticks * rounds:
        raise ValueError("样本数不符")
    groups = defaultdict(list)
    slow = []
    for start, end, thread, cycle, site, region, scan, gap in samples:
        ms = gap / 1e6
        groups["scan" if scan else "regular"].append(ms)
        if ms <= 75:
            continue
        overlap = {}
        for kind, events in work.items():
            duration = sum(max(0, min(end, b) - max(start, a))
                           for a, b, owner in events if owner in (-1, thread))
            if duration:
                overlap[kind] = round(duration / 1e6, 4)
        slow.append(dict(round=cycle, site=site, gapMs=ms, scan=scan, overlapMs=overlap))
    result = {"scanTicks": positions}
    for kind in ("scan", "regular"):
        times = groups[kind]
        result[kind] = dict(count=len(times), over75=sum(t > 75 for t in times), over100=sum(t > 100 for t in times))
        if times:
            result[kind].update(medianMs=round(statistics.median(times), 4),
                                p95Ms=performance.distribution(times)["p95"], maximumMs=max(times))
    result["slow"] = slow
    if ticks == 6080:
        result["sites"] = {}
        for site in (24, 104, 184, 264):
            site_rows = [v for v in samples if v[4] == site]
            scans = [round(v[-1] / 1e6, 4) for v in site_rows if v[-2]]
            if not scans:
                raise ValueError("常驻场没有观察到默认周期保存检查")
            result["sites"][str(site)] = dict(scanMs=scans, maximumMs=max(v[-1] for v in site_rows)/1e6,
                                               control=site == 264)
    result["events"] = {key: dict(count=len(data), maxMs=max(b - a for a, b, _ in data) / 1e6,
                                  totalMs=sum(b - a for a, b, _ in data) / 1e6)
                        for key, data in work.items()}
    return result


def analyze(root):
    path = root / "server" / "stability.jfr"
    header = json.loads((root / "result.json").read_text(encoding="utf8"))
    if header["jfr"] != performance.digest(path):
        raise ValueError("录制文件已变化")
    tool = performance.ROOT / "verification/diagnostics/Timeline.java"
    rows = subprocess.check_output(["java", tool, path], encoding="utf8", timeout=120)
    report = summarize(rows, header["rounds"], 6080 if header["mode"] == "period" else 160)
    print(report["scan"], report["regular"], flush=True)
    (root / "timeline.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    analyze(parser.parse_args().folder)
