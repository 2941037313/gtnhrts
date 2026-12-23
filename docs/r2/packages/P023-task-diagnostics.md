# P023 · 任务诊断、阻塞原因与进度视图

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P023 · 任务诊断、阻塞原因与进度视图 |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java；零 MC/Forge/Gson/旧代码，测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P1 / W1 / W1-G |
| 顺序 / 前置 | 顺序 23；前置 P010（诊断）、P018（任务模型）、P020（指令与证据） |
| 后继影响 | P109（任务/队列/诊断页）、P115（模块/诊断导出）、P141（诊断采集）；经 `api.diag.DiagnosticView` 被 UI 只读消费 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/diag/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/diag/**`；新增 `src/main/resources/assets/gtnhrts/rtslang/en_US/core.taskdiag.lang`、`zh_CN/core.taskdiag.lang`；修改：无 |
| 完成后状态 | 阻塞原因/证据/建议动作/进度快照/诊断视图装配可纯测；只读、无副作用、确定性；只填 `DiagnosticView`，脱敏/导出仍归 P010 |
| 契约引用 | C01 §2/§3/§5/§7（`TaskView`/`TaskProgress`/`TaskFailure`/`RecoveryReport`/`RTS-CORE-*`）、C07 §2–§4/§6/§8（`DiagnosticView`/`DiagnosticField`/`DiagnosticAction`/`Severity`）、`04` §4/§5 |

## 1. 四层边界
- **做什么**：把任务/指令/等待/恢复事实折算成稳定的阻塞原因（`RTS-TASK-*` 原因码）、可核对证据、建议动作、进度快照与 `DiagnosticView`，供任务页、诊断页与导出只读消费。
- **不做什么**：不改任务状态/修订/队列；不申请或执行指令、不写意图/收据；不发事件、不写视图存储（P026）；不重排队列/聚合父子（P024）；不做权限拒绝（P025）与模块健康（P028）；不实现脱敏、轮转、导出、sink（P010）；不读世界/背包/容器/时钟；不写团队/服务端。
- **以什么形式**：`com.gtnhrts.rts.core.task.diag` 下的纯 Java record/枚举与无状态装配器；输入是调用方在同一 tick 采集的只读事实，输出全部不可变；时间只用 `long tick`；无静态可变状态、无后台线程。
- **做到什么程度**：C01 的每个非终态任务都得到唯一阻塞原因或明确的“执行中无阻塞”；原因、证据、动作、进度可解释且可重复；证据只含稳定 id/状态/消息键；敏感项只以 `sensitive=true` 交给 P010；不对玩家显示原始异常文本。

## 2. 上下文与接缝（只读）
- 只读：`02` §6/§10/§14、`04` §3.3/§4、`05` §4/§5、`09` ADR-06/07/17、C01 §2/§3/§5、C07 §2–§4/§6、P002、P007、P010、P018、P020、`index/packages.csv` 的 P023 行；不读旧代码。
- **P018**：提供 `TaskView`（状态/进度/修订/子任务/在途指令/失败）与当前等待键、`stateSinceTick`、`lastProgressTick`；P023 不 import 其存储/状态机实现，只消费 `TaskView` 与本包事实 record。
- **P020**：提供当前 `InstructionStatus`/`code`/`messageKey` 与证据字段（以 `DiagnosticField` 给出）、`RecoveryReport` 中的未确认项；P023 不解释指令或领域语义。
- **P010/P026**：`DiagnosticView` 的脱敏、`sensitive` 遮蔽、序号、队列与导出归 P010/P026；本包只填字段、`sensitive` 与动作，不写文件/日志、不发诊断事件。
- **P021/P024/P109**：队列位置 `queueAhead`、唯一指令闸门占用 `singleActionGateBusy` 由 P021/P024 事实提供；P109 只读 `DiagnosticView` 并把 `DiagnosticAction` 转为 `UiCommand`；本包不调用 `CommandBus`。
- **依赖缺口处理**：P010/P018/P020 的包说明晚于本文件落盘时，以已冻结的 C01/C07 类型与 P002/P007 为准；若其公开类型与本节事实字段无法对接，按 `04` §5.4 报 `NEED_SHARED_CHANGE`，不在本包新造共享类型。

## 3. 精确写集
```text
src/rtsCore/java/com/gtnhrts/rts/core/task/diag/
  TaskBlockKind.java  TaskBlockReason.java  TaskProgressSnapshot.java  TaskDiagnosticFacts.java
  TaskDiagPolicy.java  TaskDiagnosticReport.java  TaskDiagCommands.java  TaskDiagnosticAssembler.java  package-info.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/diag/
  TaskBlockReasonMappingTest.java  TaskDiagnosticAssemblyTest.java  TaskProgressSnapshotTest.java  TaskDiagBoundaryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/core.taskdiag.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/core.taskdiag.lang
```
- 只新增上列文件；语言片段只放 `rts.core.taskdiag.*` 键，双语言同键、UTF-8 无 BOM，不写共享总表。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P001–P022 文件、`core/event/**`、`core/view/**`、`core/module/health/**`、`core/perm/**`、其它包的 `core.*.lang`、旧源码/旧测试、`VERSION`、CI、`docs/r2` 其它文件。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.core.task.diag`）
引用不重定义：`api.core.TaskId/TaskView/TaskState/TaskProgress/TaskFailure/TaskAction/TaskKind/RecoveryReport`、`api.nav.ControlOwner`（P003 落盘，经 `rtsCore→rtsApi` 可见；不另建输入所有权状态）、`api.diag.DiagnosticView/DiagnosticField/DiagnosticAction/Severity`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `enum TaskBlockKind` | `NOT_STARTED, QUEUED, WAITING_TURN, WAITING_TIMED, WAITING_EXTERNAL, WAITING_CHILD, WAITING_PLAYER, PAUSED, EMERGENCY_STOPPED, NEEDS_ATTENTION, RECOVERING, STALLED` | 唯一阻塞分类；不新增任务状态 |
| `record TaskBlockReason(TaskBlockKind kind, String reasonCode, String messageKey, Severity severity, long sinceTick, boolean requiresPlayerAction, List<DiagnosticField> evidence, List<DiagnosticAction> suggestedActions)` | 原因码/消息键非空、集合不可变；`reasonCode` 只能为 §5 的 `RTS-TASK-*` | 一次只产出一个主原因；`sinceTick` 取 `facts.stateSinceTick` |
| `record TaskProgressSnapshot(TaskId taskId, long revision, TaskState state, int done, int total, String detailKey, long observedAtTick, long lastProgressTick, boolean stalled)` | `totalKnown()`=`total>=0`；`fraction()`：`total>0` 返回 `[0,1]`，否则 `OptionalDouble.empty()` | 进度只读快照；`total<0` 不伪造百分比；`done=0,total=0` 合法 |
| `record TaskDiagnosticFacts(long observedAtTick, long stateSinceTick, long lastProgressTick, ControlOwner controlOwner, int queueAhead, boolean singleActionGateBusy, InstructionStatus activeInstructionStatus, String activeInstructionCode, String activeInstructionMessageKey, List<DiagnosticField> activeInstructionEvidence, String awaitReasonKey, long awaitWakeAtTick, RecoveryReport recovery, List<DiagnosticField> extraEvidence)` | 除 `controlOwner`/`activeInstructionStatus`/`awaitReasonKey`/`recovery` 可空外非 null；不可变；约束见 §5 | 同 tick 的只读事实包；由 P018/P020/P021 的适配器填充，本包不反向调用其实现 |
| `record TaskDiagPolicy(int stallAfterTicks)` | `stallAfterTicks>0`；`defaults()`=`1200`（约 60s@20TPS）；不写配置键 | 仅用于 STALLED 判定；由装配方显式传入 |
| `record TaskDiagnosticReport(TaskId taskId, long revision, TaskState state, TaskProgressSnapshot progress, TaskBlockReason blockingReason, List<DiagnosticView> diagnosticViews, long observedAtTick)` | `blockingReason` 可空；`diagnosticViews` 0 或 1 个且与原因一致；`blockingReasonOptional()` | 单任务诊断结果；`progress` 恒非空 |
| `final class TaskDiagCommands` | 常量 `START="task.start"`、`PAUSE="task.pause"`、`RESUME="task.resume"`、`CANCEL="task.cancel"`、`ACKNOWLEDGE="task.acknowledge"`；`action(TaskAction, TaskId, boolean)` | 建议动作只映射 C01 已有 `TaskAction`；`target=taskId.canonical()`；`CANCEL` 的 `requiresConfirm=true`；其它动作/参数抛 `IllegalArgumentException` |
| `final class TaskDiagnosticAssembler` | `TaskDiagnosticReport assemble(TaskView view, TaskDiagnosticFacts facts, TaskDiagPolicy policy)`；`DiagnosticView toDiagnosticView(TaskView view, TaskBlockReason reason, long observedAtTick)` | 无状态、无副作用、确定性；同输入逐字段相同；不修改入参 |

## 5. 实现规格
**原因码与默认键**（`messageKey` 默认 `rts.core.taskdiag.reason.<kind 小写>`；等待类在 `awaitReasonKey` 非空时优先用它；NEEDS_ATTENTION 优先用在途指令/失败的 `messageKey`）：

| kind | 原因码 | 严重度 | 需玩家动作 | 建议动作 | 触发 |
|---|---|---|---|---|---|
| `NOT_STARTED` | `RTS-TASK-001` | INFO | 是 | START、CANCEL | `DRAFT` |
| `QUEUED` | `RTS-TASK-002` | INFO | 否 | PAUSE、CANCEL | `READY` 且排队（含 `queueAhead=0` 待调度） |
| `WAITING_TURN` | `RTS-TASK-003` | INFO | 否 | PAUSE、CANCEL | `READY/RUNNING` 且有其它任务占用唯一指令闸门 |
| `WAITING_TIMED` | `RTS-TASK-004` | INFO | 否 | PAUSE、CANCEL | `WAITING` 且 `awaitWakeAtTick>0` |
| `WAITING_EXTERNAL` | `RTS-TASK-005` | INFO | 否 | PAUSE、CANCEL | `WAITING` 且无定时/无子任务/无在途指令 |
| `WAITING_CHILD` | `RTS-TASK-006` | INFO | 否 | PAUSE、CANCEL | `WAITING` 且 `children` 中有非终态子任务 |
| `WAITING_PLAYER` | `RTS-TASK-007` | WARN | 是 | PAUSE、CANCEL | 非 `DRAFT` 且 `ControlOwner∈{PLAYER,WAITING_PLAYER}` |
| `PAUSED` | `RTS-TASK-008` | INFO | 是 | RESUME、CANCEL | `PAUSED` 或 `ControlOwner==PAUSED` |
| `EMERGENCY_STOPPED` | `RTS-TASK-009` | WARN | 是 | CANCEL | 非 `DRAFT` 且 `ControlOwner==STOPPED` |
| `NEEDS_ATTENTION` | `RTS-TASK-010` | ERROR | 是 | ACKNOWLEDGE、CANCEL | `NEEDS_ATTENTION` |
| `RECOVERING` | `RTS-TASK-011` | WARN | 否 | 无（核对自动进行） | `RECOVERING` |
| `STALLED` | `RTS-TASK-012` | WARN | 是 | PAUSE、CANCEL | `RUNNING`、`AUTO`、无在途指令、无等待、不占闸门、`observedAtTick-lastProgressTick>stallAfterTicks` |

**判定顺序（先命中先返回，终态直接无原因）**：① `RECOVERING`/`NEEDS_ATTENTION`；② `DRAFT→NOT_STARTED`；③ `STOPPED→EMERGENCY_STOPPED`；④ `PAUSED` 或 `ControlOwner==PAUSED→PAUSED`；⑤ `PLAYER/WAITING_PLAYER→WAITING_PLAYER`；⑥ `WAITING`：非终态子任务→`WAITING_CHILD`，否则 `awaitWakeAtTick>0`→`WAITING_TIMED`，否则 `WAITING_EXTERNAL`（在途指令证据照附）；⑦ `READY`：`queueAhead>0`→`QUEUED`，`singleActionGateBusy`→`WAITING_TURN`，否则 `QUEUED`；⑧ `RUNNING`：有在途指令→无阻塞（仅进度）；`singleActionGateBusy`→`WAITING_TURN`；满足 STALLED 条件→`STALLED`；否则无阻塞。`ControlOwner==null` 表示未知：不据此判 WAITING_PLAYER/PAUSED，也不判 STALLED。

**证据与视图装配**：固定顺序内置字段 `task.state`、`task.kind`、`task.sinceTick`、`progress.done`、`progress.total`、`progress.lastTick`；按适用追加 `progress.detail`、`task.queueAhead`（>0）、`control.owner`、`instruction.status`、`instruction.code`、`await.reason`、`await.wakeAtTick`（>0）、`recovery.unconfirmed`（未确认指令数）、`failure.code`。随后附 `activeInstructionEvidence`、`extraEvidence`；键重复保留先出现者（内置优先），最多 32 个字段，超出按顺序截断，不抛异常。内置字段 `labelKey=rts.core.taskdiag.field.<key>`、`sensitive=false`；证据保留自带 `labelKey`/`sensitive`。`DiagnosticView`：`id="taskdiag:"+taskId.canonical()+":"+reasonCode`、`taskId=taskId.canonical()`、`severity` 取原因、`titleKey=messageKey`、`fields` 上述字段、`actions=reason.suggestedActions`、`sensitiveHidden=任一字段 sensitive`、`exportRef=null`。`DiagnosticAction.id=commandType`、`labelKey=rts.core.taskdiag.action.<action>`、`commandType` 取 `TaskDiagCommands`、`target=taskId.canonical()`、`requiresConfirm` 仅 CANCEL 为 true。

**校验/错误/并发/幂等**：事实不合法（`stateSinceTick`/`lastProgressTick` 越界或大于 `observedAtTick`、`queueAhead<0`、`awaitWakeAtTick<0`、`activeInstructionStatus` 非空但 `view.activeInstruction()==null`、状态为空却带指令证据、`recovery.observedAtTick>observedAtTick`、集合含 null、证据键为空）抛 `IllegalArgumentException`，不产出半成品报告；这是装配错误，不是玩家错误，不写诊断。`STALLED` 仅由本包判定，`lastProgressTick` 不回退；相同输入重复装配结果相等（幂等）；本类无共享状态，可在主线程或测试线程调用，不阻塞、不建线程、不读时钟。装配失败或 `view` 为 null 由调用方在 tick 边界隔离并记 P010 诊断；本包不吞异常。

**语言片段**：`core.taskdiag.lang` 含 12 个 `reason.*`、5 个 `action.*`、上列 `field.*`（至少 `task.state/task.kind/task.sinceTick/task.queueAhead/progress.*/control.owner/instruction.*/await.*/recovery.unconfirmed/failure.code`）；`en_US` 与 `zh_CN` 同键；不写自由文本到事件/证据。

## 6. 边界条件表（12 条）
| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | `DRAFT`、无控制占用 | `NOT_STARTED`；建议 START/CANCEL；不改状态、无意图 | `TaskBlockReasonMappingTest` |
| 2 | `READY` 且 `queueAhead=3` | `QUEUED` INFO；证据含 `task.queueAhead`；不插入/不重排队列 | `TaskBlockReasonMappingTest` |
| 3 | `RUNNING` 且有 `RUN` 在途指令 | 无阻塞原因、`diagnosticViews=[]`；进度快照保留；不判 STALLED | `TaskBlockReasonMappingTest` |
| 4 | `WAITING` 且 `awaitWakeAtTick>observedAtTick` | `WAITING_TIMED`；`messageKey` 优先 `awaitReasonKey`；证据含唤醒 tick | `TaskBlockReasonMappingTest` |
| 5 | 父任务 `WAITING` 且有非终态子任务 | `WAITING_CHILD`；不替子任务记账、不消费 `SupplyClaim` | `TaskBlockReasonMappingTest` |
| 6 | 玩家打开容器：`ControlOwner=PLAYER`，任务 `RUNNING` 无在途指令 | `WAITING_PLAYER` WARN、需玩家动作；不自动执行、不判 STALLED | `TaskBlockReasonMappingTest` |
| 7 | 急停：`ControlOwner=STOPPED`，任务 `PAUSED`/`READY` | `EMERGENCY_STOPPED`；不给 RESUME 动作；不切换队列下一项 | `TaskBlockReasonMappingTest` |
| 8 | 指令 `UNCERTAIN` 后任务 `NEEDS_ATTENTION` | `NEEDS_ATTENTION` ERROR；证据含 instruction/failure；动作 ACKNOWLEDGE/CANCEL；不重放 | `TaskBlockReasonMappingTest`、`TaskDiagnosticAssemblyTest` |
| 9 | 重登：`RECOVERING`，`RecoveryReport` 含 2 条未确认 | `RECOVERING`；证据 `recovery.unconfirmed=2`；不自动 RESUME/不判缺失 | `TaskDiagnosticAssemblyTest` |
| 10 | `RUNNING`、`AUTO`、无指令、闸门空闲；`lastProgressTick` 超阈值 | 未超阈值无原因；超阈值 `STALLED` 且 `progress.stalled=true`；闸门忙时优先 `WAITING_TURN` | `TaskProgressSnapshotTest` |
| 11 | `total<0`、`total=0`、`total>0` 的进度 | 未知不产百分比且 `done` 保留；`total=0` 的 `fraction` 为空；已知按 `done/total` 且 `done<=total` | `TaskProgressSnapshotTest` |
| 12 | 敏感证据 + 键重复 + 超过 32 字段 | 敏感标记保留、`sensitiveHidden=true`；重复键内置优先；只保留前 32 个；不乱序/不抛异常 | `TaskDiagnosticAssemblyTest` |
## 7. 施工步骤
1. 读 C01/C07 与 P010/P018/P020 落盘说明，确认 `TaskView`/`RecoveryReport`/`DiagnosticView` 字段、`ControlOwner` 与等待事实来源；不改 API。
2. 写 `core.task.diag`：枚举/record → `TaskDiagCommands` → `TaskDiagnosticAssembler`；先固定原因映射与字段顺序。
3. 写双语言片段 `core.taskdiag.lang`；键只含 `rts.core.taskdiag.*`。
4. 写 4 个测试类；用不可变事实 record、固定 tick，不依赖时钟/随机/磁盘；覆盖 §6 全表与 §5 校验失败路径，断言入参未被修改。
5. 运行 §8 命令与静态检查；记录输出后提交 PR；发现契约缺口（含 P018/P020 未提供等待事实）写回执，不自行加共享类型。

## 8. 验证命令（可复制）
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。

```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.task.diag.*" --console=plain
```

期望：`BUILD SUCCESSFUL`，4 个测试类全通过、0 failed；`rtsPureTest` classpath 无 MC；`rtsCore` 无 `core.task.model` 实现/旧代码/Gson import。本包不跑 `r2Test`/实机（纯核心，无运行面）。

## 9. GitHub 交付
- 分支 `pkg/P023-task-diagnostics`（从含 P010/P018/P020 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-task): add task diagnostics, blocking reasons and progress snapshots`、`test(r2-task): cover reason mapping and diagnostic assembly`；不合并、不 force push。
- PR 标题 `[P023] 任务诊断、阻塞原因与进度视图`；标签 `r2` `wave-1` `priority-p1` `module-core`；里程碑 `R2 W1`。
- 正文按 `04` §5.2：原因码/映射表、与 P018/P020/P010 的接缝、语言键清单、无副作用/确定性证据、测试输出、未实机、偏离与未解决项。

## 10. 红线与回执
- 红线：只写 §3；不改任务/指令/队列/账本；不新增 API 类型/任务状态/错误码，`RTS-TASK-*` 只作原因码，不进 `TaskFailure.code`；不写 sink/日志/文件/脱敏/导出；不建线程/定时器/静态缓存；不写团队/服务端；不在证据里放 token/地址/聊天/精确坐标/自由文本；语言只写自己的片段。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决（含 P018/P020 事实字段缺失时的 `NEED_SHARED_CHANGE`）；给后继：P109/P115 只读 `TaskDiagnosticReport`/`DiagnosticView`，动作命令名以 `TaskDiagCommands` 为准；P026/P028 不 import 本包实现内部类型。
