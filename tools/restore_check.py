"""为已经停服的完整副本创建目录外清单，或只读比对还原副本。"""
import argparse
from contextlib import closing
import re
import sqlite3
import hashlib
import json
from pathlib import Path
import os
import stat
import sys


def reject_link(path):
    data = path.lstat()
    if stat.S_ISLNK(data.st_mode) or getattr(data, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
        raise ValueError(f"发现链接或重解析点，请先单独核对目标和内容 {path.name}")
    return data


def checked_file(path):
    before = reject_link(path)
    if not stat.S_ISREG(before.st_mode):
        raise ValueError("发现非普通文件")
    with path.open("rb") as stream:
        current = os.fstat(stream.fileno())
        if not os.path.samestat(before, current):
            raise ValueError("读取时文件已被替换")
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    after = reject_link(path)
    if (not os.path.samestat(before, after) or before.st_size != after.st_size
            or before.st_mtime_ns != after.st_mtime_ns):
        raise ValueError("核对期间文件发生变化")
    return digest, after.st_size, after.st_mtime_ns


def snapshot(folder):
    result = {}
    dirs = [folder]
    while dirs:
        directory = dirs.pop()
        if not stat.S_ISDIR(reject_link(directory).st_mode):
            raise ValueError("需要完整目录")
        for file in sorted(directory.iterdir()):
            if stat.S_ISDIR(reject_link(file).st_mode):
                dirs.append(file)
            else:
                result[file.relative_to(folder).as_posix()] = checked_file(file)
    if not result:
        raise ValueError("不能给空目录作完整性证明")
    return result


def files(folder):
    first = snapshot(folder)
    if snapshot(folder) != first:
        raise ValueError("两次读取之间副本发生变化，不能生成或通过清单")
    return {n: info[0] for n, info in first.items()}


def ledger_revision(path):
    # 只用于已冻结且无日志的副本。只读打开，不能在这里生成数据库、日志或共享内存。
    # immutable 只读连接不一定能反映停机前的日志模式。先读主文件头的写入与读取版本。
    with path.open("rb") as stream:
        header = stream.read(20)
    if header[:16] != b"SQLite format 3\0" or len(header) != 20:
        raise ValueError("无法识别交易文件头，请保留原件")
    if header[18:20] != b"\x01\x01":
        raise ValueError("本地交易簿不接受 WAL 或未知日志模式，请保留配套文件并检查来源")
    try:
        with closing(sqlite3.connect(path.as_uri() + "?mode=ro&immutable=1", uri=True)) as db:
            db.execute("PRAGMA trusted_schema=OFF")
            rows = db.execute("SELECT slot,revision FROM ledger_checkpoint LIMIT 2").fetchall()
    except sqlite3.Error as error:
        raise ValueError("无法读取交易版本，请核对是否为已升级的完整账本") from error
    if (len(rows) != 1 or rows[0][0] != 1 or not isinstance(rows[0][1], str)
            or not re.fullmatch("[0-9a-f]{32}", rows[0][1])):
        raise ValueError("交易版本记录无效")
    return rows[0][1]


def check_books(folder, inventory, books):
    for name in books:
        # 只允许两次遍历中已核实的普通文件。清单不得指向副本之外。
        if not isinstance(name, str) or name not in inventory or name + ".checkpoint" not in inventory:
            raise ValueError("缺少交易簿或其配套文件，请使用相对路径和正斜杠")
        paths = [folder / name, folder / (name + ".checkpoint")]
        for path in paths:
            if not path.resolve(strict=True).is_relative_to(folder) or not stat.S_ISREG(reject_link(path).st_mode):
                raise ValueError("交易文件位置不符")
            if (any(path.with_name(path.name + suffix).exists() for suffix in ("-wal", "-shm", "-journal"))
                    or any(p.name.startswith(path.name + "-mj") for p in path.parent.iterdir())):
                raise ValueError("仍有交易日志或共享内存，先在独立副本完成恢复并正常停机")
        if ledger_revision(paths[0]) != ledger_revision(paths[1]):
            raise ValueError("交易簿与配套文件版本不同，请保留原件核对备份时点")


def inspect(folder, manifest, create=False, books=()):
    reject_link(folder)
    folder = folder.resolve(strict=True)
    location = manifest.resolve()
    if location.is_relative_to(folder) or manifest.absolute().is_relative_to(folder):
        raise ValueError("清单必须在副本目录外单独保管")
    if create:
        if manifest.exists() or manifest.is_symlink():
            raise FileExistsError("已有清单，拒绝覆盖")
        expected = files(folder)
        check_books(folder, expected, books)
        # 只有用户明确要求创建时才写一个新文件。失败后残缺清单不能通过格式检查。
        with manifest.open("x", encoding="utf8") as out:
            data = {"format": 1, "files": expected}
            if books:
                data["tradeBooks"] = list(books)
            json.dump(data, out, ensure_ascii=False, indent=2, sort_keys=True)
            out.write("\n")
            out.flush()
            os.fsync(out.fileno())
        return len(expected)
    if not stat.S_ISREG(reject_link(manifest).st_mode):
        raise ValueError("清单必须是普通文件")
    data = json.loads(manifest.read_text("utf8"))
    if not isinstance(data, dict) or data.get("format") != 1 or not isinstance(data.get("files"), dict) or not data["files"]:
        raise ValueError("清单无效")
    expected = data["files"]
    actual = files(folder)
    required = data.get("tradeBooks", [])
    if not isinstance(required, list):
        raise ValueError("无效的交易簿清单")
    check_books(folder, actual, [*required, *books])
    if expected != actual:
        missing = expected.keys() - actual.keys()
        unexpected = actual.keys() - expected.keys()
        changed = [k for k in actual.keys() & expected.keys() if actual[k] != expected[k]]
        differences = missing | unexpected | set(changed)
        categories = [label for word, label in (("/region/", "地形及容器"), ("/entities/", "实体"),
                      ("/players/data/", "玩家档"), ("/cocoheart-trade-checks/", "玩家交易凭据"),
                      (".sqlite", "交易或其他本地数据库"), (".checkpoint", "配套版本文件"))
                      if any(word in "/" + path for path in differences)]
        kinds = "涉及" + "、".join(categories) + "。" if categories else ""
        raise ValueError(f"缺少 {len(missing)}，多出 {len(unexpected)}，内容不同 {len(changed)}。{kinds}"
                         "请保留副本并检查备份时点，不要开服或重新发货。")
    return len(expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="已经冻结且包含世界、插件、账本和外部导出的目录")
    parser.add_argument("manifest", type=Path, help="副本外的可信清单文件")
    parser.add_argument("--create", action="store_true", help="仅给已冻结的源备份首次建立清单，禁止覆盖")
    parser.add_argument("--trade-book", action="append", default=[], metavar="相对路径",
                        help="额外核验已升级的本地交易簿与配套版本。可重复，建清单后复核自动沿用")
    args = parser.parse_args()
    try:
        count = inspect(args.folder, args.manifest, args.create, args.trade_book)
    except (ValueError, OSError) as error:
        sys.exit(f"完整性未确认。{error}")
    print("已新建清单。" if args.create else "与原备份清单一致。", count, "个文件。未检查外部数据库是否已正确导出。")
