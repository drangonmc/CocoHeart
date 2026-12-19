# 同一批角色参加高峰、取物和跑图试验

在打包独立的四地试验工具前，把 26.3 的回环测试角色和每人独立收包的代码提取至 [trial_protocol.py](../tools/trial_protocol.py)。进服、位置确认、区块与心跳回执仍走同一套流程。原有调用入口保留。和 [peak_reader.py](../tools/peak_reader.py) 一起单独复制到临时目录后，可脱离仓库导入。协议号与 baseline.json 不符时，常规试验入口会拒绝继续。

[本机读回、交易及路线明细](evidence/protocol-replay.json)使用 #216 候选，游戏服未作改动。旧的 [#195 失败和 #202 云端复测](peak-transport.md)均保留。

- 8 人分散四地用逐人缓冲，另 8 人同区用逐包读取，分别跑首次与重开各 80 刻。均核对 8 份玩家档、每人两次合法名额判断、额外满员申请拒绝及全部心跳回复。这两场使用不同布局，只用于检验两条路径。
- 三个模拟角色进入同一隔离服。两个角色争取同一组 13 颗绿宝石。在第二人的点击事件内仅保存已取到的一方后中断进程，重开核对 11 组物品。绿宝石只出现在试验角色 B 的背包索引 8，另两名角色与容器中均无第二份。
- 四人各跑两段各 160 步的弯道，服务端视距 8，区块工作线程 3。测试角色通过本机延时中转，使用独立收包和实际回执。核对 ServerHomes、HaiEconomy、Vault、MintAutoBroadcast 和 Quick-EnderChest 参与的操作。四个家落库位置一致，两名付款方各 87.50、收款方各 112.50，四人的个人末影箱分别有 1、2、3、4 颗绿宝石，各段都收到公告。

| 程序 | 压缩 | 生成数合计 | 客户端收到区块数合计 | 脚下、正前一块、前三块有缺口的步数 | 最长地区刻间隔，毫秒 |
| --- | --- | ---: | ---: | --- | ---: |
| 候选 | 开 | 1,264 | 2,524 | 0、0、0 | 72.775 |
| 官方 | 开 | 1,303 | 2,314 | 0、0、0 | 65.476 |
| 官方 | 关 | 1,343 | 2,104 | 0、0、0 | 80.986 |
| 候选 | 关 | 1,424 | 2,356 | 0、0、0 | 74.235 |

生成计数与接收计数的统计范围不同，不能用二者差值判断是否漏发。每场 1,280 个路线位置判定。移动节奏、生成数量和线程争用在各场之间会有差异。这里只看共同输入的行为是否还正确。没有观察真实显卡画面、丢包和公网，也不能推导三线程适合其他主机。此前单线程及弱网出现的缺口仍需复测。

## 复查入口

[上游和候选准备](../CONTRIBUTING.md) · [跑图条件](reader-comparison.md)。已核对的五款试验插件按原跑图工具说明准备。使用协议已同意时，在本机试验目录执行。跑图另试去掉 `--compressed`，以及使用 `--official` 替代 `--candidate "<候选目录>"` 的两种压缩设置。

```text
python -B tools/peak_trial.py --candidate "<候选目录>" --players 8 --sites 4 --ticks 80 --trace --check-full --accept-eula
python -B tools/peak_trial.py --candidate "<候选目录>" --players 8 --sites 1 --ticks 80 --reader single --trace --check-full --accept-eula
python -B tools/item_trial.py --candidate "<候选目录>" --mode contest --accept-eula
python -B tools/flights_trial.py --candidate "<候选目录>" --bend --weak --workers 3 --team --trace --compressed --accept-eula
```

如需撤回整项提取，按同一提交一并恢复测试入口与依赖。试验数据封存在各次独立目录，正式服无需安装或移除任何文件。
