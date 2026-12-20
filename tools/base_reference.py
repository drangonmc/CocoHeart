"""四座基地共用相同操作表。原版只发出数据包指令，停服后从同一个世界继续。"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import time
from zipfile import ZipFile

import base_plan
import machine_reference
import reference
import storage_trial
import wave_plan

NAME = "cocoheart_trial_bases"


def pack(home, stage, *, cool=False, batch_fuel=False, waves=False):
    directory = home / NAME / "datapacks"
    directory.mkdir(parents=True, exist_ok=True)
    target = directory / "base-check.zip"
    if stage == "build" and target.exists():
        raise ValueError("试验目录已存在")
    programs = [wave_plan.plan(i, stage) if waves else base_plan.plan(i, stage, batch_fuel=batch_fuel)
                for i in range(base_plan.SITES)]
    checks = [machine_reference.expected(p) for p in programs]
    ticks = sorted(set(t for plan in programs for t in plan))
    with ZipFile(target, "w") as archive:
        def function(name, lines):
            archive.writestr(f"data/bases/function/{name}.mcfunction", "\n".join(lines) + "\n")
        archive.writestr("pack.mcmeta", json.dumps({"pack": {"description": "Four isolated bases",
                                                            "min_format": [121, 0], "max_format": [121, 0]}}))
        for action in ("load", "tick"):
            archive.writestr("data/minecraft/tags/function/" + action + ".json", json.dumps({"values": ["bases:" + action]}))
        load = ["scoreboard objectives add bases dummy"] if stage == "build" else []
        for i in range(base_plan.SITES):
            x = base_plan.start(i)
            if stage == "build":
                load.append(f"forceload add {x} {base_plan.Z} {x + 47} {base_plan.Z + 31}")
            load.append(f"scoreboard players set #base{i} bases 0")
        load.append("scoreboard players set #tick bases -161")
        function("load", load)
        hold = stage == "build" and cool
        due = ticks + [ticks[-1] + 1600] if hold else ticks
        function("tick", ["scoreboard players add #tick bases 1"] + [
            f"execute if score #tick bases matches {t} run function bases:t{t}" for t in due])
        if hold:
            cold = " ".join(f"if block {base_plan.start(i) + offset} 77 {base_plan.Z + 16} furnace[lit=false]"
                            for i in range(base_plan.SITES) for offset in (14, 30))
            function(f"t{due[-1]}", [f"execute {cold} run say BASE_COLD 8", "say BASE_END build"])
        for t in ticks:
            steps = []
            for i, program in enumerate(programs):
                for action in program.get(t, []):
                    line = machine_reference.vanilla_action(*action).replace("#ok fixture", f"#base{i} bases")
                    steps.append(line)
                    if action[0] in ("slot", "block", "empty"):
                        match = "unless" if line.startswith("execute if ") else "if"
                        test = line.split(" ", 2)[2].split(" run ", 1)[0]
                        steps.append(f"execute {match} {test} run say BASE_DIFF {i} {t} " + " ".join(action))
            if t == ticks[-1]:
                for i, count in enumerate(checks):
                    steps.append(f"scoreboard players get #base{i} bases")
                    steps.append(f"execute if score #base{i} bases matches {count} run say BASE_PASS {i} {count}")
                steps.append("say BASE_HOLD 1600" if hold else f"say BASE_END {stage}")
            function(f"t{t}", steps)
    return checks


def run(args):
    reference.check_inputs()
    root = Path(tempfile.mkdtemp(prefix="vanilla-bases-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, NAME)
    waves = args.waves
    signature = wave_plan.signature() if waves else base_plan.signature(batch_fuel=args.batch_fuel)
    report = dict(server="Mojang", program=reference.BASE["mojang"]["serverSha256"], plan=signature,
                  idleBuildTicks=1600 if args.cool else 0, batchFuel=args.batch_fuel, phases={})
    stages = ("build", "refill", "store", "refill", "verify") if waves else base_plan.STAGES
    for index, stage in enumerate(stages, 1):
        expected = pack(home, stage, cool=args.cool, batch_fuel=args.batch_fuel, waves=waves)
        label = f"{index}-{stage}" if waves else stage
        log = root / (label + ".log")
        command = ["java", "-Xmx2100M", "-XX:ActiveProcessorCount=4", "-Doshi.os.windows.hkeyperfdata=false",
                   "-Doshi.os.windows.perfproc.disabled=true", "-jar", reference.VANILLA, "--nogui"]
        with log.open("xb") as output:
            process = subprocess.Popen(command, cwd=home, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
            try:
                limit = time.monotonic() + 165
                while time.monotonic() < limit and process.poll() is None:
                    text = log.read_text("utf8", errors="replace")
                    if "BASE_END " in text or storage_trial.has_errors(text):
                        break
                    time.sleep(.2)
                if process.poll() is None:
                    process.communicate(b"stop\n", timeout=100)
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait()
        text = log.read_text("utf8", errors="replace")
        matches = [text.count(f"BASE_PASS {i} {count}") for i, count in enumerate(expected)]
        diff = [line.split("BASE_DIFF ", 1)[1] for line in text.splitlines() if "BASE_DIFF " in line]
        ok = (process.returncode == 0 and "Starting Minecraft server on 127.0.0.1:" in text and
              "Stopping server" in text and "Done (" in text and not storage_trial.has_errors(text) and
              text.count("BASE_END " + stage) == 1 and matches == [1]*base_plan.SITES and not diff)
        if args.cool and stage == "build":
            ok = ok and text.count("BASE_HOLD 1600") == 1 and text.count("BASE_COLD 8") == 1
        report["phases"][label] = dict(passed=ok, checked=expected, markers=matches, mismatchCount=len(diff),
                                      firstMismatches=diff[:10], log=hashlib.sha256(log.read_bytes()).hexdigest())
        (root / "report.json").write_text(json.dumps(report, indent=2) + "\n", "utf8")
        print("BASE_VANILLA", stage, ok, sum(expected), "mismatches", len(diff), diff[:2], flush=True)
        if not ok:
            raise RuntimeError("原版判定或保存不符，请看本次试验日志")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accept-eula", action="store_true", required=True)
    parser.add_argument("--cool", action="store_true", help="建造判定后再推进 1,600 刻，确认八炉熄火后重开")
    parser.add_argument("--batch-fuel", action="store_true", help="每批独立供燃料，不依赖登录等待期间的余火")
    parser.add_argument("--waves", action="store_true", help="逐批比对双向漏斗和活塞，第四批后重开只读")
    args = parser.parse_args()
    if args.waves and (args.cool or args.batch_fuel):
        parser.error("双向漏斗试验没有熔炉参数")
    run(args)
