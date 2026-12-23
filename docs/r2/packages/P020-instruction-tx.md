# P020 · 指令执行、意图日志、收据与未确认隔离

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P020 · 指令执行、意图日志、收据与未确认隔离 |
| 模块 / 源集 | `core` · `rtsCore`（纯 Java；零 MC/Forge/LWJGL/旧 `com.gtnhrts.*`；显式字段编码用 Gson 2.2.4 兼容 API；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P0 / W1 / W1-D |
| 前置包 / 写集 | P002、P009、P010、P019；新增 `src/rtsCore/java/com/gtnhrts/rts/core/action/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/action/**`，不改既有文件 |
| 完成后状态 | 指令注册/意图→派发→收据→结果日志/超时与取消/UNCERTAIN 隔离/只读 reconcile 可纯测；供 P021 执行、P022 恢复；不写世界、不写账本、不迁任务 |
| 引用不重定义 | `api.core.*`（P002）、`api.diag.DiagnosticSink/DiagnosticEvent/Severity`（P007/P010）、`core.store.Journal`、`api.data.ScopeId`（P009）、`api.nav.PlayerControl`（P003，经 `RtsServices` 只读核对）、`RTS-CORE-*`（C01）；不另造收据/预留/任务类型 |

## 1. 四层边界
- **做什么**：`InstructionHandlerRegistry`（按 kind 唯一注册）；`InstructionExecutor` 执行单条指令完整生命周期：`precheck`→INTENT 落盘→DISPATCH 落盘→`handler.begin`→每 tick `handler.tick`→`RECEIPT`/`RESULT` 落盘→结果交付；超时/异常/取消→`UNCERTAIN`；`IntentLog`/`IntentReplay` 重建每条指令的日志相位；`cancelUnsent` 对未发送 INTENT 结案；`reconcile` 只读核对并把 `UNCERTAIN` 结为已确认终态或保持未知。
- **不做什么**：不选任务、不受理 `requestInstruction` 准入（P021 网关 + P018 `TaskContext`）；不读写预留账本/库存/世界/窗口（handler 经 API 端口执行，收据语义归 C02/C03）；不解释 `args`/`evidence` 业务含义；不迁移任务状态/修订（P018/P021）；不写恢复报告/不决定任务去向（P022）；不做诊断脱敏/落盘（P010）；不定义 `TransferReceipt`/`ClickReceipt`。
- **以什么形式**：`com.gtnhrts.rts.core.action` 纯 Java 类/接口/record/enum；`IntentLog` 为包内接口，生产 `JournalIntentLog` 包装 P009 `Journal`（`appendIntent/replayIntents`）；`IntentCodec` 手写逐字段 JSON（稳定字段名=record 组件名，键排序；禁用 `parseString/parseReader`、`toJsonTree` 新重载）；`IntentLogException` 带 `code/messageKey/fields`；无静态可变、无后台线程、无自建调度、无锁（主线程单写者）。
- **做到什么程度**：`compileRtsCoreJava` 通过；`InstructionHandlerRegistryTest`、`InstructionLifecycleTest`、`InstructionIntentLogTest`、`InstructionReconcileTest` 全绿；覆盖 C01 边界 #1–#5/#6 指令侧/#11/#14/#15 与 §3 指令迁移；**未实机**（无 MC 运行面；真实开窗/点击/转移收据由 P041–P049 提供证据）。

## 2. 上下文与接缝
- 只读：`02` §6/§14、`04` §3–§4、`05` §4/§5、`09` ADR-06/07/17、C01 全文、C02 §3–§4/§6、C03 §4/§6、C09 §7、P002/P004/P009/P010/P012；`index/packages.csv` P020 行；P009 的意图流语义（`appendIntent/replayIntents/truncateIntents`）；不读旧 `TaskManager`/`GuiClickDriver` 源码。
- 接缝：P021 网关只调 `precheck/begin/tick/requestCancel/isBusy/inFlight`，不直接调 handler；P022 恢复只调 `replayJournal/cancelUnsent/reconcile`，不得调 `begin/tick`；P018/P021 负责生成 `InstructionId`、任务修订与结果交付 `onInstructionResult`；handler（P041–P049）只经 API 端口执行、提供只读 `reconcile`、同 kind 唯一、不阻塞；`Journal` 负责追加+force 与尾行截断，不解释业务字段；`DiagnosticSink` 负责序号/脱敏/落盘。`RtsServices` 由装配层提供；若 `Journal` 无意物流或 `api.core` 签名缺失 → `BLOCKED(P020, P009/P002)`，不私改。

