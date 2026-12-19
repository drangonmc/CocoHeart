"""四个本机角色在普通地形同时滑翔，核对服务器发送和各自实际接收的区块。"""
import argparse
import io
import zlib
from contextlib import ExitStack, nullcontext
import json
from pathlib import Path
import re
import select
import shutil
import socket
import sqlite3
import struct
import tempfile
import time

import actions_trial
import item_trial
import legacy_trial
import service_trial
import performance
import player_trial as local
import reference
import region_trial
import storage_trial
import world_trial
import velocity_trial


class FrameBuffer:
    """每名测试角色只积累自己的半帧，不替其他三个角色等待剩余字节。"""
    def __init__(self):
        self.data = bytearray()

    def feed(self, block):
        if not block:
            raise EOFError("试验连接关闭")
        self.data.extend(block)
        offset = 0
        while offset < len(self.data):
            size = 0
            end = len(self.data) + 1
            for i in range(3):
                if offset + i >= len(self.data):
                    break
                byte = self.data[offset + i]
                size |= (byte & 127) << (7 * i)
                if byte < 128:
                    if size == 0:
                        raise ValueError("空帧")
                    end = offset + i + 1 + size
                    if end > len(self.data):
                        break
                    yield io.BytesIO(self.data[offset:end])
                    offset = end
                    break
            else:
                raise ValueError("长度前缀超过三字节")
            if end > len(self.data):
                break
        del self.data[:offset]


class Downstream:
    """从登录首字节计数，包含长度前缀。按实际字节匹配中转，不能用解包后大小推算。"""
    def __init__(self):
        self.offset = 0

    def read(self, count):
        data = self.source.read(count)
        self.offset += len(data)
        return data

    @staticmethod
    def locate(transfers, offset):
        end = 0
        for row in transfers:
            end += row[1]
            if 0 < offset <= end:
                return row
        return None


