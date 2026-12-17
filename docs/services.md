# 个人仓库、设家和经济插件实测

**AxoVaults 2.0.4 使用 YAML 时，不要在玩家仍开着仓库时停用。** 两个角色放入仓库的 9 颗绿宝石和 7 颗钻石都在重启后缺失。官方 Folia 第 31 版也复现了。停用前让所有使用者退出仓库，阻止维护期间重新打开，确认数据保存后再维护。没有确认窗口都关闭时，暂缓停用。

后续提供了[可选的关窗核对组件](maintenance.md)。只保护该命令发起的维护。

## 按版本与操作看结果

本轮使用 Java 25、Minecraft 26.3、本机白名单临时世界，两名脚本角色相隔 3,072 格。每组使用不同的新目录，只同时安装受试插件和所需依赖。[发行文件清单](../verification/service-plugins.json)保留版本和校验值。与 Modrinth 的 SHA-512 核对后复制到试验目录，操作后再核对 SHA-256。插件包保持原样，不上传第三方文件。

| 原发行文件 | 已验证的操作 | 结果和边界 |
| --- | --- | --- |
| [pVaults 1.1.0](https://modrinth.com/plugin/pvaults) | 双人打开各自的第一页，实际快捷移物，关服重开。另测两人窗口打开时停用 | 正常组与停用组均读回原格，背包没有副本。停用后两个仓库界面都退出了 |
| [ServerHomes 1.2.2](https://modrinth.com/plugin/serverhomes) | 两人都用 `/sethome base`，各自移到远处保存，重启后 `/home base` | 各自回到原位置，背包正确。只验证清单所列发行文件 |
| [SimpleHomes 1.0.0](https://modrinth.com/plugin/simplehomes1) | 同一组同名家与重启回家试验 | 两人都正确，试验目录关闭更新提示 |
| [HaiEconomy 1.0.0](https://modrinth.com/plugin/haieconomy) 和 [VaultUnlocked 2.21.0](https://modrinth.com/plugin/vaultunlocked) | 通过真实 `/pay` 付款，再经 Vault 服务读取双方余额。另测付款完成后停用经济插件 | 付款后和重启后均为 87.50 与 112.50。停用后旧服务已撤下。未测付款内部刚扣款就强制结束进程 |
| [AxoVaults 2.0.4](https://modrinth.com/plugin/axovaults) | 默认 SQLite、切换为插件自带 YAML 的新世界，分别验证正常关闭、开窗停用与关窗后停用 | 默认启动缺库。YAML 正常关闭能读回，开窗停用丢物，先关窗再停用通过。不能列为全面兼容 |
| [OpenEco 1.7.0](https://modrinth.com/plugin/openeco) | 仅检查版本和描述 | 文件声明需要 Vault 和多种运行库，没有验收业务功能 |

### 仓库停用的差异

两名角色分别从背包第 7 号格通过客户端快捷移物将整组物品存入各自仓库的第 0 格。停用前已检查物品种类、数量、背包和鼠标上无副本。

- pVaults 在停用后让玩家回到了自身的合成界面。重启后仓库有物，背包没有重复。
- AxoVaults 的默认 SQLite 组在两个核心上都因找不到 `com.zaxxer.hikari.HikariConfig` 无法完成启动。YAML 组使用全新的独立目录，只选择本地文件。**有旧数据的服不能直接切换存储，切换配置不会自动迁移旧仓库。**
- 使用 YAML 时，开窗停用组在停用后 10 刻仍显示 54 格仓库。此时再关窗口，重启后两个角色的目标物品均不在背包或仓库。这一顺序在 CocoHeart 上复现两次，在官方 Folia 上复现一次。没有把它归因于本轮的任务清理。
- 在各自所属地区先关仓库，等待 20 刻并确认两人都已退出原界面，再停用。CocoHeart 两次与官方 Folia 一次都通过。此处的等待只是试验间隔，不能保证任意磁盘和数据量都已保存。核心没有自动关闭其他插件的界面，也没有擅自给玩家补物。

### 付款与回家的核对方式

付款前两名角色使用默认新账户。西侧玩家向东侧支付 12.50 游戏币，分别读取两人的余额并重启再次查询。两人各自背包里的测试物品也必须不变。用的是插件包内要求的 Vault 服务，不连接生产数据库。回家试验在两名玩家分别位于 X=-512 和 X=512 时关服，重启登录后才执行回家，目标为主世界 X=-1536 和 X=1536、Z=8。

## 复测

[结果与失败记录](evidence/services.json)分别列出通过项、缺库、开窗停用丢物和未测试项。部分启动出现 Windows 系统统计或 Minecraft 服务发现超时警告，未据此确认公网、正版登录或真实图形客户端体验。按[开发说明](../CONTRIBUTING.md)准备隔离环境，把自己取得的对应发行文件按清单中的 slug 命名，例如 `pvaults.jar`。下列命令只用于同意游戏使用协议后的临时测试。

```text
python tools/service_trial.py --candidate "<候选目录>" --plugins "<样本目录>" --case pvaults --stop --accept-eula
python tools/service_trial.py --candidate "<候选目录>" --plugins "<样本目录>" --case haieconomy --stop --accept-eula
python tools/service_trial.py --candidate "<候选目录>" --plugins "<样本目录>" --case axovaults --yaml --stop --close-first --accept-eula
```

`--case` 也支持 `serverhomes` 和 `simplehomes1`，这两组不加停用参数。去掉 `--stop` 和 `--close-first` 只测正常路径。AxoVaults 去掉 `--close-first`、保留 `--stop` 会测试已知丢物场景，绝不能用正式数据。
