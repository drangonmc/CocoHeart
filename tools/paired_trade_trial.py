"""三地同价交易。第一笔已送达，第二笔只扣钱，停服还原后第二件送达瞬间中断。"""
import argparse
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import shutil
import sqlite3
import uuid

import item_trial
import legacy_trial
from live_receipt_trial import LocalStores, check, inventory, prepare_game, validate
import trade_trial


PLAYERS = ("CocoWest", "CocoEast", "CocoNorth")
IDS = [str(item_trial.profile(p)) for p in PLAYERS]
SPACE = "private/CocoHeartTradeTrialPair"


def number(n):
    return str(uuid.UUID(int=(4 << 64) + n))


def entries():
    return [(SPACE, number(10 + i), IDS[i], 1250) for i in (1, 2)]


def local(home):
    with closing(sqlite3.connect((home / "trial.sqlite").as_uri() + "?mode=ro", uri=True)) as db:
        check(db.execute("PRAGMA integrity_check").fetchall() == [("ok",)], "损坏的交易库")
        check(not db.execute("PRAGMA foreign_key_check").fetchall(), "交易引用")
        check(dict(db.execute("SELECT id,balance FROM account")) == dict(zip(IDS, (12500, 8750, 8750))), "余额归属")
        expected = [(number(10+i), number(20+i), IDS[i], IDS[0], 1250, "PAID") for i in (1, 2)]
        rows = db.execute("SELECT id,offer,buyer,seller,price,result FROM receipt ORDER BY id").fetchall()
        check(rows == expected and db.execute("SELECT COUNT(*) FROM intake").fetchone()[0] == 0, "订单归属")
        goods = db.execute("SELECT item FROM offer ORDER BY id").fetchall()
        check(len(goods) == 2 and goods[0] != goods[1], "两份货物的标记")


def external(stores):
    text = "\n".join("\t".join(map(str, row)) for row in entries())
    actual = stores.sql("SELECT space_id,request_id,actor,amount FROM cocoheart_receipts ORDER BY request_id")
    check(actual is not None, "未读到外部回执")
    if actual != text and actual.splitlines() == text.splitlines():
        print("PAIR_SQL line ending differs", flush=True)
    check(actual.splitlines() == text.splitlines(), "两笔外部回执归属")
    check(stores.redis("DBSIZE") == ":2", "提醒数量")
    for _, request, _, _ in entries():
        key = f"{stores.name}/{SPACE}/{request}"
        suffix = uuid.UUID(bytes=hashlib.md5(key.encode()).digest(), version=3)
        ttl = stores.redis(f"TTL cocoheart:receipt:{suffix}")
        check(ttl.startswith(":") and 0 < int(ttl[1:]) <= 600, "提醒时效")
    return text


def play(home, jar, stores, phase, wanted):
    events = trade_trial.phase(home, jar, "pair", phase, False, actors=PLAYERS,
                               environment=dict(os.environ, COCOHEART_RECEIPTS_MYSQL_PASSWORD=stores.password))
    check([e for e in events if e.startswith("TRADE_BOX")] ==
          [f"TRADE_BOX {i} {status}" for i, status in enumerate(wanted, 1)], "交付状态")
    check(events[-1] == f"TRADE_DONE {phase} verified", "完整流程")
    print(phase, wanted, flush=True)
    return events


def configure(game, source, target):
    config = game / "plugins/CocoHeartReceipts/config.yml"
    text = config.read_text("ascii").replace(f"  port: {source.sql_port}\n", f"  port: {target.sql_port}\n")
    text = text.replace(f"  reminder-port: {source.redis_port}\n", f"  reminder-port: {target.redis_port}\n")
    config.write_text(text, "ascii")
    local(game)


def rejected_databases(args, source, backup, manifest, report, jar):
    # 商店在第一笔补录或交货前必须先核对整组。用独立的临时数据库写入真实错误行。
    folder = source.root / "negative"
    folder.mkdir()
    stores = LocalStores(folder, args.mysql, args.redis)
    stores.name = source.name
    audit = {}
    try:
        stores.start_mysql(True)
        stores.start_redis()
        for tag, swapped in [("empty", False), ("wrong-buyer", True)]:
            target = folder / tag
            shutil.copytree(backup, target)
            validate(target, manifest)
            game = target / "game"
            configure(game, source, stores)
            if swapped:
                for n, (space, request, _, amount) in enumerate(entries()):
                    actor = entries()[1 - n][2]
                    check(stores.sql("INSERT INTO cocoheart_receipts VALUES"
                                     f"('{space}','{request}','{actor}',{amount})") is not None, "构造错位数据")
            query = "SELECT space_id,request_id,actor,amount FROM cocoheart_receipts ORDER BY request_id"
            before = stores.sql(query)
            check(before is not None and len(before.splitlines()) == (2 if swapped else 0), "负例行数")
            events = trade_trial.phase(game, target / jar.name, "pair", "audit", False, actors=PLAYERS,
                                       environment=dict(os.environ, COCOHEART_RECEIPTS_MYSQL_PASSWORD=stores.password))
            check(f"TRADE_DONE audit blocked-{tag}" in events, "商店没有在交付前停下")
            check(not any(s.startswith(("TRADE_BOX", "TRADE_REPAIRED")) for s in events), "错误回执导致了交付")
            local(game)
            check(stores.sql(query) == before and stores.redis("DBSIZE") == ":0", "不应写回执或发提醒")
            audit[tag] = dict(log=legacy_trial.sha(target / "audit.log"), rows=len(before.splitlines()), enteredDelivery=False)
            print("AUDIT_REJECT", tag, flush=True)
    finally:
        stores.close()
    report["rejectedDatabases"] = audit


