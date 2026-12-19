"""只读盘点停服副本中的旧下界和末地，估算首次导入需要的额外空间。"""
import argparse
import json
from pathlib import Path
import shutil
import stat
import sys


def info(path):
    try:
        data = path.lstat()
    except FileNotFoundError:
        return None
    if stat.S_ISLNK(data.st_mode) or getattr(data, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
        raise ValueError("发现链接或挂载重解析点，请先核对实际存储位置")
    return data


def plain_folder(path):
    data = info(path)
    if data is not None and not stat.S_ISDIR(data.st_mode):
        raise ValueError("目录位置被其他类型的文件占用")
    return data is not None


def check_metadata(folder):
    valid = False
    for key in ("level.dat", "level.dat_old"):
        item = info(folder / key)
        if item is None:
            continue
        if not stat.S_ISREG(item.st_mode):
            raise ValueError("世界主文件类型不正确")
        valid |= item.st_size > 0
    if not valid:
        raise ValueError("没有找到非空世界主文件或旧备份")


def summarize(folder):
    queue = [folder]
    total = count = 0
    while queue:
        current = queue.pop()
        if not plain_folder(current):
            raise ValueError("盘点过程中目录发生变化")
        for path in current.iterdir():
            entry = info(path)
            if entry is None:
                raise ValueError("盘点过程中文件发生变化")
            if stat.S_ISDIR(entry.st_mode):
                queue.append(path)
            elif not stat.S_ISREG(entry.st_mode):
                raise ValueError("发现非普通文件，请先核对")
            elif path != folder / "session.lock":
                total += entry.st_size
                count += 1
    return count, total


def inspect(world):
    world = world.absolute()
    if not world.name or not plain_folder(world):
        raise ValueError("请选择停服副本中的主世界目录")
    check_metadata(world)
    rows = []
    required = 0
    for key, dimension, label in [("nether", "the_nether", "下界"), ("the_end", "the_end", "末地")]:
        source = world.with_name(world.name + "_" + key)
        row = dict(dimension=label, files=0, bytes=0, status="未发现旧目录")
        rows.append(row)
        try:
            if not plain_folder(source):
                continue
            if source.samefile(world):
                raise ValueError("旧目录与主世界重合")
            if info(source / ".cocoheart-importing") is not None:
                raise ValueError("上次迁移未完成，请保留现场核对")
            check_metadata(source)
            target = world
            for name in ("dimensions", "minecraft", dimension):
                target /= name
                if not plain_folder(target):
                    break
            else:
                if any(target.iterdir()):
                    raise ValueError("新维度非空，先核对两套资料")
            row["files"], row["bytes"] = summarize(source)
            required += row["bytes"]
            row["status"] = "需要复制并保留原件"
        except (OSError, ValueError) as failure:
            row["status"] = "需核对"
            row["problem"] = str(failure) if isinstance(failure, ValueError) else "文件无法读取或目录正在变化"
    free = shutil.disk_usage(world.parent).free
    blocked = any("problem" in r for r in rows) or required > 0 and required >= free
    return dict(dimensions=rows, minimumBytes=required, availableBytes=free, blocked=blocked)


def describe(report):
    print("CocoHeart 旧维度盘点 · 只读")
    for row in report["dimensions"]:
        summary = row["dimension"] + " " + row["status"]
        if "problem" in row:
            summary += "，" + row["problem"]
        elif row["files"]:
            summary += f'，{row["files"]} 份文件，{row["bytes"]:,} 字节'
        print(summary)
    print(f'已盘点的复制量至少为 {report["minimumBytes"]:,} 字节，所在盘可用 {report["availableBytes"]:,} 字节。')
    if report["minimumBytes"] and report["minimumBytes"] >= report["availableBytes"]:
        print("剩余空间不足，不能开始转换。")
    if report["blocked"]:
        print("请先解决以上问题，不要自动导入。")
    print("还需留出转换、文件分配和正常存档空间。未验证实际存档内容、备份一致性或运行状态。")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path, help="已停机的完整副本中的主世界目录")
    parser.add_argument("--json", action="store_true", help="供本地脚本读取")
    args = parser.parse_args()
    try:
        report = inspect(args.world)
    except (ValueError, OSError) as error:
        text = str(error) if isinstance(error, ValueError) else "无法读取目录或获取可用空间"
        print(json.dumps(dict(error=text, blocked=True), ensure_ascii=False) if args.json else text)
        sys.exit(1)
    if args.json:
        print(json.dumps(report, ensure_ascii=False))
    else:
        describe(report)
    sys.exit(2 if report["blocked"] else 0)
