"""只在本机新建的白名单试验世界使用独立的官方 26.3 图形客户端。"""
import argparse
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import tempfile
import threading
import time

import actions_trial
import item_trial
import player_trial
import reference
import region_trial
import velocity_trial
import world_trial


def checked(path, sha):
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha1").hexdigest() != sha:
            raise ValueError("文件校验失败 " + path.name)
    return path


def client_files(root):
    manifest = checked(root / "26.3.json", reference.BASE["mojang"]["manifestSha1"])
    version = json.loads(manifest.read_text("utf8"))
    folder = root / "game-files"
    paths = [checked(folder / "client.jar", version["downloads"]["client"]["sha1"])]
    for lib in version["libraries"]:
        if not any(r.get("os", {}).get("name", "windows") == "windows" for r in lib.get("rules", [{}])):
            continue
        if any(k in lib["name"] for k in ["natives-windows-arm64", "natives-windows-x86"]):
            continue
        info = lib["downloads"]["artifact"]
        paths.append(checked(folder / "libraries" / info["path"], info["sha1"]))
    assets = folder / "assets"
    index = version["assetIndex"]
    doc = checked(assets / "indexes" / (index["id"] + ".json"), index["sha1"])
    for obj in json.loads(doc.read_text("utf8"))["objects"].values():
        h = obj["hash"]
        checked(assets / "objects" / h[:2] / h, h)
    return version, os.pathsep.join(map(str, paths)), assets


def bridge(listener, port, stop, down, problems):
    try:
        listener.settimeout(1)
        while not stop.is_set():
            try:
                conn, _ = listener.accept()
                break
            except socket.timeout:
                continue
        else:
            return
        with conn, socket.create_connection(("127.0.0.1", port), timeout=15) as dest:
            def send_upstream():
                try:
                    actions_trial.relay(conn, dest, stop)
                except OSError as exc:
                    if not stop.is_set():
                        problems.append(type(exc).__name__)
            upstream = threading.Thread(target=send_upstream, daemon=True)
            upstream.start()
            try:
                actions_trial.relay(dest, conn, stop, down)
            finally:
                stop.set()
                upstream.join(timeout=3)
                if upstream.is_alive():
                    problems.append("upstream")
    except OSError as exc:
        if not stop.is_set():
            problems.append(type(exc).__name__)


