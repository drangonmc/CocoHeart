"""同一个插件服务两个地区，西侧下线，东侧只应收到本人的后续提醒。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import re
import select
import socket
import tempfile
import time

import clock_trial
import item_trial
import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import world_trial


def observe(log, proc, port):
    end = time.monotonic() + 135
    with ExitStack() as stack:
        readers = {}
        seen = {}
        dropped = False
        while time.monotonic() < end and proc.poll() is None:
            lines = log.read_text("utf8", errors="replace")
            if "Could not pass event" in lines or "generated an exception" in lines or "Error occurred while enabling" in lines:
                raise RuntimeError(log)
            if "TWIN_READY" not in lines or "Done (" not in lines:
                time.sleep(.1)
                continue
            if not readers:
                if f"Starting Minecraft server on 127.0.0.1:{port}" not in lines:
                    raise ValueError("仅支持回环连接")
                for name in legacy_trial.ACTORS:
                    conn = stack.enter_context(socket.create_connection((player_trial.ADDRESS, port), timeout=10))
                    stream = stack.enter_context(conn.makefile("rb", buffering=0))
                    actor = Actor(conn, port, name)
                    readers[conn] = (name, actor, stream)
                    seen[name] = actor.seen
            for conn in select.select(list(readers), [], [], .05)[0]:
                readers[conn][1].receive(readers[conn][2])
            if "TWIN_DROP" in lines and not dropped:
                conn = next(c for c, (name, _, _) in readers.items() if name == "CocoWest")
                _, west, reader = readers.pop(conn)
                if west.confirmations < 2:
                    raise RuntimeError("西侧玩家没有抵达")
                reader.close()
                conn.close()
                dropped = True
            if dropped and "TWIN_DONE" in lines and all(c.confirmations >= 2 for _, c, _ in readers.values()):
                return seen
    raise TimeoutError(log)


class Actor(player_trial.LocalPlayer):
    def __init__(self, conn, port, name):
        self.seen = []
        super().__init__(conn, port, name=name, player_id=item_trial.profile(name))

    observe_play = clock_trial.ClockClient.observe_play


def run(args):
    launcher, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="twins-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    cp = reference.compile_checks()
    world_trial.prepare(home, "twins")
    users = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(users), "utf8")
    samples = {"ClassicDelay": legacy_trial.sha(plugin_trial.fixture(home, cp, "ClassicDelay", "remind")),
               "PaperTicker": legacy_trial.sha(plugin_trial.fixture(home, cp, "PaperTicker", None, "paper-plugin.yml"))}
    (home / "config" / legacy_trial.FILE).write_text("".join(f"{k} {v}\n" for k, v in samples.items()), "utf8")
    seen, lines, refused = plugin_trial.session(home, launcher, brand, "twins", [], observe, set())
    west, east = seen["CocoWest"], seen["CocoEast"]
    ok = (not refused and "TWIN_DROP tasks=4" in lines and "TWIN_QUIT tasks=2" in lines
          and "TWIN_DONE delayed=0 repeating=1" in lines and west.count("SOON-21") == 1
          and east.count("SOON-42") == 1 and east.count("LATER-42") == 1
          and "CYCLE-21" in west and east.count("CYCLE-42") > 5 and "LATER-21" not in west
          and all(t.endswith("-21") for t in west) and all(t.endswith("-42") for t in east))
    record = dict(program=legacy_trial.sha(launcher), samples=samples, received=seen, passed=ok,
                  events=re.findall(r"TWIN_[^\r\n]+", lines))
    (root / "report.json").write_text(json.dumps(record, indent=2) + "\n", "utf8")
    print("TWIN_RESULT", ok, seen)
    return 0 if ok else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先同意游戏协议")
    raise SystemExit(run(args))
