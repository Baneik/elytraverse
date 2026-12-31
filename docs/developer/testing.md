# 真实客户端回归

[从源码构建](build.md) · [评测口径](../../research/notes/evaluation.md)

在项目根目录用 JDK 25 运行。Windows PowerShell 下将 `./gradlew` 替换为 `.\gradlew.bat`。每次只启动一个测试客户端。先确认目标在[版本表](build.md)中。以下自然地形批次可在全部目标运行，换版本只需更改 `-Pmc`。

```sh
./gradlew -Pmc=1.21.11 -PflightTest -PflightBatch=20261229 -PflightCount=3 -PflightLevel=1 runClient
```

读取 `platforms/fabric/mc-<版本>/build/trials/<批次>/batch.jsonl`。区分采样未找到起终点、预检拒飞、抵达、备降与接管。同一随机编号在不同版本可能采到不同坐标。详见[抽样与结果复核](../../research/notes/evaluation.md)。

自然批次可加 `-PflightUnbreaking=3` 使全部测试鞘翅携带耐久 III，默认 0，可取 0 至 3。批次清单中的 `unbreaking` 记录该等级。

1.21 系列提供自然批次入口。可在批次命令中追加 `-PflightUi`，在第一轮出发前检验设置界面、接管键保存、长按选点和 Esc 取消。检查结果应出现 `Legacy navigation checks passed`。

测试用 GLFW 窗口在创建前强制隐藏并禁用焦点，逐帧检查光标状态。26.3 开始切换到 SDL，单独阻断窗口显示、原生输入传递和鼠标抓取。全部测试客户端使用独立目录和静音音频输出。

## 发布前的客户端检查

推送和 PR 的构建只编译游戏测试入口。发布候选版本时，在 GitHub Actions 的 [Client smoke](../../.github/workflows/client-smoke.yml) 选择对应分支或标签，手动运行六个版本。工作流在 Ubuntu 的 Xvfb 显示环境使用软件渲染，SDL 选用 X11。请核对运行摘要的提交 SHA 与发布提交一致，保留工作流链接和六个版本的结果。此检查独立于下文的联机验证。

每个版本运行 `Ui`。26 系列要求导航和四个不同方向的落地步行通过。1.21 系列要求菜单与选点检查通过，再核验种子 20261229、编号 1 的一次真实飞行。只有完整记录、通过轨迹复核并抵达目的地的样本才通过。26.2 还运行装备、空中改道与接管、预检与备降、地形绕障、跨维度长距飞行五组专项检查。每组同时检查进程退出码与本轮输出的验证标记。

本地复测使用 JDK 25、Python 3.13+ 和可用的图形环境。缓存完整时可加 `--offline`。

```sh
python tools/analysis/client_smoke.py --mc 1.21.1 Ui
python tools/analysis/client_smoke.py --mc 26.2 Recovery
```

将第二条命令的 `Recovery` 换成 `Ui`、`Equipment`、`Air`、`Relief` 或 `Dimensions` 可单独复测。控制台原始输出保存在 `platforms/fabric/mc-<版本>/build/client-<组名>.log`，同一组重跑会覆盖。工作流只发布摘要，原始日志和世界留在运行环境。若环境不支持软件渲染、资产缺失或验证中断，在具备条件的机器使用同一提交复测并注明原因。自然航线未抵达时保留原始结果，核对采样、拒飞、备降和接管，避免换种子掩盖回归。

## 26 系列专项回归

以下示例默认使用 26.2。其他 26 系列版本请同时替换 `-Pmc` 和任务名，例如 `./gradlew -Pmc=26.4.1 :fabric-26.4.1:runClient -PflightTest -PflightUi`。

```sh
./gradlew :fabric-26.2:runClient -PflightTest
./gradlew :fabric-26.2:runClient -PflightTest -PflightSeed=26216 -PflightDistance=512 -PflightAngle=37
```

两条命令都通过 `-PflightTest` 启动真实客户端，在 `platforms/fabric/mc-26.2/build/smoke/` 下创建独立测试世界并保存记录。自动测试使用隐藏窗口和静音输出，禁用桌面鼠标抓取、光标重定位和真实键鼠回调。测试按键直接交给游戏。启动及每 Tick 检查窗口隐藏、无焦点、光标未被锁定，违反条件即停止测试。仍需可用的图形环境。以上隔离只用于测试构建，普通 `runClient` 和发布包保留正常输入。

