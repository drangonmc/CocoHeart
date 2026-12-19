"""从已经停服的旧版隔离试验副本迁移，在新复制出的 players 目录模拟同退。"""
import argparse
import json
from pathlib import Path
import shutil
import tempfile

import candidate
import item_trial
import legacy_trial
import reference
import trade_trial


def exercise(args):
    jar, meta = candidate.verified_jar(args.candidate)
    original = args.previous.resolve()
    if not original.is_relative_to(reference.WORK.resolve()) or not (original / "report.json").is_file():
        raise ValueError("需要本项目停服的 #170 mixed_trade_trial 旧版样本")
    data = json.loads((original / "report.json").read_text("utf8"))
    if (data["program"] != "4d7419d8876b1a492f7cd135989e9d9401f359cd92ec6c7b66e59891f84110e3"
            or not data["emptyJournal"] or data["runs"]["again"]["status"] != "already"):
        raise ValueError("旧版样本来源不符")
    home = original / "test"
    world = Path("cocoheart_trial_trade")
    root = Path(tempfile.mkdtemp(prefix="proof-upgrade-", dir=reference.WORK))
    print(root, flush=True)
    seed = root / "upgraded"
    shutil.copytree(home, seed)
    folder = Path("cocoheart-trade-checks")
    prior = home / world / "players" / folder
    proof = seed / world / folder
    before = {p.name: legacy_trial.sha(p) for p in prior.glob("*.nbt")}
    if len(before) != 2 or proof.exists():
        raise ValueError("缺少旧核对数据")
    events = trade_trial.phase(seed, jar, "mixed", "again", False)
    if ("TRADE_DONE again already" not in events or (seed / world / "players" / folder).exists()
            or before != {p.name: legacy_trial.sha(p) for p in proof.glob("*.nbt")}):
        raise ValueError("迁移丢失或替换了核对数据")
    evidence = dict(program=meta["sha256"], migrated=len(before), runs={})
    for role, saved in [("CocoEast", "buyerBefore"), ("CocoWest", "sellerBefore")]:
        case = root / saved / "copy"
        shutil.copytree(seed, case)
        # 重建旧版玩家目录的布局，模拟该角色首次交易之前没有独立凭据、其他文件仍在。
        rollback = case / world / "players"
        shutil.copytree(home / world / "players", rollback, dirs_exist_ok=True)
        name = str(item_trial.profile(role))
        (rollback / folder / (name + ".nbt")).rename(case / "withheld.nbt")
        target = rollback / "data" / (name + ".dat")
        shutil.copyfile(home / (saved + ".copy"), target)
        stamp = legacy_trial.sha(target)
        rejected = trade_trial.phase(case, jar, "mixed", "oldBuyer" if role == "CocoEast" else "oldSeller",
                                     False, rejected=role)
        if (len(rejected) != 1 or not rejected[0].endswith(" blocked") or legacy_trial.sha(target) != stamp
                or legacy_trial.sha(case / world / folder / (name + ".nbt")) != before[name + ".nbt"]):
            raise ValueError("旧玩家目录被放行或原档改变")
        evidence["runs"][saved] = "blocked"
    if before != {p.name: legacy_trial.sha(p) for p in prior.glob("*.nbt")}:
        raise ValueError("源目录变化")
    (root / "report.json").write_text(json.dumps(evidence, indent=2), "utf8")
    print("DIRECTORY_OK", evidence["runs"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--previous", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    exercise(parser.parse_args())
