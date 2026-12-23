# P045 · 寻路执行与移动控制

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P045 · 寻路执行（沿路径行走/跳/下落、卡住检测、局部改道、让出；无飞行） |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；规划仍归 P039 `rtsAutoCore`；本包不新增 `rtsAutoCore`/API 类型） |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-I |
| 顺序 / 前置包 | 45 / P039（A*、`NavigationService.plan`、`Path`/`PathNode`）、P040（站位/射线/可达性）、P044（`SyntheticInputPort` 合成键鼠） |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/nav/exec/**`、`src/test/java/com/gtnhrts/rts/automation/nav/PathExecutionContractTest.java`、`src/test/java/com/gtnhrts/rts/automation/nav/exec/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.nav.exec.lang` |
| 完成后状态 | 沿 P039 路径逐 tick 走/跳/落/爬梯/游泳；卡住/偏离检测与有限局部改道；玩家/UI/IME/暂停/急停即时释放并让出；`AT_STANDING` 只表示“可尝试开窗”，开窗成功由 P046/P041 判定 |
| 引用不重定义 | `api.nav.NavigationService`/`NavigationHandle`/`NavigationRequest`/`Path`/`PathNode`/`StandingSpot`/`MovementPolicy`/`MoveKind`/`NavigationStatus`/`PlayerControl`/`InputOwner`/`SyntheticInputPort`；`api.world.WorldQuery`；不定义新路径/移动/输入类型，不新增 `NavigationService` 第二实现 |

## 1. 四层边界

- **做什么**：实现路径的 MC 执行端：把 `PathNode` 序列映射为移动键与视角增量，经 P044 `SyntheticInputPort` 下发；每 tick 核对 `PlayerControl`、租约、`InputOwner==WORLD`、`worldRevision`；用 `MovementPolicy.stuckTicks/maxDeviation/maxRecalculations` 检测卡住/偏离并调用 P039 重算局部路径；到点后经 P029/P040 核对站位与眼到目标面视线/触距；维护 `NavigationStatus` 与取消/让出。
- **不做什么**：不做 A*/碰撞/门/楼梯/半砖模型（P039）；不做目标解析/站位候选/射线判定（P040）；不开关窗口、不点击、不交互方块、不挖/搭/垫脚/搭桥、不瞬移/不加速/不飞行；不发送鼠标左右键（“移动不产生窗口点击”）；不直接改 `PlayerControl` 或任务状态；不持久化路径/进度。
- **以什么形式**：`PathHandle implements NavigationHandle`；`PathExecutionService.start(NavigationRequest, Path)` 为 P039 `NavigationService.start` 的执行委托端；`currentPath()` 每次返回新的不可变 `Path` 快照（`status`/`diagnosticCode` 更新，节点与 generation 不变）；错误只用 C03 `RTS-INT-xxx` + `MessageKey`/诊断，不新增 API 类型。
- **做到什么程度**：`PathExecutionContractTest` 等覆盖 C03 §5/§9 的 #4/#13/#14/#15/#16/#18 本包部分；`r2Test` 可无头跑；真实行走/跳跃/门/梯/半砖/卡住/让出由实机手册验证，本包**未实机**。

## 2. 上下文（只读）

- `02 §7/§10/§14`、`04 §1–§5`、`09 ADR-06/07/12/17/19`、`08 §4.4`（旧 `PathExecutor` 缺口作反例）；`C03 §5/§6/§7/§8/§9`（寻路、到站语义、`RTS-INT-003/007/011/012/013/014/016/017`）、`C01 §3/§4`（控制/租约/让出/恢复）、`C07 §4 U3`（输入 owner）；`index/packages.csv` P045 行。
- 只读 P039（`plan` 与路径结构、`automation.nav` 委托入口）、P040（`TargetResolver`/`StandingSpot`）、P044（`SyntheticInputPort.send/releaseAll` 与 `InputBridgeService`）；不读旧 `PathExecutor`/`NavigationEngine` 实现照抄，不引入旧全局路径/静态键位。

## 3. 精确写集（新增；其它路径一律禁止）

