# P022 · 恢复协调器 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `d46d9d9`**（最终 clean 分支 `pkg/P022-recovery @ e257761`，提交 `8129f23`/`378fad1`/`e257761` 基于 `d08c112` 含P030/P021/P018 addendum/P016；2026-12-24 22:34 总控复核合入；独立 ASCII 镜像在最新主线实际运行 `r2Check --no-daemon` BUILD SUCCESSFUL 1m53s，**536 PASSED / 0 FAILED** = 纯测试507（既有491 + P022新增16：RecoveryReport3/Sequence4/Idempotency4/Failure5；119纯XML套件bad0，含ArchUnit门禁）+ r2Test29；与年糕16/16、整树536/0一致无回归。**无独立reviewer，仅总控复核，如实保留不称APPROVE**；caveat①P020 IntentReplay连续单在途限制/多未确认以仍UNCERTAIN场景测试，②TaskSchedulePort/ReservationLedger/DataStore/Probe为spec允许内存fake、真实P017/P009跨模块端到端与P018 adapter未在本包直测，③R8二级markNeedsAttention失败/R9 DONE保存失败/R7重试失败代码有测试未单独注入，④真实崩溃/重登/换服/容器未实机；均非阻断待P049/P147/P014等后续。未实机/未打包/未改版本）
- 分支 / worktree：`pkg/P022-recovery` @ `.agents/worktrees/P022-recovery`
- 基线：`rewrite-v2@5e7e13d` 新建；最终已 rebase 到 `rewrite-v2@d08c112`（含 P030 item-identity 合入、P021 `2a5f179`、P018 addendum、P016 ArchUnit/CI、P023、P020/P017/P019/P009/P010）
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增）

`src/rtsCore/java/com/gtnhrts/rts/core/recovery/` **10 生产文件**：
`package-info.java`、`RecoveryCodes.java`、`RecoveryPhase.java`、`RecoveryTaskOutcome.java`、`RecoveryRecord.java`、`RecoveryRecordCodec.java`、`RecoveryProbe.java`、`RecoveryResult.java`、`RecoveryAutoRunGate.java`、`RecoveryCoordinator.java`。

`src/rtsPureTest/java/com/gtnhrts/rts/test/core/recovery/` **4 测试类 / 16 @Test**：
`RecoveryReportTest` 3、`RecoverySequenceTest` 4、`RecoveryIdempotencyTest` 4、`RecoveryFailureTest` 5（测试内嵌 FakePort/FakeLedger/FakeDataStore/FakeProbe/TestHandler/MemoryLog，无新增 testkit 文件）。

新增本交接 + README 状态/证据。**未改** API/P009/P010/P017/P018/P019/P020/P021/P023/构建/语言/资源/旧源码/旧测试/CI/VERSION/其它包说明。

## 类型与契约

- `RecoveryPhase` 精确 11 名；`RecoveryTaskOutcome(TaskId, Disposition{PAUSED,NEEDS_ATTENTION})`；`RecoveryRecord(formatVersion=1, observedAtTick, worldRevision, phase, completed, outcomes, unconfirmedInstructions, diagnosticCodes)` 不可变有序；`RecoveryResult(completed,phase,report,outcomes,code,messageKey,fields)` report 恒非空、集合不可变；`RecoveryCodes` 仅引用既有 C01/C02 码；`RecoveryProbe` 四只读方法；`RecoveryAutoRunGate implements AutoRunGate` 初始 false，仅同包 Coordinator `close/open`，不切控制/不替代确认。
- `RecoveryRecordCodec implements Codec<RecoveryRecord>` dataVersion=1；encode 固定 8 白名单字段（outcomes 每项仅 taskId/disposition），decode 严格键集合、整型范围、枚举名、UUID、列表上限/字符串长度；未知/缺失/错类型/版本/不变量→`DataCodecException`；不写日志/无敏感字段。
- `RecoveryCoordinator` 构造签名与 §4 完全一致；`recover()` 同步不可重入（重入抛 IllegalStateException）、同实例任意首轮后（成功或失败）二次调用返回缓存同一对象零写入；`gate()/lastResult()/phase()/completed()`。

