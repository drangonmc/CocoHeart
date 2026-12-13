# 接手 CocoHeart

先读[选版依据](docs/baseline.md)和[当前实测](docs/findings.md)。核心的自有名称为 CocoHeart，Java 包从 `cn.hotcoco.cocoheart` 开始。当前代码用于核实基线，尚未向游戏加入玩法。

## 让下一个人容易改

1. 先用一两句话写清楚玩家做了什么、现在发生什么、应该发生什么。附同一输入下修改前后的结果。不要把几种互不相干的修复放到同一次提交里。
2. 名字用游戏里能认出的对象和动作。把读取、判断和写入分开，能让人从上到下读完一件事。遇到重复的规则再提取共享功能，不先建一排空壳。
3. 易变的游戏内部调用按版本集中。稳定的物品归属、保护决定和恢复规则只接收需要的数据。不要让各个玩法保存可随时变动的游戏对象，更不能把对象拿到另一个地区直接改。
4. 中文注释解释容易做错的原因。说清由谁写入、交接后旧操作怎么办、保存失败时玩家看到什么。捕获错误必须有处理结果，不能一律当作空数据。
5. 每项对上游的改动附独立测试。写明哪个版本发生、怎么复现、何时能删。新版本已经解决的问题，在对照通过后移除自定义修复。
6. 涉及持久化的功能必须写清停用和回退方式。新增功能同时说明默认状态、依赖、关闭后是否仍有任务，以及旧数据怎么读。

## 复测准备

使用 JDK 25、Python 3.11 或更高版本、Git。命令都从项目根目录执行，系统命令名若为 `python3` 请替换 `python`。首次下载或构建需要联网。下载和运行游戏前先阅读 [Minecraft 使用协议](https://www.minecraft.net/eula)。

| 位置 | 内容 |
| --- | --- |
| `baseline.json` | 固定版本、文件指纹和迁移来源 |
| `verification/folia-26.3` | 只在测试时使用的顺序检查和存档检查 |
| `verification/compatibility` | 比较两个版本中旧插件实际引用的游戏功能 |
| `tools` | 获取、核对、编译和隔离运行的工具 |
| `.work` | 本地上游源码、下载、测试服、存档和原始日志，不提交 |

### 1. 准备并检查官方基准

```sh
python tools/test_guards.py -v
python tools/reference.py download
python tools/reference.py check
python tools/reference.py order
```

前三条应正常结束。最后一条对照七档执行顺序，返回 0 才表示顺序正确。当前官方第 31 版复现问题时返回 **2**，保留失败状态。其他错误先排查环境。不要用“能重现错误”代替“问题已解决”。

### 2. 从源码重建未修改的 Folia

```sh
python tools/upstream.py checkout
python tools/upstream.py check
python tools/upstream.py build
```

首次获取执行第一条。已有目录只核对，不自动覆盖。构建用固定的 Gradle 9.8.1 和对应 Paper 源码，缓存放在项目内。输出在 `.work/upstream/folia/folia-server/build/libs/`。由源码构建的本地文件与官方发行文件分开记录。

### 3. 本机重启和恢复演练

仅在本人同意使用协议后传入下方确认选项。脚本只新建测试目录，白名单开启，只监听本机，端口由系统分配。两个脚本分别打印本次目录，成功时写入 `result.json`，保留每次开服的原始日志。不要把测试插件装到现有服。

```sh
python tools/storage_trial.py --accept-eula
python tools/storage_trial.py --accept-eula --empty-control
python tools/migration_trial.py "<本机符合清单的旧版 Lophine 文件>" --accept-eula
```

第二条故意不给木桶，只有明确拒绝并正常停服才算达到目的。第三条只接受符合清单的旧程序，不能传入世界或正式服目录。旧版和新版各自写入临时目录。读回阶段禁止重新放置标记。

### 4. 对照自己的旧插件

把上一步迁移测试输出目录下的 `old` 作为第一个参数。最后一个参数指向仅包含待检查插件的文件夹。可先将新旧两个参数都指向同一旧环境，预期没有差异。

```sh
java verification/compatibility/src/main/java/cn/hotcoco/cocoheart/verify/PluginReferences.java "<旧测试服目录>" ".work/official" "<待测插件目录>"
```

检查程序使用 JDK 25 读文件，不加载插件。它比较旧服中存在的直接调用与新版可用的名称、参数和返回值。返回 2 表示发现差异，需逐一检查使用场景。动态加载、嵌套库、权限、执行时机和行为正确性仍要进服验证。没有发现差异只代表这一步没有发现缺项。

## 提交和升级

独立分支先写复现，再做最小修改，最后附结果与撤回方法。合并前检查是否意外带入游戏文件、玩家信息、真实配置或本地绝对路径。涉及上游的部分核对[来源说明](NOTICE.md)。程序可以按提交撤回，已经升级的存档必须使用对应版本备份恢复。
