# P018 · task-model 调度器接缝增补 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `bc744d6`**（授权 addendum；最终 clean 分支 `pkg/P018-scheduler-seam @ 3b91cc0`，提交 `816823a`/`877d8a6`/`282baa0`/`52df62b`/`c80774c`/`3b91cc0`；2026-12-24 21:45 总控复核合入；独立 ASCII 镜像在含 P016 ArchUnit 门禁的主线运行 `r2Check --no-daemon` BUILD SUCCESSFUL 53s，**446 PASSED / 0 FAILED** = 纯测试417（P016后411 + addendum新增 Seam6；`TaskSchedulerSeamTest`6与旧P01822=28全绿；103纯套件bad=0）+ r2Test29；与年糕自验28/28、417+29一致无回归。新原语均按总控21:32/21:35裁决：raw mark仅真实迁移true，已PAUSED/已RECOVERING false无写；RECOVERING落位清旧active/wait/wake与相应failure/progress规则；deliverRecover三态/缺失driver ISE/driver unchecked原样抛且自身不改状态；存储失败原样抛TaskRuleException016并回滚。**未实机/未打包/未改版本**）
- 分支 / worktree：`pkg/P018-scheduler-seam` @ `.agents/worktrees/P018-scheduler-seam`
- 基线：`rewrite-v2@95f0f3b`（代码=已合入 P018 `3e0500c` + 仅进度文档）；最终已 rebase 到 `rewrite-v2@ba83a14`（含 P016 architecture guards/CI baseline 及总控21:32/21:35裁决文档），按新 ArchUnit/CI 门禁整树复跑通过
- 执行者：年糕（dsh-3）
- 授权：总控裁决 `P021 BLOCKED(P021,P018) / NEED_SHARED_CHANGE` → 批准**方案A无环版本**：P018 先以独立分支补 raw primitives，P021 分支保持 clean 不动；本分支只做 P018 addendum，不改 API/P009/P012/P019/P020/P021。

## 实际写集（只改/增 P018 同包）