## 固定恢复顺序实现（R0–R9）

1. **R0 预检**：gate.close；校验 `playerScope.kind()==PLAYER`；`probe.tick/worldRevision/dimension` 校验非负/合法维；`control.requestPlayerOwnership(RECOVERY,tick)` 并确认 owner!=AUTO（正常 WAITING_PLAYER、租约空）；确认 `!executor.isBusy()`；`DataKey(playerScope,dim,"recovery","state")` 经 `DataStore.handle(load)`；DataStoreException→report 含012+`RTS-DATA-*`、fail012、不覆盖/不删除，任务不动；加载记录用 P009 public `EnvelopeCodec` 从 canonical payload 派生 expectedChecksum（缺失 null）。
2. **R1**：`port.snapshots()` + TurnOrder 根先序；每个非终态若状态非 RECOVERING→`markRecovering(id,rev)`，失败重读重试一次，仍失败 fail012；终态不动、RECOVERING 幂等跳过；保留 NEEDS_ATTENTION 且 failure 非009 的任务在 R5 继续 NEEDS（不清除既有账本/核对问题）；009 未确认可经后续确认降为 PAUSED。
3. **R2**：`executor.replayJournal()`；IntentLogException→fail closed，诊断含原码(016/012)+012，不截断/不改写日志，任务保持 RECOVERING、gate 关；意外 RuntimeException→012。
4. **R3**：按 `replay.instructions()` 日志顺序：UNSENT→`executor.cancelUnsent(entry,tick)`（不调 handler）；DISPATCHED/UNCERTAIN→`executor.reconcile(entry,tick)` 一次只读核对；TERMINAL→跳过。结果非 confirmed 或 UNCERTAIN→按日志顺序进 unconfirmed；IntentLogException→fail closed；意外 RuntimeException→012。缺失任务诊断002+012；终态任务/缺失任务未确认仍进报告但不复活/不改终态、不新建任务。
5. **R4**：`probe.storageSnapshots()`；只有 CONFIDENCE CONFIRMED/OBSERVED 才 `ledger.observe(snapshot)`；UNKNOWN/ESTIMATED/null→observationFailed、不填0/不 observe；所有成功 observe 后才 `ledger.rebuild(tick)`；observe/probe 失败记 `ReservationDeniedException.errorCode()` 或 `RTS-RES-015` +012；rebuild 失败记 errorCode 或 `RTS-RES-017` +012；任一失败全部非终态 NEEDS_ATTENTION、不补 LOADED/CONFIRMED、不重放/补单。
6. **R5**：按队列顺序构造 outcomes：taskId 命中 unconfirmed 或 observationFailed/ledgerFailed 或保留 NEEDS→NEEDS_ATTENTION，否则 PAUSED；report 有序 pause/needs/unconfirmed，诊断固定顺序去重 `012→016→009→017→002→RTS-RES-*→RTS-DATA-*`；unconfirmed 非空加入009。
7. **R6**：构造 phase=APPLY_TASKS、completed=false 的 RecoveryRecord，以 expectedChecksum 保存；保存失败→诊断 data.code+016，fail016、phase PERSIST_PLAN、任务尚未迁移保持 RECOVERING、旧记录保留、gate关。
8. **R7**：按队列顺序：NEEDS→`markNeedsAttention(id,rev,TaskFailure(code,"rts.core.recovery.needsAttention",{unconfirmed:n},false))`（未确认优先009，否则 observation失败012、ledger失败 RTS-RES-017/012）；PAUSED→`markPaused(id,rev)`；CAS失败重读重试一次，仍失败→fail012，已迁移保留、记录保持 APPLY_TASKS、gate关。P018 raw 从 RECOVERING 落位会清旧 active/wait/wake（P018 addendum 裁决语义）。
9. **R8**：按队列顺序每个任务 `port.deliverRecover(id, reportSnapshot)` 一次；RuntimeException 隔离→诊断012，若原 outcome PAUSED 则尝试 `markNeedsAttention`（成功则 outcome 改 NEEDS_ATTENTION；失败保留 PAUSED 只记诊断），不影响其它任务/已存计划；最终 report 按更新 outcomes 重建。
10. **R9**：构造 phase=DONE completed=true 新记录以最新 checksum 保存；保存失败记 data.code+016、旧记录保留、不覆盖，仍 gate.open、completed=true、phase DONE、code空；成功同样打开 gate、completed true、缓存 RecoveryResult。全程控制不切回 AUTO、不调用 requestResume/requestAutoAfterPlayer、不 RESUME/ACKNOWLEDGE、不 begin/tick/replay 指令。
11. **致命失败**：R0–R8 任一 fail→gate保持关闭、completed=false、缓存失败结果（不自动重试；新实例/重启可幂等重跑）；结果 code 为稳定码、messageKey `rts.core.recovery.*`、fields 仅安全 data.code；phase 为失败发生时阶段（INIT/MARK_RECOVERING/REPLAY_INTENTS/RECONCILE/REBUILD_LEDGER/PERSIST_PLAN/APPLY_TASKS/DELIVER_RECOVER；未使用 FAILED 终态替换阶段）。

