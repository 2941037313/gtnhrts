# P027 · 后台计算、代次失效与结果应用 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `c820171`**（包分支 `e344c6a`/`1f88a07`/`2601ae4`；2026-12-24 19:05 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 1m3s：**187 PASSED / 0 FAILED** = 纯测试186（既有162 + P02724）+ r2Test1；`core.async.*` JUnit XML：Background10/Invalidation4/CancelBudget6/Idempotency4 均0失败，与年糕自验一致）
- 分支 / worktree：`pkg/P027-background-planner` @ `.agents/worktrees/P027-background-planner`（从 `20e25ab` 拉出，已 rebase 至最新 `rewrite-v2` @ `e56ba69`）
- 提交：`e344c6a feat(r2-async): add background task execution, generation invalidation and main-thread apply`；`1f88a07 test(r2-async): cover stale discard, cancel, budget, idempotency and failure isolation`
- 最后更新：2026-12-24 18:47（Asia/Hong_Kong）
- 执行者：年糕（dsh-3）
- 前置：P002（`api.core.CancelToken`）、P012（`core.runtime.*`）、P026（`core.event.*`）均已合入；基线 `e56ba69` 已含总控 P026 camelCase 键修复 `b3e68f0`/`608fdd5`。

## 已完成（实际写集）

- **生产 11 文件**：`src/rtsCore/java/com/gtnhrts/rts/core/async/`
  - `package-info.java`、`AsyncCodes.java`、`AsyncState.java`、`Compute.java`、`Apply.java`、`AsyncContext.java`、`AsyncResult.java`、`AsyncRequest.java`、`AsyncHandle.java`、`AsyncTaskService.java`、`DefaultAsyncTaskService.java`。
- **纯测试 4 文件（24 个 `@Test`）**：`src/rtsPureTest/java/com/gtnhrts/rts/test/core/async/`
  - `BackgroundTasksTest`（10）、`AsyncInvalidationTest`（4）、`AsyncCancelBudgetTest`（6）、`AsyncIdempotencyTest`（4）。
- 另加本交接与 `docs/r2/progress/README.md` 进度行。未改 P002/P012/P026/P008 等任何文件、构建/CI/版本/旧源码；未新增语言资源。

## 契约与实现要点

- **公共面**：`AsyncState` 8 态按冻结顺序 `QUEUED,RUNNING,APPLYING,APPLIED,DISCARDED,FAILED,CANCELLED,REJECTED`，`isActive()` 仅前 3、`isTerminal()` 仅后 5；`AsyncCodes` `RTS-ASYNC-001..004`；复用 `RTS-RUN-002/003/004/005`。`Compute<T>`/`Apply<T>` 为函数式接口，`AsyncContext` 只读暴露 `operationKey/generation/worldRevision/revision/submittedTick/budget/cancelToken`；`AsyncRequest` 校验 key `[A-Za-z0-9._:-]{1,96}`、label `[a-z0-9][a-z0-9._-]{0,31}`、非负修订/世界修订及全部非空依赖；`AsyncResult` 不可变、`value` 非空、tick/修订非负；`AsyncHandle`/`AsyncTaskService` 签名与 P027 §4 一致。
- **提交（主线程）**：`mainThread.assertMainThread("async.submit")` 优先；`closed || activeCount>=maxPending` → 返回 `REJECTED/RTS-ASYNC-001` 句柄（消耗 `operationId=async-<seq>`，不入队、不计算、不发事件）；同 `operationKey` 历史条目按逆序查同 `(generation,worldRevision,revision)` → 返回既有句柄（终态也保留至 `close()`，不重复计算/应用/事件，终态不保留 request/compute/apply 引用）。不同三元组：旧 `QUEUED` 立即 `DISCARDED/RTS-ASYNC-004` + 终态事件；旧 `RUNNING` 置覆盖标记并取消 token（由 `finish` 终结，不立即发事件）；`APPLYING` 不被覆盖/取消，允许 apply 内重入提交新条目；随后新建 `QUEUED`、`submittedTick=ticker.tick()`、调用 `executor.execute(label, worker)`，`execute` 抛错 → `REJECTED/RTS-RUN-003`、移除活动与历史、不发事件、同请求可重试。
- **worker（Executor 线程）**：仅当仍 `QUEUED` 时置 `RUNNING` 并取请求，释放在 compute 期间不持锁；`compute` 抛任意 `Throwable` 或返回 null 记为失败，捕获后经 `mainThread.execute(finish)` 投递；投递抛错时直接 `FAILED/RTS-RUN-004`、清活动且不读 Ticker/不发事件。worker 不调用 apply、不发布事件、不改任务/预留/世界。
- **主线程 `finish`**：条目终态则忽略；判定顺序严格为 **被覆盖 → DISCARDED/ASYNC-004；已请求取消 → CANCELLED/ASYNC-002；compute 异常或 null → FAILED/RUN-004；budget.exhausted → DISCARDED/RUN-002；`forcedStale || !generations.isCurrent(generation) || worldRevision 供应值变化 || revision 供应值变化` → DISCARDED/RUN-005；否则进入 APPLYING**。以上丢弃路径均不调用 apply。APPLYING 时取 `completedTick=ticker.tick()`、构造 `AsyncResult`、不持锁调用 `apply`；正常 → `APPLIED/code=""`，抛任意 Throwable → `FAILED/ASYNC-003`（不重试、不回滚已发生副作用），随后清活动与重引用。
- **取消/失效/关闭**：
  - `cancel()`：仅主线程；`QUEUED` 立即 `CANCELLED/ASYNC-002`、清活动、发一条事件；`RUNNING` 且尚未记录任何取消/覆盖/失效时置取消标记并 `CancelSource.cancel()` 返回 true，由 finish 终结；`APPLYING`、终态、已取消/已覆盖/已失效返回 false，无副作用。
  - `cancelAll()`：`QUEUED` 立即取消，`RUNNING` 请求协作取消（已覆盖条目保持覆盖优先），`APPLYING` 跳过；重复调用无新事件。
  - `cancelStale(current)`：仅 `generation != current` 的 `QUEUED`/`RUNNING` 生效；`QUEUED` 立即 `DISCARDED/RTS-RUN-005` 并计 1，`RUNNING` 标失效并取消 token 计 1；当前代次、`APPLYING`、已取消/已覆盖/已失效条目不重复计，第二次调用返回 0。
  - `close()`：主线程、幂等；置 closed、`QUEUED` 立即 `CANCELLED/ASYNC-002`、`RUNNING` 请求取消、`APPLYING` 跳过、清终态条目；之后 `submit` 返回 `REJECTED/RTS-ASYNC-001`；不关闭注入的 `Executor`/`MainThread`，不等待 worker。`isClosed()` 跨线程可读。
