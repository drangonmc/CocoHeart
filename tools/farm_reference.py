"""原版刷铁和刷怪对照，只连接本次创建的回环测试服。"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

import farm_plan
from farm_plan import X, Y, Z
import player_trial
import reference
import storage_trial


def install(home):
    folder = home / "cocoheart_trial_farm" / "datapacks"
    folder.mkdir(parents=True)
    with ZipFile(folder / "farms.zip", "w") as jar:
        jar.writestr("pack.mcmeta", json.dumps({"pack": {
            "description": "CocoHeart farm reference", "min_format": [121, 0], "max_format": [121, 0]}}))

        def function(name, lines):
            jar.writestr(f"data/trial/function/{name}.mcfunction", "\n".join(lines) + "\n")

        for tag in ("load", "tick"):
            jar.writestr(f"data/minecraft/tags/function/{tag}.json", json.dumps({"values": ["trial:" + tag]}))
        function("load", ["scoreboard objectives add farm dummy", "scoreboard players set #t farm -80",
                          "scoreboard players set #scared farm 0", "scoreboard players set #done farm 0",
                          "scoreboard players set #golem farm 0", "scoreboard players set #mob farm 0",
                          "scoreboard players set #iron farm 0", "scoreboard players set #loot farm 0",
                          "forceload add 368 1520 415 1583"])
        setup = ["time set midnight"]
        for (x, y, z), name in farm_plan.layout().items():
            strict = " strict" if name.startswith("red_bed") else ""
            setup.append(f"setblock {x} {y} {z} {name}{strict}")
        setup.append(f"tp @a {X + 0.5} {Y} {Z - 9.5}")
        for dx in (-3, -2, -1):
            setup.append(f"summon villager {X+dx+0.5} {Y} {Z+0.5}")
        for dx in range(-8, 9):
            setup.append(f"item replace block {X+dx} {Y} {Z+16} container.0 with water_bucket")
        setup.append("say FARM_VANILLA started")
        function("start", setup)
        function("scare", ["scoreboard players set #scared farm 1", "say FARM_VANILLA slept=3",
                           f"summon zombie {X-1.5} {Y} {Z+3.5} {{NoAI:1b,PersistenceRequired:1b}}"])
        function("tick", [
            "execute if entity @a if score #done farm matches 0 run scoreboard players add #t farm 1",
            "execute if score #t farm matches 0 run function trial:start",
            "execute if score #t farm matches 1.. if score #done farm matches 0 run function trial:watch"])
        watch = [
            "scoreboard players set #beds farm 0",
            "execute as @e[type=villager] if data entity @s sleeping_pos run scoreboard players add #beds farm 1",
            "execute if score #scared farm matches 0 if score #beds farm matches 3 run function trial:scare",
            "execute if entity @e[type=iron_golem] run scoreboard players set #golem farm 1",
        ]
        for kind in ("skeleton", "zombie", "creeper", "spider", "witch"):
            watch.append(f"execute if entity @e[type={kind},x={X-8},y={Y},z={Z+17},dx=16,dy=2,dz=7] "
                         "run scoreboard players set #mob farm 1")
        for t in range(120, 1500, 120):
            watch.append(f"execute if score #t farm matches {t} run function trial:on")
            watch.append(f"execute if score #t farm matches {t+8} run function trial:off")
        for name, block in (("on", "redstone_block"), ("off", "air")):
            function(name, [f"setblock {X+dx} {Y} {Z+15} {block}" for dx in range(-8, 9)])
        tests = []
        for count in range(4):
            tests.append(f"execute if score #beds farm matches {count} run say FARM_VANILLA beds={count}")
        for dx in (-3, -2, -1):
            tests.append(f"execute unless block {X+dx} {Y} {Z-2} red_bed[part=head] run say FARM_VANILLA missing_bed={dx}")
        tests.append("execute as @e[type=iron_golem] at @s if entity @s[y=104,dy=3] run say FARM_VANILLA on_roof")
        for dx in (2, 3):
            for dz in range(-5, 6):
                tests.append(f"execute if items block {X+dx} {Y-4} {Z+dz} container.* iron_ingot "
                             "run scoreboard players set #iron farm 1")
        for dx in range(-8, 9):
            for dz in (25, 26):
                tests.append(f"execute if items block {X+dx} {Y-31} {Z+dz} container.* * "
                             "run scoreboard players set #loot farm 1")
        for name in ("scared", "golem", "mob", "iron", "loot"):
            tests.append(f"execute if score #{name} farm matches 1 run say FARM_VANILLA {name}=1")
        tests += ["execute " + " ".join(f"if score #{s} farm matches 1" for s in ("scared", "golem", "mob", "iron", "loot"))
                  + " run function trial:pass"]
        function("check", tests)
        for t in range(100, 1501, 100):
            watch.append(f"execute if score #t farm matches {t} run function trial:check")
        watch.append("execute if score #t farm matches 1500 if score #done farm matches 0 run say FARM_VANILLA_DONE FAIL")
        function("watch", watch)
        function("pass", ["scoreboard players set #done farm 1", "say FARM_VANILLA_DONE PASS"])


def run():
    reference.check_inputs()
    root = Path(tempfile.mkdtemp(prefix="vanilla-farm-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_farm")
    port = player_trial.configure_port(home)
    (home / "whitelist.json").write_text(json.dumps([dict(name=player_trial.NAME, uuid=str(player_trial.PLAYER))]),
                                         encoding="utf-8")
    install(home)
    log = root / "vanilla.log"
    with log.open("wb") as output:
        process = subprocess.Popen(["java", "-Xms512M", "-Xmx2G", "-XX:ActiveProcessorCount=5",
                                    "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true",
                                    "-jar", reference.VANILLA, "--nogui"], cwd=home,
                                   stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        try:
            confirmations = player_trial.connect(log, port, "observe", process, marker="FARM_VANILLA_DONE ", timeout=130)
            if confirmations < 2:
                raise RuntimeError("未确认抵达观察点")
        finally:
            if process.poll() is None:
                try:
                    process.communicate(b"stop\n", timeout=90)
                finally:
                    if process.poll() is None:
                        process.kill()
                        process.wait()
    lines = log.read_text(encoding="utf-8", errors="replace")
    for line in lines.splitlines():
        if "FARM_VANILLA" in line:
            print(line)
    if (process.returncode or storage_trial.has_errors(lines) or "unexpected error" in lines
            or "Stopping server" not in lines or lines.count("FARM_VANILLA_DONE PASS") != 1):
        raise RuntimeError(f"原版农场没有完成 {log}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accept-eula", action="store_true")
    if not parser.parse_args().accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    run()
