"""两个独立的试验插件实际执行上架、扣款、回执核对与领取。只允许新建回环白名单世界。"""
import argparse
from contextlib import ExitStack, closing
import json
import os
from pathlib import Path
import re
import select
import shutil
import socket
import sqlite3
import subprocess
import sys
import tempfile
import time
from uuid import UUID
from zipfile import ZipFile, ZipInfo

import candidate
import item_trial
import legacy_trial
import live_receipt_trial
import player_trial
import receipt_build
import reference
import storage_trial

ROLES = ("CocoWest", "CocoEast")
SELLER, BUYER = (str(item_trial.profile(name)) for name in ROLES)
REQUEST = str(UUID(int=(32 << 64) + 3))
SALE = "private/CocoCounter"
HANDOFF = "private/CocoParcel"
COMMON = "shared"
USER_ROWS = [(SALE, REQUEST, SELLER, 1250), (COMMON, REQUEST, BUYER, 1250)]
RECEIVED = (HANDOFF, REQUEST, BUYER, 7)


def check(condition, reason):
    if not condition:
        raise ValueError("双插件试验 " + reason)


def consumers(home, root, cp):
    src = reference.ROOT / "verification/commerce/counter"
    api, provider = receipt_build.build(cp, root)
    folder = home / "plugins"
    folder.mkdir()
    shutil.copyfile(provider, folder / provider.name)
    filtered = [p for p in cp.split(os.pathsep) if "mysql-connector" not in p and "sqlite-jdbc" not in p]
    cp = os.pathsep.join([*filtered, str(api)])
    counter = None
    for name, main, commands, files in [
            ("CocoCounter", "market.MarketCounter", ["counterlist", "counterbuy"], ["SaleDesk", "MarketCounter"]),
            ("CocoParcel", "parcels.ParcelCounter", ["countercollect"], ["ParcelCounter"])]:
        dest = root / name
        required = ["CocoHeartReceipts"]
        if counter:
            cp += os.pathsep + str(counter)
            required.append("CocoCounter")
        subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp,
                        "-d", dest, *(src / (f + ".java") for f in files)], check=True)
        path = folder / (name + ".jar")
        with ZipFile(path, "x") as z:
            z.writestr(ZipInfo("plugin.yml"), f"name: {name}\nversion: '1'\nmain: cn.hotcoco.cocoheart.verify.{main}\n"
                       "folia-supported: true\napi-version: '26.3'\ndepend: [" + ", ".join(required) + "]\ncommands:\n"
                       + "".join(f"  {cmd}: {{}}\n" for cmd in commands))
            for f in sorted(dest.rglob("*.class")):
                entry = f.relative_to(dest).as_posix()
                check(entry.startswith("cn/hotcoco/cocoheart/verify/"), "意外打包依赖")
                z.writestr(ZipInfo(entry), f.read_bytes())
        if not counter:
            counter = path
    return {p.stem: legacy_trial.sha(p) for p in sorted(folder.glob("*.jar"))}


def settings(home, backend):
    folder = home / "plugins/CocoHeartReceipts"
    if backend:
        folder.mkdir(exist_ok=True)
        text = (f"backend: mysql-loopback\nmysql:\n  database: {backend.name}\n  user: {backend.name}\n"
                f"  port: {backend.sql_port}\n  reminder-port: {backend.redis_port}\n")
    else:
        receipt_build.initialize(folder)
        text = "backend: sqlite\n"
    (folder / "config.yml").write_text(text + "shared: [CocoCounter, CocoParcel]\n", "ascii")


def read_store(home, backend):
    sql = "SELECT space_id,request_id,actor,amount FROM cocoheart_receipts ORDER BY space_id, request_id"
    if backend:
        lines = backend.sql(sql)
        check(lines is not None, "未读到独立数据库")
        rows = []
        for line in lines.splitlines():
            space, request, actor, count = line.split("\t")
            rows.append((space, request, actor, int(count)))
        return sorted(rows)
    db = home / "plugins/CocoHeartReceipts/receipts.sqlite"
    with closing(sqlite3.connect(db.resolve().as_uri() + "?mode=ro", uri=True)) as connection:
        check(connection.execute("PRAGMA integrity_check").fetchall() == [("ok",)], "回执库不完整")
        return sorted(connection.execute(sql).fetchall())


