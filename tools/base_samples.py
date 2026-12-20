"""独立复核四地同时运行的刻数与结果。表中的数量由原版对照锁定。"""
import re

EXPECTED = {"build": (408, 270), "refill": (604, 270), "verify": (400, 30)}


def inspect(text, stage, *, expected=None):
    found = re.findall(r"BASE_RESULT (\d+) region=(\d+) warm=(\d+) ticks=(\d+) checks=(\d+) diff=(\d+)"
                       r" first=(\d+) last=(\d+) median=(\d+) p95=(\d+) p99=(\d+) max=(\d+) over=(\d+)", text)
    rows = []
    for match in found:
        i, region, warm, ticks, count, failures, first, end, median, p95, p99, maximum, over = map(int, match)
        checks, duration = EXPECTED[stage] if expected is None else expected
        if (count != checks or ticks != duration or warm < 40 or warm >= 600
                or not 0 < median <= p95 <= p99 <= maximum
                or not 0 <= over <= ticks or not 0 < first < end):
            raise ValueError("未取得完整刻数、核对次数或计时")
        rows.append(dict(site=i, region=region, warmup=warm, ticks=ticks, checks=count, differences=failures,
                         startNs=first, endNs=end, over100ms=over,
                         intervalMs=[round(t / 1e6, 3) for t in (median, p95, p99, maximum)]))
    if (sorted(r["site"] for r in rows) != list(range(4))
            or len({r["region"] for r in rows}) != 4
            or text.count("BASE_DONE " + stage) != 1):
        raise ValueError("缺少独立地区、重复地点或未结束")
    overlap = min(r["endNs"] for r in rows) - max(r["startNs"] for r in rows)
    if overlap <= 0:
        raise ValueError("四地没有同时运行")
    diffs = re.findall(r"BASE_DIFF ([^\r\n]+)", text)
    return dict(passed=not diffs and not any(r["differences"] for r in rows), overlapMs=round(overlap/1e6, 3),
                sites=sorted(rows, key=lambda v: v["site"]), firstMismatches=diffs[:16])
