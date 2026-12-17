"""四次跨世界传送时保留一项真实旧写入，在正常补存及快速重登两种情况下重开核对。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import re
import select
import socket
import subprocess
import sys
import tempfile
import time

import item_trial
import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import world_trial

NAMES = ("CocoTrial", "CocoEast")


class Client(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(x.decode() for x in re.findall(rb"(?:SOON|LATER|CYCLE|FRESH)-[0-9]+", packet.getvalue()))


def observe(log, proc, port, reconnect, *, reopen=False, cut=False):
    deadline = time.monotonic() + 120
    clients, records = {}, []
    with ExitStack() as stack:
        def connect(name):
            sock = stack.enter_context(socket.create_connection((player_trial.ADDRESS, port), timeout=10))
            stream = stack.enter_context(sock.makefile("rb", buffering=0))
            client = Client(sock, port, name)
            clients[sock] = (client, stream)
            records.append(client.seen)
            return sock

        def pump(marker):
            while time.monotonic() < deadline and proc.poll() is None:
                lines = log.read_text("utf8", errors="replace")
                if any(phrase in lines for phrase in (" ERROR]", "FATAL]", "generated an exception", "Could not pass event")):
                    raise RuntimeError(f"试验报错 {log}")
                if marker in lines and all(c.confirmations for c, _ in clients.values()):
                    return
                if not clients:
                    time.sleep(.04)
                    continue
                for sock in select.select(list(clients), [], [], .03)[0]:
                    client, stream = clients[sock]
                    client.receive(stream)
            raise TimeoutError(f"未完成 {marker} {log}")

        pump("TRANSIT_READY")
        pump("Done (")
        if f"Starting Minecraft server on 127.0.0.1:{port}" not in log.read_text("utf8", errors="replace"):
            raise ValueError("未确认回环地址")
        main = connect(NAMES[0])
        connect(NAMES[1])
        if reopen:
            pump("TRANSIT_READ ")
            return
        if reconnect:
            pump("TRANSIT_LEAVE")
            clients.pop(main)[1].close()
            main.close()
            connect(NAMES[0])
        pump("TRANSIT_CUT " if cut else "TRANSIT_DONE ")
        # 保持玩家在线，只中断本轮创建的独立进程，防止正常退出时的保存掩盖旧档覆盖。
        proc.kill()
        proc.wait(timeout=20)
    return records


def exercise(home, jar, brand, reconnect, cut):
    port = player_trial.configure_port(home)
    log = home.parent / "exercise.log"
    cmd = ["java", "-Xmx2500M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false", "-Dterminal.ansi=false"]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as out:
        proc = subprocess.Popen([*cmd, "-jar", jar, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                stdout=out, stderr=subprocess.STDOUT)
        try:
            records = observe(log, proc, port, reconnect, cut=cut)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    lines = log.read_text("utf8", errors="replace")
    if ("Stopping server" in lines or f"Loading {brand} {reference.VERSION}-" not in lines
            or lines.count("TRANSIT_CROSSED worlds=4 held=true delayed=0 recurring=2") != 1
            or lines.count("TRANSIT_CUT lastConfirmed=11" if cut else "TRANSIT_DONE ") != 1 or any("LATER-" in text for row in records for text in row)
            or records[0].count("SOON-37") != 1 or "CYCLE-57" not in records[1]):
        raise ValueError(f"中断位置或消息不符 {records}")
    if reconnect:
        if (records[2] != ["FRESH-43"] or "TRANSIT_QUIT pending=true recurring=1" not in lines
                or "TRANSIT_RELEASE requests=2 joined=1" not in lines):
            raise ValueError(f"旧会话未隔离 {records}")
    return records, lines


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="handover-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "handover")
    if args.reconnect:
        (home / "reconnect.trial").touch()
    if args.cut:
        (home / "cut.trial").touch()
    roles = [dict(name=name, uuid=str(item_trial.profile(name))) for name in NAMES]
    (home / "whitelist.json").write_text(json.dumps(roles), "utf8")
    samples = {"ClassicDelay": legacy_trial.sha(plugin_trial.fixture(home, cp, "ClassicDelay", "remind")),
               "PaperTicker": legacy_trial.sha(plugin_trial.fixture(home, cp, "PaperTicker", None, "paper-plugin.yml"))}
    (home / "config" / legacy_trial.FILE).write_text("".join(f"{k} {v}\n" for k, v in samples.items()), "utf8")
    records, lines = exercise(home, jar, brand, args.reconnect, args.cut)
    (home / "read.trial").touch()
    _, read, _ = plugin_trial.session(home, jar, brand, "restart", [],
                                     lambda log, proc, port: observe(log, proc, port, False, reopen=True), set())
    expected = 11 if args.cut else 43 if args.reconnect else 37
    if read.count(f"TRANSIT_READ main={expected} peer=57") != 1:
        raise ValueError("重启后数据不符")
    result = dict(program=legacy_trial.sha(jar), reconnect=args.reconnect, cut=args.cut, samples=samples,
                  messages=records, events=re.findall(r"TRANSIT_[^\r\n]+", lines + read))
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("TRANSIT_RESULT", result["events"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--reconnect", action="store_true")
    mode.add_argument("--cut", action="store_true", help="最后一次确认后让新保存保持排队，验证恢复边界")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    run(args)
