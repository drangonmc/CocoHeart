"""在新临时目录用锁定的官方 Folia 对照四地演练。禁止复用参与者档案或改交付包。"""
import argparse
import json
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

import base_drill
import base_plan
import longrun
import longrun_report as report
import reference


def adapt_launcher(raw, *, official, limit):
    """只改临时试验启动脚本。两种核心各自要求原有的精确结束标志。"""
    pairs = [(b'"max-players": "200"', f'"max-players": "{limit}"'.encode("ascii"))]
    if official:
        pairs.extend([
            (f'CORE = "{longrun.CORE}"'.encode("ascii"), f'CORE = "{reference.SERVER.name}"'.encode("ascii")),
            (b'elif message == b"Saved all worlds":', b'elif message == b"[RegionShutdownThread] Saved all worlds":'),
        ])
    for before, after in pairs:
        report.require(raw.count(before) == 1, "需要复核新启动器的程序名、人数设置或停服标志")
        raw = raw.replace(before, after)
    return raw


def build(source, folder, *, official=True, limit=200):
    spec = base_drill.verify(source)
    record = longrun.check_files(source)
    reference.check_inputs()
    report.require(spec["plan"] == base_plan.signature(batch_fuel=True) and spec["program"] != reference.FOLIA["sha256"],
                   "需要当前分批供燃料的候选试验包")
    folder.mkdir()
    # 两种程序保留原始文件名、字节和内层指纹。只有临时启动器对照采用上面的差异。
    for listing in ("SHA256SUMS", "BASES-SHA256SUMS"):
        names = []
        for line in (source / listing).read_text("ascii").splitlines():
            _, name = line.split("  ", 1)
            target = folder / name
            if official and name == longrun.CORE:
                target = folder / reference.SERVER.name
                shutil.copyfile(reference.SERVER, target)
                reference.check_file(target, reference.FOLIA["sha256"])
            elif official and name == "kit.json":
                longrun.create_json(target, dict(record, program=reference.FOLIA["sha256"],
                                                 server=reference.FOLIA["serverSha256"]))
            elif official and name == "drill.json":
                longrun.create_json(target, dict(spec, program=reference.FOLIA["sha256"]))
            elif name == "longrun.py":
                raw = adapt_launcher((source / name).read_bytes(), official=official, limit=limit)
                target.write_bytes(raw)
            elif name != "SHA256SUMS":
                shutil.copyfile(source / name, target)
                report.require(report.digest(target) == report.digest(source / name), "对照文件不一致")
            names.append(target.name)
        values = "".join(f"{report.digest(folder / n)}  {n}\n" for n in sorted(names))
        (folder / listing).write_text(values, encoding="ascii", newline="\n")
    return spec


def run(args):
    root = Path(tempfile.mkdtemp(prefix="official-bases-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    official = not args.candidate_control
    limit = 201 if args.spare else 200
    folder = root / ("folia-control" if official else "coco-control")
    spec = build(args.kit.resolve(), folder, official=official, limit=limit)
    expected = reference.FOLIA["sha256"] if official else spec["program"]
    print("CONTROL_PROGRAM", expected, "max-players", limit, flush=True)
    command = [sys.executable, "-B", "-X", "utf8", "base_drill.py", "run", "--players", str(args.players),
               "--cache", reference.VANILLA, "--heap-mib", str(args.heap_mib), "--accept-eula"]
    result = subprocess.run(command, cwd=folder, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    print(result.stdout.decode("utf8", errors="replace"), flush=True)
    trial, = folder.glob("four-bases-*")
    data = report.metadata(trial / "report.json")
    report.require(data["program"] == expected and data["plugin"] == spec["plugin"]
                   and data["plan"] == spec["plan"] and data["players"] == args.players, "实际对照程序或计划不同")
    settings = longrun.properties(trial / "test/server.properties")
    report.require(settings.get("max-players") == str(limit), "实际人数上限不符")
    early = {}
    brand = "Folia" if official else "CocoHeart"
    mark = f"Loading {brand} {reference.VERSION}-" + (str(reference.FOLIA['build']) + "-" if official else "")
    for phase, row in data["phases"].items():
        log = trial / (phase + ".log")
        text = log.read_text("utf8", errors="replace")
        report.require(mark in text and report.digest(log) == row["log"], "未核实对照进程")
        early[phase] = dict(logins=text.count("logged in with entity id"), reached=text.count("DRILL_ARRIVED "),
                            clicks=text.count("DRILL_MENU "), confirmed=text.count("DRILL_OK "),
                            gameExit=row.get("recording", {}).get("process", {}).get("exitCode"))
    full = len(re.findall(rb"(?m)^PEAK_DISCONNECT full\r?$", result.stdout))
    summary = dict(brand=brand, program=expected, controlFor=spec["program"], plugin=spec["plugin"], plan=spec["plan"],
                   trial=report.digest(trial / "report.json"), clientFull=full, playerLimit=limit, phases=early,
                   players=args.players, passed=data["passed"], exitCode=result.returncode, targetAccepted=False)
    longrun.create_json(root / "control.json", summary)
    print("CONTROL_RESULT", json.dumps(summary), flush=True)
    return result.returncode


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kit", type=Path, required=True, help="已解压的四地试验包")
    parser.add_argument("--players", type=int, choices=base_drill.COUNTS, default=4)
    parser.add_argument("--heap-mib", type=int, default=2400)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    parser.add_argument("--candidate-control", action="store_true", help="与官方对照时使用同一份候选")
    parser.add_argument("--spare", action="store_true", help="200 人操作对照单独留一个空位，不用于满额验收")
    args = parser.parse_args()
    if args.spare and args.players != 200:
        parser.error("留空位对照只在 200 人档运行")
    raise SystemExit(run(args))
