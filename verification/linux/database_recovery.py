"""独立 Linux 试验。只启动本进程新建的 MySQL 与 Redis，禁止使用已有实例。JDBC 对照只监听本机。"""
from pathlib import Path
import os
import secrets
import socket
import subprocess
import tempfile
import time
import threading


def expect(actual, expected):
    if actual != expected:
        raise RuntimeError(f"expected {expected}, got {actual}")


def jdbc_probe(root, server, client, mysql, start, crash, mysqld, redis, cache, redisd, query):
    # 初始化和原有中断试验使用私有套接字。先锁定临时管理员，再给本轮 Java 进程开放本机临时端口。
    base = Path(__file__).resolve().parents[2]
    files = base / "extensions/receipts/src/main"
    source = files / "java/cn/hotcoco/cocoheart/data"
    mysql((files / "resources/schema.sql").read_text("utf8"))
    subprocess.run(["javac", "--release", "17", "-encoding", "utf8", "-cp", str(base / "mysql-trial.jar"), "-d", root,
                    source / "ReceiptBackend.java", source / "ReceiptService.java", source / "ReceiptTable.java", base / "verification/linux/ReceiptBackendProbe.java"],
                   check=True, cwd=root, timeout=30)
    password = secrets.token_hex(24)
    setup = ("CREATE USER 'receipt_trial'@'127.0.0.1' IDENTIFIED BY '" + password + "';"
             "GRANT SELECT,INSERT ON trial.cocoheart_receipts TO 'receipt_trial'@'127.0.0.1';"
             "ALTER USER 'root'@'localhost' ACCOUNT LOCK;")
    subprocess.run(client, input=setup, text=True, check=True, cwd=root, timeout=15)
    crash(mysqld)
    with socket.socket() as bound:
        bound.bind(("127.0.0.1", 0))
        port = str(bound.getsockname()[1])
    service = [arg for arg in server if arg != "--skip-networking"] + [
        "--bind-address=127.0.0.1", "--skip-name-resolve", "--port=" + port]
    defaults = root / "client.cnf"
    defaults.write_text("[client]\npassword=" + password + "\n", "ascii")
    defaults.chmod(0o600)
    ping = ["mysql", "--defaults-file=" + str(defaults), "-ureceipt_trial", "-h127.0.0.1",
            "--protocol=tcp", "--port=" + port, "--batch", "--skip-column-names", "-e"]

    m = start(service, ping + ["SELECT 1"], "1")
    crash(redisd)
    with socket.socket() as bound:
        bound.bind(("127.0.0.1", 0))
        notice_port = str(bound.getsockname()[1])

    def probe(step):
        command = ["java", "-cp", str(root) + os.pathsep + str(base / "mysql-trial.jar"),
                   "cn.hotcoco.cocoheart.data.ReceiptBackendProbe", port, step, notice_port]
        subprocess.run(command, cwd=root, check=True, timeout=45, env=dict(os.environ, COCOHEART_RECEIPTS_MYSQL_PASSWORD=password))

    probe("race")
    crash(m)
    probe("down")
    start(service, ping + ["SELECT 1"], "1")
    probe("read")
    expect(query(ping + ["SELECT COUNT(*),MAX(amount) FROM trial.cocoheart_receipts"]), "1\t51")
    network_cache = list(cache)
    network_cache[network_cache.index("--port")+1] = notice_port
    network_cache += ["--bind", "127.0.0.1"]
    start(network_cache, redis + ["PING"], "PONG")
    probe("notify")
    keys = query(redis + ["KEYS", "cocoheart:receipt:*"]).splitlines()
    expect(len(keys), 1)
    expect(query(redis + ["GET", keys[0]]), "1")
    expect(query(redis + ["DEL", keys[0]]), "1")
    probe("notify")
    expect(query(redis + ["GET", keys[0]]), "1")
    with subprocess.Popen(redis + ["SUBSCRIBE", "trial-notices"], stdout=subprocess.PIPE, cwd=root, text=True) as sub:
        limit = threading.Timer(15, sub.terminate)
        limit.start()
        try:
            expect([sub.stdout.readline().strip() for _ in range(3)], ["subscribe", "trial-notices", "1"])
            expect(query(redis + ["PUBLISH", "trial-notices", "shared-51"]), "1")
            expect([sub.stdout.readline().strip() for _ in range(3)], ["message", "trial-notices", "shared-51"])
        finally:
            limit.cancel()
            sub.terminate()
            sub.wait(timeout=10)
    expect(query(redis + ["PUBLISH", "trial-notices", "shared-51"]), "0")
    print("REDIS_SUBSCRIBE_OK delivered=1 afterClose=0", flush=True)


