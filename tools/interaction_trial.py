"""独立白名单世界里复测需直接引用候选核心的插件回调。"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile

import candidate
import legacy_trial
import player_trial
import reference
import trade_trial
import world_trial


def run(args):
    jar, manifest = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="callbacks-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    jars = reference.unpack_classpath(jar, root / "runtime", manifest["serverSha256"], "CocoHeart")
    reference.CLASSES = root / "classes"
    reference.CLASSES.mkdir()
    source = reference.ROOT / "verification/interaction" / (args.case.title() + "Trial.java")
    subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none",
                    "-d", reference.CLASSES, "-cp", jars, source], check=True)
    home = root / "test"
    world_trial.prepare(home, args.case)
    actor = dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))
    (home / "whitelist.json").write_text(json.dumps([actor]), "utf8")
    events = trade_trial.phase(home, jar, args.case, "live", False, actors=(player_trial.NAME,))
    samples = {"NORMAL", "OPEN_ONLY"} | {f"{when}_{action}" for when in ("OPEN", "CHANGE")
                                       for action in ("DENY", "REMOVE", "MOVE", "REPLACE")}
    if events.count(f"TRADE_DONE live mountcheck cases={len(samples)}") != 1:
        raise ValueError("未核对普通打开、取消及移动、移除和更换背包")
    log = root / "live.log"
    results = [line.split("MOUNT_RESULT ", 1)[1] for line in log.read_text("utf8").splitlines()
               if "MOUNT_RESULT " in line]
    if len(results) != len(samples) or {row.split()[0] for row in results} != samples:
        raise ValueError("坐骑的检查次数不符")
    report = dict(program=manifest["sha256"], log=legacy_trial.sha(log), results=results, passed=True)
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
    print(*results, sep="\n")
    print("MOUNT_CHECK_OK", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--case", choices=("mountcheck",), required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
