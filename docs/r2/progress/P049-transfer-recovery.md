# P049 · 转移中断、窗口丢失与崩溃后核对 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P042/P043 durable recovery facts, P041 read-only Access adapter, P022 report mapping) · 已合入本地 `rewrite-v2` @ `2fc3848e`**（最终clean分支 `pkg/P049-transfer-recovery @ 2173c663`，基97f40b03并rebase到aa990ca6；提交 `b1d1a7b2` feat/`2173c663` docs；2026-12-26 14:45 总控复核合入；最新含P129/P123等120包主线 fresh ASCII镜像实际 `compileRtsAutoCoreJava compileRtsAutomationJava compileRtsAddonsJava compileRtsPureTestJava r2Check --no-daemon` BUILD SUCCESSFUL2m12s，**2470 PASSED/0 FAILED** = 纯1272（既有1237+P04921：TransferReconciliationBaselineTest5/TransferRecoveryBoundaryTest6/TransferRecoveryDecisionTest5/TransferRecoveryPlannerTest5；并含P12314；299套件bad0）+ r2Test1198（既有1143+P04914：TransferRecoveryCoordinatorTest5/NoReplayTest4/ReopenTest5；并含P12341；全部bad0；P016 ArchUnit/语言/源规则全绿）；与豆沙旧基一致无回归。相对合并基线31路径全新增仅P049=autocore.transfer.recovery12生产（Policy/Baseline/Record/Verdict/StepReconciliation/Status/NextAction/Request/Report/Diagnostic/Planner/package-info）+automation.storage.recovery9生产（ReadStatus/ReadOutcome/Access/Phase/Outcome/Handle/Coordinator/RecoveryEvidenceMapper/package-info）+en/zh lang+pure4类21+r2 3类14+交接；无API/P042/P043/P022/P033/P041/P048/P049/build/CI/旧码/他包修改。**实现**：纯层收据优先/基线/步骤对账/不降级/状态动作/顺序消耗/不重放公式独立完整；真实P048 InteractionDiagRecorder映射但不改；P041只读重开经host Access适配read/poll/close；**caveat保留**：真实P042 TransferRun仅封存终态收据不公开sentSteps/起始两端基线/未终态在途记录，P043不公开持久恢复事实，P049必须由host注入TransferRecoveryRecord/baseline/receipts/sentSteps证据，缺证据不猜不证明未发步，真实production恢复核账fail-closed记NEED_SHARED_CHANGE(P042/P043/P049/P020)；P041 Access真实server ack/窗口打开/实机未测仍BLOCKED_MC_TEST_HARNESS；不重放点击/不自动回滚重试/不把未确认当PARTIAL或成功；不造第二套实时执行/不改他包；未实机/未打包/无独立reviewer仅总控复核。
- 执行者：豆沙；分支/worktree `pkg/P049-transfer-recovery` @ `.agents/worktrees/P049-transfer-recovery`，创建基线 `rewrite-v2 @ 97f40b03`（含 P042/P043/P048/P066/P068/P070 等），实现已无冲突 rebase 至最终验证基线 `aa990ca6`（含 P063/P129）；实现/文档提交见 git log 与最终回执。
- 写集严格按 P049 §3（31 新路径，无修改）：纯 `autocore.transfer.recovery` 12（Policy/Baseline/Record/Verdict/StepReconciliation/Status/NextAction/Request/Report/Diagnostic/Planner/package-info）；automation `automation.storage.recovery` 9（ReadStatus/ReadOutcome/Access/Phase/Outcome/Handle/Coordinator/RecoveryEvidenceMapper/package-info）；纯测4（Planner5、ReconciliationBaseline5、Decision5、Boundary6 = **21 @Test**）；r2测3（Coordinator5、Reopen5、NoReplay4 = **14 @Test**）；en_US/zh_CN `automation.storage.recovery.lang` 各5同键；本交接。不改 API/P042/P043/P048/P022/P041/P033/build/旧码/他包。

## 1. 已实现

