"""用同一份新建地图串行对照官方 Folia、第五阶段包或当前开发包。只在本机使用。"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import shutil
import statistics
import select
import socket
import time
from contextlib import ExitStack
import tempfile

import candidate
import reference
import region_trial
import storage_trial
import world_trial

WORLD = "cocoheart_trial_performance"
ROOT = reference.ROOT


def digest(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def distribution(samples):
    values = sorted(samples)
    if not values or values[0] < 0 or any(not math.isfinite(v) for v in values):
        raise ValueError("缺少有效样本")

    def at(part):
        return values[math.ceil(len(values) * part) - 1]

    return dict(n=len(values), median=statistics.median(values), p95=at(.95), p99=at(.99), maximum=values[-1])


def warehouse(lines, *, local_only=False):
    marker = "PERF_DONE local lanes=96 moves=24576" if local_only else "PERF_DONE warehouse lanes=96 moves=12288"
    if lines.count(marker) != 1:
        raise ValueError("实际搬运没有完成")
    result = {}
    for name in (("local",) if local_only else ("local", "cross")):
        ns, allocated, cpu = (read_array(lines, f"PERF_BATCH {name} {metric}", 48)
                              for metric in ("ns", "bytes", "cpu"))
        if min(ns) <= 0 or min(allocated) <= 0 or min(cpu) < 0:
            raise ValueError("缺少线程计数")
        result[name] = dict(batchMs=distribution([t / 1e6 for t in ns]),
                            bytesPerBatch=distribution(allocated), sampledCpuTotalMs=sum(cpu) / 1e6)
    return result


def read_array(lines, label, size):
    rows = re.findall(re.escape(label) + r"=(\[[0-9, ]+\])", lines)
    if len(rows) != 1:
        raise ValueError(f"记录缺失或重复 {label}")
    values = json.loads(rows[0])
    if len(values) != size or any(type(x) is not int or x < 0 for x in values):
        raise ValueError(f"样本数量或格式异常 {label}")
    return values


def programs(before, current, include_official):
    reference.check_inputs()
    result = {}
    if include_official:
        result["folia"] = (reference.SERVER, "Folia")
    if before:
        # 过往包仅认已入库的第五阶段完整校验值，不能靠文件名放行。
        old = json.loads((ROOT / "docs/evidence/automation.json").read_text(encoding="utf-8"))
        launcher = before.resolve() / f"CocoHeart-{reference.VERSION}-dev.jar"
        reference.check_file(launcher, old["server"])
        result["stage5"] = (launcher, "CocoHeart")
    if current:
        result["candidate"] = (candidate.verified_jar(current)[0], "CocoHeart")
    if not result:
        raise ValueError("至少指定一个对照版本")
    return result


def sequence(labels, rounds):
    """两份包正反交替，三份包轮换先后。每次使用同一源地图的全新副本。"""
    for i in range(rounds):
        offset = i % len(labels)
        yield from labels[offset:] + labels[:offset]


def fresh_template(root):
    folder = root / "seed"
    storage_trial.new_server(folder, WORLD)
    storage_trial.run_server(folder, root / "seed.log", "clean")
    return folder / WORLD


def world_hash(folder):
    if not (folder / "level.dat").is_file():
        raise ValueError("缺少起始地图主文件")
    index = {file.relative_to(folder).as_posix(): digest(file)
             for file in folder.rglob("*") if file.is_file()}
    return hashlib.sha256(json.dumps(index, sort_keys=True).encode()).hexdigest()


def clients(home, marker, cycles=1):
    import item_trial
    import player_trial as local

    port = local.configure_port(home)
    names = ["CocoLoad" + str(i) for i in range(4)]
    profiles = [{"name": name, "uuid": str(item_trial.profile(name))} for name in names]
    (home / "whitelist.json").write_text(json.dumps(profiles), encoding="utf8")

    def session(log, process):
        with ExitStack() as stack:
            connected = {}
            address = f"Starting Minecraft server on {local.ADDRESS}:{port}"
            deadline = time.monotonic() + 110 + cycles * 120
            with log.open("r", encoding="utf-8", errors="replace") as stream:
                ready = more = done = False
                carry = ""
                while time.monotonic() < deadline and process.poll() is None:
                    # 只读新增日志，避免长测时反复扫描整个文件。
                    lines = carry + stream.read()
                    complete, _, carry = lines.rpartition("\n")
                    if storage_trial.has_errors(complete) or "generated an exception" in complete:
                        raise RuntimeError(f"场景异常 {log}")
                    ready |= address in complete
                    more |= "PERF_JOIN_OTHERS" in complete
                    done |= marker in complete
                    if not connected and "Done (" in complete:
                        if not ready:
                            raise RuntimeError("未确认本机白名单服")
                        connect(names[0], connected, stack)
                    if more and len(connected) == 1:
                        for name in names[1:]:
                            connect(name, connected, stack)
                    if not connected:
                        time.sleep(.15)
                        continue
                    for sock in select.select(list(connected), [], [], .04)[0]:
                        client, source = connected[sock]
                        client.receive(source)
                    if done and len(connected) == 4 and all(c.confirmations >= 2 for c, _ in connected.values()):
                        return
                raise RuntimeError(f"角色未完成所有场景 {log}")

    def connect(name, connected, stack):
        sock = stack.enter_context(socket.create_connection((local.ADDRESS, port), timeout=12))
        reader = stack.enter_context(sock.makefile("rb", buffering=0))
        client = local.LocalPlayer(sock, port, name=name, player_id=item_trial.profile(name))
        connected[sock] = (client, reader)

    return session


SCENES = ("SOLO", "CROWD", "SPREAD", "LOCAL", "CROSS", "PARALLEL", "BLOCKED", "QUIET")


def regions(lines, cycles):
    if lines.count("PERF_DONE regions ") != 1 or f"PERF_DONE regions cycles={cycles} lanes={384 * cycles}" not in lines:
        raise ValueError("总场次或实际线路数不符")
    report = []
    for cycle in range(cycles):
        result = {}
        for scene in SCENES if not cycle else SCENES[1:]:
            label = f"{cycle} {scene}"
            count = 1 if scene == "SOLO" else 4
            start, = re.findall(rf"PERF_START {label} players=(\d+) generated=(\d+) readyNs=(\d+)", lines)
            end, = re.findall(rf"PERF_END {label} heap=(\d+) gc=(\d+) gcMs=(\d+) processNs=(\d+) timeNs=(-?\d+)", lines)
            if int(start[0]) != count:
                raise ValueError("角色数不符")
            samples = []
            region_ids = []
            for site in range(count):
                pattern = (rf"PERF_SITE {label} {site} region=(\d+) mspt=([\d.Ee+-]+) tps=([\d.Ee+-]+) "
                           r"first=(-?\d+) end=(-?\d+) lanes=(\d+) scans=([\d,]*)")
                (owner, cost, tps, first, last, lanes, scans), = re.findall(pattern, lines)
                values = read_array(lines, f"PERF_GAPS {label} {site}", 120)
                if min(values) <= 0 or sum(values) != int(last) - int(first):
                    raise ValueError("推进间隔不完整")
                expected = 24 if scene == "PARALLEL" else 96 if scene in ("CROSS", "LOCAL", "BLOCKED") and site == 0 else 0
                if int(lanes) != expected or not (0 < float(cost) < 10000 and 0 < float(tps) < 1000):
                    raise ValueError("工作量或计时异常")
                region_ids.append(owner)
                samples.append(dict(site=site, lanes=expected, owner=owner, mspt5s=float(cost), tps5s=float(tps),
                                    intervalsMs=distribution([gap / 1e6 for gap in values]),
                                    over75ms=sum(gap > 75_000_000 for gap in values),
                                    autoSaveScanIntervalsMs=[values[int(i)] / 1e6 for i in scans.split(",") if i],
                                    first=int(first), last=int(last)))
            if len(set(region_ids)) != (1 if scene in ("SOLO", "CROWD") else count):
                raise ValueError(f"没有观察到预期地区数 {label}")
            overlap = min(v.pop("last") for v in samples) - max(v.pop("first") for v in samples)
            if overlap < 4_000_000_000:
                raise ValueError(f"同时采样的时间不足 {label}")
            result[scene] = dict(players=count, regions=len(set(region_ids)), transitionChunks=int(start[1]),
                                 readyMs=int(start[2]) / 1e6, overlapMs=overlap / 1e6, sites=samples,
                                 heapMiB=int(end[0]) / 1048576, gcCount=int(end[1]), gcMs=int(end[2]),
                                 processCpuMs=int(end[3]) / 1e6, timeNs=int(end[4]))
        report.append(result)
    return report


def measure(folder, template, expected, server, brand, phase, cycles):
    home = folder / "server"
    world_trial.prepare(home, "performance")
    clone = shutil.copytree(template, home / WORLD)
    if world_hash(clone) != expected:
        raise ValueError("起始世界副本不一致")
    marker = "PERF_DONE " + phase
    if phase == "regions":
        config = home / "config/paper-world-defaults.yml"
        with config.open("a", encoding="utf-8") as stream:
            stream.write("  auto-save-interval: 200\n")
        session = clients(home, marker, cycles)
        lines = region_trial.launch(home, server, brand, f"regions-{cycles}", False, marker=marker, session=session)
        phase = f"regions-{cycles}"
        result = regions(lines, cycles)
    else:
        lines = region_trial.launch(home, server, brand, phase, False, marker=marker)
        result = warehouse(lines, local_only=phase == "local")
    return dict(result=result, logSha256=digest(folder / (phase + ".log")))


def run(args):
    selected = programs(args.previous, args.candidate, args.official)
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="performance-", dir=reference.WORK))
    print(root, flush=True)
    seed = fresh_template(root)
    report = dict(scenario=args.case, rounds=args.rounds, cycles=args.cycles, startWorld=world_hash(seed),
                  serverSHA256={label: digest(path) for label, (path, _) in selected.items()},
                  runs=[], rejected=[], complete=False)
    output = root / "report.json"

    def persist():
        output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    persist()
    for i, label in enumerate(sequence(list(selected), args.rounds)):
        server, brand = selected[label]
        for attempt in range(1, 4):
            name = f"{i + 1:02}-{label}-{attempt}"
            folder = root / name
            print(name, flush=True)
            reference.check_file(server, report["serverSHA256"][label])
            try:
                entry = measure(folder, seed, report["startWorld"], server, brand, args.case, args.cycles)
            except RuntimeError:
                # 只重跑能明确识别为公钥服务失败的场次。保留原日志，不让无效场次参与计算。
                log = folder / (f"regions-{args.cycles}.log" if args.case == "regions" else args.case + ".log")
                lines = log.read_text(encoding="utf-8", errors="replace") if log.exists() else ""
                errors = [s for s in lines.splitlines() if storage_trial.has_errors(s)]
                if (not errors or any("Failed to request Minecraft Services public key" not in s for s in errors)
                        or "generated an exception" in lines or attempt == 3):
                    raise
                report["rejected"].append(dict(name=name, reason="public key request", logSha256=digest(log)))
                persist()
                continue
            reference.check_file(server, report["serverSHA256"][label])
            report["runs"].append(dict(name=name, label=label, **entry))
            persist()
            print(label, args.case, "OK", flush=True)
            break
    report["complete"] = True
    persist()
    print("PERFORMANCE_OK", output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", type=Path, help="第五阶段包目录")
    parser.add_argument("--candidate", type=Path)
    parser.add_argument("--official", action="store_true")
    parser.add_argument("--case", choices=["warehouse", "local", "regions"], required=True)
    parser.add_argument("--cycles", type=int, default=1, help="连续循环，单人场只在开始时跑一次")
    parser.add_argument("--rounds", type=int, default=2)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula or args.rounds < 1 or args.cycles < 1 or (args.case != "regions" and args.cycles != 1):
        parser.error("需要确认协议并指定至少一轮")
    run(args)
