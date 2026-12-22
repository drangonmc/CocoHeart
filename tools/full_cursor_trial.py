"""满包读回并开桶。两次中断均限于新建的白名单试验进程。"""
import argparse
import json
from pathlib import Path
import tempfile

import legacy_trial
import player_trial
import reference
import region_trial
import trade_trial
import world_trial


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="full-cursor-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "fullcursor")
    actor = dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))
    (home / "whitelist.json").write_text(json.dumps([actor]), "utf8")
    report = dict(program=legacy_trial.sha(jar), brand=brand, phases={}, passed=False)
    for label, action in (("write", "write"), ("open", "write"), ("read", "read"), ("again", "again")):
        events = trade_trial.phase(home, jar, label, action, False, actors=(player_trial.NAME,))
        line = f"TRADE_DONE {action} {label} total=13"
        if events.count(line) != 1:
            raise ValueError("没有唯一的手持与木桶核对结果")
        # 共用驱动只在 write 动作中断。两次使用不同日志，保留第一次的原件。
        path = root / (action + ".log")
        if action == "write":
            path = path.rename(root / ("cut-" + label + ".log"))
        print(line, flush=True)
        report["phases"][label] = dict(total=13, interrupted=action == "write", log=legacy_trial.sha(path))
        report["passed"] = label == "again"
        (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
