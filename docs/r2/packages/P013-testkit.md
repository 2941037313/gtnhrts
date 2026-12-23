# P013 · 测试夹具与确定性运行时

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P013 · 测试夹具与确定性运行时 |
| 模块 / 源集 | `quality`（`rtsPureTest` 纯夹具 + `test` 的 MC 无头夹具；不写生产代码、不进 JAR） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W0 / W0-G / `03` 顺序 13 |
| 前置 / 后继 | P009、P010、P012（传递 P002/P007）；后继 P014、P016、P018–P028、P104–P109、P141、P143、P147 |
| 写集 | 新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/testkit/**`、`src/test/java/com/gtnhrts/rts/testkit/**`；修改：无 |
| 完成后状态 | `FakeClock`/`FaultInjector`/`FakeFileOps`/`RecordingSink`/`RecordingLogSink`/`DirectExecutor`/`FakeExecutor`/`FakeMainThread`/`InMemoryStore`/`DeterministicIds` + `McTestKit`/`McTestClock` 可编译、自测通过；不改生产代码、不增依赖 |

## 1. 四层边界
- **做什么 / 不做什么**：为后续包提供确定性替身：时钟（墙钟与单调）、故障注入、内存文件（同时实现 P009 `StoreFileOps` 与 P010 `LogFileOps`）、诊断/日志记录 sink、直接/排队执行器、主线程替身、内存 `DataStore` 夹具、确定性 UUID、MC 侧临时游戏目录与时钟；不写任务/预留/规划/模块业务，不写生产默认实现，不引入 Mockito/AssertJ，不创建真实线程/定时器/网络/真实存档/系统时钟，不启动 Forge/客户端/服务端。
- **以什么形式**：`com.gtnhrts.rts.test.testkit`（`rtsPureTest`，无 MC）与 `com.gtnhrts.rts.testkit`（`test`，MC classpath 仅用于目录/时钟辅助）；JUnit 5 + 自写断言；`FakeClock` 同时 `extends java.time.Clock` 并 `implements` P012 `Clock`；不改 API、不新增生产类型。
- **做到什么程度**：`rtsPureTest`/`r2Test` 中本包自测全绿；P009/P010/P012 的类型契约可直接替换；后续包无需自造同类 fake；`rtsCore` 与 JAR 中不存在 testkit 类；`rtsPureTest` 仍无 MC classpath。

## 2. 上下文与接缝（只读）
- 只读：`C10` §1/§4/§5/§6、`04` §3.2/§3.3、`02` §14、`C09` §10/§11、P009 的 `StoreFileOps`/`DataStoreImpl`/`KindRegistry`/`DataRoot`、P010 的 `LogFileOps`/`LogFileOps` 语义/`Recorder`/`LogService`、P012 的 `Clock`/`Executor`/`MainThread`/`MainThreadViolation`、P007 `api.diag.DiagnosticSink`、`index/packages.csv` P013 行；不读旧代码/旧测试。
- **P009**：`FakeFileOps` 实现 `StoreFileOps` 全部方法（读/写/force/move/delete/list/符号链接判定）；`InMemoryStore` 以真实 `DataStoreImpl` + `DataRoot` + `KindRegistry` 跑在 `FakeFileOps` 上，不复制/简化存储语义；WAL/备份/隔离仍由 P009 代码执行。
- **P010**：`FakeFileOps` 同时实现 `LogFileOps`（`append`/`move`/`delete`/`list` 等）；`RecordingSink` 实现 `api.diag.DiagnosticSink`，接收 `DiagnosticService` 的 `seq`/`atMs`/`sessionId` 填充结果；`RecordingLogSink` 实现 P010 `LogSink`；`FaultInjector` 的 `log.*` 故障点供轮转/导出测试。
- **P012/P014**：`FakeClock`/`DirectExecutor`/`FakeExecutor`/`FakeMainThread` 匹配 P012 签名；`McTestClock` 供 `test` 源集（不能看到 `rtsPureTest` 输出）独立使用；P014 的 `ForgeLogSink`/`ForgeMainThread` 等生产实现不引用本包；测试只 `new` 夹具，不注入生产代码。
- **C10 分层**：纯夹具只在 `rtsPureTest`；MC 侧只放临时目录/时钟辅助（不启动游戏、不读真实存档）；`rtsPureTest` 无 MC classpath 由 P001 编译隔离与 P016 守卫；测试不使用真实 `Clock`/随机/网络/磁盘根目录。

## 3. 精确写集
```text
src/rtsPureTest/java/com/gtnhrts/rts/test/testkit/
  FakeClock.java FaultInjector.java FakeFileOps.java RecordingSink.java RecordingLogSink.java
  DirectExecutor.java FakeExecutor.java FakeMainThread.java InMemoryStore.java DeterministicIds.java
  FakeClockTest.java FaultInjectorTest.java FakeFileOpsTest.java FakeExecutorTest.java InMemoryStoreTest.java
src/test/java/com/gtnhrts/rts/testkit/
  McTestKit.java McTestClock.java McTestKitTest.java
```
- 上列为新增；不写生产源集、`build.gradle.kts`、`dependencies.gradle`、`rtsApi/**`、P001–P012 写集、旧源码/旧测试、`docs/r2` 其它、`VERSION`、`package.ps1`、`.github/**`；不新增测试资源/依赖。

## 4. 类型与签名（FQCN 前缀 `com.gtnhrts.rts.test.testkit`；MC 侧为 `com.gtnhrts.rts.testkit`）
| 类型 | 关键方法与语义 |
|---|---|
| `FakeClock` | `extends java.time.Clock implements com.gtnhrts.rts.core.runtime.Clock`；`FakeClock(long epochMillis)`；`epochMillis()`、`monotonicNanos()`、`millis()`、`instant()`、`getZone()`（UTC）、`withZone(ZoneId)`（返回自身，仅测试）；`advanceMillis(delta)`（墙钟+单调）、`advanceWallMillis(delta)`（仅墙钟，可负）、`advanceNanos(delta)`（仅单调）、`setWallMillis`；方法同步、线程安全 |
| `FaultInjector` | `failNext(String op, int times)`、`failNext(String op, int times, IOException failure)`；`boolean shouldFail(String op)`（调用即消耗一次并计数）；`long calls(String op)`、`int remaining(String op)`、`void reset()`；op 形如 `store.writeNew`/`store.moveAtomic`/`store.forceFile`/`log.append`/`log.move`/`log.delete`；线程安全、确定性 |
| `FakeFileOps` | 同时 `implements StoreFileOps, LogFileOps`；以规范化 `Path` 为键的内存文件/目录表；`writeNew`（已存在抛 `IOException`）、`moveAtomic`（替换目标）、`append`（创建/追加）、`forceFile`/`forceDir`、`readAllBytes`、`size`、`exists`、`createDirectories`、`delete`/`deleteDir`、`list`（排序）、`isSymbolicLink`（恒 false）；每次变更前 `injector.shouldFail(...)`，失败不改内存态；`snapshot()`/`restore(...)`/`seed(Path,byte[])`/`calls()`/`clear()`；不动真实文件系统 |
| `RecordingSink` / `RecordingLogSink` | `implements DiagnosticSink` / `LogSink`；`emit`/`write` 追加不可变副本；`events()`/`codes()`/`count()`/`clear()`；`records()`/`clear()`；线程安全，不抛异常 |
| `DirectExecutor` / `FakeExecutor` | 均 `implements Executor`，构造注入 `DiagnosticSink`（可空）；`execute(label,task)`、`shutdown()`、`failures()`、`labels()`；`DirectExecutor` 在调用线程内联执行并吞住异常；`FakeExecutor` 入 FIFO 队列，`runNext()`/`runAll()`/`pending()` 手动执行；任务抛异常/`Error` 转 `RTS-RUN-004` 诊断并计入 `failures`，不向调用方抛；`shutdown` 后 `execute` 抛 `IllegalStateException`，`shutdown` 幂等；不建线程 |
| `FakeMainThread` | `implements MainThread`；`(boolean main, DiagnosticSink)`；`isMainThread()`、`setMainThread(boolean)`、`execute(Runnable)`（入 FIFO）、`runPending()`（执行期间按主线程、结束后恢复）、`pending()`、`failures()`、`assertMainThread` 用 P012 默认实现；任务异常转 `RTS-RUN-004` 并吞住；不建线程 |
| `InMemoryStore` | `static create(Path gameDir, KindRegistry kinds, FakeClock clock, RecordingSink sink)`；内部 `new DataStoreImpl(DataRoot.of(gameDir), kinds, files, clock, sink, "test-session")` 并调用 `recoverJournal()`；`store()`/`files()`/`clock()`/`sink()`/`root()`；**不落真实磁盘** |
| `DeterministicIds` | `UUID nextUuid()`、`String nextCanonical()`、`long next()`、`reset()`；从 0 起单调递增、构造 UUID（非随机）；无静态状态 |
| `McTestClock` / `McTestKit`（`com.gtnhrts.rts.testkit`） | `McTestClock` 同 `FakeClock` 语义（供 `test` 源集）；`McTestKit.gameDir(Path tempRoot)` 仅创建 `config/gtnhrts/r2`、`config/gtnhrts`、`logs/gtnhrts-r2` 并返回 `tempRoot`；不触碰真实游戏目录/存档，不启动 Forge/Minecraft |

## 5. 实现规格
1. **故障注入**：`FaultInjector.shouldFail` 在每次调用时先计数，若该 op 剩余次数 >0 则减一并返回 true；fake 在变更前调用，返回 true 时抛指定 `IOException`（默认 `injected:<op>`）且不改状态；不同 op 独立；`reset` 清空计数/剩余；不依赖随机/时间。
2. **内存文件**：路径先 `toAbsolutePath().normalize()`（不要求真实存在）；目录由 `createDirectories` 记录，`writeNew`/`append` 自动补父目录；`list` 返回该目录下直接项且排序；`deleteDir` 删除前缀内全部；`moveAtomic` 同目录替换目标、源不存在抛 `IOException`；`move` 目标已存在抛 `IOException`；`force` 点可注入但不回滚已写字节（由 `DataStoreImpl` 负责清理/旧值保留）；`snapshot` 深拷贝。
3. **执行器/主线程**：`execute` 参数校验（`label` 空→`IllegalArgumentException`、`task` null→`NullPointerException`）；`shutdown` 后新任务抛 `IllegalStateException`；任务异常在任务边界捕获→`failures` +（若注入 sink）`DiagnosticEvent`（`moduleId="test"`、`reasonCode="RTS-RUN-004"`、`severity=ERROR`、`operationId=label`、字段 `label`、`exceptionClass` 仅类名）；`FakeMainThread` 的 `runPending` 只执行当次队列，执行中 `isMainThread()==true`，结束恢复配置值；不产生真实线程/定时器。
4. **存储夹具与确定性**：`InMemoryStore` 复用 P009 真实实现，不重新实现备份/隔离/WAL/严格 codec；`RecordingSink` 收到的事件保持 P010 填充的 `seq`/`atMs`；`DeterministicIds` 的 UUID 仅用于测试键（`TaskId`/`InstructionId`/`CommandId` 等由调用方包装）；`FakeClock` 单调值不受 `advanceWallMillis` 影响；所有夹具无可变静态、字段 `private`、返回值不可变。
5. **边界/错误**：夹具不吞 `NullPointerException`/`IllegalArgumentException` 之外的编程错误；不伪造成功；测试失败信息包含 op/路径/期望；`McTestKit` 仅用 JUnit `@TempDir` 提供的路径，不清理真实目录。

## 6. 边界条件表（8 条，每行至少 1 个纯测试或 MC 测试）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | `FakeClock` 前进 500ms 后墙钟回拨 1000ms；多线程读/推进 | `monotonicNanos` 不回退；`epochMillis` 按墙钟变化；读到的值单调/一致，不抛并发异常 | `FakeClockTest` |
| 2 | `failNext("store.writeNew",2)` 连续 3 次调用；另一 op 同时注入；`reset` 后 | 前两次 true 且抛注入 IO，第三次 false；互不干扰；`calls` 准确；reset 清零 | `FaultInjectorTest` |
| 3 | `writeNew` 已存在、`moveAtomic` 替换、`append` 追加、`deleteDir`、路径 `..` 规范化 | 分别抛 `IOException`/替换/追加/清前缀/规范化；`calls()` 记录顺序；`snapshot` 与内存一致 | `FakeFileOpsTest` |
| 4 | 在 `store.writeNew`/`store.forceFile`/`store.moveAtomic`/`log.append`/`log.move` 注入失败 | 失败不改内存态（除已写临时文件语义外）；抛 `IOException`；调用方可重试；不触碰真实盘 | `FakeFileOpsTest`、`InMemoryStoreTest` |
| 5 | `DirectExecutor`/`FakeExecutor` 任务抛 `RuntimeException`/`Error`、`shutdown` 后再提交、重复 `shutdown` | 不向调用方抛；`failures` 增加并记 `RTS-RUN-004`；后续任务仍执行；shutdown 后 `IllegalStateException`；重复 shutdown 无异常 | `FakeExecutorTest` |
| 6 | `FakeMainThread` 非主线程 `execute`、`runPending`、`setMainThread(false)` 后 `assertMainThread`；任务抛异常 | 入队不阻塞；`runPending` 以主线程执行；断言抛 `MainThreadViolation`（`RTS-RUN-001`）；任务异常转 `RTS-RUN-004` 且不中断后续 | `FakeExecutorTest` |
| 7 | `InMemoryStore` 经 `DataStore` 保存/加载/备份/批量/WAL 重放；`RecordingSink` 记录 | 真实 P009 行为（校验/原子/备份/隔离）在内存文件上成立；`seq`/`atMs`/`sessionId` 由 P010 填充；无真实文件产生 | `InMemoryStoreTest` |
| 8 | `DeterministicIds` 重置前后；`McTestKit.gameDir(tempRoot)` 与 `McTestClock`；JAR/生产代码扫描 | 序列可复现；只在 `tempRoot` 下建目录；`rtsCore`/JAR 无 testkit 引用；`rtsPureTest` 仍无 MC classpath | `InMemoryStoreTest`、`McTestKitTest`、P016 静态检查 |

## 7. 施工步骤
1. 核对 P009 `StoreFileOps`/`DataStoreImpl`、P010 `LogFileOps`/`LogSink`、P012 `Clock`/`Executor`/`MainThread` 落盘签名；只按 §3 建文件。
2. 先写 `FakeClock`/`FaultInjector`/`FakeFileOps`/`RecordingSink`/`RecordingLogSink`，再写 `DirectExecutor`/`FakeExecutor`/`FakeMainThread`/`InMemoryStore`/`DeterministicIds`；每个 fake 保持无静态状态、无真实线程/磁盘。
3. 写 5 个纯测试类覆盖 §6 #1–#7；写 `McTestKit`/`McTestClock` 与 `McTestKitTest`（`r2Test` 只跑 `com.gtnhrts.rts.*`）；不修改既有测试断言。
4. 跑 §8 命令并记录输出；检查生产源集/JAR 无 testkit；提交 PR；缺 P009/P010/P012 签名时按 `BLOCKED` 回执，不自造第二套接口。

## 8. 验证命令
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.testkit.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.testkit.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java,src\rtsApi\java,src\main\java -Recurse -Filter *.java) -Pattern "com\.gtnhrts\.rts\.test\.(testkit|testkit\.)|gtnhrts\.rts\.testkit"
```
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。期望前两条 `BUILD SUCCESSFUL`、0 failed；最后一条无匹配（生产不引用 testkit）；`rtsPureTest` classpath 无 MC。本包不跑实机（仅测试夹具）。

## 9. GitHub 交付
- 分支 `pkg/P013-testkit`（从含 P009/P010/P012 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-test): add deterministic clocks, file fakes, sinks and executors` 与 `test(r2-test): self-test testkit and in-memory store`；不合并、不 force push。
- PR 标题 `[P013] 测试夹具与确定性运行时`；标签 `r2`、`wave-0`、`priority-p0`、`module-quality`；里程碑 `R2 W0`；正文按 `04` §5.2 写夹具清单/接口、故障点、P009/P010/P012/P016 接缝、测试输出、未实机、偏离/未解决。

## 10. 红线与回执
- 红线：只写 §3；不写生产代码/API/构建/CI/依赖；不引入 Mockito/AssertJ/jqwik；不建真实线程/定时器/网络/真实存档；不依赖系统时钟/随机；不修改既有测试断言；`rtsPureTest` 不引入 MC；testkit 不进 JAR；不写占位选择、不写工期。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；命令与通过数；实机未做（测试夹具，无运行面）；偏离/未解决；给后继：P014/P018–P028 用 `FakeClock`/`FaultInjector`/`FakeFileOps`/`RecordingSink`/`InMemoryStore`/`DirectExecutor`；`r2Test` 包用 `McTestKit`/`McTestClock`；不把 testkit import 进生产源集。
