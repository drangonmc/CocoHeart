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


def archive_entry(name, compression):
    # 只固定容器元数据。原版类、库和补丁字节均原样保留，避免把构建时间当成程序差异。
    entry = ZipInfo(name)
    entry.create_system = 3
    entry.compress_type = compression
    entry.external_attr = (0o40755 << 16 | 0x10) if name.endswith("/") else 0o100644 << 16
    return entry


def copy_paperclip(original, assembled):
    manifest = "META-INF/MANIFEST.MF"
    names = original.namelist()
    if len(set(names)) != len(names):
        raise ValueError("启动包包含重名条目")
    for item in sorted(original.infolist(), key=lambda i: (i.filename != manifest, i.filename)):
        if item.filename.startswith(PACKAGE) or item.filename == "cocoheart-version.txt":
            raise ValueError("不能重复添加启动入口")
        entry = archive_entry(item.filename, item.compress_type)
        if item.filename == manifest:
            data = original.read(item)
            old = b"Main-Class: io.papermc.paperclip.Main"
            if data.count(old) != 1:
                raise ValueError("上游启动名称发生变化")
            assembled.writestr(entry, data.replace(old, b"Main-Class: cn.hotcoco.cocoheart.launch.Launcher"))
        else:
            with original.open(item) as src, assembled.open(entry, "w") as dest:
                shutil.copyfileobj(src, dest)


def add(jar, output):
    sources = inputs()
    folder = Path(tempfile.mkdtemp(prefix="launcher-", dir=reference.WORK))
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "UTF-8", "-classpath", jar,
                    "-d", folder, *(ROOT / path for path in sources)], check=True)
    with ZipFile(jar) as original, ZipFile(output, "x") as assembled:
        required = {"META-INF/download-context", "io/papermc/paperclip/Main.class", "META-INF/MANIFEST.MF"}
        if not required.issubset(original.namelist()):
            raise ValueError("Paperclip 入口发生变化")
        copy_paperclip(original, assembled)
        assembled.writestr(archive_entry("cocoheart-version.txt", 0), reference.VERSION)
        for p in sorted(folder.rglob("*.class")):
            name = p.relative_to(folder).as_posix()
            assembled.writestr(archive_entry(name, ZIP_DEFLATED), p.read_bytes())
    return sources


def test(jar, home):
    classes = Path(tempfile.mkdtemp(prefix="boot-check-", dir=home))
    check = reference.ROOT / "verification/launcher/LaunchCheck.java"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "UTF-8", "-classpath", jar,
                    "-d", classes, check], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join([str(classes), str(jar)]),
                    "cn.hotcoco.cocoheart.launch.LaunchCheck", classes], check=True, timeout=45)
