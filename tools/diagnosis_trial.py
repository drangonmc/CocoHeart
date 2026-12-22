"""只在新建目录启动独立的日志诊断入口，不允许下载、启动游戏或改写输入。"""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile

import candidate
import legacy_trial
import reference


def probe(jar, home, args, code, expected):
    before = {p.relative_to(home): (legacy_trial.sha(p), p.stat().st_mtime_ns)
              for p in home.rglob("*") if p.is_file()}
    result = subprocess.run(["java", "-Xmx96M", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                             "-Dcocoheart.offline=true", "-jar", str(jar), "--diagnose", *args],
                            cwd=home, capture_output=True, encoding="utf8", timeout=20)
    text = result.stdout + result.stderr
    if result.returncode != code or not all(word in text for word in expected):
        raise ValueError(f"日志诊断输出不符，返回 {result.returncode}，需要 {code} 与 {expected}")
    if any(word in text for word in ("PrivatePilot", "CocoHidden", "192.0.2.", "sketch-secret", "not-a-real-user",
                                     "never-echo-path", "NoClassDefFoundError", "Downloading", "Starting minecraft server")):
        raise ValueError("不应回显原始内容或启动游戏")
    after = {p.relative_to(home): (legacy_trial.sha(p), p.stat().st_mtime_ns)
             for p in home.rglob("*") if p.is_file()}
    if before != after or any(p.is_dir() and p.name != "logs" for p in home.rglob("*")):
        raise ValueError("诊断不应改变目录或文件")
    return dict(code=code, lines=len(text.splitlines()))


def run(folder):
    jar, data = candidate.verified_jar(folder)
    check_logs(jar, data["sha256"])