def ledger(home):
    path = home / "trial.sqlite"
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        check(db.execute("PRAGMA integrity_check").fetchall() == [("ok",)]
              and not db.execute("PRAGMA foreign_key_check").fetchall(), "本地账本不完整")
        rows = db.execute("SELECT id,buyer,seller,price,result FROM receipt").fetchall()
        check(rows == [(REQUEST, BUYER, SELLER, 1250, "PAID")], "成交次数或归属")
        check(dict(db.execute("SELECT id,balance FROM account")) == {SELLER: 11250, BUYER: 8750}, "余额归属")
        check(db.execute("SELECT count(*) FROM intake").fetchone() == (0,), "遗留寄存")
        return dict(seller=11250, buyer=8750, paid=1, intake=0)


class Actor(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            self.seen.extend(key.decode("ascii") for key in re.findall(
                rb"COUNTER_(PAID|LISTED|HOLD|REJOIN|RECEIVED|ALREADY)", packet.getvalue()))


def phase(home, program, backend, name):
    port = player_trial.configure_port(home)
    path = home.parent / (name + ".log")
    env = os.environ.copy()
    if backend:
        env["COCOHEART_RECEIPTS_MYSQL_PASSWORD"] = backend.password
    cmd = ["java", "-Xmx2200M", "-XX:ActiveProcessorCount=4", "-Dterminal.jline=false",
           "-Dterminal.ansi=false", "-Dcounter.phase=" + name]
    if os.name == "nt":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    clients = {}
    old = None
    with ExitStack() as stack:
        output = stack.enter_context(path.open("xb"))
        proc = subprocess.Popen([*cmd, "-jar", program, "--nogui"], cwd=home, env=env,
                                stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)

        def connect(role):
            sock = stack.enter_context(socket.create_connection(("127.0.0.1", port), timeout=10))
            stream = stack.enter_context(sock.makefile("rb", buffering=0))
            actor = Actor(sock, port, role)
            clients[sock] = actor, stream
            return actor

        def wait(label, condition, timeout=45):
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline and proc.poll() is None:
                text = path.read_text("utf8", errors="replace")
                if storage_trial.has_errors(text) or any(s in text for s in ("generated an exception", "Could not pass event")):
                    raise RuntimeError("双插件出错 " + label)
                if condition(text):
                    return text
                if not clients:
                    time.sleep(.1)
                else:
                    for sock in select.select(list(clients), [], [], .035)[0]:
                        actor, reader = clients[sock]
                        actor.receive(reader)
            print("COUNTER_TIMEOUT", name, label, [actor.seen for actor, _ in clients.values()], flush=True)
            raise TimeoutError(name + " " + label)

        try:
            wait("ready", lambda s: f"COUNTER_READY {name}" in s and "Done (" in s
                 and f"Starting Minecraft server on 127.0.0.1:{port}" in s, 125)
            west, east = [connect(role) for role in ROLES]
            if name == "claim":
                wait("hold old parcel", lambda s: "COUNTER_REJOIN_READY" in s and east.seen == ["REJOIN"])
                old = east
                _, stream = clients.pop(old.connection)
                stream.close()
                old.connection.close()
                wait("old left", lambda s: "CocoEast left the game" in s)
                east = connect("CocoEast")
            expected = dict(sell="PAID", claim="RECEIVED", wrong="HOLD", empty="HOLD", recover="ALREADY", again="ALREADY")
            wait("finish", lambda s: "COUNTER_DONE " + name + " " in s and east.seen == [expected[name]]
                 and west.seen == (["LISTED"] if name == "sell" else []) and west.confirmations and east.confirmations)
            if name == "claim":
                proc.kill()
                proc.wait(timeout=15)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=100)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    text = path.read_text("utf8", errors="replace")
    entries = re.findall(r"\[(?:CocoCounter|CocoParcel)\] (COUNTER_[a-zA-Z0-9_ =-]+)", text)
    check(text.count("COUNTER_REGIONS independent=true") == 1 and text.count("COUNTER_DONE " + name + " ") == 1,
          "两个地区或回执缺失")
    if name == "claim":
        check(old is not None and old.seen == ["REJOIN"] and "COUNTER_OLD_REJECTED" in text and
              "Saved all worlds" not in text and "Stopping server" not in text, "未在交付后中断")
    else:
        check(proc.returncode == 0 and "Saved all worlds" in text and "COUNTER_LEDGER_CLOSED" in text, "未收尾")
    check(not storage_trial.has_errors(text), "保存异常")
    return dict(log=legacy_trial.sha(path), seller=west.seen, buyer=east.seen, exit=proc.returncode,
                interrupted=name == "claim", oldLoginRejected=old is not None, markers=entries)


