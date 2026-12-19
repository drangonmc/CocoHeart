# CocoHeart 接手卡

第九阶段继续。上轮本地 8 项已经通过 #148 至 #155 合入，保留了原整合分支。最新工作见[本轮记录](stage9-operations.md)，已成交但外部回执暂缺时补登记，拦住错误归属。试验日志见 `.work/records/nineP-*.log`。

更新于 2026-12-19。**第九阶段继续。** 先读[本轮记录](stage9-restore.md)、[启动说明](startup.md)和[回执服务](receipts.md)。[上轮对照](stage9-lab.md)基于 #139 到 #147，正式服未切换。

先看[补丁检查清单](patch-policy.md)。当前没有满足新规则的目标机前三名证据，不新增性能优化。[主题索引](../patches/26.3/README.md)列出 20 份当前补丁和旧编号。合批使用 `.work/candidate-h63wljj9` 验证，旧包的清单不能用于新源码核验。

## 从这里继续

1. 先核对用户最新要求、当前分支、本地未提交内容和远端主分支。若上次中断，先查对应拉取请求、运行中的任务和测试日志。不要重复推送、覆盖半成品或拿上一次的成功日志顶替本次结果。
2. 读[路线图](../ROADMAP.md)中的当前编号，按需打开[复测入口](../CONTRIBUTING.md)。版本与上游来源只以 [baseline.json](../baseline.json) 为准，当前为 26.3、Folia 第 31 版、Java 25。
3. 当前交付指纹开头 `9e5df533a99bcf29`，构建 `.work/nineO/ready`，程序 `.work/delivery/26.3-restore-20261219`，日志 `.work/records/nineO-*.log`。本轮只改外层启动与验证工具，内层与 #147 相同，源码目录 `.work/candidate-aq6_3eau/source`。查 preflight-final、drip、boot-fixed、avatar、proxy、combined、restore、disk 和 candidate-verify。三地区退出确认同区等待，原先 10 秒未自然复现。已验证 Windows 本机真实代理、单个图形客户端和双地区整组停服还原。下一步在授权目标机对照同区多人同时退出和存储系统等待，复测真实线路及多订单备份。16 件插件联调和长期运行仍待开展。没有后台长测。
4. 第九阶段已验多文件文字辅助类、主动取消、普通玩家默认公告、特定发行版定时公告与回城。复跑 `cancel_trial.py`、`audience_trial.py`、`bulletin_trial.py --reviewed`、`publisher_trial.py`、`soak_trial.py`，参考贡献说明与 `.work/records/nineF-*.log`。已确认 TP Spawn 1.3.1 的冷却漏记，独立修订版在两个核心各通过 32 轮双人试验。见 `.work/records/nineG-*.log`，后续优先复测作者新版。领地与箱锁待提供正式副本。三人同区退出时等盘会叠加，旧告警的逐笔时长未知。见 `logout_trial.py`、`logout_report.py` 和 `.work/records/nineG-disk-*.log`、`nineG-retry-*.log`、`nineG-final-*.log`。只在隔离测试中模拟慢盘，未改生产核心。下一步按补丁清单补足目标 Linux 高峰、插件和前三名证据，先查配置，不取消写盘确认。
5. 另保留第八阶段跑图缺口。用 `--bend` 比较一个、两个、三个地形线程，记录每个角色当前区块及前方 1 至 3 区块的实际接收。首批交付包 `0bccc3f2` 单线程有 14 步脚下缺口，前方 1 至 3 块缺口的步数分别为单线程 160、两线程 47、三线程 0。三场都完整跑完，不要用重跑掩盖失败。继续在授权的目标机副本核对满盘、长跑、备份账号、真实公网和客户端画面。GitHub Ubuntu 已验普通账号替换外来文件。没有在正式服或真实玩家数据上测试。查 `.work/records/n9*.log` 和首批报告，未安排后台长测。

## 每次结束只更新必要信息

保留这张卡简短。更新日期、当前编号、最近确证的提交与包、测试入口、新发现、未完成项，以及下一件有明确通过标准的工作。把详细数字、失败和撤回方法放到单独报告。若还有任务在运行，记下工作目录、进度和查看办法。没有长期任务时也写清楚。

新对话可直接说“继续 CocoHeart，请先读 AGENTS.md 和 docs/handoff.md，核对仓库实际状态后从下一项开始，按既定流程实测、独立提交和合并。用服主能懂的话告诉我结果。”
