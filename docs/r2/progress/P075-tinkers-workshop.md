# P075 · 匠魂工具检查、升级规划与工坊执行 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P073/P075/P005 无 ToolJob/C05 驱动 seam、P053→P075 配方适配、P054/P078 工位映射、P009 DataStore/JobJournal 真实绑定、C02 ReservationLedger 真实绑定、P016/build/P075 测试路径说明、P147 实机)**；分支 `pkg/P075-tinkers-workshop`（worktree `.agents/worktrees/P075-tinkers-workshop`），基线 `rewrite-v2 @ 6997358d`（代码 `20eca8ac`，135 包）。
- 执行者：青团（dsh-as2t3）。按山楂 a70 正式派工；A–G 裁决已执行：neutral 独立 `TinkersWorkshopDriver implements C01 TaskDriver`（kind `tinkers.workshop`），不伪接 P073 ProductionDriver；不新增 API/build/CI/P053/P066/P073/P054/P074/他包/新 RTS 错误码。
- 写集：§3 递归路径内 **22 源文件 + 2 语言 + 本交接 = 25 路径**（详见下）：`src/rtsAutomation/.../automation/tinkers/` 16 生产；`src/test/.../automation/tinkers/` 5（4 测试类 + 1 fixture 支撑）；`src/minecraftTest/.../automation/tinkers/` 1 smoke；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.tinkers.lang` 各 49 同键；本交接。未新增 `src/rtsPureTest` 目录；未改 build。

## 精确文件

- 生产（16，`com.gtnhrts.rts.automation.tinkers`）：`package-info.java`、`TinkersStatus.java`、`TinkersStationType.java`、`TinkersToolState.java`、`TinkersStation.java`、`TinkersStock.java`、`TinkersRecipe.java`、`TinkersStep.java`、`TinkersJobRequest.java`、`TinkersPlan.java`、`TinkersPlanner.java`、`TinkersWorkshopPorts.java`、`TinkersActions.java`、`TinkersWorkshopDriver.java`、`TinkersReflectiveProbe.java`、`TinkersDiagnostics.java`。
- 测试（`src/test/java/com/gtnhrts/rts/automation/tinkers/`，4 测试类 + 1 支撑）：`TinkersTestSupport.java`（fixtures/in-memory fake）、`TinkersToolStateTest.java`（5）、`TinkersPlannerTest.java`（8）、`TinkersWorkshopDriverTest.java`（9）、`TinkersWorkshopBoundaryTest.java`（5）。
- MC smoke（`src/minecraftTest/java/com/gtnhrts/rts/automation/tinkers/`）：`TinkersOptionalModSmokeTest.java`（1）。该目录被 `build.gradle.kts` 的 `test` source set 直接包含，由 `r2Test` 运行（非 `rtsPureTest`）；`rtsPureTest` classpath 不含 `rtsAutomation`，P075 原文 §4 的 `rtsPureTest ...automation.tinkers.*` 引用不可编译，已按总控 E 裁决修正并披露 `NEED_SHARED_CHANGE(P016/build/P075)`。
- 语言：`en_US/automation.tinkers.lang`、`zh_CN/automation.tinkers.lang`，各 **49** 键，前缀 `rts.tinkers.*`，同键、UTF-8 无 BOM；错误/诊断文案只用稳定键，不拼接异常文本/原始 NBT/坐标/玩家数据。

## 实现口径

- **只读检查**：`TinkersStatus`（AVAILABLE/ABSENT/UNSUPPORTED/UNAVAILABLE）+ `TinkersToolState`（toolId/itemKey/sourceSlot/toolClass/parts/material/durability+max/modifiers/freeUpgradeSlots/observedAtTick/revision）。`safe()` 只在 maxDurability>0、durability>0、parts 非空时为真；未知/越界构造拒绝，绝不零填。`INSPECT` 规划为 READY 且 steps 为空（只读）。
- **纯规划 `TinkersPlanner`**：不读世界/NBT/账本/网络/线程；输入 `Context(status,tools,stations,stock,recipes,revision)`。
  - 旧工具优先：`REPLACE_PART` 以选中 toolId 的旧工具为目标，不会变成 `BUILD_NEW`；只换请求的 targetSlot/targetMaterial 所需部件（recipe steps 描述所需件/站/耗材）；相同材料已满足→`UNCHANGED`；耐久0/缺件→`UNSAFE_TOOL`；旧工具丢失/无选中→`NEEDS_SELECTION`（不自动重造）。
  - 新造：`ToolOperation.BUILD_NEW` 必须 `newBuildConfirmed=true`（同时需调用方/玩家明确选择）；否则 `NEEDS_CONFIRMATION` 且 steps 为空；默认永不新造。
  - 升级：按 A–G 用既有 `ToolOperation.REPLACE_PART` + `upgradeId`；无空闲升级槽（且未拥有）→`BLOCKED/upgradeSlotFull`；不改 C05 枚举。
  - 缺料：`MISSING_MATERIALS` + `missing` 逐项 `Gap(kind=ITEM/FLUID/STATION/RECIPE/TOOL,key,amount,reasonKey)`；只报缺料/缺站/缺配方，不自行造单/调 P064；非 READY 的 steps 恒为空，不把不可执行步骤交给驱动。
  - `neededItems/neededFluids` 同时汇总 consumable 与 reusable（模具/工具类）总需求；耗材/可复用分开在 `TinkersStep.consume*` 与 `.reusable*`。steps 按 recipe 给定顺序并保留 dependsOn；planner 校验重复/未知依赖。
- **可执行入口 `TinkersWorkshopDriver implements TaskDriver`**：`KIND=TaskKind.of("tinkers.workshop")`、`TITLE_KEY=rts.tinkers.task.title`，并暴露 neutral `begin(jobId,request,tick)/advance(tick)/pause()/resume()/cancel(tick)/recover(jobId,tick)` 供宿主直调。`onStart` 从 `TaskSpec.params` 严格解析（toolId/toolClass/operation/targetSlot/targetMaterial/upgradeId/newBuildConfirmed，未知键拒），通过 `TaskContext.reportProgress/complete/fail`；`onTick` 每次至多推进一步；`onPause/onResume/onCancel/onRecover` 走同一状态机。未提交任何核心 Instruction。
- **状态机（ToolJobState 原样）**：`PLANNED → AT_STATION（open+同步读）→ EXECUTING（一次 ClickOp 已发送/ACCEPTED）→ VERIFY_OUTPUT →（读回通过）下一步 PLANNED 或最终 DONE`；任一失败→`FAILED` 并记录现有 RTS-EXEC 码/稳定 messageKey；没有新增枚举/CANCELLED（取消用 FAILED + `reason.cancelled` 披露）。
- **C03 唯一窗口出口 `TinkersActions`**：`open(station)` 仅对 observed/loaded station 用 `OpenPolicy.standard()`；读窗口要求 `SessionState.CONFIRMED`、`fullySynced=true`、窗口 identity 与 session 相等、`windowId>0`、observation confidence 为 CONFIRMED/OBSERVED；否则 null → driver 关窗 YIELD→回 PLANNED（`windowNotReady`）重读，不点击。点击由当前 `WindowSnapshot` 的 slot 构造 `ClickOp(opId, expectedWindow, slot, kind, button, expectedItemToken, expectedCount)`；只采信 opId+window 相同的回执。
- **收据事实**：`ClickStatus.ACCEPTED` 仅把状态推进到 `EXECUTING`，不产生成功 Receipt、不调用 `reservations.confirmStep`。`VERIFY_OUTPUT` 读回实际 observation 并证明：REPLACE 部件`after.part(targetSlot).materialId==targetMaterial`且旧工具仍 safe；UPGRADE 同一 toolId 的 modifier level 高于开始值且仍 safe；BUILD_NEW 出现开始时不存在的新 toolId、同 toolClass、safe 的 pickable tool。通过才追加 `Receipt(COLLECT, CONFIRMED, expected=observed=1, sourceRef=tinkers:<STATION>, evidence=rts.tinkers.receipt.verified)`（ReceiptKind 无专用工具值，采用既有 COLLECT 映射，不改枚举），再 `confirmStep`；未通过→FAILED / RTS-EXEC-008 / verifyFailed，不重放。
- **部分/失败/未知**：`ClickReceipt` null/不匹配 opId/window → RTS-EXEC-008 clickUnknown（abortPending、不重放）；REJECTED/NOT_SENT→RTS-EXEC-008 clickRejected + 释放未消耗预留；PARTIAL→RTS-EXEC-009 clickPartial（保留预留待审计）；TIMEOUT/UNKNOWN→RTS-EXEC-008 clickUnknown（保留预留待审计）。所有失败路径终止；`advance` 对 FAILED/DONE 不再动作，无自动重试。`abortPending`/`close` 只走 InteractionPort。
- **暂停/取消/重登**：`pause()` 不发新动作（已 ACCEPTED 的核对仍可续），`resume()` 后从当前状态重读；`cancel` 不撤销已发送动作：无 pending 时 release 当前步预留，有 pending 时保留；状态 FAILED + RTS-EXEC-027/cancelled（不改枚举）。`recover(jobId,tick)` 只从 `Journal` 读 intent/进度（无 Plan/站快照/NBT/ItemStack），先 `observe()`；发现 `pendingOpId` 或 EXECUTING/VERIFY_OUTPUT → 立即 FAILED + RTS-EXEC-025/recoveryAttention、零点击；干净的 PLANNED/AT_STATION 仅重建 plan 并回 PLANNED 重读（同一 stepIndex），不重放。无 journal→null。
- **预留 seam**：`TinkersWorkshopPorts.Reservations(reserveStep/confirmStep/releaseStep)` 中性端口；`TinkersWorkshopPorts.Journal` 中性端口。测试用 `RecordingReservations`/`MemoryJournal` fake 断言“ACCEPTED 时 confirmed 为空；VERIFY 通过后 confirmed 才出现 job:step；UNKNOWN/PARTIAL 保留 active 不吞；REJECTED 才 release”。**未直接调用真实 C02 `ReservationLedgerImpl` 或 P009 `DataStore`**；真实绑定见 caveat。
- **可选模组反射**：`TinkersReflectiveProbe` 只用 `Class.forName(name,false,loader)`（`tconstruct.library.TConstructRegistry`、`tconstruct.library.tools.ToolCore`），无 TConstruct compile import、无初始化、无反射写/NBT/配置/注册表改动；缺类→ABSENT，LinkageError/Security→UNSUPPORTED，都返回诊断键不抛；类存在时只返回 AVAILABLE + `definitionsVerified=false`（D_DEFINITIONS_UNVERIFIED），不伪造定义。
- **边界表 12 条对应测试**：#1（缺匠魂/不支持）ToolStateTest+Smoke+BoundaryTest；#2#3（旧工具优先/失效丢失不重造）PlannerTest inspect/replace/unsafe；#4（只差一件只换一件）PlannerTest replace order；#5（新造明确确认）PlannerTest+DriverTest；#6（材料/模具/工具预留不吞）DriverTest replacement 断言 confirm 时机+release；#7（工位/配方不符）PlannerTest missing station/noRecipe；#8（窗口/点击失败/部分）DriverTest 五状态+BoundaryTest actions；#9（玩家接管/关闭 yield 重读）DriverTest yielded；#10（重登/崩溃）DriverTest recovery；#11（不确定停核不假完成）DriverTest accepted-but-no-change/unknown；#12（多工具/多任务预留）junit 级以 reject 场景+实例隔离验证（不冒称真实并发调度）。

## 验证

- 定向：`.\gradlew.bat compileRtsAutomationJava compileTestJava r2Test --tests "com.gtnhrts.rts.automation.tinkers.*" --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 44s**；**28 tests / 0 failed / 0 error / 0 skipped**：TinkersToolStateTest 5、TinkersPlannerTest 8、TinkersWorkshopDriverTest 9、TinkersWorkshopBoundaryTest 5、TinkersOptionalModSmokeTest 1（smoke 在 test source set 内实际运行）。
- 整树：**R2CHECK_PLACEHOLDER**。
- 语言：en/zh 各 49 键、diff 0、无重复、UTF-8 无 BOM；生产字面量引用的 `rts.tinkers.*` 键全部存在。
- 实机：**未做**（无 TConstruct jar/客户端/真实工位/真实匠魂工具；交 P147）。未打包/未安装/未启动客户端。
- 未做独立 reviewer；仅青团本地+山楂复核路径。

