"""验证两款原生声明支持 Folia 的公开插件。使用核验过的发布文件，绝不写服主的插件目录。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import tempfile

import item_trial
import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import world_trial


class Client(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(s.decode("ascii") for s in re.findall(
                rb"CHECK-(?:START|ON|STOP)|COCO-NOTICE", packet.getvalue()))


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="publisher-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "publisher")
    actors = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")
    catalog = json.loads((reference.ROOT / "verification/publisher-plugins.json").read_text("utf8"))
    data = next(p for p in catalog if p["slug"] == args.case)
    folder = home / "plugins" / data["name"]
    folder.mkdir()
    dest = home / "plugins" / (data["name"] + ".jar")
    shutil.copyfile(args.plugins / (args.case + ".jar"), dest)
    if (hashlib.sha512(dest.read_bytes()).hexdigest() != data["sha512"]
            or legacy_trial.sha(dest) != data["sha256"] or not data["declaresFolia"]):
        raise ValueError("发布文件与登记版本不符")
    notice = args.case == "mintautobroadcast"
    config = ("interval-seconds: 1\nannouncement-sound:\n  enabled: false\nannouncements:\n  '1':\n    - 'COCO-NOTICE'\n"
              if notice else "cooldown: 60\nteleport-sound: false\n")
    (folder / "config.yml").write_text(config, "utf8")

    def observe(log, proc, port):
        return legacy_trial.observe(log, proc, port, client_type=Client, ready="PUBLISH_READY ", done="PUBLISH_DONE ")

    seen, lines, _ = plugin_trial.session(home, server, brand, "operation", ["-Dcocoheart.sample=" + data["name"]], observe, set())
    passed = (lines.count("PUBLISH_DONE ") == 1 and legacy_trial.sha(dest) == data["sha256"])
    if notice:
        for who, received in seen.items():
            if any(received.count(marker) != 1 for marker in ("CHECK-START", "CHECK-ON", "CHECK-STOP")):
                raise ValueError("消息阶段未完成")
            start, on, end = (received.index(m) for m in ("CHECK-START", "CHECK-ON", "CHECK-STOP"))
            first = received[start + 1:on].count("COCO-NOTICE")
            passed &= (start < on < end and (first == 0 if who == "CocoWest" else first >= 2)
                       and received[on + 1:end].count("COCO-NOTICE") >= 2
                       and "COCO-NOTICE" not in received[end + 1:])
    else:
        passed &= sorted(re.findall(r"PUBLISH_SPAWN (\w+) denied=true arrived=true cooldown=true", lines)) == sorted(legacy_trial.ACTORS)
    result = dict(server=brand, program=legacy_trial.sha(server), sample=args.case, plugin=data["sha256"],
                  messages=seen, events=re.findall(r"PUBLISH_[^\r\n]+", lines), passed=passed)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("PUBLISH_RESULT", args.case, passed, seen)
    return 0 if passed else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--candidate", type=Path)
    src.add_argument("--official", action="store_true")
    parser.add_argument("--case", choices=("tp-spawn", "mintautobroadcast"), required=True)
    parser.add_argument("--plugins", type=Path, default=reference.WORK / "nineF-catalog")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    raise SystemExit(run(args))
