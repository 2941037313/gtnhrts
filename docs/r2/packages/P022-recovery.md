# P022 · 恢复协调器

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P022 · 恢复协调器（重启/重登/换服核对、未确认隔离与玩家确认） |
| 模块 / 源集 | `core` · `rtsCore`（纯 Java；零 MC/Forge/LWJGL/旧 `com.gtnhrts.*`；Gson 2.2.4 兼容手写字段编码；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P0 / W1 / W1-F |
| 前置包 / 写集 | P009、P010、P017、P020、P021（传递 P018/P019）；新增 `src/rtsCore/java/com/gtnhrts/rts/core/recovery/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/recovery/**`，不改既有文件 |
| 完成后状态 | 启动恢复顺序可纯测：非终态→RECOVERING→PAUSED/NEEDS_ATTENTION；INTENT-only→CANCELLED；DISPATCHED/UNCERTAIN→只读 reconcile；预留重建；`RecoveryReport` 产出并持久化；玩家确认前保持非 AUTO；失败 fail closed；不重放/不重发 |
| 引用不重定义 | `api.core.RecoveryReport/TaskId/TaskFailure`、`api.nav.PlayerControl`（P003）、`api.data.ScopeId/DataKey/Codec`、`core.store.DataStore`（P009）、`api.ledger.ReservationLedger`（P004/P017）、`core.action.InstructionExecutor/IntentReplay/IntentLogException/JournalPhase/ReplayedInstruction`（P020）、`core.sched.TaskSchedulePort/AutoRunGate`（P021）、`core.control.ControlStateMachine`（P019）、`RTS-CORE-*`/`RTS-RES-*`/`RTS-DATA-*` |

## 1. 四层边界
- **做什么**：在会话启动、调度器运行前执行一次恢复协调（`RecoveryCoordinator.recover()`）：关闭 `AutoRunGate`、控制置非 AUTO（`requestPlayerOwnership(RECOVERY)`）、非终态任务置 RECOVERING；只读重放 P020 意图日志并分类；INTENT-only 结案为 CANCELLED；DISPATCHED/UNCERTAIN 调 P020 `reconcile` 只读核对；读取 `RecoveryProbe` 观察并 `ReservationLedger.rebuild`；按未确认/失败把任务落为 PAUSED 或 NEEDS_ATTENTION 并交付 `TaskDriver.onRecover`；产出并持久化 `recovery` 数据（`RecoveryRecord`）与 `RecoveryReport`；仅在任务安全落位后打开 `AutoRunGate`；全程不重放任何旧指令、不自动回 AUTO。
- **不做什么**：不实现指令执行/重放/点击/开窗/移动（P020/P041–P049）；不实现账本重建公式（P017）与任务存储/迁移（P018）；不直接读世界/背包/容器（P029/P031/P049 以后实现 `RecoveryProbe`）；不自动 `requestResume`/`requestAutoAfterPlayer`/`RESUME`/`ACKNOWLEDGE`；不自动重试任务/新建任务/重发指令；不写诊断脱敏/导出（P010）；不改队列顺序/父子；不做旧数据导入（P143）；不做团队/服务端。
- **以什么形式**：`com.gtnhrts.rts.core.recovery` 纯 Java 类/接口/record/enum；`RecoveryCoordinator` 单写者、启动期同步调用一次，主线程/启动线程执行，有界（每条指令一次只读 reconcile、每任务一次迁移）；时间只用 `probe.tick()` 的 `long tick`；`RecoveryRecordCodec implements Codec<RecoveryRecord>`（`dataVersion=1`，严格白名单）经 `DataStore.handle(DataKey, codec)` 读写 `recovery` kind（PLAYER+维、FAIL_CLOSED，C09/P009）；无静态可变/线程/定时器/墙钟；诊断经 `DiagnosticSink`。
- **做到什么程度**：`compileRtsCoreJava` 通过；`RecoveryReportTest`、`RecoverySequenceTest`、`RecoveryIdempotencyTest`、`RecoveryFailureTest` 全绿；覆盖 C01 边界 #13、C02 边界 #17、C03 边界 #4/#17 的恢复侧；**未实机**（崩溃/重登/换服真实回读由 P049/P147 按 `04 K10` 实机验证；无头测试只证明顺序、隔离与持久化规则）。

