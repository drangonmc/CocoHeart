"""逐独立世界测试下界与末地传送门的插件事件。一次只使用一名本机回环试验角色。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile

import player_trial
import reference
import region_trial
import world_trial

CASES = ("ready", "empty", "nether", "end", "teleport", "cargo", "redirect", "final", "normal", "no-create",
         "nether-allow", "nether-reuse", "ready-change", "stale")


def run(folder, scenarios):
    launcher, brand = region_trial.select_server(folder)
    root = Path(tempfile.mkdtemp(dir=reference.WORK, prefix="gate-trial-")).resolve()
    print(root, flush=True)
    reference.compile_checks()
    report = dict(program=hashlib.sha256(launcher.read_bytes()).hexdigest(), brand=brand,
                  cases={}, requested=list(scenarios), passed=False, targetAccepted=False)
    for case in scenarios:
        home = root / ("nether-allow" if case == "nether-reuse" else case) / "test"
        if case == "nether-reuse":
            if not report["cases"].get("nether-allow", {}).get("passed"):
                raise ValueError("请先用同一命令跑 nether-allow 创建可复用的门")
        else:
            world_trial.prepare(home, "gate")
        port = player_trial.configure_port(home)
        (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]), "utf8")
        marker = "GATE_DONE " + case + " "

        def session(log, proc):
            if player_trial.connect(log, port, "observe", proc, marker=marker, timeout=120) < 2:
                raise RuntimeError("试验玩家尚未抵达起始点")

        phase = "gate-" + case
        lines = region_trial.launch(home, launcher, brand, phase, False, marker=marker, session=session)
        match, = re.findall(r"GATE_OUTCOME (\S+) order=([a-z,]+) origin=(\w+) stayed=(\w+) destination=(\w+)"
                            r" items=(\w+) passengers=(\w+)", lines)
        if match[0] != case or lines.count(marker) != 1 or lines.count("GATE_CALLED " + case) != 1:
            raise RuntimeError("传送门记录不是一次完整调用")
        result = dict(order=match[1], sourceThread=match[2] == "true", stayed=match[3] == "true",
                      destination=match[4] == "true", items=match[5] == "true", passengers=match[6] == "true",
                      passed=marker + "PASS" in lines, log=hashlib.sha256((home.parent / (phase + ".log")).read_bytes()).hexdigest())
        report["cases"][case] = result
        report["passed"] = len(report["cases"]) == len(scenarios) and all(r["passed"] for r in report["cases"].values())
        (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
        print("GATE", case, result, flush=True)
    return 0 if report["passed"] else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    parser.add_argument("--case", choices=CASES, action="append")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    args = parser.parse_args()
    if args.case and len(set(args.case)) != len(args.case):
        parser.error("不要重复指定同一场景")
    raise SystemExit(run(args.candidate, args.case or CASES))
