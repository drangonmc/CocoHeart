"""四个本机角色在普通地形同时滑翔，核对服务器发送和各自实际接收的区块。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import re
import select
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


class Pilot(local.LocalPlayer):
    def __init__(self, sock, port, index, bend, swap=False):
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
        self.notices = 0

    def observe_play(self, kind, packet):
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
            self.chunks.add(struct.unpack(">ii", packet.read(8)))
            self.arrivals += 1
        elif kind == 38:
            z, x = struct.unpack(">ii", packet.read(8))
            self.chunks.discard((x, z))

    def begin(self, leg):
        if self.confirmations < 2 or (leg == 1 and (256, self.z >> 4) not in self.chunks):
            raise ValueError("起点未收到")
        self.baseline = self.arrivals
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
        current["batches"] = self.batches
        current["notices"] = self.notices - self.initial_notice
        current["received"] = self.arrivals - self.baseline
        self.send(31, struct.pack(">dddffB", x, y, z, -90 * dx if dx else (0 if dz > 0 else 180), 0, 0))
        self.send(13)


def session(log, process, port, args):
    deadline = time.monotonic() + 220
    with ExitStack() as stack:
        pilots = {}
        outgoing = 0
        leg = step = 0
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
                    sock = actions_trial.connect(stack, port, args.weak)
                    reader = stack.enter_context(sock.makefile("rb", buffering=0))
                    pilots[sock] = Pilot(sock, port, i, args.bend, args.swap), reader
            wait = min(.02, max(0, outgoing - time.monotonic())) if leg and step < 160 else .02
            for sock in select.select(list(pilots), [], [], wait)[0]:
                pilot, stream = pilots[sock]
                pilot.receive(stream)
                if pilot.results and pilot.ack != pilot.confirmations:
                    raise ValueError(f"滑翔期间发生位置纠正 id={pilot.index} leg={leg} step={step} "
                                     f"position={pilot.last_position} samples={pilot.results[-1]}")
            if leg < 2 and f"FLIGHTS_START {leg + 1}" in lines:
                if leg and step != 160:
                    raise ValueError("去程未结束")
                leg += 1
                step = 0
                for pilot, _ in pilots.values():
                    pilot.begin(leg)
            if leg and step < 160 and time.monotonic() >= outgoing:
                step += 1
                for pilot, _ in pilots.values():
                    pilot.step(step, leg)
                outgoing = time.monotonic() + .05
            if "FIELD_DONE flights" in lines:
                if leg != 2 or step != 160:
                    raise ValueError("未完成全程")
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
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="flights-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "flights")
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
    if args.bend:
        (home / "corner.trial").touch()
        settings = [s for s in settings if not s.startswith("view-distance=")] + [f"view-distance={args.view}"]
    properties.write_text("\n".join(settings + ["level-type=minecraft:normal"]) + "\n", encoding="utf8")
    rows = []
    try:
        lines = region_trial.launch(home, server, brand, "flights", False, marker="FIELD_DONE flights",
                                    session=lambda log, proc: rows.extend(session(log, proc, port, args)))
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
    report = dict(server=performance.digest(server), swapped=args.swap, view=args.view if args.bend else 3, log=performance.digest(root / "flights.log"), workers=int(workers),
                  bend=args.bend, weak=args.weak, initialWarnings=lines.split("FLIGHTS_START 1")[0].count("moved too quickly!"),
                  samples=inspect(lines, rows))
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
    parser.add_argument("--weak", action="store_true", help="双向等待波动")
    parser.add_argument("--swap", action="store_true", help="保持角色身份、连接顺序和交易对象，将四条航线反向分配")
    parser.add_argument("--team", action="store_true", help="另加五款真实插件和实际转账、设家、个人末影箱与公告")
    parser.add_argument("--plugins", type=Path, default=reference.WORK / "nineI-catalog")
    parser.add_argument("--notices", type=Path, default=reference.WORK / "nineF-catalog")
    parser.add_argument("--chests", type=Path, default=reference.WORK / "nineK-catalog")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if args.view != 8 and not args.bend:
        parser.error("仅在 --bend 下选择服务端视距")
    if args.team and not args.bend:
        parser.error("业务组使用 --bend 的等待时间和视距")
    if not args.accept_eula:
        parser.error("请先确认使用协议")
    raise SystemExit(run(args))
