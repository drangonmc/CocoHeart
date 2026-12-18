"""获取和核对原始 Folia 源码。已存在的目录只核对，不重置、不切换版本。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from zipfile import ZipFile

from reference import BASE, FOLIA, VANILLA, VERSION, WORK, check_file, download

REPOSITORY = "https://github.com/PaperMC/Folia.git"
FOLDER = WORK / "upstream/folia"


def read_properties(path):
    pairs = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.lstrip().startswith("#"):
            key, value = line.split("=", 1)
            pairs[key.strip()] = value.strip()
    return pairs


def checkout():
    if FOLDER.exists():
        raise FileExistsError(f"已有目录，改用 check 核对 {FOLDER}")
    FOLDER.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["git", "-c", "core.autocrlf=false", "clone", "--single-branch",
                    "--branch", f"ver/{VERSION}.x", REPOSITORY, FOLDER], check=True)
    subprocess.run(["git", "checkout", "--detach", FOLIA["commit"]], cwd=FOLDER, check=True)


def verify():
    def git(*args):
        return subprocess.check_output(["git", *args], text=True, cwd=FOLDER).strip()

    if Path(git("rev-parse", "--show-toplevel")).resolve() != FOLDER.resolve():
        raise ValueError("上游必须是独立的本地仓库")
    if git("rev-parse", "HEAD") != FOLIA["commit"] or git("status", "--porcelain"):
        raise ValueError("Folia 源码版本或内容已改变，请另建目录验证")
    values = read_properties(FOLDER / "gradle.properties")
    expected = {"mcVersion": VERSION, "apiVersion": VERSION, "channel": FOLIA["channel"],
                "paperRef": FOLIA["paperCommit"]}
    for key, value in expected.items():
        if values.get(key) != value:
            raise ValueError(f"Folia 的 {key} 与基线不符")
    gradle = BASE["gradle"]
    wrapper = FOLDER / "gradle/wrapper"
    check_file(wrapper / "gradle-wrapper.jar", gradle["wrapperJarSha256"])
    distribution = read_properties(wrapper / "gradle-wrapper.properties")["distributionUrl"]
    if not distribution.endswith(f"/gradle-{gradle['version']}-bin.zip"):
        raise ValueError("上游要求的 Gradle 版本已改变")
    script = (FOLDER / "build.gradle.kts").read_text(encoding="utf-8")
    if f'id("io.papermc.paperweight.patcher") version "{gradle["paperweight"]}"' not in script:
        raise ValueError("上游的构建插件版本不符")
    print(f"Folia {VERSION} #{FOLIA['build']} @ {FOLIA['commit']} / Paper @ {values['paperRef']}", flush=True)


def gradle_launcher():
    # 每次都核对压缩包。直接使用这一版，避免碰到系统安装的其他 Gradle。
    version = BASE["gradle"]["version"]
    filename = f"gradle-{version}-bin.zip"
    archive = WORK / "downloads" / (filename + ".verified")
    download("https://downloads.gradle.org/distributions/" + filename,
             archive, BASE["gradle"]["sha256"])
    home = WORK / "tools" / f"gradle-{version}"
    if not home.exists():
        with ZipFile(archive) as source:
            source.extractall(home.parent)
    launcher = home / "bin" / ("gradle.bat" if os.name == "nt" else "gradle")
    if os.name != "nt":
        launcher.chmod(0o755)
    return launcher


def build():
    run_gradle(FOLDER, ["applyAllPatches", ":folia-server:createPaperclipJar"])


def run_gradle(folder, tasks, *, offline=False):
    # 构建工具仍会向 Mojang 确认文件版本。先放入校验过的同一文件可避免再次完整下载。
    cached_jar = folder / "folia-server/.gradle/caches/paperweight/taskCache/downloadServerJar.jar"
    if VANILLA.is_file() and not cached_jar.exists():
        check_file(VANILLA, BASE["mojang"]["serverSha256"])
        cached_jar.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(VANILLA, cached_jar)
    env = os.environ.copy()
    env["GRADLE_USER_HOME"] = str(WORK / "g")
    env["GIT_AUTHOR_NAME"] = env["GIT_COMMITTER_NAME"] = "CocoHeart Build"
    env["GIT_AUTHOR_EMAIL"] = env["GIT_COMMITTER_EMAIL"] = "build@cocoheart.invalid"
    env["GIT_TERMINAL_PROMPT"] = "0"
    # 只影响本次构建，避免上游的临时仓库在 Windows 自动改写换行。
    count = int(env.get("GIT_CONFIG_COUNT", "0"))
    for key, value in (("core.autocrlf", "false"), ("core.longpaths", "true")):
        env[f"GIT_CONFIG_KEY_{count}"] = key
        env[f"GIT_CONFIG_VALUE_{count}"] = value
        count += 1
    env["GIT_CONFIG_COUNT"] = str(count)
    gradle = gradle_launcher()
    options = []
    if offline:
        # Paperweight 的下载任务会在 Gradle 离线模式下联网。只复用与基线逐项相符的文件。
        meta = cached_jar.parent.parent / "data"
        version = meta / "McVersion.json"
        locked = BASE["mojang"]
        if hashlib.sha1(version.read_bytes()).hexdigest() != locked["manifestSha1"]:
            raise ValueError("离线版本清单与基线不符")
        entry = json.loads(version.read_text("utf8"))
        versions = json.loads((meta / "McManifest.json").read_text("utf8"))["versions"]
        if (entry["id"] != VERSION or entry["downloads"]["server"]["sha1"] != locked["serverSha1"]
                or [v["sha1"] for v in versions if v["id"] == VERSION] != [locked["manifestSha1"]]):
            raise ValueError("离线清单没有对应的锁定版本")
        check_file(cached_jar, locked["serverSha256"])
        options.append("--offline")
        for download_task in ("downloadMcManifest", "downloadMcVersionManifest", "downloadServerJar"):
            options.extend(["-x", ":folia-server:" + download_task])
    for task in tasks:
        subprocess.run([gradle, "--no-daemon", "--console=plain", "--no-configuration-cache",
                        "--max-workers=3", "-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8",
                        *options, task], cwd=folder, env=env, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["checkout", "check", "build"])
    action = parser.parse_args().action
    if action == "checkout":
        checkout()
    verify()
    if action == "build":
        build()