### 纯层（无 MC/线程/墙钟/IO）
- `TransferRecoveryPolicy.standard()`=maxSteps256/reopenTimeoutTicks100/maxReopenAttempts2；`TransferRecoveryBaseline.capturedAtTick,source,dest`（source/dest/整 baseline 可空=未持久化，不猜）。
- `TransferRecoveryRecord(intentId,plan,baseline,receipts,sentSteps,lastProgressTick)`：要求 intentId非空≤128、receipts step唯一且已发送、key/unit/requested 与计划步一致、sentSteps在范围、baseline快照id匹配端；构造复制不可变，结构非法 IAE。
- `TransferRecoveryRequest(record,sourceNow,destNow,nowTick)` 拒绝时钟回退；`TransferStepVerdict` 不变量 `requested=confirmed+lost+unconfirmed+retryable` 全非负、诊断码既有码/稳定 evidence 键值无控制符；`TransferRecoveryReport` 校验 verdict 顺序/retryable索引仅 PARTIAL/NOT_SENT且retryable>0；`TransferRecoveryDiagnostic` 键前缀 `rts.automation.storage.recovery.`。
- `TransferRecoveryPlanner.reconcile` 纯只读、重复调用同输入同报告、**不产生 ClickOp/opId/新 planId/账本写入**：
  - 快照可用严格=非空、storageId等于计划端点、Confidence CONFIRMED/OBSERVED、observedAt∈[lastProgressTick,nowTick]；baseline 快照须可用且 capturedAtTick≤lastProgress。未知/过期不推断。
  - 逐槽按 key/slot 计算 baseline−now 的 sourceDrop/now−baseline 的 destRise 剩余表，按 steps index 顺序最多消耗 requested，避免同一槽/多步重复计数；同 StorageId 不同槽也按槽处理。
  - 终态收据优先：CONFIRMED=requested 不因后续他人取走而降级；PARTIAL confirmed=收据量，若 fresh baseline 可见 source消耗超过 max(confirmed,dest入库) 则追加 lost（封顶 requested−confirmed），其余 retryable；LOST 保留收据 confirmed/lost 与 retryable；CANCELLED→NOT_SENT/retryable；UNCONFIRMED收据按无终态收据推断。
  - 已发无终态收据：fresh baseline 时 `confirmed=min(req,sourceDrop,destDrop)`、`lost=min(req-confirmed,max(0,sourceDrop-confirmed))`、`unconfirmed=req-confirmed-lost`；`sourceDrop==0 && destRise>0` 不确认，保持全 unconfirmed 并记 `RTS-RES-017`。未发送→NOT_SENT/retryable=requested不推断。
  - 判定：全 CONFIRMED→RECONCILED；任何 unconfirmed/lost→NEEDS_ATTENTION/AWAIT_PLAYER_ATTENTION/newPlan=false；否则 retryable>0但 fresh 不双端可用→NEEDS_ATTENTION；否则 sentSteps 空→NOTHING_TO_RECOVER；否则 PARTIAL。仅无 unconfirmed/lost 且 retryable>0 且 fresh双端可用才 newPlanAllowed=true/next=REREAD_THEN_NEW_PLAN；retryableStepIndexes 仅 PARTIAL/NOT_SENT 且 retryable>0 升序。
  - 超 policy.maxSteps 返回 NEEDS_ATTENTION、空 verdicts、`RTS-RES-015` diag.recordLimit、newPlan=false，不崩。报告 recoveryId=`intentId+"@"+nowTick+":"+sourceObserved+"/"+destObserved`。

### automation 层（只经注入端口）
- `TransferRecoveryAccess` 仅 `read(StorageRef,long)` / `abort(StorageRef)` 只读端口；`TransferRecoveryReadOutcome` 状态 PENDING/READ/OPEN_FAILED/WRONG_WINDOW/WINDOW_LOST/TIMEOUT/UNSUPPORTED，READ必须带snapshot、其他不带；无 click/replay 方法。
- `TransferRecoveryCoordinator(access, InteractionDiagRecorder, policy)` + `TransferRecoveryHandle`：`begin(record,nowTick)`、`handle.tick(nowTick)`/`coordinator.tick(handle,nowTick)`、`handle.cancel()`、phase/tick/outcome() Optional。
  - 单 active handle：同 intentId 重复 begin 返回原句柄；另一 intent active 抛 ISE；terminal 后可新 begin。首次 tick 开始 source read；source READ 后下一 tick 读 dest；同一 StorageId 只读一次并共享 snapshot。每 tick/端点至多一次 read，无可用时 PENDING 不忙等。
  - 失败 OPEN_FAILED/WRONG_WINDOW/WINDOW_LOST/TIMEOUT/UNSUPPORTED 计一次尝试，交 P048 `InteractionDiagRecorder.record`（失败原因映射；无可用证据时降级通用 WINDOW_NOT_CONFIRMED 仍记录，不让 P048 矛盾失败丢审计），记录恢复稳定码并保留 lastInteractionDiag；attempts<maxReopenAttempts 时下一 tick 重试本次只读读取，耗尽后该端快照=null继续对账。PENDING 累计超过 reopenTimeoutTicks 按一次失败；同 tick 重入/终态后 tick 无副作用、不再 read/emit。
  - 两端处理/耗尽后 RECONCILING 用纯 Planner 产报告；NEEDS_ATTENTION→phase NEEDS_ATTENTION，否则 DONE；`TransferRecoveryOutcome` 仅终态提供，含 report、filtered稳定码、needsAttention、newPlanAllowed、lastInteractionDiag；依赖抛异常→FAILED 无报告、不重试。
  - cancel 仅在 READING_SOURCE/DEST 调用 access.abort(当前ref)，终态幂等 CANCELLED 返回已得 part；不关玩家窗、不点击。`RecoveryEvidenceMapper` 用真实 P048 `InteractionDiagFacts/Factory/Recorder` 映射失败，P048 报告 actions空/exportRef null/taskId null；同键 P048 去重。

## 2. 验证

