"""准备可重复测试的官方 Folia。仅使用 baseline.json 锁定的输入。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
WORK = ROOT / ".work"
BASE = json.loads((ROOT / "baseline.json").read_text(encoding="utf-8"))
VERSION = BASE["minecraft"]
FOLIA = BASE["folia"]
SERVER = WORK / "downloads" / f"folia-{VERSION}-{FOLIA['build']}.jar"
VANILLA = SERVER.with_name(f"mojang_{VERSION}.jar")
SOURCES = ROOT / "verification" / f"folia-{VERSION}" / "src/main"
CLASSES = WORK / "verification" / "classes"


def version_manifest(path, index=None):
    """只接纳逐份核实过的正式清单，不能把新版索引和旧版清单交叉使用。"""
    locked = BASE["mojang"]
    allowed = {locked["manifestSha1"]: locked["manifestSha256"], **locked["manifestUpdates"]}
    raw = path.read_bytes()
    sha1 = hashlib.sha1(raw).hexdigest()
    if allowed.get(sha1) != hashlib.sha256(raw).hexdigest():
        raise ValueError("未核实的游戏版本清单")
    entry = json.loads(raw)
    if entry["id"] != VERSION or entry["downloads"]["server"]["sha1"] != locked["serverSha1"]:
        raise ValueError("服务端与锁定版本不符")
    if index is not None:
        versions = json.loads(index.read_text("utf8"))["versions"]
        if [v["sha1"] for v in versions if v["id"] == VERSION] != [sha1]:
            raise ValueError("版本索引与清单不配套")
    return entry


def check_file(path, expected):
    with path.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if actual != expected:
        raise ValueError(f"文件与锁定版本不同，停止使用 {path} ({actual})")


def download(url, target, digest):
    if not target.exists():
        target.parent.mkdir(exist_ok=True, parents=True)
        partial = target.with_suffix(".partial")
        agent = "CocoHeart-Research/0.1 (https://github.com/drangonmc/CocoHeart)"
        request = urllib.request.Request(url, headers={"User-Agent": agent})
        with urllib.request.urlopen(request, timeout=120) as response, partial.open("wb") as output:
            shutil.copyfileobj(response, output)
        check_file(partial, digest)
        partial.replace(target)
    check_file(target, digest)


def download_reference():
    digest = FOLIA["sha256"]
    download(f"https://fill-data.papermc.io/v1/objects/{digest}/{SERVER.name}", SERVER, digest)
    mojang = BASE["mojang"]
    download(f"https://piston-data.mojang.com/v1/objects/{mojang['serverSha1']}/server.jar",
             VANILLA, mojang["serverSha256"])


def check_inputs():
    check_file(SERVER, FOLIA["sha256"])
    check_file(VANILLA, BASE["mojang"]["serverSha256"])
    for jar in (SERVER, VANILLA):
        with ZipFile(jar) as archive:
            version = json.loads(archive.read("version.json"))
        for key, expected in {
            "id": VERSION, "java_version": BASE["java"],
            "world_version": BASE["mojang"]["worldVersion"],
            "protocol_version": BASE["mojang"]["protocolVersion"],
        }.items():
            if version[key] != expected:
                raise ValueError(f"{jar.name} 的 {key} 与开发基线不符")


def classpath():
    check_inputs()
    return unpack_classpath(SERVER, WORK / "official", FOLIA["serverSha256"], f"Folia {VERSION} #{FOLIA['build']}")


def unpack_classpath(launcher, home, expected_server, label):
    # 只还原游戏文件，不开服。逐一验证实际参与编译和运行的文件。
    cache = home / "cache" / VANILLA.name
    cache.parent.mkdir(parents=True, exist_ok=True)
    if not cache.exists():
        shutil.copyfile(VANILLA, cache)
    check_file(cache, BASE["mojang"]["serverSha256"])
    subprocess.run(["java", "-Dpaperclip.patchonly=true", "-jar", launcher],
                   cwd=home, check=True, timeout=180)
    with ZipFile(launcher) as archive:
        checksum, version, name = archive.read("META-INF/versions.list").decode().strip().split("\t")
        entries = archive.read("META-INF/libraries.list").decode().splitlines()
    if version != VERSION or checksum != expected_server:
        raise ValueError("服务端版本或内部文件指纹不符")
    server = home / "versions" / name
    check_file(server, expected_server)
    paths = [server]
    for row in entries:
        expected, _, name = row.split("\t")
        library = home / "libraries" / name
        check_file(library, expected)
        paths.append(library)
    print(f"{label} verified with {len(entries)} libraries", flush=True)
    return os.pathsep.join(map(str, paths))


def compile_checks():
    jars = classpath()
    CLASSES.mkdir(parents=True, exist_ok=True)
    subprocess.run(["javac", "--release", str(BASE["java"]), "-encoding", "UTF-8",
                    "-proc:none", "-d", CLASSES, "-cp", jars,
                    *sorted((SOURCES / "java").rglob("*.java"))], check=True)
    return os.pathsep.join([str(CLASSES), jars])


def tick_check():
    main = BASE["package"] + ".verify.TickOrderCheck"
    result = subprocess.run(["java", "-cp", compile_checks(), main], cwd=WORK / "verification")
    return result.returncode


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["download", "check", "order"])
    action = parser.parse_args().action
    if action == "download":
        download_reference()
    if action == "order":
        raise SystemExit(tick_check())
    compile_checks()
