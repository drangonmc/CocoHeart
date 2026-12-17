"""只在新白名单世界验证事件换窗与货船销毁后的恢复。"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile

import legacy_trial
import player_trial
import plugin_trial
import reference
import region_trial
import rejoin_trial
import world_trial


def run(folder):
    jar, brand = region_trial.select_server(folder)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="ownership-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "ownership")
    (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]), "utf8")
    port = player_trial.configure_port(home)
    log = root / "write.log"
    cmd = ["java", "-Xmx2300M", "-XX:ActiveProcessorCount=5", "-Dterminal.ansi=false", "-Dterminal.jline=false"]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as output:
        proc = subprocess.Popen([*cmd, "-jar", jar, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                stdout=output, stderr=subprocess.STDOUT)
        try:
            rejoin_trial.login(log, proc, port, "OWN_CUT boxes=27", interrupt=True)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    first = log.read_text("utf8", errors="replace")
    (home / "read.trial").touch()
    _, second, _ = plugin_trial.session(home, jar, brand, "read", [],
                                       lambda log, proc, port: rejoin_trial.login(log, proc, port, "OWN_READ "), set())
    entries = re.findall(r"OWN_[^\r\n]+", first + second)
    ok = ("OWN_READ boats=0 boxes=27" in entries and "OWN_DRAG normal box=8 bag=1" in entries
          and all(f"OWN_DRAG {case} box=0 bag=9" in entries for case in ("switch", "close", "deny")))
    result = dict(program=legacy_trial.sha(jar), events=entries, passed=ok)
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    print("OWN_RESULT", result, flush=True)
    return 0 if ok else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--candidate", type=Path)
    target.add_argument("--official", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请先确认游戏协议")
    raise SystemExit(run(args.candidate))
