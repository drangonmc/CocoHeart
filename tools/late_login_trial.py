"""只在临时编译的测量类里让同一连接的第二次读取看到失配。核对原连接清理和再次登录。"""
import argparse
import json
import os
from pathlib import Path
import select
import socket
import subprocess
import tempfile
import time

import candidate
import item_trial
import player_trial
import reference
import storage_trial


def prepare(jar, source, root, meta):
    cp = reference.unpack_classpath(jar, root / "runtime", meta["serverSha256"], "CocoHeart")
    compiled = root / "probe"
    compiled.mkdir()
    file = source / "source" / candidate.MC / "java/net/minecraft/server/network/config/PrepareSpawnTask.java"
    text = file.read_text("utf8")
    gate = "if (!this.cocoheart$currentTrade(loadedData)) return;"
    if text.count(gate) != 1:
        raise ValueError("首次登录核对位置改变")
    trigger = """
            if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("flip.trial"))) {
                try {
                    var folder = this.server.getPlayerList().playerIo.getPlayerDir().toPath();
                    var proof = folder.getParent().resolve("cocoheart-trade-checks").resolve(this.nameAndId.id() + ".nbt");
                    if (!java.nio.file.Files.isDirectory(proof.getParent())) {
                        proof = folder.getParent().getParent().resolve("cocoheart-trade-checks").resolve(this.nameAndId.id() + ".nbt");
                    }
                    java.nio.file.Files.write(proof, new byte[]{0,1,2}, java.nio.file.StandardOpenOption.CREATE_NEW);
                    java.nio.file.Files.delete(java.nio.file.Path.of("flip.trial"));
                    LOGGER.info("TEST_FIRST_OK");
                } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
            }
    """
    dest = compiled / file.name
    dest.write_text(text.replace(gate, gate + trigger), "utf8")
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-d", compiled,
                    "-cp", cp, dest], check=True)
    return str(compiled) + os.pathsep + cp


def login(port, proc, log):
    until = time.monotonic() + 16
    with socket.create_connection(("127.0.0.1", port), timeout=8) as conn, conn.makefile("rb", buffering=0) as stream:
        client = player_trial.LocalPlayer(conn, port)
        while time.monotonic() < until and proc.poll() is None:
            if select.select([conn], [], [], .1)[0]:
                try:
                    client.receive(stream)
                except (OSError, EOFError, RuntimeError):
                    return "disconnected"
            if client.confirmations and "logged in with entity id" in log.read_text("utf8", errors="replace"):
                return "joined"
    return "timeout"


def run(folder):
    jar, meta = candidate.verified_jar(folder)
    root = Path(tempfile.mkdtemp(prefix="late-login-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_late")
    player = str(item_trial.profile(player_trial.NAME))
    (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=player)]), "utf8")
    port = player_trial.configure_port(home)
    cp = prepare(jar, folder, root, meta)
    log = root / "session.log"
    with log.open("wb") as out:
        cmd = ["java", "-Xmx2G", "-XX:ActiveProcessorCount=5", "-Dterminal.ansi=false", "-Dterminal.jline=false",
               "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true", "-cp", cp,
               "org.bukkit.craftbukkit.Main", "--nogui"]
        proc = subprocess.Popen(cmd, cwd=home, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        try:
            until = time.monotonic() + 100
            while time.monotonic() < until and proc.poll() is None:
                text = log.read_text("utf8", errors="replace")
                if "Done (" in text and f"127.0.0.1:{port}" in text:
                    break
                time.sleep(.1)
            else:
                raise RuntimeError("未确认本机测试服")
            legacy = home / "cocoheart_trial_late/players/cocoheart-trade-checks"
            current = home / "cocoheart_trial_late/cocoheart-trade-checks"
            path = current if current.is_dir() else legacy
            path.mkdir(exist_ok=True, parents=True)
            (home / "flip.trial").touch()
            first = login(port, proc, log)
            lines = log.read_text("utf8", errors="replace")
            if "TEST_FIRST_OK" not in lines or "trade checkpoint mismatch" not in lines or "logged in with entity id" in lines:
                raise ValueError("没有命中第二道核验")
            proof = path / (player + ".nbt")
            if proof.read_bytes() != bytes([0,1,2]):
                raise ValueError("临时对照文件异常")
            proof.unlink()
            time.sleep(.5)
            retry = login(port, proc, log)
            print("LOGIN", first, retry, flush=True)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=90)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    text = log.read_text("utf8", errors="replace")
    result = dict(program=meta["sha256"], first=first, retry=retry, saved="Saved all worlds" in text,
                  joins=text.count("logged in with entity id"), duplicate="duplicate" in text.lower())
    (root / "report.json").write_text(json.dumps(result, indent=2), "utf8")
    if first != "disconnected" or retry != "joined" or not result["saved"] or result["joins"] != 1:
        raise RuntimeError("核验拒绝后未恢复正常登录")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args().candidate)
