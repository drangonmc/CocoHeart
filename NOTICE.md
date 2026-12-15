# 来源和分发范围

独立编写的工具和说明保留仓库已有的 [MIT 许可](LICENSE)。对 Folia 所作的修改单独放在 [patches](patches) 下，适用 [GNU GPL 第 3 版](patches/PATCHES-LICENSE)。该声明不改变第三方文件的原有授权。

- 对照源码为 [Folia](https://github.com/PaperMC/Folia/tree/78a3f6279967dbc6dc26f7683e29ab7c35106861) 及其指定的 [Paper](https://github.com/PaperMC/Paper/tree/017191b1a7876578c3f0ad31c424149a3937e3bb)。分别保留 [Folia 补丁许可](https://github.com/PaperMC/Folia/blob/78a3f6279967dbc6dc26f7683e29ab7c35106861/PATCHES-LICENSE)和 [Paper 许可说明](https://github.com/PaperMC/Paper/blob/017191b1a7876578c3f0ad31c424149a3937e3bb/LICENSE.md)的来源记录。
- 2026-12-14，CocoHeart 对 Spottedleaf 编写的 [Region Threading Base](https://github.com/PaperMC/Folia/blob/78a3f6279967dbc6dc26f7683e29ab7c35106861/folia-server/minecraft-patches/features/0001-Region-Threading-Base.patch#L20325-L20338) 作[一处修改](patches/26.3/0001-preserve-tick-priority.patch)，在地区交接时保留原动作的优先级。构建工具另外为候选包写入 CocoHeart 名称和修改指纹。上游版权与原许可保留。
- 2026-12-14，同一来源的[第二项修改](patches/26.3/0002-preserve-elapsed-time-on-handoff.patch)让上次保存的时间也跟随地区交接换算，供卸载时判断是否需要保存。
- 2026-12-14，[世界保存修改](patches/26.3/0003-world-write-completion.patch)以 Folia 的地区关服流程和 Paper 的世界数据保存改动为基础，增加等待、失败重试和错误报告。原作者及许可见上述 Folia 和 Paper 来源。独立文件写入工具位于 `core/src/main/java/cn/hotcoco/cocoheart/storage`。
- 2026-12-14，[玩家保存修改](patches/26.3/0004-player-save-confirmation.patch)以 Folia 的玩家分区保存与关服流程为基础，核对写入结果并安排重试，来源与许可同上。
- 2026-12-14，[区块文件保护](patches/26.3/0005-keep-previous-chunk.patch)改动了上游 Paper 和 Moonrise 的区块写入流程。区块写入超出限制时，不再发出删除上次存档的指令。
- 2026-12-14，[区块失败补写](patches/26.3/0006-retry-retained-chunks.patch)基于 Moonrise 的区块文件任务和 Folia 的关服流程。在完整写盘时重试仍然有效的失败任务，未解决的失败向上报告。
- 2026-12-14，[世界主文件保护](patches/26.3/0007-level-file-confirmation.patch)在 Folia 对应的世界保存入口复用新旧两代文件写入方法，保留主文件的失败状态并继续处理独立数据。
- 2026-12-14，[漏斗搬运检查](patches/26.3/0008-hopper-source-recheck.patch)沿用 Paper 与 Folia 的漏斗事件流程，分开搬运样本与实际格子，在提交前复查源格。
- 2026-12-14，[物品交接记录](patches/26.3/0009-restore-paired-inventories.patch)接入 Folia、Paper 与 Moonrise 的窗口、掉落物和存档流程。`host/26.3` 的游戏接入代码和对应补丁一同适用 [GNU GPL 第 3 版](patches/PATCHES-LICENSE)。独立的分组逻辑位于 `core`。
- 2026-12-14，[车船与跨世界交接](patches/26.3/0010-cargo-and-arrival.patch)接入 Folia 与 Moonrise 的实体移动、移除和跨地区传送流程，标记货物的出发位置和抵达位置。许可与上项相同。
- 2026-12-14，[火把记录交接](patches/26.3/0011-torch-history.patch)修改 Folia 的地区合并及 Paper 的红石火把记录，保留时间顺序。来源和许可同上。
- 2026-12-14，[实体合并复查](patches/26.3/0012-recheck-entity-merges.patch)在 Paper 与 CraftBukkit 的物品、经验球合并事件后重新核对两端。上游来源和许可同上。
- 2026-12-14，[宠物跟随复查](patches/26.3/0013-recheck-pet-follow.patch)修改 Folia 在下一刻传送宠物的逻辑。上游来源和许可同上。
- 2026-12-14，[跨地区宠物跟随](patches/26.3/0014-remote-pet-follow.patch)接入 Folia 的实体任务、寻路和传送。对应的 [RemotePetFollow](host/26.3/src/main/java/cn/hotcoco/cocoheart/entities/RemotePetFollow.java) 与补丁适用同一许可。
- 2026-12-14，[黏性活塞回拉](patches/26.3/0015-sticky-retraction.patch)在 Paper 与 CraftBukkit 的活塞事件前预先核对结构，复用原有方块移动规则。上游版权及许可同上。
- 2026-12-14，[漏斗堵塞后再尝试](patches/26.3/0016-hopper-resume.patch)只调整 Paper 中既有配置的默认值，显式配置仍然有效。上游来源和许可同上。
- 2026-12-14，[村民出生与床位](patches/26.3/0017-villager-birth-bed.patch)修改 CraftBukkit 的村民繁殖事件流程，沿用上游的床位归还处理，来源和许可同上。
- 2026-12-15，[首次自动保存排期](patches/26.3/0018-spread-first-checkpoints.patch)只修改 Folia 中 Moonrise 的首次入队时间。后续检查、区块写入和卸载仍沿用原流程。独立的偏移计算在 [FirstAutoSave](core/src/main/java/cn/hotcoco/cocoheart/storage/FirstAutoSave.java)，对应上游版权和许可保留。
- 2026-12-15，[`0019`](patches/26.3/0019-identify-new-chunk.patch)标记刚生成的地形，恢复时由原版读写方块状态。上游版权与许可同上。
- 2026-12-15，[`0020`](patches/26.3/0020-finish-pending-cargo.patch)在 Folia 停服补齐传送时，登记无乘客车船的实际落点。上游版权与许可同上。
- 2026-12-15，[`0021`](patches/26.3/0021-follow-dropped-items.patch)在原版物品实体保留死亡掉落标记，并沿用 Folia 地区的移动和合并通知。上游版权与许可同上。
- 2026-12-15，[`0022`](patches/26.3/0022-track-real-containers.patch)在原版菜单执行前后核对实际变化。上游版权与许可同上。
- 2026-12-15，[`0023`](patches/26.3/0023-blocked-hopper.patch)复用漏斗格子和堆叠规则。上游版权与许可同上。
- 2026-12-15，[`0024`](patches/26.3/0024-piston-event-timing.patch)保留原版活塞供电判断和插件保护。上游版权与许可同上。
- 2026-12-15，[`0025`](patches/26.3/0025-remote-pet-rate.patch)限制原版可驯服动物的跨区尝试频率。上游版权与许可同上。
- 2026-12-15，[`0026`](patches/26.3/0026-order-player-writes.patch)分离 Folia 的自动保存快照与玩家文件写入。上游版权与许可同上。
- 2026-12-15，[`0027`](patches/26.3/0027-retain-unwritten-entities.patch)在 Moonrise 的卸载和合并流程保留未保存的实体。上游版权与许可同上。
- 2026-12-15，[`0028`](patches/26.3/0028-mounted-cargo.patch)衔接原版上下船与玩家存档的载具记录。上游版权与许可同上。
- 2026-12-15，[`0029`](patches/26.3/0029-prioritize-ready-terrain.patch)沿用 Moonrise 的玩家区块队列、网络连接和地区归属检查。上游版权与许可同上。
- 2026-12-15，[`0030`](patches/26.3/0030-acknowledged-position.patch)同步服务端传送确认时使用的两处移动起点。上游版权与许可同上。
- 2026-12-15，[`0031`](patches/26.3/0031-background-checkpoints.patch)分开 Moonrise 自动保存排队和存档确认。上游版权与许可同上。
- 2026-12-15，[`0032`](patches/26.3/0032-reuse-cart-contents.patch)对接原版箱子矿车与漏斗矿车的货物保存。上游版权与许可同上。
- 2026-12-15，[`0033`](patches/26.3/0033-bound-terrain-in-flight.patch)将原版接收确认接入地区化地形发送流程。上游版权与许可同上。
- 游戏文件由使用者从官方取得。使用前请阅读 [Minecraft 使用协议](https://www.minecraft.net/eula)。测试脚本只在调用者明确同意后，才会为新建的临时测试服写入确认。
- Lophine、Hotcoco 插件和客户端仅用于本地对照。这里不附带游戏服务端、反编译源码、第三方插件、正式服配置或玩家数据。发行前再次核对实际归档、源码提供方式和署名。