def run(args):
    jar, root, source, report = prepare_game(args, paired=True)
    home = source.home
    if args.reconcile:
        (home / 'reconcile.trial').touch()
    try:
        source.start_mysql(True)
        source.start_redis()
        report["checkpoint"] = play(home, jar, source, "checkpoint", ("given", "pending"))
        local(home)
        rows = external(source)
    finally:
        source.close()

    original = inventory(home)
    backup = root / "backup"
    backup.mkdir()
    shutil.copytree(home, backup / "game")
    validate(backup / "game", original)
    (backup / "orders.tsv").write_text(rows, "ascii")
    shutil.copyfile(jar, backup / jar.name)
    manifest = inventory(backup)
    check(manifest[jar.name] == report["program"], "程序校验")
    if args.test_rejection:
        rejected_databases(args, source, backup, manifest, report, jar)
    folder = root / "restored"
    folder.mkdir()
    copy = folder / "copy"
    shutil.copytree(backup, copy)
    if args.reconcile:
        path = copy / "orders.tsv"
        changed = [row.split("\t") for row in rows.splitlines()]
        changed[0][2], changed[1][2] = changed[1][2], changed[0][2]
        path.write_text("\n".join("\t".join(row) for row in changed), "ascii")
        try:
            validate(copy, manifest)
        except ValueError:
            report["swappedActorsRejected"] = True
        else:
            raise AssertionError("互换买家的文件通过了清单核对")
        shutil.copyfile(backup / "orders.tsv", path)
    validate(copy, manifest)
    target = LocalStores(folder, args.mysql, args.redis)
    target.name = source.name
    target.home = game = copy / "game"
    configure(game, source, target)
    try:
        target.start_mysql(True)
        check(target.sql("SELECT COUNT(*) FROM cocoheart_receipts") == "0", "目标库非空")
        target.start_redis()
        # 仅接受预期的两笔试验记录。重新打乱写入顺序，不能拿位置代替订单编号。
        data = (copy / "orders.tsv").read_text("ascii")
        imported = [line.split("\t") for line in data.splitlines()]
        check(imported == [list(map(str, row)) for row in entries()], "订单文件")
        # 只在指定故障场景漏导第二条外部回执。本地成交记录、货物和玩家档必须保持完整。
        if args.reconcile:
            imported = imported[:1]
        for space, request, actor, amount in reversed(imported):
            check(target.sql("INSERT INTO cocoheart_receipts VALUES"
                             f"('{space}','{request}','{actor}',{amount})") is not None, "导入订单")
        report["write"] = play(game, copy / jar.name, target, "write", ("already", "given"))
        repairs = [e for e in report["write"] if e.startswith("TRADE_REPAIRED")]
        check(repairs == (["TRADE_REPAIRED 2"] if args.reconcile else []), "补回回执次数")
        if args.reconcile:
            check("TRADE_STALE rejected" in report["write"], "过旧账本")
        external(target)
        checks = []
        for i in range(2):
            events = play(game, copy / jar.name, target, "again", ("already", "already"))
            check(not any(e.startswith("TRADE_REPAIRED") for e in events), "重复补回")
            local(game)
            external(target)
            path = copy / "again.log"
            shutil.copyfile(path, folder / f"replay-{i}.log")
            checks.append(dict(events=events, log=legacy_trial.sha(path)))
    finally:
        target.close()
    validate(backup, manifest)
    validate(home, original)
    report.update(replays=checks, files=len(manifest), amounts=[12500, 8750, 8750], mysqlRows=2, reminders=2)
    (root / "report.json").write_text(json.dumps(report, indent=2), "utf8")
    print("PAIR_OK", len(manifest), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mysql", type=Path, required=True)
    parser.add_argument("--redis", type=Path, required=True)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--test-rejection", action="store_true", help="复测空 MySQL 和同金额买家互换，必须在交付前停止")
    parser.add_argument("--reconcile", action="store_true", help="测试漏导一条回执、同额换买家、首格占用和旧交易库")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
