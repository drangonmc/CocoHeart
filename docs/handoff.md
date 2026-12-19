# CocoHeart 接手卡

更新于 2026-12-20。**第九阶段继续，尚未切换正式服。** 先看[本批交付](stage9-cargo.md)、[持续验收进度](qualification.md)、[长跑试验包](longrun.md)和[迁移与撤回](startup.md)。当前没有持久的隔离 Linux 机器，服主要求先备好测试包和记录工具。仅在本机做短时隔离验证。

先看[补丁检查清单](patch-policy.md)。当前没有满足新规则的目标机前三名证据，不新增性能优化。[主题索引](../patches/26.3/README.md)列出 20 份当前补丁和旧编号。合批使用 `.work/candidate-h63wljj9` 验证，旧包的清单不能用于新源码核验。

## 从这里继续

1. 先核对用户最新要求、当前分支、本地未提交内容和远端主分支。若上次中断，先查对应拉取请求、运行中的任务和测试日志。不要重复推送、覆盖半成品或拿上一次的成功日志顶替本次结果。
2. 读[路线图](../ROADMAP.md)中的当前编号，按需打开[复测入口](../CONTRIBUTING.md)。版本与上游来源只以 [baseline.json](../baseline.json) 为准，当前为 26.3、Folia 第 31 版、Java 25。
3. 最新程序是 #216，构建 `.work/candidate-6zwxca9r`，外层开头 `341a6a90b0367357`。#217、#218 为双插件交易与掉落物试验。查看 [七份证据及指纹](evidence/cargo-build.json)、[动物乘船及单侧保存](cargo-riders.md)、[双插件交易](two-counters.md)和 `.work/records/nineY-*.log`。20 主题、69 个上游文件、31 份自研源码。新一轮优先使用 `.work/delivery/CocoHeart-26.3-Longrun-Cargo-20261220.zip`。旧 View、#210 和 #208 包仅作对照。未完成 24 小时或 10 至 15 天，没有后台长测。服主未提供持久隔离 Linux。新版 Shell 入口已修复 Git Bash 选中 Python 商店占位程序的问题，保留退出 49 及复测记录 `.work/records/nineY-drill-extract-{3,4}.log`，旧压缩包未追改。Neon 的 #211 任务单只涉及旧版工具短测。[四地机器](four-bases.md)三端已跑过供料、重开补料和再重开，见 `.work/records/nineY-base*.log`。回环角色已独立提取并复测[争抢和四人弱网压缩对照](protocol-replay.md)，见 `.work/records/nineY-protocol-*.log`。100 人联测在旧操作表下遇到[余火用尽](four-bases.md)。原版重复两次出现同样的 16 项差异。分批供燃料已在原版确认，下次不要把旧余火试验当作多人负载。后续把四地机器、多人交互与记录包合起来跑，再核对真实插件和领地箱锁、多人跑图、目标机实际负载与长跑。
4. 第九阶段已验多文件文字辅助类、主动取消、普通玩家默认公告、特定发行版定时公告与回城。复跑 `cancel_trial.py`、`audience_trial.py`、`bulletin_trial.py --reviewed`、`publisher_trial.py`、`soak_trial.py`，参考贡献说明与 `.work/records/nineF-*.log`。已确认 TP Spawn 1.3.1 的冷却漏记，独立修订版在两个核心各通过 32 轮双人试验。见 `.work/records/nineG-*.log`，后续优先复测作者新版。领地与箱锁待提供正式副本。三人同区退出时等盘会叠加，旧告警的逐笔时长未知。见 `logout_trial.py`、`logout_report.py` 和 `.work/records/nineG-disk-*.log`、`nineG-retry-*.log`、`nineG-final-*.log`。只在隔离测试中模拟慢盘，未改生产核心。下一步按补丁清单补足目标 Linux 高峰、插件和前三名证据，先查配置，不取消写盘确认。
5. 另保留第八阶段跑图缺口。用 `--bend` 比较一个、两个、三个地形线程，记录每个角色当前区块及前方 1 至 3 区块的实际接收。首批交付包 `0bccc3f2` 单线程有 14 步脚下缺口，前方 1 至 3 块缺口的步数分别为单线程 160、两线程 47、三线程 0。三场都完整跑完，不要用重跑掩盖失败。继续在授权的目标机副本核对满盘、长跑、备份账号、真实公网和客户端画面。GitHub Ubuntu 已验普通账号替换外来文件。没有在正式服或真实玩家数据上测试。查 `.work/records/n9*.log` 和首批报告，未安排后台长测。

## 每次结束只更新必要信息

保留这张卡简短。更新日期、当前编号、最近确证的提交与包、测试入口、新发现、未完成项，以及下一件有明确通过标准的工作。把详细数字、失败和撤回方法放到单独报告。若还有任务在运行，记下工作目录、进度和查看办法。没有长期任务时也写清楚。

新对话可直接说“继续 CocoHeart，请先读 AGENTS.md 和 docs/handoff.md，核对仓库实际状态后从下一项开始，按既定流程实测、独立提交和合并。用服主能懂的话告诉我结果。”
