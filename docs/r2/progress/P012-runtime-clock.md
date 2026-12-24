# P012 · 时钟、执行器、预算与取消 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2`**（分支提交 `7516f79`、`0e190fa`、`72474b8`；合并提交 `59697d2`，2026-12-24 16:25）
- 分支 / worktree：`pkg/P012-runtime-clock` @ `.agents/worktrees/P012-runtime-clock`（独立工作树；从 `rewrite-v2` @ `c2f446c` 拉出，避免与并行施工的 P003 共享工作目录）
- 最后更新：2026-12-24 16:29（Asia/Hong_Kong）
- 执行者：山楂
- 前置：P001、P002 已合入 `rewrite-v2`；未依赖 P003–P011
- 实际写集：`src/rtsCore/java/com/gtnhrts/rts/core/runtime/` 新增 16 个生产文件（`package-info` + 15 类型）；`src/rtsPureTest/java/com/gtnhrts/rts/test/core/runtime/` 新增 5 个纯测试；另加进度文档。无构建/API/其它源集改动。

## 已完成

- `RuntimeCodes`：`RTS-RUN-001..005` 常量。
- `Clock`/`SystemClock.INSTANCE`、`Ticker`/`TickCounter`：可注入时间端口；tick 会话从 0 起、单写者推进，`Long.MAX_VALUE` 再 advance 抛 `IllegalStateException` 不回绕。
- `Generation`/`GenerationSource`：不可变非负代次；`initial/of/next/isNewerThan/matches`；`AtomicLong` CAS 并发单调推进、`isCurrent`；溢出抛 `IllegalStateException`。
- `CancelSource`（实现 `api.core.CancelToken`）：`AtomicBoolean` 单向取消、幂等、线程安全；`token()` 同源恒返回同一只读视图（即 source 自身）；`CancelToken.none()` 恒假。
- `Budget`：`unlimited/ofMillis/ofUnits/of` 工厂；`tryConsume` 先判耗尽、绝不部分扣减、溢出按超限；基于 `monotonicNanos` 的 `elapsedMillis` 与墙钟回拨隔离；单位/时间独立预算；非法参数（包括时间预算 `clock=null`）抛 `IllegalArgumentException`。
- `TickListener`/`TickFailureHandler`/`TickPipeline`：注册序分发、每 listener 独立捕获 `Throwable` 并继续、返回失败数；重复/空名拒绝；dispatch 期间 add/remove 与重入 dispatch 抛 `IllegalStateException`；handler 自身异常被吞且仍计失败；`size/names` 只读快照。
- `Executor`/`MainThread`/`MainThreadViolation`：接口与默认方法冻结；`MainThreadViolation.code()=="RTS-RUN-001"`、消息 `RTS-RUN-001 MAIN_THREAD_VIOLATION <operation> @ <thread>`；`assertMainThread` 默认实现在非主线程抛违规。

## 实现/测试说明

- P012 的 `Executor`/`MainThread` 按契约为端口接口，无生产线程池/Forge 实现（分别归 P013/P014）；`ExecutorAndMainThreadTest` 按包文档 §3 在测试内定义私有 `InlineExecutor`/`FakeMainThread` 夹具验证接口契约与异常形状，不把它们当生产线程池。真实后台线程池、Forge 主线程、真实并发压力由 P013/P014/P027 负责。
- `TickCounter` 除无参构造外提供 `TickCounter(long initialTick)`，用于恢复已持久化 tick 及可验证 `Long.MAX_VALUE` 边界（非负校验）；不改变冻结的 `tick()/advance()` 签名与起始 0 行为。
- `ThreadDeath` 在 `TickPipeline`/测试夹具中不吞，交 JVM 处理；其它 `Error` 按契约隔离。
- 红线扫描：本包生产源码无 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts` import；`System.currentTimeMillis`/`nanoTime` 仅出现在 `SystemClock` 生产适配（按契约唯一平台时钟入口），其余代码无墙钟/睡眠/`System.out`/`ThreadLocal`。

## 验证证据（无头纯测试；ASCII 构建镜像）

> 实际执行环境：ASCII 镜像工程 + ASCII `GRADLE_USER_HOME`，Gradle JDK25 daemon，JDT/编译工具链 JDK17。未安装/打包/改版本。

| 验证 | 命令 | 结果 |
|---|---|---|
| 生产编译 | `gradlew.bat compileRtsCoreJava --console=plain` | `> Task :compileRtsCoreJava`；`BUILD SUCCESSFUL in 25s`；`build/classes/java/rtsCore/com/gtnhrts/rts/core/runtime` 下 16 个 `.class`（含 `package-info.class`） |
| runtime 纯测试 | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.runtime.*" --console=plain` | `BUILD SUCCESSFUL in 21s`；31/31 PASSED：`BudgetTest` 6、`ClockAndTickTest` 5、`ExecutorAndMainThreadTest` 6、`GenerationAndCancelTest` 7、`TickPipelineTest` 7；失败/错误/跳过均 0 |
| 全量纯测试回归 | `gradlew.bat rtsPureTest --console=plain` | `BUILD SUCCESSFUL in 18s`；32/32 PASSED（本包 31 + P001 `ScaffoldSmokeTest` 1），失败 0；JUnit XML：`BudgetTest tests=6 failures=0 errors=0 skipped=0` 等全部 0 |
| 依赖/红线 | 对 runtime 生产源码搜索 `net.minecraft|cpw.mods|net.minecraftforge|org.lwjgl|com.gtnhrts.forge|System.out|ThreadLocal|Thread.sleep|currentTimeMillis|nanoTime` | 仅 `SystemClock.java` 两处 `System.currentTimeMillis()`/`System.nanoTime()`（设计允许的唯一平台时钟），无其它匹配 |
| 实机 | — | **未做**（纯运行时端口/逻辑，无 MC 运行面；主线程/后台线程生产适配归 P014/P027） |

## 回执

```text
P012 完成回执
- 结论：DONE
- 写集：16 个生产文件 + 5 个纯测试文件（另加进度交接文档），全部在 §3 写集内
- 测试：compileRtsCoreJava BUILD SUCCESSFUL；runtime 31/31 PASSED；全量 rtsPureTest 32/32 PASSED，失败 0
- 实机：未做（纯运行时，无 MC 运行面）
- 偏离：无契约偏离；测试内使用包文档要求的私有替身验证接口（生产实现归 P013/P014）；TickCounter 增加恢复用非负 initialTick 构造
- 未解决：无；已合入 `rewrite-v2` 并随分支推送到 `origin/rewrite-v2`
- 给后继包：Clock（SystemClock.INSTANCE）、Ticker/TickCounter、Generation/GenerationSource、CancelSource（产出 api.core.CancelToken）、Budget、Executor、MainThread/MainThreadViolation、TickPipeline/TickListener/TickFailureHandler 均在 com.gtnhrts.rts.core.runtime；P013 可据其写 FakeClock/DirectExecutor，P014 实现 Forge 主线程/执行器，P027/P062 使用 Budget/Generation/CancelSource
```
