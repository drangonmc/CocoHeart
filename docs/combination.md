# 两套真实第三方插件组合联调

后续[维护组件 1.1.0](maintenance.md)以 A 组再次核对物品、余额和回家位置，另加光标占用及重新开窗检查。见[复测结果](evidence/vault-checks.json)的 `team` 项。

首次联调让两名脚本玩家在同一个隔离服中设家、转账、打开个人仓库、存入物品，随后在仓库打开时发起维护。验证仓库退出后经济和公告仍工作，再重新开服验证余额、回家位置和仓库格位。共两套配置，各从空白世界独立运行两次。

| 同服的真实发行文件 | 业务 |
| --- | --- |
| HaiEconomy 1.0.0 和 VaultUnlocked 2.21.0 | 玩家执行 `/pay`，通过已登记的经济服务查询两人的真实游戏余额 |
| ServerHomes 1.2.2 | 两人使用同名的 `base`，关服前分别移到远处，再开服后用命令回家 |
| MintAutoBroadcast 1.1.0 | 对照公告每秒一次，两个客户端都要在仓库停用标记后再次收到公告 |
| A 组为 AxoVaults 2.0.4，B 组为 pVaults 1.1.0 | 通过真实客户端协议从背包快捷移动一组物品到各自第 0 格 |

每组五件第三方插件，仓库二选一。没有让同名的两个仓库命令相互覆盖。A 组另装自研维护组件。所有样本均按[业务样本指纹](../verification/service-plugins.json)和[公告样本指纹](../verification/publisher-plugins.json)核验，没有修改原包。所有数据均在本机创建。付款来自 HaiEconomy，[CocoHeart 交易簿](trades.md)独立验证。

## 实测结果

- 两人实际分属不同地区。付款后、仓库停用后和重开服后，西侧为 87.50、东侧为 112.50，两人的起始余额各为 100。每次仍是同一个经济服务提供方在该次运行内响应。另一插件的公告持续送达。
- 关服前两人分别在 X=-512 和 X=512，重启后分别回到 X=-1536 和 X=1536。两人各自的第 0 格仍是 9 颗绿宝石和 7 颗钻石，没有跑进别人的仓库、背包或鼠标。停服后另行只读检查设家数据库完整性。
- A 组使用 YAML 新仓库，经[控制台维护入口](maintenance.md)核对两份文件后停用。维护中再次开窗被拒。复跑时还让一人拿着物品，确认中止后再释放光标重试。直接用其他工具热停用仍有[丢物风险](services.md)。
- B 组直接通过插件管理器停用 pVaults，窗口关闭。这里只在新建临时服对照，不建议把这个流程套用到其他插件。
- 重开时 MintAutoBroadcast 提示已有消息文件，不覆盖。两名客户端均收到公告。测试机仍有 Windows 系统统计读取警告。此次使用脚本客户端，不代表图形界面、弱网、Linux 生产高峰、16 件实际业务插件或长跑均通过。

[各轮结果](evidence/combination.json)保留版本指纹、动作及客户端到达顺序。与 #105 相比没有修改上游补丁。现有 20 份补丁覆盖 52 个文件，各文件只归一个主题，正向和倒序应用内容相同。除自研交易入口和对应的交接记录外，维护组件可单独安装或撤回。

## 复测

参考[开发准备](../CONTRIBUTING.md)。确认游戏协议后使用已核对的插件目录，业务和公告样本都按清单所列 slug 命名。

```text
python tools/service_trial.py --candidate "<候选目录>" --plugins "<业务样本目录>" --notices "<公告样本目录>" --case axovaults --yaml --stop --maintain --reopen --busy --together --accept-eula
python tools/service_trial.py --candidate "<候选目录>" --plugins "<业务样本目录>" --notices "<公告样本目录>" --case pvaults --stop --together --accept-eula
```