## 2. 上下文与接缝
- 只读：`02` §6.3/§14、`04` §3–§4、`05` §5、`09` ADR-07/16/18、C01 §2/§3/§5/§6、C02 §3/§4/§5/§6、C03 §4/§6、C09 §5/§7、`06` 的恢复/回退口径（仅数据层）；`index/packages.csv` P022 行；P009/P010/P012/P017/P018/P019/P020/P021；不读旧 `TaskManager`/恢复源码。
- 接缝：P014 在模块就绪、`recoverJournal()` 之后、任何 `scheduler.tick` 之前调 `recover()`；P018/P021 经 `TaskSchedulePort` 提供 `find/snapshots/rootGroup/group`、`markRecovering`/`markPaused`/`markNeedsAttention`/`deliverRecover`（P021 §2 已列），任务状态/修订/持久化由 P018；P020 提供 `replayJournal/cancelUnsent/reconcile` 与 `IntentLogException`；P017 提供 `observe(StorageSnapshot)`/`rebuild(tick)`/`ReservationDeniedException`；P019 提供 `requestPlayerOwnership`；W2+ 的 P029/P031/P049 实现 `RecoveryProbe`；P010 提供 `DiagnosticSink`；P009 负责 `recovery` kind、`DataStore` 原子写/备份/FAIL_CLOSED 隔离。**缺口**：`scope` 须为 PLAYER 作用域、`recovery` kind 须已登记（PLAYER+维、FAIL_CLOSED）；P018/P021 缺上列端口方法或 P017/P020 签名与落盘不符 → `BLOCKED(P022, P018/P021/P020)`，不自行加共享类型/API/错误码。

## 3. 精确写集
```text
src/rtsCore/java/com/gtnhrts/rts/core/recovery/
  package-info.java RecoveryCodes.java RecoveryPhase.java RecoveryTaskOutcome.java RecoveryRecord.java
  RecoveryRecordCodec.java RecoveryProbe.java RecoveryResult.java RecoveryAutoRunGate.java RecoveryCoordinator.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/recovery/
  RecoveryReportTest.java RecoverySequenceTest.java RecoveryIdempotencyTest.java RecoveryFailureTest.java
```
- 上列 10 个生产文件 + 4 个测试全部**新增**；禁止修改 `build.gradle.kts`、`rtsApi/**`、P001–P021/P023–P028 文件、`core.store`/`core.diag`/`core.task`/`core.ledger`/`core.action`/`core.sched`、资源/语言、旧源码/旧测试、`VERSION`、CI、其它包说明。

## 4. 契约与类型
- 冻结引用：`RecoveryReport(observedAtTick, tasksToPause, tasksNeedingAttention, unconfirmedInstructions, diagnosticCodes)`、`TaskId/TaskView/TaskState/TaskFailure/TaskKind`、`PlayerControl.Reason.RECOVERY`、`ReservationLedger`、`StorageSnapshot`、`DataStore/StoreHandle/DataKey/ScopeId/Codec/DataStoreException`、`InstructionExecutor/ReplayedInstruction/JournalPhase/IntentLogException`、`TaskSchedulePort/AutoRunGate`、`RTS-CORE-*`（`009/010/012/016/017/002`）、`RTS-RES-*`（`015/017`）、`RTS-DATA-*`（透传）。本包不新增 API/错误码。

