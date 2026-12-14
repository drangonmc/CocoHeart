"""让本地测试角色进入新世界，观察宠物、村民和自然刷怪。"""
import argparse
import json
from pathlib import Path
import tempfile

import player_trial
import reference
import region_trial
import world_trial


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix=args.case + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, args.case)
    port = player_trial.configure_port(home)
    profile = [{"name": player_trial.NAME, "uuid": str(player_trial.PLAYER)}]
    (home / "whitelist.json").write_text(json.dumps(profile), encoding="utf-8")
    marker = "WORLD_TRIAL_DONE " + args.case + " "

    def session(log, process):
        confirmations = player_trial.connect(log, port, "observe", process, marker=marker, timeout=110)
        if confirmations < 2:
            raise ValueError("未收到玩家抵达测试点的确认")

    phase = "safety" if args.safety else "natural" if args.natural else args.case
    lines = region_trial.launch(home, server, brand, phase, False, marker=marker, session=session)
    evidence = [line.split("WORLD_TRIAL", 1)[1] for line in lines.splitlines() if "WORLD_TRIAL" in line]
    for line in evidence:
        print("WORLD_TRIAL" + line)
    if lines.count(marker) != 1:
        raise ValueError("没有唯一的完成记录")
    (root / "report.json").write_text(json.dumps(dict(case=args.case, phase=phase, server=brand, evidence=evidence),
                                                 indent=2) + "\n", encoding="utf-8")
    return 0 if marker + "PASS" in lines else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    parser.add_argument("--case", choices=["pet", "remote"], required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--safety", action="store_true")
    mode.add_argument("--natural", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    options = parser.parse_args()
    if not options.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    if (options.safety or options.natural) and options.case != "remote":
        parser.error("--safety 和 --natural 只用于远距离跟随")
    raise SystemExit(run(options))
