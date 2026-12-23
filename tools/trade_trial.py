"""双人在线成交、投递、真实移物和进程中断。只使用临时本机白名单服。"""
import argparse
from contextlib import ExitStack
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import re
import select
import socket
import sqlite3
import struct
import subprocess
import sys
import tempfile
import time

import candidate
import item_trial
import legacy_trial
import player_trial
import reference
import storage_trial
import world_trial


def play(log, proc, port, phase, control=None, actors=legacy_trial.ACTORS, rejected=None, client_type=legacy_trial.Client):
    sockets = {}
    deadline = time.monotonic() + 130
    sent = False
    with ExitStack() as stack:
        worker = stack.enter_context(ThreadPoolExecutor(max_workers=1)) if control else None
        pending = None
        while time.monotonic() < deadline and proc.poll() is None:
            text = log.read_text("utf8", errors="replace")
            if storage_trial.has_errors(text) or "generated an exception" in text or "Could not pass event" in text:
                raise RuntimeError(f"交易试验报错 {log}")
            if "TRADE_READY" not in text or "Done (" not in text:
                time.sleep(.1)
                continue
            if not sockets:
                if f"Starting Minecraft server on 127.0.0.1:{port}" not in text:
                    raise ValueError("未确认回环地址")
                for name in actors:
                    conn = stack.enter_context(socket.create_connection((player_trial.ADDRESS, port), timeout=10))
                    stream = stack.enter_context(conn.makefile("rb", buffering=0))
                    sockets[conn] = (name, client_type(conn, port, name), stream)
            if rejected:
                marker = "CocoHeart: trade checkpoint mismatch for " + str(item_trial.profile(rejected))
                peer = next(name for name in actors if name != rejected)
                if marker in text and "TRADE_ACTOR " + peer in text:
                    if "TRADE_ACTOR " + rejected in text or "TRADE_DONE " in text:
                        raise RuntimeError("错档角色仍然加入")
                    return
            for conn in select.select(list(sockets), [], [], .03)[0]:
                actor, client, stream = sockets[conn]
                try:
                    client.receive(stream)
                except (EOFError, OSError, RuntimeError):
                    if actor != rejected:
                        raise
                    del sockets[conn]
            click = re.search(r"TRADE_CLICK (\d+) (\d+) (\d+)", text)
            if click and not sent:
                buyer = next(c for name, c, _ in sockets.values() if name == "CocoEast")
                menu, state, slot = map(int, click.groups())
                packet = player_trial.number(menu) + player_trial.number(state) + struct.pack(">hb", slot, 0)
                buyer.send(18, packet + player_trial.number(1) + bytes([0, 0]))
                sent = True
            # 数据库的独立试验进程可能需要十几秒恢复，期间两位玩家仍要收包和回心跳。
            if worker and phase == "read" and (pending is None or pending.done()):
                if pending is not None:
                    pending.result()
                pending = worker.submit(control, phase, text)
            if "TRADE_DONE " + phase + " " in text and all(c.confirmations for _, c, _ in sockets.values()):
                if pending is not None:
                    pending.result()
                if phase == "write":
                    proc.kill()
                    proc.wait(timeout=20)
                return
    raise TimeoutError(f"交易试验未完成 {log}")


def phase(home, jar, cut, action, busy, *, control=None, environment=None, actors=legacy_trial.ACTORS, rejected=None,
          client_type=legacy_trial.Client):
    port = player_trial.configure_port(home)
    log = home.parent / (action + ".log")
    cmd = ["java", "-Xmx2300M", "-XX:ActiveProcessorCount=5", "-Dterminal.ansi=false", "-Dterminal.jline=false",
           "-Dtrial.phase=" + action, "-Dtrial.cut=" + cut, "-Dtrial.busy=" + str(busy).lower()]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as out:
        proc = subprocess.Popen([*cmd, "-jar", jar, "--nogui"], cwd=home, env=environment, stdout=out,
                                stdin=subprocess.PIPE, stderr=subprocess.STDOUT)
        try:
            play(log, proc, port, action, control, actors, rejected, client_type)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=90)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    lines = log.read_text("utf8", errors="replace")
    if (storage_trial.has_errors(lines) or "generated an exception" in lines
            or (action == "write" and "Stopping server" in lines)
            or (action != "write" and (proc.returncode or "Saved all worlds" not in lines))
            or lines.count("TRADE_DONE " + action) != (0 if rejected else 1)):
        raise RuntimeError(f"结束方式或回执错误 {log}")
    if rejected:
        if ("CocoHeart: trade checkpoint mismatch for " + str(item_trial.profile(rejected)) not in lines
                or "TRADE_ACTOR " + rejected in lines):
            raise RuntimeError("缺少特定玩家的拒绝记录")
        return ["TRADE_DONE " + action + " blocked"]
    return re.findall(r"TRADE_[^\r\n]+", lines)


def verify_ledger(home):
    # 关服后用独立只读连接核对磁盘，避免仅凭游戏内已有对象的返回值判断。
    db = sqlite3.connect((home / "trial.sqlite").resolve().as_uri() + "?mode=ro", uri=True)
    try:
        if db.execute("PRAGMA integrity_check").fetchall() != [("ok",)] or db.execute("PRAGMA foreign_key_check").fetchall():
            raise ValueError("交易库完整性检查未通过")
        paid = db.execute("SELECT count(*) FROM receipt WHERE result='PAID'").fetchone()[0]
        pending = db.execute("SELECT count(*) FROM intake").fetchone()[0]
        balances = [row[0] for row in db.execute("SELECT balance FROM account ORDER BY balance")]
        if paid != 1 or pending or balances != [8750, 11250]:
            raise ValueError("交易库成交数、未完成入库或余额不符")
        return dict(receiptsPaid=paid, pendingIntake=pending, balances=balances)
    finally:
        db.close()


def run(folder, cut, busy):
    jar, manifest = candidate.verified_jar(folder)
    root = Path(tempfile.mkdtemp(prefix="trade-" + cut + "-", dir=reference.WORK))
    print(root, flush=True)
    cp = reference.unpack_classpath(jar, root / "runtime", manifest["serverSha256"], "CocoHeart")
    source = reference.ROOT / "verification/commerce/TradeTrial.java"
    reference.CLASSES = root / "classes"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", cp,
                    "-d", reference.CLASSES, source], check=True)
    home = root / "test"
    world_trial.prepare(home, "trade")
    actors = [dict(name=p, uuid=str(item_trial.profile(p))) for p in legacy_trial.ACTORS]
    (home / "whitelist.json").write_text(json.dumps(actors), "utf8")
    events = [phase(home, jar, cut, action, busy) for action in ("write", "read", "again")]
    if busy and not any(e.startswith("TRADE_BUSY ") for e in events[0]):
        raise ValueError("未验证数据库忙时的两地活动")
    data = dict(busy=busy, program=hashlib.sha256(jar.read_bytes()).hexdigest(), cut=cut, events=events, ledger=verify_ledger(home))
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("ORDER_RESULT", cut, events)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--cut", required=True, choices=("payment", "saved", "barrel", "stock", "staged", "death", "drop", "drop-one"))
    parser.add_argument("--busy", action="store_true", help="用另一个本地连接暂时持有写入权，检查两地进度和恢复")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请先确认游戏协议")
    run(args.candidate, args.cut, args.busy)
