"""在独立 26.2 世界中，只把日历方块状态放入一个实体。核对迁移、落盘和旧版原件回退。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import calendar_trial as calendar
from calendar_trial import clone, need, sha
import candidate
import reference

CASES = ("display", "cart", "ender", "falling", "plain")
LOCATION = "dimensions/minecraft/overworld/entities/r.0.0.mca"


def compile_probe(work, cp, old):
    out = work / ("old-classes" if old else "new-classes")
    folder = reference.ROOT / "verification/calendar"
    files = [folder / "DisplayProbe.java"]
    if not old:
        files.append(folder / "DisplayDisk.java")
    subprocess.run(["javac", "-proc:none", "--release", "25", "-encoding", "utf8",
                    "-d", out, "-cp", cp, *files], check=True, timeout=90)
    jar = work / (out.name + ".jar")
    with ZipFile(jar, "x") as bundle:
        version = "26.2" if old else "26.3"
        bundle.writestr(ZipInfo("plugin.yml"), "name: DisplayTrial\nversion: '1'\n"
                        f"main: {calendar.PACKAGE}DisplayProbe\napi-version: '{version}'\nfolia-supported: true\n")
        for cls in sorted(out.rglob("DisplayProbe*.class")):
            bundle.writestr(ZipInfo(cls.relative_to(out).as_posix()), cls.read_bytes())
    return jar


def disk(home, cp, label):
    file = home / calendar.WORLD / LOCATION
    digest = sha(file)
    work = home.parent / ("snapshot-" + label)
    (work / "copy").mkdir(parents=True)
    clone(file, work / "copy" / file.name, digest)
    cmd = ["java", "-Xmx512M", "-XX:ActiveProcessorCount=3", "--enable-native-access=ALL-UNNAMED",
           "-cp", cp, calendar.PACKAGE + "DisplayDisk"]
    result = subprocess.run(cmd, cwd=work, capture_output=True, timeout=60, check=True)
    output = result.stdout.decode("utf8", errors="replace")
    stored = sorted(re.findall(r"DISPLAY_FILE (\d+) ([a-z]+) (\w+) ([a-f0-9-]{36})", output))
    need([r[0] for r in stored] == list("0123") and len(set(r[3] for r in stored)) == 4, "实体数或身份不符")
    version, = re.findall(r"DISPLAY_VERSION (\d+)", output)
    need(sha(file) == digest, "原文件变化")
    return dict(region=digest, version=int(version), values=[r[1] for r in stored], formats=[r[2] for r in stored],
                identity=hashlib.sha256("".join(r[3] for r in stored).encode()).hexdigest())


def exercise(parent, args, kind, programs, probes, cp):
    root = parent / kind
    root.mkdir()
    wanted = ["calendar" if name == kind else "log" for name in CASES[:-1]]
    info = dict(initial=wanted, passed=False, runs={})

    def record():
        (root / "report.json").write_text(json.dumps(info, indent=2) + "\n", "utf8")

    def prepare(name, old=False):
        home = root / name
        calendar.prepare(home, probes[old], args, legacy=old)
        (home / "display-kind.trial").write_text(kind, "ascii")
        return home

    def start(home, label, phase, program):
        row = calendar.session(home, label, phase, programs[program], legacy=program == "old", only_items=False)
        log = (root / (label + ".log")).read_text("utf8", errors="replace")
        row.pop("observations")
        row["seen"] = [match.split() for match in re.findall(r"DISPLAY_STATE " + phase + r" ([a-z]+ [a-z]+ [a-z]+ [a-z]+)", log)]
        info["runs"][label] = row
        record()
        print("DISPLAY", kind, label, row["code"], row["seen"], flush=True)
        return row

    def valid(row, expected):
        need(row["code"] == 0 and row["ready"] and row["local"] and row["completed"] == 1
             and row["saved"] and row["seen"] == [expected], "旧存档或迁移对照不符")

    original = prepare("origin", True)
    valid(start(original, "seed", "seed", "old"), wanted)
    valid(start(original, "legacy", "read-old", "old"), wanted)
    source = original / calendar.WORLD
    before = calendar.inventory(source)
    info["files"] = len(before)
    baseline = info["original"] = disk(original, cp, "legacy")
    need(baseline["values"] == wanted and baseline["version"] == 4903, "旧版实体盘点不符")
    restore = prepare("restore", True)
    shutil.copytree(source, restore / calendar.WORLD)
    try:
        for name in ("official", "candidate"):
            home = prepare(name)
            world = home / calendar.WORLD
            shutil.copytree(source, world)
            need(calendar.inventory(world) == before, "复制不完整")
            row = start(home, name, "rewrite", name)
            row["unchanged"] = calendar.inventory(world) == before
            row["disk"] = disk(home, cp, name)
            need(row["disk"]["identity"] == baseline["identity"], "原实体被替换或消失")
            if kind == "plain":
                valid(row, wanted)
                need(row["disk"]["values"] == wanted, "普通方块状态丢失")
            elif name == "official" or args.observe:
                # 矿车未保存自定义显示字段时，游戏显示默认空气方块。两项各自核对。
                expected = {"display": ("air", "air"), "cart": ("air", "empty"),
                            "ender": ("empty", "empty"), "falling": ("sand", "sand")}
                live, stored = expected[kind]
                visible = [live if n == kind else "log" for n in CASES[:-1]]
                saved = [stored if n == kind else "log" for n in CASES[:-1]]
                need(row["code"] == 0 and row["ready"] and row["saved"] and row["local"]
                     and row["completed"] == 1 and row["seen"] == [visible] and row["disk"]["values"] == saved,
                     "未复现实体方块状态丢失，保留记录复核")
            else:
                need(row["code"] == 70 and row["stopped"] and row["missing"] and row["unchanged"]
                     and not row["ready"] and not row["completed"] and not row["saved"] and not row["seen"]
                     and row["disk"] == baseline, "缺失定义未在改档前拦截")
            record()
    finally:
        try:
            need(calendar.inventory(restore / calendar.WORLD) == before, "回退副本已变动")
            valid(start(restore, "rollback", "read-old", "old"), wanted)
            saved = info["restored"] = disk(restore, cp, "rollback")
            need(saved["values"] == wanted and saved["identity"] == baseline["identity"], "回退实体或状态变化")
        finally:
            info["sourceIntact"] = calendar.inventory(source) == before
            record()
    need(info["sourceIntact"], "原件变化")
    info["passed"] = not args.observe
    record()
    return info


def run(args):
    jar, meta = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="display-legacy-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    old_cp = calendar.sources(args, root)
    cp = reference.classpath()
    probes = {True: compile_probe(root, old_cp, True), False: compile_probe(root, cp, False)}
    legacy = root / "lophine.jar"
    clone(args.legacy, legacy, calendar.DISTRIBUTION)
    programs = dict(old=legacy, official=reference.SERVER, candidate=jar)
    result = dict(program=meta["sha256"], old=calendar.DISTRIBUTION, oldInner=calendar.INNER,
                  content=calendar.CONTENT, official=sha(reference.SERVER), cases={}, observation=args.observe,
                  passed=False, targetAccepted=False)
    cases = args.case or CASES
    for kind in cases:
        result["cases"][kind] = exercise(root, args, kind, programs, probes, str(root / "new-classes") + os.pathsep + cp)
        result["passed"] = not args.observe and len(result["cases"]) == len(cases)
        (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("DISPLAY_OBSERVED" if args.observe else "DISPLAY_CHECKED", len(cases), flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ("bundle", "legacy", "cache", "content", "candidate"):
        cli.add_argument("--" + key, type=Path, required=True)
    cli.add_argument("--accept-eula", action="store_true", required=True)
    cli.add_argument("--case", choices=CASES, action="append")
    cli.add_argument("--observe", action="store_true", help="仅复现旧版缺项后写回，不计作修复通过")
    run(cli.parse_args())