## Caveats（必须保留、不得冒称）

1. **真实宿主全未接（BLOCKED_MC_TEST_HARNESS）**：`TinkersWorkshopPorts` 的 `observe/interaction/journal/reservations` 的真实绑定均未落盘；`TinkersReflectiveProbe` 仅做类存在性探测，**没有真正读取匠魂工具/部件/升级/工位/槽定义**，真实 TConstruct 类/成员/版本未验证；真实 `TinkersRecipe` 数据、真实 UI 槽位布局/点击语义、真实温度/炉容/残留液/工具耐久规则、真实回执均为 host/P147 未接。所有测试使用 in-memory fake；未实机/未打包。
2. **P053 仅以 neutral 输入地位存在，未写适配器**：本包未重新扫描配方/TConstruct 注册表，未伪造任何匠魂配方；但也没有直接 import/转换 P053 的 `OtherRecipeReadResult/layouts` 到 `TinkersRecipe`；冶炼/浇铸 P053 结果如何成为 P075 可执行 recipe 步骤属 `NEED_SHARED_CHANGE(P053/P075)`/后继适配。本包未改 P053。
3. **C02/P009 真实绑定未写**：预留用 neutral `Reservations` 端口（确认时机仅 fake 证明）；未调用真实 `ReservationLedgerImpl` 的 reserve/markLoaded/confirm/release，也没有 TConstruct slot→`SlotRef` 映射；JobJournal 未接 `DataStore`（C09 无 tinkers kind）；真实恢复/持久化语义需 P009/P073 后继扩展。
4. **P073/P005 自动驱动无 seam**：P073 `ProductionDriverImpl`/`DriverMachinePort` 不引用 `ToolJob`/`StageFlag.TOOL_REPLACEMENT`；本包是按 A 裁决的独立 `TaskDriver(kind=tinkers.workshop)` + neutral API；未自动接入 P073 ProductionDriver；`ToolJob`/`StepFlag` 未由 C05 提供 workshop dispatch port。需要 `NEED_SHARED_CHANGE(P073/P075/P005)`；不伪称自动驱动。
5. **ToolJobState/C05 枚举限制**：无 CANCELLED/NEEDS_ATTENTION；暂停只在 driver 内部 flag（不改 record.state）；取消/恢复需注意使用 FAILED + failureetCode/failureKey（RTS-EXEC-027/025）如实披露，不能依赖枚举表达。ReceiptKind 无工具变化专用值，使用 COLLECT 映射为“可拾取/读回产物确认”；真实验收语义由 P147 再核。`Receipt.expected/observed` 采用 1/1 的步骤确认哨兵（对应已验证步骤），不代表堆叠数量。
6. **工位/多任务/驱动语义简化**：Planner 只按 recipe steps 保序，不自行推导 Tinkers 配方/站顺序；driver 的 `verified()` 每步都以最终目标（整工具/升级变化）读回判定，因此多步 recipe（如先 PartBuilder 造件再 ToolStation 装配）若中间步尚不改变最终工具状态会 fail-closed（不会假完成）；真实多步工坊流程/部分中间产物读回未实现，留后继/P147。多工具/多任务真实预留互斥/占站调度未实现；`RecordingReservations` 只验证单步拒绝与 finalize 时机。`TinkersToolState` 的材料/部件/升级列表仅按 host 观测使用，真实 NBT/P030 准备由 host。
7. **P074 无公开代码**：本包不依赖 P074，未写诊断视图；提供稳定 `TinkersDiagnostics.D_*` 与 failureCode/messageKey 给后续消费。

