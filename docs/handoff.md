# CocoHeart 接手卡

第九阶段继续。从 #162 复测，旧版 16 件插件仅保留历史记录。最新工作见[本轮记录](stage9-safety.md)，核对旧世界升级、额外写盘与补丁归属。试验日志见 `.work/records/nineQ-*.log`。

更新于 2026-12-19。**第九阶段继续。** 先读[错时还原和画面复测](stage9-safety.md)、[启动说明](startup.md)和[回执服务](receipts.md)。[多人退出和双订单](stage9-operations.md)是上轮历史记录。正式服未切换。

先看[补丁检查清单](patch-policy.md)。当前没有满足新规则的目标机前三名证据，不新增性能优化。[主题索引](../patches/26.3/README.md)列出 20 份当前补丁和旧编号。合批使用 `.work/candidate-h63wljj9` 验证，旧包的清单不能用于新源码核验。

## 从这里继续

1. 先核对用户最新要求、当前分支、本地未提交内容和远端主分支。若上次中断，先查对应拉取请求、运行中的任务和测试日志。不要重复推送、覆盖半成品或拿上一次的成功日志顶替本次结果。
2. 读[路线图](../ROADMAP.md)中的当前编号，按需打开[复测入口](../CONTRIBUTING.md)。版本与上游来源只以 [baseline.json](../baseline.json) 为准，当前为 26.3、Folia 第 31 版、Java 25。
3. 新版程序指纹开头 `4d7419d8876b1a49`，构建 `.work/candidate-wekpz6xz`，交付 `.work/delivery/26.3-safety-20261219`。日志见 `.work/records/nineQ-*.log`，查 old2、guards、external、exit、upgrade、eye、warehouse、air、cost 和 topics。只更新玩家保存主题，20 份补丁、61 份上游文件。备份必须包含独立交易核对目录。从 #162 升级已实测两次重开。下一步核对交易写入确认成本、同区自然卡顿、断流时区段就绪与名单异常。旧 16 件插件保留历史记录，26.3 另行重做。没有后台长测。
4. 第九阶段已验多文件文字辅助类、主动取消、普通玩家默认公告、特定发行版定时公告与回城。复跑 `cancel_trial.py`、`audience_trial.py`、`bulletin_trial.py --reviewed`、`publisher_trial.py`、`soak_trial.py`，参考贡献说明与 `.work/records/nineF-*.log`。已确认 TP Spawn 1.3.1 的冷却漏记，独立修订版在两个核心各通过 32 轮双人试验。见 `.work/records/nineG-*.log`，后续优先复测作者新版。领地与箱锁待提供正式副本。三人同区退出时等盘会叠加，旧告警的逐笔时长未知。见 `logout_trial.py`、`logout_report.py` 和 `.work/records/nineG-disk-*.log`、`nineG-retry-*.log`、`nineG-final-*.log`。只在隔离测试中模拟慢盘，未改生产核心。下一步按补丁清单补足目标 Linux 高峰、插件和前三名证据，先查配置，不取消写盘确认。
5. 另保留第八阶段跑图缺口。用 `--bend` 比较一个、两个、三个地形线程，记录每个角色当前区块及前方 1 至 3 区块的实际接收。首批交付包 `0bccc3f2` 单线程有 14 步脚下缺口，前方 1 至 3 块缺口的步数分别为单线程 160、两线程 47、三线程 0。三场都完整跑完，不要用重跑掩盖失败。继续在授权的目标机副本核对满盘、长跑、备份账号、真实公网和客户端画面。GitHub Ubuntu 已验普通账号替换外来文件。没有在正式服或真实玩家数据上测试。查 `.work/records/n9*.log` 和首批报告，未安排后台长测。

## 每次结束只更新必要信息

保留这张卡简短。更新日期、当前编号、最近确证的提交与包、测试入口、新发现、未完成项，以及下一件有明确通过标准的工作。把详细数字、失败和撤回方法放到单独报告。若还有任务在运行，记下工作目录、进度和查看办法。没有长期任务时也写清楚。

新对话可直接说“继续 CocoHeart，请先读 AGENTS.md 和 docs/handoff.md，核对仓库实际状态后从下一项开始，按既定流程实测、独立提交和合并。用服主能懂的话告诉我结果。”
