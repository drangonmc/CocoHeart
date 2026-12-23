"""独立白名单世界里复测需直接引用候选核心的插件回调。"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile

import candidate
import legacy_trial
import player_trial
import reference
import trade_trial
import world_trial


def run(args):
    jar, manifest = candidate.verified_jar(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="callbacks-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    jars = reference.unpack_classpath(jar, root / "runtime", manifest["serverSha256"], "CocoHeart")
    reference.CLASSES = root / "classes"
    reference.CLASSES.mkdir()
    source = reference.ROOT / "verification/interaction" / (args.case.title() + "Trial.java")
    subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none",
                    "-d", reference.CLASSES, "-cp", jars, source], check=True)
    if args.case == "notice":
        return check_notice(root, jar, manifest)
    home = root / "test"
    scenario = args.scenario or args.case
    events = observe(home, jar, args.case, scenario)
    log = root / "live.log"
    if args.case == "gatewalk":
        results = check_gate(events, scenario)
    else:
        results = check_mount(events, log)
    report = dict(program=manifest["sha256"], log=legacy_trial.sha(log), results=results, passed=True)
    (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
    print(*results, sep="\n")
    print("GATE_CHECK_OK" if args.case == "gatewalk" else "MOUNT_CHECK_OK", flush=True)


def observe(home, jar, case, scenario, client_type=legacy_trial.Client):
    world_trial.prepare(home, case)
    actor = dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))
    (home / "whitelist.json").write_text(json.dumps([actor]), "utf8")
    return trade_trial.phase(home, jar, scenario, "live", False, actors=(player_trial.NAME,), client_type=client_type)


def check_notice(root, jar, manifest):
    phrases = {"stale": ("置物架状态已变化", "Shelf changed"),
               "deny": ("你没有权限操作这个容器", "You do not have permission to use this container"),
               "unavailable": ("暂时无法确认容器权限", "Container permissions unavailable")}
    report = dict(program=manifest["sha256"], cases=[], passed=False)
    for scenario in ("replaced", "stale", "deny", "unavailable"):
        pair = phrases["stale" if scenario == "replaced" else scenario]
        for language, expected in zip(("zh_cn", "en_us"), pair):
            seen = []

            class NoticeClient(legacy_trial.Client):
                locale = language

                def observe_play(self, kind, packet):
                    if kind == 124:
                        text = packet.getvalue().decode("utf8", errors="replace")
                        seen.extend(word for options in phrases.values() for word in options if word in text)
                    super().observe_play(kind, packet)

            home = root / (scenario + "-" + language) / "test"
            events = observe(home, jar, "notice", scenario, NoticeClient)
            if seen != [expected] or events.count(f"TRADE_DONE live notice {scenario} shelf=5 bag=0") != 1:
                raise ValueError(f"置物架提示或物品状态不符 {scenario} {language} {seen}")
            report["cases"].append(dict(scenario=scenario, language=language, phrase=expected,
                                        log=legacy_trial.sha(home.parent / "live.log")))
            print("NOTICE", scenario, language, expected, flush=True)
    report["passed"] = True
    (root / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", "utf8")
    print("NOTICE_CHECK_OK", flush=True)


def check_gate(events, scenario):
    transfer = scenario in ("move", "stay", "return")
    expected = (f"TRADE_DONE live {scenario} accepted={str(transfer).lower()} events=1 "
                f"arrived={int(transfer)} world={'NETHER' if transfer else 'NORMAL'} axes=X,Z")
    if events.count(expected) != 1:
        raise ValueError("传送门回调、接受状态或到达次数不符")
    return [expected]


def check_mount(events, log):
    samples = {"NORMAL", "OPEN_ONLY"} | {f"{when}_{action}" for when in ("OPEN", "CHANGE")
                                       for action in ("DENY", "REMOVE", "MOVE", "REPLACE")}
    if events.count(f"TRADE_DONE live mountcheck cases={len(samples)}") != 1:
        raise ValueError("未核对普通打开、取消及移动、移除和更换背包")
    results = [line.split("MOUNT_RESULT ", 1)[1] for line in log.read_text("utf8").splitlines()
               if "MOUNT_RESULT " in line]
    if len(results) != len(samples) or {row.split()[0] for row in results} != samples:
        raise ValueError("坐骑的检查次数不符")
    return results


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--case", choices=("mountcheck", "gatewalk", "notice"), required=True)
    parser.add_argument("--scenario", choices=("move", "stay", "return", "leave", "swap", "cancel"))
    parser.add_argument("--accept-eula", action="store_true", required=True)
    args = parser.parse_args()
    if (args.case == "gatewalk") != (args.scenario is not None):
        parser.error("传送门必须指定 --scenario，其他试验不使用该参数")
    run(args)
