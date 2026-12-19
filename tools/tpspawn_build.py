"""从指定作者源码构建 TP Spawn 独立测试副本。永远不写入服务器目录。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import reference

COMMIT = "ac4d86638b8adaebadb2f54e29fb08c3a6132b06"
VERSION = "1.3.1-CocoHeart.1"
CONFIRMED = "1.3.1-CocoHeart.2"
PACKAGE = "me/honeyberries/tpSpawn"
ANNOTATIONS = "ebc7aec252ed0c7d2d04c039d7f00e69f7b86b1f493c741d67b3ef31b986b054"
NOTICE = ("TP Spawn by HoneyBerries, GPL-3.0-only. Independent CocoHeart test build, 2026-12-17.\n"
          "Changed SpawnCommand to use a concurrent cooldown map. Changed the version in plugin.yml.\n"
          f"Original source: https://github.com/HoneyBerries/TPSpawn/tree/{COMMIT}\n")
SOURCES = {
    "Scheduler": "ee1d06d3ae3f2cfb9dbc7de84eca578de051da88565772ba5a7a8e8cb61cd734",
    "SpawnCommand": "3a0eb698813f6c87842709cec53cfe498cca0405b59f57fedaac471d187705ce",
    "Task": "fb77d05c2fe7a359c030c4e41f17131ded0b01867751ef1699801822298cfc13",
    "TPSpawn": "bd11062d6d62ae50b16f59b988c535c351b9542b00f2cf9b624e57deff0c9cad",
    "TPSpawnCommand": "d5c45fc7e7187bb98047a0586800470fd8b412b56207dabe3446b914843efdd9",
    "TPSpawnSettings": "6bb9f1277eb67763cf5b9cc79c93c1d0a0f7531431cabb6d19a4bdb272029e49",
}


def verified(path, expected):
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f"输入文件不符 {path.name}")
    return data


def confirm_teleport(data):
    """保留上游权限、原冷却判定和世界选择。只对核过指纹的作者源码运行。"""
    body = data.decode("utf8").replace("\r\n", "\n")
    start = body.index("        // Check cooldowns")
    sound = body.index("        // Play the sound once", start)
    end = body.index("\n    }", sound)
    selection = "".join(("    " + line if line.strip() else "\n") for line in body[start:sound].splitlines(True))
    dispatch = """        if (!pending.add(playerUUID)) {
            player.sendMessage(Component.text("A teleport request is still pending.", NamedTextColor.RED));
            return true;
        }
        boolean handedOff = false;
        try {
""" + selection + """            var target = world.getSpawnLocation();
            player.teleportAsync(target).whenComplete((success, failure) ->
                    confirmSpawn(player, playerUUID, target, currentTime, success, failure));
            handedOff = true;
            return true;
        } finally {
            if (!handedOff) pending.remove(playerUUID);
        }"""
    helpers = (reference.ROOT / "verification/spawn/ConfirmedSpawn.java.inc").read_text("utf8")
    body = body[:start] + dispatch + body[end:]
    return (body[:body.rindex("}")] + "\n" + helpers + "}\n").encode("utf8")


def build(source, original, annotations, *, confirmed=False):
    version = CONFIRMED if confirmed else VERSION
    notice = NOTICE
    if confirmed:
        notice += ("Additional independent change, 2026-12-20. Respect cancelled spawn teleports, check the "
                   "destination before reporting it, and commit cooldowns only after success.\n")
    catalog = json.loads((reference.ROOT / "verification/publisher-plugins.json").read_text("utf8"))
    release = next(x for x in catalog if x["slug"] == "tp-spawn")
    verified(original, release["sha256"])
    verified(annotations, ANNOTATIONS)
    reference.check_inputs()
    classpath = reference.classpath() + os.pathsep + str(annotations.resolve())
    root = Path(tempfile.mkdtemp(prefix="tpspawn-", dir=reference.WORK))
    tree = root / "source"
    package = tree / "src/main/java" / PACKAGE
    package.mkdir(parents=True)
    for name, digest in SOURCES.items():
        path = package / (name + ".java")
        path.write_bytes(verified(source / path.relative_to(tree), digest))
    license_text = verified(source / "LICENSE", "3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986")
    (tree / "LICENSE").write_bytes(license_text)
    (tree / "CHANGES.txt").write_bytes(notice.encode())

    def compile_classes(target):
        subprocess.run(["javac", "--release", "25", "-g", "-proc:none", "-encoding", "UTF-8",
                        "-cp", classpath, "-d", target, *sorted(package.glob("*.java"))], check=True)
        return {f.relative_to(target).as_posix(): f.read_bytes() for f in target.rglob("*.class")}

    baseline = compile_classes(root / "baseline")
    with ZipFile(original) as archive:
        if baseline != {n: archive.read(n) for n in archive.namelist() if n.endswith(".class")}:
            raise ValueError("未修改源码编译后的类与原包不一致")
        config = archive.read("config.yml")
        descriptor = archive.read("plugin.yml")
    command = package / "SpawnCommand.java"
    old = b"cooldowns = new HashMap<>();"
    new = b"cooldowns = new java.util.concurrent.ConcurrentHashMap<>();"
    contents = command.read_bytes()
    if contents.count(old) != 1 or descriptor.count(b"version: '1.3.1'") != 1:
        raise ValueError("没有找到唯一的修改位置")
    updated = contents.replace(old, new)
    command.write_bytes(confirm_teleport(updated) if confirmed else updated + b"\n// CocoHeart 2026-12-17: concurrent cooldown map.\n")
    fixed = compile_classes(root / "fixed")
    if fixed.keys() != baseline.keys() or {k for k in fixed if fixed[k] != baseline[k]} != {PACKAGE + "/SpawnCommand.class"}:
        raise ValueError("改动范围超出回城命令")
    resources = tree / "src/main/resources"
    resources.mkdir()
    descriptor = descriptor.replace(b"version: '1.3.1'", f"version: '{version}'".encode())
    (resources / "plugin.yml").write_bytes(descriptor)
    (resources / "config.yml").write_bytes(config)
    jar = root / f"TPSpawn-{version}.jar"
    with ZipFile(jar, "x") as output:
        for name, data in sorted({**fixed, "config.yml": config, "plugin.yml": descriptor,
                                  "LICENSE": license_text, "CHANGES.txt": notice.encode()}.items()):
            output.writestr(ZipInfo(name), data)
    print(jar, hashlib.sha256(jar.read_bytes()).hexdigest(), flush=True)
    return jar


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--original", type=Path, required=True)
    parser.add_argument("--annotations", type=Path, required=True)
    parser.add_argument("--confirmed", action="store_true", help="额外修复取消回城后的提示和冷却")
    args = parser.parse_args()
    build(args.source, args.original, args.annotations, confirmed=args.confirmed)
