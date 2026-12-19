"""新建或前台启动一份本机白名单长跑试验。只记录单次 Java 进程，绝不自动重启。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import secrets
import shutil
import subprocess
import sys
import time
from zipfile import BadZipFile, ZipFile

from longrun_report import (Invalid, PERIOD, digest, directory, fingerprint, integer, metadata, regular,
                            require, utc_now)

CORE = "CocoHeart-26.3-dev.jar"
PLUGIN = "CocoHeartRecorder-1.0.0.jar"
WORLD = "cocoheart_trial_longrun"
HOME_FILE = "cocoheart-trial.json"
SYSTEM = platform.system() if platform.system() in ("Linux", "Windows") else "Other"
FIXED = {"server-ip": "127.0.0.1", "white-list": "true", "enforce-whitelist": "true", "enable-query": "false",
         "enable-rcon": "false", "management-server-enabled": "false", "level-name": WORLD,
         "pause-when-empty-seconds": "-1"}


def create_json(path, value):
    with path.open("x", encoding="utf8", newline="\n") as output:
        json.dump(value, output, indent=2, ensure_ascii=False)
        output.write("\n")
        output.flush()
        os.fsync(output.fileno())


def check_files(kit):
    directory(kit)
    info = metadata(kit / "kit.json")
    require(integer(info, "format") == 1, "测试包版本不符")
    require(digest(kit / CORE) == fingerprint(info, "program") and
            digest(kit / PLUGIN) == fingerprint(info, "recorder"), "核心或记录插件与测试包不符")
    with ZipFile(kit / CORE) as archive:
        require(archive.read("META-INF/versions.list").decode().split("\t")[:2] ==
                [fingerprint(info, "server"), "26.3"], "内层程序标识不符")
    return info


def verify_kit(kit):
    check_files(kit)
    names = {CORE, PLUGIN, "kit.json", "longrun.py", "longrun_report.py", "Longrun.cmd", "Longrun.sh",
             "Report-Longrun.cmd", "Report-Longrun.sh", "longrun_view.py", "longrun_view.html", "README.md", "LICENSE"}
    listing = kit / "SHA256SUMS"
    regular(listing, 65536)
    for line in listing.read_text("ascii").splitlines():
        expected, separator, name = line.partition("  ")
        require(separator and name in names and digest(kit / name) == expected, "校验清单或包内文件不一致")
        names.remove(name)
    require(not names, "校验清单不完整")


def prepare(kit, home, port, *, fixture=False):
    info = check_files(kit)
    require(1024 <= port <= 65535, "端口应在 1024 到 65535 之间")
    require(not os.path.lexists(home), "试验目录必须全新，不会复用现有目录")
    home.mkdir(mode=0o700)
    (home / "plugins").mkdir()
    (home / "observations").mkdir()
    shutil.copyfile(kit / CORE, home / CORE)
    shutil.copyfile(kit / PLUGIN, home / "plugins" / PLUGIN)
    props = {**FIXED, "server-port": str(port), "online-mode": "true", "max-players": "200"}
    if fixture:
        terrain = {"biome": "minecraft:plains", "layers": [
            {"block": "minecraft:bedrock", "height": 1}, {"block": "minecraft:dirt", "height": 2},
            {"block": "minecraft:grass_block", "height": 1}]}
        props.update({"online-mode": "false", "network-compression-threshold": "-1", "enforce-secure-profile": "false",
                      "generator-settings": json.dumps(terrain),
                      "view-distance": "3", "simulation-distance": "3", "level-type": "minecraft:flat",
                      "generate-structures": "false", "level-seed": "24680135"})
    (home / "server.properties").write_text("".join(f"{k}={v}\n" for k, v in props.items()), "ascii")
    (home / "eula.txt").write_text("eula=true\n", "ascii")
    create_json(home / HOME_FILE, dict(format=1, program=info["program"], recorder=info["recorder"],
                                       port=port, mode="fixture" if fixture else "online"))


def properties(path):
    regular(path, 1024 * 1024)
    values = {}
    for line in path.read_bytes().decode("latin1").splitlines():
        if not line.strip() or line.startswith(("#", "!")):
            continue
        key, eq, value = line.partition("=")
        require(eq and re.fullmatch("[a-zA-Z0-9_.-]+", key) and key not in values and not value.endswith("\\"),
                "试验服属性需要每行一项且不能重复，请按生成的格式填写")
        values[key] = value
    return values


def group_hash(paths):
    result = hashlib.sha256()
    for path in sorted(paths):
        result.update(bytes.fromhex(digest(path)))
    return result.hexdigest()


def inspect(kit, home):
    info = check_files(kit)
    directory(home)
    for name in ("plugins", "observations", "config", "cache", "libraries", "versions", WORLD):
        if name in ("plugins", "observations") or os.path.lexists(home / name):
            directory(home / name)
    trial = metadata(home / HOME_FILE)
    require(integer(trial, "format") == 1 and trial.get("mode") in ("fixture", "online"), "未识别的试验目录")
    require(trial.get("program") == info["program"] == digest(home / CORE) and
            trial.get("recorder") == info["recorder"] == digest(home / "plugins" / PLUGIN), "试验程序已变更，另建新场次")
    port = integer(trial, "port", 1024)
    require(port <= 65535, "端口不符")
    expected = dict(FIXED, **{"server-port": str(port), "online-mode": "true" if trial["mode"] == "online" else "false"})
    props = properties(home / "server.properties")
    require(all(props.get(k) == v for k, v in expected.items()), "隔离地址、白名单、世界、远程管理或暂停设置已变更")
    require(properties(home / "eula.txt").get("eula") == "true", "未确认此试验的游戏使用协议")
    plugins = [p for p in (home / "plugins").iterdir() if p.suffix.lower() == ".jar"]
    settings = [home / "server.properties"]
    for name in ("spigot.yml", "bukkit.yml", "config/paper-global.yml", "config/paper-world-defaults.yml"):
        if os.path.lexists(home / name):
            settings.append(home / name)
    return dict(program=info["program"], recorder=info["recorder"], server=info["server"], mode=trial["mode"],
                port=port, plugins=group_hash(plugins), pluginCount=len(plugins), settings=group_hash(settings))


# 仅统计固定的启动、保存、错误和退出信号。不向记录目录复制控制台原文。
PREFIX = re.compile(rb"^\[\d\d:\d\d:\d\d (INFO|WARN|ERROR|FATAL)\]: (.*)$")
SAVE_ERROR = re.compile(rb"failed to save|save failed|unsaved chunks|shutdown incomplete|level\.dat was not saved|"
                        rb"cannot schedule player save|failed to write chunk|save player data failed", re.I)


class Console:
    def __init__(self, run):
        self.run = run.encode("ascii")
        self.counts = dict(ready=0, start=0, closed=0, stop=0, saved=0, saveErrors=0, errors=0,
                           warnings=0, exceptions=0, timeouts=0, invalidLists=0, incomplete=0, recorderErrors=0)
        self.expected = ["start", "ready", "stop", "closed", "saving", "saved"]
        self.order = []
        self.stamps = {}

    def mark(self, key):
        self.counts[key] = self.counts.get(key, 0) + 1
        if len(self.order) < 7:
            self.order.append(key)
        self.stamps[key] = time.monotonic_ns()

    def observe(self, line):
        match = PREFIX.fullmatch(line.rstrip(b"\r\n"))
        if not match:
            if line.startswith(b"java.lang.IllegalStateException: CocoHeart: invalid user list "):
                self.counts["invalidLists"] += 1
            return
        level, message = match.groups()
        if level in (b"ERROR", b"FATAL"):
            self.counts["errors"] += 1
            if message.startswith(b"CocoHeart: shutdown incomplete"):
                self.counts["incomplete"] += 1
            if message.startswith(b"[CocoHeartRecorder] "):
                self.counts["recorderErrors"] += 1
        if level == b"WARN":
            self.counts["warnings"] += 1
        if level != b"INFO":
            if SAVE_ERROR.search(message):
                self.counts["saveErrors"] += 1
            if b"generated an exception" in message or b"Could not pass event" in message:
                self.counts["exceptions"] += 1
        if b"keepalive timeout" in message.lower() and not message.startswith(b"System chat:"):
            self.counts["timeouts"] += 1
        if level != b"INFO":
            return
        if message == b"[CocoHeartRecorder] COCO_RECORD_START " + self.run:
            self.mark("start")
        elif message == b"[CocoHeartRecorder] COCO_RECORD_CLOSED " + self.run:
            self.mark("closed")
        elif message.startswith(b"Done (") and b"! For help" in message:
            self.mark("ready")
        elif message == b"Stopping server":
            self.mark("stop")
        elif message == b"[RegionShutdownThread] Saving all worlds":
            self.mark("saving")
        elif message == b"Saved all worlds":
            self.mark("saved")

    def summary(self):
        def duration(label, end):
            return (end - self.stamps[label]) // 1_000_000 if label in self.stamps and end is not None else -1
        return dict(self.counts, ordered=self.order == self.expected,
                    shutdownMs=duration("stop", time.monotonic_ns()),
                    saveMs=duration("saving", self.stamps.get("saved")))


def optional_hash(path):
    return digest(path) if os.path.lexists(path) else None

def lock(stream):
    # 随启动器进程释放，不删除任何存档锁。游戏自身仍会取得世界锁。
    try:
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        raise Invalid("这份试验正在运行或无法取得记录锁") from None


def foreground(kit, home, heap, *, test=False):
    info = inspect(kit, home)
    require((info["mode"] == "fixture") == test, "不能混用短测角色和普通白名单启动")
    require(1024 <= heap <= 262144, "请按本机余量指定 Java 最大堆，单位 MiB")
    with (home / HOME_FILE).open("r+b") as guard:
        lock(guard)
        return launch(home, info, heap)


def launch(home, info, heap):
    run = secrets.token_hex(16)
    folder = home / "observations" / run
    folder.mkdir(mode=0o700)
    print("RUN", run, flush=True)
    print("用控制台 stop 正常结束。长跑启动器不会自动重启。", flush=True)
    options = ["java", f"-Xmx{heap}M", "-Dterminal.jline=false", "-Dterminal.ansi=false",
               "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Dcocoheart.recording=" + run]
    if info["mode"] == "fixture":
        options.append("-XX:ActiveProcessorCount=4")
    if os.name == "nt":
        options.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    cmd = options + ["-jar", CORE, "--nogui", "--host", "127.0.0.1", "--port", str(info["port"]),
                     "--online-mode", "true" if info["mode"] == "online" else "false"]
    observer = Console(run)
    begin = dict(info, format=1, run=run, periodMs=PERIOD, platform=SYSTEM, heapMiB=heap,
                 freeBytes=shutil.disk_usage(home).free, startedMs=utc_now())
    origin = time.monotonic_ns()
    console = sys.stdout.buffer
    with subprocess.Popen(cmd, cwd=home, stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as proc:
        begin["pid"] = proc.pid
        try:
            create_json(folder / "begin.json", begin)
        except OSError:
            print("起始记录写入失败。请在控制台正常 stop，本场不能作为完整记录。", file=sys.stderr, flush=True)
        while True:
            try:
                line = proc.stdout.readline(65536)
                if not line:
                    break
                observer.observe(line)
                if console is not None:
                    try:
                        console.write(line)
                        console.flush()
                    except OSError:
                        console = None
            except KeyboardInterrupt:
                # 子进程也收到了控制台中断。继续读完它自己的停服与退出结果。
                continue
        code = proc.wait()
    summary = observer.summary()
    summary.update(run=run, pid=proc.pid, runtimeMs=(time.monotonic_ns() - origin) // 1_000_000,
                   exitCode=code, finishedMs=utc_now())
    print("EXIT", code, "RUN", run, flush=True)
    try:
        summary.update(freeBytes=shutil.disk_usage(home).free, samples=optional_hash(folder / "samples.tsv"),
                       marker=optional_hash(folder / "closed.json"), begin=optional_hash(folder / "begin.json"))
        create_json(folder / "exit.json", summary)
    except (OSError, Invalid):
        print("退出单写入失败，请保留现场并核对权限和空间。", file=sys.stderr, flush=True)
        return code if 0 < code <= 255 else 3
    from longrun_report import main as report_session
    status = report_session([str(folder)])
    if code:
        return code if 0 < code <= 255 else 3
    return status


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("verify", help="离线核对测试包全部文件，不启动游戏")
    init = sub.add_parser("init", help="创建全新的白名单试验目录")
    init.add_argument("home", type=Path)
    init.add_argument("--port", type=int, default=25576)
    init.add_argument("--accept-eula", action="store_true", required=True, help="已阅读并同意 Minecraft 使用协议")
    start = sub.add_parser("start", help="前台运行一次，在游戏控制台输入 stop 正常结束")
    start.add_argument("home", type=Path)
    start.add_argument("--heap-mib", type=int, required=True)
    args = parser.parse_args(argv)
    kit = Path(__file__).resolve().parent
    try:
        if args.action == "verify":
            verify_kit(kit)
            print("长跑工具、说明及程序指纹一致。尚未核对游戏缓存、世界或运行结果。")
            return 0
        home = args.home.absolute()
        if args.action == "init":
            prepare(kit, home, args.port)
            print("已创建回环白名单试验。请按说明核对 Java、游戏缓存、可用空间与内存。")
            return 0
        return foreground(kit, home, args.heap_mib)
    except (OSError, Invalid, BadZipFile, UnicodeError, KeyError) as error:
        print("无法完整记录 ·", str(error) if isinstance(error, Invalid) else "请检查 Java、目录权限、剩余空间和文件完整性。",
              file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