- 纯定向：`rtsPureTest --tests "com.gtnhrts.rts.test.autocore.transfer.recovery.*"`：Planner5+ReconciliationBaseline5+Decision5+Boundary6=**21/21 PASSED**。
- r2定向：`r2Test --tests "com.gtnhrts.rts.automation.storage.recovery.*"`：Coordinator5+Reopen5+NoReplay4=**14/14 PASSED**（真实 P048 Recorder/Factory/Policy + fake Access，真实 P042 TransferReceipt 值）。
- 整树（fresh ASCII镜像同步完整源，未实机/未打包）：最终 rebase `aa990ca6` 后 `r2Check --no-daemon --console=plain` **BUILD SUCCESSFUL in 1m51s exit0**：`rtsPureTest` **292 suites / 1258 tests / 0/0/0**；`r2Test` **250 suites / 1157 tests / 0/0/0**；合计 **2415 PASSED / 0 FAILED**，相对最终 rebase 基线2380/0净增35（纯21+r2 14），P016 ArchUnit/语言/源规则全绿。中间 rebase `ca75f28b` 自验 **2399/0**（纯291套件1256+r2Test1143，2m31s）；创建基线 `97f40b03` 自验 **2382/0**（纯288套件1239+r2Test1143，2m7s），均一致无回归。

## 3. 如实缺口/偏离（必须知悉）

1. **durable recovery facts NEED_SHARED_CHANGE（P042/P043/P020）**：真实 P043 已落盘 flow 共 `TransferStepRunner`/orchestrator，但未新增持久化 `TransferRecoveryRecord`；真实 P042 `TransferRun.receipts()` 只公开已封存收据，不公开 `sentSteps`、起始两端 `StorageSnapshot`、未终态在途记录/可恢复持久化存储；`StorageSnapshot` 也不是其公开字段。P049 按 §3 只接收显式注入的 `TransferRecoveryRecord`（intentId/plan/baseline/receipts/sentSteps/lastProgressTick），**不猜未记录事实、不自造第二套执行/存储**。生产调用方必须由 P042/P043/P022 持久化 owner 提供这些记录；缺时纯 Planner/Coordinator 可用注入证据正确核对，但不能声称能从现有 P043/P042 自动恢复真实崩溃现场。
2. **Access 真实 adapter 未落盘**：§3 automation 只含接口，没有真实 P041/P033/P034–P037 adapter 文件；仓库现有 `TransferRecoveryAccess` 仅接口与 fake r2测。真实实现须由集成层用新会话/新 openSeq 只读打开并读回，不能重放旧 opId/点击/关玩家窗；当前未实机，真实 server ack/崩溃数据按 `BLOCKED_MC_TEST_HARNESS`。
3. **P022/P010/P048 下游装配未接**：P048 `InteractionDiagRecorder` 已真实消费；P010 事件 emitter、P022 RecoveryReport/任务隔离、账本映射（markLoaded/confirm/markLost）不在 P049 写集，未改、未自动调用；报告只给 `NEEDS_ATTENTION`/`newPlanAllowed`/`retryableStepIndexes`，不自动重试/回滚/确认/写账本。
4. PARTIAL 收据派生 lost 依赖 fresh baseline可读且 source实际下降超过目的入库；若新观察缺失只保持收据 confirmed/lost/retryable，不降级终态收据也不猜损失。UNCONFIRMED 收据只有当 fresh 双端增量匹配时才可结为 CONFIRMED（表 case1）；物理只降来源/目的不增按 lost/unconfirmed隔离，不转成功。多槽同 key 按 slot 分组求和；不处理 NBT/流体单位转换（只消费 C02 ResourceKey/Unit 与 StorageEntry精确值）。
5. PENDING 超时阈值按 `nowTick-phaseStartTick > reopenTimeoutTicks`；失败后下一 tick访问，不睡眠/线程；PENDING不产 P048事件，超时转 TIMEOUT 才记录。P048无证据/无法分类时 mapper 降级通用 RTS-INT-004（P048审计记录优先，不伪精确窗口码）；真实 evidence 可用时 P048自行自然分类。
6. 未改 P042/P043/P048/P041/P033/P022，无新错误码/API/账本/持久格式；无真实 MC/世界/网络/线程/实机；未打包、无独立 reviewer。

## 4. 给后继/实机步骤

- P042/P043/P020：持久化每 intent 的 plan快照、起始两端 baseline（含storageId/slots/key/confidence/observedAt）、sentSteps、已封存收据/未终态状态、lastProgressTick，提供装配 `TransferRecoveryRecord`；真实崩溃/重登后从该记录构造请求交给纯 Planner/Coordinator。
- P041/P033/P034–P037：实现 `TransferRecoveryAccess` 新会话/新 openSeq 只读读回（不点击、旧 opId 不复用、失败只 abort 自己会话）。
- P022/P010：消费 `NEEDS_ATTENTION`/新计划提示/稳定诊断并做人工核对；禁止自动重放旧点击或把 unconfirmed 当到账。真实窗口丢失/被抢/服务端拒绝/回滚/线程主循环/重登未实机，交 P147 按 04 K10 验证。
