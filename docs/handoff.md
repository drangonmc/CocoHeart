# CocoHeart 接手卡

更新于 2026-12-16。**第九阶段继续检查权限和物品归属。** 正式服未切换。先读[玩家定时提醒](player-messages.md)、[第三方插件清单](public-plugins.md)、[两地同时故障](plugin-outages.md)、[旧消息插件试用](legacy-messages.md)、[跨地区复测](region-fairness.md)、[讲台物品恢复](lectern.md)、[插件兼容](plugin-api.md)、[移动中的车船](moving-cargo.md)、[配方双向恢复](furnace-recovery.md)、[特殊菜单实测](special-menus.md)、[规则变更实测](guard-recheck.md)及[接入说明](container-access.md)。先前结果见[首批记录](stage9.md)与[第八阶段收尾](stage8-closeout.md)。

先看[补丁检查清单](patch-policy.md)。当前没有满足新规则的目标机前三名证据，不新增性能优化。[主题索引](../patches/26.3/README.md)列出 20 份当前补丁和旧编号。合批使用 `.work/candidate-h63wljj9` 验证，旧包的清单不能用于新源码核验。

## 从这里继续

1. 先核对用户最新要求、当前分支、本地未提交内容和远端主分支。若上次中断，先查对应拉取请求、运行中的任务和测试日志。不要重复推送、覆盖半成品或拿上一次的成功日志顶替本次结果。
2. 读[路线图](../ROADMAP.md)中的当前编号，按需打开[复测入口](../CONTRIBUTING.md)。版本与上游来源只以 [baseline.json](../baseline.json) 为准，当前为 26.3、Folia 第 31 版、Java 25。
3. 公开插件与语言适配见 [#90](https://github.com/drangonmc/CocoHeart/pull/90)。本轮最终构建 `.work/candidate-_w_o3y59`，交付目录 `.work/delivery/26.3-player-messages-r2-20261216`，指纹开头 `c642079c5f2d6968`。早期候选 `38d855ab053d56e9` 在退出事件当场仍有提醒，已作废并保留复现记录。20 个主题覆盖 47 个上游文件。兼容入口默认关闭，需要逐份确认。
4. 9.5 已有三款真实查询插件的命令试验，以及独立的三语言配置、玩家消息跨区与停用试验。日志 `.work/records/nineE-*.log`，公开插件保留在本机 `.work/nineE-catalog`，退出复测见 `nineE-safe-b.log`、`nineE-safe-c.log`、`nineE-repeated-d.log` 与 `nineE-twins-pair.log`。复测用 `plugin_trial.py`、`clock_trial.py` 和 `twin_trial.py`。下一步核对真实第三方定时插件和多名角色同时传送。没有明确玩家归属时不代为调度，返回任务句柄、改背包或世界的任务仍需适配。16 件插件仅作样本，正式领地与箱锁联调待提供副本。
5. 另保留第八阶段跑图缺口。用 `--bend` 比较一个、两个、三个地形线程，记录每个角色当前区块及前方 1 至 3 区块的实际接收。首批交付包 `0bccc3f2` 单线程有 14 步脚下缺口，前方 1 至 3 块缺口的步数分别为单线程 160、两线程 47、三线程 0。三场都完整跑完，不要用重跑掩盖失败。继续在授权的目标机副本核对满盘、长跑、备份账号、真实公网和客户端画面。GitHub Ubuntu 已验普通账号替换外来文件。没有在正式服或真实玩家数据上测试。查 `.work/records/n9*.log` 和首批报告，未安排后台长测。

## 每次结束只更新必要信息

保留这张卡简短。更新日期、当前编号、最近确证的提交与包、测试入口、新发现、未完成项，以及下一件有明确通过标准的工作。把详细数字、失败和撤回方法放到单独报告。若还有任务在运行，记下工作目录、进度和查看办法。没有长期任务时也写清楚。

新对话可直接说“继续 CocoHeart，请先读 AGENTS.md 和 docs/handoff.md，核对仓库实际状态后从下一项开始，按既定流程实测、独立提交和合并。用服主能懂的话告诉我结果。”
