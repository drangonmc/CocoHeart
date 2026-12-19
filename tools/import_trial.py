"""只对刚刚创建的白名单测试世界重建旧的分目录布局，核对插件额外文件和重开。"""
import argparse
import json
import re
from pathlib import Path
import shutil
import subprocess
import tempfile
import time

import legacy_trial
import player_trial
import reference
import region_trial
import storage_trial
import world_trial


NAME = "cocoheart_trial_import"
DIMENSIONS = (("nether", "the_nether", "DIM-1"), ("the_end", "the_end", "DIM1"))
EXTRA = ("地图插件/位置备份.yml", "data/vendor/shops.bin", "extra.dat", "uid.dat.extra")


def boot(server, home, label):
    out = home.parent / (label + ".log")
    player_trial.configure_port(home)
    flags = ["-Xmx1800M", "-XX:ActiveProcessorCount=3", "-Dterminal.jline=false", "-Dterminal.ansi=false",
             "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true",
             "-Dpaper.disableMigrationDelay=true", "-Dcocoheart.offline=true"]
    if label != "refusal":
        flags.append("-Dcocoheart.importTrial=" + label)
    with out.open("wb") as sink:
        proc = subprocess.Popen(["java", *flags, "-jar", server, "--nogui"], cwd=home,
                                stdin=subprocess.PIPE, stdout=sink, stderr=subprocess.STDOUT)
        try:
            end = time.monotonic() + 115
            while proc.poll() is None and time.monotonic() < end:
                current = out.read_text("utf8", errors="replace")
                if ("Done (" in current and (label == "refusal" or current.count("IMPORT_BARREL ") >= 2)
                        or "generated an exception" in current):
                    proc.communicate(b"stop\n", timeout=90)
                    break
                time.sleep(.25)
            if proc.poll() is None:
                raise TimeoutError(label)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    text = out.read_text("utf8", errors="replace")
    barrels = sorted(re.findall(r"IMPORT_BARREL (NETHER|THE_END) (\d+) (\d+)", text))
    if label != "refusal" and barrels != [("NETHER", "2", "17"), ("THE_END", "21", "29")]:
        raise ValueError(f"缺少两个维度的实际木桶读回 {out}")
    return dict(ready="Done (" in text, code=proc.returncode, saved="Saved all worlds" in text, barrels=barrels,
                imports=text.count("Starting legacy CraftBukkit import"), finished=text.count("Completed legacy CraftBukkit import"),
                refused=("CocoHeart: legacy import" in text or "CocoHeart: legacy content check stopped" in text),
                errors=storage_trial.has_errors(text),
                log=legacy_trial.sha(out))


def seed(home, server):
    world_trial.prepare(home, "import")
    seed_run = boot(server, home, "seed")
    if not seed_run["ready"] or not seed_run["saved"] or seed_run["code"] or seed_run["errors"]:
        raise ValueError("空白世界起步失败")
    return seed_run


def split(home):
    old = {}
    for suffix, dimension, legacy in DIMENSIONS:
        source = home / NAME / "dimensions/minecraft" / dimension
        separate = home / (NAME + "_" + suffix)
        if not source.is_dir() or not source.resolve().is_relative_to(home.resolve()) or separate.exists():
            raise ValueError("缺少本次临时维度")
        separate.mkdir()
        source.rename(separate / legacy)
        shutil.copyfile(home / NAME / "level.dat", separate / "level.dat")
        files = {}
        for name in [*EXTRA, legacy + "/extra-plugin/known.bin"]:
            path = separate / name
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as out:
                out.write(("COCO-MIGRATION-" + suffix + "/" + name).encode("utf8"))
            files[name] = legacy_trial.sha(path)
        old[suffix] = files
    return old


def retained(home, old):
    results = {}
    for suffix, dimension, legacy in DIMENSIONS:
        shelves = sorted(home.glob(NAME + "_" + suffix + ".cocoheart-archive-*"))
        found = 0
        if len(shelves) == 1:
            for name, digest in old[suffix].items():
                path = shelves[0] / "original" / name
                if path.is_file() and legacy_trial.sha(path) == digest:
                    found += 1
        target = home / NAME / "dimensions/minecraft" / dimension
        results[suffix] = dict(archives=len(shelves), extras=found, active=target.is_dir(),
                               previous=(home / (NAME + "_" + suffix)).exists())
    return results


def snapshot(folder):
    return {path.relative_to(folder).as_posix(): legacy_trial.sha(path) for path in folder.rglob("*")
            if path.is_file() and path != folder / "session.lock"}


def verify_originals(home, before):
    for suffix, expected in before.items():
        archived, = home.glob(NAME + "_" + suffix + ".cocoheart-archive-*")
        if snapshot(archived / "original") != expected:
            raise ValueError("归档原件与迁移前文件不同")


def refusal(root, home, server, case):
    trial = root / case / "test"
    shutil.copytree(home, trial)
    separate = trial / (NAME + "_nether")
    target = trial / NAME / "dimensions/minecraft/the_nether"
    if case == "conflict":
        target.mkdir(parents=True)
        (target / "must-not-change.dat").write_bytes(b"current")
    else:
        (separate / ".cocoheart-importing").write_text("earlier-copy", "utf8")
    before = snapshot(separate)
    state = boot(server, trial, "refusal")
    if (state["code"] != 70 or state["ready"] or state["saved"] or state["finished"]
            or not state["refused"] or snapshot(separate) != before
            or (case == "conflict" and (target / "must-not-change.dat").read_bytes() != b"current")):
        raise ValueError("未安全拦截 " + case)
    print("REFUSED", case, state["code"], flush=True)
    return state


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="import-layout-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    reference.compile_checks()
    home = root / "test"
    result = dict(program=legacy_trial.sha(jar), brand=brand, seed=seed(home, jar))
    old = split(home)
    before = {suffix: snapshot(home / (NAME + "_" + suffix)) for suffix in old}
    result["sourceFiles"] = {key: len(files) for key, files in before.items()}
    if args.refusals:
        if brand != "CocoHeart":
            raise ValueError("拒绝试验仅用于新候选")
        result["refusals"] = {case: refusal(root, home, jar, case) for case in ("conflict", "interrupted")}
    result["migrate"] = boot(jar, home, "migrate")
    result["first"] = retained(home, old)
    print("MIGRATE", result["migrate"], result["first"], flush=True)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    row = result["migrate"]
    if not row["ready"] or not row["saved"] or row["errors"] or row["code"] or row["finished"] != 2:
        raise ValueError("未完成两个独立维度的迁移及保存")
    if not all(v == dict(archives=1, extras=5, active=True, previous=False) for v in result["first"].values()):
        raise ValueError("旧世界的附加文件未完整保留")
    verify_originals(home, before)
    result["again"] = boot(jar, home, "again")
    result["second"] = retained(home, old)
    row = result["again"]
    if (not row["ready"] or not row["saved"] or row["errors"] or row["code"]
            or row["imports"] or result["second"] != result["first"]):
        raise ValueError("再次开服重复导入或修改了保留文件")
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    verify_originals(home, before)
    print("IMPORT_OK dimensions=2 extras=10 noRepeat=true", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--refusals", action="store_true", help="另在独立副本演练目录冲突和已有中断记录")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
