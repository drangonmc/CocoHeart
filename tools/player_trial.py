"""仅限本机一次性测试世界的 26.3 玩家存档演练。"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import select
import socket
import struct
import subprocess
import sys
import tempfile
import time
import uuid
from zipfile import ZipFile

import reference
import region_trial
import storage_trial

ADDRESS = "127.0.0.1"
NAME = "CocoTrial"
PLAYER = uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + NAME).encode()).digest(), version=3)


def number(value):
    data = bytearray()
    while value >= 128:
        data.append((value & 127) | 128)
        value >>= 7
    data.append(value)
    return bytes(data)


def read_number(stream):
    result = 0
    for shift in range(0, 35, 7):
        byte = stream.read(1)
        if not byte:
            raise EOFError("测试连接已结束")
        result |= (byte[0] & 127) << shift
        if byte[0] < 128:
            return result
    raise ValueError("无效的数字")


def string(text):
    data = text.encode()
    return number(len(data)) + data


class LocalPlayer:
    """只负责测试角色进服、载入确认和保活。物品操作由测试插件完成。"""

    view_distance = 3
    locale = "zh_cn"

    def __init__(self, connection, port, *, name=NAME, player_id=PLAYER):
        self.connection = connection
        self.state = "login"
        self.confirmations = 0
        self.send(0, number(reference.BASE["mojang"]["protocolVersion"]) + string(ADDRESS)
                  + struct.pack(">H", port) + number(2))
        self.send(0, string(name) + player_id.bytes)

    def send(self, kind, data=b""):
        body = number(kind) + data
        self.connection.sendall(number(len(body)) + body)

    def observe_play(self, kind, packet):
        """普通测试不解读地形。跑图客户端在这里记录完整收到的区块。"""

    def receive(self, stream):
        size = read_number(stream)
        if not 0 < size <= 8 * 1024 * 1024:
            raise ValueError("测试包长度不符")
        data = bytearray()
        while len(data) < size:
            part = stream.read(size - len(data))
            if not part:
                raise EOFError("测试连接已结束")
            data.extend(part)
        packet = io.BytesIO(data)
        kind = read_number(packet)
        if self.state == "play":
            self.observe_play(kind, packet)
        if self.state == "play" and kind == 84:
            self.send(44)
            return
        if self.state == "login":
            if kind != 2:
                raise RuntimeError(f"测试角色未完成登录 {kind}")
            self.send(3)
            self.state = "config"
            self.send(0, string(self.locale) + bytes([self.view_distance, 0, 1, 127, 1, 0, 0, 0]))
        elif self.state == "config":
            if kind == 15:
                self.send(7, number(0))
            elif kind in (4, 5):
                self.send(kind, packet.read())
            elif kind == 3:
                self.send(3)
                self.state = "play"
            elif kind == 2:
                raise RuntimeError("配置阶段被断开")
        elif kind == 73:
            teleport_id = read_number(packet)
            position = packet.read(24)
            packet.read(24)  # 速度不属于位置确认。
            rotation = packet.read(8)
            self.send(0, number(teleport_id) + position + rotation)
            if self.confirmations == 0:
                self.send(44)
            self.confirmations += 1
        elif kind == 45:
            self.send(28, packet.read())
        elif kind == 11:
            self.send(11, struct.pack(">f", 8.0))
        elif kind == 62:
            self.send(45, packet.read())
        elif kind == 32:
            raise RuntimeError("游戏阶段被断开")


def prepare(home):
    storage_trial.new_server(home, "cocoheart_trial_player")
    profile = [{"name": NAME, "uuid": str(PLAYER)}]
    (home / "whitelist.json").write_text(json.dumps(profile), encoding="utf-8")
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text(
        "_version: 31\nplayer-auto-save:\n  rate: 12000\n", encoding="ascii")
    (home / "plugins").mkdir()
    with ZipFile(home / "plugins/player-trial.jar", "w") as plugin:
        plugin.writestr("plugin.yml", "name: CocoHeartPlayerTrial\nversion: '1'\n"
                        f"main: {reference.BASE['package']}.verify.PlayerSaveTrial\n"
                        f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        cls = next(reference.CLASSES.rglob("PlayerSaveTrial.class"))
        plugin.write(cls, cls.relative_to(reference.CLASSES).as_posix())


def connect(log, port, phase, process, *, marker=None, timeout=65):
    if marker is None:
        marker = "PLAYER_TRIAL_RETRY_OK" if phase == "write" else "PLAYER_TRIAL_READ_OK"
    deadline = time.monotonic() + timeout
    while "Done (" not in log.read_text(encoding="utf-8", errors="replace"):
        if process.poll() is not None or time.monotonic() > deadline:
            raise RuntimeError(f"未完成启动 {log}")
        time.sleep(0.2)
    lines = log.read_text(encoding="utf-8", errors="replace")
    if f"Starting Minecraft server on {ADDRESS}:{port}" not in lines or process.poll() is not None:
        raise RuntimeError("未确认测试服监听地址")
    with socket.create_connection((ADDRESS, port), timeout=6) as conn, conn.makefile("rb", buffering=0) as stream:
        player = LocalPlayer(conn, port)
        while time.monotonic() < deadline:
            if select.select([conn], [], [], 0.05)[0]:
                player.receive(stream)
            lines = log.read_text(encoding="utf-8", errors="replace")
            if "generated an exception" in lines or "PLAYER_TRIAL_TELEPORT_FAILED" in lines:
                raise RuntimeError(f"玩家测试失败 {log}")
            if marker in lines and player.confirmations >= (2 if phase == "write" else 1):
                if phase == "write":
                    # 保持连接到进程停止，只在确认自动保存成功后中断本次新建的测试服。
                    process.kill()
                    process.wait(timeout=15)
                return player.confirmations
    raise TimeoutError(f"未收到玩家数据确认 {log}")


def configure_port(home):
    with socket.socket() as probe:
        probe.bind((ADDRESS, 0))
        port = probe.getsockname()[1]
    config = home / "server.properties"
    lines = config.read_text(encoding="utf-8").splitlines()
    settings = {"server-port": port, "online-mode": "false", "network-compression-threshold": -1,
                "enforce-secure-profile": "false", "server-ip": ADDRESS, "white-list": "true"}
    lines = [line for line in lines if line.split("=", 1)[0] not in settings]
    lines.extend(f"{key}={value}" for key, value in settings.items())
    config.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return port


def run(home, launcher, brand, phase):
    port = configure_port(home)
    command = ["java", "-Xmx2G", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false",
               "-Dterminal.ansi=false", "-Dcocoheart.playerTrial=" + phase]
    if sys.platform == "win32":
        command.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    log = home.parent / (phase + ".log")
    with log.open("wb") as output:
        server = subprocess.Popen([*command, "-jar", launcher, "--nogui"], cwd=home,
                                  stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        try:
            count = connect(log, port, phase, server)
        finally:
            if server.poll() is None:
                try:
                    server.communicate(b"stop\n", timeout=70)
                finally:
                    if server.poll() is None:
                        server.kill()
                        server.wait()
    text = log.read_text(encoding="utf-8", errors="replace")
    if f"Loading {brand} {reference.VERSION}-" not in text or " FATAL]:" in text:
        raise RuntimeError(f"测试服版本或运行状态不符 {log}")
    if phase == "write":
        errors = [line for line in text.splitlines() if " ERROR]:" in line]
        if (len(errors) != 1 or "CocoHeart: failed to save player data" not in errors[0]
                or text.count("PLAYER_TRIAL_FAULT ") != 1 or text.count("PLAYER_TRIAL_RETRY_OK") != 1
                or "Stopping server" in text):
            raise RuntimeError(f"没有命中预定故障、出现额外错误或发生正常停服 {log}")
    if phase == "read" and (server.returncode or storage_trial.has_errors(text) or "Saved all worlds" not in text):
        raise RuntimeError(f"重新登录异常 {log}")
    return {"positionConfirmations": count, "logSha256": hashlib.sha256(log.read_bytes()).hexdigest(),
            "receipts": [line.split("PLAYER_TRIAL_")[-1] for line in text.splitlines() if "PLAYER_TRIAL_" in line]}


def trial(args):
    launcher, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="player-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    prepare(home)
    report = {"server": launcher.name}
    for phase in ("write", "read"):
        report[phase] = run(home, launcher, brand, phase)
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(report)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--candidate", type=Path)
    target.add_argument("--official", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    trial(args)
