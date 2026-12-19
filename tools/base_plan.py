"""四地共用的分类仓库、熔炉和活塞计划。每地两条线，按本地游戏刻核对。"""
from collections import defaultdict
import hashlib

import automation_plan
import machine_reference

SITES = 4
STAGES = ("build", "refill", "verify")
Z = 1536


def start(site):
    if site not in range(SITES):
        raise ValueError("未知基地")
    return (site + 1) * 1536


def plan(site, stage, *, expect_extra=False, batch_fuel=False):
    if stage not in STAGES:
        raise ValueError("未知阶段")
    x0 = start(site)
    actions = defaultdict(list)

    def put(tick, action, x, y, z, value):
        assert 0 <= x < 48 and 0 <= z < 32
        actions[tick].append((action, f"{x0+x} {y} {Z+z}", value))

    # 复用与原版对过的分类机结构。只平移坐标，进货次数和物品数量单独核对。
    if stage == "build":
        for tick, lines in automation_plan.fixture(0, 0).items():
            for kind, position, value in lines:
                x, y, z = map(int, position.split())
                if z in (40, 41) and 14 <= x <= 34 and tick <= 18:
                    put(tick, kind, x, y, z-32, value)
    for lane, x in enumerate((14, 30)):
        def check_sort(tick, count):
            put(tick, "block", x, 79, 8, "hopper[enabled=false]")
            put(tick, "block", x+2, 80, 8, "redstone_wire[power=2]")
            for y, material, size in [(78, "diamond", count), (79, "diamond", 1), (80, "diamond", 41),
                                      (81, "dirt", 7+site)]:
                put(tick, "slot", x, y, 8, f"0 {material} {size}")
                for slot in range(1, 5 if y in (79, 80) else 27):
                    put(tick, "slot", x, y, 8, f"{slot} " + ("stick 1" if y == 80 else "air 0"))

        def check_output(tick, count):
            put(tick, "slot", x, 75, 16, f"0 green_dye {count}")
            for slot in range(1, 27):
                put(tick, "slot", x, 75, 16, f"{slot} air 0")
            for height in range(76, 80):
                put(tick, "empty", x, height, 16, "air")
            put(tick, "block", x, 76, 24, "sticky_piston[extended=false,facing=east]")
            put(tick, "block", x+1, 76, 24, "iron_block")
            put(tick, "block", x+2, 76, 24, "air")

        if stage == "verify":
            check_sort(0, 11 + site + lane)
            # 反例只改一项预期，绝不往世界里额外发货。
            check_output(0, 3 if expect_extra and site == 2 and lane == 1 else 2)
            check_sort(30, 11 + site + lane)
            check_output(30, 2)
            continue
        if stage == "build":
            for y, block in enumerate(("barrel", "hopper", "furnace", "hopper", "chest"), 75):
                put(0, "put", x, y, 16, block)
            if not batch_fuel:
                put(0, "seed", x, 77, 16, "1 coal")
            put(0, "put", x, 76, 24, "sticky_piston[facing=east]")
            put(0, "put", x+1, 76, 24, "iron_block")
            put(20, "seed", x, 81, 8, f"0 dirt {7+site}")
        else:
            check_sort(0, 5)
            check_output(0, 1)
        put(20, "seed", x, 81, 8, "1 diamond " + str(6 if stage == "build" else 6 + site + lane))
        if batch_fuel:
            # 分批进退时熔炉会消耗余火。每批只放一块木板，成品仍须由机器烧制和送出。
            put(20, "seed", x, 77, 16, "1 oak_planks")
        put(20, "seed", x, 79, 16, "0 cactus")
        for t in (12, 54, 96, 138, 180, 222):
            put(t, "put", x-1, 76, 24, "redstone_block")
            put(t+8, "block", x, 76, 24, "sticky_piston[facing=east,extended=true]")
            put(t+8, "block", x+1, 76, 24, "piston_head[facing=east,type=sticky]")
            put(t+8, "block", x+2, 76, 24, "iron_block")
            put(t+12, "put", x-1, 76, 24, "air")
            put(t+22, "block", x, 76, 24, "sticky_piston[facing=east,extended=false]")
            put(t+22, "block", x+1, 76, 24, "iron_block")
            put(t+22, "block", x+2, 76, 24, "air")
        for tick in (160, 270):
            check_sort(tick, 5 if stage == "build" else 11 + site + lane)
        check_output(270, 1 if stage == "build" else 2)
    return dict(sorted(actions.items()))


def as_text(site, stage, *, expect_extra=False, batch_fuel=False):
    steps = plan(site, stage, expect_extra=expect_extra, batch_fuel=batch_fuel)
    lines = [f"{t} {action} {p} {v}" for t, batch in steps.items() for action, p, v in batch]
    return (f"{machine_reference.expected(steps)}\n" + "\n".join(lines) + "\n").encode("ascii")


def signature(*, expect_extra=False, batch_fuel=False):
    files = (as_text(i, phase, expect_extra=expect_extra, batch_fuel=batch_fuel) for phase in STAGES for i in range(SITES))
    return hashlib.sha256(b"".join(files)).hexdigest()
