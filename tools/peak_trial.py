"""隔离服的分批进服、同时在场、分批退出与重开逐人读回。固定回环地址，最多 200 个白名单试验角色。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import re
import select
import socket
import tempfile
import time

import item_trial
import legacy_trial
import player_trial
from peak_reader import Monitor, PeakClient
import reference
import region_trial
import world_trial


def trial_names(count, sites):
    if not 1 <= count <= 200 or sites not in (1, 4) or count < sites:
        raise ValueError("仅允许 1 至 200 名试验角色，人数须覆盖所有地点")
    return [f"CocoPeak{i:03d}" for i in range(count)]


def intervals(text, sites, pulses):
    rows = re.findall(r"PEAK_CLOCK site=(\d+) owner=(\d+) count=(\d+) median=(\d+) p95=(\d+) p99=(\d+) max=(\d+) slow=(\d+)", text)
    clocks = []
    for row in rows:
        site, owner, count, median, p95, p99, maximum, slow = map(int, row)
        if count != pulses or not 0 < median <= p95 <= p99 <= maximum or slow > count:
            raise ValueError("采样不完整或顺序错误")
        clocks.append(dict(site=site, region=owner, ticks=count, over100ms=slow,
                           intervalMs=[round(t/1e6, 3) for t in (median, p95, p99, maximum)]))
    if sorted(c["site"] for c in clocks) != list(range(sites)) or len({c["region"] for c in clocks}) != sites:
        raise ValueError("没有观察到预期的独立地区")
    return sorted(clocks, key=lambda c: c["site"])


def verify_full(port):
    # 已经有足额角色在线。再发一次普通的本机白名单入服请求，必须明确因满员而拒绝。
    with socket.create_connection(("127.0.0.1", port), timeout=10) as sock, sock.makefile("rb", buffering=0) as stream:
        extra = PeakClient(sock, port, "CocoStandby")
        end = time.monotonic() + 10
        while time.monotonic() < end:
            try:
                extra.receive(stream)
            except (EOFError, RuntimeError):
                return
            if extra.confirmations:
                raise ValueError("超过人数上限的角色进入了世界")
    raise TimeoutError("额外角色未收到拒绝")


def play(log, process, port, names, boundary, monitor):
    try:
        read_clients(log, process, port, names, boundary, monitor)
    finally:
        monitor.stop()


def read_clients(log, process, port, names, boundary, monitor):
    deadline = time.monotonic() + 180 + len(names) * 2
    joined = 0
    settled = False
    clients = {}
    next_join = next_check = next_sample = 0
    epoch = None
    with ExitStack() as handles, log.open("r", encoding="utf8", errors="replace") as output:
        lines = ""
        while process.poll() is None and time.monotonic() < deadline:
            now = time.monotonic()
            if clients:
                monitor.tick()
            if now >= next_check:
                lines += output.read()
                if monitor.trace and epoch is None:
                    match = re.search(r"PEAK_EPOCH (-?\d+)", lines)
                    if match:
                        epoch = int(match[1])
                next_check = now + .1
                if "PEAK_EARLY_LEAVE" in lines or "generated an exception" in lines or "Could not pass event" in lines or "ERROR]:" in lines:
                    raise RuntimeError("游戏服或试验插件报错，请保留日志")
                if f"PEAK_LEFT {len(names)}" in lines and settled and not clients:
                    return
                if f"PEAK_DONE {len(names)}" in lines and not settled:
                    if joined == len(names) and all(client.confirmations for client, _ in clients.values()):
                        if boundary:
                            verify_full(port)
                        settled = True
                        print("SIMULTANEOUS", len(clients), flush=True)
                        next_join = now
            if "Done (" not in lines or "PEAK_READY" not in lines:
                time.sleep(.1)
                continue
            if f"Starting Minecraft server on 127.0.0.1:{port}" not in lines:
                raise RuntimeError("未确认本机试验端口")
            if not settled and joined < len(names) and now >= next_join:
                conn = handles.enter_context(socket.create_connection(("127.0.0.1", port), timeout=15))
                stream = handles.enter_context(conn.makefile("rb", buffering=0)) if monitor.mode == "single" else None
                client = PeakClient(conn, port, names[joined], epoch)
                monitor.clients.append(client)
                clients[conn] = (client, stream)
                joined += 1
                next_join = now + .2
                if joined % 25 == 0:
                    print("CONNECTING", joined, flush=True)
            if settled and clients and now >= next_join:
                # 每次只退出一个，不把两百人同刻离线当成日常高峰。
                conn = next(iter(clients))
                _, stream = clients.pop(conn)
                if stream is not None:
                    stream.close()
                conn.close()
                next_join = now + .22
            if clients:
                if monitor.trace and now >= next_sample:
                    for client, _ in clients.values():
                        client.sample()
                    next_sample = now + .25
                for conn in select.select(list(clients), [], [], .02)[0]:
                    client, stream = clients[conn]
                    try:
                        monitor.receive(client, stream)
                    except (EOFError, OSError, RuntimeError):
                        # 让试验进程写出断开原因，后续仍然判失败。
                        time.sleep(1)
                        raise
            else:
                time.sleep(.05)
    raise TimeoutError(f"未完成同场进退，已发起 {joined}，仍有 {len(clients)} 名角色")


def run(args):
    names = trial_names(args.players, args.sites)
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="peak-", dir=reference.WORK))
    print(root, flush=True)
    reference.CLASSES = root / "probe"
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "peak")
    allowed = names + (["CocoStandby"] if args.check_full else [])
    (home / "whitelist.json").write_text(json.dumps(
        [dict(name=name, uuid=str(item_trial.profile(name))) for name in allowed]), "utf8")
    with (home / "server.properties").open("a", encoding="ascii") as props:
        props.write(f"max-players={len(names)}\n")
    if args.trace:
        (home / "observe-peak.trial").touch()
    info = dict(program=legacy_trial.sha(jar), brand=brand, players=len(names), sites=args.sites,
                ticks=args.ticks, view=3, simulation=3, reader=args.reader, trace=args.trace, phases={}, passed=False)
    for action in ("seed", "read"):
        phase = f"{action}-{len(names)}-{args.sites}-{args.ticks}"
        port = player_trial.configure_port(home)
        monitor = Monitor(args.reader, args.trace)
        source = root / (phase + ".log")
        try:
            lines = region_trial.launch(home, jar, brand, phase, False, marker="PEAK_LEFT ",
                                        session=lambda log, proc: play(log, proc, port, names, args.check_full, monitor))
            for tag in ("ARRIVED", "DONE", "LEFT"):
                if lines.count(f"PEAK_{tag} {len(names)}") != 1:
                    raise ValueError("完整进服、稳定在场、退出记录不符")
            decisions = re.findall(r"PEAK_CAPACITY (CocoPeak\d{3}) allowed=(true|false)", lines)
            if len(decisions) != 2 * len(names) or any(decisions.count((name, "true")) != 2 for name in names):
                raise ValueError("没有取得每名角色两次正常的名额核对")
            if args.check_full and ("PEAK_CAPACITY CocoStandby allowed=false" not in lines
                                    or "PEAK_CAPACITY CocoStandby allowed=true" in lines
                                    or "CocoStandby joined the game" in lines):
                raise ValueError("未核实额外申请确实因满员被拒")
            files = home / "cocoheart_trial_peak/players/data"
            if {p.stem for p in files.glob("*.dat")} != {str(item_trial.profile(n)) for n in names}:
                raise ValueError("磁盘玩家名单不符")
            info["phases"][action] = dict(log=legacy_trial.sha(root / (phase + ".log")),
                                           samples=intervals(lines, args.sites, args.ticks), playerFiles=len(names),
                                           allowed=len(decisions), extraRefused=True if args.check_full else None)
            if monitor.trace:
                trace = monitor.report(lines)
                if (len(trace["clients"]) != len(names) or trace["timeouts"] or trace["earlyLeaves"]
                        or any(not entry["server"] or entry["replies"] != entry["beats"]
                               or entry["server"]["failedWrites"]
                           or (args.ticks >= 60 and (not entry["beats"] or not entry["server"]["writes"]
                                                     or not entry["server"]["replies"]))
                           for entry in trace["clients"])):
                    raise ValueError("本次未取得全部角色的服务端与客户端记录")
            print("PEAK_RESULT", action, len(names), args.sites, info["phases"][action]["samples"], flush=True)
        except Exception as error:
            info["failedPhase"] = action
            info["failure"] = type(error).__name__
            raise
        finally:
            # 验收失败仍写明已完成到哪一步。不能让第一阶段的成功掩盖读档时的断线。
            raw = source.read_text("utf8", errors="replace") if source.is_file() else ""
            row = info["phases"].setdefault(action, {})
            row["traffic"] = monitor.report(raw)
            if source.is_file():
                row["log"] = legacy_trial.sha(source)
            info["passed"] = action == "read" and "failedPhase" not in info and len(info["phases"]) == 2
            pending = root / "report.tmp"
            pending.write_text(json.dumps(info, indent=2) + "\n", "utf8")
            pending.replace(root / "report.json")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--candidate", type=Path)
    group.add_argument("--official", action="store_true")
    parser.add_argument("--players", type=int, default=8)
    parser.add_argument("--sites", type=int, choices=(1, 4), default=4)
    parser.add_argument("--ticks", type=int, default=200)
    parser.add_argument("--reader", choices=("single", "buffered"), default="buffered",
                        help="single 保留原读法作对照，buffered 每个角色独立收齐后才处理")
    parser.add_argument("--trace", action="store_true", help="仅在隔离试验中记录心跳、收发等待和各角色接收进度")
    parser.add_argument("--check-full", action="store_true", help="小规模满员后增加一次名额拒绝对照")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    options = parser.parse_args()
    if options.check_full and options.players >= 200:
        parser.error("额外名额对照只用于小规模边界测试")
    if not 40 <= options.ticks <= 1200:
        parser.error("同场观察 40 至 1200 个游戏刻")
    run(options)
