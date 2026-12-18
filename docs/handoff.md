# CocoHeart 接手卡

更新于 2026-12-18。**第九阶段继续检查物品交接。** 本轮先测[拆除容器](breakage.md)，见 `.work/records/nineL-*.log`，构建时曾在清单下载处连接失败，锁定清单和官方文件经校验后离线重建已通过，见 `nineL-local-build.log`。已复测[投掷器、合成器](devices.md)及下一次脉冲，见 `nineL-ready-*.log`。已复测[出发地完全卸载](departure.md)。检查 `nineL-far-*.log` 与 `nineL-clean-*.log` 的原位置、目的地与漏斗，不要把仅不可见当成完全卸载。另见[回执服务预览](receipts.md)，复测记录 `nineL-book-*.log`。下一步做弱网插件联调。先看[40 项逐条复查](production-review.md)。 [维护组件 1.1.0](maintenance.md)已复测刚关窗、取消后重试、同内容旧文件、半写文件与五插件同服。 正式服未切换。启动脚本和离线验证见[启动说明](startup.md)。先读[实物入库](intake.md)、[存档确认](journal.md)、[交接复查](ownership.md)、[独立数据库试验](database-recovery.md)、[交易簿与领货](trades.md)、[真实业务插件](services.md)、[长延时任务清理](release.md)、[插件停用](activation.md)、[重登存档](rejoin.md)、[离线保存](logout.md)、[回城冷却](cooldown.md)、[持续试验](soak.md)、[真实公告与传送](publishers.md)、[普通玩家公告](broadcast-permissions.md)、[多文件和主动取消](cancel-messages.md)、[玩家定时提醒](player-messages.md)、[第三方插件清单](public-plugins.md)、[两地同时故障](plugin-outages.md)、[旧消息插件试用](legacy-messages.md)、[跨地区复测](region-fairness.md)、[讲台物品恢复](lectern.md)、[插件兼容](plugin-api.md)、[移动中的车船](moving-cargo.md)、[配方双向恢复](furnace-recovery.md)、[特殊菜单实测](special-menus.md)、[规则变更实测](guard-recheck.md)及[接入说明](container-access.md)。先前结果见[首批记录](stage9.md)与[第八阶段收尾](stage8-closeout.md)。

先看[补丁检查清单](patch-policy.md)。当前没有满足新规则的目标机前三名证据，不新增性能优化。[主题索引](../patches/26.3/README.md)列出 20 份当前补丁和旧编号。合批使用 `.work/candidate-h63wljj9` 验证，旧包的清单不能用于新源码核验。

## 从这里继续

1. 先核对用户最新要求、当前分支、本地未提交内容和远端主分支。若上次中断，先查对应拉取请求、运行中的任务和测试日志。不要重复推送、覆盖半成品或拿上一次的成功日志顶替本次结果。
2. 读[路线图](../ROADMAP.md)中的当前编号，按需打开[复测入口](../CONTRIBUTING.md)。版本与上游来源只以 [baseline.json](../baseline.json) 为准，当前为 26.3、Folia 第 31 版、Java 25。
3. 当前交付程序指纹开头 `40302c8e2d2c29ec`，游戏构建目录 `.work/candidate-75kpohoy`，更新启动器后完整核验目录 `.work/candidate-nineK-recheck`，交付目录 `.work/delivery/26.3-intake-r1`。复测查 `.work/records/nineK-*.log` 里的 final-recheck、final-db、last、live、ground 及 solo。并行回放有一次超时，整组丢物强制刷盘告警，保留失败，单独复跑通过。无后台长测。交易入库和领取限主动接入的独立 SQLite 账本，升级回退要还原同一时间点的全套数据，禁止只换旧核心。MySQL 和 Redis 为独立 Linux 故障试验，未接正式库。下一项先在隔离世界让物品离开已卸载区块，核对源文件、目标物品和每次重启的记录数量。未确认删除前不得丢弃恢复记录。
4. 第九阶段已验多文件文字辅助类、主动取消、普通玩家默认公告、特定发行版定时公告与回城。复跑 `cancel_trial.py`、`audience_trial.py`、`bulletin_trial.py --reviewed`、`publisher_trial.py`、`soak_trial.py`，参考贡献说明与 `.work/records/nineF-*.log`。已确认 TP Spawn 1.3.1 的冷却漏记，独立修订版在两个核心各通过 32 轮双人试验。见 `.work/records/nineG-*.log`，后续优先复测作者新版。领地与箱锁待提供正式副本。三人同区退出时等盘会叠加，旧告警的逐笔时长未知。见 `logout_trial.py`、`logout_report.py` 和 `.work/records/nineG-disk-*.log`、`nineG-retry-*.log`、`nineG-final-*.log`。只在隔离测试中模拟慢盘，未改生产核心。下一步按补丁清单补足目标 Linux 高峰、插件和前三名证据，先查配置，不取消写盘确认。
5. 另保留第八阶段跑图缺口。用 `--bend` 比较一个、两个、三个地形线程，记录每个角色当前区块及前方 1 至 3 区块的实际接收。首批交付包 `0bccc3f2` 单线程有 14 步脚下缺口，前方 1 至 3 块缺口的步数分别为单线程 160、两线程 47、三线程 0。三场都完整跑完，不要用重跑掩盖失败。继续在授权的目标机副本核对满盘、长跑、备份账号、真实公网和客户端画面。GitHub Ubuntu 已验普通账号替换外来文件。没有在正式服或真实玩家数据上测试。查 `.work/records/n9*.log` 和首批报告，未安排后台长测。

## 每次结束只更新必要信息

保留这张卡简短。更新日期、当前编号、最近确证的提交与包、测试入口、新发现、未完成项，以及下一件有明确通过标准的工作。把详细数字、失败和撤回方法放到单独报告。若还有任务在运行，记下工作目录、进度和查看办法。没有长期任务时也写清楚。

新对话可直接说“继续 CocoHeart，请先读 AGENTS.md 和 docs/handoff.md，核对仓库实际状态后从下一项开始，按既定流程实测、独立提交和合并。用服主能懂的话告诉我结果。”
