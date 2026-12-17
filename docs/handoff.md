# CocoHeart 接手卡

更新于 2026-12-18。**第九阶段继续检查权限和物品归属。** [维护组件 1.1.0](maintenance.md)已复测刚关窗、取消后重试、同内容旧文件、半写文件与五插件同服。 正式服未切换。启动脚本和离线验证见[启动说明](startup.md)。先读[实物入库](intake.md)、[存档确认](journal.md)、[交接复查](ownership.md)、[独立数据库试验](database-recovery.md)、[交易簿与领货](trades.md)、[真实业务插件](services.md)、[长延时任务清理](release.md)、[插件停用](activation.md)、[重登存档](rejoin.md)、[离线保存](logout.md)、[回城冷却](cooldown.md)、[持续试验](soak.md)、[真实公告与传送](publishers.md)、[普通玩家公告](broadcast-permissions.md)、[多文件和主动取消](cancel-messages.md)、[玩家定时提醒](player-messages.md)、[第三方插件清单](public-plugins.md)、[两地同时故障](plugin-outages.md)、[旧消息插件试用](legacy-messages.md)、[跨地区复测](region-fairness.md)、[讲台物品恢复](lectern.md)、[插件兼容](plugin-api.md)、[移动中的车船](moving-cargo.md)、[配方双向恢复](furnace-recovery.md)、[特殊菜单实测](special-menus.md)、[规则变更实测](guard-recheck.md)及[接入说明](container-access.md)。先前结果见[首批记录](stage9.md)与[第八阶段收尾](stage8-closeout.md)。

先看[补丁检查清单](patch-policy.md)。当前没有满足新规则的目标机前三名证据，不新增性能优化。[主题索引](../patches/26.3/README.md)列出 20 份当前补丁和旧编号。合批使用 `.work/candidate-h63wljj9` 验证，旧包的清单不能用于新源码核验。

## 从这里继续

1. 先核对用户最新要求、当前分支、本地未提交内容和远端主分支。若上次中断，先查对应拉取请求、运行中的任务和测试日志。不要重复推送、覆盖半成品或拿上一次的成功日志顶替本次结果。
2. 读[路线图](../ROADMAP.md)中的当前编号，按需打开[复测入口](../CONTRIBUTING.md)。版本与上游来源只以 [baseline.json](../baseline.json) 为准，当前为 26.3、Folia 第 31 版、Java 25。
3. 当前程序指纹开头 `52acacee10b4f8ed`，构建目录 `.work/candidate-gfdp1gvh`，交付目录 `.work/delivery/26.3-trade-20261217`。交易簿限定独立 SQLite 和已托管货物，绝不能把同一笔货物按不同编号上架或把原经济插件余额当作这本账。见 `.work/records/nineJ-*.log`。上轮 [AxoVaults 开窗停用丢物](services.md)仍需主动保护。[可选维护组件](maintenance.md)已验证开窗关窗、光标占用及维护期间拒绝重新打开。[在线锁库](trade-busy.md)已复测等待期间的两个地区和解锁后的原单重试。[五插件同服](combination.md)两组各跑两次。维护组件与交易编译接口放在交付目录的 `optional`，编译接口不能装进插件目录。后续复查见 `.work/records/nineK-*.log`，存档检查见 `nineK-storage-verify.log`。首轮构建 `.work/candidate-px86_mvd`。已验证真实交易入库、死亡拒领及独立 MySQL / Redis 故障。升级后不可仅换回旧核心，需同一时间点的玩家和账本备份，未获授权不接生产库。补丁保持 20 份、52 个文件。保留整套停机备份。
4. 第九阶段已验多文件文字辅助类、主动取消、普通玩家默认公告、特定发行版定时公告与回城。复跑 `cancel_trial.py`、`audience_trial.py`、`bulletin_trial.py --reviewed`、`publisher_trial.py`、`soak_trial.py`，参考贡献说明与 `.work/records/nineF-*.log`。已确认 TP Spawn 1.3.1 的冷却漏记，独立修订版在两个核心各通过 32 轮双人试验。见 `.work/records/nineG-*.log`，后续优先复测作者新版。领地与箱锁待提供正式副本。三人同区退出时等盘会叠加，旧告警的逐笔时长未知。见 `logout_trial.py`、`logout_report.py` 和 `.work/records/nineG-disk-*.log`、`nineG-retry-*.log`、`nineG-final-*.log`。只在隔离测试中模拟慢盘，未改生产核心。下一步按补丁清单补足目标 Linux 高峰、插件和前三名证据，先查配置，不取消写盘确认。
5. 另保留第八阶段跑图缺口。用 `--bend` 比较一个、两个、三个地形线程，记录每个角色当前区块及前方 1 至 3 区块的实际接收。首批交付包 `0bccc3f2` 单线程有 14 步脚下缺口，前方 1 至 3 块缺口的步数分别为单线程 160、两线程 47、三线程 0。三场都完整跑完，不要用重跑掩盖失败。继续在授权的目标机副本核对满盘、长跑、备份账号、真实公网和客户端画面。GitHub Ubuntu 已验普通账号替换外来文件。没有在正式服或真实玩家数据上测试。查 `.work/records/n9*.log` 和首批报告，未安排后台长测。

## 每次结束只更新必要信息

保留这张卡简短。更新日期、当前编号、最近确证的提交与包、测试入口、新发现、未完成项，以及下一件有明确通过标准的工作。把详细数字、失败和撤回方法放到单独报告。若还有任务在运行，记下工作目录、进度和查看办法。没有长期任务时也写清楚。

新对话可直接说“继续 CocoHeart，请先读 AGENTS.md 和 docs/handoff.md，核对仓库实际状态后从下一项开始，按既定流程实测、独立提交和合并。用服主能懂的话告诉我结果。”
