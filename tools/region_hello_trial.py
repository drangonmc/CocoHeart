"""仅开两人回环服，分两地验证示例插件的实际结果。"""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import legacy_trial
import plugin_trial
import reference
import region_trial
import storage_trial
from trial_protocol import profile

ROLES = ("CocoWest", "CocoEast")


class Visitor(legacy_trial.Client):
    def observe_play(self, kind, packet):
        if kind == 124:
            text = packet.getvalue().decode("utf8", errors="ignore")
            self.seen.extend(re.findall(r"你好，Coco(?:West|East)！|没有使用权限。|权限已变更，问候已取消。", text))


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="regionhello-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "server"
    storage_trial.new_server(home, "cocoheart_trial_region_hello")
    (home / "whitelist.json").write_text(json.dumps([dict(name=n, uuid=str(profile(n))) for n in ROLES]), "utf8")
    config = home / "config"
    config.mkdir()
    (config / "paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "ascii")
    plugins = home / "plugins"
    plugins.mkdir()
    sample = plugins / "RegionHello-1.0.0.jar"
    shutil.copyfile(args.plugin, sample)
    cp = reference.classpath()
    classes = root / "classes"
    subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none",
                    "-cp", cp, "-d", classes, reference.ROOT / "verification/survival/RegionHelloCheck.java"], check=True)
    with ZipFile(plugins / "hello-check.jar", "x") as z:
        z.writestr(ZipInfo("plugin.yml"), "name: HelloCheck\nversion: '1'\napi-version: '26.3'\n"
                   "main: cn.hotcoco.cocoheart.verify.RegionHelloCheck\ndepend: [RegionHello]\nfolia-supported: true\n")
        for file in sorted(classes.rglob("*.class")):
            z.writestr(ZipInfo(file.relative_to(classes).as_posix()), file.read_bytes())
    proof = dict(brand=brand, program=legacy_trial.sha(server), plugin=legacy_trial.sha(sample), sessions=[])
    for phase in ("first", "restart"):
        def watch(log, proc, port):
            return legacy_trial.observe(log, proc, port, actors=ROLES, ready="HELLO_READY", done="HELLO_DONE ",
                                        client_type=Visitor, failure_marker="HELLO_FAILED ")
        replies, lines, _ = plugin_trial.session(home, server, brand, phase, [], watch, set())
        if replies != {"CocoWest": ["你好，CocoWest！"], "CocoEast": ["没有使用权限。", "权限已变更，问候已取消。"]}:
            raise ValueError(f"消息或归属错误 {replies}")
        if (lines.count("HELLO_DONE regions=2 calls=3") != 1 or lines.count("Enabling RegionHello v1.0.0") != 1
                or lines.count("Disabling RegionHello v1.0.0") != 1 or legacy_trial.sha(sample) != proof["plugin"]
                or legacy_trial.sha(server) != proof["program"]):
            raise ValueError("插件启停、指纹或跨地区核对不符")
        proof["sessions"].append(dict(phase=phase, replies=replies, regions=2, log=legacy_trial.sha(root / (phase + ".log"))))
        (root / "report.json").write_text(json.dumps(proof, ensure_ascii=False, indent=2) + "\n", "utf8")
        print("REGION_HELLO_OK", brand, phase, replies, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--candidate", type=Path)
    group.add_argument("--official", action="store_true")
    parser.add_argument("--plugin", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