诊断仅经 `DiagnosticSink.emit`：moduleId=`core.recovery`、sessionId 构造传入、operationId=`recovery`、seq0/atMs0、fields仅 code；不写日志/文件；sink 抛 RuntimeException 被吞不影响恢复。全部时间取 `probe.tick()`，无墙钟/线程/定时器/sleep/静态可变。

## 验证证据（TEMP ASCII 镜像，最终基线 d08c112）

- `.\gradlew.bat compileRtsCoreJava --console=plain --no-watch-fs` → BUILD SUCCESSFUL。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.recovery.*" --console=plain --no-watch-fs` → BUILD SUCCESSFUL；**16/16 PASSED**（Report3/Sequence4/Idempotency4/Failure5；0 failed/error/skipped）。
- `.\gradlew.bat compileRtsCoreJava r2Check --console=plain --no-watch-fs`（含 P016 ArchUnit/CI、P021、P023 全量）→ **BUILD SUCCESSFUL in 1m25s**；纯测试 **507/507 PASSED**（集成基线491含P030新增 + P02216；**119** 个纯 XML 套件 failures/errors/skipped 全0）；`r2Test` **29/29**（9套件）；总 **536/536**。
- 生产红线扫描 0 命中（含 spec 的 MC/Forge/LWJGL/com.gtnhrts 非rts/JsonParser/parseReader/requestResume/requestAutoAfterPlayer，及 Gson/文件IO/线程/锁/concurrent/墙钟/静态可变）；未新增 API/错误码/语言键。

### 覆盖摘要（16）

- **RecoveryReportTest(3)**：空恢复完成→空报告/空outcome/无诊断/记录DONE/gate开/控制WAITING_PLAYER；codec roundtrip + 未知/缺失/版本错误拒绝；未确认属终态/未知任务仍列报告且终态不动、未知不新建、记002/012/009，其它任务PAUSED。
- **RecoverySequenceTest(4)**：READY/WAITING→PAUSED、终态不动、顺序recover/pause/deliver；INTENT-only cancelUnsent→CANCELLED带证据、handler begin/tick/reconcile=0、任务PAUSED；DISPATCHED/UNCERTAIN真实P020 reconcile+UNCERTAIN→NEEDS_ATTENTION(009)、report pause/needs/unconfirmed、ledger observe→rebuild；deliver 时 gate全程false、完成后true、控制非AUTO、任务PAUSED。
- **RecoveryIdempotencyTest(4)**：同实例二次返回同一缓存、无store/事件写；跨会话仍UNCERTAIN不追加重复RESULT、保持NEEDS、记录仍NEEDS；后续确认→追加修正TERMINAL、任务PAUSED、unconfirmed清空；已有确认TERMINAL跳过reconcile/不追加、handler异常不触发。
- **RecoveryFailureTest(5)**：记录加载损坏→012+RTS-DATA-002、gate关、任务保持RECOVERING、不保存；计划保存失败→016+RTS-DATA-004、phase PERSIST_PLAN、旧记录保留、任务RECOVERING、无pause/deliver；ledger.observe ReservationDenied(RTS-RES-015)→全部非终态NEEDS_ATTENTION、不rebuild、012/015；driver交付异常→隔离012、outcome升级NEEDS_ATTENTION、任务NEEDS_ATTENTION、仍completed/gate开；重入抛IllegalStateException、gate保持关、之后重试可完成。

