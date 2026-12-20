"""在已经完成的第一天备份副本中，两位普通玩家同开一箱，核对画面、物品和重开后的归属。"""
import argparse
from contextlib import ExitStack
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time

import avatar_trial
import first_day as day
from first_day import require
import plugin_trial
import reference
import region_trial
import storage_trial
from trial_protocol import profile


ROLES = (day.NAME, "CocoVisit")


def verify_stock(shared, reopened):
    require(len(shared) == 2 and shared == reopened, "两名玩家的格位或持有人在重开后改变")
    a, b = shared
    require((a["coal"], b["coal"]) in ((0, 2), (1, 1)), "两块木炭的归属不符")
    require((a["plank"], b["plank"]) in ((1, 0), (0, 1)), "拆下的木板没有唯一去向")


def check_closed(first, checked):
    # 关箱、放方块和再拾取之间木板会易手，木炭应在关箱前已经确定归属。
    def charcoal(stock):
        return {k: v for k, v in stock["slots"].items() if v.startswith("minecraft:charcoal ")}

    verify_stock(first, first)
    for a, b in zip(first, checked, strict=True):
        require(a["coal"] == b["coal"] and charcoal(a) == charcoal(b), "关箱后木炭归属或格位改变")


def check_origin(report, manifest):
    fingerprint = hashlib.sha256(json.dumps(manifest, sort_keys=True).encode()).hexdigest()
    require(len(manifest) == report["backupFiles"] and fingerprint == report["backup"], "清单与第一天报告不配套")


def check_steps(names, phase, owner):
    start = ["at_home", "together", "view_friend"]
    finish = ["verified_empty", "inventory", "view_end", "wait_leave"]
    moves = ["two", "view_two", "empty", "view_empty", "one", "view_one", "claim", "gone_from_box",
             "settled", "view_claimed", "before_close"]
    host = ["placed", "view_plank", "gone", "view_removed"]
    visitor = ["saw", "view_plank", "broke", "gone", "view_removed", "collect"]
    visitor_only = ["take", "hold_coal", "replace", "keep_one"]
    keys = set(start + moves + finish + host + visitor + visitor_only)
    if not owner:
        moves[2:2] = ["take"]
        moves[5:5] = ["hold_coal", "replace", "keep_one"]
    expected = start + (moves + (host if owner else visitor) if phase == "share" else []) + finish
    require([name for name in names if name in keys] == expected, "操作缺失、重复或重登时再次移物")


def waits(home, guest):
    require(max(home["two"], guest["two"]) <= guest["take"] <= home["empty"]
            <= guest["replace"] <= home["one"] <= min(home["claim"], guest["claim"]), "箱内变化顺序不符")
    gap = abs(home["claim"] - guest["claim"])
    require(gap <= 100, "两次操作相距超过 100 毫秒，不计入近同时取物")
    require(home["placed"] <= guest["saw"] <= guest["start"] <= min(home["gone"], guest["broke"]),
            "木板变化顺序不符")
    return dict(otherSawTakenMs=home["empty"] - guest["take"], otherSawReturnedMs=home["one"] - guest["replace"],
                claimGapMs=gap, otherSawPlacedMs=guest["saw"] - home["placed"],
                mineToOtherSawGoneMs=home["gone"] - guest["start"], mineToLocalGoneMs=guest["broke"] - guest["start"])


