# P141 · 回放、故障注入与诊断采集 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `42d82b7`**（最终clean分支 `pkg/P141-devtools @ d819bcc`，提交 `38698e4`/`330437c`/`d819bcc` 基于40e5b97；2026-12-25 09:44 总控复核合入；独立ASCII镜像在最新含P050/P104/P130/P016 ArchUnit主线实际运行 `compileRtsAddonsJava compileRtsCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 1m18s，**604 PASSED/0 FAILED** = 纯测试554（既有P050后545 + P1419：FaultDeterminism3/ReplayPlayer3/ReplayTrace3；136纯套件bad0，含P016 ArchUnit/语言/边界守卫）+ r2Test50（原46+P1414：DevtoolsModule2/TraceRecorder2；全部套件bad0）；与豆沙定向9/4、旧基线527/50一致无回归。**写集确认**：25新增/变更含生产core.replay10+addons.devtools7、纯测试3类9、src/test2类4、docs/r2/devtools2文档+交接；§3未分配语言资源故未新增lang（DevtoolsCommand返回rts.devtools.*键暂无文本，留P011/后继接线），docs/r2/devtools属§3写集。Caveat接受：DevtoolsModule纯状态默认关无自动订阅/线程，未注册真实RtsModule/config/boot、无Forge /rts2 dev注册/管理员P025权限/UI；ReplayPlayer仅元数据状态机不驱动真实P018/P020/P022，真实系统采集由P147适配；FaultInjector仅改模型结果不做真实网络/磁盘/窗口注入；export仅返回脱敏字符串不落盘/不上传/不清理，trace落modules/devtools待装配；脱敏启发式仅经TraceRedactor/Recorder入口，fromJsonl不反向DLP；同步有界采集无线程/规模压力未实机；未实机/未打包/未联网。
- 分支 / worktree：`pkg/P141-devtools` @ `.agents/worktrees/P141-devtools`
- 基线：`rewrite-v2 @ 40e5b97`（最新，含 P130 语言命名空间修复及 34 包）
- 执行者：豆沙（dsh-2）
- 提交：`38698e4 feat(r2-devtools): add redacted replay traces, deterministic faults and opt-in capture`；本交接 docs 提交随后。
- 实际文件（24 写集）：`src/rtsCore/java/com/gtnhrts/rts/core/replay/**` 10；`src/rtsAddons/java/com/gtnhrts/rts/addons/devtools/**` 7；`src/rtsPureTest/java/com/gtnhrts/rts/test/core/replay/**` 3 测试类；`src/test/java/com/gtnhrts/rts/addons/devtools/**` 2 测试类；`docs/r2/devtools/{README.md,scenarios.md}` 2。无既有/构建/生产模块/依赖修改。

## 交付内容

### core.replay（纯 Java，无 MC/真实时间/线程/IO/网络）
- `ReplayEvent(seq,tick,kind,source,target,payloadDigest,redactedFields)`：严格校验哈希/非负/不可变字段；`TraceRedactor` 统一脱敏，敏感键/坐标键遮挡或移除，URL/IP/路径/Bearer 等值 `***`，`messageKey`/`operationKey` 保留，字段排序哈希。`ReplayEvent` 构造本身接受脱敏 fields；工厂 `TraceRedactor.event` 是安全入口。
- `ReplayTrace`：formatVersion=1、traceId 安全、事件序号连续（允许有界环形从非1起始但必须步长1）与 tick 单调；`append` 不可变；`toJsonl`/`fromJsonl`、`traceDigest` 稳定；版本过新 `RTS-REPLAY-VERSION-TOO-NEW`、未知事件 `RTS-REPLAY-UNKNOWN-EVENT`、缺口 `RTS-REPLAY-SEQUENCE`、损坏拒绝。
- `ReplayClock`：纯手工 epoch/tick/nanos；`advanceTicks/advanceMillis` 只增；`ReplayPlan(scenarioId,seed,faults,initialEpochMillis)` 提供固定 ID 序列/种子随机序列/clock。
- `ReplayPlayer`：纯只读 fold 轨迹为 `Step(seq,tick,kind,target,outcome,state)`/`Result(traceDigest,scenarioId,steps,resultDigest,injected)`；正常 task/instruction→PENDING（operationKey 保留在 outcome 标签），真实 receipt→SUCCEEDED/FAILED/UNCERTAIN，迟到/重复回执丢弃；cancel 未提交→CANCELLED、已提交仅 CANCEL_REQUESTED/终态 NOOP，不复活；未知事件拒绝。输出不含原始字段值。
- `FaultKind` 16种；`FaultSpec(atTick,kind,target,count)` 目标精确或 `*`、按预算消耗。文件写失败/磁盘满→ROLLED_BACK 保留先前状态；读损坏→REJECTED_CORRUPTION；窗口延迟→DELAYED_NO_ACTION、拒绝→REJECTED_WINDOW；错窗/窗口复用/游标变化→NEEDS_ATTENTION；容器部分/未确认/网络超时/断连→UNCERTAIN；取消/急停只停未确认/已发只核对，不重放；模块缺类/版本不符→REFUSED。无真实网络/磁盘破坏/假成功。
- `TraceDiff`：轨迹或字段 Map 差异可读报告，按序稳定。