def run(root):
    data = root / "mysql"
    data.mkdir()
    sql = ["mysql", "--no-defaults", "--protocol=socket", "--socket=" + str(root / "m.sock"),
           "-uroot", "--batch", "--skip-column-names", "--unbuffered", "--skip-reconnect"]
    redis = ["redis-cli", "-s", str(root / "r.sock"), "--raw"]
    server = ["mysqld", "--no-defaults", "--datadir=" + str(data), "--skip-networking", "--mysqlx=OFF",
              "--socket=" + str(root / "m.sock"), "--pid-file=" + str(root / "m.pid"),
              "--secure-file-priv=NULL", "--innodb-flush-log-at-trx-commit=1"]
    cache = ["redis-server", "--dir", str(root), "--port", "0", "--unixsocket", str(root / "r.sock"),
             "--unixsocketperm", "700", "--appendonly", "yes", "--appendfsync", "always", "--save", ""]
    processes = []

    def query(command, unavailable=False):
        result = subprocess.run(command, capture_output=True, text=True, timeout=15, cwd=root)
        if unavailable:
            if not result.returncode:
                raise RuntimeError("unexpected connection")
            return
        if result.returncode:
            raise RuntimeError(result.stderr[-600:])
        return result.stdout.strip()

    def start(command, check, answer):
        with (root / "instance.log").open("ab") as log:
            child = subprocess.Popen(command, stdout=log, stderr=log, cwd=root)
        processes.append(child)
        for _ in range(250):
            if child.poll() is not None:
                raise RuntimeError((root / "instance.log").read_text(errors="replace")[-1200:])
            try:
                if query(check) == answer:
                    return child
            except RuntimeError:
                pass
            time.sleep(.2)
        raise TimeoutError("local database not ready")

    def crash(child):
        if child.poll() is not None:
            raise RuntimeError("unexpected exit before test point")
        child.kill()
        child.wait(timeout=10)

    def mysql(statement):
        return query(sql + ["trial", "-e", statement])

    def balances():
        return mysql("SELECT buyer,seller,owner,(SELECT COUNT(*) FROM receipts) FROM inventory")

    def buy():
        mysql("""
            START TRANSACTION;
            INSERT IGNORE INTO receipts(id) VALUES (42);
            SET @fresh=ROW_COUNT();
            UPDATE inventory SET buyer=buyer-1250,seller=seller+1250,owner=2 WHERE @fresh=1;
            COMMIT;
        """)

    def notify():
        expect(balances(), "8750\t11250\t2\t1")
        return query(redis + ["SET", "receipt:42", "paid", "NX"])

    try:
        subprocess.run([*server, "--initialize-insecure"], cwd=root, check=True, timeout=100)
        m = start(server, sql + ["-e", "SELECT 1"], "1")
        r = start(cache, redis + ["PING"], "PONG")
        print(query(sql + ["-e", "SELECT VERSION()"]), query(["redis-server", "--version"]), flush=True)
        query(sql + ["-e", "CREATE DATABASE trial"])
        mysql("""
            CREATE TABLE inventory (buyer BIGINT, seller BIGINT, owner INT) ENGINE=InnoDB;
            CREATE TABLE receipts (id BIGINT PRIMARY KEY) ENGINE=InnoDB;
            INSERT INTO inventory VALUES (10000,10000,1);
        """)
        # 保持事务打开，等服务端确认第一笔 UPDATE 已执行，再结束这个专用服务器进程。
        with subprocess.Popen([*sql, "trial"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              text=True, cwd=root) as client:
            client.stdin.write("START TRANSACTION; UPDATE inventory SET buyer=8750; SELECT buyer FROM inventory;\n")
            client.stdin.flush()
            expect(client.stdout.readline().strip(), "8750")
            crash(m)
            client.stdin.close()
            client.wait(timeout=15)
        query(sql + ["-e", "SELECT 1"], unavailable=True)
        m = start(server, sql + ["-e", "SELECT 1"], "1")
        expect(balances(), "10000\t10000\t1\t0")
        print("MYSQL_ROLLBACK_OK", flush=True)

        crash(r)
        query(redis + ["PING"], unavailable=True)
        buy()
        crash(m)
        m = start(server, sql + ["-e", "SELECT 1"], "1")
        buy()
        expect(balances(), "8750\t11250\t2\t1")
        print("MYSQL_REPLAY_OK REDIS_OFFLINE_OK", flush=True)
        r = start(cache, redis + ["PING"], "PONG")
        expect(notify(), "OK")
        crash(r)
        r = start(cache, redis + ["PING"], "PONG")
        expect(query(redis + ["GET", "receipt:42"]), "paid")
        expect(notify(), "")
        expect(query(redis + ["DEL", "receipt:42"]), "1")
        expect(notify(), "OK")
        expect(balances(), "8750\t11250\t2\t1")
        print("REDIS_RESTART_OK ONE_RECEIPT_OK REBUILD_FROM_SQL_OK", flush=True)
        if os.environ.get("COCOHEART_JDBC_PROBE") == "1":
            jdbc_probe(root, server, sql, mysql, start, crash, m, redis, cache, r, query)
    finally:
        for process in processes:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    crash(process)


if __name__ == "__main__":
    if os.name != "posix" or os.getuid() == 0:
        raise SystemExit("仅在非 root 的 Linux 隔离环境运行")
    with tempfile.TemporaryDirectory(prefix="coco-trial-", dir="/tmp") as directory:
        run(Path(directory))
