# P021 · 任务调度器、指令网关与 tick 预算 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `2a5f179`**（最终 clean 分支 `pkg/P021-task-scheduler @ c8269e5`，含初版 `45ade14`/`78c3dd4`/`473522a` + a117 生命周期补丁 `277aff5`/`8dedfcd`/`c8269e5`；2026-12-24 22:14 总控复核合入；独立 ASCII 镜像在含 P023/P018 addendum/P016 ArchUnit 门禁的最新主线运行 `r2Check --no-daemon` BUILD SUCCESSFUL 1m51s，**498 PASSED / 0 FAILED** = 纯测试469（既有447 + P021新增22：SingleInstructionGate3/SchedulerTick5/SchedulerFairness4/SchedulerPauseYield10；111纯测试套件bad0）+ r2Test29；与年糕自验22/22、整树498/0一致无回归。**a117 缺口已补并验证**：C01 TaskDriver 的 onStart/onCancel 生命周期回调已落地，onStart 每任务首次激活前恰一次并在任何 onTick 前、onCancel 进入 CANCELLED 后恰一次覆盖外部取消/父级联、onResume 仅在真正取得租约继续运行后一次；回调异常统一012隔离+CAS NEEDS_ATTENTION，不崩不重试；新增6回归覆盖顺序/异常/取消级联。`TaskSchedulePort.default onInstructionTerminal` 保留为P021自有默认兼容扩展、adapter override 清P018 active并按裁决隔离清理失败。预算只 defer 非active RUNNING等披露接受；**无独立reviewer，仅总控复核，不虚称APPROVE；未实机/未打包/未改版本**）
- 分支 / worktree：`pkg/P021-task-scheduler` @ `.agents/worktrees/P021-task-scheduler`
- 基线：已 rebase 最新 `rewrite-v2@90446b3`（含已合入 P023 task-diagnostics、P018 scheduler-seam addendum `bc744d6`、P016 ArchUnit/CI、P019/P020/P017/P025/P029/P143/P145 等）
- 执行者：年糕（dsh-3）
- 前置阻塞处置：初次读契约发现 P018 缺 `bindContext/waitInfo/mark* /deliverRecover` → 报 `BLOCKED(P021,P018)`；总控批准方案A，年糕先交独立 `pkg/P018-scheduler-seam @ 3b91cc0`，已合入 `bc744d6`；随后本分支同步继续。

## 实际写集