默认检查先在测试世界设定一次入场位置与速度，等待客户端确认无动力滑翔后开始导航，穿过净高 3 格的通道并在目标站稳。另从地面起飞，只用一枚一级烟花穿过高出起点 37 格、净空 3 格、长 22 格的通道，在 160 格外站稳。随后用三级烟花越过比起点高 86 格的墙并在 160 格外站稳，分别测试上方开阔和墙顶仅留 6 格净空的情况。还在此墙上检查主手一枚用完、手动换槽后，从满背包或不同等级的副手烟花继续点火。还会在两次点火之间把背包烟花移到副手，确认触地后立即穿回胸甲。服务端与客户端都检查剩余数量、手持槽位和无关物品。其余检查包括无动力滑出、三个等级单枚、两枚一级、通过 `/et aim` 选取 55 格外的落点并按反引号键试飞、交错墙绕障、录制、预览失效、空中取消、落点拒绝和空中支撑消失后待推力结束再备降，成功航线还会重新读取文件回放。指定种子时改为自然地形探测。测试端在四个方向各取一个目标，在周围 16 格内寻找完整支撑，不修改地形、不根据求解结果换点。水平距离大于 240 格时断言目标区块在提交任务前尚未加载到客户端。测试端知道远方支撑的高度，模组只收到坐标。空中交还后结束该轮，剩余方向未测。构建通过仅说明探测流程正常结束。

可用 `-PflightLevel=2` 指定二级烟花，默认一级。测试上限为 16 枚，视距为 7 个区块。用 `'-PflightOrigin=3,110,5'` 和 `'-PflightGoal=1003,151,5'` 固定一对起终点。默认从方块中心出发，可用 `'-PflightOffset=0.35,0.7'` 指定起点在方块内的 X、Z 小数部分，取值范围为 [0, 1)。滚动试飞默认允许备降。出生位置与地形更新可变，请保留原始记录。测试入口与世界构造逻辑均不进入发布包。

运行 `python tools/analysis/client_smoke.py --mc 26.2 Dimensions`，在自然生成的下界顶层从脚底 Y=128 飞 1792 格，再在末地两座 Y=160 的测试平台之间飞 2304 格。检查顶层两端的高度边界、独立高度设置、短途回退、未加载目标和末地无支撑落点。两程均须进入循环、在原目标站稳并通过逐拍回放。成功标志为 `DIMENSION VERIFIED NETHER` 和 `DIMENSION VERIFIED END`。

26 系列的 `Ui` 检查还会切换测试存档的局域网发布状态，不开放端口。使用原版 Realms 数据对象测试同槽位变更地址与不同槽位的数据隔离，不连接 Realms 服务。

用 `-PflightTest -PflightRelief` 单独测试背向目标延迟点火穿出净高 1 格的通道、窄峰绕行、宽脊越顶和顶板下穿。会检查实际通过位置、烟花使用、站稳结果，以及移除一次高度采样后复核器是否拒绝缺失的观测。

同一组还检查以下三条航线。每条都须在原目标站稳、通过回放并核对主手烟花余量。`client_smoke.py` 要求每条航线的 `VERTICAL VERIFIED <名称>` 标记各出现一次。

- `SHORT` 水平 4 格、上升 12 格，用 1 枚烟花。全程不得出现推进中的水平反转。
- `MINE` 水平 64 格、下降 32 格，穿过岩层中的斜向通道。
- `NETHER` 起终点在同一列，上升 28 格，经侧面竖井穿过隔层，全程脚底 Y 不低于 32，避开熔岩。

推进帧前后两步的水平位移都大于 0.1 格且夹角超过 90°，计为一次水平反转。后两条各用 1 至 2 枚烟花，检查穿过隔层时的位置。距目标的水平距离不足 8 格时，停留在起点一侧的累计时间不得超过 36 Tick，在落点一侧（`MINE` 脚底 Y 低于 77，`NETHER` 不低于 76）不得连续 3 Tick 反转。

用 `-PflightTest -PflightSurfaces` 验证单格支撑之间的起降、Y 高度修正及日志回放。测试目录的 `surfaces.tsv` 列出注册表中每种方块状态的本格碰撞、延伸到上一格的部分和中心支撑高度 `centerFeet`。该高度以方块底面为零，空白表示把这一状态单独放在空中时，中心点未通过站立预检。分类不代表每种状态都经过试飞。

