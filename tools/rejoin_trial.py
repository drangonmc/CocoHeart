"""只在一次性白名单世界连续登录两次，在第二次在线期间中断，再启动核对存档。"""
import argparse
import json
from pathlib import Path
import re
import select
import socket
import subprocess
import sys
import tempfile
import time

import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import world_trial


def login(log, process, port, marker, *, interrupt=False):
    deadline = time.monotonic() + 110

    def status():
        text = log.read_text("utf8", errors="replace")
        if (process.poll() is not None or time.monotonic() > deadline
                or any(bad in text for bad in (" ERROR]", "FATAL]", "generated an exception", "Could not pass event"))):
            raise RuntimeError(f"未完成 {marker} {log}")
        return text

    while "Done (" not in status():
        time.sleep(.1)
    if f"Starting Minecraft server on 127.0.0.1:{port}" not in status():
        raise ValueError("未确认回环地址")
    with socket.create_connection((player_trial.ADDRESS, port), timeout=10) as conn, conn.makefile("rb", buffering=0) as stream:
        actor = player_trial.LocalPlayer(conn, port)
        while marker not in status() or not actor.confirmations:
            if select.select([conn], [], [], .04)[0]:
                actor.receive(stream)
        if interrupt:
            # 只有这个试验新建的进程，保持角色在线以免正常退出又把正确数据写回。
            process.kill()
            process.wait(timeout=20)


def two_logins(home, server, brand):
    port = player_trial.configure_port(home)
    log = home.parent / "two.log"
    cmd = ["java", "-Xmx2200M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false", "-Dterminal.ansi=false"]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as out:
        proc = subprocess.Popen([*cmd, "-jar", server, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                stdout=out, stderr=subprocess.STDOUT)
        try:
            login(log, proc, port, "REJOIN_LEAVE")
            # 不等待退出保存回执。让真实登录流程决定何时加载下一份角色。
            login(log, proc, port, "REJOIN_SAVED", interrupt=True)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    lines = log.read_text("utf8", errors="replace")
    if ("Stopping server" in lines or f"Loading {brand} {reference.VERSION}-" not in lines
            or lines.count("REJOIN_QUIT saved=13 final=17") != 1 or lines.count("REJOIN_SAVED ") != 1):
        raise ValueError(f"未命中中断条件 {log}")
    return lines


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="rejoin-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "rejoin")
    actors = [dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")
    if args.global_save:
        (home / "global.trial").touch()
    initial = two_logins(home, server, brand)
    (home / "read.trial").touch()
    _, final, _ = plugin_trial.session(home, server, brand, "restart", [],
                                      lambda log, proc, port: login(log, proc, port, "REJOIN_READ "), set())
    passed = ("REJOIN_SAVED onDisk=29 bothFilesUnchanged=true" in initial
              and final.count("REJOIN_READ level=29 inventory=29 ender=30") == 1)
    result = dict(server=brand, mode="global" if args.global_save else "previous", program=legacy_trial.sha(server), passed=passed,
                  events=re.findall(r"REJOIN_[^\r\n]+", initial + final))
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("REJOIN_RESULT", passed, result["events"])
    return 0 if passed else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--global-save", action="store_true", help="改测定时插件未回到玩家地区就保存")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    raise SystemExit(run(args))
