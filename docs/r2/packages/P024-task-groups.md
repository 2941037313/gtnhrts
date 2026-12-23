# P024 · 父子任务、任务组与队列顺序

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P024 · 父子任务、任务组与队列顺序 |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java；零 MC/Forge/GT/LWJGL/Gson/旧代码；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P1 / W1 / W1-G |
| 顺序 / 前置 | 顺序 24；前置 P018（任务模型/存储/TaskService）、P021（调度器）；只读引用 P017（账本）与 C02 |
| 后继影响 | P065（生产队列）、P073/P090（驱动）、P109（任务/队列页）、P023（聚合/阻塞事实）；P021 按本包顺序调度 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/group/**`、`.../core/task/queue/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/TaskGroupOrderTest.java`、`.../task/group/**`、`.../task/queue/**`；新增 `rtslang/{en_US,zh_CN}/core.taskgroup.lang`；修改：无 |
| 完成后状态 | 父子挂接、组顺序/reorder CAS、聚合进度、级联顺序、`SupplyClaim` 交接规则与队列投影可纯测；**不新增 `priority` 字段**，顺序只由 `TaskGroup.orderedChildren` 与 FIFO 追加决定；调度/指令/账本写/持久化仍归 P018/P017/P021 |
| 契约引用 | C01 §2/§3/§4/§5/§7、C02 §3/§4/§6、`04` §4、P002、P017、P023 |

## 1. 四层边界

- **做什么**：`core.task.group` 提供纯 Java 任务组引擎（根队列 + 各父的直接子组、显式顺序、组修订、挂接/reorder/校验/恢复、级联取消顺序、聚合进度、`SupplyClaim` 交接规则）；`core.task.queue` 提供只读队列投影供 P021 与 UI 按序消费。
- **不做什么**：不实现 `TaskService` 状态机、存储/codec、CAS 外壳（P018）；不选任务、不抢 `PlayerControl`、不申请/执行指令（P021）；不写 `ReservationLedger`、不记数量、不交付/消费 claim（P017/P018/P021）；不发事件/不建视图（P026）；不排优先级、不加权重/抢占字段；终态任务留在组内不删除（审计）。
- **以什么形式**：`core.task.group`/`core.task.queue` 下不可变 record、单写者引擎与无状态规则类；输入为 C01 `TaskGroup`/`TaskView`/`TaskSpec` 与 C02 `SupplyClaim` 只读值；输出为不可变 `TaskGroup`/`TaskGroupSnapshot`/`QueueSnapshot`/`TaskGroupSummary` 或 `TaskGroupDeniedException`；不读写文件、不读时钟/随机、无静态可变状态、不建线程；结果不含玩家文案，`messageKey` 只给键。

## 2. 上下文与接缝（只读）

- 只读：`02` §6/§14、`04` §3–§5、`05` §4/§5、`09` ADR-06/07/17、C01 全文、C02 §3/§4/§6、P002、P017 行、P023、`index/packages.csv` P024 行；不读旧代码/研究。**P017/P018/P021 包说明尚未落盘**：本包按 C01 冻结签名与 `packages.csv` 写集设计接缝，不引用其未冻结实现类。
- **P018**：`TaskService` 在 `create`/子任务创建、`reorder`、`complete` 校验、`CANCEL` 级联、重载恢复时调 `TaskGroupEngine`，并把 `TaskGroupSnapshot` 随 `tasks` 数据集持久化（P018 codec；P024 不写盘）；`TaskGroupDeniedException` 由 P018 转 `TaskOutcome`（`accepted=false`、`failure=(code,messageKey,args,retryable)`）或恢复 `012`。**P021** 按 `QueueOrder` 读根/子组顺序并结合 `TaskView.state()` 与 `PlayerControl` 自选，P024 不给“可运行/选中”判定；**P017/收据方**调 claim 写操作，`ChildHandoff` 只读分类/归属校验；**P023/P109** 只读 `TaskGroupSummary`/`QueueSnapshot`，不回写 `TaskView.progress`。若 P018 未在 `create/reorder/complete/cancel/restore` 调引擎或未持久化快照、P021 未按 `QueueOrder` 选任务，按 `04` §5.4 停工报 `NEED_SHARED_CHANGE`（附目标方法/影响），不改 P018/P021。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/task/group/{package-info,TaskGroupSnapshot,TaskGroupEngine,TaskGroupDeniedException,ParentChildRules,ChildHandoff,TaskGroupSummary}.java
src/rtsCore/java/com/gtnhrts/rts/core/task/queue/{package-info,QueueSnapshot,QueueOrder}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/TaskGroupOrderTest.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/group/{TaskGroupAggregationTest,ChildHandoffTest,TaskGroupRestoreTest}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/queue/QueueOrderTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.taskgroup.lang
```
- 只新增上列文件；语言片段仅 `rts.core.taskgroup.*` 键，双语言同键、UTF-8 无 BOM。禁止修改：`build.gradle.kts`、`rtsApi/**`、`core/task/model|store|diag/**`、`core/sched/**`、`core/ledger/**`、`core/event|view/**`、其它包语言、旧源码/旧测试、`docs/r2` 其它文件、`VERSION`、CI。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.core.task.group` / `core.task.queue`）

引用不重定义：`api.core.{TaskId,TaskView,TaskState,TaskSpec,TaskGroup,TaskOutcome,TaskFailure}`、`api.ledger.{SupplyClaim,ClaimState,ReservationId}`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `group.TaskGroupSnapshot` / `group.TaskGroupEngine` | `record TaskGroupSnapshot(List<TaskGroup> groups)`：`of`、`root()`、`find(TaskId)`；引擎：`TaskGroupEngine()`、`static restore(snapshot, Map<TaskId,TaskView>)`、`rootGroup()`、`group(TaskId)`（未知→`(id,[],0)`）、`snapshot()`、`register(TaskView, TaskView parentOrNull)`、`reorder(TaskId parentOrNull, List<TaskId> ordered, long expectedRevision)`、`List<TaskId> cascadeCancelOrder(TaskId, Map<TaskId,TaskView>)` | 单写者非线程安全；`register` 追加组尾（FIFO）并使该组 `revision+1`；`reorder` 仅接受当前成员完整排列，顺序未变时幂等返回原组（不涨修订），否则应用并 +1；`cascadeCancelOrder` 按队列先序只收集非终态后代（不含父）；返回受影响组或抛 `TaskGroupDeniedException`（`code`∈`RTS-CORE-002/004/005/012`、`messageKey`、`args`、`retryable`；文案由键解析，`args` 只含稳定 id/计数）；快照根组在首、非根非空组按 `parentId.canonical()` 升序；不读时钟/不落盘 |
| `group.ParentChildRules` | `static Optional<TaskFailure> checkAttach(TaskId childId, TaskView parent)`；`checkComplete(TaskView parent, List<TaskView> children, boolean hasInFlightInstruction)` | 纯校验：挂接（父存在、非终态、非自身/重复）、父完成守卫（先 `008` 在途指令，再 `005` 非终态子任务）；空 `Optional`=允许；不改状态 |
| `group.ChildHandoff` | `openClaims(Collection<SupplyClaim>)`（`PENDING/AVAILABLE`，按 `claimId.canonical()` 升序）、`usableByParent(SupplyClaim, TaskId parentId)`、`linkValid(SupplyClaim, TaskId parentId, TaskId childId)`、`requiresRelease(SupplyClaim, TaskId childId, TaskState childState)` | 只读规则：仅 `AVAILABLE` 且父匹配可由父消费；`PENDING` 不是现货/不可投入机器；子 `FAILED/CANCELLED` 时 `PENDING/AVAILABLE` 由调用方经 `ReservationLedger.releaseClaim` 释放；本包不写账本 |
| `group.TaskGroupSummary` | `record(TaskId parentId, long groupRevision, List<TaskId> orderedChildren, int completed, int failed, int cancelled, int active, int done, int total/*-1=未知*/, boolean hasNonTerminal)`；`static aggregate(TaskGroup, Map<TaskId,TaskView>)` | 聚合只读：`done` 为各子 `progress.done` 之和；全部子 `total>=0` 才求和，否则 `-1`；空组 `0/0`；不回写父进度；缺失成员视图抛 `002` |
| `queue.QueueOrder` / `queue.QueueSnapshot` | `QueueOrder.snapshot(TaskGroup, Map<TaskId,TaskView>)`、`position`（-1=不在组）、`head`、`next`、`orderedIds`；`record QueueSnapshot(TaskGroup group, List<TaskView> members)` | 只读投影；`members` 顺序与 `orderedChildren` 一致、与入参同一不可变 `TaskView`；缺失视图抛 `002`；不筛状态、不选任务、不重排；终态任务保留原位 |

## 5. 实现规格（状态/输入输出/错误/并发/幂等）

- **状态/输入输出**：引擎只持 `root` 与 `Map<TaskId,TaskGroup> childGroups`；组修订从 0 起、实际成员/顺序变化 +1；根组恒存在；无子组的父不占条目；首次加子建 `(parentId,[id],1)`。`register`：`task` 非空且 id 未在任何组（否则 `005`）；父为 null→根，否则须已知（`002`）、非终态（`005`）、非自身；追加组尾；根组变化同样 `revision+1`。`reorder`：父组未知→`002`；`expectedRevision` 不等于组修订→`004`；`ordered` 含 null/重复/缺失/外来 id→`005`；顺序相同→原组；否则替换并 +1。`restore`：快照结构非法、成员视图缺失、`spec.parent` 与组归属不符、成员重复/成环、父任务缺失→`012`，不产出半恢复引擎。`cascadeCancelOrder` 对后代组按 `orderedChildren` 先序 DFS，收集非终态后代；终态后代不收集但仍遍历其后代；缺失视图抛 `002`；由 P018 逐个 `CANCEL`（P024 不改状态）。
- **交接/错误**：子任务产出只走 C02：收据确认后 `deliverClaim`→`AVAILABLE`；父 `consumeClaim` 只对 `AVAILABLE` 且父匹配的 claim；父终态前未结 `PENDING/AVAILABLE` 按 `openClaims` 由 P017/级联释放；本包不消费、不计数、不读库存。错误：`002` 任务/组不存在；`004` CAS 不匹配；`005` 父子约束（重复成员、`spec.parent` 不符、父终态、父完成有非终态子任务、非法排列）；`008` 有在途指令时 `complete`；`012` 恢复不一致；`003` 由 P018 状态机产出，本包不产出；null/引擎误用抛 `IllegalArgumentException`/`NullPointerException`，拒绝无副作用。
- **并发/幂等**：引擎单写者，只在 P018 的玩家/Scope 串行事务内使用，不出现在 P027 后台线程；`QueueOrder`/`TaskGroupSummary`/`ChildHandoff` 为无状态纯函数，可并读不可变输入；引擎不持锁，P018 保证串行；`snapshot()` 后可安全跨线程读；`reorder` 同顺序不涨修订、`restore→snapshot` 稳定、`cascadeCancelOrder` 纯函数可重入；`register` 对已登记 id 永远拒绝 `005`；重复 `reorder` 须按最新 revision 重试，不隐式重放。

## 6. 边界条件表（8 条）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 根队列依次 `register` t1/t2/t3；再于 t1 下挂 c1、c2 后挂 t4 | 根 `(null,[t1,t2,t3,t4],4)`（FIFO、无 priority）；子组 `(t1,[c1,c2],2)` | `TaskGroupOrderTest` |
| 2 | `reorder(root,[t2,t1,t3],2)`（当前修订 3）；非法排列（缺/多/重复/null）；正确重排后再提交同序 | 依次 `004`/`005`/应用 +1 后幂等不涨修订；拒绝时顺序与修订不变 | `TaskGroupOrderTest` |
| 3 | 父有非终态子任务/有在途指令时 `complete` | 返回 `005`/`008` 的 `TaskFailure`；父/子状态与组不变 | `TaskGroupAggregationTest` |
| 4 | 父终态，子/孙混合终态与非终态 | `cascadeCancelOrder` 按队列先序只列非终态后代；不改状态、不处理 claim | `TaskGroupOrderTest` |
| 5 | 恢复：缺父、成环、`spec.parent` 不符、成员重复；合法快照 round-trip | 抛 `012` 且无半恢复；合法者顺序/修订一致 | `TaskGroupRestoreTest` |
| 6 | claim `PENDING`→收据确认 `AVAILABLE`；非父查询；子 `CANCELLED` | `PENDING` 不可用；`AVAILABLE` 仅父可消费；非父 `usableByParent=false`；子终态 `requiresRelease=true` | `ChildHandoffTest` |
| 7 | 子进度混合含 `total<0`；全终态组；空组 | 未知时 `total=-1`、`done` 为已知和；全终态 `hasNonTerminal=false`；空组 `0/0`；父 `TaskProgress` 原值不变 | `TaskGroupAggregationTest` |
| 8 | `QueueOrder` 读含终态任务的组、缺失视图、`position/head/next` | 顺序一致、终态保留；缺失视图 `002`；未知 position=-1、`head/next` 为 `Optional`；不筛状态 | `QueueOrderTest` |

## 7. 施工步骤

1. 读 C01/C02、P002、P017 行、P023；确认 `TaskGroup`/`TaskView`/`SupplyClaim` 字段；不改契约、不新增 priority/API 类型。
2. 写 `core.task.group`：`TaskGroupDeniedException`→`TaskGroupSnapshot`→`TaskGroupEngine`→`ParentChildRules`/`ChildHandoff`/`TaskGroupSummary`；写 `core.task.queue`：`QueueSnapshot`/`QueueOrder`（只读、不筛状态）；写 `core.taskgroup.lang` 键 `deny.002/004/005/008/012`；写 5 个测试类覆盖 §6（固定 `TaskId`/`TaskView` 夹具，不读时钟/随机/磁盘，断言入参未改；`TaskGroupOrderTest` 保持 C01 冻结类名/包）。
3. 跑 §8 命令与静态检查；记录输出提交 PR；缺 P018/P021 接缝按 §2 报 `NEED_SHARED_CHANGE`/`BLOCKED`，不改其文件。

## 8. 验证命令（可复制）
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.task.TaskGroupOrderTest" --tests "com.gtnhrts.rts.test.core.task.group.*" --tests "com.gtnhrts.rts.test.core.task.queue.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\task\group,src\rtsCore\java\com\gtnhrts\rts\core\task\queue -Filter *.java -Recurse) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|core\.task\.store|core\.sched|core\.ledger"
```
期望：前两条 `BUILD SUCCESSFUL`；5 个测试类全通过、0 failed；最后一条无匹配（不 import 旧代码/P018 存储/P021 调度/P017 实现）。本包不跑 `r2Test`/实机（纯核心，无 MC 运行面）。

