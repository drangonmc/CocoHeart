# 地区状态和个人延迟栏

玩家觉得卡时，先用 `/cocostatus here` 看自己的网络延迟和脚下地区最近 15 秒的表现。服主可以从控制台执行 `cocostatus report`，查看哪些地区每刻耗时较长。两项读数各有用途，单次结果无法确定卡顿原因。

这是可选插件。适用本项目锁定的 26.3 和 Folia 31。停服后只将 `CocoHeartStatus-1.0.0.jar` 放入 `plugins/`。不装不会改变游戏。升级上游前需重验内部统计接口。

| 命令 | 默认可用者 | 效果 |
| --- | --- | --- |
| `/cocostatus here` | 玩家，`cocoheart.status.self` | 只把延迟和允许显示的本地区统计发给本人 |
| `/cocostatus show` | 玩家，另需 `cocoheart.status.bar` | 约每 20 刻刷新自己的延迟栏。默认不显示，不跨登录保留 |
| `/cocostatus hide` | 本人 | 撤权后仍能关闭，不影响别人 |
| `/cocostatus report` | 管理员，`cocoheart.status.report` | 世界、地区编号、中心区块、人数、实体数、区块数和近期耗时。含位置，勿给普通玩家 |
| `/cocostatus reload` | 管理员，`cocoheart.status.reload` | 只重读本插件设置，格式错误则保留上次有效设置 |

## 如何读报告

按每个地区最近一段时间的每刻耗时 P95 从大到小排。把有效耗时从短到长排列，P95 对应排到 95% 位置向上取整的一刻，P99 同理。最长一刻另列。偶发的暂停可能只出现在最长值里。小样本的 P99 可能就是最长一刻，需连同刻数一起看。统计来自 Folia 自带的 15 秒窗口，包含启动中和当前正在执行的刻。每刻耗时和两刻起点之间的间隔含义不同。

地区会合并和拆分，编号会变，中心是区块坐标。地区内没有玩家也可能有工作和样本。缺少有效读数时提示未测。报告只列出设置允许的条数，不列玩家名单。

## 修改和撤回

首次启动生成 [config.yml](../extensions/status/src/main/resources/config.yml)，路径为 `plugins/CocoHeartStatus/config.yml`。`language` 填 `auto`、`zh` 或 `en`，自动模式按玩家客户端语言选择中文或英文。控制台使用中文。`report-limit` 可填 1 至 10。`world-defaults` 控制能否打开个人延迟栏以及普通查询能否看到当地统计。

要让下界只显示本人延迟，在 `worlds` 中的 `"minecraft:the_nether"` 下将 `ping-bar` 和 `region-details` 都改成 `false`，再重读配置。改回 `default` 或删去该覆盖即可继承。切入禁用世界或撤权后，已开的栏在下次刷新时消失。返回或恢复授权后需主动开启。管理报告始终单独验权。

首次加载就出错时插件会停用，原文件留在原处。先核对配置，再正常重启。要撤回，停服移走该插件，保留配置供以后使用。它没有修改玩家档、世界或数据库。

## 复核范围

用 Java 25 和已准备好的锁定依赖执行 `python -B tools/status_build.py`。同意游戏协议且已有候选时，执行 `python -B tools/status_trial.py --candidate "<候选目录>" --accept-eula`。

[试验记录](evidence/status.json)保留初次 Windows 控制台中文识别超时。改查 UTF-8 游戏日志后通过 23 个观察点。加上重登和清理复核后通过 26 个观察点。两名回环测试角色在两处地区收到中英文消息和实际显示栏数据包，另核对撤权、下界限制、错误配置、退出后重登和全局停用。两人停用后均无残留。另测 12 份错误配置、超大文件和 100 个已知耗时的分位。尚未验正式客户端画面、高峰频繁查询或下一版上游。
