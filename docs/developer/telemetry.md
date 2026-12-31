# 飞行记录与排查

[手册](../user/guide.md) · [构建与验证](build.md)

## 联机记录

`summary.json` 中的 `remote` 标识远程连接（含 Realms 和局域网访客），记录不包含服务器地址。局域网房主使用集成服务器，`remote` 和 `pauseRequested` 均为 `false`。`disconnectOnDiversion.stable` 记录备降退出时已连续站稳的 Tick 数，表示客户端请求断开连接。是否已经离线需以服务器记录为准。联机时 `pauseRequested` 始终为 `false`。

## 判断一次失败

发生 `DAMAGE` 接管时，摘要中的 `damage` 记录客户端当时的玩家 Tick、血量及最近收到的伤害类型 `lastSource`。伤害事件和血量更新可能分批到达，类型可能缺失或来自上一次事件。不能仅凭该字段推断事故原因。

滚动任务的 `PLAN_` 表示预检时拒绝，`PREFIX_` 表示执行时某一拍未获放行。后缀说明检查失败的位置。尚未加载的远方终点可以保留，抵达前还要检查。

| 后缀 | 结论与处理 |
| --- | --- |
| `START_*`、`JUMP_BLOCKED`、`JUMP_DANGER` | 起点支撑、站立空间或原地起跳第一拍有问题。碰顶时可移到上方开阔处再试 |
| `DEPARTURE_SEARCH`、`DEPARTURE_BUDGET` | 能起跳，但已试方向均未通过离场检查或搜索预算用尽。可自行换位置。不能据此判定物理不可达 |
| `ESTIMATE_SPENT`、`ESTIMATE_TIME`、`ESTIMATE_ROUTE` | 起飞段通过。空旷估算中用完了授权烟花、超过耐久或时间限制，或未完成接近。检查资源与距离 |
| `UNKNOWN`、`TARGET_UNKNOWN` | 航段或目标观测不完整。未知不等于有障碍 |
| `TARGET_SUPPORT`、`TARGET_CLEARANCE` | 目标脚底下方缺少可接受的支撑，或站立空间不符合要求。检查坐标、高度与方块类型 |
| `ROUTE_SEARCH`、`ROUTE_BUDGET` | 已在飞行中，候选航段均未通过或本轮计算预算用尽 |
| `EXPLORATION_BLOCKED` | 当前所需的折返或改道航段未通过复核，准备接管 |
| `EXPLORATION_RESERVE` | 探索时限已到或烟花只剩最后的保留额度，停止试探 |
| `ROUTE_RESERVE` | 预计滑翔前方无法接续，尝试提前备降。记录在 `diversion.trigger` 中 |
| `ROCKET_RESERVE` | 最后一次点火后预计仍会受阻，已保留这次额度。检查备降结果或准备手动操纵 |
| `APPROACH_*`、`SLIDE` | 已选降落段未通过复核或接地速度仍高于允许值 |

失败的 `plan` 或 `decision` 中，`evidence` 可记录检查结果、预测 Tick、相关方块和尝试次数。搜索失败和预算耗尽保留首条被拒分支的信息。所有候选均失败且至少一条经过未知区域时，`UNKNOWN` 记录首次遇到未知区域的位置。末行 `end.pauseRequested` 只表示发起了暂停请求，无法保证在碰撞前停住，暂停不计为到达。

