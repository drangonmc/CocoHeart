"""实际死亡重生和重开读回。只在新的下界试验台测试强制与普通重生锚扣费。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile

import player_trial
import reference
import region_trial
import world_trial


def run(folder):
    jar, brand = region_trial.select_server(folder)
    root = Path(tempfile.mkdtemp(prefix="respawn-anchor-", dir=reference.WORK))
    print(root, flush=True)
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "anchor")
    (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]), "utf8")
    data = dict(program=hashlib.sha256(jar.read_bytes()).hexdigest(), brand=brand, passed=False, logs={})
    for phase in ("seed", "read"):
        port = player_trial.configure_port(home)
        marker = f"ANCHOR_DONE {phase} "

        def session(log, proc):
            if player_trial.connect(log, port, "observe", proc, marker=marker, timeout=110) < 2:
                raise RuntimeError("未确认到达下界")

        name = "anchor-" + phase
        lines = region_trial.launch(home, jar, brand, name, False, marker=marker, session=session)
        if lines.count(marker) != 1:
            raise RuntimeError("重生试验次数不符")
        data["logs"][name] = hashlib.sha256((root / (name + ".log")).read_bytes()).hexdigest()
        if phase == "seed":
            rows = re.findall(r"ANCHOR_RESPAWN index=(\d+) forced=(true|false) charge=(\d+) deaths=(\d+)", lines)
            if [(i, override, died) for i, override, _, died in rows] != [
                    ("0", "true", "1"), ("1", "false", "2"), ("2", "false", "3")]:
                raise RuntimeError("必须完成强制一次和普通两次真实死亡重生")
            data["charges"] = [int(row[2]) for row in rows]
        else:
            value, = re.findall(r"ANCHOR_READ charges=(\d+)", lines)
            data["reopened"] = int(value)
            data["passed"] = data["charges"] == [2, 1, 0] and data["reopened"] == 0
        print("ANCHOR", phase, data, flush=True)
        (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    return 0 if data["passed"] else 2


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    source = cli.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    cli.add_argument("--accept-eula", action="store_true", required=True)
    raise SystemExit(run(cli.parse_args().candidate))
