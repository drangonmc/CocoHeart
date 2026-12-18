"""两名相邻玩家分开验证存入、部分接收、换格与满包弹出。只对新建白名单世界进行中断。"""
import argparse
import json
from pathlib import Path
import tempfile

import item_trial
import legacy_trial
import reference
import region_trial
import trade_trial
import world_trial


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="passage-" + args.case + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "passage")
    players = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(players), "utf8")
    data = dict(program=legacy_trial.sha(jar), case=args.case, save=args.save, brand=brand)
    for step in ("seed", "write", "read", "again"):
        events = trade_trial.phase(home, jar, args.case + "-" + args.save, step, False)
        result, = [s.removeprefix("TRADE_DONE " + step + " ") for s in events if s.startswith("TRADE_DONE " + step + " ")]
        data[step] = result
        print(step, result, flush=True)
    if data["write"] != data["read"] or data["read"] != data["again"]:
        raise ValueError("两次重开后的物品归属不同")
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--candidate", type=Path)
    target.add_argument("--official", action="store_true")
    parser.add_argument("--case", choices=["chain", "eject", "collect"], required=True)
    parser.add_argument("--save", choices=["west", "east", "left", "right"], required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("先确认使用协议")
    run(args)