| 本包类型（`core.recovery`） | 签名/语义 |
|---|---|
| `RecoveryPhase` | `INIT, MARK_RECOVERING, REPLAY_INTENTS, RECONCILE, REBUILD_LEDGER, PERSIST_PLAN, APPLY_TASKS, DELIVER_RECOVER, PERSIST_DONE, DONE, FAILED`；持久化记录用其中稳定名 |
| `RecoveryTaskOutcome` | `record(TaskId taskId, Disposition disposition)`；`enum Disposition { PAUSED, NEEDS_ATTENTION }`；不可变 |
| `RecoveryRecord` | `record(formatVersion=1, observedAtTick, worldRevision, phase, completed, outcomes, unconfirmedInstructions, diagnosticCodes)`；不可变有序；`recovery` 数据载荷 |
| `RecoveryRecordCodec` | `implements Codec<RecoveryRecord>`，`dataVersion=1`；严格白名单字段与枚举名，未知/缺失/超界/类型错→`DataCodecException`；不写日志/敏感字段 |
| `RecoveryProbe` | 只读端口：`int dimension()`；`long tick()`；`long worldRevision()`；`List<StorageSnapshot> storageSnapshots()`；`@MainThread`；无法观察/无权限/未同步须返回显式 `Confidence.UNKNOWN` 快照或抛异常（由 P022 fail closed），不得用空 `CONFIRMED`/0 伪造；不点击/不开窗/不写世界 |
| `RecoveryResult` | `record(boolean completed, RecoveryPhase phase, RecoveryReport report, List<RecoveryTaskOutcome> outcomes, String code, String messageKey, Map<String,String> fields)`；`report` 恒非空；`code` 完成时为空串，失败为稳定码；不可变 |
| `RecoveryAutoRunGate` | `implements AutoRunGate`；`allowsAutoRun()` 初始 false；仅 `RecoveryCoordinator` 在任务安全落位后打开；不替代玩家确认，不把控制切回 AUTO |
| `RecoveryCodes` | 常量引用 C01 既有码：`INCONSISTENT="RTS-CORE-012"`、`PERSISTENCE="RTS-CORE-016"`、`UNCERTAIN="RTS-CORE-009"`、`KIND_UNREGISTERED="RTS-CORE-017"`、`REPLAY_FORBIDDEN="RTS-CORE-010"`、`NOT_FOUND="RTS-CORE-002"`；`RTS-RES-015/017`、`RTS-DATA-*` 仅透传，不新增码 |
| `RecoveryCoordinator` | 构造 `(TaskSchedulePort port, InstructionExecutor executor, ReservationLedger ledger, DataStore dataStore, RecoveryProbe probe, PlayerControl control, DiagnosticSink diagnostics, ScopeId playerScope, String sessionId)`；`RecoveryResult recover()`（同步、不可重入、同实例重复调用返回缓存结果）；`RecoveryAutoRunGate gate()`；`RecoveryResult lastResult()`；`RecoveryPhase phase()`；`boolean completed()` |

## 5. 实现规格
**恢复顺序与状态**：`AutoRunGate=false` 全程；控制 `requestPlayerOwnership(RECOVERY, tick)` → `WAITING_PLAYER`（非 AUTO、租约空）；任务最终只落 `PAUSED` 或 `NEEDS_ATTENTION`（不自动 READY/RUNNING）；`requiresAttention` 任务 = 有未确认（DISPATCHED 未确认/UNCERTAIN）指令，或观察/账本/恢复核对失败；其余非终态任务 = `PAUSED`；终态任务不动。

