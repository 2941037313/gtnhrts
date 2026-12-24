# P015 · 命令总线、请求幂等与审计 — 交接

> **总控裁决与兼容修复（2026-12-24 20:06）**：保留 P015 §5.6 parser 对连字符子命令的冻结口径（`my-cmd2` → `rts2.my-cmd2` 合法）。P002 `RtsCommand` 名称校验及本包 `CommandBusImpl.COMMAND_NAME`、`CommandRecords.NAME`、`CommandRegistryImpl.NAME` 统一放宽为 `[a-z][a-z0-9_-]*(\.[a-z][a-z0-9_-]*)+`（每段仍小写字母开头、点分隔、保留下划线，允许段内连字符）；新增总控回归 `RtsCommandNameCompatibilityTest`（api.core）与 `CommandNameHyphenCompatibilityTest`（core.command）验证 `rts2.my-cmd2`、`addons.machine-health.status-check` 可构造/注册，同时 `Rts2.demo`/`rts2..demo`/`rts2.-demo`/`single` 仍拒。既有 `CommandBusRegistrationTest` 的旧非法向量 `a.b-c` 依新裁决更新为 `a.-b`（连字符后须仍有字母，段首不能为连字符）；其余旧非法向量保持拒绝。`CommandFeedback` 作为 `Rts2CommandBridge.CommandFeedback` 嵌套接口供 P014 实现接线；真实 `/rts2` 注册/P019 联调待 P014，未实机。

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `d3c0f46`**（杏仁包分支 `47f8425`/`00d4317`/`b9bad40` + 总控兼容提交 `3cba0de`；后续回归向量对齐 `0b0562a`；2026-12-24 20:08 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 28s，**275 PASSED / 0 FAILED** = 纯测试272（既有P013后241 + P015新增28 + 兼容回归3）+ r2Test3；compileJava Forge桥/compileRtsCore/compileTest均成功，70纯测试套件bad=0。连字符子命令裁决A及既有 `a.b-c` 向量更新见顶部说明；CommandFeedback嵌套接口/真实 `/rts2` 注册与P019联调待P014等披露保留，非阻断但未实机）
- 分支 / worktree：`pkg/P015-command-bus` @ `.agents/worktrees/P015-command-bus`（从 `rewrite-v2@0d69ce1` 独立拉出）
- 最后更新：2026-12-24 20:00（Asia/Hong_Kong）
- 执行者：杏仁（dsh-l2nba）
- 前置：P001/P002/P003/P007/P008/P009/P012/P019 已合入 `0d69ce1`；P014 尚未合入，本包只提供并编译其可调用的 Forge 桥，实际 `/rts2` 注册/联调由 P014 接线。
- 提交：`47f8425 feat(r2-command): add idempotent command bus, audit and /rts2 bridge`（22 个生产/资源文件）；`00d4317 test(r2-command): cover idempotency, recovery, audit and parsing`（11 个测试/testkit 文件）；本交接与总览随 docs 提交。
- 实际写集（全部新增，33 文件）：`src/rtsCore/java/com/gtnhrts/rts/core/command/` 18 文件；`src/main/java/com/gtnhrts/forge/command/` 2 文件；`src/rtsPureTest/java/com/gtnhrts/rts/test/core/command/` 5 测试类 + `testkit/` 6 类；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.command.lang` 2 文件；另加本交接与 `docs/r2/progress/README.md`。未改 `rtsApi`、构建脚本、旧源码、P001–P014 任何已有文件、`VERSION`、`package.ps1`、`.github/**`。

## 已完成

- **`core.command` 公共 seam（18 文件）**
  - `CommandBus`：`execute(RtsCommand)`、`lookup(CommandId)`、`default execute(RtsCommand, Map<String,String>)`（缺省委托前者；`CommandBusImpl` 用注入 attributes 构造 `CommandContext`，属性不落盘不参与幂等）。
  - `CommandBusImpl(ScopeId, CommandRegistry, CommandLog, DiagnosticSink, MainThread, Ticker, java.time.Clock, String sessionId)`：启动时回放；单写者无锁；`setAuthorizer` 只允许替换默认策略一次（二次/`null` 拒绝）；主线程断言；全部幂等/记录/回放规则见下。
  - `CommandRegistry`（嵌套 `CommandRegistration(name, owner, handler)`）、`CommandRegistryImpl(DiagnosticSink)`：`<area>.<action>` 唯一、owner/handler 非空；非法/重复/空拒绝并记 `RTS-MOD-010`、先到者不变、不抛穿；`names()` 保注册序只读快照。
  - `CommandHandler { CommandResult handle(CommandContext, RtsCommand); }`；`CommandAuthorizer`；`LocalCommandAuthorizer` 只允许 `PLAYER_UI/HOTKEY/CHAT/RECOVERY/TEST`，拒绝 `AI_HTTP/MODULE`。
  - `CommandLog { append/replay }`；`JournalCommandLog(Journal)` 纯适配 P009 `appendIntent/replayIntents`，不直接写文件、不解释/过滤/截断；`CommandCodecException`。
  - `CommandRecords`：Gson 2.2.4 兼容 API（`new JsonParser().parse(String)`、手写 `JsonObject`），`argsDigest="sha256:"+hex(sha256(UTF-8(name+"\n"+按 key 升序的 len(key):key=len(value):value\n")))`，`len` 取 `String.length()`；BEGIN/RESULT v1 行的字段与校验；非 `record=command` 的合法 JSON 对象行忽略；坏 JSON/坏 command 字段/未知 phase/版本、重复/冲突由 `CommandCodecException` 上报。
  - `CommandCodes`：`RTS-CORE-013/014/015/016`、`RTS-CMD-001/002/003`、`RTS-MOD-010`、`RTS-RUN-001` 与消息键常量。
  - `CommandAudit`：每次 `execute` 恰 1 条 `DiagnosticEvent`；`moduleId`=handler owner（未知 `core`），`operationId=id.canonical()`，`sessionId` 注入，`atMs=clock.millis()`，`seq=0`（交 P010 分配）；accepted→`reasonCode=RTS-CMD-003`、INFO；拒绝→`reasonCode=result.code`，013/014/015/002 WARN、016/001 及其它 ERROR；`fields` 严格 11 键白名单 `command.name/id/origin/actor/actorType/argsDigest/replay/accepted/code/revision/attributeKeys`。`sink.emit` 任意 Throwable 被吞，不影响返回、不补发。回放阻塞只记 1 条 `core/RTS-CORE-016/ERROR/operationId=command.replay`。
  - `StatusSource`（嵌套 `StatusRow(id,version,ModuleState state,reasonCode)`）；`BuiltinRts2Commands.register(registry,statusSource,rtsServices,coreVersion)`；`Rts2CommandParser` 与 `Rts2Request(name,args)`。
- **提交/幂等/回滚规则（C01 + P015 §5）**
  - 顺序：`execute(null)` NPE → 主线程断言（`MainThreadViolation` code `RTS-RUN-001`，无写入无审计）→ handler 重入抛 `IllegalStateException` 无写入无审计 → 阻塞检查 → 形状校验 → 查已有记录 → 查 handler → 授权 → BEGIN → handler → RESULT → 审计。
  - 新 id：args 键 `[a-zA-Z0-9_.-]{1,64}`、值 1..1024 字符、≤32 项；非法或未知命令→013 RESULT-only；handler 不存在不授权；默认拒绝 `AI_HTTP/MODULE`→015；授权拒绝→RESULT-only；这些拒绝 handler 不调用。
  - 已有记录：跨 actor 或 origin→015、不泄露/不追加旧结果；同 actor/origin 不同规范参数→014；同 digest 有 RESULT→返回首个结果，`replay=true`，不执行不追加；仅 BEGIN（含上次 RESULT 追加失败留下的未结）→返回合成 `016/rts.core.command.unknown_outcome`，不执行不追加。`attributes` 不参与 digest/幂等，只以排序去重 key 名进入 BEGIN 和审计 `attributeKeys`，值从不写日志/诊断。
  - BEGIN 追加失败→016 `rts.core.command.record_failed`，handler 不执行，同 id 恢复后可重试。handler 返回 null/错 id/`data==null`/拒绝却空 code 或 messageKey、或抛任意 Throwable→统一归一为 `RTS-CMD-001/rts.core.command.failed`（不重试、不回滚已发生副作用、不记录异常消息），该失败结果经 RESULT 持久化后同 id 重投返回同一失败结果且不再执行。
  - RESULT 追加失败→内存保留未结 BEGIN（只丢 handler 返回结果、绝不返回成功），本次返回 016 `unknown_outcome`；同 id 再投仍 016 且不重放；新总线回放该流得到仅 BEGIN 同样合成 016。RESULT-only 拒绝若追加失败则返回 016 `record_failed` 且不缓存，恢复后可重投。
  - `lookup`：主线程；阻塞→空；未知→空；已结→原结果；未结→合成 016 `unknown_outcome`。成功结果只在 RESULT 成功落盘后写入内存。
- **回放/阻塞**：构造读取 `CommandLog.replay(scope)`；忽略合法非 command 行；BEGIN+RESULT 已结；仅 BEGIN 未结；RESULT-only 为已记录的总线拒绝；重复 BEGIN、重复 RESULT、RESULT 与 BEGIN 的 id/name/origin/actor/argsDigest 不一致、`accepted=true` 的 RESULT 无 BEGIN、坏 JSON/字段/未知 phase/版本、replay 抛异常/返回 null → 阻塞：构造不抛、清空内存、`lookup` 恒空、`execute` 一律 016 `record_unreadable`（仍审计 ERROR）、绝不追加/截断/覆盖原始日志、恰 1 条回放 ERROR。
- **内置命令（owner `core`）**：`rts2.status` 只接受空 args，实时读 `StatusSource.rows()`（无缓存），按 id 升序输出 `id@version=STATE[(reason)];...`，`data` 含 `version/modules`，若 `rtsServices.find(PlayerControl.class)` 存在加 `player.owner/player.reason`；source 缺失→`RTS-CMD-002/rts.core.command.not_ready`，source/行返回异常或 null→`RTS-CMD-001/rts.core.command.failed`。`rts2.stop` 只接受空 args；`PlayerControl` 存在时以 `context.tick()`（总线注入 `Ticker`）调用 `requestEmergencyStop`，返回 accepted=true、`rts.core.command.stop.accepted`、`data{player.owner}`；缺失→`RTS-CMD-002/rts.core.command.stop.unavailable`，不声称已停/已回滚。两命令非空 args→013 `rts.core.command.invalid_args`。
- **Forge 1.7.10 客户端薄桥（仅 main，2 文件）**
  - `Rts2CommandBridge.CommandFeedback { void send(String messageKey, Map<String,String> data); }` 为桥对 P014 暴露的嵌套函数接口；`register(CommandBus, CommandRegistry, CommandFeedback, Supplier<CommandId>, DiagnosticSink)` 在非 `Side.CLIENT` 忽略、重复调用忽略；`idSupplier==null` 用随机 UUID；经 `ClientCommandHandler.instance.registerCommand` 注册唯一本地 `/rts2`，不注册服务端命令/网络/团队。
  - `Rts2Command implements ICommand`：名称 `rts2`、无别名、usage `/rts2 <command> [key=value ...]`、`canCommandSenderUseCommand=true`（授权全在总线）；无客户端玩家→反馈 `not_ready`；解析失败→反馈 `usage` 不调总线；合法则 actor=本地玩家 UUID、`origin=CHAT`、新 `CommandId`，调 `bus.execute`，反馈 `messageKey`（空用 `rts.core.command.ok`）+ `data + code`；捕获任意 Throwable→反馈 `internal_error` 并按白名单发一条 `RTS-CMD-001` ERROR 诊断（`exceptionClass` 仅类名，无异常消息）；`addTabCompletionOptions` 只读 registry 的 `rts2.*` 名称。
- **语言片段**：`core.command.lang` 中英各 8 键（usage/unknown/invalid_args/denied/conflict/record_failed/record_unreadable/unknown_outcome），UTF-8 无 BOM、同键同数。P011 已合入的 `core.lang` 已拥有 `ok/failed/not_ready/internal_error/status.ok/stop.accepted/stop.unavailable` 及 `rts.core.command.rts2.*`，本包直接复用，不在第二个文件重复定义，保证全 `rtslang` 键唯一（实测 en/zh 各 61 键、61 唯一）。

## 验证证据（命令 + 结果）

> 无头；TEMP 纯 ASCII 构建镜像 `p015-build-ascii` + ASCII `GRADLE_USER_HOME`，daemon JDK25、编译/测试工具链 JDK17；未打包/未安装/未改 `VERSION`。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 生产编译（API + Core + Forge main） | `gradlew.bat compileRtsApiJava compileRtsCoreJava compileJava --console=plain` | `BUILD SUCCESSFUL`；`compileRtsCoreJava` 成功，`compileJava` 对 1.7.10 Forge/MCP 映射编译通过（桥的 `ICommand.compareTo(Object)` 按 1.7.10 raw `Comparable` 签名实现）；最终整树门禁中 `compileRtsApiJava`/`compileJava` UP-TO-DATE、`compileRtsCoreJava` 成功。 |
| P015 定向纯测试 | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.command.*" --console=plain` | `BUILD SUCCESSFUL in 28s`；**28/28 PASSED / 0 FAILED**：`CommandIdempotencyTest` 5、`CommandBusRegistrationTest` 6、`CommandAuditTest` 4、`CommandRecoveryTest` 7、`Rts2CommandParserTest` 6。 |
| 全量纯测试 + R2 门禁 | `gradlew.bat compileRtsApiJava compileRtsCoreJava compileJava rtsPureTest r2Check --console=plain` | `BUILD SUCCESSFUL in 49s`；JUnit XML：`rtsPureTest` **232 tests（59 classes）/ 0 failures / 0 errors / 0 skipped**（基线 204 + P015 28），`r2Test` **1/1**（`ScaffoldMcTest.minecraftClasspathAvailable`），合计 **233 PASSED / 0 FAILED**。 |
| 测试矩阵 | 5 个测试类 + 6 testkit（`InMemoryCommandLog` 追加/回放故障注入、`RecordingSink` 抛出注入、`FixedClock`、`FixedIds`、`FakeStatusSource`、`FakePlayerControl`；不读墙钟/磁盘/真实玩家） | 覆盖 §6 八行：①同 id 同参数连投/重登回放只执行一次；②不同 args/name=014、跨 actor/origin=015、未知/非法参数=013、默认拒绝 AI_HTTP/MODULE=015 且 handler 未调用；③重复/非法注册、二次 authorizer、非主线程 `RTS-RUN-001`、handler 重入无写入；④抛异常/null/错 id→001 且缓存失败不重执行；⑤BEGIN/RESULT 追加失败见上；⑥仅 BEGIN、坏 JSON、未知 phase、错版本、错 argsDigest、accepted 无 BEGIN、重复 BEGIN/RESULT、错配 RESULT、回放异常→阻塞不改写；⑦accepted/replay/冲突/未授权/handler 拒绝/未知/非法/persist fail 每调用恰一事件、白名单/严重度/无参数或属性值、sink 抛异常隔离；⑧parser 合法/非法/边界+内置 status/stop 正常、缺供给器/抛异常、缺失 PlayerControl、同 id 幂等、无效 args。 |
| 语言/静态红线 | 逐文件扫描与键集核对 | `core.command.lang` en/zh 各 8 键同集、无 BOM；全 `rtslang` 两语言各 61 键、61 唯一、键集相等；`com.gtnhrts.rts.core.command` 生产 import 仅 JDK、`com.google.gson` 旧兼容 API、API core/diag/module/nav/data 与 core runtime/store；零 MC/Forge/旧代码；全 R2 新源无 `JsonParser.parseString/parseReader/asMap/toJsonTree`；生产/测试 Java 源均 ASCII；`git diff --cached --check` 均 0。 |
| 实机 | — | **未实机/未 runClient**。纯测试只证明核心/解析/内置命令逻辑及 fake 的急停调用；`Rts2Command`/`Rts2CommandBridge` 只做到 `compileJava` 通过与代码审查。真实 `/rts2 status|stop` 聊天输出、Forge 注册、P019 真实 `PlayerControl` 急停、P014 接线按 `04 K10` 由 P014/后续实例联调另记，不把无头测试写成实机。 |

## 偏离 / 契约缺口 / 回执

```text
P015 完成回执
- 结论：DONE_WITH_CAVEAT
- 写集：18 core.command + 2 forge.command + 5 纯测试 + 6 testkit + 2 lang = 33 个新增文件（生产/资源提交 47f8425；测试提交 00d4317）+ 本交接/总览；无越界源码
- 测试：定向 28/28；整树 r2Check 纯测试 232/0（59 类，基线204+28）、r2Test 1/0；compileRtsCoreJava/compileJava 成功
- 实机：未做（客户端命令桥只编译通过；真实聊天/注册/P019 联调依赖 P014，步骤见下）
- 偏离/裁量：
  1) 包说明 §5.6 的 /rts2 子命令正则 [a-z][a-z0-9-]{0,31} 允许连字符，Parser 按此实现并测试 "my-cmd2"；但 P002 已冻结 RtsCommand/CommandRegistry 命令名正则 [a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+ 不含连字符。纯解析正确，但桥对含连字符子命令构造 RtsCommand 会抛 IllegalArgumentException，被桥兜底为 RTS-CMD-001/internal_error 而非总线 013。内置 status/stop 及小写字母数字下划线名不受影响。需总控裁决：收紧 P015 parser 或后续正式修订 P002/RtsCommand 名称正则；本包不改 API。
  2) CommandFeedback 在原 API/改包前文件列表无既有类型；按写集不增顶层文件，定义为 Rts2CommandBridge.CommandFeedback 嵌套接口。P014 实现它（经 P011 TextResolver 发聊天）并按 register 签名接线；Rts2Command 用传入的 CommandRegistry 仅做补全，执行仍全走 CommandBus。
  3) 语言键：P015 §7 列出的部分键已由先合入的 P011 core.lang 所有（见上）；为满足 P016 跨文件不重复，本包 core.command.lang 只新增缺失 8 键，其余复用 P011；最终所需消息键均存在。
  4) 内部 seam 的具体签名由本包在写集内定义：StatusSource.StatusRow 嵌套 record；JournalCommandLog 原样透传共享流，由 CommandBusImpl 按 record=command 过滤，合法其它 record 忽略；无法解析的 JSON 行本身视为损坏流 fail-closed（P009 replayIntents 已先过滤非法 JSON）。BEGIN/RESULT 的 atTick 都是本次命令执行 tick；len 取 UTF-16 String.length；BEGIN/RESULT attributeKeys 为排序去重 key 名。
  5) 被已有记录挡下的跨 actor/origin=015、同身份不同 digest=014 不追加记录（按 §5.2 更具体规则）；只有新请求的 013/015 拒绝写 RESULT-only。合并 RESULT-only 写失败返回 016 record_failed 不缓存；未结 BEGIN 重投审计 replay=true（未执行任何 handler，仅从记录合成未结结果）。
  6) 审计 actorType 由 CommandOrigin 派生：PLAYER_UI/HOTKEY/CHAT→player、AI_HTTP→ai、MODULE→module、RECOVERY→recovery、TEST→test；回放 owner 取当前 registry（未知 core）。handler 异常只归一为 001/failed，不把异常类型/消息写进 fields。sink 抛异常事件已在内存 RecordingSink 中记录但对外结果不变（真实 P010 sink 故障由 P010 处理）。
- 未解决：
  1) P014 需注入 ScopeId/CommandRegistry/JournalCommandLog 或 CommandLog/DiagnosticSink/MainThread/Ticker/Clock/sessionId 构造 CommandBusImpl，注册 CommandBus 与 CommandRegistry，调用 BuiltinRts2Commands.register(registry,statusSource,rtsServices,coreVersion) 与 Rts2CommandBridge.register(...)；本包不修改 P014/main 入口。
  2) C09 无 commands kind，命令记录与 P017/P020 共用 journal/intent；P020/P022 归档截断若可能删未结记录，须先按 C09 §7 保留未结记录并通知 P015，否则 CONFLICT。本包不自行截断。
  3) P025 可用 setAuthorizer 替换默认策略一次；P104/P107/P108 的 UiCommand 适配与 P018/P021/P130 的消费由各自 owner 接线；真实 runClient/实机步骤未做。
- 给后继接口：CommandBus.execute(RtsCommand[,attributes])/lookup；CommandRegistry.register/find/names；CommandAuthorizer/LocalCommandAuthorizer；CommandBusImpl 构造+setAuthorizer；CommandLog/JournalCommandLog；StatusSource.StatusRow；BuiltinRts2Commands.register；Rts2CommandParser.parse；RTS-CMD-001/002/003 与既有 RTS-CORE-013..016；Rts2CommandBridge.register + 嵌套 CommandFeedback。
```

## 未完成 / 下一步

- 待总控独立复核并合入 `rewrite-v2`；本包不自行合并/推送。
- P014 实机联调建议步骤（未执行）：在客户端装配阶段构造并注册 `CommandRegistry`/`CommandBus` 与内置命令 → 进入世界后调用 `Rts2CommandBridge.register` → 聊天输入 `/rts2 status` 应显示 `version` 与按 id 排序的实时模块状态（`rts2.status`），`/rts2 stop` 在 P019 注册进 `RtsServices` 时调用真实 `requestEmergencyStop(tick)` 并回 `stop.accepted`/`player.owner=STOPPED`，缺失时回 `stop.unavailable`；重复上一条命令 id 只回显首结果不重复执行；记录 P014/游戏实例版本、存档、命令输出与日志路径（脱敏）。在得到真实运行证据前保持“未实机”。
- 后继 P018/P021/P025/P104/P107/P108/P130 可直接使用 `CommandBus`/`CommandRegistry`；若需要新的持久记录字段或命令名语法变更，应修订契约并通知本包 owner，不得在别包改 `core.command`。
