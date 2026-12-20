"""使用产品 JAR 内的公开接口，离线编译可直接安装的 RegionHello 示例。"""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
API = {"dev.folia:folia-api", "net.kyori:adventure-api", "net.kyori:adventure-key",
       "net.md-5:bungeecord-chat"}


def libraries(server, folder):
    paths = {}
    with ZipFile(server) as jar:
        for row in jar.read("META-INF/libraries.list").decode("utf8").splitlines():
            digest, coordinate, relative = row.split("\t")
            name = coordinate.rsplit(":", 1)[0]
            if name not in API:
                continue
            if name in paths:
                raise ValueError("重复的 API 坐标 " + name)
            data = jar.read("META-INF/libraries/" + relative)
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError("接口文件与内置清单不符 " + name)
            path = folder / (name.split(":")[1] + ".jar")
            path.write_bytes(data)
            paths[name] = path
    if paths.keys() != API:
        raise ValueError("缺少接口文件 " + str(sorted(API - paths.keys())))
    return [paths[name] for name in sorted(paths)]


def export_api(server, output):
    with tempfile.TemporaryDirectory(prefix="regionhello-") as working:
        checked = libraries(server, Path(working))
        output.mkdir()
        for source in checked:
            with source.open("rb") as src, (output / source.name).open("xb") as dest:
                shutil.copyfileobj(src, dest)
    print("API_EXPORT_OK", len(checked))


def build(server, output):
    with tempfile.TemporaryDirectory(prefix="regionhello-") as working:
        folder = Path(working)
        cp = os.pathsep.join(map(str, libraries(server, folder)))
        classes = folder / "classes"
        sources = sorted((ROOT / "src/main/java").rglob("*.java"))
        subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "UTF-8",
                        "-cp", cp, "-d", classes, *sources], check=True)
        with ZipFile(output, "x") as jar:
            jar.writestr(ZipInfo("plugin.yml"), (ROOT / "src/main/resources/plugin.yml").read_bytes())
            for path in sorted(classes.rglob("*.class")):
                jar.writestr(ZipInfo(path.relative_to(classes).as_posix()), path.read_bytes())
    print("REGION_HELLO_OK", hashlib.sha256(output.read_bytes()).hexdigest(), output.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("server", type=Path, help="CocoHeart 1.0.0 核心 JAR")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--output", type=Path, help="新文件路径，不覆盖旧包")
    mode.add_argument("--export-api", type=Path, help="仅把示例所需的四份编译依赖导出到全新目录")
    args = parser.parse_args()
    if args.export_api:
        export_api(args.server, args.export_api)
    else:
        build(args.server, args.output or Path("RegionHello-1.0.0.jar"))
