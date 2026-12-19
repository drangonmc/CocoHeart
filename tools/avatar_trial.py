"""只在本机新建的白名单试验世界使用独立的官方 26.3 图形客户端。"""
import argparse
from zipfile import ZipFile
import errno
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


class LinkStatus:
    def __init__(self):
        self.shutdown = threading.Event()
        self.failures = []
        self.closed = []

    def failed(self, error):
        expected = isinstance(error, (ConnectionAbortedError, ConnectionResetError, BrokenPipeError))
        if expected and self.shutdown.is_set():
            self.closed.append(type(error).__name__)
        else:
            self.failures.append(type(error).__name__)


class Downlink:
    """仅在人工断流对照中，暂停本地代理发往图形客户端的一段数据。"""
    def __init__(self):
        self.source = None
        self.stop = None
        self.signal = threading.Event()
        self.duration = None

    def recv(self, size):
        data = self.source.recv(size)
        if self.signal.is_set() and self.duration is None:
            start = time.monotonic()
            self.stop.wait(3.5)
            self.duration = round((time.monotonic() - start) * 1000)
        return data


def bridge(listener, port, stop, down, status, downlink):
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
                        status.failed(exc)
            upstream = threading.Thread(target=send_upstream, daemon=True)
            upstream.start()
            try:
                if downlink:
                    downlink.source, downlink.stop = dest, stop
                actions_trial.relay(downlink or dest, conn, stop, down)
            finally:
                stop.set()
                # 后端先关服时，另一方向也可能阻塞在读取。只结束这次试验连接的接收端。
                try:
                    conn.shutdown(socket.SHUT_RD)
                except OSError as error:
                    if error.errno not in (errno.ENOTCONN, 10057):
                        status.failed(error)
                upstream.join(timeout=5)
                if upstream.is_alive():
                    status.failures.append("upstream")
    except OSError as exc:
        if not stop.is_set():
            status.failed(exc)


