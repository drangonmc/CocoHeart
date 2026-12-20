"""26.3 四地演练共用的名单、实际点击与地区时段复核。"""
import re
import struct

import base_samples
from longrun_report import require
from trial_protocol import number

COUNTS = (4, 8, 50, 100, 200)
MENU = re.compile(r"\[CocoHeart(?:Bases|Waves)\] DRILL_MENU (\d+) (\d+) (\d+)")
OK = re.compile(r"\[CocoHeart(?:Bases|Waves)\] DRILL_OK (\d+) (\d+) (\d+) (\d+)")


def roster(count):
    require(type(count) is int and count in COUNTS, "人数需要使用指定档位")
    return [f"CocoMill{i:03d}" for i in range(count)]


def percentiles(times):
    if not times:
        return None
    ordered = sorted(times)
    return [round(ordered[(p * len(times) - 1) // 100] / 1e6, 3) for p in (50, 95, 99, 100)]


def inspect(text, phase, count, *, machines=None, plugin="CocoHeartBases"):
    if machines is None:
        machines = base_samples.inspect(text, phase)
    require(machines["passed"], "四地机器有不符项，请保留日志中的 BASE_DIFF")
    start = max(row["startNs"] for row in machines["sites"])
    end = min(row["endNs"] for row in machines["sites"])
    for event in ("ARRIVED", "ALL", "LEFT"):
        require(re.findall(r"DRILL_" + event + r" (\d+)", text) == [str(count)], "进退或在场人数不符")
    require("DRILL_EARLY_LEAVE" not in text and "keepalive timeout" not in text.lower(), "提前离开或心跳超时")
    messages = "\n".join(line for line in text.splitlines() if f"[{plugin}] DRILL_" in line)
    replies = [tuple(map(int, entry)) for entry in OK.findall(messages)]
    target = list(range(count))
    require(sorted(entry[0] for entry in replies) == target, "重开时角色重复或缺少物品核对")
    require(sorted(int(i) for i, _, _ in MENU.findall(messages)) == ([] if phase == "verify" else target),
            "窗口数与角色名单不符")
    waits = []
    for _, opened, received, checked in replies:
        if phase == "verify":
            require(opened == received == 0 and start <= checked <= end, "末次读档混入操作或错过四地窗口")
        else:
            require(start <= opened <= received <= checked <= end, "点击或物品检查未处于四地同时运转的窗口")
            waits.append(received - opened)
    return dict(machines=machines, playersChecked=len(replies), clicks=len(waits), menuToEventMs=percentiles(waits))


def click(client, menu, state, phase):
    require(phase in ("build", "refill", "store") and 0 < menu < 128 and 0 <= state <= 32767, "试验窗口不符")
    # 上方 27 格，下面 27 格主背包，再下面为快捷栏。真实结果交由服务器计算。
    slot = {"build": 56, "store": 61, "refill": 0}[phase]
    client.send(18, number(menu) + number(state) + struct.pack(">hb", slot, 0) + number(1) + bytes([0, 0]))
