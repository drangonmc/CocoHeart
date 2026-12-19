"""只读盘点世界主文件。完整遍历 NBT 结构，不实例化游戏物品或修改备份。"""
import gzip
import zlib


MAX_BYTES = 100 * 1024 * 1024
WORLD_VERSION = 5023


class Reader:
    def __init__(self, raw):
        self.raw = memoryview(raw)
        self.pos = 0
        self.values = {}

    def take(self, n):
        if n < 0 or self.pos + n > len(self.raw):
            raise ValueError("主文件结构截断")
        self.pos += n
        return self.raw[self.pos-n:self.pos]

    def number(self, n):
        return int.from_bytes(self.take(n), "big", signed=n == 4)

    def text(self):
        return self.take(self.number(2))

    def skip(self, kind, depth, scope=None):
        if depth > 400:
            raise ValueError("主文件层数超出盘点范围")
        sizes = (0, 1, 2, 4, 8, 4, 8)
        if 1 <= kind <= 6:
            self.take(sizes[kind])
        elif kind in (7, 11, 12):
            self.take(self.number(4) * {7: 1, 11: 4, 12: 8}[kind])
        elif kind == 8:
            self.text()
        elif kind == 9:
            subtype = self.number(1)
            count = self.number(4)
            if count < 0 or subtype > 12 or (count and not subtype) or count > len(self.raw) - self.pos:
                raise ValueError("主文件列表无效")
            if 1 <= subtype <= 6:
                self.take(count * sizes[subtype])
            else:
                for _ in range(count):
                    self.skip(subtype, depth + 1)
        elif kind == 10:
            while True:
                nested = self.number(1)
                if not nested:
                    break
                key = self.text()
                if scope == "root" and key == b"Data":
                    if nested != 10:
                        raise ValueError("缺少世界资料")
                    self.skip(nested, depth + 1, "data")
                elif scope == "data" and key == b"Version" and nested == 10:
                    self.skip(nested, depth + 1, "version")
                elif (scope == "data" and key in (b"DataVersion", b"version")
                      or scope == "version" and key == b"Id") and nested == 3:
                    self.values[bytes(key)] = self.number(4)
                else:
                    self.skip(nested, depth + 1)
        else:
            raise ValueError("无法识别主文件字段")

    def inspect(self):
        if self.number(1) != 10:
            raise ValueError("主文件根结构无效")
        self.text()
        self.skip(10, 0, "root")
        if self.pos != len(self.raw) or b"version" not in self.values:
            raise ValueError("缺少世界格式或存在多余数据")
        return self.values


def read(path):
    try:
        with gzip.open(path, "rb") as stream:
            data = stream.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            raise ValueError("主文件超出盘点范围")
        return Reader(data).inspect()
    except (gzip.BadGzipFile, EOFError, zlib.error, RecursionError) as error:
        raise ValueError("主文件压缩数据损坏或不完整") from error


def validate(fields):
    if max(fields.get(b"DataVersion", -1), fields.get(b"Id", -1)) > WORLD_VERSION:
        raise ValueError("世界版本较新，不能自动降级")
    if fields.get(b"version") != 19133:
        raise ValueError("旧世界格式需另行核对，不能判为可直接导入")
