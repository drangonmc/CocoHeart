"""在专用回环空服中，核对准备世界之前和准备之后的控制台停止命令。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from zipfile import ZipFile

import legacy_trial
import player_trial
import reference
import region_trial
import storage_trial


def stop_trial(root, server, brand, early, *, plugin=False):
    name = "events" if plugin else "early" if early else "normal"
    home = root / name
    log = root / (name + ".log")
    storage_trial.new_server(home, "cocoheart_trial_console")
    port = player_trial.configure_port(home)
    if plugin:
        classes = root / "classes"
        subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", reference.classpath(),
                        "-d", classes, reference.ROOT / "verification/console/ConsoleTrial.java"], check=True)
        (home / "plugins").mkdir()
        with ZipFile(home / "plugins/console-trial.jar", "x") as jar:
            jar.writestr("plugin.yml", "name: CocoConsoleTrial\nversion: '1'\napi-version: '26.3'\n"
                         "main: cn.hotcoco.cocoheart.verify.ConsoleTrial\nfolia-supported: true\n")
            for file in classes.rglob("*.class"):
                jar.write(file, file.relative_to(classes).as_posix())
    command = ["java", "-Xms512M", "-Xmx2100M", "-XX:ActiveProcessorCount=4",
               "-Dterminal.jline=false", "-Dterminal.ansi=false"]
    if os.name == "nt":
        command.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    sent = fallback = False
    with log.open("wb") as out:
        process = subprocess.Popen([*command, "-jar", server, "--nogui"], stdin=subprocess.PIPE, cwd=home,
                                   stdout=out, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 140
            while process.poll() is None and time.monotonic() < deadline:
                text = log.read_text("utf8", errors="replace")
                ready = "Done (" in text
                bound = f"Starting Minecraft server on 127.0.0.1:{port}" in text
                if not sent and bound and (early or ready):
                    if early and "Preparing level " in text:
                        raise RuntimeError("错过世界创建前窗口")
                    process.stdin.write(b"stop\ntrial-replace\nstop\n" if plugin else b"list\nstop\n")
                    process.stdin.flush()
                    sent = True
                if sent and not fallback and ready and "Command exception: /stop" in text:
                    # 保留第一次停止命令的失败，另发一次确保不遗留试验进程。
                    process.stdin.write(b"stop\n")
                    process.stdin.flush()
                    fallback = True
                time.sleep(.03)
            if process.poll() is None:
                raise TimeoutError(log)
        finally:
            if process.poll() is None:
                try:
                    process.communicate(b"stop\n", timeout=45)
                finally:
                    if process.poll() is None:
                        process.kill()
                        process.wait()
    text = log.read_text("utf8", errors="replace")
    report = dict(early=early, fallback=fallback, sent=sent, exit=process.returncode,
                  ready="Done (" in text, saved="Saved all worlds" in text,
                  commandsFailed=text.count("Command exception:"), nullWorld=text.count('CommandSourceStack.getLevel()" is null'),
                  listOk="There are 0 of a max of" in text, stopped=text.count("Stopping server"),
                  sha256=legacy_trial.sha(log))
    if (f"Loading {brand} {reference.VERSION}-" not in text or not sent or process.returncode or
            report["stopped"] != 1 or not report["saved"] or not report["ready"] or
            text.count("ERROR]") != report["commandsFailed"] or "FATAL]" in text):
        raise RuntimeError(f"出现额外故障 {log}")
    if plugin:
        markers = ["CONSOLE_STEP 1", "CONSOLE_STEP 2", "There are 0 of a max of", "CONSOLE_STEP 3", "Stopping server"]
        positions = [text.find(marker) for marker in markers]
        if (positions != sorted(positions) or positions[0] < 0 or text.count("CONSOLE_STEP") != 3
                or "Could not pass event" in text):
            raise RuntimeError("控制台取消、重写或正常放行未按次序出现")
        report["cancelRewriteStop"] = True
    print("CONSOLE", name, report, flush=True)
    return report


def run(args):
    root = Path(tempfile.mkdtemp(prefix="early-console-", dir=reference.WORK))
    print(root, flush=True)
    server, brand = region_trial.select_server(args.candidate)
    result = dict(program=legacy_trial.sha(server), brand=brand, early=stop_trial(root, server, brand, True),
                  normal=stop_trial(root, server, brand, False))
    if not args.expect_old:
        result["events"] = stop_trial(root, server, brand, True, plugin=True)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    for label in (("early", "normal") if args.expect_old else ("early", "normal", "events")):
        row = result[label]
        if args.expect_old and label == "early":
            if not row["fallback"] or row["commandsFailed"] != 2 or row["nullWorld"] != 2 or row["listOk"]:
                raise ValueError("未稳定复现旧故障")
        elif row["fallback"] or row["commandsFailed"] or not row["listOk"]:
            raise ValueError("命令未能在首次处理时正常完成")
    print("EARLY_CONSOLE_OK", brand, "old" if args.expect_old else "fixed", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path)
    parser.add_argument("--expect-old", action="store_true")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
