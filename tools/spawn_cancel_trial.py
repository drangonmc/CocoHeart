"""真实 TP Spawn 回城指令。核对事件取消、改落点、后续冷却及玩家实际收到的消息。"""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

import cooldown_trial
import item_trial
import legacy_trial
import plugin_trial
import reference
import region_trial
import storage_trial

PREVIOUS = ("c84354ca611442a1e0856b608ef6b61cf6ef9aa504869646110a7934ab4d104d",
            "8a30b13843cae594f367e6b49e4e549e660682767728b6f109156567080f8ab1")


class Client(cooldown_trial.Client):
    def observe_play(self, kind, packet):
        super().observe_play(kind, packet)
        if kind == 124:
            text = packet.getvalue()
            if b"A teleport request is still pending" in text:
                self.seen.append("busy")
            if b"Teleport was not completed" in text:
                self.seen.append("blocked")
            if b"Teleport completed at another location" in text:
                self.seen.append("redirect")


def observe(log, proc, port):
    return legacy_trial.observe(log, proc, port, actors=("CocoWest",), client_type=Client,
                                ready="SPAWN_CANCEL_READY", done="SPAWN_CANCEL_DONE ", timeout=80)


def run(args):
    jar, brand = region_trial.select_server(args.candidate)
    digest = legacy_trial.sha(args.plugin)
    old = digest in PREVIOUS
    if not old and digest != "1ca390ff43603ac9038c4607901405f457e6002cb3e350002ced5c2a69025eb1":
        raise ValueError("未核对的插件文件")
    if args.queued and (old or args.busy or args.redirect):
        raise ValueError("排队重试仅核对新版的首次取消")
    if old and args.busy:
        raise ValueError("重复请求仅核对带有处理中提示的修订版")
    root = Path(tempfile.mkdtemp(prefix="cancel-spawn-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    home = root / "test"
    storage_trial.new_server(home, "cocoheart_trial_spawn_cancel")
    (home / "whitelist.json").write_text(json.dumps([dict(name="CocoWest", uuid=str(item_trial.profile("CocoWest")))]), "utf8")
    plugins = home / "plugins"
    (plugins / "TPspawn").mkdir(parents=True)
    (plugins / "TPspawn/config.yml").write_text("cooldown: 60\nteleport-sound: false\n", "utf8")
    dest = plugins / "TPspawn.jar"
    shutil.copyfile(args.plugin, dest)
    if legacy_trial.sha(dest) != digest:
        raise ValueError("插件副本不完整")
    classes = root / "classes"
    subprocess.run(["javac", "--release", "25", "-proc:none", "-encoding", "utf8", "-cp", reference.classpath(),
                    "-d", classes, reference.ROOT / "verification/spawn/SpawnCancelTrial.java"], check=True)
    with ZipFile(plugins / "cancel-spawn-trial.jar", "x") as probe:
        probe.writestr("plugin.yml", "name: CocoSpawnCancel\nmain: cn.hotcoco.cocoheart.verify.SpawnCancelTrial\n"
                       "version: '1'\napi-version: '26.3'\nfolia-supported: true\ndepend: [TPspawn]\n")
        for source in classes.rglob("*.class"):
            probe.write(source, source.relative_to(classes).as_posix())
    options = ["-Dtrial.old=" + str(old).lower(), "-Dtrial.redirect=" + str(args.redirect).lower(),
               "-Dtrial.busy=" + str(args.busy).lower(), "-Dtrial.queued=" + str(args.queued).lower()]
    seen, lines, _ = plugin_trial.session(home, jar, brand, "attempt", options, observe, set())
    messages = seen["CocoWest"]
    result, = re.findall(r"SPAWN_CANCEL_DONE events=(\d+) position=(\w+) slot6=9", lines)
    success_logs = lines.count("CocoWest went to the world spawn!")
    expected = ["spawn", "wait", "wait"] if old else (
        ["redirect", "wait", "wait"] if args.redirect else ["blocked", "spawn", "wait"])
    if args.busy:
        expected.insert(0, "busy")
    if args.queued:
        expected.append("wait")
    if "SPAWN_DURING events=1 atBase=true" not in lines:
        raise ValueError("重试没有处在原请求回调内")
    output = dict(busy=args.busy, queued=args.queued, program=legacy_trial.sha(jar), plugin=digest, redirect=args.redirect, previous=old, messages=messages,
                  events=int(result[0]), position=result[1], slot6=9, successLogs=success_logs, log=legacy_trial.sha(root / "attempt.log"))
    (root / "report.json").write_text(json.dumps(output, indent=2) + "\n", "utf8")
    if (messages != expected or success_logs != (0 if args.redirect and not old else 1)
            or legacy_trial.sha(dest) != digest or output["position"] != ("redirect" if args.redirect else "base" if old else "spawn")):
        raise ValueError("回城消息、日志或位置不符")
    print("SPAWN_CANCEL_OK", "previous" if old else "corrected", messages, result, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--plugin", type=Path, required=True)
    parser.add_argument("--redirect", action="store_true")
    parser.add_argument("--busy", action="store_true")
    parser.add_argument("--queued", action="store_true")
    parser.add_argument("--accept-eula", action="store_true", required=True)
    run(parser.parse_args())
