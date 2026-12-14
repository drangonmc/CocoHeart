"""单独定位仓库搬运中的分配来源，不拿打开采样时的速度做性能对照。"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile

import performance
import reference
import region_trial
import world_trial


def count_samples(path):
    counters = dict(batches=0, combine=0, deepCopy=0)
    # 只提交聚合数。原始录制文件留在隔离目录，其中可能有本机环境信息。
    with subprocess.Popen(["jfr", "print", "--events", "jdk.ObjectAllocationSample",
                           "--stack-depth", "96", path], stdout=subprocess.PIPE,
                          encoding="utf-8", errors="replace") as stream:
        event = []
        for line in stream.stdout:
            if line.startswith("jdk.ObjectAllocationSample {"):
                event = []
            elif line.startswith("}"):
                stack = "".join(event)
                if "PerformanceTrial$Batch.move(" not in stack:
                    continue
                counters["batches"] += 1
                if "ItemHandoffs.combine(" in stack:
                    counters["combine"] += 1
                    if "CompoundTag.copy(" in stack:
                        counters["deepCopy"] += 1
            else:
                event.append(line)
        if stream.wait() or not counters["batches"]:
            raise RuntimeError("没有取得搬运分配样本")
    return counters


def run(args):
    versions = performance.programs(args.previous, args.candidate, False)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="cost-", dir=reference.WORK))
    print(root, flush=True)
    for label, (server, brand) in versions.items():
        home = root / label / "server"
        world_trial.prepare(home, "performance")
        lines = region_trial.launch(home, server, brand, "warehouse", False,
                                    marker="PERF_DONE warehouse", record_allocations=True)
        performance.warehouse(lines)
        recording = home / "warehouse.jfr"
        data = dict(server=performance.digest(server), recording=performance.digest(recording),
                    samples=count_samples(recording))
        (home.parent / "samples.json").write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
        print(label, data["samples"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", type=Path)
    parser.add_argument("--candidate", type=Path)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula or not (args.previous or args.candidate):
        parser.error("需要确认协议并指定开发包")
    run(args)
