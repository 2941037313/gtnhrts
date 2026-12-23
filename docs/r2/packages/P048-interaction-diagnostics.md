# P048 · 交互失败原因、窗口证据与诊断

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P048 · 交互失败原因、窗口证据与诊断（`RTS-INT-*` 归因、窗口身份证据、事件与视图） |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC-visible；本包逻辑零 MC/Forge/旧代码，测试在 `r2Test`，不启动客户端） |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W2 / W2-K / 48（与 P047 并行，写集不交） |
| 前置 / 后继 | P010、P029、P033、P041；后继 P049、P074、P103、P109/P115（只读 `DiagnosticView`） |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/diag/**`、`src/test/java/com/gtnhrts/rts/automation/interact/diag/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.interact.diag.lang`；修改：无 |
| 完成后状态 | C03 §7 的 18 个失败码可由窗口/点击/关闭/同步/控制事实唯一归因；窗口证据可核对六元组/同步/游标；事件与视图字段白名单、坐标仅敏感字段；同键重复记录不重复 emit；P041/P042/P043/P046/P049 共用同一入口 |
| 引用不重定义 | C03 `api.interact.*`/`api.nav.*` 与错误码；C07 `DiagnosticView/DiagnosticField/DiagnosticEvent/Severity`；不新增错误码/API/命令/动作 |

## 1. 四层边界
- **做什么**：把一次交互失败（目标/路径/开窗/点击/关闭/游标/让出/快照/重放）折算为唯一 `RTS-INT-xxx` 主因；按期望与实测构造窗口证据（身份六元组、`fullySynced`、游标、会话状态）；产出不可变诊断条目/报告、`DiagnosticView` 与事件草稿；实例内去重并限制证据长度。
- **不做什么**：不打开/关闭窗口、不点击、不 `abortPending`、不改会话/控制/任务/预留账本；不读世界/背包/容器；不做目标解析、可达性、路径、重试或恢复（P040/P041/P045/P049）；不脱敏/落盘/轮转/导出（P010）；不新增 `DiagnosticAction`（`actions=[]`，恢复动作由 P041/P049/P023 生成）；不写团队/服务端。
- **以什么形式 / 做到什么程度**：`com.gtnhrts.rts.automation.interact.diag` 下不可变 record/枚举 + 无状态工厂/证据构造器 + 仅持实例级有界去重表的 `InteractionDiagRecorder`；不读墙钟、不建线程、无静态可变状态。4 个 `r2Test` 类覆盖 §6；真实窗口/点击失败仍须 P041/P147 实机复验，本包**未实机**。

## 2. 上下文（只读）
- 契约：`C03 §3/§4/§7/§9`（收据、会话状态、让出、18 个 `RTS-INT-*`）、`C07 §2–§4/§6`（诊断类型、M6 脱敏/白名单）、`C01 §3`（控制/让出）、`C02 §4`（未确认/未知不是成功）；`02 §7/§10/§14`、`04 §3.2/§4`、`09` ADR-07/12/17、`index/packages.csv` P048 行。
- 上游：**P010** 事件入口（`seq/atMs`/脱敏/轮转/导出，FQCN 以 P010 包说明为准）；**P029** `Observation`/新鲜度；**P033/P041** `InteractionSession/WindowSnapshot/ClickReceipt/CloseReceipt` 与失败码；P023 只读本包视图。下游 **P049** 复用 `WindowEvidenceBuilder`/`InteractionDiagRecorder`；P074/P103/P109/P115 只消费 `DiagnosticView`。不读旧 `Rts*`/旧交互/旧诊断/旧会话源码，不以旧异常文本作诊断。

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/diag/
  InteractionDiagCodes.java InteractionDiagPhase.java InteractionDiagPolicy.java InteractionDiagEvent.java
  IdentityCheck.java WindowEvidence.java InteractionDiagFacts.java InteractionDiagEntry.java InteractionDiagReport.java
  InteractionDiagEmitter.java WindowEvidenceBuilder.java InteractionDiagFactory.java InteractionDiagRecorder.java package-info.java
src/test/java/com/gtnhrts/rts/automation/interact/diag/
  WindowEvidenceBuilderTest.java InteractionDiagFactoryTest.java InteractionDiagRecorderTest.java InteractionDiagBoundaryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.interact.diag.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.interact.diag.lang
```
- 语言片段只含 `rts.automation.interact.diag.*` 键，双语言同键、UTF-8 无 BOM；不改其它 `rtslang/*.lang`/旧语言/配置/文档；禁止改 `build.gradle.kts`/P007/P010/P029/P033/P041/`api.*`/旧源码/CI，禁止 MC/Forge/旧 `com.gtnhrts.*` import、新增错误码/命令/动作。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.automation.interact.diag`）
引用不重定义：`api.interact.InteractionTarget/WindowIdentity/WindowSnapshot/ClickReceipt/ClickStatus/CloseReceipt/CloseStatus/CursorView/SessionState`、`api.nav.ControlOwner`、`api.world.Observation`；`api.diag.DiagnosticView/DiagnosticField/Severity/DiagnosticEvent`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `InteractionDiagCodes` / `InteractionDiagPhase` / `IdentityCheck` | 18 个 `RTS-INT-001..018` 常量（逐字取 C03 §7）；阶段 `TARGET, PATH, OPEN, CLICK, CLOSE, CURSOR, YIELD, SNAPSHOT, REPLAY`；核对项 `WINDOW_ID, TARGET, CONTAINER_TYPE, OPEN_SEQ, SLOT_COUNT, LAYOUT_DIGEST` | 码只做白名单/严重度/消息键映射；阶段仅用于消息；核对项固定顺序 |
| `WindowEvidence` record | `sessionId, target, expected, actual, state, fullySynced, cursor, observedSlotCount, observation`；`mismatches()`、`confirmed()`、`cursorPresent()` | 失败时刻窗口证据；不持 `WindowSnapshot`/`Container`、不复制槽位列表 |
| `InteractionDiagFacts` record | `sessionId, operationId, phase, reasonCode, window, click, close, observation, controlOwner, observedAtTick, extra`；`sessionId`/`phase` 非空、`observedAtTick>=0` | 同 tick 只读事实包；由 P041/P042/P043/P046/P049 装配 |
| `InteractionDiagEntry` / `InteractionDiagReport` / `InteractionDiagEvent` | 条目：`reasonCode, phase, severity, titleKey, fields, sensitiveHidden, observedAtTick`；报告：`reportId, sessionId, operationId, entry, window, view, event`；事件：`sessionId, operationId, reasonCode, severity, fields, observedAtTick`（**无 `seq/atMs`**） | `reportId="interact:"+sessionId+":"+reasonCode+":"+observedAtTick`；`view.exportRef=null`、`taskId=null`、`actions=[]`；事件由 P010 入口补 `seq/atMs`、`moduleId="automation"` 并 emit |
| `InteractionDiagEmitter` / `InteractionDiagPolicy` | `void emit(InteractionDiagEvent)`；策略 `maxRememberedEntries, maxFields, maxValueChars, includeTargetPosition`，`standard()=64/20/64/true` | 单测用内存捕获器；前三项 `>0`，非法 `IllegalArgumentException` |
| `WindowEvidenceBuilder` | `build(sessionId, target, expected, WindowSnapshot, state, cursor, observation, observedAtTick)`、`buildExpected(...)` | 纯构造；`actual=snapshot.identity()`、槽位数取 `snapshot.slots().size()`；`snapshot==null` 时 `actual=null` |
| `InteractionDiagFactory` / `InteractionDiagRecorder` | `classify(facts)`、`report(facts, policy)`；Recorder 构造 `(emitter, policy)`、`record(facts)`、`pendingSize()`/`clear()`（仅测试/停机） | Factory 无状态/确定性，无法唯一归类抛 `IllegalArgumentException` 不猜码；Recorder `@MainThread`，同键去重、不持久化 |

## 5. 实现规格
- **归因（先命中先返回；显式 `reasonCode` 必须与事实一致，否则 `IllegalArgumentException`）**：① 观测不可用/不一致（`observation==null`、`Confidence∈{UNKNOWN,ESTIMATED}`、`observedAtTick` 与窗口/收据观测不一致）→`007 SNAPSHOT_STALE`；② 窗口未确认（`actual==null`、`windowId==0`、`state∈{OPENING,FAILED,CLOSED}` 或 `fullySynced=false`）→`004`；③ 会话 `FAILED` 且实际窗口缺失/被替换 →`006`；④ 任一 `IdentityCheck` 不符 →`005`；⑤ 点击回执：`REJECTED→008`、`TIMEOUT|UNKNOWN→009`、`PARTIAL→015`、`NOT_SENT` 且控制非 `AUTO`→`011`、否则→`017`；`ACCEPTED` 不是失败，不产出诊断；⑥ 关闭回执 `CURSOR_PENDING` 或游标仍有余量→`010`；⑦ 控制非 `AUTO` 或 `session==YIELDED`→`011`；⑧ `REPLAY_FORBIDDEN/INPUT_OWNERSHIP_CONFLICT/UNSUPPORTED/CANCELLED` 由调用方显式给出；无规则命中→`IllegalArgumentException`，不写事件、不缓存。
- **目标/路径类**（`001/002/003/012/013/014/016`）：由 P040/P039/P044/P045/P046 在解析/寻路/输入/动作失败时显式给出码与证据；P048 只校验证据与白名单，不重算可达性/路径；缺显式码且无法派生→非法调用。
- **严重度与视图**：`INFO`=`015,017`；`ERROR`=`006,014,018`；其余 `WARN`。`titleKey="rts.automation.interact.diag.reason.<小写码名>"`、字段标签 `field.<key>`。视图字段固定顺序、最多 `maxFields`、值截断到 `maxValueChars` 不抛异常：`phase`、`window.confirmed/id/expectedId/openSeq/slotCount/layoutDigest/synced/mismatch`（`mismatch` 逗号连接或 `none`）、`click.status/accepted`、`cursor.present/count`、`control.owner`、`snapshot.confidence/tick`；`target.pos` 仅当 `includeTargetPosition=true` 且 `target!=null` 时加入并标 `sensitive=true`；`target.type` 仅 `expectedType`、非敏感。`sensitiveHidden`=任一字段 sensitive；`DiagnosticView.id="interactdiag:"+reportId`。
- **事件字段白名单**：`phase`、`window.confirmed/id/expectedId/openSeq/slotCount/synced/mismatch`、`click.status/accepted`、`cursor.present/count`、`control.owner`、`snapshot.confidence`（最多 14 键）；**不放** `target.pos`、`target.type`、物品 token、容器槽位、异常文本、坐标、维度、玩家名。`extra` 只接受白名单键 `stage/code/attempt`（值 `<=maxValueChars`、不含换行/逗号），其它键→`IllegalArgumentException`；`event.operationId` 空时用 `""`。
- **幂等/去重与错误**：键=`(sessionId, operationId, reasonCode, observedAtTick)`；同键重复 `record` 返回首次报告且不再 emit；新 tick/新码为新记录；去重表容量 `maxRememberedEntries`，超出按插入序淘汰最旧（`LinkedHashMap`）；不持久化/不跨实例。`emit` 抛异常由调用方隔离并交 P010，已缓存报告保留、同键不重发。事实非法（空 `sessionId`、`phase` 空、码未知、显式码与回执/窗口矛盾、`extra` 越界、`observedAtTick<0`）→`IllegalArgumentException`，无副作用；不吞异常、不把异常文本给 UI。
- **状态/输入输出/线程与依赖缺口**：本包无跨调用状态机（会话状态只读，Recorder 仅持去重表）；输入 `InteractionDiagFacts`→输出 `InteractionDiagEntry/Report`、`DiagnosticView`、Event 草稿；Builder/Factory/Recorder 均 `@MainThread`，无阻塞/IO/网络/线程/定时器；`record` 调用量由调用方限流；`seq/atMs` 与脱敏在 P010 完成。P010 无可用事件入口、P041 不提供 C03 收据/会话事实、P033/P029 类型变更 → 按 `04 §5.4` 报 `BLOCKED/NEED_SHARED_CHANGE`，不改契约、不另造窗口/收据协议。

## 6. 边界条件表（12 条；每条至少 1 个 `r2Test`）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 实测窗口坐标/类型/窗口号/openSeq/槽位数/layoutDigest 任一不符 | 归因 `005`，`mismatches` 按枚举顺序；不改窗口/不点击 | `WindowEvidenceBuilderTest`、`InteractionDiagFactoryTest` |
| 2 | `windowId==0`、`OPENING`、`fullySynced=false` 或 `snapshot==null` | 归因 `004` 而非 `005`；`window.confirmed=false`；无世界动作 | `WindowEvidenceBuilderTest`、`InteractionDiagFactoryTest` |
| 3 | 会话 `FAILED`、实际窗口缺失，同时点击回执 `TIMEOUT` | 归因 `006`；证据保留 `click.status`；不把超时当成功 | `InteractionDiagFactoryTest` |
| 4 | 仅 `ClickReceipt(ACCEPTED)`，无其它失败事实且未给码 | `IllegalArgumentException`，不产报告/不 emit；`ACCEPTED` 不当失败 | `InteractionDiagFactoryTest`、`InteractionDiagBoundaryTest` |
| 5 | 点击回执 `REJECTED` / `TIMEOUT\|UNKNOWN` / `PARTIAL` | 分别 `008` / `009` / `015`；`acceptedCount` 不进事件；`actions=[]`；不生成重试动作 | `InteractionDiagFactoryTest` |
| 6 | 关闭回执 `CURSOR_PENDING`、`cursor.count>0` | `010`；事件只记 `cursor.present/count`，不放 item token；不丢地/不关窗 | `InteractionDiagFactoryTest`、`InteractionDiagBoundaryTest` |
| 7 | 会话 `YIELDED` 或 `ControlOwner≠AUTO` | `011`；不调用 `abortPending`/不关玩家窗口；只记录 | `InteractionDiagBoundaryTest` |
| 8 | 观测 `UNKNOWN/ESTIMATED` 或 `observedAtTick` 与收据/窗口观测不一致 | `007`；不归因为 `005`；事件不写坐标 | `InteractionDiagFactoryTest` |
| 9 | `includeTargetPosition=true` 且目标存在 | 视图含 `target.pos` 且 `sensitive=true`、`sensitiveHidden=true`；`event.fields` 无 `target.pos`；`exportRef=null` | `InteractionDiagBoundaryTest` |
| 10 | 同 `(sessionId, operationId, reasonCode, observedAtTick)` 重复 `record` | 返回同一报告、只 emit 一次；不同 tick 为新报告并 emit；超容量淘汰最旧 | `InteractionDiagRecorderTest` |
| 11 | 非法事实：空 `sessionId`、未知码、`REJECTED` 却给 `009`、`extra` 含 `token` | `IllegalArgumentException`；无 emit、去重表不变；异常文本不进视图 | `InteractionDiagRecorderTest`、`InteractionDiagBoundaryTest` |
| 12 | `emit` 抛异常 / 64 条后继续记录 | 异常由调用方隔离，已缓存报告保留、同键不重发；容量 `<=maxRememberedEntries`；无静态/无持久化 | `InteractionDiagRecorderTest` |

## 7. 施工步骤
1. 读 C03/C07/C01 与 P010/P029/P033/P041 落盘说明，确认收据/会话/观测字段与 P010 事件入口；不符即停报 `BLOCKED`，不改契约。
2. 写 `InteractionDiagCodes`/`IdentityCheck`/`WindowEvidence`/`WindowEvidenceBuilder` 与测试（#1/#2/#6/#9），再写 `InteractionDiagFacts`/`InteractionDiagFactory`（#3–#5/#8）。
3. 写 `InteractionDiagEvent`/`Emitter`/`Report`/`DiagnosticView` 装配与 `Recorder`（#10–#12）；确认白名单不含坐标/物品 token；写双语言键（18 原因 + 字段标签）；P041/P049 接入自查后跑 §8 与 `r2Check`。
## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.interact.diag.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；4 个测试类全绿、0 failed；包内零 `net.minecraft.*`/`cpw.mods.*`/旧 `com.gtnhrts.*` import、零 `System.out`；语言键双语言配对。**实机：未做**（包内为只读证据/诊断；真实开窗/点击/游标/让出由 P041/P147 按 `04 K10` 验证）。

## 9. GitHub 交付
- 分支 `pkg/P048-interaction-diagnostics`（从含 P010/P029/P033/P041 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-interact): add interaction failure evidence and diagnostics`、`test(r2-interact): cover window evidence and diagnostic dedupe`；不 force push、不自行合并。
- PR 标题 `[P048] 交互失败原因、窗口证据与诊断`；标签 `r2` `wave-2` `priority-p1` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2`：18 码归因、六项窗口证据、事件白名单/脱敏边界、去重语义、测试输出、未实机、与 P041/P049/P010 接缝。

## 10. 红线与回执
- 红线：只写 §3；不改 C03/C07、P007/P010/P029/P033/P041、旧源码、构建/CI；不新增错误码/API/命令/动作；不点击/开窗/关窗/`abortPending`；不读世界/库存/任务/账本；不写文件/日志/导出；无静态可变状态/无后台线程；事件/视图不放坐标（敏感视图字段除外）、物品 token、容器槽位、异常文本、玩家名；不写团队/服务端。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；实机未做；偏离（无/列表）；未解决（P041/P049 实际传入事实覆盖点、P010 事件入口 FQCN、P074/P103 消费展示字段）；给后继：`WindowEvidenceBuilder.build`、`InteractionDiagFacts`、`InteractionDiagRecorder.record`、`InteractionDiagReport.view`、`InteractionDiagCodes` 18 码映射。