- **终态事件**：终态时向 `EventTopics.ASYNC` 发布 `EventDraft(tick=completedTick, topic="async", aggregateId=operationId, revision=1, fields)`；`fields` 精确为 camelCase：`operationKey, state, code, label, submittedTick, completedTick, elapsedMs`；`elapsedMs` 由 `Clock.monotonicNanos()` 从提交到发布的非负差值折算；每 `operationId` 至多一次，`REJECTED`/主线程投递失败不发；事件发布抛异常或总线 `REJECTED`/已关闭全部吞掉，不改变句柄/结果。
- **并发/隔离**：单一私有锁只保护条目表、状态快照与计数；`compute`/`apply`/事件发布均在锁外；`state()/code()/isDone()` 读取单个 volatile `Snapshot`，`activeCount()/isIdle()/isClosed()` 可跨线程读；`activeCount` 精确计 `QUEUED/RUNNING/APPLYING`；终态条目保留在 `Map<operationKey,List<Entry>>` 供幂等查询，`close()` 清终态；无静态可变、无自有线程/定时器/等待、无 `ThreadLocal`、无 IO/日志/系统时钟。
- **依赖边界**：生产 import 仅 `java.util.{ArrayList,LinkedHashMap,List,Map,Objects,function.LongSupplier}`、`api.core.CancelToken`、`core.event.{DomainEventBus,EventDraft,EventTopics}`、`core.runtime.{Budget,CancelSource,Clock,Executor,Generation,GenerationSource,MainThread,RuntimeCodes,Ticker}`；未引用 MC/Forge/Gson/旧代码/任务/账本/调度/存储/诊断/文件。

## 验证证据（无头纯测试；TEMP ASCII 镜像）

