# P048 · 交互失败原因、窗口证据与诊断 — 交接

- 状态：**DONE_WITH_CAVEAT · 未实机 · 待豆沙预复核/山楂终审**
- 分支/worktree：`pkg/P048-interaction-diagnostics` @ `.agents/worktrees/P048-interaction-diagnostics`
- 基线：从总控指定 `rewrite-v2@d55de505`（代码 `9e4a5f17`，98包）新建；后 merge 最新主线 `rewrite-v2@920e2905`（P107 hotfix/P068 等）于 `e81282c5`，再 merge `rewrite-v2@6aeb379a`（P069 等）；最终 HEAD 见回执。
- 执行者：年糕（dsh-3）；2026-12-25 23:35 开工，23:56 完成；不自行 merge/push。

## 写集（严格 §3，新增 20 文件 + 本交接 = 21）

- `src/rtsAutomation/java/com/gtnhrts/rts/automation/interact/diag/` **14 生产文件**：`package-info, InteractionDiagCodes, InteractionDiagPhase, IdentityCheck, InteractionDiagPolicy, WindowEvidence, WindowEvidenceBuilder, InteractionDiagFacts, InteractionDiagEntry, InteractionDiagReport, InteractionDiagEvent, InteractionDiagEmitter, InteractionDiagFactory, InteractionDiagRecorder`。
- `src/test/java/com/gtnhrts/rts/automation/interact/diag/` **4 测试类 18 @Test**：`WindowEvidenceBuilderTest` 4、`InteractionDiagFactoryTest` 7、`InteractionDiagRecorderTest` 3、`InteractionDiagBoundaryTest` 4。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.interact.diag.lang` **2 文件**，各 **39 同键** = 18 原因键 `rts.automation.interact.diag.reason.<snake>` + 21 字段标签 `rts.automation.interact.diag.field.<key>`（phase/window.confirmed/id/expectedId/openSeq/slotCount/layoutDigest/synced/mismatch/click.status/accepted/cursor.present/count/control.owner/snapshot.confidence/tick/target.pos/type/stage/code/attempt）；UTF-8 无 BOM；未改其它 rtslang/旧语言/配置。
- 本交接：`docs/r2/progress/P048-interaction-diagnostics.md`。
- **未修改** API/C03/C07/P007/P010/P029/P033/P041/P042/P043/P046/build/CI/旧源码/他包；无 MC/Forge/旧 `com.gtnhrts.*` /业务/世界/背包/容器/文件/日志/网络/线程/墙钟/静态可变/新错误码/新命令/新动作/新 `DiagnosticAction`。只引用实际 `api.interact.*`、`api.nav.ControlOwner`、`api.world.*`、`api.diag.*`。

## 实现摘要

- **`InteractionDiagCodes`**：逐字 C03 §7 **18 码** `RTS-INT-001..018`：001 TARGET_NOT_FOUND、002 TARGET_UNREACHABLE、003 AIM_BLOCKED、004 WINDOW_NOT_CONFIRMED、005 WRONG_WINDOW、006 WINDOW_LOST、007 SNAPSHOT_STALE、008 CLICK_REJECTED、009 CLICK_TIMEOUT_UNKNOWN、010 CURSOR_BLOCKED、011 YIELDED、012 NO_PATH、013 STUCK、014 INPUT_OWNERSHIP_CONFLICT、015 PARTIAL、016 UNSUPPORTED、017 CANCELLED、018 REPLAY_FORBIDDEN；`all/isKnown/name/titleKey/severity/explicitOnly`；严重度 INFO={015,017}、ERROR={006,014,018}、其余 WARN；`titleKey=rts.automation.interact.diag.reason.<snake_lowercase_name>`；无码外猜码。
- **`InteractionDiagPhase`** 9 阶段 TARGET/PATH/OPEN/CLICK/CLOSE/CURSOR/YIELD/SNAPSHOT/REPLAY；**`IdentityCheck`** 固定序 WINDOW_ID,TARGET,CONTAINER_TYPE,OPEN_SEQ,SLOT_COUNT,LAYOUT_DIGEST；**`InteractionDiagPolicy`** `(maxRememberedEntries,maxFields,maxValueChars,includeTargetPosition)` 前三项>0，`standard()=64/20/64/true`，非法 IAE。
- **`WindowEvidence`** 精确字段 `(sessionId,target,expected,actual,state,fullySynced,cursor,observedSlotCount,observation)`；不持 `WindowSnapshot`/Container/槽位列表（反射测试字段类型）；`mismatches()` 枚举序，缺 actual 时全部 6 项；`confirmed()` 仅 actual!=null、windowId!=0、state∈{CONFIRMED,CLOSING,YIELDED}(非 OPENING/FAILED/CLOSED)、fullySynced=true、mismatches 空；`cursorPresent()` 看 cursor.count>0；不可变 record。
- **`WindowEvidenceBuilder`** 纯构造：`build(sessionId,target,expected,snapshot,state,cursor,observation,observedAtTick)`（另有省略 tick、`buildExpected` 重载）；actual=`snapshot.identity()`、observedSlotCount=`snapshot.slots().size()`、fullySynced snapshot；snapshot null→actual null/synced false/slots0；显式 cursor/observation 优先，否则 snapshot 的 cursor/observation；无 side effect/不改传入。
- **`InteractionDiagFacts`** 精确字段 `(sessionId,operationId,phase,reasonCode,window,click,close,observation,controlOwner,observedAtTick,extra)`；sessionId 非空白、phase 非空、operationId null→`""`、observedAtTick>=0、reasonCode 非 null 必须已知；extra null→空，仅 `stage/code/attempt`，值<=64 且不含换行/逗号；**固定键顺序 stage→code→attempt 归一化**，故字段列表不受输入 Map 迭代顺序影响；非法 IAE 构造即无副作用。
- **`InteractionDiagFactory`** 无状态静态：
  - `classify(facts)` 用 standard policy 校验并返回唯一码；`report(facts,policy)` 构造 entry/view/event/report。
  - 归因：观测不可用/不一致（facts.observation null、Confidence∉{OBSERVED,CONFIRMED}，或 window/click/close 的非空 Observation 不可用或 observedAtTick != facts.observedAtTick）→**007**；`window.state==FAILED` 且 actual null 或任一身份不符→**006**（先于点击超时）；窗口 actual null/windowId0/state∈{OPENING,FAILED,CLOSED}/未 fullySynced→**004**（不是005）；任一身份不符→**005**；点击 REJECTED→**008**、TIMEOUT/UNKNOWN→**009**、PARTIAL→**015**、NOT_SENT 且 controlOwner非AUTO→**011** 否则（AUTO）→**017**；ACCEPTED 不单独算失败；关闭 CURSOR_PENDING 或 cursor.count>0→**010**（先于让出）；controlOwner非AUTO 或 state YIELDED→**011**；001/002/003/012/013 由调用方显式且观测非 stale 时接受；014/016/017/018 仅无派生自然失败时显式接受；无规则/显式与自然派生冲突/未知码/ACCEPTED-only 无显式→**IllegalArgumentException**，不猜码/不写事件/不缓存。纯函数不读/改窗口/控制/任务/预留/世界。
  - 视图固定字段顺序：phase；若有 window：window.confirmed/id/expectedId/openSeq/slotCount/layoutDigest/synced/mismatch（mismatch 逗号序或 none）；click.status/click.accepted（view 中为 acceptedCount）；cursor.present/count；control.owner；snapshot.confidence/tick；`target.pos` 仅在 policy.includeTargetPosition && target!=null 时加入且 `sensitive=true`（值 `d<dim>:x,y,z`）、`target.type`（非敏感）；extra 原键追加；超过 maxFields 取前 maxFields、值超过 maxValueChars 截断不抛异常（截断为 UTF-16 前缀，不引异常）；`sensitiveHidden`=任一字段 sensitive；view.id=`"interactdiag:"+reportId`、taskId=null、exportRef=null、actions=[]（不新增 DiagnosticAction）。
  - 事件草稿：`sessionId,operationId,reasonCode,severity,fields,observedAtTick`，**无 seq/atMs**；fields 严格白名单 phase、window.confirmed/id/expectedId/openSeq/slotCount/synced/mismatch、click.status/accepted、cursor.present/count、control.owner、snapshot.confidence + extra stage/code/attempt，最多14键，全部按 policy 截断；**不放 target.pos/target.type、window.layoutDigest、snapshot.tick、itemToken、acceptedCount**；`click.accepted` 事件值为 boolean 是否 ACCEPTED，非 acceptedCount；无坐标/维度/玩家名/异常文本/token。
  - `InteractionDiagEntry`/`Report` 不可变；reportId=`interact:<sessionId>:<reasonCode>:<observedAtTick>`；view.exportRef null/taskId null/actions[]；Report 的 window 允许 null（目标/路径类无窗口证据）；`InteractionDiagEvent` 构造校验并冻结字段序。
- **`InteractionDiagEmitter`** 单方法 `emit(InteractionDiagEvent)`（P010 接缝；seq/atMs/脱敏/落盘轮转由 P010，P048 不自建 sink/IO）。
- **`InteractionDiagRecorder`** 实例级 `LinkedHashMap`，键 `(sessionId,operationId,reasonCode,observedAtTick)` 长度前缀防歧义；同键返回首次报告不重发；新 tick/新码/新 op 新报告；容量 maxRememberedEntries 超出按插入序淘汰最旧；`record` 先完整校验/构建（IAE 无副作用、不触发 emitter/不缓存），缓存后再 emit；emit 抛 RuntimeException 在边界隔离（报告保留、同键不重发、不重试、不自建日志）；`pendingSize/clear` 仅测试/停机；无静态/持久化/墙钟/线程。

## 接缝/范围 caveat

- **未接上游调用方**：P041/P042/P043/P046/P049 尚未调用本工厂/Recorder；P048 只提供纯 API 与事实包，不执行开窗/点击/关闭/`abortPending`/控制/任务/预留/世界读取；真实 `ClickReceipt/CloseReceipt/WindowEvidence` 由上游装配，真实交互失败与实机归因由 P041/P147 复验。
- **P010 事件入口**：本包只产 `InteractionDiagEvent` 草稿（无 seq/atMs）与 `InteractionDiagEmitter` 接口；主线 P010 具体 `DiagnosticSink/DiagnosticEvent` 为通用事件记录，P010 实际“补 seq/atMs/moduleId=automation 并 emit”的装配入口未在本包调用/未改 P010；下游需把 emitter 适配到 P010 日志/事件管线；本包不改 P010/P029/P033/P041。
- **归因口径细分**：文档“窗口未确认/FAILED missing/replaced/ACCEPTED/NOT_SENT”在 §5 顺序与 §6 边界表间略冲突；本包按 §6 预期及“失败证据优先”实现：FAILED+actual缺失或被替换→006；未同步/未确认→004；身份不符→005；ACCEPTED-only+无显式→IAE；NOT_SENT+AUTO→017、NOT_SENT+非AUTO→011；显式 target/path 码在非 stale 时直接接受，其他显式码仅无派生自然失败时接受。若总控要求相反优先级/显式码覆盖派生失败请裁。
- **字段/事件打包取舍**：文档事件白名单含“click.status/accepted”同时 §6#5 要 `acceptedCount` 不进事件；本包 view 保留 `click.accepted`=acceptedCount、event 仅 `click.accepted`=是否ACCEPTED的 boolean，不出现数量；`extra` 字段进入 view/entry 并在事件容量≤14内可携带 stage/code/attempt（全满时被截断）；此两处解释须总控认可。事件/view 不含敏感 token；WindowEvidence 本身保留 CursorView（契约字段），只记录不展示 token；测试断言 view/event 不出现 token 字符串。
- **无真实模块/世界/实机**：纯逻辑 + 真实 API value/fake facts 测试，无 MC/Forge/真实屏/世界/点击/线程/IO/墙钟；未实机、未打包、无独立 reviewer（待豆沙预复核/山楂终审）；无新 API/错误码/权限/命令/动作/状态机/持久化。

## 自验（ASCII 镜像 `%TEMP%\gtnhrts-p087-ascii`）

- `compileRtsAutomationJava compileTestJava --offline --console=plain --no-watch-fs`：BUILD SUCCESSFUL 1m29s（真实 API 编译）。
- `r2Test --tests "com.gtnhrts.rts.automation.interact.diag.*" --offline --console=plain --no-watch-fs`：**18/18 PASSED**（WindowEvidenceBuilder4、Factory7、Recorder3、Boundary4；首次修口径/fixtures后最终 BUILD SUCCESSFUL in47s，targeted final）。
- 合并最新主线 `920e2905` 后 `r2Check --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL in 2m20s**；XML：纯 **1127/1127 PASSED**（260套件bad0）+ `r2Test` **845/845 PASSED**（191类；含P048 18）=总 **1972/1972 PASSED**；P016 ArchUnit/语言/源规则全绿。**关键修复**：首轮 full r2Test 发现 `InteractionDiagFacts.extra` 依赖 `Map.of` 迭代序导致 view 字段不决定；已固定 stage→code→attempt 归一化，重跑全绿。
- 再 merge `rewrite-v2@6aeb379a`（P069）后 `r2Check` BUILD SUCCESSFUL in 2m16s：纯1127+r2Test862=1989/0。**再 merge 最新主线 `rewrite-v2@bc1abd62`（P046 等）后最终 `r2Check --offline --console=plain --no-watch-fs`：BUILD SUCCESSFUL in 1m21s**；XML：纯 **1127/1127 PASSED**（260套件bad0）+ `r2Test` **891/891 PASSED**（200类；含P048 18）=总 **2018/2018 PASSED**；P016全绿；merge代码 HEAD `c291e076`，随后 `fcea4d89` merge 最新文档 tip `be047dfd`（docs-only，不改代码）；最终 HEAD 见回执；相对当前主线最终 diff 仅 **21新增路径 +1101/-0**（14生产+4测试+2语言+本交接；无修改/删除/API/他包/README）。

