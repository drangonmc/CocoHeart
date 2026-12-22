"""隔离两车同块接力。单个测试角色取货并保存后，单独中断这台临时服。"""
import argparse
import json
from pathlib import Path
import re
import tempfile

import legacy_trial
import player_trial
import reference
import region_trial
import trade_trial
import world_trial


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="cart-relay-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "cartrelay")
    actor = dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))
    (home / "whitelist.json").write_text(json.dumps([actor]), "utf8")
    report = dict(program=legacy_trial.sha(jar), brand=brand, scenario=args.scenario, phases={}, passed=False)
    source_x = 0 if args.scenario in ("source", "confirmed") else 1
    for phase in ("seed", "write", "read", "again"):
        events = trade_trial.phase(home, jar, args.scenario, phase, False, actors=(player_trial.NAME,))
        record, = [line.removeprefix("TRADE_DONE " + phase + " ") for line in events
                   if line.startswith("TRADE_DONE " + phase + " ")]
        print(phase, record, flush=True)
        report["phases"][phase] = dict(stock=record, log=legacy_trial.sha(root / (phase + ".log")))
        ok = (record == f"cart=64 hopper=0 bag=0 slot=-1 x={source_x} total=64" if phase == "seed" else
              re.fullmatch(r"cart=63 hopper=0 bag=1 slot=[0-9]+ x=1 total=64", record)
              and record == report["phases"]["write"]["stock"])
        report["passed"] = bool(ok and phase == "again")
        (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
        if not ok:
            raise ValueError("车、玩家的数量或格位不符")
    print("CART_RELAY_OK", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--scenario", choices=("stationary", "source", "target", "confirmed"), default="source")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
