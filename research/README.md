# 飞行研究档案

[首页](../README.md) · [项目历程](history/README.md) · [当前架构](../docs/architecture/README.md)

**为什么看得见落点，却飞不到那里？** 先试一个简单的回放。角色朝反方向转身后，接下来一段时间仍在向前滑行。飞行规划需要同时考虑位置、动量、剩余推力和落地后的滑移。

## 离线运行

所有命令都从仓库根目录执行。以下步骤只用 JDK 25，无需游戏、Gradle、Python 或历史仓库。核心按 Java 21 编译。若使用 Windows PowerShell 5.1，重定向可能改变文本编码，请使用 PowerShell 7 或在终端直接查看输出。

```sh
javac --release 21 -encoding UTF-8 -d build/classes core/src/main/java/elytraverse/core/*.java core/src/test/java/elytraverse/core/*.java
java -cp build/classes elytraverse.core.Replay testing/scenarios/examples/turn.flight
java -cp build/classes elytraverse.core.Planner testing/scenarios/tasks/exit.task > build/exit.flight
java -cp build/classes elytraverse.core.Replay build/exit.flight
java -Xmx768m -cp build/classes elytraverse.core.Checks
```

第一条航线在第 33 Tick 转向，第 70 Tick 首次接地，第 94 Tick 站稳。第二条从背向出口的位置起飞，先让规划器生成操纵，再交给回放器独立执行。试试把目标、初速度或预算改一点，观察结果何时变化。`Planner` 的默认烟花时序固定，游戏内常规导航使用 `Cruise`。

## 按问题阅读

| 想研究的问题 | 方法与材料 |
| --- | --- |
| 游戏里的一拍发生了什么 | [动力学、碰撞与回放格式](notes/replay.md) |
| 从什么状态一定可以降落？哪些情况仍然未知 | [可达性推导、三维截面和反例](notes/reachability.md) |
| 先转向还是先点火？如何飞出窄门 | [离场方向与双拐房间](notes/launch.md) |
| 为什么没有把所有操纵都细分到一拍 | [离散搜索基线及被淘汰的优化](notes/planning.md) |
| 怎样衡量耗时、烟花、平滑度和误拒 | [自然地形、合成任务和对照口径](notes/evaluation.md) |
| 什么时候该留住最后一枚烟花 | [受阻预测与备降的六组对照](experiments/reserve/README.md) |
| 怎样知道代码迁移没有改变这些样例 | [冻结输入与输出指纹](experiments/migration/README.md) |

早期手稿描述实验当时的模型，历史计数仅用于理解设计选择。需要了解现在实际执行的行为，请读[导航与资源管理](../docs/architecture/navigation.md)。没有收录个人存档、玩家原始记录、旧仓库历史或私有地形快照。
