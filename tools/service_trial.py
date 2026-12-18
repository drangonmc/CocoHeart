"""在全新的本地白名单服上逐份验证真实插件。仅使用指定指纹文件与本地数据。"""
import argparse
from contextlib import ExitStack
import hashlib
import json
from pathlib import Path
import re
import select
import shutil
import socket
import struct
import tempfile
import time

import maintenance_build
import item_trial
import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import world_trial
from zipfile import ZipFile

ENDERS = ("quick-enderchest", "ender-link", "enhancedechest")
SAMPLES = ENDERS + ("pvaults", "serverhomes", "simplehomes1", "haieconomy", "axovaults")
CATALOG = json.loads((reference.ROOT / "verification/service-plugins.json").read_text("utf8"))


def install(home, plugins, slug):
    entry = next(e for e in CATALOG if e["slug"] == slug)
    path = home / "plugins" / (entry["name"] + ".jar")
    shutil.copyfile(plugins / (slug + ".jar"), path)
    if (hashlib.sha512(path.read_bytes()).hexdigest() != entry["sha512"]
            or legacy_trial.sha(path) != entry["sha256"]):
        raise ValueError("插件指纹不符 " + slug)
    if slug == "simplehomes1":
        folder = path.with_suffix("")
        folder.mkdir()
        (folder / "config.yml").write_text("Update:\n  enabled: false\n  notify-on-join: false\n", "utf8")
    return entry["name"], path, entry["sha256"]


def install_team(home, plugins, notices):
    files = []
    for name in ("serverhomes", "haieconomy", "vaultunlocked"):
        files.append(install(home, plugins, name))
    catalog = json.loads((reference.ROOT / "verification/publisher-plugins.json").read_text("utf8"))
    notice = next(e for e in catalog if e["slug"] == "mintautobroadcast")
    jar = home / "plugins/MintAutoBroadcast.jar"
    shutil.copyfile(notices / "mintautobroadcast.jar", jar)
    if (hashlib.sha512(jar.read_bytes()).hexdigest() != notice["sha512"]
            or legacy_trial.sha(jar) != notice["sha256"]):
        raise ValueError("公告样本文件不符")
    files.append(("MintAutoBroadcast", jar, notice["sha256"]))
    jar.with_suffix("").mkdir()
    (jar.with_suffix("") / "config.yml").write_text(
        "interval-seconds: 1\nannouncement-sound:\n  enabled: false\nannouncements:\n  '1':\n    - 'TEAM-NOTICE'\n", "utf8")
    return files


def console_text(log):
    raw = log.read_bytes()
    try:
        return raw.decode("utf8")
    except UnicodeDecodeError:
        return raw.decode("gb18030", errors="replace")


