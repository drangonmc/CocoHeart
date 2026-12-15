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


def retention(observations, rounds, collect_every):
    samples = [dict((key, int(value)) for key, value in (s.split("=") for s in line.split()))
               for line in observations]
    if [row["round"] for row in samples] != list(range(1, rounds + 1)):
        raise ValueError("退载轮次缺失或重复")
    checkpoints = []
    previous = 0
    for row in samples:
        if row["elapsedMs"] <= previous or row["worstNs"] <= 0 or row["holders"] != 0:
            raise ValueError("退载或时间检查失败")
        previous = row["elapsedMs"]
        expected = bool(collect_every and row["round"] % collect_every == 0)
        if row["requested"] != int(expected):
            raise ValueError("异常的回收请求")
        if expected:
            if row["collections"] < 1:
                raise ValueError("未观察到回收，不应比较回收后的用量")
            checkpoints.append(row)
    return dict(elapsedMs=previous, checkpoints=len(checkpoints),
                liveSamplesAfterCollection=sum(r["weakLive"] for r in checkpoints),
                afterMiB=[round(r["after"] / 1048576, 3) for r in checkpoints],
                directMiB=[round(r["direct"] / 1048576, 3) for r in checkpoints],
                threads=[r["threads"] for r in checkpoints],
                over75=sum(r["over75"] for r in samples),
                worstMs=max(r["worstNs"] for r in samples) / 1e6)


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
    long_run = args.mode in ("soak", "histogram")
    if long_run:
        phase += f"-{args.collect_every}"
    period = args.mode == "period"
    expected = f"STABILITY_DONE rounds={args.rounds} transfers={args.rounds * (218880 if period else 7680)}"
    lines = region_trial.launch(home, server, brand, phase, False, marker=expected,
                                timeout=600 if period else 100 + 30 * args.rounds)
    if lines.count(expected) != 1:
        raise RuntimeError(f"未完成 {phase}")
    idle = [line.split("STABILITY_IDLE ")[1] for line in lines.splitlines() if "STABILITY_IDLE " in line]
    if len(idle) != args.rounds:
        raise ValueError("退载记录不完整")
    for line in idle[-8:]:
        print(line)
    result = dict(mode=args.mode, interval=args.interval or "default", rounds=args.rounds,
                  sha256=performance.digest(server), idle=idle, log=performance.digest(root / (phase + ".log")))
    if long_run:
        result["retention"] = retention(idle, args.rounds, args.collect_every)
        if args.mode == "histogram":
            files = [home / f"idle-{n}.txt" for n in range(args.collect_every, args.rounds + 1, args.collect_every)]
            if any(not f.exists() or f.stat().st_size == 0 for f in files):
                raise RuntimeError("对象样本缺失")
            result["histograms"] = {f.name: performance.digest(f) for f in files}
        print(result["retention"], flush=True)
    else:
        result["jfr"] = performance.digest(home / "stability.jfr")
    (root / "result.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf8")
    if not long_run:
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
    parser.add_argument("--mode", choices=["retain", "trace", "soak", "histogram", "period"], default="trace")
    parser.add_argument("--collect-every", type=int, default=0, help="在指定轮次退载后请求回收，默认不主动回收")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula or args.rounds <= 0:
        parser.error("请确认使用协议并指定正数轮次")
    if args.mode == "period" and (args.rounds != 1 or args.interval):
        parser.error("period 场要用 --rounds 1，保留原有自动保存间隔")
    if args.mode == "histogram" and not args.collect_every:
        parser.error("对象统计必须指定退载回收间隔")
    if args.collect_every < 0 or (args.collect_every and
                                  (args.mode not in ("soak", "histogram") or args.collect_every > args.rounds)):
        parser.error("回收间隔必须在 soak 或 histogram 场的测试轮数内")
    run(args)
