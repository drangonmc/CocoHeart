"""只在新建的本机副本阻断恢复目录，检查拒启代码、保留文件与正常重开。"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import time

import legacy_trial
import player_trial
import reference
import region_trial
import storage_trial


def start(home, jar, name):
    out = home.parent / (name + ".log")
    with out.open("wb") as log:
        proc = subprocess.Popen(["java", "-Xmx2G", "-XX:ActiveProcessorCount=4", "-Dterminal.jline=false",
                                 "-Dterminal.ansi=false", "-Doshi.os.windows.hkeyperfdata=false",
                                 "-Doshi.os.windows.perfproc.disabled=true", "-jar", jar, "--nogui"],
                                cwd=home, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT)
        try:
            end = time.monotonic() + 100
            while proc.poll() is None and time.monotonic() < end:
                if "Done (" in out.read_text("utf8", errors="replace"):
                    proc.communicate(b"stop\n", timeout=100)
                    break
                time.sleep(.2)
            if proc.poll() is None:
                raise TimeoutError(name)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    text = out.read_text("utf8", errors="replace")
    return dict(code=proc.returncode, ready="Done (" in text, saved="Saved all worlds" in text,
                recoveryFailure="CocoHeart: item recovery incomplete" in text, log=legacy_trial.sha(out))


def run(args):
    server, _ = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="startup-state-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_exit")
    player_trial.configure_port(home)
    marker = home / "cocoheart_trial_exit/cocoheart-trade-checks"
    marker.parent.mkdir()
    marker.write_bytes(b"retain-me")
    bad = start(home, server, "refused")
    if bad["ready"] or not bad["recoveryFailure"] or marker.read_bytes() != b"retain-me":
        raise ValueError("未能保留原件并正确阻止启动")
    print("REFUSED", bad, flush=True)
    marker.rename(root / "retained-marker")
    good = start(home, server, "restored")
    result = dict(program=legacy_trial.sha(server), refused=bad, restored=good)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    if not (good["ready"] and good["saved"]) or good["code"] or good["recoveryFailure"]:
        raise ValueError("修正目录后正常开关服失败")
    if bad["code"] != 70:
        raise ValueError("恢复失败必须明确返回 70")
    print("STARTUP_STATE_OK refused=70 restored=0")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
