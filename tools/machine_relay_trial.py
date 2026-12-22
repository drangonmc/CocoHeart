"""只中断新建的临时服。核对同块漏斗、合成器刚出货后玩家先保存的结果。"""
import argparse
from pathlib import Path

import player_first_trial


def expected(scenario, phase):
    removed = 0 if phase == "seed" else 1
    if scenario == "cancel":
        cancelled = 4 if phase == "write" else 0
        return f"source={removed} cancelled={cancelled} bag={2 if phase == 'seed' else 0}"
    initial, product = (2, 4) if scenario == "crafter" else (64, 1)
    return (f"source={initial - removed} target=0 bag={product * removed} "
            f"equivalent={initial * product}")


def run(args):
    player_first_trial.run(args, "machinerelay", expected)
    print("MACHINE_RELAY_OK", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--scenario", choices=("hopper", "crafter", "cancel"), required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
