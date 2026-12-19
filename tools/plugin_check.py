"""只读插件清单，不加载插件代码，不把声明当作实际兼容。"""
import argparse
from graphlib import TopologicalSorter, CycleError
from pathlib import Path
import re
import sys
from zipfile import BadZipFile, ZipFile

LIMIT = 512 * 1024


def descriptor(path, yaml):
    with ZipFile(path) as jar:
        # 同包同时有两种描述时，以 Paper 描述为主。限制展开大小，拒绝歧义。
        for name in ("paper-plugin.yml", "plugin.yml"):
            found = [entry for entry in jar.infolist() if entry.filename == name]
            if not found:
                continue
            if len(found) != 1 or found[0].file_size > LIMIT:
                raise ValueError("描述文件重复或过大")
            with jar.open(found[0]) as source:
                text = source.read(LIMIT + 1)
            if len(text) > LIMIT:
                raise ValueError("描述文件过大")
            data = yaml.safe_load(text.decode("utf-8-sig"))
            if not isinstance(data, dict):
                raise ValueError("没有有效配置")
            return details(data, name == "paper-plugin.yml")
    raise ValueError("没有插件清单")


def details(data, paper):
    name = data.get("name")
    if not isinstance(name, str) or not re.fullmatch(r"[\w .-]{1,128}", name):
        raise ValueError("插件名称异常")
    providers = data.get("provides") or []
    requires = data.get("depend") or []
    if not isinstance(providers, list) or not isinstance(requires, list):
        raise ValueError("依赖或别名格式异常")
    order = []
    if paper:
        requires = []
        groups = data.get("dependencies") or {}
        if not isinstance(groups, dict):
            raise ValueError("依赖格式异常")
        for phase in ("bootstrap", "server"):
            entries = groups.get(phase) or {}
            if not isinstance(entries, dict):
                raise ValueError("依赖阶段格式异常")
            for provider, rules in entries.items():
                if not isinstance(rules, dict):
                    raise ValueError("依赖规则不明")
                if rules.get("required", True):
                    requires.append(provider)
                    if str(rules.get("load", "")).upper() == "BEFORE":
                        order.append(provider)
    else:
        order = requires
    permissions = data.get("permissions") or {}
    if not isinstance(permissions, dict):
        raise ValueError("权限描述格式异常")
    def names(values):
        if any(not isinstance(s, str) or not re.fullmatch(r"[\w .:*-]{1,192}", s) for s in values):
            raise ValueError("清单名称格式异常")
        return sorted(set(s.casefold() for s in values))
    status = data.get("folia-supported")
    return dict(name=name, folia="已声明" if status is True else "明确不支持" if status is False else "未确认",
                requires=names(requires), before=names(order), provides=names(providers), permissions=names(permissions))


def conflicts(rows):
    providers, permissions = {}, {}
    for index, row in enumerate(rows):
        for key in set([row["name"].casefold(), *row["provides"]]):
            providers.setdefault(key, []).append(index)
        for permission in row["permissions"]:
            permissions.setdefault(permission, []).append(index)
    problems = []
    for label, table in [("名称或别名重复", providers), ("同名权限需核对", permissions)]:
        for key, ids in sorted(table.items()):
            if len(ids) > 1:
                problems.append(f"{label} {key} / " + "、".join(rows[i]["name"] for i in ids))
    order = TopologicalSorter()
    for index, row in enumerate(rows):
        for key in row["requires"]:
            choices = providers.get(key, [])
            if not choices:
                problems.append(f"{row['name']} 缺少声明依赖 {key}")
            elif len(choices) == 1 and key in row["before"]:
                order.add(index, choices[0])
    try:
        order.prepare()
    except CycleError as problem:
        problems.append("疑似循环加载 " + " → ".join(rows[i]["name"] for i in problem.args[1]))
    return problems


def main(folder):
    try:
        import yaml
    except ImportError:
        sys.exit("此独立工具需要 Python 3.11 及 PyYAML 6。核心启动不依赖它。")
    if folder.is_symlink() or not folder.is_dir():
        sys.exit("请选择普通的插件目录。")
    rows, warnings = [], []
    for p in sorted(folder.iterdir()):
        if p.suffix.lower() != ".jar":
            continue
        try:
            if p.is_symlink() or not p.is_file():
                raise ValueError("不跟随链接")
            row = descriptor(p, yaml)
            rows.append(row)
            if row["folia"] != "已声明":
                warnings.append(row["name"] + " 对 Folia 的支持" + row["folia"])
        except (OSError, RuntimeError, BadZipFile, ValueError, yaml.YAMLError, NotImplementedError) as error:
            warnings.append(f"{ascii(p.name)} 无法核对描述文件（{type(error).__name__}）")
    warnings.extend(conflicts(rows))
    print(f"已读 {len(rows)} 份插件清单。只检查声明、名称、依赖与权限。")
    for row in rows:
        print(row["name"], row["folia"])
    for warning in warnings:
        print("请核对", warning)
    print("不同加载阶段、软依赖和动态注册仍需实际验证。没有修改插件或兼容设置。")
    return 2 if warnings or not rows else 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    sys.exit(main(parser.parse_args().folder))
