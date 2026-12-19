"""合成 15 天数据量检验读取规模和边界。无真实进程和在线时长，退出时删除本次合成目录。"""
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import time

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import longrun_report as report


def exercise(folder):
    run = folder.name
    start = 1_800_000_000_000
    days = 15
    count = days * report.DAY // report.PERIOD + 1
    begin = dict(format=1, run=run, periodMs=report.PERIOD, pid=1, startedMs=start, platform="Other",
                 mode="fixture", heapMiB=2048, pluginCount=1, freeBytes=10_000_000)
    for key in ("program", "server", "recorder", "plugins", "settings"):
        begin[key] = "0"*64
    first = folder / "begin.json"
    first.write_text(json.dumps(begin), "utf8")
    samples = folder / "samples.tsv"
    row = dict.fromkeys(report.COLUMNS, 0)
    row.update(run=run, pid=1, jvmStartMs=start+50, threads=30, regions=2, slowSamples=298, slowId=17,
               p95Ns=4_000_000, p99Ns=6_000_000, maxNs=15_000_000, intervalId=18,
               interval95Ns=50_000_000, interval99Ns=51_000_000, intervalMaxNs=53_000_000)
    clock = time.monotonic()
    with samples.open("w", encoding="ascii", newline="\n") as out:
        out.write("\t".join(report.COLUMNS) + "\n")
        for index in range(count):
            elapsed = index * report.PERIOD
            index_in_day = elapsed % report.DAY
            peak = 6 * 3_600_000 <= index_in_day < 7 * 3_600_000
            row.update(seq=index+1, wallMs=start+3000+elapsed, elapsedMs=elapsed, phase="city" if peak else "idle",
                       online=200 if peak else 0, heapBytes=100_000_000 + index, cpuNs=elapsed * 500_000,
                       gcCount=index//60, gcMs=index//2)
            out.write("\t".join(str(row[key]) for key in report.COLUMNS) + "\n")
    marker = folder / "closed.json"
    marker.write_text(json.dumps(dict(run=run, pid=1, jvmStartMs=start+50, attempted=count, dropped=0,
                                      elapsedMs=elapsed+2000, wallMs=start+elapsed+5000)), "ascii")
    end = dict(run=run, pid=1, finishedMs=start+elapsed+8000, runtimeMs=elapsed+8000, freeBytes=1_000_000,
               exitCode=0, ready=1, start=1, closed=1, stop=1, saved=1, ordered=True, saveErrors=0, errors=0,
               warnings=0, exceptions=0, timeouts=0, shutdownMs=3500, saveMs=1200,
               samples=report.digest(samples), begin=report.digest(first), marker=report.digest(marker))
    (folder / "exit.json").write_text(json.dumps(end), "ascii")
    data = report.analyze(folder)
    if (data["durationTier"] != "15 天" or data["observedMs"] != days * report.DAY or
            data["samplesAt200"] != 360 * days or data["consecutive200SampleSpanMs"] != 3_590_000
            or data["samples"] != count or data["targetAccepted"] or data["maxGapMs"] != report.PERIOD
            or data["days"][15]["samples"] != 8640 or data["days"][16]["samples"] != 1):
        raise AssertionError("合成样本边界错误")
    print("SYNTHETIC_ONLY", json.dumps(dict(rows=count, bytes=samples.stat().st_size,
                                           replaySeconds=round(time.monotonic()-clock, 3),
                                           targetAccepted=False, realGameSeconds=0)))


if __name__ == "__main__":
    with TemporaryDirectory(prefix="cocoheart-synthetic-") as temp:
        path = Path(temp) / ("0"*32)
        path.mkdir()
        exercise(path)
