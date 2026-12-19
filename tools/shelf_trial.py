"""只在新建的隔离白名单世界核对三联置物架的九格交换，断开后按格读回两次。"""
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
    if brand == "Folia" and args.rules:
        raise ValueError("官方对照没有本项目的保护服务")
    root = Path(tempfile.mkdtemp(prefix="shelves-", dir=reference.WORK))
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "shelf")
    actors = ("CocoWest",)
    (home / "whitelist.json").write_text(json.dumps(
        [dict(name=p, uuid=str(item_trial.profile(p))) for p in actors]), "utf8")
    result = dict(program=legacy_trial.sha(jar), brand=brand, save=args.save, rules=args.rules, phases={})
    cut = ("rules" if args.rules else "plain") + "-" + args.save
    for step in ("seed", "write", "read", "again"):
        events = trade_trial.phase(home, jar, cut, step, False, actors=actors)
        state, = [s.split(" ", 2)[2] for s in events if s.startswith("TRADE_DONE " + step + " ")]
        result["phases"][step] = dict(state=state, log=legacy_trial.sha(root / (step + ".log")))
        print(step, state, flush=True)
        (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
        if step == "seed" and state != "seeded":
            raise ValueError("正常交换、保护或取消对照没有通过")
        if step != "seed" and state != "bag=9:shelf=9:slots=18":
            raise ValueError("某格物品位置或数量不符，原始记录保留")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--candidate", type=Path)
    target.add_argument("--official", action="store_true")
    parser.add_argument("--save", choices=("player", "west", "east"), required=True)
    parser.add_argument("--rules", action="store_true")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
