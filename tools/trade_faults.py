"""仅使用新建的本地 SQLite 文件核对交易中断、竞争、重试与恢复。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import tempfile

import candidate
import reference


def run(folder):
    jar, manifest = candidate.verified_jar(folder)
    root = Path(tempfile.mkdtemp(prefix="trade-check-", dir=reference.WORK))
    print(root, flush=True)
    (root / "isolated.trial").touch()
    cp = reference.unpack_classpath(jar, root / "runtime", manifest["serverSha256"], "CocoHeart")
    source = reference.ROOT / "verification/commerce/TradeBookCheck.java"
    subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none", "-cp", cp, "-d", root, source],
                   check=True)
    results = []
    for step, expected in [("prepare", 0), ("debit", 71), ("commit", 72), ("read", 0)]:
        log = root / (step + ".log")
        with log.open("wb") as output:
            proc = subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-cp", str(root) + os.pathsep + cp,
                                   "cn.hotcoco.cocoheart.verify.TradeBookCheck", root, step], cwd=root,
                                  stdout=output, stderr=subprocess.STDOUT, timeout=100)
        if proc.returncode != expected:
            raise RuntimeError(f"意外退出 {step} {proc.returncode} {log}")
        text = log.read_text("utf8", errors="replace")
        marks = [l for l in text.splitlines() if l.startswith("TRADE_")]
        results.append(dict(step=step, exit=proc.returncode, events=marks))
        print(step, marks, flush=True)
    for name in ["failure", "repeat", "compete", "restart"]:
        db = sqlite3.connect((root / (name + ".sqlite")).as_uri() + "?mode=ro", uri=True)
        try:
            if (db.execute("PRAGMA integrity_check").fetchall() != [("ok",)]
                    or db.execute("PRAGMA foreign_key_check").fetchall()
                    or db.execute("SELECT count(*) FROM receipt WHERE result='PAID'").fetchone()[0] != 1):
                raise ValueError("账目检查不符 " + name)
        finally:
            db.close()
    data = dict(program=hashlib.sha256(jar.read_bytes()).hexdigest(), checks=results, verifiedFiles=4)
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("TRADE_TEST_OK")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args().candidate)