def customer(root, port, version, cp, assets, process, log, stop):
    folder = root / "client"
    folder.mkdir()
    (folder / "options.txt").write_text(
        "onboardAccessibility:false\nskipMultiplayerWarning:true\npauseOnLostFocus:false\n"
        "renderDistance:8\nsimulationDistance:5\nmaxFps:60\nsoundCategory_master:0.0\n", "utf8")
    methods = ["net.minecraft.client.multiplayer.ClientPacketListener::" + name for name in
               ("handleLevelChunkWithLight", "handleChunkBatchFinished", "handleMovePlayer")]
    methods.append("net.minecraft.client.renderer.LevelRenderer::render")
    (folder / "client.jfc").write_text(
        '<configuration version="2.0" label="Local"><event name="jdk.MethodTrace">'
        '<setting name="enabled">true</setting><setting name="filter">' + ";".join(methods)
        + '</setting><setting name="threshold">0 ms</setting><setting name="stackTrace">false</setting>'
          '</event></configuration>', "utf8")
    # 仅使用隔离服的临时身份。既不读取启动器账户，也不传递用户访问令牌。
    cmd = ["java", "-Xmx2G", "-XX:ActiveProcessorCount=5", "--enable-native-access=ALL-UNNAMED",
           "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED", "-XX:StackShadowPages=32",
           "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true",
           "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + str(folder / "natives"),
           "-XX:StartFlightRecording=name=client,settings=client.jfc",
           "-cp", cp, version["mainClass"], "--username", "CocoView", "--uuid", str(item_trial.profile("CocoView")),
           "--accessToken", "0", "--version", "26.3", "--gameDir", str(folder), "--assetsDir", str(assets),
           "--assetIndex", version["assetIndex"]["id"], "--width", "720", "--height", "420",
           "--quickPlayMultiplayer", "127.0.0.1:" + str(port)]
    with (root / "client.log").open("wb") as output:
        client = subprocess.Popen(cmd, cwd=folder, stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 150
            while time.monotonic() < deadline:
                text = log.read_text("utf8", errors="replace")
                if "AVATAR_DONE " in text:
                    break
                if client.poll() is not None or process.poll() is not None or "CocoView lost connection" in text:
                    raise RuntimeError("图形试验中断 " + str(root))
                time.sleep(.2)
            else:
                raise TimeoutError("等待图形客户端 " + str(root))
            subprocess.run(["jcmd", str(client.pid), "JFR.dump", "name=client",
                            "filename=" + str(root / "client.jfr")], check=True, timeout=25, capture_output=True)
        finally:
            stop.set()
            if client.poll() is None:
                client.terminate()
                client.wait(timeout=20)


def count_frames(root, begin, end):
    raw = subprocess.check_output(["jfr", "print", "--json", "--events", "jdk.MethodTrace", "--stack-depth", "0",
                                   root / "client.jfr"], timeout=60)
    rows = [event["values"] for event in json.loads(raw)["recording"]["events"]]
    # 线程在运行中会改名。用实际执行世界绘制的线程编号，避免把网络线程的同一包算两次。
    renderer, = {row["eventThread"]["javaThreadId"] for row in rows if row["method"]["name"] == "render"}
    frames = []
    results = {}
    for row in rows:
        if row["eventThread"]["javaThreadId"] != renderer:
            continue
        timestamp = datetime.fromisoformat(row["startTime"].replace("Z", "+00:00")).timestamp() * 1000
        if begin <= timestamp <= end:
            name = row["method"]["name"]
            results[name] = results.get(name, 0) + 1
            if name == "render":
                frames.append(timestamp)
    frames.sort()
    if len(frames) > 1:
        gaps = sorted(b - a for a, b in zip(frames, frames[1:]))
        results["p95IntervalMs"] = round(gaps[(len(gaps) - 1) * 95 // 100], 2)
        results["longestIntervalMs"] = round(max(gaps), 2)
    return results


def run(args):
    if os.name != "nt" or reference.VERSION != "26.3":
        raise RuntimeError("仅验证 Windows x64 与 26.3")
    server, brand = region_trial.select_server(args.candidate)
    version, cp, assets = client_files(args.files.resolve())
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="avatar-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "avatar")
    (home / "whitelist.json").write_text(json.dumps([dict(name="CocoView", uuid=str(item_trial.profile("CocoView")))]), "utf8")
    backend = player_trial.configure_port(home)
    prop = home / "server.properties"
    text = prop.read_text("utf8").replace("view-distance=3", "view-distance=8")
    if args.compressed:
        text = text.replace("network-compression-threshold=-1", "network-compression-threshold=256")
    prop.write_text(text, "utf8")
    downstream, problems = [], []

    def watch(log, process):
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline and process.poll() is None:
            state = log.read_text("utf8", errors="replace")
            if "Done (" in state and f"127.0.0.1:{backend}" in state:
                break
            time.sleep(.2)
        else:
            raise RuntimeError("未确认本机游戏端口")
        with velocity_trial.local_proxy(root, args.velocity, backend, args.compressed) as port, socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            listener.listen()
            stop = threading.Event()
            thread = threading.Thread(target=bridge, args=(listener, port, stop, downstream, problems), daemon=True)
            thread.start()
            try:
                customer(root, listener.getsockname()[1], version, cp, assets, process, log, stop)
            finally:
                stop.set()
                thread.join(timeout=5)
            if thread.is_alive() or problems:
                raise RuntimeError("转发未正常结束")

    lines = region_trial.launch(home, server, brand, "avatar", False, marker="AVATAR_DONE ", session=watch)
    begin, = re.findall(r"AVATAR_START (\d+)", lines)
    (end, dx, dz, moves), = re.findall(r"AVATAR_END (\d+) dx=(-?\d+) dz=(-?\d+) moves=(\d+)", lines)
    data = count_frames(root, int(begin), int(end))
    samples = re.findall(r"AVATAR_SAMPLE (\d+) (\d+) (-?\d+) (-?\d+) (\d+)", lines)
    proxy = (root / "proxy.log").read_text("utf8", errors="replace")
    if "CocoView -> lobby has connected" not in proxy or not downstream:
        raise RuntimeError("缺少代理接入证据")
    if not (root / "client.jfr").is_file() or not any("has connected" in line for line in proxy.splitlines()):
        raise ValueError("没有确认客户端记录")
    report = dict(program=hashlib.sha256(server.read_bytes()).hexdigest(), client=version["downloads"]["client"]["sha1"],
                  velocity=velocity_trial.SHA256, compressed=args.compressed, counts=data,
                  millis=int(end)-int(begin), x=int(dx), z=int(dz), moves=int(moves),
                  samples=[list(map(int, s)) for s in samples], speedWarnings=lines.count("moved too quickly!"))
    print("AVATAR", report, flush=True)
    (root / "report.json").write_text(json.dumps(report, indent=2), "utf8")
    if "AVATAR_DONE PASS" not in lines or len(samples) != 11 or not data.get("render") or not data.get("handleLevelChunkWithLight") or report["speedWarnings"]:
        raise ValueError("没有确认移动、客户端接收和世界绘制")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    program = parser.add_mutually_exclusive_group(required=True)
    program.add_argument("--candidate", type=Path)
    program.add_argument("--official", action="store_true")
    parser.add_argument("--velocity", type=Path, required=True)
    parser.add_argument("--files", type=Path, required=True, help="只读清单与已经按清单核对的官方程序目录")
    parser.add_argument("--compressed", action="store_true")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
