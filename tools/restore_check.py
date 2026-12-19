"""为已经停服的完整副本创建目录外清单，或只读比对还原副本。"""
import argparse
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


def inspect(folder, manifest, create=False):
    reject_link(folder)
    folder = folder.resolve(strict=True)
    location = manifest.resolve()
    if location.is_relative_to(folder) or manifest.absolute().is_relative_to(folder):
        raise ValueError("清单必须在副本目录外单独保管")
    if create:
        if manifest.exists() or manifest.is_symlink():
            raise FileExistsError("已有清单，拒绝覆盖")
        expected = files(folder)
        # 只有用户明确要求创建时才写一个新文件。失败后残缺清单不能通过格式检查。
        with manifest.open("x", encoding="utf8") as out:
            json.dump({"format": 1, "files": expected}, out, ensure_ascii=False, indent=2, sort_keys=True)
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
    if expected != actual:
        missing = expected.keys() - actual.keys()
        unexpected = actual.keys() - expected.keys()
        changed = [k for k in actual.keys() & expected.keys() if actual[k] != expected[k]]
        raise ValueError(f"缺少 {len(missing)}，多出 {len(unexpected)}，内容不同 {len(changed)}。"
                         "请保留副本并检查备份时点，不要开服或重新发货。")
    return len(expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="已经冻结且包含世界、插件、账本和外部导出的目录")
    parser.add_argument("manifest", type=Path, help="副本外的可信清单文件")
    parser.add_argument("--create", action="store_true", help="仅给已冻结的源备份首次建立清单，禁止覆盖")
    args = parser.parse_args()
    try:
        count = inspect(args.folder, args.manifest, args.create)
    except (ValueError, OSError) as error:
        sys.exit(f"完整性未确认。{error}")
    print("已新建清单。" if args.create else "与原备份清单一致。", count, "个文件。未检查外部数据库是否已正确导出。")