## 3. 精确写集
```text
src/rtsCore/java/com/gtnhrts/rts/core/action/
  package-info.java ActionCodes.java InstructionHandlerRegistry.java IntentRecordKind.java IntentRecord.java
  IntentCodec.java IntentLog.java JournalIntentLog.java IntentLogException.java JournalPhase.java
  ReplayedInstruction.java IntentReplay.java AbortCause.java InFlightView.java InstructionExecutor.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/action/
  InstructionHandlerRegistryTest.java InstructionLifecycleTest.java InstructionIntentLogTest.java InstructionReconcileTest.java
```
- 上列 15 个生产文件 + 4 个测试全部**新增**；禁止修改 `build.gradle.kts`、`rtsApi/**`、P001–P019/P021–P028 文件、`core.store`/`core.diag`、handler 实现、资源/语言、旧源码/旧测试、`VERSION`、CI、其它包说明。

## 4. 契约与类型
- 冻结引用：`Instruction`/`InstructionId`/`InstructionPolicy`/`InstructionHandler`/`InstructionContext`/`InstructionResult`/`InstructionStatus`/`InstructionProgress`/`TaskId`/`RtsServices`/`RecoveryReport`；`DiagnosticSink`/`DiagnosticEvent`/`Severity`；`Journal`；`ScopeId`；`RTS-CORE-001..017`（本包用 `006/007/009/010/012/016/017`，不新增码）。

| 本包类型（`core.action`） | 签名/语义 |
|---|---|
| `InstructionHandlerRegistry` | `register(InstructionHandler)`：kind 非空且唯一，空/重复抛 `IllegalArgumentException`（安装层记 `RTS-CORE-017` 并隔离），保留首个不覆盖；`Optional<InstructionHandler> find(String kind)`；`Set<String> kinds()`、`int size()`；线程：注册在启动期主线程，读可主线程 |
| `IntentRecordKind` | `INTENT, DISPATCH, RECEIPT, RESULT`；`INTENT` 存指令全量（args/policy/kind/taskRevision），`DISPATCH` 标记“begin 可能已发送”，`RECEIPT` 记已确认部分证据，`RESULT` 记终态/`UNCERTAIN`（可对 `UNCERTAIN` 追加一次修正终态） |
| `IntentRecord` | `record(formatVersion=1, seq, kind, instructionId, taskId, taskRevision, handlerKind, args/*仅 INTENT 非空*/, policy/*仅 INTENT 非空*/, status, code, messageKey, evidence, observedAtTick, recordedAtTick)`；不可变；`seq` 由日志分配（入参 0）且严格 +1；`args`/`evidence` 键值非空、evidence ≤32 项、键 ≤64、值 ≤512 |
| `IntentCodec` | `String encode(IntentRecord)`、`IntentRecord decode(String)`；`formatVersion=1` 白名单字段、未知/缺失/类型错/超界→`IntentLogException(RTS-CORE-016)`；字段名即 record 组件名；确定性输出（Map 按键排序）；不含实现类/MC 引用 |
| `IntentLog` / `JournalIntentLog` | `IntentRecord append(IntentRecord record)`：`seq==0` 时由实现分配并返回落盘记录；失败抛 `IntentLogException(016)`，不覆盖旧行；`List<IntentRecord> replay()`：只读返回全部记录（解码失败 016）；`JournalIntentLog(Journal, ScopeId)` 经 `appendIntent/replayIntents`；测试用内存 fake |
| `IntentLogException` | `extends RuntimeException`；`String code()`（`RTS-CORE-016` 持久化/编解码、`RTS-CORE-012` 日志逻辑不一致）、`messageKey()`、`Map<String,String> fields()`；不把异常文本当玩家文案 |
| `JournalPhase` / `ReplayedInstruction` / `IntentReplay` | `JournalPhase{UNSENT, DISPATCHED, UNCERTAIN, TERMINAL}`；`ReplayedInstruction(instruction, taskRevision, phase, lastResult/*可空*/, receipts)`；`IntentReplay.of(List<IntentRecord>)` 校验顺序/归属/唯一 INTENT 等，失败抛 `IntentLogException(012)`；`instructions()`、`unconfirmed()`、`records()`；只读 |
| `AbortCause` / `InFlightView` | `AbortCause{PAUSE, PLAYER_YIELD, TASK_CANCEL, EMERGENCY_STOP, TIMEOUT}`（优先级递增，TIMEOUT 最高；后到高优先级覆盖）；`InFlightView(id, taskId, taskRevision, handlerKind, startedAtTick, deadlineAtTick, cancelRequested, cancelCause/*可空*/, resultPending)` |
| `InstructionExecutor` | 构造 `(InstructionHandlerRegistry, IntentLog, RtsServices, DiagnosticSink)`；`String precheck(Instruction)`（空串=可受理；否则 `006/010/017`）；`InstructionResult begin(Instruction, long taskRevision, long tick)`；`InstructionResult tick(long tick)`；`void requestCancel(AbortCause)`；`boolean isBusy()`；`Optional<InFlightView> inFlight()`；`IntentReplay replayJournal()`；`InstructionResult reconcile(ReplayedInstruction, long tick)`；`InstructionResult cancelUnsent(ReplayedInstruction, long tick)`；`ActionCodes` 常量集；全部 `@MainThread` |

