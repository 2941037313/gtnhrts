# P012 · 时钟、执行器、预算与取消

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P012 · 时钟、执行器、预算与取消 |
| 模块 / 源集 | `core` · `rtsCore`（纯 Java；无 MC/Forge/GT/LWJGL/Gson/旧 `com.gtnhrts.*`） |
| 重要度 | P0 |
| 波次 / 并行组 | W0 / W0-G |
| 实现顺序 | 12 |
| 前置包 | P001（`rtsCore` 源集）、P002（`api.core` 值对象与 `RtsServices`） |
| 后继影响 | P013（`FakeClock`/`DirectExecutor`/测试主线程）、P014（平台端口与 `R2Runtime`）、P017–P022、P027、P104、P141 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/runtime/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/runtime/**` |
| 完成后状态 | `Clock`/`Ticker`/`TickPipeline`/`Generation`/`CancelSource`/`Budget`/`Executor`/`MainThread` 可编译、可纯测；P013/P014/P027 可直接实现或注入；不新增 `rtsApi` 类型、不改构建/其它源集 |

## 1. 四层边界

- **做什么**：在 `rtsCore` 提供可注入的时间、tick 推进与分发、代次、协作取消源、有界预算、后台执行器与主线程投递/断言抽象；定义 `RTS-RUN-001..005` 错误码与主线程违规异常；用纯测试锁定边界、并发与幂等语义。
- **不做什么**：不实现真实线程池、Forge 主线程判定、`Minecraft` 调度、诊断/日志落盘（分别归 P014、P010）；不做调度器/任务/规划/预留逻辑（P017–P027）；不定义 API 层公共类型（`CancelToken` 已冻结在 `com.gtnhrts.rts.api.core`，`PlanBudget` 归 P005）；不提供全局可变静态、`ThreadLocal` 伪状态、隐式线程或墙钟睡眠；不写 Gson/MC 代码。
- **以什么形式**：`com.gtnhrts.rts.core.runtime` 下的接口与不可变/单写者小类；接口方法签名在 §4 冻结；不抛玩家文案，异常只表达编程错误或边界失败；需要诊断的失败通过回调/返回值交给调用方（P014/P027）转 `Diagnostic`。
- **做到什么程度**：`compileRtsCoreJava` 通过；本包纯测试全绿；P013 的 `FakeClock`/`DirectExecutor`/测试主线程、P014 的 `ForgeMainThread`/`ForgeExecutor`、P027 的后台结果应用只依赖本包类型即可实现；`TickPipeline` 的失败隔离与 `GenerationSource` 的过期丢弃有测试向量。

## 2. 上下文与接缝

只读：`02` §6/§14（唯一指令、主线程、代次失效、失败隔离）、`04` §3/§4（工具链、K3、异常/线程/时间规则）、`09` ADR-06/07/17、`05` §2/§5、`C10` §1/§5、`C01`（tick、迟到结果丢弃、`RTS-CORE-007/009`）、`C04`（`PlanBudget` 与 `RTS-PLAN-016`）、`C05`/`C06`（`CancelToken` 用法）；`index/packages.csv` P012 行；P001 脚手架与 P002 的 `RtsServices`/`api.core.CancelToken`（契约同步冻结：`CancelToken` 在 `api.core`，`boolean isCancelled()` + `none()`；本包只提供 `CancelSource` 写端）。

| 接缝 | 本包提供 | 对方职责 |
|---|---|---|
| P013 测试夹具 | `Clock`/`Executor`/`MainThread`/`Ticker` 接口 | `FakeClock` 同时继承 `java.time.Clock` 实现 `Clock`；`DirectExecutor`/`FakeExecutor`、测试主线程实现；不自造第二套时间/线程抽象 |
| P014 启动 | `TickCounter`、`TickPipeline`、`Executor`、`MainThread`、`Clock`、`GenerationSource` | `ForgeMainThread`/`ForgeExecutor` 为生产实现；`R2Runtime.tick()` 为唯一 tick 所有者；把 `TickPipeline` 注册到 `RtsServices` |
| P027 后台计算 | `Executor`、`GenerationSource`、`CancelToken`、`Budget` | 后台只读快照与纯计算；结果回主线程后校验 `Generation`/`worldRevision`，过期丢弃并记 `RTS-RUN-005` |
| P021 调度/P028 健康/P026 事件 | `TickListener`/`TickPipeline` | 各自 `add` 一个具名 listener；顺序按注册顺序；失败被隔离，不得让后续 listener 或 tick 中断 |
| P017–P022/P062 | `Generation`、`CancelSource`（产出 `api.core.CancelToken`）、`Budget`、`Clock` | 域内超时/代次/取消语义自行映射错误码；`Budget` 耗尽不得报“缺料”；`CancelToken` 不重复定义 |
| P005 `PlanBudget` | —（不重复定义） | `PlanBudget` 是计划配置；P062 将其 `maxMillis/maxNodes` 映射为 `Budget` 运行时上限，耗尽用 `RTS-PLAN-016`/`BUDGET_EXHAUSTED` |

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/runtime/
  package-info.java RuntimeCodes.java Clock.java SystemClock.java TickCounter.java Ticker.java
  TickListener.java TickFailureHandler.java TickPipeline.java Generation.java GenerationSource.java
  CancelSource.java Budget.java Executor.java MainThread.java MainThreadViolation.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/runtime/
  ClockAndTickTest.java GenerationAndCancelTest.java BudgetTest.java ExecutorAndMainThreadTest.java TickPipelineTest.java
```

- 上列文件全部**新增**；共 16 个生产文件（`package-info` + 15 个类型）+ 5 个测试文件。`CancelToken` 不在此列（`api.core` 冻结类型，由 API 包落盘）；测试内联最小测试替身（`ManualClock`/`InlineExecutor`/`FakeMainThread` 为测试包私有类），不依赖 P013；P013 落地后也不得在本包生产代码引用测试夹具。
- 禁止修改：`build.gradle.kts`、P001/P002/P013/P014 任何文件、其它 `core.*` 包、`rtsApi/**`、旧源码/旧测试、资源、`VERSION`、CI；不新增 `package-info` 之外的资源文件。

## 4. 类型与签名（本包冻结）

| 类型 | 签名/语义 |
|---|---|
| `Clock` | `long epochMillis()`（UTC 墙钟毫秒，仅用于时间戳/诊断展示）；`long monotonicNanos()`（单调纳秒，仅用于耗时/预算）；不用于正确性排序；由 `SystemClock.INSTANCE` 生产实现 |
| `Ticker` | `long tick()`；会话内从 0 起单调递增的 tick，仅主线程读 |
| `TickCounter` | `implements Ticker`；`long advance()` 每次 +1 并返回新值；仅 tick 所有者调用；`advance()` 在 `Long.MAX_VALUE` 抛 `IllegalStateException`；非线程安全 |
| `TickListener` | `String name()`（非空、唯一）；`void onTick(long tick)`；`@MainThread`，必须快速、不阻塞/不 IO/不抛玩家文案 |
| `TickFailureHandler` | `void onFailure(String listenerName, long tick, Throwable failure)`；由 `TickPipeline` 在每个 listener 抛出 `Throwable` 后调用；本身抛异常时被吞掉并计入失败数 |
| `TickPipeline` | 构造 `(TickFailureHandler)`；`void add(TickListener)`（重复名抛 `IllegalArgumentException`）；`boolean remove(String)`；`int dispatch(long tick)`（按注册顺序逐个调用；每 listener 独立 `try/catch Throwable`；继续后续；返回失败数）；`int size()`、`List<String> names()` 只读快照；`add/remove/dispatch` 仅主线程，`dispatch` 不可重入、期间 `add/remove` 抛 `IllegalStateException` |
| `Generation` | 值对象：`long value()`（`>=0`）；`static Generation initial()`（0）；`static Generation of(long)`（负数抛 `IllegalArgumentException`）；`Generation next()`（+1；溢出抛 `IllegalStateException`）；`boolean isNewerThan(Generation)`；`boolean matches(Generation)`；`equals/hashCode` 按 `value` |
| `GenerationSource` | `Generation current()`；`Generation advance()`（返回新值；并发安全、单调）；`boolean isCurrent(Generation)`（仅当等于当前值）；无 `set`/回退；可任意线程读写 |
| `CancelSource` | `implements com.gtnhrts.rts.api.core.CancelToken`；`CancelToken token()`（只读视图；同一 source 恒返回同一视图；`CancelToken.none()` 归 API）；`void cancel()`（幂等、线程安全、不阻塞、不中断线程、不执行回调）；`boolean isCancelled()`；取消后不可恢复；每次可取消操作新建一个 |
| `Budget` | `static unlimited()`；`static ofMillis(long maxMillis, Clock)`；`static ofUnits(long maxUnits)`；`static of(long maxMillis, long maxUnits, Clock)`；`boolean tryConsume(long units)`；`boolean exhausted()`；`long elapsedMillis()`；`long remainingUnits()`；`long remainingMillis()`。`maxMillis/maxUnits >= 0`，`units >= 0`，否则 `IllegalArgumentException`；`Clock` 仅时间预算需要且非空；不线程安全、每次操作新建 |
| `Executor` | `void execute(String label, Runnable task)`；`default void execute(Runnable task)`（`label="task"`）；`void shutdown()`；`label` 空/`task` 空抛 `IllegalArgumentException`/`NullPointerException`；`shutdown` 后 `execute` 抛 `IllegalStateException`（`RTS-RUN-003`）；任务抛 `Throwable` 在该任务边界捕获，转 `RTS-RUN-004`（交 `TickFailureHandler`/诊断或实现日志），不向 `execute` 调用方抛出、不杀 worker；`shutdown` 幂等，在途任务可完成，不再接收新任务 |
| `MainThread` | `boolean isMainThread()`；`void execute(Runnable task)`（任意线程可调；非主线程调用时投递到主线程、不阻塞；主线程调用可直接内联或排队；任务异常在边界转 `RTS-RUN-004`）；`default void assertMainThread(String operation)`（非主线程抛 `MainThreadViolation`）；`task` 空抛 NPE |
| `MainThreadViolation` | `extends IllegalStateException`；`String code()` 恒为 `RTS-RUN-001`；`String operation()`、`String threadName()`；消息不含玩家文案，格式 `RTS-RUN-001 MAIN_THREAD_VIOLATION <operation> @ <thread>` |
| `RuntimeCodes` | 常量：`MAIN_THREAD_VIOLATION="RTS-RUN-001"`、`BUDGET_EXHAUSTED="RTS-RUN-002"`、`EXECUTOR_REJECTED="RTS-RUN-003"`、`BACKGROUND_FAILURE="RTS-RUN-004"`、`STALE_GENERATION="RTS-RUN-005"` |

## 5. 实现规格（顺序/状态/错误/并发/幂等）

1. **状态**：`Clock` 无状态；`TickCounter` 单调整数；`Generation` 不可变值；`GenerationSource` 为单调 CAS 计数器（`AtomicLong`），`advance` 返回新值、`isCurrent` 为一次性判定；`CancelSource` 为单向开关（`AtomicBoolean`/`volatile`），`CancelToken.none()` 为 API 提供的永假常量；`Budget` 记录 `maxMillis/maxUnits/clock/已耗 units/起始 monotonicNanos`，耗尽后保持耗尽；`Executor` 为 `RUNNING → SHUTDOWN`（终态），`shutdown` 幂等；`MainThread` 不持有可变静态；`TickPipeline` 持有有序 listener 列表与失败回调，`dispatch` 时用快照顺序执行。
2. **时间与预算顺序**：`tryConsume(units)`：`units<0` 抛 `IllegalArgumentException`；若 `units==0`，仅当尚未耗尽返回 `true`；先判 `exhausted()`（已耗 units ≥ maxUnits 或 `elapsedMillis() >= maxMillis`，`ofMillis(0)` 视为立即耗尽），再判 `consumed + units > maxUnits`（溢出按超限处理，返回 `false` 且不消耗），最后累加并返回 `true`。`elapsedMillis` 用 `monotonicNanos` 差值折算，墙钟回拨不影响预算；`unlimited` 永不耗尽、`remaining*` 为 `Long.MAX_VALUE`。
3. **错误码**：`001` 仅由 `MainThreadViolation` 表达，生产入口（`R2Runtime.tick`、模块/渲染/事件入口）捕获后转诊断并拒绝该次主线程写操作；`002` 不抛出，`Budget` 只返回 `false`/`exhausted()`，由调用方映射领域码；无领域码时诊断使用 `RTS-RUN-002`；`003` 由 `Executor.execute` 在关闭/拒绝时抛出；`004` 由 `Executor`/`MainThread`/`TickPipeline` 在边界捕获并上报，不向无关调用方传播；`005` 由调用方在 `GenerationSource.isCurrent` 为假时记录并丢弃结果，不改状态。
4. **并发**：`Clock`/`SystemClock` 线程安全；`GenerationSource`/`CancelSource` 任意线程安全；`Executor.execute`/`MainThread.execute` 任意线程可调，任务体按实现所在线程执行（后台 worker 或主线程），不得在调用方线程阻塞等待；`TickCounter`、`TickPipeline`、`Budget` 单线程使用（主线程或单次后台操作内），不做内部加锁；`CancelToken.isCancelled`（含 `none()` 与 `CancelSource` 视图）可被后台线程高频轮询（无锁/volatile）。
5. **幂等/重入**：`CancelSource.cancel`、`Executor.shutdown` 幂等；`GenerationSource.advance`、`TickCounter.advance`、`Budget.tryConsume` 非幂等（每次都推进/消耗）；`TickPipeline.dispatch` 不可重入，`add/remove` 在 `dispatch` 期间抛 `IllegalStateException`；`TickPipeline` 某 listener 抛 `Error` 也仅计入失败并继续（`ThreadDeath` 除外由 JVM 处理，不在测试范围）。
6. **禁止**：不得在 `rtsCore` 内创建真实线程/定时器/睡眠/`System.out`；不得用 `System.currentTimeMillis`/`nanoTime` 绕过 `Clock`；不得把 `CancelToken` 当 `Thread.interrupt`；不得让 `Executor` 静默丢任务；不得让 `TickPipeline` 因一个 listener 失败而跳过后续或中断 tick；不得用 `ThreadLocal` 保存会话状态。

## 6. 边界表（11 条，每行至少 1 个纯测试）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 冻结 `Clock` 后 `advanceMillis(500)`，再回拨墙钟 -1000 | `monotonicNanos` 不回退，`Budget` 已耗时间不倒退；`epochMillis` 按墙钟记录 | `BudgetTest` |
| 2 | `Budget.ofUnits(3)`，`tryConsume(2)` 后 `tryConsume(2)` | 前者 `true`、后者 `false`；耗尽后 `tryConsume(0)` 仍 `false`；`remainingUnits()==1` | `BudgetTest` |
| 3 | `Budget.of(0, 10, clock)` | 立即 `exhausted()`；任何 `tryConsume(>0)` 返回 `false`；不抛异常 | `BudgetTest` |
| 4 | `Budget.ofUnits(10)` 传入 `units=-1` / `of(-1,...)` / 时间预算 `clock=null` | 均 `IllegalArgumentException`，不产生半初始化对象 | `BudgetTest` |
| 5 | `CancelSource.cancel()` 连续两次，token 前后读取 | 两次均无异常；token 恒 `isCancelled()==true`；`api.core.CancelToken.none()` 永假；`CancelSource` 自身也是 `CancelToken` | `GenerationAndCancelTest` |
| 6 | 后台轮询 `CancelSource.token()` 同时主线程 `cancel()` | 无数据竞争/死循环；取消后最迟下一次轮询可见；不阻塞调用方；不依赖 `Thread.interrupt` | `GenerationAndCancelTest` |
| 7 | `GenerationSource.current()` 记为 g，`advance()` 后 `isCurrent(g)` | `isCurrent(g)==false`；新值 `isNewerThan(g)==true`；`matches` 仅相等为真；并发 `advance` 不产生重复/回退 | `GenerationAndCancelTest` |
| 8 | `Executor` 任务内抛 `RuntimeException`，随后再提交任务 | 第一次 `execute` 不向调用方抛出；失败被记录（`RTS-RUN-004`）；下一次仍能执行 | `ExecutorAndMainThreadTest` |
| 9 | `Executor.shutdown()` 后再 `execute`，重复 `shutdown()` | `execute` 抛 `IllegalStateException`（`RTS-RUN-003`）；重复 `shutdown` 无异常 | `ExecutorAndMainThreadTest` |
| 10 | 在非主线程调用 `assertMainThread("x")` / `MainThread.execute` | 断言抛 `MainThreadViolation`（`code()=="RTS-RUN-001"`、`operation=="x"`）；`execute` 入队且调用方不阻塞，见到"主线程"执行 | `ExecutorAndMainThreadTest` |
| 11 | `TickPipeline` 注册 A、B、C，B 抛异常；`dispatch` 期间再 `add` | A、B、C 均被调用，B 失败被记录，`dispatch` 返回 1；`add` 抛 `IllegalStateException`；重名 `add` 抛 `IllegalArgumentException` | `TickPipelineTest` |

## 7. 施工步骤

1. 从最新 `rewrite-v2` 拉 `pkg/P012-runtime-clock`；只读 §2 列出的文档与 P001/P002 类型；确认 `rtsCore` 无 MC classpath。
2. 新建 `core/runtime` 的 `package-info.java` 与 15 个类型（先 `RuntimeCodes`、`Clock`/`SystemClock`、`Ticker`/`TickCounter`、`Generation`/`GenerationSource`、`CancelSource`（实现 `api.core.CancelToken`），再 `Budget`、`Executor`、`MainThread`/`MainThreadViolation`、`TickListener`/`TickFailureHandler`/`TickPipeline`）；`CancelToken` 直接引用 `api.core`，不在本包另建同名类型。
3. 新建 5 个纯测试类，按 §6 逐行覆盖；测试只用 JUnit `Assertions` 与本包私有替身，不依赖墙钟/随机/真实线程；并发用例用固定线程数 + `CountDownLatch`，每轮有界等待（不 sleep 赌时序）。
4. 运行 §8 命令；失败时修实现/测试，不放宽断言、不跳过；检查 `src/rtsCore` 无 `net.minecraft`/`cpw.mods`/`net.minecraftforge`/`org.lwjgl`/`com.gtnhrts` 旧包/`com.gtnhrts.forge` 引用。
5. 记录命令与通过数，提交 PR；不改本包之外文件。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。

```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.runtime.*" --console=plain
.\gradlew.bat rtsPureTest --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\runtime -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge"
```

验收线：前两条 `BUILD SUCCESSFUL`；`core.runtime.*` 全部通过、失败 0；全量 `rtsPureTest` 不被本包破坏；最后一条无匹配（`com.gtnhrts.rts.` 自身除外）。若中文路径导致 Gradle worker 失败，改用纯 ASCII 工作副本/映射路径重跑并记录；不得把失败写成通过。

## 9. GitHub 交付

- 分支 `pkg/P012-runtime-clock`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-runtime): add clock, tick pipeline, generation, cancel, budget and executor ports`、`test(r2-runtime): cover budget, tick isolation, generation and cancellation`。
- PR 标题 `[P012] 时钟、执行器、预算与取消`；标签 `r2` `wave-0` `priority-p0` `module-core`；里程碑 `R2 W0`。
- 正文按 `04` §5.2：写集、`RTS-RUN-001..005`、`TickPipeline` 顺序与隔离、与 P013/P014/P027 的接缝、ASCII 路径映射 说明、命令输出、未做（无实机/无 MC）、回执；不合并、不 force push。

## 10. 红线与回执

- 红线：只写 §3 文件；不建 `rtsApi` 类型、不在 `core.runtime` 重复定义 `CancelToken`/`PlanBudget`、不改 P002/P005 的 `BooleanSupplier`、不写调度/任务/规划业务、不实现真实线程池/Forge 集成；不引入依赖或换 JDK 类；不写 `System.out`、不 sleep、不在测试里起真实线程池/墙钟；不把 `CancelToken` 与 `TaskId`/`InstructionId` 混用；不自行修改契约；若 `api.core.CancelToken` 与 P002 已落盘内容不一致，按 `CONTRACT-GAP(P012, C01/P002)` 停工上报，不私自改建 API。
- 回执（`04` §5.4）：结论 `DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件（16+5）；命令与通过/失败数；实机“未做（纯运行时，无 MC 运行面）”；偏离；未解决；给后继包：`Clock`（`SystemClock.INSTANCE`）、`Executor`/`MainThread` 由 P014 实现、`TickPipeline` 注册到 `RtsServices`、`GenerationSource`/`Budget`/`CancelSource` 供 P027/P062 使用、错误码 `RTS-RUN-001..005`。
