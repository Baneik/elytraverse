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

## 洞穴动作搜索对照

按上文编译，将 `snapshot.gz` 换成[自然洞穴配对](notes/evaluation.md#自然洞穴配对)生成的快照。测试入口 [KineticValidation](../core/src/test/java/elytraverse/core/KineticValidation.java) 只做离线对照，不参与客户端起飞决策。

```sh
java -Xmx512m -cp build/classes elytraverse.core.KineticValidation snapshot.gz 96 0,1 16 BASELINE ORACLE BLIND ROLLING
java -Xmx512m -cp build/classes elytraverse.core.KineticValidation snapshot.gz 96 0 3 BRANCH BRANCH32
java -Xmx512m -Dkinetic.summary=true -Dkinetic.budget=3000000 -cp build/classes elytraverse.core.KineticValidation snapshot.gz 96 0,1 6 BRANCH32 TWIN32 STAGED32
```

快照后依次指定水平半径、逗号分隔的样本索引、每层最多保留的候选状态数 `width` 和一个或多个模式。搜索窗口固定在起点，X、Z 各向延伸指定格数，填 0 使用完整快照。独立回放始终使用完整快照。

| 模式 | 如何处理一级烟花的推进延迟与燃烧时长 |
| --- | --- |
| `BASELINE` | 每枚均按延迟 2 拍、燃烧 20 拍规划和回放。 |
| `ORACLE` | 按 `CavernStudy` 抽样，首枚延迟 1、2 拍各试一次。搜索预先知道每枚的实际时序。 |
| `BLIND` | 在与 `ORACLE` 相同的两组时序下回放 `BASELINE` 的操纵，不重算。 |
| `FIXED`、`MIXED` | 用基准操纵遍历首枚延迟 1–2 拍、燃烧 20–31 拍的 24 种组合。后续每枚在 `FIXED` 中沿用首枚时序，在 `MIXED` 中改用延迟 `3 − delay`、燃时 `51 − burn`。 |
| `ROLLING` | 按延迟 2 拍、燃烧 31 拍预测。回放两组抽样时，若观测速度能确认提前生效或熄火，则重算后续动作，途中仍可能失去路线。 |
| `ROLLING24` | 沿用 `ROLLING` 的观测和重算方式。首枚遍历延迟 1–2 拍、燃烧 20–31 拍的 24 种组合，后续烟花保留原抽样时序。用来测量对首枚时序的敏感度，未穷举后续烟花或额外推力。 |
| `BRANCH`、`BRANCH32` | 限用一枚烟花，一次搜索须覆盖全部 24 种时序。`BRANCH32` 另测多一拍推力，共 26 种。观测速度能区分分支后才允许采用不同操纵。 |
| `TWIN`、`TWIN32` | 最多两枚。分别覆盖 24 × 24 和 26 × 26 种独立时序。若第二枚的任一时序无法安全接续，回到已确认第一枚燃时的状态，尝试滑翔到达或推迟第二次点火。 |
| `STAGED`、`STAGED32` | 先用一枚搜索，提前排除推进和熄火后速度太接近的动作。单枚方案完整时直接返回，否则在剩余预算内尝试双枚。 |

CSV 中 `steps`、`searches`、`peak` 分别记录累计搜索步数、搜索次数和单次峰值。默认每次搜索最多 165,000 步，双枚和分阶段模式默认整棵树共用 3,000,000 步。用 `-Dkinetic.budget=步数` 给各分支模式设置相同上限。地形读取另计为 `reads`，独立验证不计入搜索。多行回放重复列出同一方案的搜索开销，不能累加。

只对比分支模式时，`-Dkinetic.summary=true` 按样本和模式各输出一行。`total` 是时序组合数，`used1`、`used2` 按实际点火次数分组。双枚表中未点第二枚的相同航迹会随第二枚的假定时序重复。统计通过的航线时，按地图和起终点去重。所有分支都必须依据已观测到的速度选择动作，并在独立回放中站稳，才算整组成功。

摘要按最后尝试的阶段区分未取得几何引导（`NO_GUIDE`）、未找到最晚生效且最长燃时下的初始航迹（`NO_NOMINAL`）、未覆盖全部可观测分支（`NO_CONTINUATION`）和触及步数上限（`STEP_LIMIT`）。这些结果都不能证明航线无法飞行。

加入 `-Dkinetic.smooth=true` 可用完整分支搜索的剩余预算平滑滑翔末段。只有在最后一枚烟花已确认熄火后才调整朝向，并重新计算落地。比较相同模式、样本和预算的 `totalTurns90`（所有时序中超过 90° 的转向总次数）与 `maxTurn`（最大单拍转角），同时留意 `steps` 的变化。

在 `STAGED` 和 `STAGED32` 中，可加 `-Dkinetic.refineGlide=true` 尝试更短的滑翔动作，默认关闭。观测到最后一枚烟花提前熄火、未能直接接入降落时，先每层只保留一个候选，再试原搜索宽度。仍失败时，依次将前三个动作各从 4 拍缩短到 2 拍、1 拍，后续动作仍为 4 拍。所有尝试共用原有步数上限。

加 `-Dkinetic.reverseApproach=true` 可在分阶段搜索返回 `NO_CONTINUATION` 后尝试另一条引导线，默认关闭。[EntryStudy](../core/src/test/java/elytraverse/core/EntryStudy.java) 从落点倒推 20 拍平视减速所需的距离和高度，再按不同方向检查末段能否滑翔着陆。找到的入口只改变引导线终点。起点、实际落点和可用烟花均不变。重新搜索仍需从起点验证每一种受测时序，两次搜索和入口试算共用原预算。

同样两个模式下，`-Dkinetic.retryEntry=true` 可在常规搜索失败后重试单枚烟花，默认关闭。仅当单枚搜索曾尝试接入降落、且仍有剩余预算时，才依次用两种排序重搜。排序考虑未来 2 拍或 3 拍的高度变化和当前水平速度，临近目标时逐渐减小这些偏好。新方案仍须覆盖全部时序。比较开关时保持 `width`、步数上限和其他选项一致。

`NO_PLAN` 表示起飞前没找到方案，不能据此判定洞穴不连通。`INPUT_END` 表示途中没有后续操纵，`AMBIGUOUS` 表示观测速度不足以区分状态，`IMPACT` 表示触地时水平速度仍达到巡航控制器的拒绝阈值。只有 `SUCCESS` 表示该次回放在目标站稳。

## 首枚烟花推进时受扰的对照

[KineticRecoveryStudy](../core/src/test/java/elytraverse/core/KineticRecoveryStudy.java) 对同一条航线分别测试原动作复用和滑翔末段修复。沿用上面的地形快照、窗口半径、样本索引和搜索宽度。最后一个参数是每次恢复的步数上限，默认 24,000。起飞方案固定使用 `STAGED32`、末段平滑和精细滑翔，共用 3,000,000 步，不启用备用入口搜索。

```sh
java -Xmx512m -cp build/classes elytraverse.core.KineticRecoveryStudy snapshot.gz 96 0,1 6 24000
```

未找到起飞方案时只输出一行 `SKIPPED`，不计为恢复失败。其余样本各输出 64 行，覆盖两种首枚推进延迟、第 6、10、16、22 拍和八个水平方向。每次只在移动结束后施加一次约 0.01139 格/拍的水平速度变化。`direction` 从 0 到 7，由 +X 向 +Z 每次转 45°。

[KineticRecovery](../core/src/test/java/elytraverse/core/KineticRecovery.java) 从实测位置和速度出发，按已确认的推进延迟核对剩余时序。`verify` 只验证原操纵，`repair` 还可在最后一次燃时已能区分、后续无需点火时，回到失败前的滑翔状态重接原目标。各自的步数上限覆盖所有分支和重试。缺少必要地形、无法区分分支、超出预算或任一分支无法安全站稳时，均不返回操纵。

`leaves` 是剩余时序数，单枚为 13，双枚为 338。`changed` 只统计最终通过的方案中实际修改过的时序数。同一条航线的 `treeSteps` 只计一次。[RecoveryChecks](../core/src/test/java/elytraverse/core/RecoveryChecks.java) 在完整快照上逐条独立回放，并检查原本有效的滑翔动作未被替换。此实验未接入正式客户端。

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
