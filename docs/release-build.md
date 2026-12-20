# 重建 CocoHeart 1.0.0

产品版本 1.0.0，构建号 1。目标为 Minecraft Java 26.3、Folia 31、JDK 25。游戏与补丁来源固定于 [#250](https://github.com/drangonmc/CocoHeart/pull/250)，产品和启动器的版本字段以 [baseline.json](../baseline.json) 为准。复测历史版时请使用对应源码快照，保留未改动的对照目录。

## 从源码到 JAR

准备 Git、Python 3.11 或更高版本和完整的 64 位 JDK 25，确认 `java` 和 `javac` 都在路径中。从空白源码目录的根目录执行。首次准备需要网络和足够的本地空间。获取和使用游戏文件前请阅读 [Minecraft 使用协议](https://www.minecraft.net/zh-hans/eula)。

```sh
python -B tools/reference.py download
python -B tools/reference.py check
python -B tools/upstream.py checkout
python -B tools/upstream.py check
python -B tools/upstream.py build
python -B tools/patch_review.py --verify-hunks
python -B tools/candidate.py --release
```

已经有干净的锁定上游和构建依赖时，可跳过首次下载和检出。已有上游目录不会被自动覆盖。保留 `.work/upstream/folia` 下展开的各个源码仓库。最后一条会在全新的 `.work/candidate-*` 下同时输出 **`CocoHeart-1.0.0-MC26.3.jar`** 和 `candidate.json`。用于本项目试验时二者放在同一目录。日常直接运行 JAR 即可。

发行构建复用已校验的输入文件与依赖，使用 `--offline --no-build-cache --rerun-tasks`，不从 Gradle 任务结果缓存取编译产物。不带 `--release` 的构建仍生成 `CocoHeart-26.3-dev.jar`。不要把这两个文件互相改名，旧版长跑试验套件仍绑定开发包。旧版工具及报告按当时的提交复查。

```sh
python -B tools/candidate.py --test "<本次候选目录>"
python -B -m unittest discover -s tools
python -B -m unittest discover -s verification/maintenance
python -B tools/preflight_trial.py --candidate "<本次候选目录>"
python -B tools/diagnosis_trial.py --candidate "<本次候选目录>"
```

`--test` 会离线展开游戏和库、校验内层版本及补丁指纹，把全部插件接口类与官方 Folia 31 做字节比较，并运行启动器与文件回归。个别故障场景故意写坏临时文件或中断专用进程，请核对整体退出码。工具使用受控回环环境和新建目录，不可指定生产服作为试验目录。

## 识别拿到的版本

```sh
java -jar CocoHeart-1.0.0-MC26.3.jar --version
java -jar CocoHeart-1.0.0-MC26.3.jar --check
```

第一条只读产品标识，空目录也能运行。预期输出 `CocoHeart 1.0.0  /  Minecraft 26.3  /  Folia 31`。第二条检查运行准备情况。0 代表本机文件可用，2 代表还需准备或修复文件，1 代表检查未完成或路径不可用。首次空目录返回 2 属于预期。检查不会下载文件。

启动器对外报告产品版本 1.0.0，内层服务端的 `Implementation-Version` 也为 1.0.0。Folia 的 `ServerBuildInfo` 仍按游戏版本、整数构建号和上游 Git 提交显示，例如 `26.3-1-HEAD@78a3f62`。其中 1 是 CocoHeart 的构建号，31 是锁定的 Folia 构建号，两者分开。内层 `Build-Time` 固定为 #250 的来源时间 `2026-12-20T14:48:38Z`，不代表本机编译结束时间。产品不会伪报为官方发行包。

## 验证重建结果

再次运行 `python -B tools/candidate.py --release`，保留两个独立输出目录。两边分别执行 `--test`。按[本轮重建记录](evidence/release-1.0.0.json)核对外层 `sha256`、内层 `serverSha256` 和 API 包。Linux 可用 `sha256sum`，Windows 可用 `Get-FileHash -Algorithm SHA256`。不要只看清单中抄录的值。

本机 Windows x64、Microsoft OpenJDK 25.0.4+7、Gradle 9.8.1 两次发行构建各实际执行 10 项任务。启动包 577 个条目，内层 22,074 个条目，API 包 2,635 个条目，三者各自字节一致。插件 API 的 2,435 个类与官方包一致。内层由 21 个主题覆盖 75 个目标文件。变更编译器、操作系统或依赖时应重新建立对照，不能承诺跨环境得到同一指纹。

[从头编译遇到的差异与修正](patch-policy.md#从头编译时的实体计数) · [构建和回退约定](../CONTRIBUTING.md) · [插件支持范围](plugin-api.md)
