# 2026-12-24 下午–晚上 修复汇总（交接稿）

> 时间：15:00 – 17:35（游戏 17:35 退出，18:02 查看时未开）。
> 状态：源码改动**未 git commit、未打正式包、未改版本号**。
> 构建产物：`build/libs/gtnhrts-0.1.8.29.jar`（`reobfJar` 多次成功）；实例 `mods/gtnhrts-0.1.8.29.jar` 还是 12-23 的旧包，
> 今天所有改动靠 `.work/hot-deploy/hot/classes`（HSA extraClasspath，覆盖同名 class）生效。
> 细分记录：`2026-12-24-workflow-graph-orchestration.md` §11.4–11.8、`2026-12-24-craftorder-implementation.md` §4、
> `2026-12-24-craftorder-contract.md`（已同步改）。

---

## 0. 今天用户最终拍板的口径

1. **去收（GT 单方块）不要按数量阈值**（「63 就会堵」，64 是错的）：按**机器状态** ——
   机器没在转（`isActive=false`）且输入槽里还有本工序原料 → 被堵了 → 去收；
   或者「完成合成」（观测到 active → 停 的边沿）→ 去收。机器在转就不去打扰。
2. **合成树工单**：缺一台机器 = **3 步** `CRAFT(机器物品) → PLACE(机器) → CRAFT(目标)`；
   中间子合成 / 批次是 CRAFT **内部**阶段，不单独编号（初稿 §4.3）。
3. **CRAFT 要整棵树交给 RTS 原链路**：`simulate → replayWitness → 多阶段 ProductionPlan →
   TaskManager.startQueueEntryWithPreparedPlan(...)`（不是每条 CRAFT 各开一个 pinned 单阶段条目）。
4. **工作流加水**：复用 RTS 合成里的 `WATER_FILL` 路径（空桶 → 水源站接满水 → 倒进锅炉）。
5. **工单要能取消**；失败重试要停；**P 急停后工单不能卡 RUNNING**。

---

## 1. 逐项修复

### 1.1 蒸汽提取机「蒸汽不足」stall → 服务端真值朝向（15:00）

- 根因：`RowBuildFlow.ensureRowFacings` 只改了**客户端** TE 的 `frontFacing`；单人集成服的服务端 TE 还是 NORTH →
  每 2s 被同步覆盖回来（日志反复 `[RowBuildFlow] 排气口 @(328,5,221) NORTH → UP`）；服务端排气口仍堵 → `stalled`。
  用户手动扳手右键（改的是服务端）后就好，与此吻合。
- 修：`RowBuildFlow.ensureRowFacings` 改对 `MinecraftServer.getServer().worldServerForDimension(dim)` 的服务端 TE 做朝向修正
  + `markBlockForUpdate`。验证：把服务端 frontFacing 强设 NORTH，5 秒内自动修回 UP、日志只出现一次。
- 新增 `GtMachineInspector.truthWorld(World)`：集成服取服务端 World，非集成服退回客户端。

### 1.2 去收规则：从「数输出槽」改成「看机器状态」（15:12 → 15:49）

`ActiveMachineRun`：
- `isWorkingInWorld` / `countActiveControllers` / 输出槽读数 → 改读**服务端真值**（客户端 active/槽位滞后：实测 client 36 个、server 63 个）。
- 新增/改动：
  - **规则 1（堵塞）**：`!active && sinceVisit >= 10 && singleblockHasInputWork(mc)` → 去收
    （`singleblockHasInputWork` 读服务端 TE 的输入槽，是否有 `stage.consumedInputs` 命中）。
  - **规则 2（完成）**：`completionCollectArmed` 边沿 —— 观测到 active 置位；`wasCollect` 结束清位；
    `sawActive && !active && sinceVisit>=5` 只在 armed 时触发 → 停机不动时不会重复开 GUI 空收。
  - **删掉**：4「流体≥剩余需求/≥64000」、4b「固体≥剩余需求 / ≥64 整组」、`isReadyToCollectNow` 里 GT 单方块的 inTank/inOut 阈值、
    「空闲等 waitIdle 到了就瞄一眼」兜底。
  - 保留：`hasRemainingInputsToLoad` 的补料访问、`nextOutputCheck` 周期核对（≥100 tick，stall 探测）、熔炉/焦炉/多方块旧逻辑。
- `ProductionJob`：`wasCollect` 分支清 `completionCollectArmed`。

