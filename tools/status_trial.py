"""两名隔离角色在分开的地区观察实际状态消息和显示栏的建立、更新、删除。"""
import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import select
import socket
import subprocess
import tempfile
import time
from zipfile import ZipFile

import item_trial
import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import status_build
import storage_trial


class Client(legacy_trial.Client):
    def __init__(self, sock, port, name):
        self.locale = "zh_cn" if name == "CocoWest" else "en_us"
        self.messages = []
        self.visible = set()
        self.changes = []
        super().__init__(sock, port, name)

    def observe_play(self, kind, packet):
        if kind == 124:
            self.messages.append(packet.read().decode("utf8", errors="ignore"))
        if kind != 9:
            return
        bar = packet.read(16)
        action = player_trial.read_number(packet)
        text = packet.read().decode("utf8", errors="ignore")
        if action == 0:
            if bar in self.visible:
                raise ValueError("重复启用显示栏")
            self.visible.add(bar)
        elif action == 1:
            if bar not in self.visible:
                raise ValueError("重复关闭显示栏")
            self.visible.remove(bar)
        elif bar not in self.visible:
            raise ValueError("更新了已关闭的显示栏")
        self.changes.append((action, "zh" if "延迟" in text else "en" if "Ping" in text else ""))

    def seen_text(self, fragment):
        return any(fragment in m for m in self.messages)


def require(ok, label):
    if not ok:
        raise ValueError("状态工具 " + label)


