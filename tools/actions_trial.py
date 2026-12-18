"""只在新建的本地白名单世界记录客户端输入、服务器回应与重连读回。"""
import argparse
from contextlib import ExitStack
import hashlib
import json
from pathlib import Path
import re
import select
import socket
import struct
import tempfile
import threading
import time

import player_trial as local
import reference
import region_trial
import storage_trial
import world_trial


def relay(source, target, stop, transfers=None):
    # 仅限本机的测试连接。每方向每次转发延迟 20 至 60 毫秒，模拟积压并保留 TCP 顺序。
    count = 0
    try:
        while not stop.is_set():
            data = source.recv(65536)
            if transfers is not None:
                received = time.time_ns() // 1_000_000
            if not data or stop.wait((.02, .06, .03, .04)[count % 4]):
                break
            if transfers is not None:
                start = time.perf_counter_ns()
            target.sendall(data)
            if transfers is not None:
                # 只保留到达时刻、长度、转给脚本实际花的时间和完成时刻。没有报文内容。
                blocked = (time.perf_counter_ns() - start) // 1000
                transfers.append([received, len(data), blocked, time.time_ns() // 1_000_000])
            count += 1
    except OSError:
        if not stop.is_set():
            raise
    finally:
        try:
            target.shutdown(socket.SHUT_WR)
        except OSError:
            pass


def connect(stack, port, weak, downstream=None):
    direct = stack.enter_context(socket.create_connection(("127.0.0.1", port), timeout=20))
    if not weak:
        return direct
    client, server = socket.socketpair()
    stack.enter_context(client)
    stack.enter_context(server)
    client.settimeout(20)
    stop = threading.Event()
    for a, b in ((direct, server), (server, direct)):
        threading.Thread(target=relay, args=(a, b, stop, downstream if a is direct else None),
                         daemon=True).start()
    stack.callback(stop.set)
    return client


def pos(x, y, z):
    return struct.pack(">Q", ((x & 0x3ffffff) << 38) | ((z & 0x3ffffff) << 12) | (y & 0xfff))


class Operator(local.LocalPlayer):
    def __init__(self, connection, port):
        super().__init__(connection, port)
        self.times = {}
        self.replies = {}
        self.menu = None
        self.corrections = []

    def observe_play(self, kind, packet):
        if kind == 4:
            last = local.read_number(packet)
            for key, sent in self.times.items():
                if key <= last:
                    self.replies.setdefault(key, round((time.perf_counter() - sent) * 1000, 2))
        elif kind == 60:
            self.menu = local.read_number(packet)
        elif kind == 58:
            self.corrections.append(struct.unpack(">ddd", packet.read(24)))

    def ride(self, first, steps):
        # 同一条本机连接上保留两个完整的客户端刻。模拟网络积压后到达的相邻输入。
        frames = bytearray()
        for step in range(first, first + steps):
            movement = struct.pack(">dddff?", 512.5 + step * 3.6, -60, 8.5, -90, 0, True)
            for kind, payload in ((34, movement), (13, b"")):
                body = local.number(kind) + payload
                frames.extend(local.number(len(body)) + body)
        self.connection.sendall(frames)

    def use(self, x, y, z, sequence):
        self.times[sequence] = time.perf_counter()
        hit = pos(x, y, z) + bytes([1]) + struct.pack(">fff??", .5, 1, .5, False, False)
        self.send(66, bytes([0]) + hit + local.number(sequence))


def operate(log, process, port, weak, rejoin, paired, wall):
    deadline = time.monotonic() + 125
    with ExitStack() as stack:
        client = None
        step = 0
        started = 0
        attacked = False
        ride = 0
        next_step = 0
        while process.poll() is None and time.monotonic() < deadline:
            lines = log.read_text(encoding="utf8", errors="replace")
            if storage_trial.has_errors(lines) or "generated an exception" in lines:
                raise RuntimeError(f"运行中断 {log}")
            if client is None:
                if "Done (" not in lines or (rejoin and "CocoTrial lost connection" not in lines):
                    time.sleep(.1)
                    continue
                if f"Starting Minecraft server on 127.0.0.1:{port}" not in lines:
                    raise RuntimeError("未确认本地测试服")
                sock = connect(stack, port, weak)
                stream = stack.enter_context(sock.makefile("rb", buffering=0))
                client = Operator(sock, port)
            if select.select([sock], [], [], .005)[0]:
                client.receive(stream)
            if rejoin:
                if "ACTIONS_DONE" in lines and client.confirmations:
                    return {"rejoined": True}
                continue
            start = re.search(r"ACTIONS_START target=(\d+)", lines)
            if not start:
                continue
            now = time.monotonic()
            if not started:
                started = now
                client.times[1] = time.perf_counter()
                client.send(41, b"\x00" + pos(40, -60, 9) + bytes([1, 1]))
            if step < 5 and now - started >= .13 + step * .055:
                client.use(38 + step, -61, 10, 2 + step)
                step += 1
            if step == 5 and now - started > .52:
                client.use(42, -60, 8, 7)
                step = 6
            if client.menu is not None and not attacked:
                menu = local.number(client.menu)
                client.send(18, menu + local.number(1) + struct.pack(">hb", 0, 0) + bytes([1, 0, 0]))
                client.send(19, menu)
                client.send(1, local.number(int(start.group(1))))
                attacked = True
                opened = round((time.perf_counter() - client.times[7]) * 1000, 2)
            if wall and ride == 2:
                if not client.corrections or "ACTIONS_TRACK_CLEAR" not in lines:
                    continue
                ride = 1
                wall = False
            if "ACTIONS_RIDE" in lines and ride < 24 and now >= next_step:
                count = 2 if paired and not ride else 1
                client.ride(ride + 1, count)
                ride += count
                next_step = now + count * .05
            if "ACTIONS_REJOIN" in lines:
                if not attacked or ride != 24 or len(client.replies) != 7:
                    raise ValueError(f"操作记录不完整 {ride=} {client.replies=} {client.corrections=}")
                return dict(ackMs=client.replies, openMs=opened, steps=ride, vehicleCorrections=client.corrections,
                            teleports=client.confirmations)
    raise TimeoutError(str(log))


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="actions-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "actions")
    if args.wall:
        (home / "wall.trial").touch()
    if args.stall:
        (home / "stall.trial").touch()
    file = home / "server.properties"
    file.write_text(re.sub(r"(?m)^(view-distance|simulation-distance)=\d+", r"\1=8", file.read_text()), encoding="utf8")
    port = local.configure_port(home)
    (home / "whitelist.json").write_text(json.dumps([{"name": local.NAME, "uuid": str(local.PLAYER)}]), encoding="utf8")
    report = dict(sha256=hashlib.sha256(server.read_bytes()).hexdigest(), weak=args.weak, stall=args.stall, paired=args.paired, wall=args.wall)

    def session(log, process):
        for rejoin in (False, True):
            report.update(operate(log, process, port, args.weak, rejoin, args.paired, args.wall))

    lines = region_trial.launch(home, server, brand, "actions", False, marker="ACTIONS_DONE", session=session)
    if args.stall and lines.count("ACTIONS_STALL 350") != 1:
        raise RuntimeError("未观察到预定的停顿")
    if "moved too quickly!" in lines or lines.count("ACTIONS_DONE") != 1:
        raise RuntimeError("移动异常或重连结果不完整")
    moves = re.findall(r"RIDE_POSITION index=(\d+) x=([.\d]+) actual=([.\d]+) tick=(\d+)", lines)
    report["accepted"] = len(moves)
    report["firstPairSameTick"] = len(moves) >= 2 and moves[0][3] == moves[1][3]
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
    if args.wall:
        if report["vehicleCorrections"] != [(516.1, -60.0, 8.5)] or lines.count("ACTIONS_TRACK_CLEAR") != 1:
            raise ValueError(f"未在原船位置收到一次阻挡纠正 {report}")
    elif report["vehicleCorrections"]:
        raise ValueError(f"驾驶过程中发生纠正，保留输入、重连和货物结果 {report}")
    if len(moves) != 24 or any(int(index) != step or abs(float(x) - (512.5 + 3.6 * step)) > .001
                               or abs(float(x) - float(actual)) > .001
                               for step, (index, x, actual, _) in enumerate(moves, 1)):
        raise ValueError(f"逐步核对驾驶位置失败 {moves}")
    if args.paired and not args.wall and not report["firstPairSameTick"]:
        raise ValueError("没有命中同一刻的两次操作")
    print("ACTIONS_OK", report)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--wall", action="store_true", help="第二步有实体方块阻挡，必须纠正一次，移去阻挡后继续")
    parser.add_argument("--paired", action="store_true", help="让上船后的前两次驾驶输入在同一批抵达")
    parser.add_argument("--stall", action="store_true")
    parser.add_argument("--weak", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if args.wall:
        args.paired = True
    if not args.accept_eula:
        parser.error("请先确认使用协议")
    run(args)