### 1.3 残留原料导致 `occupiedBeforeLoad` 每 3 秒循环（15:44）

- 现象：15:38 关掉创造物品栏后 `Dispatching ASYNC` 每 3 秒一次、永远失败 → 机器里是上一轮的 22 树脂 + 63 粉。
- 根因：`MachineProcessAction.deferOccupiedMachine` 见输入槽有东西 → 判占用 → FAILED → defer 60 tick → 再试；
  真正能收旧产物的 `clearOldOutputs` 排在后面永远走不到。
- 修：新增 `isOwnRecipeInput(stack)`（`stage.consumedInputs` 命中）——**自己的旧原料**不算「被占用」，放行 → 先 `clearOldOutputs` → 补料继续；别的物品仍算占用。

### 1.4 合成树工单拆成单步任务 → 回到 §4.3 的整树粒度（16:28–16:45）

- 事故：15:53 建单 4 条 `[1] PLACE 提取机 → [2] CRAFT 生橡胶粉×384 → [3] PLACE 合金炉 → [4] CRAFT 橡胶条×128`；
  `[2]` 跑完 384 粉成库存；`[4]` 按库存重算只剩 `共 1 阶段 合金炉 128x` → 只装 64+64 → 21 条后缺料 → `stalled (0/128)`（8 次空访问）。
- `CraftOrderPlanner.flatten` 重写：只出 `PLACE`（缺机器，后序，`machineId@minTier` 去重）＋（`machineTree` 可解时）`CRAFT 机器物品×1`
  ＋ **唯一一条** `CRAFT 根目标 × targetCount`。中间节点不再生成 CRAFT。
  例：`[1] PLACE 提取机 → [2] PLACE 合金炉 → [3] CRAFT 橡胶条×128`（机器物品在库存时；否则每台前多一条 CRAFT 机器物品 = 3 步）。
- `CraftOrderRuntime.startPendingCraft`：预检通过后 → `FeasibilitySimulator.replayWitness(...)` → 多阶段 `ProductionPlan`
  → 建队列条目 → `TaskManager.startQueueEntryWithPreparedPlan(index, plan, stock, context)`（= `SimulationUiApi.order()` 同路）；
  失败才回退旧的 `CraftingUiApi.startQueueEntry(index)`。日志：`CRAFT … -> queue entry …（整树 plan，N 阶段）`。
- 另：15:36 修「玩家开着容器界面（创造物品栏）时 CRAFT 900s 超时误判」——新增 `TaskManager.isWaitingForPlayerContainer()`，
  `CraftOrderRuntime` 在等待期间把 `stateSinceMs` 顺延。
- 临时诊断：`autobuild_status` 加 `currentScreen` / `openContainerWindowId`；`autobuild_station_info.diag`
  有 client/server 的 frontFacing / mainFacing / storedSteam / mStuttering / mNeedsSteamVenting / mOutputBlocked / inventory 等。

### 1.5 工作流加水：复用 RTS `WATER_FILL`（17:05）

- 以前：FILL_WATER 只查背包/仓储有没有现成 `minecraft:water_bucket`，没有 → BLOCKED（无限重试）。
- 现在 `WorkflowRuntime` FILL_WATER：
  - 有现成水桶 → 原路径；
  - 没有 → 取 `InGameRecipeSource.WaterContainer` 对应空容器（water_bucket → `minecraft:bucket`）：
    - 有空格桶 → `TaskManager.startWaterFillBuckets(empty, filled, count)` → **复用 `WaterFillAction`**（走到水源站/蓄水池/水罐/无限水池接满）→ 回到原来的 `put` 倒进锅炉；
    - 没空桶 → `startFetchFromStorage(empty)`（`phase=fetch_empty`）→ 取到后再接水（`phase=waterfill`）；
    - 都没有 → BLOCKED：`背包里没有水容器 …，附近仓储也没取到，也没有可用的空桶 + 水源（…）`。
- `TaskManager` 新增 `activeWaterFill` 动作位：`startWaterFillBuckets` / `isDirectWaterFillActive` / `directWaterFillFailureReason`，
  并接进 tick 链、`isAutoControlActive`、`stopAll`、`shouldYieldContainerActions`、诊断、3261 行判定。
- `WaterFillAction`：2 参构造器改 public + 新增 public `(empty, filled, count)`。
- 前提：要有**空桶**。17:14 日志仍报「没有可用的空桶 + 水源（存储中未找到 minecraft:bucket）」——
  当时库存只有 水 32000 mB + 铁储罐，没桶 → 该路径尚未真正跑过。

