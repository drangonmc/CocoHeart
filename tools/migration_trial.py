"""从空白 Lophine 旧世界演练升级和回退。绝不读取服主的实际存档。"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile

import candidate as build
import reference
from storage_trial import install_test_plugin, inventory, new_server, run_server


def migrate(legacy_jar, candidate_dir=None):
    reference.check_file(legacy_jar, reference.BASE["migrationSource"]["sha256"])
    reference.check_inputs()
    digest = reference.FOLIA["sha256"] if candidate_dir is None else build.verified_jar(candidate_dir)[1]["sha256"]
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="migration-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    name = "cocoheart_trial_" + root.name.split("-")[-1]
    old, candidate, rollback = root / "old", root / "new", root / "rollback"
    local_legacy = root / "legacy.jar"
    shutil.copyfile(legacy_jar, local_legacy)
    new_server(old, name)
    install_test_plugin(old, legacy=True)
    world_id = run_server(old, root / "01-old-write.log", "write", legacy_jar=local_legacy)
    before = inventory(old / name)

    report = {
        "from": reference.BASE["migrationSource"]["sha256"], "to": digest,
        "brand": "Folia" if candidate_dir is None else "CocoHeart",
        "backupManifestSha256": hashlib.sha256(json.dumps(before, sort_keys=True).encode("utf8")).hexdigest(),
        "world": world_id, "backup_files": len(before), "steps": ["old-write"],
        "scope": "synthetic overworld only, no Hotcoco content or real players",
        "passed": False, "targetAccepted": False, "failures": {},
    }

    def save_report():
        report["logs"] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(root.glob("*.log"))}
        partial = root / "result.tmp"
        partial.write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
        partial.replace(root / "result.json")

    def copy_original(destination, legacy):
        new_server(destination, name)
        install_test_plugin(destination, legacy=legacy)
        shutil.copytree(old / name, destination / name)
        if inventory(destination / name) != before:
            raise RuntimeError("复制后文件与原备份不同")

    # 两份副本在第一次升级前分别建立。即使测试插件在升级时抛错，也能单独验证回退。
    save_report()
    copy_original(rollback, True)
    failures = []
    for destination, steps in (
        (candidate, [("02-upgrade.log", "upgrade-read"), ("03-restart.log", "restart-read")]),
        (rollback, [("04-rollback.log", "old-backup-read")]),
    ):
        legacy = destination == rollback
        for log, step in steps:
            try:
                if step == "upgrade-read":
                    copy_original(destination, False)
                if legacy and inventory(destination / name) != before:
                    raise RuntimeError("回退副本已改变，拒绝让旧版继续写入")
                if run_server(destination, root / log, "read", legacy_jar=local_legacy if legacy else None,
                              candidate_dir=None if legacy else candidate_dir) != world_id:
                    raise RuntimeError("世界身份改变")
                report["steps"].append(step)
            except Exception as error:
                report["failures"][log] = type(error).__name__
                failures.append(error)
                break
            finally:
                save_report()
    report["sourceUnchanged"] = inventory(old / name) == before
    report["passed"] = report["sourceUnchanged"] and not failures
    save_report()
    print(json.dumps(report, indent=2))
    if not report["sourceUnchanged"]:
        raise RuntimeError("升级前的副本被修改")
    if failures:
        raise RuntimeError("演练未完成，请保留 result.json 及各阶段日志") from failures[0]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("legacy_jar", type=Path)
    parser.add_argument("--candidate", type=Path, help="用核验过的候选目录升级，省略时使用锁定的官方 Folia")
    parser.add_argument("--accept-eula", action="store_true",
                        help="确认已同意 https://www.minecraft.net/eula 后开启本次测试")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    migrate(args.legacy_jar.resolve(), args.candidate.resolve() if args.candidate else None)
