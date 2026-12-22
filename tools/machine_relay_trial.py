"""只中断新建的临时服。核对同块漏斗、合成器刚出货后玩家先保存的结果。"""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

import candidate
import legacy_trial
import player_trial
import reference
import trade_trial
import world_trial


def check_files(home, scenario, classpath):
    world = home / "cocoheart_trial_machinerelay"
    copy = home.parent / "disk"
    copy.mkdir()
    shutil.copyfile(world / "players/data" / (str(player_trial.PLAYER) + ".dat"), copy / "player.dat")
    shutil.copytree(world / "dimensions/minecraft/overworld/region", copy / "region")
    result = subprocess.run(["java", "-cp", classpath, reference.BASE["package"] + ".verify.MachineRelayDisk",
                             scenario, str(player_trial.PLAYER)], cwd=copy, capture_output=True, timeout=45)
    if result.returncode or b"MACHINE_DISK_OK player=new chunk=old" not in result.stdout:
        (copy / "check.log").write_bytes(result.stdout + result.stderr)
        raise ValueError(f"没有确认只有玩家先保存，检查 {copy}")
    print("MACHINE_DISK_OK player=new chunk=old", flush=True)
    return dict(player="new", chunk="old")


def run(args):
    jar, manifest = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="machine-relay-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    classpath = reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "machinerelay")
    actor = dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))
    (home / "whitelist.json").write_text(json.dumps([actor]), "utf8")
    report = dict(program=manifest["sha256"], scenario=args.scenario, phases={}, passed=False)
    initial, product = (2, 4) if args.scenario == "crafter" else (64, 1)
    for phase in ("seed", "write", "read", "again"):
        events = trade_trial.phase(home, jar, args.scenario, phase, False, actors=(player_trial.NAME,))
        prefix = "TRADE_DONE " + phase + " "
        record, = [line.removeprefix(prefix) for line in events if line.startswith(prefix)]
        print(phase, record, flush=True)
        report["phases"][phase] = dict(stock=record, log=legacy_trial.sha(root / (phase + ".log")))
        if phase == "write":
            report["interruptedFiles"] = check_files(home, args.scenario, classpath)
        removed = 0 if phase == "seed" else 1
        expected = (f"source={initial - removed} target=0 bag={product * removed} "
                    f"equivalent={initial * product}")
        if args.scenario == "cancel":
            cancelled = 4 if phase == "write" else 0
            expected = f"source={removed} cancelled={cancelled} bag={2 if phase == 'seed' else 0}"
        report["passed"] = record == expected and phase == "again"
        (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
        if record != expected:
            raise ValueError(f"机器、收货端或玩家背包不符，应为 {expected}")
    print("MACHINE_RELAY_OK", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--scenario", choices=("hopper", "crafter", "cancel"), required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
