"""在临时测试服核对推送和抽取。官方包与开发包使用同一测试插件。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile
from zipfile import ZipFile

import reference
import region_trial
import storage_trial


def run(folder):
    server, brand = region_trial.select_server(folder)
    root = Path(tempfile.mkdtemp(prefix="hopper-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_hopper")
    reference.compile_checks()
    (home / "plugins").mkdir()
    with ZipFile(home / "plugins/transfer-trial.jar", "w") as jar:
        jar.writestr("plugin.yml", "name: HopperTrial\nversion: '1'\n"
                     f"main: {reference.BASE['package']}.verify.HopperTrial\n"
                     f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        for cls in reference.CLASSES.rglob("HopperTrial*.class"):
            jar.write(cls, cls.relative_to(reference.CLASSES).as_posix())
    text = region_trial.launch(home, server, brand, "hopper", False, marker="HOPPER_TRIAL_DONE")
    cases = re.findall(r"\[HopperTrial\] HOPPER_CASE (.*)", text)
    expected = {f"{direction} {mode}" for direction in ("push", "pull")
                for mode in ("NORMAL", "CANCEL", "REPLACE", "EDIT_IN_PLACE", "PARTIAL", "FULL", "RENAME")}
    if (text.count("HOPPER_TRIAL_DONE") != 1 or len(cases) != len(expected)
            or {line.split(" calls=")[0] for line in cases} != expected):
        raise RuntimeError("测试记录不完整")
    data = {"server": brand, "sha256": hashlib.sha256(server.read_bytes()).hexdigest(), "cases": cases}
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", encoding="utf8")
    print("\n".join(cases))
    return 0 if all(line.endswith("ok=true") for line in cases) else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    pick = parser.add_mutually_exclusive_group(required=True)
    pick.add_argument("--candidate", type=Path)
    pick.add_argument("--official", action="store_true")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("请在同意 Minecraft 使用协议后运行本机测试")
    raise SystemExit(run(args.candidate))