- **输入/输出**：输入仅只读快照（任务、意图日志、账本、`RecoveryProbe`、已有 `RecoveryRecord`）；输出 `RecoveryResult` + 持久化 `RecoveryRecord` + 任务迁移 + `TaskDriver.onRecover(report)` 一次/任务；`recover()` 无参数，`tick=probe.tick()`、`worldRevision=probe.worldRevision()`；`scope` 须 PLAYER 作用域，`dimension=probe.dimension()`，`DataKey(scope, dimension, "recovery", "state")`。
- **错误码**：`RTS-CORE-012` 恢复核对失败/数据不可恢复/确认后不一致（probe 失败、reconcile 硬失败、任务 CAS 失败、记录损坏/过新、任务缺失、driver 异常）；`RTS-CORE-016` 意图日志追加/重放失败、恢复记录读写/编解码失败（不覆盖旧记录）；`RTS-CORE-009` 指令 UNCERTAIN；`RTS-CORE-017` reconcile 无 handler；`RTS-CORE-010` 禁止重放/复用；`RTS-CORE-002` 日志引用缺失任务（仅诊断）；`RTS-RES-015/017` 账本重建不一致（导致相关任务 NEEDS_ATTENTION）；`RTS-DATA-*` 透传。`RTS-CORE-011` 不由本包产生。
- **并发**：启动期单线程同步调用；`recover()` 不可重入（重入抛 `IllegalStateException`）；期间调度器不得 tick（`AutoRunGate=false` 且 P014 顺序保证）；不建线程/定时器、不 sleep/不阻塞等待；不读墙钟；所有集合不可变；`DiagnosticSink.emit` 只发事件。
- **幂等**：同实例二次 `recover()` 返回缓存结果、无任何写入；跨会话重跑：replay 只读、`cancelUnsent` 对已终态返回原结果、`reconcile` 对 `TERMINAL` 跳过、`UNCERTAIN` 仍不确定时不追加重复记录、`ledger.rebuild` 幂等（P017）、任务按 CAS 迁移、`RecoveryRecord` 以加载时 checksum 做期望值（缺失则 `null`）；不产生重复 RESULT/CANCELLED/任务/预留；不覆盖旧记录/损坏记录。
- **修复与玩家确认**：P022 永不调用 `requestResume`/`requestAutoAfterPlayer`/`TaskService.RESUME/ACKNOWLEDGE`；玩家看到 `RecoveryReport` 后按 `ACKNOWLEDGE`（NEEDS_ATTENTION→PAUSED）+`RESUME`（PAUSED→READY）+ 重核后显式恢复控制；P022 只保证“不自动继续”。`gate` 打开≠自动运行：任务为 PAUSED/NEEDS_ATTENTION 且控制非 AUTO，调度器仍不授租约/不申请。

