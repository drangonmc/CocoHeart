# CocoHeart

为 HotcocoServer 开发的 Minecraft Java 版服务端核心。目标是几百名玩家能在同一个世界长期生存、建设和经营。人多时操作仍然跟手，机器照常工作，物品去向清楚，服主能定位问题和恢复。

**1.0.1 开发候选**　[17 项核实与整合实测](docs/integration-1.0.1-dev.md) · [原编号与复测步骤](docs/review-1.0.1.md) · [核心与源码指纹](docs/evidence/integration-1.0.1-dev.json)。仅用于隔离测试，未批准迁服。

**开发者入口**　[1.0.0 发行说明](docs/developer-1.0.0.md) · [示例插件与 Gradle 接入](examples/region-hello/README.md) · [构建 1.0.0](docs/release-build.md) · [核对程序指纹](docs/evidence/release-1.0.0.json) · [插件接口范围](docs/plugin-api.md)。目标为 Minecraft 26.3、Folia 31、Java 25。

**单人生存和两人共箱都已在隔离环境跑通。** [开服与回退](docs/first-day-start.md) · [首日游玩、重开和恢复实测](docs/first-day.md) · [双人同箱实测](docs/shared-chest.md) · [开发顺序与六项标准](docs/play-first.md) · [正式服验收条件](docs/acceptance.md)

