"""打包独立的回执试用组件。初始化只允许创建新文件。"""
import argparse
import hashlib
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import receipt_setup
import reference

MAIN = reference.ROOT / "extensions/receipts/src/main"
PACKAGE = Path("cn/hotcoco/cocoheart/data")


def initialize(folder):
    return receipt_setup.initialize(folder, MAIN / "resources/schema.sql")


def build(cp, root):
    src = MAIN / "java" / PACKAGE
    classes = root / "receipt-classes"
    api = root / "CocoHeartReceipts-api-0.1.0.jar"
    provider = root / "CocoHeartReceipts-0.1.0.jar"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp,
                    "-d", classes, *sorted(src.glob("*.java"))], check=True)
    with ZipFile(api, "x") as interface, ZipFile(provider, "x") as plugin:
        for file in sorted(classes.rglob("*.class")):
            entry = file.relative_to(classes).as_posix()
            plugin.writestr(ZipInfo(entry), file.read_bytes())
            if file.name.startswith("ReceiptService"):
                interface.writestr(ZipInfo(entry), file.read_bytes())
        for file in ("plugin.yml", "config.yml"):
            plugin.writestr(ZipInfo(file), (MAIN / "resources" / file).read_bytes())
        for archive in (interface, plugin):
            archive.writestr(ZipInfo("LICENSE"), (reference.ROOT / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
    return api, provider


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--init", type=Path, help="明确指定新建的试验目录，已有文件将拒绝操作")
    args = parser.parse_args()
    if args.init:
        print(initialize(args.init))
    else:
        work = Path(tempfile.mkdtemp(prefix="receipt-build-", dir=reference.WORK))
        for jar in build(reference.classpath(), work):
            print(jar, hashlib.sha256(jar.read_bytes()).hexdigest())