class Pilot(local.LocalPlayer):
    meter = None

    def __init__(self, sock, port, index, bend, swap=False):
        self.compression = None
        self.wire_bytes = self.unpacked = self.wait_ns = 0
        self.bend = bend
        self.view_distance = 8 if bend else 3
        name = "CocoPilot" + str(index)
        super().__init__(sock, port, name=name, player_id=item_trial.profile(name))
        self.index = index
        self.z = 8192 + 1280 * (3 - index if swap else index)
        self.chunks = set()
        self.arrivals = 0
        self.batches = 0
        self.results = []
        self.frames = FrameBuffer()
        self.kinds = {}
        self.focusBatches = []
        self.focusVisits = []
        self.notices = 0

    def send(self, kind, data=b""):
        if self.compression is None:
            return super().send(kind, data)
        body = local.number(kind) + data
        body = (local.number(len(body)) + zlib.compress(body)
                if len(body) >= self.compression else b"\x00" + body)
        self.connection.sendall(local.number(len(body)) + body)

    def receive(self, stream):
        start = time.perf_counter_ns()
        if self.meter is not None:
            self.meter.source = stream
            stream = self.meter
        size = local.read_number(stream)
        if not 0 < size <= 8 * 1024 * 1024:
            raise ValueError("压缩帧长度不符")
        body = bytearray()
        while len(body) < size:
            block = stream.read(size - len(body))
            if not block:
                raise EOFError("连接结束")
            body.extend(block)
        self.wire_bytes += size
        self.wait_ns += time.perf_counter_ns() - start
        if self.compression is not None:
            reader = io.BytesIO(body)
            raw = local.read_number(reader)
            if not 0 <= raw <= 8 * 1024 * 1024:
                raise ValueError("解压目标长度不符")
            body = reader.read()
            if raw:
                decoder = zlib.decompressobj()
                body = decoder.decompress(body, raw + 1)
                if len(body) != raw or not decoder.eof or decoder.unused_data:
                    raise ValueError("压缩内容不完整")
        elif self.state == "login":
            reader = io.BytesIO(body)
            if local.read_number(reader) == 3:
                self.compression = local.read_number(reader)
                if self.compression != 256:
                    raise ValueError("压缩协商不符")
                return
        self.unpacked += len(body)
        return super().receive(io.BytesIO(local.number(len(body)) + body))

    def observe_play(self, kind, packet):
        if getattr(self, "results", None):
            self.kinds[kind] = self.kinds.get(kind, 0) + 1
            if self.z == 12032 and kind == 11:
                self.focusBatches.append([self.batches + 1, time.time_ns() // 1_000_000])
        if kind == 124 and b"TEAM-NOTICE" in packet.getvalue():
            self.notices += 1
        if kind == 11:
            self.batches += 1
        if kind == 73:
            pos = packet.tell()
            local.read_number(packet)
            self.last_position = struct.unpack(">ddd", packet.read(24))
            packet.seek(pos)
        # 26.3 协议 777。地形包的两个整数为 x、z，卸载包的大端长整数低半部是 x。
        if kind == 46:
            coord = struct.unpack(">ii", packet.read(8))
            self.chunks.add(coord)
            if coord == (266, 752) and getattr(self, "z", None) == 12032:
                self.focusVisits.append([self.batches + 1, time.time_ns() // 1_000_000,
                                         self.meter.offset if self.meter else None])
            self.arrivals += 1
        elif kind == 38:
            z, x = struct.unpack(">ii", packet.read(8))
            self.chunks.discard((x, z))

    def begin(self, leg):
        if self.confirmations < 2 or (leg == 1 and (256, self.z >> 4) not in self.chunks):
            raise ValueError("起点未收到")
        self.kinds = {}
        self.focusBatches = []
        self.focusVisits = []
        self.started_ms = time.time_ns() // 1_000_000
        self.baseline = self.arrivals
        self.start_bytes = self.wire_bytes
        self.start_unpacked = self.unpacked
        self.start_wait = self.wait_ns
        self.start_acks = self.batches
        self.initial_notice = self.notices
        self.ack = self.confirmations
        self.results.append(dict(id=self.index, leg=leg, missing=0, ahead=0, front3=0, gaps=[]))

    def step(self, number, leg):
        current = self.results[-1]
        if self.ack != self.confirmations:
            raise ValueError("滑翔时被纠正位置")
        dx = 1 if leg == 1 else -1
        distance = number if leg == 1 else 160 - number
        turn = max(0, distance - 80) if self.bend else 0
        x = 4096.5 + 2 * (distance - turn)
        z = self.z + .5 + turn * 2
        along_z = self.bend and (distance > 80 if leg == 1 else distance >= 80)
        dz = dx if along_z else 0
        dx = 0 if along_z else dx
        y = 310 - ((leg - 1) * 160 + number) / 8
        current["missing"] += int((int(x) >> 4, int(z) >> 4) not in self.chunks)
        current["ahead"] += int(((int(x) >> 4) + dx, (int(z) >> 4) + dz) not in self.chunks)
        # 只描述客户端完整收到的数据，不把它当成已经绘出的画面。
        absent = [k for k in range(4) if ((int(x) >> 4) + k * dx, (int(z) >> 4) + k * dz) not in self.chunks]
        current["front3"] += int(any(k > 0 for k in absent))
        if absent:
            current["gaps"].append([number, absent])
        current["wireBytes"] = self.wire_bytes - self.start_bytes
        current["unpacked"] = self.unpacked - self.start_unpacked
        current["readMs"] = (self.wait_ns - self.start_wait) // 1_000_000
        current["acks"] = self.batches - self.start_acks
        current["batches"] = self.batches
        if number == 160:
            current["startedMs"] = self.started_ms
            current["startBatches"] = self.start_acks
            current["messages"] = dict(self.kinds)
            if self.z == 12032:
                current["batchRead"] = list(self.focusBatches)
                current["landmark"] = list(self.focusVisits)
        if leg == 2 and self.z == 12032 and 40 <= number <= 100:
            current.setdefault("focus", []).append([number, time.time_ns() // 1_000_000, self.arrivals - self.baseline,
                                                    current["acks"], current["wireBytes"], int((266, 752) in self.chunks)])
        current["notices"] = self.notices - self.initial_notice
        current["received"] = self.arrivals - self.baseline
        self.send(31, struct.pack(">dddffB", x, y, z, -90 * dx if dx else (0 if dz > 0 else 180), 0, 0))
        self.send(13)


def session(log, process, port, args):
    deadline = time.monotonic() + 220
    with ExitStack() as stack:
        pilots = {}
        downstream = []
        outgoing = 0
        leg = step = 0
        # 旧模式每次重新等待，保留作历史对照。新模式使用同一段的起始时刻。
        clock = time.monotonic if args.legacy_timing else time.perf_counter
        while time.monotonic() < deadline and process.poll() is None:
            lines = log.read_text(encoding="utf8", errors="replace")
            if storage_trial.has_errors(lines) or "generated an exception" in lines:
                raise RuntimeError(f"运行错误 {log}")
            if "Done (" not in lines:
                time.sleep(.1)
                continue
            if not pilots:
                if f"Starting Minecraft server on {local.ADDRESS}:{port}" not in lines:
                    raise RuntimeError("未确认本机监听")
                for i in range(4):
                    watched = args.trace and i == (0 if args.swap else 3)
                    sock = actions_trial.connect(stack, args.route_port, args.weak, downstream if watched else None)
                    reader = stack.enter_context(sock.makefile("rb", buffering=0))
                    pilot = Pilot(sock, args.route_port, i, args.bend, args.swap)
                    if watched and args.weak:
                        pilot.meter = Downstream()
                    pilots[sock] = pilot, reader
            wait = min(.02, max(0, outgoing - clock())) if leg and step < 160 else .02
            for sock in select.select(list(pilots), [], [], wait)[0]:
                pilot, stream = pilots[sock]
                if args.separate:
                    for frame in pilot.frames.feed(sock.recv(65536)):
                        pilot.receive(frame)
                else:
                    pilot.receive(stream)
                if pilot.results and pilot.ack != pilot.confirmations:
                    raise ValueError(f"滑翔期间发生位置纠正 id={pilot.index} leg={leg} step={step} "
                                     f"position={pilot.last_position} samples={pilot.results[-1]}")
            if leg < 2 and f"FLIGHTS_START {leg + 1}" in lines:
                if leg and step != 160:
                    raise ValueError("去程未结束")
                leg += 1
                step = 0
                started = outgoing = clock()
                sent_steps = []
                for pilot, _ in pilots.values():
                    if (pilot.compression == 256) != args.compressed:
                        raise ValueError("客户端没有完成约定的压缩协商")
                    pilot.begin(leg)
            if leg and step < 160 and clock() >= outgoing:
                sent_steps.append(round((clock() - started) * 1000, 3))
                step += 1
                for pilot, _ in pilots.values():
                    pilot.step(step, leg)
                pilots[next(iter(pilots))][0].results[-1]["stepMs"] = sent_steps
                if args.clock and step < 160:
                    outgoing = started + args.clock[leg-1][step] / 1000
                elif args.legacy_timing:
                    outgoing = clock() + .05
                else:
                    outgoing = started + step * .05
            if "FIELD_DONE flights" in lines:
                if leg != 2 or step != 160:
                    raise ValueError("未完成全程")
                if args.trace and args.weak:
                    pilot, = (p for p, _ in pilots.values() if p.z == 12032)
                    result = pilot.results[-1]
                    result["relay"] = list(downstream)
                    result["forwarded"] = [Downstream.locate(result["relay"], offset)
                                           for _, _, offset in result["landmark"]]
                return [row for pilot, _ in pilots.values() for row in pilot.results]
    raise TimeoutError(f"飞行超时 {log}")


def inspect(lines, records):
    pattern = (r"FLIGHTS_LEG id=(\d+) leg=(\d+) region=(\d+) created=(\d+) missing=(\d+) ahead=(\d+) "
               r"first=(-?\d+) last=(-?\d+) gap95=(\d+) tickMax=(\d+)")
    observations = re.findall(pattern, lines)
    if len(observations) != 8 or len(records) != 8 or lines.count("FIELD_DONE flights") != 1:
        raise ValueError("错误的样本数")
    for leg in (1, 2):
        ids, regions, starts, ends = set(), set(), [], []
        for fields in observations:
            index, route, owner, new, missing, ahead, start, end, p95, worst = map(int, fields)
            if leg != route:
                continue
            ids.add(index)
            regions.add(owner)
            starts.append(start)
            ends.append(end)
            row, = [v for v in records if v["leg"] == leg and v["id"] == index]
            if (leg == 1 and new < 1) or row["received"] < 1 or end <= start:
                raise ValueError("地形或时间记录不符")
            row.update(region=owner, generated=new, serverMissing=missing, serverAhead=ahead,
                       durationMs=(end - start) / 1e6, move95Ms=p95 / 1e6, maxTickGapMs=worst / 1e6)
        if ids != set(range(4)) or len(regions) != 4 or (min(ends) - max(starts)) < 7_000_000_000:
            raise ValueError("四个独立地区没有同时完成滑翔")
    return records


def verdict(rows):
    return 2 if any(row[key] for row in rows for key in ("missing", "ahead", "serverMissing", "serverAhead")) else 0


def exit_warnings(lines):
    # 地形已跑完也要保留退出失败。只保存试验区块与方法分类，不能记录玩家文件名。
    findings = []
    end = re.search(r"FIELD_DONE flights", lines)
    if not end:
        return findings
    tail = lines[end.end():]
    for report in tail.split("Tick region located in world ")[1:]:
        match = re.search(r"around chunk '\[(-?\d+), (-?\d+)\]' has not responded in ([\d.]+)s", report)
        if not match:
            continue
        stack = "\n".join(report.splitlines()[:48])
        method = "other"
        if "ServerStatsCounter.save(" in stack and "PlayerList.remove(" in stack:
            method = "stats"
            if "WindowsNativeDispatcher.CreateFile0" in stack:
                method += "-open"
            elif "FileDescriptor.close0" in stack:
                method += "-close"
        findings.append(dict(x=int(match[1]), z=int(match[2]), seconds=float(match[3]), action=method))
    return findings


def run(args):
    if reference.BASE["mojang"]["protocolVersion"] != 777:
        raise RuntimeError("需要重新核对联机版本")
    args.clock = None
    if args.replay:
        prior = json.loads(args.replay.read_text("utf8"))
        args.clock = [row["stepMs"] for row in prior["samples"] if row["id"] == 0]
        if len(args.clock) != 2 or any(len(r) != 160 or any(not 0 <= t <= 45000 for t in r)
                                      or any(b <= a for a, b in zip(r, r[1:])) for r in args.clock):
            raise ValueError("需要两段各 160 步的实际移动时刻")
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="flights-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "flights")
    if args.trace:
        (home / "trace.trial").touch()
    plugins = []
    if args.swap:
        (home / "swap-routes.trial").touch()
    if args.team:
        (home / "team.trial").touch()
        stats = home / "plugins/bStats"
        stats.mkdir()
        (stats / "config.yml").write_text("enabled: false\n", "utf8")
        plugins = service_trial.install_team(home, args.plugins, args.notices)
        plugins.append(service_trial.install(home, args.chests, "quick-enderchest"))
    if args.workers:
        with (home / "config/paper-global.yml").open("a", encoding="utf8") as config:
            config.write(f"chunk-system:\n  worker-threads: {args.workers}\n")
    port = local.configure_port(home)
    names = ["CocoPilot" + str(i) for i in range(4)]
    whitelist = [dict(name=name, uuid=str(item_trial.profile(name))) for name in names]
    (home / "whitelist.json").write_text(json.dumps(whitelist), encoding="utf8")
    properties = home / "server.properties"
    settings = [s for s in properties.read_text(encoding="utf8").splitlines()
                if not s.startswith(("level-type=", "generator-settings="))]
    backend_compression = args.backend_compressed if args.velocity else args.compressed
    if backend_compression:
        settings = [s for s in settings if not s.startswith("network-compression-threshold=")]
        settings.append("network-compression-threshold=256")
    if args.bend:
        (home / "corner.trial").touch()
        settings = [s for s in settings if not s.startswith("view-distance=")] + [f"view-distance={args.view}"]
    properties.write_text("\n".join(settings + ["level-type=minecraft:normal"]) + "\n", encoding="utf8")
    rows = []
    if args.profile_exit:
        shutil.copyfile(reference.ROOT / "verification/logout.jfc", home / "logout.jfc")

    def observe(log, process):
        context = (velocity_trial.local_proxy(root, args.velocity, port, args.compressed)
                   if args.velocity else nullcontext(port))
        with context as args.route_port:
            rows.extend(session(log, process, port, args))
        if args.profile_exit:
            deadline = time.monotonic() + 35
            while time.monotonic() < deadline:
                state = log.read_text("utf8", errors="replace")
                if all(who + " lost connection" in state for who in names):
                    return
                time.sleep(.1)
            raise TimeoutError("退出事件不完整")

    try:
        lines = region_trial.launch(home, server, brand, "flights", False, marker="FIELD_DONE flights",
                                    session=observe)
    except (ValueError, RuntimeError, TimeoutError) as error:
        # 位置纠正是有效的失败观测。保留纠正发生的位置和两端状态，绝不将其作为全程数据。
        lines = (root / "flights.log").read_text(encoding="utf8", errors="replace")
        failures = re.findall(r"FLIGHTS_MOVE_CHECK site=\d leg=[12] step=\d+ reason=\w+", lines)
        (root / "failure.json").write_text(json.dumps(dict(server=performance.digest(server), error=str(error),
                                                         events=failures, exitWarnings=exit_warnings(lines)), ensure_ascii=False, indent=2), encoding="utf8")
        raise
    workers, = re.findall(r"Paper is using (\d+) worker threads", lines)
    if args.workers and int(workers) != args.workers:
        raise RuntimeError("实际区块工作线程数与指定值不一致")
    if args.bend and f"view-distance={args.view}" not in properties.read_text("utf8").splitlines():
        raise ValueError("实际服务端视距不符")
    report = dict(separate=args.separate, replay=bool(args.clock), legacyTiming=args.legacy_timing, compressed=args.compressed, trace=args.trace, server=performance.digest(server), swapped=args.swap, view=args.view if args.bend else 3, log=performance.digest(root / "flights.log"), workers=int(workers),
                  bend=args.bend, weak=args.weak, initialWarnings=lines.split("FLIGHTS_START 1")[0].count("moved too quickly!"),
                  samples=inspect(lines, rows))
    if args.velocity:
        proxy = (root / "proxy.log").read_text("utf8", errors="replace")
        if not all(n + " -> lobby" in proxy for n in names):
            raise RuntimeError("没有四名角色通过同一个代理接入的记录")
        expected = 256 if backend_compression else -1
        if f"network-compression-threshold={expected}" not in properties.read_text("utf8").splitlines():
            raise ValueError("后端压缩设置不符")
        report["proxy"] = dict(sha256=velocity_trial.SHA256, backendThreshold=expected,
                               clientThreshold=256 if args.compressed else -1,
                               log=performance.digest(root / "proxy.log"))
    if args.team:
        if any(legacy_trial.sha(file) != digest for _, file, digest in plugins):
            raise ValueError("业务插件文件变化")
        report["plugins"] = {name: digest for name, _, digest in plugins}
        report["business"] = sorted(re.findall(r"PILOT_BUSINESS id=\d amount=[.\d]+ emeralds=\d", lines))
        if len(report["business"]) != 4 or lines.count("PILOT_READY ") != 4 or any(r["notices"] <= 0 for r in rows):
            raise ValueError("四名玩家的付款、末影箱或实际接收的公告未完成")
        db = sqlite3.connect((home / "plugins/ServerHomes/homes.db").as_uri() + "?mode=ro", uri=True)
        try:
            homes = dict((k, (x, z)) for k, x, z in db.execute("SELECT uuid,x,z FROM homes WHERE name='route'"))
            if homes != {str(item_trial.profile(n)): (4096.5, 8192.5 + 1280 * (3 - i if args.swap else i)) for i, n in enumerate(names)}:
                raise ValueError("玩家的独立回家位置不符")
            report["savedHomes"] = len(homes)
        finally:
            db.close()
    if args.profile_exit:
        import logout_report
        report["logout"] = logout_report.measure(home / "exit.jfr", brand == "CocoHeart", expected=4)
    if args.trace:
        turn, = re.findall(r"FLIGHT_TURN ([0-9,;-]+)", lines)
        report["turn"] = list(map(int, turn.split(",")))
        report["completed"] = [list(map(int, entry.split(",")))
                               for entry in re.findall(r"FLIGHT_WRITE ([0-9,;-]+)", lines)]
        batches, = re.findall(r"FLIGHT_BATCHES ([0-9,;]*)", lines)
        report["written"] = [list(map(int, sample.split(","))) for sample in batches.split(";") if sample]
        samples = re.findall(r"FLIGHT_TRACE ([0-9,;-]+)", lines)
        if len(samples) != 1:
            raise ValueError("缺少第四条航线的记录")
        report["focus"] = [list(map(int, sample.split(","))) for sample in samples[0].split(";") if sample]
        if [row[0] for row in report["focus"]] != list(range(40, 101)):
            raise ValueError("轨迹不完整")
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
    counts = {key: sum(v[key] for v in rows)
              for key in ("generated", "received", "missing", "ahead", "front3", "serverMissing", "serverAhead")}
    print("FLIGHTS_COMPLETED", counts)
    if args.bend and counts["front3"]:
        return 2
    return verdict(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    version = parser.add_mutually_exclusive_group(required=True)
    version.add_argument("--official", action="store_true")
    version.add_argument("--candidate", type=Path)
    parser.add_argument("--workers", type=int, choices=[1, 2, 3, 4], help="只改本次隔离服的区块工作线程数")
    parser.add_argument("--view", type=int, choices=(6, 8), default=8, help="只改变转弯组的服务器视距，客户端仍请求 8")
    parser.add_argument("--bend", action="store_true", help="默认视距 8，去回程各转弯一次")
    parser.add_argument("--shared-reader", dest="separate", action="store_false",
                        help="历史对照，等每个角色的整包读完再处理下一个")
    parser.add_argument("--legacy-timing", action="store_true", help="历史对照，每步处理后再等 50 毫秒")
    parser.add_argument("--replay", type=Path, help="按另一场 report.json 中的实测时刻移动")
    parser.add_argument("--compressed", action="store_true", help="按 256 字节门槛协商游戏压缩")
    parser.add_argument("--velocity", type=Path, help="仅支持已核对的官方 Velocity 4.4.1 第 1 版")
    parser.add_argument("--backend-compressed", action="store_true", help="代理到核心启用压缩，客户端单独用 --compressed")
    parser.add_argument("--profile-exit", action="store_true", help="额外测量四人退出与统计写入，只写试验目录")
    parser.add_argument("--trace", action="store_true", help="跟踪第四条航线的地形批次、中转用时和返程第 40 至 100 步的等待状态")
    parser.add_argument("--weak", action="store_true", help="双向等待波动")
    parser.add_argument("--swap", action="store_true", help="保持角色身份、连接顺序和交易对象，将四条航线反向分配")
    parser.add_argument("--team", action="store_true", help="另加五款真实插件和实际转账、设家、个人末影箱与公告")
    parser.add_argument("--plugins", type=Path, default=reference.WORK / "nineI-catalog")
    parser.add_argument("--notices", type=Path, default=reference.WORK / "nineF-catalog")
    parser.add_argument("--chests", type=Path, default=reference.WORK / "nineK-catalog")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if args.backend_compressed and not args.velocity:
        parser.error("--backend-compressed 需要 --velocity")
    if args.view != 8 and not args.bend:
        parser.error("仅在 --bend 下选择服务端视距")
    if args.team and not args.bend:
        parser.error("业务组使用 --bend 的等待时间和视距")
    if not args.accept_eula:
        parser.error("请先确认使用协议")
    raise SystemExit(run(args))