def prepare(source, jar, home):
    report = json.loads((source / "report.json").read_text("utf8"))
    require(report["passed"] and report["program"] == day.digest(jar), "第一天没有完成或程序不一致")
    backup = source / "backup"
    manifest = json.loads((source / "backup-checks.json").read_text("utf8"))
    check_origin(report, manifest)
    require(day.inventory(backup) == manifest, "原备份发生变化")
    pos = tuple(int(s) for s in report["phases"]["play"]["position"].split())
    require(len(pos) == 3 and pos[1] == 65, "需使用第一天试验平原")
    storage_trial.new_server(home, day.WORLD)
    # 只复制该试验世界。新服不用观察插件，也不继承旧的准入、管理员或服务设置。
    for name, expected in manifest.items():
        if not name.startswith(day.WORLD + "/"):
            continue
        path = home / name
        require(path.resolve().is_relative_to(home / day.WORLD), "不是试验世界内的文件")
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(backup / name, path)
        require(day.digest(path) == expected and not path.samefile(backup / name), "副本与停服时不符")
    with (home / "server.properties").open("a", encoding="ascii") as cfg:
        cfg.write("gamemode=survival\ndifficulty=normal\nenforce-whitelist=true\nmax-players=3\n")
    (home / "whitelist.json").write_text(json.dumps([dict(name=name, uuid=str(profile(name))) for name in ROLES]), "utf8")
    return pos, manifest


def observe(folder, screens, phase):
    log = (folder / "client.log").read_text("utf8", errors="replace")
    records = re.findall(r"DAY_CLIENT (\d+) ([^\r\n]+)", log)
    require(records and records[-1][1].strip() == "done" and "DAY_ERROR" not in log, "客户端没有完成")
    require(sum(v.strip() == "done" for _, v in records) == 1, "完成记录重复")
    stock, = [json.loads(v[6:]) for _, v in records if v.startswith("stock ")]
    steps = [(v.split()[1], int(t)) for t, v in records if v.startswith("ok ")]
    times = {k: t for k, t in steps}
    owner = folder.name == ROLES[0]
    check_steps([name for name, _ in steps], phase, owner)
    uses = [ms for name, ms in steps if name == "use"]
    require(len(uses) == (1 if phase == "again" else (3 if owner else 2)), "交互次数不符")
    detail = dict(finalOpenMs=times["verified_empty"] - uses[-1])
    if phase == "share":
        closed, = [json.loads(v[7:]) for _, v in records if v.startswith("closed ")]
        detail.update(beforeClose=closed, firstOpenMs=times["two"] - uses[0])
        if not owner:
            times["start"], = [int(t) for t, value in records if value.strip() == "dig broke"]
    require(all("view_" + s in times for s in screens), "缺少两侧同步画面")
    # 使用点击时刻作起点。客户端本地预测放置的下一次采样可能晚于另一侧收到更新。
    if "claim" in times:
        click, = [int(t) for t, value in records if value.strip() == "click_one"]
        times["claim"] = click
        changes = [dict(ms=int(t)-click, amount=int(value.split()[1])) for t, value in records
                   if value.startswith("visible_coal ")]
        require(changes and changes[-1]["amount"] == closed["coal"], "点击后未确认木炭去向")
        detail["observedCoalAfterClick"] = changes
    if "placed" in times:
        times["placed"] = max(t for k, t in steps if k == "use" and t <= times["placed"])
    return times, dict(**detail, stock=stock, clientLog=day.digest(folder / "client.log"),
                       screens={name: day.digest(folder / f"view-{name}.png") for name in screens})