- 新增 `src/rtsCore/java/com/gtnhrts/rts/core/sched/` **15 文件**：P021 §3 的 14 文件（`package-info`、`SchedCodes`、`SchedulerConfig`、`AutoRunGate`、`TaskSchedulePort`、`InstructionAdmission`、`AdmissionResult`、`SingleInstructionGate`、`TurnOrder`、`WakeupSet`、`TickBudget`、`SchedulerSnapshot`、`SchedulerTickResult`、`TaskScheduler`）+ 总控授权的 `TaskRuntimeScheduleAdapter`（只 import P018 公开类与本包类型）。
- 新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/sched/` 4 文件：`SingleInstructionGateTest` 3、`SchedulerTickTest` 5、`SchedulerFairnessTest` 4、`SchedulerPauseYieldTest` 10（原4+生命周期回归6）= **22 @Test**（内嵌确定性 harness/驱动/InstructionHandler/MemoryLog，不新增 testkit 文件）。
- 新增本交接 + README 状态/证据。未改 API/P009/P012/P018/P019/P020/构建/语言/版本/其它包。

## 实现摘要

- **`SingleInstructionGate`**：`beginTick` 重置本 tick；固定顺序校验 task 存在且 RUNNING/revision匹配、同任务本 tick 已申请、非 AUTO/AutoRunGate 关、无租约/租约不属任务、executor busy、全局已准入、instruction taskId 匹配、`executor.precheck`、再标申请并 `executor.begin`。006/011 预期拒绝不升级 WARN（INFO），017/010/016/012 WARN；拒绝 codes 进本 tick 列表，无副作用；`IntentLogException` 拒绝016且不准入；同任务同 tick 第二次→006；每 tick 最多一次准入；admission 结果 terminal 存 immediateResult 等调度器同 tick 交付，RUN 留 executor 在途。gate 记住已准入 instruction 的 `cancelOnYield`。
- **`TurnOrder`**：`flatten(port,snapshots)` 按根组/各组 queue 的根先序 DFS，过滤快照中不存在的 id，visited 防环，返回不可变列表。
- **`WakeupSet.evaluate(port,snapshots,tick,resultReadyIds)`**：仅 WAITING；`timerDue = wakeAtTick>0 && tick>=wakeAtTick`；`childrenDone = 有子任务且直接子全部终态`；`woken = port.waitInfo.woken`；`resultReady` 为本 tick 已交付确认结果的任务；四者 OR 决定可运行，不建定时器/不读墙钟。
- **`TickBudget`**：包 P012 `Budget`；单位预算恒有（maxUnits≥1），毫秒预算仅 `maxMillisPerTick>0` 用注入 `Clock`；`tryService()`、`exhausted()`、`usedUnits()`；预算耗尽只推迟非安全路径，active 至少 tick 一次、executor.tick 不受预算限制。
- **`TaskRuntimeScheduleAdapter`**：`find/snapshots(TaskFilter.all)/rootGroup/group/driverFor(Optional→null)`；`bindContext` 将 P021 `InstructionAdmission` 映射到 P018 `TaskInstructionAdmission`，accepted 后调用 P018 `setActiveInstruction` 记账；`waitInfo` 映射；五个 CAS raw mark*、`deliverRecover` 直委托；额外实现 default `onInstructionTerminal`，在终态结果交付/丢弃后以正确 instructionId 调 P018 `clearActiveInstruction`（终态记录清失败时安全忽略）。P018 状态机/存储未复制。
- **`TaskScheduler.tick(tick,worldRevision)`**：单线程不可重入；tick<lastTick 抛 IAE，同 tick 再调返回空结果且零副作用/不调 control/不调 driver；每 tick：
  1 `control.onWorldRevision`（异常隔离012）；读 gate/控制/任务快照。
  2 控制反应：`PLAYER/WAITING_PLAYER` 释放租约；在途且 instruction.policy.cancelOnYield=true→`requestCancel(PLAYER_YIELD)`（false 不取消）；`PAUSED` 当前任务=在途 owner>租约持有者>最近 active，live READY/RUNNING/WAITING→`markPaused`，成功调 `driver.onPause`（已 PAUSED 的 false 不重复回调），释放租约，在途 `requestCancel(PAUSE)`；`STOPPED` 释放租约，全部 READY/RUNNING/WAITING/PAUSED 逐一 `markPaused` 成功才 onPause，在途 `requestCancel(EMERGENCY_STOP)`；AUTO 但 AutoRunGate=false 或有 RECOVERING 任务→只走安全路径、释放租约、不自动选任务/tick driver/申请；在途 owner 状态已终态→`requestCancel(TASK_CANCEL)`，PAUSED/NEEDS_ATTENTION→`requestCancel(PAUSE)`。
  3 executor busy 时先 `executor.tick(tick)`（必做、不占预算）；IntentLogException→记 code、留在途本 tick不再 tick；终态结果取出交付。
  4 AUTO 且 gate 开且无 RECOVERING：在途 owner 优先作 active；否则从 `turnCursor` 起按 TurnOrder 轮转选首个 RUNNING / READY / WAITING 且 WakeupSet.runnable；为 active 取得/保留租约（READY→`markRunning`，WAITING→`markWaitingWoken`，CAS失败则跳过，同任务已持有不重复 acquire）；`driver.onResume` 仅在先前由本调度器暂停且重新激活时调。
  5 驱动 RUNNING：active 必 tick（至少一次）；其余按 TurnOrder 从 active 后继（若有 deferredCursor 则从首 deferred）轮转，每任务先 `tryService()`，失败放 deferred 不 tick；`driver.onTick(bindContext(id,tick,gate))`；driver Throwable 隔离→code012，尝试 CAS `markNeedsAttention(RTS-CORE-012)`；不冒泡。
  6 结果交付：executor.tick 终态或 gate.begin 同 tick immediate terminal（drain）；owner 不存在/终态→code007 丢弃；UNCERTAIN→code009 + CAS `markNeedsAttention(owner, rev, RTS-CORE-009)` 后仍交付 driver.onInstructionResult 一次；driver 缺失→code017 不交付；driver.onInstructionResult 抛 Throwable→隔离 code012并尝试 NEEDS_ATTENTION，但该结果仍只算交付一次；随后 `port.onInstructionTerminal` 清 active。确认终态（非 UNCERTAIN）记 resultReady，使 WAITING owner 在本 tick 结果交付后可参与唤醒/下步选择（若已变 PAUSED/NEEDS 则不候选）。
  7 更新 turnCursor：有 deferred→首 deferred（并设 deferredCursor 下 tick 续）；否则 active 在 TurnOrder 的后继。租约仅在 AUTO 且在途 owner==active 时保留，否则释放（await/终态/无在途均释放）。`gate.onTurnEnd` 清 active/准入标记但保留 executor 在途事实。
- **结果/快照**：`SchedulerTickResult(tick,serviced,deferred,admittedIds,deliveredResults,budgetExhausted,codes)` 全不可变；`SchedulerSnapshot(tick,worldRevision,owner,leaseTaskId,activeTaskId,gateBusy,gateInstructionId,serviceOrder,codes)` 全不可变；`snapshot()` 最近一次 tick 的只读投影；driver 异常/迟到结果不抛；同 tick 重复无副作用。
- **诊断**：`DiagnosticSink` `moduleId="core.sched"`、sessionId=`"sched"`、seq0/atMs=0（P010 sink 可补）；fields 仅 code/tick/taskId/instructionId；不含 instruction args/证据/异常文本；sink 抛异常被吞，不影响调度。

## 验证证据（TEMP ASCII 镜像，最终基线 `90446b3`）

- `.\gradlew.bat compileRtsCoreJava --console=plain --no-watch-fs` → BUILD SUCCESSFUL。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.sched.*" --console=plain --no-watch-fs` → BUILD SUCCESSFUL；**22/22 PASSED**（Gate3、Tick5、Fairness4、PauseYield10；0 failed/error/skipped）。
- `.\gradlew.bat compileRtsCoreJava r2Check --console=plain --no-watch-fs`（含 P016 ArchUnit/CI 新门禁与 P023 已合入）→ **BUILD SUCCESSFUL in 33s**；纯测试 **469/469 PASSED**（集成基线447含P02330 + P02122；**111** 个纯 XML 套件 failures/errors/skipped 全0）；`r2Test` **29/29**（9套件）；总 **498/498**。
- 生产 15 文件红线扫描0命中（无 MC/Forge/LWJGL/Gson/直接文件IO/线程/锁/concurrent/墙钟/静态可变）；未新增语言键/API。

