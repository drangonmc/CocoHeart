"""同一批方块、物品和检查分别在 Mojang 原版和地区服执行。"""
from collections import defaultdict
import json
from pathlib import Path
import subprocess
import tempfile
import time
from zipfile import ZipFile

import reference
import storage_trial
import automation_plan

START_X = 384
START_Z = 1536
WORLD = "cocoheart_trial_machine"


def fixture():
    actions = defaultdict(list)

    def add(t, kind, x, y, z, value):
        assert 0 <= x < 80 and 0 <= z < 64
        actions[t].append((kind, f"{x + START_X} {y} {z + START_Z}", value))

    # 8 × 16 个黏性活塞，每排有四台把方块推过区块边界再拉回。
    for x in range(6, 64, 8):
        for z in range(1, 48, 3):
            add(0, "put", x, 75, z, "sticky_piston[facing=east]")
            add(0, "put", x + 1, 75, z, "iron_block")
            for t in (10, 34, 58, 82):
                add(t, "put", x - 1, 75, z, "redstone_block")
                add(t + 8, "block", x + 1, 75, z, "piston_head[facing=east]")
                add(t + 8, "block", x + 2, 75, z, "iron_block")
                add(t + 12, "put", x - 1, 75, z, "air")
                add(t + 20, "block", x + 1, 75, z, "iron_block")
                add(t + 20, "block", x + 2, 75, z, "air")

    # 在相同刻模拟长出第三节。由侦测器、红石粉和活塞完成收割，不干预方块更新。
    for x in range(2, 64, 4):
        add(0, "put", x, 74, 51, "dirt")
        for dx, dy, dz in ((-1, 0, 0), (1, 0, 0), (0, -1, 0), (0, 0, 1)):
            add(0, "put", x + dx, 74 + dy, 52 + dz, "glass")
        add(0, "put", x, 74, 52, "water")
        add(0, "put", x, 75, 51, "sugar_cane")
        add(0, "put", x - 1, 76, 51, "piston[facing=east]")
        add(0, "put", x - 2, 76, 51, "stone")
        add(0, "put", x - 2, 77, 51, "redstone_wire")
        add(0, "put", x - 1, 77, 51, "observer[facing=east]")
        for t in (12, 60, 108):
            add(t, "put", x, 76, 51, "sugar_cane")
            add(t + 4, "block", x, 76, 51, "sugar_cane")
            add(t + 5, "put", x, 77, 51, "sugar_cane")
            add(t + 24, "block", x, 75, 51, "sugar_cane")
            add(t + 24, "block", x, 76, 51, "air")
            add(t + 24, "block", x, 77, 51, "air")

        # 箱子供料，漏斗进炉，另一个漏斗把成品送入木桶。
        for height, block in enumerate(("barrel", "hopper", "furnace", "hopper", "chest"), 75):
            add(0, "put", x, height, 56, block)
        add(0, "seed", x, 77, 56, "1 coal")
        add(0, "seed", x, 79, 56, "0 cactus")
        add(245, "result", x, 75, 56, "green_dye")
        for height in (76, 77, 78, 79):
            add(245, "empty", x, height, 56, "air")

    # 两台真实黏性活塞在区块边界搬运方块，分别在推动和拉回后检查。
    for x in (14, 46):
        z = 57
        add(0, "put", x, 74, z, "stone")
        add(0, "put", x - 1, 75, z, "stone")
        add(0, "put", x, 75, z, "sticky_piston[facing=east]")
        add(0, "put", x + 1, 75, z, "iron_block")
        for t, extended in ((20, True), (48, False), (80, True), (108, False)):
            add(t, "put", x - 1, 75, z, "redstone_block" if extended else "stone")
            if extended:
                add(t + 10, "block", x, 75, z, "sticky_piston[facing=east,extended=true]")
                add(t + 10, "block", x + 1, 75, z, "piston_head[facing=east,type=sticky]")
                add(t + 10, "block", x + 2, 75, z, "iron_block")
            else:
                add(t + 14, "block", x, 75, z, "sticky_piston[facing=east,extended=false]")
                add(t + 14, "block", x + 1, 75, z, "iron_block")
                add(t + 14, "block", x + 2, 75, z, "air")

    # 与跨区火把的脉冲表相同。原版不分地区。
    for x, pulses in ((3, [*range(0, 37, 6), 84]), (7, [48]), (11, range(0, 43, 6))):
        add(0, "put", x, 74, 61, "stone")
        add(0, "put", x, 75, 61, "redstone_torch")
        for t in pulses:
            add(t, "put", x, 74, 61, "redstone_block")
            add(t + 3, "put", x, 74, 61, "stone")
        add(94, "block", x, 75, 61, "redstone_torch[lit=" + ("false" if x == 11 else "true") + "]")
        add(215, "block", x, 75, 61, "redstone_torch[lit=true]")
    return dict(sorted(actions.items()))


def expected(actions):
    return sum(kind not in ("put", "seed") for step in actions.values() for kind, *_ in step)


def select_plan(automation, order, wait_when_blocked=False):
    if order:
        return automation_plan.order_fixture(START_X, START_Z)
    if automation:
        return automation_plan.fixture(START_X, START_Z, wait_when_blocked=wait_when_blocked)
    return fixture()


