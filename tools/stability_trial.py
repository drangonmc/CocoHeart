"""串行探测四地仓库、自动保存、卸载和空闲回收。只使用程序新建的本机服。"""
import argparse
import json
from pathlib import Path
import tempfile

import performance
import reference
import region_trial
import timeline
import world_trial


def run(args):
    if args.previous:
        server = args.previous.resolve() / f"CocoHeart-{reference.VERSION}-dev.jar"
        reference.check_inputs()
        reference.check_file(server, "dff5db49fa87ef1d5c45bbc1209f3cc7d99d1414ed307c0e177ecf7f0f285438")
        brand = "CocoHeart"
    else:
        server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="stability-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "server"
    world_trial.prepare(home, "stability")
    if args.interval:
        with (home / "config/paper-world-defaults.yml").open("a", encoding="utf8") as output:
            output.write(f"  auto-save-interval: {args.interval}\n")
    phase = f"{args.mode}-{args.rounds}"
    expected = f"STABILITY_DONE rounds={args.rounds} transfers={args.rounds * 7680}"
    lines = region_trial.launch(home, server, brand, phase, False, marker=expected, timeout=100 + 30 * args.rounds)
    if lines.count(expected) != 1:
        raise RuntimeError(f"未完成 {phase}")
    idle = [line.split("STABILITY_IDLE ")[1] for line in lines.splitlines() if "STABILITY_IDLE " in line]
    if len(idle) != args.rounds:
        raise ValueError("退载记录不完整")
    for line in idle:
        print(line)
    result = dict(mode=args.mode, interval=args.interval or "default", rounds=args.rounds,
                  sha256=performance.digest(server), idle=idle, log=performance.digest(root / (phase + ".log")),
                  jfr=performance.digest(home / "stability.jfr"))
    (root / "result.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf8")
    timeline.analyze(root)
    print(expected, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    version = parser.add_mutually_exclusive_group(required=True)
    version.add_argument("--official", action="store_true")
    version.add_argument("--previous", type=Path)
    version.add_argument("--candidate", type=Path)
    parser.add_argument("--interval", type=int, choices=[80, 200])
    parser.add_argument("--rounds", type=int, default=3)
    parser.add_argument("--mode", choices=["retain", "trace"], default="trace")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula or args.rounds <= 0:
        parser.error("请确认使用协议并指定正数轮次")
    run(args)
