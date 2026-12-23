# P021 · 任务调度器、指令网关与 tick 预算

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P021 · 任务调度器、指令网关与 tick 预算 |
| 模块 / 源集 | `core` · `rtsCore`（纯 Java；零 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts.*`；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P0 / W1 / W1-E |
| 前置包 / 写集 | P018、P019、P020、P012；新增 `src/rtsCore/java/com/gtnhrts/rts/core/sched/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/sched/**`，不改既有文件 |
| 完成后状态 | 调度主循环、单指令网关、租约/轮转公平、唤醒、暂停/急停/让出、tick 预算可纯测；每 tick 确定性有界；不触世界/账本/存储/UI |
| 引用不重定义 | `api.core.*`（P002）、`api.nav.PlayerControl/ControlOwner/ControlLease`（P003）、`core.runtime.Clock/Budget`（P012）、`core.control.ControlStateMachine`（P019）、`core.action.InstructionExecutor/InstructionHandlerRegistry/AbortCause/InFlightView`（P020）、`core.task` 内部运行时（P018，见 §2）、`RTS-CORE-*` |

## 1. 四层边界
- **做什么**：`TaskScheduler.tick(tick, worldRevision)`：同步控制/世界修订，驱动在途指令（P020），交付结果，按队列顺序轮转租约并 tick RUNNING 任务，处理 `P`/`Shift+P`/玩家让出/取消/恢复门禁的反应，执行单指令网关（每任务每 tick ≤1 次申请、全局每 tick ≤1 次准入、全局 ≤1 在途）、唤醒判定、tick 预算与公平轮转；输出只读 `SchedulerSnapshot` 供 P023/UI。
- **不做什么**：不实现任务状态机/存储/父子/修订号/队列（P018/P024）；不实现指令生命周期/意图/收据/超时/reconcile（P020，只调用）；不实现 `PlayerControl` 状态机（P019，只调 `onWorldRevision/acquireAuto/releaseAuto` 并读状态）；不执行世界动作/不调 handler；不改预留/账本/库存；不读世界/容器；不做恢复顺序/报告（P022，只消费其 `AutoRunGate`）；不写诊断落盘/脱敏/事件总线/UI；不定义团队/服务端。
- **以什么形式**：`com.gtnhrts.rts.core.sched` 纯 Java 类/接口/record/enum；单写者、主线程；预算用 P012 `Budget`（单位预算恒有，毫秒预算仅 `maxMillisPerTick>0` 时经注入 `Clock` 启用）；时间只用 `long tick`；无阻塞/线程/定时器/`System.currentTimeMillis` 排序；无静态可变/`ThreadLocal`；诊断经 `DiagnosticSink`（P010）`RTS-CORE-*`，不写日志文件。
- **做到什么程度**：`compileRtsCoreJava` 通过；`SingleInstructionGateTest`、`SchedulerTickTest`、`SchedulerFairnessTest`、`SchedulerPauseYieldTest` 全绿；覆盖 C01 边界 #1/#2/#4/#5/#6/#7/#9/#10 与 C03 #17/#18 调度侧；**未实机**（无 MC；真实按键/窗口/输入由 P107/P044/P041 验证）。

## 2. 上下文与接缝
- 只读：`02` §6/§14、`04` §3–§4、`05` §4/§5、`09` ADR-06/07/17、C01 全文、C03 §4/§6/§9、P002/P012/P018/P019/P020/P023；`index/packages.csv` P021 行；不读旧 `TaskManager`/`GuiClickDriver` 源码。
- **P018 接缝（必须落盘，否则 `BLOCKED(P021, P018)`）**：P021 定义 `TaskSchedulePort`，由装配/适配层以 P018 包内公开入口实现，要求 P018 提供：`find/list/rootGroup/group`（C01 已有）、按 `TaskKind` 取 `TaskDriver`、`bindContext(taskId, tick, InstructionAdmission)`（`TaskContext.requestInstruction` 必须委托给注入的受理器）、`WaitInfo`（`wakeAtTick`/`reasonKey`/`woken`）、内部迁移 `markRunning`（READY→RUNNING）、`markWaitingWoken`（WAITING→RUNNING）、`markPaused`、`markNeedsAttention`、`markRecovering`、`deliverRecover(taskId, RecoveryReport)`。P021 不复制任务状态机/存储；缺任一入口即停工报 `BLOCKED`，不私改 P018/C01。
- 其余接缝：P019 提供 `ControlStateMachine`（`onWorldRevision/acquireAuto/releaseAuto/state/lastTransition`）；`P`/`Shift+P` 由 P107/热键桥直接调 `PlayerControl.requestPause/requestEmergencyStop`，P021 只观察状态变化；P020 提供 `precheck/begin/tick/requestCancel/isBusy/inFlight`；P022 实现 `AutoRunGate` 并在恢复前保持 false；P014/R2Runtime 持有唯一 tick 计数并传 `tick`；P010 提供 `DiagnosticSink`。缺口先报 `BLOCKED`/`NEED_SHARED_CHANGE`。

## 3. 精确写集
```text
src/rtsCore/java/com/gtnhrts/rts/core/sched/
  package-info.java SchedCodes.java SchedulerConfig.java AutoRunGate.java TaskSchedulePort.java InstructionAdmission.java
  AdmissionResult.java SingleInstructionGate.java TurnOrder.java WakeupSet.java TickBudget.java
  SchedulerSnapshot.java SchedulerTickResult.java TaskScheduler.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/sched/
  SingleInstructionGateTest.java SchedulerTickTest.java SchedulerFairnessTest.java SchedulerPauseYieldTest.java
```
- 上列 13 个生产文件 + 4 个测试全部**新增**；禁止修改 `build.gradle.kts`、`rtsApi/**`、P001–P020/P022–P028 文件、任务存储、handler、资源/语言、旧源码/旧测试、`VERSION`、CI、其它包说明。

## 4. 契约与类型
- 冻结引用：`TaskId/TaskKind/TaskState/TaskView/TaskGroup/TaskContext/TaskDriver/TaskService/TaskOutcome/TaskFailure/Instruction/InstructionId/InstructionPolicy/InstructionResult/InstructionStatus/InstructionProgress/RecoveryReport/RtsServices`；`PlayerControl/ControlOwner/ControlLease`；`Clock/Budget`；`InstructionExecutor/InFlightView/AbortCause/InstructionHandlerRegistry`；`RTS-CORE-*`；本包不新增公共 API 类型/错误码。

| 本包类型（`core.sched`） | 签名/语义 |
|---|---|
| `SchedulerConfig` | `(int maxServiceUnitsPerTick, long maxMillisPerTick)`；默认 `(64, 2)`；前者 ≥1、后者 ≥0（0=仅单位预算）；不写配置键，由装配层构造 |
| `AutoRunGate` | `boolean allowsAutoRun()`；恢复门禁由 P022 实现；false 时不授租约、不 tick driver、不申请；默认装配为 `true` |
| `TaskSchedulePort` | `Optional<TaskView> find(TaskId)`、`List<TaskView> snapshots()`、`TaskGroup rootGroup()`、`TaskGroup group(TaskId)`、`TaskDriver driverFor(TaskKind)`、`TaskContext bindContext(TaskId, long tick, InstructionAdmission)`、`Optional<WaitInfo> waitInfo(TaskId)`、`boolean markRunning(TaskId, long rev)`、`boolean markWaitingWoken(TaskId, long rev)`、`boolean markPaused(TaskId, long rev)`、`boolean markNeedsAttention(TaskId, long rev, TaskFailure)`、`boolean markRecovering(TaskId, long rev)`、`void deliverRecover(TaskId, RecoveryReport)`；`WaitInfo(long wakeAtTick, String reasonKey, boolean woken)`；迁移失败返回 false 不抛（CAS 语义由 P018 保证） |
| `InstructionAdmission` / `AdmissionResult` | `AdmissionResult request(TaskId, long taskRevision, Instruction, long tick)`（P018 的 `TaskContext.requestInstruction` 只取 `accepted`）；`record AdmissionResult(boolean accepted, String code, String messageKey, InstructionResult result/*accepted 时非空*/)` |
| `SingleInstructionGate` | 实现 `InstructionAdmission`；`beginTick(long tick, long worldRevision)`；`request(...)`；`InstructionResult takeImmediateResult()`（本 tick `begin` 直接返回的终态，取走清空）；`boolean admittedThisTick()`；`void onTurnEnd()`（清 active/准入标记，保留在途事实）；固定检查顺序见 §6 |
| `TurnOrder` / `WakeupSet` / `TickBudget` | `TurnOrder.flatten(port, snapshots)` 返回根先序（根队列序；子任务按各自组序）的不可变 `List<TaskId>`；`WakeupSet` 判定 `timerDue/childrenDone/woken/resultReady`；`TickBudget(config, clock, tick)` 包装 P012 `Budget`，`tryService()`/`exhausted()`/`usedUnits()` |
| `SchedulerSnapshot` | `(tick, worldRevision, controlOwner, leaseTaskId, activeTaskId, gateBusy, gateInstructionId, serviceOrder, codes)`；全部不可变、只读 |
| `SchedulerTickResult` | `(tick, serviced, deferred, admitted, delivered, budgetExhausted, codes)`；用于测试与 P023 诊断采集 |
| `TaskScheduler` | 构造 `(SchedulerConfig, Clock, TaskSchedulePort, ControlStateMachine, InstructionExecutor, AutoRunGate, DiagnosticSink)`；`SchedulerTickResult tick(long tick, long worldRevision)`；`SchedulerSnapshot snapshot()`；`SingleInstructionGate gate()`；全部 `@MainThread`、`tick` 不可重入 |

## 5. 实现规格
**控制状态反应表**（每 tick 先 `onWorldRevision` 再按当前 `ControlOwner` 处理；`AutoRunGate=false` 或存在 `RECOVERING` 任务时只走安全路径）：

| 控制/触发 | 调度行为 |
|---|---|
| `AUTO` 且 gate 开 | 在途指令优先；无在途时从 `turnCursor` 起按 `TurnOrder` 轮转选 active（候选：RUNNING、READY、到期的 WAITING）并授租约；RUNNING 任务按队列序 tick（预算内）；仅 active 可申请；每 tick ≤1 准入 |
| `PLAYER` / `WAITING_PLAYER` | 立即 `releaseAuto`；在途按 `cancelOnYield`：true→`requestCancel(PLAYER_YIELD)`，false→仅确认不再发新动作；不新申请（011）；任务保持原状态、不自动 PAUSED；在途结果确认→交付/保持，`UNCERTAIN`→owner `NEEDS_ATTENTION`；回 `AUTO`（玩家重核后）从游标恢复，不抢回 |
| `PAUSED`（`P`） | 当前任务=`在途 owner > 租约持有者 > 最近 active`；`markPaused`；在途 `requestCancel(PAUSE)` 并继续核验；确认→保持 PAUSED，未确认→`NEEDS_ATTENTION`；所有任务不新申请；不切下一项 |
| `STOPPED`（`Shift+P`） | 释放租约；全部非终态且可暂停（READY/RUNNING/WAITING/PAUSED）→`markPaused`；在途 `requestCancel(EMERGENCY_STOP)`；`UNCERTAIN`→owner `NEEDS_ATTENTION`；不自动切下一项；仅显式 `requestResume` 回 AUTO 后恢复 |
| 恢复门禁 | `AutoRunGate=false`：不授租约、不 tick driver、不申请、不交付新指令（启动前应无在途）；gate 开且任务为 PAUSED/NEEDS_ATTENTION 时仍不自动 RUNNING，须玩家动作 |
| 在途 owner 状态突变 | 终态→`requestCancel(TASK_CANCEL)`，结果到达后丢弃并记 `007`、任务不复活；PAUSED→`requestCancel(PAUSE)`；`NEEDS_ATTENTION`→`requestCancel(PAUSE)`；均继续 tick 至终结 |

- **输入/输出**：`tick` 必须严格递增；同 tick 重复调用返回空结果无副作用；递减抛 `IllegalArgumentException`。`tick` 返回 `SchedulerTickResult`；`snapshot()` 只读；driver/handler 回调在 `tick` 内同步发生，`TaskContext.requestInstruction` 仅在本 tick 内、该任务 RUNNING 时有效；回调内重入 `tick` 抛 `IllegalStateException`。
- **错误码**（gate 拒绝码 + 诊断）：`006` 已有在途/待落盘结果、同 tick 第二次申请、同 tick 已准入、非 RUNNING；`011` 非 AUTO、无租约或租约不属该任务；`017` kind 未注册；`010` `InstructionId` 复用；`007` 迟到/不匹配结果、终态任务结果；`016` 意图/结果落盘失败（P020 抛出，网关拒绝并记诊断，不建在途）；`009` 指令 UNCERTAIN；`012` 恢复/不一致/driver 异常边界隔离。`001/002/003/004/005/008/013/014/015` 归 P018/P015/P025。
- **并发**：仅主线程（客户端 tick 线程）调用；不加锁、不建线程/定时器、不 sleep/不阻塞；不读墙钟排序；`DiagnosticSink.emit` 只发事件；`Budget` 用注入 `Clock`（仅毫秒预算）且耗尽只推迟非安全路径。
- **幂等**：同 tick 重复 `tick` 无副作用；同任务同 tick 第二次申请拒绝 `006`；`beginTick` 重置每 tick 准入与申请标记；`acquireAuto` 同任务已持有不重复获取、不重复 bump 修订；结果只交付一次（P020 保证落盘/清除），重复/迟到丢弃 `007`；`P`/`Shift+P`/玩家让出重复观察不重复迁移（`markPaused`/`markNeedsAttention` CAS 失败即跳过）。
- **恢复**：启动/重载后 `AutoRunGate=false`、控制非 AUTO、任务 RECOVERING/PAUSED/NEEDS_ATTENTION；P021 不选 RECOVERING、不自动 RUNNING/不申请；P022 完成后 gate 打开，控制仍非 AUTO；玩家 `ACKNOWLEDGE`（NEEDS_ATTENTION→PAUSED）+`RESUME`（PAUSED→READY）+`requestResume`/`requestAutoAfterPlayer` 后，调度器才按队列顺序从首任务恢复；不重放旧指令。

## 6. 算法预置（单指令网关 / 公平 / 唤醒）
1. **单指令网关（固定检查顺序）**：`beginTick` 重置 `admittedThisTick` 与 `active`；`request` 依次：任务存在且 `RUNNING`（否则 `006`）→ 同一任务本 tick 已申请（`006`）→ 非 `AUTO`（`011`）→ 租约空或 `lease.taskId!=taskId`（`011`）→ `executor.isBusy()`（`006`）→ 本 tick 已准入（`006`）→ `executor.precheck`（`017`/`010`/`006`）→ 标记申请 → `executor.begin`（`IntentLogException`→拒绝 `016`，无准入）→ 成功则 `admittedThisTick=true`、`lastAdmitted=task`，`RUN` 留在途、终态存入 `immediateResult`。被拒返回 `accepted=false`、无 INTENT/无世界动作/不改任务；命中计入 `codes`，预期等待（非轮次无租约/在途）不升级告警。
2. **调度主循环**（每 tick 顺序）：① `control.onWorldRevision(worldRevision, tick)`；② 读取 `AutoRunGate`/控制/任务快照；按上表执行让出/暂停/急停/取消反应；③ 若 `executor.isBusy()`：`executor.tick(tick)`（**必做、不受预算限制**），终态且 `RESULT` 已落盘→取出结果；`IntentLogException(016)`→记诊断、留在途、本 tick 不再 tick 该 owner；④ 若 `AUTO` 且 gate 开：`active=在途 owner`（若有），否则从 `turnCursor` 起选首个可运行任务（RUNNING 或 READY 或 WAITING 到期/被唤醒）；为 active 取得/保留租约（同任务已持有不重复 acquire；`READY`→`markRunning`，WAITING→`markWaitingWoken`，失败则重读跳过）；⑤ 按 `TurnOrder` tick RUNNING 任务（active 必做，其余按预算，`WakeupSet`/`resultReady` 的 WAITING 任务不 tick driver）；⑥ 交付：本 tick 的确认终态结果在下一次 tick 前调 `driver.onInstructionResult` 一次（owner 为 WAITING 时先交付、再按唤醒规则转 RUNNING）；`UNCERTAIN`→ owner（非终态）`markNeedsAttention` 并交付结果，不切下一项；终态 owner 的结果丢弃并记 `007`；⑦ 依据是否准入/RUN/await/终结更新 `turnCursor`（active 的下一队列成员）并释放租约；`await` 或终态释放；在途未终结则租约留在 owner；⑧ 返回 `SchedulerTickResult`。
3. **公平与预算**：`TurnOrder` 为根先序队列序；`turnCursor` 为上一次 turn 结束任务的后继（环回）；每 tick 至多 1 次新准入，且 active 才能准入；指令在途跨 tick 时租约留在 owner；在途终结后下一 tick 从游标后继起选 active，避免队首连续独占（两 RUNNING 任务 A/B 时，A 的指令终结后 B 在 ≤2 个 tick 内获得准入）；`READY/WAITING` 只在被选中且获租约时进入 RUNNING；`Budget`：在途 tick、控制/让出/急停/取消处理为必做；`maxServiceUnitsPerTick` 限制每 tick 的 driver tick 次数（active 至少 1 次；其余每次 1 unit）；`maxMillisPerTick>0` 时另用 `Clock` 毫秒预算；耗尽时跳过未 tick 的 RUNNING 任务，记录 `deferred`，下一 tick 从被跳过的第一个任务起继续（`turnCursor` 前移），保证任一可运行任务在 ≤可运行任务数（预算不足时再加被跳过的 tick 数）内得到服务；不饿死、不重复 tick 同一任务；`turnCursor` 不改变队列顺序本身。
4. **唤醒**：来源仅四类——`wakeAtTick>0 && tick>=wakeAtTick`（到期；`0` 无定时）、全部子任务终态（由快照计算）、`TX` 结果到达（`resultReady`）、P018 `woken=true`（`TaskContext.wake`）。唤醒判定在每 tick 选择前完成，仅决定“可运行”；`WAITING→RUNNING` 必须同时取得租约（无租约/非 AUTO 保持 WAITING）；到期/唤醒任务按队列顺序与 READY 同列竞争轮转；`wakeAtTick` 已过期的任务在首个可服务 tick 处理；外部等待（无定时/无子任务/无在途/无结果）不轮询、不空转，只由 `woken`/结果/子任务触发；不建定时器线程，不读墙钟。

## 7. 边界表（12 条，每条至少 1 个纯测试）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 非 AUTO 下 driver 申请（含让出/暂停/急停后） | false、`011`、不写 INTENT、无动作、任务不变 | `SingleInstructionGateTest`、`SchedulerPauseYieldTest` |
| 2 | RUNNING 但非当前轮次/无租约时申请 | false、`011`；不升级告警；下轮可申请；任务保持 RUNNING | `SingleInstructionGateTest`、`SchedulerFairnessTest` |
| 3 | 已有在途/待落盘结果；同任务同 tick 第二次申请；同 tick 已准入 | 均 false、`006`；不排队、不替换、不重复准入 | `SingleInstructionGateTest` |
| 4 | 同 tick 两个 RUNNING 任务（A、B）都想发世界动作 | 按队列/轮转至多 1 条进入 INTENT；另一个保持原状等待；不切队列；B 在 ≤2 tick 内获准入 | `SchedulerFairnessTest` |
| 5 | 申请未注册 kind；复用 InstructionId | false、`017`/`010`；不写 INTENT、无动作 | `SingleInstructionGateTest` |
| 6 | 指令终态确认落盘 | `onInstructionResult` 在下一次 tick 前交付一次；任务按 driver 推进；重复/迟到结果丢弃 `007`，不重放 | `SchedulerTickTest` |
| 7 | 指令 `UNCERTAIN`（超时/异常/窗口丢失） | owner 非终态→`NEEDS_ATTENTION`；不自动切下一项；不重放；释放租约；等待玩家 ACKNOWLEDGE | `SchedulerTickTest` |
| 8 | `P`：当前任务在途 | `markPaused`+`requestCancel(PAUSE)`；确认→保持 PAUSED；未确认→`NEEDS_ATTENTION`；其它任务不得新申请；不切下一项 | `SchedulerPauseYieldTest` |
| 9 | `Shift+P`：多任务在途/等待 | 释放租约；可暂停非终态任务→PAUSED；在途 `requestCancel(EMERGENCY_STOP)`；`UNCERTAIN`→owner `NEEDS_ATTENTION`；其余保持 PAUSED；不自动切下一项 | `SchedulerPauseYieldTest` |
| 10 | 玩家接管/开容器/Esc → `PLAYER/WAITING_PLAYER` | 立即清租约；在途按 `cancelOnYield`：true 取消并核验，false 仅确认；任务不自动 PAUSED；回 AUTO 后从游标恢复，不抢回 | `SchedulerPauseYieldTest` |
| 11 | 在途任务被外部取消（终态）或置 PAUSED | `requestCancel(TASK_CANCEL/PAUSE)` 并核验；终态任务的结果丢弃 `007`、不复活；`UNCERTAIN` 仍隔离；不回滚已确认部分 | `SchedulerTickTest` |
| 12 | 唤醒与恢复门禁：定时到期/子任务终态/结果/wake；`RECOVERING`/`AutoRunGate=false` | 仅置可运行；获租约才 `WAITING→RUNNING`；`wakeAtTick=0` 无定时、外部等待不轮询；`RECOVERING`/gate 关不授租约不 tick 不申请；恢复后不自动 RUNNING | `SchedulerTickTest` |

## 8. 施工步骤
1. 读 C01/C03 与 P012/P018/P019/P020 落盘说明，确认 `TaskSchedulePort` 所需 P018 入口与 `InstructionExecutor` 签名；缺任一即 `BLOCKED(P021, P018/P020)`，不复制任务状态机/指令执行。
2. 先落 `SchedulerConfig`/`AutoRunGate`/`TaskSchedulePort`/`InstructionAdmission`/`AdmissionResult`/`TurnOrder`/`WakeupSet`/`TickBudget`，再落 `SingleInstructionGate`（§6.1 顺序）与 `TaskScheduler`（§6.2）；`SchedCodes` 只放 C01 已有码。
3. 写 4 个测试类：内存 `TaskSchedulePort` fake（模拟状态/修订/唤醒/结果交付）、记录型 `DiagnosticSink`、固定 tick/`Clock`、可注入 `AutoRunGate`；按 §7 覆盖抢占/急停/让出/公平/预算/恢复门禁；不依赖墙钟/随机/线程/磁盘/handler 实现。
4. 运行 §9 命令与静态检查，记录输出后提交 PR；不改本包外文件。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.sched.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\sched -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|System\.currentTimeMillis|Thread\.sleep"
```
- 期望：前两条 `BUILD SUCCESSFUL`，4 个测试类全通过、0 failed；静态检查无匹配；全量 `rtsPureTest` 不被破坏。**实机：未做**（纯核心调度；真实按键/窗口/输入执行由 P107/P044/P041 验证）。