**本版仅用于隔离演练。** 正式目标 200 人同时在线。历史 [#227 旧内容保护与分档记录](docs/stage10-guard.md)已用新世界测试。未达到目标 Linux 上的真实业务、客户端和持续运行条件。历史 [#195 与 #202 云端对照](docs/peak-transport.md)独立保留。

**旧服升级先用[只读内容检查](docs/content-check.md)，保留整套停机备份。** #216 和官方 Folia 31 在缺少旧日历定义时会写空对应方块、物品。新候选能在已验证的路径上[停止并保留原件](docs/legacy-content.md)。没有实现旧日历在 26.3 的玩法适配。还需核对[主档与维度](docs/stage10-import.md)、[回退](docs/startup.md)和[日志](docs/diagnose.md)。

**历史专题包含插件兼容和故障隔离。** 基于 Minecraft 26.3、Folia 26.3 第 31 版和 Java 25。先看[旧插件试用范围](docs/legacy-messages.md)、[两地同时故障](docs/plugin-outages.md)、[跨地区与假人试验](docs/region-fairness.md)、[讲台物品恢复](docs/lectern.md)、[特殊菜单](docs/special-menus.md)、[熔炉配方中断恢复](docs/furnace-recovery.md)和[移动中的车船](docs/moving-cargo.md)。当前开发包仅供隔离测试，正式服未切换。

**升级前先看[交易簿配对与停服还原](docs/stage9-matched-restore.md)。** 本地交易簿将增加同名的 `.checkpoint` 文件。请与原库一起保存，旧版不可直接接管升级后的交易资料。 [玩家交易核对目录](docs/stage9-continuity.md)位于世界根目录，和 `level.dat` 同级。第一次启动会迁移旧位置。必须备份整个世界和同一时点的交易资料。名单损坏会保留文件并停止启动。这里只建议独立验证，旧自研插件不作为迁移前提。

[上轮多人和交易实测](docs/stage9-operations.md)记录同区四人退出、双买家同价交易恢复、16 件旧插件组合及客户端真实地面采样。正常网络波动与主动断流分别报告。已有插件组合仍有 5 件未能正常使用，未验收生产迁移。

已加入[启动前自检和下载停滞保护](docs/startup.md)。[上一轮实测](docs/stage9-restore.md)覆盖原版图形客户端、Velocity、三地区退出与整套交易还原。本轮已捕获一次同区多人退出时约 9.51 秒的长停顿，原先的历史停顿仍缺逐项现场证据。仅用于隔离试验。

[上轮实测](docs/stage9-lab.md)涵盖 12 组交接中断、退出统计保护和完整游戏服接入独立 MySQL 与 Redis。[四人弱网复测](docs/reader-comparison.md)修正了旧工具对关闭压缩结果的影响。当时未自然复现长停顿，详见本轮新增证据。

此前[13 项复查](docs/stage9-review.md)已补测同区块搬运、拒写后的重登及跨区双箱。[四人压缩对照](docs/flight-diagnosis.md)保留未压缩链路的缺口和退出测量。旧版结果见[拆箱、机械、卸载和联调](docs/handoff-verification.md)、[回执试用组件](docs/receipts.md)和[四人跑图](docs/flights-team.md)。此前记录见[第九阶段 40 项复查](docs/production-review.md)、[卖家实物入库](docs/intake.md)与[仓库维护](docs/maintenance.md)。试验交易簿采用新的玩家交易记录。需要回退时须一并还原同一时刻的世界、玩家档、插件和交易库。

先看[核心路线图](ROADMAP.md)和[接手卡](docs/handoff.md)。[第七阶段记录](docs/stability.md)保留上一版的对照数据。[性能实测](docs/performance.md)记录仓库优化前后的结果、短测中遇到的停顿和仍需验证的内容。上一阶段的[红石、自动化机械和农场验收](docs/automation.md)是本轮性能修改的正确性对照。

**回退提醒**　运行中的新账本使用分批追加格式。旧程序不能直接读取尚有新记录的账本。请在升级前备份完整世界、玩家档和配置。测试世界根目录下的 `cocoheart-items.dat` 需要和存档一起备份。进程中断后，先用对应的 CocoHeart 版本恢复并核对，再考虑切换程序。不要删除恢复记录来跳过异常。

研发顺序由核心的正确性和可靠性决定。兼容目标面向 Bukkit、Spigot 和 Paper 插件生态。[兼容说明](docs/plugin-api.md)区分接口、加载与实际操作。16 件自研插件只作测试样本。

## 从这里开始

| 我想了解 | 看哪里 |
| --- | --- |
| 有权限却收不到全服公告 | [普通玩家的默认权限与订阅](docs/broadcast-permissions.md) |
| 旧插件能否带辅助类或自己停止提醒 | [多文件与主动取消](docs/cancel-messages.md) |
| 旧提醒会不会跟错人、停用后还会不会发 | [定时任务、跨世界和停用清理](docs/player-messages.md) |
| 反复上下线后提醒任务有没有清空 | [持续试验](docs/soak.md) |
| 公告和回城是否可用 | [真实公告与传送清单](docs/publishers.md) |
| 两个人同时回城时冷却会丢吗 | [TP Spawn 原包与独立修订版](docs/cooldown.md) |
| 玩家离线时为什么会卡 | [离线保存时间与复测](docs/logout.md) |
| 重登后旧插件还能用上次的玩家对象存档吗 | [重登和存档归属](docs/rejoin.md) |
| 前一次存档还在排队时连续传送、退服和重登 | [四次换世界及恢复边界](docs/handover.md) |
| 原生插件停用后，之前排队的奖励还会发吗 | [停用和再次启用](docs/activation.md) |
| 几小时后的任务会一直占住物品数据吗 | [长延时任务和地区加载要求](docs/release.md) |
| 操作到一半停用插件会少东西吗 | [扣除与发放的三种安排](docs/settlement.md) |
| 熔炉移物时玩家档只写了一部分怎么办 | [四个中断位置与八次重新开服](docs/writing.md) |
| 个人仓库、设家和经济插件能否使用 | [实测与开窗停用风险](docs/services.md) |
| 跨玩家成交、数据库失败和重新领货 | [独立 SQLite 交易簿](docs/trades.md) |
| 安全停用已核对版本的 AxoVaults | [可选维护组件](docs/maintenance.md) |
| 仓库维护期间经济、回家和公告是否正常 | [五插件组合](docs/combination.md) |
| 哪些公开插件已实际运行 | [第三方版本清单与多语言配置](docs/public-plugins.md) |
| 如何试用没有声明 Folia 支持的旧消息插件 | [试用范围、确认清单与撤销](docs/legacy-messages.md) |
| 插件能否运行，哪些能力还需适配 | [插件接口与验收](docs/plugin-api.md) |
| 数据库访问是否内置，之后如何迁移 | [共享数据库服务规划与已完成的驱动试验](docs/shared-database.md) |
| 下载进度、启动窗口退出或调整标题 | [首次开服和诊断](docs/startup.md) |
| 冰道为何会拉回、保存时谁在等、前方地形还缺多少 | [专项复查](docs/stage8-closeout.md) |
| 新箱子、车船、掉落物和弱网是否能放心使用 | [第八阶段验收单](docs/acceptance-8.md) |
| 要改某处代码，该找哪一份补丁 | [按主题查入口与删除条件](patches/26.3/README.md) |
| 哪些补丁该保留，什么情况下才做性能优化 | [补丁检查清单](docs/patch-policy.md) |
| 第九阶段的修复、权限与回退 | [首批验收](docs/stage9.md) · [中途换规则](docs/guard-recheck.md) · [保护接入](docs/container-access.md) |
| 为什么选 26.3，哪些能力自己做 | [开发基线与选版依据](docs/baseline.md) |
| 这批修复一起运行时，能保住哪些数据 | [保存、卸载与跨区验收](docs/reliability.md) |
| 第一项修复解决了什么，哪些还没测 | [地区交接与更新顺序](docs/region-tick-priority.md) |
| 玩家从两边靠近时，红石和农场会怎样 | [实体与世界运行](docs/world-simulation.md) |
| 卸载后还要等多久 | [地区交接与区块保存](docs/chunk-save-clock.md) |
| 磁盘写不进去时会怎样 | [世界数据保存与重试](docs/world-writes.md) |
| 玩家自动保存失败后怎么办 | [跨区、自动重试与重新登录](docs/player-save.md) |
| 写入区块失败时如何保护建筑 | [区块文件保护](docs/chunk-file.md) |
| 漏斗和插件同时改同一格会怎样 | [漏斗搬运检查](docs/hopper-integrity.md) |
| 背包和世界只保存了一边怎么办 | [物品交接与崩服恢复](docs/item-handoffs.md) |
| 两个人争用同一格、车船带货跨区，突然中断会怎样 | [本轮物品完整性验收](docs/item-integrity.md) |
| 开发前测到了什么 | [未修改的官方基准](docs/findings.md) |
| 玩家体验、旧服迁移和回退怎么验 | [迁服验收清单](docs/acceptance.md) |
| 以后加功能时怎样让别人容易接手 | [开发与复测说明](CONTRIBUTING.md) |

## 三个约定

1. **先保住东西。** 存档里遇到不认识的方块或物品，先拦住写入并报告原因。不能用空气、空背包或新数据库替代旧内容。
2. **先对照原版。** 每项优化都要核对玩家看得到的结果。改变玩法的选项由服主按世界决定，写清关掉后如何处理已有物品。
3. **让升级可以演练。** 固定一份可复测的基础版本。先在副本上验证新版本，再试着用完整旧备份恢复旧服。世界升级后不交回旧版直接打开。

项目名为 **CocoHeart**，自有 Java 包名为 `cn.hotcoco.cocoheart`。精确版本见 [baseline.json](baseline.json)。本仓库保留原有 [MIT 许可](LICENSE)，第三方项目及游戏文件的使用边界见[来源说明](NOTICE.md)。
