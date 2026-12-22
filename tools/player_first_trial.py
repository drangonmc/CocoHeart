"""玩家先保存，再中断临时服。重开前从磁盘副本确认机器或木桶仍是旧态。"""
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


def check_files(home, case, scenario, classpath):
    world = home / ("cocoheart_trial_" + case)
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


def run(args, case, expectation):
    jar, manifest = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix=case + "-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    classpath = reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, case)
    actor = dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))
    (home / "whitelist.json").write_text(json.dumps([actor]), "utf8")
    report = dict(program=manifest["sha256"], scenario=args.scenario, phases={}, passed=False)
    for phase in ("seed", "write", "read", "again"):
        events = trade_trial.phase(home, jar, args.scenario, phase, False, actors=(player_trial.NAME,))
        prefix = "TRADE_DONE " + phase + " "
        record, = [line.removeprefix(prefix) for line in events if line.startswith(prefix)]
        print(phase, record, flush=True)
        report["phases"][phase] = dict(stock=record, log=legacy_trial.sha(root / (phase + ".log")))
        if phase == "write":
            report["interruptedFiles"] = check_files(home, case, args.scenario, classpath)
        expected = expectation(args.scenario, phase)
        report["passed"] = record == expected and phase == "again"
        (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
        if record != expected:
            raise ValueError(f"容器或玩家背包不符，应为 {expected}")
