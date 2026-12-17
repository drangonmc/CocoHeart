"""验证 Folia 原生地区和玩家任务是否越过停用边界。只在新建临时服中运行。"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile

import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import rejoin_trial
import world_trial


def install_owner(home, cp):
    root = home.parent
    source = reference.ROOT / "verification/legacy/ActivationOwner.java"
    subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none", "-d", root,
                    "-cp", cp, source], check=True)
    with ZipFile(home / "plugins/owner.jar", "w") as z:
        z.writestr("plugin.yml", f"name: ActivationOwner\nversion: '1'\nmain: example.ActivationOwner\n"
                   f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        z.write(root / "example/ActivationOwner.class", "example/ActivationOwner.class")

def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="activation-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "activation")
    profile = [dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]
    (home / "whitelist.json").write_text(json.dumps(profile), "utf8")
    if args.resume:
        (home / "resume.trial").touch()
    install_owner(home, cp)

    def phase(name, marker):
        def observe(log, proc, port):
            rejoin_trial.login(log, proc, port, marker)
        return plugin_trial.session(home, jar, brand, name, [], observe, set())[1]

    first = phase("queued", "ACTIVATION_END ")
    (home / "read.trial").touch()
    second = phase("read", "ACTIVATION_READ ")
    if first.count(f"ACTIVATION_STOP resumed={str(args.resume).lower()}") != 1:
        raise ValueError("停用试验未完成")
    passed = ("ACTIVATION_OLD" not in first and "ACTIVATION_READ stale=none" in second and
              "ACTIVATION_END stale=none states=CANCELLED,CANCELLED,CANCELLED,CANCELLED" in first)
    result = dict(program=legacy_trial.sha(jar), server=brand, resume=args.resume,
                  events=re.findall(r"ACTIVATION_[^\r\n]+", first + second), passed=passed)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("ACTIVATION_RESULT", passed, result["events"])
    return 0 if passed else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--candidate", type=Path)
    src.add_argument("--official", action="store_true")
    parser.add_argument("--resume", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请先确认游戏协议")
    raise SystemExit(run(args))