## 5. 实现规格
**指令状态/日志相位**：`INTENT`（落盘后）→ 追加 `DISPATCH` 后调用 `begin`；`begin`/`tick` 返回 `RUN` 为在途；终态 `COMPLETED | PARTIAL | FAILED | CANCELLED | UNCERTAIN` 追加 `RESULT` 并结束。`UNCERTAIN` 可经 `reconcile` 追加修正 `RESULT` 为确认终态；已确认终态不可改回/回退；`INTENT` 后无 `DISPATCH` 即崩溃点=未发送（恢复 CANCELLED）；有 `DISPATCH` 无 `RESULT`=已派发未知（只 reconcile）。在途内存态：`IDLE → RUN → PENDING_RESULT（终态确认但 RESULT 未落盘）→ IDLE`；`PENDING_RESULT` 期间 `isBusy()==true`、不接受新指令。

- **输入/输出**：`begin` 要求 `precheck=="";` 否则抛 `IllegalStateException`（无副作用）；`tick` 要求 `isBusy()`；`requestCancel` 仅在途有效；`reconcile`/`cancelUnsent` 仅在 `!isBusy()` 且恢复期调用。`InstructionContext` 由执行器创建：`instructionId()`、`taskId()`、`tick()`、`cancelRequested()`、`services()` 取注入的 `RtsServices`；`reportProgress` 校验 `done>=0`、`total<0` 或 `0<=done<=total`、`done` 不回退、仅本次指令；`state(Class)/state(Object)` 单槽、类型核对、不持久化、终态清除。
- **错误码**：`006` 在途/待落盘/同 tick 重复申请被拒；`007` 结果 `instructionId`/`taskId` 不匹配或重复/迟到（live tick 丢弃并记诊断、保持 RUN；`begin` 不匹配→UNCERTAIN `007`）；`009` 超时、handler 异常、窗口丢失无证据（handler 自报 `RTS-INT-*` 亦接受）→UNCERTAIN；`010` `InstructionId` 复用/重放（precheck 拒绝，不写 INTENT）；`012` reconcile 失败/无效结果/日志逻辑不一致（保持 UNCERTAIN）；`016` 意图/收据/结果追加、重放解码或日志 I/O 失败（不覆盖旧记录）；`017` kind 未注册或重复注册（precheck 拒绝；reconcile 无 handler→UNCERTAIN `017`）。
- **并发**：全部方法主线程、单写者、无锁无线程无定时器；`IntentLog.append` 同步追加+force，**先于**任何世界动作；不做异步持久化；`DiagnosticSink.emit` 只发事件不阻塞；`reconcile`/`cancelUnsent` 与 live 执行互斥（恢复期在调度启动前调用）。
- **幂等**：`precheck` 对已出现/已确认/未确认 id 一律 `010`；`begin` 同 id 永不再调 handler；`requestCancel` 重复调用只更新更高优先级 cause；`tick` 在 `PENDING_RESULT` 只重试 RESULT 落盘、不重调 handler；`cancelUnsent` 对已终态返回既有结果不追加；`reconcile` 对 `TERMINAL` 直接返回原结果、对已 `UNCERTAIN` 且结果完全相同的再次核对不追加重复记录；`RECEIPT` 只在 `RUN` 结果带非空 evidence 时追加。
- **恢复**：日志是唯一指令事实源；`replayJournal` 只读；`INTENT`-only → `cancelUnsent` 追加 `CANCELLED`（不调 handler）；`DISPATCHED`/`UNCERTAIN` → `reconcile` 只读，不调用 `begin/tick`、不点击/不重放；确认终态必须带证据并追加 `RESULT`；仍未知保持 `UNCERTAIN`；日志解码/逻辑错误 → `IntentLogException(016/012)` 交 P022 fail closed，不截断/不改写（尾行截断只由 P009 处理）；`RESULT` 落盘失败 → 缓冲于 in-flight、抛 016，下 tick 重试；落盘成功前不交付结果。