def negative(root, home, jar, backend, name, args):
    case = root / name
    case.mkdir()
    copy = case / "test"
    shutil.copytree(home, copy)
    expected = [USER_ROWS[0]]
    if name == "wrong":
        expected.append((COMMON, REQUEST, SELLER, 1250))
    target = None
    try:
        if backend:
            target = live_receipt_trial.LocalStores(case, args.mysql, args.redis)
            target.start_mysql(True)
            target.start_redis()
            settings(copy, target)
            for space, request, actor, amount in expected:
                check(target.sql("INSERT INTO cocoheart_receipts VALUES "
                                 f"('{space}','{request}','{actor}',{amount})") is not None, "错误样本")
        else:
            with closing(sqlite3.connect((copy / "plugins/CocoHeartReceipts/receipts.sqlite").as_uri() + "?mode=rw",
                                         uri=True)) as db:
                db.execute("DELETE FROM cocoheart_receipts WHERE space_id=?", (COMMON,))
                if name == "wrong":
                    db.execute("INSERT INTO cocoheart_receipts VALUES (?,?,?,?)", expected[-1])
                db.commit()
        check(read_store(copy, target) == sorted(expected), "负例准备")
        data = phase(copy, jar, target, name)
        data["ledger"] = ledger(copy)
        check(read_store(copy, target) == sorted(expected), "负例写入了回执")
        if target:
            check(target.redis("DBSIZE") == ":0", "被拦截时发出提醒")
        return data
    finally:
        if target:
            target.close()


def run(args):
    jar, manifest = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="two-counters-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    home = root / "game"
    storage_trial.new_server(home, "cocoheart_trial_counter")
    (home / "counter.trial").touch()
    (home / "whitelist.json").write_text(json.dumps([dict(name=n, uuid=str(item_trial.profile(n))) for n in ROLES]), "utf8")
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "utf8")
    cp = reference.unpack_classpath(jar, root / "runtime", manifest["serverSha256"], "CocoHeart")
    artifacts = consumers(home, root, cp)
    backend = live_receipt_trial.LocalStores(root, args.mysql, args.redis) if args.mysql else None
    data = dict(program=manifest["sha256"], plugins=artifacts, backend="mysql-redis" if backend else "sqlite",
                targetAccepted=False, phases={})
    try:
        settings(home, backend)
        if backend:
            backend.start_mysql(True)
            backend.start_redis()
            data["mysql"] = legacy_trial.sha(backend.daemon[0])
            data["redis"] = legacy_trial.sha(backend.redis_exe)
        for step in ("sell", "empty", "wrong", "claim", "recover", "again"):
            if step in ("wrong", "empty"):
                record = negative(root, home, jar, backend, step, args)
            else:
                record = phase(home, jar, backend, step)
                record["ledger"] = ledger(home)
            data["phases"][step] = record
            settled = step in ("recover", "again")
            rows = read_store(home, backend)
            check(rows == sorted(USER_ROWS + ([RECEIVED] if settled else [])), "回执数量或归属")
            record["mainReceiptRows"] = len(rows)
            if backend:
                check(backend.redis("DBSIZE") == ":" + str(len(rows)), "提醒条数")
                check(not (home / "plugins/CocoHeartReceipts/receipts.sqlite").exists(), "出现本地回执库")
                record["reminders"] = len(rows)
            print("COUNTER_CASE", step, record["buyer"], record["mainReceiptRows"], flush=True)
            (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
        check(artifacts == {p.stem: legacy_trial.sha(p) for p in sorted((home / "plugins").glob("*.jar"))}, "插件文件变化")
    finally:
        if backend:
            backend.close()
    print("TWO_COUNTERS_OK", data["backend"], len(data["phases"]), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--mysql", type=Path, help="仅限本机试验程序目录，不传数据目录")
    parser.add_argument("--redis", type=Path, help="仅限本机试验程序 redis-server.exe")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    args = parser.parse_args()
    if bool(args.mysql) != bool(args.redis) or (args.mysql and os.name != "nt"):
        parser.error("同机 MySQL 和 Redis 需要同时指定 Windows 测试程序路径")
    run(args)
