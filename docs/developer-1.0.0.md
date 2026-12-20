# CocoHeart 1.0.0 · 开发者发行说明

本次面向 **Minecraft Java 26.3 的插件作者和服务端开发者**，以独立 JAR、可重建源码和公开插件接口为交付重点。基线为 Folia 第 31 版、Java 25，构建号 1。

| 需要什么 | 选择 |
| --- | --- |
| 已有独立的 26.3 测试环境 | `CocoHeart-1.0.0-MC26.3.jar` |
| 快速编译和运行一个插件 | `CocoHeart-1.0.0-Developer-Kit.zip`，含核心、可直接编译的示例、Gradle 工程和本地开服脚本 |
| 修改核心或核对补丁 | `CocoHeart-1.0.0-Source.zip` 与[重建说明](release-build.md) |
| 对比已用接口 | `CocoHeart-1.0.0-API.tsv`，列出接口包中每个类文件的摘要 |
| 只装示例 | `RegionHello-1.0.0.jar`，对应[示例源码与用法](../examples/region-hello/README.md) |

## 核心与构建

本次发行加入独立的产品标识、无需联网的版本查询、内外层程序核验。完整发行构建禁用 Gradle 任务结果缓存。定位并修正实体统计命令中两个随编译变化的合成变量名称，保留调试信息。没有增加性能补丁或默认改变游戏规则。

```sh
java -jar CocoHeart-1.0.0-MC26.3.jar --version
java -jar CocoHeart-1.0.0-MC26.3.jar --check
```

单独下载核心时请在新建的测试目录操作。首次启动会按官方来源准备文件。使用前阅读 [Minecraft 使用协议](https://www.minecraft.net/zh-hans/eula)，只有同意后才设置 `eula.txt`。本地开发优先使用套件中预置的回环监听、正版验证与白名单。裸 JAR 不会替你预置这些选项。

核心 SHA-256 为 `cad40ce0cb2e9b12c2b1e3419a27626d8e8659e30a22f58832ac0c4aef867d82`。同一 Windows x64 环境独立构建两次，外层、内层与 API 包逐字节相同。两个构建均执行完整的 Java 验证。详见[构建记录](evidence/release-1.0.0.json)。不同系统、JDK 发行版或构建工具请重新核对。

## 插件作者需要知道的事

- 保留 Folia 地区并行和线程归属。品牌是 `hotcoco:cocoheart`，报告与 `papermc:folia` 兼容。不会伪报普通 Paper 的单线程环境。不要通过修改名称或强行补声明来加载未适配的插件。
- 以官方 Folia 31 的 API 包对照，2,435 个类文件逐项一致。这个数字包括包内的内部类。它不代表同样数量的插件或方法已经通过业务测试。两类插件描述 `plugin.yml` 和 `paper-plugin.yml` 都实测了品牌识别、全局及地区调度、区块持久数据容器的写入和读回。
- 使用实体调度器处理跟随玩家的操作。固定位置的任务交给对应地区，全局调度器处理全局工作。参见 [PaperMC 的 Folia 接入说明](https://docs.papermc.io/paper/dev/folia-support/)。
- 示例命令 `/regionhello` 允许普通玩家使用。执行时检查 `regionhello.use`，在玩家自己的地区执行前再次核对。排队期间失去权限时明确告知已取消，不发送原先的问候。示例只使用公开接口，测试专用观察插件不随核心加载。
- 已在 CocoHeart 和官方 Folia 31 分别验证两个独立地区、两名非管理员、首次运行与重启。西侧默认授权收到一次问候，东侧收到无权提示和排队后撤权提示各一次。两个客户端分别核对消息正文。另在 CocoHeart 对 Gradle 构建的插件重复这一流程。未核对所有文字样式或真人键盘输入。

[插件、权限和游戏试验记录](evidence/developer-1.0.0.json)。在源码目录完成[构建准备](release-build.md)后，可使用下列命令复测。只在已接受协议的隔离环境运行，`<程序目录>` 应包含 JAR 与配套 `candidate.json`。

```sh
python -B tools/world_trial.py --candidate "<程序目录>" --case api --accept-eula
python -B tools/world_trial.py --candidate "<程序目录>" --case paperapi --accept-eula
python -B tools/region_hello_trial.py --candidate "<程序目录>" --plugin "<示例插件 JAR>" --accept-eula
python -B tools/region_hello_trial.py --official --plugin "<示例插件 JAR>" --accept-eula
```

## 验证范围与已知限制

本次 1.0.0 程序使用脚本驱动的官方 26.3 图形客户端，完成普通生存角色空手采集、制作、烧炭、退服、重开和独立备份恢复。两名玩家随后在世界副本同时开箱、取物、放置和拆除木板，再次重登。争用时观察到短暂的客户端数量纠正，关箱前和重登后各持一块木炭。首日场地预置原料，图形试验为本机离线白名单。套件中的自然地形环境保留正版验证。

用 Windows 启动脚本和 Windows 上的 Git Bash 分别运行套件的自然地形空服与独立恢复副本，均正常保存、退出码为 0。实测已放入核对过的 Mojang 缓存，未覆盖首次联网下载。试机的 OSHI 报告 Windows 性能计数器缺失，另出现高权限运行提示和官方服务连接告警。保留日志供核对。建议在普通系统账号下使用，确认正版服务可达后再做账号试验。

**本次只建议在新建的隔离世界开发和验证。** 未验证真实账号公网体验、26.3 业务插件全集、目标机器的 200 人混合高峰、连续 24 小时与 10 至 15 天运行。含自定义方块状态的旧展示实体等仍可能丢失内容，禁止直接拿唯一旧档试升级。未承诺任意插件兼容、物理断电零损失或可直接迁移正式服。

正常停服请执行 `stop`，确认保存完成与进程退出。发生保存错误或退出码 70 时先保留现场。回退使用同一时点的完整停机副本及相配的程序、配置与插件，另建目录复查。不要把新版写过的世界直接交给旧程序。
