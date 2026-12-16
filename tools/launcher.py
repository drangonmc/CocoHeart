"""打包独立启动入口，保留 Paperclip 的文件和库清单。"""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

import reference

ROOT = reference.ROOT / "launcher/src/main/java"
PACKAGE = "cn/hotcoco/cocoheart/launch/"


def inputs():
    return {p.relative_to(ROOT).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(ROOT.rglob("*.java"))}


def add(jar, output):
    sources = inputs()
    folder = Path(tempfile.mkdtemp(prefix="launcher-", dir=reference.WORK))
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "UTF-8", "-classpath", jar,
                    "-d", folder, *(ROOT / path for path in sources)], check=True)
    with ZipFile(jar) as original, ZipFile(output, "x") as assembled:
        required = {"META-INF/download-context", "io/papermc/paperclip/Main.class", "META-INF/MANIFEST.MF"}
        if not required.issubset(original.namelist()):
            raise ValueError("Paperclip 入口发生变化")
        for item in original.infolist():
            if item.filename.startswith(PACKAGE) or item.filename == "cocoheart-version.txt":
                raise ValueError("不能重复添加启动入口")
            if item.filename == "META-INF/MANIFEST.MF":
                data = original.read(item)
                old = b"Main-Class: io.papermc.paperclip.Main"
                if data.count(old) != 1:
                    raise ValueError("上游启动名称发生变化")
                assembled.writestr(item, data.replace(old, b"Main-Class: cn.hotcoco.cocoheart.launch.Launcher"))
            else:
                with original.open(item) as src, assembled.open(item, "w") as dest:
                    shutil.copyfileobj(src, dest)
        assembled.writestr(ZipInfo("cocoheart-version.txt"), reference.VERSION)
        for p in sorted(folder.rglob("*.class")):
            name = p.relative_to(folder).as_posix()
            assembled.writestr(ZipInfo(name), p.read_bytes(), compress_type=ZIP_DEFLATED)
    return sources


def test(jar, home):
    classes = Path(tempfile.mkdtemp(prefix="boot-check-", dir=home))
    check = reference.ROOT / "verification/launcher/LaunchCheck.java"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "UTF-8", "-classpath", jar,
                    "-d", classes, check], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join([str(classes), str(jar)]),
                    "cn.hotcoco.cocoheart.launch.LaunchCheck", classes], check=True, timeout=45)