- 修改 `src/rtsCore/java/com/gtnhrts/rts/core/task/store/TaskRuntime.java`：追加 8 个 scheduler-seam 公共入口、`RtsServices` 注入构造重载、内部 `RuntimeTaskContext`；既有 16 文件既有行为未改（旧 P018 22 测试全回归）。
- 修改 `src/rtsCore/java/com/gtnhrts/rts/core/task/store/TaskServiceImpl.java`：同入口委托 + `RtsServices` 构造重载。
- 新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/store/TaskInstructionAdmission.java`（P018 自有函数式受理接口）。
- 新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/store/TaskWaitInfo.java`（P018 自有只读等待记录）。
- 新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/TaskSchedulerSeamTest.java`（6 @Test）。
- 新增本交接 + `docs/r2/progress/README.md` 一行状态/证据。**未新增语言键**，未改构建/版本/资源总表/其它包/既有 P018 模型；`TaskRuntime` 不 import `core.sched.*`（红线扫描0）。

## 新增公开接入类型/入口（均在 `com.gtnhrts.rts.core.task.store`）

### 类型

- **`TaskInstructionAdmission`** `@FunctionalInterface`：`boolean request(TaskId taskId, long taskRevision, Instruction instruction, long tick)`。P021 adapter lambda 调其 `InstructionAdmission.request(...).accepted()`；P018 只提供当前 taskId/持久 revision/Instruction/绑定 tick。
- **`TaskWaitInfo`** record：`(long wakeAtTick, String reasonKey, boolean woken)`；`wakeAtTick>=0`（0=无定时）、reasonKey 非空、woken 只读。
- **`RtsServices` 注入**：`TaskRuntime`/`TaskServiceImpl` 新增 `(…, TaskIdSource, RtsServices)` 与 `(…, TaskIdSource, TaskKindRegistry, RtsServices)` 构造重载；旧构造默认使用私有不可变空实现（`find` empty、`has` false、`require` 抛 `IllegalStateException`）。只有绑定 `TaskContext.services()` 会暴露注入实例；P014 后续应注入真实 RtsServices。

### `bindContext(TaskId id, long tick, TaskInstructionAdmission admission) -> TaskContext`

- 主线程；id/admission 非空，tick>=0，task 必须存在（否则 IllegalArgumentException/NPE）；不写存储/不改状态/不发诊断。
- 返回绑定到该 task + 该 tick 的 `TaskContext`：`taskId()/tick()` 固定；`spec()/view()` 读取当前持久任务（不存在抛 IllegalStateException）；`services()` 返回注入实例；`newInstructionId()` 返回新随机 UUID `InstructionId`（不复用责任由 P020 gate/precheck 负责）。
- `requestInstruction(Instruction)`：**仅当** `instruction!=null`、`boundTick == ticker.tick()`（当前 tick 且上下文未过期）、runtime 未 blocked、task 当前 `RUNNING`、`activeInstruction==null`、`instruction.taskId()==boundTask` 时，才调用 `admission.request(taskId, 当前task.revision, instruction, boundTick)` 并原样返回 boolean；其他情况 false 且不调用 admission。它不自行写 P020 意图、不设置 activeInstruction、不推进状态/修订/存储（gate/executor/adapter 负责实际准入与 active 记账）。上下文过 tick 后自动失效；同一 tick 可再次委托给 gate 执行其每任务每 tick 限制。
- 其余方法委托既有 P018 行为：`reportProgress→reportProgress`、`await→enterWaiting`、`wake→wake`、`complete→completeTask`、`fail→failTask`，保留原有校验/持久化/异常；不调用 driver 回调。`TaskRuntime.wake` 仍只 WAITING→RUNNING；P021 对 WAITING 的租约门禁应消费 `waitInfo.woken` 后再 `markWaitingWoken`。

### `waitInfo(TaskId id) -> Optional<TaskWaitInfo>`

- 主线程只读；id null/任务不存在/非 `WAITING` → `Optional.empty()`；`WAITING` → `(wakeAtTick=waitUntilTick, reasonKey=waitReasonKey, woken=wakeRequested)`。
- `wakeAtTick=0` 无定时。`woken=true` 时点：某子任务进入终态（complete/fail/cancel/failRecovery 级联）时，其直接父处于 `WAITING` 且 `wakeRequested=false`，P018 置 true 并更新父 `updatedAtTick`（不改 TaskView revision）；之后保持 true 直至父离开 WAITING。`markWaitingWoken`/`wake`/`markPaused`/`markNeedsAttention`/`CANCEL` 等离开 WAITING 时清 waitReason/waitUntil/wakeRequested；`waitInfo` 非 WAITING 为空。P021 `WakeupSet` 可据此把 WAITING 标为可运行，但必须取得租约后才调用 `markWaitingWoken`。

### CAS/写原语（均主线程；总控2026-12-24 21:32/21:35裁决口径：true 当且仅当本次调用真实完成迁移并写入；已处于目标态/失配/不存在/非法来源/参数null→false零副作用；不调用 driver、不唤醒父/组、不发诊断；成功一次持久化）

| 方法 | 前置（状态且 revision 精确） | 目标/副作用 | 幂等/失败 |
|---|---|---|---|
| `boolean markRunning(TaskId,long expectedRevision)` | `READY` | `RUNNING`，rev+1，stateSince/updated=当前ticker，清wait/wake，保留 progress/active（通常null）；一次 save | 其他状态/失配/缺失→false无副作用 |
| `boolean markWaitingWoken(TaskId,long expectedRevision)` | `WAITING` | `RUNNING`，rev+1，stateSince/updated=ticker，清 waitReason/waitUntil/wake，保留 progress/active；一次 save | 其他/失配→false |
| `boolean markPaused(TaskId,long expectedRevision)` | `READY`/`RUNNING`/`WAITING`/**`RECOVERING`**（不要求旧active为空） | 来源→`PAUSED`，rev+1，stateSince/updated=ticker，**failure清null**，清wait/wake；live来源保留 activeInstruction；**来源为 RECOVERING 时清掉重载旧 activeInstruction**；一次 save | DRAFT/NEEDS_ATTENTION/终态/失配→false；已 PAUSED即使rev匹配也**false无写入** |
| `boolean markNeedsAttention(TaskId,long expectedRevision,TaskFailure failure)` | `RUNNING`/`WAITING`/`PAUSED`/**`RECOVERING`**且 failure非null | `NEEDS_ATTENTION`，rev+1，stateSince/updated=ticker，存 failure，清wait/wake；live来源保留 activeInstruction，**来源 RECOVERING 时清旧 activeInstruction**；一次 save | failure null/其他状态/失配/缺失→false；已 NEEDS→false（非幂等成功） |
| `boolean markRecovering(TaskId,long expectedRevision)` | 任意非终态非RECOVERING（DRAFT/READY/RUNNING/WAITING/PAUSED/NEEDS_ATTENTION） | 来源→`RECOVERING`，rev+1，stateSince/updated=ticker，清wait/wake，**保留 activeInstruction/progress/failure**；一次 save | 已 RECOVERING/终态/失配/缺失/null→false零写入 |

- **为何 markPaused/markNeedsAttention 接受 RECOVERING**：P022-recovery R1 将全部非终态置 RECOVERING；R7 明确用 `port.markNeedsAttention(id,rev,failure)` 或 `port.markPaused(id,rev)` 落位，因此 raw 必须支持 RECOVERING→PAUSED/NEEDS。PAUSED 清 retained failure（与旧 finishRecovery(false) 一致）；NEEDS 存传入 failure。
- **activeInstruction 处理**：live RUNNING/WAITING/PAUSED 保留 active 供 P020 后续清理（与旧 needsAttention/apply PAUSE 语义一致）；从 RECOVERING 落位 PAUSED/NEEDS 时清掉旧 active，因 P022 port 未提供 clearActiveInstruction 且旧记录已由 P020/P022 reconcile；否则 RESUME→READY→RUNNING 后 bindContext 会因 active!=null 永远拒发。markRecovering 本身保留 active 供 reconcile。
- **持久化失败**：沿用 P018 既有 `persist` fail-closed：内存/checksum/修订回滚、置 blocked、发一条 ERROR `RTS-CORE-016`，并**原样抛出 `TaskRuleException(016,persist-failed)`**（不伪装成CAS false）；之后 blocked 下 raw 写直接 false 不再调用 store/不再重复诊断。CAS 失配/已目标态/非法来源/参数null完全无副作用（不写盘、不改修订、不发诊断/事件）。
- 不通知 `driver.onPause/onCancel/...`、不直接动租约/在途 P020、不写账本/世界/UI；P021 scheduler/P022 负责 driver 回调时机与恢复报告。markPaused/markNeedsAttention 不唤醒父/组（非终态；父 WAITING 唤醒仅由既有终态路径触发）。

### `deliverRecover(TaskId id, RecoveryReport report)`

- 主线程；report 非空（null NPE）；id null/任务不存在→no-op；仅对现存且状态∈ **`RECOVERING`、`PAUSED`、`NEEDS_ATTENTION`** 的任务交付；其他状态 no-op。此集合兼顾总控 shorthand 的 RECOVERING 与 P022 R8（R7 先把任务落为 PAUSED/NEEDS_ATTENTION，R8 再逐任务 deliverRecover）。
- 按 task.spec.kind 取已注册 `TaskDriver`；无 driver→抛 `IllegalStateException`（fail-closed）；driver 的 `RuntimeException` **原样传播**给 P022 隔离记012并由 P022 调 markNeedsAttention；本方法自身不改状态/修订/checksum/store、不发诊断、不吞异常。
- 构造 `TaskContext`：当前 ticker.tick 绑定、注入的 RtsServices、内部空受理器（`requestInstruction` 永远 false，恢复期间不得发新指令）；调用 `driver.onRecover(context, report)` **恰好一次/每次调用**（不自动去重；P022 负责每任务一次）。报告对象按 P022 传入快照使用。

## 验证证据（TEMP ASCII 镜像；最终基于 `ba83a14`，含 P016 新门禁）

- `.\gradlew.bat compileRtsCoreJava --console=plain --no-watch-fs` → BUILD SUCCESSFUL。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.task.*" --console=plain --no-watch-fs` → BUILD SUCCESSFUL；**旧 P018 22 + 新 seam 6 = 28/28 PASSED**（Lifecycle5/GroupOrder4/Persistence7/Recovery6/Seam6；0 failed/error/skipped）。
- `.\gradlew.bat compileRtsCoreJava r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m22s**；纯测试 **417/417 PASSED**（集成基线411含P016新增arch/CI套件 + P018 addendum6；**103** 个纯 XML 套件 failures/errors/skipped 全0）；`r2Test` **29/29**（9套件）；总 **446/446**。
- 红线：新增/修改生产源码无 `core.sched` import（也不含该字面量）、无 MC/Forge/LWJGL/Gson/直接文件IO/线程/锁/concurrent/墙钟/静态可变；只 P018 `core.task.store` 同包文件+同包测试+docs；未新增语言键/API 类型（`TaskInstructionAdmission`/`TaskWaitInfo` 为 P018 自有内部公开 seam，不属于 rtsApi）。

### 新增测试 `TaskSchedulerSeamTest`（6）

1. `markRunningAndMarkWaitingWokenUseExactCasAndClearWaitState`：READY→RUNNING、WAITING→RUNNING、错 rev/错状态无保存、waitInfo映射与清空、空/缺失等待。
2. `markPausedAndNeedsAttentionCoverPauseAndRecoverySourcesWithCasIdempotence`：READY/RUNNING/WAITING→PAUSED、PAUSED同rev返回false无写、错rev/false/null；RUNNING active保留；WAITING woken=true经markPaused清；PAUSED/RUNNING→NEEDS；RECOVERING→PAUSED清failure+清旧active；RECOVERING→NEEDS存新failure+清旧active；live NEEDS保留active。
3. `markRecoveringPreservesEvidenceAndDeliverRecoverIsolatedAndFailClosed`：DRAFT→RECOVERING、已RECOVERING同rev返回false无写、stale、保留failure/active；deliverRecover对RECOVERING/NEEDS/PAUSED各一次回调且不写；context空服务、恢复请求false；driver RuntimeException原样传播且状态/存储不变；终态/不存在/null不回调；terminal不可markRecovering。
4. `deliverRecoverFailsClosedWhenNoDriverIsRegisteredForKind`：seed RECOVERING未知kind、无driver→ISE、状态/修订/store/诊断无副作用。
5. `casPrimitivePropagatesSaveFailureWithRollbackBlockAndDiagnostic`：markRunning保存失败抛 `TaskRuleException(016,persist-failed)`，内存/旧文档保持READY/rev2、blocked、一条016诊断；后续raw false不再save。
6. `boundContextDelegatesAdmissionAndRuntimeOperationsForCurrentTickOnly`：注入RtsServices与RecordingDriver；context字段/services/新InstructionId；null/foreign instruction不委托；admission拒绝false、接受true且携带id/rev/instr/tick；旧tick上下文失效、新tick上下文；reportProgress/await/wake/complete/fail委托；driver回调0；bind非法参数。

## 总控裁决对齐与注意事项

1. **总控裁决（2026-12-24 21:32/21:35）已对齐**：通用CAS仅真实迁移true，已PAUSED/已RECOVERING返回false无写入；存储失败原样TaskRuleException016；markPaused来源含RECOVERING、不要求旧active空、成功清旧active/failure；markNeedsAttention来源含RECOVERING、成功清旧active并存传入failure，live来源保留active；markRecovering保留active/failure且已RECOVERING false；deliverRecover支持 `{RECOVERING,PAUSED,NEEDS_ATTENTION}`（P022 R8依据），经空受理器，driver缺失ISE、driver unchecked原样传播，不改状态；可选RtsServices注入/默认空。裁决原文见 `docs/r2/progress/P018-task-model.md` 总控追加章节（本分支rebase最新主线后含）。
2. **不改旧 P018 行为**：新 raw markPaused/markNeedsAttention 仅对新增入口按裁决清 RECOVERING旧active；旧 `finishRecovery/failRecovery/needsAttention/apply` 行为完全未动，旧22测试全绿。
3. **TaskContext.services()**：P018原无RtsServices，新增可选构造注入，默认空服务；P014后续应注入真实实例，否则 driver 通过 context.services().require 会失败（纯测试可用注入构造验证）。P018 addendum 不负责 RtsServices 实现。
4. **bindContext.requestInstruction 不自行设置 activeInstruction/不调用 executor**：仅做 P018当前tick/RUNNING/无active/同task约束后委托 admission；P021 adapter/gate/P020 负责 activeInstruction 记账（adapter lambda 可在 accepted 后调用 runtime.setActiveInstruction，由P021决定）与执行器；P018既有 setActiveInstruction/clearActiveInstruction 仍可用于 P020/P021。
5. `TaskContext.newInstructionId` 使用 UUID.randomUUID（与生产 TaskIdSource.random 同类；测试只断言非空/不同，不断言具体值）；P020 precheck 负责复用/全局唯一校验。
6. 原 P018 caveats（P009 checksum workaround、P014注册、DFS/ticks等）不变；addendum 未改 P021 worktree，未写 P021 文件。

## 回执

```text
P018 scheduler-seam addendum 完成回执（年糕）
- 结论：DONE_WITH_CAVEAT（总控21:32/21:35裁决口径已对齐；待总控复核合入；P021 可继续 adapter）
- 写集：P018 TaskRuntime/TaskServiceImpl 追加 + 新 TaskInstructionAdmission/TaskWaitInfo + 新 TaskSchedulerSeamTest(6) + docs；未改其它包/API/P009/P012/P019/P020/P021/语言
- 测试：core.task.* 28/28 PASSED（旧22+新6）；最终整树 compileRtsCoreJava r2Check（rebase ba83a14 含P016门禁）BUILD SUCCESSFUL 1m22s，纯417/417（基线411+6，103套件bad0）+r2Test29/29=446/446
- 实机：未做/未打包/未递增版本
- 偏离/注意：deliverRecover集合含RECOVERING/PAUSED/NEEDS为总控裁决；RECOVERING落位清旧active为21:35修订裁决；CAS仅真实迁移true/存储失败抛016；services默认空需P014注入；context不自行设置active/executor
- 后继：总控合入后P021 rebase到新主线，TaskRuntimeScheduleAdapter映射 TaskInstructionAdmission/TaskWaitInfo/CAS raw；P014注入RtsServices与注册；P022用markRecovering/markPaused/markNeedsAttention/deliverRecover
```
