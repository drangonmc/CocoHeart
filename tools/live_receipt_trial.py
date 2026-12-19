"""仅启动当前试验创建的 MySQL、Redis 和回环游戏服，验证实物交易与外部回执。"""
import argparse
from contextlib import closing
import sqlite3
import hashlib
import uuid
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import tempfile
import time

import candidate
import item_trial
import legacy_trial
import receipt_build
import reference
import trade_trial
import world_trial


def unused_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def check(condition, stage):
    if not condition:
        raise RuntimeError("回执联调未通过 " + stage)


class LocalStores:
    def __init__(self, root, mysql, redis):
        self.root = root
        self.basedir = mysql.resolve()
        self.redis_exe = redis.resolve()
        self.data = root / "mysql-data"
        self.redis_home = root / "redis-data"
        self.redis_home.mkdir()
        self.sql_port, self.redis_port = unused_port(), unused_port()
        while self.redis_port == self.sql_port:
            self.redis_port = unused_port()
        self.password = secrets.token_hex(24)
        self.name = "trial_" + secrets.token_hex(5)
        self.mysql = self.cache = None
        self.daemon = [
            self.basedir / "bin/mysqld.exe", "--no-defaults", "--basedir=" + str(self.basedir),
            "--datadir=" + str(self.data), "--no-monitor", "--mysqlx=OFF", "--innodb-buffer-pool-size=32M", "--innodb-redo-log-capacity=16M", "--secure-file-priv=NULL",
            "--bind-address=127.0.0.1", "--port=" + str(self.sql_port), "--skip-name-resolve",
            "--pid-file=" + str(root / "mysql.pid"), "--innodb-flush-log-at-trx-commit=1", "--console",
        ]

    @staticmethod
    def stop(child):
        if child is not None and child.poll() is None:
            child.kill()
            child.wait(timeout=20)

    def close(self):
        try:
            self.stop(self.mysql)
        finally:
            self.stop(self.cache)

    def sql(self, query):
        check(self.mysql is not None and self.mysql.poll() is None, "专用 MySQL 进程")
        # 不从用户目录读取客户端配置。只向本次随机生成的本机实例发送查询。
        cmd = [self.basedir / "bin/mysql.exe", "--no-defaults", "--protocol=tcp", "--host=127.0.0.1",
               "--port=" + str(self.sql_port), "--connect-timeout=2", "--user=" + self.name,
               "--batch", "--skip-column-names", self.name, "-e", query]
        env = dict(os.environ, MYSQL_PWD=self.password, MYSQL_TEST_LOGIN_FILE=str(self.root / "no-login-file"))
        response = subprocess.run(cmd, cwd=self.root, capture_output=True, timeout=8, env=env)
        return response.stdout.decode("utf8").strip() if response.returncode == 0 else None

    def start_mysql(self, initial=False):
        args = self.daemon.copy()
        with (self.root / "mysql.log").open("ab") as log, tempfile.TemporaryDirectory(dir=self.root) as work:
            if initial:
                check(not self.data.exists(), "必须使用新目录")
                # 只放宽空测试目录首次建库的等待，运行时的连接和业务时限不变。
                subprocess.run([*args, "--initialize-insecure"], stdout=log, stderr=log,
                               cwd=self.root, timeout=300, check=True)
                setup = Path(work) / "init.sql"
                schema = (receipt_build.MAIN / "resources/schema.sql").read_text("utf8").strip().replace("\n", " ")
                setup.write_text(
                    f"CREATE DATABASE {self.name};\nUSE {self.name};\n{schema};\n"
                    f"CREATE USER '{self.name}'@'127.0.0.1' IDENTIFIED BY '{self.password}';\n"
                    f"GRANT SELECT,INSERT ON {self.name}.cocoheart_receipts TO '{self.name}'@'127.0.0.1';\n"
                    "ALTER USER 'root'@'localhost' ACCOUNT LOCK;\n", "ascii")
                args.append("--init-file=" + setup.as_posix())
            self.mysql = subprocess.Popen(args, stdout=log, stderr=log, cwd=self.root)
            for _ in range(300):
                check(self.mysql.poll() is None, "MySQL 启动")
                pid = self.root / "mysql.pid"
                if (pid.exists() and pid.read_text().strip() == str(self.mysql.pid)
                        and self.sql("SELECT DATABASE()") == self.name):
                    return
                time.sleep(.2)
        raise TimeoutError("MySQL 启动")

    def redis(self, line):
        check(self.cache is not None and self.cache.poll() is None, "专用 Redis 进程")
        with socket.create_connection(("127.0.0.1", self.redis_port), timeout=2) as sock:
            sock.sendall((line + "\r\n").encode("ascii"))
            with sock.makefile("rb") as reader:
                return reader.readline().decode("ascii").strip()

    def start_redis(self):
        with (self.root / "redis.log").open("ab") as log:
            self.cache = subprocess.Popen([self.redis_exe, "--bind", "127.0.0.1", "--port", str(self.redis_port),
                                           "--save", "", "--appendonly", "no", "--dir", "."],
                                          stdout=log, stderr=log, cwd=self.redis_home)
        for _ in range(90):
            check(self.cache.poll() is None, "Redis 启动")
            try:
                if self.redis("PING") == "+PONG" and self.redis("DBSIZE") == ":0":
                    return
            except OSError:
                pass
            time.sleep(.2)
        raise TimeoutError("Redis 启动")

    def control(self, phase, lines):
        if phase != "read":
            return
        def due(event, marker):
            return event in lines and not (self.home / (marker + ".trial")).exists()

        if due("TRADE_WAIT_MYSQL", "mysql-offline"):
            self.stop(self.mysql)
            (self.home / "mysql-offline.trial").touch()
        if due("TRADE_DB_DOWN", "only-mysql"):
            self.stop(self.cache)
            self.start_mysql()
            (self.home / "only-mysql.trial").touch()

    def verify_sql(self):
        buyer = item_trial.profile("CocoEast")
        expected = f"private/CocoHeartTradeTrialReceipts\t00000000-0000-0003-0000-000000000002\t{buyer}\t1250"
        check(self.sql("SELECT space_id,request_id,actor,amount FROM cocoheart_receipts") == expected, "MySQL 归属或金额")