## 9. GitHub 交付

- 分支 `pkg/P024-task-groups`（从含 P018/P021 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-task): add task group engine, queue order and child supply handoff`、`test(r2-task): cover group order, restore, aggregation and claim handoff`；不合并、不 force push。PR 标题 `[P024] 父子任务、任务组与队列顺序`；标签 `r2` `wave-1` `priority-p1` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、不新增 priority 的理由（只用 `orderedChildren`+FIFO）、reorder 幂等口径、与 P018/P021/P017 接缝、语言键、测试输出、未实机、偏离/未解决（含 P018/P021 包说明未落盘与接缝要求）。

## 10. 红线与回执

- 红线：只写 §3；不改 `api.core`/`api.ledger`/任务状态机/存储/调度/账本；不加 priority/权重/抢占字段与删除动作；不写文件/配置/诊断事件/日志/后台线程；不在异常或 `TaskFailure.args` 放敏感数据或原始异常文本；不写团队/服务端；语言只写自己的片段。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`（P018/P021 未落盘或无接缝时 `BLOCKED` + `NEED_SHARED_CHANGE`）；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决；给后继：P018 调 `TaskGroupEngine` 并持久化 `TaskGroupSnapshot`，P021 只读 `QueueOrder`，P109 读 `QueueSnapshot`/`TaskGroupSummary`，P017 依 `ChildHandoff` 释放 claim；P026 不 import 本包实现内部状态。
