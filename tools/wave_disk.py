"""在临时副本中解码四地演练的玩家档、上一份备份与双向漏斗，不启动游戏。"""
import contextlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

from base_actors import roster
import longrun
import longrun_report as report
from longrun_report import digest, require
from trial_protocol import profile
import wave_evidence

CHECKER = "CocoHeartWaveCheck-1.0.0.jar"
MAIN = "cn.hotcoco.cocoheart.verify.WaveDiskCheck"


def copy_verified(source, dest, expected):
    require(report.HASH.fullmatch(expected) and digest(source) == expected, "试验文件缺失或与指纹不符")
    shutil.copyfile(source, dest)
    require(digest(dest) == expected, "临时副本校验不符")


def child(home, category, name):
    parts = name.split("/")
    require(all(part not in ("", ".", "..") and re.fullmatch(r"[A-Za-z0-9_.+-]+", part) for part in parts)
            and name.endswith(".jar"), "运行库文件名不符")
    parent = home / category
    report.directory(parent)
    for piece in parts[:-1]:
        parent /= piece
        report.directory(parent)
    return parent / parts[-1]


def runtime(kit, home, work, spec):
    """按已经复核的启动包清单复制，避免加载存档目录旁边的无关文件。"""
    with ZipFile(kit / longrun.CORE) as archive:
        server, version, name = archive.read("META-INF/versions.list").decode().strip().split("\t")
        rows = archive.read("META-INF/libraries.list").decode().splitlines()
    require(server == spec["server"] and version == "26.3" and len(rows) == 105, "内层程序或运行库数量不符")
    files = [(kit / CHECKER, spec["checker"]), (child(home, "versions", name), server)]
    for row in rows:
        expected, _, name = row.split("\t")
        files.append((child(home, "libraries", name), expected))
    require(len({source for source, _ in files}) == len(files), "运行库清单重复")
    jars = work / "runtime"
    jars.mkdir()
    elements = []
    for i, (source, expected) in enumerate(files):
        # 使用短相对路径，兼容 Windows 的命令行长度及中文目录。
        target = jars / f"{i}.jar"
        copy_verified(source, target, expected)
        elements.append(str(Path("..") / "runtime" / target.name))
    return os.pathsep.join(elements)


def copy_inputs(home, copy, count):
    world = home / longrun.WORLD
    report.directory(world)
    players = world / "players/data"
    region = world / "dimensions/minecraft/overworld/region"
    for path in ("players", "players/data", "dimensions", "dimensions/minecraft",
                 "dimensions/minecraft/overworld", "dimensions/minecraft/overworld/region"):
        report.directory(world / path)
    copy.mkdir()
    (copy / "region").mkdir()
    (copy / "players").mkdir()
    names = {str(profile(name)) + suffix for name in roster(count) for suffix in (".dat", ".dat_old")}
    require({p.name for p in players.iterdir() if p.suffix in (".dat", ".dat_old")} == names,
            "主档或上一份备份与试验角色名单不符")
    for name in sorted(names):
        src = players / name
        copy_verified(src, copy / "players" / name, digest(src))
    for index in (3, 6, 9, 12):
        src = region / f"r.{index}.3.mca"
        copy_verified(src, copy / "region" / src.name, digest(src))


def check(copy, cp, size):
    proc = subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-XX:ActiveProcessorCount=3",
                           "-Xmx512M", "-cp", cp, MAIN, str(size)], cwd=copy, capture_output=True, timeout=120)
    matches = re.findall(rb"(?m)^WAVE_DISK_OK (\d+) (\d+)\r?$", proc.stdout)
    require(proc.returncode == 0 and len(matches) == 1, "无法确认玩家归属、格位或漏斗库存，请封存本场")
    files, stored = map(int, matches[0])
    require(files == size and 0 <= stored <= files, "玩家盘点数与试验名单不符")
    return dict(mainFiles=size, returnedInMain=size, backups=size, storedInBackup=stored,
                returnedInBackup=size-stored, hoppers=8, left=[5, 6, 7, 8], right=[0, 0, 0, 0])


def inspect(kit, root, *, as_json=False):
    import waves
    # 只认已经正常结束、由同一套工具核实过的两场。任何一项失败都不继续读盘。
    with contextlib.redirect_stdout(io.StringIO()):
        waves.review(kit, root)
    card = report.metadata(root / "report.json")
    spec = waves.verify(kit)
    require(waves.same(card.get("spec"), spec), "试验版本已变化")
    count = card["plan"]["players"]
    results = dict(program=spec["program"], server=spec["server"], checker=spec["checker"],
                   report=digest(root / "report.json"), libraries=105, sessions={}, targetAccepted=False)
    with tempfile.TemporaryDirectory(prefix="coco-wave-check-") as directory:
        work = Path(directory).resolve()
        cp = runtime(kit, root / "load", work, spec)
        for mode in ("load", "read"):
            home = root / mode
            copy = work / mode
            copy_inputs(home, copy, count)
            checked = check(copy, cp, count)
            saved = card["sessions"][mode]
            require(saved["save"] == wave_evidence.world_hash(home, count), "核对期间存档有变化")
            results["sessions"][mode] = dict(checked, run=saved["run"], world=saved["save"]["sha256"])
    require(digest(root / "report.json") == results["report"], "核对期间记录有变化")
    if as_json:
        print(json.dumps(results, indent=2))
    else:
        for mode, row in results["sessions"].items():
            print("主场" if mode == "load" else "副本", f"· {count} 份主档均已取回，上一份备份中"
                  f" {row['storedInBackup']} 份尚在末影箱，{row['returnedInBackup']} 份已取回。"
                  "四地左漏斗各有 5、6、7、8 颗钻石，右漏斗全空。")
        print("核对的是不同保存时刻。请勿合并两份物品，勿单独覆盖玩家主档。")
    return results