用 `-PflightTest -PflightEnclosure` 在临时世界测试主世界和地狱的 160 格封顶通道。包括净高 24 格的直廊、只留底部 8 格的隔墙、连续三道交错侧门和净高 6 格的直廊。最后一项主手拿三级、主背包放一级，核对实际消耗和手持物。每条航线都复核到原目标站稳。随后在同一下界测试世界连续往返 360 格封顶直道，中途不传送、不补给。核验返程反向缓存、空中提示写入时刻和两程逐拍回放。

核心测试 `CorridorTurnChecks` 在视距内逐步出现低顶的长廊检查途中超过 150° 的转头、最长连续次数、耗时和点火量。`CruiseChecks.coveredTurn` 分别检查末段有转弯空间和必须急刹的情形。`CoastChecks` 用不能保持固定朝向的短通道检查剩余推力期间的分段制动和 12 种燃尽时序。`RecoveryLandingChecks` 验证应急期间禁止再点火、真实燃尽后查找附近落点及回放一致性。详细日志只含原控制器曾读取的格子。若新动作超出该范围，缺失读数不能当成空气，也不能根据局部复算推断最终落地。

用 `-PflightTest -PflightCaverns -PflightSeed=95402 -PflightCount=6` 在自然生成的地狱抽取起终点并导航。可用 `-PflightSight=5` 缩小飞行视距，或加 `-PflightDistance=352` 在另一片区域抽取落点。加 `-PflightOverworldCaves` 可切换到主世界地下，采样区间 Y=-64 至 63。主世界快照 `caves-overworld-<种子>.gz` 的高度按 Y+64 存储，实飞和手填坐标使用真实高度。加 `-PflightPredict` 可在水平距离至少 96 格的地面试飞前验证种子预估、取消和重新请求，记录 `CAVERN PREDICT`。世界和快照只保存在测试目录。构建成功只说明测试完成，到达、备降、拒飞及空中交还需分开统计。

用以下固定下界航线检查自动种子预估。检查从选点出发入口直接发起任务，断言单人种子匹配且后台预估产生方向。抵达时还检查起飞记录含有提示并复核轨迹。结果应同时包含 `CAVERN AUTO` 和 `CAVERN RESULT 0 SUCCESS`。独立服用例另检查设置页的失焦保存、关窗回显、无效值保护、清除和连接授权隔离。

```powershell
.\gradlew.bat -Pmc=26.2 -PflightTest -PflightCaverns -PflightAutoSeed -PflightSeed=95402 -PflightCount=1 -PflightSight=5 "-PflightOrigin=-45,44,-78" "-PflightGoal=-69,36,76" :fabric-26.2:runClient
```

用 `-PflightTest -PflightEquipment` 验证满背包自动穿戴与取消倒计时、空胸甲槽、飞行中挪动胸甲和烟花、重复胸甲、空槽被占用、其他模组先换装和空中接管。打开背包且光标未持物时，分别验证主手、副手和背包取用烟花。检查客户端与服务端物品。

用 `-PflightTest -PflightRecovery` 检查预检高度边界、混合效果中仅凋零阻止起飞、移除凋零后可预检、倒计时中获得跳跃提升 II 后按新起跳速度起飞、展开后移除效果并复核落地回放、缓降倒计时缩短和途中到期、推进中延长缓降并持续到着陆、滑翔中移除速度后继续飞行、起飞倒计时内地形变化和滑翔中变更落点。继续测试目的地在视距外且头顶受阻、已加载但脚下坐标埋在方块内时的附近备降及分段回放，另测起飞后通道封闭时保留最后一枚烟花并备降、失去备用翼后的继续抵达与备降、无余量暂停，以及推进中目标失效。自然批次可传入 `'-PflightWings=8,84,82'`（PowerShell），依次配置穿戴与备用鞘翅的剩余耐久。

默认回归还覆盖设置、地点管理、组合键、Esc 清空与重置、滚轮与编号选点、取消倒计时、自动切槽与恢复、起跳和落地视角、自动第三人称切换与恢复、自由观察、零延迟选点取消、创造模式重复点火、背包及暂停续飞。使用 `-PflightTest -PflightUi` 在 `platforms/fabric/mc-26.2/build/navigation/` 单独验证交互和四个方向的落地步行。若该测试目录加载了 Mod Menu 或 Xaero’s Minimap，还会验证可选入口。配合 `-PflightSeed` 时改为通过反引号键列表新增并点击自然地形目标。