## 6. 算法预置（恢复顺序，固定不跳步）
1. **R0 预检**：`gate.close()`；校验参数与 `scope` 为 PLAYER；`tick=probe.tick()`、`rev=probe.worldRevision()`、`dim=probe.dimension()`（负值/非维→fail `012`）；`control.requestPlayerOwnership(RECOVERY, tick)`；确认 `!executor.isBusy()`（否则 fail `012`，启动期不应有在途）；读取 `RecoveryRecord`（`load()`）：`DataStoreException`（损坏/过新/超限/旧版/读失败）→ fail closed，不覆盖、不隔离删除，报告含 `012`+`RTS-DATA-*`，任务保持 RECOVERING、gate 关闭。记录缺失按无记录（`expectedChecksum=null`）。
2. **R1 任务置 RECOVERING**：取 `port.snapshots()`；对每个非终态任务：若状态非 `RECOVERING` 则 `markRecovering(id, revision)`，失败重读重试一次，仍失败→fail `012`；终态任务不动；`RECOVERING` 幂等跳过；队列顺序取 `TurnOrder` 同款根先序（`rootGroup/group` + 快照）。
3. **R2 重放日志**：`IntentReplay replay = executor.replayJournal()`；任何 `IntentLogException`（016 解码/读失败、012 逻辑不一致）→fail closed：不截断/不改写日志，报告含该码+`012`，任务保持 RECOVERING、gate 关闭。
4. **R3 分类与只读核对**（按 `replay.instructions()` 日志顺序）：`UNSENT`→`executor.cancelUnsent(entry, tick)`（不调 handler）；`DISPATCHED`→`executor.reconcile(entry, tick)`；`UNCERTAIN`→`executor.reconcile(entry, tick)`（仍不确定时不重复追加）；`TERMINAL`→跳过。终态确认→已确认；`UNCERTAIN`→记入 `unconfirmed`（`InstructionId` 日志顺序）；`IntentLogException(016)`→fail closed；意外 `RuntimeException`→fail `012`；已追加的 RESULT 保留（下次重跑幂等）。缺失任务/终态任务的未确认指令仍进报告：不创建/不复活任务，终态任务不改成 NEEDS_ATTENTION；缺失任务记 `002`/`012` 诊断。`reconcile` 只读，不调用 `begin/tick`、不点击/不开窗/不重放。
5. **R4 重建预留**：取 `probe.storageSnapshots()`；成功则逐快照 `ledger.observe(snapshot)`；再 `ledger.rebuild(tick)`；probe/observe/rebuild 任一抛异常 → `observationFailed`/`ledgerFailed=true`，记对应码（`ReservationDeniedException.errorCode()` 或 `RTS-RES-015/017`）+`012`，**不**把未知当空/0、不补 `LOADED/CONFIRMED`、不重放/不补下单；`observationFailed` 或 `ledgerFailed` 时所有非终态任务视为 `NEEDS_ATTENTION`。
6. **R5 计算去向**：对每个非终态任务（队列顺序）：有未确认指令（taskId 命中 `unconfirmed`）或 `observationFailed`/`ledgerFailed` → `NEEDS_ATTENTION`；否则 `PAUSED`；`tasksNeedingAttention`、`tasksToPause`、`unconfirmedInstructions` 均不可变有序；诊断码按固定顺序去重（`012`→`016`→`009`→`017`→`002`→`RTS-RES-*`→`RTS-DATA-*`）；构造 `RecoveryReport(tick, tasksToPause, tasksNeedingAttention, unconfirmed, diagnosticCodes)`。
7. **R6 先持久化计划**：构造 `RecoveryRecord(phase=APPLY_TASKS, completed=false, outcomes, unconfirmed, diagnostics)`，以 `expectedChecksum` 保存（缺失则 `null`）；失败（`RTS-DATA-004/005` 等）→fail `016`：任务不迁移、gate 关闭、旧记录保留、任务仍 RECOVERING。
8. **R7 应用任务**：按队列顺序：需关注→`port.markNeedsAttention(id, rev, TaskFailure(code, "rts.core.recovery.needsAttention", {unconfirmed:n}, false))`（`code`：未确认优先 `RTS-CORE-009`，否则 `RTS-CORE-012`/`RTS-RES-017`）；干净→`port.markPaused(id, rev)`；CAS 失败重读重试一次，仍失败→fail `012`（已迁移任务保留，gate 关闭、记录保持 `APPLY_TASKS`，不覆盖为 DONE）。
9. **R8 交付 onRecover**：按队列顺序对每个非终态任务 `port.deliverRecover(id, report)`（报告为回调前快照）；driver 抛 `RuntimeException`→隔离，记 `012`，该任务若未 NEEDS_ATTENTION 则 `markNeedsAttention`（可失败则记诊断保留 PAUSED），更新 outcome；不影响其它任务与已持久化计划；最终报告按更新后的 outcomes/诊断重建。
10. **R9 收尾**：构造 `RecoveryRecord(phase=DONE, completed=true, ...)` 以最新 checksum 保存；成功→`gate.open()`、`completed=true`；保存失败→记 `016`（不覆盖旧记录）、仍 `gate.open()`、`completed=true`（任务已安全落位为 PAUSED/NEEDS_ATTENTION 且控制非 AUTO，不会自动运行）；`lastResult` 缓存并返回 `RecoveryResult(completed, DONE, report, outcomes, "", "", fields)`。任一 R0–R8 致命失败：`gate` 保持关闭、`completed=false`、返回 `RecoveryResult(false, phase, report, outcomes, code, messageKey, fields)`；本会话不再自动重试，重启后重跑（幂等）。

