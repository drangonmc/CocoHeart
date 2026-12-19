# TP Spawn 双人回城的冷却记录

下表记录首次修订版。保护插件取消回城或改写目的地后，另见[结果提示和冷却复核](confirmed-spawn.md)。

[TP Spawn 1.3.1](https://modrinth.com/plugin/tp-spawn) 在两个地区同时第一次用 `/spawn` 时，会偶尔漏掉一人的冷却。这个问题能在官方 Folia 第 31 版和 CocoHeart 26.3 上分别出现。**使用原发行包的服主仍然会遇到它。** 本轮提供独立的插件修订方法，核心不接管各插件的冷却和传送。

## 如何认出这次故障

上次失败时，60 秒冷却开着，插件日志却在两秒内写了三次回城。本次先用原方法各跑一次，两边都通过。随后增加了以下核对。

1. 两个脚本玩家在实际不同的地区，相距 3,072 格。先拒绝回城，再恢复普通权限。各自第 6 号格保留 9 颗绿宝石或 7 颗钻石。游戏内命令都由玩家在自己所在地区执行。
2. 第一轮使用正常注册的命令。为重复测到首次写入，后续各轮在两人都停下后调用同一款插件的公开构造器新建命令。仅在临时试验里对齐两地第一次请求，等待上限一秒。错开组改为相差 8 刻。两个角色实际到达后，才只读查看原插件的两条记录。
3. 把两人送回远处，核对没有免等待权限，再次执行命令。记录客户端收到的拒绝、成功或等待提示，24 刻后核对实际位置和每个人的背包。少一条记录就标记该轮失败。漏记之外的回城、消息与位置不符也会失败。

| 核心 | 插件 | 同时开始的双人轮数 | 提前回城的轮数 | 错开两人时提前回城 |
| --- | --- | ---: | ---: | ---: |
| Folia 26.3 第 31 版 | 作者原版 1.3.1 | 15 + 32 | 0 + 5 | 未测 |
| CocoHeart 26.3，#96 | 作者原版 1.3.1 | 15 | 3 | 0 / 12 |
| Folia 26.3 第 31 版 | 独立修订版 | 32 | 0 | 未测 |
| CocoHeart 26.3，#96 | 独立修订版 | 32 | 0 | 0 / 12 |

[逐场证据](evidence/cooldown.json)保留第一次没有复现的 15 轮。8 次提前回城都与漏记的一侧完全一致，东西没有串人。修订版还在 CocoHeart 上单独给一人免等待权限，另一人按原有 60 秒规则自然到期，两人都能再回城。上述试验刻意重复空表上的首次写入，不能拿失败比例预测日常在线玩家的故障率。

## 修订和撤回

[作者的命令实现](https://github.com/HoneyBerries/TPSpawn/blob/ac4d86638b8adaebadb2f54e29fb08c3a6132b06/src/main/java/me/honeyberries/tpSpawn/SpawnCommand.java)让不同玩家共用一张普通的 [HashMap](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/HashMap.html)。两个地区可以同时往空表里写。修订版把这一张表改为支持并发写入的 `ConcurrentHashMap`，保留原先的权限、计时、消息和传送调用。没有更动核心线程、权限默认值或玩家数据。测试覆盖两个不同玩家，没有验证同一玩家的外部并发调用、失败传送时的计时或管理员同时重载配置。

独立修订版标为 `1.3.1-CocoHeart.1`，与作者发行包同名注册。关服后备份插件和配置，只在隔离副本装其中一个。撤回时关服换回原包。两版的冷却都只存在内存中，重启会重置。作者有修复版后优先复测原生新版，通过后即可移除此临时方案。

## 复测

按[开发说明](../CONTRIBUTING.md)准备 Java 25、Folia 26.3 及临时服。使用作者原包 `tp-spawn.jar`、[对应提交](https://github.com/HoneyBerries/TPSpawn/tree/ac4d86638b8adaebadb2f54e29fb08c3a6132b06)的源码原始字节和 JetBrains annotations 26.1.0。构建工具只在 `.work` 下生成新文件，先将六个类逐字节与原包比较，修改后只允许一个类有变化。沿用发行包的配置和插件描述，只更新版本号。保留许可证和修改说明。仓库没有上传第三方程序或第三方源码。

```text
python tools/tpspawn_build.py --source "<源码目录>" --original "<样本目录>/tp-spawn.jar" --annotations "<annotations-26.1.0.jar>"
python tools/cooldown_trial.py --official --plugins "<样本目录>" --rounds 32 --accept-eula
python tools/cooldown_trial.py --candidate "<候选目录>" --plugins "<样本目录>" --fixed "<生成的插件>" --rounds 32 --edges --accept-eula
```

第二、三条仅在已同意游戏协议的隔离环境运行。两种核心均可省略 `--fixed` 测原包。`--stagger` 让两人错开。`--edges` 在最后一轮继续检查权限和自然到期。试验只接受上述文件指纹。