def add_plan(jar, automation=False, *, order=False, wait_when_blocked=False):
    actions = select_plan(automation, order, wait_when_blocked)
    plan = [f"{tick} {kind} {pos} {value}" for tick, batch in actions.items() for kind, pos, value in batch]
    jar.writestr("machine.txt", str(expected(actions)) + "\n" + "\n".join(plan) + "\n")


def vanilla_action(kind, pos, value):
    if kind == "put":
        return f"setblock {pos} {value}"
    if kind == "seed":
        slot, stack = value.split(" ", 1)
        return f"item replace block {pos} container.{slot} with {stack}"
    if kind == "block":
        condition = f"if block {pos} {value}"
    elif kind == "slot":
        slot, item, count = value.split()
        condition = (f"unless items block {pos} container.{slot} *" if count == "0" else
                     f"if items block {pos} container.{slot} {item}[count={count}]")
    elif kind == "result":
        condition = (f"if items block {pos} container.0 {value}[count=1] "
                     f"unless data block {pos} Items[1]")
    elif kind == "empty":
        condition = f"unless items block {pos} container.* *"
    else:
        raise ValueError(kind)
    return f"execute {condition} run scoreboard players add #ok fixture 1"


def install_pack(home, automation, order=False):
    folder = home / WORLD / "datapacks"
    folder.mkdir(parents=True)
    actions = select_plan(automation, order)
    automation = automation or order
    ticks = list(actions)
    with ZipFile(folder / "machines.zip", "w") as pack:
        pack.writestr("pack.mcmeta", json.dumps({"pack": {
            "description": "CocoHeart machine fixture", "min_format": [121, 0], "max_format": [121, 0]}}))
        pack.writestr("data/minecraft/tags/function/load.json", json.dumps({"values": ["trial:load"]}))
        pack.writestr("data/trial/function/load.mcfunction",
                      "scoreboard objectives add fixture dummy\nscoreboard players set #ok fixture 0\n"
                      f"forceload add {START_X} {START_Z} {START_X + 79} {START_Z + 63}\n"
                      + ("scoreboard players set #step fixture -81\n" if automation else "schedule function trial:t0 80t\n"))
        if automation:
            # 与地区任务一样，先放置和读取，再由世界向前走一刻。
            pack.writestr("data/minecraft/tags/function/tick.json", json.dumps({"values": ["trial:step"]}))
            pack.writestr("data/trial/function/step.mcfunction", "scoreboard players add #step fixture 1\n" +
                          "".join(f"execute if score #step fixture matches {t} run function trial:t{t}\n" for t in ticks))
        for i, tick in enumerate(ticks):
            lines = []
            for action in actions[tick]:
                command = vanilla_action(*action)
                lines.append(command)
                if automation and action[0] in ("block", "slot"):
                    _, test, condition = command.partition(" if ")
                    if not test:
                        _, _, condition = command.partition(" unless ")
                    opposite = "unless" if test else "if"
                    lines.append(f"execute {opposite} {condition.split(' run ')[0]} run say DIFF {tick} {' '.join(action)}")
            if i + 1 < len(ticks) and not automation:
                nxt = ticks[i + 1]
                lines.append(f"schedule function trial:t{nxt} {nxt - tick}t")
            elif i + 1 == len(ticks):
                lines.append("scoreboard players get #ok fixture")
                lines.append(f"execute if score #ok fixture matches {expected(actions)} run say MACHINES_OK")
                lines.append("say MACHINES_DONE")
            pack.writestr(f"data/trial/function/t{tick}.mcfunction", "\n".join(lines) + "\n")
    return expected(actions)


def vanilla(automation=False, order=False):
    reference.check_inputs()
    root = Path(tempfile.mkdtemp(prefix="vanilla-machines-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, WORLD)
    count = install_pack(home, automation, order)
    log = root / "vanilla.log"
    with log.open("wb") as output:
        server = subprocess.Popen(["java", "-Xms512M", "-Xmx2G", "-XX:ActiveProcessorCount=5",
                                   "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true",
                                   "-jar", reference.VANILLA, "--nogui"], cwd=home,
                                  stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 150
            while time.monotonic() < deadline and server.poll() is None:
                text = log.read_text(encoding="utf-8", errors="replace")
                if "MACHINES_DONE" in text or storage_trial.has_errors(text):
                    break
                time.sleep(0.2)
            server.communicate(b"stop\n", timeout=90)
        finally:
            if server.poll() is None:
                server.kill()
                server.wait()
    text = log.read_text(encoding="utf-8", errors="replace")
    for line in text.splitlines():
        if "MACHINES_" in line or "fixture" in line or " DIFF " in line:
            print(line[:180])
    if (server.returncode or storage_trial.has_errors(text) or "Done (" not in text or "unexpected error" in text
            or "Starting Minecraft server on 127.0.0.1:" not in text or "Stopping server" not in text
            or " DIFF " in text or text.count("MACHINES_DONE") != 1 or text.count("MACHINES_OK") != 1):
        raise RuntimeError(f"原版对照未通过，详见 {log}")
    print(f"VANILLA_MACHINE_OK checks={count}")


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accept-eula", action="store_true")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--automation", action="store_true")
    mode.add_argument("--order", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    vanilla(args.automation, args.order)