```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/nav/exec/
  PathExecutionService.java PathExecutor.java PathHandle.java PathExecutionConfig.java
  PathExecutionDiagnostics.java PathSnapshotFactory.java
  MovementGuard.java ProgressTracker.java StuckDetector.java DeviationMonitor.java
  RerouteController.java StandingVerifier.java MoveController.java MoveInputPlanner.java
  WalkDriver.java JumpDriver.java FallDriver.java LadderDriver.java DoorDriver.java SwimDriver.java
src/test/java/com/gtnhrts/rts/automation/nav/
  PathExecutionContractTest.java
src/test/java/com/gtnhrts/rts/automation/nav/exec/
  PathExecutorMovementTest.java StuckAndRerouteTest.java PathYieldAndGuardTest.java
  StandingVerificationTest.java PathStaleAndCancelTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.nav.exec.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.nav.exec.lang
```

- 语言键：`rts.automation.nav.exec.noPath`、`stuck`、`yielded`、`cancelled`、`unsupportedFlight`、`standingUnverified`、`stale`；双语言同键、UTF-8 无 BOM；不改 P039/P040 语言/文件。
- 禁止：修改 `build.gradle.kts`/CI/旧源码/旧测试/P039/P040/P044 写集/`PathExecutionContractTest` 之外的 `automation/nav` 文件；不 `import` `rtsUi`/`main`/旧代码；不新增 `NavigationService` 实现或 API 类型；不在 `automation.nav.exec` 外放实现类。

## 4. 契约与类型

- 只引用冻结类型：`NavigationRequest(requestId,generation,snapshot,start,target,policy)`、`Path(pathId,generation,worldRevision,status,nodes,standingSpot,target,observation,diagnosticCode)`、`PathNode(pos,move,ticks,cost)`、`MoveKind`、`StandingSpot`、`MovementPolicy`（`standard()`：20000/250/3/40/1.5/true）、`NavigationStatus{PLANNED,MOVING,AT_STANDING,FAILED,YIELDED,CANCELLED}`、`NavigationHandle`、`NavigationService`、`PlayerControl`、`InputOwner`、`SyntheticInputPort`；`WorldQuery`（P029）；`TargetResolver`（P040）。
- **与 P039 接缝**：`PathExecutionService.start(request, path)` 返回 `PathHandle`；P039 的 `NavigationService.start` 必须委托到该服务（经 `RtsServices`/构造注入），本包不注册第二个 `NavigationService`；P046 只经 `NavigationService.start` + `NavigationHandle.tick/cancel/currentPath` 使用。重算调用 P039 `NavigationService.plan` 生成新 `Path`，不复制 A* 逻辑。若 P039 未留委托点 → `BLOCKED(NEED_SHARED_CHANGE, P039)`，不由本包私加 `NavigationService`。
- 本包仅新增实现类型：`PathExecutionConfig`（`nodeReachRadius=0.35`、`nodeTickFactor=2`、`maxExecutionTicks` 推导式、`lookStepDeg`、`maxEventsPerTick=4` 等，集中常量）、`MovementGuard`、`ProgressTracker`、`StuckDetector`、`DeviationMonitor`、`RerouteController`、`StandingVerifier`、各 `*Driver`；`PathSnapshotFactory` 生成带新 `status`/`diagnosticCode` 的 `Path` 副本。

## 5. 实现规格（状态、输入输出、错误、线程、幂等）

