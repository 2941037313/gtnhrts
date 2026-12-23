# P049 · 转移中断、窗口丢失与崩溃后核对

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P049 · 转移中断、窗口丢失与崩溃后核对（未确认转移重建、重开核账、部分完成、禁止重放） |
| 模块 / 源集 | `automation` / `rtsAutoCore`（纯对账/判定）+ `rtsAutomation`（只读重开/核账编排）；测试：纯 `rtsPureTest` + 无头 `r2Test` |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W2 / W2-L / 49（与 P048 并行，写集不交） |
| 前置 / 后继 | P022（恢复协调）、P033（窗口协议）、P042（转移执行/收据）、P043（取存编排）、P048（窗口证据/诊断）；后继 P073/P074（恢复后重算）、P141（故障注入/回放） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/transfer/recovery/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/recovery/**`、纯测试 `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/recovery/**`、无头测试 `src/test/java/com/gtnhrts/rts/automation/storage/recovery/**`、语言片段 `automation.storage.recovery.lang`（en_US/zh_CN）；修改：无 |
| 完成后状态 | 中断的 `TransferPlan` 可由意图/基线/最终收据重建；逐项判定 `CONFIRMED/PARTIAL/LOST/NOT_SENT/UNCONFIRMED`；重开窗口只读核账、不点击、不重放旧 `opId`；仅已确认部分可入账；未确认/损失/冲突交 P022 玩家核对；只给出“重读后新计划/新 `opId`”的可重试步，不自动续发。引用不重定义：C02 `TransferPlan/TransferStep/TransferReceipt/ReceiptState/TransferPolicy/StorageSnapshot/StorageRef/SlotRef/ResourceKey`、C03 窗口/会话/收据与 `RTS-INT-*`、C01 `RecoveryReport`/`RTS-CORE-*`；不新增 API 类型/错误码/持久化格式 |
## 1. 四层边界
- **做什么**：纯层按最新观察 + 已确认收据 + 起始基线逐槽核对每步：已确认/部分/丢失/未发送/未确认；给出可重试步与诊断；只读层以新会话/新 `openSeq` 重开容器、读回快照（不点击），把失败交 P048 记录、把判定交 P022/P042/P043。
- **不做什么**：不发送 `ClickOp`、不复用旧 `opId`/旧 `planId`、不点击/不关玩家窗口、不抢控制/焦点；不写 `ReservationLedger`（`markLoaded/confirm/markLost` 由 P042/P017 依据确认证据调用）；不改任务/队列/预留/收据/恢复报告；不撤 LP 订单、不重发 AE2 请求；不新增持久化格式（从 P042/P043/P022 已有记录重建）；不处理团队/服务端。
- **以什么形式 / 做到什么程度**：`autocore.transfer.recovery` 不可变 record/枚举 + 无状态 `TransferRecoveryPlanner`（纯 JDK）；`automation.storage.recovery` 的 `TransferRecoveryCoordinator`/`Handle` 状态机 + `TransferRecoveryAccess` 只读重开端口 + P048/P010 证据映射；主线程步进、无阻塞/线程/定时器/墙钟；纯测试覆盖全部判定与公式，无头测试用 fake 端口验证重开/超时/禁止重放；真实窗口丢失/崩溃/重登由 P022/P147 实机验证，本包**未实机**。
## 2. 上下文（只读）
- `C02 §3/§4/§6`（收据/丢失/重建/可用量、`RTS-RES-*`）、`C03 §3/§6/§7/§9`（会话状态、让出、`RTS-INT-*`、不重放/不丢光标）、`C01 §3/§4`（恢复只核对、未确认隔离、`RecoveryReport`）、`05 §5`（预留/收据唯一事实）；`02 §6.3/§7/§14`、`04 §3.2/§4`、`09` ADR-06/07/17、`index/packages.csv` P049 行。
- 上游：**P022** 触发恢复并消费未确认/需核对项；**P033/P041** 提供会话/窗口读回（新 `openSeq`、只读重开，不点击）；**P042** 执行转移并落盘意图/收据/已发送步/基线；**P043** 编排取存；**P048** 窗口证据/诊断入口；**P010** 事件入口；**P017** 账本只由 P042 写。下游 P073/P074 在确认后重算，P141 用故障注入回放本包场景。
- 依赖接缝：`TransferRecoveryRecord` 由 P042/P043（或 P022 恢复适配）从已有意图/收据记录装配（每步至多一张最终收据、已发送步集合、起始基线快照）；若 P042 未持久化基线/已发送集合，则已发步只能判 `UNCONFIRMED`、未发步判 `NOT_SENT`，不得用当前库存猜；连已发送集合都无来源时停报 `BLOCKED`，不改契约/不造新存储。P041 若无“只读重开并读回”的可用入口（`InteractionPort.open/read` + `StorageService.snapshot` 组合或等价），停报 `BLOCKED`，不绕过 `InteractionPort` 直接调 MC。不读旧 `Transfer*`/旧恢复/旧窗口源码。
## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/transfer/recovery/
  TransferRecoveryPolicy.java TransferRecoveryRecord.java TransferRecoveryBaseline.java TransferStepVerdict.java StepReconciliation.java TransferRecoveryStatus.java RecoveryNextAction.java TransferRecoveryRequest.java TransferRecoveryReport.java TransferRecoveryDiagnostic.java TransferRecoveryPlanner.java package-info.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/recovery/
  TransferRecoveryReadStatus.java TransferRecoveryReadOutcome.java TransferRecoveryAccess.java TransferRecoveryPhase.java TransferRecoveryOutcome.java TransferRecoveryHandle.java TransferRecoveryCoordinator.java RecoveryEvidenceMapper.java package-info.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/recovery/
  TransferRecoveryPlannerTest.java TransferReconciliationBaselineTest.java TransferRecoveryDecisionTest.java TransferRecoveryBoundaryTest.java
src/test/java/com/gtnhrts/rts/automation/storage/recovery/
  TransferRecoveryCoordinatorTest.java TransferRecoveryReopenTest.java TransferRecoveryNoReplayTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.storage.recovery.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.storage.recovery.lang
```
- 语言片段只含 `rts.automation.storage.recovery.*` 键，双语言同键、UTF-8 无 BOM；不改其它 `rtslang/*.lang`/旧语言/配置/文档；禁止改 `build.gradle.kts`/P010/P017/P022/P033/P041/P042/P043/P048/`api.*`/旧源码/CI，禁止在 `rtsAutoCore` import MC/Forge/旧 `com.gtnhrts.*` 或 `automation.*`，禁止新增错误码/API/存储格式。
## 4. 契约与类型
引用不重定义：`api.storage.StorageSnapshot/StorageRef/SlotRef/Confidence`、`api.storage.TransferPlan/TransferStep/TransferReceipt/ReceiptState`、`api.resource.ResourceKey/Unit`、`api.world.Observation`、`api.core.RecoveryReport`；`automation.interact.diag.*`（P048，仅自动化层）。

| 类型（纯层 `autocore.transfer.recovery`） | 关键字段/方法 | 语义 |
|---|---|---|
| `TransferRecoveryPolicy` / `TransferRecoveryBaseline` | 策略 `maxSteps, reopenTimeoutTicks, maxReopenAttempts`（`standard()=256/100/2`，全 `>0`）；基线 `capturedAtTick, source, dest`（`StorageSnapshot`，可空） | 转移开始/上次确认点的两端基线；空表示未持久化基线，不得猜；非法策略 `IllegalArgumentException` |
| `TransferRecoveryRecord` | `intentId, plan, baseline, receipts, sentSteps, lastProgressTick` | 每步至多一张最终收据；`receipts` 的 `stepIndex` 必须已发送且在范围内，key/unit/requested 与步骤一致；`sentSteps` 为已发送步集合；结构非法 `IllegalArgumentException` |
| `StepReconciliation` | `CONFIRMED, PARTIAL, LOST, NOT_SENT, UNCONFIRMED` | 每步唯一判定；`LOST` 仅表示“确认离开来源未到目的、待 P022 核对” |
| `TransferStepVerdict` | `stepIndex, state, requested, confirmed, lost, unconfirmed, retryable, diagnosticCode, evidence` | 不变量 `requested = confirmed+lost+unconfirmed+retryable`，各项 `>=0`；`evidence` 为稳定证据键（快照 tick/收据 id/差异码），不含坐标/物品自由文本 |
| `TransferRecoveryStatus` / `RecoveryNextAction` | 状态 `RECONCILED, PARTIAL, NEEDS_ATTENTION, NOTHING_TO_RECOVER`；动作 `NONE, REREAD_THEN_NEW_PLAN, AWAIT_PLAYER_ATTENTION` | 仅 `PARTIAL/NOTHING_TO_RECOVER` 且 `newPlanAllowed=true` 时可重读后新计划；`NEEDS_ATTENTION` 交 P022 |
| `TransferRecoveryRequest` | `record, sourceNow, destNow, nowTick` | `nowTick>=record.lastProgressTick`；`sourceNow/destNow` 可空（读取失败）；不可变 |
| `TransferRecoveryDiagnostic` / `TransferRecoveryReport` | 诊断 `code, messageKey, args`；报告 `recoveryId, intentId, status, verdicts, diagnostics, nextAction, newPlanAllowed, retryableStepIndexes, observedAtTick` | `recoveryId=intentId+"@"+nowTick+":"+srcObserved+"/"+dstObserved`；`verdicts` 与 `plan.steps` 等长且有序；`retryableStepIndexes` 只含 `PARTIAL/NOT_SENT` 且 `retryable>0` |
| `TransferRecoveryPlanner` | `reconcile(TransferRecoveryRequest)` | 无状态、确定性、`@AnyThread`（只读不可变输入）；不读时钟/世界/账本；结构非法 `IllegalArgumentException`；`steps>maxSteps` 返回 `NEEDS_ATTENTION` + `RTS-RES-015`、空 `verdicts`、`newPlanAllowed=false`，不崩溃 |
| 类型（自动化层 `automation.storage.recovery`） | 关键字段/方法 | 语义 |
|---|---|---|
| `TransferRecoveryReadStatus` / `TransferRecoveryReadOutcome` / `TransferRecoveryAccess` | 状态 `PENDING, READ, OPEN_FAILED, WRONG_WINDOW, WINDOW_LOST, TIMEOUT, UNSUPPORTED`；结果 `status, snapshot, reasonCode, sessionId, evidence(WindowEvidence), messageKey`；端口 `read(StorageRef, long nowTick)`、`abort(StorageRef)` | `read` 非阻塞、每次至多推进一步；`READ` 时 `snapshot` 非空；失败尽量带 C03 `RTS-INT-*` 与 P048 证据；由 P041/P033/P034–P037 装配的只读重开适配器实现：新会话/新 `openSeq` 打开并读回，**不发送点击**；`abort` 只收尾自己打开的读会话，不关玩家窗口 |
| `TransferRecoveryPhase` / `TransferRecoveryOutcome` | 阶段 `IDLE, READING_SOURCE, READING_DEST, RECONCILING, DONE, NEEDS_ATTENTION, FAILED, CANCELLED`；结果 `phase, report, diagnosticCodes, needsAttention, newPlanAllowed, lastInteractionDiag` | `FAILED` 仅结构性/依赖失败；`NEEDS_ATTENTION` 与报告状态一致；`report` 终态非空（`FAILED` 可空） |
| `TransferRecoveryHandle` / `TransferRecoveryCoordinator` / `RecoveryEvidenceMapper` | Handle：`intentId, phase, tick(nowTick), outcome(), cancel()`；Coordinator：构造 `(access, InteractionDiagRecorder, policy)`、`begin(record, nowTick)`；Mapper：`toDiagFacts(...)`、`toDiagnosticReport(...)` | `@MainThread`；单个活动句柄；同 `intentId` 重复 `begin` 返回原句柄，活动期不同 `intentId` 抛 `IllegalStateException`；终态后再 `begin` 新句柄；读失败/证据交 P048 `Recorder`（同 tick 同键去重），计划诊断映射为 P010 事件草稿，不读世界/不写事件文件 |
## 5. 实现规格
- **输入输出与核对公式（纯层 `Request→Report`，按步骤 index 顺序消耗增量，避免重复计数）**：快照可用 = 非空、`storageId` 等于该端 `StorageRef.id`、`Confidence∈{CONFIRMED,OBSERVED}`、`observedAt` 位于 `[record.lastProgressTick, nowTick]`；不可用→该端未知，相关步不得推断。槽位初值取基线快照（未列槽在 `CONFIRMED` 快照按 0，否则未知）；本轮值取新快照；逐槽 `sourceDrop=max(0, baseline-now)`、`destRise=max(0, now-baseline)` 放入剩余增量表，每步按顺序消耗（上限 `requested`）。无最终收据或收据为 `UNCONFIRMED` 的已发步：`confirmed=min(requested, sourceDrop, destRise)`、`lost=min(requested-confirmed, max(0, sourceDrop-confirmed))`、`unconfirmed=requested-confirmed-lost`；`destRise>0 && sourceDrop==0` 不确认，记 `RTS-RES-017` 并保持 `unconfirmed`。有最终收据的步：`CONFIRMED→confirmed=requested`；`PARTIAL→confirmed=收据 confirmedAmount、retryable=requested-confirmed`；`LOST→confirmed=收据 confirmedAmount、lost=收据 lostAmount、retryable=requested-confirmed-lost`；`CANCELLED→NOT_SENT`；收据 `UNCONFIRMED` 按无最终收据处理。未发送步：`NOT_SENT`、`retryable=requested`。收据终态不因新快照“变少”而回退（他人取走不反证已到账）；新快照只用于无终态收据的步与核对，不覆盖已确认收据。
- **判定与状态**：`state`：未发送→`NOT_SENT`；`confirmed==requested`→`CONFIRMED`；`unconfirmed>0`→`UNCONFIRMED`；`confirmed==0 && lost>0`→`LOST`；否则 `PARTIAL`。`needsAttention`=任一 `unconfirmed>0` 或 `lost>0`（含 `PARTIAL` 中的损失）。`freshGood`=两端快照均可用；`newPlanAllowed`=无 `unconfirmed/lost` 且存在 `retryable>0` 且 `freshGood`。状态：任一 `unconfirmed>0` 或 `lost>0` → `NEEDS_ATTENTION`；否则 `retryable>0 && !freshGood` → `NEEDS_ATTENTION`（先重读）；否则全部 `CONFIRMED` → `RECONCILED`；否则 `sentSteps` 为空 → `NOTHING_TO_RECOVER`；否则 `PARTIAL`。动作：`NEEDS_ATTENTION`→`AWAIT_PLAYER_ATTENTION`；`retryable>0 && freshGood`→`REREAD_THEN_NEW_PLAN`；否则 `NONE`。`retryableStepIndexes` 升序；**不生成任何点击/`opId`/`planId`**；旧 `planId` 永不复用。
- **重开核账状态机（自动化层）**：`IDLE→READING_SOURCE→READING_DEST→RECONCILING→DONE|NEEDS_ATTENTION`；任一读取无法完成且重试耗尽→仍进入 `RECONCILING`（以空快照判）并落 `NEEDS_ATTENTION`；结构性/依赖失败→`FAILED`；`cancel()`→`CANCELLED`。`begin` 后首个 `tick` 开始 `read`；`PENDING` 时同 tick 不再调用、下一 tick 继续，累计 tick 超过 `reopenTimeoutTicks` 视为一次失败；失败（`OPEN_FAILED/WRONG_WINDOW/WINDOW_LOST/TIMEOUT/UNSUPPORTED`）计一次尝试并交 P048 记录证据，`attempts<maxReopenAttempts` 则下 tick 由 access 用新会话/新 `openSeq` 重试（同一只读目的，不是重放点击）；耗尽后该端按不可用继续。`source` 与 `dest` 为同一 `StorageId` 时只读一次并共用快照（槽位各自增量，不重复打开）。`nowTick==lastTick` 的重复 `tick` 不推进/不重复 emit；终态 `tick` 为空操作返回同一结果；`outcome` 只在终态后非空（或 `CANCELLED` 返回已得部分）。`cancel` 调 `access.abort` 收尾在读存储，不再进入后续阶段。
- **证据/诊断**：读失败、窗口丢失、错误窗口、超时由 `RecoveryEvidenceMapper` 交 P048 `InteractionDiagRecorder.record`（`phase=OPEN/CLOSE`，带 `WindowEvidence`/收据；`observedAtTick` 用当前 tick；P048 同键去重，避免同 tick 重入刷屏）；规划诊断只用 C02/C03 已有码：未知观察 `RTS-RES-001`、身份/槽位不符 `RTS-RES-005`、未确认被当确认/需重放 `RTS-RES-011`、丢失或两端不一致 `RTS-RES-012`、重建不一致/结构超限 `RTS-RES-015`、现场与预留/收据不一致 `RTS-RES-017`；窗口类 `RTS-INT-005/006/007` 由 P048/读取层带出；任务/恢复层码 `RTS-CORE-009/010/012` 交 P022 映射。不新增错误码；需要新码→ `BLOCKED`。语言键 `rts.automation.storage.recovery.*` 只覆盖本包 `messageKey`（如 `diag.unconfirmed`、`diag.lost`、`diag.readFailed`、`diag.recordLimit`、`diag.baselineMissing`）。
- **线程/幂等/错误**：纯 planner `@AnyThread` 只读不可变入参、同输入同报告；Coordinator/Handle/Access/P048 Recorder `@MainThread`，不建线程/定时器、不 sleep/阻塞等待、不读墙钟、不网络/磁盘；`tick` 每次至多一次 `read` 调用/端；同 tick 重入与终态重入无副作用；`begin` 同 `intentId` 幂等返回；`cancel` 幂等。结构非法（空 `intentId`、步骤不连续、索引/金额为负、收据重复/越界/未发送、key 不符、基线 storage 与 plan 不符、时钟回退）→ `IllegalArgumentException` 且不产生报告/不 emit；`TransferRecoveryRecord`/`Request` 的不可变校验在任何状态修改前完成。
- **依赖缺口**：P042/P043 无法提供每步最终收据/已发送步/基线、P041/P033 无只读重开读回入口、P048/P022 接口不匹配、C02/C03 码义变化 → 按 `04 §5.4` 报 `BLOCKED/NEED_SHARED_CHANGE`，不改契约/不直接调 MC/不写账本。
## 6. 边界条件表（12 条；纯层 + 无头各覆盖）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 窗口丢失、收据 `UNCONFIRMED`、两端快照有效（基线 5/0→今 0/5，请求 5） | `CONFIRMED`，`RECONCILED`，`nextAction=NONE`，`newPlanAllowed=false`；不点击 | `TransferReconciliationBaselineTest`、`TransferRecoveryReopenTest` |
| 2 | 收据 `PARTIAL` 3/5、两端有效（源-3/目的+3） | `PARTIAL`，confirmed=3、retryable=2；`newPlanAllowed=true`、`nextAction=REREAD_THEN_NEW_PLAN`；不产生 `ClickOp`/旧 `opId` | `TransferRecoveryPlannerTest`、`TransferRecoveryNoReplayTest` |
| 3 | 已发无收据、源-5/目的+0（请求 5） | `LOST`，lost=5；`NEEDS_ATTENTION`、`AWAIT_PLAYER_ATTENTION`；仅建议 P022 核对，不自动 `markLost`、不重试 | `TransferRecoveryPlannerTest`、`TransferRecoveryNoReplayTest` |
| 4 | 已发 `UNCONFIRMED`、源-2/目的+0（请求 5） | `UNCONFIRMED`，lost=2、unconfirmed=3；`needsAttention=true`；不把未确认余量算可重试 | `TransferReconciliationBaselineTest` |
| 5 | 无基线、已发无收据、快照有效 | 该步 `UNCONFIRMED`=requested，诊断 `RTS-RES-001`；不从当前库存猜；不重放 | `TransferRecoveryBoundaryTest` |
| 6 | 快照 `UNKNOWN/STALE`、storage id 不符或 obs 早于 `lastProgressTick` | 不推断；已发无终态收据步 `UNCONFIRMED`，诊断 `RTS-RES-001/005`；`newPlanAllowed=false` | `TransferRecoveryBoundaryTest` |
| 7 | 收据 `CONFIRMED` 5，新快照目的端少了 2（他人取走） | 仍 `CONFIRMED` 5，不降级、不补发、不报丢失；已确认收据优先 | `TransferRecoveryPlannerTest` |
| 8 | 重开读取失败（`PENDING→WINDOW_LOST/TIMEOUT`），尝试耗尽 | 每次失败交 P048 记录；尝试 `<=maxReopenAttempts`、超时 `<=reopenTimeoutTicks`；耗尽后按不可用核对，`NEEDS_ATTENTION`；不无限重试 | `TransferRecoveryReopenTest`、`TransferRecoveryCoordinatorTest` |
| 9 | 任意可重试/未确认/丢失结果 | 结果不含 `ClickOp`/`opId`；无旧 `planId` 复用；`retryableStepIndexes` 仅提示 P042 重读后新建计划/新 `opId` | `TransferRecoveryNoReplayTest` |
| 10 | 收据 `PARTIAL` 2/5 + 源-5/目的+2 | confirmed=2、lost=3、retryable=0；`NEEDS_ATTENTION`、`newPlanAllowed=false`、诊断 `RTS-RES-012`；不自动补 3 | `TransferReconciliationBaselineTest` |
| 11 | `source` 与 `dest` 同一 `StorageId`（槽位间转移） | 只读一次并共用快照；按槽位增量判定，不重复开窗/不重复计数 | `TransferRecoveryCoordinatorTest` |
| 12 | 同 tick 重复 `tick`/终态 `tick`/`begin` 同 `intentId`/`cancel`/非法记录 | 无额外读取/emit、结果相等；同 `intentId` 返回原句柄；取消只中止读、不关玩家窗口；结构非法 `IllegalArgumentException` 无副作用；`FAILED` 不产半成品报告 | `TransferRecoveryCoordinatorTest`、`TransferRecoveryBoundaryTest` |
## 7. 施工步骤
1. 读 C02/C03/C01 与 P022/P033/P042/P043/P048 落盘说明，确认收据/基线/已发送步来源与只读重开入口；缺项按 §2 报 `BLOCKED`，不改契约。
2. 写纯层类型/`TransferRecoveryPlanner`（公式/判定/状态/诊断）与 4 个纯测试；先固定“收据优先、未确认不推断、旧 plan/op 不复用”。
3. 写 `TransferRecoveryAccess`/`ReadOutcome`/`Coordinator`/`Handle`/`RecoveryEvidenceMapper` 与 3 个无头测试（fake access 覆盖 PENDING/超时/错误窗口/禁止点击/同存储只读一次）；写双语言键；跑 §8 与 `r2Check`；实机项交 P022/P147。
## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.transfer.recovery.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.recovery.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；纯 4 类 + 无头 3 类全绿、0 failed；`rtsAutoCore` 零 MC/Forge/旧 `com.gtnhrts.*`/`automation.*` import；自动化层包内零 `net.minecraft.*`、零 `ClickOp` 构造；语言键双语言配对。**实机：未做**（真实窗口丢失/崩溃/重登/重开由 P022/P141/P147 按 `04 K10` 实机验证，不用无头测试冒充）。
## 9. GitHub 交付
- 分支 `pkg/P049-transfer-recovery`（从含 P022/P033/P042/P043/P048 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-transfer): add transfer recovery reconciliation`、`test(r2-transfer): cover no-replay and reopen reconciliation`；不 force push、不自行合并。PR 标题 `[P049] 转移中断、窗口丢失与崩溃后核对`；标签 `r2` `wave-2` `priority-p1` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2`：核对公式与状态表、基线/收据来源、只读重开不点击的证据、禁止重放断言、测试输出、未实机、与 P022/P042/P048 接缝。
## 10. 红线与回执
- 红线：只写 §3；不改 C02/C03/C01、P010/P017/P022/P033/P041/P042/P043/P048、旧源码/构建/CI；不发点击/不复用旧 `opId`/`planId`/不写账本/不改任务/不撤单/不关玩家窗口/不抢控制；不新增 API/错误码/持久化格式/存储键；纯层无 MC/旧代码；自动化层不直接调 MC/`Container`/`InteractionPort`（只经 `TransferRecoveryAccess`）；无静态可变/无后台线程；不写团队/服务端。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；实机未做；偏离（无/列表）；未解决（P042/P043 基线/已发送步字段与装配点、P041 只读重开入口、P022 对 `NEEDS_ATTENTION` 的消费、P048 证据装配）；给后继：`TransferRecoveryPlanner.reconcile`、`TransferRecoveryRecord`、`TransferRecoveryCoordinator.begin/tick`、`TransferRecoveryOutcome.report/newPlanAllowed/retryableStepIndexes`、`TransferRecoveryAccess`。