### 1.6 工作流工单：取消 / 重试挂起 / P 急停（17:08–17:11）

- **取消**：`WorkflowRuntime.cancelRun(runId)` + 工具 `autobuild_workflow_cancel {runId}`（AutoBuildTools/AiToolSchema 已注册）
  + `WorkflowsView.vue` 工作流页「最近工单」每条 run 的「取消」按钮。
  取消时：run 与未完成任务 → CANCELLED；`TaskManager.stopWorkflowDirectActions()` 只停直接动作（装填/清灰/接水/取物/存仓/连接/拆除/使用，不动生产任务）；
  `watcher.activeRunId` 清空 + `suspended=true`（条件恢复前不再自动开单，避免「取消 → 马上又开一张」）。
- **无限重试**：根因 `evaluateWatcher` 每次新建 run 时 `w.failStreak = 0` → `blockRun` 的「3 次 → suspended」永远到不了。
  已删这一句（成功 `completeRun` / 条件恢复 `tasks.isEmpty` 时才清零）。
  验证：17:14 重启后两 watcher 各开 3 张 BLOCKED 后停止（共 6 张；修复前 60 张/几分钟）。
- **P 急停后卡 RUNNING**：`TaskManager.stopAll(notify=true)` 末尾 → `WorkflowRuntime.onUserStop(now)`：
  在制工单的 RUNNING 任务 → BLOCKED（`用户急停：已停止当前动作…`），watcher 挂起、failStreak 归 0。
  `stopAll(false)`（内部切换动作）不触发，不误伤。
- 「抢左右键」**没改**：`AutoInputGuard.onWorldMouse` 仍会在 `isAutoControlActive()` 时取消世界内左右键（自动档设计）。
  现在可 Esc 进菜单/工作流页点「取消」，取消后 `stopWorkflowDirectActions` 立刻停动作、鼠标恢复。

---

## 2. 涉及文件（15:00 之后改的源码）

| 文件 | 改了什么 |
|---|---|
| `building/construction/RowBuildFlow.java` | 服务端真值朝向（1.1） |
| `world/GtMachineInspector.java` | `truthWorld(World)`（1.1） |
| `production/execution/ActiveMachineRun.java` | 机器状态去收规则（1.2） |
| `production/execution/ProductionJob.java` | completionCollectArmed 清位（1.2） |
| `production/execution/actions/MachineProcessAction.java` | 自己旧原料不算占用；truthTile active；TopUpCheck 诊断（1.3） |
| `craftorder/CraftOrderPlanner.java` | flatten 重写：只 PLACE + 根 CRAFT（1.4） |
| `craftorder/CraftOrderRuntime.java` | 整树 replay → prepared plan；等待玩家容器时暂停超时（1.4） |
| `production/execution/actions/WaterFillAction.java` | 构造器 public + 3 参（1.5） |
| `production/execution/TaskManager.java` | activeWaterFill；isWaitingForPlayerContainer；stopWorkflowDirectActions；stopAll→onUserStop（1.4–1.6） |
| `workflow/WorkflowRuntime.java` | FILL_WATER 接 WATER_FILL；cancelRun；onUserStop；failStreak 修复（1.5–1.6） |
| `ai/AutoBuildTools.java` / `ai/AiToolSchema.java` | `autobuild_workflow_cancel`；`autobuild_status` 的 currentScreen 诊断 |
| `autobuild-web/src/views/WorkflowsView.vue` | 每条 run 的「取消」按钮（build 后 `index-DMW__2Au.js`） |
| `docs/…` | contract / implementation §4 / workflow §11.4–11.8（本文件） |

**构建/热载**：`build-treeplan2/3.log`（16:31/16:33）、`build-waterfill1.log`（17:04）、`build-wfcancel1.log`（17:11）；
HSA 17:11:18–22 RELOAD 了 AiToolSchema/AutoBuildTools/TaskManager/WorkflowRuntime（`hotswap-agent.log`）。
`hot/classes` 目前是这些新 class；**实例 mods 里的 jar 没换**（还是 12-23 的包）。
入口：`WorkflowRuntime.ensureRegistered` / `onClientTick` → `WorkflowRuntime.tick` → `tickRun`；
`CraftOrderRuntime.tick` 也从这里调。

---

## 3. 验证情况（截至 17:35 游戏退出）