### 覆盖（16）

- **SingleInstructionGateTest(3)**：accepted RUN→P018 activeInstruction set、executor busy、同任务同tick第二次006（含codes）；非AUTO与AUTO无租约均011且不precheck/不busy；未注册 handler→017 不标已申请/不busy，随后同task同tick合法请求可准入。
- **SchedulerTickTest(5)**：READY→RUNNING tick、await→WAITING、未到期不 tick、到期 timer 唤醒→markWaitingWoken→再次 tick、无在途租约释放；同tick幂等、tick回退 IAE、driver.onTick 异常隔离012并CAS NEEDS_ATTENTION；真实 P020 executor 确认 RUN→active 记账、UNCERTAIN→NEEDS_ATTENTION(009)+交付一次+clear active+executor idle+lease null；handler.begin 直接 COMPLETED→同 tick admitted+delivered+clear active；真实 P018 TaskRuntime+adapter 契约（markRunning/enterWaiting/waitInfo/markWaitingWoken CAS成功失败、bindContext admission委托携带rev/tick并setActive、onInstructionTerminal清active、markRecovering+deliverRecover回调context、markPaused）。
- **SchedulerFairnessTest(4)**：单位预算1、两RUNNING（B预置RUNNING）active轮转 A→B→A、deferred另一项、budgetExhausted；2单位 active必 tick + 另一 RUNNING tick无defer；立即终态不启动同tick下一个READY、下一tick轮转到B并再次准入；TurnOrder 根先序 DFS [A,child,B] 与组不可变。
- **SchedulerPauseYieldTest(4)**：PAUSED 对在途 RUNNING 调markPaused成功+onPause一次+requestCancel(PAUSE)+executor.tick确认CANCELLED→交付结果/清active/保持PAUSED/无重复onPause；STOPPED释放租约、暂停全部 READY/RUNNING/WAITING/PAUSED、onPause两次、EMERGENCY_STOP取消在途确认、lease null/executor idle；PLAYER yield cancelOnYield=true取消确认、任务保持RUNNING、不pause、autoAfterPlayer后重新取租约/tick/准入新指令；cancelOnYield=false不requestCancel、executor仍在途/无交付、租约释放、任务仍RUNNING。

