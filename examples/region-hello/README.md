# RegionHello · 用 1.0.0 写第一个插件

这个示例只使用 Bukkit、Adventure 和 Folia 的公开接口。普通玩家在游戏里执行 `/regionhello`，收到一条带自己名字的绿色问候。发命令前没有 `regionhello.use` 权限时只显示拒绝提示。如果已经排队、执行前失去权限，玩家会看到“权限已变更，问候已取消。”控制台执行会提示改用玩家。它不写配置、物品或数据库。

## 两步编译与试用

1. 准备完整的 JDK 25、Python 3.11 或更高版本以及 `CocoHeart-1.0.0-MC26.3.jar`。先核对交付清单。切换到包含本文件与 `build.py` 的目录，执行下列命令，把示例的路径换成核心 JAR 的实际位置。

```sh
python -B build.py "/path/to/CocoHeart-1.0.0-MC26.3.jar"
```

2. 输出为当前目录下的 `RegionHello-1.0.0.jar`。已存在的文件不会被覆盖，可使用 `--output "另一个新文件.jar"`。在停服状态下把生成的插件放入独立测试服的 `plugins/` 目录，只保留一份，开服后用普通角色执行 `/regionhello`。再次测试时可在权限插件里给该角色显式撤销 `regionhello.use`。停服移走示例再启动，即可撤回。

核心 JAR 是启动程序。编译脚本从其中的 `META-INF/libraries.list` 查找四份依赖，核对每份 SHA-256 后解包到临时目录，再用 `javac --release 25` 编译。不会开服或下载游戏。输出只包含 `plugin.yml` 与示例类。此方法适合快速验证这个小例子，原有项目可以沿用自己的编译依赖管理。

## 用 Gradle 编译本例

示例目录也提供了 `settings.gradle.kts` 和 `build.gradle.kts`。如果本机已有 Gradle 9.8.1，可以在示例目录执行这两条命令。使用完整 JDK 25，导出目录第一次执行时应当不存在。

```sh
python -B build.py "/path/to/CocoHeart-1.0.0-MC26.3.jar" --export-api cocoheart-api
gradle --offline jar
```

结果在 `build/libs/RegionHello-1.0.0.jar`。Gradle 和前面的独立脚本使用不同的打包器，清单、调试信息和 ZIP 字节可能不同。测试服中只安装其中一份。接口目录已生成时可直接重新运行 Gradle。

## 已有 Gradle 项目怎样接入

在自己的插件项目根目录运行下列命令，把两个输入路径改成实际位置。目标 `cocoheart-api` 必须是尚不存在的新目录。

```sh
python -B "/path/to/examples/region-hello/build.py" "/path/to/CocoHeart-1.0.0-MC26.3.jar" --export-api cocoheart-api
```

将以下片段合并到应用了 Java 插件的 `build.gradle.kts` 中。导出的四个文件只用于编译，不要把它们打入插件或放进服务端的 `plugins/`。若项目已经使用相同的公开 API，请只选一种依赖来源。

```kotlin
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}
dependencies {
    compileOnly(fileTree("cocoheart-api") { include("*.jar") })
}
```

这四个文件是本例用到的 Folia API、Adventure API、Adventure Key 和 BungeeCord Chat。它们不包含服务端实现，其他插件如需额外库需自行声明。切换游戏版本时重新提取并运行自己的测试，保留旧目录供复查。可将导出目录加入项目的忽略列表。

## 从哪里改起

- [插件描述](src/main/resources/plugin.yml)声明 `api-version: '26.3'`、`folia-supported: true`、命令和权限。声明只代表作者已适配，不能把其他插件的地区逻辑自动改好。
- [命令实现](src/main/java/cn/hotcoco/cocoheart/example/RegionHello.java)在玩家自己的调度器执行。延迟期间如果玩家转移，任务跟随玩家。执行前再次确认权限。如果玩家已离开，放弃这次问候。
- 要读写固定位置的方块，请在该位置所属地区安排操作。实体相关操作交还实体调度器。异步任务只处理独立数据，不能持有并跨线程修改玩家背包。更多用法见 [PaperMC 的 Folia 接入说明](https://docs.papermc.io/paper/dev/folia-support/)。

本例没有声明对全部 Bukkit、Spigot、Paper 插件的兼容性。请继续验证自己插件的真实命令、事件取消、跨区移动、退出与停用。
