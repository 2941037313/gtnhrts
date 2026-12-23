# P039 · 寻路世界模型与 A*

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P039 · 寻路世界模型与 A* |
| 模块 / 源集 | `automation` / `rtsAutoCore`（纯 3D A*）+ `rtsAutomation`（MC 世界/碰撞模型）；不改 `main`/构建/API |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-F |
| 前置 | P003（`WorldSnapshot`/`BlockView`/`Path`/`StandingSpot`/`MovementPolicy`/`MoveKind`）、P029（不可变世界快照/加载态）；P012（`Clock`/`Budget` 仅用于 maxMillis）；契约 C03 §2/§5/§6/§7/§9 |
| 后继影响 | P040（站位/射线/目标解析，复用世界模型与可达性）、P045（沿路径执行/卡住/让出）、P049（恢复重算）、P097（布线 A* 参考） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/nav/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/nav/world/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/nav/**`、`src/test/java/com/gtnhrts/rts/automation/nav/world/**`（§3） |
| 完成后状态 | 由不可变世界模型做 3D A*；真实碰撞/门/楼梯/半砖/加载边界/无挖搭/无作弊飞行有测试；`NavigationPlannerTest` 通过；`NavigationService` 执行句柄仍归 P045；真实方块几何按 §8 实机复核 |

## 1. 四层边界

- **做什么**：把 P029 的 `WorldSnapshot` + 真实碰撞箱编译成不可变 `NavWorld`；在 `autocore.nav` 做只读 3D A*、碰撞/支撑/头部净空、门/楼梯/半砖/梯/水/下落/跳跃与（仅当真实可飞且策略允许）飞行；生成 `Path`（含 `StandingSpot` 基础可达性）与确定性诊断；向 P040/P045 提供模型与可达性查询。
- **不做什么**：不打开/点击窗口、不移动玩家、不接管输入（P041/P044/P045）；不挖/不放/不搭桥/不垫脚/不破坏任何方块，不跨缺口跑酷；不在 `canFly=false` 或策略不允许时规划飞行；不解析目标面/点击形状/候选兜底（P040，基于本包模型）；不实现 `NavigationService.start/tick/cancel`（P045）；不读旧代码/不建服务端通道。
- **以什么形式**：纯 `autocore.nav` 的不可变 `NavWorld`/`NavBlock`/`NavAabb`、碰撞与移动生成器、可采纳启发式、`NavPlanner.plan(NavWorld, NavigationRequest)`；MC `automation.nav.world` 的 `NavShapeSource` 实现、`NavWorldFactory` 与 `NavPlanningFacade`；A* 过程零世界访问、零 MC 类型；同一输入/策略输出同一 `Path`。
- **做到什么程度**：`rtsPureTest` 的 `NavigationPlannerTest`/`NavWorldModelTest`/`NavReachTest` 与 `r2Test` 的 `NavWorldFactoryTest`/`NavShapeSourceTest` 全绿；C03 #3/#13/#14/#15/#16 的规划侧逐条有测试；真实方块碰撞（楼梯/半砖/门/梯/水）与实机路径行走由 §8 实机复核，无头只覆盖固定碰撞箱向量，不冒充实机。

## 2. 上下文与接缝（只读）

- `02` §7/§14；`04` §1–§4（K4/K8/K10，单输入所有者）；`09` ADR-06/07/19；`C03` §2/§5/§6/§7/§9（`WorldSnapshot`、`NavigationRequest`、`Path`、`PathNode`、`StandingSpot`、`MovementPolicy`、`MoveKind`、`RTS-INT-002/003/007/012/013/016`）；`index/packages.csv` P039 行；P003/P012/P029 公开面；不读旧代码/研究。

| 接缝 | 本包提供 | 对方职责 |
|---|---|---|
| P029 | `NavWorldFactory` 以 `WorldSnapshot` 的 `revision`/`dimension`/加载态构建模型 | 提供不可变方块/加载/视线/机器视图；未加载不是空气 |
| P040 | `NavWorld`、`NavCollision`、`NavReach` 可达站位/基础射线/触距 API | 目标面解析、点击形状、精细视线、`TargetResolver.standingSpots` 与候选兜底；不重定义 `Path` 类型 |
| P045 | `NavPlanner`/`NavPlanningFacade` 产出 `Path`；`worldRevision`/`generation` 随请求 | 实现 `NavigationService`/`NavigationHandle`，沿路径移动、卡住/偏差/让出、`RTS-INT-013`、迟到丢弃 |
| P044/P019 | 无（不碰输入/控制） | 合成输入仅 `InputBridge`；执行前核对 `PlayerControl.canAutoRun()` |
| P049 | 模型/路径过期时提供 `RTS-INT-007` 重算依据 | 恢复后按最新快照重算；不重放旧路径 |

## 3. 精确写集

```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/nav/
  package-info.java NavCodes.java NavAabb.java NavBlock.java NavShapeSource.java NavWorld.java NavWorldBuilder.java
  NavMove.java NavCollision.java NavMoveGenerator.java NavReach.java NavHeuristic.java NavPlanner.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/nav/world/
  package-info.java MinecraftNavShapeSource.java NavWorldFactory.java NavPlanningFacade.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/nav/
  NavigationPlannerTest.java NavWorldModelTest.java NavReachTest.java
src/test/java/com/gtnhrts/rts/automation/nav/world/
  NavWorldFactoryTest.java NavShapeSourceTest.java
```

- 共 13 纯生产 + 4 MC 生产 + 5 测试，全部新增；`NavigationPlannerTest` 用 C03 §10 冻结名；`MinecraftNavShapeSource` 是本包唯一可触碰 MC/Forge 方块碰撞 API 的类；纯 `autocore.nav` 不得 import MC/Forge/旧代码。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P003/P012/P029/P040/P045 文件、旧源码/旧测试、资源、`VERSION`、CI、其它包说明；若 P029 快照缺少加载/视线/方块身份，或 `Path`/`StandingSpot` 签名与 C03 不符→回执 `BLOCKED(P039, P029/C03)`，不扩展 API、不直接读 `Minecraft` 世界绕过快照。

## 4. 契约与类型（包内；不新增 API）

- 直接使用 C03 冻结类型：`WorldSnapshot`、`BlockView`、`PlayerView`、`PlayerView.canFly`、`WorldPos`、`BlockPos`、`BlockFace`、`NavigationRequest`、`Path`、`PathNode`、`StandingSpot`、`MovementPolicy`、`MoveKind`、`InteractionTarget`、`Observation`、`Confidence`。`MovementPolicy.standard()` 的 `20000/250/3/40/1.5/true` 不另设魔数。
- `NavAabb(double minX,double minY,double minZ,double maxX,double maxY,double maxZ)`（世界或方块局部坐标，闭区间；`max>min`）；`NavBlock(BlockPos pos, boolean loaded, List<NavAabb> collision, boolean door, boolean openableDoor, boolean ladder, boolean water, boolean lava, boolean blocksSight, String blockId)`；`NavShapeSource { NavBlock shapeOf(BlockView view, long tick); }`（纯端口，MC 用真实碰撞箱实现，测试用 fake）。
- `NavWorld(long worldRevision, int dimension, List<NavBlock> blocks)`：不可变只读；`Optional<NavBlock> blockAt(BlockPos)`；未在快照/未加载→无通行性（不是空气）；`NavWorldBuilder.build(WorldSnapshot, NavShapeSource)` 校验 `dimension`/`revision` 与 `loaded`，非法→`RTS-INT-007`/`RTS-NAV-003`。
- `NavMove(BlockPos from, BlockPos to, MoveKind kind, int ticks, double cost)`；`NavCollision`：玩家 AABB 宽 0.6/高 1.8、眼高 1.62；`NavReach`：`List<StandingSpot> candidates(NavWorld, InteractionTarget, MovementPolicy)`、`boolean reachable(...)`；`NavHeuristic`；`NavPlanner { Path plan(NavWorld, NavigationRequest); }`。
- `NavCodes`：C03 公开码 `RTS-INT-002`（无站位/目标不可达）、`003`（目标面被挡）、`007`（快照/模型过期）、`012`（无路/需飞行但无能力）、`013`（执行卡住，P045）、`016`（策略不支持该移动）、`017`（取消，P045）；内部证据码 `RTS-NAV-001`（预算耗尽/未算完）、`RTS-NAV-002`（加载边界/目标在未加载区）、`RTS-NAV-003`（模型/revision 不一致）。`RTS-NAV-001` 不得写成 `RTS-INT-012`；P045 显示“仍在计算/重试”。

## 5. 实现规格（输入输出/状态/算法/错误/线程）

1. **输入/输出**：输入 `NavWorld`（由快照+真实碰撞构建，`worldRevision` 固定）、`NavigationRequest`（`requestId`、`generation`、`snapshot`、`start`、`target`、`policy`）；输出 `Path`：`PLANNED` + 节点（起点到站位，含每步 `MoveKind`/`ticks`/`cost`）+ `StandingSpot`；不可达/被挡/预算耗尽→`FAILED` + `diagnosticCode`，不返回半截路径当成功；`pathId` 由 `requestId`+`generation` 稳定派生，不依赖时间/随机。
2. **世界模型**：只编译快照内方块；`loaded=false`/缺失→不可通行、不可支撑、不参与视线与寻路（不是空气）；碰撞箱取真实方块形状（楼梯/半砖/门/梯/水/岩浆/栅栏等）；模型与 `worldRevision`/`dimension` 绑定；A* 期间不读世界/不建方块；`start` 与 `target` 必须同维度；模型或快照过期→`RTS-INT-007`/`RTS-NAV-003`，重读后重算。
3. **移动规则**：4 邻域 + 竖直；`WALK` 同层/≤0.6 台阶（半砖/楼梯按碰撞箱自动）；`JUMP` 台阶 >0.6 且 ≤1.0，需起跳点头部净空与落点 2 格净空；`FALL` 仅向下 1..3 格且逐格检查、落点有支撑（>3 格不下落）；`DOOR` 仅可开启木门、门两侧可站且策略允许（已开→`WALK`；铁门/锁住/不可开→不可通行）；`LADDER` 梯/藤上下；`SWIM` 仅水且策略允许（岩浆不可通行）；`FLY` 仅当 `PlayerView.canFly()==true` 且 `policy.allowedMoves` 含 `FLY`，只走无碰撞空间；**永不含 DIG/PLACE/BRIDGE**，不做缺口跳/跑酷；不做合成输入。
4. **A* 算法**：节点=feet 格；g=累计成本（WALK 1、JUMP 1.5、FALL 0.5、DOOR 1、LADDER 1、SWIM 2、FLY 1，tick 取整），h=到最近候选站位格的 3D 曼哈顿距离 × 0.5（可采纳）；按 f 小优先，f 相同按 h 小、坐标 `(x,y,z)` 字典序、`MoveKind` 序号、入队序稳定破平；关闭集按格；扩展前复核落脚/净空/加载；`maxNodes` 与 `maxMillis`（注入 `Clock`/`Budget`）任一耗尽→停搜，返回 `FAILED` + `RTS-NAV-001`（未算完，可重试），不得报无路；穷尽可达空间才 `RTS-INT-012`。
5. **站位与可达**：候选站位须：已加载；脚/头无碰撞；脚下 0.1 内有支撑；不在目标碰撞箱内；目标面距眼 ≤ `maxReachMm` 且（策略要求时）眼到目标面基础射线未被 `blocksSight` 方块遮挡；`StandingSpot` 的 `facing` 朝目标、`aimX/Y/Z` 为目标面中心、`eyeReach` 为实际 m、`cost` 为路径成本；无候选→`RTS-INT-002`；有候选但全被挡→`RTS-INT-003`；候选存在但走不到→`RTS-INT-012`；`start` 不可站由起点格自身承载，不瞬移。
6. **无飞行/无挖搭**：`canFly=false` 时绝不生成 `FLY` 边；只有飞行能到的目标→`RTS-INT-012`（无能力/无路），不“作弊飞”；`canFly=true` 但策略不含 `FLY`→`RTS-INT-016`（策略不支持），不生成飞边；任何情况下不挖/不放/不搭/不垫脚/不桥接、不穿墙、不穿未加载区；无路即如实报。
7. **错误/诊断**：`RTS-INT-002` 无安全站位；`003` 目标面被挡/超触距；`007` 快照/模型过期或维度不符；`012` 无路/仅飞行可到但无能力；`016` 所需移动被策略禁用；`RTS-NAV-001` 预算耗尽（可重试）；`RTS-NAV-002` 未加载边界（公开失败仍为 `002` 或 `012`，证据保留）；`RTS-NAV-003` 模型非法/revision 不一致（公开为 `007`）。诊断只带码/短原因，不带玩家精确坐标/聊天。
8. **线程**：`NavWorldFactory`/`MinecraftNavShapeSource`/`NavPlanningFacade` 构建模型 `@MainThread`（读快照/真实方块碰撞）；`NavPlanner.plan` 只读不可变 `NavWorld`，可 `@AnyThread`（后台规划），不触碰 MC/世界/玩家；不建线程；预算用 `Clock` 单调计时与 `Budget`，不用墙钟；`Path`/`NavWorld`/`StandingSpot` 不可变；迟到结果由 P045 按 `generation/worldRevision/requestId` 丢弃。

## 6. 边界表（11 条，逐条测试）

| # | 场景 | 必须行为（码） | 测试 |
|---:|---|---|---|
| 1 | 半砖/楼梯/整格台阶 | 按真实碰撞箱：0.5 台阶 WALK、>0.6 且 ≤1.0 JUMP；不按方块 ID 猜 | `NavigationPlannerTest`、`NavShapeSourceTest` |
| 2 | 2 格高墙无缺口 | 不挖/不搭/不垫脚/不桥接；无路→`012`；不返回假路径 | `NavigationPlannerTest` |
| 3 | 1 格台阶有/无起跳净空 | 有净空→`JUMP`；头部无 2 格净空→不可走；无替代→`012` | `NavigationPlannerTest` |
| 4 | 关闭木门/铁门/已开门 | 木门可开→`DOOR`（策略允许时）；铁门/锁住→不可通行；已开→`WALK`；禁 `DOOR` 则绕行或 `012` | `NavigationPlannerTest`、`NavShapeSourceTest` |
| 5 | 起点/目标/中间区块未加载 | 未加载不是空气；不可穿越、不可站立；目标在未加载区→`002`/`012` + `RTS-NAV-002`，不猜 | `NavWorldModelTest`、`NavWorldFactoryTest` |
| 6 | 目标旁边无安全站位/站位被占/在目标内 | 不穿墙/不瞬移/不贴脸；无候选→`002`；全被挡→`003` | `NavReachTest`、`NavigationPlannerTest` |
| 7 | 无飞行能力但有缺口/高台只能飞 | 不生成 `FLY`；`012`；不得把“走到边缘”当可达 | `NavigationPlannerTest` |
| 8 | `canFly=true` 且策略含/不含 `FLY` | 含→可飞路径；不含→`016` 且不飞；飞行仍需避开真实碰撞 | `NavigationPlannerTest` |
| 9 | 预算 `maxNodes`/`maxMillis` 耗尽 | `FAILED`+`RTS-NAV-001`（未算完可重试）；不报 `012`；无半截 `PLANNED` | `NavigationPlannerTest` |
| 10 | 同一模型/请求重复规划、邻居顺序改变 | 节点序列/成本/`pathId` 完全一致；无随机/哈希序；`maxNodes` 边界稳定 | `NavigationPlannerTest` |
| 11 | 快照/模型 revision 过期或维度不符；执行中卡住（P045） | 规划侧 `007`/`RTS-NAV-003` 不续用旧路径；执行侧 `013` 由 P045 处理并交回控制 | `NavWorldModelTest`、`NavReachTest` |

## 7. 施工步骤

1. 从最新 `rewrite-v2` 拉 `pkg/P039-pathfinding`；核对 C03、P029 快照与 P012 `Clock`/`Budget` 落盘面；缺加载/方块身份或 `Path` 字段→`BLOCKED`。
2. 写纯几何/模型：`NavAabb`、`NavBlock`、`NavShapeSource`、`NavWorld`、`NavWorldBuilder`；补 `NavWorldModelTest`（加载、碰撞、模型校验）。
3. 写移动/碰撞/可达：`NavCollision`、`NavMove`、`NavMoveGenerator`、`NavReach`、`NavHeuristic`；补 `NavReachTest`（站位/射线/触距/门/缺口）。
4. 写 `NavPlanner`：A*、预算、稳定破平、诊断码、`Path` 组装；补 `NavigationPlannerTest` 逐条覆盖 §6；确认无 `DIG/PLACE/BRIDGE`。
5. 写 MC 层：`MinecraftNavShapeSource`（真实碰撞箱/门/梯/水/半砖/楼梯，缺失/未知显式）、`NavWorldFactory`、`NavPlanningFacade`；`NavShapeSourceTest`/`NavWorldFactoryTest` 用 fake 碰撞箱与固定快照；核对纯包无 MC import。
6. 跑 §8；真实方块几何/实机路径未测则 PR 写“未实机”与步骤；提交 PR。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。

```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.nav.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.nav.world.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsAutoCore\java\com\gtnhrts\rts\autocore\nav -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|com\.gtnhrts\.(?!rts)|System\.out|Thread\.sleep"
```

- 验收线：前三 `BUILD SUCCESSFUL`；`NavigationPlannerTest` 等全通过、失败 0；纯包静态检查无 MC/旧代码/`System.out`/睡眠；`rtsPureTest` classpath 无 MC。`NavigationService.start/tick/cancel` 不属本包，由 P045 的 `PathExecutionContractTest` 覆盖。
- 真实实机（未做，PR 必填步骤）：GTNH 实例 + 真实存档；门（木/铁/开/关）、楼梯、半砖、梯、水、未加载边界、2 格墙、1 格台阶；记录输入快照、`Path` 节点/成本/码、实际行走与打开目标窗口结果、截图/日志。无实机证据不得写“实机通过”。

## 9. GitHub 交付

- 分支 `pkg/P039-pathfinding`；提交 `feat(r2-nav): add immutable nav world and deterministic 3D A*`、`test(r2-nav): cover collision, doors, slabs, loaded bounds and no-dig rules`；PR 标题 `[P039] 寻路世界模型与 A*`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集文件数；移动集/碰撞/站位/预算/诊断码；与 P029/P040/P045 的接缝；测试输出；实机“未实机”及步骤；偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不改 C03/API/构建/CI/旧代码/P029/P040/P045；A* 期间不读世界；不挖/不放/不搭/不垫脚/不桥接/不跑酷；`canFly=false` 或策略禁 `FLY` 时绝不飞；不把未加载当空气/可通行；预算耗尽不报无路；不返回半截路径；不另造 `Path`/`StandingSpot`/错误码别名；不引入依赖/线程/墙钟。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件（13+4+5）；命令与通过/失败数；实机“未做（真实方块碰撞/行走；步骤见 §8）”；偏离；未解决；给后继：P040 复用 `NavWorld`/`NavReach` 做目标面与候选；P045 以 `NavPlanner.plan` 实现 `NavigationService`，将 `RTS-NAV-001` 视为未算完；`Path` 只读、过期即弃。
