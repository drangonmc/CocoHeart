"""核对具体的 SimpleAnnouncer 发行文件。等待两次真实广播和停用后的完整间隔。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import tempfile
import time
from zipfile import ZipFile, ZipInfo

import item_trial
import legacy_trial
import plugin_trial
import reference
import region_trial
import world_trial


class Client(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(s.decode("ascii") for s in re.findall(
                rb"BULLETIN-(?:START|STOP)|REAL-NOTICE", packet.getvalue()))


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="bulletin-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "bulletin")
    actors = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")
    items = json.loads((reference.ROOT / "verification/publisher-plugins.json").read_text("utf8"))
    data = next(p for p in items if p["slug"] == "simpleannouncer")
    dest = home / "plugins/SimpleAnnouncer.jar"
    shutil.copyfile(args.plugins / "simpleannouncer.jar", dest)
    if hashlib.sha512(dest.read_bytes()).hexdigest() != data["sha512"] or legacy_trial.sha(dest) != data["sha256"]:
        raise ValueError("发布文件与登记版本不符")
    if args.altered:
        # 只改变临时副本的无关文本，即便确认了新指纹，原版本适配也不能沿用。
        with ZipFile(dest, "a") as sample:
            sample.writestr(ZipInfo("sample-only.txt"), "different release")
    fingerprint = legacy_trial.sha(dest)
    folder = home / "plugins/SimpleAnnouncer"
    (folder / "SimpleAnnouncementsConfig").mkdir(parents=True)
    (folder / "config.yml").write_text("frequency: 1\n", "utf8")
    (folder / "SimpleAnnouncementsConfig/config.txt").write_text("GOLD,REAL-NOTICE\n", "utf8")
    if args.reviewed:
        (home / "config" / legacy_trial.FILE).write_text("SimpleAnnouncer " + fingerprint + "\n", "utf8")

    def observe(log, proc, port):
        end = time.monotonic() + 135
        while time.monotonic() < end and proc.poll() is None:
            lines = log.read_text("utf8", errors="replace")
            if "Error occurred while enabling" in lines or "generated an exception" in lines:
                raise RuntimeError(log)
            if "Done (" in lines and "BULLETIN_READY" in lines:
                if "BULLETIN_READY active=false" in lines:
                    return {}
                return legacy_trial.observe(log, proc, port, client_type=Client, ready="BULLETIN_READY",
                                            done="BULLETIN_DONE", timeout=330)
            time.sleep(.1)
        raise TimeoutError(log)

    seen, lines, refused = plugin_trial.session(home, server, brand, "notice", [], observe, {"SimpleAnnouncer"})
    if args.reviewed and not args.altered:
        ok = (not refused and len(seen) == 2 and lines.count("BULLETIN_DONE ") == 1
              and all(s == ["BULLETIN-START", "REAL-NOTICE", "REAL-NOTICE", "BULLETIN-STOP"] for s in seen.values()))
    else:
        ok = refused == ["SimpleAnnouncer"] and seen == {}
    ok &= legacy_trial.sha(dest) == fingerprint and legacy_trial.sha(args.plugins / "simpleannouncer.jar") == data["sha256"]
    out = dict(program=legacy_trial.sha(server), plugin=fingerprint, altered=args.altered, passed=ok, reviewed=args.reviewed,
               seen=seen, refused=refused, events=re.findall(r"BULLETIN_[^\r\n]+", lines))
    (root / "report.json").write_text(json.dumps(out, indent=2) + "\n", "utf8")
    print("BULLETIN_RESULT", out)
    return 0 if ok else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--candidate", type=Path)
    src.add_argument("--official", action="store_true")
    parser.add_argument("--plugins", type=Path, default=reference.WORK / "nineF-catalog")
    parser.add_argument("--reviewed", action="store_true")
    parser.add_argument("--altered", action="store_true", help="只改临时副本的无关文字并确认新指纹")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if args.altered and not args.reviewed:
        parser.error("--altered 对照需同时指定 --reviewed")
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    raise SystemExit(run(args))
