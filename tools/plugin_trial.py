"""用逐份校验过的发布插件和独立语言样本做试验。临时目录中每次只装一款同名命令插件。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile, ZipInfo

import item_trial
import legacy_trial
import player_trial
import reference
import region_trial
import world_trial

ROLES = {"CocoWest": "zh_cn", "CocoEast": "en_us", "CocoOther": "fr_fr"}
CATALOG = json.loads((reference.ROOT / "verification/public-plugins.json").read_text("utf8"))
TESTED = ("simple-ping-command", "simple-ping", "pingviewer")
DEFAULTS = "zh: 欢迎来访\ndefault: HelloGuest\n"
EDITED = "zh: 热可可\ndefault: WelcomeBack\n"


class Visitor(legacy_trial.Client):
    def __init__(self, conn, port, name):
        self.locale = ROLES[name]
        super().__init__(conn, port, name)

    def observe_play(self, kind, packet):
        if kind != 124:
            return
        raw = packet.getvalue()
        if b"Your ping" in raw:
            # 文字、颜色与数字可能分开编码，只记录可比对的消息部分。
            text = raw.decode("utf8", errors="ignore")
            self.seen.append("ping:" + "|".join(re.findall(r"Your ping|[0-9]+|ms", text)))
        else:
            text = raw.decode("utf8", errors="ignore")
            self.seen.extend(re.findall(r"(?:欢迎来访|热可可|欢迎|HelloGuest|Hello|WelcomeBack)-Coco(?:West|East|Other)", text))


def fixture(home, cp, name, command, descriptor="plugin.yml", config=None):
    folder = home.parent / "examples"
    src = reference.ROOT / "verification/legacy" / (name + ".java")
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-proc:none", "-d", folder,
                    "-cp", cp, src], check=True)
    desc = f"name: {name}\nversion: '1.0'\nmain: example.{name}\napi-version: '1.21'\n"
    if command:
        desc += f"commands:\n  {command}: {{}}\n"
    dest = home / "plugins" / (name + ".jar")
    with ZipFile(dest, "w") as plugin:
        plugin.writestr(ZipInfo(descriptor), desc)
        for file in sorted((folder / "example").glob(name + "*.class")):
            plugin.writestr(ZipInfo("example/" + file.name), file.read_bytes())
        if config:
            plugin.writestr(ZipInfo("config.yml"), config.encode())
    return dest


def session(home, server, brand, tag, options, observe, allowed):
    port = player_trial.configure_port(home)
    log = home.parent / (tag + ".log")
    cmd = ["java", "-Xms512M", "-Xmx2400M", "-XX:ActiveProcessorCount=5", "-Dterminal.jline=false", "-Dterminal.ansi=false"]
    if sys.platform == "win32":
        cmd.extend(["-Doshi.os.windows.hkeyperfdata=false", "-Doshi.os.windows.perfproc.disabled=true"])
    with log.open("wb") as output:
        proc = subprocess.Popen([*cmd, *options, "-jar", server, "--nogui"], cwd=home, stdin=subprocess.PIPE,
                                stdout=output, stderr=subprocess.STDOUT)
        try:
            observed = observe(log, proc, port)
        finally:
            if proc.poll() is None:
                try:
                    proc.communicate(b"stop\n", timeout=90)
                finally:
                    if proc.poll() is None:
                        proc.kill()
                        proc.wait()
    lines = log.read_text("utf-8", errors="replace")
    if (proc.returncode or "Saved all worlds" not in lines or "FATAL]" in lines
            or f"Loading {brand} {reference.VERSION}-" not in lines or "generated an exception" in lines):
        raise RuntimeError(f"启动、任务或关服异常 {log}")
    refused = []
    for line in lines.splitlines():
        if "ERROR]" not in line:
            continue
        match = re.search(r"Error loading plugin: Could not load plugin '([^' ]+) v[^']+' as it is not marked as supporting Folia!$", line)
        if not match or match[1] not in allowed or match[1] in refused:
            raise RuntimeError(f"非预期报错 {line}")
        refused.append(match[1])
    return observed, lines, refused


def visit(args, sample, cp):
    server, brand = region_trial.select_server(args.candidate)
    root = Path(tempfile.mkdtemp(prefix="visit-" + sample + "-", dir=reference.WORK))
    print(root, flush=True)
    home = root / "test"
    world_trial.prepare(home, "visitor")
    profiles = [dict(name=p, uuid=str(item_trial.profile(p))) for p in ROLES]
    (home / "whitelist.json").write_text(json.dumps(profiles), "utf8")
    if sample == "languages":
        name, command = "LocalizedGreeting", "greet"
        source = fixture(home, cp, name, command, config=DEFAULTS)
    else:
        row = next(r for r in CATALOG if r["slug"] == sample)
        if sample not in TESTED or row["declaresFolia"] or row["classes"] != 1:
            raise ValueError("未列入受控试验")
        name, command = row["name"], "ping"
        source = home / "plugins" / (name + ".jar")
        shutil.copyfile(args.plugins / (sample + ".jar"), source)
        if (hashlib.sha512(source.read_bytes()).hexdigest() != row["sha512"]
                or legacy_trial.sha(source) != row["sha256"]):
            raise ValueError("发布文件与已核对的版本不符")
    negative = fixture(home, cp, "MutableGreeting", "mutable")
    approvals = {name: legacy_trial.sha(source), "MutableGreeting": legacy_trial.sha(negative)}
    (home / "config" / legacy_trial.FILE).write_text("".join(f"{n} {h}\n" for n, h in approvals.items()), "utf8")
    report = {"sample": sample, "server": brand, "sha256": legacy_trial.sha(server), "plugins": approvals, "sessions": []}

    def observe(log, proc, port):
        return legacy_trial.observe(log, proc, port, actors=ROLES, ready="Done (", done="VISITOR_DONE ", client_type=Visitor)

    for tag in (["first", "edited"] if sample == "languages" else ["first"]):
        cfg = home / "plugins" / name / "config.yml"
        if tag == "edited":
            if not cfg.exists() or cfg.read_text("utf8") != DEFAULTS:
                raise ValueError("上一次启动没有生成预期的默认配置")
            cfg.write_text(EDITED, "utf8")
        seen, lines, blocked = session(home, server, brand, tag,
                [f"-Dcocoheart.testCommand={command}", f"-Dcocoheart.testOwner={name}"], observe, approvals)
        actions = re.findall(r"VISITOR_ACTION (Coco\w+) (\w+) ([0-9]+) (true|false)", lines)
        if (len(actions) != 3 or set(v[0] for v in actions) != set(ROLES)
                or lines.count("VISITOR_DONE " + name) != 1 or "MutableGreeting" not in blocked):
            raise ValueError("没有核实全部角色或共享状态样本被错误启用")
        ok = name not in blocked
        for who, lang, ping, active in actions:
            if lang != ROLES[who][:2] or (active == "true") != (name not in blocked):
                raise ValueError(f"角色语言或启用状态不符 {who}")
            if sample == "languages":
                message = ("欢迎来访" if lang == "zh" else "HelloGuest") if tag == "first" else (
                    "热可可" if lang == "zh" else "WelcomeBack")
                ok &= seen[who] == [message + "-" + who]
            else:
                ok &= len(seen[who]) == 1 and seen[who][0].startswith("ping:Your ping|") and seen[who][0].endswith(
                    "|" + ping + "|ms")
        if legacy_trial.sha(source) != approvals[name] or legacy_trial.sha(negative) != approvals["MutableGreeting"]:
            raise ValueError("试验插件发生变化")
        if sample == "languages" and ok:
            ok &= cfg.read_text("utf8") == (DEFAULTS if tag == "first" else EDITED)
        result = dict(step=tag, blocked=sorted(blocked), actions=sorted(actions), messages=seen, passed=ok)
        report["sessions"].append(result)
        print("VISIT_RESULT", sample, json.dumps(result, ensure_ascii=False), flush=True)
        if not ok:
            break
    (root / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", "utf8")
    return all(r["passed"] for r in report["sessions"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    src = parser.add_mutually_exclusive_group(required=True)
    src.add_argument("--official", action="store_true")
    src.add_argument("--candidate", type=Path)
    parser.add_argument("--plugins", type=Path, default=reference.WORK / "nineE-catalog")
    parser.add_argument("--case", choices=(*TESTED, "languages", "all"), default="all")
    parser.add_argument("--accept-eula", action="store_true")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("先确认游戏使用协议")
    cp = reference.compile_checks()
    samples = (*TESTED, "languages") if args.case == "all" else (args.case,)
    results = [visit(args, sample, cp) for sample in samples]
    raise SystemExit(0 if all(results) else 2)
