# CocoHeart 1.0.0 · 开发者套件

面向 Minecraft Java 26.3 的 Folia 插件开发者。核心使用 Folia 31，构建与运行需要 64 位 JDK 25。示例构建脚本需要 Python 3.11 或更高版本。整个套件解压到新目录，在本目录打开终端。请先核对随发行文件提供的 SHA-256 清单。

## 用这三条命令起步

```sh
java -jar server/CocoHeart-1.0.0-MC26.3.jar --version
python -B examples/region-hello/build.py server/CocoHeart-1.0.0-MC26.3.jar --output RegionHello-local.jar
python -B examples/region-hello/build.py server/CocoHeart-1.0.0-MC26.3.jar --export-api cocoheart-api
```

第一条输出 `CocoHeart 1.0.0  /  Minecraft 26.3  /  Folia 31`。第二条用内置的公开接口编译示例插件，第三条仅供需要本地编译依赖的开发者。三条命令均无需开服或连接外部仓库。重复执行时请选择全新输出路径，避免覆盖已有文件。系统命令若为 `python3`，请相应替换。

## 从哪里开始

| 目的 | 对应文件 |
| --- | --- |
| 直接运行或接入现有测试流程 | `server/CocoHeart-1.0.0-MC26.3.jar`，旁边的 `candidate.json` 用于源码仓库的校验工具 |
| 看最小插件、权限处理和实体调度 | `examples/region-hello/README.md`、Gradle 工程与 Java 源码 |
| 直接试用已编译的插件 | `artifacts/RegionHello-1.0.0.jar`，默认未安装 |
| 检查 API 与依赖 | `api/classes.tsv` 列出官方 Folia 31 与本次核心中逐项相同的 2,435 个 API 类及 SHA-256 |
| 从源码重建 | `docs/release-build.md` 与另附源码快照。套件不包含上游源码缓存 |
| 查看实测和限制 | `docs/developer-1.0.0.md` 和 `docs/evidence/` |
| 启动、备份和回退 | `server/先读我.md` 和 `server/checks/restore_check.py` |

## 运行插件

将自己编译的插件或预编译示例中的**一份**放进 `server/plugins/`，必要时新建该目录。此操作请在停服后进行。在 `server` 目录运行 `Check-CocoHeart.cmd` 或 `sh Check-CocoHeart.sh`。第一次缺官方缓存会返回 2。按 `先读我.md` 阅读并自行决定是否接受 Minecraft 使用协议。启动使用 `Run-CocoHeart.cmd` 或 `sh Start-CocoHeart.sh`。直接使用 Java 时也请先进入 `server` 目录，避免在错误的目录生成世界。

服务默认只监听 `127.0.0.1:25576`，启用正版验证和空白名单。加入白名单后，在游戏中执行 `/regionhello`。要撤回示例，先用 `stop` 正常停服，再移出插件并重新启动。示例没有数据库或迁移步骤。

**只使用新建的隔离世界。** 不要把本包指向正式世界，也不要直接打开缺少内容定义的旧档。真实业务插件、200 人混合高峰、目标机连续运行及正式切换尚未验收。