- 静态模式仍受 320 格水平距离、600 万格快照、100 万非空格限制。`INVALID UNLOADED_CHUNK`、`BLOCK_CHANGED`、`CHUNK_CHANGED` 表示静态快照不完整或失效。
- `POSITION_DRIFT`、`VELOCITY_DRIFT` 等表示观测与模型不一致。当前逐拍位置误差阈值为 0.002 格，着陆前速度误差阈值为 0.01 格/Tick。受伤、意外碰撞或玩家状态改变时停止。
- 缓降在航段开始时以 `slow_falling` 记录剩余刻数。服务器通知与本地倒计时不一致时，详细日志的 `slowFalling` 事件和回放的 `slow_update` 记录调整后的剩余刻数。每个航段独立计时。
- 地面起飞时，如果实际起跳速度与普通起跳不同，任务与回放的 `start` 行会在俯仰角后追加 `jumpPower`。旧记录按默认起跳速度回放，详见[输入格式](../../research/notes/replay.md#输入格式)。
- `velocityDrift` 保留原始速度差和附近实体信息，不能单凭该事件断定有实体推挤。若自动飞行尝试了[水平推挤恢复](../architecture/navigation.md)，`pushRecovery` 记录 `tick`、`accepted`、`work` 和 `nanos`。仅在验证通过后用实测状态继续飞行，详细回放会写入一条 `push`。若随后备降，该记录归入原航段的 `partial.flight`。恢复未通过时仍以 `VELOCITY_DRIFT` 停止。

## 日志与复核

每个航段对应游戏实例的 `logs/elytraverse/<UTC 时间>-<随机后缀>/`。悬停聊天栏的「日志」可查看目录的绝对路径，点击复制。`/et log` 只指向本次启动游戏以来最近保存的航段。绝对路径仅用于本地交互。**坐标、操作、地形和本机路径都可能暴露个人信息，分享前请检查。**

### 日常记录

默认只在结束时异步写一份 `summary.json`。在飞行过程中，最近 40 Tick 的实测状态和对应预测保留在内存中。正常结束时仅存最后一拍，异常或备降时附加 `recent`。预检拒绝可能还没有动作样本。摘要保留版本、起点、目标、规划结果、点火次数、最后一次决策、异常原因和是否请求暂停等信息。同名事件只保留最近一次，不能用来完整重放。进程被强制结束时可能没有摘要。

### 开发诊断与滚动保留

- 在「显示」开启「开发诊断」后发起导航，或在配置文件中设置 `diagnostics` 为 `true`。改道沿用原会话的记录模式。`/et record` 总是详细录制，但不采集地形。
- 逐拍事件和地形变化在后台分别缓冲，避免每行刷盘或反复打开文件。单段详细文件共享 32 MiB 上限，摘要单独保留。写入积压达到 256 个待处理任务、超出容量或出现写入错误时停止详细记录，自动导航继续。检查 `traceError` 是否为 `TRACE_BACKLOG`、`TRACE_LIMIT` 或 `LOG_ERROR`。此时详细文件可能不完整，磁盘无法写入时摘要也可能缺失。
- 航段关闭后按摘要修改时间从新到旧保留，最多 64 段且合计不超过 64 MiB。只清理命名符合规则、包含 `summary.json` 且其余文件均为已知日志的目录。运行中的文件、旧版记录、未完成的记录、链接、夹有其他文件的目录不计入此额度。正在写入的详细文件会暂时增加磁盘占用。隔离的自然地形批量评测保留整批样本，避免删掉尚未分析的数据。
- 日常模式不在聊天栏重复播报起飞与正常结束。错误、备降和暂停会提示原因，开发诊断额外显示原始错误码和可用的定位信息。

### 详细记录与复核

汇总表中的 `selection` 区分本地地点、地图和手动预览，`delay_ticks` 是设定等待时间，`auto_limit` 标记自动额度，`switched_slot` 是实际切换到的快捷栏编号（1 至 9），`restored_slot` 表示是否恢复。日志中的槽位索引从 0 开始。

`target.rocketLevels` 按使用顺序列出本段获准使用的每枚烟花等级，例如 `1133` 表示两枚一级、两枚三级。每次 `ignite` 记录来源槽 `source`、等级 `level`、本次使用前的该组数量 `count` 和剩余额度 `remaining`。拨动滚轮换槽不会改变该顺序。

改道成功时分段保存。旧段以 `REDIRECTED` 结束，含 `partial.flight` 和 `continue.next`。新段从实测滑翔状态开始，含 `resume.previous`。汇总表的 `previous` 和 `next` 可串联目录。每段的 `requests` 只计本段，`prior_requests` 是之前各段的累计请求数，`airborne` 标记选点时的滑翔状态。按整趟计数时只统计链尾的结果。拒绝改道不会生成新航段，`redirect_status` 记录最近一次对新目标的预检结论。

| 文件 | 产生时机及用途 |
| --- | --- |
| `events.jsonl` | 开始即记录。每行一个 JSON 对象，`ns` 为相对本次开始的纳秒数。先看末行 `end.phase` 和 `end.reason` |
| `departure.view` | 滚动预览时查询到的地形，含拒飞样本。未读取的格子一律未知 |
| `observed.txt` | 确认后增量保存的逐拍地形观测，包含新可见的格子和变化 |
| `arrival.flight` | 到达后直接步行（`ARRIVED`）的实际操纵记录。滚动任务用 `CruiseAudit` 核对至交还移动时，可能仍显示 `RUNNING` |
| `partial.flight` | 改道时原航段的执行前缀，或滚动试飞有操纵记录但未成功时的执行前缀 |
| `diversion.flight` | 备降操作。附近改道仍可使用烟花，原航段在上一份日志中。无动力紧急备降使用独立的 `diversion-observed.txt`，原航段另存为同目录的 `partial.flight` |
| `input.task` | 静态模式。快照采集完毕后生成。含保守化的地形、站立初态、目标与资源限制，烟花等级另见 `target.level` |
| `preview.flight` | 静态模式。得到策略后生成，供离线检查预览分支 |
| `selected.flight` | 成功后保存本次选择的操纵与推断推力时序，可在模型中重放。原始实测以 `events.jsonl` 为准 |

滚动模式的 `plan` 记录预检、起飞时的目标可见性和估算。`decision` 记录逐拍同步决策代价、查询格数和剩余水平距离，`visibility` 记录目标可见性变化。静态模式的 `scan` 和 `plan` 分别记录主线程分片采集和后台求解。时间不含日志写入等全部开销。每个 `tick` 保留 `before`、`command`、`actual`、`forecast`、位置误差、稳定计数和异常。位置为脚底坐标，速度单位为格/Tick，朝向单位为度。单独的 `contact` 记录接地速度估算，`invalidation` 记录失效位置或区块。

`equip` 与 `restoreChest` 分别记录起飞前自动穿戴和着地后尝试换回的结果。汇总列为 `equipped_wings` 与 `restored_chest`，空白表示没有对应记录。只代表客户端观察到的结果。

`nearby` 记录原目标 `requested`、替代点 `selected` 和触发原因。若在飞行中改选，会沿用改道分段。此时 `final_distance` 仍相对原目标，`diversion_distance` 相对备降点，两者均为水平距离。若随后又发生紧急备降，后者取最后选定的备降点。

滚动规划的 `plan.wearBonus` 记录耐久附魔增加的 20 Tick 周期数，`plan.tickLimit` 为考虑总时限后的航段预算。回放的 `gear` 和逐拍的 `wings` 均保留实际耐久口径。

`wingSwap` 记录备用槽、换翼前后耐久和交换结果。`reserve` 记录剩余时间和原目标滑翔复核，`coast` 记录故障后的过渡动作检查。`start.allowDiversion` 记录是否允许备降，`diversion` 记录触发原因、候选数、尝试次数、耗时和备降点。切换时同一个全局 Tick 可以有两条决策，先拒绝原航段，随后验证备降首拍。汇总表中的 `final_distance` 始终相对原目标，`diversion_distance` 相对备降点。复核备降时使用 `CruiseAudit` 加 `diversion.flight`，无动力段的等级参数可填 1。请使用与记录相同版本的模组复核决策。

`launchWait` 记录起飞前首次等待客户端补算结束，`decision.reusedProbe` 表示直接采用预检决策。滚动导航仍按正常的 1、2 Tick 延迟预检。实际推力晚到时，若观测速度与同一动作的无推力结果相差小于 0.000001 格/Tick，保留原点火请求并记录 `lateThrust`。等待中禁止重复点火，每拍从新的滑翔状态复核完整推进窗口。请求后第 10 Tick 仍无推力则停止，报告 `PREFIX_THRUST_TIMEOUT`。碰撞、位置或速度检查仍可能更早中止。

遇到 `VELOCITY_DRIFT` 时，`velocityDrift` 记录实测速度减去预测速度的差值和该拍结束时与玩家重叠、可能推挤玩家的实体类型及位置。汇总列 `velocity_error` 是差值的长度，`pushable_types` 和 `pushable_count` 分别列出类型和数量。数量为 0 表示采样时未发现，空白表示没有这项记录。重叠只是诊断线索，自动飞行仍会中止。

`physics` 对比同一观测在有、无推力两种假设下的残差。推力时长、`forecast.boostLeft` 和确认时刻都属于模型推断或假设，不能当作服务端直接观测。模型按请求后 1 Tick 确认。`begin.assumedThrustDelay` 是预览基准，`target.thrustDelays` 列出当前模式检查的延迟。回放文件按实际选中的推力起点写入 `boost`。汇总列 `inferred_thrust_delays` 按请求顺序给出首次观测到 `BOOST` 的延迟，没有观测到则记为 `?`。旧版在第 3 Tick 报 `VELOCITY_DRIFT` 时也可用该列核对。

`ARRIVED` 表示正常到达后直接步行，与中途接管和异常中止分开记录。它不计入连续 20 Tick 站稳的 `SUCCESS`，备降仍须完整站稳。

用 Python 3 标准库汇总目录或单次记录。`summarize.py` 每个目录只统计一次，优先使用完整的 `events.jsonl`。只有摘要或跟踪中断且摘要记录了错误时，从 `summary.json` 读取可用字段。`source` 标明来源，`trace_error` 标明摘要报告的写入问题。`motion.py` 和逐拍复核需要详细模式。保留未起飞、取消和异常结束的行，缺少结束事件标为 `INCOMPLETE`，无效 JSON 行标为 `TRUNCATED`。比较达成率时分别统计全部目标、通过规划、开始试飞、原目标站稳，单独报告接管。

```sh
python tools/analysis/summarize.py "<游戏目录>/logs/elytraverse" > runs.csv
python tools/analysis/motion.py "<游戏目录>/logs/elytraverse" > motion.csv
```

在 JDK 25 下可直接使用录制时同版本的发布 JAR 离线复核，无需启动游戏。以下前两条复核滚动任务的预检和逐拍决策。滚动任务从文件内的 `# rocket-levels` 读取等级顺序。末尾参数为旧格式的备用烟花等级，按 `target.level` 填写，无动力段填 1。第三条复核静态规划，最后一条按固定动作生成 CSV。滚动记录只覆盖当时查询过的格子，使用 `CruiseAudit` 才会对其他格子默认按未知处理。

前瞻扫描按查询时刻保存在 `# heights` 注释中。每行依次为时刻和多组 X、Z、地表上方第一格 Y，未加载列的 Y 记为 `-2147483648`。它们与三维方块记录分开。复核时使用原始文件，避免丢失注释。`decision.columns` 为本次查询的列数，`ridgeY` 为越过山脊的高度建议，`ceilingY` 为顶板下建议的脚底高度上限，`climbY` 为附近坡面给出的提前爬升参考高度，`via` 为临时绕行点，只有其水平坐标参与引导。`corridorAim` 为当前三维通道引导点，紧急避障或制动可以偏离这个方向。

滚动决策的 `exploration` 在折返时为 `RETURN`，从岔口转向备选出口时为 `BRANCH`，其他时候为空。试飞未通过时可能出现 `EXPLORATION_BLOCKED`，时间或烟花余量不足时可能出现 `EXPLORATION_RESERVE`。

预检事件 `routeHints` 记录缓存来源、预测结果、采样列数、提示数量和是否去掉提示重试。`visibleExit` 表示已尝试对可见目标分段预检。`visibleRetry` 记录等待种子方向前的拒飞原因、计算步数与耗时，以及是否因新方向重新预检。`LOCAL` 表示方向来自实测网格。`rollingHints` 记录空中查询的时刻和结果。`routeLearned` 表示在原目标确认着陆后写入了实飞关键位置。日志不记录种子。

`routeHints.mazeLeg` 和逐拍 `decision.mazeLeg` 记录当前三维迷宫航段序号，从 1 开始。0 表示该拍没有沿用迷宫路线，包括完成交接、转入常规滚动导航或放弃旧段的情况。旧日志没有这个字段。

详细诊断脚本用 `# passage` 记录出发时的提示，每行依次是入口和出口的 X、Y、Z。`# rolling` 在这六个数前加上首次提供提示的决策时刻。复核时按原时刻输入，不能把后续提示提前交给起飞预检。无需本地路线缓存或世界种子。

`decision.passageTrial` 标明本次提示是否通过现场验证，未尝试时为空。`decision.boostProbe` 只在持续低速的额外试算时出现非空值。`FORWARD` 表示通过了点火及进度检查，`COAST` 表示保留已核验的滑翔。

下例使用 26.2。请按摘要中的 `minecraft` 和 `mod` 选择与记录匹配的 JAR，以免角度取整或低速制动差异影响回放。

```sh
java -cp platforms/fabric/mc-26.2/build/libs/elytraverse-0.6.0+mc26.2-fabric.jar elytraverse.core.CruiseAudit "<本次目录>/departure.view" 1
java -cp platforms/fabric/mc-26.2/build/libs/elytraverse-0.6.0+mc26.2-fabric.jar elytraverse.core.CruiseAudit "<本次目录>/selected.flight" 1
java -cp platforms/fabric/mc-26.2/build/libs/elytraverse-0.6.0+mc26.2-fabric.jar elytraverse.core.CheckPlan "<本次目录>/input.task" 1
java -cp platforms/fabric/mc-26.2/build/libs/elytraverse-0.6.0+mc26.2-fabric.jar elytraverse.core.Replay "<本次目录>/selected.flight" > replay.csv
```