def check_logs(jar, program):
    root = Path(tempfile.mkdtemp(prefix="owner-log-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "empty"
    home.mkdir()
    result = {}
    result["missing"] = probe(jar, home, [], 2, ["没有可读"])
    result["arguments"] = probe(jar, home, ["--check"], 1, ["用法"])
    logs = home / "logs"
    logs.mkdir()
    ready = '[08:00:02] [Server thread/INFO]: Done (7.000s)! For help, type "help"\n'
    saved = "[08:00:04 INFO]: Saved all worlds\n"
    failed = "[08:00:03 ERROR]: CocoHeart: failed to save player data for PrivatePilot at 192.0.2.22\n"
    block_warning = "[08:00:03 WARN]: [net.minecraft.world.level.block.entity.BlockEntity] Serialization errors:\n"
    bad_item = ("minecraft:barrel // net.minecraft.world.level.block.entity.BarrelBlockEntity@BlockPos{x=10, y=66, z=6}: "
                "Failed to decode value 'sketch-secret' from field 'Items' at index 0': "
                "Unknown registry key in ResourceKey[minecraft:root / minecraft:item]: never-echo-path\n")
    path = logs / "latest.log"
    cases = [
        ("empty", "", 2, ["未确认开服完成", "未确认世界保存结束"]),
        ("live", ready, 2, ["找到开服完成", "未确认世界保存结束"]),
        ("complete", ready + saved, 0, ["未发现已识别的异常"]),
        ("secondBoot", ready + saved + "[08:00:05 INFO]: Starting minecraft server version 26.3\n", 2, ["未确认世界保存结束"]),
        ("secondNamedBoot", ready + saved + "[08:00:05 INFO]: [net.minecraft.server.dedicated.DedicatedServer] Starting minecraft server version 26.3\n", 2, ["未确认世界保存结束"]),
        ("namedSaved", ready + "[08:00:04 INFO]: [net.minecraft.server.MinecraftServer] Saved all worlds\n", 0, ["找到世界保存结束"]),
        ("foreignSaved", ready + "[08:00:04 INFO]: [OtherPlugin] Saved all worlds\n", 2, ["未确认世界保存结束"]),
        ("worldSummary", ready + "[08:00:03 ERROR]: [RegionShutdownThread] CocoHeart: one or more worlds failed to save\n" + saved, 3, ["世界保存出现异常"]),
        ("globalData", ready + "[08:00:03 ERROR]: [RegionShutdownThread] CocoHeart: global world data save failed; proceeding with player saves\n" + saved, 3, ["世界保存出现异常"]),
        ("chat", ready + "[08:00:03 INFO]: <PrivatePilot> CocoHeart: shutdown incomplete\n" + saved, 0, ["未发现已识别的异常"]),
        ("player", ready + failed*2 + saved, 3, ["玩家存档尚未确认", "相关日志 2 行", "08:00:03"]),
        ("recovery", "Caused by: java.io.IOException: CocoHeart: item recovery incomplete not-a-real-user\n", 3, ["物品恢复未完成"]),
        ("oldBarrel", ready + block_warning + bad_item * 2 + saved, 3, ["旧世界内容需要核对", "相关日志 2 行"]),
        ("plainChat", ready + "[08:00:03 INFO]: <PrivatePilot> " + bad_item + saved, 0, ["未发现已识别的异常"]),
        ("notAdjacent", ready + block_warning + "[08:00:04 INFO]: note\n" + bad_item + saved, 0, ["未发现已识别的异常"]),
        ("unknownBlock", "[08:00:03 ERROR]: Recoverable errors when loading section [0, 4, 0]: Unknown registry key sketch-secret\n", 3, ["旧世界内容需要核对"]),
        ("missingRegistry", "cn.hotcoco.cocoheart.storage.LegacyContent$ScanFailure: CocoHeart: legacy content check stopped before upgrade. Keep never-echo-path\n", 3, ["旧世界内容需要核对"]),
        ("migration", "Caused by: java.io.IOException: CocoHeart: legacy import stopped sketch-secret\n", 3, ["旧世界导入未完成"]),
        ("ban", "java.lang.IllegalStateException: CocoHeart: invalid user list never-echo-path\n", 3, ["名单读取失败"]),
        ("trade", "[08:00:03 WARN]: CocoHeart: trade checkpoint mismatch for PrivatePilot\n", 3, ["交易资料需要核对"]),
        ("permission", "[08:00:03 WARN]: CocoHeart: container protection unavailable, operation refused (CocoHidden)\n", 3, ["容器保护暂不可用"]),
        ("world", ready + "[08:00:03 ERROR]: CocoHeart: level.dat was not saved\n" + saved, 3, ["世界保存出现异常"]),
        ("tradeLogger", ready + "[08:00:03] [Region Scheduler Thread #1/WARN]: [cn.hotcoco.cocoheart.items.TradeGuard] CocoHeart: trade checkpoint mismatch for PrivatePilot\n" + saved, 3, ["交易资料需要核对", "08:00:03"]),
        ("accessLogger", ready + "[08:00:03 WARN]: [cn.hotcoco.cocoheart.protection.ContainerAccess] CocoHeart: container protection unavailable, operation refused (CocoHidden)\n" + saved, 3, ["容器保护暂不可用"]),
        ("journalLogger", ready + "[08:00:03 WARN]: [cn.hotcoco.cocoheart.items.ItemJournal] CocoHeart: incomplete final inventory write, using 1 complete batches\n" + saved, 3, ["物品恢复未完成"]),
        ("orderLogger", ready + "[08:00:03 WARN]: [cn.hotcoco.cocoheart.trade.TradeBook] CocoHeart: invalid stored item held for review PrivatePilot\n" + saved, 3, ["交易资料需要核对"]),
        ("shutdownLogger", ready + "[08:00:03 ERROR]: [io.papermc.paper.threadedregions.RegionShutdownThread] CocoHeart: failed to save 1 players at shutdown; check earlier errors\n" + saved, 3, ["玩家存档尚未确认"]),
        ("chunkLogger", ready + "[08:00:03 ERROR]: [ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager] CocoHeart: unsaved chunks remain in CocoHidden\n" + saved, 3, ["世界保存出现异常"]),
        ("unlabelledBlock", ready + "[08:00:03 WARN]: Serialization errors:\n" + bad_item + saved, 3, ["旧世界内容需要核对"]),
        ("shutdownShort", ready + "[08:00:03 ERROR]: [RegionShutdownThread] CocoHeart: failed to flush unloaded chunks for CocoHidden\n" + saved, 3, ["世界保存出现异常"]),
        ("chunkShort", ready + "[08:00:03 ERROR]: [ChunkHolderManager] CocoHeart: unsaved chunks remain in CocoHidden\n" + saved, 3, ["世界保存出现异常"]),
        ("foreignWarning", ready + "[08:00:03 WARN]: [OtherPlugin] CocoHeart: trade checkpoint mismatch for PrivatePilot\n" + saved, 0, ["未发现已识别的异常"]),
        ("foreignBlock", ready + "[08:00:03 WARN]: [OtherPlugin] Serialization errors:\n" + bad_item + saved, 0, ["未发现已识别的异常"]),
        ("infoLooksLikeAlert", ready + "[08:00:03 INFO]: [cn.hotcoco.cocoheart.trade.TradeBook] CocoHeart: trade checkpoint mismatch\n" + saved, 0, ["未发现已识别的异常"]),
        ("other", "[08:00:03] [Server thread/ERROR]: plugin=CocoHidden passwd=sketch-secret\n", 3, ["未分类错误"]),
        ("stall", "[08:00:03 ERROR]: [io.papermc.paper.threadedregions.FoliaWatchdogThread] Tick region located in world 'CocoHidden' around chunk '[96, 0]' has not responded in 5.9568962s:\n", 3, ["5.957 秒", "未响应"]),
        ("large", "x" * (8*1024*1024) + "\n" + ready + saved, 2, ["记录不完整"]),
        ("longLine", ready + "x" * 16385 + "\n" + saved, 2, ["记录不完整"]),
    ]
    for name, sample, code, expected in cases:
        path.write_bytes(sample.encode("utf8"))
        result[name] = probe(jar, home, [], code, expected)
    path = home / "never-echo-path 中文.log"
    path.write_text(failed, "utf8")
    result["explicit"] = probe(jar, home, [path.name], 3, ["玩家存档尚未确认"])
    (root / "report.json").write_text(json.dumps(dict(program=program, tests=result), indent=2) + "\n", "utf8")
    print("OWNER_LOG_OK", len(result), "readOnly=true")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args().candidate)
