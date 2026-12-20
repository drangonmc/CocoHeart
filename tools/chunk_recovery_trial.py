"""在独立世界验证区块文件写入失败、重试及新值优先。"""
import argparse
import hashlib
import json
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import time
from zipfile import ZipFile

import reference
import region_trial
import storage_trial


def run(folder, *, paper_sync=False):
    launcher, brand = region_trial.select_server(folder)
    root = Path(tempfile.mkdtemp(prefix="io-test-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_io")
    reference.compile_checks()
    (home / "plugins").mkdir()
    with ZipFile(home / "plugins/io-test.jar", "w") as jar:
        jar.writestr("plugin.yml", "name: CocoHeartIOTest\nversion: '1'\n"
                     f"main: {reference.BASE['package']}.verify.ChunkRecoveryTrial\n"
                     f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        cls = next(reference.CLASSES.rglob("ChunkRecoveryTrial.class"))
        jar.write(cls, cls.relative_to(reference.CLASSES).as_posix())
    cmd = ["java", "-Xmx2G", "-XX:ActiveProcessorCount=5", "-Dcocoheart.ioTrial=true",
           "-Dterminal.jline=false", "-Dterminal.ansi=false"]
    if paper_sync:
        cmd.append("-DPaper.enable-sync-chunk-writes=true")
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    log = root / "server.log"
    with log.open("wb") as output:
        process = subprocess.Popen([*cmd, "-jar", launcher, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                   stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline and process.poll() is None:
                lines = log.read_text(encoding="utf-8", errors="replace")
                if "CHUNK_RECOVERY_RESULT" in lines or "generated an exception" in lines:
                    break
                time.sleep(0.2)
            process.communicate(b"stop\n", timeout=80)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
    text = log.read_text(encoding="utf-8", errors="replace")
    results = [line.split("CHUNK_RECOVERY_RESULT ")[1] for line in text.splitlines() if "CHUNK_RECOVERY_RESULT " in line]
    errors = [line for line in text.splitlines() if " ERROR]:" in line]
    print(results, len(errors))
    if (process.returncode or "Saved all worlds" not in text or "generated an exception" in text
            or f"Loading {brand} {reference.VERSION}-" not in text or " FATAL]:" in text):
        raise RuntimeError(f"测试服异常 {log}")
    if results != ["reported=true recovered=23 latest=51"]:
        raise RuntimeError(f"恢复或错误报告不符合预期 {log}")
    channels = re.findall(r"CHUNK_CHANNEL (\w+) sync=(\w+) server=(\w+) flag=(\w+)", text)
    if len(channels) != 3 or {row[0] for row in channels} != {"CHUNK_DATA", "POI_DATA", "ENTITY_DATA"}:
        raise ValueError("未取得三处区块存储的写入方式")
    if (brand == "CocoHeart" or paper_sync) and any(row[1:] != ("true",) * 3 for row in channels):
        raise ValueError("未确认官方同步写入入口或存储实际参数")
    # 两个位置在故障时各写一次，强制落盘时各重试一次。其他错误不能混进来。
    if (len(errors) != 4 or any("Failed to write chunk data for task:" not in line for line in errors)
            or any(sum(f"({x},-32000)" in line for line in errors) != 2 for x in (32000, 32001))):
        raise RuntimeError(f"未按预期限制重试次数，或发现额外错误 {log}")
    summary = {"server": launcher.name, "sha256": hashlib.sha256(launcher.read_bytes()).hexdigest(),
               "observed": results[0], "channels": channels, "paperSyncRequested": paper_sync, "expectedWriteErrors": len(errors),
               "logSha256": hashlib.sha256(log.read_bytes()).hexdigest()}
    (root / "result.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    return results


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--official", action="store_true")
    target.add_argument("--candidate", type=Path)
    parser.add_argument("--paper-sync", action="store_true", help="显式启用 Paper 同步区块写入对照")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    run(args.candidate, paper_sync=args.paper_sync)
