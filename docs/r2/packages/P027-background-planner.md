# P027 · 后台计算、代次失效与结果应用

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P027 · 后台计算、代次失效与结果应用 |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java；零 MC/Forge/GT/LWJGL/Gson/旧代码；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P1 / W1 / W1-H |
| 顺序 / 前置 | 顺序 27；前置 P002（`CancelToken`）、P012（`Clock`/`Ticker`/`Executor`/`MainThread`/`Generation`/`GenerationSource`/`Budget`/`CancelSource`）、P026（`DomainEventBus`/`EventTopics.ASYNC`） |
| 后继影响 | P062（规划预算/取消/代次/提交复算）、P064（计划服务预览/提交重算）、P073/P090（驱动重计算）、P109/P113（“仍在计算”状态）、P141（回放/固定时钟） |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/async/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/async/**`；修改：无（不新增语言片段：只出状态与码，文案由调用方/UI 映射） |
| 完成后状态 | 提交/执行/主线程应用、代次与 world/revision 失效、取消、预算耗尽、队列/关闭、同 key 幂等与覆盖、终态事件可纯测；不建线程/时钟、不读写世界、不重试、不把预算耗尽当缺料 |
| 契约引用 | C01 §3/§4/§8（主线程、迟到结果丢弃、`RTS-CORE-007/009`）、C04/`02` §14（预算耗尽显示“仍在计算”）、`04` §3.3 K2/K4/K10/§4、`09` ADR-08/17、P002、P012、P026、`index/packages.csv` P027 行 |

## 1. 四层边界

- **做什么**：`core.async` 的 `AsyncTaskService`/`DefaultAsyncTaskService` 把 `Compute<T>` 提交到注入的 `Executor` 后台执行，结果经注入的 `MainThread` 回主线程，先校验代次/`worldRevision`/`revision`/取消/覆盖/预算，再调用 `Apply<T>`；配合 `CancelToken`/`Budget` 协作取消与预算、有界活动数、`cancelStale`、`cancelAll`、`close`、同 `operationKey` 幂等/覆盖与终态事件。
- **不做什么**：不创建线程池/Forge 主线程/时钟（P014/P012）；不调度任务、不实现规划/预算策略/计划服务/驱动（P021/P057/P062/P064/P073）；不写视图/诊断/日志/文件/配置（P026/P010/P014）；不读世界/背包/容器/任务/账本；不自动重试、不重放、不按墙钟判正确性；不把预算耗尽或异常当“缺料/空/成功”；不写团队/服务端。
- **以什么形式/程度**：`com.gtnhrts.rts.core.async` 下不可变 record/枚举、接口与单实例实现；`AsyncTaskService` 由 P014 在 `ServiceRegistry` 注册、调用方经 `RtsServices.require(AsyncTaskService.class)` 取用；`Compute`/`Apply` 为函数式接口，`compute` 只读不可变快照、可检查 `ctx.cancelToken()`/`ctx.budget()`，`apply` 只在主线程运行；`AsyncContext` 只暴露协作值与修订/tick；无静态可变状态/自有线程/`ThreadLocal`。过期/被覆盖/取消/预算耗尽/失败的结果永不调用 `apply`，句柄终态、错误码与事件可判定；同 `operationKey` 同三元组只计算/应用/发事件一次；终态事件每 operationId 至多一次且不带结果/敏感值；worker/apply/事件异常均被隔离，不影响服务后续与主线程；fake `Executor`/`MainThread`/`Ticker`/`Clock` 可秒级验证。

## 2. 上下文与接缝（只读）

- 只读：`02` §14、`04` §3.3 K2/K4/K10、`04` §4、`09` ADR-08/17、C01 §3/§4/§8、C04（`RTS-PLAN-016` 仅引用其“不报缺料”语义）、P002、P012、P026、P062/P064/P073 行、`index/packages.csv` P027 行；不读旧代码/研究。
- **P012**：`Executor.execute(label, task)` 提供 worker（`shutdown` 后抛 `RTS-RUN-003`）；`MainThread.execute` 投递 `apply`/终态；`Ticker.tick()` 取 `submittedTick`/`completedTick`；`Clock` 只算事件 `elapsedMs`；`GenerationSource.current()/isCurrent()` 判代次；`Budget.tryConsume/exhausted` 协作预算；`CancelSource`→`CancelToken` 协作取消；复用 `RTS-RUN-002/003/004/005`。**P026**：终态发 `EventDraft(tick=completedTick, topic=EventTopics.ASYNC, aggregateId=operationId, revision=1, fields)`；字段仅 `operationKey/state/code/label/submittedTick/completedTick/elapsedMs`；总线 `REJECTED` 时忽略，不改句柄/不回滚 `apply`。**P014**：构造 `DefaultAsyncTaskService(executor, mainThread, ticker, clock, generations, worldRevisionSupplier, revisionSupplier, eventBus, maxPending)` 并注册；停机先 `close()` 再关 `Executor`；`GenerationSource.advance` 后调 `cancelStale(current)`，结果校验仍兜底。**P062/P064/P073**：`Compute` 在检查点询问 `ctx.cancelToken().isCancelled()` 并以 `ctx.budget().tryConsume(...)` 计费；预算耗尽后返回/停算，由本包丢弃为 `RTS-RUN-002`，调用方显示“仍在计算/未算完”，不得报缺料；重试须新 `operationKey`/新修订/新预算。**边界与缺口**：`AsyncTaskService` 只服务 best-effort 后台计算与主线程应用，不保证结果送达（被取消/过期/覆盖/关闭即丢弃）；若要求新增共享 API 类型、修改 P012/P026 或在 P014 外注册，按 `04` §5.4 报 `NEED_SHARED_CHANGE`/`BLOCKED`。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/async/{package-info,AsyncCodes,AsyncState,Compute,Apply,AsyncContext,AsyncResult,AsyncRequest,AsyncHandle,AsyncTaskService,DefaultAsyncTaskService}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/async/{BackgroundTasksTest,AsyncInvalidationTest,AsyncCancelBudgetTest,AsyncIdempotencyTest}.java
```
- 只新增上列文件；不新增语言文件（无玩家可见文案）。禁止修改：`build.gradle.kts`、`rtsApi/**`、`core/runtime/**`、`core/event|view/**`、`core/sched/**`、`core/task/**`、`core/ledger/**`、`core/diag/**`、旧源码/旧测试、`docs/r2` 其它文件、`VERSION`、CI。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.core.async`）

引用不重定义：`api.core.CancelToken`、`core.runtime.{Budget,Clock,Executor,Generation,GenerationSource,MainThread,Ticker,MainThreadViolation}`、`core.event.{DomainEventBus,EventDraft,EventTopics,PublishResult}`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `AsyncCodes` | `QUEUE_FULL="RTS-ASYNC-001"`（提交被拒：队列满/已关闭）、`CANCELLED="RTS-ASYNC-002"`、`APPLY_FAILED="RTS-ASYNC-003"`、`SUPERSEDED="RTS-ASYNC-004"`；复用 `RTS-RUN-002`（预算耗尽）、`RTS-RUN-003`（executor 拒绝）、`RTS-RUN-004`（计算失败）、`RTS-RUN-005`（代次/修订过期） | 结果码稳定；不新增 `RTS-CORE-*`，不改 P012 码义 |
| `AsyncState` | `{QUEUED, RUNNING, APPLYING, APPLIED, DISCARDED, FAILED, CANCELLED, REJECTED}`；`isTerminal()`（后 5 个）、`isActive()`（前 3 个） | 终态不可迁出；`APPLYING` 仅主线程可观测且不可取消/覆盖 |
| `Compute<T>` / `Apply<T>` | `@FunctionalInterface T compute(AsyncContext ctx) throws Exception`；`@FunctionalInterface void apply(AsyncResult<T> result)` | `compute` 在 Executor 线程、只读不可变输入、必须协作查取消/预算、不得阻塞/IO/触碰 MC；`apply` 在主线程、快速、不得重计算/阻塞/IO；抛任何 `Throwable` 均被隔离 |
| `AsyncContext` | `operationKey()`、`generation()`、`worldRevision()`、`revision()`、`submittedTick()`、`budget()`、`cancelToken()` | 只读协作视图；不暴露服务/世界/事件；`cancelToken()` 为对应 `CancelSource` 的视图 |
| `AsyncResult<T>` | `record(String operationId, String operationKey, T value, Generation generation, long worldRevision, long revision, long submittedTick, long completedTick)` | 传给 `apply` 的不可变结果；`value` 非 null；`operationId`=`async-<seq>`；不含敏感数据；只含调用方计算值 |
| `AsyncRequest<T>` | `record(String operationKey, Generation generation, long worldRevision, long revision, Budget budget, String label, Compute<T> compute, Apply<T> apply)` | 校验：`operationKey` 匹配 `[A-Za-z0-9._:-]{1,96}`、`generation` 非空、`worldRevision>=0`、`revision>=0`、`budget` 非空、`label` 匹配 `[a-z0-9][a-z0-9._-]{0,31}`、`compute`/`apply` 非空；非法抛 `IllegalArgumentException`/`NullPointerException`；不可变 |
| `AsyncHandle` | `operationId()`、`operationKey()`、`state()`、`code()`（非终态/`APPLIED` 为 `""`）、`isDone()`、`cancel()` | 句柄可跨线程读；`cancel()` 仅主线程、幂等：仅 `QUEUED`/`RUNNING` 且尚未记录取消时返回 true；`APPLYING`/终态/已取消返回 false；`QUEUED` 取消立即终态并通知，`RUNNING` 取消请求后由结果校验终结 |
| `AsyncTaskService` / `DefaultAsyncTaskService` | `<T> AsyncHandle submit(AsyncRequest<T>)`、`int activeCount()`、`boolean isIdle()`、`int cancelStale(Generation current)`、`void cancelAll()`、`void close()`、`boolean isClosed()`；构造 `(Executor, MainThread, Ticker, Clock, GenerationSource, LongSupplier worldRevision, LongSupplier revision, DomainEventBus events, int maxPending)` | `maxPending>=1`（默认 32）；`submit`/`cancel`/`cancelStale`/`cancelAll`/`close` 仅主线程（`mainThread.assertMainThread` → `RTS-RUN-001`）；`activeCount`/`isIdle`/`isClosed` 任意线程；`close` 幂等、不关闭注入的 `Executor`/`MainThread`；`activeCount` 计 `QUEUED/RUNNING/APPLYING` |

## 5. 实现规格（状态/输入输出/错误/并发/幂等）

- **submit（主线程）**：校验请求→`closed` 或 `activeCount>=maxPending`：返回 `REJECTED` 句柄（`RTS-ASYNC-001`），不计算、不入队、不发事件；按 `operationKey` 查现有条目：三元组 `(generation, worldRevision, revision)` 相同→直接返回既有句柄（计算/应用/事件均不重复）；不同→若现有 `QUEUED` 立即置 `DISCARDED`+`SUPERSEDED` 并删活动、发事件；若 `RUNNING` 置覆盖标记、`CancelSource.cancel()`、`cancelCode=RTS-ASYNC-004`（由结果校验终结，不立即发事件）；`APPLYING` 不回头（主线程串行，apply 返回后才处理新提交）；随后新建 `QUEUED` 条目、`operationId=async-<seq>`（seq 单调不复用）、`submittedTick=Ticker.tick()`，调 `executor.execute(label, worker)`；`execute` 抛错→句柄 `REJECTED`（`RTS-RUN-003`）、不留活动、不发事件。**worker（Executor 线程）**：进入时若条目已终态（`QUEUED` 被取消/覆盖）直接退出；否则置 `RUNNING`、调 `compute(ctx)`（不持锁），捕获返回/异常/`budget.exhausted()`，经 `mainThread.execute(() -> finish(...))`；投递抛错→置 `FAILED`（`RTS-RUN-004`）、清活动（不得在工作线程读 `Ticker`，故不发事件）。**finish（主线程）**：条目已终态则忽略；否则按序判：被覆盖→`DISCARDED/RTS-ASYNC-004`；已取消→`CANCELLED/RTS-ASYNC-002`；`compute` 抛异常或返回 null→`FAILED/RTS-RUN-004`；预算耗尽→`DISCARDED/RTS-RUN-002`；`!generations.isCurrent(generation)` 或 `worldRevisionSupplier.getAsLong()!=worldRevision` 或 `revisionSupplier.getAsLong()!=revision`→`DISCARDED/RTS-RUN-005`；以上均不调用 `apply`；否则置 `APPLYING`、释放锁、以 `completedTick=Ticker.tick()` 调 `apply(result)`：正常→`APPLIED`（`code=""`），抛错→`FAILED/RTS-ASYNC-003`；随后清活动、发终态事件（每 operationId 仅一次）。
- **取消/失效/关闭（主线程）**：`cancel()` 对 `QUEUED`：立即 `CANCELLED/RTS-ASYNC-002`、清活动、发事件；对 `RUNNING`：记录取消码、`CancelSource.cancel()`，由 `finish` 终结；`APPLYING`/终态返回 false。`cancelAll()`：对全部活动按上述 `002` 语义取消（`QUEUED` 立即、`RUNNING` 请求），幂等。`cancelStale(Generation current)`：对 `generation` 不等于 `current` 的活动按 `RTS-RUN-005` 丢弃（`QUEUED` 立即 `DISCARDED`+事件、`RUNNING` 置码并取消），返回受影响条数；匹配者不动；重复调用返回 0。`close()`：幂等；置关闭、对全部活动按 `002` 取消、清空终态条目、拒绝后续提交（`RTS-ASYNC-001`）；不等待 worker、不关注入的 `Executor`/`MainThread`；queued worker 启动时见终态直接退出。
- **错误/事件**：`RTS-ASYNC-001` 队列满/关闭；`RTS-ASYNC-002` 取消/`cancelAll`/`close`；`RTS-ASYNC-003` `apply` 抛错（已进入应用，不回滚已发生副作用）；`RTS-ASYNC-004` 同 key 被新三元组覆盖；`RTS-RUN-002` 预算耗尽（**不表示缺料/空/成功**）；`RTS-RUN-003` executor 拒绝；`RTS-RUN-004` compute 抛错/返回 null/投递失败；`RTS-RUN-005` 代次/`worldRevision`/`revision` 过期。终态事件：`EventDraft(tick=completedTick, EventTopics.ASYNC, aggregateId=operationId, revision=1, fields={operationKey, state, code, label, submittedTick, completedTick, elapsedMs})`；`elapsedMs=Clock.monotonicNanos` 折算非负；事件发布失败/被拒只忽略，不影响句柄/状态；`REJECTED` 不发事件。
- **并发/幂等**：`submit`/`cancel*`/`close` 仅主线程（否则 `MainThreadViolation RTS-RUN-001`）；worker 只跑 `compute` 并投递；`apply`/`finish`/终态事件仅在主线程；条目状态由服务内锁保护（`compute`/`apply` 调用期间不持锁）；`state()`/`code()`/`isDone()` 为 volatile 快照，可跨线程读；`activeCount`/`isIdle` 任意线程；无自有线程/定时器/静态状态/`ThreadLocal`；`compute`/`apply` 不得阻塞等待其它线程；`apply` 内可再次 `submit`（主线程重入）；同 `operationKey` 同三元组恒返回同句柄、只算/只应用/只发事件一次；终态事件每 operationId 至多一次；`cancel` 第二次、`close` 重复、`cancelStale` 第二次均无副作用；终态条目保留至 `close()` 以支持幂等（不保留 `request`/`compute`/`apply` 引用）；不自动重试。

## 6. 边界条件表（9 条）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 正常提交；`compute` 在 fake Executor 的 worker 运行；`MainThread` 把 `finish` 投主线程 | `APPLYING→APPLIED`、`code=""`、`apply` 恰 1 次且在主线程；事件 1 条（`state=APPLIED`、字段只含约定键）；`isIdle=true` | `BackgroundTasksTest` |
| 2 | 结果到达前 `GenerationSource.advance()`；或 `worldRevision`/`revision` 供给值变化 | `DISCARDED`、`RTS-RUN-005`；`apply` 不调用；事件 1 条；无状态副作用 | `AsyncInvalidationTest` |
| 3 | 同 key 同三元组连续提交两次（不同 `label`）；同 key 先提交（运行中/排队中）再以新 `revision` 提交 | 前者返回同一 `operationId` 句柄、`compute`/`apply`/事件各 1 次；后者旧句柄终态 `DISCARDED/RTS-ASYNC-004`（永不 `apply`、发 1 次事件），新任务正常 `APPLIED`，两 operationId 不同 | `AsyncIdempotencyTest` |
| 4 | 取消排队中任务；取消运行中任务；重复 `cancel()`；`APPLIED` 后 `cancel()` | 排队中立即 `CANCELLED/RTS-ASYNC-002`、`apply` 不调用；运行中在 `finish` 终结为 `CANCELLED`；重复/终态 `cancel()` 返回 false 且无第二次事件 | `AsyncCancelBudgetTest` |
| 5 | `compute` 内 `budget.tryConsume` 耗尽后返回；或 `budget.exhausted()` | `DISCARDED/RTS-RUN-002`、`apply` 不调用、事件 1 条；不产生“缺料/空/成功”语义（仅码与状态） | `AsyncCancelBudgetTest` |
| 6 | `compute` 抛异常、返回 null；基础设施 `Executor` 抛错/伪造投递失败；`apply` 抛异常 | 前两者 `FAILED/RTS-RUN-004`；`apply` 抛错 `FAILED/RTS-ASYNC-003`；均不重试、事件 1 条（投递失败无事件）；`activeCount` 归零、主线程继续处理后续任务 | `BackgroundTasksTest`、`AsyncCancelBudgetTest` |
| 7 | 活动数达 `maxPending` 再提交；`close()` 后再提交；`executor.execute` 抛错 | 依次 `REJECTED/RTS-ASYNC-001`（无计算/事件）、`REJECTED/RTS-ASYNC-001`、`REJECTED/RTS-RUN-003`；注入的 `Executor`/`MainThread` 未被关闭 | `AsyncCancelBudgetTest` |
| 8 | 活动含旧/当前代次，调 `cancelStale(current)`；再调一次；`cancelAll()` | 仅旧代次转 `DISCARDED/RTS-RUN-005`（排队立即可见、运行中在 `finish` 终结），返回受影响数；当前代次不受影响；第二次返回 0；`cancelAll` 全部 `CANCELLED/RTS-ASYNC-002` | `AsyncInvalidationTest`、`AsyncCancelBudgetTest` |
| 9 | 非主线程调 `submit`/`cancel`/`close`；总线 `close()` 后任务终态；并发读 `state()/isIdle()`；`apply` 内重入 `submit` | 抛 `MainThreadViolation`（`RTS-RUN-001`）且不产生任务；总线拒绝事件不影响 `APPLIED`/不抛；读值单调一致；重入提交成功且不丢失当前 `APPLIED` | `BackgroundTasksTest`、`AsyncIdempotencyTest` |

## 7. 施工步骤

1. 读 C01/C04、P002/P012/P026 与 P062/P064/P073 行；确认 `CancelToken`/`Budget`/`Generation`/`Executor`/`MainThread`/`Ticker`/`Clock`/`DomainEventBus`/`EventTopics.ASYNC` 签名；不改 API/契约。
2. 写 `core.async`：`AsyncCodes`/`AsyncState`→`Compute`/`Apply`/`AsyncContext`/`AsyncResult`/`AsyncRequest`/`AsyncHandle`→`AsyncTaskService`→`DefaultAsyncTaskService`（先 submit/worker/finish 正常路径，再取消/覆盖/预算/过期/关闭/事件）；写 4 个测试类覆盖 §6，用 fake `Executor`（手动排空）、fake `MainThread`（测试线程）、`FakeClock`/`Ticker`、`GenerationSource` 与真实 `InMemoryEventBus`；不 sleep 赌时序、不建真实线程池。
3. 跑 §8 命令与静态检查；记录输出提交 PR；缺 P012/P026 接缝或需共享改动按 §2 报 `NEED_SHARED_CHANGE`/`BLOCKED`。

## 8. 验证命令（可复制）
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.async.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\async -Filter *.java -Recurse) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|core\.task|core\.sched|core\.ledger|core\.diag|core\.store"
```
期望：前两条 `BUILD SUCCESSFUL`；4 个测试类全通过、0 failed；最后一条无匹配（不 import 旧代码/业务实现/存储/诊断）。若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。本包不跑 `r2Test`/实机（纯核心，无 MC 运行面）。

## 9. GitHub 交付

- 分支 `pkg/P027-background-planner`（从含 P002/P012/P026 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-async): add background task execution, generation invalidation and main-thread apply`、`test(r2-async): cover stale discard, cancel, budget, idempotency and failure isolation`；不合并、不 force push。PR 标题 `[P027] 后台计算、代次失效与结果应用`；标签 `r2` `wave-1` `priority-p1` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、状态机与结果码（`RTS-ASYNC-*` 与复用的 `RTS-RUN-*`）、代次/修订/取消/覆盖判定顺序、主线程与并发规则、事件字段、与 P012/P026/P062/P064/P073 的接缝、测试输出、未实机、偏离/未解决项。

## 10. 红线与回执

- 红线：只写 §3；不建线程/线程池/定时器/时钟、不 `shutdown` 注入的 `Executor`/`MainThread`；不读写世界/任务/账本/存储/视图/诊断/文件/配置；不重试、不重放、不把预算耗尽或失败当成功/缺料；不把 `compute`/`apply` 放到主线程以外（`apply` 仅经 `MainThread`）；不在事件/结果里放结果值、token、密钥、聊天、种子、精确坐标；不新增 `api.core`/`api.*` 类型或改 P012/P026 契约；无静态可变状态/`ThreadLocal`；不写团队/服务端；无语言文件。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`（需改 P012/P026/P014 或新增共享 API 时 `BLOCKED`+`NEED_SHARED_CHANGE`）；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决；给后继：P014 构造并注册 `AsyncTaskService`、注入 `Ticker`/`Clock`/`GenerationSource`/修订供给/`DomainEventBus`、停机先 `close()`；P062/P064/P073 用 `AsyncRequest` 提交（`Compute` 查 `cancelToken`/`budget`）并只经 `AsyncResult`/事件更新视图；预算耗尽按 `RTS-RUN-002` 显示“仍在计算”，不得报缺料；P141 可订阅 `EventTopics.ASYNC` 记录终态事件。
