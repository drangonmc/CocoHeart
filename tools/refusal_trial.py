"""原程序建档和两次重开。仅中间一轮在私有编译目录选择一个写入拒绝点。"""
import argparse
import json
import os
from pathlib import Path
import re
import select
import socket
import time
import subprocess
import sys
import tempfile

import candidate
import legacy_trial
import player_trial
import plugin_trial
import reference
import rejoin_trial
import world_trial

PACKAGE = "ca/spottedleaf/moonrise/patches/chunk_system"
POINTS = {
    "capture": ("scheduling/NewChunkHolder", "                chunkData = SerializableChunkData.copyOf(this.world, chunk);"),
    "queue": ("scheduling/NewChunkHolder", "                MoonriseRegionFileIO.scheduleSave(this.world, this.chunkX, this.chunkZ, ready, null,"),
    "disk": ("io/MoonriseRegionFileIO", "                this.regionDataController.finishWrite(this.chunkX, this.chunkZ, writeData);"),
}


def overlay(root, folder, jar, manifest, stage):
    base = folder.resolve() / "source" / candidate.MC / "java"
    if not base.resolve().is_relative_to(reference.WORK.resolve()):
        raise ValueError("仅接受本机隔离构建目录的源码")
    cp = reference.unpack_classpath(jar, root / "check", manifest["serverSha256"], "CocoHeart")
    path, marker = POINTS[stage]
    target = base / PACKAGE / (path + ".java")
    source = target.read_text("utf8")
    if source.count(marker) != 1:
        raise RuntimeError("保存入口变化，请重新核对")
    if stage == "disk":
        guard = "this.regionDataController.type == RegionFileType.CHUNK_DATA && inProgressWrite.value != null && inProgressWrite.value.contains(\"cocoheart:items_revision\")"
    else:
        guard = "beforeDetach && itemRevision != null"
    failure = (
        f'                if ({guard} && this.chunkX == 96 && this.chunkZ == 0\n'
        '                        && java.nio.file.Files.isRegularFile(java.nio.file.Path.of("refusal.trial"))\n'
        '                        && java.nio.file.Files.notExists(java.nio.file.Path.of("refused.once"))) {\n'
        '                    java.nio.file.Files.createFile(java.nio.file.Path.of("refused.once"));\n'
        '                    throw new java.io.IOException("TRIAL_REFUSAL");\n'
        '                }\n')
    patch = root / "probe"
    patch.mkdir()
    file = patch / target.name
    file.write_text(source.replace(marker, failure + marker), "utf8")
    subprocess.run(["javac", "-proc:none", "--release", "25", "-encoding", "utf8", "-cp", cp,
                    "-d", patch, file], check=True)
    return str(patch) + os.pathsep + cp


def exercise(home, cp):
    port = player_trial.configure_port(home)
    log = home.parent / "cut.log"
    (home / "refusal.trial").touch()
    cmd = ["java", "-XX:ActiveProcessorCount=5", "-Xmx2400M", "-Dterminal.ansi=false", "-Dterminal.jline=false",
           "-Dtrial.phase=cut", "-cp", cp, "org.bukkit.craftbukkit.Main", "--nogui"]
    if sys.platform == "win32":
        cmd[1:1] = ["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"]
    with log.open("wb") as out:
        p = subprocess.Popen(cmd, cwd=home, stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 120

            def state():
                data = log.read_text("utf8", errors="replace")
                if p.poll() is not None or time.monotonic() >= deadline or "generated an exception" in data:
                    raise RuntimeError(log)
                return data

            while "Done (" not in state():
                time.sleep(.1)
            if f"Starting Minecraft server on 127.0.0.1:{port}" not in state():
                raise RuntimeError("未确认回环端口")
            with socket.create_connection((player_trial.ADDRESS, port), timeout=15) as sock, sock.makefile("rb", buffering=0) as reader:
                actor = player_trial.LocalPlayer(sock, port)
                while "BOUNDARY_DONE" not in state() or not actor.confirmations:
                    if select.select([sock], [], [], .05)[0]:
                        actor.receive(reader)
        finally:
            if p.poll() is None:
                try:
                    p.communicate(b"stop\n", timeout=100)
                finally:
                    if p.poll() is None:
                        p.kill()
                        p.wait()
    lines = log.read_text("utf8", errors="replace")
    if (p.returncode or "Saved all worlds" not in lines or "TRIAL_REFUSAL" not in lines
            or "generated an exception" in lines or "FATAL]" in lines):
        raise RuntimeError(log)
    for line in lines.splitlines():
        allowed = ("Failed to capture chunk data at 96, 0", "holding unsaved terrain", "Failed to write chunk data for task:")
        if "ERROR]" in line and not any(marker in line for marker in allowed):
            raise RuntimeError("非预期错误 " + line)
    return lines


def run(args):
    jar, manifest = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="refusal-" + args.stage + "-", dir=reference.WORK))
    print(root, flush=True)
    cp = overlay(root, args.candidate, jar, manifest, args.stage)
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "refusal")
    (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]), "utf8")
    result = dict(program=legacy_trial.sha(jar), stage=args.stage)
    for phase in ("seed", "cut", "read", "again"):
        if phase == "cut":
            lines = exercise(home, cp)
        else:
            _, lines, _ = plugin_trial.session(home, jar, "CocoHeart", phase, ["-Dtrial.phase=" + phase],
                    lambda log, proc, port: rejoin_trial.login(log, proc, port, "BOUNDARY_DONE"), set())
        result[phase], = re.findall("REFUSAL_CHECK " + phase + r" ([^\r\n]+)", lines)
        print(phase, result[phase])
    if not result["again"] == result["read"] == result["cut"] == "held=5 left=0 stone=true":
        raise ValueError(result)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--stage", choices=tuple(POINTS), required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请先确认游戏协议")
    run(args)
