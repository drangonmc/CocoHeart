"""仅在新建的本机测试服验证官方版或开发版的保存、重启和从备份重建。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile
from uuid import UUID

import candidate
import reference


class TrialPluginFailure(RuntimeError):
    """服务端已正常停服，但地区里的测试任务抛出异常。"""


def new_server(folder, name):
    (folder / "cache").mkdir(parents=True)
    shutil.copyfile(reference.VANILLA, folder / "cache" / reference.VANILLA.name)
    # 只有调用者明确确认过使用协议，才会创建这份临时文件。
    (folder / "eula.txt").write_text("eula=true\n", encoding="ascii")
    terrain = {"biome": "minecraft:plains", "layers": [
        {"block": "minecraft:bedrock", "height": 1},
        {"block": "minecraft:dirt", "height": 2},
        {"block": "minecraft:grass_block", "height": 1},
    ]}
    settings = [
        "server-ip=127.0.0.1", "server-port=0", "white-list=true", "online-mode=true",
        "enable-query=false", "enable-rcon=false", "view-distance=3", "simulation-distance=3",
        "pause-when-empty-seconds=-1", "level-type=minecraft:flat", "level-seed=24680135",
        "generator-settings=" + json.dumps(terrain),
        "generate-structures=false", "spawn-protection=0", "level-name=" + name,
    ]
    (folder / "server.properties").write_text("\n".join(settings) + "\n", encoding="ascii")


def install_test_plugin(folder, *, legacy=False):
    plugins = folder / "plugins"
    plugins.mkdir(exist_ok=True)
    file = Path(*reference.BASE["package"].split(".")) / "verify/StorageCheck.class"
    with ZipFile(plugins / "storage-check.jar", "w") as jar:
        jar.write(reference.CLASSES / file, file.as_posix())
        descriptor = (reference.SOURCES / "resources/plugin.yml").read_text(encoding="utf-8")
        if legacy:
            # 两版共用同一份探针，只使用两边都有的方块和容器操作。
            old_version = reference.BASE["migrationSource"]["minecraft"]
            descriptor = descriptor.replace(f"api-version: '{reference.VERSION}'", f"api-version: '{old_version}'")
        jar.writestr("plugin.yml", descriptor)


def run_server(folder, log, operation, *, legacy_jar=None, candidate_dir=None):
    if candidate_dir is not None and legacy_jar is not None:
        raise ValueError("不能混用旧服和开发版")
    launcher = reference.SERVER
    if legacy_jar is not None:
        reference.check_file(legacy_jar, reference.BASE["migrationSource"]["sha256"])
        launcher = legacy_jar
    else:
        reference.check_inputs()
        if candidate_dir is not None:
            launcher, _ = candidate.verified_jar(candidate_dir)
    command = ["java", "-Xms512M", "-Xmx2G", "-XX:ActiveProcessorCount=4",
               "-Dterminal.jline=false", "-Dterminal.ansi=false"]
    if sys.platform == "win32":
        # 中文 Windows 可能没有英文计数器。让系统信息库通过 WMI 查询，不改注册表。
        command.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    if operation != "clean":
        command.append("-Dcocoheart.trial=" + operation)
    command.extend(["-jar", launcher, "--nogui"])
    with log.open("wb") as output:
        server = subprocess.Popen(command, cwd=folder, stdin=subprocess.PIPE,
                                  stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 150
            while time.monotonic() < deadline and server.poll() is None:
                lines = log.read_text(encoding="utf-8", errors="replace")
                started = "Done (" in lines
                recorded = operation == "clean" or f"COCOHEART_STORAGE_OK {operation} " in lines
                if started and (recorded or has_errors(lines)):
                    server.communicate(b"stop\n", timeout=90)
                    break
                time.sleep(0.5)
            else:
                raise RuntimeError(f"开服或检查未完成，请看 {log}")
        finally:
            if server.poll() is None:
                server.kill()
                server.wait()

    return verify_log(log, operation, server.returncode,
                      legacy=legacy_jar is not None, development=candidate_dir is not None)


def has_errors(lines):
    # Folia 会把地区任务抛出的异常记为警告。测试工具出错也要立即正常关服并判失败。
    return bool(re.search(r"\b(ERROR|FATAL)\]|\[CocoHeartStorageCheck\].*generated an exception", lines))


def verify_log(log, operation, exit_code, *, legacy=False, development=False):
    lines = log.read_text(encoding="utf-8", errors="replace")
    if exit_code or not ("Done (" in lines and "Stopping server" in lines and "Saved all worlds" in lines):
        raise RuntimeError(f"服务端没有正常停止，请看 {log}")
    build = f"Loading Folia {reference.VERSION}-{reference.FOLIA['build']}-"
    if legacy:
        build = "Loading Lophine " + reference.BASE["migrationSource"]["minecraft"]
    elif development:
        build = f"Loading CocoHeart {reference.VERSION}-"
    if build not in lines or "Starting Minecraft server on 127.0.0.1:" not in lines:
        raise RuntimeError(f"开服版本或监听地址未确认，请看 {log}")
    if re.search(r"\b(ERROR|FATAL)\]", lines):
        raise RuntimeError(f"本轮出现服务端错误，不能算通过，请看 {log}")
    if has_errors(lines):
        raise TrialPluginFailure(f"地区内的测试任务失败，请看 {log}")
    matches = re.findall(r"\[CocoHeartStorageCheck\] COCOHEART_STORAGE_OK (read|write) ([0-9a-f-]{36})$",
                         lines, flags=re.MULTILINE)
    if operation == "clean":
        if matches or "CocoHeartStorageCheck" in lines or "Initialized 0 plugins" not in lines:
            raise RuntimeError("纯净开服被测试插件污染")
        return None
    if len(matches) != 1 or matches[0][0] != operation:
        raise RuntimeError(f"读写回执数量或类型不符，请看 {log}")
    return str(UUID(matches[0][1]))


def inventory(folder):
    files = {}
    for path in sorted(folder.rglob("*")):
        if path.is_file():
            with path.open("rb") as data:
                files[path.relative_to(folder).as_posix()] = hashlib.file_digest(data, "sha256").hexdigest()
    if not files or not any(name.endswith(".mca") for name in files):
        raise ValueError("未找到已保存的区块")
    return files


def run_empty_control():
    """给只读检查一张未放标记的新地图，必须明确拒绝，不能靠超时冒充通过。"""
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="empty-", dir=reference.WORK))
    print(root, flush=True)
    server = root / "empty"
    new_server(server, "cocoheart_trial_empty")
    install_test_plugin(server)
    log = root / "empty-read.log"
    try:
        run_server(server, log, "read")
    except TrialPluginFailure:
        lines = log.read_text(encoding="utf-8", errors="replace")
        if "StorageCheck.verifyMarkers" not in lines or "COCOHEART_STORAGE_OK" in lines:
            raise
        print("Expected refusal: missing world markers, no receipt, clean shutdown.")
        return
    raise RuntimeError("空世界被错误判为读回成功")


def run_trial(candidate_dir=None):
    launcher, digest = reference.SERVER, reference.FOLIA["sha256"]
    if candidate_dir is not None:
        launcher, data = candidate.verified_jar(candidate_dir)
        digest = data["sha256"]
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="trial-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    name = "cocoheart_trial_" + root.name.split("-")[-1]
    source, recovery = root / "original", root / "recovered"
    new_server(source, name)
    run_server(source, root / "01-clean.log", "clean", candidate_dir=candidate_dir)
    install_test_plugin(source)
    world_id = run_server(source, root / "02-write.log", "write", candidate_dir=candidate_dir)

    # 只验证主世界与木桶。备份在关服后制作，恢复时不得从重启后的世界再取数据。
    expected = inventory(source / name)
    backup = root / "backup"
    shutil.copytree(source / name, backup)
    if run_server(source, root / "03-restart.log", "read", candidate_dir=candidate_dir) != world_id:
        raise RuntimeError("重启后世界身份改变")
    new_server(recovery, name)
    install_test_plugin(recovery)
    shutil.copytree(backup, recovery / name)
    if inventory(recovery / name) != expected:
        raise RuntimeError("还原文件与备份前不同")
    if run_server(recovery, root / "04-recover.log", "read", candidate_dir=candidate_dir) != world_id:
        raise RuntimeError("恢复后世界身份改变")

    report = {
        "reference": launcher.name, "sha256": digest,
        "world": world_id, "backup_files": len(expected),
        "steps": ["clean", "write", "restart-read", "restore-read"],
        "marker": "diamond block, barrel, 23 emeralds at index 13, all other slots empty",
        "logs": {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                 for path in sorted(root.glob("*.log"))},
    }
    result = json.dumps(report, indent=2)
    (root / "result.json").write_text(result + "\n", encoding="utf-8")
    print(result)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accept-eula", action="store_true",
                        help="确认已同意 https://www.minecraft.net/eula 后开启本次测试")
    target = parser.add_mutually_exclusive_group()
    target.add_argument("--empty-control", action="store_true", help="只验证空世界会被拒绝")
    target.add_argument("--candidate", type=Path, help="使用已生成的 CocoHeart 候选目录")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    if args.empty_control:
        run_empty_control()
    else:
        run_trial(args.candidate)