## a117 生命周期回调补丁（最终语义）

- **onStart**：每个任务在本调度器实例中恰一次尝试；在首次真正激活为 RUNNING 后、首次 onTick 之前调用（READY→markRunning、WAITING→markWaitingWoken 成功后；首见即 RUNNING 也在首次 tick 前调用）。若调度器在首次激活前先暂停 live 任务（PAUSED/STOPPED 控制反应），则在 markPaused 成功后、onPause 之前调用 onStart。PAUSED→READY→RUNNING 恢复不重复 onStart，走 onResume。回调上下文为当前 ticker/当前任务视图的 `bindContext(id,tick,gate)`，不另发指令。回调抛 Throwable（ThreadDeath 外）→code012、CAS `markNeedsAttention(owner,rev,RTS-CORE-012)`；标记 startNotified+startFailed，本 tick 不 tick，以后不重试、不崩、不重复结果。driver 缺失→017，同样不重试/不 tick。
- **onCancel**：调度器每 tick 开头按 TurnOrder 根先序观察 CANCELLED 状态；任务首次被观察为 CANCELLED 且未通知过→**恰一次** onCancel（包括外部 `TaskService.apply CANCEL`、父取消级联的全部子任务、调度器观察到的终态；取消级联按根先序 parent→child）。DRAFT 未启动即 CANCEL、或 READY/未激活任务在首次激活前被取消：**调用 onCancel 一次、不调用 onStart**（onStart 只对实际进入首次激活/被首次暂停的 live 任务）；调度器构造时已存在的历史 CANCELLED 不重放。回调失败→code012、不重试（CANCELLED 为终态不 markNeedsAttention）；不冒泡。cancelNotified 在调用前登记，异常也不重复。
- **onResume**：仅当观察到 previousState==PAUSED 且当前状态为 READY/RUNNING/WAITING（外部 `TaskService.apply RESUME`/UNPAUSE 成功，或 scheduler 自己暂停后外部恢复），并在该任务真正重新取得租约、markRunning/markWaitingWoken 成功之后、onTick 之前调用 **恰一次**；scheduler 自己暂停的任务与外部暂停的任务均以观察到的 PAUSED 状态为持久事实。PAUSED→READY 但尚未实际激活不提前调用；若在激活前又 CANCEL 则只 onCancel 不 onResume；恢复失败/回调失败不重复 onResume。onStart（若首次）先于 onResume，onResume 先于 onTick。回调失败→code012+markNeedsAttention(012)、释放租约、不 tick、不崩、不重复结果。
- **onPause/onInstructionResult/onRecover**：onPause 仍只在真实 markPaused 成功后调用（已 PAUSED 的 raw false 不重复）；onInstructionResult 仍只交付一次（失败也计一次，不重放）；onRecover 由 adapter `deliverRecover` 负责，不经生命周期集合。
- **生命周期异常隔离**：所有 driver 生命周期回调共用 notifyDriver：bindContext/回调 Throwable（ThreadDeath 外）→code012，尝试 CAS markNeedsAttention（最多两次读快照），吞异常隔离；不回滚已完成状态迁移、不让 tick 抛、不影响 resultReady/重复交付。生命周期集合 `startNotified/startFailed/cancelNotified/resumedPending` 仅调度器内存；无持久事实时构造时历史终态/RECOVERING/NEEDS 视为已启动（不重放 onStart/onCancel）。
- **onInstructionTerminal default**：确认保留为 P021 自有端口 default no-op 兼容扩展（非原 14 文件冻结签名之一），真实 `TaskRuntimeScheduleAdapter` override 清 P018 active。仅在该 instruction 的当前结果交付或迟到/终态丢弃后调用；adapter 捕获 RuntimeException，scheduler `clearActiveSafely` 另捕获 Throwable（ThreadDeath 外）→code012，非终态尝试 markNeedsAttention012；清失败不影响已交付/已丢弃结果，不重复交付。

