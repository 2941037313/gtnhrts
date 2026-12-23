# P018 · 任务模型、任务存储与生命周期

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P018 · 任务模型、任务存储与生命周期 |
| 模块 / 源集 | `core`（`rtsCore` 纯 Java；零 MC/Forge/GT/LWJGL/旧代码；持久化只经 P009 `DataStore`/`Codec`，不直接写文件） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W1 / W1-B / 顺序 18；前置 P002（`api.core` 冻结类型）、P009（`DataStore`/`Codec`/`ScopeId`）、P012（`Ticker`/`MainThread`）、P017（`LedgerTaskLookup`）；后继 P019/P020/P021/P022/P023/P024/P025、P073/P090/P118/P124/P126、P104/P109、P143 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/model/**`、`src/rtsCore/java/com/gtnhrts/rts/core/task/store/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/{TaskLifecycleTest,TaskGroupOrderTest,TaskPersistenceTest,TaskRecoveryTest}.java` 与 `test/core/task/testkit/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.task.lang`；修改：无 |
| 完成后状态 | `TaskService`（create/apply/reorder/find/list/rootGroup/group）、任务状态机、父子/组顺序/修订、`tasks` 单数据集持久化与 fail-closed、重载 RECOVERING/恢复收尾、`TaskRuntime`/`TaskKindRegistry`/`LedgerTaskLookup` 可纯测；不改 C01 类型/迁移与 P017 账本 |
| 契约引用 | C01 §2–§5（`TaskService`/`TaskAction`/`TaskState`/`TaskGroup`/`TaskFilter`/`TaskOutcome`/`TaskView`/`TaskFailure`/`TaskProgress`/`RTS-CORE-*`）、C02 §2（`LedgerTaskLookup` 接缝）、C09 §2/§5/§7（`tasks` 属 PLAYER、FAIL_CLOSED、启动加载）、C07 M6（诊断边界）、`04` §4、`09` ADR-06/07/17、P002/P003/P004/P009/P012/P017 |

## 1. 四层边界

- **做什么**：实现冻结的 `TaskService`（唯一公共写入口，含 CAS 修订）与内部 `TaskRuntime`（调度/指令/恢复的状态迁移写入口）：任务记录/状态机/修订、父子与级联、组队列顺序与组修订、`TaskKindRegistry`（kind→`TaskDriver` 唯一）、`TaskIdSource`、`tasks` 单数据集编解码与持久化（P009 `DataStore`）、fail-closed 存储状态、重载派生 `RECOVERING` 与恢复收尾、`TaskFacts` 只读事实、`LedgerTaskLookup` 实现；诊断走 `DiagnosticSink`。
- **不做什么**：不实现 `TaskContext`/调度器/tick 选中/控制权与租约（P021/P019）、指令生命周期/意图/收据（P020）、恢复报告与协调（P022）、组聚合/优先级/队列策略（P024）、诊断视图（P023）、账本（P017）、命令（P015）、UI（P104/P109）；不调 `TaskDriver` 回调、不发事件、不调用 `Minecraft`/世界/库存；不自动重试/删除任务；不新增状态/动作/错误码；不做团队/服务端。
- **以什么形式 / 做到什么程度**：`core.task.model` 放不可变 record/纯状态规则（`TaskRecord`、`TaskDocument`、`TaskGroupRecord`、`TaskFacts`、`TaskStateMachine`、`TaskRuleException`、`TaskIdSource`）；`core.task.store` 放端口与实现（`TaskStorePort`、`TaskStoreStatus`、`DataStoreTaskStore`、`TaskDocumentCodec`、`TaskKindRegistry`、`TaskRuntime`、`TaskServiceImpl`）；`tasks` 路径由 P009 按 `DataRoot`/`ScopeId` 生成（PLAYER、无维、name=`tasks`）；仅主线程串行，无锁/无后台线程/无可变全局静态。`compileRtsCoreJava` 通过、4 个纯测试类全绿；重登非终态任务为 `RECOVERING`、仅 `CANCEL` 可经 `apply`、恢复收尾后可 `ACKNOWLEDGE+RESUME`；坏 `tasks` fail-closed 不覆盖；P021 只经 `TaskRuntime`/`TaskService` 驱动；P017 经 `LedgerTaskLookup` 校验任务/父子；P023 只读 `TaskFacts`；无 UI/无 MC 成立。

## 2. 上下文与接缝（只读）

- 只读：C01 全文、C02 §2、C09 §2/§5/§7、`02` §6/§14、`04` §4、`09` ADR-06/07/17、C07 M6、`05` §4/§5、P002/P003/P004/P009/P012/P017 已落盘说明；不读旧任务管理器/旧队列实现。
- **P002/P003**：只引用 `api.core` 冻结类型与 `api.nav.PlayerControl`（仅语义；本包不调用）；`TaskContext`/`TaskDriver` 由 P021 在 tick 中构造/调用，P018 只提供 `TaskRuntime` 与 `TaskKindRegistry`；`READY→RUNNING` 的 AUTO+`ControlLease` 校验由 P021/P019 完成，`enterRunning` 只校验 `READY`。**C01 重载与恢复**：所有非终态任务在加载时派生为 `RECOVERING`（含 `DRAFT`；C01 不变量 6），不自动 `READY/RUNNING`；`apply` 对 `RECOVERING` 仅接受 `CANCEL`；`finishRecovery` 前 P020 必须已终结并清空 `activeInstruction`；`P022` 报告与 `recovery` 写盘归 P022/P009。
- **P009**：`DataStoreTaskStore` 用 `DataStore.handle(new DataKey(scope, DataKey.NO_DIMENSION, "tasks", "tasks"), new TaskDocumentCodec())`；`ScopeId` 必须 `PLAYER`（否则构造 `IllegalArgumentException`）；读/写/校验/备份/原子替换/隔离均归 P009，本包只编解码与映射 `RTS-DATA-*`→`RTS-CORE-016`；不直接 `Files`。`TaskStorePort` 隔离测试，`DataStoreTaskStore` 为唯一生产适配器。
- **P012/P017**：`Ticker.tick()` 记录 `createdAtTick/updatedAtTick/stateSinceTick/lastProgressTick`，`MainThread.assertMainThread("task")` 守卫公共/内部入口；`TaskRuntime extends LedgerTaskLookup`（`exists/scopeOf/isDirectParentChild/state`）供 P017 校验预留任务与 claim 父子；`TaskService`/`TaskRuntime`/`TaskKindRegistry` 以 owner `core` 注册进 `ServiceRegistry`，装配把 `TaskRuntime` 注入 `ReservationLedgerImpl`。
- **P020/P021/P022/P023/P024**：`TaskRuntime` 是任务状态唯一内部写入口，P021 在确认 AUTO/租约后调 `enterRunning/wake`，P020 调 `setActiveInstruction/clearActiveInstruction`，P022 在 P020 清理指令后调 `finishRecovery/failRecovery`；P023 只读 `TaskFacts`（`stateSinceTick/waitReasonKey/waitUntilTick/lastProgressTick/wakeRequested/updatedAtTick`）；P024 只能在 `core.task.group`/`queue` 新增聚合/优先级类，不得改 `model`/`store` 或绕过 `TaskRuntime`。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/task/model/  package-info.java TaskRecord.java TaskDocument.java TaskGroupRecord.java TaskFacts.java TaskStateMachine.java TaskRuleException.java TaskIdSource.java
src/rtsCore/java/com/gtnhrts/rts/core/task/store/  package-info.java TaskStorePort.java TaskStoreStatus.java DataStoreTaskStore.java TaskDocumentCodec.java TaskKindRegistry.java TaskRuntime.java TaskServiceImpl.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/  TaskLifecycleTest.java TaskGroupOrderTest.java TaskPersistenceTest.java TaskRecoveryTest.java  testkit/{FakeTaskStore.java,ManualTicker.java,SequenceTaskIds.java,RecordingSink.java,TaskFixtures.java}
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.task.lang
```

- 仅新增上列文件；`test/core/task/` 顶层只放上列 4 个测试类，不创建 `diag/`、`group/`、`queue/` 子目录（归 P023/P024）；语言片段只放 `rts.core.task.*` 键，en/zh 同键、UTF-8 无 BOM。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P001–P017 文件、`core/task/diag/**`、`core/task/group/**`、`core/task/queue/**`、`core/ledger/**`、`core/command/**`、`core/sched/**`、`core/action/**`、`core/control/**`、`core/recovery/**`、`core/store/**`、`core/diag/**`、旧源码/旧测试、语言/配置总表、`VERSION`、`docs/r2` 其它文件。

## 4. 契约与类型

- **冻结实现**：`api.core.TaskService` 全部方法（`create/apply/reorder/find/list/rootGroup/group`）；`TaskOutcome` 成功/拒绝语义按 P002；`apply` 只接受 `START/PAUSE/RESUME/CANCEL/ACKNOWLEDGE`（`CREATE`/`REORDER`→`003`）；未知任务 `002`、CAS 不匹配 `004`、非法迁移 `003`、父子/组重排约束 `005`、在途指令存在时完成/失败/恢复收尾 `008`、坏/过期指令 `007`、持久化/编解码/阻塞 `016`、不可恢复 `012`、规格非法 `001`；不新增错误码。
- **内部 seam（非 rtsApi）**：`TaskRuntime extends LedgerTaskLookup { void registerDriver(TaskDriver); Optional<TaskDriver> driver(TaskKind); TaskView enterRunning(TaskId); TaskView enterWaiting(TaskId,String,long); TaskView wake(TaskId); TaskView reportProgress(TaskId,TaskProgress); TaskView setActiveInstruction(TaskId,InstructionId); TaskView clearActiveInstruction(TaskId,InstructionId); TaskView completeTask(TaskId); TaskView failTask(TaskId,TaskFailure); TaskView needsAttention(TaskId,TaskFailure); TaskView finishRecovery(TaskId,boolean,TaskFailure); TaskView failRecovery(TaskId,TaskFailure); TaskFacts facts(TaskId); TaskStoreStatus storeStatus(); }`；内部迁移主线程串行、不要求 `expectedRevision`，非法状态/参数抛 `TaskRuleException(code,messageKey,args,taskId,revision)` 且无副作用；`TaskKindRegistry.register(TaskKind,TaskDriver)` 重复 kind/driver 抛 `IllegalArgumentException`、原值不变。
- **端口/类型/诊断/语言**：`TaskStorePort { Optional<StoredTasks> load(); String save(TaskDocument, String expectedChecksum); }`（`StoredTasks(doc, checksum)`）；`TaskStoreStatus(boolean blocked, String code, String messageKey)`；`TaskIdSource { TaskId next(); }`（默认 `UUID.randomUUID()`；测试固定序列）；`TaskDocumentCodec implements api.data.Codec<TaskDocument>`（dataVersion=1，严格未知字段/类型/引用/枚举，`api.data.Json` 编解码，不用 Gson）；`TaskFacts(stateSinceTick, waitReasonKey, waitUntilTick, lastProgressTick, wakeRequested, createdAtTick, updatedAtTick)`；`TaskRuleException` 仅内部控制流，不把异常文本当 UI 文案。`DiagnosticSink` 事件：加载失败/保存失败/阻塞（ERROR，`RTS-CORE-016` + 底层 `RTS-DATA-*` 于字段 `data.code`）、CAS 冲突（WARN `RTS-CORE-004`）；`moduleId=core`、`operationId=taskId`、`atMs=clock.millis()`、`seq=0`；字段只含 `taskId/code/revision/tick/state`，不含 params/标题/坐标/玩家名。语言键 `rts.core.task.{invalid-spec,not-found,illegal-transition,revision-conflict,parent-child,instruction-pending,stale-instruction,recovery-failed,persist-failed,store-blocked,driver-duplicate}`。

## 5. 实现规格

1. **记录/文档/装载**：`tasks` 单数据集存该 PLAYER scope 全部任务与组：`TaskRecord{id, spec(kind,titleKey,parent,params), state, progress, revision, failure, activeInstruction(可空), waitReasonKey(可空), waitUntilTick, wakeRequested, createdAtTick, stateSinceTick, lastProgressTick, updatedAtTick}`；`TaskGroupRecord{parent(可空), orderedChildren, revision}`；`TaskDocument{dataVersion=1, tasks, groups}`。加载：`load` 空→空文档；解码/校验失败（未知字段/类型/枚举/重复 id/子任务不在父组/组与 parent 不一致/悬空/顺序非法）或 P009 抛 `RTS-DATA-*` → **fail-closed blocked**：内存不加载、读为空、写一律 `016`（`store-blocked`）、记 1 条 ERROR、原文件/备份/隔离件不动、不重试不覆盖；无 `tasks` 损坏数据时仍可响应 `CANCEL`? 否：blocked 下 `apply` 返回 `016`。保存：校验编码→`save(newDoc, expectedChecksum)`→成功后才替换内存与 checksum；失败/`RTS-DATA-005`→不替换内存、置 blocked（冲突/IO）或仅拒绝（`TaskRuleException`/`TaskOutcome 016`），记诊断；`expectedChecksum` 始终取自上次成功 load/save。
2. **装载派生**：所有非终态（`DRAFT/READY/RUNNING/WAITING/PAUSED/NEEDS_ATTENTION/RECOVERING`）→`RECOVERING`，`revision+1`（内存派生，不写盘）、`stateSinceTick=tick`、清 `waitReasonKey/waitUntilTick/wakeRequested`；终态与 `activeInstruction/进度/失败` 保留；组顺序与组修订保留。`apply` 对 `RECOVERING` 仅接受 `CANCEL`（级联，`rev+1`）。
3. **create/apply/reorder**：`create(spec)`：`null→NPE`；`TaskKind` 未注册、`titleKey` 非 `rts.*`/空、`params` 键/值空或超限（键≤64、值≤1024、≤32 项）→`001`（无任务）；`parent` 非空须在本文档存在且非终态，否则 `005`（跨 scope 亦 `005`）；新 `TaskId`，DRAFT、rev=1、进度 `(0,-1,"")`、failure/active 空；追加到根/父子组尾部（组 rev+1；父 TaskView rev+1、`updatedAtTick`）；一个文档一次保存；成功 `TaskOutcome(true, newId, CREATE, DRAFT, 1, null)`。`apply(id,action,expectedRevision)`：`id/action` 空→NPE；`CREATE/REORDER`→`003`；找不到→`002`（outcome `taskId=id,state=DRAFT,revision=0`）；`expectedRevision!=view.revision`→`004`（无副作用）；`START`：DRAFT→READY，READY→READY 幂等接受（无写入、rev 不变），其它→`003`；`PAUSE`：READY/RUNNING/WAITING→PAUSED；`RESUME`：PAUSED→READY；`CANCEL`：任意非终态→CANCELLED，并级联全部非终态后代→CANCELLED（每任务 rev+1、stateSinceTick=tick）；`ACKNOWLEDGE`：NEEDS_ATTENTION→PAUSED、清 `failure`；其余 `003`。接受后除幂等 START 外 `revision+1`、`stateSinceTick=tick`；一次保存；失败返回 `016` 且内存不变。`apply` 不调用 driver、不改指令；`PAUSE` 时若有在途指令由 P021 处理（未确认→P021 调 `needsAttention` 使任务 `NEEDS_ATTENTION`），`RESUME` 前 P021 须确保 `activeInstruction==null`。`reorder(parentOrNull, ordered, expectedRevision)`：`parentOrNull` 非空须存在（否则 `002`）；`ordered` 必须恰为当前组成员排列（不重、不漏、不增），否则 `005`；`expectedRevision` 对组修订，不匹配 `004`；`ordered` 与当前同序→接受且不写入/不加修订；否则组 rev+1、新顺序（非根组同时父 rev+1）；一次保存；outcome `(true, parentOrNull, REORDER, state, groupRev, null)`，根队列 `taskId=null`、`state` 取 `DRAFT` 占位（P002 未定义专用占位，调用方读 `rootGroup()`）。`find` 缺失空；`list` 按过滤返回不可变快照（根先序、组内排队序）；`TaskFilter` 校验按 P002（`parent!=null && topLevelOnly`→`IllegalArgumentException`）；`rootGroup()` 恒在；`group(未知)` 返回 `(parentId, [], 0)`（P002）。终态任务保留在组与记录中，不删除。
4. **内部迁移规则**：`enterRunning` 仅 READY→RUNNING（rev+1、stateSinceTick）；`enterWaiting` 仅 RUNNING→WAITING（`reasonKey` 非空，`wakeAtTick>=0`，置等待字段、`wakeRequested=false`）；`wake` 仅 WAITING→RUNNING（清等待/flag）；`reportProgress` 任意非终态（校验 `done>=0/total<0 或 0<=done<=total`，同值 no-op，否则 rev+1、`lastProgressTick`）；`setActiveInstruction` 仅 RUNNING 且当前无在途、非空、`instruction.taskId==id`（否则 `006`/`007`，rev+1）；`clearActiveInstruction` 任意非终态且 id 等于当前在途（否则 `007`，清空、rev+1）；`completeTask` 仅 RUNNING/WAITING、无在途（`008`）、无非终态直接子任务（`005`）→COMPLETED；`failTask` 仅 RUNNING/WAITING、无在途（`008`）、`failure` 非空→FAILED 并级联取消非终态后代；`needsAttention` 仅 RUNNING/WAITING/PAUSED、`failure` 非空→NEEDS_ATTENTION（允许在途暂留，由 P020 清）；`finishRecovery` 仅 RECOVERING、`activeInstruction==null`（否则 `008`）：`needsAttention=false`→PAUSED（`failure=null`）、`true`→NEEDS_ATTENTION（`failure` 非空）；`failRecovery` 仅 RECOVERING、无在途→FAILED、`failure` 非空、级联取消、父唤醒；上述均 rev+1、stateSinceTick、一次保存，失败抛 `TaskRuleException(016)` 且内存不变。**唤醒**：子任务进入终态（complete/fail/cancel/级联）时若父处于 WAITING 仅置 `parent.wakeRequested=true` 并保存，不直接把父改 RUNNING；P021 读 `facts.wakeRequested`/`waitUntilTick`，在确认 AUTO+租约后调 `wake`。
5. **父子/组不变量**：每任务至多一父（`spec.parent` 不可变）；父子同文档/同 scope；父非终态才可建子；父 CANCEL/FAILED 级联取消非终态后代，父 COMPLETED 时不得有非终态子；子任务终态不改变父状态；组与 `TaskView.children` 均由 `groups` 顺序派生、互相一致；`TaskView.revision` 仅在视图字段变化时 +1，`TaskGroup.revision` 仅在成员/顺序变化时 +1；`wakeRequested` 不改变 TaskView/不改其 revision。
6. **并发/幂等/失败**：全部入口 `MainThread.assertMainThread("task")`（非主线程抛 `RTS-RUN-001` 且无副作用）；单线程串行、无锁、无后台线程；`START` on READY、同序 `reorder`、同值 `reportProgress` 为幂等 no-op；其余写方法非幂等（重复调用按新状态校验或 `003`/`007`）；CAS 失败无副作用；写失败不更新内存；`DataStoreTaskStore` 不调 `recover`/不删隔离件；`P009` `RTS-DATA-005` 映射 `016` 并 blocked，要求重启/显式恢复，不自行回滚覆盖。

## 6. 边界条件表（10 条，每行至少 1 个纯测试）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | `create`：合法新任务/子任务；未知 kind 或坏 title/params；父不存在/跨 scope/终态 | 成功：DRAFT、rev=1、组尾部、组 rev+1、父 rev+1；非法：`001`/`005` 无任务、无组变化 | `TaskLifecycleTest`、`TaskGroupOrderTest` |
| 2 | `apply` 迁移：START DRAFT→READY；READY 再 START；DRAFT PAUSE、READY RESUME、RUNNING ACK；CREATE/REORDER 经 apply | 合法迁移生效 rev+1；READY 上 START 幂等接受且不写入/不改 rev；其余 `003` 且无副作用 | `TaskLifecycleTest` |
| 3 | `apply` 未知任务；`expectedRevision` 不匹配；保存失败 | 未知 `002`（state=DRAFT,rev=0）；CAS `004` 无副作用；保存失败 `016` 且内存/修订/组不变 | `TaskLifecycleTest`、`TaskPersistenceTest` |
| 4 | 有在途指令时 `complete`/`fail`/恢复收尾；父 `complete` 仍有非终态子；父 CANCEL/FAILED 带子 | `008` 拒绝、无副作用；父 complete `005` 且状态不变；CANCEL/FAIL 级联取消全部非终态后代并逐任务 rev+1 | `TaskLifecycleTest`、`TaskRecoveryTest` |
| 5 | 子任务终态（完成/失败/取消）时父 WAITING；父 PAUSED/READY | 父 `wakeRequested=true` 并持久化，父状态仍 WAITING（不自动 RUNNING、不加 TaskView rev）；P021 经 `wake` 才 RUNNING；父非 WAITING 不改 | `TaskLifecycleTest`、`TaskGroupOrderTest` |
| 6 | `reorder`：合法排列；重复/缺失/多余/跨组；组 CAS 不匹配；同序重排；根组与父组 | 非法 `005`/`004` 无副作用；合法组 rev+1、父 rev+1、顺序持久；同序接受不写入；根 `taskId=null,state=DRAFT` 占位，非根 `taskId=parent` | `TaskGroupOrderTest` |
| 7 | `group(未知)`、`rootGroup` 初始、`list` 过滤（states/kind/parent/topLevelOnly）、`find` 缺失、`parent!=null && topLevelOnly` | 未知组 `(id,[],0)`；空根 `(null,[],0)`；列表根先序+组序、不可变；过滤正确；缺失空；非法过滤 `IllegalArgumentException` | `TaskGroupOrderTest` |
| 8 | 重载含 DRAFT/READY/RUNNING/WAITING/PAUSED/NEEDS_ATTENTION/终态；`apply` 对 RECOVERING；`finishRecovery`/`failRecovery`；ACK+RESUME | 非终态全派生 RECOVERING 且 rev+1（不写盘）；仅 CANCEL 可 apply；`finishRecovery` 得 PAUSED/NEEDS_ATTENTION；`failRecovery`→FAILED；ACK+RESUME 后 READY；终态不变；无自动 READY/RUNNING | `TaskRecoveryTest` |
| 9 | 重载带 activeInstruction；P020 清空/错 id；`finishRecovery` 时仍有在途；`complete/fail` 时残留 | 在途 id 保留至 `clearActiveInstruction`；错 id/迟到结果 `007` 不改状态、不回退已取消任务；仍有在途时 `finishRecovery`/`complete`/`fail` 均 `008`、无副作用 | `TaskRecoveryTest`、`TaskLifecycleTest` |
| 10 | `tasks` 损坏/超限/未知字段/过新；保存失败/`RTS-DATA-005` 冲突；`TaskRuntime` 非法迁移（非 READY enterRunning、非 WAITING wake、重复 setActive、非 RECOVERING finishRecovery） | 坏存储 fail-closed：读空、写 `016`、不覆盖/不重试、1 条 ERROR；保存/冲突失败内存不变并 blocked；内部非法迁移抛 `TaskRuleException`（`003`/`006`/`007`/`008`）无副作用、不调 driver | `TaskPersistenceTest`、`TaskRecoveryTest` |

## 7. 施工步骤

1. 拉分支 `pkg/P018-task-model`；核对 C01 §2–§5、P002 类型、P009 `DataStore`/`Codec`/`DataKey`、P017 `LedgerTaskLookup` 已落盘签名；确认 `core/task/model|store` 与 `test/core/task` 顶层未被 P023/P024 占用；否则停报。
2. 写 `model`（`TaskRecord`/`TaskDocument`/`TaskGroupRecord`/`TaskFacts`/`TaskStateMachine`/`TaskRuleException`/`TaskIdSource`）；写 `store`（`TaskStorePort`/`TaskStoreStatus`/`TaskDocumentCodec`/`DataStoreTaskStore`/`TaskKindRegistry`/`TaskRuntime`/`TaskServiceImpl`）；先跑通 create/apply/reorder 与 CAS/组修订，再接 `load` 派生/保存/blocked/`rebuild` 相关恢复收尾。
3. 写 4 个测试类与 testkit（`FakeTaskStore` 注入 load/save 失败与坏文档、`ManualTicker`、`SequenceTaskIds`、记录型 sink；`TaskPersistenceTest` 另用 P009 `DataStoreImpl`/`StoreFileOps` fake 做一次 codec+适配器往返）；覆盖 §6 10 行与 C01 §6 边界行；运行 §8 并检查 `src/rtsCore` 无 MC/Forge/旧代码/Gson 新 API；写 `core.task.lang` 双语言；记录输出并提交 PR。实机：**未做**（纯核心）；恢复/重登实机场景由 P022/P147 记录。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；不打包、不递增 `VERSION`。

```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.task.*" --console=plain
.\gradlew.bat rtsPureTest --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\task\model,src\rtsCore\java\com\gtnhrts\rts\core\task\store -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|JsonParser\.parseString|parseReader"
```

- 期望：前三条 `BUILD SUCCESSFUL`；`core.task.*` 4 个测试类全通过、0 failed；全量 `rtsPureTest` 不被破坏；最后一条无匹配（自身 `com.gtnhrts.rts.` 除外）。测试不依赖墙钟/真实存档/磁盘根目录（`FakeTaskStore` 与固定 tick）。

## 9. GitHub 交付、红线与回执

- 分支 `pkg/P018-task-model`（从含 P001–P017 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-task): add task model, store, state machine and TaskService`、`test(r2-task): cover transitions, groups, fail-closed store and recovery`；不合并、不 force push。PR 标题 `[P018] 任务模型、任务存储与生命周期`；标签 `r2` `wave-1` `priority-p0` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、C01 迁移/错误码映射、`TaskRuntime` 内部 seam、`tasks` 文档/codec/FAIL_CLOSED、RECOVERING 派生与恢复收尾、组/修订规则、`LedgerTaskLookup`、纯测试输出、未实机、偏离/未解决。
- 红线与回执：只写 §3；不改 C01/P002/P017/P009 文件；不新增任务状态/动作/错误码/公共 API 类型；`apply` 不调用 driver、不改指令、不直接改世界/账本；`TaskRuntime` 只做状态/持久化，不替 P021 判控制权/租约；不把坏 `tasks` 当空覆盖、不自动重试/恢复/开工；不建线程/可变全局静态；不引 MC/Forge/旧代码/Gson 新 API/新依赖；不伪造实机。回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过/失败数；未实机；偏离/未解决（P002“START 入组尾”与 C01 未规定——本包按“创建即入组尾、START 不改序”使 `TaskGroup`/`TaskView.children` 一致；`TaskOutcome.state` 根 REORDER 用 DRAFT 占位待 C01 明确；`TaskContext` 实现归 P021）；给后继：P021 经 `TaskRuntime`/`TaskKindRegistry`/`TaskFacts` 驱动并在 AUTO+租约后 `enterRunning/wake`，P020 管 `activeInstruction`，P022 先清指令再 `finishRecovery`，P017 注 `LedgerTaskLookup`，P023 读 `TaskFacts`。