def visit(log, server, port, root, phase, pos, game):
    version, cp, assets = game
    stage = root / phase
    stage.mkdir()
    (stage / "shared-world.trial").touch()
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline and server.poll() is None:
        lines = log.read_text("utf8", errors="replace")
        if "Done (" in lines:
            require(f"Starting Minecraft server on 127.0.0.1:{port}" in lines, "未确认回环监听")
            break
        time.sleep(.2)
    else:
        raise TimeoutError("开服未完成")
    clients = {}
    with ExitStack() as opened:
        try:
            for name in ROLES:
                folder = stage / name
                command = day.client_command(folder, assets, cp, version, phase, port, name=name, entry="SharedChestClient")
                command[1:1] = [f"-Dplay.{k}={v}" for k, v in zip("xyz", pos)]
                out = opened.enter_context((folder / "client.log").open("xb"))
                clients[folder] = subprocess.Popen(command, cwd=folder, stdout=out, stderr=subprocess.STDOUT)
            end = time.monotonic() + 225
            while time.monotonic() < end and server.poll() is None:
                done = 0
                for folder, proc in clients.items():
                    text = (folder / "client.log").read_text("utf8", errors="replace")
                    if proc.poll() is not None or "DAY_ERROR " in text or "Client disconnected with reason:" in text:
                        raise RuntimeError(f"{phase} 阶段 {folder.name} 未完成")
                    done += int(bool(re.search(r"DAY_CLIENT \d+ done\b", text)))
                if done == 2:
                    break
                time.sleep(.1)
            else:
                raise TimeoutError("等候两名角色共同完成超时")
        finally:
            for folder in clients:
                (folder / "stop.trial").touch()
            for proc in clients.values():
                try:
                    proc.wait(timeout=40)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
    require(len(clients) == 2 and all(proc.returncode == 0 for proc in clients.values()), "图形客户端退出异常")
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        lines = log.read_text("utf8", errors="replace")
        if all(f"{name} left the game" in lines for name in ROLES):
            break
        time.sleep(.15)
    else:
        raise TimeoutError("没有确认两人正常退出")
    screens = ["friend", "end"]
    if phase == "share":
        screens += ["two", "empty", "one", "claimed", "plank", "removed"]
    pairs = [observe(stage / name, screens, phase) for name in ROLES]
    times = [t for t, _ in pairs]
    data = dict(players=[one for _, one in pairs])
    if phase == "share":
        data["waits"] = waits(*times)
        check_closed([p["beforeClose"] for p in data["players"]], [p["stock"] for p in data["players"]])
    return data


def trial(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="shared-chest-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    home = root / "server"
    pos, manifest = prepare(args.day.resolve(strict=True), jar, home)
    version, cp, assets = avatar_trial.client_files(args.files.resolve())
    classes = root / "client-classes"
    cp = str(classes) + os.pathsep + cp
    for name in ("FirstDayClient.java", "SharedChestClient.java"):
        day.compile_java(name, classes, cp)
    report = dict(program=day.digest(jar), brand=brand, passed=False, targetAccepted=False, phases={},
                  firstDayReport=day.digest(args.day / "report.json"), client=day.digest(args.files / "game-files/client.jar"))
    for phase in ("share", "again"):
        print("PAIR_START", phase, flush=True)
        try:
            def pair(log, server, port):
                return visit(log, server, port, root, phase, pos, (version, cp, assets))
            result, lines, _ = plugin_trial.session(home, jar, brand, phase, [], pair, set())
            require(all(lines.count(f"{name} joined the game") == 1 and lines.count(f"{name} left the game") == 1
                        for name in ROLES), "实际到场或离场次数不符")
            require(not any(s in lines for s in ("moved wrongly!", "moved too quickly!", "keepalive timeout")),
                    "位移或连接异常")
            require(not json.loads((home / "ops.json").read_text("utf8")), "角色不能拥有管理员身份")
            require(day.inventory(args.day / "backup") == manifest, "封存备份变化")
            require(day.digest(jar) == report["program"], "服务端程序在试验期间发生变化")
            result["serverLog"] = day.digest(root / (phase + ".log"))
            report["phases"][phase] = result
            before = [p["stock"] for p in report["phases"]["share"]["players"]]
            after = [p["stock"] for p in result["players"]]
            verify_stock(before, after)
            report["passed"] = phase == "again"
            print("PAIR_PHASE_OK", phase, after, flush=True)
        except Exception as error:
            report.update(failed=phase, failure=type(error).__name__)
            raise
        finally:
            (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
    print("SHARED_CHEST_OK", brand, report["phases"]["share"]["waits"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--candidate", type=Path)
    group.add_argument("--official", action="store_true")
    parser.add_argument("--day", type=Path, required=True, help="同一版本刚完成的第一天试验目录")
    parser.add_argument("--files", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    trial(parser.parse_args())