def customer(root, port, version, cp, assets, process, log, stop, ground, downlink, stop_online, status, args):
    folder = root / "client"
    folder.mkdir()
    (folder / "options.txt").write_text(
        "onboardAccessibility:false\nskipMultiplayerWarning:true\npauseOnLostFocus:false\n"
        "renderDistance:8\nsimulationDistance:5\nmaxFps:60\nsoundCategory_master:0.0\n", "utf8")
    if args.no_fade:
        with (folder / "options.txt").open("a", encoding="utf8") as options:
            options.write("chunkSectionFadeInTime:0.0\n")
    methods = ["net.minecraft.client.multiplayer.ClientPacketListener::" + name for name in
               ("handleLevelChunkWithLight", "handleChunkBatchFinished", "handleMovePlayer")]
    methods.append("net.minecraft.client.renderer.LevelRenderer::render")
    methods.append("net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl::handleCompression")
    (folder / "client.jfc").write_text(
        '<configuration version="2.0" label="Local"><event name="jdk.MethodTrace">'
        '<setting name="enabled">true</setting><setting name="filter">' + ";".join(methods)
        + '</setting><setting name="threshold">0 ms</setting><setting name="stackTrace">false</setting>'
          '</event></configuration>', "utf8")
    # 仅使用隔离服的临时身份。既不读取启动器账户，也不传递用户访问令牌。
    main = version["mainClass"]
    if ground:
        (folder / "flat-probe.trial").touch()
        probe = root / "client-probe"
        subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-d", probe, "-cp", cp,
                        reference.ROOT / "verification/client/ViewProbe.java"], check=True)
        cp = str(probe) + os.pathsep + cp
        main = "cn.hotcoco.cocoheart.verify.ViewProbe"
    cmd = ["java", "-Xmx2G", "-XX:ActiveProcessorCount=5", "--enable-native-access=ALL-UNNAMED",
           "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED", "-XX:StackShadowPages=32",
           "-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true",
           "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + str(folder / "natives"),
           "-XX:StartFlightRecording=name=client,settings=client.jfc",
           "-cp", cp, main, "--username", "CocoView", "--uuid", str(item_trial.profile("CocoView")),
           "--accessToken", "0", "--version", "26.3", "--gameDir", str(folder), "--assetsDir", str(assets),
           "--assetIndex", version["assetIndex"]["id"], "--width", "720", "--height", "420",
           "--quickPlayMultiplayer", "127.0.0.1:" + str(port)]
    if args.frames:
        if args.natural:
            cmd.insert(1, "-Dcocoheart.naturalTrial=true")
        (folder / "frame-check.trial").touch()
        source = reference.ROOT / "verification/client"
        subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-d", probe, "-cp", cp,
                        source / "FrameEnd.java", source / "FramePixels.java"], check=True)
        agent = folder / "capture.jar"
        name = "cn/hotcoco/cocoheart/verify/FrameEnd.class"
        with ZipFile(agent, "x") as bundle:
            bundle.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nPremain-Class: cn.hotcoco.cocoheart.verify.FrameEnd\r\n\r\n")
            bundle.write(probe / name, name)
        cmd.insert(1, "-javaagent:" + str(agent))
    with (root / "client.log").open("wb") as output:
        client = subprocess.Popen(cmd, cwd=folder, stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 150
            while time.monotonic() < deadline:
                text = log.read_text("utf8", errors="replace")
                if downlink and "AVATAR_SAMPLE 20 " in text:
                    downlink.signal.set()
                if "AVATAR_DONE " in text:
                    break
                if client.poll() is not None or process.poll() is not None or "CocoView lost connection" in text:
                    raise RuntimeError("图形试验中断 " + str(root))
                time.sleep(.2)
            else:
                raise TimeoutError("等待图形客户端 " + str(root))
            if stop_online:
                if "CocoView lost connection" in text:
                    raise ValueError("关服前已失去客户端")
                status.shutdown.set()
                process.stdin.write(b"stop\n")
                process.stdin.flush()
                process.wait(timeout=100)
                time.sleep(1)
            subprocess.run(["jcmd", str(client.pid), "JFR.dump", "name=client",
                            "filename=" + str(root / "client.jfr")], check=True, timeout=25, capture_output=True)
            if ground:
                status.shutdown.set()
                (folder / "done.trial").touch()
                if client.wait(timeout=35):
                    raise RuntimeError("客户端未正常关闭")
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
    results = dict(loginCompression=0, networkBatches=0, preflightTerrain=0, preflightMoves=0)
    for row in rows:
        timestamp = datetime.fromisoformat(row["startTime"].replace("Z", "+00:00")).timestamp() * 1000
        name = row["method"]["name"]
        if name == "handleCompression":
            results["loginCompression"] += 1
        if row["eventThread"]["javaThreadId"] != renderer:
            if name == "handleChunkBatchFinished" and begin <= timestamp <= end:
                results["networkBatches"] += 1
            continue
        if timestamp < begin:
            if name == "handleLevelChunkWithLight":
                results["preflightTerrain"] += 1
            if name == "handleMovePlayer":
                results["preflightMoves"] += 1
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


def ground_report(text, begin, end, control):
    records = re.findall(r"GROUND (\d+) (-?\d+) (-?\d+) (\w+) (true|false) (true|false) (\d+) (\d+)", text)
    result = dict(samples=0, control=0, controlDetected=0, edge=0, missing=0, pending=0, different=0, clear=0)
    points = []
    for stamp, x, z, block, visible, ready, green, lag in records:
        if not begin <= int(stamp) <= end:
            continue
        x, z, green = int(x), int(z), int(green)
        result["samples"] += 1
        if control and 900 <= x < 924 and 4 <= z < 12:
            result["control"] += 1
            if green <= 10 and block == "air":
                result["controlDetected"] += 1
            continue
        if control and 891 <= x < 933 and -5 <= z < 21:
            result["edge"] += 1
            continue
        if green >= 40:
            key = "clear"
        elif block == "absent":
            key = "missing"
        elif visible != "true" or ready != "true":
            key = "pending"
        else:
            key = "different"
        result[key] += 1
        if key != "clear":
            points.append([int(stamp) - begin, x, z, block, visible, ready, green, int(lag)])
    result["exceptions"] = points
    return result


def frame_report(text, begin, end):
    frames = {}
    missed_frames = set()
    def missed(table, key):
        table[key] = table.get(key, 0) + 1

    result = dict(clear=0, partial=0, boundary=0, absent=0, pending=0, fading=0, other=0,
                  blocked=0, redConfirmed=0, air=0, openConfirmed=0, frames=0, anomalies=[], drawn=0, missingDraw={}, edgeMissingDraw={})
    for line in text.splitlines():
        if "FRAME_PROBE " not in line:
            continue
        row = line.split("FRAME_PROBE ", 1)[1].split()
        frame, stamp, spot, cx, cz = map(int, row[:5])
        if not begin <= stamp <= end:
            continue
        label, visible, built = row[5:8]
        fade, light = map(int, row[8:10])
        edge = row[10] == "true"
        green, red, g, blue, lag, duration = map(int, row[11:17])
        if len(row) not in (17, 19):
            raise ValueError("画面样本格式不符")
        neighbours, draw_fade = map(int, row[17:]) if len(row) == 19 else (-1, -2)
        if len(row) == 19:
            if not 0 <= neighbours <= 8 or not -1 <= draw_fade <= 100:
                raise ValueError("邻区数量或绘制状态超出范围")
            result["drawSamples"] = result.get("drawSamples", 0) + 1
            if draw_fade >= 0:
                result["drawn"] += 1
            else:
                # 框跨界时，中心区段仍有可核对的状态。单独统计，不把整框像素当作纯色地面。
                reason = (label if label in ("absent", "air", "outside", "unresolved") else
                          "missingNeighbours" if neighbours < 8 else "waiting")
                missed(result["missingDraw"], reason)
                missed_frames.add(frame)
                if edge or label == "outside":
                    missed(result["edgeMissingDraw"], reason)
        if not (0 <= spot < 5 and 0 <= green <= 25 and 0 <= lag < 10000):
            raise ValueError("像素位置、数量或回读延迟异常")
        batch = frames.setdefault(frame, {})
        if spot in batch:
            raise ValueError("重复记录同一个画面位置")
        batch[spot] = stamp
        if label == "ridge" and not edge:
            result["raised"] = result.get("raised", 0) + 1
        if edge or label == "outside":
            key = "boundary"
        elif label == "occluded":
            key = "blocked"
            result["redConfirmed"] += int(red > g + 25 and red > blue + 25)
        elif label == "air":
            key = "air"
            result["openConfirmed"] += int(green < 5)
        elif label in ("natural", "unresolved"):
            # 自然地形没有规定的地面颜色。只核对命中、绘制和淡入，不宣称像素全部正确。
            if label == "unresolved":
                key = "unresolved"
            elif draw_fade == -1:
                key = "pending"
            elif 0 <= draw_fade < 100:
                key = "fading"
            else:
                key = "natural"
            result.setdefault(key, 0)
        elif green == 25 and label in ("lime", "ridge"):
            key = "clear"
        elif label == "absent":
            key = "absent"
        elif draw_fade == -1 or (draw_fade == -2 and (built != "true" or visible != "true")):
            key = "pending"
        elif 0 <= (draw_fade if draw_fade >= 0 else fade) < 100:
            key = "fading"
        elif green:
            key = "partial"
        else:
            key = "other"
        result[key] += 1
        if key not in ("clear", "natural"):
            result["anomalies"].append([frame, stamp-begin, spot, cx, cz, key, label, visible, built,
                                         fade, light, green, red, g, blue, lag, duration, neighbours, draw_fade])
    if any(len(group) != 5 or len(set(group.values())) != 1 for group in frames.values()):
        raise ValueError("同一画面缺采样点或时间不一致")
    result["frames"] = len(frames)
    if "drawSamples" in result and (result["drawSamples"] != len(frames) * 5
                                    or result["drawn"] + sum(result["missingDraw"].values()) != result["drawSamples"]):
        raise ValueError("绘制样本缺失或混用了旧版记录")
    result["missingDrawFrames"] = len(missed_frames)
    return result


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
    if args.ground:
        (home / "ground.trial").touch()
        if args.hole:
            (home / "hole.trial").touch()
        terrain = dict(biome="minecraft:plains", layers=[dict(block="minecraft:lime_concrete", height=1)])
        text = re.sub(r"(?m)^generator-settings=.*$", "generator-settings=" + json.dumps(terrain), text)
    if args.natural:
        (home / "natural.trial").touch()
        if args.high:
            (home / "high.trial").touch()
        text = text.replace("level-type=minecraft:flat", "level-type=minecraft:normal")
        text = re.sub(r"(?m)^generator-settings=.*$", "generator-settings={}", text)
        if "level-type=minecraft:normal" not in text:
            raise ValueError("未确认自然世界生成设置")
    backend_zip = args.compressed or args.backend_only
    client_zip = args.compressed or args.client_only
    if args.relief:
        (home / "relief.trial").touch()
    if args.cover:
        (home / "cover.trial").touch()
    if args.turn:
        (home / "turn.trial").touch()
    if args.settle:
        (home / "settle.trial").touch()
    if backend_zip:
        text = text.replace("network-compression-threshold=-1", "network-compression-threshold=256")
    prop.write_text(text, "utf8")
    downstream, status = [], LinkStatus()
    downlink = Downlink() if args.pause else None

    def watch(log, process):
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline and process.poll() is None:
            state = log.read_text("utf8", errors="replace")
            if "Done (" in state and f"127.0.0.1:{backend}" in state:
                break
            time.sleep(.2)
        else:
            raise RuntimeError("未确认本机游戏端口")
        with velocity_trial.local_proxy(root, args.velocity, backend, client_zip) as port, socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            listener.listen()
            stop = threading.Event()
            thread = threading.Thread(target=bridge, args=(listener, port, stop, downstream, status, downlink), daemon=True)
            thread.start()
            try:
                customer(root, listener.getsockname()[1], version, cp, assets, process, log, stop, args.ground, downlink, args.stop_online, status, args)
            finally:
                stop.set()
                thread.join(timeout=8)
            if thread.is_alive() or status.failures:
                raise RuntimeError(f"转发未正常结束 alive={thread.is_alive()} problems={status.failures}")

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
    if args.frames:
        report["pixels"] = frame_report((root / "client.log").read_text("utf8", errors="replace"), int(begin), int(end))
        if args.natural:
            report["altitude"] = 158 if args.high else 112
        report.update(natural=args.natural, noFade=args.no_fade, cover=args.cover, hole=args.hole, relief=args.relief)
    elif args.ground:
        report["ground"] = ground_report((root / "client.log").read_text("utf8", errors="replace"),
                                         int(begin), int(end), args.hole)
    client_log = (root / "client.log").read_text("utf8", errors="replace")
    if args.stop_online and not ("Client disconnected" in client_log and "Stopping!" in client_log
                                 and "has disconnected" in proxy and "Saved all worlds" in lines):
        raise RuntimeError("在线关服缺少断开、保存或客户端退出记录")
    report.update(settled=args.settle, afterStopClosures=status.closed, activeStop=args.stop_online, clientZip=client_zip, backendZip=backend_zip,
                  proxyErrors=sum("ERROR" in s for s in proxy.splitlines()),
                  otherClientErrors=sum("/ERROR]" in s and not any(w in s for w in
                      ("Failed to fetch user properties", "Failed to fetch Realms feature flags")) for s in client_log.splitlines()))
    if args.turn:
        cameras = re.findall(r"CAMERA (\d+) (-?\d+) (-?\d+) (true|false) (true|false)", client_log)
        report["orientation"] = dict(
            before=sum(int(t) < int(begin) and int(p) < 0 and c == "true" and f == "false" for t,y,p,c,f in cameras),
            after=sum(int(t) < int(begin) and int(p) == 38 and c == f == "true" for t,y,p,c,f in cameras),
            east=sum(int(begin) <= int(t) <= int(end) and int(y) == -90 for t,y,p,c,f in cameras),
            south=sum(int(begin) <= int(t) <= int(end) and int(y) == 0 for t,y,p,c,f in cameras))
    if downlink:
        report["downlinkDelayMs"] = downlink.duration
    print("AVATAR", {k: v for k, v in report.items() if k != "pixels"}, flush=True)
    (root / "report.json").write_text(json.dumps(report, indent=2), "utf8")
    if args.turn and not all(report["orientation"].values()):
        raise ValueError("镜头转向或地面可见性对照不完整")
    if bool(data["loginCompression"]) != client_zip or not data["preflightTerrain"] or not data["preflightMoves"]:
        raise ValueError("登录期间压缩或地形接收记录不完整")
    if report["otherClientErrors"] or report["proxyErrors"]:
        raise ValueError("客户端或代理有额外错误，请查看隔离日志")
    if downlink and (downlink.duration is None or downlink.duration < 3500):
        raise ValueError("未取得完整断流记录")
    if "AVATAR_DONE PASS" not in lines or len(samples) != 11 or not data.get("render") or not data.get("handleLevelChunkWithLight") or report["speedWarnings"]:
        raise ValueError("没有确认移动、客户端接收和世界绘制")
    if args.frames:
        result = report["pixels"]
        if args.natural and ("AVATAR_NATURAL" not in lines or result.get("natural", 0) < 25):
            raise ValueError("缺少自然地形命中对照")
        if args.relief and ("AVATAR_RELIEF 42" not in lines or result.get("raised", 0) < 20):
            raise ValueError("未验证起伏地形")
        if result.get("drawSamples") != result["frames"] * 5 or not result.get("drawn"):
            raise ValueError("本次没有可靠的绘制清单记录")
        if result["frames"] < 50 or (args.cover and result["redConfirmed"] < 3) or (args.hole and result["openConfirmed"] < 3):
            raise ValueError("没有足够的同帧样本或未识别对照物")
        if (any(result.get(key) for key in ("absent", "pending", "fading", "other", "partial", "unresolved"))
                or any(result["edgeMissingDraw"].get(k) for k in ("absent", "missingNeighbours", "waiting", "unresolved"))):
            raise ValueError("完整地面出现异常，保留同帧测量")
    elif args.ground:
        result = report["ground"]
        if result["samples"] < 50 or (args.hole and result["controlDetected"] < 2):
            raise ValueError("图像采样或已知缺口不足")
        if result["exceptions"]:
            raise ValueError("地面颜色出现异常，需对照原始记录")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    program = parser.add_mutually_exclusive_group(required=True)
    program.add_argument("--candidate", type=Path)
    program.add_argument("--official", action="store_true")
    parser.add_argument("--velocity", type=Path, required=True)
    parser.add_argument("--files", type=Path, required=True, help="只读清单与已经按清单核对的官方程序目录")
    parser.add_argument("--relief", action="store_true", help="用 42 个区块的起伏地面验证两段转向")
    parser.add_argument("--frames", action="store_true", help="仅给本次试验客户端加装内存中的帧末观察器")
    parser.add_argument("--cover", action="store_true", help="使用红色遮挡条作阳性对照")
    parser.add_argument("--no-fade", action="store_true", help="只在临时客户端关闭区块淡入")
    parser.add_argument("--high", action="store_true", help="自然地形的高空对照，起点从 112 提升到 158")
    parser.add_argument("--natural", action="store_true", help="使用固定种子的自然地形，单列未命中的视线")
    parser.add_argument("--ground", action="store_true", help="在独立客户端采样试验地面，不读取桌面")
    parser.add_argument("--pause", action="store_true", help="图形试验中额外暂停下行 3.5 秒，保留所有失败记录")
    parser.add_argument("--hole", action="store_true", help="只在地面对照中移除两块试验地面")
    parser.add_argument("--settle", action="store_true", help="等起点地形稳定后再低头")
    parser.add_argument("--turn", action="store_true", help="先原地低头，再在第二段转动实际镜头")
    parser.add_argument("--stop-online", action="store_true", help="保持客户端连接，先停试验服")
    compression = parser.add_mutually_exclusive_group()
    compression.add_argument("--compressed", action="store_true")
    compression.add_argument("--client-only", action="store_true", help="只在客户端至代理一段压缩")
    compression.add_argument("--backend-only", action="store_true", help="只在代理至游戏服一段压缩")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    args = parser.parse_args()
    if args.high and not args.natural:
        parser.error("--high 仅供自然地形对照")
    if args.natural and (not args.frames or args.hole or args.cover or args.relief):
        parser.error("--natural 需要 --ground --frames，不能混用预设地形")
    if args.relief and (not args.frames or args.cover or args.hole):
        parser.error("--relief 只用于独立帧末地形对照")
    if args.frames and not args.ground or (args.no_fade or args.cover) and not args.frames or args.cover and args.hole:
        parser.error("帧末试验需 --ground --frames，遮挡和空洞须分开")
    if args.settle and not args.turn:
        parser.error("--settle 配合 --turn 使用")
    if (args.turn or args.stop_online) and not args.ground:
        parser.error("转向和在线关服需要地面采样")
    if args.pause and (not args.ground or args.hole):
        parser.error("--pause 只用于无预设空洞的地面组")
    if args.hole and not args.ground:
        parser.error("--hole 仅用于 --ground")
    run(args)
