"""实际制造新建试验服的错误白名单，核对采样前退出和同目录修复后重开。"""
import argparse
import json
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import time

import candidate
import longrun
import longrun_report
import reference


def check(value, label):
    if not value:
        raise ValueError("长跑拒启试验 " + label)


def run(args):
    root = Path(tempfile.mkdtemp(prefix="longrun-refusal-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    kit = args.kit.resolve()
    _, manifest = candidate.verified_jar(args.candidate)
    check(longrun.check_files(kit)["program"] == manifest["sha256"], "请使用相同核心")
    reference.check_inputs()
    home = root / "拒启 对照"
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
    launcher = [sys.executable, "-X", "utf8", "-B", "longrun.py"]
    subprocess.run([*launcher, "init", home, "--accept-eula", "--port", str(port)], cwd=kit, check=True, timeout=30)
    (home / "cache").mkdir()
    shutil.copyfile(reference.VANILLA, home / "cache" / reference.VANILLA.name)
    with (home / "server.properties").open("a", encoding="ascii") as file:
        file.write("view-distance=3\nsimulation-distance=3\n")
    record = home / "whitelist.json"
    damaged = b'[{"uuid":'
    record.write_bytes(damaged)
    sessions = {}
    info = dict(program=manifest["sha256"], phases=sessions, targetAccepted=False)
    seen = set()
    for stage in ("refused", "repaired"):
        if stage == "repaired":
            # 仅本工具刚刚创建的合成名单，保留损坏对照，另建有效的空名单。
            record.rename(root / "broken-list.trial")
            record.write_bytes(b"[]\n")
        log = root / (stage + ".log")
        with log.open("xb") as output:
            proc = subprocess.Popen([*launcher, "start", home, "--heap-mib", "2100"], cwd=kit, stdin=subprocess.PIPE,
                                    stdout=output, stderr=subprocess.STDOUT)
            deadline = time.monotonic() + 150
            until = None
            try:
                while proc.poll() is None and time.monotonic() < deadline:
                    text = log.read_text("utf8", errors="replace")
                    if "Done (" in text:
                        if until is None:
                            until = time.monotonic() + (0 if stage == "refused" else 13)
                        if time.monotonic() >= until:
                            break
                    time.sleep(.15)
            finally:
                if proc.poll() is None:
                    proc.communicate(b"stop\n", timeout=100)
        text = log.read_text("utf8", errors="replace")
        session, = [f for f in (home / "observations").iterdir() if f.name not in seen]
        seen.add(session.name)
        before = {f.name: longrun_report.digest(f) for f in session.iterdir()}
        end = longrun_report.metadata(session / "exit.json")
        cmd = [sys.executable, "-X", "utf8", "-B", "longrun_report.py", session]
        result = subprocess.run([*cmd, "--json"], cwd=kit, capture_output=True, timeout=20)
        output = subprocess.run(cmd, cwd=kit, capture_output=True, timeout=20)
        parsed = json.loads(result.stdout)
        check(result.returncode == output.returncode and not parsed.get("targetAccepted"), "退出判断")
        message = output.stdout.decode("utf8")
        check(not any(value in message + result.stdout.decode("utf8") for value in
                      ("127.0.0.1", "whitelist.json", "拒启 对照", str(root), "cocoheart_trial_")), "报告回显现场")
        check(before == {f.name: longrun_report.digest(f) for f in session.iterdir()}, "报告应只读")
        data = dict(exitCode=end["exitCode"], wrapper=proc.returncode, reader=result.returncode, ready=bool(end["ready"]),
                    saved=bool(end["saved"]), errors=end["errors"], log=longrun_report.digest(log),
                    hasSamples="samples.tsv" in before, exposedCode=parsed.get("process", {}).get("exitCode"),
                    retainedHeader=longrun_report.digest(session / "begin.json"))
        sessions[stage] = data
        print("RECORD_REFUSAL", stage, data, flush=True)
        (root / "report.json").write_text(json.dumps(info, indent=2) + "\n", "utf8")
        if stage == "refused":
            check(proc.returncode == end["exitCode"] == 70 and end["errors"] and not end["ready"] and not end["saved"],
                  "未拒绝错误名单")
            check(not data["hasSamples"] and result.returncode == 3 and record.read_bytes() == damaged, "名单与报告")
            check((data["exposedCode"] is None) if args.expect_old else (
                data["exposedCode"] == 70 and "退出码 70" in message and not parsed["intact"]
                and parsed["durationTier"] == "未确认" and parsed["process"]["errors"] == end["errors"]
                and parsed["process"]["invalidLists"] == 1 and "名单读取失败" in message and "退出码 70" in text), "采样前结束未说明")
            failed_session = session
            first = before
        else:
            check(proc.returncode == end["exitCode"] == result.returncode == 0 and end["saved"] and end["ready"]
                  and "Saved all worlds" in text and parsed["intact"], "修复后重开")
            check(first == {f.name: longrun_report.digest(f) for f in failed_session.iterdir()}, "拒启现场被修改")
    print("RECORD_REFUSAL_OK", "previous" if args.expect_old else "reported", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--kit", type=Path, required=True)
    parser.add_argument("--expect-old", action="store_true")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
