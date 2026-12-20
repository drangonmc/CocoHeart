"""官方图形客户端普通生存。全新本机白名单世界，首日、重登、从停服备份恢复分别核对。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
from zipfile import ZipFile, ZipInfo

import avatar_trial
import plugin_trial
import reference
import region_trial
import storage_trial
from trial_protocol import profile

NAME = "CocoStart"
WORLD = "cocoheart_trial_day"
SOURCE = reference.ROOT / "verification/survival"
STOCK = "stock chest=2 furnace=0 planks=1 sticks=2 pick=1"


def require(test, message):
    if not test:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def compile_java(source, output, cp):
    subprocess.run(["javac", "-J-Duser.language=en", "--release", "25", "-encoding", "utf8", "-proc:none",
                    "-cp", cp, "-d", output, SOURCE / source], check=True, timeout=120)


def prepare(home, root, cp, slots):
    storage_trial.new_server(home, WORLD)
    # 默认超平坦地表位于地下，白天也会刷出大群史莱姆。把同一片平原抬至普通地表高度，保留生物和伤害。
    props = home / "server.properties"
    terrain = dict(biome="minecraft:plains", layers=[
        dict(block="minecraft:bedrock", height=1), dict(block="minecraft:stone", height=124),
        dict(block="minecraft:dirt", height=3), dict(block="minecraft:grass_block", height=1)])
    text = re.sub(r"(?m)^generator-settings=.*$", "generator-settings=" + json.dumps(terrain), props.read_text("ascii"))
    require(text.count("generator-settings=") == 1, "缺少试验平原")
    props.write_text(text + f"gamemode=survival\ndifficulty=normal\nenforce-whitelist=true\nmax-players={slots}\n", "ascii")
    (home / "whitelist.json").write_text(json.dumps([dict(name=NAME, uuid=str(profile(NAME)))]), "utf8")
    (home / "plugins").mkdir()
    classes = root / "witness"
    compile_java("FirstDayWitness.java", classes, cp)
    plugin = home / "plugins/first-day.jar"
    with ZipFile(plugin, "x") as jar:
        jar.writestr(ZipInfo("plugin.yml"), "name: FirstDayWitness\nversion: '1'\napi-version: '26.3'\n"
                     "main: cn.hotcoco.cocoheart.verify.FirstDayWitness\nfolia-supported: true\n")
        for cls in sorted(classes.rglob("*.class")):
            jar.writestr(ZipInfo(cls.relative_to(classes).as_posix()), cls.read_bytes())
    return digest(plugin)


def client_command(folder, assets, cp, version, phase, port, *, name=NAME, entry="FirstDayClient"):
    folder.mkdir()
    (folder / "first-day.trial").touch()
    (folder / "options.txt").write_text(
        "onboardAccessibility:false\nskipMultiplayerWarning:true\npauseOnLostFocus:false\n"
        "renderDistance:5\nsimulationDistance:5\nmaxFps:60\nsoundCategory_master:0.0\n"
        "lang:zh_cn\nguiScale:2\nbobView:true\n", "utf8")
    return ["java", "-Xmx2G", "-XX:ActiveProcessorCount=5", "--enable-native-access=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED", "-XX:StackShadowPages=32",
            "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true",
            "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + str(folder / "natives"),
            "-Dplay.phase=" + phase, "-cp", cp, "cn.hotcoco.cocoheart.verify." + entry,
            "--username", name, "--uuid", str(profile(name)), "--accessToken", "0", "--version", "26.3",
            "--gameDir", str(folder), "--assetsDir", str(assets), "--assetIndex", version["assetIndex"]["id"],
            "--width", "960", "--height", "540", "--quickPlayMultiplayer", "127.0.0.1:" + str(port)]


def read_events(log, phase):
    return [(int(ms), line.strip()) for ms, line in re.findall(
        rf"\[FirstDayWitness\] DAY {phase} (\d+) ([^\r\n]+)", log)]


def run_client(log, server, port, root, phase, files):
    version, cp, assets = files
    deadline = time.monotonic() + 180
    bound = f"Starting Minecraft server on 127.0.0.1:{port}"
    while server.poll() is None and time.monotonic() < deadline:
        text = log.read_text("utf8", errors="replace")
        if "Done (" in text:
            require(bound in text and "Enabling FirstDayWitness" in text, "没有确认本次回环世界和观察插件")
            break
        time.sleep(.2)
    else:
        raise RuntimeError("等待本机开服超时")
    folder = root / ("client-" + phase)
    command = client_command(folder, assets, cp, version, phase, port)
    client_log = root / (phase + "-client.log")
    with client_log.open("xb") as output:
        begin = time.time_ns() // 1_000_000
        proc = subprocess.Popen(command, cwd=folder, stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 260
            while time.monotonic() < deadline and proc.poll() is None and server.poll() is None:
                text = client_log.read_text("utf8", errors="replace")
                lines = log.read_text("utf8", errors="replace")
                if "Client disconnected with reason:" in text or "lost connection: The server is full!" in lines:
                    raise RuntimeError("游戏连接被拒绝或中断，保留本次客户端和服务器日志")
                if "DAY_ERROR " in text or "generated an exception" in lines or "Could not pass event" in lines:
                    raise RuntimeError("客户端操作或服务端记录失败")
                if re.search(r"DAY_CLIENT \d+ done\b", text):
                    break
                time.sleep(.15)
            else:
                raise RuntimeError("客户端中断或操作超时")
        finally:
            (folder / "stop.trial").touch()
            if proc.poll() is None:
                try:
                    proc.wait(timeout=40)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=20)
                    raise
    require(proc.returncode == 0, "客户端未正常退出")
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        events = read_events(log.read_text("utf8", errors="replace"), phase)
        if any(line == STOCK for _, line in events):
            break
        if any(line.startswith("quit ") for _, line in events):
            time.sleep(.3)
            break
        time.sleep(.1)
    return begin, client_log


def inventory(home):
    entries = {}
    for name in (WORLD, "plugins/first-day.jar", "server.properties", "whitelist.json", "ops.json", "config",
                 "bukkit.yml", "spigot.yml", "banned-players.json", "banned-ips.json"):
        loc = home / name
        for path in sorted(loc.rglob("*")) if loc.is_dir() else [loc]:
            require(not path.is_symlink(), "试验副本存在链接")
            if path.is_file() and path.name != "session.lock":
                entries[path.relative_to(home).as_posix()] = digest(path)
    require(f"{WORLD}/level.dat" in entries and f"{WORLD}/players/data/{profile(NAME)}.dat" in entries,
            "主世界或玩家档未落盘")
    return entries


def snapshot(source, target):
    files = inventory(source)
    target.mkdir()
    for name, expected in files.items():
        path = target / name
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / name, path)
        require(digest(path) == expected, "复制校验失败")
    require(inventory(target) == files == inventory(source), "复制期间文件变动")
    return files


def progress(phase, stats, advancements):
    # 两个重开分支都来自第一次停服，开箱累计应当各为三次。串用第二次停服的世界会变成四次。
    visits = 2 if phase == "play" else 3
    expected = {
        "mined": dict(oak_log=7, stone=8),
        "picked_up": dict(oak_log=7, cobblestone=8),
        "crafted": dict(oak_planks=20, stick=4, crafting_table=1, wooden_pickaxe=1, chest=1, furnace=1, charcoal=2),
        "used": dict(wooden_pickaxe=8),
        "custom": dict(open_chest=visits, interact_with_furnace=visits),
    }
    for kind, values in expected.items():
        saved = stats.get("minecraft:" + kind, {})
        for name, n in values.items():
            require(saved.get("minecraft:" + name) == n, f"游戏内统计不符 {kind}/{name}")
    story = ["minecraft:story/root", "minecraft:story/mine_stone"]
    for name in story:
        require(advancements.get(name, {}).get("done") is True, "未保留进度 " + name)
    return dict(chestOpens=visits, furnaceOpens=visits, mined=expected["mined"], pickedUp=expected["picked_up"],
                crafted=expected["crafted"], pickUses=8, advancements=story)


def saved_progress(home, phase):
    folder = home / WORLD / "players"
    name = str(profile(NAME)) + ".json"
    stats = json.loads((folder / "stats" / name).read_text("utf8"))["stats"]
    advancements = json.loads((folder / "advancements" / name).read_text("utf8"))
    return progress(phase, stats, advancements)


def check_witness(events, phase, position):
    # 不只计数期望的行。混入第二次退出、矛盾的库存或其他角色的操作也必须失败。
    expected = ["join " + position]
    if phase == "play":
        expected += ["break OAK_LOG"] * 7
        expected += ["craft OAK_PLANKS", "craft CRAFTING_TABLE", "craft STICK", "place CRAFTING_TABLE",
                     "open WORKBENCH", "craft WOODEN_PICKAXE", "craft CHEST"]
        expected += ["break STONE"] * 8
        expected += ["open WORKBENCH", "craft FURNACE", "place CHEST", "place FURNACE", "open FURNACE",
                     "smelt CHARCOAL", "smelt CHARCOAL", "open CHEST"]
    expected += ["open FURNACE", "open CHEST", "quit 0 0 0", STOCK]
    require([value for _, value in events] == expected, "服务端记录有缺失、额外动作、顺序错误或库存不符")


def smelt_times(moves):
    stages = ["oven", "fuel", "burning", "first_charcoal", "second_charcoal"]
    marks = [(t, value.removeprefix("ok ").split()[0]) for t, value in moves]
    found = [(t, name) for t, name in marks if name in stages]
    require([name for _, name in found] == stages, "缺少或重复投料、炉火或产出记录")
    oven, fuel, lit, first, second = [t for t, _ in found]
    require(oven <= fuel <= lit < first < second, "炉火和出料时间顺序不符")
    return dict(fuelToLitMs=lit-fuel, fuelToFirstMs=first-fuel, fuelToSecondMs=second-fuel)


def analyze(lines, phase, begin, client):
    events = read_events(lines, phase)
    moves = [(int(t), value.strip()) for t, value in re.findall(r"DAY_CLIENT (\d+) ([^\r\n]+)", client)]
    # 客户端即使连上本机，也可能记录独立的账号服务发现告警。不能用这行推断游戏断开。
    service_warnings = sum("[Minecraft Services Discovery/WARN]: Failed to connect" in line
                           for line in client.splitlines())
    require(moves and moves[-1][1] == "done" and sum(s == "done" for _, s in moves) == 1
            and "DAY_ERROR " not in client and not any("Failed to connect" in line and
                "[Minecraft Services Discovery/WARN]:" not in line for line in client.splitlines()),
            "未收到唯一完整的客户端结束记录，或游戏连接异常")
    joins = [(t, value[5:]) for t, value in events if value.startswith("join ")]
    ready = [(t, value[6:]) for t, value in moves if value.startswith("ready ")]
    require(len(joins) == len(ready) == 1 and joins[0][1] == ready[0][1], "进服位置或次数不符")
    require(not any(key in lines for key in ("moved wrongly!", "moved too quickly!", "keepalive timeout")),
            "出现移动异常或心跳超时")
    check_witness(events, phase, ready[0][1])
    steps = [(t, name, int(cost)) for t, value in moves if value.startswith("ok ")
             for _, name, cost in [value.split()]]
    names = [name for _, name, _ in steps]
    require(names and names[-1] == "ready_to_leave" and names.count("verify_chest") == 1
            and names.count("furnace_empty") == 1 and names.index("furnace_empty") < names.index("verify_chest"),
            "未按顺序查炉、开箱或复核物品")
    if phase == "play":
        for name in ("planks", "table", "sticks", "pick", "chest", "furnace", "first_charcoal", "second_charcoal",
                     "take_charcoal", "charcoal_stock", "deposit", "stored"):
            require(names.count(name) == 1, "缺少实际操作或重复操作 " + name)
    else:
        require(names.count("home") == 1 and names.count("use") == 2 and "make" not in names,
                "重开只应查看原来的家和两个容器")
    require(begin <= joins[0][0] <= ready[0][0] <= moves[-1][0], "试验时钟或进场顺序异常")
    related = []
    used = None
    for stamp, name, _ in steps:
        if name in ("use", "make"):
            used = stamp
        elif used is not None and name in ("workbench", "oven", "stash", "furnace_empty", "verify_chest",
                                           "planks", "table", "sticks", "pick", "chest", "furnace"):
            related.append(dict(action=name, ms=stamp - used))
            used = None
    windows = [row["action"] for row in related if row["action"] in
               ("workbench", "oven", "stash", "furnace_empty", "verify_chest")]
    require(windows == (["workbench", "workbench", "oven", "stash"] if phase == "play" else [])
            + ["furnace_empty", "verify_chest"], "未找到开窗前的实际交互")
    return dict(serviceDiscoveryWarnings=service_warnings, clientActionMs=related,
                smelting=smelt_times(moves) if phase == "play" else None,
                clientLaunchToControlMs=ready[0][0] - begin, joinToControlMs=ready[0][0] - joins[0][0],
                activeMs=moves[-1][0]-ready[0][0], position=ready[0][1], stock=STOCK,
                actions=[dict(ms=t-ready[0][0], name=s, waitMs=cost) for t, s, cost in steps
                         if s not in ("wait", "aim", "face", "equip", "ingredient", "hold", "remainder")],
                events=[dict(ms=t-joins[0][0], event=s) for t, s in events])


def backpack(root, cp, classes):
    actor = str(profile(NAME))
    files = [root / where / WORLD / "players" / "data" / (actor + ".dat") for where in ("backup", "test", "restored")]
    require(all(not a.samefile(b) for i, a in enumerate(files) for b in files[i+1:]), "三份玩家档必须互相独立")
    check = subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-cp", str(classes) + os.pathsep + cp,
                            "cn.hotcoco.cocoheart.verify.FirstDayBackpack", actor, *files],
                           cwd=root, capture_output=True, text=True, timeout=45)
    summaries = [line.removeprefix("DAY_BACKPACK_OK ") for line in check.stdout.splitlines()
                 if line.startswith("DAY_BACKPACK_OK ")]
    require(check.returncode == 0 and len(summaries) == 1, "停服后的玩家位置、物品格位或磨损不一致 " + check.stderr[-500:])
    return dict(**json.loads(summaries[0]), exactPosition=True, saves=[digest(f) for f in files])


def trial(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="first-day-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    version, cp, assets = avatar_trial.client_files(args.files.resolve())
    classes = root / "client-classes"
    compile_java("FirstDayClient.java", classes, cp)
    game = (version, str(classes) + os.pathsep + cp, assets)
    home = root / "test"
    server_cp = reference.classpath()
    witness = prepare(home, root, server_cp, args.slots)
    compile_java("FirstDayBackpack.java", root / "after", server_cp)
    card = dict(program=digest(jar), brand=brand, client=digest(args.files / "game-files/client.jar"),
                witness=witness, slots=args.slots, phases={}, passed=False, targetAccepted=False)
    backup = root / "backup"
    manifest = None
    for phase in ("play", "return", "restore"):
        try:
            print("DAY_START", phase, flush=True)
            if phase == "restore":
                home = root / "restored"
                require(snapshot(backup, home) == manifest, "备份与首次停服时不符")
                (home / "cache").mkdir()
                shutil.copyfile(reference.VANILLA, home / "cache" / reference.VANILLA.name)
                (home / "eula.txt").write_text("eula=true\n", "ascii")
            clock = time.monotonic()
            def connect(log, server, port):
                return run_client(log, server, port, root, phase, game)
            (begin, client), lines, _ = plugin_trial.session(home, jar, brand, phase, ["-Dplay.phase="+phase], connect, set())
            entry = analyze(lines, phase, begin, client.read_text("utf8", errors="replace"))
            boot, = re.findall(r"Done \(([0-9.]+)s\)! For help", lines)
            entry.update(startupMs=round(float(boot)*1000), serverLog=digest(root / (phase + ".log")), clientLog=digest(client),
                         totalMs=round((time.monotonic()-clock)*1000))
            entry["progress"] = saved_progress(home, phase)
            views = ["chest", "home"] + (["start", "workbench", "charcoal"] if phase == "play" else [])
            entry["screens"] = {name: digest(root / ("client-" + phase) / ("view-" + name + ".png")) for name in views}
            card["phases"][phase] = entry
            if phase == "play":
                manifest = snapshot(home, backup)
                card.update(backupFiles=len(manifest), backup=hashlib.sha256(json.dumps(manifest, sort_keys=True).encode()).hexdigest())
                (root / "backup-checks.json").write_text(json.dumps(manifest, indent=2)+"\n", "utf8")
            else:
                require(entry["position"] == card["phases"]["play"]["position"], "重开后的落点不符")
                require(inventory(backup) == manifest, "原停服备份出现变化")
            require(digest(jar) == card["program"], "程序发生变化")
            if phase == "restore":
                card["backpack"] = backpack(root, server_cp, root / "after")
                card["passed"] = True
            print("DAY_OK", phase, entry["clientLaunchToControlMs"], entry["activeMs"], flush=True)
        except Exception as error:
            card.update(failed=phase, failure=type(error).__name__)
            raise
        finally:
            (root / "report.json").write_text(json.dumps(card, ensure_ascii=False, indent=2) + "\n", "utf8")
    print("FIRST_DAY_OK", brand, card["backupFiles"], flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    source = cli.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    cli.add_argument("--slots", type=int, choices=(1, 2), default=2, help="两服对照用 2，单独核对满员用 1。始终只进一人")
    cli.add_argument("--files", type=Path, required=True)
    cli.add_argument("--accept-eula", action="store_true", required=True)
    trial(cli.parse_args())
