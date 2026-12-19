"""隔离试验服跨地区、跨维度开窗传送与光标归属。只使用新建白名单世界。"""
import argparse
import json
from pathlib import Path
import tempfile

import item_trial
import legacy_trial
import reference
import region_trial
import trade_trial
import world_trial


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="window-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "window")
    actor = "CocoWest"
    (home / "whitelist.json").write_text(json.dumps([dict(name=actor, uuid=str(item_trial.profile(actor)))]), "utf8")
    data = dict(program=legacy_trial.sha(jar), brand=brand, case=args.case, phases={})
    for phase in ("seed", "live", "read", "again"):
        events = trade_trial.phase(home, jar, args.case, phase, False, actors=(actor,))
        result, = [s for s in events if s.startswith("TRADE_DONE " + phase + " ")]
        path = root / (phase + ".log")
        lines = path.read_text("utf8", errors="replace")
        row = dict(log=legacy_trial.sha(path), result=result)
        if phase != "seed":
            row.update(returnedMenu="WINDOW_RESULT opened=true" in lines,
                       closedAtSource="WINDOW_CLOSED oldOwner=true" in lines)
        data["phases"][phase] = row
        (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
        print(result, flush=True)
        if phase == "seed":
            if not result.endswith(" seed placed"):
                raise ValueError("没有初始物品")
            continue
        held = args.case.startswith("held")
        expected = "source=0 bag=13" if held else "source=13 bag=0"
        if f"old=false viewers=0 {expected} cursor=0 fresh=true" not in result:
            raise ValueError("旧窗口、查看者或物品归属异常")
        if phase == "live" and (row["returnedMenu"] != held or row["closedAtSource"] != held
                                or not result.endswith("opens=1 closes=" + ("1" if held else "0"))):
            raise ValueError("开关事件或到达时机不符")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--case", choices=[kind + "-" + move for kind in ("opening", "bukkit", "nested", "held")
                                          for move in ("region", "world")], required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
