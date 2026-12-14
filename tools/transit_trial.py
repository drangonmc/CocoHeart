"""追踪两地实体三次交接、彻底卸载再载入和重启后的身份。"""
import argparse
import json
from pathlib import Path
import re
import tempfile

import reference
import region_trial
import world_trial


def inspect(lines, phase):
    read = phase == "read"
    if lines.count("WORLD_TRIAL_DONE transit PASS") != 1:
        raise ValueError("交接未完成")
    worlds = re.findall(rf"WORLD_TRIAL_DONE transit PASS read={str(read).lower()} world=([0-9a-f-]{{36}})", lines)
    unloads = re.findall(r"WORLD_TRIAL unloaded=4 round=(\d+)", lines)
    if len(worlds) != 1 or unloads != ([] if read else ["0", "1", "2"]):
        raise ValueError("卸载或重启次数不符")
    records = {}
    for round_no, region, x, identity in re.findall(
            r"WORLD_TRIAL round=(\d+) region=(\d+) x=(-?\d+) ids=\{(.+?)\}", lines):
        sites = records.setdefault(round_no, {})
        if x in sites:
            raise ValueError("同一地点重复报告")
        sites[x] = dict(region=region, ids=dict(pair.split("=") for pair in identity.split(", ")))
    if sorted(records) != (["3"] if read else ["0", "1", "2", "3"]):
        raise ValueError("缺少观测记录")
    for number, sites in records.items():
        if set(sites) != {"-40", "40"} or sites["-40"]["region"] == sites["40"]["region"]:
            raise ValueError("没有观察到两块独立地区")
        all_ids = set()
        for x, site in sites.items():
            expected = {"drop", "orb", "villager"}
            if (int(number) % 2 == 0) == (x == "-40"):
                expected.add("sheep")
            if set(site["ids"]) != expected:
                raise ValueError("实体分布错误")
            all_ids.update(site["ids"].values())
        if len(all_ids) != 7:
            raise ValueError("实体身份重复")
    print(f"WORLD_TRIAL {phase} sites=2 ids=7 unloaded={len(unloads)}", flush=True)
    return dict(world=worlds[0], rounds=records)


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="transit-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "transit")
    report = {}
    for phase in ("move", "read"):
        lines = region_trial.launch(home, server, brand, phase, False, marker="WORLD_TRIAL_DONE transit ")
        report[phase] = inspect(lines, phase)
    if report["move"]["world"] != report["read"]["world"]:
        raise ValueError("重启后世界变了")
    for x in ("-40", "40"):
        if report["move"]["rounds"]["3"][x]["ids"] != report["read"]["rounds"]["3"][x]["ids"]:
            raise ValueError("重启后有实体身份变化")
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print("TRANSIT_TRIAL_OK transfers=3 fullyUnloaded=3 restarted=1 identities=7")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    parser.add_argument("--accept-eula", action="store_true")
    options = parser.parse_args()
    if not options.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    run(options)