| 项 | 结果 |
|---|---|
| 服务端朝向修复 | ✅ 15:0x 强设 server front NORTH → 5s 内回 UP、日志只出现一次 |
| 机器状态去收 / 残留原料接手 | ⚠️ 代码改了；15:53 之后没再跑过真实合金炉 → 未实测 |
| 整树 CRAFT（prepared plan） | ⚠️ 16:31 才改，之后没建过合成树工单 → 未实测 |
| 工作流取消（工具+按钮） | ⚠️ 未实测（17:11 热载后游戏很快退出；17:14 重启后没测试） |
| 重试挂起 | ✅ 17:14 重启后 6 张 BLOCKED 后停（修复前 60 张） |
| P 急停 → run 标 BLOCKED | ⚠️ 未实测 |
| WATER_FILL 接水 | ⚠️ 未跑起来（没空桶；17:14 日志：`…也没有可用的空桶 + 水源（存储中未找到 minecraft:bucket）`） |
| TopUpCheck 诊断 | 等下次缺料时看 `[MachineProcess] TopUpCheck …` 日志 |

当前库存（18:02 前最后看到）：水 32000 mB + 铁储罐 ×1、煤 305、生橡胶粉 482、硫粉 192、橡胶条 21…；
**没有水桶也没有空桶**。两台锅炉 watcher 都在（327,5,220 / 327,5,225），water.mb 分别 16000 / 0（17:06 时点）。
17:14 那次重启后 workflow run 累计 60+6=66 条（DB）。

---

## 4. 继续 / 回滚

- 构建：`$env:JAVA_HOME=…\PrismLauncher\java\java-runtime-epsilon; $env:GRADLE_USER_HOME=…\.work\gradle-home; .\gradlew.bat reobfJar --offline --console=plain`
  → 把改动的 class 从 jar 抽到 `.work\hot-deploy\hot\classes`（HSA 数秒内 RELOAD）。
- 前端：`cd autobuild-web; $env:npm_config_cache=…\.work\npm-cache; npm run build`（dist 由 8787 直接托管）。
- 回滚：hot/classes 里的同名 class 覆盖即生效；要回到今日改动前 → 从 `mods/gtnhrts-0.1.8.29.jar`（12-23 包）抽同路径 class
  覆盖 hot/classes。本轮**没有另设备份**（构建日志、旧包仍在）。
- 待办：① 给玩家放一个空桶（或让我加自动做桶）→ 验 WATER_FILL；
  ② 建一单「橡胶条×128」看 `整树 plan，N 阶段`；③ 试「取消」/ P 急停后 run 状态；
  ④ `AutoInputGuard` 世界内左右键屏蔽要不要放开。

---

## 5. 18:45–19:10 追加：待办收尾 + 相机 UI 阶段（已构建/已部署，未启动游戏、未实测）

> 详细改动、验证边界、回滚与下次开游戏检查清单见
> [`.work/briefs/2026-12-24-evening-code-report.md`](../../../.work/briefs/2026-12-24-evening-code-report.md)
> （规划档 `.work/briefs/2026-12-24-evening-code-stages-plan.md`）。

- **gtnhrts**（8 个源文件；`reobfJar --offline` 19:03 成功；hot/classes 166 个 class 全部与新 jar 一致；实例 mods jar 仍 12-23 旧包）：
  - 待办④：`AutoInputGuard.onWorldMouse` 删 `guardedClick` → 自动动作期间世界内物理左右键放行（仅 `watchLocked`/`automationCamera` 仍锁；自动容器 GUI 的 drain 未动）。
  - 待办①：FILL_WATER 新增内部 phase `craft_empty` → 生产队列做空桶（`addNewEntryWithPinnedRecipe` + `startQueueEntry`）→ 接水 → 倒水；超时/取消/P 停/失败清理只按 `task.craftEntryId`；`CODE_REVISION` 5→6。
  - 静态复查修复：W1 根 CRAFT 数量用 `targetCount`（不再 107）；W2 取消 QUEUED 不再误停别的直接动作；W3 P 急停也处理 QUEUED run、全 watcher 挂起；W4 BLOCKED/FAILED 工单可取消为 CANCELLED；W5 条件恢复清 `failStreak`；C1 残留本阶段 `requiredTools` 不算占用；C2 active 观测点补 `completionCollectArmed`；C3 死锁阈值 200→320（覆盖 nextOutputCheck 最晚 300）；C4 `ensureRowFacings` 跳过 CANCELLED 行；C5 残留自己的固体原料抵扣 `remainingItemsToLoad`；C6 `workingNow` 读服务端真值。
  - 未改：W6 部分桶进度偏乐观、`fluidConflict` 归属口径、`externallyBusy` 读客户端等（见报告 §2.6）。