## 7. 边界表（14 条，每条至少 1 个纯测试）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 无任务/空日志/无恢复记录 | 成功完成：`report` 空列表、无诊断；记录 DONE；gate 打开；控制仍非 AUTO；不自动 READY/RUNNING | `RecoveryReportTest` |
| 2 | 重载：非终态任务 + 终态任务 | 非终态→RECOVERING；无未确认→PAUSED；终态不动；不 READY/RUNNING | `RecoverySequenceTest` |
| 3 | 意图 INTENT-only（无 DISPATCH） | `cancelUnsent` 追加 `CANCELLED` 并带未发送证据；不调 handler；任务 PAUSED | `RecoverySequenceTest` |
| 4 | DISPATCHED，`reconcile` 返回带证据 `COMPLETED`/`PARTIAL`/`FAILED`/`CANCELLED` | 追加/保留 RESULT；不计未确认；任务 PAUSED；不重放 | `RecoverySequenceTest` |
| 5 | DISPATCHED，`reconcile` 返回 `UNCERTAIN` 或无证据 | 保持 UNCERTAIN；进 `unconfirmedInstructions`；任务 NEEDS_ATTENTION；不重放 | `RecoverySequenceTest`、`RecoveryReportTest` |
| 6 | reconcile 无 handler / handler 抛异常 / 返回非终态或错 id | 结为 `UNCERTAIN`（`017`/`012`/`007`）；任务 NEEDS_ATTENTION；不调 `begin/tick`；其它任务不受影响 | `RecoveryFailureTest` |
| 7 | 已有 `UNCERTAIN`，两次恢复：一次确认、一次仍不确定 | 确认→追加修正终态、任务可 PAUSED；仍不确定→不追加重复记录、保持 NEEDS_ATTENTION | `RecoveryIdempotencyTest` |
| 8 | 已有确认终态 RESULT | 跳过不 reconcile、不追加；成功结果不变；不重发 | `RecoveryIdempotencyTest` |
| 9 | 跨会话重跑（重载后再次恢复） | 无重复 RESULT/CANCELLED/任务/记录；报告一致；已 PAUSED/NEEDS_ATTENTION 不降级、不自动 RUNNING | `RecoveryIdempotencyTest` |
| 10 | 玩家确认前：恢复完成后 | 控制为 `WAITING_PLAYER`/非 AUTO；未调用 `requestResume`/`requestAutoAfterPlayer`/`RESUME`；任务 PAUSED/NEEDS_ATTENTION，调度器不运行；玩家 ACKNOWLEDGE+RESUME+重核后才 READY | `RecoverySequenceTest` |
| 11 | 未确认指令属终态任务/未知任务 | 报告仍列 `unconfirmedInstructions`；终态任务保持终态、不复活；未知任务记 `002`/`012`、不新建任务；其它任务照常恢复 | `RecoveryReportTest` |
| 12 | 账本：正常 observe+rebuild；probe 抛错；rebuild 抛 `ReservationDeniedException`；UNKNOWN 快照 | 正常：`observe` 全部 `CONFIRMED/OBSERVED` 后 `rebuild`；UNKNOWN 不填 0；失败：记 `RTS-RES-*`/`012`、全部非终态 NEEDS_ATTENTION、不重放/不补单、不自动 `LOADED/CONFIRMED` | `RecoverySequenceTest`、`RecoveryFailureTest` |
| 13 | 恢复记录损坏/过新/旧版；计划或终态记录保存失败 | 损坏/过新/旧版→fail closed `012`+`RTS-DATA-*`，不覆盖/不删除原件，任务保持 RECOVERING，gate 关闭；计划保存失败→`016`、不迁移任务、旧记录保留；终态保存失败→`016`、旧记录保留、任务已安全落位、gate 开且不自动运行 | `RecoveryFailureTest` |
| 14 | 恢复期调度/启动顺序：`AutoRunGate` 全程；失败/成功 | 恢复完成前 gate=false：P021 不授租约、不 tick、不申请；任一 R0–R8 失败→gate 保持 false、`completed=false`、`recover()` 重入抛 `IllegalStateException`；成功后 gate=true，任务仍 PAUSED/NEEDS_ATTENTION，控制非 AUTO | `RecoverySequenceTest`、`RecoveryFailureTest` |

