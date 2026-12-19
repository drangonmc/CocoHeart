"""四名回环白名单角色各自看守一个基地，逐刻核对机器。保存后第一次重开继续供料，再重开只读回。"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import base_plan
import base_reference
import item_trial
import legacy_trial
import machine_reference
import plugin_trial
import reference
import region_trial
import storage_trial

NAMES = tuple(f"CocoBase{i}" for i in range(base_plan.SITES))


def machines(root, cp):
    classes = root / "classes"
    folder = reference.SOURCES / "java/cn/hotcoco/cocoheart/verify"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d", classes,
                    folder / "MachineTrial.java", folder / "BasesTrial.java"], check=True)
    return classes


def install(plugins, classes, stage, *, expect_extra=False):
    path = plugins / "bases.jar"
    with ZipFile(path, "w") as bundle:
        bundle.writestr(ZipInfo("plugin.yml"), "name: CocoBasesTrial\nversion: '1'\napi-version: '26.3'\n"
                        "main: cn.hotcoco.cocoheart.verify.BasesTrial\nfolia-supported: true\n")
        for i in range(base_plan.SITES):
            bundle.writestr(ZipInfo(f"site-{i}.txt"), base_plan.as_text(i, stage, expect_extra=expect_extra))
        for file in sorted(classes.rglob("*.class")):
            bundle.writestr(ZipInfo(file.relative_to(classes).as_posix()), file.read_bytes())
    return legacy_trial.sha(path)


def inspect(text, stage):
    found = re.findall(r"BASE_RESULT (\d+) region=(\d+) warm=(\d+) ticks=(\d+) checks=(\d+) diff=(\d+)"
                       r" first=(\d+) last=(\d+) median=(\d+) p95=(\d+) p99=(\d+) max=(\d+) over=(\d+)", text)
    rows = []
    for match in found:
        i, region, warm, ticks, count, failures, first, end, median, p95, p99, maximum, over = map(int, match)
        plan = base_plan.plan(i, stage)
        if (count != machine_reference.expected(plan) or ticks != max(plan) or warm < 40 or warm >= 600
                or not 0 < median <= p95 <= p99 <= maximum
                or not 0 <= over <= ticks or not 0 < first < end):
            raise ValueError("未取得完整刻数、核对次数或计时")
        rows.append(dict(site=i, region=region, warmup=warm, ticks=ticks, checks=count, differences=failures,
                         startNs=first, endNs=end, over100ms=over,
                         intervalMs=[round(t / 1e6, 3) for t in (median, p95, p99, maximum)]))
    if (sorted(r["site"] for r in rows) != list(range(base_plan.SITES))
            or len({r["region"] for r in rows}) != base_plan.SITES
            or text.count("BASE_DONE " + stage) != 1):
        raise ValueError("缺少独立地区、重复地点或未结束")
    overlap = min(r["endNs"] for r in rows) - max(r["startNs"] for r in rows)
    if overlap <= 0:
        raise ValueError("四地没有同时运行")
    diffs = re.findall(r"BASE_DIFF ([^\r\n]+)", text)
    return dict(passed=not diffs and not any(r["differences"] for r in rows), overlapMs=round(overlap/1e6, 3),
                sites=sorted(rows, key=lambda v: v["site"]), firstMismatches=diffs[:16])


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
    result = dict(program=legacy_trial.sha(server), brand=brand, plan=base_plan.signature(expect_extra=args.expect_extra),
                  players=len(NAMES), view=3, simulation=3, phases={}, passed=False,
                  negativeControl=args.expect_extra, targetAccepted=False)
    for stage in base_plan.STAGES:
        plugin = install(plugins, classes, stage, expect_extra=args.expect_extra)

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
    run(parser.parse_args())
