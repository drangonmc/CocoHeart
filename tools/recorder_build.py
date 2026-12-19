"""独立编译隔离服长跑记录器，仅用于锁定的 Folia 26.3。"""
from pathlib import Path
import hashlib
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import reference


def build(cp, folder):
    src = reference.ROOT / "extensions/recorder/src/main"
    out = folder / "recorder-classes"
    out.mkdir()
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", cp, "-d", out,
                    *sorted((src / "java").rglob("*.java"))], check=True)
    jar = folder / "CocoHeartRecorder-1.0.0.jar"
    with ZipFile(jar, "x") as bundle:
        for item in sorted(out.rglob("*.class")):
            bundle.writestr(ZipInfo(item.relative_to(out).as_posix()), item.read_bytes())
        for name in ["plugin.yml"]:
            bundle.writestr(ZipInfo(name), (src / "resources" / name).read_bytes().replace(b"\r\n", b"\n"))
        bundle.writestr(ZipInfo("LICENSE"), (reference.ROOT / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
    return jar


if __name__ == "__main__":
    folder = Path(tempfile.mkdtemp(prefix="recorder-build-", dir=reference.WORK))
    print(folder, flush=True)
    jar = build(reference.classpath(), folder)
    print(jar)
    print("RECORDER_BUILD", hashlib.sha256(jar.read_bytes()).hexdigest())
