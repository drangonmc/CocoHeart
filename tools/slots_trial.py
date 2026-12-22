"""用数字键取物，回调中清空或替换菜单格。只中断新建隔离服。"""
import argparse
from pathlib import Path

import player_first_trial


def expected(scenario, phase):
    if phase == "seed":
        return "source=13 bag=0 other=5 takeCalls=0"
    iron = 11 if scenario == "sentinel" and phase == "write" else 5
    return f"source=0 bag=13 other={iron} takeCalls={1 if phase == 'write' else 0}"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--scenario", choices=("clear", "replace", "sentinel", "normal"), required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    player_first_trial.run(parser.parse_args(), "slots", expected)
    print("SLOTS_TRIAL_OK", flush=True)
