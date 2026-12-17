"""两个地区同时处于操作中时停用。检查同一次操作和分开排队两种情况并重启读回。"""
import argparse
import json
from pathlib import Path
import re
import tempfile

import activation_trial
import item_trial
import legacy_trial
import plugin_trial
import reference
import region_trial
import world_trial


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="settlement-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "settlement")
    activation_trial.install_owner(home, cp)
    actors = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")

    if args.defer:
        (home / "defer.trial").touch()
    if args.split:
        (home / "split.trial").touch()

    def phase(name):
        def observe(log, proc, port):
            return legacy_trial.observe(log, proc, port, ready="SETTLE_READY", done="SETTLE_DONE ", confirmations=1)
        return plugin_trial.session(home, jar, brand, name, [], observe, set())[1]

    first = phase("operation")
    (home / "read.trial").touch()
    second = phase("restart")
    if (first.count("SETTLE_STOP active=2") != 1 or first.count("SETTLE_DONE calls=2") != 1
            or second.count("SETTLE_DONE calls=0") != 1):
        raise ValueError("没有在指定操作间隙停用")
    marks = [sorted(re.findall(r"SETTLE_ITEM (\w+) bag=(\d+) ender=(\d+)", lines)) for lines in (first, second)]
    if marks[0] != marks[1] or [p for p, _, _ in marks[0]] != sorted(legacy_trial.ACTORS):
        raise ValueError("重启前后清点不一致")
    passed = all((left, amount) == (('17', '0') if args.defer else ('10', '7')) for _, left, amount in marks[0])
    data = dict(server=brand, program=legacy_trial.sha(jar), split=args.split, defer=args.defer, passed=passed,
                events=re.findall(r"SETTLE_[^\r\n]+", first + second))
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("SETTLE_RESULT", passed, data["events"])
    return 0 if passed else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--defer", action="store_true", help="未到执行时不扣除")
    group.add_argument("--split", action="store_true", help="停用发生在两笔任务之间的反例")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    raise SystemExit(run(args))
