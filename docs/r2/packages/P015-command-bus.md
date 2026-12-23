# P015 · 命令总线、请求幂等与审计

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P015 · 命令总线、请求幂等与审计 |
| 模块 / 源集 | `core` + Forge 命令桥：`rtsCore`（纯 Java，零 MC/Forge/GT/LWJGL/Gson 新 API）+ `main` 薄桥；测试 `rtsPureTest` 无 MC |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W0 / W0-H / 顺序 15；前置 P007（`api.core` 命令类型、`api.diag`）、P008（模块状态/服务注册）、P009（`Journal`/`ScopeId`）；同组 P014（启动、反馈、调用本包桥）；后继 P014、P018/P019/P021、P025、P104/P107/P108、P130–P132、P142/P150 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/command/**`、`src/main/java/com/gtnhrts/forge/command/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/command/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.command.lang`；修改：无 |
| 完成后状态 | 命令注册/校验/幂等/审计/权限挂钩与 `/rts2 status|stop` 桥可编译、可纯测；同 `CommandId` 重登后复用首个结果；`/rts2 stop` 在 P019 落地后无 UI 可用；不改 `api.core` 类型与 C01/C07 语义 |
| 契约引用 | C01 §2–§5（`CommandBus`/`RtsCommand`/`CommandResult`/`RTS-CORE-013..016`）、C07 §4 U2/U7/M4/M6、C09 §7、`04` §4/§5、K1/K4/K7、P002/P004/P007/P008/P009/P012/P014 |

## 1. 四层边界

- **做什么**：实现冻结的 `core.command.CommandBus`（`execute`/`lookup`）：命令按 `<area>.<action>` 名称与 owner 唯一注册、形状校验、权限挂钩、按 `CommandId` 的持久幂等（同 id 同规范参数复用首个结果、不同参数冲突、跨重登有效）、失败隔离、审计事件；内置 `rts2.status`、`rts2.stop`；在 `main` 提供 `/rts2 <command> [key=value ...]` 客户端命令桥。
- **不做什么**：不实现任务/指令/预留/玩家控制状态机（P018/P019/P020/P021）；不实现权限策略/角色/审批（P025/P130；只留 `CommandAuthorizer` 挂钩与默认本机策略）；不做 UI 输入、页面与 `UiCommand` 适配（P104/P107/P108）；不改 `api.core` 类型；不做诊断脱敏/导出（P010）、配置/模块注册/语言总表；不注册服务端命令/网络/团队；命令 handler 不直接改世界/库存/预留。
- **以什么形式 / 做到什么程度**：`core.command` 下纯 Java 接口/类/record 与 `CommandLog` 端口；Forge 桥仅在 `com.gtnhrts.forge.command` 实现 `net.minecraft.command.ICommand` 并调 `ClientCommandHandler` 注册；`CommandBusImpl` 由 P014/装配层构造并注册进 P008 `ServiceRegistry`（owner `core`）；无第二套命令清单、无可变全局静态。`compileRtsCoreJava`、`compileJava`、本包纯测试全绿；P014 调 `Rts2CommandBridge.register(...)` 后 `/rts2 status` 返回版本与模块状态、`/rts2 stop` 在 P019 存在时调急停；P104/P107 可用 `CommandBus.execute`；P025 可用 `setAuthorizer` 替换默认策略；重登幂等由 P009 `Journal` 回放保证。

## 2. 上下文与接缝（只读）

- 只读：`02` §6/§10/§14、`04` §2–§5、`05` §2/§5、`09` ADR-06/07/12/15/17、C01、C07 §4/§5/§7、C09 §7、P002/P003/P007/P008/P009/P012/P014 已落盘说明；不读旧命令注册器/旧 GUI。直接引用 `api.core` 的 `CommandId`/`CommandOrigin`/`RtsCommand`/`CommandContext`/`CommandResult`/`RtsServices`、`api.diag` 的 `DiagnosticEvent`/`DiagnosticSink`/`Severity`、`api.module.ModuleId`；不新增 API 类型/错误码。**P009**：`JournalCommandLog` 适配 `Journal.appendIntent(scope,line)`/`replayIntents(scope)`；每行 UTF-8 JSON，`"record":"command"`、`"v":1`；不直接写文件；与 P017/P020 共用 `journal/intent` 流，各按 `record` 过滤、不解释对方行、不截断；`ScopeId` 为当前玩家 `PLAYER` scope（P014/P021 解析）。
- **P008/P014/P025/P104**：P014 注入 `ScopeId`、`coreVersion`、`CommandLog`、`StatusSource`（P008 `ModuleRegistry.statuses()`）、`RtsServices`、`DiagnosticSink`、`Ticker`、`MainThread`、`java.time.Clock`、`sessionId`，注册 `CommandBus`/`CommandRegistry`，并提供经 P011 `TextResolver` 发聊天的 `CommandFeedback`；进入世界后调 `Rts2CommandBridge.register(...)`。P025 用 `setAuthorizer` 替换默认 `LocalCommandAuthorizer`（允许 `PLAYER_UI/HOTKEY/CHAT/RECOVERY/TEST`，拒绝 `AI_HTTP/MODULE` 为 `RTS-CORE-015`；仅启动期设一次）。P104/P107/P108 把 `UiCommand` 稳定映射为 `RtsCommand`（同 `requestId` 重试复用同 `CommandId`；`confirmToken`/`dryRun` 只经 `execute(command, attributes)` 传入，本包不解析/不落盘值）。
- **P019/P018/P021**：`rts2.stop` 在 `RtsServices.find(PlayerControl.class)` 存在时调 `requestEmergencyStop(tick)`，缺失明确返回 `RTS-CMD-002`、不报成功；`rts2.status` 只读供给器。若 P014 已占用 `forge/command/**` 或入口签名不符 → `CONFLICT(P015, P014)` 停报，不改 P014 写集。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/command/  package-info.java CommandBus.java CommandBusImpl.java CommandRegistry.java CommandRegistryImpl.java CommandHandler.java CommandAuthorizer.java LocalCommandAuthorizer.java CommandLog.java JournalCommandLog.java CommandRecords.java CommandAudit.java CommandCodes.java Rts2CommandParser.java Rts2Request.java StatusSource.java BuiltinRts2Commands.java CommandCodecException.java
src/main/java/com/gtnhrts/forge/command/  Rts2Command.java Rts2CommandBridge.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/command/  CommandIdempotencyTest.java CommandBusRegistrationTest.java CommandAuditTest.java CommandRecoveryTest.java Rts2CommandParserTest.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/command/testkit/  InMemoryCommandLog.java RecordingSink.java FixedClock.java FixedIds.java FakeStatusSource.java FakePlayerControl.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.command.lang
```

- 仅新增上列文件；同目录只允许同族小类型。语言片段只放 `rts.core.command.*` 键，en/zh 同键、UTF-8 无 BOM。禁止修改：`build.gradle.kts`、`rtsApi/**`、P001–P014 文件、`forge/**` 非 `command/` 路径、`GtnhRtsMod.java`、`core/task/**`、`core/ledger/**`、`core/sched/**`、旧源码/旧测试、语言/配置总表、`VERSION`、`docs/r2` 其它文件。

## 4. 契约与类型

- **冻结接口**（C01 §2/§8）：`core.command.CommandBus` 声明 `CommandResult execute(RtsCommand)`、`Optional<CommandResult> lookup(CommandId)`；只增不改既有语义的 `default CommandResult execute(RtsCommand, Map<String,String> attributes)` 辅助重载（缺省委托前者），不增删字段/错误码。
- **内部 seam（非 rtsApi）**：`CommandHandler { CommandResult handle(CommandContext, RtsCommand); }`；`CommandRegistry { boolean register(String name, ModuleId owner, CommandHandler); Optional<CommandRegistration> find(String); Set<String> names(); }`；`CommandAuthorizer { boolean authorize(RtsCommand, CommandContext); }`；模块在 `onLoad` 经 `ctx.services().require(CommandRegistry.class)` 注册，重复/非法名/空 owner/空 handler 拒绝并记 `RTS-MOD-010`、先到者不变、不抛穿。`CommandLog { void append(ScopeId, String); List<String> replay(ScopeId); }`（`JournalCommandLog` 适配 P009，`CommandCodecException` 表编解码失败）；`StatusSource { List<StatusRow> rows(); }`；`BuiltinRts2Commands.register(registry, statusSource, rtsServices, coreVersion)` 注册 `rts2.status`/`rts2.stop`（owner `ModuleId("core")`）。
- **错误码**：复用 `RTS-CORE-013`（未知命令/非法名或参数）、`014`（同 id 不同规范参数）、`015`（未授权/跨 actor 复用 id）、`016`（记录读写/编解码失败或账本阻塞）；新增 `RTS-CMD-001`（handler 异常/返回非法/桥异常）、`RTS-CMD-002`（状态源或 `PlayerControl` 未装配，命令当前不可用）、`RTS-CMD-003`（仅审计用：accepted=true 已执行）；注册冲突用 `RTS-MOD-010`。

## 5. 实现规格

1. **记录与幂等键**：`argsDigest="sha256:"+hex(sha256(UTF-8(name+"\n" + 按 key 升序的 `len(key):key=len(value):value\n`)))`；BEGIN 行含 `record=command,v=1,phase=BEGIN,id,name,origin,actor,argsDigest,atTick,attributeKeys`；RESULT 另含 `result{accepted,code,messageKey,data,revision}`。不存原始 args/attribute 值；attributes 不参与幂等（C01 以 id+规范参数为准）。
2. **提交顺序**：`execute(null)` 抛 NPE；非主线程由 `MainThread` 抛 `RTS-RUN-001`、无副作用；不可重入（handler 内重入抛 `IllegalStateException`、不写记录）。校验形状（id/name `<area>.<action>`、args 键 `[a-zA-Z0-9_.-]{1,64}`、值非空 ≤1024 字符、≤32 项、origin/actor 非空）→ 非法 013。查已有记录：跨 actor 或 origin → 015（不执行、不泄旧结果、不追加）；同 actor/origin 但 digest 不同 → 014；同 digest 有 RESULT → 返回首个结果并审计 `replay=true`；仅 BEGIN → 016/`unknown_outcome`，不执行、不追加；账本阻塞 → 016/`record_unreadable`。无记录时先授权：拒绝 → 记 RESULT(015) 并返回；通过 → 追加 BEGIN（失败即 016/`record_failed`、不执行）→ 调 handler → RESULT 追加成功才写内存并返回；RESULT 追加失败 → 内存标记未结，返回 016/`unknown_outcome`（不把 handler 结果当成功）。bus 级拒绝（013/014/015/002）写 RESULT-only 记录。
3. **handler 与审计**：handler 返回非 null、`commandId==command.id()`、`data!=null`；`accepted=false` 时 `code`/`messageKey` 非空；违反、抛 `Throwable` 或返回 null 均转 `RTS-CMD-001`（`accepted=false`、`rts.core.command.failed`），已发生副作用不回滚、不重试，同 id 重复返回该失败结果；`accepted=false` 必须无任务/世界/预留副作用。每次 `execute`（含 replay/拒绝/未结）恰发 1 条 `DiagnosticEvent`：`moduleId`=owner（未知 `core`）、`operationId=id.canonical()`、`sessionId`=注入值、`atMs=clock.millis()`、`seq=0`（P010 分配）、`reasonCode`=accepted 时 `RTS-CMD-003` 否则 result.code；`severity`=accepted INFO、013/014/015/002 WARN、016/001 ERROR；`fields` 白名单 `command.name/id/origin/actor/actorType/argsDigest/replay/accepted/code/revision/attributeKeys`，不含 args 值、token、聊天、地址、坐标；`sink.emit` 异常被吞、不影响结果、不补发。
4. **内置命令**：`rts2.status` 只读、args 必须为空（否则 013）；`StatusSource` 缺失/抛异常 → `RTS-CMD-002`/`RTS-CMD-001`；成功返回 `accepted=true,code="",messageKey=rts.core.command.status.ok,revision=0`，`data` 含 `version`、`modules`（id 升序 `id@version=state[(reason)]`，`;` 连接）、`player.owner`/`player.reason`（`PlayerControl` 存在时）。`rts2.stop` args 必须为空；`PlayerControl` 存在则 `requestEmergencyStop(ticker.tick())` 并返回 accepted=true、`rts.core.command.stop.accepted`、`data{player.owner}`；缺失返回 `RTS-CMD-002`、`rts.core.command.stop.unavailable`。accepted 只表示“请求已记录”，不声称已停或已完成世界动作。
5. **回放/阻塞/持久失败/线程**：构造时回放；忽略非 command 行；command 行坏 JSON/字段/未知 phase、`accepted=true` 的 RESULT 无 BEGIN、重复冲突 → 阻塞：构造不抛、`lookup` 空、`execute` 一律 016/`record_unreadable`、记 1 条 ERROR、不截断/不覆盖。正常回放：BEGIN+RESULT 已结；仅 BEGIN 未结（`lookup` 返回合成 016 结果，重投不执行）；RESULT-only 为 bus 拒绝结果。`CommandRecords` 用 Gson 2.2.4 兼容 API（`new JsonParser().parse(String)`、`JsonObject` 读写），禁用 `parseString`/`parseReader`/`asMap`/`toJsonTree`。全部方法主线程串行、无锁、无后台线程；handler 可经 `RtsServices` 的 API 状态服务读写，但不得重入 `execute`。
6. **Forge 桥（仅 main）**：`Rts2CommandBridge.register(CommandBus, CommandRegistry, CommandFeedback, Supplier<CommandId>, DiagnosticSink)` 仅客户端调用一次（`FMLCommonHandler` 客户端判定；重复注册忽略），经 `ClientCommandHandler.instance.registerCommand(new Rts2Command(...))` 注册 `/rts2`，不注册服务端命令/网络。`Rts2Command` 实现 1.7.10 `ICommand`：`getCommandName()="rts2"`、无别名、usage 字面 `/rts2 <command> [key=value ...]`、`canCommandSenderUseCommand=true`（授权由总线判定）。`processCommand`：无客户端玩家 → 反馈 `rts.core.command.not_ready` 并返回；`Rts2CommandParser.parse(args)` 为空 → 反馈 usage、不调总线；否则 actor=玩家 UUID 文本、`origin=CHAT`、新 `CommandId`（注入 supplier，缺省 `UUID.randomUUID()`），调 `bus.execute`；反馈 `messageKey`（空用 `rts.core.command.ok`）+ `data + ("code"→code)`；捕 `Throwable` → 反馈 `rts.core.command.internal_error` + `RTS-CMD-001` 诊断（仅异常类名）。`Rts2CommandParser`：`args[0]` `[a-z][a-z0-9-]{0,31}` 子命令 → `name="rts2."+sub`；其余 `key=value`（key `[a-zA-Z0-9_.-]{1,32}`、value 非空 ≤256、无控制字符、重复 key 拒绝、≤16 个）；非法/空返回 `Optional.empty()`。

## 6. 边界条件表（8 条，每行至少 1 个纯测试；桥的 MC 行为另记实机/runClient）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 同 `CommandId` 同 name/args 连续两次，含重建总线回放后 | handler 只执行 1 次；第二次返回首个结果且 `replay=true`；回放后同结果 | `CommandIdempotencyTest`、`CommandRecoveryTest` |
| 2 | 同 id 不同 args/name；同 id 跨 actor/origin；未知命令/非法名/非法 args；默认策略下 `AI_HTTP`/`MODULE` | 分别为 014、015、013、015；handler 均未调用；拒绝结果被记录且重投同 id 同码；无副作用、不泄旧结果 | `CommandIdempotencyTest`、`CommandBusRegistrationTest` |
| 3 | 重复/非法命令名/空 owner 注册；空 handler；`setAuthorizer` 二次调用；非主线程调用；handler 内重入 `execute` | 注册拒绝、记 `RTS-MOD-010`、先到者不变、不抛穿；二次设 authorizer 抛 `IllegalStateException`；非主线程抛 `RTS-RUN-001` 无写入；重入抛 `IllegalStateException` 不写 BEGIN | `CommandBusRegistrationTest` |
| 4 | handler 抛异常、返回 null、返回错 id、`accepted=false` 却空 code/messageKey | `RTS-CMD-001`、`accepted=false`；同 id 重投返回同一失败结果且不再执行；审计 ERROR；已发生副作用不自动回滚 | `CommandAuditTest`、`CommandIdempotencyTest` |
| 5 | BEGIN 或 RESULT 追加失败（注入 `CommandLog` 故障） | BEGIN 失败：不执行、016/`record_failed`，同 id 可再试；RESULT 失败：已执行但不缓存 handler 结果、016/`unknown_outcome`，重投 016 且不重放 | `CommandRecoveryTest` |
| 6 | 回放仅 BEGIN；坏 JSON/未知 phase；accepted=true 的 RESULT 无 BEGIN；恢复后同 id 再投 | 仅 BEGIN：`lookup` 返回合成 016 结果、重投不执行；坏记录/冲突：阻塞、全部 016/`record_unreadable`、不截断不改写、1 条 ERROR；重建后同 id 复用首个结果 | `CommandRecoveryTest` |
| 7 | accepted、被拒、冲突、未授权、持久化失败各一次；`DiagnosticSink.emit` 抛异常 | 每次 `execute` 恰 1 条事件；reasonCode/severity/字段白名单符合 §5.3；无 args 值/token/地址；sink 异常不影响返回 | `CommandAuditTest` |
| 8 | `/rts2 status`、`/rts2 stop`、未知子命令、`k=v`、非法 token/重复 key/超 16 项/空；`PlayerControl` 缺失/存在；无 `StatusSource` | 合法解析为 `rts2.<sub>`+args；`status` 返回版本与模块列表、无供给器 002；未知经总线 013；非法/空走 usage 不发命令；`stop` 缺失 002/`stop.unavailable`、不声称成功；存在则调 `requestEmergencyStop(tick)`、accepted=true、data 含 `player.owner` | `Rts2CommandParserTest`、`CommandIdempotencyTest` |

## 7. 施工步骤

1. 拉分支 `pkg/P015-command-bus`；核对 C01 §2/§5、C07 U2/U7、P002/P007/P009 已落盘签名与 `forge/command/**` 未被 P014 占用；否则停报。
2. 写 `core.command`：接口/端口/记录编解码（`CommandBus`、`CommandHandler`、`CommandRegistry`/`Impl`、`CommandAuthorizer`/`Local`、`CommandLog`/`JournalCommandLog`、`CommandCodes`、`CommandRecords`、`CommandAudit`、`StatusSource`、`Rts2CommandParser`/`Rts2Request`）；写 `CommandBusImpl`（校验→记录→授权→BEGIN→handler→RESULT→审计→回放/阻塞、`execute(command, attributes)` 重载、启动期 `register`/`setAuthorizer` 守卫）与 `BuiltinRts2Commands`；写 5 个纯测试类与 testkit，覆盖 §6 8 行及“重登回放”路径（`InMemoryCommandLog` 注入追加失败、`FixedClock`、`FixedIds`、记录型 sink、自写主线程 fake；不依赖墙钟/真实磁盘/真实玩家）。
3. 写 main 桥 `Rts2Command`/`Rts2CommandBridge` 与 `core.command.lang`（`rts.core.command.{usage,ok,failed,unknown,invalid_args,denied,conflict,record_failed,record_unreadable,unknown_outcome,not_ready,status.ok,stop.accepted,stop.unavailable,internal_error}`）；运行 §8；P014 联调 `/rts2 status`、`/rts2 stop`（runClient/GTNH 实例，按 `04` K10 记录；未做写“未实机”）；提交 PR。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；不打包、不递增 `VERSION`。

```powershell
.\gradlew.bat compileRtsApiJava compileRtsCoreJava compileJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.command.*" --console=plain
.\gradlew.bat rtsPureTest --console=plain
```

- 期望：前三条 `BUILD SUCCESSFUL`，command 包 5 个测试类全通过、0 failed。另查：`Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\command -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.forge|JsonParser\.parseString|parseReader"` 无匹配（自身 `com.gtnhrts.rts.` 除外）。实机/runClient：`/rts2 status` 显示核心版本与模块状态；`/rts2 stop` 在 P019 合入后触发急停；未做写“未实机”，纯测试不得冒充。

## 9. GitHub 交付

- 分支 `pkg/P015-command-bus`（从含 P001–P014 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-command): add idempotent command bus, audit and /rts2 bridge`、`test(r2-command): cover idempotency, recovery, audit and parsing`；不合并、不 force push。PR 标题 `[P015] 命令总线、请求幂等与审计`；标签 `r2` `wave-0` `priority-p0` `module-core`；里程碑 `R2 W0`；正文按 `04` §5.2 写写集、记录/幂等/回放/阻塞规则、错误码映射、审计字段白名单、P014 联调与实机/未实机、纯测试输出、偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不改 `api.core`/`api.ui`/C01/C07；不实现任务/控制/预留/权限策略/审批/UI 适配；不注册服务端命令/网络/团队；不直接改世界/库存/任务/预留；不把 args、token、confirmToken、聊天、地址、坐标写日志或审计；不用 Gson 新 API；不在 `rtsCore` 引 MC/Forge/旧代码；不建线程/可变全局静态；不写占位选择、不写工期；实机未做不得写成已做。
- 契约冲突/缺口报告：① C07 U2 写“`CommandBus.submit`（P015）”且传 `UiCommand`，C01 冻结 `execute`/`lookup`；本包按 C01，`UiCommand`→`RtsCommand` 适配归 P104/P107，未新增 `submit`；② C01 `CommandContext.attributes` 无输入入口，按 C01 §8 增 `execute(command, attributes)` 辅助重载承接 P104/P130 的确认/审批/试运行属性；③ C09 kind 无 `commands`，本包用 C09 §7 的 `journal/intent`（P009 `Journal`）存 `record=command` 行，不新增 kind；P020/P022 归档截断若会删本包记录须先按 C09 §7 保留未结记录并通知，否则 `CONFLICT(P015, P020)`；④ 同 id 跨 actor/origin 拒绝与 RESULT 追加失败返回未结属安全收紧，不改既有已写语义。回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过/失败数；实机状态；未解决（命令日志保留/归档需 C09 修订、`/rts2 stop` 依赖 P019、UI 适配依赖 P104）；给后继：`CommandBus.execute/lookup`、`CommandRegistry.register`、`CommandAuthorizer`、`Rts2CommandBridge.register`、`RTS-CMD-001..003`。
