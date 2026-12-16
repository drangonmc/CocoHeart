"""在三个独立地区同时操作，两个试验插件故障后正常重启并检查三个背包与木桶。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile
import shutil

import legacy_trial

import item_trial
import living_trial
import player_trial
import reference
import region_trial
import world_trial


def install_messages(root, home, cp):
    staging = root / "fixtures"
    (staging / "plugins").mkdir(parents=True)
    hashes = legacy_trial.fixtures(root, staging, cp)
    rows = []
    for name in legacy_trial.GOOD:
        jar = name + ".jar"
        shutil.copyfile(staging / "plugins" / jar, home / "plugins" / jar)
        rows.append(name + " " + hashes[name])
    (home / "config" / legacy_trial.FILE).write_text("\n".join(rows) + "\n", "utf8")
    (home / "messages.trial").touch()
    return {n: hashes[n] for n in legacy_trial.GOOD}


def scenario(server, brand, name, messages, cp):
    root = Path(tempfile.mkdtemp(prefix="outage-" + name + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "outage")
    roles = ("CocoWest", "CocoEast", "CocoOther")
    profiles = [dict(name=role, uuid=str(item_trial.profile(role))) for role in roles]
    (home / "whitelist.json").write_text(json.dumps(profiles), "utf8")
    config = home / "config/paper-global.yml"
    workers = 2 if name == "full" else 3
    settings = config.read_text("utf8")
    if settings.count("threads: 3") != 1:
        raise ValueError("试验线程设置改变")
    config.write_text(settings.replace("threads: 3", f"threads: {workers}"), "utf8")
    result = {"scenario": name, "workers": workers, "sha256": hashlib.sha256(server.read_bytes()).hexdigest()}
    if messages:
        result["messages"] = install_messages(root, home, cp)
    for phase in ("outage-" + name, "outage-read"):
        port = player_trial.configure_port(home)
        marker = "OUTAGE_DONE " + phase + " "

        def session(log, process):
            if not messages:
                return living_trial.observe_pair(log, port, process, marker, roles)
            seen = legacy_trial.observe(log, process, port, actors=roles, ready="Done (", done=marker)
            for who, replies in seen.items():
                other = who == "CocoOther"
                wanted = ["WELCOME-" + who, "PING-" + who, "RULES-CocoOther" if other else "RULES-DENIED"]
                if other and phase == "outage-free":
                    wanted.append("LEVEL-CocoOther")
                if sorted(re.sub(r"-[0-9]+$", "", r) for r in replies) != sorted(wanted):
                    raise ValueError(f"旧插件回复错人、缺失或重复 {who} {replies}")
            result[phase] = seen

        lines = region_trial.launch(home, server, brand, phase, False, marker=marker, session=session)
        matches = re.findall(re.escape(marker) + r"regions=3 faults=(\d+) during=(\d+) sharedWait=(true|false) "
                             r"west=13 east=17 other=9 slot=(\d+)", lines)
        if len(matches) != 1:
            raise ValueError(f"清点不完整 {root}")
        faults, during, waited, slot = matches[0]
        failed = sorted(re.findall(r"OUTAGE_FAULT (west|east)", lines))
        if phase == "outage-read":
            if failed or faults != "0" or slot != result["slot"]:
                raise ValueError(f"重新开服后归属或格位不符 {root}")
            result["reopened"] = True
        else:
            if failed != ["east", "west"] or faults != "2" or "isolated outage" not in lines:
                raise ValueError(f"两个故障没有按计划出现 {root}")
            result.update(during=int(during), waited=waited == "true", slot=slot, failed=failed)
        print("OUTAGE_RESULT", phase, matches[0], flush=True)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--case", choices=("free", "full", "shared", "all"), default="all")
    parser.add_argument("--messages", action="store_true", help="同时启用四份消息试验插件")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先同意游戏使用协议")
    launcher, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    for name in (("free", "full", "shared") if args.case == "all" else (args.case,)):
        scenario(launcher, brand, name, args.messages, cp)