def inventory(directory):
    files = {}
    for item in sorted(directory.rglob("*")):
        if item.is_symlink():
            raise ValueError("试验备份不跟随链接")
        if item.is_file():
            files[item.relative_to(directory).as_posix()] = legacy_trial.sha(item)
    return files


def validate(directory, expected):
    if inventory(directory) != expected:
        raise ValueError("还原文件缺失或内容改变")


def verify_balances(home):
    with closing(sqlite3.connect((home / "trial.sqlite").as_uri() + "?mode=ro", uri=True)) as db:
        expected = {str(item_trial.profile("CocoEast")): 8750, str(item_trial.profile("CocoWest")): 11250}
        check(dict(db.execute("SELECT id,balance FROM account")) == expected, "余额归属")
    return trade_trial.verify_ledger(home)


def restore_trial(args, source, jar):
    # 仅在专用试验世界正常关服、所有业务写入者退出后备份。新库使用相同逻辑库名和新密码。
    log = (source.root / "again.log").read_text("utf8", errors="replace")
    check("Saved all worlds" in log and "TRADE_DONE again already" in log, "未完成关服")
    source.verify_sql()
    ledger = verify_balances(source.home)
    token = source.sql("SELECT HEX(space_id),request_id,actor,amount FROM cocoheart_receipts")
    check(token is not None and "\n" not in token, "未取得单笔外部回执")
    source.close()
    backup = source.root / "backup"
    backup.mkdir()
    frozen = inventory(source.home)
    shutil.copytree(source.home, backup / "game")
    validate(backup / "game", frozen)
    (backup / "receipt.tsv").write_text(token, "ascii")
    shutil.copyfile(jar, backup / jar.name)
    manifest = inventory(backup)
    check(manifest[jar.name] == legacy_trial.sha(jar), "程序文件")
    required = ["trial.sqlite", "trial.sqlite.checkpoint", "cocoheart_trial_trade/level.dat", "cocoheart_trial_trade/cocoheart-items.dat",
                "plugins/CocoHeartReceipts/config.yml", "plugins/world-check.jar"]
    for actor in ("CocoWest", "CocoEast"):
        required.append("cocoheart_trial_trade/players/data/" + str(item_trial.profile(actor)) + ".dat")
    check(all(name in frozen for name in required), "备份不完整")
    base = source.root / "restored"
    base.mkdir()
    clone = base / "copy"
    shutil.copytree(backup, clone)
    # 各类损坏都只在尚未使用的副本中模拟，失败时不能碰源档或启动游戏。
    rejected = []
    for key in ["game/" + required[-1], "game/trial.sqlite", "game/trial.sqlite.checkpoint", "receipt.tsv"]:
        dest = clone / key
        if key.endswith(".dat"):
            dest.unlink()
        else:
            with dest.open("ab") as stream:
                stream.write(b"mismatch")
        try:
            validate(clone, manifest)
        except ValueError:
            rejected.append(Path(key).suffix)
        else:
            raise AssertionError("接受了损坏的备份")
        shutil.copyfile(backup / key, dest)
    validate(clone, manifest)
    home = clone / "game"
    check(verify_balances(home) == ledger, "本地账不符")
    # 恢复使用本次新生成且逐文件核对过的副本，不接受任意 SQL 脚本。
    space, request, owner, price = (clone / "receipt.tsv").read_text("ascii").split("\t")
    check(bytes.fromhex(space) == b"private/CocoHeartTradeTrialReceipts" and request == str(uuid.UUID(int=(3 << 64) + 2))
          and owner == str(item_trial.profile("CocoEast")) and price == "1250", "回执内容")
    target = LocalStores(base, args.mysql, args.redis)
    target.name = source.name
    target.home = home
    config = home / "plugins/CocoHeartReceipts/config.yml"
    content = config.read_text("utf8")
    content = content.replace(f"  port: {source.sql_port}\n", f"  port: {target.sql_port}\n")
    content = content.replace(f"  reminder-port: {source.redis_port}\n", f"  reminder-port: {target.redis_port}\n")
    config.write_text(content, "ascii")
    replay = []
    try:
        target.start_mysql(True)
        check(target.sql("SELECT COUNT(*) FROM cocoheart_receipts") == "0", "目标库非空")
        check(target.sql("INSERT INTO cocoheart_receipts VALUES"
                         f"(UNHEX('{space}'),'{request}','{owner}',1250)") is not None, "导入失败")
        target.verify_sql()
        target.start_redis()
        for number in range(2):
            events = trade_trial.phase(home, clone / jar.name, "stock", "again", False,
                    environment=dict(os.environ, COCOHEART_RECEIPTS_MYSQL_PASSWORD=target.password))
            check("TRADE_AUDIT_OK replay=true" in events and "TRADE_DONE again already" in events, "重复交付")
            check("TRADE_MARK west" in events and "TRADE_MARK east" in events, "两地标记未恢复")
            check(verify_balances(home) == ledger, "交易归属变化")
            check(not (home / "plugins/CocoHeartReceipts/receipts.sqlite").exists(), "切换到了本地库")
            target.verify_sql()
            check(target.redis("DBSIZE") == ":1", "未按单号补回提醒")
            suffix = uuid.UUID(bytes=hashlib.md5(f"{target.name}/{bytes.fromhex(space).decode()}/{request}".encode()).digest(), version=3)
            ttl = target.redis(f"TTL cocoheart:receipt:{suffix}")
            check(ttl.startswith(":") and 0 < int(ttl[1:]) <= 600, "提醒归属或失效时间")
            replay.append(dict(log=legacy_trial.sha(clone / "again.log"), checks=sorted(events)))
            shutil.copyfile(clone / "again.log", base / f"verified-{number}.log")
    finally:
        target.close()
    validate(backup, manifest)
    validate(source.home, frozen)
    return dict(files=len(manifest), sourceIntact=True, rejected=rejected, ledger=ledger, mysqlRows=1,
                redisBefore=0, redisAfter=1, replays=replay)