## 边界表覆盖（§6 12条）

- #1 身份任一不符→005+枚举序：`WindowEvidenceBuilderTest.mismatchList...`、`InteractionDiagFactoryTest.wrongWindow...`（WINDOW_ID,OPEN_SEQ,LAYOUT_DIGEST 有序）；不改实际窗口。
- #2 windowId0/OPENING/未同步/snapshot null→004：`WindowEvidenceBuilderTest.missingOpeningUnsynced...`、`InteractionDiagFactoryTest.wrongWindow...`。
- #3 FAILED+窗口缺失/替换+click TIMEOUT→006保留 click.status、不成功：`InteractionDiagFactoryTest.failedSession...`。
- #4 ACCEPTED-only→IAE 无报告/无 emit：`InteractionDiagFactoryTest.acceptedOnly...`、`InteractionDiagRecorderTest.invalidFacts...`。
- #5 REJECTED/TIMEOUT|UNKNOWN/PARTIAL→008/009/015；acceptedCount 不进事件；actions=[]；无重试动作：`InteractionDiagFactoryTest.clickStatusMapping...`。
- #6 close CURSOR_PENDING/cursor.count>0→010，事件只 present/count 无 item token：`InteractionDiagFactoryTest.cursorClose...`、`InteractionDiagBoundaryTest.targetPosition...`。
- #7 YIELDED/controlOwner≠AUTO→011，不调用abort/关窗，仅记录：`InteractionDiagFactoryTest.cursorClose...`、`InteractionDiagRecorderTest`（纯 API 无副作用）。
- #8 观测 UNKNOWN/ESTIMATED/observedAtTick 与收据/窗口不一致/observation null→007优先于005：`InteractionDiagFactoryTest.staleObservation...`。
- #9 includeTargetPosition=true且target→view `target.pos` sensitive=true/sensitiveHidden=true，event无 target.pos，exportRef=null：`InteractionDiagBoundaryTest.targetPosition...`；false policy不含 pos：`includeTargetPosition...`。
- #10 同 `(session,op,code,tick)` 返回同报告只 emit 一次；新 tick/op/code 新报告；容量淘汰最旧：`InteractionDiagRecorderTest.sameKey...`、`bounded...`。
- #11 非法空 session/未知码/REJECTED却显式009/extra token→IAE 无 emit/无缓存/无异常文本：`InteractionDiagRecorderTest.invalidFacts...`、`InteractionDiagFactoryTest.explicitCode...`、`InteractionDiagBoundaryTest.include...`。
- #12 emit 抛异常隔离、缓存保留、同键不重发、64/自定义容量有限、无静态/无持久化：`InteractionDiagRecorderTest.invalidFacts...`、`bounded...`、`InteractionDiagBoundaryTest.diagnosticPackageHasNoMutableStatic...`。

## 未解决/后继

- 上游 P041/P042/P043/P046/P049 需在本包稳定后按 `InteractionDiagFacts` 装配事实并调用 `InteractionDiagRecorder.record`；P010 入口接 `InteractionDiagEmitter` 并补 seq/atMs/脱敏/落盘；P049 复用 `WindowEvidenceBuilder`/Recorder；P074/P103/P109/P115 只读 consume `DiagnosticView`。本包不修改/不自动接线这些包。
- 若总控认为上列归因细分/事件字段/extra 语义有偏，请在终审给出冻结口径，本包按精确 C03 §7 18 码与测试证据整改；当前不自行合并/push。