class Observer(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(x.decode() for x in re.findall(rb"TEAM-AFTER|TEAM-NOTICE", packet.getvalue()))


def interact(log, proc, port):
    clients = {}
    sent = set()
    requests = set()
    cancel_sent = repeated = False
    trial = log.parent / "test"
    retry = (trial / "retry.trial").exists()
    partial = (trial / "partial.trial").exists()
    mismatch = (partial or (trial / "stale.trial").exists()) and log.name == "write.log"
    restored = False
    withheld = None
    deadline = time.monotonic() + 125
    with ExitStack() as stack:
        while time.monotonic() < deadline and proc.poll() is None:
            text = log.read_text("utf8", errors="replace")
            if any(x in text for x in (" ERROR]", "FATAL]", "generated an exception", "Could not pass event")):
                raise RuntimeError(f"试验异常 {log}")
            if "SERVICE_READY " not in text or "Done (" not in text:
                time.sleep(.1)
                continue
            if not clients:
                if f"Starting Minecraft server on 127.0.0.1:{port}" not in text:
                    raise ValueError("未确认回环地址")
                for who in legacy_trial.ACTORS:
                    conn = stack.enter_context(socket.create_connection((player_trial.ADDRESS, port), timeout=10))
                    stream = stack.enter_context(conn.makefile("rb", buffering=0))
                    clients[conn] = (who, Observer(conn, port, who), stream)
            for conn in select.select(list(clients), [], [], .04)[0]:
                _, client, stream = clients[conn]
                client.receive(stream)
            for who, menu, state, slot in re.findall(r"SERVICE_CLICK (\w+) (\d+) (\d+) (\d+)", text):
                if who not in sent:
                    client = next(c for name, c, _ in clients.values() if name == who)
                    packet = player_trial.number(int(menu)) + player_trial.number(int(state))
                    client.send(18, packet + struct.pack(">hb", int(slot), 0) + player_trial.number(1) + bytes([0, 0]))
                    sent.add(who)
            for request in re.findall(r"SERVICE_MAINTAIN (busy|ready)", text):
                if request not in requests:
                    if request == "ready" and "busy" in requests and "维护中止" not in console_text(log):
                        raise ValueError("光标占用时未明确拒绝")
                    proc.stdin.write(b"cocoheartmaintain AxoVaults\n")
                    proc.stdin.flush()
                    requests.add(request)
            if retry and not repeated:
                lines = console_text(log)
                if not cancel_sent and "已关闭并等待核对" in lines:
                    proc.stdin.write(b"cocoheartmaintain cancel\n")
                    proc.stdin.flush()
                    cancel_sent = True
                if cancel_sent and "服主取消" in lines:
                    proc.stdin.write(b"cocoheartmaintain AxoVaults\n")
                    proc.stdin.flush()
                    repeated = True
            if mismatch and not restored and "已关闭并等待核对" in console_text(log):
                # 仅在新建的试验目录中，用内容相同、版本过旧的页面验证不能提前放行。
                if withheld is None:
                    files = sorted((trial / "plugins/AxoVaults/vaults").glob("*/1.yml"))
                    if len(files) == 2:
                        file = files[0]
                        data = file.read_bytes()
                        stale = b"contents-data: [" if partial else re.sub(rb"(?m)^revision: [0-9]+", b"revision: 0", data)
                        if data != stale and len(data) > 800:
                            file.write_bytes(stale)
                            withheld = (file, data, stale, time.monotonic())
                elif time.monotonic() - withheld[3] > 2.3:
                    file, data, stale, _ = withheld
                    if file.read_bytes() != stale or "SERVICE_STOPPED " in text:
                        raise ValueError("版本变化或过早停用")
                    file.write_bytes(data)
                    restored = True
            if mismatch and "SERVICE_DONE " in text and not restored:
                raise ValueError("没有观察到陈旧文件等待")
            if "SERVICE_DONE " in text and all(c.confirmations for _, c, _ in clients.values()):
                return sorted(sent), {name: c.seen for name, c, _ in clients.values()}
    raise TimeoutError(f"业务未完成 {log}")


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    cp = reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="service-" + args.case + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "service")
    actors = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")
    metrics = home / "plugins/bStats"
    metrics.mkdir()
    (metrics / "config.yml").write_text("enabled: false\n", "utf8")
    if args.close_first:
        if not args.stop or args.case not in ("pvaults", "axovaults"):
            raise ValueError("先关窗组仅用于停用个人仓库")
        (home / "close-first.trial").touch()
    if args.stop:
        if args.case not in ("pvaults", "axovaults", "haieconomy"):
            raise ValueError("停用组只验证仓库与经济服务")
        (home / "stop.trial").touch()
    if args.probe and (not args.maintain or args.busy or args.reopen):
        raise ValueError("单独选择一个维护复查场景")
    if args.reopen and not args.maintain:
        raise ValueError("重开试验需要维护组件")
    if args.busy and not args.maintain:
        raise ValueError("光标组只用于维护测试")
    if args.maintain:
        if not args.stop or args.close_first or not args.yaml or args.case != "axovaults":
            raise ValueError("维护组件只用于已验证仓库的 YAML 开窗停用")
        (home / "maintain.trial").touch()
        if args.probe:
            (home / (args.probe + ".trial")).touch()
        if args.busy:
            (home / "busy.trial").touch()
        if args.reopen:
            (home / "reopen.trial").touch()
    files = [install(home, args.plugins, args.case)]
    if args.together:
        if not args.stop or args.case not in ("pvaults", "axovaults"):
            raise ValueError("同服试验需要运行个人仓库停用组")
        (home / "together.trial").touch()
        files.extend(install_team(home, args.plugins, args.notices))
    if args.maintain:
        guard = maintenance_build.build(cp, root)
        target = home / "plugins" / guard.name
        shutil.copyfile(guard, target)
        files.append(("CocoHeartMaintenance", target, legacy_trial.sha(guard)))
    if args.case == "haieconomy":
        files.append(install(home, args.plugins, "vaultunlocked"))
    if args.yaml:
        if args.case != "axovaults":
            raise ValueError("仅 AxoVaults 提供这组本地文件对照")
        with ZipFile(files[0][1]) as archive:
            config = archive.read("config.yml").decode("utf8")
        for before, after in (("  type: SQLITE", "  type: YAML"),
                              ("    YAML:\n      enabled: false", "    YAML:\n      enabled: true"),
                              ("    SQLITE:\n      enabled: true", "    SQLITE:\n      enabled: false")):
            if config.count(before) != 1:
                raise ValueError("仓库存储选项位置变化")
            config = config.replace(before, after)
        target = home / "plugins/AxoVaults"
        target.mkdir()
        (target / "config.yml").write_text(config, "utf8")
    kind = files[0][0]
    result = dict(program=legacy_trial.sha(server), sample=args.case, yaml=args.yaml, stop=args.stop, closeFirst=args.close_first,
                  plugins={n: digest for n, _, digest in files}, events=[])
    slots = []
    for phase in ("write", "read"):
        if phase == "read":
            (home / "read.trial").touch()
        (clicks, notices), lines, _ = plugin_trial.session(home, server, brand, phase, ["-Dtrial.service=" + kind], interact, set())
        if args.together:
            if phase == "write":
                for seen in notices.values():
                    if "TEAM-AFTER" not in seen or "TEAM-NOTICE" not in seen[seen.index("TEAM-AFTER")+1:]:
                        raise ValueError("停用后缺少公告")
            if phase == "read" and ("TEAM_HOME CocoWest -1536" not in lines or "TEAM_HOME CocoEast 1536" not in lines):
                raise ValueError("回家位置不符")
            result.setdefault("notices", {})[phase] = notices
            result["events"].extend(re.findall(r"TEAM_[^\r\n]+", lines))
        if any(legacy_trial.sha(f) != digest for _, f, digest in files):
            raise ValueError("插件文件变化")
        expected = f"SERVICE_DONE {kind} read={str(phase == 'read').lower()}"
        if lines.count(expected) != 1 or sorted(re.findall(r"SERVICE_ACTOR (\w+)", lines)) != sorted(legacy_trial.ACTORS):
            raise ValueError("没有完成两人业务")
        if phase == "write" and args.stop and lines.count("SERVICE_STOPPED " + kind) != 1:
            raise ValueError("没有完成停用")
        if phase == "write" and args.maintain:
            console = console_text(root / "write.log")
            if (console.count("已核对 2 个仓库并停用 AxoVaults") != 1 or console.count("维护中止") != int(args.busy or args.probe == "retry")
                    or (args.busy and "请先放下鼠标上的物品" not in console)):
                raise ValueError("未完成指定的关窗和文件复核步骤")
            if args.reopen and "SERVICE_REOPEN_BLOCKED" not in lines:
                raise ValueError("没有确认维护期间的重开被拒绝")
            if args.probe == "recent" and ("SERVICE_RECENT CocoWest" not in lines or "已关闭并等待核对 1 个仓库" not in console):
                raise ValueError("未核对刚关窗口")
            if args.probe == "retry" and ("服主取消" not in console or "已关闭并等待核对 0 个仓库" not in console):
                raise ValueError("未验证全部关闭后重试")
            result.update(probe=args.probe, checkedPages=2, refusedBusy=args.busy, blockedReopen=args.reopen)
        if args.case in ("pvaults", "axovaults") + ENDERS:
            if clicks != (sorted(legacy_trial.ACTORS) if phase == "write" else []):
                raise ValueError("点击次数不符")
            slots.append(sorted(re.findall(r"SERVICE_ACTOR (\w+) vaultSlot=(\d+)", lines)))
        result["events"].extend(re.findall(r"SERVICE_[^\r\n]+", lines))
    if slots and (len(slots[0]) != 2 or slots[0] != slots[1]):
        raise ValueError("重开后存放格位不符")
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("SERVICE_RESULT", args.case, result["events"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--candidate", type=Path)
    src.add_argument("--official", action="store_true")
    parser.add_argument("--plugins", type=Path, default=reference.WORK / "nineI-catalog")
    parser.add_argument("--case", choices=SAMPLES, required=True)
    parser.add_argument("--stop", action="store_true", help="在仓库打开时或付款完成后主动停用插件")
    parser.add_argument("--close-first", action="store_true", help="确认两人关闭个人仓库后再停用")
    parser.add_argument("--reopen", action="store_true", help="关窗后再次尝试打开")
    parser.add_argument("--together", action="store_true", help="五件业务插件同服")
    parser.add_argument("--notices", type=Path, default=reference.WORK / "nineF-catalog")
    parser.add_argument("--probe", choices=("recent", "retry", "stale", "partial"), help="维护时刚关窗、中止重试、旧版本内容相同、半写文件")
    parser.add_argument("--maintain", action="store_true", help="由维护组件关窗核对后停用")
    parser.add_argument("--busy", action="store_true", help="第一次维护时让一人拿着物品")
    parser.add_argument("--yaml", action="store_true", help="AxoVaults 使用插件自带的本地文件选项")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    run(args)
