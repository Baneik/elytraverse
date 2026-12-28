# 构建翼途 · Build from source

[首页](../../README.md) · [架构](../architecture/README.md) · [客户端回归](testing.md) · [记录与复核](telemetry.md)

## 安装包

Use **JDK 25** and the included Gradle wrapper at the repository root. The first build needs network access. The only supported target is **Minecraft Java 26.2 + Fabric**.

在仓库根目录设置好 JDK 25，使用随仓库提供的 Gradle 9.6.0。首次构建需要下载依赖。

| 环境 | 编译和验证 | 仅验证核心与通用客户端 |
| --- | --- | --- |
| Windows PowerShell | `.\gradlew.bat build` | `.\gradlew.bat -PcoreOnly check` |
| Linux / macOS | `./gradlew build` | `./gradlew -PcoreOnly check` |

**Install only the mod JAR** from [platforms/fabric/mc-26.2](../../platforms/fabric/mc-26.2/) under `build/libs/`. Put it in the instance’s `mods/` folder together with Fabric API.

当前产物为 `platforms/fabric/mc-26.2/build/libs/elytraverse-0.1.0+mc26.2-fabric.jar`。它包含规划核心和通用客户端。无需另装 core、client 或测试工具。测试组合为 Fabric Loader 0.19.3、Fabric API 0.161.2+26.2。Mod Menu 是可选入口。不要同时加载旧的 Elytra Lab。

## 检查范围

- `coreOnly` 在 Gradle 配置阶段跳过 Loom 和游戏依赖。也可以[只用 javac](../../research/README.md#离线运行)。
- `build` 运行算法和客户端逻辑检查，编译 Fabric 适配器，核对 JAR 入口、许可证、游戏版本、混入类和测试代码隔离。它不会启动游戏。
- [客户端回归](testing.md)单独使用 `-PflightTest`，需要图形环境。该模式禁用发布 JAR 任务。普通 `runClient` 会打开真实窗口并使用真实鼠标。
- Python 工具只需要标准库。在仓库根目录运行以下命令。第二条会拿当前产物与研究阶段的[冻结样例](../../research/experiments/migration/README.md)对照。

```sh
python -m unittest discover -s tools/analysis -p "test_*.py"
python tools/verify_baseline.py platforms/fabric/mc-26.2/build/libs/elytraverse-0.1.0+mc26.2-fabric.jar
```
