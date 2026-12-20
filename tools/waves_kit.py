"""制作可离线复核的单进程反复进退试验包，不打包游戏缓存、数据或任何账号。"""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZipInfo

import longrun
import longrun_kit
import recorder_build
import reference
import wave_disk
import wave_evidence
import wave_plan
import waves


def assemble(folder, root, cp):
    classes = root / "wave-classes"
    source = reference.SOURCES / "java/cn/hotcoco/cocoheart/verify"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d", classes,
                    source / "MachineTrial.java", source / "BaseMachines.java", source / "BaseRound.java",
                    source / "WaveTrial.java"], check=True)
    plugin = folder / wave_evidence.PLUGIN
    with ZipFile(plugin, "x") as bundle:
        bundle.writestr(ZipInfo("plugin.yml"), "name: CocoHeartWaves\nversion: '1.0.0'\napi-version: '26.3'\n"
                        "main: cn.hotcoco.cocoheart.verify.WaveTrial\nfolia-supported: true\ndepend: [CocoHeartRecorder]\n"
                        "commands:\n  cocowave:\n    permission: cocoheart.waves.console\n")
        for phase in wave_plan.STAGES:
            for i in range(4):
                bundle.writestr(ZipInfo(f"{phase}/site-{i}.txt"), wave_plan.as_text(i, phase))
        for file in sorted(classes.rglob("*.class")):
            bundle.writestr(ZipInfo(file.relative_to(classes).as_posix()), file.read_bytes())
        bundle.writestr(ZipInfo("LICENSE"), (folder / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
    offline = root / "offline-classes"
    subprocess.run(["javac", "--release", "25", "-encoding", "utf8", "-proc:none", "-cp", cp, "-d", offline,
                    reference.ROOT / "verification/bases/WaveDiskCheck.java"], check=True)
    checker = folder / wave_disk.CHECKER
    with ZipFile(checker, "x") as bundle:
        for file in sorted(offline.rglob("*.class")):
            bundle.writestr(ZipInfo(file.relative_to(offline).as_posix()), file.read_bytes())
        bundle.writestr(ZipInfo("LICENSE"), (folder / "LICENSE").read_bytes().replace(b"\r\n", b"\n"))
    longrun.create_json(folder / "waves.json", dict(longrun.check_files(folder), plugin=longrun.digest(plugin),
                        checker=longrun.digest(checker),
                        cache=reference.BASE["mojang"]["serverSha256"], protocol=reference.BASE["mojang"]["protocolVersion"],
                        plan=wave_plan.signature()))
    for name in sorted(waves.EXTRAS):
        if name.endswith(".py"):
            shutil.copyfile(reference.ROOT / "tools" / name, folder / name)
    shutil.copyfile(reference.ROOT / "docs/waves.md", folder / "WAVES.md")
    for suffix in (".cmd", ".sh"):
        launcher = (folder / ("Longrun" + suffix)).read_bytes()
        (folder / ("Waves" + suffix)).write_bytes(launcher.replace(b"longrun.py", b"waves.py"))
    listing = "".join(f"{longrun.digest(folder / name)}  {name}\n" for name in sorted(waves.EXTRAS))
    (folder / "WAVES-SHA256SUMS").write_text(listing, encoding="ascii", newline="\n")
    waves.verify(folder)


def run(candidate):
    root = Path(tempfile.mkdtemp(prefix="waves-kit-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    cp = reference.classpath()
    folder = root / "CocoHeart-26.3-Waves"
    intro = ("# 先选要做的试验\n\n"
             "- **自动分批进退和存取**请看 [WAVES.md](WAVES.md)，手动执行 Waves。仅在新建的本机回环世界使用。"
             "主场单进程，结束后另开一次停服副本读回。\n"
             "- **真人白名单长跑**请用下文的 Longrun。两种入口不能复用世界或合计时长。\n\n---\n\n")
    longrun_kit.assemble(folder, candidate, recorder_build.build(cp, root), introduction=intro)
    assemble(folder, root, cp)
    dest = root / (folder.name + ".zip")
    longrun_kit.bundle(folder, dest)
    print("WAVES_KIT_OK", longrun.digest(dest), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=Path, required=True)
    run(parser.parse_args().candidate)
