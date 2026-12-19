"""核对一次 Bukkit 异步玩家传送是否在原地区发出一次事件并尊重取消或改写。"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile

import item_trial
import legacy_trial
import plugin_trial
import reference
import region_trial
import storage_trial


def observe(log, process, port):
    return legacy_trial.observe(log, process, port, actors=("CocoWest",), ready="EVENT_READY",
                                done="EVENT_DONE ", confirmations=1, timeout=100)


def run(args):
    root = Path(tempfile.mkdtemp(prefix="teleport-event-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    server, brand = region_trial.select_server(args.candidate)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_event")
    (home / "whitelist.json").write_text(json.dumps([dict(name="CocoWest", uuid=str(item_trial.profile("CocoWest")))]), "utf8")
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "utf8")
    plugins = home / "plugins"
    plugins.mkdir()
    cp = reference.classpath()
    classes = root / "classes"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d", classes,
                    reference.ROOT / "verification/teleport/TeleportTrial.java"], check=True)
    with ZipFile(plugins / "teleport-trial.jar", "x") as jar:
        jar.writestr("plugin.yml", "name: CocoTeleportTrial\nversion: '1'\napi-version: '26.3'\n"
                     "main: cn.hotcoco.cocoheart.verify.TeleportTrial\nfolia-supported: true\n")
        for file in sorted(classes.rglob("*.class")):
            jar.write(file, file.relative_to(classes).as_posix())
    info = dict(program=legacy_trial.sha(server), brand=brand, old=args.expect_old, phases={})
    for phase in ("live", "read", "again"):
        _, lines, _ = plugin_trial.session(home, server, brand, phase, [
            "-Dtrial.previous=" + str(args.expect_old).lower(), "-Dtrial.read=" + str(phase != "live").lower()],
            observe, set())
        signals = re.findall(r"EVENT_RESULT ([a-z-]+) events=(\d+) accepted=(true|false) atExpected=(true|false)"
                             r" sameOwner=(true|false) nestedRejected=(true|false)", lines)
        expected = "EVENT_DONE live count=14 slot17=13" if phase == "live" else "EVENT_DONE read slot17=13"
        if lines.count(expected) != 1 or "EVENT_FAILED" in lines or len(signals) != (14 if phase == "live" else 0):
            raise ValueError("传送完成通知或背包检查失败")
        result = dict(log=legacy_trial.sha(root / (phase + ".log")), slot17=13, otherSlots=0, cleanExit=True)
        if signals:
            if len(set(s[0] for s in signals)) != 14:
                raise ValueError("重复场景")
            result["cases"] = {}
            for case, events, accepted, at, same, nested in signals:
                refused = case.startswith(("cancel", "invalid")) or case == "recursive"
                if (int(events) != (0 if args.expect_old else 1) or (accepted == "true") != (args.expect_old or not refused)
                        or at != "true" or (case == "allow-far" and same != "false")
                        or (case == "recursive" and (nested == "true") == args.expect_old)):
                    raise ValueError("传送事件或落点不符 " + case)
                result["cases"][case] = dict(events=int(events), accepted=accepted == "true", atExpected=at == "true",
                                             sameOwner=same == "true", nestedRejected=nested == "true")
        info["phases"][phase] = result
        (root / "report.json").write_text(json.dumps(info, indent=2) + "\n", "utf8")
        print("EVENT_PHASE", phase, len(signals), flush=True)
    print("TELEPORT_EVENT_OK", brand, "old" if args.expect_old else "guarded", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    parser.add_argument("--expect-old", action="store_true")
    parser.add_argument("--accept-eula", required=True, action="store_true")
    run(parser.parse_args())