- **rtsforeman 相机 UI 阶段**（新增 27 个 java、改 8 个、不改 mixin 配置；`build -x test` 19:09 成功，jar 137,315 B `D930…1616` 已装实例 mods；旧 7 个热载类已移出 hot/classes）：
  - `input/`（InputMode、CursorTracker、InputRouter）+ `ui.core/theme`（UiRoot/UiWidget/UiDraw/锚点/UiTheme）+ `ui.hud`（占位迁成 widget、光标圈、提示条、右上「UI 预览」角标）+ `ui.host/screen/view`（UiHost/SingleWindowHost、MUI2 `CustomModularScreen` 预览窗、ActionBus、假数据）。
  - 新命令 `/rtsforeman uipreview [window|hud|off]`；`view` 保持原样；`CameraOverlayHandler` 只做委托。
  - 未验证：Mixin apply、MUI2 运行时、HUD/命中/uipreview、预览窗关闭回相机等（§1.5）。
- 部署/备份：`.work/backup/2026-12-24-evening-before/`（改前源码/jar/hot 快照）、`...-evening-moved/`（移出的旧 rtsforeman 热载类 + `WorkflowRuntime$PendingPlacement.class`）。
- `camera-docs-plan.md` 的 4 项正式文档仍未写（待确认）。

---

## 6. 20:20–20:45 追加：审计后执行（目标=合成 / 站点自愈 / 朝向只跟移动 / 右键改道+指挥线 / W6）

> 用户 20:15「出完具体方案后审计一遍 然后直接执行」；游戏 20:16 已由用户关闭（本次是在关着时换的包）。
> 完整改动、审计结论、构建/部署证据、验收与回滚：`.work/briefs/2026-12-24-remaining-audit-exec-report.md`。
> 规划：`.work/briefs/2026-12-24-remaining-details-plan.md`、`2026-12-24-walk-override-commandline-plan.md`。

- **gtnhrts**（`reobfJar --offline` 20:33 成功；jar 24,238,769 B，SHA-256 `DE62E9EA…FBE75`；hot/classes 已同步为**新 jar 全部 3572 个 class**
  （0 mismatch / 0 notInJar）；实例 mods jar 未换，仍 12-23 旧包）：
  - **A 目标=合成**：`FeasibilitySimulator.Options.craftGoal`（默认 false 保旧测试/旧调用）；`Engine.run` craftGoal 下 `covered=0, need=targetCount`；
    `SimulationResult.craftGoal` + `replayWitness` 条件；`SimulationUiApi` / `CraftOrderRuntime.simulateForPreflight` 设 `craftGoal=true`。
    `CraftOrderTask.startStock/root`；`CraftOrderPlanner` 标 root；`CraftOrderRuntime.startPendingCraft/stepRunningCraft` 根任务按 `库存增量>=count`
    （不再因库存已有 N 跳过；机器物品子树 CRAFT 仍库存已有即跳过）。**不做差额 retry**（已知限制：中途失败 retry 会再合 count 个）。
  - **W6**：`WorkflowRuntime:927/1119/1173` 倒水 `progressTotal = max(1, take)`（本单请求桶数；不保证全倒）。
