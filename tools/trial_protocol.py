"""锁定 26.3 的回环试验角色。只处理已建立的试验连接，不启动游戏或选取地址。"""
import hashlib
import io
import struct
import uuid

PROTOCOL = 777
ADDRESS = "127.0.0.1"
NAME = "CocoTrial"


def profile(name):
    return uuid.UUID(bytes=hashlib.md5(("OfflinePlayer:" + name).encode()).digest(), version=3)


PLAYER = profile(NAME)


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
        self.send(0, number(PROTOCOL) + string(ADDRESS)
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


class FrameBuffer:
    """每名测试角色只积累自己的半帧，不阻塞其他角色。"""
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
