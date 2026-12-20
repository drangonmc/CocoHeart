"""独立试验服安装提供者和三份只依赖接口的消费者，关服后检查 SQLite。"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import tempfile
import time
from zipfile import ZipFile, ZipInfo

import legacy_trial
import plugin_trial
import receipt_build
import reference
import region_trial
import storage_trial


def install(name, plugins, cp, api, root):
    work = root / name
    work.mkdir()
    source = work / "ReceiptTrial.java"
    template = (reference.ROOT / "verification/commerce/ReceiptTrial.java").read_text("utf8")
    package = "trial." + name.lower()
    source.write_text(template.replace("package trial;", "package " + package + ";"), "utf8")
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-d", work,
                    "-cp", str(api) + os.pathsep + cp, source], check=True)
    metadata = (f"name: {name}\nversion: '1'\nmain: {package}.ReceiptTrial\napi-version: '26.3'\n"
                "folia-supported: true\ndepend: [CocoHeartReceipts]\n")
    if name == "WestShelf":
        metadata += "commands:\n  checkreceipts:\n    description: Isolated check\n"
    with ZipFile(plugins / (name + ".jar"), "x") as jar:
        jar.writestr(ZipInfo("plugin.yml"), metadata)
        for file in sorted(work.rglob("*.class")):
            assert file.relative_to(work).parts[0] == "trial"
            jar.writestr(ZipInfo(file.relative_to(work).as_posix()), file.read_bytes())


def observe(log, proc, port, gate=None):
    limit = time.monotonic() + 100
    sent = False
    while time.monotonic() < limit and proc.poll() is None:
        lines = log.read_text("utf8", errors="replace")
        if storage_trial.has_errors(lines) or "generated an exception" in lines:
            raise RuntimeError("试验服异常 " + str(log))
        if not sent and lines.count("BOOK_OK ") == 2 and "Done (" in lines:
            if gate is not None:
                gate.execute("BEGIN IMMEDIATE")
            proc.stdin.write(b"checkreceipts\n")
            proc.stdin.flush()
            sent = True
        if gate is not None and gate.in_transaction and "BOOK_CLOSED_WITH_PENDING_WRITE" in lines:
            gate.rollback()
        if sent and "BOOK_RELEASED" in lines and (gate is None or "BOOK_FINISHED_IN_FLIGHT" in lines):
            return
        time.sleep(.1)
    raise TimeoutError(log)


def trial(folder, during="none"):
    server, brand = region_trial.select_server(folder)
    root = Path(tempfile.mkdtemp(prefix="receipts-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_receipts")
    plugins = home / "plugins"
    data = plugins / "CocoHeartReceipts"
    dbfile = receipt_build.initialize(data)
    try:
        receipt_build.initialize(data)
        raise ValueError("不允许覆盖已存在的文件")
    except FileExistsError:
        pass
    (data / "config.yml").write_text("shared: [EastShelf, WestShelf]\n", "utf8")
    cp = reference.classpath()
    api, provider = receipt_build.build(cp, root)
    shutil.copyfile(provider, plugins / provider.name)
    consumer_cp = os.pathsep.join(p for p in cp.split(os.pathsep) if "sqlite-jdbc" not in p and "mysql-connector" not in p)
    for who in ["EastShelf", "WestShelf", "Outside"]:
        install(who, plugins, consumer_cp, api, root)
    report = dict(program=legacy_trial.sha(server), api=legacy_trial.sha(api), provider=legacy_trial.sha(provider))
    for phase in ("write", "read"):
        gate = None
        if during != "none" and phase == "write":
            gate = sqlite3.connect(dbfile.resolve().as_uri() + "?mode=rw", uri=True)
        try:
            flags = ["-Dtrial.read=" + str(phase == "read").lower(), "-Dtrial.during=" + during]
            _, lines, _ = plugin_trial.session(home, server, brand, phase, flags,
                                              lambda log, p, port: observe(log, p, port, gate), set())
        finally:
            if gate is not None:
                gate.close()
        report["during"] = during
        if gate is not None and "BOOK_CLOSED_WITH_PENDING_WRITE" not in lines:
            raise ValueError("未在写入中途停用")
        blocked = sorted(re.findall(r"BOOK_REGION_BLOCKED (\w+) primary=(\w+)", lines))
        if blocked != [("EastShelf", "true"), ("WestShelf", "true")]:
            raise ValueError("两份使用方都必须在所属地区拒绝直接读写回执")
        marks = re.findall(r"BOOK_[^\r\n]+", lines)
        states = sorted(re.findall(r"BOOK_OK \w+ private=\d+ shared=(\w+)", lines))
        if (states != (["ADDED", "REPEATED"] if phase == "write" else ["REPEATED", "REPEATED"])
                or "BOOK_RELEASED" not in marks or "BOOK_DENIED" not in marks or "BOOK_NO_REOPEN EastShelf" not in marks):
            raise ValueError(marks)
        report[phase] = marks
        db = sqlite3.connect(dbfile.resolve().as_uri() + "?mode=ro", uri=True)
        try:
            rows = db.execute("SELECT space_id,amount FROM cocoheart_receipts ORDER BY space_id, amount").fetchall()
            expected = [("private/EastShelf", 11), ("private/WestShelf", 23), ("shared", 51)]
            if during != "none":
                expected.insert(1, ("private/EastShelf", 67))
            if rows != expected:
                raise ValueError(rows)
        finally:
            db.close()
        print(phase, rows)
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    version = parser.add_mutually_exclusive_group(required=True)
    version.add_argument("--official", action="store_true")
    version.add_argument("--candidate", type=Path)
    parser.add_argument("--during", choices=("none", "consumer", "provider"), default="none")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请先确认游戏协议")
    trial(args.candidate, args.during)
