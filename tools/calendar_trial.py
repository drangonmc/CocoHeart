"""从空白 26.2 世界实际放置、重开并分别升级两个副本。仅使用锁定的测试输入。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile, ZipInfo

import candidate
import reference
import storage_trial

WORLD = "cocoheart_trial_calendar"
PACKAGE = "cn.hotcoco.cocoheart.verify."
# 两种 26.2 启动器必须列出相同内层和运行库。旧服原生方块引导还需要发行包带的 build-info。
DISTRIBUTION = "ffa8a3bc859e5d1b1c7c70560e6999f44780510c115046c78d17cf8a82930c08"
CONTENT = "5401ecb5c50eeef814ebca5634ea8d6082963447062afce74bcde650a487861f"
OLD_CACHE = "cdacdfb25898de5e4b4b0e5ddcc2722f77067e46605709c2d886c000ebb63ec5"
INNER = "c8c759f4a6df5dc560aba9ae518b771f516f73965083ed437ffd7be8ed50e6ce"
OBSERVED = re.compile(r"CALENDAR_OBSERVED (\S+) cells=(\d+) states=(\d+) slot6=(-?\d+) slot15=(-?\d+) extra=(\d+)")
DISK = re.compile(r"CALENDAR_DISK cells=(\d+) states=(\d+) stored=(\d+) marker=(\d+) others=(\d+) dataVersion=(\d+)")


def need(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def clone(source, target, expected):
    if target.exists():
        raise FileExistsError(target)
    shutil.copyfile(source, target)
    reference.check_file(target, expected)


def sources(args, root):
    for path, checksum in ((args.bundle, reference.BASE["migrationSource"]["sha256"]),
                           (args.legacy, DISTRIBUTION), (args.content, CONTENT), (args.cache, OLD_CACHE)):
        reference.check_file(path, checksum)
    paths = []
    with ZipFile(args.bundle) as archive, ZipFile(args.legacy) as release:
        need(archive.read("META-INF/versions.list") == release.read("META-INF/versions.list")
             and release.read("META-INF/versions.list").decode().split("\t")[0] == INNER
             and release.read("META-INF/build-info").startswith(b"lophine\t26.2\t")
             and release.read("META-INF/download-context").decode().split("\t")[0] == OLD_CACHE
             and sorted(archive.read("META-INF/libraries.list").splitlines())
             == sorted(release.read("META-INF/libraries.list").splitlines()), "旧服引导、内层或运行库不匹配")
        for group in ("versions", "libraries"):
            for row in archive.read("META-INF/" + group + ".list").decode().splitlines():
                signature, _, name = row.split("\t")
                file = root / "compile" / group / name
                need(file.resolve().is_relative_to(root / "compile"), "编译库路径不符")
                file.parent.mkdir(parents=True, exist_ok=True)
                with file.open("xb") as output:
                    output.write(archive.read("META-INF/" + group + "/" + name))
                reference.check_file(file, signature)
                paths.append(str(file))
    need(len(paths) == 112, "旧服程序与运行库数不符")
    return os.pathsep.join(paths)


def compile_probe(root, cp, version):
    dest = root / ("classes-" + version)
    src = reference.ROOT / "verification/calendar"
    files = [src / "CalendarProbe.java"]
    if version == reference.VERSION:
        files.append(src / "CalendarDisk.java")
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", cp, "-d", dest, *files],
                   timeout=90, check=True)
    plugin = root / ("calendar-probe-" + version + ".jar")
    with ZipFile(plugin, "x") as jar:
        jar.writestr(ZipInfo("plugin.yml"), f"name: CalendarProbe\nversion: '1'\napi-version: '{version}'\n"
                     f"main: {PACKAGE}CalendarProbe\nfolia-supported: true\n")
        for file in sorted(dest.rglob("CalendarProbe*.class")):
            jar.writestr(ZipInfo(file.relative_to(dest).as_posix()), file.read_bytes())
    return plugin


def disk(home, cp, label):
    source = home / WORLD / "dimensions/minecraft/overworld/region/r.0.0.mca"
    initial = sha(source)
    check = home.parent / ("disk-" + label)
    copy = check / "copied"
    copy.mkdir(parents=True)
    clone(source, copy / source.name, initial)
    jars = str(home.parent / ("classes-" + reference.VERSION)) + os.pathsep + cp
    run = subprocess.run(["java", "-XX:ActiveProcessorCount=4", "--enable-native-access=ALL-UNNAMED", "-cp", jars,
                          PACKAGE + "CalendarDisk"], cwd=check, capture_output=True, timeout=60, check=True)
    result, = DISK.findall(run.stdout.decode("utf8", errors="replace"))
    need(sha(source) == initial, "读盘期间原件发生变化")
    return dict(region=initial, values=list(map(int, result)))


def inventory(root):
    return {p.relative_to(root).as_posix(): (sha(p), p.stat().st_mtime_ns)
            for p in sorted(root.rglob("*")) if p.is_file() and p != root / "session.lock"}


def prepare(home, plugin, args, *, legacy):
    storage_trial.new_server(home, WORLD)
    with (home / "server.properties").open("a", encoding="ascii") as props:
        props.write("enforce-whitelist=true\n")
    plugins = home / "plugins"
    (plugins / "bStats").mkdir(parents=True)
    (plugins / "bStats/config.yml").write_text("enabled: false\n", "ascii")
    (home / "whitelist.json").write_text("[]\n", "ascii")
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  threads: 3\n", "ascii")
    clone(plugin, plugins / "calendar-check.jar", sha(plugin))
    if legacy:
        clone(args.cache, home / "cache/mojang_26.2.jar", OLD_CACHE)
        clone(args.content, plugins / "HotcocoBase-0.4.2-linux-x64.jar", CONTENT)


def session(home, label, phase, server, *, legacy, only_items):
    log = home.parent / (label + ".log")
    command = ["java", "-Xmx2350M", "-XX:ActiveProcessorCount=4", "-Dterminal.jline=false", "-Dterminal.ansi=false",
               "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Dprobe.phase=" + phase]
    if os.name == "nt":
        command.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    if legacy:
        command.append("-Dmorninggloryclip.enable.mixin=true")
    if only_items:
        command.append("-Dprobe.onlyItems=true")
    with log.open("xb") as output:
        proc = subprocess.Popen([*command, "-jar", server, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                stdout=output, stderr=subprocess.STDOUT)
        try:
            until = time.monotonic() + 160
            while proc.poll() is None and time.monotonic() < until:
                lines = log.read_text("utf8", errors="replace")
                if "Done (" in lines and ("CALENDAR_DONE " + phase in lines or "generated an exception" in lines
                                         or "Error occurred while enabling" in lines):
                    break
                time.sleep(.15)
            if proc.poll() is None:
                proc.communicate(b"stop\n", timeout=100)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=15)
    text = log.read_text("utf8", errors="replace")
    observed = OBSERVED.findall(text)
    if legacy:
        reference.check_file(home / "versions/26.2/lophine-26.2.jar", INNER)
    row = dict(code=proc.returncode, log=sha(log), ready="Done (" in text, saved="Saved all worlds" in text,
               local="Starting Minecraft server on 127.0.0.1:" in text, completed=text.count("CALENDAR_DONE " + phase),
               observations=[list(map(int, values[1:])) for values in observed if values[0] == phase],
               missing="Missing legacy " + ("item" if only_items else "block") + " definition hotcocodaily:calendar" in text,
               stopped="CocoHeart: legacy content check stopped" in text, errors=text.count(" ERROR]:"))
    print(label, row["code"], row["observations"], "blocked", row["stopped"], flush=True)
    return row


def valid(row, values):
    return (row["code"] == 0 and row["ready"] and row["saved"] and row["local"] and row["completed"] == 1
            and row["observations"] == [values])


def run(args):
    jar, manifest = candidate.verified_jar(args.candidate.resolve())
    root = Path(tempfile.mkdtemp(prefix="calendar-trial-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    cp = reference.classpath()
    old = compile_probe(root, sources(args, root), "26.2")
    new = compile_probe(root, cp, reference.VERSION)
    old_jar = root / "legacy.jar"
    clone(args.legacy, old_jar, DISTRIBUTION)
    info = dict(program=manifest["sha256"], legacy=DISTRIBUTION, innerLegacy=INNER, content=CONTENT,
                official=reference.FOLIA["sha256"], onlyItems=args.only_items, passed=False, targetAccepted=False,
                observationOnly=args.observe_loss, tests={}, disk={})
    tests = info["tests"]
    placed = 0 if args.only_items else 10
    intact, lost = [placed, placed, 7, 23, 0], [0, 0, 0, 23, 0]

    def start(home, label, action, server, legacy=False):
        entry = session(home, label, action, server, legacy=legacy, only_items=args.only_items)
        tests[label] = entry
        return entry

    original = root / "original"
    prepare(original, old, args, legacy=True)
    for label, action in (("create", "seed"), ("legacy", "read-old")):
        need(valid(start(original, label, action, old_jar, True), intact), "旧版未读回完整标记")
    source = original / WORLD
    before = inventory(source)
    info["files"] = len(before)
    info["disk"]["original"] = disk(original, cp, "original")
    need(info["disk"]["original"]["values"] == intact + [4903], "旧版原件内容不符")
    restore = root / "restore"
    prepare(restore, old, args, legacy=True)
    shutil.copytree(source, restore / WORLD)
    try:
        for name, program in (("official", reference.SERVER), ("candidate", jar)):
            home = root / name
            prepare(home, new, args, legacy=False)
            shutil.copytree(source, home / WORLD)
            initial = inventory(home / WORLD)
            need(initial == before, "复制不完整")
            outcome = start(home, name, "rewrite", program)
            if name == "candidate":
                outcome["unchanged"] = initial == inventory(home / WORLD)
            if name == "official" or args.observe_loss:
                need(valid(outcome, lost) and valid(start(home, name + "-again", "again", program), lost),
                     "未复现定义缺失后写成空白，请重新核对版本和日志")
                expected = lost + [5023]
            else:
                need(outcome["code"] == 70 and not outcome["ready"] and not outcome["saved"]
                     and outcome["missing"] and outcome["stopped"] and outcome["unchanged"]
                     and not outcome["completed"] and not outcome["observations"], "保护未在升级前阻断")
                diagnosis = subprocess.run(["java", "-Dstdout.encoding=UTF-8", "-jar", jar,
                                            "--diagnose", root / "candidate.log"], cwd=home, capture_output=True, timeout=30)
                text = diagnosis.stdout.decode("utf8", errors="replace")
                outcome["diagnosed"] = (diagnosis.returncode == 3 and "旧世界内容需要核对" in text
                                         and not any(s in text for s in (WORLD, "hotcocodaily", str(root), "127.0.0.1")))
                need(outcome["diagnosed"], "离线诊断没有正确分类或回显了私密信息")
                expected = intact + [4903]
            info["disk"][name] = disk(home, cp, name)
            need(info["disk"][name]["values"] == expected, "停服区域与游戏观察不符")
    finally:
        try:
            need(inventory(restore / WORLD) == before, "回退副本已变动")
            need(valid(start(restore, "rollback", "read-old", old_jar, True), intact), "回退读回失败")
            info["disk"]["rollback"] = disk(restore, cp, "rollback")
            need(info["disk"]["rollback"]["values"] == intact + [4903], "回退区块记录不完整")
        finally:
            info["sourceIntact"] = inventory(source) == before
            (root / "report.json").write_text(json.dumps(info, indent=2) + "\n", "utf8")
    need(info["sourceIntact"], "升级前副本发生了变化")
    info["passed"] = not args.observe_loss
    (root / "report.json").write_text(json.dumps(info, indent=2) + "\n", "utf8")
    print("CALENDAR_GUARDED" if info["passed"] else "CALENDAR_LOSS_OBSERVED", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("bundle", "legacy", "content", "cache", "candidate"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--only-items", action="store_true", help="只在木桶存七个日历，不放置日历方块")
    parser.add_argument("--observe-loss", action="store_true", help="仅用于旧候选反例，成功复现也不标为通过")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
