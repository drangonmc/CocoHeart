"""只生成并使用本次专用的试验主世界，坏主档应在复制和迁入区块前停止。"""
import argparse
import gzip
import json
from pathlib import Path
import shutil
import tempfile

import import_plan
from import_trial import NAME, boot, seed, snapshot, split
import legacy_trial
import reference
import region_trial


def exercise(server, root, original, case):
    home = root / case / "test"
    shutil.copytree(original, home)
    source = home / (NAME + "_nether")
    target = home / NAME / "dimensions/minecraft/the_nether"
    primary = source / "level.dat"
    previous = source / "level.dat_old"
    raw = primary.read_bytes()
    if previous.exists():
        raise ValueError("演练应从单份主文件开始")
    if case in ("fallback", "only-old"):
        primary.rename(previous)
    if case == "newer":
        # 新主档虽然能读，但绝不能跳过它去导入旁边的旧版本。
        new = gzip.decompress(raw)
        original_version = b"DataVersion" + (5023).to_bytes(4, "big")
        if new.count(original_version) != 1:
            raise ValueError("试验世界的数据版本不符")
        previous.write_bytes(raw)
        primary.write_bytes(gzip.compress(new.replace(original_version, b"DataVersion" + (5024).to_bytes(4, "big"))))
    elif case != "only-old":
        bad = {"checksum": raw[:-8] + bytes([raw[-8] ^ 1]) + raw[-7:], "empty": b"", "broken": b"not a level file", "fallback": b"bad primary",
               "truncated": raw[:max(10, len(raw)//2)], "no-data": gzip.compress(b"\x0a\x00\x00\x00")}
        primary.write_bytes(bad[case])
    before = snapshot(source)
    plan = import_plan.inspect(home / NAME)
    normal = case in ("fallback", "only-old")
    result = boot(server, home, "migrate" if normal else "refusal")
    archives = list(home.glob(NAME + "_nether.cocoheart-archive-*"))
    record = dict(boot=result, planBlocked=plan["blocked"], archives=len(archives), targetExists=target.exists(),
                  pending=(source / ".cocoheart-importing").exists())
    if normal:
        record["originalMatches"] = len(archives) == 1 and before == snapshot(archives[0] / "original")
        record["pass"] = (not plan["blocked"] and result["ready"] and result["saved"] and result["code"] == 0
                          and not result["errors"] and record["originalMatches"] and result["finished"] == 2)
    else:
        after = snapshot(source)
        record["originalMatches"] = all(after.get(k) == v for k, v in before.items())
        record["pass"] = (not archives and not target.exists() and plan["blocked"] and not result["ready"]
                          and result["code"] == 70 and not result["saved"] and result["refused"] and before == after)
    return record


def run(options):
    jar, brand = region_trial.select_server(options.candidate)
    root = Path(tempfile.mkdtemp(prefix="metadata-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    reference.compile_checks()
    home = root / "test"
    result = dict(program=legacy_trial.sha(jar), brand=brand, seed=seed(home, jar), cases={})
    split(home)
    for case in options.cases:
        row = exercise(jar, root, home, case)
        print(case, row["pass"], row["planBlocked"], row["archives"], row["targetExists"], row["boot"]["code"], flush=True)
        result["cases"][case] = row
        (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")
    if not all(row["pass"] for row in result["cases"].values()):
        raise ValueError("盘点、原件保留、拒绝或备份恢复有一项不符")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    choices = ["empty", "broken", "truncated", "no-data", "fallback", "only-old", "checksum", "newer"]
    parser.add_argument("--cases", nargs="+", choices=choices, default=choices)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
