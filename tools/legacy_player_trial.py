"""由旧版原生玩家存储器落盘，分开复测背包、末影箱、普通旧档重登和完整回退。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
from zipfile import ZipFile, ZipInfo

import calendar_trial as calendar
from calendar_trial import clone, need, sha
import candidate
import item_trial
import legacy_trial
import plugin_trial
import reference
import storage_trial

WORLD = "cocoheart_trial_legacy_player"
PLAYERS = {"CocoSatchel": (7, 19), "CocoLocker": (11, 13), "CocoPlain": (17, 23)}
POCKETS = {"CocoPouch": (1, 23), "CocoShell": (1, 23), "CocoLeft": (17, 23),
           "CocoDeep": (17, 1), "CocoPlain": (17, 23)}
DIRECT = {"inventory": "CocoSatchel", "ender": "CocoLocker"}
PACKED = {"bundle": "CocoPouch", "shulker": "CocoShell", "offhand": "CocoLeft", "nested": "CocoDeep"}


def compile_plugin(root, cp, old):
    main = "LegacyPlayerProbe" if old else "PlayerReturnProbe"
    version = "26.2" if old else reference.VERSION
    dest = root / (main + "-classes")
    src = reference.ROOT / "verification/calendar" / (main + ".java")
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d", dest, src],
                   timeout=60, check=True)
    result = root / (main + ".jar")
    with ZipFile(result, "x") as archive:
        archive.writestr(ZipInfo("plugin.yml"), f"name: {main}\nversion: '1'\napi-version: '{version}'\n"
                         f"main: {calendar.PACKAGE}{main}\nfolia-supported: true\n")
        for entry in sorted(dest.rglob("*.class")):
            archive.writestr(ZipInfo(entry.relative_to(dest).as_posix()), entry.read_bytes())
    return result


def prepare(home, args, plugin, old):
    storage_trial.new_server(home, WORLD)
    plugins = home / "plugins"
    (plugins / "bStats").mkdir(parents=True)
    (plugins / "bStats/config.yml").write_text("enabled: false\n", "ascii")
    clone(plugin, plugins / plugin.name, sha(plugin))
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  threads: 3\n", "ascii")
    whitelist = [] if old else [{"name": "CocoPlain", "uuid": str(item_trial.profile("CocoPlain"))}]
    (home / "whitelist.json").write_text(json.dumps(whitelist), "ascii")
    if old:
        clone(args.cache, home / "cache" / "mojang_26.2.jar", calendar.OLD_CACHE)
        clone(args.content, plugins / "HotcocoBase-0.4.2-linux-x64.jar", calendar.CONTENT)


def files(home):
    return home / WORLD / "players/data"


def player(home, who):
    return files(home) / (str(item_trial.profile(who)) + ".dat")


def run_game(home, server, old, label, operation, actors):
    log = home.parent / (label + ".log")
    cmd = ["java", "-Xmx2200M", "-XX:ActiveProcessorCount=4", "-Dterminal.jline=false", "-Dterminal.ansi=false",
           "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-DplayerCheck.phase=" + operation]
    if actors == POCKETS:
        cmd.append("-DplayerCheck.pockets=true")
    if old:
        cmd.append("-Dmorninggloryclip.enable.mixin=true")
    if os.name == "nt":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("xb") as out:
        process = subprocess.Popen([*cmd, "-jar", server, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                   stdout=out, stderr=subprocess.STDOUT)
        try:
            end = time.monotonic() + 150
            while process.poll() is None and time.monotonic() < end:
                raw = log.read_text("utf8", errors="replace")
                if "Done (" in raw and (not old or "OLD_PLAYERS_DONE " in raw or "generated an exception" in raw
                                        or "Error occurred while enabling" in raw):
                    break
                time.sleep(.2)
            if process.poll() is None:
                process.communicate(b"stop\n", timeout=100)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait(timeout=20)
    text = log.read_text("utf8", errors="replace")
    if old:
        reference.check_file(home / "versions/26.2/lophine-26.2.jar", calendar.INNER)
    outcome = dict(exitCode=process.returncode, log=sha(log), started="Done (" in text, saved="Saved all worlds" in text,
                   loopback="Starting Minecraft server on 127.0.0.1:" in text, errors=text.count(" ERROR]:"),
                   stopped="CocoHeart: legacy content check stopped" in text,
                   missing="Missing legacy item definition hotcocodaily:calendar" in text,
                   reports=text.count("OLD_PLAYER "))
    print(label, outcome["exitCode"], outcome["started"], outcome["saved"], outcome["reports"], outcome["missing"], flush=True)
    if old:
        need(outcome["exitCode"] == outcome["errors"] == 0 and outcome["loopback"] and outcome["saved"]
             and outcome["started"] and outcome["reports"] == len(actors) and text.count("OLD_PLAYERS_DONE " + operation) == 1,
             "旧版未能证明全部玩家的背包和末影箱均完整")
        for name, (pack, box) in actors.items():
            hand = 1 if name == "CocoLeft" else 0
            need(text.count(f"OLD_PLAYER {name} pack={pack} box={box} offhand={hand}") == 1 and player(home, name).is_file(),
                 "旧版玩家回执或磁盘文件缺失")
    return outcome


def restore_copy(source, target, exclude, actors=PLAYERS):
    skipped = {str(item_trial.profile(name)) + ext for name in exclude for ext in (".dat", ".dat_old")}

    def ignore(path, names):
        return skipped.intersection(names) if Path(path) == files(source) else set()

    shutil.copytree(source / WORLD, target / WORLD, ignore=ignore)
    expected = {str(item_trial.profile(n)) for n in actors if n not in exclude}
    need({f.stem for f in files(target).glob("*.dat")} == expected, "独立副本玩家名单不符")
    need(all(sha(player(source, n)) == sha(player(target, n)) for n in actors if n not in exclude), "未保留磁盘原件")


def exercise(args):
    jar, manifest = candidate.verified_jar(args.candidate.resolve())
    root = Path(tempfile.mkdtemp(prefix="legacy-players-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    cp = calendar.sources(args, root)
    old, new = compile_plugin(root, cp, True), compile_plugin(root, reference.classpath(), False)
    old_jar = root / "legacy.jar"
    clone(args.legacy, old_jar, calendar.DISTRIBUTION)
    actors, groups = (POCKETS, PACKED) if args.pockets else (PLAYERS, DIRECT)
    record = dict(program=manifest["sha256"], legacy=sha(old_jar), innerLegacy=calendar.INNER, content=calendar.CONTENT,
                  actors=list(actors.values()), pockets=args.pockets, oldConnections=0, targetAccepted=False, passed=False, stages={})
    seed = root / "seed"
    prepare(seed, args, old, True)
    for phase in ("create", "read"):
        record["stages"][phase] = run_game(seed, old_jar, True, "old-" + phase, phase, actors)
    before = calendar.inventory(seed / WORLD)
    record["players"] = [sha(player(seed, who)) for who in actors]
    rollback = root / "rollback"
    prepare(rollback, args, old, True)
    restore_copy(seed, rollback, set(), actors)
    try:
        for label, keep in groups.items():
            copy = root / label
            prepare(copy, args, new, False)
            restore_copy(seed, copy, set(actors) - {keep, "CocoPlain"}, actors)
            initial = calendar.inventory(copy / WORLD)
            result = run_game(copy, jar, False, label, "refuse", actors)
            record["stages"][label] = result
            result.update(unchanged=calendar.inventory(copy / WORLD) == initial, checkedFiles=len(initial),
                          player=sha(player(copy, keep)))
            need(result["exitCode"] == 70 and result["stopped"] and result["missing"]
                 and not result["started"] and not result["saved"] and result["unchanged"],
                 "未在升级前完整保留含旧日历的玩家档")
        normal = root / "plain"
        prepare(normal, args, new, False)
        restore_copy(seed, normal, set(groups.values()), actors)
        for label in ("join", "again"):
            def observe(log, proc, port):
                return legacy_trial.observe(log, proc, port, actors=["CocoPlain"], ready="RETURN_READY",
                                            done="RETURN_OK pack=17 box=23", confirmations=1)
            options = ["-DplayerCheck.pockets=true"] if args.pockets else []
            _, text, _ = plugin_trial.session(normal, jar, "CocoHeart", label, options, observe, set())
            need(text.count("RETURN_OK pack=17 box=23") == 1 and text.count("logged in with entity id") == 1
                 and "keepalive timeout" not in text, "普通玩家实际读回不符")
            record["stages"][label] = dict(log=sha(root / (label + ".log")), players=1, inventory=[7, 17],
                                           ender=[17, 23], saved="Saved all worlds" in text, player=sha(player(normal, "CocoPlain")))
            print(label, "PLAYER_INVENTORY_OK", flush=True)
    finally:
        try:
            need(calendar.inventory(rollback / WORLD) == before, "回退副本已变化")
            record["stages"]["rollback"] = run_game(rollback, old_jar, True, "rollback", "read", actors)
            record["restored"] = [sha(player(rollback, who)) for who in actors]
            need(record["restored"] == record["players"], "回退读取改写了旧版玩家档")
        finally:
            record["sourceIntact"] = before == calendar.inventory(seed / WORLD)
            (root / "report.json").write_text(json.dumps(record, indent=2) + "\n", "utf8")
    need(record["sourceIntact"], "原始样本已变化")
    record["passed"] = True
    (root / "report.json").write_text(json.dumps(record, indent=2) + "\n", "utf8")
    print("LEGACY_PLAYER_OK", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("bundle", "legacy", "content", "cache", "candidate"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    parser.add_argument("--pockets", action="store_true", help="分别验证收纳袋、潜影盒、副手和末影箱中的嵌套物品")
    exercise(parser.parse_args())
