"""从已核对的 CocoHeart 发行构建生成独立的开发者套件，不从开服目录收集文件。"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import posixpath
import re
import subprocess
import sys
import tempfile
from zipfile import ZipFile

import candidate
import first_day_package
import reference

EXAMPLE = "examples/region-hello"
SAMPLE_FILES = (".gitignore", "README.md", "build.py", "build.gradle.kts", "settings.gradle.kts",
                "src/main/java/cn/hotcoco/cocoheart/example/RegionHello.java", "src/main/resources/plugin.yml")


def api_index(jar):
    with ZipFile(jar) as outer:
        rows = [line.split("\t") for line in outer.read("META-INF/libraries.list").decode("utf8").splitlines()]
        row, = [r for r in rows if r[1].startswith("dev.folia:folia-api:")]
        data = outer.read("META-INF/libraries/" + row[2])
    if hashlib.sha256(data).hexdigest() != row[0]:
        raise ValueError("内置 Folia API 与清单不符")
    with ZipFile(io.BytesIO(data)) as api:
        names = sorted(name for name in api.namelist() if name.endswith(".class"))
        if len(set(names)) != len(names) or "org/bukkit/Bukkit.class" not in names:
            raise ValueError("插件 API 缺少入口或存在重复类")
        return ("class_file\tsha256\n" + "".join(
            name + "\t" + hashlib.sha256(api.read(name)).hexdigest() + "\n" for name in names
        )).encode("utf8")


def link_sources(name, data, files, revision):
    if not re.fullmatch("[a-f0-9]{64}", revision):
        raise ValueError("请提供发行记录中核对过的完整源码提交号")
    # 包里没有完整仓库。随包文档之间仍用离线链接，其余链接固定到发行构建源码。
    def destination(match):
        url = match[1]
        if url.startswith(("https://", "http://", "#")):
            return match[0]
        relative, _, anchor = url.partition("#")
        # server/NOTICE.md 的原始相对路径以项目根目录为准。
        source = "NOTICE.md" if name == "server/NOTICE.md" else name
        path = posixpath.normpath(posixpath.join(posixpath.dirname(source), relative))
        if posixpath.normpath(posixpath.join(posixpath.dirname(name), relative)) in files:
            return match[0]
        mode = "tree" if path == "patches" else "blob"
        base = "https://github.com/drangonmc/CocoHeart/" + mode + "/" + revision + "/"
        return "](" + base + path + ("#" + anchor if anchor else "") + ")"
    return re.sub(r"\]\(([^)]+)\)", destination, data.decode("utf8")).encode("utf8")


def assemble(folder, target):
    jar, data = candidate.verified_jar(folder)
    if data.get("release") != "1.0.0" or data.get("build") != 1:
        raise ValueError("仅接收 1.0.0 构建 1，不能用开发包代替")
    root = reference.ROOT
    package = first_day_package.files(folder)
    package["server.properties"] = package["server.properties"].replace(
        b"CocoHeart 26.3 - First Day", b"CocoHeart 1.0.0 - Local plugin test")
    info = json.loads(package["build.json"])
    info.update(productVersion=data["release"], build=data["build"], testOnly=True,
                scope="Local plugin sandbox. No production approval.")
    package["build.json"] = (json.dumps(info, indent=2) + "\n").encode("utf8")
    package.pop("SHA256SUMS")
    files = {"server/" + name: content for name, content in package.items()}
    for relative in SAMPLE_FILES:
        path = f"{EXAMPLE}/{relative}"
        files[path] = (root / path).read_bytes()
    with tempfile.TemporaryDirectory(prefix="example-") as temp:
        sample = Path(temp).resolve() / "RegionHello-1.0.0.jar"
        subprocess.run([sys.executable, "-B", "-X", "utf8", root / EXAMPLE / "build.py", jar, "--output", sample],
                       cwd=temp, check=True, timeout=90)
        files["artifacts/" + sample.name] = sample.read_bytes()
    files["api/classes.tsv"] = api_index(jar)
    for source in ("LICENSE", "NOTICE.md", "patches/PATCHES-LICENSE", "baseline.json",
                   "docs/release-build.md", "docs/evidence/release-1.0.0.json",
                   "docs/evidence/developer-1.0.0.json", "docs/developer-1.0.0.md"):
        files[source] = (root / source).read_bytes()
    files["README.md"] = (root / "docs/kit-readme.md").read_bytes()
    # 复测记录只与对应发行程序一起分发，换平台产生别的指纹后要按实际情况重验。
    record = json.loads(files["docs/evidence/developer-1.0.0.json"])
    if (record["program"] != data["sha256"] or record["server"] != data["serverSha256"]
            or record["plugin"] != hashlib.sha256(files["artifacts/" + sample.name]).hexdigest()
            or record["apiIndex"] != hashlib.sha256(files["api/classes.tsv"]).hexdigest()
            or record["apiClasses"] != len(files["api/classes.tsv"].splitlines()) - 1):
        raise ValueError("套件实物与本轮记录不一致，请重做接口、示例和游戏验证")
    for name in ("NOTICE.md", "server/NOTICE.md", "docs/release-build.md"):
        files[name] = link_sources(name, files[name], files, record["sourceRevision"])
    files["server/SHA256SUMS"] = first_day_package.hashes(
        {name.removeprefix("server/"): entry for name, entry in files.items() if name.startswith("server/")})
    files["SHA256SUMS"] = first_day_package.hashes(files)
    return first_day_package.write_zip(target, "CocoHeart-1.0.0", files)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True, help="全新开发包文件名")
    args = parser.parse_args()
    print(assemble(args.candidate, args.output), args.output.name)
