"""在隔离服验证原封不动的传统和 Paper 插件。只有指定的试验插件允许被加载器拒绝。"""
import argparse
from contextlib import ExitStack
import hashlib
import json
from pathlib import Path
import re
import select
import socket
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile, ZipInfo

import item_trial
import player_trial
import reference
import region_trial
import world_trial

GOOD = ("ClassicRules", "ClassicPing", "ClassicLevel", "PaperWelcome")
BLOCKED = ("OldTimer", "SharedCounter", "InventoryGift", "ExplicitNo", "PaperNo",
           "DifferentFile", "NotChosen", "TwoClasses", "NewerApi")
ACTORS = ("CocoWest", "CocoEast")
FILE = "cocoheart-legacy-plugins.txt"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fixtures(root, home, cp):
    folder = root / "old-classes"
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-proc:none", "-d", folder,
                    "-cp", cp, *sorted((reference.ROOT / "verification/legacy").glob("*.java"))], check=True)
    hashes = {}
    for name in GOOD + BLOCKED:
        paper = name in ("PaperWelcome", "PaperNo")
        impl = name if name in GOOD + BLOCKED[:3] else "PaperWelcome" if paper else "ClassicRules"
        version = "99.0" if name == "NewerApi" else "1.21"
        desc = f"name: {name}\nversion: '1.0'\nmain: example.{impl}\napi-version: '{version}'\n"
        if name in ("ExplicitNo", "PaperNo"):
            desc += "folia-supported: false\n"
        if name in GOOD[:3]:
            desc += f"commands:\n  {name.lower()}: {{}}\n"
        path = home / "plugins" / (name + ".jar")
        with ZipFile(path, "w") as jar:
            jar.writestr(ZipInfo("paper-plugin.yml" if paper else "plugin.yml"), desc)
            for cls in [impl] + (["OldTimer"] if name == "TwoClasses" else []):
                entry = f"example/{cls}.class"
                jar.writestr(ZipInfo(entry), (folder / entry).read_bytes())
        hashes[name] = sha(path)
    return hashes


class Client(player_trial.LocalPlayer):
    def __init__(self, conn, port, name):
        self.seen = []
        super().__init__(conn, port, name=name, player_id=item_trial.profile(name))

    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(value.decode("ascii") for value in re.findall(
                rb"(?:WELCOME-Coco(?:West|East|Other)|RULES-(?:Coco(?:West|East|Other)|DENIED)|(?:PING|LEVEL)-Coco(?:West|East|Other)-[0-9]+)",
                packet.getvalue()))


def observe(log, process, port, *, actors=ACTORS, client_type=Client, ready="LEGACY_READY count=", done="LEGACY_DONE ", timeout=120, confirmations=2,
            failure_marker=None):
    end = time.monotonic() + timeout
    with ExitStack() as stack:
        clients = {}
        completed = None
        while time.monotonic() < end and process.poll() is None:
            text = log.read_text("utf-8", errors="replace")
            if failure_marker and failure_marker in text:
                raise RuntimeError(f"试验未完成 {failure_marker} 见 {log}")
            if "generated an exception" in text or "Error occurred while enabling" in text:
                raise RuntimeError(f"试验插件异常 {log}")
            if ready not in text or "Done (" not in text:
                time.sleep(.1)
                continue
            if not clients:
                if f"Starting Minecraft server on 127.0.0.1:{port}" not in text:
                    raise RuntimeError("未确认回环地址")
                for who in actors:
                    conn = stack.enter_context(socket.create_connection((player_trial.ADDRESS, port), timeout=10))
                    stream = stack.enter_context(conn.makefile("rb", buffering=0))
                    clients[conn] = (who, client_type(conn, port, who), stream)
            for conn in select.select(list(clients), [], [], .05)[0]:
                who, client, stream = clients[conn]
                client.receive(stream)
            if done in text and all(c.confirmations >= confirmations for _, c, _ in clients.values()):
                if completed is None:
                    completed = time.monotonic()
                if time.monotonic() - completed > .7:
                    return {who: client.seen for who, client, _ in clients.values()}
    raise TimeoutError(f"兼容试验没有完成 {log}")


