"""在试验世界创建一个数据包维度，分别核对旧同级目录的盘点、冲突和导入。"""
import argparse
import json
from pathlib import Path
import shutil
import tempfile

import import_plan
from import_trial import NAME, boot, snapshot
import legacy_trial
import reference
import region_trial
import world_trial


def run(args):
    jar, _ = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="import-sky-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    reference.CLASSES = root / "classes"
    reference.compile_checks()
    home = root / "test"
    world_trial.prepare(home, "import")
    world = home / NAME
    pack = world / "datapacks/trial"
    config = pack / "data/trial/dimension"
    config.mkdir(parents=True)
    (pack / "pack.mcmeta").write_text(json.dumps({"pack": dict(description="CocoHeart trial",
                     min_format=[121, 0], max_format=[121, 0])}), "utf8")
    settings = dict(biome="minecraft:plains", features=False, lakes=False, structure_overrides=[],
                    layers=[dict(block="minecraft:bedrock", height=1), dict(block="minecraft:dirt", height=3)])
    definition = dict(type="minecraft:overworld", generator=dict(type="minecraft:flat", settings=settings))
    (config / "sky.json").write_text(json.dumps(definition), "utf8")
    seed = boot(jar, home, "seed")
    target = world / "dimensions/trial/sky"
    if not target.is_dir() or seed["code"] or seed["errors"] or not seed["saved"]:
        raise ValueError("未实际生成试验数据包维度")
    source = home / (NAME + "_trial_sky")
    source.mkdir()
    shutil.copy2(world / "level.dat", source / "level.dat")
    (source / "位置.txt").write_bytes(b"preserve")
    # 只移动本次刚生成的专用维度。旧式根目录下放置已知维度资料。
    if not target.resolve().is_relative_to(home.resolve()):
        raise ValueError("试验维度不在临时副本")
    (source / "dimensions/trial").mkdir(parents=True)
    target.rename(source / "dimensions/trial/sky")
    original = snapshot(source)
    implicit = import_plan.inspect(world)
    explicit = import_plan.inspect(world, ["trial:sky"])
    if not implicit["blocked"] or explicit["blocked"] or explicit["minimumBytes"] <= 8:
        raise ValueError("发现或确认自定义维度的结果异常")
    if implicit["minimumBytes"] != explicit["minimumBytes"]:
        raise ValueError("估算遗漏疑似维度")
    trial = root / "conflict/test"
    shutil.copytree(home, trial)
    conflict = trial / NAME / "dimensions/trial/sky"
    conflict.mkdir(parents=True)
    (conflict / "keep").write_bytes(b"keep")
    blocked = import_plan.inspect(trial / NAME, ["trial:sky"])
    refusal = boot(jar, trial, "refusal")
    if (not blocked["blocked"] or refusal["ready"] or refusal["code"] != 70 or not refusal["refused"]
            or (conflict / "keep").read_bytes() != b"keep" or snapshot(trial / source.name) != original):
        raise ValueError("冲突未保留")
    moved = boot(jar, home, "migrate")
    archived, = home.glob(source.name + ".cocoheart-archive-*/original")
    if (not target.is_dir() or moved["code"] or not moved["saved"] or moved["finished"] != 1
            or moved["errors"] or snapshot(archived) != original or source.exists()):
        raise ValueError("迁移后新目录或旧归档不符合预期")
    again = boot(jar, home, "again")
    if (again["code"] or not again["saved"] or again["imports"] or again["errors"]
            or snapshot(archived) != original or import_plan.inspect(world)["blocked"]):
        raise ValueError("重复迁移或旧文件发生变化")
    data = dict(program=legacy_trial.sha(jar), seed=seed, refused=refusal, moved=moved, again=again,
                estimatedBytes=explicit["minimumBytes"], sourceFiles=len(original),
                unknownFlagged=implicit["blocked"], declaredAccepted=not explicit["blocked"], conflictFlagged=blocked["blocked"])
    (root / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("SKY_OK", data["estimatedBytes"], len(original), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
