"""单人配套测试。正常地形的连续滑翔与平坦世界的村民工作站分开运行。"""
import argparse
import json
from pathlib import Path
import re
import select
import socket
import struct
import tempfile
import time

import performance
import player_trial as local
import reference
import region_trial
import storage_trial
import world_trial


def fly(log, port, process):
    deadline = time.monotonic() + 200
    while time.monotonic() < deadline and process.poll() is None:
        lines = log.read_text(encoding="utf-8", errors="replace")
        if storage_trial.has_errors(lines):
            raise RuntimeError(f"启动错误 {log}")
        if "Done (" in lines:
            if f"Starting Minecraft server on {local.ADDRESS}:{port}" not in lines:
                raise RuntimeError("未确认测试端口")
            break
        time.sleep(.1)
    else:
        raise TimeoutError("未能完成启动")
    with socket.create_connection((local.ADDRESS, port), timeout=15) as sock, sock.makefile("rb", buffering=0) as stream:
        player = local.LocalPlayer(sock, port)
        leg = steps = 0
        start_ack = None
        next_send = 0
        while time.monotonic() < deadline and process.poll() is None:
            wait = min(.03, max(0, next_send - time.monotonic())) if leg and steps < 160 else .03
            if select.select([sock], [], [], wait)[0]:
                player.receive(stream)
            lines = log.read_text(encoding="utf-8", errors="replace")
            if storage_trial.has_errors(lines) or "generated an exception" in lines:
                raise RuntimeError(f"滑翔测试中断 {log}")
            if leg < 2 and f"FLIGHT_START {leg+1}" in lines:
                if (leg and steps != 160) or player.confirmations < 2:
                    raise RuntimeError("起点或上一段终点未确认")
                leg += 1
                steps = 0
                next_send = time.monotonic()
                if leg == 1:
                    start_ack = player.confirmations
            if start_ack is not None and player.confirmations != start_ack:
                raise RuntimeError(f"滑翔中发生位置纠正 {log}")
            if leg and steps < 160 and time.monotonic() >= next_send:
                steps += 1
                x = 4096.5 + (steps if leg == 1 else 160 - steps) * 2
                y = 310 - ((leg - 1) * 160 + steps) / 8
                # 仅限 26.3 隔离服的简化客户端。每步相隔至少 50 毫秒，繁忙时不突发补发。
                player.send(31, struct.pack(">dddffB", x, y, 8192.5, -90 if leg == 1 else 90, 0, 0))
                player.send(13)
                next_send = time.monotonic() + .05
            if "FIELD_DONE flight" in lines:
                if leg != 2 or steps != 160:
                    raise RuntimeError("移动步骤不完整")
                return
    raise TimeoutError(f"未完成滑翔 {log}")


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix=args.case + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, args.case)
    port = local.configure_port(home)
    (home / "whitelist.json").write_text(json.dumps([{"name": local.NAME, "uuid": str(local.PLAYER)}]), encoding="utf8")
    if args.case == "flight":
        properties = home / "server.properties"
        settings = [s for s in properties.read_text(encoding="utf8").splitlines()
                    if not s.startswith(("level-type=", "generator-settings="))]
        properties.write_text("\n".join(settings + ["level-type=minecraft:normal"]) + "\n", encoding="utf8")
    marker = "FIELD_DONE " + args.case

    def session(log, process):
        if args.case == "flight":
            return fly(log, port, process)
        if local.connect(log, port, "observe", process, marker=marker, timeout=270) < 2:
            raise RuntimeError("未到达村民场地")

    lines = region_trial.launch(home, server, brand, args.case, False, marker=marker, session=session, timeout=300)
    samples = [line.split("Trial] ", 1)[-1] for line in lines.splitlines() if "Trial] " in line and
               ("FLIGHT_LEG " in line or "HALL_SAMPLE " in line or "MARKET_" in line or "SAVING_SAMPLE " in line)]
    if lines.count(marker) != 1 or len(samples) != dict(flight=2, hall=4, market=5, saving=2)[args.case]:
        raise RuntimeError("场景样本不完整")
    if args.case == "flight" and not re.search(r"FLIGHT_LEG 1 gliding=160 generated=[1-9]", samples[0]):
        raise RuntimeError("未观察到新地形")
    for sample in samples:
        print(sample)
    report = dict(scenario=args.case, sha256=performance.digest(server), samples=samples,
                  corrections=lines.count("moved too quickly!"), logSha256=performance.digest(root / (args.case + ".log")))
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    if args.case == "saving" and "retry=7 arrival=7" not in samples[0]:
        raise AssertionError("后台工作线程被占用期间出现同步写入")
    print("FIELD_OK", args.case, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    version = parser.add_mutually_exclusive_group(required=True)
    version.add_argument("--official", action="store_true")
    version.add_argument("--candidate", type=Path)
    parser.add_argument("--case", choices=["flight", "hall", "market", "saving"], required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要确认使用协议")
    run(args)
