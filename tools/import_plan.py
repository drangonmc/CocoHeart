"""只读盘点停服副本的主档、旧维度和未确认同级目录，估算复制空间。"""
import argparse
import json
from pathlib import Path
import re
import shutil
import stat
import sys

import level_metadata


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
    for key in ("level.dat", "level.dat_old"):
        path = folder / key
        item = info(path)
        if item is None:
            continue
        if not stat.S_ISREG(item.st_mode):
            raise ValueError("世界主文件类型不正确")
        try:
            fields = level_metadata.read(path)
        except ValueError:
            continue
        level_metadata.validate(fields)
        return key
    raise ValueError("无法从主文件或旧备份读取有效世界资料")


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


def dimensions(extra):
    result = {"nether": ("下界", ("minecraft", "the_nether")),
              "the_end": ("末地", ("minecraft", "the_end"))}
    for name in extra:
        if not re.fullmatch("[a-z0-9_.-]+:[a-z0-9_./-]+", name):
            raise ValueError("请按 命名空间:维度名 指定数据包维度")
        namespace, path = name.split(":")
        parts = (namespace, *path.split("/"))
        if any(p in ("", ".", "..") for p in parts):
            raise ValueError("维度路径不完整")
        suffix = namespace + "_" + path
        if suffix in result or name in ("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"):
            raise ValueError("维度重复或对应同一旧目录，不能自动判断")
        result[suffix] = (name, parts)
    return result


def inspect(world, extra=(), *, review=None):
    world = world.absolute()
    if not world.name or not plain_folder(world):
        raise ValueError("请选择停服副本中的主世界目录")
    primary = check_metadata(world)
    main_content = review(world) if review else None
    rows = []
    required = 0
    known = dimensions(extra)
    prefix = world.name + "_"
    # 不能只凭下划线猜测命名空间或是否注册。先列出可能需要额外空间的目录。
    for sibling in sorted(world.parent.iterdir()):
        if not sibling.name.startswith(prefix):
            continue
        suffix = sibling.name[len(prefix):]
        if suffix in known or any(key.startswith(suffix + "/") for key in known):
            continue
        if re.fullmatch(r".+\.cocoheart-archive-(?:[0-9]+|[0-9a-f-]{36})", suffix):
            if (plain_folder(sibling) and plain_folder(sibling / "original")
                    and info(sibling / "level.dat") is None and info(sibling / "level.dat_old") is None):
                continue
        data = info(sibling)
        if data is not None and stat.S_ISDIR(data.st_mode):
            known[suffix] = ("待确认的同级目录 " + sibling.name, None)
    for key, (label, parts) in known.items():
        source = world.parent / (prefix + key)
        row = dict(dimension=label, files=0, bytes=0, status="未发现旧目录")
        rows.append(row)
        try:
            if "/" in key:
                parent = world.parent
                for name in (prefix + key).split("/")[:-1]:
                    parent /= name
                    if not plain_folder(parent):
                        break
            if not plain_folder(source):
                continue
            if source.samefile(world):
                raise ValueError("旧目录与主世界重合")
            if info(source / ".cocoheart-importing") is not None:
                raise ValueError("上次迁移未完成，请保留现场核对")
            row["files"], row["bytes"] = summarize(source)
            required += row["bytes"]
            if parts is None:
                raise ValueError("未确认该目录是否为数据包或插件维度，已计入预留空间。请核对实际维度标识")
            row["metadata"] = check_metadata(source)
            if review:
                row["content"] = review(source)
                if row["content"]["blocked"]:
                    raise ValueError("旧内容检查未通过，先核对定义、版本与备份")
            target = world
            for name in ("dimensions", *parts):
                target /= name
                if not plain_folder(target):
                    break
            else:
                if any(target.iterdir()):
                    raise ValueError("新维度非空，先核对两套资料")
            row["status"] = "需要复制并保留原件"
        except (OSError, ValueError) as failure:
            row["status"] = "需核对"
            row["problem"] = str(failure) if isinstance(failure, ValueError) else "文件无法读取或目录正在变化"
    free = shutil.disk_usage(world.parent).free
    blocked = any("problem" in r for r in rows) or required > 0 and required >= free
    if main_content and main_content["blocked"]:
        blocked = True
    return dict(mainMetadata=primary, dimensions=rows, minimumBytes=required, availableBytes=free, blocked=blocked,
                mainContent=main_content)


def describe(report):
    print("CocoHeart 旧维度盘点 · 只读")
    if report["mainContent"] is None:
        print("尚未检查旧方块或物品定义。可用 --candidate 指定配套候选目录，另加 --cache 指定原版缓存。")
    else:
        import content_check
        print("主世界 ·", content_check.MESSAGES[report["mainContent"]["finding"]])
    if report["mainMetadata"] == "level.dat_old":
        print("主世界将依赖旧备份，请先核对时间。")
    for row in report["dimensions"]:
        summary = row["dimension"] + " " + row["status"]
        if "problem" in row:
            summary += "，" + row["problem"]
        if "content" in row:
            summary += " · " + content_check.MESSAGES[row["content"]["finding"]].rstrip("。")
        if row["files"]:
            summary += f'，{row["files"]} 份文件，{row["bytes"]:,} 字节'
        if row.get("metadata") == "level.dat_old":
            summary += "，需用旧备份，请核对时间"
        print(summary)
    print(f'已盘点的复制量至少为 {report["minimumBytes"]:,} 字节，所在盘可用 {report["availableBytes"]:,} 字节。')
    if report["minimumBytes"] and report["minimumBytes"] >= report["availableBytes"]:
        print("剩余空间不足，不能开始转换。")
    if report["blocked"]:
        print("请先解决以上问题，不要自动导入。")
    print("还需留出转换、文件分配和正常存档空间。已核对主文件基础结构，未验证所有区块、数据包注册、备份一致性或运行状态。")


def with_content(world, extra, candidate, cache):
    if candidate is None:
        return inspect(world, extra)
    try:
        import content_check
        from zipfile import BadZipFile
    except ImportError:
        raise ValueError("找不到同目录的 content_check.py，请使用完整工具包") from None

    def review(path):
        try:
            return content_check.check(path, candidate, cache)
        except content_check.Invalid:
            raise
        except (OSError, ValueError, TypeError, KeyError, RecursionError, BadZipFile) as error:
            raise ValueError("未能读完旧内容，请核对 JDK、配套工具、缓存和目录权限") from error

    return inspect(world, extra, review=review)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path, help="已停机的完整副本中的主世界目录")
    parser.add_argument("--dimension", action="append", default=[], help="已确认的数据包维度，如 trial:sky。可重复")
    parser.add_argument("--json", action="store_true", help="供本地脚本读取")
    parser.add_argument("--candidate", type=Path, help="同时用配套候选的注册表核对主世界和已确认的旧维度")
    parser.add_argument("--cache", type=Path, help="原版 mojang_26.3.jar，需要 --candidate")
    args = parser.parse_args()
    if args.cache and not args.candidate:
        parser.error("--cache 需要 --candidate")
    try:
        report = with_content(args.world, args.dimension, args.candidate, args.cache)
    except (ValueError, OSError) as error:
        text = str(error) if isinstance(error, ValueError) else "无法读取目录或获取可用空间"
        print(json.dumps(dict(error=text, blocked=True), ensure_ascii=False) if args.json else text)
        sys.exit(1)
    if args.json:
        print(json.dumps(report, ensure_ascii=False))
    else:
        describe(report)
    sys.exit(2 if report["blocked"] else 0)
