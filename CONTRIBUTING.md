# 接手 CocoHeart

先读[接手卡](docs/handoff.md)和[路线图](ROADMAP.md)，按需要核对[选版依据](docs/baseline.md)和[首项修复实测](docs/region-tick-priority.md)。核心的自有名称为 CocoHeart，Java 包从 `cn.hotcoco.cocoheart` 开始。游戏规则修改与测试工具分开存放。

修改核心之前，先逐项核对[补丁检查清单](docs/patch-policy.md)。旧版性能测量留作回归对照，新增优化以清单中的目标环境要求为准。

## 让下一个人容易改

1. 先用一两句话写清楚玩家做了什么、现在发生什么、应该发生什么。附同一输入下修改前后的结果。不要把几种互不相干的修复放到同一次提交里。
2. 名字用游戏里能认出的对象和动作。把读取、判断和写入分开，能让人从上到下读完一件事。遇到重复的规则再提取共享功能，不先建一排空壳。
3. 易变的游戏内部调用按版本集中。稳定的物品归属、保护决定和恢复规则只接收需要的数据。不要让各个玩法保存可随时变动的游戏对象，更不能把对象拿到另一个地区直接改。
4. 中文注释解释容易做错的原因。说清由谁写入、交接后旧操作怎么办、保存失败时玩家看到什么。捕获错误必须有处理结果，不能一律当作空数据。
5. 每项对上游的改动附独立测试。写明哪个版本发生、怎么复现、何时能删。新版本已经解决的问题，在对照通过后移除自定义修复。
6. 涉及持久化的功能必须写清停用和回退方式。新增功能同时说明默认状态、依赖、关闭后是否仍有任务，以及旧数据怎么读。

## 复测准备

[首日完整生存路线](docs/first-day.md)包括官方图形客户端准备、候选与 Folia 对照、从备份独立恢复及隔离包制作。服主只想自己玩一遍时，直接看[开服步骤](docs/first-day-start.md)。