## 10. GitHub 交付
- 分支 `pkg/P021-task-scheduler`（从含 P012/P018/P019/P020 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-sched): add task scheduler, single instruction gate and tick budget`、`test(r2-sched): cover gate precedence, fairness, wakeups and pause/stop`；不合并、不 force push。
- PR 标题 `[P021] 任务调度器、指令网关与 tick 预算`；标签 `r2` `wave-1` `priority-p0` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、网关检查顺序、公平/预算/唤醒、P018/P019/P020/P022 接缝、命令输出、未实机、回执。

## 11. 红线与回执
- 红线：只写 §3；不复制/改写任务状态机或存储、不改 C01/P018/P019/P020；不直接调 handler/世界/账本/端口；不建线程/定时器/阻塞/墙钟排序；不新增 API/错误码；不写日志/语言/配置；不自动 RUNNING RECOVERING、不重放未确认；`P`/`Shift+P`/玩家让出优先于自动执行；不自动切下一项；越界即停。
- 回执（`04` §5.4）：结论 `DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件（13 生产 + 4 测试）；命令与通过/失败数；实机未做；偏离/未解决（含 P018 入口缺失时的 `BLOCKED(P021, P018)`）；给后继：P022 用 `AutoRunGate`/`TaskSchedulePort.markRecovering/markPaused/markNeedsAttention/deliverRecover`，P023 用 `SchedulerSnapshot`/`SchedulerTickResult`，P014 每 tick 调 `tick(tick, worldRevision)`。
