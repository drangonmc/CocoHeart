"""从已核验的候选输出只供编译用的交易类，并用官方基线和它编译试验插件。"""
import argparse
import hashlib
from pathlib import Path
import os
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import candidate
import reference


def run(folder):
    jar, data = candidate.verified_jar(folder)
    root = Path(tempfile.mkdtemp(prefix="trade-api-", dir=reference.WORK))
    reference.unpack_classpath(jar, root / "runtime", data["serverSha256"], "CocoHeart")
    inner, = (root / "runtime/versions").glob("*/*.jar")
    name = f"CocoHeart-trade-{reference.VERSION}-compile.jar"
    path = root / name
    with ZipFile(inner) as server, ZipFile(path, "x") as api:
        classes = sorted(k for k in server.namelist() if k.startswith("cn/hotcoco/cocoheart/trade/") and k.endswith(".class"))
        for base in ["TradeBook", "TradeMailbox"]:
            if "cn/hotcoco/cocoheart/trade/" + base + ".class" not in classes:
                raise ValueError(f"缺少交易类 {base}")
        for key in classes:
            api.writestr(ZipInfo(key), server.read(key))
        api.writestr(ZipInfo("LICENSE"), (reference.ROOT / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
        api.writestr(ZipInfo("README.txt"), "Compile only. Do not bundle or install as a plugin.\n")
    cp = str(path) + os.pathsep + reference.classpath()
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8",
                    "-cp", cp, "-d", root / "verify", reference.ROOT / "verification/commerce/TradeTrial.java"], check=True)
    print(path)
    print("TRADE_API_OK", len(classes), hashlib.sha256(path.read_bytes()).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args().candidate)