使用 JDK 25、Python 3.11 或更高版本、Git。命令都从项目根目录执行，系统命令名若为 `python3` 请替换 `python`。首次下载或构建需要联网。下载和运行游戏前先阅读 [Minecraft 使用协议](https://www.minecraft.net/eula)。

| 位置 | 内容 |
| --- | --- |
| `baseline.json` | 固定版本、文件指纹和迁移来源 |
| `core/src/main/java/cn/hotcoco/cocoheart` | 可脱离特定游戏版本维护的自研代码，与上游修改一同核对文件指纹 |
| `host/26.3/src/main/java/cn/hotcoco/cocoheart` | 需要认识这版游戏文件和操作的接入部分 |
| `patches/26.3` | [按主题维护](patches/26.3/README.md)，每个上游文件只归一份，保留上游许可 |
| `verification/folia-26.3` | 只在测试时使用的顺序检查和存档检查 |
| `verification/compatibility` | 比较两个版本中旧插件实际引用的游戏功能 |
| `tools` | 获取、核对、编译和隔离运行的工具 |
| `.work` | 本地上游源码、下载、测试服、存档和原始日志，不提交 |

### 修改补丁前先查归属

用 `python tools/patch_review.py --list` 查文件归属。按主题重建相对于干净上游的最终差异。不要直接比较两次候选得到一份修补旧补丁的文件。改过的主题要一起更新索引、测试和移除条件。

- `python tools/patch_review.py` 在本地即可核对是否重复和索引是否齐全，候选构建也执行该检查。
- `python -m unittest discover -s verification/maintenance` 测试重叠、路径和遗漏能否被拒绝。
- 同一版本合批时，在已按下文展开上游后执行 `python tools/patch_review.py --compare <合批前的提交>`。只有逐字节一致才会生成 `.work/patch-review.json`。本次对照是 `233fda9`。可再附加 `--programs <旧构建目录> <新构建目录>`，核对两次已经解包验证的内层服务端，唯一允许变化的是补丁清单指纹。若另有玩法修复，请在纯整理的提交上复查本次结果。
- 程序清单仍严格绑定构建输入。即使游戏源码相同，补丁清单和程序指纹也会随归并改变。复测历史包时使用它对应的仓库提交，不覆盖原包或放宽校验。

### 1. 准备并检查官方基准

```sh
python tools/test_guards.py -v
python tools/reference.py download
python tools/reference.py check
python tools/reference.py order
```

前三条应正常结束。最后一条对照七档执行顺序，返回 0 才表示顺序正确。当前官方第 31 版复现问题时返回 **2**，保留失败状态。其他错误先排查环境。不要用“能重现错误”代替“问题已解决”。

### 2. 从源码重建未修改的 Folia

```sh
python tools/upstream.py checkout
python tools/upstream.py check
python tools/upstream.py build
```

首次获取执行第一条。已有目录只核对，不自动覆盖。构建用固定的 Gradle 9.8.1 和对应 Paper 源码，缓存放在项目内。输出在 `.work/upstream/folia/folia-server/build/libs/`。由源码构建的本地文件与官方发行文件分开记录。

### 3. 生成并检查 CocoHeart 开发包

准备发行包时改用 [CocoHeart 1.0.0 的重建步骤](docs/release-build.md)。产品版本、游戏版本和 Folia 构建号分开记录。用[公开接口示例](examples/region-hello/README.md)检查继承的插件 API。已核对的发行实物可用 `python -B tools/developer_kit.py --candidate "<程序目录>" --output "<新的 ZIP 路径>"` 生成[开发套件](docs/kit-readme.md)。该入口同时分发本轮验证结果，因此需要本轮相同的程序、示例及接口指纹。其他构建环境可以直接用示例的 `build.py` 验证自己构建的程序。

先完成前两步，保留已展开的干净源码及构建缓存。以下命令以 Python 3.11 或更高版本执行。尖括号内容换成第一条命令打印的本次候选目录。

```sh
python tools/candidate.py
python tools/candidate.py --test "<候选目录>"
python -m unittest discover -s tools -v
```

构建在独立目录导出源码、应用修改并写入 CocoHeart 标识。每次生成独立的启动包和 `candidate.json`。构建工具可能联网核对 Minecraft 版本清单。原始 Folia 文件继续保留作对照。候选检查涵盖顺序、卸载时钟和世界存档。存档故障测试会故意让两次写入失败并中断专用子进程，应看到失败原因、恢复确认及最终返回值 0。正常开服出现同类错误不能算通过。

### 4. 在隔离服验证真实地区合并

只在本人已经同意 Minecraft 使用协议后传入确认选项。下列命令依次跑官方对照和候选。各自再加 `--reverse`、`--restart` 和两个选项一起跑，共八场。每次都会建立新地图，仅监听本机。

```sh
python tools/region_trial.py --official --accept-eula
python tools/region_trial.py --candidate "<候选目录>" --accept-eula
python tools/region_trial.py --candidate "<候选目录>" --unload --accept-eula
python tools/storage_trial.py --candidate "<候选目录>" --accept-eula
```

第三条要求两个区块真正释放后重新载入，同时检查两处木桶和待执行动作。可加 `--reverse` 反向加载，不能和 `--restart` 混用。第四条单独检查候选的容器保存。地区测试返回 0 表示顺序正确，2 表示复现已知错误。其他非零返回值需要查日志。反向载入中间区块不保证哪边接手，实际方向看报告里的 `shift`。核对是否真的测到了正负两种时间差。两边一开始就连在一起、没有时间差或缺失事件的样本不能算通过。

### 5. 本机重启和恢复演练

仅在本人同意使用协议后传入下方确认选项。脚本只新建测试目录，白名单开启，只监听本机，端口由系统分配。两个脚本分别打印本次目录，成功时写入 `result.json`，保留每次开服的原始日志。不要把测试插件装到现有服。

```sh
python tools/storage_trial.py --accept-eula
python tools/storage_trial.py --accept-eula --empty-control
python tools/migration_trial.py "<本机符合清单的旧版 Lophine 文件>" --accept-eula
python tools/migration_trial.py "<本机符合清单的旧版 Lophine 文件>" --candidate "<候选目录>" --accept-eula
```

第二条故意不给木桶，只有明确拒绝并正常停服才算达到目的。第三条只接受符合清单的旧程序，不能传入世界或正式服目录。旧版和新版各自写入临时目录。读回阶段禁止重新放置标记。

### 6. 对照自己的旧插件

把上一步迁移测试输出目录下的 `old` 作为第一个参数。最后一个参数指向仅包含待检查插件的文件夹。可先将新旧两个参数都指向同一旧环境，预期没有差异。

```sh
java verification/compatibility/src/main/java/cn/hotcoco/cocoheart/verify/PluginReferences.java "<旧测试服目录>" ".work/official" "<待测插件目录>"
```

检查程序使用 JDK 25 读文件，不加载插件。它比较旧服中存在的直接调用与新版可用的名称、参数和返回值。返回 2 表示发现差异，需逐一检查使用场景。动态加载、嵌套库、权限、执行时机和行为正确性仍要进服验证。没有发现差异只代表这一步没有发现缺项。

## 额外的隔离故障测试

### 同一个开发包的完整复测

已同意使用协议后可执行 `python tools/reliability.py --candidate "<候选目录>" --accept-eula`。它会先跑文件和队列检查，再逐项运行保存恢复、地区交接后卸载、重启、区块故障和测试角色重登。测试会结束自己创建的测试进程。每场使用新建世界，运行前后核对同一个启动包。任一环节失败即停止，全部通过才生成本轮的 `summary.json`。不要在正式服目录执行。

### 区块文件恢复

同意使用协议后，在本地执行 `python tools/chunk_recovery_trial.py --candidate "<候选目录>" --accept-eula`。测试服只在新建世界的两个未加载位置写标记。专门阻挡一次写入和一次补写，预期两处各报两次错误。解除故障后直接从区块文件读回，排除只是从内存看见最新值。用 `--official` 替换候选参数可跑旧版对照。

### 本机测试角色

已同意协议时，执行 `python tools/player_trial.py --candidate "<候选目录>" --accept-eula`。工具只创建回环地址上的临时白名单世界，使用固定的本机测试身份，不接收真实账号、服务器地址或已有世界。这里的离线登录设置仅供这项隔离测试。

脚本让测试角色跨地区传送，故意阻挡一次备份替换。首次写入阶段预期看到这一次错误，清除障碍后等自动重试成功，再中断这个测试进程，不给正常退服补存机会。第二次开服必须通过重新登录检查。对照官方包用 `--official` 代替 `--candidate "<候选目录>"`，预期在写入失败后的状态检查处停止。

### 物品交接中断

同意游戏使用协议后，在项目根目录运行 `python tools/item_trial.py --candidate "<候选目录>" --mode players --extra --repeat --accept-eula`。将模式换为 `chunks` 或 `leave` 分别检查反向单边保存和正常断开连接。前两种模式会终止刚建的本机测试进程，最后一种等到角色离线再关服。`--reverse` 调换两个本地客户端发送移物操作的顺序，判断以实际取得物品的角色为准。`--extra` 增加装备和副手，`--repeat` 额外重启一次。

## 提交和升级

### 跨世界和操作中断

沿用上一节的测试条件。`item_trial.py` 另外支持以下三种中断时机。

- `--mode contest` 在第一个人拿走物品、第二个客户端的操作尚未返回时中断。
- `--mode transit` 在角色离开主世界、末地尚未接手时中断。
- `--mode hopper` 在漏斗询问搬运许可时先存来源区块再中断。

用 `python tools/cargo_trial.py --candidate "<候选目录>" --mode source --accept-eula` 核对带货车船。模式 `source` 只存出发地，`target` 只存目的地，`flight` 在运输船离开原世界时中断。检查角色或船只离开原世界的场次会在专用测试插件里短暂停住回调，控制器未能按时中断时必须判失败。不要将任何测试插件放进已有服务器。

### 实体与世界运行

先按前文准备基线和开发包。确认使用协议后，运行 `python tools/machine_reference.py --accept-eula` 取得原版对照。运行 `python tools/world_trial.py --case machine --candidate "<候选目录>" --accept-eula` 使用同一张操作表核对开发包。换成 `--case torch` 单独检查两个地区合并，再附加 `--reverse` 从另一侧接通。将 `--candidate "<候选目录>"` 换成 `--official` 则使用官方 Folia 第 31 版。

使用 `--case merge` 跑掉落物和经验球合并。测试服把经验球分组改为 1，启用半径 0.5 的生成时合并。普通合并用不同份数避开生成时合并。以上配置仅出现在测试目录。脚本在一个地区内推进一次实体更新，每次核对事件次数和两端结果。

确认协议后运行 `python tools/living_trial.py --case pet --candidate "<候选目录>" --accept-eula`，可把候选参数换成 `--official`。专用测试角色只连接本机临时端口。首只狼自由跟随，接着检查取消、坐下、解除归属和落点变化。候选另在同一只狼上连续试无效横坐标、无效面向和合法微调，核对最后准确到达。

将上述角色测试换成 `--case remote`，检查两个相隔 1,280 格的独立地区。加 `--natural` 让狼自己跟随，逐刻观察抵达，并在第 180 刻再核对身份和所在地区。加 `--safety` 依次测试取消、坐下、在目的地堵住落点，清理后必须仍能跟随。候选在上述步骤前分别核对三个坐标和两项旋转中的非有限值，最后仍由同一只狼到达插件合法微调后的落点。后两种参数分开使用。

使用 `python tools/living_trial.py --case ecology --candidate "<候选目录>" --accept-eula` 让两个本地角色同时进入同一个新世界。各自检查村民认领工作站、自主补货、自然刷怪、远近消失和正常合并。为了让两颗经验球稳定落在同一组，测试服单独使用一个分组。

使用 `python tools/transit_trial.py --candidate "<候选目录>" --accept-eula` 检查羊跨地区往返、钻石滑过区块边界、村民和经验球读回。每轮都须四个区块彻底卸载。最后在同一世界再启动一次，对照两侧实体身份。两条命令都可以换用 `--official`。

这些命令每次创建新世界。测试未完成、启动异常和关服异常均须单独排查。地区服返回 2 表示已完成但行为不符，具体看本次目录的 `report.json`。切勿把测试插件装入正式服。

### 红石与自动化机械

在同意使用协议后，用 `python tools/world_trial.py --case retraction --candidate "<候选目录>" --accept-eula` 核对活塞被拦截时的六组行为。改用 `--case piston` 验证地区合并、拆分，改用 `--case machine` 运行扩充后的机器场。以 `--official` 替换候选目录参数可跑官方 Folia。原版运行 `python tools/machine_reference.py --accept-eula`。见[验收说明](docs/automation.md)。

使用 `python tools/machine_reference.py --automation --accept-eula` 在原版执行逐刻对照。在地区服使用 `python tools/world_trial.py --case automation --candidate "<候选目录>" --accept-eula`，另分别加 `--cooldown true` 和 `--cooldown false` 测试显式配置。开启时按旧等待时间表验收。每次换新目录，不能把旧配置当作新默认值。

确认使用协议后运行 `python tools/farm_reference.py --accept-eula` 取得原版农场对照。使用 `python tools/living_trial.py --case farm --candidate "<候选目录>" --accept-eula` 运行同一布局。用 `python tools/relay_trial.py --candidate "<候选目录>" --accept-eula` 验证信号传递途中卸载和正常重启。自然刷怪存在随机性，超时不能记为成功。

使用 `python tools/world_trial.py --case loading --candidate "<候选目录>" --accept-eula` 检查传送门所用的临时加载请求。测试先移除强制加载，再验证续期和到期后卸载。直接发出游戏自带的请求，没有通过实体穿门触发。

使用 `python tools/world_trial.py --case portal --candidate "<候选目录>" --accept-eula` 实测两扇真实下界门。确认双方首次收到物品后都移除强制加载，没有玩家进入。等待两端从管理器消失后，再重新加载核对铁锭和已过门的物品。

用 `python tools/machine_reference.py --order --accept-eula` 在原版复核红石分叉的占位顺序，再用 `python tools/world_trial.py --case order --candidate "<候选目录>" --accept-eula` 检查地区服。更换游戏版本或坐标后，先在原版确认每轮获胜一侧，再决定是否更新预期。

### 性能复测

确认使用协议后，从项目根目录运行下列命令。`--previous` 接受带有第五阶段程序的目录，按第五阶段已提交的校验值核对。`--candidate` 是按当前代码构建的候选目录，必须包含 `candidate.json`。官方程序、前一阶段和当前候选可以按需要组合。性能测试串行执行，期间不要同时构建或运行其他压测。

```text
python tools/performance.py --case warehouse --official --previous "<第五阶段目录>" --rounds 2 --accept-eula
python tools/performance.py --case regions --official --previous "<第五阶段目录>" --rounds 1 --accept-eula
python tools/performance.py --case warehouse --previous "<第五阶段目录>" --candidate "<当前目录>" --rounds 3 --accept-eula
python tools/performance.py --case regions --candidate "<当前目录>" --cycles 3 --rounds 1 --accept-eula
python tools/allocation_trial.py --previous "<第五阶段目录>" --candidate "<当前目录>" --accept-eula
```

`--rounds` 是每个包重开独立副本的次数，`--cycles` 是同一次开服里重复聚集、分散、搬运和退载的次数，单人场只做一次。每次输出一个新目录，只读该目录的 `report.json`，要求 `complete` 为真且运行数正确。原始日志和 Java 录制文件只留在本机。最后一条命令只定位内存分配来源，必须使用带 `jfr` 的 JDK，不能混入速度比较。见[测试条件与结果](docs/performance.md)。

跨区块优化另有两个对照。`--case local` 只测同区块，先热身三整轮，避免把同场跨区块负载的影响当成本地路径变慢。中断恢复用下面的命令，必须在计时对照结束后单独运行。

```text
python tools/performance.py --case local --previous "<第五阶段目录>" --candidate "<当前目录>" --rounds 2 --accept-eula
python tools/warehouse_recovery.py --candidate "<当前目录>" --side source --accept-eula
python tools/warehouse_recovery.py --candidate "<当前目录>" --side target --accept-eula
python tools/warehouse_recovery.py --candidate "<当前目录>" --side auto --accept-eula
```

`source` 和 `target` 先建档，搬运 816 颗钻石，直接从两个区块文件确认仅指定侧保存，然后中断本次临时进程。`auto` 在测试目录把区块自动保存间隔改成 80 刻，分四次搬运，等待两边文件均能读回该轮进度，正常关服。三组都再重启两次。此探针的读文件操作也有耗时，不能拿它推算磁盘延迟或物理断电后的结果。

使用 `python tools/field_trial.py --case hall --candidate "<当前目录>" --accept-eula` 观察村民大厅，或换为 `--case flight` 观察普通地形上的往返滑翔。也可用 `--official` 替换候选目录参数。两者都使用本机白名单和简化客户端，未连接正式服。滑翔场使用 26.3 的联机格式，换版本必须重新核对移动及确认消息。角色滑翔中发生位置纠正、步骤缺失或没有生成新地形时不记为通过。

### 第七阶段复测

需要 Java 25。确认协议后在新建的本机隔离服运行，保持同机串行。`--previous` 使用第六阶段包，按已知校验值验证。`--candidate` 验证当前代码和程序一致。早期工具 `performance.py --previous` 依然专指第五阶段。

```text
python tools/stability_trial.py --previous "<第六阶段目录>" --rounds 4 --interval 80 --accept-eula
python tools/stability_trial.py --candidate "<开发包目录>" --rounds 4 --interval 80 --accept-eula
python tools/stability_trial.py --candidate "<开发包目录>" --rounds 8 --interval 80 --mode retain --accept-eula
```

去掉 `--interval 80` 使用默认周期。`retain` 在退载后额外要求内存回收，必须核对回收次数，不能混入普通计时。脚本打印本次新目录，`result.json` 是退载结果，`timeline.json` 是关联时间线，`python tools/timeline.py "<本次目录>"` 可从录制重算。原始录制含本机信息，不入库。较大的轮数按完整循环计算，录制有容量限制，缺失样本时不得计入验收。

独立诊断不启动游戏。执行 `javac --release 25 -encoding UTF-8 -d .work/probe core/src/main/java/cn/hotcoco/cocoheart/items/SaveGroups.java verification/diagnostics/SaveProbe.java` 和 `java -Xms96M -Xmx128M -XX:+UseSerialGC -cp .work/probe SaveProbe`，观察已确认数据的引用与两地等待。见[测试说明](docs/stability.md)。

常驻场用 `python tools/stability_trial.py --candidate "<开发包目录>" --mode period --rounds 1 --accept-eula`。不指定区块保存间隔，三处持续搬运，一处不搬，保持 6,080 刻并检查实际命中保存。延长退载场用 `--mode soak --rounds 64 --collect-every 4 --interval 80`。每四轮只在退载后要求回收，省略 `--collect-every` 则完全依赖自然回收。连续场只记录每轮汇总，不保存逐刻录制。出现中断须从新进程的零时刻重新计连续时长。

对象分类场使用 `python tools/stability_trial.py --candidate "<开发包目录>" --mode histogram --rounds 20 --collect-every 4 --interval 80 --accept-eula`。只分析新建实例自身。对象统计会增加暂停，不能当作性能场。原始文件留在本地，检查关键类型和趋势。`TickHistoryCheck` 随候选包离线检查执行，使用实际计时库和模拟时间戳。

用 `python tools/check_cadence.py "<同一版的第一个计时目录>" "<同一版的第二个计时目录>"` 核对每地相邻两次检查的距离。只接受 `--interval 80 --mode trace` 的完整计时结果。不同版本需分开核对。常驻场确认的是默认周期下首次保存，不用来估计第二次检查的时间。

### 四人高速跑图

确认协议后运行 `python tools/flights_trial.py --candidate "<开发包目录>" --accept-eula`。默认使用上游自动选择。追加 `--workers 2` 或 `--workers 3` 只会修改本次新建测试服的区块工作线程数。替换候选参数为 `--official` 可做同条件官方对照。每场使用同样的种子和坐标，先切换到普通地形，再让四个本机白名单角色同时出发。请串行测试。

显示 `FLIGHTS_COMPLETED` 表示八段航程全部完成。返回 0 要求服务器和四个接收端在每个采样点都有当前和前方的区块。返回 2 表示完成了航程但有缺口。中途位置纠正直接结束该场，并保留失败信息。第六阶段的单人滑翔没有测客户端的实际收包，不能直接对比。联机版本升级后应重新核对移动、地形、遗忘区块与位置确认消息。

### 第七阶段反馈与第八阶段操作

仅在已同意游戏使用协议后运行。以下用 `<构建目录>` 代表同一份包含候选清单和程序的目录。先执行 `python tools/candidate.py --test <构建目录>`。实际开服的每一行都须追加 `--candidate <构建目录> --accept-eula`。所有脚本都创建独立测试世界。不可将测试插件放入正式服。

| 核对对象 | 用于本机的入口 |
| --- | --- |
| 首次放置、死亡跨区、装备与副手 | `python tools/item_trial.py --mode players --fresh --drift --extra --repeat` |
| 真实空点击与七类容器 | `python tools/item_trial.py --mode players --stations --repeat` |
| 驾驶归属 | `python tools/item_trial.py --mode players --ride --repeat` |
| 关服时的运输船、矿车反复跨线 | `python tools/cargo_trial.py --mode shutdown`，另跑 `--mode shuttle` |
| 漏斗监听、千漏斗堵塞 | `python tools/hopper_trial.py` 和 `python tools/world_trial.py --case blocked` |
| 弱网驾驶与重连 | `python tools/actions_trial.py --weak --stall`，去掉两个选项可测普通连接 |
| 四人转弯 | `python tools/flights_trial.py --bend --weak --workers 3`，另跑无延迟及单地形线程 |
| 216 人大厅 | `python tools/field_trial.py --case market` |
| 自动保存中断、缩短周期 | `python tools/warehouse_recovery.py --side auto` 和 `python tools/stability_trial.py --mode trace --interval 80 --rounds 4` |

波动网络由回环转发模拟。客户端每批等待时间、游戏确认时间和画面帧率不是同一个指标。驾驶出现位置纠正时仍须核对重连后的乘客和货物。转弯场景完整跑完仍要看退出状态，前方 1 至 3 区块任何一步没收到都记为未通过。缺口步数只描述观测当时的收包情况，不代表屏幕空白的时间占比。真实客户端和 Linux 恢复副本的复查范围见[验收单](docs/acceptance-8.md)。

### 第八阶段专项复查

在上述隔离环境中使用同样的候选目录和协议参数，补跑以下场景。保留完整的前后两轮数据，尤其是没有飞完全程的失败记录。

- `tools/flights_trial.py --bend --workers 1` 至少两轮。另测两个、三个地形线程，在正常条件和 `--weak` 下分开记录。收到纠正、中途断开、完整跑完但缺地形是不同的结果。线程数只对新建的试验服有效。
- `tools/actions_trial.py --paired` 要确认前两次输入确实在同一刻被接受。再加 `--weak --stall` 复测。`--wall` 要求第二步被方块拦住且只纠正一次，移除石墙再前进。三场都核对重连后原船和货物。
- `tools/player_trial.py`、`tools/warehouse_recovery.py --side auto` 和 `tools/stability_trial.py --mode trace --interval 80 --rounds 4` 分别核对拒写、单侧中断和压力下的推进间隔。
- 运行 `tools/candidate.py --test <构建目录>` 时，`CheckpointReturnCheck` 核对慢写入下的返回顺序，`RecoveryCheck` 核对重复保存后的读回和新旧记录隔离。

[本轮观察及限制](docs/stage8-closeout.md)包含每组试验能说明什么。

### 第九阶段复审和权限

仍使用本机隔离世界和前文的候选目录、协议参数。程序必须与候选清单完全一致。

| 要查什么 | 脚本与参数 |
| --- | --- |
| 新区块首次保存与高空容器 | `world_trial.py --case terrain` |
| 后台队列忙、玩家重试与跨世界 | `field_trial.py --case saving` |
| 单人货船的强制第二乘客 | `item_trial.py --mode players --ride --repeat` |
| 真实死亡掉落物进入末地后被他人捡走 | `item_trial.py --mode players --portal-drop --repeat` |
| 先存原地或两地分别存过再捡取 | `item_trial.py --mode players --drift --settled --repeat`，另用 `--save-next` 替换 `--settled` |
| 新建跨线双箱、装备和副手 | `item_trial.py --mode players --fresh --drift --extra --repeat` |
| 追踪释放与熔炉暂存 | `living_trial.py --case tracking` 和 `world_trial.py --case furnace` |
| 双人撤权、插件异常、告警与重新注册 | `living_trial.py --case guard` |
| 两个试验插件不一致、启动缺少必需服务、移物中途换规则、载具与拖动 | `living_trial.py --case boundary` |
| 两种公开插件描述、Folia 运行环境、Spigot 配置、区块读写 | `world_trial.py --case api` 和 `--case paperapi`，可用 `--official` 对照 |
| 原始旧消息插件的默认、仅检查、逐个选择、撤销 | `legacy_trial.py --sequence`，详见[对照与限制](docs/legacy-messages.md) |
| 三款公开查询插件、中文与默认语言、配置重开 | `plugin_trial.py --plugins "<样本目录>"`，见[版本指纹与试验](docs/public-plugins.md) |
| 玩家提醒跨区、离线重登、插件停用时实际队列和消息 | `clock_trial.py`，见[试验说明](docs/player-messages.md) |
| 重登后旧对象迟到保存、非所属地区保存 | [重登存档试验](docs/rejoin.md)，执行 `rejoin_trial.py` 及 `--global-save` 两组 |
| 传送中等待前一次写入、退出重登、提前中断 | [交接与恢复边界](docs/handover.md)，使用 `handover_trial.py` |
| 原生地区和实体任务停用、同一对象重新启用 | [停用边界](docs/activation.md)，使用 `activation_trial.py` 和 `--resume` |
| 长延时任务的实际释放和地区加载要求 | [停用清理](docs/release.md)，使用 `release_trial.py` |
| 操作中停用与拆成两笔的失败对照 | [物品交接](docs/settlement.md)，使用 `settlement_trial.py` |
| 两个地区使用同一插件，一人离线时另一人的提醒仍正常 | `twin_trial.py` |
| 辅助类与旧消息插件主动停止自身提醒 | `cancel_trial.py`，见[两人独立取消](docs/cancel-messages.md) |
| 默认权限、普通玩家收公告、明确拒绝和取消事件 | `audience_trial.py`，可用 `--official` 做相同对照 |
| 指定公告原包、变动副本、原生定时和回城 | `bulletin_trial.py --reviewed`，追加 `--altered` 测不同文件。另见[真实插件试验](docs/publishers.md) |
| 反复登录、断开和任务清理 | `soak_trial.py --seconds 1200`，见[持续试验](docs/soak.md) |
| 回城冷却、错开命令、免等待与自然到期 | [独立构建及复测](docs/cooldown.md)，含 `cooldown_trial.py` |
| 两地同时等待、线程占满、插件共享锁及重启后核对 | `outage_trial.py --messages`，省略 `--messages` 可不加载旧样本。见[故障试验](docs/plugin-outages.md) |
| 现有数据库驱动预检。临时 SQLite 文件与 MySQL 驱动识别 | `world_trial.py --case database`，不连网络数据库 |
| SQLite 同账交易、故障中断与玩家领货 | [复测](docs/trades.md)，`trade_faults.py`、`trade_trial.py`。用 `python tools/trade_api.py --candidate "<候选目录>"` 打包编译用接口 |
| 交易数据库正在被另一个连接占用 | [两个地区的活动和恢复](docs/trade-busy.md)，追加 `--busy` |
| 合成器切格、讲台直接放书与取书、熔炉配方的撤权、取消与换窗口 | `living_trial.py --case special` |
| 窗口打开时车船越线、试验箱锁停用、正常重开同一世界 | `living_trial.py --case haul` |
| 两个实际地区、假人、辅助入口、慢规则、连续拒绝和漏斗两端 | `living_trial.py --case fair`，预期有一次 `isolated slow rule` 警告 |
| 熔炉配方填料后只保存角色或只保存区块，分别中断测试进程 | `item_trial.py --mode recipe-player --repeat` 和 `item_trial.py --mode recipe-chunk --repeat` |
| 一起退出、错开退出、离线存盘报警 | [分项计时和独立模拟](docs/logout.md)，常规使用 `logout_trial.py` |
| 真正写入玩家档时中断 | [四个位置](docs/writing.md)，使用 `write_trial.py`。只在临时副本内编译暂停点 |
| 个人仓库、转账、设家及停用后的数据 | [真实第三方插件操作](docs/services.md)，使用 `service_trial.py` |
| AxoVaults 关窗和维护确认 | [维护组件](docs/maintenance.md)，使用 `maintenance_build.py` 及 `service_trial.py --maintain` |
| 五件真实插件同时运行业务 | [两套组合](docs/combination.md)，使用 `service_trial.py --together` |
| 讲台放书、取书、满背包掉落，先存玩家或先存区块 | `item_trial.py --mode book-player --repeat` 和 `item_trial.py --mode book-chunk --repeat` |

第一处保护场地会主动制造一次标记为 `isolated policy outage` 的警告。第二处会在回答期间撤下或替换规则。两位接收端都要收到拒绝提示，核对物品后重新开放。见[首批验收](docs/stage9.md)和[更换保护规则](docs/guard-recheck.md)。Linux 权限对照只操作托管测试机上的临时文件。恢复文件的最后一批不完整和内容校验失败必须分开验证。

### 分支交付

独立分支先写复现，再做最小修改，最后附结果与撤回方法。合并前检查是否意外带入游戏文件、玩家信息、真实配置或本地绝对路径。涉及上游的部分核对[来源说明](NOTICE.md)。程序可以按提交撤回，已经升级的存档必须使用对应版本备份恢复。

## 启动器验证

`tools/candidate.py` 会在 Paperclip 程序中加入独立启动入口。使用 `python tools/candidate.py --test "<候选目录>"` 对照接口、检查启动源码并在回环地址验证下载过程。首次开服、标题选项与脚本见[启动说明](docs/startup.md)。