## 8. 施工步骤
1. 读 C01/C02/C09 与 P009/P017/P020/P021 落盘说明，确认 `TaskSchedulePort`（`markRecovering/markPaused/markNeedsAttention/deliverRecover`）、`InstructionExecutor.replayJournal/cancelUnsent/reconcile`、`ReservationLedger.observe/rebuild`、`recovery` kind/SCOPE；缺任一即 `BLOCKED(P022, P018/P021/P020/P009)`，不私改。
2. 先落 `RecoveryPhase`/`RecoveryTaskOutcome`/`RecoveryRecord`/`RecoveryRecordCodec`/`RecoveryCodes`/`RecoveryResult`/`RecoveryAutoRunGate`/`RecoveryProbe`；再落 `RecoveryCoordinator` 的 R0–R9（每阶段独立方法、先持久化后应用、失败即停）；`RecoveryCodes` 只引用既有码。
3. 写 4 个测试类：内存 `TaskSchedulePort`（可模拟重载：非终态重置为 RECOVERING）、内存 `IntentLog`/fake `InstructionExecutor` 或真实 P020 + 假 handler、内存 `ReservationLedger` fake、记录型 `DiagnosticSink`、内存 `DataStore`/`Codec` fake、固定 tick/`RecoveryProbe`；按 §7 正反例覆盖崩溃点/幂等/失败关闭，不依赖墙钟/随机/线程/真实磁盘/存档。
4. 运行 §9 命令与静态检查，记录输出后提交 PR；不改本包外文件。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.recovery.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\recovery -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|JsonParser\.parseString|parseReader|requestResume|requestAutoAfterPlayer"
```
- 期望：前两条 `BUILD SUCCESSFUL`，4 个测试类全通过、0 failed；前 5 类 import 无匹配；最后两项仅允许出现在注释（不得调用）；全量 `rtsPureTest` 不被破坏。**实机：未做**（纯核心；真实崩溃/重登/换服回读与容器/窗口核对由 P049/P147 实机验证，不得以无头测试冒充）。

## 10. GitHub 交付
- 分支 `pkg/P022-recovery`（从含 P009/P010/P017/P020/P021 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-recovery): add recovery coordinator, journal reconciliation and gating`、`test(r2-recovery): cover crash points, re-entry, ledger rebuild and fail-closed`；不合并、不 force push。
- PR 标题 `[P022] 恢复协调器`；标签 `r2` `wave-1` `priority-p0` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、R0–R9 顺序、不变量（不重放/不自动 AUTO/只落 PAUSED|NEEDS_ATTENTION/记录不覆盖）、P009/P017/P020/P021 接缝、命令输出、未实机、回执。

## 11. 红线与回执
- 红线：只写 §3；不改 API/C01/C02/C09、不改 P009/P017/P018/P019/P020/P021、不复制任务状态机/指令执行/账本/日志；不自动重发/重放/重试/新建/复活任务；不自动 `RESUME`/`ACKNOWLEDGE`/回 AUTO；不把未确认当成功/到账、不把 UNKNOWN 当空/0；不覆盖损坏/过新记录、不删隔离件/备份；不写诊断脱敏/日志文件；不引入 MC/Forge/Gson 新 API/旧代码；不建线程/定时器/静态可变；不新增错误码；越界即停并报 `BLOCKED`/`NEED_SHARED_CHANGE`。
- 回执（`04` §5.4）：结论 `DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件（10 生产 + 4 测试）；命令与通过/失败数；实机未做；偏离/未解决（含端口/`recovery` kind 缺口时的 `BLOCKED`）；给后继：P014 在 `recoverJournal()` 后、调度前调 `RecoveryCoordinator.recover()` 并把 `gate()` 交给 P021；P049/P147 用 `RecoveryResult`/`RecoveryReport` 展示玩家确认与实机回读；玩家确认经 P018 `ACKNOWLEDGE`/`RESUME` + P019 `requestResume`/`requestAutoAfterPlayer`。