> 环境：`%TEMP%` 下独立 ASCII 镜像（源码从 worktree 同步，实际 worktree 保持干净提交）、ASCII `GRADLE_USER_HOME`（缓存/wrapper/JDK 副本）、Gradle 9.4.0、daemon JDK25、编译/测试工具链 Azul Zulu JDK17；rebase 后已用真实基线 `e56ba69` 的 P026 修复源码验证，不再使用模拟补丁。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| P027 纯测试（最终 rebase 源码） | `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.async.*" --console=plain --no-watch-fs` | `BUILD SUCCESSFUL in 19s`；**24 passed / 0 failed / 0 errors / 0 skipped**：BackgroundTasksTest 10、AsyncCancelBudgetTest 6、AsyncInvalidationTest 4、AsyncIdempotencyTest 4 |
| 生产编译 + 全量门禁 | `.\gradlew.bat compileRtsCoreJava r2Check --console=plain --no-watch-fs` | `BUILD SUCCESSFUL in 50s`；`compileRtsCoreJava` 成功；`rtsPureTest` **186 passed / 0 failed / 0 errors / 0 skipped**（既有 162 + P027 24）；`r2Test` **1/1 passed**；总 `187 PASSED / 0 FAILED` |
| 依赖/红线扫描 | 对生产 11 文件扫描 import、`net.minecraft/cpw.mods/net.minecraftforge/org.lwjgl/Gson/JUnit/com.gtnhrts(旧)/core.task|sched|ledger|diag|store/System.out/ThreadLocal/new Thread/sleep/currentTimeMillis/nanoTime` | imports 仅上列 JDK/P012/P026/P002 纯类型；禁止模式 **0 匹配**；生产源码无静态可变状态、无 IO/日志/线程创建 |
| 写集核对 | `git status` / `git diff --stat` | 仅 `core/async` 11 生产文件 + `core/async` 测试 4 文件 + 进度文档；无越界修改 |
| 独立只读复审 | 子代理对生产 11 文件、4 测试与 P012/P026 接缝逐项复核 | **APPROVE**，未发现阻断缺陷：锁/状态迁移/取消与覆盖优先级/幂等/至多一次事件/重入/关闭/异常隔离均符合；仅提示未直接单测“RUNNING 时 close()”与“订阅者同步重入 close/cancel/submit 组合”，静态推演无不一致，属非阻断覆盖补强项 |
| 实机 | — | **未做**（纯核心状态机/端口，无 MC/UI/Forge 运行面；真实 Executor/MainThread/Forge 桥归 P014/P013，集成验证由后续包与总控实机记录） |

### P027 §6 边界覆盖映射

| §6 # | 覆盖测试 |
|---:|---|
| 1 正常 apply/事件 | `BackgroundTasksTest.successfulTaskRunsInWorkerAndAppliesOnceOnMainThread`（compute 非主线程、apply 仅主线程一次、事件 7 字段、elapsedMs、idle） |
| 2 代次/世界修订/修订失效 | `AsyncInvalidationTest.generationAdvanceBeforeFinishDiscardsWithoutApply`、`worldRevisionOrRevisionChangeBeforeFinishDiscardsWithoutApply` |
| 3 同 key 幂等/新修订覆盖（排队/运行） | `AsyncIdempotencyTest` 4 项（含同三元组排队与终态复用同句柄、queued/running 覆盖、worldRevision/generation 新三元组） |
| 4 取消排队/运行/重复/已应用 | `AsyncCancelBudgetTest.cancelQueuedTaskIsImmediateAndIdempotent`、`cancelRunningTaskIsCooperativeAndFinishesCancelledOnce`、`cancelAfterAppliedIsRejectedWithoutAnotherEvent` |
| 5 预算耗尽 | `AsyncCancelBudgetTest.budgetExhaustedIsDiscardedWithRunCodeAndNeverApplied`（`RTS-RUN-002`，丢弃且不 apply） |
| 6 计算异常/null、基础投递/主线程投递失败、apply 失败 | `BackgroundTasksTest.computeFailureAndNullResultAreIsolatedAndDoNotApply`、`applyFailureBecomesFailedWithApplyCodeAndNoRetry`、`executorFailureRejectsHandleWithoutEventAndAllowsRetry`、`mainThreadDeliveryFailureFailsHandleWithoutReadingTickerOrEvent` |
| 7 队列满/关闭/executor 拒绝 | `AsyncCancelBudgetTest.queueFullAndClosedRejectionsDoNotComputeOrEmit`、`BackgroundTasksTest.executorFailureRejectsHandleWithoutEventAndAllowsRetry` |
| 8 cancelStale/重复/cancelAll | `AsyncInvalidationTest.cancelStaleQueuedTaskTerminatesImmediatelyAndLeavesCurrentGenerationWorking`、`cancelStaleRunningTaskCancelsCooperativelyAndCountsOnlyOnce`、`AsyncCancelBudgetTest.cancelAllCancelsQueuedImmediatelyAndRequestsRunningCancellation` |
| 9 非主线程拒绝、总线坏/关闭隔离、apply 重入 submit | `BackgroundTasksTest.mainThreadOnlyOperationsRejectOtherThreadWithoutMutation`、`closedOrThrowingEventBusIsObservedButNeverBreaksTaskLifecycle`、`applyMayReenterSubmitWithoutLosingCurrentAppliedState`；另覆盖 `AsyncState`/`AsyncCodes`/`AsyncRequest`/`AsyncResult` 契约。并发可读性依赖 volatile Snapshot/同步计数设计，按 P027 §7 使用确定性 fake Executor/MainThread，不做真实线程池压力/墙钟竞态测试。独立复审提示的“RUNNING 时直接 close()”及“订阅者同步重入 close/cancel/submit”组合未单列测试（按规格静态核对无阻断），可由后续集成/回归补强。 |

