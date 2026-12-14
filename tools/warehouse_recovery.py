"""核对仓库自动保存，或在两片仓库只保存一片时中断本次隔离进程，重启两次逐格检查。"""
import argparse
import json
from pathlib import Path
import re
import tempfile

import performance
import reference
import region_trial
import world_trial


def run(folder, side):
    server, brand = region_trial.select_server(folder)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="warehouse-recovery-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "server"
    world_trial.prepare(home, "performance")
    if side == "auto":
        with (home / "config/paper-world-defaults.yml").open("a", encoding="utf-8") as output:
            output.write("  auto-save-interval: 80\n")
    data = {"sha256": performance.digest(server), "side": side, "runs": {}}
    for step in ("seed", side, "read", "repeat"):
        phase = "recover-" + step
        marker = f"PERF_RECOVERY {phase} lanes=96"
        interrupt = step == side and side != "auto"
        lines = region_trial.launch(home, server, brand, phase, False, marker=marker, interrupt=interrupt)
        if lines.count(marker) != 1:
            raise RuntimeError(f"缺少唯一完成记录 {phase}")
        if step == "auto":
            checks = re.findall(r"PERF_AUTO step=(\d+) elapsed=(\d+) scanGapNs=(\d+) observedAfterNs=(\d+)", lines)
            if [int(c[0]) for c in checks] != [4, 8, 12, 16]:
                raise RuntimeError("没有观察到四轮有效的区块文件更新")
            data["automatic"] = [dict(step=int(a), elapsedTicks=int(b), scanGapMs=int(c)/1e6, observedAfterMs=int(d)/1e6)
                                 for a, b, c, d in checks]
        if interrupt:
            saved = 24 if step == "source" else 25
            if lines.count(f"PERF_DISK oneSide={saved} lanes=96 moves=816") != 1:
                raise RuntimeError("不能证明只写回了一边")
            if not (home / performance.WORLD / "cocoheart-items.dat").is_file():
                raise RuntimeError("未找到交接记录")
        data["runs"][step] = performance.digest(root / (phase + ".log"))
        print(marker, flush=True)
    if data["sha256"] != performance.digest(server):
        raise RuntimeError("中途切换了程序")
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--side", choices=["source", "target", "auto"], required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    run(args.candidate, args.side)
