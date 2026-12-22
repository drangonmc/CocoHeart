"""只读检查停服副本的旧方块与物品。使用本地候选程序的注册表，不读取插件参数或连接服务器。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from zipfile import BadZipFile, ZipFile


CORE = "CocoHeart-26.3-dev.jar"
CACHE = "mojang_26.3.jar"
VANILLA = "d052f14d7a173734fba553711e5b570162e2f2a313267ee31a21b975a679be64"
MESSAGES = {
    "CLEAR": "在本次受检范围内没有遇到缺失的旧版内容定义。",
    "BACKUP": "世界主档无法使用，需要旧备份。请先核对两代时间和整套资料。",
    "BLOCK": "有旧方块未注册。打开后可能变成空气。",
    "ITEM": "有旧物品未注册。打开后可能变成空格。",
    "ENTITY": "有旧实体未注册。打开后可能不再生成。",
    "BLOCK_ENTITY": "有旧方块实体未注册。打开后可能丢失内部资料。",
    "METADATA": "无法确认世界版本或两代主档。请核对目录和停服备份。",
    "STORAGE": "无法完整检查区块或玩家档。请核对链接、外置区块、文件完整性及读取权限。",
}


class Invalid(ValueError):
    pass


def require(ok, message):
    if not ok:
        raise Invalid(message)


def inspect_path(path, folder=False):
    entry = path.lstat()
    require(not stat.S_ISLNK(entry.st_mode) and not getattr(entry, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT,
            "不直接检查链接或重解析点。请使用实际副本路径。")
    require(stat.S_ISDIR(entry.st_mode) if folder else stat.S_ISREG(entry.st_mode), "文件或目录类型不符。")
    return entry


def verified(path, expected):
    require(type(expected) is str and re.fullmatch("[0-9a-f]{64}", expected), "程序或缓存清单无效。")
    before = inspect_path(path)
    with path.open("rb") as stream:
        require(os.path.samestat(before, os.fstat(stream.fileno())), "读取时文件已变化。")
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    require(actual == expected, "文件指纹与指定的 26.3 程序和缓存不符。")


def classpath(core, home, expected):
    files = []
    with ZipFile(core) as jar:
        for group in ("versions", "libraries"):
            names = jar.read("META-INF/" + group + ".list").decode("utf8").splitlines()
            require(len(names) == (1 if group == "versions" else 105), "程序依赖数与锁定版本不符。")
            for name in names:
                digest, version, relative = name.split("\t")
                if group == "versions":
                    require(version == "26.3" and digest == expected, "内层核心与清单不符。")
                parts = relative.split("/")
                require(all(p not in ("", ".", "..") and re.fullmatch(r"[-A-Za-z0-9_+.]+", p) for p in parts),
                        "运行库清单路径无效。")
                path = home / group
                for part in parts:
                    inspect_path(path, folder=True)
                    path /= part
                verified(path, digest)
                require(os.pathsep not in str(path), "请选用不含类路径分隔符的程序目录。")
                files.append(str(path))
    return os.pathsep.join(files)


def process(cmd, home):
    result = subprocess.run(cmd, cwd=home, stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    require(not result.returncode, "检查程序未正常完成。请使用配套 26.3 核心、JDK 25 和完整缓存。")
    return result.stdout


def program_name(info):
    # 离线套件没有源码构建模块。只按版本生成固定文件名，绝不把清单中的路径直接拿来执行。
    require(isinstance(info, dict), "程序清单格式无效。")
    name = CORE
    if any(k in info for k in ("release", "build", "sourceDate")):
        version = info.get("release")
        require(isinstance(version, str) and re.fullmatch(r"[0-9]{1,5}(?:\.[0-9]{1,5}){2}", version)
                and type(info.get("build")) is int and info["build"] > 0, "发行版本或构建号无效。")
        name = f"CocoHeart-{version}-MC26.3.jar"
        require("file" in info, "缺少发行程序名称。")
    require(info.get("file", name) == name, "程序名与版本不一致。")
    return name


def check(world, candidate, cache=None):
    world, candidate = world.absolute(), candidate.absolute()
    for directory in (candidate, world):
        inspect_path(directory, folder=True)
    manifest = candidate / "candidate.json"
    require(inspect_path(manifest).st_size <= 1024 * 1024, "候选清单过大。")
    info = json.loads(manifest.read_text("utf8"))
    core = candidate / program_name(info)
    verified(core, info["sha256"])
    source = Path(__file__).resolve().with_name("ContentCheck.java")
    inspect_path(source)
    require(not Path(tempfile.gettempdir()).resolve().is_relative_to(world.resolve()), "临时目录不能位于受检世界内。")
    with tempfile.TemporaryDirectory(prefix="coco-content-") as working:
        home = Path(working).resolve()
        options = ["java", "-Xmx1500M", "-XX:ActiveProcessorCount=4", "--enable-native-access=ALL-UNNAMED",
                   "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Dcocoheart.offline=true"]
        if cache is None:
            cache = candidate / "cache" / CACHE
        else:
            require(cache.is_file(), "指定的缓存不可用。")
        if cache.is_file():
            verified(cache, VANILLA)
            (home / "cache").mkdir()
            shutil.copyfile(cache, home / "cache" / CACHE)
            verified(home / "cache" / CACHE, VANILLA)
            process([*options, "-Dpaperclip.patchonly=true", "-jar", core], home)
            runtime = home
        else:
            require(not os.path.lexists(cache), "提供的缓存不是常规文件。")
            require((candidate / "versions").is_dir() and (candidate / "libraries").is_dir(),
                    "缺少游戏缓存。请用 --cache 指定已核对的 mojang_26.3.jar，或使用已完整展开的程序目录。")
            runtime = candidate
        cp = classpath(core, runtime, info["serverSha256"])
        # 直接使用 JDK 源文件入口，所有游戏日志和临时编译结果都归本次临时目录。
        raw = process([*options, "-cp", cp, source, world], home)
    matches = re.findall(rb"(?m)^CONTENT_CHECK ([A-Z_]+) ([0-9]{1,19})\r?$", raw)
    require(len(matches) == 1, "没有取得唯一的内容检查结果。")
    kind = matches[0][0].decode("ascii")
    require(kind in MESSAGES, "内容检查结果不完整。")
    return dict(program=info["sha256"], server=info["serverSha256"], finding=kind, blocked=kind != "CLEAR",
                scanMs=round(int(matches[0][1]) / 1e6, 3), targetAccepted=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("world", type=Path, help="停服备份中的一个世界目录。每个旧的同级维度也要单独检查")
    parser.add_argument("--candidate", type=Path, required=True, help="包含候选核心和 candidate.json 的目录")
    parser.add_argument("--cache", type=Path, help="本机已核对的原版 mojang_26.3.jar")
    parser.add_argument("--json", action="store_true", help="只显示脱敏摘要")
    args = parser.parse_args()
    try:
        outcome = check(args.world, args.candidate, args.cache)
    except (OSError, ValueError, KeyError, TypeError, RecursionError, BadZipFile) as error:
        reason = str(error) if isinstance(error, Invalid) else "输入、JDK 或目录不可用，未检查完毕。"
        outcome = dict(error=reason, blocked=True, targetAccepted=False)
    if args.json:
        print(json.dumps(outcome, ensure_ascii=False))
    elif "error" in outcome:
        print("无法复核旧内容。", outcome["error"])
    else:
        print("旧世界内容检查 · 只读 ·", outcome["program"][:16])
        print(MESSAGES[outcome["finding"]])
        if outcome["blocked"]:
            print("先保留升级前备份，补齐配套定义并核对。不要用旧程序打开升级后的文件。")
        print("本次没有开服或修改原件。未核实所有插件业务、客户端、其他同级目录或完整迁移。")
    return 1 if "error" in outcome else 2 if outcome["blocked"] else 0


if __name__ == "__main__":
    sys.exit(main())