def observe(log, proc, port):
    clients = {}
    config = log.parent / "test/plugins/CocoHeartStatus/config.yml"
    history = []
    with ExitStack() as stack:
        def command(cmd):
            proc.stdin.write((cmd + "\n").encode("utf8"))
            proc.stdin.flush()

        def wait(name, predicate, timeout=25):
            end = time.monotonic() + timeout
            while time.monotonic() < end and proc.poll() is None:
                recorded = log.parent / "test/logs/latest.log"
                lines = (recorded if recorded.is_file() else log).read_text("utf8", errors="replace")
                if "ERROR]" in lines or "generated an exception" in lines or "Could not pass event" in lines:
                    raise RuntimeError("状态工具试验出现服务端错误 " + name)
                if predicate(lines):
                    history.append(name)
                    print("OBSERVED", name, flush=True)
                    return
                if clients:
                    for conn in select.select(list(clients), [], [], .035)[0]:
                        client, stream = clients[conn]
                        client.receive(stream)
                else:
                    time.sleep(.08)
            print("LAST_SAMPLE", name, [(len(c.messages), c.changes[-6:], len(c.visible))
                                       for c, _ in clients.values()], flush=True)
            raise TimeoutError(name)

        wait("ready", lambda text: "STATUS_LISTEN" in text and "Done (" in text and
             f"Starting Minecraft server on 127.0.0.1:{port}" in text, 100)
        original = config.read_text("utf8")
        def connect(name):
            conn = stack.enter_context(socket.create_connection(("127.0.0.1", port), timeout=10))
            stream = stack.enter_context(conn.makefile("rb", buffering=0))
            client = Client(conn, port, name)
            clients[conn] = (client, stream)
            return client

        controllers = [connect(p) for p in ("CocoWest", "CocoEast")]
        west, east = controllers
        wait("separate", lambda text: "STATUS_ONLINE" in text and all(c.confirmations for c in controllers))
        require(not west.changes and not east.changes, "默认不显示")

        def step(name, action, token, predicate=lambda: True):
            command("statusprobe " + name + " " + action + " " + token)
            wait(token, lambda lines: "STATUS_MARK " + token in lines and predicate())

        step("CocoWest", "here", "local-cn", lambda: west.seen_text("你的延迟") and west.seen_text("本地区最近"))
        step("CocoEast", "here", "local-en", lambda: east.seen_text("Your ping") and east.seen_text("Local region"))
        step("CocoWest", "report", "deny-report", lambda: west.seen_text("没有使用"))
        step("CocoEast", "reload", "deny-reload", lambda: east.seen_text("do not have permission"))
        command("cocostatus report")
        wait("admin", lambda text: "中心区块" in text and "最近 15 秒，按" in text)
        require(not any(c.seen_text("中心区块") or c.seen_text("center chunk") for c in controllers), "权限")
        step("CocoWest", "show", "bar-cn", lambda: len(west.visible) == 1 and (0, "zh") in west.changes)
        step("CocoEast", "show", "bar-en", lambda: len(east.visible) == 1 and (0, "en") in east.changes)
        step("CocoWest", "show", "repeat", lambda: west.seen_text("已经开启"))
        require(len(west.visible) == 1, "重复显示")
        step("CocoWest", "hide", "hide", lambda: not west.visible)
        require(len(east.visible) == 1, "另一位玩家显示受到影响")
        step("CocoWest", "show", "again", lambda: len(west.visible) == 1)
        changed = original.replace("ping-bar: default", "ping-bar: false").replace("language: auto", "language: en")
        require(changed != original and "language: en" in changed and "ping-bar: false" in changed, "配置样本")
        config.write_text(changed, "utf8")
        command("cocostatus reload")
        wait("live-language", lambda text: "状态工具配置已更新" in text and (3, "en") in west.changes)
        config.write_text("language: [broken", "utf8")
        command("cocostatus reload")
        wait("bad-config", lambda text: "继续使用上一版" in text)
        require(config.read_text("utf8") == "language: [broken", "覆盖损坏配置")
        step("CocoWest", "nether", "switch", lambda: not west.visible)
        step("CocoWest", "show", "world-denied", lambda: west.seen_text("disabled in this world"))
        require(not west.visible and len(east.visible) == 1, "世界设置")
        step("CocoWest", "back", "return")
        step("CocoWest", "show", "reopen", lambda: len(west.visible) == 1)
        step("CocoWest", "revoke", "revoke", lambda: not west.visible)
        step("CocoWest", "allow", "allow")
        step("CocoWest", "show", "after-grant", lambda: len(west.visible) == 1)
        config.write_text(original, "utf8")
        command("cocostatus reload")
        wait("language-restored", lambda text: text.count("状态工具配置已更新") == 2 and (3, "zh") in west.changes)
        old_east = east
        _, reader = clients.pop(east.connection)
        reader.close()
        east.connection.close()
        wait("disconnect-open", lambda text: "CocoEast left the game" in text)
        east = connect("CocoEast")
        wait("no-bar-on-return", lambda text: "STATUS_REJOIN" in text and east.confirmations >= 1)
        require(not east.changes and len(west.visible) == 1, "重登默认关闭")
        step("CocoEast", "show", "new-session", lambda: len(east.visible) == 1)
        controllers = [west, east]
        step("CocoWest", "stop", "disable", lambda: not west.visible and not east.visible)
        for client in controllers:
            require(sum(a == 0 for a, _ in client.changes) == sum(a == 1 for a, _ in client.changes), "未清理")
        return dict(events=history, west=west.changes, beforeQuit=old_east.changes,
                    east=east.changes, remaining=[len(c.visible) for c in controllers])


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="status-ui-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    cp = reference.classpath()
    jar = status_build.build(cp, root)
    classes = root / "test-probe"
    files = reference.ROOT / "verification/status"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", str(jar)+os.pathsep+cp,
                    "-d", classes, files / "StatusCheck.java", files / "StatusTrial.java"], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join((str(classes), str(jar), cp)),
                    "cn.hotcoco.cocoheart.status.StatusCheck"], cwd=root, check=True, timeout=25)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_status")
    config = home / "config"
    config.mkdir()
    (config / "paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "utf8")
    plugins = home / "plugins"
    plugins.mkdir()
    (plugins / jar.name).write_bytes(jar.read_bytes())
    (home / "whitelist.json").write_text(json.dumps([dict(name=p, uuid=str(item_trial.profile(p)))
                                                     for p in ("CocoWest", "CocoEast")]), "utf8")
    with ZipFile(plugins / "probe.jar", "x") as bundle:
        bundle.writestr("plugin.yml", "name: CocoStatusTrial\nversion: '1'\nmain: cn.hotcoco.cocoheart.verify.StatusTrial\n"
                        "api-version: '26.3'\nfolia-supported: true\ndepend: [CocoHeartStatus]\ncommands:\n  statusprobe: {}\n")
        for cls in classes.rglob("StatusTrial*.class"):
            bundle.write(cls, cls.relative_to(classes).as_posix())
    observed, lines, _ = plugin_trial.session(home, server, brand, "status", ["-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"], observe, set())
    report = dict(program=legacy_trial.sha(server), plugin=legacy_trial.sha(jar), session=observed,
                  serverLog=legacy_trial.sha(root / "status.log"), adminLines=(home / "logs/latest.log").read_text("utf8").count("中心区块"))
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
    print("STATUS_TRIAL_OK", len(observed["events"]), report["plugin"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
