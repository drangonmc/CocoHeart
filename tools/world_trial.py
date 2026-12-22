"""新建独立平坦世界，在真实的多个地区观察实体和机器。"""
import argparse
import json
from pathlib import Path
import tempfile
from zipfile import ZipFile

import farm_plan
import machine_reference
import reference
import region_trial
import storage_trial


def prepare(home, case, *, cooldown=None, receipts=False, paired=False, traded=False):
    storage_trial.new_server(home, "cocoheart_trial_" + case)
    config = home / "config"
    config.mkdir()
    settings = "_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n"
    if case in ("merge", "ecology"):
        # 排除经验球编号的随机分组。
        settings += "misc:\n  xp-orb-groups-per-area: 1\n"
    if case == "merge":
        # 单独覆盖默认关闭的生成时合并。
        (home / "spigot.yml").write_text(
            "config-version: 13\nworld-settings:\n  default:\n    merge-radius:\n      exp: 0.5\n", encoding="utf-8")
    (config / "paper-global.yml").write_text(settings, encoding="utf-8")
    defaults = "_version: 31\nchunks:\n  delay-chunk-unloads-by: 0s\n"
    if cooldown is not None:
        defaults += f"hopper:\n  cooldown-when-full: {cooldown}\n"
    (config / "paper-world-defaults.yml").write_text(defaults, encoding="utf-8")
    plugins = home / "plugins"
    plugins.mkdir()
    probe = {"fullcursor": "FullCursorTrial", "cartrelay": "CartRelayTrial", "machinerelay": "MachineRelayTrial",
             "api": "ApiTrial",
             "paperapi": "ApiTrial", "piston": "PistonHandoffTrial", "automation": "MachineTrial",
             "order": "MachineTrial"}.get(case, case.title() + "Trial")
    files = sorted(reference.CLASSES.rglob(probe + "*.class"))
    if case == "shelf":
        files.extend(sorted(reference.CLASSES.rglob("BoxRule*.class")))
    if case == "stability":
        files.extend(sorted(reference.CLASSES.rglob("PerformanceTrial*.class")))
    if not files:
        raise ValueError("找不到测试插件")
    dependency = ""
    if traded:
        if case != "stats":
            raise ValueError("交易计时只用于退出试验")
        probe = "StatsTrialTrades"
    if receipts:
        if case != "trade":
            raise ValueError("回执联调需要交易试验世界")
        dependency = "depend: [CocoHeartReceipts]\n"
        probe = "TradeTrialPair" if paired else "TradeTrialReceipts"
    if case in ("boundary", "special", "workbench", "haul", "fair", "outage"):
        dependency = "depend: [CocoHeartBoxRule]\n"
        with ZipFile(plugins / "box-rule.jar", "w") as jar:
            jar.writestr("plugin.yml", "name: CocoHeartBoxRule\nversion: '1'\n"
                         f"main: {reference.BASE['package']}.verify.BoxRule\n"
                         f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
            for file in sorted(reference.CLASSES.rglob("BoxRule*.class")):
                jar.write(file, file.relative_to(reference.CLASSES).as_posix())
    with ZipFile(plugins / "world-check.jar", "w") as jar:
        if probe == "MachineTrial":
            machine_reference.add_plan(jar, automation=case == "automation", order=case == "order",
                                       wait_when_blocked=cooldown == "true")
        if case == "farm":
            farm_plan.attach(jar)
        descriptor = "paper-plugin.yml" if case == "paperapi" else "plugin.yml"
        jar.writestr(descriptor, f"name: CocoHeart{probe}\nversion: '1'\n"
                     f"main: {reference.BASE['package']}.verify.{probe}\n{dependency}"
                     f"api-version: '{reference.VERSION}'\nfolia-supported: true\n")
        for file in files:
            jar.write(file, file.relative_to(reference.CLASSES).as_posix())


def run(args):
    server, brand = region_trial.select_server(args.candidate)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix=args.case + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    prepare(home, args.case, cooldown=args.cooldown)
    marker = "WORLD_TRIAL_DONE " + args.case + " "
    lines = region_trial.launch(home, server, brand, args.case, args.reverse, marker=marker)
    evidence = [line.split("WORLD_TRIAL", 1)[1] for line in lines.splitlines() if "WORLD_TRIAL" in line]
    for line in evidence:
        print("WORLD_TRIAL" + line)
    if lines.count(marker) != 1:
        raise ValueError("没有唯一的测试完成记录")
    report = dict(case=args.case, server=brand, reverse=args.reverse, cooldown=args.cooldown, evidence=evidence)
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    return 0 if marker + "PASS" in lines else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--official", action="store_true")
    source.add_argument("--candidate", type=Path)
    parser.add_argument("--case", choices=["api", "paperapi", "database", "furnace", "terrain", "blocked", "torch", "machine", "merge", "piston", "retraction",
                                          "automation", "loading", "portal", "order", "combat"], required=True)
    parser.add_argument("--reverse", action="store_true")
    parser.add_argument("--cooldown", choices=["true", "false"], help="仅自动化场景，明确指定漏斗堵塞等待")
    parser.add_argument("--accept-eula", action="store_true")
    options = parser.parse_args()
    if not options.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    if options.cooldown and options.case != "automation":
        parser.error("--cooldown 仅支持 automation")
    raise SystemExit(run(options))