def run_once(home, server, brand, mode, hashes):
    listing = home / "config" / FILE
    if mode in ("inspect", "reviewed"):
        rows = [name + " " + (hashes["ClassicRules"] if name == "DifferentFile" else digest)
                for name, digest in hashes.items() if name != "NotChosen"]
        listing.write_text("\n".join(rows) + "\n", "utf-8-sig" if mode == "reviewed" else "utf-8")
    elif mode == "withdraw":
        listing.write_text("# no approvals\n", "utf-8")
    port = player_trial.configure_port(home)
    log = home.parent / (mode + ".log")
    cmd = ["java", "-Xms512M", "-Xmx2400M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false", "-Dterminal.ansi=false"]
    if mode == "inspect":
        cmd.append("-Dcocoheart.inspectMessages=true")
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as output:
        proc = subprocess.Popen([*cmd, "-jar", server, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                stdout=output, stderr=subprocess.STDOUT)
        try:
            seen = observe(log, proc, port)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=90)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    lines = log.read_text("utf-8", errors="replace")
    if (proc.returncode or "Saved all worlds" not in lines or lines.count("LEGACY_DONE ") != 1
            or f"Loading {brand} {reference.VERSION}-" not in lines or "FATAL]" in lines):
        raise RuntimeError(f"启动或关服异常 {log}")
    refused = set()
    for line in lines.splitlines():
        if "ERROR]" not in line:
            continue
        match = re.search(r"Error loading plugin: Could not load plugin '([A-Za-z]+) v1[.]0' as it is not marked as supporting Folia!$", line)
        if not match or match[1] not in hashes or match[1] in refused:
            raise RuntimeError(f"非预期报错 {line}")
        refused.add(match[1])
    expected = set(BLOCKED) if mode == "reviewed" else set(hashes)
    opened = sorted(set(hashes) - refused)
    ok = refused == expected and f"LEGACY_READY count={len(opened)} " in lines
    offers = re.findall(r"MESSAGE-CANDIDATE ([A-Za-z]+) ([0-9a-f]{64})", lines)
    if mode == "inspect":
        wanted = [(n, hashes[n]) for n in (*GOOD, "NotChosen", "DifferentFile")]
        ok &= sorted(offers) == sorted(wanted)
    elif offers:
        raise RuntimeError("非检查模式不应推荐插件")
    for name, digest in hashes.items():
        if sha(home / "plugins" / (name + ".jar")) != digest:
            raise ValueError("插件文件发生变化")
    for who, messages in seen.items():
        wanted = [f"WELCOME-{who}", "RULES-CocoWest" if who == "CocoWest" else "RULES-DENIED", f"PING-{who}", f"LEVEL-{who}"]
        normalized = [re.sub(r"-[0-9]+$", "", msg) for msg in messages]
        if mode == "reviewed":
            ok &= f"LEVEL-{who}-0" in messages
        ok &= sorted(normalized) == (sorted(wanted) if mode == "reviewed" else [])
    result = dict(mode=mode, candidates=sorted(name for name, _ in offers), opened=opened, refused=sorted(refused), received=seen, passed=ok)
    print("LEGACY_RESULT", json.dumps(result), flush=True)
    return result


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="legacy-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    cp = reference.compile_checks()
    world_trial.prepare(home, "compatibility")
    (home / "whitelist.json").write_text(json.dumps([dict(name=n, uuid=str(item_trial.profile(n))) for n in ACTORS]), "utf8")
    hashes = fixtures(root, home, cp)
    phases = ["strict", "inspect", "reviewed", "withdraw"] if args.sequence else ["reviewed"]
    tests = [run_once(home, server, brand, mode, hashes) for mode in phases]
    (root / "report.json").write_text(json.dumps(dict(server=brand, sha256=sha(server), fixtures=hashes, tests=tests),
                                                indent=2) + "\n", encoding="utf8")
    return 0 if all(t["passed"] for t in tests) else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    choices = parser.add_mutually_exclusive_group(required=True)
    choices.add_argument("--official", action="store_true")
    choices.add_argument("--candidate", type=Path)
    parser.add_argument("--sequence", action="store_true", help="依次验证默认、仅检查、单独选择和撤销")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先同意游戏使用协议")
    raise SystemExit(run(args))