- **rtsforeman**（`build -x test` 20:34/20:40 成功；最终 jar 143,383 B，SHA-256 `CD5B09821EC183D7C719290B6586FD201C8716CD8B410A080C67DEB35A532938`；
  已装实例 mods；`hot/classes/com/rtsforeman` 已移走（旧 `ClientTickHandler.class`），**不再用热载**，整包从 jar 读）：
  - **B 站点自愈**：`ForemanStations` `Entry.goneSinceTick` 时间戳 + 进世界/换维度 5s 宽限（`dimGraceUntilTick`）；`verifyLoaded` 连续 ≥20 tick
    空气/液体 → 删账本并同 tick sync 清注册表；`reportMissingOnUse` 加宽限；`processPendingBreaks` 重试 20→100 tick。
  - **C 朝向只跟移动**：`CameraMode.applyPose` 删掉写 `player.rotationYaw/Pitch`；进入相机时 `rotationPitch=0`；新 `applyCameraRelativeMovement`
    （WASD 按相机 yaw 换算世界方向→玩家转向移动方向，forward=√(f²+s²)、strafe=0）；`AutoWalkController.applyMovementInput` 分流（WALKING 原逻辑，
    否则相机相对）；WAIT_GUI 也可被移动键取消。已知差异：纯侧移/后退+疾跑键/双击也会触发疾跑；骑乘不做相机相对。
  - **M 右键改道 + 指挥线**：`AutoWalkController.beginWalk` 允许 WALKING→新目标覆盖旧目标（`auto-walk retarget` 日志）；`CameraInputRouter` 只拦 WAIT_GUI，
    交互方块在触及内→useTarget（失败则停步）；`InputRouter.worldRightLatched` 世界右键按下沿锁（按住不重复改道）；新 `CameraWalkGuideRenderer`
    （RenderWorldLastEvent：青绿引路带+暖橙目标框，350ms 淡出；`ClientProxy:23` 注册）；`ClientProxy` 改动需重启（游戏已关，直接换 jar）。
- **待测**（下次开游戏）：站点 23→21、目标=合成（`gt.metaitem.01:11880 ×1`/橡胶条×128/中间原料吃库存/整树 CRAFT）、朝向（中键不动人物、WASD 方向、
  潜行/疾跑/自动行走）、右键改道+指挥线（按住只一次、淡出）、W6；以及之前所有未实测项（整树 plan、取消/P 停、WATER_FILL、UI stage B、no-ESC）。

---

## 7. 21:30 追加：逐步替代 gtnhrts — P0 + P1a 已执行

> 路线图/逐行规划/台账/报告：.work/briefs/2026-12-24-replace-gtnhrts-roadmap.md、…p0-p1-lineplan.md、…tracker.md、…p1a-report.md。

- P0：rtsforeman compileOnly 基线从 gtnhrts-0.1.14.jar 换成  .1.8.29（=实例运行的 dev 构建）。
- P1a：rtsforeman 自有数据模型 com.rtsforeman.world.{BlockPos3,StationType,ItemKey,Station,DoubleChests,WorldKey}；gtnhrts 访问全搬 com.rtsforeman.compat.gtnhrts.{GtnhrtsStationSync,GtnhrtsTelemetryExt}；ForemanStations 1266→965 行只用自有类型；TelemetrySampler 471→198 行；MixinStationRegistry 三处重定向改 	oNative(canonical)。
- gtnhrts 侧只改 compat/RtsForemanBridge.java：先找 eportMissingOnUse(int,int,int) 重载。
- 构建：rtsforeman jar 161,621 B CFB1…2121C（已装 mods，21:29）；gtnhrts 重新 reobfJar 7D9F…FDC（未换 mods jar，hot/classes 已同步：只有 RtsForemanBridge.class 变）。
- 现状：grep com.gtnhrts. 只剩 compat/gtnhrts/* + 2 个 gtnhrts mixin。未启动验。下一步 P1b（自有 MachineInspector）→ P1c（StockStore）→ P2（断注入+不装 gtnhrts 启动 M1）。

---

## 8. 22:25 追加：精简自立 M1 — gtnhrts 从 mods 移除（用户选 A）

- 报告：.work/briefs/2026-12-24-remove-gtnhrts-m1-report.md。
- rtsforeman：删 2 个 gtnhrts mixin（MixinStationRegistry/StationRegistryAccess）、删 compat/gtnhrts 两个桥类；新增精简 world/MachineInspector（GT 单方块/多方块 + 原版熔炉 + IInventory 存储）；ForemanStations 962→919 行；TelemetrySampler 198→194 行（只留自有字段）；@Mod dependencies 去掉 gtnhrts；dependencies.gradle 删 gtnhrts compileOnly，加 GT5U + AE2 compileOnly。
- 构建：M1 第3次成功（前两次 AE2 ICraftingIconProvider 缺类）；jar 144,225 B 7FBB715E…52C0ACF 已装 mods（22:23:47）。
- mods 的 gtnhrts-0.1.8.29.jar 移到 .work/backup/2026-12-24-remove-gtnhrts-before/removed-from-mods/；hot/classes 3572 类移到 hot-classes-removed/（现为空目录）；config/gtnhrts/ 数据保留。
- 未启动验。功能现状：相机/走路/指挥线/HUD/账本/遥测；无合成/工单/工作流/建造/网页 API；箱内容不读；识别为精简版。
