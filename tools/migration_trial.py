"""从空白 Lophine 旧世界演练升级和回退。绝不读取服主的实际存档。"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tempfile

import reference
from storage_trial import install_test_plugin, inventory, new_server, run_server


def migrate(legacy_jar):
    reference.check_file(legacy_jar, reference.BASE["migrationSource"]["sha256"])
    reference.compile_checks()
    root = Path(tempfile.mkdtemp(prefix="migration-", dir=reference.WORK)).resolve()
    print(root, flush=True)
    name = "cocoheart_trial_" + root.name.split("-")[-1]
    old, candidate, rollback = root / "old", root / "new", root / "rollback"
    new_server(old, name)
    install_test_plugin(old, legacy=True)
    world_id = run_server(old, root / "01-old-write.log", "write", legacy_jar=legacy_jar)
    before = inventory(old / name)

    # 候选服和回退服各自得到一份升级前的副本。旧服禁止读取升级后的文件。
    for destination, source_jar, log in (
        (candidate, None, "02-upgrade.log"),
        (rollback, legacy_jar, "04-rollback.log"),
    ):
        new_server(destination, name)
        install_test_plugin(destination, legacy=source_jar is not None)
        shutil.copytree(old / name, destination / name)
        if inventory(destination / name) != before:
            raise RuntimeError("复制后文件有变化")
        if run_server(destination, root / log, "read", legacy_jar=source_jar) != world_id:
            raise RuntimeError("世界身份改变")
        if destination == candidate:
            if run_server(candidate, root / "03-restart.log", "read") != world_id:
                raise RuntimeError("新版本重启后世界身份改变")

    if inventory(old / name) != before:
        raise RuntimeError("升级前的副本被修改")
    report = {
        "from": reference.BASE["migrationSource"]["sha256"],
        "to": reference.FOLIA["sha256"],
        "world": world_id, "backup_files": len(before),
        "steps": ["old-write", "upgrade-read", "restart-read", "old-backup-read"],
        "scope": "synthetic overworld only, no Hotcoco content or real players",
        "logs": {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                 for path in sorted(root.glob("*.log"))},
    }
    result = json.dumps(report, indent=2)
    (root / "result.json").write_text(result + "\n", encoding="utf-8")
    print(result)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("legacy_jar", type=Path)
    parser.add_argument("--accept-eula", action="store_true",
                        help="确认已同意 https://www.minecraft.net/eula 后开启本次测试")
    args = parser.parse_args()
    if not args.accept_eula:
        parser.error("需要先确认 Minecraft 使用协议")
    migrate(args.legacy_jar.resolve())
