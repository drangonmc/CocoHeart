"""四地进退与实物存取。只开全新的回环试验，主场正常停服后复制世界，在副本上单独读回。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
from zipfile import BadZipFile

from base_actors import COUNTS, roster
import longrun
import longrun_report as report
from longrun_report import Invalid, digest, require
from trial_protocol import ADDRESS, PROTOCOL, profile
import wave_disk
import wave_drive
import wave_evidence as evidence

EXTRAS = {evidence.PLUGIN, wave_disk.CHECKER, "waves.py", "wave_drive.py", "wave_evidence.py", "wave_disk.py",
          "base_actors.py", "base_samples.py",
          "peak_reader.py", "trial_protocol.py", "Waves.sh", "Waves.cmd", "WAVES.md", "waves.json", "SHA256SUMS"}


def verify(kit):
    longrun.verify_kit(kit)
    listing = kit / "WAVES-SHA256SUMS"
    report.regular(listing, 65536)
    missing = EXTRAS.copy()
    for line in listing.read_text("ascii").splitlines():
        expected, sep, name = line.partition("  ")
        require(sep and name in missing and digest(kit / name) == expected, "进退演练文件与清单不符")
        missing.remove(name)
    require(not missing, "进退演练清单缺项")
    spec = report.metadata(kit / "waves.json")
    require(report.integer(spec, "format") == 1 and report.integer(spec, "protocol") == PROTOCOL,
            "演练版本或游戏协议不符")
    for key in ("program", "server", "recorder", "plugin", "checker", "plan", "cache"):
        report.fingerprint(spec, key)
    require(all(spec.get(k) == v for k, v in longrun.check_files(kit).items())
            and spec["plugin"] == digest(kit / evidence.PLUGIN)
            and spec["checker"] == digest(kit / wave_disk.CHECKER), "核心、记录器、盘点器或试验插件已变化")
    return dict(spec, tools=digest(listing))


def setup(kit, root, mode, plan, spec, cache):
    home = root / mode
    with socket.socket() as probe:
        probe.bind((ADDRESS, 0))
        port = probe.getsockname()[1]
    longrun.prepare(kit, home, port, fixture=True)
    (home / "cache").mkdir()
    target = home / "cache" / "mojang_26.3.jar"
    shutil.copyfile(cache, target)
    require(digest(target) == spec["cache"], "游戏缓存复制不完整")
    names = roster(plan["players"])
    (home / "whitelist.json").write_text(json.dumps([dict(name=n, uuid=str(profile(n))) for n in names]), "ascii")
    (home / "config").mkdir()
    (home / "config/paper-global.yml").write_text(
        "_version: 31\nthreaded-regions:\n  grid-exponent: 2\n  threads: 3\n", "ascii")
    plugin = home / "plugins" / evidence.PLUGIN
    shutil.copyfile(kit / evidence.PLUGIN, plugin)
    require(digest(plugin) == spec["plugin"], "试验插件复制不完整")
    (home / "waves.trial").write_text(f"{mode} {len(names)}\n", "ascii")
    return port


def same(a, b):
    def canonical(value):
        return json.dumps(json.loads(json.dumps(value, allow_nan=False)), sort_keys=True)
    return canonical(a) == canonical(b)


def show(mode, row):
    batches = row["batches"]
    result = row["recording"]
    print("主场" if mode == "load" else "副本读回", f"· {result['durationTier']} · "
          f"首末采样相隔 {result['observedMs']/1000:.1f} 秒，{batches['waves']} 批，"
          f"{batches['connections']} 人次，{batches['clicks']} 次实际存取，{batches['checks']} 项机器核对。")
    print(f"  四地同时运行最短 {batches['minOverlapMs']/1000:.2f} 秒。"
          f"机器观测最长刻间隔 {batches['maxIntervalMs']} 毫秒，全场采样最长 "
          f"{report.compact(result['peak'].get('intervalMaxNs'), 1e6)} 毫秒。")
    report.show_process(result["process"])


def save(root, data):
    tmp = root / "report.tmp"
    with tmp.open("x", encoding="utf8", newline="\n") as output:
        json.dump(data, output, ensure_ascii=False, indent=2, allow_nan=False)
        output.write("\n")
        output.flush()
        os.fsync(output.fileno())
    tmp.replace(root / "report.json")


def run(kit, args):
    plan = evidence.options(dict(players=args.players, minutes=args.minutes, pairs=args.pairs, full=args.full_samples,
                                 idle=args.idle_samples, heap=args.heap_mib))
    spec = verify(kit)
    require(digest(args.cache) == spec["cache"], "需要锁定的 Mojang 26.3 原版服务端缓存")
    require(shutil.disk_usage(kit).free >= 3 * 1024**3, "试验盘初始剩余空间不足 3 GiB")
    root = Path(tempfile.mkdtemp(prefix="waves-", dir=kit)).resolve()
    print("本场目录", root, flush=True)
    data = dict(spec=spec, plan=plan, sessions={}, passed=False, targetAccepted=False)
    save(root, data)
    for mode in ("load", "read"):
        row = data["sessions"][mode] = {}
        try:
            require(not os.path.lexists(root / "STOP"), "收到提前停止请求")
            require(verify(kit) == spec, "试验包在运行中变化")
            port = setup(kit, root, mode, plan, spec, args.cache)
            if mode == "read":
                print("主场已停服。复制并逐文件核对试验世界，副本重开单独计时。", flush=True)
                source = data["sessions"]["load"]
                shutil.copytree(root / "load" / longrun.WORLD, root / "read" / longrun.WORLD, symlinks=True)
                data["copied"] = evidence.world_hash(root / mode, plan["players"])
                require(data["copied"] == source["save"], "停服副本与主场存档不符")
            require(not os.path.lexists(root / "STOP"), "收到提前停止请求")
            wave_drive.session(kit, root, mode, plan, port, row)
            row.update(evidence.verify_session(kit, root, mode, row["run"], plan, spec, write=True))
            show(mode, row)
            if mode == "read":
                require(source["run"] != row["run"] and source["save"] == evidence.world_hash(root / "load", plan["players"]),
                        "重开混用场次或主场已变化")
                data["passed"] = True
        except (Exception, KeyboardInterrupt) as error:
            data.update(failedMode=mode, failure=type(error).__name__)
            if isinstance(error, Invalid):
                data["reason"] = str(error)
            if "run" in row:
                folder = root / mode / "observations" / row["run"]
                row["failure"] = report.incomplete(folder, error)
                report.show_process(row["failure"]["process"])
            raise
        finally:
            save(root, data)
    print("主场存取和副本读回均已核对。两场没有相加，仍需真实业务和目标机验收。")


def review(kit, root):
    spec = verify(kit)
    report.directory(root)
    data = report.metadata(root / "report.json")
    require(same(spec, data.get("spec")) and data.get("targetAccepted") is False, "本报告与试验包或试验范围不符")
    plan = evidence.options(data.get("plan"))
    sessions = data.get("sessions")
    require(isinstance(sessions, dict), "缺少场次")
    seen = set()
    for mode in ("load", "read"):
        saved = sessions.get(mode)
        if isinstance(saved, dict) and "failure" in saved:
            token = saved.get("run")
            if isinstance(token, str) and report.RUN.fullmatch(token):
                for folder in (root / mode, root / mode / "observations"):
                    report.directory(folder)
                failed = report.incomplete(root / mode / "observations" / token, Invalid("未完成本场试验"))
                print("主场中止" if mode == "load" else "副本读回中止")
                report.show_process(failed["process"])
        require(isinstance(saved, dict) and saved.get("launcherExit") == 0 and "failure" not in saved,
                "本场未成功结束，请保留现场并核对退出单")
        token = saved.get("run")
        computed = evidence.verify_session(kit, root, mode, token, plan, spec)
        require(token not in seen and same(saved, dict(computed, launcherExit=0)), "场次重复或记录与实测不符")
        seen.add(token)
        show(mode, computed)
    require(set(sessions) == {"load", "read"} and same(data.get("copied"), sessions["load"]["save"])
            and data.get("passed") is True and not {"failure", "failedMode", "reason"}.intersection(data),
            "主场、副本或整场结果不完整")
    print("两场原始采样、控制台、进退、归档、时间图和当前存档指纹与报告一致。未开服。")


def live(kit, root):
    """直接从演练目录看进度，不必手抄运行编号。只在服主主动查看时复查历史样本。"""
    spec = verify(kit)
    report.directory(root)
    data = report.metadata(root / "report.json")
    require(same(data.get("spec"), spec), "记录与本试验包不一致")
    if data.get("passed") or "failedMode" in data:
        return review(kit, root) or 0
    plan = evidence.options(data.get("plan"))
    mode = "read" if os.path.lexists(root / "read") else "load"
    home = root / mode
    report.directory(home)
    parent = home / "observations"
    report.directory(parent)
    folders = list(parent.iterdir())
    if not folders:
        print("正在准备本地试验，尚未确认游戏进程。")
        return 2
    require(len(folders) == 1, "发现多次开服，不能拼在一起")
    folder = folders[0]
    report.directory(folder)
    require(report.RUN.fullmatch(folder.name), "运行编号无效")
    if not (folder / "samples.tsv").is_file() and not (folder / "exit.json").is_file():
        print("还没有收到第一份采样，不能确认游戏已就绪。")
        return 2
    import longrun_view
    timeline = longrun_view.Timeline()
    summary = report.analyze(folder, live=True, timeline=timeline)
    require(summary["program"] == spec["program"] and summary["mode"] == "fixture", "本次记录的核心或模式不符")
    complete = 0
    for entry in evidence.ledger(root / (mode + ".jsonl"), live=True):
        require(entry.get("run") == folder.name and report.integer(entry, "wave") == complete+1
                and entry.get("stage") == evidence.stage(mode, complete+1), "批次文件与运行编号不匹配")
        evidence.clients(entry, plan["players"], entry["stage"])
        complete += 1
    last = timeline.prev
    print("主场" if mode == "load" else "副本读回", f"· 已记录 {complete} 批 · 最近在线 {last['online']} 人 · "
          f"样本 {last['seq']} · 本场已观察 {summary['observedMs']/1000:.1f} 秒")
    if summary["warnings"]:
        for message in summary["warnings"]:
            print("需查 ·", message)
        return 3
    if summary["finished"]:
        print("该进程已结束，尚未确认整场试验。请保留现场，用 report 复核。")
    else:
        print(f"最近样本距今 {summary['lastAgeMs']/1000:.1f} 秒，未确认完整停服和副本读回。")
    return 2


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("verify", help="离线核对程序和工具")
    check = sub.add_parser("report", help="只读复核一个试验目录")
    check.add_argument("folder", type=Path)
    disk = sub.add_parser("disk", help="停服后从临时副本直接核对两代玩家档和八个漏斗")
    disk.add_argument("folder", type=Path)
    disk.add_argument("--json", action="store_true", help="输出两场的盘点数字")
    status = sub.add_parser("status", help="只读查看当前场次和批次，尚未完成时返回 2")
    status.add_argument("folder", type=Path)
    test = sub.add_parser("run", help="新建本机回环世界，主场结束后另开副本读回")
    test.add_argument("--players", type=int, choices=COUNTS, default=4)
    test.add_argument("--minutes", type=int, default=1, help="主场采样至少持续多少分钟，最长 21600 分钟")
    test.add_argument("--pairs", type=int, default=1, help="至少完成多少对存入和取回")
    test.add_argument("--full-samples", type=int, default=3, help="每批操作后连续全员采样数，至少 3")
    test.add_argument("--idle-samples", type=int, default=2, help="每批离场后连续空服采样数，至少 2")
    test.add_argument("--heap-mib", type=int, default=2400)
    test.add_argument("--cache", type=Path, required=True, help="已核对的 mojang_26.3.jar")
    test.add_argument("--accept-eula", action="store_true", required=True)
    args = parser.parse_args()
    kit = Path(__file__).resolve().parent
    try:
        if args.command == "verify":
            verify(kit)
            print("进退演练包校验完成。未开服，未读取存档。")
        elif args.command == "disk":
            wave_disk.inspect(kit, args.folder.absolute(), as_json=args.json)
        elif args.command == "status":
            return live(kit, args.folder.absolute())
        elif args.command == "report":
            review(kit, args.folder.absolute())
        else:
            run(kit, args)
        return 0
    except KeyboardInterrupt:
        print("已请求提前结束。保留现场和退出单，不续跑。", file=sys.stderr)
        return 130
    except (OSError, ValueError, RuntimeError, EOFError, KeyError, TypeError, BadZipFile, subprocess.SubprocessError) as exc:
        print("进退演练未通过。", str(exc) if isinstance(exc, Invalid) else "请检查本机文件、资源及本场日志。", file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
