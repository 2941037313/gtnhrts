# P020 · 指令执行、意图日志、收据与未确认隔离 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `eb71ee6`**（包分支 `aec502b`/`480c46b`/`6f7e99e`；2026-12-24 20:16 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 1m46s，**317 PASSED / 0 FAILED** = 纯测试314（既有P028后282 + P020新增32）+ r2Test3；79个纯测试XML套件 failures/errors/skipped全0，与桃酥定向32/32、分支全量268/0一致无回归；下方内部签名/重放类型/异常映射等 caveat 保留供P021/P022知悉，非阻断）
- 分支 / worktree：`pkg/P020-instruction-tx` @ `.agents/worktrees/P020-instruction-tx`（独立 worktree）
- 基线：`rewrite-v2` @ `037d4bb`（含 P001–P012、P019、P025、P026、P027、P105；依赖 P002/P009/P010/P019 均已合入）
- 执行者：桃酥（dsh-4）
- 提交：`aec502b feat(r2-action): add instruction executor, intent journal and receipts`（15 生产文件）、`480c46b test(r2-action): cover timeout, cancel, unknown isolation and reconcile`（4 测试类）；本交接/README 另为文档提交。
- 最后更新：2026-12-24 20:13（Asia/Hong_Kong）
- 实际写集：仅新增 `src/rtsCore/java/com/gtnhrts/rts/core/action/**` 15 文件与 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/action/**` 4 类；无既有文件/构建/API/资源/语言修改。

## 交付内容

- `core.action` 15 文件：`package-info`、`ActionCodes`、`IntentRecordKind`、`IntentRecord`、`IntentCodec`、`IntentLog`、`JournalIntentLog`、`IntentLogException`、`JournalPhase`、`ReplayedInstruction`、`IntentReplay`、`AbortCause`、`InFlightView`、`InstructionHandlerRegistry`、`InstructionExecutor`。
- **注册/日志**：handler 按非空 kind 唯一注册、首项保留；`IntentRecord` 为 formatVersion=1 的不可变记录，`args/policy` 仅 INTENT，evidence≤32/键≤64/值≤512、键值非空，INTENT/DISPATCH/RECEIPT/RESULT 形态校验；`IntentCodec` 手写 Gson 2.2.4 兼容树 API，固定字段白名单、Map 键按 `String.compareTo` 排序、严格类型/枚举/UUID/整数/Policy 校验，任何解码/形态错误→`IntentLogException(RTS-CORE-016)`；`JournalIntentLog(Journal,ScopeId)` 经 `appendIntent/replayIntents`，seq0 自动分配严格 +1，显式非 0 只接受紧邻 next，不改写旧行；Journal/解码异常包装 016（仅稳定字段与 cause 类型，不带原始异常文本/路径）。
- **重放**：`IntentReplay.of(records)` 校验 seq 从 1 连续、首个必须 INTENT、归属 taskId/taskRevision/handlerKind 一致、每指令唯一 INTENT、无交错/重复 DISPATCH/RECEIPT、INTENT→DISPATCH→（任意 RUN evidence RECEIPT）→RESULT；允许 `INTENT→RESULT CANCELLED`（cancelUnsent），允许 RESULT UNCERTAIN 后最多一次确认终态修正，非法→`IntentLogException(RTS-CORE-012)`。`instructions()` 按日志顺序、`unconfirmed()` 为 DISPATCHED/UNCERTAIN 的 `ReplayedInstruction` 子集并另提供 `unconfirmedIds()`、`records()` 只读。`ReplayedInstruction.receipts()` 类型为 `List<InstructionResult>`（RUN+evidence）。
- **执行器**：`InstructionExecutor(registry,log,RtsServices,DiagnosticSink)`；`precheck` 仅读返回 `""`/006/017/010（含日志内已出现 ID，重启用同 ID 拒绝）；`begin` 先落 INTENT 再加 used、追加 DISPATCH 后才 `handler.begin`，持久化失败不进入在途；`tick` 处理 RUN/PENDING_RESULT 两态；`requestCancel` 仅 RUN 生效且高优先级 cause 覆盖；`isBusy` 对 RUN/PENDING_RESULT 为真；`inFlight` 只读脱敏视图（resultPending 标记缓冲）。
- **超时/异常/收据**：deadline=`started + timeoutTicks`（饱和加法）；到达/超过时置 TIMEOUT，仍调用一次 handler.tick 作安全收尾：返回合法**确认终态**+证据→接受；否则强制 `UNCERTAIN(009)`，evidence 至少 `handlerKind/timeoutTicks/startedAtTick/observedAtTick`（如收尾异常另带 exceptionClass），之后不再调用 handler。begin/tick 抛 `RuntimeException`→捕获为 `UNCERTAIN(009)`，evidence 仅 `handlerKind/exceptionClass`（不含异常消息）；`Error` 不吞。RUN 结果带非空合法 evidence→追加 RECEIPT（仅确认事实）；终态确认必须 evidence 非空且≤32，FAILED/UNCERTAIN 必须匹配 `RTS-<AREA>-NNN` 且 messageKey `rts.*`、observedAtTick≥started。RESULT 追加失败→`PENDING_RESULT` 缓冲结果并抛 016，不释放/不交付，下 tick 只重试 RESULT 落盘一次成功才释放返回，期间不接受新指令。
- **隔离/恢复**：`tick` 收到 foreign InstructionId 的迟到结果→丢弃、保持 RUN、返回规范 RUN 视图并记 007 WARN 诊断；`begin` 返回 foreign id→落 UNCERTAIN(007)。`reconcile`/`cancelUnsent` 仅在 `!isBusy` 调用，且每次从日志重新读取最新相位（传旧 ReplayedInstruction 仍幂等）：TERMINAL 直返原结果；cancelUnsent 仅 UNSENT→追加 `RESULT CANCELLED`（evidence `{handlerKind,reason=intentOnly}`，不调任何 handler），已 UNCERTAIN/TERMINAL 返回既有结果不追加；reconcile 对 DISPATCHED/UNCERTAIN 才调用 `handler.reconcile` 只读核对，无 handler→UNCERTAIN 017；handler 异常/空/错 id/RUN/无证据/非法终态→UNCERTAIN 012；DISPATCHED 首见 UNCERTAIN 会追加 RESULT，已有 UNCERTAIN 完全相同不追加，不同 UNCERTAIN 或异常保留原日志并返回 synthesized 012；确认终态（COMPLETED/PARTIAL/FAILED/CANCELLED）带证据且 observed 不低于基线→追加 RESULT（对 UNCERTAIN 仅一次修正），之后重复调用直返终态。
- **诊断**：仅对结果不匹配(007)、handler 异常(009)、超时(009)、恢复失败(012)、无 handler(017) 发 `DiagnosticEvent`，moduleId=`core.action`、sessionId=`action`，字段键小写下划线（`message_key/handler_kind/exception_class/reason/expected_id/observed_id`），无原始异常消息/args/token；已按 P010 Redactor 键/值规则自检。未新增错误码，仅用 C01 006/007/009/010/012/016/017。

## 验证证据（无头，TEMP ASCII 镜像）

> 环境：`%TEMP%\gtnhrts-r2-p020`（`git archive` 生成干净基线 + 新增 src 覆盖；真实 ASCII `GRADLE_USER_HOME`；daemon JDK25，编译/测试工具链 Azul JDK17）。运行 `gradlew.bat ... --console=plain`；构建未改版本、未打包安装。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 核心编译 | `compileRtsCoreJava` | `> Task :compileRtsCoreJava`；BUILD SUCCESSFUL（首编 24s；测试重编随定向运行通过） |
| P020 定向合约测试 | `rtsPureTest --tests "com.gtnhrts.rts.test.core.action.*"` | **BUILD SUCCESSFUL in 22s；32/32 PASSED，0 failed/error/skipped**：`InstructionHandlerRegistryTest` 3、`InstructionIntentLogTest` 7、`InstructionLifecycleTest` 12、`InstructionReconcileTest` 10 |
| 整树门禁 | `r2Check` | **BUILD SUCCESSFUL in 2m 23s**；`rtsPureTest` **62 classes / 268 tests / 0 failures / 0 errors / 0 skipped**（基线 236 + P020 32）；`r2Test` **1/1**；compileApi/Core/other modules/compileJava/compileTestJava 通过 |
| 静态边界 | P020 §9 `Select-String` 等价扫描（区分大小写） | 生产 15 文件 0 命中（无 MC/Forge/LWJGL/旧 `com.gtnhrts.*`/Gson 新 parseString/parseReader）；import 仅 `java.util.*`、P002 `api.core.*`、P009 `api.data.ScopeId`/`core.store.Journal`、P010 `api.diag.*` 与 Gson 2.2.4 兼容树类型；无 System.out/线程/定时器/静态可变状态；新增 19 源码 UTF-8 无 BOM |
| 覆盖要点 | 32 用例覆盖 §7 边界 1–12 | 注册重复/空/未知 017；在途 006；INTENT/DISPATCH 任一步失败无副作用/仅 INTENT 可 cancelUnsent；begin/tick RuntimeException→009 sanitized；超时一次收尾+强制 009 或确认终态；协作取消 cause 优先级 PAUSE<PLAYER_YIELD<TASK_CANCEL<EMERGENCY_STOP<TIMEOUT；迟到/错 id 丢弃记 007 保持 RUN；PARTIAL 仅确认；PENDING_RESULT 缓冲重试保序；日志重放 012 非法序列/相位；cancelUnsent 不调 handler；DISPATCHED/UNCERTAIN reconcile 确认/仍未知/异常/缺 handler/幂等；复用 id 010；Context progress 单调/单槽类型/终态清理 |
| 实机 | — | **未实机**（纯核心指令生命周期，无 MC 运行面；真实开窗/点击/转移/预留收据归 P041–P049/P017，由后继实机与适配器验证） |

## 偏离、接口取舍与已知限制

1. 内部 helper/工厂签名自定：`IntentRecord.intent/dispatch/receipt/result/toInstruction/toInstructionResult`、`JournalIntentLog` 构造顺序 `(Journal, ScopeId)`、`IntentLogException(code,messageKey[,fields])`、`ActionCodes` 常量名（`IN_FLIGHT/RESULT_MISMATCH/UNCERTAIN/DUPLICATE_INSTRUCTION/RECONCILE_FAILED/INTENT_LOG/HANDLER_REGISTRATION`）。`IntentReplay.unconfirmed()` 返回 `List<ReplayedInstruction>`，另给 `unconfirmedIds()` 与 `instructions(JournalPhase)`；P022 应以 `instructions()` 全量分类并对 UNCERTAIN 记其 instruction id（不改 P020 API）。
2. `IntentCodec` 使用 Gson 旧 `JsonParser().parse(String)` 解析为树后逐字段类型校验；重复 JSON 顶层键会由旧 Gson 后者覆盖，不额外检测重复键（P020 §4 未要求 duplicates 拒绝，密钥/证据业务不在此解释）；编码永远输出固定单份字段。顶层/Policy 未知或缺失、非对象、非整数、超范围、错误 UUID/枚举、记录构造非法均 016，不含原始载荷。
3. `JournalIntentLog.append` 以当前 replay 最后 seq+1 分配，非零显式 seq 只接受下一连续号；RUN 证据 RECEIPT 追加失败会抛 016 且保持 RUN（不丢已确认证据：若持久层故障应由上层 fail-closed 重启后 reconcile；硬编码自动转 UNCERTAIN 需追加 RESULT，亦可能同故障）。正常终态 RESULT 失败缓冲重试路径已测。
4. 已 UNCERTAIN 再次 reconcile 仅完全相同结果幂等不追加；若 handler 异常或给出不同 UNCERTAIN/非终态，返回 synthesized `UNCERTAIN(RTS-CORE-012)` 且**不改写原日志**（保持原始未知证据）。DISPATCHED 首次无效/缺 handler 则落对应 synthesized UNCERTAIN RESULT。
5. `Context.state(Object)` 单槽：允许同类型替换、`null` 清空；设置不同类型抛 IAE；`state(Class)` 类型不符抛 ISE；终态释放清槽。`reportProgress` 仅检查 done 不回退（负值/超 total 由 P002 构造器拒绝）。超时强制 evidence 额外含 handlerKind，收尾异常时附带 exceptionClass，比最小三字段略多但均为非敏感稳定字段。
6. 未实现调度/准入（P021）、任务状态修订（P018/P021）、恢复报告（P022）、真实 handler/收据语义（P041–P049）、诊断落盘（P010 注入真实实现即可）。未做真实磁盘/crash 的 `JournalIntentLog`+FileJournal 集成测试（P009 的 Journal 接口/序列化已分别测试，P020 用内存 fake Journal/IntentLog）。

## 回执

```text
P020 完成回执（桃酥）
- 结论：DONE_WITH_CAVEAT（实现、32 定向测试、整树 r2Check 全绿；内部签名/错误映射/重放 types 取舍见上）
- 写集：15 个 core/action 生产源（aec502b）+ 4 个 rtsPureTest 测试类（480c46b）+ 进度交接文档；无越界
- 测试：compileRtsCoreJava BUILD SUCCESSFUL；rtsPureTest --tests core.action.* 32/32 PASSED；r2Check BUILD SUCCESSFUL（纯测 268/268 + r2Test 1/1；0 failed/error/skipped）
- 实机：未做（纯核心，无运行面）
- 偏离：见上 1–5（内部签名自定；重放/编码/异常边界按契约 fail-closed）
- 未解决：无契约阻塞；上述 caveat 供总控/P021/P022 知悉；远端推送由总控完成
- 给后继：P021 仅调 precheck/begin/tick/requestCancel/isBusy/inFlight，注册其 handler 到 InstructionHandlerRegistry；P022 调 replayJournal→instructions() 按 phase: UNSENT cancelUnsent，DISPATCHED/UNCERTAIN reconcile，TERMINAL skip；IntentLogException(016) fail-closed，(012) 记诊断；不得直接调 begin/tick；JournalIntentLog 注入 P009 Journal+ScopeId
```
