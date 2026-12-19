"""在两个真实地区核对 TP Spawn 的冷却记录、回复、玩家位置和物品。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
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
            raw = packet.getvalue()
            for key, marker in ((b"You went to the world", "spawn"), (b"You must wait", "wait"),
                                (b"permission to teleport", "deny")):
                if key in raw:
                    self.seen.append(marker)


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    catalog = json.loads((reference.ROOT / "verification/publisher-plugins.json").read_text("utf8"))
    data = next(p for p in catalog if p["slug"] == "tp-spawn")
    source = args.plugins / "tp-spawn.jar"
    if hashlib.sha512(source.read_bytes()).hexdigest() != data["sha512"] or legacy_trial.sha(source) != data["sha256"]:
        raise ValueError("TP Spawn 发行文件不符")
    if args.fixed:
        source = args.fixed
        if legacy_trial.sha(source) not in ("8a30b13843cae594f367e6b49e4e549e660682767728b6f109156567080f8ab1",
                                           "1ca390ff43603ac9038c4607901405f457e6002cb3e350002ced5c2a69025eb1"):
            raise ValueError("独立试验包指纹不符")
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="cooldown-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "cooldown")
    actors = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")
    folder = home / "plugins" / data["name"]
    folder.mkdir()
    (folder / "config.yml").write_text("cooldown: 60\nteleport-sound: false\n", "utf8")
    dest = home / "plugins/TPspawn.jar"
    shutil.copyfile(source, dest)
    before = legacy_trial.sha(dest)
    if before != legacy_trial.sha(source):
        raise ValueError("试验副本校验失败")
    options = ["-Dtrial.edges=" + str(args.edges).lower(), f"-Dtrial.rounds={args.rounds}", "-Dtrial.stagger=" + str(args.stagger).lower()]

    def observe(log, proc, port):
        return legacy_trial.observe(log, proc, port, client_type=Client, ready="COOLDOWN_READY ",
                                    done="COOLDOWN_DONE ", timeout=170 + 8 * args.rounds)

    seen, lines, _ = plugin_trial.session(home, server, brand, "commands", options, observe, set())
    rows = re.findall(r"COOLDOWN_CHECK (\d+) (\w+) entry=(true|false) returned=(true|false)", lines)
    if (sorted((int(n), who) for n, who, _, _ in rows) != sorted((n, who) for n in range(1, args.rounds + 1)
                                                                for who in legacy_trial.ACTORS)
            or lines.count(f"COOLDOWN_DONE rounds={args.rounds}") != 1 or legacy_trial.sha(dest) != before):
        raise ValueError("命令次数或文件校验未通过")
    edges = re.findall(r"COOLDOWN_EDGE (\w+) age=(\d+) bypass=(true|false)", lines)
    if args.edges and sorted((who, int(age) < 60000, flag) for who, age, flag in edges) != [
            ("CocoEast", False, "false"), ("CocoWest", True, "true")]:
        raise ValueError("免等待权限或自然到期操作异常")
    for who in legacy_trial.ACTORS:
        expected = ["deny"]
        for _, name, _, returned in sorted(rows, key=lambda r: int(r[0])):
            if name == who:
                expected.extend(["spawn", "spawn" if returned == "true" else "wait"])
        if args.edges:
            expected.append("spawn")
        if expected != seen[who]:
            raise ValueError(f"客户端或位置不符 {who} {seen[who]} {expected}")
    missed = [(int(n), who) for n, who, entry, _ in rows if entry == "false"]
    repeated = [(int(n), who) for n, who, _, returned in rows if returned == "true"]
    result = dict(server=brand, program=legacy_trial.sha(server), plugin=before, rounds=args.rounds,
                  stagger=args.stagger, edges=edges, table=re.search(r"COOLDOWN_READY ([\w.]+)", lines)[1],
                  missing=missed, repeated=repeated, messages=seen, passed=not missed and not repeated)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("COOLDOWN_RESULT", result["table"], args.rounds, "missing", missed, "repeated", repeated)
    return 0 if result["passed"] else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--candidate", type=Path)
    src.add_argument("--official", action="store_true")
    parser.add_argument("--plugins", type=Path, default=reference.WORK / "nineF-catalog")
    parser.add_argument("--fixed", type=Path, help="使用本轮指定指纹的独立修订包")
    parser.add_argument("--edges", action="store_true", help="最后一轮再验免等待权限和自然到期")
    parser.add_argument("--rounds", type=int, default=12)
    parser.add_argument("--stagger", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula or not 1 <= args.rounds <= 60:
        parser.error("请确认游戏协议，轮数范围 1 至 60")
    raise SystemExit(run(args))
