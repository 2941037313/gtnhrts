# P013 · 测试夹具与确定性运行时 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `4ee2e34`**（包分支 `3a6d4f3`/`354aaf3`；2026-12-24 19:53 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 31s，**244 PASSED / 0 FAILED** = 纯测试241（含 P013新增5 + 既有 P025后236）+ r2Test3（Scaffold1 + 新McTestKit2）；63个纯测试XML套件 failures/errors/skipped全0，与豆沙自验及定向结果一致，无回归。下方内部签名/caveat 保留，非阻断）
- 分支 / worktree：`pkg/P013-testkit` @ `.agents/worktrees/P013-testkit`
- 基线：`rewrite-v2` @ `0d69ce1`（含 P009/P010/P012 等已合入）
- 执行者：豆沙（dsh-2）
- 提交：`feat(r2-test): add deterministic clocks, file fakes, sinks and executors`、`test(r2-test): self-test testkit and in-memory store`、`docs` 交接（哈希见 git log；本文件不计入写集代码）
- 实际写集：仅新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/testkit/**` 15 文件（10 夹具 + 5 自测）与 `src/test/java/com/gtnhrts/rts/testkit/**` 3 文件（2 MC 辅助 + 1 自测）；无生产/构建/API/资源/旧测试修改。

## 交付夹具

- `FakeClock`：extends `java.time.Clock` 且 implements `core.runtime.Clock`；同步墙钟/单调钟，`advanceMillis/advanceWallMillis/advanceNanos/setWallMillis`，UTC 时区返回自身。
- `FaultInjector`：op 独立预算 `failNext(op,times[,IOException])`、`shouldFail` 调用即计数并消耗、`failureFor(op)` 返回配置异常副本、`calls(op)/calls()/remaining/triggered/reset`；线程安全、无随机/时钟。
- `FakeFileOps`：实现 P009 `StoreFileOps` + P010 `LogFileOps`；规范化 `Path` 为键的内存文件/目录表，**不触真实盘**；`writeNew` 已存在/目录冲突抛 IOException、`moveAtomic` 替换、`append` 追加、`move` 不覆盖、`delete/deleteDir`、`seed/snapshot/restore/clear/calls/callCounts`；所有变更前调用注入器，失败不改内存态；`isSymbolicLink=false`。
- `RecordingSink`：线程安全记录不可变 DiagnosticEvent，`events/codes/count/clear`；`RecordingLogSink`：记录 `LogRecord`，`records/clear`。
- `DirectExecutor`/`FakeExecutor`：实现 P012 `Executor`；校验 label/task；内联或 FIFO 手动 `runNext/runAll`；任务 RuntimeException/Error 捕获计入 `failures()`（不可变 List<Throwable>）并经可空 sink 发 `RTS-RUN-004`（moduleId=test、operationId=label、exceptionClass 类名）；shutdown 幂等、之后 execute 抛 ISE。
- `FakeMainThread`：实现 `MainThread`；可配主线程标志、入 FIFO、`pending/runPending`；执行期间 `isMainThread==true` 随后恢复；任务异常隔离+`RTS-RUN-004`；`assertMainThread` 使用 P012 默认实现抛 `MainThreadViolation RTS-RUN-001`。
- `InMemoryStore.create(gameDir,KindRegistry,FakeClock,RecordingSink)`：用**真实 P009 `DataStoreImpl` + `DataRoot.of` + KindRegistry + FakeFileOps**，启动调用 `recoverJournal()`；暴露 `store/files/clock/sink/root/gameDir`。不复制/简化存储语义。
- `DeterministicIds`：实例内从 0 递增的 `next/nextUuid/nextCanonical/reset`，UUID(0,seq) 无随机。
- MC 侧（`src/test`）：`McTestClock` 与纯侧同语义独立实现（因 `test` 不能看 `rtsPureTest` 输出）；`McTestKit.gameDir(tempRoot)` 只在该临时根创建 `config/gtnhrts/r2`、`config/gtnhrts`、`logs/gtnhrts-r2` 并返回 tempRoot，不启动 Minecraft/Forge、不触碰真实存档。

## 自测与验证（独立 ASCII 镜像）

- 环境：`C:\Users\jiran\AppData\Local\Temp\dsh-AcnzbZ\wt-p013-build`（源码副本 + 物理 ASCII `GRADLE_USER_HOME`；JDK25 daemon、Azul JDK17 编译/测试；未改共享）。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.testkit.*" --console=plain` → **BUILD SUCCESSFUL in 21s，5/5 PASSED / 0 FAILED**：FakeClockTest、FaultInjectorTest、FakeFileOpsTest、FakeExecutorTest、InMemoryStoreTest。
- 全量 `.\gradlew.bat rtsPureTest --console=plain` → **BUILD SUCCESSFUL in 20s，209 PASSED / 0 FAILED**（既有 204 + P013 5）。
- `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.testkit.*" --console=plain` → **BUILD SUCCESSFUL in 2m25s**（首次编译 main/test 含 RFG/生成），**2/2 PASSED**：McTestKitTest.gameDirLayoutStaysInsideProvidedTempRoot、clockIsDeterministicAndMonotonic。
- 生产边界：扫描 `src/rtsCore/java`、`src/rtsApi/java`、`src/main/java` 全部 `.java`，无 `com.gtnhrts.rts.test.testkit`/`com.gtnhrts.rts.testkit` 引用；本包只在测试源集，不进 JAR；`rtsPureTest` 仍无 MC。
- 静态：无 Mockito/AssertJ/jqwik、无新依赖、无 `System.out`/真实线程/定时器/网络/真实游戏目录；`FakeFileOps`/`DeterministicIds`/执行器无静态可变状态。
- 未实机（纯夹具，无运行面）；未跑全量 `r2Test`（仅本包定向用例，其余旧/MC测试不属于本包验收）；未打包安装。

## 偏离 / 已知限制

1. P013 未逐方法冻结内部 fake 签名；按 §4 语义实现并补充便捷只读方法（如 `FaultInjector.triggered/failureFor/calls()`、`FakeFileOps.callCounts`、`RecordingSink.codes`、`McTestKit` 抛 IOException 等）。后继直接使用本分支最终签名即可。
2. `FakeFileOps.delete(Path)` 同时服务两端口：若注入器对 `log.delete` 有预算则走 `log.delete` 检查，否则按 `store.delete`；两条端口共享同一内存表。`createDirectories` 也会注入/计数 `store.createDirectories`；`writeNew/append` 自动补父目录且无真实文件权限/符号链接，`isSymbolicLink` 恒 false（符号链接安全由 Nio/真实适配层验证）。
3. `FaultInjector.failureFor(op)` 返回配置 IOException 的新副本（保留消息），`shouldFail` 只返回布尔并计数/消耗预算；调用方按 `if (shouldFail) throw failureFor` 使用。不同 op 独立，reset 清空全部状态（含 triggered/calls）。
4. `DirectExecutor`/`FakeExecutor` 的 `failures()` 与 `FakeMainThread.failures()` 返回 `List<Throwable>`；执行器按 FIFO 手动 `runNext/runAll`，`runNext` 返回 boolean、`runAll` 返回执行数量。`FakeMainThread.execute` 只入队不阻塞；`runPending` 执行当次队列（执行中再次 execute 的新任务留待下一次）。
5. `RecordingSink` 只是被调用端 sink：P010 `DiagnosticService` 本身实现 `DiagnosticSink` 且其 `emit` 结果保存在自己的有界环/日志，未提供下游转发，因此自测用 `diagnosticService.events()` 验证 seq/atMs/session；如需要把 DiagnosticService 输出再录到 RecordingSink，应使用提供者组合或另加适配（不改 P010 API）。`RecordingSink` 可直接作为 P009/P012/P014/LogService 注入 sink 验证诊断。
6. `InMemoryStoreTest` 覆盖真实 P009 保存/加载/备份轮转/冲突/批处理 WAL 与 P010 时钟/seq 填充；未在测试夹其中复制任何业务存储算法。`McTestKit` 会真实创建 JUnit `@TempDir` 下的空目录（仅临时目录布局），不创建/修改真实游戏目录。

## 回执

```text
P013 完成回执（豆沙）
- 结论：DONE_WITH_CAVEAT（夹具/编译/纯自测5、MC自测2、全量纯209均通过；待总控复核合入）
- 写集：仅新增 src/rtsPureTest/.../test/testkit 15 文件 + src/test/.../testkit 3 文件；无生产/构建/旧测试修改
- 测试：rtsPureTest --tests testkit.* 5/5 PASSED；全量 rtsPureTest 209 PASSED/0 FAILED；r2Test --tests com.gtnhrts.rts.testkit.* 2/2 PASSED
- 实机：未做（测试夹具）
- 偏离：内部便捷方法命名/返回类型自定（failures 返回 List<Throwable> 等）；fake delete 故障点选择；RecordingSink为被动接收端，P010 events通过其自身events读取；未跑全量r2Test
- 未解决：无阻塞；等待总控复核/合入/推送
- 给后继：P014用FakeClock/FakeFileOps/RecordingSink/InMemoryStore做启动、恢复、导出验证，McTestKit/McTestClock用于r2Test；P016静态守卫应断言生产不含testkit；不要将夹具import进rtsApi/rtsCore/rtsUiCore/rtsUiKit/主源集
```
