"""每次只连接自己刚启动的回环服。控制台和记录表都从上次读到的位置继续。"""
from contextlib import ExitStack
import json
import os
from pathlib import Path
import re
import select
import shutil
import socket
import subprocess
import sys
import time

from base_actors import MENU, click, roster
import longrun
import longrun_report as report
from longrun_report import Invalid, require
from peak_reader import Monitor, PeakClient
from trial_protocol import ADDRESS
import wave_evidence as evidence


class Tail:
    """写入尚未完成时保留半行，下次追加。不给长场次反复扫描旧日志。"""
    def __init__(self, stream, limit):
        self.stream = stream
        self.limit = limit
        self.partial = b""

    def lines(self):
        for _ in range(4096):
            data = self.stream.readline(self.limit + 1)
            if not data:
                return
            raw = self.partial + data
            require(len(raw) <= self.limit, "控制台或采样记录过长")
            if not raw.endswith(b"\n"):
                self.partial = raw
                return
            self.partial = b""
            yield raw


class Control:
    def __init__(self, proc, home, log, mode, plan, port, row, handles):
        self.proc = proc
        self.home = home
        self.mode = mode
        self.plan = plan
        self.size = plan["players"]
        self.port = port
        self.output = Tail(handles.enter_context(log.open("rb")), 65536)
        self.info = row
        self.last = None
        self.begin = None
        self.last_seen = time.monotonic()
        self.next_check = 0
        self.next_space = 0
        self.tracker = None
        self.samples = None
        self.handles = handles
        self.first = None

    def command(self, text):
        self.proc.stdin.write((text + "\n").encode("ascii"))
        self.proc.stdin.flush()

    def poll(self):
        now = time.monotonic()
        require(self.proc.poll() is None, "游戏提前退出")
        require(now < self.deadline, "等待开服、角色或地区任务超时")
        if now < self.next_check:
            return [], []
        self.next_check = now + .05
        if now >= self.next_space:
            self.next_space = now + 5
            require(not os.path.lexists(self.home.parent / "STOP"), "收到提前停止请求")
            require(shutil.disk_usage(self.home).free >= 1024 ** 3, "试验盘剩余不足 1 GiB，停止并保留记录")
        signals, samples = [], []
        for raw in self.output.lines():
            line = raw.decode("utf8", errors="replace").rstrip("\r\n")
            if line.startswith("RUN "):
                require("run" not in self.info and report.RUN.fullmatch(line[4:]), "开服编号重复或无效")
                self.info["run"] = line[4:]
            match = longrun.PREFIX.fullmatch(raw.rstrip(b"\r\n"))
            if not match:
                continue
            level, content = match.groups()
            require(level not in (b"ERROR", b"FATAL") and b"keepalive timeout" not in content.lower()
                    and b"generated an exception" not in content and b"BASE_DIFF" not in content,
                    "游戏进程或机器校验报错，请保留本场日志")
            if level == b"INFO":
                signals.append(content.decode("utf8", errors="replace"))
        if self.begin is not None:
            if self.samples is None and self.path.exists():
                self.samples = Tail(self.handles.enter_context(self.path.open("rb")), 2048)
            if self.samples:
                for raw in self.samples.lines():
                    if self.tracker is None:
                        require(raw == ("\t".join(report.COLUMNS) + "\n").encode("ascii"), "采样表头不符")
                        self.tracker = report.Run(self.begin)
                        continue
                    row = report.decode(raw, self.begin)
                    self.tracker.add(row)
                    require(not self.tracker.alerts and not row["kicks"], "采样断点、时钟异常或角色被踢出")
                    if self.first is None:
                        require(evidence.idle(row, self.mode, 0, self.size), "开服时已有活动")
                        self.first = row["elapsedMs"]
                    self.last = row
                    self.last_seen = now
                    samples.append(row)
            require(now - self.last_seen <= 35, "超过 35 秒没有收到完整采样")
        return signals, samples

    def start(self):
        self.deadline = time.monotonic() + 200
        seen = set()
        while self.first is None:
            signals, _ = self.poll()
            for marker in signals:
                if marker.startswith(("Starting Minecraft server on ", evidence.PREFIX + "WAVES_READY ", "[CocoHeartRecorder] COCO_RECORD_START ")):
                    seen.add(marker)
                if marker.startswith("Done ("):
                    run = self.info.get("run")
                    require(self.begin is None and run and seen == {f"Starting Minecraft server on {ADDRESS}:{self.port}",
                            evidence.PREFIX + f"WAVES_READY {self.mode} {self.size}", "[CocoHeartRecorder] COCO_RECORD_START " + run},
                            "未确认本机试验地址与两个试验插件")
                    folder = self.home / "observations" / run
                    self.begin = report.metadata(folder / "begin.json")
                    report.check_begin(self.begin, run)
                    require(self.begin["port"] == self.port and self.begin["mode"] == "fixture", "记录目录不符")
                    self.last_seen = time.monotonic()
                    self.path = folder / "samples.tsv"
                    print(f"  RUN {run}  PID {self.begin['pid']}", flush=True)
            time.sleep(.05)

    def batch(self, wave):
        name = evidence.stage(self.mode, wave)
        names = roster(self.size)
        order = list(range(self.size))
        if name == "refill":
            order.reverse()
        self.deadline = time.monotonic() + 220 + 2 * self.size + 15 * (self.plan["full"] + self.plan["idle"])
        self.command("cocophase bases")
        self.command(f"cocowave next {wave}")
        started = released = requested = left = False
        checked = machines = False
        full = idle = 0
        clients, sockets, sent = {}, {}, set()
        next_connection = 0
        monitor = Monitor("buffered", False)
        with ExitStack() as handles:
            while True:
                if sockets:
                    monitor.tick()
                signals, rows = self.poll()
                for marker in signals:
                    if not marker.startswith(evidence.PREFIX):
                        continue
                    event = marker.removeprefix(evidence.PREFIX)
                    if event == f"WAVE_BEGIN {wave} {name} {self.size}":
                        require(not started, "本批开始标记重复")
                        started = True
                    elif event.startswith("DRILL_MENU "):
                        match = MENU.fullmatch(marker)
                        require(match, "开窗记录损坏")
                        actor, menu, state = map(int, match.groups())
                        require(actor in clients and actor not in sent and clients[actor].confirmations > 0,
                                "重复开窗或角色未载入")
                        click(clients[actor], menu, state, name)
                        sent.add(actor)
                    elif event == f"DRILL_ALL {self.size}":
                        checked = True
                    elif event == "BASE_DONE " + name:
                        machines = True
                    elif event == f"WAVE_RELEASE {wave}":
                        require(requested and not released, "退出确认有误")
                        released = True
                        next_connection = 0
                    elif event == f"DRILL_LEFT {self.size}":
                        require(released and not sockets, "有角色提前退出")
                        left = True
                        self.command("cocophase idle")
                for row in rows:
                    seq = row["seq"]
                    if not requested and checked and machines:
                        if not full:
                            if not evidence.full(row, self.mode, wave, self.size):
                                continue
                            full = seq
                        require(evidence.full(row, self.mode, wave, self.size), "全员在场期间采样不完整")
                        if seq >= full + self.plan["full"] - 1:
                            require(len(sent) == (0 if name == "verify" else self.size)
                                    and len(sockets) == self.size, "缺少操作或连接")
                            requested = True
                            self.command(f"cocowave leave {wave}")
                    if left:
                        if not idle:
                            if not evidence.idle(row, self.mode, wave, self.size):
                                continue
                            idle = seq
                        require(evidence.idle(row, self.mode, wave, self.size), "空服期间出现额外操作")
                        if seq >= idle + self.plan["idle"] - 1:
                            readings = [[a.beats, a.replies, a.frames, a.confirmations]
                                        for _, a in sorted(clients.items())]
                            record = dict(run=self.info["run"], wave=wave, stage=name, full=full, idle=idle,
                                          clients=readings, maxLoopUs=monitor.longest // 1000)
                            beats, _ = evidence.clients(record, self.size, name)
                            span = row["elapsedMs"] - self.first
                            print(f"  第 {wave} 批 {name}，{self.size} 人，心跳配对 {beats} 次。"
                                  f"全员从样本 {full} 起，空服从 {idle} 起，累计观察 {span / 1000:.1f} 秒。", flush=True)
                            return record, span
                now = time.monotonic()
                if started and len(clients) < self.size and now >= next_connection:
                    index = order[len(clients)]
                    conn = handles.enter_context(socket.create_connection((ADDRESS, self.port), timeout=10))
                    clients[index] = sockets[conn] = PeakClient(conn, self.port, names[index])
                    next_connection = now + .2
                if released and sockets and now >= next_connection:
                    conn = next(iter(sockets))
                    sockets.pop(conn)
                    conn.close()
                    next_connection = now + .22
                if sockets:
                    for conn in select.select(list(sockets), [], [], .02)[0]:
                        monitor.receive(sockets[conn], None)
                else:
                    time.sleep(.05)


def session(kit, root, mode, plan, port, row):
    home = root / mode
    log = root / (mode + ".log")
    command = [sys.executable, "-B", "-X", "utf8", "-c",
               "from pathlib import Path;import longrun,sys;sys.exit(longrun.foreground("
               "Path.cwd(),Path(sys.argv[1]),int(sys.argv[2]),test=True))", str(home), str(plan["heap"])]
    # Ctrl+C 由前台控制器处理，游戏只收到正常的 stop。关闭窗口或强杀无法保证写出退出单。
    group = {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP} if os.name == "nt" else {"process_group": 0}
    with log.open("xb") as output, (root / (mode + ".jsonl")).open("xb") as journal:
        proc = subprocess.Popen(command, cwd=kit, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT, **group)
        try:
            with ExitStack() as handles:
                control = Control(proc, home, log, mode, plan, port, row, handles)
                control.start()
                wave = 0
                while True:
                    wave += 1
                    record, span = control.batch(wave)
                    journal.write((json.dumps(record, separators=(",", ":")) + "\n").encode("ascii"))
                    journal.flush()
                    os.fsync(journal.fileno())
                    if evidence.enough(plan, mode, wave, span):
                        break
        finally:
            if proc.poll() is None:
                print("  正在停服保存，请等候退出单。", flush=True)
                try:
                    proc.communicate(b"stop\n", timeout=150)
                except subprocess.TimeoutExpired:
                    print("  关服超过 150 秒，继续等候原进程，不会强杀或重启。", flush=True)
                    proc.wait()
            row["launcherExit"] = proc.returncode
        require(proc.returncode == 0, "游戏或记录器未干净退出")
