# 第九阶段 · 真实第三方插件兼容清单

只对表中版本和动作负责。下方公开查询类的试验每次在独立世界测试一款公开插件，核对命令实际属于该插件，再由三个分处不同地区的脚本角色执行命令并接收回复。没有同时安装多个同名命令插件。检测与启用使用[旧消息插件说明](legacy-messages.md)的逐份确认机制，默认关闭。

[新增真实公告及回城实测](publishers.md)单独记载原生插件和旧版专门适配，使用同一文件的准确版本进行判断。

[个人仓库、设家和经济插件](services.md)包括不同存储方式与停用复测。AxoVaults 2.0.4 使用 YAML 时，仓库开着就停用会丢物。请先读该页的限制。

[五插件同服](combination.md)验证两款仓库分别搭配经济、设家与公告。AxoVaults 只在已核验的[维护入口](maintenance.md)下通过开窗维护。

[五插件弱网联调](flights-team.md)包含 ServerHomes、HaiEconomy、VaultUnlocked、MintAutoBroadcast 与 Quick-EnderChest，分别检查业务和收到的区块。

## 个人末影箱

两名脚本玩家相隔 3,072 格。每款插件分别在官方 Folia 第 31 版与本轮交付包上各跑一组。每组从空白世界开始，实际执行插件命令、从第 7 格快捷移物、重开服务器后重新打开核对。两个角色的第 0 格分别为 9 颗绿宝石与 7 颗钻石，背包都没有副本。见[两端实测](evidence/ender-storage.json)和[发行文件指纹](../verification/service-plugins.json)。

| 官方发行文件 | 玩家命令 | 验证结果 |
| --- | --- | --- |
| [Quick-EnderChest 1.6.0](https://modrinth.com/plugin/quick-enderchest/version/U6kl4fOL) | `/ec` | 两端通过 |
| [Ender Link 0.2.0+mc26.3](https://modrinth.com/plugin/ender-link/version/KwytWE7a) | `/enderlink` | 两端通过 |
| [EnhancedEchest 1.3.0](https://modrinth.com/plugin/enhancedechest/version/kXemBT70) | `/enderchest` | 两端通过，另授予本人打开权限 `enhancedechest.command.open` |

未把有同名命令的样本同时安装，未验证查看他人背包、崩服中断或每个扩展选项。上述三款直接用原文件，不经过旧消息插件的转换。复测使用 `tools/service_trial.py`，参数为 `--case quick-enderchest`、`--case ender-link` 或 `--case enhancedechest`，加 `--plugins "<样本目录>"`、`--candidate "<候选目录>"` 和确认协议后的 `--accept-eula`。将候选参数换为 `--official` 测官方。样本文件名为相应的 `--case` 值加 `.jar`。

## 已实际运行

| 公开发行版本 | 官方 Folia 第 31 版及 #89 | 本轮候选 | 实测范围 |
| --- | --- | --- | --- |
| [Simple /ping](https://modrinth.com/project/simple-ping-command) 1.0 | 未启用 | 三位玩家通过 | 实际执行 `/ping`，回复数字对应操作者的延迟 |
| [Simple Ping](https://modrinth.com/project/simple-ping) 1.0-SNAPSHOT | 未启用 | 三位玩家通过 | 相同命令，核对包含颜色的回复及数值 |
| [Ping Viewer](https://modrinth.com/plugin/pingviewer) 1.0 | 未启用 | 三位玩家通过 | 插件登记命令处理器并返回带颜色的文本 |

三个文件都缺少 Folia 支持声明。没有改写下载文件，均使用原有插件名、命令和版本。效果仅限 9 次本人延迟查询，不代表其他指令、用户界面、长时间运行、停用后热加载或同名插件并存。客户端是本机脚本，未通过真人画面评估颜色。观察值仅用于核对发给了谁，不能用来比较网络性能。

## 已核对发布文件，未启动

| 版本 | 观察与下一步 |
| --- | --- |
| [EasyPing](https://modrinth.com/plugin/easyping) 1.0.0 | 发布包包含两个类，超出本批单入口范围。需另验辅助类与实际配置 |
| [Ping Command](https://modrinth.com/plugin/ping-command-mahinbro001238) v1.0.1 | 包含多个类和统计组件，未纳入当前兼容范围 |
| [Player Ping](https://modrinth.com/plugin/ping-players) 1.2.1 | 已声明支持 Folia，后续按原生加载流程验收 |

[版本、文件指纹与许可清单](../verification/public-plugins.json)固定六份样本的 Modrinth 版本编号和 SHA-512、SHA-256。每份下载文件都与发布平台提供的 SHA-512 一致。游戏程序、第三方插件与其源码不随清单分发。

## 配置与语言

独立的试验插件在启用时保存默认配置并读取中文和默认回复。普通命令只读取已经准备好的文字。中文角色第一次收到“欢迎来访”，英文与法文角色均收到默认的 HelloGuest。修改文件后重开同一个世界，三人分别收到“热可可”和 WelcomeBack，文件保持服主修改后的内容。法文用于检验缺少翻译时的回退，没有做自动翻译。

新增的调用范围包括命令名比较、插件自己的命令处理器、启动与停用日志、语言选择、固定文字和颜色。运行中不得更新插件字段。每个世界另放一个会把最后操作者写入共享字段的反例，必须拒绝，即使已在确认清单中。未开放运行中改配置、共享可变数据、任意磁盘读写和跨区读玩家数据。

## 如何复测

从上述项目选择清单中一致的版本，将前三个文件按项目短名保存为 `simple-ping-command.jar`、`simple-ping.jar`、`pingviewer.jar`，放到单独的样本目录。脚本逐份核验两个指纹，任何差异都会中止该试验。按[开发说明](../CONTRIBUTING.md)准备隔离目录并同意游戏协议后运行。

```text
python tools/plugin_trial.py --candidate "<候选目录>" --plugins "<样本目录>" --accept-eula
python tools/plugin_trial.py --case languages --candidate "<候选目录>" --accept-eula
```

用 `--official` 替代候选参数可做官方对照。单独选择某一版本使用 `--case` 加项目短名。对照版拒绝样本会返回 2，保存实际清点记录。[第一轮实测](evidence/public-plugins.json)保留各版本及消息摘要。关闭兼容时删除相应清单条目并重启。若未来上游已支持，仍需核对三种语言、实际回复和运行中改写反例后再移除相应改动。