## Caveat / 待总控复核

1. **P020 IntentReplay 实际分组约束**：`IntentReplay.of` 要求每条指令记录连续且以 INTENT 开头；真实 P020 单在途保证崩溃时最多一条未结指令（尾部），P022 不修改 P020。测试使用真实 P020 `InstructionExecutor/IntentReplay/cancelUnsent/reconcile` 与内存 IntentLog；多个未确认的测试（终态/缺失任务）仅使用仍 UNCERTAIN 不追加的记录，避免制造 P020 会拒绝的 interleaved 日志。若总控要求同时多条未结指令，需要 P020 共享变更，本包未越界。
2. **测试替身边界**：TaskSchedulePort/ReservationLedger/DataStore/RecoveryProbe 为内存 fake（按 spec 施工步骤允许），验证 R0–R9 顺序、CAS/失败/幂等；真实 P017 ledger 公式与真实 P009 文件存储/恢复 kind 的跨模块端到端未在本包直测（`recovery` kind 已由 P009 Kinds 登记为 PLAYER+维 FAIL_CLOSED；codec 独立严格测试；checksum 用 P009 public EnvelopeCodec 派生，真实 P009 写入仍待集成/总控全量或后继 P014/P049 验证）。P018 真实 adapter 未在 P022 测试中使用（使用同签名 fake port）。
3. **R8 driver 异常后的 markNeedsAttention 失败路径**：代码保留 PAUSED 并只记012，但未单独测试该二级失败；R9 DONE 保存失败路径代码实现（仍gate开/completed true/旧记录保留）未单独注入测试；R7 CAS重试失败路径代码实现未单独测试。均为未覆盖分支 caveat，不是已证实缺陷。
4. **P019 控制**：仅调用 requestPlayerOwnership(RECOVERY,tick)，不调用任何 requestResume/requestAutoAfterPlayer；控制最终非AUTO；未验证真实 MC 控制/输入。
5. **无独立 reviewer / 未实机**：本轮无独立复审，待总控复核；真实崩溃/重登/换服回读与容器/窗口核对未做（按 spec 由 P049/P147 实机）；未打包/未递增版本。

## 回执

```text
P022 恢复协调器回执（年糕）
- 结论：DONE_WITH_CAVEAT（待总控复核合入）
- 写集：core.recovery 10 生产（严格 §3）+ 4 测试类16 @Test + P022交接/README；未改其它包/API
- 验证：core.recovery.* 16/16 PASSED；最终基于 d08c112（含P030）整树 compileRtsCoreJava r2Check BUILD SUCCESSFUL 1m25s，纯507/507（集成基线491+P02216，119套件bad0）+r2Test29/29=536/536
- 实机：未做/未打包/未递增版本；无独立reviewer
- 偏离/未解决：P020 IntentReplay contiguous-group 约束见 caveat1；测试为内存替身；R8二级失败/R9保存失败/R7重试分支未单测
```

## 给后继

- **P014**：在 `recoverJournal()` 之后、任何 `scheduler.tick` 之前同步调用一次 `RecoveryCoordinator.recover()`，把 `coordinator.gate()` 交给 P021；保持控制非 AUTO，等待玩家确认。构造需 PLAYER ScopeId、真实 DataStore/RecoveryProbe/ReservationLedger/InstructionExecutor/PlayerControl/DiagnosticSink。
- **玩家确认**：显示 `RecoveryResult.report()`（pause/needs/unconfirmed/diagnostics）；玩家经 P018 `ACKNOWLEDGE`（NEEDS→PAUSED）+ `RESUME`（PAUSED→READY）+ P019 `requestResume`/`requestAutoAfterPlayer` 显式恢复；P022 不自动做这些。
- **P049/P147**：实现真实 RecoveryProbe（UNKNOWN 不填0）、实机崩溃/重登/换服回读；P017/P009 真实集成验证。
