"""在新建的隔离目录验证启动阶段遇到损坏名单的行为，不读取实际服主账号。"""
import argparse
import json
import hashlib
from pathlib import Path
import subprocess
import tempfile
import time

import player_trial
import reference
import region_trial
import storage_trial

LISTS = ("ops.json", "whitelist.json", "banned-ips.json", "banned-players.json")


def one(root, server, case):
    home = root / case
    storage_trial.new_server(home, "cocoheart_trial_lists")
    player_trial.configure_port(home)
    for name in LISTS:
        (home / name).write_text("[]\n", "utf8")
    marker = {
        "broken": b'[{"uuid":',
        "empty": b"",
        "invalid": b"[{}]",
        "object": b"{}",
        "valid": b"[]\n",
    }[case]
    targets = LISTS if case == "broken" else ({"invalid": ("banned-players.json",),
        "empty": ("whitelist.json",), "object": ("ops.json",)}.get(case, LISTS))
    for name in targets:
        (home / name).write_bytes(marker)
    if case == "valid":
        entry = {"name": "CocoTrial", "uuid": str(player_trial.PLAYER)}
        (home / "whitelist.json").write_text(json.dumps([entry]), "utf8")
        (home / "ops.json").write_text(json.dumps([{**entry, "level": 2}]), "utf8")
    out = root / (case + ".log")
    with out.open("wb") as log:
        proc = subprocess.Popen(["java", "-Xmx2G", "-XX:ActiveProcessorCount=4", "-Dterminal.jline=false",
                                 "-Dterminal.ansi=false", "-Doshi.os.windows.hkeyperfdata=false",
                                 "-Doshi.os.windows.perfproc.disabled=true", "-jar", server, "--nogui"],
                                cwd=home, stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT)
        try:
            limit = time.monotonic() + 90
            while proc.poll() is None and time.monotonic() < limit:
                if "Done (" in out.read_text("utf8", errors="replace"):
                    break
                time.sleep(.2)
            if proc.poll() is None:
                proc.communicate(b"stop\n", timeout=90)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    text = out.read_text("utf8", errors="replace")
    changed = [n for n in targets if not (home / n).is_file() or (home / n).read_bytes() != marker]
    if case == "valid":
        for name in ("whitelist.json", "ops.json"):
            items = json.loads((home / name).read_text("utf8"))
            if len(items) != 1 or items[0]["uuid"] != str(player_trial.PLAYER):
                raise ValueError("正常记录丢失")
    return dict(ready="Done (" in text, code=proc.returncode, changed=changed,
                warned="CocoHeart: invalid user list" in text, log=hashlib.sha256(out.read_bytes()).hexdigest())


def main(args):
    jar, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="lists-", dir=reference.WORK))
    print(root, flush=True)
    tests = {}
    for case in args.cases:
        t = tests[case] = one(root, jar, case)
        print(case, t, flush=True)
    (root / "report.json").write_text(json.dumps(dict(program=hashlib.sha256(jar.read_bytes()).hexdigest(),
                                                      tests=tests), indent=2), "utf8")
    for case, row in tests.items():
        if case == "valid":
            if not row["ready"] or row["code"]:
                raise ValueError("正常空名单未能开服")
        elif row["ready"] or row["changed"] or not row["warned"] or row["code"] == 0:
            raise ValueError("损坏的名单未被原样保留或未明确拒绝启动")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    version = parser.add_mutually_exclusive_group(required=True)
    version.add_argument("--candidate", type=Path)
    version.add_argument("--official", action="store_true")
    parser.add_argument("--cases", nargs="+", choices=["broken", "empty", "object", "invalid", "valid"],
                        default=["broken", "empty", "object", "invalid", "valid"])
    parser.add_argument("--accept-eula", action="store_true", required=True)
    main(parser.parse_args())
