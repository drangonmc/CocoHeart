# CocoHeart 接手卡

更新于 2026-12-23。开发候选使用 [#271](https://github.com/drangonmc/CocoHeart/pull/271)，[整合复测与交付边界](integration-1.0.1-dev.md)和[原始编号名单](review-1.0.1.md)分开。可复核副本放在本地 `.work/delivery/CocoHeart-1.0.1-dev-c4349d5/`。先看 `.work/records/nineY-101-{full-verify,candidate-day,candidate-pair-b,delivered-startup,live-candidate-suite,live-suite-replay,archive-rebuild}.log`。

1.0.0 基线为 #252，修前复现见本地 `.work/records/nineY-101-{initial,baseline}.log`。**单人首日和双人同箱短测完成，继续同世界互动。尚未切换正式服。** 先读[新的产品目标与执行顺序](play-first.md)。#246 是这一轮的起点。旧实体保护已选取并扩充为 #267，根工作树保留此前草稿。配方并发草稿未合入，不能用其结果代表本轮主线。

[第一天的操作与等待](first-day.md) · [开服与整套回退](first-day-start.md) · [受控试验结果](evidence/first-day.json) · [服主黑盒对照](field-comparison.md)。试用包为 `.work/delivery/CocoHeart-26.3-First-Day-20261220.zip`，使用 #246 核心，外层指纹开头 `fe39a54204ec`，只建新世界。首日使用图形客户端自动操作，原档和备份两次回家均核对箱子、工具与进度。复核 `.work/records/nineY-play-day-{coco,folia}-fire.log` 和 `nineY-play-package-release-a.log`。早期失败与单名额官方拒绝保留。

[双人同箱实测](shared-chest.md)与[记录](evidence/shared-chest.json)延续上述首日副本，参考 `.work/records/nineY-play-friends-d.log` 和 `nineY-play-friends-folia-e.log`。两人点取最后一块时双方均出现过短暂的客户端预测纠正，关箱前与重开后的归属一致。双人并排画面见 `.work/delivery/26.3-Shared-Chest-20261220/`。接着验证两人主动争抢掉落物、换装、骑乘、死亡重生及跨区往返，再测飞行时的基地等待。

历史专题见[保护版交付记录](stage10-guard.md)、[升级前的内容保护](legacy-content.md)、[四地演练](base-drill.md)、[持续验收进度](qualification.md)、[长跑试验包](longrun.md)和[迁移与撤回](startup.md)。当前没有持久的隔离 Linux 机器，服主要求先备好测试包和记录工具。仅在本机做短时隔离验证。

先看[补丁检查清单](patch-policy.md)。当前没有满足新规则的目标机前三名证据，不新增性能优化。[主题索引](../patches/26.3/README.md)列出 21 份当前补丁和旧编号。合批使用 `.work/candidate-h63wljj9` 验证，旧包的清单不能用于新源码核验。

1.0 发布准备已单独核对[禁用编译结果缓存的重建差异](patch-policy.md#从头编译时的实体计数)。实体统计命令原来每次编译生成不同的临时变量名，等价改写后两次开发包内外层逐字节一致，实服人数 0、1、2 的计数正确。复测见 `.work/records/nineY-rel100-fix-*.log`。[1.0.0 版本与构建](release-build.md)在独立目录禁用 Gradle 任务结果缓存实际重编两次，外层、内层和 API 包一致。见[对应指纹](evidence/release-1.0.0.json)，`.work/records/nineY-rel100-release-*.log` 和 `.work/delivery/CocoHeart-1.0.0/`。开发者分发材料与目标机正式验收分开处理。

开发者使用 [1.0.0 说明](developer-1.0.0.md)和 [RegionHello 示例](../examples/region-hello/README.md)。产品与开发包分开构建。交付目录 `.work/delivery/CocoHeart-1.0.0/`，外层指纹开头 `cad40ce0cb2e`。两种插件描述、两地三次命令、排队期间撤权、重启与停用均有单独记录，见[接口实测](evidence/developer-1.0.0.json)与 `.work/records/nineY-rel100-*.log`。图形单人首日与双人同箱使用这次的 JAR 重跑，分别核对 71 份首日资料和双方重登格位。本次工作只准备开发者交付物。对外发布状态以对应版本页面为准，是否切换正式服由服主另行决定。

## 1.0.1 独立复测

- **P2-TOOL-01 · 开发套件链接**　核对 127 处固定源码链接。37 处本轮引用随交付记录锁定 #252，其余 90 处指原有历史补丁。重建两次 ZIP 相同，旧发布目录未覆盖。见[记录](review-1.0.1.md#开发套件中的源码链接)和 `.work/records/nineY-101-kit-*.log`。

- **P2-TOOL-01 · 版本查询**　1.0.0 将版本与额外参数混用时会进入启动准备。现明确用法并返回 2，保留自检与诊断原有组合。见[说明](startup.md)、`.work/records/nineY-101-version-*.log`。

- **P2-TOOL-01 · 分段续传**　1.0.0 第一段两次临时故障后成功，第二段首个 503 即放弃。现仅在整段完成后重置次数，保留半途断流和持续故障上限。见[操作说明](startup.md#下载提示)、`.work/records/nineY-101-{retry-layer,window-complete-recheck-2}.log`。

- **P1-PERF-02 · 架子变化**　无权限插件时的架子转向，以及答复期间换架，均曾错误提示权限不可用。中英文协议消息和实际双向交换另验。见[判定和回退](review-1.0.1.md#置物架提示)、`.work/records/nineY-101-notice-*.log`。

- **P0-BOOT-01 · 旧内容识别**　保留旧服历史触发的复查。原 1.0.0 交付物会写空四种实体中的旧方块。五组旧服新建世界和完整回退见[实测](review-1.0.1.md#旧实体载具与嵌套定义)。核对 `.work/records/nineY-101-{entity-*,embedded-*}.log`。原始草稿仍在根工作树，不含额外嵌套修复。

- **P1-BUG-05 · 门内跨格**　移过同一门内的格线 0.1 格曾导致申请失败。现检查同一门体、世界、乘客和地区，另保留同一次回调内离开再回来的对照。见[边界与复测](review-1.0.1.md#下界门内跨格)和 `.work/records/nineY-101-{gate-*,live-gate-*}.log`。

- **P2-PERF-03 · 宠物跟随**　实服复现同地区无效坐标到达实体移动、跨区无效坐标使地区调度报错。保留调度和频率，单独核对插件回调后的位置。见[复测](review-1.0.1.md#宠物跟随的无效落点)和 `.work/records/nineY-101-pet-*.log`。

- **P1-PERF-02 · 坐骑回调**　带箱驴在开窗后的取货检查中被移动、移除或换箱时，旧许可作废。普通取货和明拒均单测。10 组窗口实测及 123 组工作站与商人对照通过。见[记录](review-1.0.1.md#带箱坐骑的旧窗口)、`.work/records/nineY-101-mount-*.log`。

- **P1-BUG-04 · 点击中途换格**　1.0.0 真实点击时清空首格报错，换成另一个桶后重开出现两份 13 颗绿宝石。四组单侧落盘和两次重开已通过，另测双箱两种中断顺序和七类容器。见[复核](review-1.0.1.md#点击过程中换格)、`.work/records/nineY-101-{slot-*,slots-*,click-*}.log`。

- **P0-DATA-01 · 同块机器接力**　实测木桶与漏斗 64 变 65，合成器退回用掉的 1 根原木。3 组已从盘上确认玩家新、方块旧，两次重开通过。首版漏记取消掉落后的扣料，已撤换。见[对照](review-1.0.1.md#同区块机器与玩家)、[成本](performance.md#同区块接力的新增成本)及本地 `.work/records/nineY-101-machine-*.log`。

- **P1-BUG-04 · 手持物与换窗**　1.0.0 满包重登后打开木桶，13 件只在闲置菜单，磁盘为 0。修后连续两次中断，打开时磁盘仍有 13 件。嵌套开窗只登记一次，关窗清零。见[记录](evidence/full-cursor.json)、`.work/records/nineY-101-{cursor-actual,view-before-after,window-*}.log`。

- **P0-DATA-01**　旧程序重开合计多 1。两车的同一次实际搬运现在一起记录。四组各中断一次、重开两次通过。见[复测](review-1.0.1.md#两辆矿车与玩家)和 `.work/records/nineY-101-{cart-old,relay*,variants-a}.log`。

- **P0-OPS-01 · 追加日志**　核对带明确服务器来源的二次启动、正常结束、两种关服汇总错误和非目标插件。41 组回归通过。见 `.work/records/nineY-101-diagnosis-session-{red,green}.log`。

- **P2-PERF-02 · 首次建凭据**　读锁和写锁都能复现残留。只在首次升级时先取得主库独占锁。两种占用解除后均连开两次读回 1275，已有空凭据仍拒绝，未自动删除。恢复须按[账本与配套凭据](stage9-matched-restore.md)整套回退。见 `.work/records/nineY-101-{LedgerBusyCheck-red,ledger-reader-red,ledger-final}.log`。

- **P2-PERF-02 · 草稿价格**　内部寄存与新建草稿表拒绝非正价，旧表沿用原结构，不删除历史记录。正价重试、旧草稿和回退验证见 `.work/records/nineY-101-{DraftPriceCheck-red,price-green}.log`。

- **P1-BUG-06 · 保存路径**　修前裸相对路径抛空指针。当前目录首次保存、同目录与跨目录轮换、写入异常、统计和压缩文件系统权限复测通过。Windows 未执行 Linux 专用的跨目录确认及其拒写分支。#256 的独立 Linux 检查覆盖普通账号权限和原有拒写场景。见 `.work/records/nineY-101-relative-{red,green}.log`。

- **P2-TOOL-01 · 离线盘点**　单独四文件包复查 1.0.0 正式目录和开发包。61 份试验世界资料及 21 份交付文件未变。见 `.work/records/nineY-101-{initial,content-green}.log`。

- **P0-OPS-01**　1.0.0 诊断四条带记录器的业务告警时误返 0。用真实日志格式重放，修后返回 3。36 组只读回归通过。见 `.work/records/nineY-101-{diagnosis-red,diagnosis-green,real-log}.log`。

## 从这里继续

1. 先核对用户最新要求、当前分支、本地未提交内容和远端主分支。若上次中断，先查对应拉取请求、运行中的任务和测试日志。不要重复推送、覆盖半成品或拿上一次的成功日志顶替本次结果。
2. 读[路线图](../ROADMAP.md)中的当前执行顺序，按需打开[复测入口](../CONTRIBUTING.md)。版本与上游来源只以 [baseline.json](../baseline.json) 为准，当前为 26.3、Folia 第 31 版、Java 25。
3. 历史保护版构建 `.work/candidate-wk72z3ft`，指纹开头 `498cb4750a6e9611`。此前 #216 和官方 Folia 31 都会写空未注册的旧日历，不要用它们打开真实旧世界。见[离线盘点](content-check.md)、[复现、保留与回退](legacy-content.md)、`.work/records/nineY-guard-*.log`。两组真实旧版日历、普通物品、同名维度及垂泪藤误拒现场均要保留。当时为 20 主题、69 个上游文件。[旧版原生玩家档](legacy-players.md)的存取、拒启和回退见 `.work/records/nineY-legacy-players-a.log`。新程序独立复测了[五档 15 场、四人弱网与交易](stage10-guard.md)，优先使用 `CocoHeart-26.3-Bases-Recorder-20261220.zip` 和 `CocoHeart-26.3-Offline-Review-20261220.zip`。复查 `.work/records/nineY-guard-*.log`。[副手、收纳袋和嵌套潜影盒](legacy-players.md)新旧两轮验物与回退通过，见 `.work/records/nineY-legacy-pockets-*.log`。[双向漏斗原版对照](wave-reference.md)五次开服 2,280 项通过，见 `.work/records/nineY-waves-vanilla-1.log`。[四地连续进退](wave-results.md)的 4、8 人主场和副本通过，提前停止未误报，见 `.work/records/nineY-waves-*.log`。[直接读盘版](wave-disk.md)两次封装一致，主档、旧备份、漏斗和三组反例见 `.work/records/nineY-waves-4d*.log`。[进退分档](wave-results.md)50、100、200 人短测完成，见 `.work/records/nineY-waves-{50c,100d,200d}*.log`。[外部审查核对](deepseek-review.md)已查双箱两种中断，见 `.work/records/nineY-audit-double-before.log`。补丁检查器已通过 20 主题正反序和旧 45 份补丁清点，见 `.work/records/nineY-audit-hunks-clean.log`。回执线程边界已在官方和原候选复核，见 `.work/records/nineY-audit-receipt-*.log`。Neon 的 #211 Linux 空服重开与 #235 独立检查见[验收进度](qualification.md)。没有地区读数仍返回 3，补充解释见 `.work/records/nineY-neon-empty-*.log`。[区块落盘顺序](deepseek-review.md)候选 `.work/candidate-x7_htgv6` 通过 11 项顺序和两组单侧中断。启动等待与建场超时保留，见 `.work/records/nineY-audit-*sync*.log`。[工作站与商人](deepseek-review.md)原 66 项中 60 项不符，修订后 123 项通过。候选 `.work/candidate-d3dyckth`，详见 `.work/records/nineY-audit-workbench-*.log`。20 主题覆盖 70 个文件。[重生锚](deepseek-review.md)已在官方和旧候选复现。修订版 `.work/candidate-aaacdz_r` 充能依次为 2、1、0，重开为 0，见 `.work/records/nineY-audit-anchor-*.log`。已核对自动保存分组、插件主题、地形回执和接口说明，见[审查记录](deepseek-review.md)。[传送门事件](deepseek-review.md)候选 `.work/candidate-bbq8xk3u` 通过 14 项、原生双向下界门和物品复查，见 `.work/records/nineY-portal-*.log`。保留观察插件第一轮未覆盖释放后运转的失败。[个人边界](deepseek-review.md)两地区共用与结束事件改写已复现，修后两次通过，候选 `.work/candidate-q9fxy3om`。20 主题、74 个目标，见 `.work/records/nineY-border-*.log`。后续审查按实际游玩影响安排。长跑工具补了[断档复核](longrun-checks.md)，见 `.work/records/nineY-record-span-{before,after}.log`。没有持续长测或正式切换。
4. 第九阶段已验多文件文字辅助类、主动取消、普通玩家默认公告、特定发行版定时公告与回城。复跑 `cancel_trial.py`、`audience_trial.py`、`bulletin_trial.py --reviewed`、`publisher_trial.py`、`soak_trial.py`，参考贡献说明与 `.work/records/nineF-*.log`。已确认 TP Spawn 1.3.1 的冷却漏记，独立修订版在两个核心各通过 32 轮双人试验。见 `.work/records/nineG-*.log`，后续优先复测作者新版。领地与箱锁待提供正式副本。三人同区退出时等盘会叠加，旧告警的逐笔时长未知。见 `logout_trial.py`、`logout_report.py` 和 `.work/records/nineG-disk-*.log`、`nineG-retry-*.log`、`nineG-final-*.log`。只在隔离测试中模拟慢盘，未改生产核心。下一步按补丁清单补足目标 Linux 高峰、插件和前三名证据，先查配置，不取消写盘确认。
5. 另保留第八阶段跑图缺口。用 `--bend` 比较一个、两个、三个地形线程，记录每个角色当前区块及前方 1 至 3 区块的实际接收。首批交付包 `0bccc3f2` 单线程有 14 步脚下缺口，前方 1 至 3 块缺口的步数分别为单线程 160、两线程 47、三线程 0。三场都完整跑完，不要用重跑掩盖失败。继续在授权的目标机副本核对满盘、长跑、备份账号、真实公网和客户端画面。GitHub Ubuntu 已验普通账号替换外来文件。没有在正式服或真实玩家数据上测试。查 `.work/records/n9*.log` 和首批报告，未安排后台长测。

## 每次结束只更新必要信息

保留这张卡简短。更新日期、当前编号、最近确证的提交与包、测试入口、新发现、未完成项，以及下一件有明确通过标准的工作。把详细数字、失败和撤回方法放到单独报告。若还有任务在运行，记下工作目录、进度和查看办法。没有长期任务时也写清楚。

新对话可直接说“继续 CocoHeart，请先读 AGENTS.md 和 docs/handoff.md，核对仓库实际状态后从下一项开始，按既定流程实测、独立提交和合并。用服主能懂的话告诉我结果。”