## 偏离、缺口与裁决

1. **P026 键校验冲突（已由总控裁决解决）**：P027 §2/§5 冻结事件字段键 `operationKey/submittedTick/completedTick/elapsedMs` 为 camelCase，而原 P026 `EventDraft` 只接受小写键 `[a-z][a-z0-9._-]{0,47}`。已报总控，裁决 **A：保留 P027 冻结 camelCase 键，放宽 P026 键校验为 `[a-z][A-Za-z0-9._-]{0,47}`**（48 字符上限、开头小写、敏感词忽略大小写护栏不变）；修复 `b3e68f0` 已合入 `608fdd5`，并随基线 `e56ba69` 进入本分支。本包未改任何 P026 文件；最终 rebase 后真实事件测试 24/24 通过。
2. **判定优先级实现细节**：按 P027 §5 固定顺序，覆盖(SUPERSEDED) 优先于显式取消(CANCELLED)，再优先于 compute 失败、预算耗尽、代次/修订失效；`cancelAll/close` 对已覆盖 RUNNING 不推翻覆盖，`cancel()` 在已记录覆盖/失效/取消后返回 false；`cancelStale` 对已取消/已覆盖/已失效不重复计数。已在交接显式披露，无公共签名/字段/状态/错误码偏离。
3. `DefaultAsyncTaskService` 使用私有 `synchronized` 监视器而不是 `ReentrantLock`，满足“服务内锁、compute/apply 不持锁”；终态条目保留列表供跨代幂等直到 `close()`，并在终态清理 `request` 引用（不保留 compute/apply）；已按 P027 语义。
4. 未实现/未测试真实 `Executor`/`MainThread` 生产适配与线程池；按写集与 P027 §7，由 P014/P013 注入实现，本包不建线程/定时器。

## 回执

```text
P027 完成回执
- 结论：DONE_WITH_CAVEAT（实现/24测试/整树门禁通过，待总控合入；caveat=已裁决的 P026 camelCase 兼容修复随基线 e56ba69 生效，非本包改 P026；其余无契约偏离）
- 写集：11 个生产文件 core/async（package-info + 10 类型）+ 4 个纯测试文件 + 进度文档；无越界
- 测试：rtsPureTest --tests core.async.* = 24/24 PASSED（10/4/6/4）；compileRtsCoreJava r2Check BUILD SUCCESSFUL 50s；全量纯测试 186/186、r2Test 1/1，失败/错误/跳过均 0
- 实机：未做（纯核心异步状态机/端口，无 MC 运行面）
- 偏离：无公共 API/状态码/事件字段偏离；实现采用私有 synchronized 监视器、单 volatile Snapshot；事件字段 camelCase 按总控裁决 A 原样发布
- 未解决：待总控复核合入；真实 Forge Executor/MainThread 适配与实机由 P014/P013/后续包负责
- 给后继接口：DefaultAsyncTaskService(Executor,MainThread,Ticker,Clock,GenerationSource,LongSupplier worldRevision,LongSupplier revision,DomainEventBus,int maxPending) 实现 AsyncTaskService；P014 注册、停机先 close() 再关 Executor；P062/P064/P073 提交 AsyncRequest 并只在 AsyncResult/APPLY/事件观察结果，预算耗尽读 RTS-RUN-002 显示“仍在计算/未算完”，不得报缺料；P141 订阅 EventTopics.ASYNC 的终态字段 operationKey/state/code/label/submittedTick/completedTick/elapsedMs
```

## 未完成 / 下一步

- 等总控评审合入 `rewrite-v2`；本分支不自行合并/推送主链。
- 合入后由 P014 注入生产适配并验收主线程/执行器真实交互；本包不新增语言资源，调用方按稳定状态/码映射文案。
