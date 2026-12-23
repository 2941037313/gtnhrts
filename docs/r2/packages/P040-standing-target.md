# P040 · 站位、射线、交互可达性与目标解析

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P040 · 站位、射线、交互可达性与目标解析（`P040-standing-target`） |
| 模块 / 源集 | `automation`；`rtsAutoCore`（纯几何、候选、判定）+ `rtsAutomation`（快照/形状读取与适配器接缝）；测试 `rtsPureTest` + `r2Test` |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-F |
| 顺序 / 前置 | 顺序 40；前置 P003（世界/交互/寻路类型）、P029（`WorldQuery`/`WorldSnapshot`）、P039（寻路世界模型与站立/碰撞规则） |
| 契约 / 索引 | C03 §2/§3/§5/§7/§9；C01 边界；`02` §7/§14；`04` §2–§4、K3/K4/K10；`index/packages.csv` P040 行；`P003-api-world-interaction.md` |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/interact/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/target/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/interact/**`、`src/test/java/com/gtnhrts/rts/automation/interact/TargetResolverContractTest.java`；修改：无；不改语言/构建/契约 |
| 后继影响 | P041（开窗目标前置）、P045（寻路执行）、P046（使用/放置/机器动作）、P048（可达性诊断）、P066、P091 |
| 完成后状态 | `TargetResolver` 能从 `WorldSnapshot` 解析目标面与候选站位；`standingSpots` 返回按 cost 升序的本地安全站位；失败有稳定 `RTS-INT-*` 与证据；不点击、不开窗、不写账本 |

## 1. 四层边界

- **做什么**：实现 `api.interact.TargetResolver`（`resolve`/`standingSpots`），并给出可诊断的 `resolveDetailed`；纯算法枚举候选站位、计算眼睛到目标面的射线/触距/可点击形状、选择目标面与兜底顺序。
- **不做什么**：不打开窗口/点击/移动/发合成输入（P041/P044/P045）；不规划整条路径（P039）；不做使用/放置/拆除/攻击/机器配置（P046）；不读库存、预留、账本；不实现容器分类表；不写语言/构建/CI；不涉及团队/服务端。
- **以什么形式**：`autocore.interact` 只放不可变 record/枚举与无状态纯函数；`automation.interact.target` 放 `TargetResolver` 实现、形状读取、类型提示接缝与策略；不持 MC live 对象跨 tick，不新增 `rtsApi` 类型。
- **做到什么程度**：对同一 `WorldSnapshot` + 策略结果确定可复现；`RTS-INT-001/002/003/007/016` 可按 §5 判定；`resolve` 与 `standingSpots` 不产生任何世界副作用；真实开窗成功仍由 P041/P045 证明，本包不以“到站”代替“打开正确窗口”。

## 2. 上下文与接缝（只读）

- 只读：C03 §2/§3/§5/§7/§9、`P003`、`P029` 世界快照、`P039` 的纯碰撞/站立规则与加载态语义；不读旧实现、不照抄旧寻路/交互代码。
- **P029**：提供不可变 `WorldSnapshot`（`BlockView` 的 loaded/passable/standable/blocksSight/canBreak/canPlace/tags、`PlayerView`、`MachineView`、`Observation`）、`WorldQuery.revision()`，以及 `WorldCollisionQuery`（真实碰撞/选择盒，绝对坐标）与 `WorldEntityQuery`（实体占据）；未加载不等于空气。**P039**：脚/头碰撞、支撑面、门/楼梯/半砖/可站立判定与加载过滤复用 P039 的纯规则，不复制第二套；P039 未落盘时以 C03 与 P029 查询为准；若 P039 未暴露可复用的只读判定出口，按 `04` §5.4 报 `NEED_SHARED_CHANGE`/`BLOCKED`，不在本包私造。
- **P033–P037 适配器**：容器/机器的 `expectedType` 必须与窗口身份 `containerType` 同源；本包只定义 `TargetTypeClassifier` 接缝，默认分类器取 `MachineView.machineId` → `BlockView.blockId`，不复制容器分类表。**P041/P045/P046**：P041 以本包结果为开窗目标来源之一并自行实时核对窗口；P045 用 `standingSpots` 作路径目标候选；P046 用 `resolveDetailed` 证据解释动作失败。P032–P039 说明未落盘时以 C02/C03 冻结面与已落盘 P029/P039 为准。

## 3. 精确写集

```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/interact/
  package-info.java Aabb.java BlockShape.java TargetReachRequest.java ReachPolicy.java
  AimRay.java ReachabilityVerdict.java TargetReachabilityPlanner.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/target/
  package-info.java TargetShapeSource.java P029TargetShapeSource.java TargetTypeClassifier.java
  DefaultTargetTypeClassifier.java TargetResolvePolicy.java DefaultTargetResolver.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/interact/
  TargetReachabilityTest.java StandingSpotPlannerTest.java TargetFaceFallbackTest.java
src/test/java/com/gtnhrts/rts/automation/interact/TargetResolverContractTest.java   # C03 冻结类名，包 com.gtnhrts.rts.automation.interact
```
- 只新增上列文件；不新增语言文件（`RTS-INT-*` 文案由 P010/P011 统一映射，证据键为稳定英文 key）；禁止改 `rtsApi/**`、P029/P039/P041–P046 文件、`build.gradle.kts`、旧源码/旧测试、其它包说明。

## 4. 契约与类型

引用不重定义：`api.world.WorldSnapshot/BlockView/PlayerView/MachineView/Observation/WorldPos/BlockPos/BlockFace/Confidence`、`api.interact.InteractionTarget/TargetResolver`、`api.nav.StandingSpot/MovementPolicy`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `Aabb` | `minX/minY/minZ/maxX/maxY/maxZ`（绝对世界坐标，与 P029 `Box` 一一转换） | 不可变；`min<=max`；只读包含/求交 |
| `BlockShape` | `WorldPos pos`、`List<Aabb> clickBoxes`、`List<Aabb> collisionBoxes`、`List<Aabb> entityBoxes` | `clickBoxes` 为可点击形状（选择盒）；空=不可点击（`016`）；`collisionBoxes`/`entityBoxes` 可为空列表（非玩家实体占据） |
| `TargetReachRequest` | `WorldPos target`、`String expectedType`、`long maxReachMm`、`BlockShape shape` | 目标方块与允许触距；`maxReachMm>0` |
| `ReachPolicy` | `maxReachMm=4500`、`eyeHeightBlocks=1.62`、`horizontalRadius=5`、`verticalRadius=2`、`maxStandingCandidates=8`、`maxFaceCandidates=6`、`edgeInsetBlocks=0.001` | 硬上限与搜索半径；实际触距取 `min(request.maxReachMm, policy.maxReachMm)` |
| `AimRay` | 眼点、点击点、射线-方块/盒求交 | 纯几何；不读世界 |
| `ReachabilityVerdict` | `String code`（空=成功）、`Map<String,String> evidence`、`List<BlockFace> triedFaces`、`StandingSpot selected`（可空）、`List<StandingSpot> candidates` | 一次解析的完整判定；失败时 `code` 为 `RTS-INT-*` |
| `TargetReachabilityPlanner` | `ReachabilityVerdict resolve(view, request, preferredFace, policy)`；`List<StandingSpot> standingSpots(view, request, policy)` | 无状态纯算法；输入不可变；`@AnyThread` |
| `TargetShapeSource` | `Optional<BlockShape> read(WorldSnapshot view, WorldPos target)` | 只读形状来源；`P029TargetShapeSource` 只包装 P029 `WorldCollisionQuery`（选择/碰撞盒）与 `WorldEntityQuery`（占据），不直接读 `Minecraft`；与快照不一致/未加载→`007`/`001` |
| `TargetTypeClassifier` | `Optional<String> expectedType(WorldSnapshot view, BlockPos target)` | 由适配器注入；`DefaultTargetTypeClassifier` 仅取 machineId/blockId |
| `DefaultTargetResolver` | `implements api.interact.TargetResolver`；`resolve`、`standingSpots`、`resolveDetailed(...)` | `@MainThread`；`resolve` 无结果时返回 empty，详情走 `resolveDetailed` |

- **统一约定**：`aimX/aimY/aimZ` 为绝对世界方块坐标（方块原点=整数坐标，中心 +0.5）；`eyeReach` 为眼到点击点的欧氏距离（单位=方块）；`cost` 无量纲；`StandingSpot.facing` 为脚到目标中心的水平主朝向；同一输入输出顺序固定。`resolve` 的 `origin` 必须等于 `view.player().feet()`，否则 `RTS-INT-007`；射线起点恒为 `view.player().eye()` + 眼高。
- **可点击形状**：点击点取“当前眼点到目标面可点击区域”的最近点并内缩 `edgeInsetBlocks`；目标面必须有可点击区域，否则该面不可用。射线在命中目标点击形状前遇到任一 `loaded && blocksSight` 其它方块→该面 `003`；遇未加载区块→无法确认视线，按 `007`/`003` fail closed。`resolve` 需验证首命中面就是所选面，避免“看着侧面却点到顶面”。

## 5. 实现规格

**输入输出/流程**：`resolve` 先校验快照（维度、`origin`、`loaded`、目标与 `BlockView` 存在、形状可用），再按面顺序尝试：`preferredFace` 优先，其余面按 `BlockFace` 枚举序（DOWN,UP,NORTH,SOUTH,WEST,EAST）取前 `maxFaceCandidates-1` 个；每面生成候选站位、校验点击点与射线，首个有合格站位的面胜出，记录 `triedFaces` 与 `face.fallback`。`standingSpots` 仅返回“本地安全且当前眼可达”的站位（≤`maxStandingCandidates`）；全局可达/路径由 P039/P045 决定，本包不报 `012`。

**候选站位**：以目标为原点遍历 `dx,dz∈[-horizontalRadius,horizontalRadius]`、`dy∈[-verticalRadius,verticalRadius]`，`feet=target+(dx,dy,dz)`；必须 `loaded`、脚/头不与目标碰撞盒及任何已加载非 passable 方块相交、有有效支撑（复用 P039 规则）、不在目标 `collisionBoxes` 内；眼=`feet+(0.5,eyeHeight,0.5)`；`eyeReach<=触距`；眼到点击点射线无遮挡。cost=`水平距离 + 0.25*|dy| + (face==preferredFace?0:0.5)`；同分按 `feet.x,feet.y,feet.z,BlockFace.ordinal` 升序。站位与 `entityBoxes`（P029 `WorldEntityQuery` 的非玩家实体 AABB）相交即剔除；不穿墙/不瞬移/不借用飞行能力。

**错误与优先级**（取首个命中）：① 维度/`origin`/快照版本/方块观察与当前不符→`RTS-INT-007`；② 目标未加载/不存在/非可交互块→`001`；③ 无可点击形状或能力不支持→`016`；④ 无任何本地安全站位→`002`；⑤ 有站位但所有可用面射线被挡或超出触距→`003`。`RTS-INT-011/012/013/017` 归控制/寻路/取消，不在本包产生。错误只以 `code`+`evidence`（键如 `target.pos` 相对化、`face`、`stand.count`、`ray.blocked`、`reach.mm`）表达，不放玩家坐标/聊天/密钥。

**线程/幂等/边界**：纯算法 `@AnyThread`，只读入参；`DefaultTargetResolver` 全部 `@MainThread`，不建线程、不阻塞、不用墙钟/随机；一次调用只读一个 `WorldSnapshot` 与一次形状读取，跨 tick 不缓存结论；同输入重复调用逐字段相同；任何失败不修改快照、不点击、不开窗、不写预留/账本；异常在调用边界转 `RTS-INT-016`/`007` 证据，不把异常文本给 UI。

## 6. 边界条件表（10 条）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 目标未加载/区块未加载/方块不存在 | `resolve` 为空；`resolveDetailed` 报 `001`；不把未加载当空气 | `TargetReachabilityTest` |
| 2 | 方块无可点击形状/不支持交互 | `016`；不选面、不产站位 | `TargetReachabilityTest` |
| 3 | 眼到目标面被实体方块挡住 | 该面 `003`；若其它面可达则兜底成功并记 `face.fallback` | `TargetReachabilityTest`、`TargetResolverContractTest` |
| 4 | 目标 6 面只有一个面可点且 preferredFace 不可用 | 按枚举序尝试剩余面，成功返回该面；超过 `maxFaceCandidates` 停止 | `TargetFaceFallbackTest` |
| 5 | 目标在触距外/站在远处 | 无合格站位→`002`；有站位但眼距超触距→`003`；不规划挖/搭/飞 | `TargetReachabilityTest` |
| 6 | 目标四周被墙/实体占据、无支撑面 | `002`；给 `stand.count=0` 证据；不穿墙 | `StandingSpotPlannerTest` |
| 7 | 目标脚下/头顶被挡、脚或头与目标碰撞盒重叠 | 该候选剔除；若全部剔除→`002` | `StandingSpotPlannerTest` |
| 8 | 同一快照多次 `resolve`/`standingSpots` | 结果逐字段相同；站位/cost 排序稳定；不修改入参 | `TargetReachabilityTest` |
| 9 | `origin` 与 `view.player().feet()` 不一致、维度不符、快照修订过期 | `007`；不解析面、不出站位 | `TargetResolverContractTest` |
| 10 | 容器类目标的 `expectedType` 分类器缺失/与适配器 `containerType` 不同源 | `resolve` 不猜容器类型：用注入分类器；缺分类器时仅机器/块目标可解析，容器目标交 P041 由适配器解析（不在此伪造身份） | `TargetResolverContractTest` |

## 7. 施工步骤

1. 读 C03、P003、P029 落盘说明与 P039；确认 P039 暴露的站立/碰撞规则出口与 `StandingSpot` 单位约定；缺出口→`BLOCKED`/`NEED_SHARED_CHANGE`。
2. 写 `autocore.interact`：`Aabb`/`BlockShape`/`TargetReachRequest`/`ReachPolicy` → `AimRay` → `TargetReachabilityPlanner`；先固定面顺序、点击点、cost 与并列排序。
3. 写 `automation.interact.target`：`TargetShapeSource`/`P029TargetShapeSource`（经 P029 `WorldCollisionQuery`/`WorldEntityQuery` 取只读选择/碰撞/实体盒，核对 `WorldQuery.revision()`）、分类器、`DefaultTargetResolver`（`resolve`/`resolveDetailed`/`standingSpots`）；不点击/不开窗。
4. 写 3 个纯测试 + `TargetResolverContractTest`（用 fake `TargetShapeSource`/分类器与手工 `WorldSnapshot`，不启动客户端）；覆盖 §6 全表与确定性。
5. 运行 §8 命令；记录输出后提 PR；不改写集外文件。

## 8. 验证命令（可复制）

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。

```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.interact.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.interact.TargetResolverContractTest" --console=plain
Select-String -Path (Get-ChildItem src\rtsAutoCore\java\com\gtnhrts\rts\autocore\interact -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)"
```
期望：前三条 `BUILD SUCCESSFUL`，纯测试与合同测试 0 failed；最后一条无匹配；`rtsAutoCore` 无 MC/旧代码 import。**实机：未做**（本包只解析几何/可达；真实开窗由 P041 按 `04 K10` 验证）。

## 9. GitHub 交付

- 分支 `pkg/P040-standing-target`（从含 P039 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-interact): add standing spots, aim ray and target resolution`、`test(r2-interact): cover reachability and face fallback`；不合并、不 force push。
- PR 标题 `[P040] 站位、射线、交互可达性与目标解析`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集、面顺序/点击点/cost/错误优先级、与 P039/P041/P045/P046 的接缝、测试输出、未实机、偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不改 `rtsApi`、P029/P039/P041–P046、构建/CI/旧代码；不点击/不开窗/不移动/不读库存与账本；不建线程/缓存/静态可变；不复制 P039 碰撞规则与容器分类表；不新增 `RTS-*` 码；不写团队/服务端；不伪造 `012/013` 或“到站成功”。**回执**（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做；偏离/未解决（含 P039 站立规则出口缺失或容器 `expectedType` 同源问题）；给后继：P041/P046 用 `resolveDetailed` 取证据，P045 用 `standingSpots`，真实开窗由 P041 核对。
