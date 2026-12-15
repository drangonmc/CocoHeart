"""核对当前版本的主题索引。合批时可与旧提交在同一个上游逐文件比较。"""
import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

import reference

ROOT = reference.ROOT
FOLDER = ROOT / 'patches' / reference.VERSION
HEADER = re.compile(r'^diff --git a/(\S+) b/(\S+)$', re.MULTILINE)


def targets(name, data):
    body = data.decode("utf-8").replace("\r\n", "\n")
    pairs = HEADER.findall(body)
    paths = [a for a, _ in pairs]
    if (not paths or any(a != b for a, b in pairs)
            or paths != re.findall(r'^--- a/(\S+)$', body, re.MULTILINE)
            or paths != re.findall(r'^\+\+\+ b/(\S+)$', body, re.MULTILINE)):
        raise ValueError(f"{name} 的文件头不一致，不能确定修改对象")
    for path in paths:
        if not re.fullmatch(r"[\w./$-]+", path) or path.startswith('/') or any(p in ('', '.', '..') for p in path.split('/')):
            raise ValueError(f"{name} 的路径超出源码目录")
    return paths


def checked_patches(folder=FOLDER):
    files = sorted(folder.glob("*.patch"))
    if not files:
        raise ValueError("没有当前版本的补丁")
    found = {}
    for patch in files:
        for path in targets(patch.name, patch.read_bytes()):
            if path in found:
                raise ValueError(f"{path} 被 {found[path]} 和 {patch.name} 重复修改，请合入原主题")
            found[path] = patch.name
    index = (folder / "README.md").read_text(encoding="utf8")
    listed = []
    for row in index.splitlines():
        if not row.startswith("| ["):
            continue
        cells = [cell.strip() for cell in row.strip('|').split('|')]
        link = re.fullmatch(r"\[[^]]+\]\(([^/)]+\.patch)\)", cells[0])
        if not link or len(cells) != 5 or not all(cells) or cells[1] == cells[2] == '—':
            raise ValueError(f"主题索引缺少分类或复查说明：{cells[0]}")
        listed.append(link[1])
    if sorted(listed) != [f.name for f in files]:
        raise ValueError("补丁与主题索引不一一对应，请检查遗漏、重复与过期条目")
    return files


def git(folder, *arguments):
    return subprocess.check_output(["git", "-c", "core.autocrlf=false", *arguments], cwd=folder)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def outputs(parent, label, files, source):
    work = parent / label
    work.mkdir()
    git(work, "init", "--quiet")
    for path, data in source.items():
        target = work / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    for name, data in files:
        result = subprocess.run(["git", "-c", "core.autocrlf=false", "apply", "--whitespace=error", "-"],
                                cwd=work, input=data)
        if result.returncode:
            raise ValueError(f"{label} 无法应用 {name}")
    actual = {f.relative_to(work).as_posix(): f.read_bytes() for f in work.rglob("*")
              if f.is_file() and '.git' not in f.relative_to(work).parts}
    if actual.keys() != source.keys():
        raise ValueError(f"{label} 修改了预期以外的文件")
    return actual


