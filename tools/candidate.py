"""在独立目录组装开发版，保留干净的 Folia 源码及其构建产物。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

import reference
import launcher
import patch_review
import upstream

PATCHES = reference.ROOT / "patches" / reference.VERSION
MC = Path("folia-server/src/minecraft")


def stage_source(target):
    upstream.verify()
    origin = upstream.FOLDER
    subprocess.run(["git", "clone", "-c", "core.autocrlf=false", "--local", "--no-hardlinks",
                    "--quiet", "--no-checkout", origin, target], check=True)
    subprocess.run(["git", "checkout", "--quiet", "--detach", reference.FOLIA["commit"]],
                   cwd=target, check=True)
    # 导出上游已准备好的六份源码，既不复制临时仓库，也不把本地改动夹带进来。
    for name in ("paper-api", "paper-server", "paper-checkstyle", ".checkstyle",
                 MC / "java", MC / "resources"):
        source = origin / name
        # 此处在已展开的各个仓库里执行，不能沿用 Windows 用户级换行设置。
        git = ["git", "-C", source, "-c", "core.autocrlf=false"]
        if (not (source / ".git").exists()
                or subprocess.check_output([*git, "status", "--porcelain"])):
            raise ValueError(f"缺少干净的生成目录 {name}，请先完整构建上游")
        subprocess.run([*git, "checkout-index", "--all", "--prefix=" + (target / name).as_posix() + "/"],
                       check=True)
    for name in ("folia-api", "folia-server", "folia-checkstyle"):
        script = Path(name) / "build.gradle.kts"
        shutil.copyfile(origin / script, target / script)
    cache = Path("folia-server/.gradle/caches/paperweight/data")
    for filename in ("McManifest.json", "McVersion.json"):
        (target / cache).mkdir(parents=True, exist_ok=True)
        shutil.copyfile(origin / cache / filename, target / cache / filename)


def apply_fixes(target):
    patches = patch_review.checked_patches(PATCHES)
    digests = {}
    for patch in patches:
        subprocess.run(["git", "apply", "--whitespace=error", patch], cwd=target, check=True)
        digests[patch.name] = hashlib.sha256(patch.read_bytes()).hexdigest()
    for source, relative in core_sources():
        destination = target / MC / "java" / relative
        if destination.exists():
            raise ValueError(f"自研文件不能覆盖上游源码 {relative}")
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, destination)
        digests[relative.as_posix()] = hashlib.sha256(source.read_bytes()).hexdigest()
    return digests


def core_sources():
    package = Path(*reference.BASE["package"].split("."))
    for project in ("core", f"host/{reference.VERSION}"):
        base = reference.ROOT / project / "src/main/java"
        for source in sorted((base / package).rglob("*.java")):
            yield source, source.relative_to(base)


def verified_jar(folder):
    data = json.loads((folder / "candidate.json").read_text(encoding="utf-8"))
    if data["base"] != reference.FOLIA["commit"] or not data["patches"]:
        raise ValueError("候选来源与测试基线不符")
    patches = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in patch_review.checked_patches(PATCHES)}
    for source, relative in core_sources():
        patches[relative.as_posix()] = hashlib.sha256(source.read_bytes()).hexdigest()
    if patches != data["patches"]:
        raise ValueError("修复内容有变化，请重新构建")
    if data.get("launcher") != launcher.inputs():
        raise ValueError("启动代码有变化，请重新构建")
    jar = folder.resolve() / f"CocoHeart-{reference.VERSION}-dev.jar"
    reference.check_file(jar, data["sha256"])
    return jar, data


def verify_plugin_api(official, assembled):
    """逐个核对锁定 Folia 公开给插件的编译文件。包版本号等构建信息另计。"""
    def entries(home):
        path, = (home / "libraries/dev/folia/folia-api").glob("*/*.jar")
        with ZipFile(path) as archive:
            classes = {}
            for entry in archive.infolist():
                name = entry.filename
                if not name.endswith(".class"):
                    continue
                if name in classes:
                    raise ValueError(f"插件接口类重复 {name}")
                classes[name] = hashlib.sha256(archive.read(entry)).digest()
        if "org/bukkit/Bukkit.class" not in classes or "io/papermc/paper/ServerBuildInfo.class" not in classes:
            raise ValueError("没有找到完整的插件接口包")
        return classes

    expected, current = entries(official), entries(assembled)
    if current != expected:
        changed = sorted(n for n in current.keys() | expected.keys() if current.get(n) != expected.get(n))
        raise ValueError(f"与本版本官方 Folia 的插件接口类不同，请核对 {len(changed)} 项，前五项为 {changed[:5]}")
    print(f"PLUGIN_API_OK identical={len(current)}", flush=True)


def test(folder):
    jar, data = verified_jar(folder)
    reference.compile_checks()
    home = folder.resolve() / "verification"
    jars = reference.unpack_classpath(jar, home, data["serverSha256"], "CocoHeart")
    # 与官方对照共用同一份测试类。运行时只给候选包自身的库，避免混入官方实现。
    verify_plugin_api(reference.WORK / "official", home)
    launcher.test(jar, home)
    cp = os.pathsep.join([str(reference.CLASSES), jars])
    checks = ("TickOrderCheck", "MergeQueueCheck", "ChunkSaveClockCheck",
              "WorldSaveCheck", "ChunkFileCheck", "LevelFileCheck")
    for check in checks:
        subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-cp", cp, reference.BASE["package"] + ".verify." + check],
                       cwd=home, check=True, timeout=60)
    tests = reference.ROOT / "verification/files"
    for source in sorted(tests.rglob("*.java")):
        package = "verify" if source.parent == tests else source.parent.name
        subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none", "-cp", jars,
                        "-d", home, source], check=True)
        subprocess.run(["java", "-cp", os.pathsep.join([str(home), jars]),
                        reference.BASE["package"] + "." + package + "." + source.stem], cwd=home, check=True, timeout=30)


def identify_build(target, patches):
    script = target / "folia-server/build.gradle.kts"
    contents = script.read_text(encoding="utf-8")
    name = '"Brand-Name" to "Folia"'
    brand = '"Brand-Id" to "papermc:folia"'
    if contents.count(name) != 1 or contents.count(brand) != 1:
        raise ValueError("上游版本标记已变化，请核对名称")
    stamp = hashlib.sha256(json.dumps(patches, sort_keys=True).encode()).hexdigest()
    contents = contents.replace(brand, '"Brand-Id" to "hotcoco:cocoheart"')
    contents = contents.replace(name, f'"Brand-Name" to "CocoHeart",\n            "CocoHeart-Patches" to "{stamp}"')
    script.write_text(contents, encoding="utf-8", newline="\n")


def build():
    files = patch_review.checked_patches(PATCHES)
    reference.check_inputs()
    proof = patch_review.verify_application(files)
    print(f"PATCH_APPLY_OK themes={proof['themes']} paths={proof['paths']} orders=2", flush=True)
    root = Path(tempfile.mkdtemp(prefix="candidate-", dir=reference.WORK))
    target = root / "source"
    print(root, flush=True)
    stage_source(target)
    patches = apply_fixes(target)
    for path, expected in proof["applied"].items():
        reference.check_file(target / path, expected)
    identify_build(target, patches)
    upstream.run_gradle(target, [":folia-server:createPaperclipJar"], offline=True)
    jar, = (target / "folia-server/build/libs").glob("folia-paperclip-*.jar")
    output = root / f"CocoHeart-{reference.VERSION}-dev.jar"
    boot = launcher.add(jar, output)
    with ZipFile(output) as archive:
        inner, version, _ = archive.read("META-INF/versions.list").decode().strip().split("\t")
    if version != reference.VERSION or inner == reference.FOLIA["serverSha256"]:
        raise ValueError("生成文件版本不符或混入官方原件")
    manifest = {"file": output.name, "launcher": boot, "sha256": hashlib.sha256(output.read_bytes()).hexdigest(),
                "serverSha256": inner, "base": reference.FOLIA["commit"], "patches": patches}
    (root / "candidate.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(output, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--test", type=Path, help="复测已生成的候选目录")
    args = parser.parse_args()
    if args.test:
        test(args.test)
    else:
        build()
