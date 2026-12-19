"""四名回环白名单角色各自看守一个基地，逐刻核对机器。保存后第一次重开继续供料，再重开只读回。"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import base_plan
import base_reference
import item_trial
import legacy_trial
from base_samples import inspect
import plugin_trial
import reference
import region_trial
import storage_trial

NAMES = tuple(f"CocoBase{i}" for i in range(base_plan.SITES))


def machines(root, cp):
    classes = root / "classes"
    folder = reference.SOURCES / "java/cn/hotcoco/cocoheart/verify"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d", classes,
                    folder / "MachineTrial.java", folder / "BaseMachines.java", folder / "BasesTrial.java"], check=True)
    return classes


def install(plugins, classes, stage, *, expect_extra=False, batch_fuel=False):
    path = plugins / "bases.jar"
    with ZipFile(path, "w") as bundle:
        bundle.writestr(ZipInfo("plugin.yml"), "name: CocoBasesTrial\nversion: '1'\napi-version: '26.3'\n"
                        "main: cn.hotcoco.cocoheart.verify.BasesTrial\nfolia-supported: true\n")
        for i in range(base_plan.SITES):
            script = base_plan.as_text(i, stage, expect_extra=expect_extra, batch_fuel=batch_fuel)
            bundle.writestr(ZipInfo(f"site-{i}.txt"), script)
        for file in sorted(classes.rglob("*.class")):
            bundle.writestr(ZipInfo(file.relative_to(classes).as_posix()), file.read_bytes())
    return legacy_trial.sha(path)


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="four-bases-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    home = root / "game"
    storage_trial.new_server(home, base_reference.NAME)
    plugins = home / "plugins"
    plugins.mkdir()
    (home / "whitelist.json").write_text(json.dumps([dict(name=p, uuid=str(item_trial.profile(p))) for p in NAMES]), "ascii")
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text("_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "ascii")
    classes = machines(root, reference.classpath())
    expected_files = {str(item_trial.profile(name)) for name in NAMES}
    result = dict(program=legacy_trial.sha(server), brand=brand,
                  plan=base_plan.signature(expect_extra=args.expect_extra, batch_fuel=args.batch_fuel),
                  players=len(NAMES), view=3, simulation=3, phases={}, passed=False,
                  negativeControl=args.expect_extra, batchFuel=args.batch_fuel, targetAccepted=False)
    for stage in base_plan.STAGES:
        plugin = install(plugins, classes, stage, expect_extra=args.expect_extra, batch_fuel=args.batch_fuel)

        def observe(log, proc, port):
            actors = NAMES[::-1] if stage == "refill" else NAMES
            return legacy_trial.observe(log, proc, port, actors=actors, ready="BASE_READY " + stage,
                                        done="BASE_DONE " + stage, timeout=130, confirmations=2 if stage == "build" else 1)

        row = result["phases"][stage] = dict(plugin=plugin, passed=False)
        try:
            _, lines, _ = plugin_trial.session(home, server, brand, stage, ["-Dtrial.stage=" + stage], observe, set())
            if lines.count("logged in with entity id") != len(NAMES) or "keepalive timeout" in lines:
                raise RuntimeError("登录或保活数量异常")
            files = home / base_reference.NAME / "players/data"
            if {f.stem for f in files.glob("*.dat")} != expected_files:
                raise ValueError("保存后的玩家档与试验名单不符")
            row.update(inspect(lines, stage), playerFiles=len(expected_files))
            print("FOUR_BASES", stage, row["passed"], "checks", sum(r["checks"] for r in row["sites"]),
                  "overlapMs", row["overlapMs"], row["firstMismatches"][:2], flush=True)
            if not row["passed"] or (args.expect_extra and stage == "verify"):
                raise ValueError("机器时序、格位或产量不符" if not row["passed"] else "故意设错的预期没有被识别")
            result["passed"] = stage == base_plan.STAGES[-1]
        except Exception as error:
            row["passed"] = False
            result.update(failedPhase=stage, failure=type(error).__name__)
            raise
        finally:
            log = root / (stage + ".log")
            if log.is_file():
                row["log"] = legacy_trial.sha(log)
            temp = root / "report.tmp"
            temp.write_text(json.dumps(result, indent=2) + "\n", "utf8")
            temp.replace(root / "report.json")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--candidate", type=Path)
    group.add_argument("--official", action="store_true")
    parser.add_argument("--expect-extra", action="store_true", help="反例，在最后一次读档故意多要求一份绿染料，应失败")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    parser.add_argument("--batch-fuel", action="store_true", help="按独立演练包每批供燃料")
    run(parser.parse_args())
