"""独立世界反复登录与离线。按秒计时，最后正常停用试验插件并关服。"""
import argparse
import json
from pathlib import Path
import re
import select
import socket
import tempfile
import time

import clock_trial
import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import world_trial


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="soak-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "soak")
    profile = [dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]
    (home / "whitelist.json").write_text(json.dumps(profile), "utf8")
    samples = {"ClassicDelay": legacy_trial.sha(plugin_trial.fixture(home, cp, "ClassicDelay", "remind")),
               "PaperTicker": legacy_trial.sha(plugin_trial.fixture(home, cp, "PaperTicker", None, "paper-plugin.yml"))}
    (home / "config" / legacy_trial.FILE).write_text("".join(f"{k} {v}\n" for k, v in samples.items()), "utf8")

    def observe(log, proc, port):
        with log.open("r", encoding="utf8", errors="replace") as stream:
            window = ""

            def wait(marker, client=None, conn=None, packets=None):
                nonlocal window
                deadline = time.monotonic() + 120
                while marker not in window:
                    if proc.poll() is not None or time.monotonic() > deadline:
                        raise TimeoutError(f"{marker} {log}")
                    if client is None:
                        time.sleep(.08)
                    elif select.select([conn], [], [], .05)[0]:
                        client.receive(packets)
                    window = (window + stream.read())[-65536:]
                    if "Could not pass event" in window or "generated an exception" in window:
                        raise RuntimeError(f"试验异常 {log}")

            wait("SOAK_READY")
            wait("Done (")
            if f"Starting Minecraft server on 127.0.0.1:{port}" not in window:
                raise RuntimeError("未核实回环地址")
            start = time.monotonic()
            n = 0
            while True:
                n += 1
                with socket.create_connection((player_trial.ADDRESS, port), timeout=10) as conn, conn.makefile("rb", buffering=0) as packets:
                    client = clock_trial.ClockClient(conn, port)
                    wait(f"SOAK_LEAVE {n} pending=5", client, conn, packets)
                    if (client.confirmations < 1 or client.seen.count(f"SOON-{n}") != 4
                            or f"CYCLE-{n}" not in client.seen
                            or any(m not in (f"SOON-{n}", f"CYCLE-{n}") for m in client.seen)):
                        raise ValueError(f"消息归属不符 {n} {client.seen}")
                    final = time.monotonic() - start >= args.seconds
                    if final:
                        (home / "finish.trial").touch()
                if final:
                    wait(f"SOAK_DONE {n} pending=0 listeners=0")
                    return n, round(time.monotonic() - start, 2)
                wait(f"SOAK_NEXT {n} pending=0")
                if n == 1 or n % 25 == 0:
                    print("SOAK_PROGRESS", n, round(time.monotonic()-start), flush=True)
                time.sleep(1)

    (rounds, elapsed), lines, _ = plugin_trial.session(home, server, brand, "soak", [], observe, set())
    observed = [dict(round=int(n), retained=int(count), heapBytes=int(heap))
                for n, count, heap in re.findall(r"SOAK_SAMPLE round=(\d+) live=(\d+) heap=(\d+)", lines)]
    if len(re.findall("SOAK_LEAVE ", lines)) != rounds or len(re.findall("SOAK_NEXT ", lines)) != rounds - 1:
        raise ValueError("检查点数量不一致")
    data = dict(program=legacy_trial.sha(server), samples=samples, seconds=elapsed, rounds=rounds,
                pendingAfterQuit=0, listenersAfterStop=0, observations=observed)
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("SOAK_RESULT", elapsed, rounds, observed[-1])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--seconds", type=int, default=1200)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula or args.seconds < 1:
        parser.error("请先同意游戏协议并指定正的持续秒数")
    run(args)