### addons.devtools（纯逻辑/显式会话，无真实世界动作）
- `DevtoolsModule`：默认关闭；关闭时 `recorder()`/`view()` 为空，无订阅、无线程；`enable()` 安装 `TraceRecorder` 并 attach 到 `DomainEventBus`，冲突/重复 enable 返回 false 不改变状态；`disable()` detach 并清空引用；`emitDiagnostic` 仅开启时转发，关闭无采集。状态对象而非实际 Forge 模块注册。
- `TraceRecorder`（implements P010 DiagnosticSink）：有界环形（默认10k，可注入容量）、溢出丢最旧并 `dropped()` 计数；订阅 P026 `DomainEventBus` 固定 SubscriptionId `devtools.recorder`，仅 attach 后收事件；`detach/unsubscribe`；`snapshot(traceId)` 产 `ReplayTrace`；`emit` 仅转 P010 DiagnosticEvent 的白名单元数据（reasonCode/moduleId/severity/messageKey/operationId）为 diagnostic 事件，不保留原 fields/异常/secret；不写盘/上传。
- `ReplayController`：显式 `export(traceId,confirmed)`，未确认/超 `maxExportBytes`（默认1MiB）拒绝，成功仅返回脱敏 JSONL 字符串；关闭态抛 `devtools-disabled`；`replay` 只调纯 `ReplayPlayer`。
- `FaultInjector`：显式会话预算，`take(tick,target)` 只返回计划中的 FaultKind 并消耗，不实施真实故障；`remaining/specs`。
- `DevtoolsView` 不可变状态；`DevtoolsCommand` 纯解析 `/rts2 dev record|stop|export [confirm]|replay <scenario>|fault <kind> <target> <count>`：关闭全部 `DEVTOOLS_DISABLED`，export 无确认 `CONFIRM_REQUIRED`/等待确认，recorder 过大 `EXPORT_TOO_LARGE`；无 Forge 命令注册/管理员权限/UI。
- docs/r2/devtools：README 架构/限制、scenarios 示例与证据声明。

## 验证（独立 ASCII 镜像 `%TEMP%\wt-p141-build`，基于40e5b97整树；新会话重建ASCII Gradle home后运行）

- 定向纯：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.replay.*" --console=plain` → **9/9 PASSED**：`ReplayTraceTest`3（JSONL roundtrip/digest/版本过新/未知事件/缺口/损坏/TraceDiff）、`ReplayPlayerTest`3（真实回执折叠/迟到丢弃、取消不复活、固定Clock/ID/seed和确定性、未知事件）、`FaultDeterminismTest`3（磁盘/窗口/网络不假成功/重复同 digest/预算耗尽/16种故障/急停不重放）。
- 定向 r2：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.devtools.*" --console=plain` → **4/4 PASSED**：`DevtoolsModuleTest`2（默认关无订阅/开启采集脱敏/诊断桥无 token/禁停后不采集/重新开启空环；控制器确认与上限/命令关闭隐藏/record/export/replay/fault/stop）、`TraceRecorderTest`2（环形容量3丢2、seq/tick归一、敏感地址/坐标无泄露、clear；FaultInjector预算/耗尽/独立实例、16 kind）。
- 全量同时运行 `.\gradlew.bat rtsPureTest r2Test --console=plain` → **BUILD SUCCESSFUL in 53s**；XML汇总：**rtsPureTest 126 suites / 527 tests / 0 failures/errors/skipped；r2Test 18 suites / 50 tests / 0 failures/errors/skipped**（基线40e5b97既有纯518/r2 46 + P141 9+4，无回归）。
- 静态：P141 生产无 `java.net/Socket/HttpClient`、真实 `Files`/`File` IO、`System.out`、线程/Executor、真实 `java.time.Clock`、MC/Forge/testkit 依赖；tests 不触真实玩家存档/网络，r2测试仅内存EventBus/纯模型。未运行 `r2Check`/打包/安装/实机。

## 偏离 / 已知限制（NEED_SHARED_CHANGE）

