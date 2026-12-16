# 为什么基于 Folia 还要测试和修复

Folia 已有红石、存档、容器、插件和多地区运行能力。我们先沿用这些实现。HotcocoServer 的验收问题更具体，例如两人刚换完物品，一边先存，另一边遇到中断，重开后三本书分别在哪。

| 证据 | 处理办法 |
| --- | --- |
| 原版和 Folia 结果相同 | 保持不动。例如[等长红石分叉](automation.md)中原版也有四组金块先到，曾经错的是我们的预期 |
| 官方 Folia 与旧版 CocoHeart 在指定条件下都出现问题 | 记录复现条件和能保证的范围。例如[熔炉双向移物](furnace-recovery.md)。中断保护属于额外保证，不能据此推算日常故障率 |
| 只有 CocoHeart 出错 | 直接修自己的改动。例如[保护服务中途换人](guard-recheck.md)和本次改名后的识别错误 |
| 上游已经提供同等保证 | 用原场景复测，撤下重复部分，保留复测记录 |

## 插件兼容目标

面向整个 Bukkit、Spigot、Paper 插件生态。16 件自研插件只是样本。先核对同版本公开接口，再看启动、实际操作和停用。某个插件能启动，不能证明其定时任务、传送、经济或存档流程都正常。

[Paper 的 Folia 接入说明](https://docs.papermc.io/paper/dev/folia-support/)介绍了插件声明和识别方法。[Folia 的地区运行说明](https://docs.papermc.io/folia/reference/overview/)解释了为什么不能假定全服共用一条游戏线程。[玩家消息定时适配](player-messages.md)只覆盖已确认的具体写法。部分旧插件调用的 Bukkit 任务入口仍能编译，在本版 [Folia 调度器实现](https://github.com/PaperMC/Folia/tree/78a3f6279967dbc6dc26f7683e29ab7c35106861)中不支持原先的执行方式。

- 保留 Bukkit、Spigot、Paper 在锁定 Folia 中随包提供的接口。以后每次构建自检逐个对照官方版本的接口类文件，缺少、增加或不同都会指出。
- 传统 `plugin.yml` 和 `paper-plugin.yml` 分别用真实试验插件运行。原生路径仍需作者声明 `folia-supported: true` 并正确处理地区归属。缺少声明的简单消息插件另有[默认关闭的兼容试验](legacy-messages.md)，不会代替作者填写声明。
- 对旧插件的额外兼容需求按真实操作验证。需要在哪位玩家或哪片地区执行必须能明确判断。不能靠伪造声明、关闭地区检查，或把世界操作一律放到全局线程来代替适配。
- 涉及游戏内部类、其他核心私有功能或业务插件数据的依赖单独登记。新增共享能力放在 CocoHeart 自有命名空间，保留原有插件接口。

## 本次识别修复

试验插件使用公开的 `ServerBuildInfo` 询问当前核心是否支持 Folia。原来的改名保留了 CocoHeart 自己的名字，但是继承的判断只认当前品牌。结果按下表核对。

| 测试程序 | 传统插件识别 Folia | Paper 格式识别 Folia | 询问普通 Paper 品牌是否兼容 |
| --- | --- | --- | --- |
| 官方 Folia 26.3 第 31 版 | 是 | 是 | 否 |
| #82 | 否 | 否 | 否 |
| 修复后 | 是 | 是 | 否 |

两种格式都测试了启动事件、Spigot 配置读取、全局与地区任务，以及区块自定义数据写入、读取、删除。旧版虽然识别错误，显式使用地区接口的操作仍能完成。试验插件不会为演示错误选择而执行不安全的跨区操作。校验覆盖同版 Folia 的 2,435 个接口包类文件，未对所有 Bukkit、Spigot 或普通 Paper 的方法逐个做行为测试。[本次实测](evidence/plugin-api.json)

确认游戏使用协议后，根据[复测说明](../CONTRIBUTING.md)运行下列命令。将候选参数换为 `--official` 可对照锁定的官方版本。

```text
python tools/candidate.py --test "<构建目录>"
python tools/world_trial.py --case api --candidate "<候选目录>" --accept-eula
python tools/world_trial.py --case paperapi --candidate "<候选目录>" --accept-eula
```

第 20 个主题只处理上游运行环境识别，之前没有补丁接管这个文件。没有改调度、插件加载限制或服务端名字。撤回后会重新出现识别错误。以后若上游在保留自有名称时已正确识别 Folia，且两种插件格式都通过，可移除该主题。