- **状态机**：`PLANNED → MOVING → AT_STANDING`；任意非终态可 `→ FAILED / YIELDED / CANCELLED`；终态不可迁出，后续 `tick` 为 no-op。`currentPath()` 只读返回最近快照；`nodes`、`generation`、`worldRevision` 不改写；`status` 与 `diagnosticCode` 反映当前结果；入站 `Path` 为空/节点为空 → `FAILED`（`RTS-INT-012`）。
- **start**：核对 `request.requestId` 唯一、`path.generation == request.generation`、`path.worldRevision == 当前 WorldQuery.revision()`、`path.target` 与请求一致；含 `MoveKind.FLY` 节点 → 直接 `FAILED`（`RTS-INT-016`，**无飞行**）；不合法/过期 → `FAILED`（`RTS-INT-007`/`012`），不发输入。同 `requestId` 已存在活动 handle 时返回原 handle（幂等）；不同 path 复用同 id → 拒绝 `RTS-INT-018`。
- **每 tick 顺序**：终态返回 → `MovementGuard`（主线程；`control.canAutoRun()`；`lease!=null`；`lease.worldRevision==WorldQuery.revision()`；`owner==WORLD`；未取消）失败即 `releaseAll` 并置 `YIELDED`（`RTS-INT-011`；owner/租约冲突 `RTS-INT-014`；取消 `017`）→ 读最新快照核对 `worldRevision`/目标仍存在（变化 → `RTS-INT-007` 后局部重算；目标消失 `001`/`002`）→ 进度/卡住/偏离检测 → 未到点则经 P044 发本 tick 的键/视角增量（只发 `KEY`/`MOUSE_MOVE`，不按鼠标键、不滚动、不输入文字）→ 到点执行 `StandingVerifier`：脚/头碰撞安全、站立面有效、不在目标碰撞内、眼到目标面视线与触距有效（P029 快照 + P040 `StandingSpot`）；通过才置 `AT_STANDING` 并 `releaseAll`。
- **移动映射**：`WALK` 前进+朝向下一节点；`JUMP` 在节点起点按一次跳键并前进；`FALL` 朝下一节点走出边缘；`LADDER` 上/前进；`SWIM` 前进/上浮；`DOOR` 仅穿行**已开启**的门/门洞，不合成右键开门（关闭的门视为不可通行，重算；开门由 P046 use 处理）；不冲刺/不潜行/不丢物。每 tick 只保留当前节点需要的键，多余键释放；视角只朝路径下一节点/瞄准点，限幅且不抢玩家视角。
- **卡住与改道**：节点未在 `node.ticks * nodeTickFactor + policy.stuckTicks` 内到达，或输入已发但 `feet` 位移小于阈值、或偏离节点中心/路径超过 `maxDeviation`，判定卡住/偏离：立刻停止输入，用最新快照重算局部路径（`RerouteController`，次数计入 `policy.maxRecalculations`）；重算成功从当前位置继续且保持 `pathId`/`generation`；重算失败或次数耗尽 → `FAILED`（`RTS-INT-013`；无路 `RTS-INT-012`），停止输入并交回上层；不无限重试、不瞬移、不挖/搭。
- **预算与超时**：执行 tick 预算由路径 `node.ticks` 总和 × `nodeTickFactor` + `stuckTicks` × `(maxRecalculations+1)` 推导，集中在 `PathExecutionConfig`；超预算 → `FAILED`（`RTS-INT-013`）。不使用墙钟做正确性判断、不 sleep、不建线程；重算只调用 P039 有界 `plan`（遵守 `maxNodes/maxMillis`），主线程内完成，超预算按失败处理，不阻塞主线程。
- **让出/取消/恢复**：玩家真实输入、开 UI/背包/NEI、IME 组合、`P` 暂停、`Shift+P` 急停、切维/退出 → 下一 tick 守卫失败或 owner 变化，先 `releaseAll` 再置 `YIELDED`（`RTS-INT-011`）；本包不调用 `requestPlayerOwnership`/`requestResume`/`requestAutoAfterPlayer`、不关玩家窗口。`cancel()` 幂等：未终态 → `CANCELLED`（`RTS-INT-017`）+ `releaseAll`；终态 no-op。`YIELDED`/`CANCELLED`/`FAILED` 后不复活旧 handle；恢复必须由上层重核现场后重新 `plan`/`start`，迟到重算结果按 `requestId`/`generation`/`worldRevision` 丢弃。
- **幂等与诊断**：重复 `tick`/`cancel` 无副作用；同 tick 最多一次移动输入批；不重放已发输入；`RTS-INT` 码与 `MessageKey` 稳定，字段仅 `requestId/generation/worldRevision/nodeIndex/tick/reason`，不打精确玩家坐标/聊天/按键内容；到站只置 `AT_STANDING`，**不**报“开窗成功”。

## 6. 边界表（11 条；每条至少 1 个无头测试）

| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 路径含 `FLY` 或只有飞行可达 | `FAILED` `RTS-INT-016`；不调用飞行/作弊；重规划由上层决定 | `PathExecutionContractTest` |
| 2 | 移动中玩家手动输入/开 UI/IME/暂停/急停 | 当 tick `releaseAll`；`YIELDED` `RTS-INT-011`/`014`；不抢回、不自动续走、不关窗 | `PathYieldAndGuardTest` |
| 3 | 租约失效/`worldRevision` 变化/`owner!=WORLD` | 不发输入；`YIELDED` `RTS-INT-014`；旧路径不续用 | `PathYieldAndGuardTest` |
| 4 | 输入已发但 `stuckTicks` 内无位移/未达节点 | 停输入、局部重算；重算次数内继续；耗尽或失败 → `FAILED` `RTS-INT-013` | `StuckAndRerouteTest` |
| 5 | 偏离路径超过 `maxDeviation` | 立即停、从当前位置重算；超次数 → `RTS-INT-013`；不穿墙/不瞬移 | `StuckAndRerouteTest` |
| 6 | 路径中目标被替换/移除、方块变化 | `RTS-INT-007` 后重算；目标消失 `001`/`002`；不按旧快照行动 | `PathStaleAndCancelTest` |
| 7 | 关闭的门/半砖/楼梯/梯子/未加载区块 | 不合成右键、不挖/搭；不可通行则重算；无路 `RTS-INT-012`/`013` | `PathExecutorMovementTest` |
| 8 | 走完节点但站位无支撑/头碰撞/视线被挡/超触距 | 不置 `AT_STANDING`；`RTS-INT-003`/`002` 候选重算或失败 | `StandingVerificationTest` |
| 9 | `AT_STANDING` 但未打开目标窗口/打开错窗 | 本包不算成功；由 P046/P041 报 `RTS-INT-005` 并换站位/重规划 | `PathExecutionContractTest` |
| 10 | `cancel()` 重复/终态后 `tick`/迟到重算结果 | `CANCELLED` `RTS-INT-017` 幂等；无输入残留；迟到结果按代次丢弃 | `PathStaleAndCancelTest` |
| 11 | 执行 tick 预算/重算次数耗尽 | `FAILED` `RTS-INT-013`；释放全部输入；不无限重试、不切任务 | `StuckAndRerouteTest` |

## 7. 施工步骤

1. 先落 `PathExecutionConfig`/`PathSnapshotFactory`/`MovementGuard`/`PathHandle` 与 `PathExecutionService.start` 校验，写 `PathExecutionContractTest` 与 `PathYieldAndGuardTest`（#1–#3、#9–#10），用 fake `PlayerControl`/`WorldQuery`/`SyntheticInputPort`。
2. 落 `ProgressTracker`/`MoveInputPlanner`/各 `*Driver` 与 `MoveController`，经 `SyntheticInputPort` 发键/视角；写 `PathExecutorMovementTest`（#7）。
3. 落 `StuckDetector`/`DeviationMonitor`/`RerouteController`，接 P039 `plan` 与 `WorldQuery.revision()`；写 `StuckAndRerouteTest`（#4–#6、#11）。
4. 落 `StandingVerifier` 接 P029/P040；写 `StandingVerificationTest`（#8）；补 `automation.nav.exec.lang` 双语键。
5. 检查 P039 `NavigationService.start` 委托点；缺失即停工报 `BLOCKED(NEED_SHARED_CHANGE, P039)`，不私加第二套 `NavigationService`/不改 P039；核对无 `rtsUi`/`main`/旧代码 import。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））

```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.nav.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.input.*" --tests "com.gtnhrts.rts.automation.interact.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：本包 `PathExecutionContractTest` + 4 个 exec 测试类全绿；边界表逐行有正/反例；`r2Check` 通过；无旧代码/`rtsUi`/`main` import；**实机：未做**（真实门/半砖/梯子/跳跃/卡住/卡墙/玩家接管/暂停须在独立 GTNH 实例按 `04 K10` 记录实例/版本/存档/步骤/日志）。

## 9. GitHub 交付

- 分支 `pkg/P045-path-execution` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-nav): add tick-based path execution with stuck detection, reroute and yield`；PR 标题 `[P045] 寻路执行与移动控制`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2`，列出 20 个源文件 + 5 个测试 + 2 个语言片段、C03 边界映射、命令输出、未实机声明与 P039/P040/P044/P046 接缝。

## 10. 红线与回执

- 只写 §3；不做规划/站位算法复制、不发鼠标左右键/不开窗/不点击、不挖/搭/垫脚、不瞬移/不飞行、不建线程/不阻塞、不读墙钟；不调用 `requestPlayerOwnership`/`requestResume`/`requestAutoAfterPlayer`，不关玩家窗口；不新增 API/`NavigationService` 第二实现/全局静态；P039 委托点缺失按 §7 第 5 步报 `BLOCKED`，不改 P039/P040/P044/C03。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增文件；`r2Test` 命令与通过/失败数；实机未做；偏离（无/列表）；未解决（P039 `start` 委托、P040 站位校验签名、P044 合成键/视角约定、P046 到站开窗确认）；给后继接口：`PathExecutionService.start` + `PathHandle` + `currentPath()`；P046 用 `NavigationService.start`/`NavigationHandle`，P044 提供 `SyntheticInputPort`，P039 只提供 `plan`/`Path`。
