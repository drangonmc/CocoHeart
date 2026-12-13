"""串行验收同一个开发包。所有原始日志只保留在本机测试目录。"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile

import candidate
import reference
import region_trial


def execute(directory, name, script, *options):
    log = directory / (name + ".log")
    print(f"{name} -> {log}", flush=True)
    with log.open("wb") as output:
        job = subprocess.run([sys.executable, "-B", "-X", "utf8", reference.ROOT / "tools" / script, *options],
                             cwd=reference.ROOT, stdout=output, stderr=subprocess.STDOUT)
    if job.returncode:
        raise RuntimeError(f"{name} 未通过，详见 {log}")
    return log.read_text(encoding="utf-8", errors="replace")


def trial_directory(output, prefix):
    # 只读本次命令打印的唯一测试目录，不能回退到较早的成功报告。
    candidates = [Path(line) for line in output.splitlines() if line.startswith(str(reference.WORK))]
    if len(candidates) != 1:
        raise ValueError("未确认唯一的测试目录")
    folder = candidates[0].resolve()
    if folder.parent != reference.WORK.resolve() or not folder.name.startswith(prefix):
        raise ValueError("不是本地临时测试目录")
    return folder


def verify(folder):
    launcher, data = candidate.verified_jar(folder)
    out = Path(tempfile.mkdtemp(prefix="suite-", dir=reference.WORK))
    print(out, flush=True)
    report = {"build": data, "trials": {}}
    execute(out, "queue-and-files", "candidate.py", "--test", folder)
    tests = [
        ("storage", "storage_trial.py", "trial-", []),
        ("unload", "region_trial.py", "regions-", ["--unload"]),
        ("restart", "region_trial.py", "regions-", ["--restart", "--reverse"]),
        ("recovery", "chunk_recovery_trial.py", "io-test-", []),
        ("player", "player_trial.py", "player-", []),
    ]
    for name, script, prefix, options in tests:
        reference.check_file(launcher, data["sha256"])
        result = execute(out, name, script, "--candidate", folder, "--accept-eula", *options)
        root = trial_directory(result, prefix)
        filename = "report.json" if name in ("unload", "restart", "player") else "result.json"
        record = json.loads((root / filename).read_text(encoding="utf-8"))
        if name in ("unload", "restart") and not region_trial.ordered(record):
            raise ValueError(f"{name} 顺序不正确")
        if name in ("storage", "recovery") and record["sha256"] != data["sha256"]:
            raise ValueError(f"{name} 使用了不同的包")
        report["trials"][name] = record
    reference.check_file(launcher, data["sha256"])
    report["logHashes"] = {log.name: hashlib.sha256(log.read_bytes()).hexdigest()
                           for log in sorted(out.glob("*.log"))}
    (out / "summary.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("RELIABILITY_OK", data["sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", required=True, type=Path)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请在同意 Minecraft 使用协议后执行")
    verify(args.candidate.resolve())
