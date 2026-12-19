"""三名本机测试角色实际点击容器。只操作本次创建的独立白名单服。"""
import argparse
from contextlib import ExitStack
import hashlib
import json
from pathlib import Path
import re
import select
import socket
import struct
import subprocess
import sys
import tempfile
import time
import uuid
from zipfile import ZipFile

import player_trial as local
import reference
import region_trial
import storage_trial

NAMES = ("CocoA", "CocoB", "CocoC")
CLICKS = {
    "RACE": (0, 0, 1), "SWAP": (1, 4, 2), "CANCEL": (3, 0, 1),
    "CART": (0, 0, 1), "BOAT": (0, 0, 1), "CURSOR": (2, 0, 0),
}
MATERIAL = {
    "race": ("EMERALD", 13), "swap": ("DIAMOND", 5), "cursor": ("LAPIS_LAZULI", 7),
    "denied": ("REDSTONE", 11), "hotbar": ("GOLD_INGOT", 3), "hopper": ("COPPER_INGOT", 17),
    "cart": ("AMETHYST_SHARD", 9), "boat": ("QUARTZ", 15), "death": ("IRON_INGOT", 19),
    "boatStay": ("CLAY_BALL", 2), "cartStay": ("CLAY_BALL", 3),
}
EXTRA = {"boots": ("LEATHER_BOOTS", 1), "offhand": ("GLOWSTONE_DUST", 2)}

RECIPE_MODES = ("recipe-player", "recipe-chunk")
BOOK_MODES = ("book-player", "book-chunk")
INTERRUPT = ("players", "chunks", "transit", "contest", "hopper", *RECIPE_MODES, *BOOK_MODES)


def profile(name):
    return uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + name).encode()).digest(), version=3)


