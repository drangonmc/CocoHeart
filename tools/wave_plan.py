"""四座基地按批交替推送同一组钻石。首次建造后不补货，重开只读回。"""
from collections import defaultdict
import hashlib

import base_plan
import machine_reference

STAGES = ("build", "refill", "store", "verify")


def plan(site, stage):
    if stage not in STAGES:
        raise ValueError("未知进退阶段")
    start = base_plan.start(site)
    count = site + 5
    actions = defaultdict(list)

    def add(tick, kind, x, z, value):
        actions[tick].append((kind, f"{start+x} 78 {base_plan.Z+z}", value))

    def hoppers(t, left_count, unlocked=None):
        for x, direction, amount in ((15, "east", left_count), (16, "west", count - left_count)):
            enabled = "true" if unlocked == x else "false"
            add(t, "block", x, 8, f"hopper[enabled={enabled},facing={direction}]")
            add(t, "slot", x, 8, "0 " + (f"diamond {amount}" if amount else "air 0"))
            for slot in range(1, 5):
                add(t, "slot", x, 8, f"{slot} air 0")

    def piston(t, extended):
        add(t, "block", 14, 24, f"sticky_piston[facing=east,extended={str(extended).lower()}]")
        add(t, "block", 15, 24, "piston_head[facing=east,type=sticky]" if extended else "iron_block")
        add(t, "block", 16, 24, "iron_block" if extended else "air")

    if stage == "build":
        for x in (14, 17):
            add(0, "put", x, 8, "redstone_block")
        for x, facing in ((15, "east"), (16, "west")):
            add(0, "put", x, 8, f"hopper[facing={facing},enabled=false]")
        add(0, "seed", 15, 8, f"0 diamond {count}")
        add(0, "put", 14, 24, "sticky_piston[facing=east]")
        add(0, "put", 15, 24, "iron_block")
    if stage == "verify":
        for t in (0, 40):
            hoppers(t, count)
            piston(t, False)
    else:
        forward = stage != "refill"
        source = 15 if forward else 16
        lock = 14 if forward else 17
        hoppers(8, count if forward else 0)
        piston(8, False)
        # 两端都锁定，先检查上一批的货。只打开出货端，让漏斗自行逐件送到另一块。
        add(12, "put", lock, 8, "air")
        for n in (1, 2, 3, 4):
            hoppers(16 + 8 * (n - 1), count - n if forward else n, source)
        hoppers(88, 0 if forward else count, source)
        add(92, "put", lock, 8, "redstone_block")
        for t in (16, 58, 100, 142, 184):
            add(t, "put", 13, 24, "redstone_block")
            piston(t + 8, True)
            add(t + 12, "put", 13, 24, "air")
            piston(t + 22, False)
        for t in (216, 240):
            hoppers(t, 0 if forward else count)
            piston(t, False)
    return dict(sorted(actions.items()))


def as_text(site, stage):
    steps = plan(site, stage)
    lines = [f"{t} {action} {p} {v}" for t, batch in steps.items() for action, p, v in batch]
    return (f"{machine_reference.expected(steps)}\n" + "\n".join(lines) + "\n").encode("ascii")


def signature():
    return hashlib.sha256(b"".join(as_text(i, stage) for stage in STAGES for i in range(4))).hexdigest()
