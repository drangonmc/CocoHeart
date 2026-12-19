"""从已停服的四地试验中复制四个区域文件，在新目录核对八套燃料和产物。"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

import base_reference
import longrun
import longrun_report as report
import reference


def copy_regions(root, target):
    report.directory(root)
    card = report.metadata(root / "report.json")
    phases = card.get("phases")
    report.require(isinstance(phases, dict) and list(phases) in (["build", "refill"], ["build", "refill", "verify"]),
                   "只支持已完成补料或复核的四地试验")
    phase = next(reversed(phases))
    log = root / (phase + ".log")
    report.require(report.digest(log) == phases[phase]["log"], "最后一场日志与汇总不符")
    if card.get("server") == "Mojang":
        name = base_reference.NAME
        report.require(card["program"] == reference.BASE["mojang"]["serverSha256"], "原版程序不符")
        text = log.read_text("utf8", errors="replace")
        report.require("Stopping server" in text and "Saving worlds" in text, "没有确认停服")
    elif "players" in card and card.get("reader") == "buffered":
        name = longrun.WORLD
        last = phases[phase]
        token = last.get("run", "")
        report.require(isinstance(token, str) and report.RUN.fullmatch(token), "没有结束的运行编号")
        for folder in (root / "test", root / "test/observations"):
            report.directory(folder)
        summary = report.analyze(root / "test/observations" / token)
        report.require(summary["intact"] and summary["program"] == card["program"] and summary["mode"] == "fixture",
                       "未确认本场停止和完整保存")
    else:
        raise ValueError("只读本工具新建的四地演练")
    location = root
    for part in ("test", name, "dimensions", "minecraft", "overworld", "region"):
        location /= part
        report.directory(location)
    target.mkdir()
    files = {}
    for index in (3, 6, 9, 12):
        source = location / f"r.{index}.3.mca"
        copy = target / source.name
        before = report.digest(source)
        shutil.copyfile(source, copy)
        report.require(report.digest(copy) == before == report.digest(source), "复制的区块内容发生变化")
        files[source.name] = before
    return dict(program=card["program"], plan=card["plan"], phase=phase, regions=files)


def inspect(root):
    out = Path(tempfile.mkdtemp(prefix="four-furnaces-", dir=reference.WORK)).resolve()
    print(out, flush=True)
    proof = copy_regions(root, out / "copied")
    cp = reference.classpath()
    subprocess.run(["javac", "-proc:none", "--release", "25", "-encoding", "utf8", "-cp", cp, "-d", out,
                    reference.ROOT / "verification/bases/BaseDiskCheck.java"], check=True, timeout=60)
    process = subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-XX:ActiveProcessorCount=4",
                              "-cp", str(out) + os.pathsep + cp, "cn.hotcoco.cocoheart.verify.BaseDiskCheck"],
                             cwd=out, stdout=subprocess.PIPE, text=True, encoding="utf8", errors="replace",
                             check=True, timeout=60)
    keys = ("site", "lane", "burnDuration", "remaining", "cooking", "cactus", "greenDye")
    rows = [dict(zip(keys, map(int, s.split()[1:]), strict=True)) for s in process.stdout.splitlines()
            if re.fullmatch(r"BASE_DISK( \d+){7}", s)]
    report.require([(i["site"], i["lane"]) for i in rows] == [(i, j) for i in range(4) for j in range(2)],
                   "未确认八条独立线路")
    proof.update(furnaces=rows, complete=all(r["greenDye"] == 2 and r["cactus"] == 0 for r in rows))
    longrun.create_json(out / "disk.json", proof)
    for row in rows:
        print(f"基地 {row['site']+1} · 线路 {row['lane']+1} · 剩余燃烧 {row['remaining']} 刻 · "
              f"炉内仙人掌 {row['cactus']} 株 · 桶内绿染料 {row['greenDye']} 份")
    return proof


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="已停服的试验目录，其中含 report.json")
    args = parser.parse_args()
    raise SystemExit(0 if inspect(args.root.absolute())["complete"] else 3)
