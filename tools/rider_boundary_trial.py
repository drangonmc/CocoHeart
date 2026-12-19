"""仅从交易试验的正常存档副本复现乘客交接提前返回。"""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

import candidate
import legacy_trial
import reference
import trade_trial


def run(args):
    jar, m = candidate.verified_jar(args.candidate)
    original = args.fixture.resolve()
    if not original.is_relative_to(reference.WORK.resolve()) or json.loads(
            (original / "report.json").read_text("utf8"))["program"] != m["sha256"]:
        raise ValueError("需要本程序创建的完整双人交易试验样本")
    root = Path(tempfile.mkdtemp(dir=reference.WORK, prefix="rider-boundary-"))
    print(root, flush=True)
    cp = reference.unpack_classpath(jar, root / "runtime", m["serverSha256"], "CocoHeart")
    classes = root / "classes"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-d", classes, "-cp", cp,
                    reference.ROOT / "verification/commerce/RiderBoundary.java"], check=True)
    home = root / "copy"
    shutil.copytree(original / "test", home)
    (home / "rider-boundary.trial").touch()
    probe = home / "plugins/world-check.jar"
    if legacy_trial.sha(probe) != legacy_trial.sha(original / "test/plugins/world-check.jar"):
        raise ValueError("试验插件复制不完整")
    probe.rename(root / "previous.jar")
    with ZipFile(probe, "x") as z:
        z.writestr("plugin.yml", "name: CocoHeartRiderProbe\nversion: '1'\napi-version: '26.3'\n"
                   "main: cn.hotcoco.cocoheart.verify.RiderBoundary\nfolia-supported: true\n")
        for file in classes.rglob("*.class"):
            z.write(file, file.relative_to(classes).as_posix())
    events = trade_trial.phase(home, jar, "mixed", "rider", False)
    (root / "report.json").write_text(json.dumps(dict(program=m["sha256"], events=events,
                                                        log=legacy_trial.sha(root / "rider.log")), indent=2), "utf8")
    if "TRADE_DONE rider unchanged" not in events:
        raise ValueError("未提交的交接改变了角色状态")
    print("RIDER_OK")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--fixture", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