## 给后继包的接口

- `TinkersWorkshopDriver`（implements `TaskDriver`）：`KIND=tinkers.workshop`、`TITLE_KEY=rts.tinkers.task.title`；`begin(String jobId, TinkersJobRequest, long tick)`、`advance(long tick)`、`pause()/resume()/cancel(long)/recover(String,long)`、`record()/plan()/paused()/verified(step,obs)`。`TinkersJobRequest.toParams()/parseParams(Map)` 为 TaskSpec params 规范（键：toolId/toolClass/operation/targetSlot/targetMaterial/upgradeId/newBuildConfirmed）。
- `TinkersWorkshopPorts`：`observe()` 返回 `TinkersObservation(status,tools,stations,stock,recipes,tick,revision)`；`interaction()` 需真实 C03 `InteractionPort`；`journal()`/`reservations()` 为上述 neutral 接口。`TinkersJobRecord` 仅 intent/progress/receipts，无 plan/NBT/现场缓存。
- `TinkersActions`：`open(TinkersStation)`、`readSynced(InteractionSession)`、`click(session,snapshot,opId,slot,kind,button,expectedCount)`、`close`、`abortPending`；严格 OpenPolicy.standard/WindowIdentity/fullySynced/confidence 校验。
- `TinkersPlanner.plan(TinkersJobRequest, TinkersPlanner.Context)` → `TinkersPlan(status,operation,targetToolId,steps,neededItems,neededFluids,missing,reasonKey,revision)`；`TinkersRecipe`/`TinkersStep` 是 neutral 可注入 recipe 视图（来自 P053 或反射定义的 adapter 由后继提供）。
- 语言文件 `automation.tinkers.lang`：49 键（含 task.title、station.*、reason.*、diag.*、receipt.verified、progress.*、step.*）；后续新增文案必须 en/zh 同键并按 P011 规则验。
