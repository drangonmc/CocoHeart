"""独立打包地区与个人状态工具，内部版本只支持锁定的 Folia 26.3。"""
from pathlib import Path
import hashlib
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import reference


def build(cp, folder):
    src = reference.ROOT / "extensions/status/src/main"
    out = folder / "status-classes"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", cp, "-d", out,
                    *sorted((src / "java").rglob("*.java"))], check=True)
    jar = folder / "CocoHeartStatus-1.0.0.jar"
    with ZipFile(jar, "x") as bundle:
        for item in sorted(out.rglob("*.class")):
            bundle.writestr(ZipInfo(item.relative_to(out).as_posix()), item.read_bytes())
        for name in ["plugin.yml", "config.yml"]:
            bundle.writestr(ZipInfo(name), (src / "resources" / name).read_bytes().replace(b"\r\n", b"\n"))
        bundle.writestr(ZipInfo("LICENSE"), (reference.ROOT / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
    return jar


if __name__ == "__main__":
    folder = Path(tempfile.mkdtemp(prefix="status-build-", dir=reference.WORK))
    print(folder, flush=True)
    jar = build(reference.classpath(), folder)
    print(jar)
    print("STATUS_BUILD", hashlib.sha256(jar.read_bytes()).hexdigest())
