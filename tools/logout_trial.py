"""锁定真实服和三名客户端，记录离线保存，再重启核对各自的物品。"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile

import item_trial
import reference
import region_trial


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="logout-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    item_trial.prepare(home)
    (home / "recipe.trial").touch()
    shutil.copyfile(reference.ROOT / "verification/logout.jfc", home / "logout.jfc")

    def phase(name, action, *, stagger=False):
        return item_trial.run_phase(home, server, brand, action, False, log_name=name,
                                    trace_logout=action != "recipe-player", stagger=stagger)

    seed = phase("seed", "seed")
    expected = phase("transfer", "recipe-player") if args.recover else seed
    results = {}
    order = ["apart", "together"] if args.reverse else ["together", "apart"]
    for name in [*order, "reopen"]:
        sample = phase(name, "read", stagger=name == "apart")
        if args.recover:
            if item_trial.compare({"seed": seed, "recipe-player": expected, "read": sample}, "recipe-player"):
                raise ValueError(f"熔炉移物恢复不符 {name}")
        if (len(expected["items"]) != 14 or sample["items"] != expected["items"]
                or sample["worlds"] != expected["worlds"]):
            raise ValueError(f"物品位置、数量或角色所在世界不符 {name}")
        results[name] = sample["sha256"]
    data = dict(server=brand, program=hashlib.sha256(server.read_bytes()).hexdigest(),
                recovered=args.recover, order=order, groups=len(expected["items"]), logs=results)
    (root / "trial.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("LOGOUT_READS", data, flush=True)
    import logout_report
    logout_report.report(root)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--candidate", type=Path)
    src.add_argument("--official", action="store_true")
    parser.add_argument("--recover", action="store_true", help="另在熔炉填料后只保存角色，中断试验进程")
    parser.add_argument("--reverse", action="store_true", help="先错开退出，再一起退出")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula or (args.official and args.recover):
        parser.error("请确认游戏协议。中断恢复仅验证 CocoHeart 候选")
    run(args)
