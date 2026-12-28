# 构建翼途 · Build from source

[首页](../../README.md) · [架构](../architecture/README.md) · [客户端回归](testing.md) · [记录与复核](telemetry.md)

## 安装包

Build with **JDK 25** and the included Gradle 9.8.0 wrapper. Run `./gradlew build -Pmc=1.21.11` for a specific target. Omitting `-Pmc` selects 26.2. Install only the matching mod JAR and Fabric API.

使用 JDK 25 和项目自带的 Gradle 9.8.0。首次构建需要网络。下表列出各目标的依赖组合，Java 一列是游戏运行时要求。Mod Menu 仅提供可选的设置入口。

| Minecraft | 游戏 Java | Fabric Loader | Fabric API | Mod Menu 编译版本 |
| --- | --- | --- | --- | --- |
| 1.21.1 | 21 | 0.19.3 | 0.116.19+1.21.1 | 11.0.5 |
| 1.21.11 | 21 | 0.19.3 | 0.141.7+1.21.11 | 17.1.0-beta.2 |
| 26.2 | 25 | 0.19.3 | 0.161.2+26.2 | 20.0.5 |
| 26.3 | 25 | 0.19.3 | 0.170.0+26.3 | 21.0.3 |
| 26.4 | 25 | 0.20.1 | 0.170.1+26.4.1 | 22.0.0-rc.3 |
| 26.4.1 | 25 | 0.20.1 | 0.170.1+26.4.1 | 22.0.0-rc.3 |

一次构建选择一个目标。默认值为 26.2。不同版本共用核心构建目录，在同一个工作区请顺序执行。CI 为每个版本提供独立工作区。

| 环境 | 编译和验证指定版本 | 仅验证核心与通用客户端 |
| --- | --- | --- |
| Windows PowerShell | `.\gradlew.bat "-Pmc=1.21.1" build` | `.\gradlew.bat "-Pmc=1.21.1" -PcoreOnly check` |
| Linux / macOS | `./gradlew -Pmc=26.4.1 build` | `./gradlew -Pmc=26.4.1 -PcoreOnly check` |

只安装 `platforms/fabric/mc-<版本>/build/libs/elytraverse-0.3.0-alpha.3+mc<版本>-fabric.jar`。它已经包含规划核心和通用客户端。1.21 系列需要重映射，开发用 JAR 无法直接安装。不要同时加载其他版本或旧的 Elytra Lab。

## 检查范围

- `coreOnly` 在 Gradle 配置阶段跳过 Loom 和游戏依赖。也可以[只用 javac](../../research/README.md#离线运行)。
- `build` 运行算法和客户端逻辑检查，编译 Fabric 适配器，核对 JAR 入口、许可证、游戏和 Java 版本、飞行模型、混入类和测试代码隔离。它不会启动游戏。
- [客户端回归](testing.md)单独使用 `-PflightTest`，需要图形环境。该模式禁用发布 JAR 任务。普通 `runClient` 会打开真实窗口并使用真实鼠标。
- Python 工具只需要标准库。在仓库根目录运行以下命令。第二条会拿当前产物与研究阶段的[冻结样例](../../research/experiments/migration/README.md)对照。

```sh
python -m unittest discover -s tools/analysis -p "test_*.py"
python tools/verify_baseline.py platforms/fabric/mc-26.2/build/libs/elytraverse-0.3.0-alpha.3+mc26.2-fabric.jar
```
