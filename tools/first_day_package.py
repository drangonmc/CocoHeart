"""只从核对过的候选、仓库脚本和全新配置打包。禁止从运行目录收集文件。"""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

import candidate
import launcher
import reference


FOLDER = "CocoHeart-26.3-First-Day"
SCRIPTS = ("Check-CocoHeart.cmd", "Check-CocoHeart.sh", "Diagnose-CocoHeart.cmd", "Diagnose-CocoHeart.sh",
           "Run-CocoHeart.cmd", "Start-CocoHeart.cmd", "Start-CocoHeart.sh")
SETTINGS = b"""# CocoHeart 26.3 - new local survival world
server-ip=127.0.0.1
server-port=25576
white-list=true
enforce-whitelist=true
online-mode=true
enforce-secure-profile=true
enable-query=false
enable-rcon=false
management-server-enabled=false
gamemode=survival
difficulty=normal
max-players=8
view-distance=8
simulation-distance=6
level-name=cocoheart_first_day
level-type=minecraft:normal
generate-structures=true
spawn-protection=0
sync-chunk-writes=true
motd=CocoHeart 26.3 - First Day
"""


def files(folder):
    root = reference.ROOT
    jar, data = candidate.verified_jar(folder)
    if (reference.VERSION, reference.FOLIA["build"], reference.BASE["java"]) != ("26.3", 31, 25):
        raise ValueError("请先复核新版本的配置、脚本和文档")
    manifest = dict(name="CocoHeart", minecraft=reference.VERSION, java=25, folia=31, base=data["base"],
                    jarSha256=data["sha256"], serverSha256=data["serverSha256"],
                    mojangSha256=reference.BASE["mojang"]["serverSha256"], testOnly=True, targetAccepted=False,
                    includesMinecraftCache=False, includesTrialPlugins=False, scope="New local worlds only.")
    contents = {
        jar.name: jar.read_bytes(),
        "candidate.json": (folder / "candidate.json").read_bytes(),
        "build.json": (json.dumps(manifest, indent=2) + "\n").encode("ascii"),
        "先读我.md": (root / "docs/first-day-start.md").read_bytes(),
        "LICENSE": (root / "LICENSE").read_bytes(),
        "NOTICE.md": (root / "NOTICE.md").read_bytes(),
        "patches/PATCHES-LICENSE": (root / "patches/PATCHES-LICENSE").read_bytes(),
        "checks/restore_check.py": (root / "tools/restore_check.py").read_bytes(),
        "CocoHeart-jvm.args": b"-Xms512M\n-Xmx3072M\n-Dfile.encoding=UTF-8\n",
        "server.properties": SETTINGS,
        "whitelist.json": b"[]\n",
    }
    if hashlib.sha256(contents[jar.name]).hexdigest() != data["sha256"] or json.loads(contents["candidate.json"]) != data:
        raise ValueError("读取期间候选发生变化")
    for name in SCRIPTS:
        contents[name] = launcher.script(name, jar.name)
    contents["SHA256SUMS"] = hashes(contents)
    return contents


def hashes(contents):
    return "".join(hashlib.sha256(contents[n]).hexdigest() + "  " + n + "\n" for n in sorted(contents)).encode("utf8")


def build(folder, target):
    return write_zip(target, FOLDER, files(folder))


def write_zip(target, prefix, contents):
    with ZipFile(target, "x") as out:
        for name, data in sorted(contents.items()):
            info = ZipInfo(f"{prefix}/{name}")
            info.create_system = 3
            info.external_attr = (0o100755 if name.endswith(".sh") else 0o100644) << 16
            out.writestr(info, data, compress_type=ZIP_DEFLATED, compresslevel=6)
    with ZipFile(target) as out:
        if out.namelist() != [f"{prefix}/{n}" for n in sorted(contents)] or any(
                out.read(f"{prefix}/{n}") != body for n, body in contents.items()):
            raise ValueError("成品回读失败")
    with target.open("rb") as archive:
        return hashlib.file_digest(archive, "sha256").hexdigest()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path, help="新 ZIP 路径，已有文件不覆盖")
    args = parser.parse_args()
    print(build(args.candidate, args.output), " ", args.output.name, sep="")