def prepare(home):
    storage_trial.new_server(home, "cocoheart_trial_items")
    profiles = [{"name": name, "uuid": str(profile(name))} for name in NAMES]
    (home / "whitelist.json").write_text(json.dumps(profiles), encoding="utf-8")
    (home / "plugins").mkdir()
    with ZipFile(home / "plugins/item-trial.jar", "w") as jar:
        jar.writestr("plugin.yml", "name: ItemTrial\nversion: '1'\n"
                     f"main: {reference.BASE['package']}.verify.ItemTrial\n"
                     f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        for cls in reference.CLASSES.rglob("ItemTrial*.class"):
            jar.write(cls, cls.relative_to(reference.CLASSES).as_posix())


def send_clicks(clients, lines, sent, reverse):
    commands = re.findall(r"\[ItemTrial\] ITEM_WINDOW (\w+) (Coco[AB]) (\d+) (\d+)", lines)
    if len(commands) < 2:
        return
    if reverse:
        commands[:2] = reversed(commands[:2])
    for action, who, menu, state in commands:
        if (action, who) in sent:
            continue
        # 不预填客户端预测，库存结果全部由游戏服计算。
        slot, button, mode = CLICKS[action]
        packet = local.number(int(menu)) + local.number(int(state)) + struct.pack(">hb", slot, button)
        clients[who].send(18, packet + local.number(mode) + bytes([0, 0]))
        sent.add((action, who))


def play(process, phase, port, log, reverse, *, stagger=False, write_point=None):
    end = time.monotonic() + 125
    clients = {}
    sockets = {}
    sent = set()
    with ExitStack() as stack:
        while time.monotonic() < end and process.poll() is None:
            lines = log.read_text(encoding="utf8", errors="replace")
            if storage_trial.has_errors(lines) or "generated an exception" in lines:
                raise RuntimeError(f"测试服出错 {log}")
            if "Done (" not in lines:
                time.sleep(0.1)
                continue
            if not clients:
                if f"Starting Minecraft server on {local.ADDRESS}:{port}" not in lines:
                    raise RuntimeError("未确认回环地址")
                for who in NAMES:
                    conn = stack.enter_context(socket.create_connection((local.ADDRESS, port), timeout=10))
                    stream = stack.enter_context(conn.makefile("rb", buffering=0))
                    clients[who] = local.LocalPlayer(conn, port, name=who, player_id=profile(who))
                    sockets[conn] = (clients[who], stream)
            for conn in select.select(list(sockets), [], [], 0.03)[0]:
                client, stream = sockets[conn]
                client.receive(stream)
            send_clicks(clients, lines, sent, reverse)
            if write_point and phase == "recipe-player" and "TRIAL_WRITE_POINT " + write_point + " " in lines:
                if all(c.confirmations for c in clients.values()):
                    process.kill()
                    process.wait(timeout=20)
                    return
            if f"ITEM_TRIAL_DONE {phase}" in lines and all(c.confirmations for c in clients.values()):
                if phase in ("players", "chunks", "leave", "transit") and len(sent) != 7:
                    raise RuntimeError("操作未完成")
                if phase == "contest" and (len(sent) != 2 or "ITEM_BOUNDARY second_click" not in lines):
                    raise RuntimeError("未停在第二次操作中")
                if phase == "transit" and "ITEM_BOUNDARY left_origin" not in lines:
                    raise RuntimeError("未停在跨世界交接中")
                if phase == "hopper" and "ITEM_BOUNDARY hopper_offer" not in lines:
                    raise RuntimeError("未停在漏斗交接前")
                if phase in (*RECIPE_MODES, *BOOK_MODES) and "ITEM_BOUNDARY " + phase not in lines:
                    raise RuntimeError("尚未完成指定的单侧保存")
                if phase in INTERRUPT:
                    process.kill()
                    process.wait(timeout=20)
                elif stagger:
                    # 间隔只在本机试验客户端实施。三名玩家的操作和正常保存路径不变。
                    for conn in list(reversed(sockets))[:-1]:
                        conn.shutdown(socket.SHUT_RDWR)
                        time.sleep(.8)
                return
    raise TimeoutError(f"未收到完成回执 {log}")


def run_phase(home, launcher, brand, phase, reverse, *, log_name=None, extra=False, fresh=False, drift=False, stations=False, ride=False, portal_drop=False,
              trace_logout=False, stagger=False):
    port = local.configure_port(home)
    log = home.parent / ((log_name or phase) + ".log")
    cmd = ["java", "-Xmx2500M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false",
           "-Dterminal.ansi=false", "-Dcocoheart.items=" + phase, "-Dcocoheart.extraSlots=" + str(extra).lower(),
           "-Dcocoheart.fresh=" + str(fresh).lower(), "-Dcocoheart.drift=" + str(drift).lower(),
           "-Dcocoheart.stations=" + str(stations).lower(), "-Dcocoheart.ride=" + str(ride).lower(),
           "-Dcocoheart.portalDrop=" + str(portal_drop).lower()]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    if trace_logout:
        trace = (log_name or phase) + ".jfr"
        cmd.append(f"-XX:StartFlightRecording=settings=logout.jfc,filename={trace},dumponexit=true")
    with log.open("wb") as out:
        process = subprocess.Popen([*cmd, "-jar", launcher, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                   stdout=out, stderr=subprocess.STDOUT)
        try:
            play(process, phase, port, log, reverse, stagger=stagger)
            if phase in ("seed", "read", "leave"):
                end = time.monotonic() + 25
                while time.monotonic() < end:
                    text = log.read_text(encoding="utf8", errors="replace")
                    if all(who + " lost connection" in text for who in NAMES):
                        break
                    time.sleep(0.2)
                else:
                    raise RuntimeError("未观察到三个角色离线")
        finally:
            if process.poll() is None:
                try:
                    process.communicate(b"stop\n", timeout=90)
                finally:
                    if process.poll() is None:
                        process.kill()
                        process.wait()
    text = log.read_text(encoding="utf8", errors="replace")
    if (text.count("ITEM_TRIAL_DONE " + phase) != 1 or storage_trial.has_errors(text)
            or "generated an exception" in text or f"Loading {brand} {reference.VERSION}-" not in text):
        raise RuntimeError(f"未完成操作或服务端报错 {log}")
    interrupted = phase in INTERRUPT
    if interrupted == ("Stopping server" in text) or (not interrupted and (process.returncode or "Saved all worlds" not in text)):
        raise RuntimeError(f"实际停服方式不符 {log}")
    return parse_result(log, phase)


def parse_result(log, phase):
    text = log.read_text(encoding="utf8", errors="replace")
    items = {}
    for key, material, owner, slot, amount in re.findall(
            r"\[ItemTrial\] PARCEL (\w+) (\w+) (\w+) (\d+) (\d+)", text):
        items.setdefault(key, []).append([owner, int(slot), material, int(amount)])
    worlds = dict(re.findall(r"\[ItemTrial\] ITEM_PLAYER (\w+) (\w+)", text))
    if set(worlds) != set(NAMES):
        raise RuntimeError("未完整核对三个角色")
    print(phase, worlds, items, flush=True)
    return {"items": items, "worlds": worlds, "sha256": hashlib.sha256(log.read_bytes()).hexdigest()}


def check_totals(items, materials):
    return [key for key, (material, total) in materials.items()
            if sum(row[3] for row in items.get(key, [])) != total
            or any(row[2] != material for row in items.get(key, []))]


def compare(report, mode):
    seeded = report["seed"]["items"]
    before, after = report[mode]["items"], report["read"]["items"]
    materials = MATERIAL | EXTRA if report.get("extra") else MATERIAL
    if report.get("stations"):
        materials = materials | {"unit" + str(i): ("PAPER", i + 1) for i in range(7)}
    if mode in RECIPE_MODES:
        materials = materials | {"load": ("SAND", 7), "returnInput": ("RAW_COPPER", 4), "output": ("STONE", 3)}
    if mode in BOOK_MODES:
        materials = materials | {name: ("WRITABLE_BOOK", 1) for name in ("place", "take", "full")}
    expected_world = "NORMAL" if report.get("ride") or mode in ("transit", "contest", "hopper", *RECIPE_MODES, *BOOK_MODES) else "THE_END"
    worlds = {"CocoA": expected_world, "CocoB": "NORMAL", "CocoC": "NORMAL"}
    errors = {"world"} if report["read"]["worlds"] != worlds else set()
    if (check_totals(seeded, materials) or set(before) != set(materials)
            or report[mode]["worlds"] != worlds):
        raise ValueError("动作前后的样本不完整")
    initial = {"race": ("chest", 0), "swap": ("chest", 1), "cursor": ("chest", 2),
               "denied": ("chest", 3), "hopper": ("source", 0), "hotbar": ("CocoA", 4),
               "cart": ("cart", 0), "boat": ("boat", 0), "death": ("CocoC", 6),
               "cartStay": ("cart", 5), "boatStay": ("boat", 5)}
    if mode in RECIPE_MODES:
        initial.update({"load": ("CocoA", 2), "returnInput": ("furnace", 0), "output": ("furnace", 2)})
    if mode in BOOK_MODES:
        initial.update({"place": ("CocoA", 0), "take": ("deskB", 0), "full": ("deskC", 0)})
    if report.get("extra"):
        initial.update({"boots": ("CocoC", 36), "offhand": ("CocoC", 40)})
        if mode not in ("contest", "hopper") and any(before[key][0][0] != "ground" for key in EXTRA):
            raise ValueError("装备或副手没有掉落")
    if report.get("stations"):
        initial.update({"unit" + str(i): ("station" + str(i), 0) for i in range(7)})
    if set(seeded) != set(initial) or any(seeded[key] != [[*address, *materials[key]]]
                                          for key, address in initial.items()):
        raise ValueError("起始格位不符")
    if mode == "hopper":
        errors.update(k for k in set(seeded) | set(after)
                      if seeded.get(k) != before.get(k) or seeded.get(k) != after.get(k))
        return sorted(errors)
    if check_totals(before, materials):
        raise ValueError("中断之前数量或物品种类已经改变")
    if mode in BOOK_MODES:
        places = {"place": "deskA", "take": "CocoB", "full": "ground"}
        if (any(before[k] != [[dest, 0, "WRITABLE_BOOK", 1]] for k, dest in places.items())
                or any(before[k] != seeded[k] for k in MATERIAL)):
            raise ValueError("放书、取书或背包已满时掉落的起始位置不正确")
        errors.update(k for k in set(before) | set(after) if before.get(k) != after.get(k))
        return sorted(errors)
    if mode in RECIPE_MODES:
        if (before.get("load") != [["furnace", 0, "SAND", 7]]
                or any(before[key][0][0] != "CocoA" for key in ("returnInput", "output"))
                or any(before[k] != seeded[k] for k in MATERIAL)):
            raise ValueError("没有完成配方双向移物")
        errors.update(k for k in set(before) | set(after) if before.get(k) != after.get(k))
        return sorted(errors)
    winner = before["race"][0][0]
    if mode == "contest":
        if (winner not in NAMES[:2] or len(before["race"]) != 1
                or any(before[k] != seeded[k] for k in materials if k != "race")):
            raise ValueError("第一次取物未完成或已经进行了其他操作")
        errors.update(k for k in set(before) | set(after) if before.get(k) != after.get(k))
        return sorted(errors)
    if (winner not in NAMES[:2] or len(before["race"]) != 1
            or before["swap"][0][:2] != ["CocoA", 4] or before["hotbar"][0][:2] != ["chest", 1]
            or before["cursor"][0][0] != "CocoBCursor" or before["denied"][0][:2] != ["chest", 3]
            or before["death"][0][0] != ("CocoA" if report.get("drift") or report.get("portal_drop") else "ground") or before["cart"][0][0] != "CocoA"
            or before["boat"][0][0] != "CocoA"
            or before["boatStay"] != seeded["boatStay"] or before["cartStay"] != seeded["cartStay"]
            or sorted(before["hopper"]) != [["source", 0, "COPPER_INGOT", 16], ["target", 0, "COPPER_INGOT", 1]]):
        raise ValueError("未命中预定的物品转移")
    errors.update(check_totals(after, materials))
    errors.update(set(after) - set(materials))
    for key, stacks in before.items():
        if key == "cursor":
            # 本测试角色的第一个空格是 0，不能只验证物品仍在这个玩家名下。
            if after.get(key) != [["CocoB", 0, *materials[key]]]:
                errors.add(key)
        elif sorted(stacks) != sorted(after.get(key, [])):
            errors.add(key)
    return sorted(errors)


def trial(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="items-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    prepare(home)
    if args.mode in BOOK_MODES:
        (home / "books.trial").touch()
    if args.mode in RECIPE_MODES:
        (home / "recipe.trial").touch()
    if args.settled:
        (home / "settled.trial").touch()
    if args.save_next:
        (home / "save-next.trial").touch()
    if args.moving_pickup:
        (home / "moving-pickup.trial").touch()
    report = {"sha256": hashlib.sha256(server.read_bytes()).hexdigest(), "mode": args.mode, "extra": args.extra, "fresh": args.fresh, "drift": args.drift,
              "stations": args.stations, "ride": args.ride, "portal_drop": args.portal_drop, "settled": args.settled, "save_next": args.save_next}
    for phase in ("seed", args.mode, "read"):
        report[phase] = run_phase(home, server, brand, phase, args.reverse, extra=args.extra, fresh=args.fresh and (phase != "read" or args.mode == "players"), drift=args.drift, stations=args.stations, ride=args.ride, portal_drop=args.portal_drop)
    report["errors"] = compare(report, args.mode)
    if args.drift:
        lines = (root / (args.mode + ".log")).read_text("utf8", errors="replace")
        attempts = re.findall(r"DRIFT_ATTEMPT x=(-?\d+) z=(-?\d+) accepted=true", lines)
        pickups = re.findall(r"DRIFT_PICKED x=(-?\d+) z=(-?\d+)", lines)
        if len(pickups) != 1 or attempts != pickups:
            raise ValueError("未确认本次计划的铁锭拾取")
        x, z = map(int, pickups[0])
        if (x >> 4, z >> 4) != (1, 0) or args.moving_pickup and x <= 17:
            raise ValueError("未命中目标区块或继续移动的窗口")
        report["pickup"] = dict(x=x, z=z, continued=args.moving_pickup, attempts=1, blockCheck=False)
    if args.repeat:
        report["again"] = run_phase(home, server, brand, "read", args.reverse, log_name="again", fresh=args.fresh and args.mode == "players", stations=args.stations, ride=args.ride, portal_drop=args.portal_drop)
        later = compare({**report, "read": report["again"]}, args.mode)
        report["errors"] = sorted(set(report["errors"] + later))
    if args.stations:
        actions = (root / (args.mode + ".log")).read_text(encoding="utf8", errors="replace")
        if "EMPTY_CLICK rounds=10000 pending=0" not in actions:
            report["errors"].append("empty-clicks")
    print("ITEM_ERRORS", report["errors"])
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
    return 2 if report["errors"] else 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--candidate", type=Path)
    target.add_argument("--official", action="store_true")
    parser.add_argument("--mode", choices=("leave", *INTERRUPT), required=True)
    parser.add_argument("--reverse", action="store_true")
    parser.add_argument("--repeat", action="store_true", help="再重启一次，核对恢复不会重复执行")
    parser.add_argument("--moving-pickup", action="store_true", help="两次落盘之间让试验铁锭继续水平移动")
    parser.add_argument("--save-next", action="store_true", help="掉落物移到隔壁后在捡取前把新位置也写入磁盘")
    parser.add_argument("--settled", action="store_true", help="掉落物先存入原区块，再让水道把它送到隔壁")
    parser.add_argument("--portal-drop", action="store_true", help="死亡掉落物跨世界后被另一人捡走")
    parser.add_argument("--drift", action="store_true", help="死亡掉落物跨区块被别人捡走后，只保存玩家")
    parser.add_argument("--stations", action="store_true", help="七类容器实际移物并检查一万次空点击")
    parser.add_argument("--ride", action="store_true", help="坐上运输船跨区块，保存角色后中断")
    parser.add_argument("--fresh", action="store_true", help="先留旧木桶和空地，再在中断前放箱子、漏斗和车船")
    parser.add_argument("--extra", action="store_true", help="加测死亡时的装备和副手")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if args.mode in (*RECIPE_MODES, *BOOK_MODES) and (args.extra or args.stations or args.fresh or args.drift or args.ride
                                      or args.settled or args.save_next or args.portal_drop or args.reverse):
        parser.error("熔炉与讲台试验单独运行，可用 --repeat 重复读取")
    if args.moving_pickup:
        args.save_next = True
    if args.save_next:
        args.settled = True
    if args.settled and (not args.drift or args.mode != "players" or args.ride):
        parser.error("先保存再跨线需要 --mode players --drift")
    if args.portal_drop and (args.mode != "players" or args.ride or args.drift):
        parser.error("跨世界掉落试验需要 --mode players，不能叠加驾驶或水道试验")
    if not args.accept_eula:
        parser.error("先确认 Minecraft 使用协议")
    raise SystemExit(trial(args))
