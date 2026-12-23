"""核对自检的退出状态和运行目录，始终只在新隔离目录执行。"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

import candidate
import reference


def tree(home):
    result = {}
    for file in sorted(home.rglob("*")):
        key = file.relative_to(home).as_posix()
        digest = None
        if file.is_file():
            with file.open("rb") as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
        result[key] = digest, file.stat().st_mtime_ns
    return result


def run(folder):
    jar, data = candidate.verified_jar(folder)
    root = Path(tempfile.mkdtemp(prefix="preflight-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "自检 ! space"
    home.mkdir()
    cases = {}

    def check(name, rc, messages, *args):
        before = tree(home)
        call = subprocess.run(["java", "-Dstdout.encoding=UTF-8", *args, "-jar", jar, "--check", "--nogui"],
                              cwd=home, encoding="utf8", capture_output=True, timeout=30)
        if (call.returncode != rc or tree(home) != before or "Downloading " in call.stdout
                or any(msg not in call.stdout for msg in messages)):
            raise AssertionError((name, call.returncode, call.stdout[-600:], call.stderr[-300:]))
        cases[name] = call.returncode

    offline = "-Dcocoheart.offline=true"

    # 启动脚本常常附加 --nogui。查看版本的操作永远不应走进开服和下载分支。
    for name, flags in (("version", ["--version"]),
                        ("versionFirst", ["--version", "--nogui"]),
                        ("versionLast", ["--nogui", "--version"]),
                        ("versionCheck", ["--version", "--check"]),
                        ("versionDiagnostic", ["--diagnose", "--version"])):
        before = tree(home)
        call = subprocess.run(["java", offline, "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                               "-jar", jar, *flags], cwd=home, encoding="utf8", capture_output=True, timeout=30)
        mixed = len(flags) != 1
        output = call.stdout + call.stderr
        if (call.returncode != (2 if mixed else 0) or tree(home) != before
                or ("用法" if mixed else "Minecraft " + reference.VERSION) not in output
                or "Downloading " in output or "Offline startup requires" in output):
            raise AssertionError((name, call.returncode, output[-300:]))
        cases[name] = call.returncode

    check("unsafePath", 1, ["工作目录包含英文感叹号"])
    before = tree(home)
    blocked = subprocess.run(["java", "-Dpaperclip.patchonly=true", "-jar", jar], cwd=home,
                             capture_output=True, timeout=20)
    if blocked.returncode != 1 or tree(home) != before or b"Downloading " in blocked.stdout:
        raise AssertionError("异常路径触发了下载")
    home = root / "自检 space"
    home.mkdir()
    check("empty", 2, ["缺失 105", "还需准备官方缓存"])
    check("offline", 2, ["离线启动条件不足"], offline)
    cache = home / "cache" / reference.VANILLA.name
    cache.parent.mkdir()
    cache.write_bytes(b"bad")
    check("badCache", 2, ["校验不符", "离线启动条件不足"], offline)
    reference.check_file(reference.VANILLA, reference.BASE["mojang"]["serverSha256"])
    shutil.copyfile(reference.VANILLA, cache)
    check("cacheOnly", 0, ["缓存完整", "缺失 105"], offline)
    subprocess.run(["java", offline, "-Dpaperclip.patchonly=true", "-jar", jar], cwd=home, check=True, timeout=90)
    cache.unlink()
    check("expandedOnly", 0, ["展开文件完整", "正常 105"], offline)
    cache.write_bytes(b"bad")
    check("badCacheWithExpanded", 2, ["已有缓存异常"], offline)
    cache.unlink()
    first, second, *_ = (home / "libraries").rglob("*.jar")
    first.write_bytes(b"bad")
    second.unlink()
    check("badLibrary", 2, ["正常 103", "缺失 1", "异常 1"], offline)
    shutil.copyfile(reference.VANILLA, cache)
    check("rebuildable", 0, ["缓存完整", "异常 1"], offline)
    check("differentRepo", 2, ["离线启动条件不足"], offline, "-DbundlerRepoDir=other")
    (root / "report.json").write_text(json.dumps(dict(program=data["sha256"], cases=cases), indent=2), "utf8")
    print("PREFLIGHT_OK", cases)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args().candidate)