1. **语言键未落盘（写集缺口）**：P141 §3 未分配任何 `ai*.lang`/rtslang 文件；`DevtoolsCommand` 返回的 `rts.devtools.*` messageKey 以及可能的视图文本暂无 en_US/zh_CN 文本/所有权文件。本包未越界新增语言文件；集成/后续 P150/P147 需补语言所有权并校验 P016 LanguageFragmentTest（参考 P130 的 `rts.ai.core.*` 命名裁决）。
2. **无真实模块注册/命令暴露**：`DevtoolsModule` 是默认关闭纯对象，装配层必须不默认创建/启用；没有 `RtsModule`/manifest/config `rts.devtools.*` 注册，没有 Forge `/rts2 dev` 注册、管理员 P025 权限校验与 UI。真实关闭零开销需 P014/P150 仅在启用时实例化/attach；本包未改生产路径。
3. **ReplayPlayer 是纯元数据状态机，不是真实 P018/P020/P022 驱动**：不调用 TaskService/InstructionExecutor/Recovery，不执行世界动作。它可复现记录/注入下的预期任务/回执/取消语义和固定摘要，但不保证真实系统全部事件与模型一致；P147 联调真实收集/回放/差异需要适配事件 topic/receipt字段。故障只改变模型结果，不实际注入磁盘/网络/窗口。
4. **采集/导出/存储范围**：`TraceRecorder` 订阅 DomainEventBus 并通过显式 `emitDiagnostic` 做 P010 sink 桥；未修改/注册真实 Forge/域诊断总线。`ReplayController.export` 只返回 JSONL 字符串，不写 `config/gtnhrts/r2/modules/devtools/traces`、不自动清理、不上传；文件落盘/用户确认 UI 由后继。没有真实实机轨迹/证据；所有样例为纯合成。
5. **脱敏是规则启发式**：TraceRedactor 覆盖敏感 key/URL/IP/路径/地址/坐标并丢弃非合法小写key（映射为 redactedKey ***），不是完整 DLP；字段必须经 `TraceRedactor.event`/TraceRecorder 入口，直接构造 ReplayEvent 的调用方负责传脱敏 fields。`ReplayTrace` 接受非脱敏字段文本（信任输入），fromJsonl 对版本/未知事件/序号严格但对 fields 明文格式不做反向 DLP；集成层必须只接收 recorder 产出。
6. **有界内存同步采集**：TraceRecorder 有界环形，无后台线程/定时器；同步哈希满容量丢最旧并计数，适合纯测试/小会话；高吞吐开销轨迹/真实规模压力未实机。`DevtoolsCommand` 是纯解析 facade，fault 参数只验证/arm返回示例，不与真实 FaultInjector/控制台持久连接。
7. 未实机、无MC GUI/命令实测、未联网、未打包、未跑 `r2Check`；不把纯回放/注入结果当实机证据。r2Test 全量50/纯527在本分支实测通过，最终 r2Check/ArchUnit/语言总门禁由总控复核。

## 回执

```text
P141 devtools 完成回执（豆沙）— DONE_WITH_CAVEAT，待总控复核合入
- 分支 pkg/P141-devtools @ .agents/worktrees/P141-devtools，基线40e5b97，实现提交38698e4，git clean
- 实际文件24：core.replay 10 + addons.devtools 7 + rtsPureTest 3 + src/test 2 + docs/r2/devtools 2；无既有/构建修改
- 事件/故障：ReplayEvent/Trace/Clock/Plan/Player/FaultSpec 16种/TraceDiff/TraceRedactor；DevtoolsModule默认关/TraceRecorder有界脱敏/P010桥/ReplayController确认上限/FaultInjector预算/Command纯解析
- 验证：定向纯9/9、定向r2 4/4；全量 rtsPureTest 527 PASSED/0（126 suites）、全量 r2Test 50 PASSED/0（18 suites）；未跑r2Check/未实机/未打包/未联网
- 偏离：无lang写集未建rts.devtools文本；无真实模块/Forge命令/UI/P025权限接线；ReplayPlayer纯模型不驱动真实Task/Executor；export仅返回脱敏字符串不落盘/不上传；脱敏启发式信任recorder入口；同步有界采集未实机规模压力
- 给后继：P014/P150仅在显式devtools启用时实例化DevtoolsModule并attach P026 bus/P010 sink；P147用真实采集事件适配ReplayEvent字段/回执映射、生成脱敏轨迹供回放；不要默认开启/不要用纯回放结果冒充实机；补语言key与命令注册需另获写集
```

## r2Check 追加结果（09:39）

- 紧接全量 `rtsPureTest r2Test` 执行53s绿之后，在同一ASCII镜像运行 `.\gradlew.bat r2Check --no-daemon --console=plain` → **BUILD SUCCESSFUL in 24s，r2CheckExit=0**；25 tasks 均 UP-TO-DATE（复用刚完成的compile/test/R2门禁输出，日志 `%TEMP%\p141-r2check.log`、XML同前述527纯/50 r2、bad=0）。无红灯；未实机/未打包。上述“未跑r2Check”仅为提交前旧注，以本条实测为准。