## 6. 算法预置（意图 / 收据 / 未知隔离）
1. **写入顺序（先日志后动作）**：`precheck` → 追加 `INTENT`（force）→ 追加 `DISPATCH`（force）→ 才调用 `handler.begin`；`begin` 内任何世界动作之前两者必须已落盘。崩溃点：`INTENT` 前=无记录无动作；`INTENT` 后 `DISPATCH` 前=未发送→恢复 CANCELLED；`DISPATCH` 后终态前=可能已发送→只 reconcile；`RESULT` 落盘后=已完成，恢复跳过；`UNCERTAIN` 可被 reconcile 修正一次。`begin` 中 handler 返回 `RUN` 后不得重复调用 `begin`。
2. **收据只记已确认事实**：`RUN` 且 evidence 非空 → 追加 `RECEIPT`（稳定键值：收据 id、读回槽位/窗口、确认量、两端变化等；≤32 项）；`COMPLETED/PARTIAL` 的已确认量只在确认后写入 `RESULT` evidence；未确认（`UNKNOWN`/超时/拒绝/游标阻塞）不得写成“已确认”；`PARTIAL` 只记已确认部分，不按整批完成、不重放未确认部分；`evidence` 不放密钥/token/地址/聊天/精确坐标/原始异常文本。
3. **超时**：`deadline = startedAtTick + timeoutTicks`；`tick - startedAtTick < timeoutTicks` 正常 `tick`；到达/超过时置 `cancelRequested=true`（cause=TIMEOUT），调用**一次** `handler.tick` 作安全收尾：返回带证据的确认终态→接受；否则强制 `UNCERTAIN(009)`，evidence 含 `timeoutTicks/startedAtTick/observedAtTick`；之后不再调用 handler。
4. **取消/让出**：`requestCancel(cause)` 只置标记；下一次 tick 起 `cancelRequested()==true`；handler 必须停止新世界动作并安全收尾（关窗、归还游标、清合成输入）；`CANCELLED` 仅当确认未产生世界动作；已发送步骤由 handler 读回确认；无法确认→`UNCERTAIN`；失败/取消不回滚已确认部分（C02）。`cancelOnYield=false` 时 P021 不调用 `requestCancel(PLAYER_YIELD)`，handler 只确认已发送步骤、不再发新动作。
5. **未知隔离**：`UNCERTAIN` 是终态但非确认：不计成功、不按完成推进、不置 `COMPLETED`；P021/P022 将 owning 非终态任务置 `NEEDS_ATTENTION`，不重放、不自动切下一项；`UNCERTAIN` 指令不重开、ID 不复用；只能 `reconcile`；迟到/重复/不匹配结果（id/task 不符或已终结后再来）一律丢弃并记 `007`。校验：`status!=INTENT`；`RUN` 的 `code==""`；终态 evidence 非空且 ≤32 项；`FAILED/UNCERTAIN` 必须带 `RTS-<AREA>-\d{3}` code 与 `rts.*` messageKey；`observedAtTick>=startedAtTick`；不合法按 §5 映射（live 009 / mismatch 007 / reconcile 012）。

