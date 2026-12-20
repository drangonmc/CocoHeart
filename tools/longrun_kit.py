"""从核实过的候选生成独立长跑包。不打包官方游戏缓存、测试世界或任何账号。"""
import argparse
import hashlib
from pathlib import Path
import shutil
import tempfile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

import candidate
import longrun
import recorder_build
import reference


def shell_entry(tool):
    # Git Bash 可能把 python3 解析到空的商店别名，Linux 则常常只装了 python3。
    # 仅对无副作用的版本检测改用下一个解释器，不能因试验失败而再开一次服。
    return (
        '#!/usr/bin/env sh\nset -eu\ncd "$(dirname "$0")"\n'
        'interpreters="python3 python"\n'
        'if [ -n "${MSYSTEM:-}" ]; then interpreters="python python3"; fi\n'
        'for interpreter in $interpreters; do\n'
        '  if "$interpreter" -I -B -c "import sys; sys.exit(sys.version_info < (3, 11))" 2>/dev/null; then\n'
        '    exec "$interpreter" -X utf8 -B ' + tool + ' "$@"\n'
        '  fi\n'
        'done\n'
        'echo "Python 3.11+ required (python3 or python)." >&2\nexit 3\n'
    )


def assemble(folder, source, recorder, *, manual=True, introduction=""):
    server, manifest = candidate.verified_jar(source)
    if server.name != longrun.CORE:
        raise ValueError("此历史长跑包只支持开发版，不可将发行版改名混用")
    folder.mkdir()
    shutil.copyfile(server, folder / longrun.CORE)
    shutil.copyfile(recorder, folder / longrun.PLUGIN)
    longrun.create_json(folder / "kit.json", dict(format=1, program=manifest["sha256"], server=manifest["serverSha256"],
                                                recorder=longrun.digest(recorder)))
    for name in ("longrun.py", "longrun_report.py", "longrun_view.py", "longrun_view.html"):
        shutil.copyfile(reference.ROOT / "tools" / name, folder / name)
    for name, tool in (("Longrun", "longrun.py"), ("Report-Longrun", "longrun_report.py")):
        (folder / (name + ".sh")).write_text(shell_entry(tool), encoding="ascii", newline="\n")
        (folder / (name + ".cmd")).write_text(
            '@echo off\nsetlocal\ncd /d "%~dp0" || exit /b 1\npython -X utf8 -B ' + tool +
            ' %*\nexit /b %ERRORLEVEL%\n', encoding="ascii", newline="\r\n")
    if manual:
        text = (reference.ROOT / "docs/longrun.md").read_bytes()
        (folder / "README.md").write_bytes(introduction.encode("utf8") + text)
        shutil.copyfile(reference.ROOT / "LICENSE", folder / "LICENSE")
    hashes = "".join(f"{longrun.digest(p)}  {p.name}\n" for p in sorted(folder.iterdir()))
    (folder / "SHA256SUMS").write_text(hashes, encoding="ascii", newline="\n")
    longrun.check_files(folder)


def bundle(folder, dest):
    with ZipFile(dest, "x") as output:
        for path in sorted(folder.iterdir()):
            entry = ZipInfo(folder.name + "/" + path.name)
            entry.create_system = 3
            entry.external_attr = (0o100755 if path.suffix == ".sh" else 0o100644) << 16
            output.writestr(entry, path.read_bytes(), compress_type=ZIP_DEFLATED, compresslevel=6)
    with ZipFile(dest) as archive:
        for path in folder.iterdir():
            if hashlib.sha256(archive.read(folder.name + "/" + path.name)).hexdigest() != longrun.digest(path):
                raise ValueError("长跑包复核失败")


def run(args):
    root = Path(tempfile.mkdtemp(prefix="longrun-kit-", dir=reference.WORK))
    print(root, flush=True)
    jar = recorder_build.build(reference.classpath(), root)
    folder = root / "CocoHeart-26.3-Longrun"
    assemble(folder, args.candidate, jar)
    dest = root / (folder.name + ".zip")
    bundle(folder, dest)
    print("LONGRUN_KIT_OK", longrun.digest(dest), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args())
