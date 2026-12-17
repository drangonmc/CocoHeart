"""让三个测试角色在正式写盘前各等 1.8 秒。只编译临时副本，原包用来建档和再次读回。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

import candidate
import item_trial
import logout_report
import player_trial
import reference

# 限定本次临时世界、角色目录和地区线程。方法耗时在记录中单独计量。
DELAY = """
    private static void trialWait() throws IOException {
        try {
            Thread.sleep(1800);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(ex);
        }
    }
"""
INSERT = """if (target.getParent().endsWith(Path.of("cocoheart_trial_items", "players", "data"))
                        && Thread.currentThread().getName().startsWith("Folia Region Scheduler Thread")) {
                    trialWait();
                }
                """


def compile_fixture(root, jar, data):
    cp = reference.unpack_classpath(jar, root / "libraries", data["serverSha256"], "CocoHeart")
    source = (reference.ROOT / "core/src/main/java/cn/hotcoco/cocoheart/storage/SaveFile.java").read_text("utf8")
    hook = "file.force(true);"
    if source.count(hook) != 1:
        raise ValueError("写盘位置已变动")
    overlay = root / "simulation"
    overlay.mkdir()
    file = overlay / "SaveFile.java"
    text = source.replace(hook, INSERT + hook)
    file.write_text(text[:text.rindex("}")] + DELAY + "}\n", encoding="utf8")
    subprocess.run(["javac", "--release", "25", "-encoding", "utf-8", "-proc:none", "-d", overlay, file], check=True)
    return str(overlay) + os.pathsep + cp


def simulate(home, cp):
    # 使用刚刚核验的已展开服务器，只在这一进程优先读取临时编译的 SaveFile。
    settings = (reference.ROOT / "verification/logout.jfc").read_text("utf8")
    marker = "cn.hotcoco.cocoheart.storage.SaveFile::rotate"
    (home / "slow.jfc").write_text(settings.replace(marker, marker + ";cn.hotcoco.cocoheart.storage.SaveFile::trialWait"), "utf8")
    port = player_trial.configure_port(home)
    log = home.parent / "delay.log"
    cmd = ["java", "-Xmx2500M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false", "-Dterminal.ansi=false",
           "-Dcocoheart.items=read", "-XX:StartFlightRecording=settings=slow.jfc,filename=delay.jfr,dumponexit=true"]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as out:
        proc = subprocess.Popen([*cmd, "-cp", cp, "org.bukkit.craftbukkit.Main", "--nogui"], cwd=home,
                                stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        try:
            item_trial.play(proc, "read", port, log, False)
            time.sleep(8)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=90)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    text = log.read_text("utf8", errors="replace")
    if (proc.returncode or "Saved all worlds" not in text or "FATAL]" in text or "generated an exception" in text
            or "ITEM_TRIAL_DONE read" not in text or "Loading CocoHeart " not in text):
        raise RuntimeError(f"模拟服未正常完成 {log}")
    alerts = re.findall(r"FoliaWatchdogThread\] Tick region .*?has not responded in ([\d.]+)s", text)
    # 只允许预期的地区超时堆栈，其余异常始终视为试验失败。
    for msg in re.findall(r"ERROR\]: ([^\r\n]*)", text):
        if not msg.startswith(("[io.papermc.paper.threadedregions.FoliaWatchdogThread] Tick region ",
                               "----", "Current Thread:", "\t")):
            raise RuntimeError(f"额外异常 {msg}")
    if not alerts or "SaveFile.trialWait" not in text or "PlayerList.remove" not in text:
        raise ValueError("超时位置不符")
    return alerts


def run(folder):
    jar, data = candidate.verified_jar(folder)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="delay-", dir=reference.WORK))
    print(root, flush=True)
    cp = compile_fixture(root, jar, data)
    home = root / "test"
    item_trial.prepare(home)
    (home / "recipe.trial").touch()
    seed = item_trial.run_phase(home, jar, "CocoHeart", "seed", False)
    alerts = simulate(home, cp)
    after = item_trial.run_phase(home, jar, "CocoHeart", "read", False)
    if len(seed["items"]) != 14 or after["items"] != seed["items"] or after["worlds"] != seed["worlds"]:
        raise ValueError("原包重新开服后物品不符")
    recording = home / "delay.jfr"
    groups = logout_report.measure(recording, True)
    if len(groups) != 1 or any(p["simulatedMs"] < 1750 for g in groups for p in g["players"]):
        raise ValueError("没有观察到三次指定的等待")
    result = dict(base=data["sha256"], simulation=True, waitPerPlayerMs=1800, alertsSeconds=alerts,
                  originalReopened=True, matchedGroups=14, groups=groups,
                  recording=hashlib.sha256(recording.read_bytes()).hexdigest())
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("SIMULATION", alerts, [(g["connectionMs"], len(g["players"])) for g in groups])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请先确认游戏协议")
    run(args.candidate)
