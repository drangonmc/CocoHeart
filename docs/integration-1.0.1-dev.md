# 1.0.1 开发候选的核实和复测

**可供开发者在新目录联调。** 本轮针对 1.0.0 两份外部报告中的 17 个编号，逐项核实，对可复现的问题使用相同输入做前后对照。沿用 Minecraft Java 26.3、官方 Folia 31 与 Java 25。[#253](https://github.com/drangonmc/CocoHeart/pull/253) 确定名单与后续顺序，[#254](https://github.com/drangonmc/CocoHeart/pull/254) 至 [#271](https://github.com/drangonmc/CocoHeart/pull/271) 是 18 项独立修订。每个原编号可能有多个具体问题，修订数与编号数不一一对应。

[按编号查证据与路线](review-1.0.1.md) · [本轮运行摘要](evidence/integration-1.0.1-dev.json) · [源码快照对应提交](https://github.com/drangonmc/CocoHeart/tree/c4349d524ef3682e0e91ed8a0983ff18c4649dd453c4bf1327e030e45ab783a8) · [1.0.0 插件 API 与示例接入](developer-1.0.0.md)

| 交付对象 | SHA-256 |
| --- | --- |
| CocoHeart-26.3-dev.jar | `4c737810c4a6bcc17059740dcd0860253289030b46f102c19c62c57ea34fb471` |
| 运行时服务端 | `846c4b754cbbe958c3b5d8501c1172a6a644d4304292257cfdd47952f4b999dd` |
| 新世界隔离包 | `f0f125deaded58d230718a784dc5257c9387990593ba14b1fde374c96eac6542` |
| 本轮源码压缩包 | `cf5d818ea87573935cbbe3d0c8c134ab8111ad10c9cb9483ecaa79a410ab90e4` |

开发包显示 `CocoHeart dev`。完整开发套件共 79 项，独立解压校验所有 78 条文件指纹，另核对内含的 19 项试用包、7 项离线工具包和 824 份源码。按说明再次编译示例，与交付示例字节一致。此前 1.0.0 的原件、提交和证据保留。没有建立 1.0.1 发行标签、发布二进制或切换正式服。游戏演练全部在新建的本机副本完成。不能把一次回环试验外推到实际公网、多人高峰或长期运行。

### 从交付源码验证

两次将包含 824 个跟踪文件的同一源码 ZIP 解压到新目录。复用核对过的上游及依赖，使用 Windows x64、JDK 25、Gradle 9.8.1。两次均禁用 Gradle 任务结果缓存、强制重新执行，10 个任务全部执行，外层启动包及内层服务端的 SHA-256 与上表一致。外层 577 个条目顺序、解压内容、时间、压缩方式、扩展字段、属性、注释和 CRC 都一致。

这是开发模式复建。测试调用 `candidate.build(release=False)`，仅给 `upstream.run_gradle` 传入 `offline=True, rebuild=True`，没有改动产品版本。普通开发构建可复用任务缓存。跨系统和不同 JDK 不保证相同指纹。完整记录见上方运行摘要中的 `rebuild`。

## 先看玩家会感受到什么

- 同一普通角色用官方 26.3 图形客户端自动操作，在已准备原材料的平坦生存试验世界里砍 7 根原木，挖 8 块石头，制作工作台、木镐、箱子和熔炉，从放入燃料起，0.100 秒看到炉火，10.030 秒看到第一块木炭，20.023 秒看到第二块。开箱确认两块入箱后退出。重开原目录、再从首次停服时独立复制的 72 份文件恢复，都回到原落点，箱中 2 块、炉内空、木镐损耗 8、2 根木棍、1 块木板和两项进度一致。
- 三次客户端启动到可操作分别为 23.133、16.005、13.062 秒。加入之后至能操作分别为 841、788、761 毫秒。手动点击、公网登录和独立 Linux 客户端未测。
- 两人同箱首轮中，访客点击前已见空箱，保留为先后操作。相同备份新副本重跑时两次点击相差 11 毫秒。访客曾在本机显示 2 块木炭，84 毫秒后回到 1 块。关箱前和重开后双方各有 1 块。这是一次客户端预测纠正。另一人看到取出、放回和放置方块分别等待 22、74、77 毫秒。挖掘开始至两端看到方块消失分别为 3.083、3.096 秒，含原版挖掘时间。
- **要重新量大型仓库。** 同块机器和玩家接力现在连同出货端记录。之前 96 路同块集中搬运的一批中位时间为 0.224 毫秒，修订时同机两次为 2.222、2.213 毫秒，临时分配从约 0.12 MB 升至约 3.15 MB。[四轮对照](performance.md#同区块接力的新增成本)针对该修订时的两份程序，不能据此推算最终版本的整服 TPS。

## 17 项核对结果

按原编号归类，完整处理 3 项，部分处理 7 项，待测量 5 项，未复现 1 项，保留既有设计 1 项。部分处理表示有已修复的正确性问题，仍有成本或覆盖范围未证实。列出的 PR 只对应已处理部分。

| 编号 | 状态 | 观察和处理 | 独立修订 |
| --- | --- | --- | --- |
| P0-DATA-01 | 已修复 | 同块转运后玩家先存，旧版两次重开能多出一件。手持物、容器和原料逐格核对，合成器取消掉落的失败修订也保留。 | [#260](https://github.com/drangonmc/CocoHeart/pull/260)、[#262](https://github.com/drangonmc/CocoHeart/pull/262) |
| P1-BUG-04 | 部分修复 | 换格回调时会从首格重新定位，重开后原桶和玩家各有 13 颗。现在按原容器核对。满包光标连续中断后也能取回。 | [#261](https://github.com/drangonmc/CocoHeart/pull/261)、[#263](https://github.com/drangonmc/CocoHeart/pull/263) |
| P1-PERF-02 | 部分修复 | 开窗后的插件回调中发生位移、移除、背包替换时终止旧操作。另区分架子变化、服务不可用和明确拒绝。 | [#264](https://github.com/drangonmc/CocoHeart/pull/264)、[#268](https://github.com/drangonmc/CocoHeart/pull/268) |
| P2-PERF-03 | 部分修复 | 无效坐标曾让地区调度报错。现在本轮停止，同一只狼仍能跟到合法的微调位置。 | [#265](https://github.com/drangonmc/CocoHeart/pull/265) |
| P1-BUG-05 | 已修复 | 在同一扇下界门内跨过格线，旧版会取消申请。现核对原门面和实体最终所属世界。 | [#266](https://github.com/drangonmc/CocoHeart/pull/266) |
| P0-BOOT-01 | 部分修复 | 实测展示实体、矿车、末影人、下落方块丢失旧定义。缺失定义时升级前停止。保留原件和回退实测。 | [#267](https://github.com/drangonmc/CocoHeart/pull/267) |
| P0-OPS-01 | 已修复 | 来源前缀和多次重开的日志会影响判断。修订版复核最近一轮启动和保存结果，41 组离线样本通过。 | [#254](https://github.com/drangonmc/CocoHeart/pull/254)、[#259](https://github.com/drangonmc/CocoHeart/pull/259) |
| P1-BUG-06 | 部分修复 | 修复仅有文件名时的保存异常，并确认独立备份目录。真实导入拒绝已有非零退出，未复现一律返回 0。 | [#256](https://github.com/drangonmc/CocoHeart/pull/256) |
| P2-PERF-02 | 部分修复 | 拒绝零价与负价草稿。初次建凭据前先获取主库使用权，解除占用后可正常重开。 | [#257](https://github.com/drangonmc/CocoHeart/pull/257)、[#258](https://github.com/drangonmc/CocoHeart/pull/258) |
| P2-TOOL-01 | 部分修复 | 正式 JAR 可被离线盘点识别。修订分段重试、版本参数和开发套件文档定位。 | [#255](https://github.com/drangonmc/CocoHeart/pull/255)、[#269](https://github.com/drangonmc/CocoHeart/pull/269)、[#270](https://github.com/drangonmc/CocoHeart/pull/270)、[#271](https://github.com/drangonmc/CocoHeart/pull/271) |
| P0-BUG-01 | 未复现 | 空队列及未展开队列各 5 种补充对照，原有 20 刻和新排 50 刻延迟均保留。 | — |
| P1-BUG-03 | 待测量 | 冻结 280 毫秒期间连续修改 7 次，旧快照确认后最新改动仍待保存。等待会占预算，未证实正常区块永久得不到处理。 | — |
| P0-PERF-01 | 待测量 | 历史自然地图存在 27.250 秒样本。同一环境复测也有 2.219～3.875 秒，不能将次数相加当作硬盘调用的实测值。 | — |
| P1-PERF-01 | 待测量 | 9.51 秒为历史退出窗口。队列长度不足以算出 200 人同时退出会失败多少人。 | — |
| P1-BUG-02 | 待测量 | 实服各 200 次固定输入均复用。主动清空弱引用仍能重建，修改后旧快照保持原值。长期命中率未测。 | — |
| P2-PERF-01 | 待测量 | 提前量上限 15 刻属实，不能单靠这个参数推断真实卡顿。 | — |
| P2-ARCH-01 | 保留设计 | 特定版本适配确实存在，已有使用范围和退出条件。直接删除会影响仍在使用的配置。 | — |

### 哪些推测不能当结论

- 额外用 5 组空队列、5 组未展开队列核对地区时间变化，再排 50 刻的任务均保存正确，旧排程也保留 20 刻。不能由空队列不调整字段推断有计划刻丢失。原有非空队列的 7 组时钟回归继续保留。
- 延迟交接冻结 280 毫秒，期间连续修改 7 次，旧代确认后新值仍然待写。等待会占用每刻预算，重新排队在已经到期的工作之后。基于源码排序的 5 组顺序推演说明可有延迟，不能证明永久饿死或实际机器吞吐。没有直接清除后续修改的待存状态。
- 旧版矿车和熔炉各连续采集 200 次固定内容，均复用 200 次。试验中单独清除这两项弱引用后，重新生成内容一致，随后改变物品与配方历史也没有污染原快照。没有模拟目标机的长期 GC，仍需测量实际命中、分配和保留量。
- 真实目标冲突、已有中断标记两种旧维度导入均返回 70，未进入就绪或保存完成状态。两维度正常导入保留 10 个额外文件，第二次启动未重复导入。另一次旧版 26.2 自身启动异常与本候选分开记录。
- 中英文状态栏、配置切换、撤权、重登和停用共 26 步。停用后两端显示均清除。没有据此证明所有 Java 引用都被垃圾收集器回收，也未在全局线程强行读取玩家对象。

## 同一 JAR 的整合回归

175 项工具测试、28 项维护测试通过。21 个主题、75 个上游路径按正反顺序实际应用结果一致。候选与 Folia 31 的 API 包内 2,435 个类文件（含内部类）逐字节一致。40 个文件检查入口、启动器和游戏层检查均通过。15 组启动前核对和 41 组只读诊断均通过。原示例插件重编后内容不变，在两个地区的权限答复、重启和停用通过。

| 分组 | 使用同一 JAR 的 16 个入口 |
| --- | --- |
| 交互与插件 | 置物架提示、RegionHello、三联架、门内跨格、带箱坐骑、远程跟随、状态栏 |
| 机器与物品 | 漏斗接力、合成器出货、取消掉落、菜单替换、满包光标、两车接力 |
| 世界与恢复 | 旧维度导入及拒绝、区块失败重试与新值优先、熔炉配方复用 |

首轮 14 个入口正常结束。置物架消息和门内跨格两场因独立测试进程请求官方公钥超时停止，均按原条件重跑通过。[机器可读记录](evidence/integration-1.0.1-dev.json)同时保留两轮结果。历史试验、每份 PR 的候选和本轮整合测试各带自己的指纹，不混作一份运行记录。

另从交付的 19 项试用 ZIP 在新目录启动自然生存世界。Windows 首次启动 18.125 秒，整目录备份另行恢复后在 Git Bash 启动 13.953 秒。停服 7.172、1.344 秒，退出码均为 0。197 份文件的副本与备份独立。两次都有一条 Windows OSHI 读取性能计数器的错误，未发现保存失败。此处保持正版验证与空白名单，只测启动和维护。Git Bash 不能代替 Linux。

## 复跑入口

先按[贡献指南](../CONTRIBUTING.md)准备锁定的上游和本地缓存。所有开服场景均限使用者已同意游戏协议的隔离副本，不能指向正式目录。修前对照使用 1.0.0 交付快照和对应程序，保留原件。在源码根目录运行。

| 范围 | 复核方式 |
| --- | --- |
| 日志判定与二次开服 · #254、#259 | `python -B tools/diagnosis_trial.py --candidate "<候选目录>"`，核对带来源的四类告警和同一日志最后一次启动 |
| 离线旧内容 · #255 | `python -B -m unittest discover -s tools -p test_content_check.py`，再用[只读盘点](content-check.md)分别指定对应的开发包和发行包目录 |
| 保存与寄存 · #256、#257、#258 | `tools/candidate.py --test` 内含 [RelativeSaveCheck](../verification/files/storage/RelativeSaveCheck.java)、[DraftPriceCheck](../verification/files/trade/DraftPriceCheck.java) 和 [LedgerBusyCheck](../verification/files/trade/LedgerBusyCheck.java)，核对裸文件名、非正价与首次凭据创建 |
| 启动与示例 · #269～#271 | `python -B tools/preflight_trial.py --candidate "<候选目录>"`，配合启动器的 [LaunchCheck](../verification/launcher/LaunchCheck.java) 和 [示例脚本测试](../tools/test_region_hello.py) |
| 计划刻与冻结交接 | 完整候选检查内的 [ChunkSaveClockCheck](../verification/folia-26.3/src/main/java/cn/hotcoco/cocoheart/verify/ChunkSaveClockCheck.java) 和 [FrozenRegionCheck](../verification/files/items/FrozenRegionCheck.java) |
| 状态栏、熔炉和区块失败重试 | `tools/status_trial.py`、`tools/world_trial.py --case furnace`、`tools/chunk_recovery_trial.py`，各自追加 `--candidate "<候选目录>" --accept-eula` |

原交付件的补充空队列测试、缓存引用清除试验和排队顺序推演只在本地执行，未加入候选自动检查。记录在 `.work/records/nineY-101-{empty-queues,cache-original,automatic-order}.log`。单项复现与回退参考[接手卡](handoff.md#101-独立复测)。

## 从哪里继续

从 [#271](https://github.com/drangonmc/CocoHeart/pull/271) 的源码构建时，先按[贡献指南](../CONTRIBUTING.md)准备 Folia 与 Java，再用 `python -B tools/candidate.py` 构建开发包。用 `python -B tools/candidate.py --test "<候选目录>"` 验证。具体场景入口见[原编号及复测步骤](review-1.0.1.md)。本次交付 ZIP 使用 #271 的源码，不包括后续的证据文档。

接下来继续同世界两人争抢掉落物、交换装备、骑乘、死亡重生和跨地区往返。另在实际业务场景中对照密集仓库、跑图和集中退出。新性能补丁仍须先具备目标 Linux、真实业务组合、代表性负载和前三名证据，优先官方配置。网络安全由服主协调 Neon。没有持久环境时不承诺 24 小时或 10 至 15 天的连续运行。要撤回时停服并保留现场，在另一个目录从同一时点的完整备份恢复原程序、插件、玩家档、世界、配置、交接与恢复文件，以及配套数据库。