def compare(revision, files):
    import upstream
    commit = git(ROOT, "rev-parse", "--verify", "--end-of-options", revision + "^{commit}").decode().strip()
    if git(ROOT, "show", f"{commit}:baseline.json") != (ROOT / "baseline.json").read_bytes():
        raise ValueError("底本不同，不能用合批检查替代跨版本验证")
    upstream.verify()
    source_dirs = ["folia-server/src/minecraft/java/", "paper-server/src/main/java/", "paper-api/src/main/java/"]
    # 取上游已经展开的源文件，避免依赖工作区换行设置或另一份候选包的中间结果。
    repos = ["folia-server/src/minecraft/java/", "paper-server/", "paper-api/"]
    relative = FOLDER.relative_to(ROOT).as_posix()
    old_names = git(ROOT, "ls-tree", "-r", "--name-only", commit, "--", relative).decode().splitlines()
    old = [(Path(f).name, git(ROOT, "show", f"{commit}:{f}")) for f in sorted(old_names) if f.endswith(".patch")]
    new = [(f.name, f.read_bytes()) for f in files]
    history = defaultdict(list)
    for name, data in old:
        for path in targets(name, data):
            history[path].append(name)
    owners = {p: name for name, data in new for p in targets(name, data)}
    if history.keys() != owners.keys():
        raise ValueError("合批前后涉及的文件不一致")
    original = {}
    for path in sorted(owners):
        if not path.startswith(tuple(source_dirs)):
            raise ValueError(f"请核对上游源码位置 {path}")
        prefix = next(k for k in repos if path.startswith(k))
        root = upstream.FOLDER / prefix
        if not (root / ".git").exists():
            raise ValueError(f"需要先展开上游目录 {prefix}")
        original[path] = git(root, "show", "HEAD:" + path[len(prefix):])

    # 仅在本次创建的临时目录操作。旧顺序、新顺序与倒序都应还原相同的文件内容。
    with tempfile.TemporaryDirectory(dir=reference.WORK, prefix="patch-review-") as work:
        before = outputs(Path(work), "previous", old, original)
        for order, group in [("current", new), ("reversed", reversed(new))]:
            after = outputs(Path(work), order, group, original)
            changed = [k for k in original if after[k] != before[k]]
            if changed:
                raise ValueError(f"{order} 结果不同 {changed}")
    own = {}
    for folder in ["core/src/main/java", f"host/{reference.VERSION}/src/main/java"]:
        paths = git(ROOT, "ls-tree", "-r", "--name-only", commit, "--", folder).decode().splitlines()
        current = {f.relative_to(ROOT).as_posix() for f in (ROOT / folder).rglob('*.java')}
        if current != {f for f in paths if f.endswith(".java")}:
            raise ValueError(f"自研源码清单变化 {folder}")
        for key in sorted(current):
            data = (ROOT / key).read_bytes()
            if git(ROOT, "show", f"{commit}:{key}") != data:
                raise ValueError(f"自研代码变化 {key}")
            own[key] = digest(data)
    return dict(previous=commit, folia=reference.FOLIA['commit'], paper=reference.FOLIA['paperCommit'],
                previousPatches=len(old), themes=len(new), paths=len(owners),
                previousTouches=sum(map(len, history.values())),
                repeatedBefore=sum(len(v) > 1 for v in history.values()), repeatedAfter=0,
                orderChecks=["previous", "current", "reversed"], byteDifferences=0,
                files=[dict(path=p, previous=history[p], theme=owners[p], upstreamSha256=digest(original[p]),
                            appliedSha256=digest(before[p])) for p in original], ownSha256=own)


def program_files(directory):
    from zipfile import ZipFile
    manifest = json.loads((directory / "candidate.json").read_text("utf8"))
    if manifest["base"] != reference.FOLIA["commit"]:
        raise ValueError("需要同一上游的两次完整构建")
    reference.check_file(directory / f"CocoHeart-{reference.VERSION}-dev.jar", manifest["sha256"])
    jar, = (directory / "verification" / "versions" / reference.VERSION).glob("*.jar")
    reference.check_file(jar, manifest["serverSha256"])
    with ZipFile(jar) as archive:
        fields = archive.read("META-INF/MANIFEST.MF").replace(b"\r\n ", b"").splitlines()
        stamp = b"CocoHeart-Patches: " + digest(json.dumps(manifest["patches"], sort_keys=True).encode()).encode()
        if fields.count(stamp) != 1:
            raise ValueError("程序清单与构建输入不符")
        fields.remove(stamp)
        entries = {f.filename: digest(archive.read(f)) for f in archive.infolist()
                   if not f.is_dir() and f.filename != "META-INF/MANIFEST.MF"}
    return manifest, fields, entries


def compare_programs(previous, current):
    a, old_fields, old = program_files(previous)
    b, new_fields, new = program_files(current)
    if old_fields != new_fields or old != new:
        raise ValueError("除补丁指纹外，还有其他编译结果或清单内容发生变化")
    return dict(previous=a["sha256"], current=b["sha256"], entries=len(new) + 1,
                identicalClasses=sum(path.endswith(".class") for path in new),
                changedFields=["META-INF/MANIFEST.MF / CocoHeart-Patches"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--list", action="store_true", help="按主题列出上游文件")
    parser.add_argument("--compare", help="与给定的合批前 Git 提交逐字节比对")
    parser.add_argument("--programs", nargs=2, type=Path, metavar=("OLD", "NEW"),
                        help="连同两份通过 --test 的构建目录一起核对")
    args = parser.parse_args()
    if args.programs and not args.compare:
        parser.error("--programs 必须与 --compare 一起使用")
    files = checked_patches()
    for f in files:
        if args.list:
            print(f.name, *targets(f.name, f.read_bytes()), sep="\n  ")
    print(f"PATCH_TOPICS_OK themes={len(files)} overlapping=0")
    if args.compare:
        report = compare(args.compare, files)
        if args.programs:
            report["programs"] = compare_programs(*args.programs)
        output = reference.WORK / "patch-review.json"
        output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", "utf8", newline="\n")
        print(f"PATCH_RESULTS_OK upstream={report['paths']} own={len(report['ownSha256'])} file={output}")


if __name__ == "__main__":
    main()
