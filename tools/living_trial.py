"""让本地测试角色进入新世界，观察宠物、村民和自然刷怪。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import re
import select
import socket
import struct
import tempfile
import time

import item_trial
import player_trial
import reference
import region_trial
import storage_trial
import world_trial


class GuardClient(player_trial.LocalPlayer):
    def __init__(self, *args, **kwargs):
        self.notice = False
        super().__init__(*args, **kwargs)

    def observe_play(self, kind, packet):
        if kind == 124:
            message = packet.getvalue()
            reasons = ("你没有权限操作这个容器", "暂时无法确认容器权限",
                       "You do not have permission", "Container permissions unavailable")
            if any(reason.encode("utf8") in message for reason in reasons):
                self.notice = True


def observe_pair(log, port, process, marker, names):
    deadline = time.monotonic() + 115
    with ExitStack() as stack:
        clients = {}
        drag_sent = False
        while time.monotonic() < deadline and process.poll() is None:
            text = log.read_text(encoding="utf-8", errors="replace")
            if storage_trial.has_errors(text) or "generated an exception" in text:
                raise RuntimeError(f"双地区测试异常 {log}")
            if "Done (" not in text:
                time.sleep(0.1)
                continue
            if not clients:
                if f"Starting Minecraft server on {player_trial.ADDRESS}:{port}" not in text:
                    raise RuntimeError("未确认测试服监听地址")
                for name in names:
                    conn = stack.enter_context(socket.create_connection((player_trial.ADDRESS, port), timeout=10))
                    stream = stack.enter_context(conn.makefile("rb", buffering=0))
                    client_type = GuardClient if "guard" in marker or "boundary" in marker else player_trial.LocalPlayer
                    client = client_type(conn, port, name=name, player_id=item_trial.profile(name))
                    clients[conn] = (client, stream)
            if "boundary" in marker and not drag_sent:
                window = re.search(r"\[CocoHeartBoundaryTrial\] BOUNDARY_DRAG (\d+) (\d+)", text)
                if window:
                    # 第一个登录角色 CocoWest 拿起物品，开始拖动，选中两格后松开。
                    owner = next(iter(clients.values()))[0]
                    header = b"".join(player_trial.number(int(value)) for value in window.groups())
                    for slot, button, mode in [(2, 0, 0), (-999, 0, 5), (3, 1, 5), (4, 1, 5), (-999, 2, 5)]:
                        owner.send(18, header + struct.pack(">hb", slot, button) + player_trial.number(mode) + bytes([0, 0]))
                    drag_sent = True
            for conn in select.select(list(clients), [], [], 0.05)[0]:
                client, stream = clients[conn]
                client.receive(stream)
            if marker in text and all(client.confirmations >= 2
                    and (not isinstance(client, GuardClient) or client.notice) for client, _ in clients.values()):
                return
    raise TimeoutError(f"两地角色未全部完成 {log}")


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix=args.case + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, args.case)
    port = player_trial.configure_port(home)
    names = ("CocoWest", "CocoEast") if args.case in ("ecology", "guard", "boundary") else (player_trial.NAME,)
    profile = [{"name": name, "uuid": str(item_trial.profile(name))} for name in names]
    (home / "whitelist.json").write_text(json.dumps(profile), encoding="utf-8")
    marker = "WORLD_TRIAL_DONE " + args.case + " "

    def session(log, process):
        if len(names) == 2:
            return observe_pair(log, port, process, marker, names)
        confirmations = player_trial.connect(log, port, "observe", process, marker=marker, timeout=110)
        if confirmations < 2:
            raise ValueError("未收到玩家抵达测试点的确认")

    phase = args.deny or ("safety" if args.safety else "natural" if args.natural else args.case)
    lines = region_trial.launch(home, server, brand, phase, False, marker=marker, session=session)
    evidence = [line.split("WORLD_TRIAL", 1)[1] for line in lines.splitlines() if "WORLD_TRIAL" in line]
    for line in evidence:
        print("WORLD_TRIAL" + line)
    if lines.count(marker) != 1:
        raise ValueError("没有唯一的完成记录")
    (root / "report.json").write_text(json.dumps(dict(case=args.case, phase=phase, server=brand, evidence=evidence),
                                                 indent=2) + "\n", encoding="utf-8")
    return 0 if marker + "PASS" in lines else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    parser.add_argument("--case", choices=["tracking", "guard", "boundary", "special", "pet", "remote", "ecology", "village", "farm"], required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--safety", action="store_true")
    mode.add_argument("--natural", action="store_true")
    mode.add_argument("--deny", choices=["deny-breed", "deny-birth"])
    parser.add_argument("--accept-eula", action="store_true")
    options = parser.parse_args()
    if not options.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    if (options.safety or options.natural) and options.case != "remote":
        parser.error("--safety 和 --natural 只用于远距离跟随")
    if options.official and options.case in ("guard", "boundary", "special"):
        parser.error("该试验需要 CocoHeart 的保护服务，请指定 --candidate")
    if options.deny and options.case != "village":
        parser.error("--deny 只用于村民繁殖")
    raise SystemExit(run(options))
