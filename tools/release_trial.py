"""实测停用后长延时任务、回调持有的数据和地区加载要求能否释放。"""
import argparse
import json
from pathlib import Path
import re
import tempfile

import activation_trial
import item_trial
import legacy_trial
import plugin_trial
import reference
import region_trial
import world_trial


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="release-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "release")
    activation_trial.install_owner(home, cp)
    actors = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")

    def observe(log, proc, port):
        return legacy_trial.observe(log, proc, port, ready="RELEASE_READY", done="RELEASE_DONE ")

    _, lines, _ = plugin_trial.session(home, jar, brand, "long", [], observe, set())
    passed = (lines.count("RELEASE_RETIRED callbacks=2 retained=0") == 1 and
              lines.count("RELEASE_STOP payloads=320 handles=256") == 1 and
              lines.count("RELEASE_DONE cancelled=256 retained=0 holds=0 controls=2") == 1)
    data = dict(server=brand, program=legacy_trial.sha(jar), passed=passed,
                events=re.findall(r"RELEASE_[^\r\n]+", lines))
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("RELEASE_RESULT", passed, data["events"])
    return 0 if passed else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    raise SystemExit(run(args))