## 7. 边界表（12 条，每条至少 1 个纯测试）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | `precheck` 未注册 kind；重复注册同 kind/空 kind | 未注册→`017`、不写 INTENT、无在途、无动作；重复/空→IAE（首 handler 保留、017 诊断由安装层记） | `InstructionHandlerRegistryTest` |
| 2 | 已有在途或 `PENDING_RESULT` 时 `precheck` 第二条（同/异任务） | `006`；不排队、不替换、不写日志；原指令继续 | `InstructionLifecycleTest` |
| 3 | `begin` 追加 INTENT 失败（Journal 抛异常/磁盘错） | `IntentLogException(016)`；不追加 DISPATCH、不调 `begin`、无在途、无世界动作 | `InstructionIntentLogTest` |
| 4 | INTENT 已落盘，DISPATCH 追加失败 | `016`；不调 `begin`；日志仅 INTENT→恢复按未发送 `CANCELLED`；不建在途 | `InstructionIntentLogTest`、`InstructionReconcileTest` |
| 5 | `handler.begin` 或 `handler.tick` 抛 `RuntimeException` | 异常被捕获→`UNCERTAIN(009)`，evidence 含 `handlerKind/exceptionClass`；不重试、不回滚已确认部分；`Error` 不吞 | `InstructionLifecycleTest` |
| 6 | 超时未终结；超时收尾返回 RUN 或无可信终态 | 收尾 tick 后强制 `UNCERTAIN(009)`；之后 `tick` 不再调 handler；若收尾返回带证据确认终态则接受 | `InstructionLifecycleTest` |
| 7 | 暂停/急停/取消/让出后 `requestCancel` | 下一 tick `cancelRequested=true`；handler 返回 `CANCELLED`（确认无动作）→接受；返回确认终态→接受；返回 RUN→继续等/超时→`UNCERTAIN` | `InstructionLifecycleTest` |
| 8 | 结果 id/task 不匹配或已终结后迟到；`begin` 返回错误 id | tick 中不匹配→丢弃、记 `007`、保持 RUN；`begin` 不匹配→`UNCERTAIN(007)`；迟到结果不得改状态 | `InstructionLifecycleTest` |
| 9 | 返回 `PARTIAL` 带已确认证据 | 只记已确认部分与 `RESULT PARTIAL`；不记整批完成、不重放未确认量；任务保持 RUNNING 由 driver 决定下一步 | `InstructionLifecycleTest` |
| 10 | 终态 `RESULT` 追加失败 | 缓冲 `PENDING_RESULT`、抛 `016`、不释放/不交付/不接受新指令；下 tick 重试成功后交付一次；期间崩溃→恢复只 reconcile | `InstructionLifecycleTest`、`InstructionReconcileTest` |
| 11 | 恢复：INTENT-only；DISPATCHED 无 RESULT | INTENT-only→`cancelUnsent` 追加 `CANCELLED`、不调 handler；DISPATCHED→`reconcile` 只读，确认终态带证据→RESULT；异常/非终态/无证据→`UNCERTAIN(012/009)`；不调 `begin/tick` | `InstructionReconcileTest` |
| 12 | 恢复：已有 `UNCERTAIN`；已有确认终态；复用 `InstructionId` | UNCERTAIN 可只读 reconcile 修正一次；确认终态→跳过不追加；复用 id→`precheck 010`、不写 INTENT、不重放 | `InstructionReconcileTest`、`InstructionIntentLogTest` |

## 8. 施工步骤
1. 读 C01/C02/C03 与 P002/P009/P010 落盘签名，确认 `Journal` 意图流与 `DiagnosticSink`；缺失即 `BLOCKED(P020, P009/P010/P002)`，不私改。
2. 先落 `InstructionHandlerRegistry`、`IntentRecord*`/`IntentCodec`/`IntentLog`/`JournalIntentLog`/`IntentReplay`（纯数据与日志）；再落 `InstructionExecutor` 的 `precheck→begin→tick→requestCancel`，最后落 `reconcile`/`cancelUnsent`；`ActionCodes` 只放 C01 已有码。
3. 写 4 个测试类（内存 `IntentLog`、记录型 `DiagnosticSink`、确定性 handler/fake 异常；`JournalIntentLog` 用内存 `Journal` 桩），按 §7 正反例覆盖；不依赖时钟/随机/真实磁盘/handler 实现。
4. 运行 §9 命令与静态检查，记录输出后提交 PR；不改本包外文件。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.action.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\action -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|JsonParser\.parseString|parseReader"
```
- 期望：前两条 `BUILD SUCCESSFUL`，4 个测试类全通过、0 failed；静态检查无匹配；全量 `rtsPureTest` 不被破坏。**实机：未做**（纯核心；真实开窗/点击/转移由 P041–P049 验证，无头测试不得标为实机）。

## 10. GitHub 交付
- 分支 `pkg/P020-instruction-tx`（从含 P002/P009/P010/P019 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-action): add instruction executor, intent journal and receipts`、`test(r2-action): cover timeout, cancel, unknown isolation and reconcile`；不合并、不 force push。
- PR 标题 `[P020] 指令执行、意图日志、收据与未确认隔离`；标签 `r2` `wave-1` `priority-p0` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、日志相位与崩溃点、错误码、P021/P022 接缝、命令输出、未实机、回执。

## 11. 红线与回执
- 红线：只写 §3；不改 `api.core`/`InstructionHandler`/`Journal`/handler 实现；不写世界/账本/预留/任务状态；不重放未确认、不把 `UNCERTAIN` 当成功、不把未确认点击记 LOADED；不改旧日志/截断（P009 负责）；不用 Gson 新 API、不引入依赖/MC/Forge/旧代码；不建线程/定时器/静态可变；不新增错误码；证据不含敏感数据；越界即停。
- 回执（`04` §5.4）：结论 `DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件（15 生产 + 4 测试）；命令与通过/失败数；实机未做；偏离/未解决；给后继：P021 只调 `precheck/begin/tick/requestCancel/isBusy/inFlight`，P022 只调 `replayJournal/cancelUnsent/reconcile`；handler 注册与只读 `reconcile` 由 P041–P049 实现。