## Caveat / 未解决（请总控复核裁决）

1. **原 Caveat①/⑤（onStart/onCancel/外部 onResume 遗漏）已由 a117 生命周期补丁关闭**：已补 onStart/onCancel/onResume 且加6回归；原“未自动调用”不再是最终遗漏。P018 `TaskService.apply(START/CANCEL)` 自身仍不调 driver，统一由 P021 tick 观察状态/激活时回调（外部 apply 在两次 tick 间发生，P021 下一 tick 观察 CANCELLED 仍会恰一次 onCancel；onStart 在首次激活前调用）。
2. **TaskSchedulePort 额外 default `onInstructionTerminal`**：为让真实 P018 activeInstruction 在终态结果后清除且不复制状态机，在 P021 自有端口新增 default 方法；fake/第三方 port 可不实现。`TaskRuntimeScheduleAdapter.bindContext` accepted 后调用 P018 setActiveInstruction（增加 P018 revision），P018 raw mark* CAS 仍按迁移前 view.revision；scheduler 每次重新读快照。
3. **P019 状态反应**：只观察 control 状态，不直接 requestPause/requestEmergencyStop；PLAYER/WAITING_PLAYER 都按让出处理（cancelOnYield true 才 requestCancel PLAYER_YIELD）；PAUSED 不自动 onResume，只有后续被本调度器重新激活才调；外部 apply RESUME 使任务 READY 但非本调度器暂停的任务不触发 onResume。P019 租约 worldRevision 失效时 `acquireAuto` 返回 null→跳过，不半准入。
4. **预算公平**：仅 RUNNING 非 active 任务进入 deferred；READY 未到 active 不 tick 属正常轮转。deferredCursor 仅影响同 tick 内其他 RUNNING 顺序与下 tick turnCursor；active 在途时保租约不推进 active 选择但 cursor 已前移。
5. **driver/executor 异常**：driver Throwable（含生命周期 onStart/onCancel/onResume/onPause/onTick/onInstructionResult）统一 code012+尝试 markNeedsAttention（CAS最多重试一次），不重抛；executor.tick IntentLogException 记其 code 并留在途；`onInstructionResult` 后 driver 新申请若被 gate accepted，由 gate immediate result drain（每 tick gate 仅一次准入）；生命周期回调失败不重复尝试、不重复结果。
6. **未实机**：真实按键/窗口/输入/UI/Forge 事件未验证；纯核心/FakeFileOps 之外无 IO；未打包/未递增版本。无独立 reviewer（本轮时间用于阻塞裁决与真实 adapter 集成测试），待总控独立复核。

## 回执

```text
P021 完成回执（年糕）
- 结论：DONE_WITH_CAVEAT（待总控复核合入）
- 写集：core.sched 15 生产（14 spec + 授权 adapter）+ 4 测试类22 @Test + P021交接/README；未改其它包/API
- 验证：core.sched.* 22/22 PASSED；最终 rebase 90446b3（含P023）整树 compileRtsCoreJava r2Check BUILD SUCCESSFUL 33s，纯469/469（基线447+22，111套件bad0）+r2Test29/29=498/498
- 实机：未做/未打包/未递增版本
- 偏离/注意：a117生命周期补丁已补 onStart/onCancel/onResume；端口新增default onInstructionTerminal（P021自有兼容扩展）；无独立reviewer待总控复核；其余见上
```

## 给后继

- P014/R2Runtime 每 tick 调 `scheduler.tick(tick,worldRevision)`；构造 ControlStateMachine/P020 InstructionExecutor/真实 AutoRunGate 与 `TaskRuntimeScheduleAdapter(service/runtime)`；P022 用 AutoRunGate+port markRecovering/markPaused/markNeedsAttention/deliverRecover（P018 raw 已支持 RECOVERING→PAUSED/NEEDS清旧active）；P023/UI 只读 `snapshot()/SchedulerTickResult`；P024 队列策略经 P018 reorder/组序。