def prepare_game(args, *, paired=False):
    check(os.name == "nt", "该控制器使用 Windows 版独立程序")
    jar, meta = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(dir=reference.WORK, prefix="live-trade-"))
    print(root, flush=True)
    backend = LocalStores(root, args.mysql, args.redis)
    backend.home = home = root / "test"
    cp = reference.unpack_classpath(jar, root / "runtime", meta["serverSha256"], "CocoHeart")
    api, provider = receipt_build.build(cp, root)
    reference.CLASSES = root / "classes"
    src = reference.ROOT / "verification/commerce"
    consumer = os.pathsep.join(p for p in cp.split(os.pathsep) if "mysql-connector" not in p and "sqlite-jdbc" not in p)
    tests = [src / "TradeTrialPair.java"] if paired else [src / "TradeTrial.java", src / "TradeTrialReceipts.java"]
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", str(api) + os.pathsep + consumer,
                    "-d", reference.CLASSES, *tests], check=True)
    world_trial.prepare(home, "trade", receipts=True, paired=paired)
    (home / "isolated-database.trial").touch()
    if paired:
        (home / "pair.trial").touch()
    elif args.restore:
        (home / "restore-markers.trial").touch()
    actors = (*legacy_trial.ACTORS, "CocoNorth") if paired else legacy_trial.ACTORS
    players = [dict(name=p, uuid=str(item_trial.profile(p))) for p in actors]
    (home / "whitelist.json").write_text(json.dumps(players), "utf8")
    shutil.copyfile(provider, home / "plugins" / provider.name)
    service = home / "plugins/CocoHeartReceipts"
    service.mkdir()
    (service / "config.yml").write_text(
        f"backend: mysql-loopback\nmysql:\n  database: {backend.name}\n  user: {backend.name}\n"
        f"  port: {backend.sql_port}\n  reminder-port: {backend.redis_port}\nshared: []\n", "ascii")
    report = dict(program=meta["sha256"], provider=legacy_trial.sha(provider),
                  mysql=legacy_trial.sha(backend.daemon[0]), redis=legacy_trial.sha(backend.redis_exe))
    return jar, root, backend, report


