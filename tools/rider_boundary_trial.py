"""仅从交易试验的正常存档副本复现乘客交接提前返回。"""
import argparse
import json
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
from zipfile import ZipFile

import candidate
import item_trial
import legacy_trial
import reference
import trade_trial


def fixture(folder, program):
    original = folder.resolve()
    message = "请先用当前候选完成 mixed_trade_trial.py，再指定其输出根目录。单笔付款样本缺少双方交接状态。"
    work = reference.WORK.resolve()
    if original == work or not original.is_relative_to(work):
        raise ValueError(message)
    try:
        # 不从任意旧服或缺少双方档案的交易样本启动。试验数据始终只复制到新目录。
        def ordinary(file, *, allow_empty=False):
            entry = file.lstat()
            return (stat.S_ISREG(entry.st_mode) and (allow_empty or entry.st_size > 0)
                    and not (getattr(entry, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT))

        record = original / "report.json"
        if not ordinary(record) or record.stat().st_size > 1024 * 1024:
            raise ValueError(message)
        info = json.loads(record.read_text("utf8"))
        if (not isinstance(info, dict) or info.get("program") != program or info.get("emptyJournal") is not True
                or not isinstance(info.get("runs"), dict)
                or not isinstance(info["runs"].get("again"), dict) or info["runs"]["again"].get("status") != "already"):
            raise ValueError(message)
        home = original / "test"
        world = home / "cocoheart_trial_trade"
        paths = [home / name for name in ("buyerBefore.copy", "buyerAfter.copy", "sellerBefore.copy",
                                           "trial.sqlite", "trial.sqlite.checkpoint", "plugins/world-check.jar")]
        for actor in legacy_trial.ACTORS:
            ident = str(item_trial.profile(actor))
            paths.extend([world / "players/data" / (ident + ".dat"), world / "cocoheart-trade-checks" / (ident + ".nbt")])
        if not all(ordinary(p) for p in paths):
            raise ValueError(message)
        def inspect_tree(folder):
            flags = folder.lstat()
            if (not stat.S_ISDIR(flags.st_mode)
                    or getattr(flags, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
                raise ValueError(message)
            for entry in folder.iterdir():
                if stat.S_ISDIR(entry.lstat().st_mode):
                    inspect_tree(entry)
                elif not ordinary(entry, allow_empty=True):
                    raise ValueError(message)
        inspect_tree(home)
        return original
    except (OSError, ValueError, RecursionError):
        raise ValueError(message) from None


def run(args):
    jar, m = candidate.verified_jar(args.candidate)
    original = fixture(args.fixture, m["sha256"])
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