在 `-PflightTest -PflightUi` 后加 `-PflightLanguage=en_us` 或 `-PflightLanguage=zh_cn`，分别在 `build/navigation-en_us/`、`build/navigation-zh_cn/` 验证两种语言。测试会重写对应测试目录内的 `options.txt`。除常规交互外，还检查本地化标题、含百分号和中文的地点名、窄屏接管提示。普通 `build` 检查发布包中两份语言文件的键和占位符是否一致。

测试客户端默认开启开发诊断。交互测试还会切到日常模式，验证结束前不创建记录目录、成功只写摘要、模拟日志故障后正常落地、点击复制绝对目录，以及普通模式下显式录制使用详细记录。`:client:clientChecks` 在独立临时目录中验证条数、总字节和单航段写入限制，以及对旧数据、额外文件和子目录的保护。

用 `-PflightTest -PflightAir` 验证推进中选点延后改道、撤回改道、无支撑时保留原航线、改道后的剩余额度与切槽恢复、主动接管后重新选点和零烟花续飞。另测搜索、聊天、背包、光标持物和外部转向下的接管。用 `-PflightTest -PflightBatch=32101 -PflightCount=18` 单独运行自然地形随机批次，详见[评测方法](../../research/notes/evaluation.md)。

## 独立服务端

使用 JDK 25 和 Python 3.13+。先构建一次要验证的游戏版本，确保本地 Loom 缓存含原版服务端及依赖。`--mc` 与 Gradle 的 `-Pmc` 使用相同的版本号，默认均为 26.2。脚本以离线 Gradle 构建隐藏的测试客户端，只在本机回环地址启动服务端，默认使用原版。使用隔离的开发玩家，服务端关闭在线认证和白名单，每次运行都在 `platforms/fabric/mc-<版本>/build/dedicated/` 下新建目录。请勿将该实例暴露到网络。

