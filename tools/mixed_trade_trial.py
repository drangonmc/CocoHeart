"""在完整交易干净关服之后，只在新副本中换回一名玩家的旧档。"""
import argparse
import os
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

import candidate
import item_trial
import legacy_trial
import reference
import trade_trial
import world_trial


def run(args):
    jar, info = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="mixed-trade-", dir=reference.WORK))
    print(root, flush=True)
    cp = reference.unpack_classpath(jar, root / "runtime", info["serverSha256"], "CocoHeart")
    reference.CLASSES = root / "classes"
    src = reference.ROOT / "verification/commerce"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d",
                    reference.CLASSES, src / "TradeTrial.java", src / "CheckClosedJournal.java"], check=True)
    home = root / "test"
    world_trial.prepare(home, "trade")
    players = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(players), "utf8")
    seed = trade_trial.phase(home, jar, "mixed", "checkpoint", False)
    if "TRADE_DONE checkpoint mixed" not in seed:
        raise ValueError("缺少入桶结果")
    world = Path("cocoheart_trial_trade")
    journal = home / world / "cocoheart-items.dat"
    subprocess.run(["java", "-cp", str(reference.CLASSES)+os.pathsep+cp,
                    "cn.hotcoco.cocoheart.verify.CheckClosedJournal", journal], cwd=root, check=True)
    before = trade_trial.verify_ledger(home)
    result = dict(program=info["sha256"], ledger=before, emptyJournal=True, runs={})
    cases = [("oldBuyer", "CocoEast", "buyerBefore"), ("oldSeller", "CocoWest", "sellerBefore"),
                                 ("afterMove", "CocoEast", "buyerAfter"), ("again", None, None)]
    if not args.baseline:
        cases.extend([("noProof", "CocoEast", None), ("oldFallback", "CocoEast", "buyerBefore")])
    for label, role, version in cases:
        folder = root / label
        target = folder / "copy"
        shutil.copytree(home, target)
        if role:
            player = target / world / "players/data" / (str(item_trial.profile(role))+".dat")
            if label == "noProof":
                proof = target / world / "players/cocoheart-trade-checks" / (player.stem + ".nbt")
                proof.unlink()
            else:
                saved = home / (version + ".copy")
                if legacy_trial.sha(player) == legacy_trial.sha(saved):
                    raise ValueError("不是旧快照")
                if label == "oldFallback":
                    backup = player.with_suffix(".dat_old")
                    shutil.copyfile(saved, backup)
                    player.unlink()
                    player = backup
                else:
                    shutil.copyfile(saved, player)
            original = legacy_trial.sha(player)
        events = trade_trial.phase(target, jar, "mixed", label, False,
                                   rejected=role if not args.baseline else None)
        if role:
            expected = "duplicate" if args.baseline else "blocked"
        else:
            expected = "already"
        if f"TRADE_DONE {label} {expected}" not in events or trade_trial.verify_ledger(target) != before:
            raise ValueError("归属未确认 " + label)
        if role and not args.baseline and original != legacy_trial.sha(player):
            raise ValueError("拒绝登录时覆盖了原文件")
        result["runs"][label] = dict(status=expected, log=legacy_trial.sha(folder / (label + ".log")))
        print("MIXED", label, expected, flush=True)
    (root / "report.json").write_text(json.dumps(result, indent=2), "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--baseline", action="store_true", help="仅用于旧版本对照，要求能观察到重复")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
