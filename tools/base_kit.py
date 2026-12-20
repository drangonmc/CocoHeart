"""制作四地交互试验包。只带开发核心、独立演练插件和标准库脚本，不包含游戏缓存或试验数据。"""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import base_drill
import base_plan
import longrun
import longrun_kit
import recorder_build
import reference


def add_drill(folder, root, cp):
    classes = root / "drill-classes"
    source = reference.SOURCES / "java/cn/hotcoco/cocoheart/verify"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d", classes,
                    source / "MachineTrial.java", source / "BaseMachines.java",
                    source / "BaseRound.java", source / "BaseDrill.java"], check=True)
    plugin = folder / base_drill.PLUGIN
    with ZipFile(plugin, "x") as bundle:
        bundle.writestr(ZipInfo("plugin.yml"), "name: CocoHeartBases\nversion: '1.0.0'\napi-version: '26.3'\n"
                        "main: cn.hotcoco.cocoheart.verify.BaseDrill\nfolia-supported: true\ndepend: [CocoHeartRecorder]\n")
        for phase in base_plan.STAGES:
            for i in range(base_plan.SITES):
                bundle.writestr(ZipInfo(f"{phase}/site-{i}.txt"), base_plan.as_text(i, phase, batch_fuel=True))
        for file in sorted(classes.rglob("*.class")):
            bundle.writestr(ZipInfo(file.relative_to(classes).as_posix()), file.read_bytes())
        bundle.writestr(ZipInfo("LICENSE"), (folder / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
    longrun.create_json(folder / "drill.json", dict(format=1, program=longrun.check_files(folder)["program"],
                        cache=reference.BASE["mojang"]["serverSha256"], protocol=reference.BASE["mojang"]["protocolVersion"],
                        plugin=longrun.digest(plugin), plan=base_plan.signature(batch_fuel=True)))
    for name in ("base_drill.py", "base_actors.py", "base_samples.py", "peak_reader.py", "trial_protocol.py"):
        shutil.copyfile(reference.ROOT / "tools" / name, folder / name)
    shutil.copyfile(reference.ROOT / "docs/base-drill.md", folder / "BASES.md")
    for suffix in (".cmd", ".sh"):
        launcher = (folder / ("Longrun" + suffix)).read_bytes()
        (folder / ("Bases" + suffix)).write_bytes(launcher.replace(b"longrun.py", b"base_drill.py"))
    listing = "".join(f"{longrun.digest(folder / name)}  {name}\n" for name in sorted(base_drill.EXTRAS))
    (folder / "BASES-SHA256SUMS").write_text(listing, encoding="ascii", newline="\n")
    base_drill.verify(folder)


def run(candidate):
    root = Path(tempfile.mkdtemp(prefix="drill-kit-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    cp = reference.classpath()
    folder = root / "CocoHeart-26.3-Bases"
    intro = ("# 先选要做的试验\n\n"
             "- **四地生电与存取短测**请先看 [BASES.md](BASES.md)，用 Bases 入口。自动创建回环模拟角色，"
             "正常结束共三次开服。\n"
             "- **真人白名单长跑**请按下面的说明，用 Longrun 入口。不会安装生电试验插件，"
             "每次只启动一个进程。两者不可复用同一世界或合计时长。\n\n---\n\n")
    longrun_kit.assemble(folder, candidate, recorder_build.build(cp, root), introduction=intro)
    add_drill(folder, root, cp)
    dest = root / (folder.name + ".zip")
    longrun_kit.bundle(folder, dest)
    print("BASE_KIT_OK", longrun.digest(dest), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args().candidate)
