"""信号经过 320 个中继器时分别卸载、正常关服和重启。"""
import argparse
from pathlib import Path
import tempfile

import reference
import region_trial
import world_trial


def run(folder):
    server, brand = region_trial.select_server(folder)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="relay-", dir=reference.WORK))
    print(root, flush=True)
    for phase in ("unload", "save", "read"):
        home = root / ("cycle" if phase == "unload" else "restart") / "server"
        if phase != "read":
            world_trial.prepare(home, "relay")
        marker = "RELAY_PENDING" if phase == "save" else "RELAY_OK"
        lines = region_trial.launch(home, server, brand, phase, False, marker=marker)
        if (lines.count(marker) != 1 or lines.count("RELAY_UNLOADED both") != int(phase == "unload")
                or lines.count("RELAY_PENDING") != int(phase != "read")):
            raise RuntimeError(f"接力未完成 {phase}")
        print(phase, marker, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--candidate", type=Path)
    source.add_argument("--official", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请先确认 Minecraft 使用协议")
    run(args.candidate)
