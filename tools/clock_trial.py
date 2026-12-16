"""隔离服试验。使用同一测试身份验证离线、重新登录、换地区与插件停用。"""
import argparse
import json
from pathlib import Path
import re
import select
import socket
import tempfile
import time

import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import world_trial


class ClockClient(player_trial.LocalPlayer):
    def __init__(self, conn, port):
        self.seen = []
        super().__init__(conn, port)

    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(m.decode("ascii") for m in re.findall(rb"(?:SOON|CYCLE|LATER)-[0-9]+|STOP-MARK", packet.getvalue()))


def lifecycle(log, proc, port):
    deadline = time.monotonic() + 135

    def status():
        lines = log.read_text("utf8", errors="replace")
        if (proc.poll() is not None or time.monotonic() > deadline or "generated an exception" in lines
                or "Could not pass event" in lines or "Error occurred while enabling" in lines or "Exception in thread" in lines):
            raise RuntimeError(f"试验未完成 {log}")
        return lines

    while "CLOCK_READY" not in status() or "Done (" not in status():
        time.sleep(.1)
    if "CLOCK_READY active=false" in status():
        return []
    if f"Starting Minecraft server on 127.0.0.1:{port}" not in status():
        raise ValueError("未确认隔离地址")
    sessions = []
    for stage in ["CLOCK_LEAVE", "CLOCK_DONE"]:
        with socket.create_connection((player_trial.ADDRESS, port), timeout=10) as conn, conn.makefile("rb", buffering=0) as stream:
            client = ClockClient(conn, port)
            while stage not in status():
                if select.select([conn], [], [], .05)[0]:
                    client.receive(stream)
            sessions.append(client.seen)
            if not client.confirmations:
                raise ValueError("角色未抵达")
        if stage == "CLOCK_LEAVE":
            while "CLOCK_GONE pending=0" not in status():
                time.sleep(.1)
    return sessions


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="clock-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "clock")
    (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]), "utf8")
    hashes = {}
    for name in ("ClassicDelay", "PaperTicker", "NoAudience", "ClockGift", "TaskHandle"):
        kind = "paper-plugin.yml" if name == "PaperTicker" else "plugin.yml"
        file = plugin_trial.fixture(home, cp, name, "remind" if name == "ClassicDelay" else None, kind)
        hashes[name] = legacy_trial.sha(file)
    (home / "config" / legacy_trial.FILE).write_text("".join(f"{n} {h}\n" for n, h in hashes.items()), "utf8")
    sessions, lines, refused = plugin_trial.session(home, server, brand, "move", [], lifecycle, hashes)
    for name, digest in hashes.items():
        if legacy_trial.sha(home / "plugins" / (name + ".jar")) != digest:
            raise ValueError("样本被改写")
    ok = False
    if len(sessions) == 2:
        first, second = sessions
        ok = (set(refused) == {"NoAudience", "ClockGift", "TaskHandle"}
              and first.count("SOON-10") == 1 and "CYCLE-10" in first and not any(r.startswith("LATER") for r in first)
              and [r for r in second if r.startswith("SOON")] == ["SOON-1", "SOON-4"]
              and [r for r in second if r.startswith("LATER")] == ["LATER-3"]
              and all(t in second for t in ("CYCLE-1", "CYCLE-2", "CYCLE-3"))
              and not any(r.endswith("-10") for r in second)
              and second.count("STOP-MARK") == 1 and second[-1] == "STOP-MARK"
              and "CLOCK_QUIT pending=0 queued=0" in lines and lines.count("CLOCK_DONE ") == 1)
    record = dict(program=legacy_trial.sha(server), samples=hashes, refused=sorted(refused),
                  messages=sessions, passed=ok, events=re.findall(r"CLOCK_[^\r\n]+", lines))
    (root / "report.json").write_text(json.dumps(record, indent=2) + "\n", "utf8")
    print("CLOCK_RESULT", ok, sorted(refused), sessions)
    return 0 if ok else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先同意游戏协议")
    raise SystemExit(run(args))
