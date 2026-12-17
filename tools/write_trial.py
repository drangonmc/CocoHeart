"""在四个独立的临时世界中途结束熔炉移物后的玩家文件写入。用交付的原程序读回两次。"""
import argparse
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

import candidate
import item_trial
import player_trial
import reference
import storage_trial
import upstream

POINTS = ("partial", "forced", "rotated", "published")


def once(source, before, after):
    if source.count(before) != 1:
        raise ValueError("临时试验所需的写入位置已变化")
    return source.replace(before, after)


def classes(root, jar, data):
    cp = reference.unpack_classpath(jar, root / "compiled", data["serverSha256"], "CocoHeart")
    overlay = root / "fixture"
    overlay.mkdir()
    guard = reference.ROOT / "verification/interrupt/WritePause.java"
    helper = "cn.hotcoco.cocoheart.verify.WritePause"
    core = reference.ROOT / "core/src/main/java/cn/hotcoco/cocoheart/storage/SaveFile.java"
    text = core.read_text("utf8")
    for name, boundary in [
            ("forced", "file.force(true);"),
            ("rotated", "rotate(target, backup);"),
            ("published", "Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);")]:
        text = once(text, boundary, boundary + f'\n            {helper}.pause(temporary, "{name}");')
    save = overlay / core.name
    save.write_text(text, "utf8")
    # 上游压缩器和文件选项保持原样。只把这笔玩家档的第一块压缩数据截到一半。
    original = upstream.FOLDER / "folia-server/src/minecraft/java/net/minecraft/nbt/NbtIo.java"
    text = original.read_text("utf8")
    key = "OutputStream bufferedOut = new BufferedOutputStream(out);\n        ) {\n            writeCompressed(tag, bufferedOut);"
    text = once(text, key, key.replace("BufferedOutputStream(out)", f"BufferedOutputStream({helper}.watch(file, out))"))
    nbt = overlay / original.name
    nbt.write_text(text, "utf8")
    subprocess.run(["javac", "--release", "25", "-encoding", "UTF-8", "-proc:none", "-d", overlay,
                    "-cp", cp, save, nbt, guard], check=True)
    return str(overlay) + os.pathsep + cp


def interrupt(home, cp, point):
    port = player_trial.configure_port(home)
    log = home.parent / "write.log"
    cmd = ["java", "-Xmx2500M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false", "-Dterminal.ansi=false",
           "-Dcocoheart.items=recipe-player", "-Dtrial.writePoint=" + point]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as out:
        process = subprocess.Popen([*cmd, "-cp", cp, "org.bukkit.craftbukkit.Main", "--nogui"], cwd=home,
                                   stdin=subprocess.PIPE, stdout=out, stderr=subprocess.STDOUT)
        try:
            item_trial.play(process, "recipe-player", port, log, False, write_point=point)
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
    text = log.read_text("utf8", errors="replace")
    if (storage_trial.has_errors(text) or "Stopping server" in text or "ITEM_TRIAL_DONE recipe-player" in text
            or "generated an exception" in text or "Loading CocoHeart " not in text):
        raise ValueError(f"未命中中断条件 {log}")
    names = re.findall(r"TRIAL_WRITE_POINT " + point + r" (\.cocoheart-[0-9]+\.tmp)", text)
    if len(names) != 1:
        raise ValueError(f"未观察到指定临时档 {log}")
    return item_trial.parse_result(log, "recipe-player"), names[0]


def scenario(root, jar, cp, seed, point):
    home = root / point / "test"
    shutil.copytree(root / "initial/test", home)
    folder = home / "cocoheart_trial_items/players/data"
    primary = folder / (str(item_trial.profile("CocoA")) + ".dat")
    backup = primary.with_name(primary.name + "_old")
    old = primary.read_bytes()
    before, name = interrupt(home, cp, point)
    temp = folder / name
    if (primary.read_bytes() != old) != (point == "published") or temp.exists() == (point == "published"):
        raise ValueError("正式文件替换时间不符")
    if point in ("rotated", "published") and backup.read_bytes() != old:
        raise ValueError("上一代档案不符")
    raw = (temp if temp.exists() else primary).read_bytes()
    if not raw:
        raise ValueError("没有写入数据")
    try:
        gzip.decompress(raw)
        complete = True
    except EOFError:
        complete = False
    if complete == (point == "partial"):
        raise ValueError("压缩档完整性与中断点不符")
    results = []
    for step in ("read", "again"):
        state = item_trial.run_phase(home, jar, "CocoHeart", "read", False, log_name=step)
        errors = item_trial.compare({"seed": seed, "recipe-player": before, "read": state}, "recipe-player")
        if errors or before["items"] != state["items"] or before["worlds"] != state["worlds"]:
            raise ValueError(f"物品归属不符 {point} {errors}")
        if temp.exists() or any(folder.glob(".cocoheart-*.tmp")):
            raise ValueError("临时文件未清理")
        results.append(state["sha256"])
    data = dict(point=point, complete=complete, bytesWritten=len(raw), replaced=point == "published",
                parcels=before["items"], writeLog=before["sha256"], readLogs=results)
    (home.parent / "report.json").write_text(json.dumps(data, indent=2) + "\n", "utf8")
    print("CUT_RESULT", point, len(raw), complete, len(before["items"]), flush=True)
    return data


def run(args):
    jar, data = candidate.verified_jar(args.candidate)
    upstream.verify()
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="writing-", dir=reference.WORK))
    print(root, flush=True)
    cp = classes(root, jar, data)
    home = root / "initial/test"
    item_trial.prepare(home)
    (home / "recipe.trial").touch()
    seed = item_trial.run_phase(home, jar, "CocoHeart", "seed", False)
    result = dict(program=hashlib.sha256(jar.read_bytes()).hexdigest(), cases=[])
    for point in args.point or POINTS:
        result["cases"].append(scenario(root, jar, cp, seed, point))
    (root / "report.json").write_text(json.dumps(result, indent=2) + "\n", "utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--point", nargs="+", choices=POINTS)
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认游戏协议")
    run(args)
