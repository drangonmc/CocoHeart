"""供回环高峰和四地试验使用。两种读法都交给同一套游戏协议处理。"""
from array import array
import re
import sys
import time

from trial_protocol import FrameBuffer, LocalPlayer, profile


def unread(conn):
    # 不从其他连接取数据。Linux 只查本机试验客户端的内核接收队列字节数。
    if sys.platform != "linux":
        return None
    import fcntl
    import termios
    value = array("i", [0])
    fcntl.ioctl(conn, termios.FIONREAD, value, True)
    return value[0]


class PeakClient(LocalPlayer):
    def __init__(self, conn, port, name, epoch=None):
        self.buffer = FrameBuffer()
        self.epoch = epoch
        self.replies = self.beats = self.frames = self.cycles = 0
        self.arrival_max = self.reply_max = self.last = self.queue_max = self.gap_max = None
        self.invalid_clock = 0
        self.decoded = None
        self.full = False
        super().__init__(conn, port, name=name, player_id=profile(name))

    def observe_play(self, kind, packet):
        if kind == 32:
            labels = re.findall(rb"(?:multiplayer|disconnect|chat|generic|server)\.[a-z0-9._]+", packet.getvalue())
            self.full = b"multiplayer.disconnect.server_full" in labels
            print("PEAK_DISCONNECT", "full" if self.full else "other", flush=True)
        if kind == 45:
            moment = time.perf_counter_ns()
            self.decoded = moment
            self.beats += 1
            if self.last is not None:
                self.gap_max = max(self.gap_max or 0, moment - self.last)
            self.last = moment
            if self.epoch is not None:
                payload = packet.getbuffer()[packet.tell():]
                if len(payload) != 8:
                    raise ValueError("心跳记录长度不符")
                issued = int.from_bytes(payload, "big", signed=True)
                delay = time.time_ns() // 1_000_000 - self.epoch - issued
                if -5 <= delay <= 900_000:
                    self.arrival_max = max(self.arrival_max or 0, delay)
                else:
                    self.invalid_clock += 1

    def send(self, kind, data=b""):
        super().send(kind, data)
        if kind == 28 and self.decoded is not None:
            self.replies += 1
            self.reply_max = max(self.reply_max or 0, time.perf_counter_ns() - self.decoded)
            self.decoded = None

    def read_ready(self, stream):
        self.cycles += 1
        if stream is not None:
            self.receive(stream)
            self.frames += 1
            return
        # 每个就绪角色每轮取一小段，只处理已完整到达的包。半包留在该角色自己的缓冲中。
        block = self.connection.recv(65536)
        for frame in self.buffer.feed(block):
            self.receive(frame)
            self.frames += 1

    def sample(self):
        waiting = unread(self.connection)
        if waiting is not None:
            self.queue_max = max(self.queue_max or 0, waiting)

    def summary(self):
        return dict(frames=self.frames, reads=self.cycles, beats=self.beats, replies=self.replies, full=self.full,
                    clientArrivalMaxMs=self.arrival_max, invalidClock=self.invalid_clock,
                    clientReplyMaxMs=millis(self.reply_max), clientGapMaxMs=millis(self.gap_max),
                    unreadMaxBytes=self.queue_max, partialBytes=len(self.buffer.data))


def millis(value):
    return None if value is None else round(value / 1e6, 3)


class Monitor:
    def __init__(self, mode, trace):
        self.mode = mode
        self.trace = trace
        self.clients = []
        self.begun = time.perf_counter_ns()
        self.stop_time = self.stop_cpu = None
        self.busy = time.process_time_ns()
        self.longest = self.max_read = 0
        self.last = None

    def tick(self):
        now = time.perf_counter_ns()
        if self.last is not None:
            self.longest = max(self.longest, now - self.last)
        self.last = now

    def receive(self, client, stream):
        start = time.perf_counter_ns()
        try:
            client.read_ready(stream)
        finally:
            self.max_read = max(self.max_read, time.perf_counter_ns() - start)

    def stop(self):
        self.stop_time = time.perf_counter_ns()
        self.stop_cpu = time.process_time_ns()

    def report(self, lines):
        # 仅写出试验编号和汇总值，绝不复制错误原文、地址或原始通信内容。
        epochs = [int(v) for v in re.findall(r"PEAK_EPOCH (-?\d+)", lines)]
        drift = max(epochs) - min(epochs) if len(epochs) >= 2 else None
        server = {}
        for entry in re.findall(r"PEAK_LINK i=\d+(?: [a-zA-Z]+=-?\d+)+", lines):
            row = {key: int(value) for key, value in re.findall(r"([a-zA-Z]+)=(-?\d+)", entry)}
            index = row.pop("i")
            if index in server:
                raise ValueError("重复的服务端计时记录")
            server[index] = {k: None if v < 0 else v for k, v in row.items()}
        actors = []
        for index, client in enumerate(self.clients):
            metrics = client.summary()
            if drift is None or drift > 10 or metrics["invalidClock"]:
                metrics["clientArrivalMaxMs"] = None
            metrics.update(index=index, server=server.get(index))
            actors.append(metrics)
        return dict(reader=self.mode, observation=self.trace, elapsedMs=millis((self.stop_time or time.perf_counter_ns()) - self.begun),
                    clientCpuMs=millis((self.stop_cpu or time.process_time_ns()) - self.busy), maxLoopMs=millis(self.longest),
                    maxReadMs=millis(self.max_read), clockDriftMs=drift, clients=actors,
                    arrived=bool(re.search(r"PEAK_ARRIVED \d+", lines)), completed=bool(re.search(r"PEAK_DONE \d+", lines)),
                    earlyLeaves=sorted(set(map(int, re.findall(r"PEAK_EARLY_LEAVE i=(\d+)", lines)))),
                    timeouts=sorted(set(map(int, re.findall(r"CocoPeak(\d{3}) was kicked due to keepalive timeout!", lines)))))
