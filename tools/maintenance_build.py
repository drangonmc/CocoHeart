"""独立打包维护组件，第三方插件与配置不进入程序。"""
from pathlib import Path
import hashlib
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import reference


def build(cp, root):
    src = reference.ROOT / "extensions/maintenance/src/main"
    classes = root / "maintenance-classes"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", cp, "-d", classes,
                    *sorted((src / "java").rglob("*.java"))], check=True)
    jar = root / "CocoHeartMaintenance-1.0.0.jar"
    with ZipFile(jar, "x") as out:
        for item in sorted(classes.rglob("*.class")):
            out.writestr(ZipInfo(item.relative_to(classes).as_posix()), item.read_bytes())
        out.writestr(ZipInfo("plugin.yml"), (src / "resources/plugin.yml").read_bytes())
        out.writestr(ZipInfo("LICENSE"), (reference.ROOT / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
    return jar


if __name__ == "__main__":
    folder = Path(tempfile.mkdtemp(prefix="maintenance-build-", dir=reference.WORK))
    jar = build(reference.classpath(), folder)
    print(jar)
    print(hashlib.sha256(jar.read_bytes()).hexdigest())
