"""跨地区验证两份带文字辅助类的旧插件，包含一份能自行停止的周期提醒。"""
import argparse
import json
from pathlib import Path
import re
import tempfile
import time

import item_trial
import legacy_trial
import plugin_trial
import reference
import region_trial
import world_trial


class Client(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(v.decode("ascii") for v in re.findall(rb"(?:LIVE|PAIR|STOP)-[0-9]+|EAST-ONLY",
                                                                   packet.getvalue()))


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="cancel-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "cancel")
    profiles = [dict(name=n, uuid=str(item_trial.profile(n))) for n in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(profiles), "utf8")
    samples = {}
    for name, command in (("PersonalClock", None), ("TwoPart", "pair"), ("HiddenCount", "badcount")):
        samples[name] = legacy_trial.sha(plugin_trial.fixture(home, cp, name, command))
    (home / "config" / legacy_trial.FILE).write_text("".join(f"{n} {s}\n" for n, s in samples.items()), "utf8")

    def observe(log, proc, port):
        limit = time.monotonic() + 110
        while True:
            lines = log.read_text("utf8", errors="replace")
            if proc.poll() is not None or time.monotonic() > limit or "generated an exception" in lines:
                raise RuntimeError(log)
            if "CANCEL_READY" in lines and "Done (" in lines:
                if "CANCEL_READY clock=true pair=true" not in lines:
                    return {}
                return legacy_trial.observe(log, proc, port, client_type=Client, ready="CANCEL_READY", done="CANCEL_DONE")
            time.sleep(.1)

    seen, lines, refused = plugin_trial.session(home, server, brand, "cancel", [], observe, samples)
    ok = (refused == ["HiddenCount"] and lines.count("CANCEL_DONE pending=2,1,0 regions=2") == 1)
    for who in legacy_trial.ACTORS:
        messages = seen.get(who, [])
        west = who == "CocoWest"
        stop = "STOP-31" if west else "STOP-42"
        live = "LIVE-11" if west else "LIVE-22"
        pair = "PAIR-11" if west else "PAIR-22"
        ok &= (messages.count(stop) == 1 and messages[-1] == stop and messages.count(pair) == 1
               and messages.count(live) >= 2 and all(m in (live, stop, pair, "EAST-ONLY") for m in messages))
        if west:
            ok &= "EAST-ONLY" not in messages
        else:
            ok &= messages.count("EAST-ONLY") == 1 and messages[messages.index("EAST-ONLY") + 1:].count(live) >= 2
    for name, expected in samples.items():
        if legacy_trial.sha(home / "plugins" / (name + ".jar")) != expected:
            raise ValueError("试验插件文件发生变化")
    record = dict(program=legacy_trial.sha(server), samples=samples, passed=ok, refused=sorted(refused),
                  messages=seen, events=re.findall(r"CANCEL_[^\r\n]+", lines))
    (root / "report.json").write_text(json.dumps(record, indent=2) + "\n", "utf8")
    print("CANCEL_RESULT", ok, sorted(refused), seen)
    return 0 if ok else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要同意游戏协议")
    raise SystemExit(run(args))