阅读并接受 [Minecraft EULA](https://www.minecraft.net/eula) 后才可传入 `--accept-eula`。它只在本次生成的服务端目录中写入确认。

```sh
python tools/verify_server.py --accept-eula --mc 1.21.1 --rtt 100 --jitter 75 --seed 8472 --cases main offhand pack swap outfit redirect resume divert divert-cancel divert-exit
python tools/verify_server.py --accept-eula --rtt 100 --cases main pack divert-exit
python tools/verify_server.py --accept-eula --rtt 125 --jitter 75 --cases outfit nearby-exit
python tools/verify_server.py --accept-eula --rtt 125 --jitter 75 --cases worn unbreaking
python tools/verify_server.py --accept-eula --rtt 200 --cases correction
python tools/verify_server.py --accept-eula --tps 10 --rtt 125 --jitter 75 --cases main pack swap divert-exit
python tools/verify_server.py --accept-eula --stall-ms 300 --rtt 100 --jitter 50 --cases main pack
python tools/verify_server.py --accept-eula --stall-at touch --stall-ms 600 --cases divert-exit
```

发布前对[版本表](build.md)中每个游戏版本分别执行第一条命令，替换 `--mc`。另对每个版本分别使用 `--cases correction` 和 `--cases damage` 单独验证空中异常接管。逐次检查退出码为零且最后一行为 `Dedicated checks passed`。在发布记录中写明 `git rev-parse HEAD`、游戏版本、用例、时延参数和结果，与客户端检查使用同一份干净的提交。未执行或中断的用例须单列。

默认检查联机开关持久化、地点保存、主手和副手点火、背包取用、备用鞘翅、空中改道、重新接手以及两种备降设置。备降用例在起飞后由服务端封闭通道。`divert-cancel` 在首次站稳后主动接管，确认复核结束之前不会断线。`divert-exit` 会断开连接，必须放在最后。重连时要求开关仍开启、地点可用且没有自动恢复飞行。额外的 `correction` 用服务端传送制造空中位置突变，检查立即交还控制且不暂停或退出。另可用 `damage` 注入 1 点撞墙伤害，验证接管和日志里的伤害类型。两项均需放在最后或单独运行。

`outfit` 和 `nearby-exit` 从穿着钻石胸甲、背包内备有鞘翅和烟花的状态出发。前者正常抵达，后者在 384 格外的平地目标头顶放置障碍，核对目标首次预检尚未加载、改道分段、两段总消耗、着陆偏差及退出后重连的装备。退出用例放在最后。

`worn` 与 `unbreaking` 在 1600 格平地航线上对照同样剩余 48 点耐久的鞘翅。前者应在地面因时限不足拒飞，后者带耐久 III，应在消耗超过原有 900 Tick 时间预算后站稳。核对剩余实际耐久和服务端库存，不要求每次随机损耗相同。

### Paper 和 Purpur（仅 26.2 测试包）

从官方获取 [Paper 26.2 build 135](https://fill.papermc.io/v3/projects/paper/versions/26.2/builds/135) 或 [Purpur 26.2 build 2633](https://api.purpurmc.org/v2/purpur/26.2/2633)，分别保存为 `build/server-jars/paper-26.2-135.jar` 或 `build/server-jars/purpur-26.2-2633.jar`。脚本核对 SHA-256，使用已缓存的原版 JAR 启动，不安装第三方插件。

```sh
python tools/verify_server.py --accept-eula --server paper --rtt 125 --jitter 75
python tools/verify_server.py --accept-eula --server purpur --rtt 125 --jitter 75
```

`divert-exit` 还会等服务端记录离线后，由测试客户端重新连接，检查实际落点、血量、装备、烟花余量和联机授权是否重置。正式安装包不会自动重连。

### 时序

- `--rtt 125 --jitter 75` 每 250 毫秒在 50～200 毫秒内抽取一个往返时延，两个方向各加一半。单向队列保持原始顺序，不注入丢包。完整范围须在 0～300 毫秒内。`--seed` 只控制时延序列，实际收发时刻和烟花寿命仍会变化。
- `--tps` 通过原版 `tick rate` 设置 10～20 Tick/秒。客户端也会跟随降速。
- `--stall-ms` 需要额外的 Python 包 `psutil`，仅适用于脚本航线。每条航线短暂挂起本次启动的独立服务端进程，客户端继续运行。时长为 1～750 毫秒，默认在首次点火后触发。`--stall-at air` 改为滑翔离开起点六格后触发。`--stall-at touch` 仅用于单独运行的 `divert-exit`，在首次站稳时触发。挂起整个进程与单独阻塞游戏主线程的行为可能不同。

### 同一地形复测

```sh
./gradlew --offline -Pmc=26.2 -PflightTest -PflightBatch=20261230 -PflightCount=24 -PflightLevel=1 -PflightSites :fabric-26.2:runClient
python tools/verify_server.py --accept-eula --rtt 150 --jitter 150 --seed 20261230 --natural "<批次目录>/batch.jsonl" --terrain "<批次目录>/saves/Batch"
```

`-PflightSites` 仅采样，无须预先飞行。复测时使用同一版本生成的世界，`--terrain` 仅接受所选版本的构建目录。批次目录位于 `platforms/fabric/mc-26.2/build/trials/`。`--natural` 读取所有具备起终点的记录，统一使用一级烟花。缺失起点或终点的记录无法复测。为了连续测试，随机航线关闭备降退出。未按坐标站稳的样本记作 `SETUP_FAILED`，保留失败并继续下一条。拒飞、接管和备降均不计为抵达。

长途采样可加 `-PflightDistance=2048`。独立服复测时可加 `--natural-rockets 64`（默认 16）并用 `--view-distance 4` 缩短服务端视距（默认 12，测试客户端设置为 7）。自然航线每 5 Tick 在滑翔速度达到水平 0.5 格/Tick 时，沿水平速度方向每 8 格采样一次已加载区块，最远 128 格。`minAhead` 是这些样本中最短的连续已加载距离，−1 表示没有样本。它只作观测，不能证明中间无障碍。

同一种子重新生成时，树木等局部障碍可能改变。可选的 `--terrain` 从同种子、已关闭的测试世界复制主世界区块文件，路径限定在该模块的 `build/` 下。可以使用采样世界或某次独立服的 `world/`。未保存的区块仍由服务端生成。Paper 和 Purpur 还需要维度生成参数，脚本会一并复制 `world_gen_settings.dat`。不会复制玩家、背包或 `level.dat`。

`console.log` 保留服务端位置、着地、血量、物品和离线事件。`client.log` 和 `game/logs/elytraverse/` 保留客户端日志。试飞只接收目标坐标，服务端数据仅用于准备和核对。若要保留测试证据，请保存整个批次目录。