def exercise(args):
    jar, root, backend, report = prepare_game(args)
    home = backend.home
    service = home / "plugins/CocoHeartReceipts"
    try:
        backend.start_mysql(True)
        backend.start_redis()
        for phase in ("write", "read", "again"):
            report[phase] = trade_trial.phase(home, jar, "stock", phase, False, control=backend.control,
                    environment=dict(os.environ, COCOHEART_RECEIPTS_MYSQL_PASSWORD=backend.password))
            print(phase, report[phase], flush=True)
            if phase != "write":
                backend.verify_sql()
                report["ledger"] = trade_trial.verify_ledger(home)
            if phase == "read":
                check("TRADE_DB_DOWN" in report[phase] and "TRADE_SQL_COMMITTED" in report[phase], "断连时序")
                check("receipt confirmed but Redis reminder unavailable" in (root / "read.log").read_text("utf8", errors="replace"),
                      "Redis 失联提示")
                check("TRADE_DONE read delivered" in report[phase], "数据库中断期间交付不完整")
                backend.stop(backend.mysql)
                backend.start_redis()
                backend.start_mysql()
                backend.verify_sql()
            elif phase == "again":
                check("TRADE_AUDIT_OK replay=true" in report[phase], "重开后未核对")
                check(backend.redis("DBSIZE") == ":1", "Redis 提醒数量")
                key = f"{backend.name}/private/CocoHeartTradeTrialReceipts/00000000-0000-0003-0000-000000000002"
                suffix = uuid.UUID(bytes=hashlib.md5(key.encode()).digest(), version=3)
                ttl = backend.redis(f"TTL cocoheart:receipt:{suffix}")
                check(ttl.startswith(":") and 0 < int(ttl[1:]) <= 600, "Redis 提醒归属")
        check(not (service / "receipts.sqlite").exists(), "不允许静默切换数据源")
        check("TRADE_DONE again already" in report["again"], "不得再次发货")
        report.update(mysqlRows=1, redisKeys=1)
        if args.restore:
            report["restored"] = restore_trial(args, backend, jar)
            print("RESTORE_OK", report["restored"]["files"], "replays=2 rejected=" + str(len(report["restored"]["rejected"])), flush=True)
        (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
    finally:
        backend.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql", type=Path, required=True, help="独立 MySQL 程序目录")
    parser.add_argument("--redis", type=Path, required=True, help="本机 Redis 测试程序")
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--restore", action="store_true", help="正常关服后只向全新隔离目录和空库还原两次读回")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("先确认游戏使用协议")
    exercise(args)
