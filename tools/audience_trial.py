"""核对两名普通玩家是否真正收到默认公告。"""
import argparse
import json
from pathlib import Path
import re
import tempfile

import item_trial
import legacy_trial
import plugin_trial
import reference
import region_trial
import world_trial


class Client(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(i.decode("ascii") for i in re.findall(rb"AUD-(?:FIRST|SECOND|CANCEL|LAST)", packet.getvalue()))


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="audience-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "audience")
    users = [dict(name=n, uuid=str(item_trial.profile(n))) for n in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(users), "utf8")

    def watch(log, proc, port):
        return legacy_trial.observe(log, proc, port, client_type=Client, ready="AUDIENCE_READY", done="AUDIENCE_DONE")

    seen, lines, _ = plugin_trial.session(home, server, brand, "receive", [], watch, set())
    checks = re.findall(r"AUDIENCE_DEFAULT [^\r\n]+", lines)
    ok = (lines.count("AUDIENCE_DONE defaults=true") == 1 and len(checks) == 5
          and seen["CocoWest"] == ["AUD-FIRST", "AUD-LAST"]
          and seen["CocoEast"] == ["AUD-FIRST", "AUD-SECOND", "AUD-LAST"])
    data = dict(program=legacy_trial.sha(server), defaults=checks, received=seen, passed=ok)
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("AUDIENCE_RESULT", ok, checks, seen)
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
