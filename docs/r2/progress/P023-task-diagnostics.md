# P023 · 任务诊断、阻塞原因与进度视图 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `ed3bc35`**（包分支 `7731804`/`f299fa1`/`a3cf69b`；2026-12-24 21:58 总控复核合入；独立 ASCII 镜像在含 P016 ArchUnit 门禁/P018 addendum 的主线运行 `r2Check --no-daemon` BUILD SUCCESSFUL 1m42s，**476 PASSED / 0 FAILED** = 纯测试447（既有417 + P023新增30：Mapping11/Assembly6/Progress7/Boundary6；107纯测试套件bad=0，含ArchUnit语言/六模块边界实测通过）+ r2Test29；与桃酥自验30/30、441/0一致无回归。**总控采纳并记录 caveat**：P023 §6边界5 WAITING_CHILD 判定依赖 TaskView.children 非空，但P018 TaskView.children包含全部直接子ID、终态子记录仍保留、TaskFacts14字段无子状态聚合，故仅有终态子ID时可能误报 WAITING_CHILD 而非 WAITING_TIMED/EXTERNAL；P023不改API/P018，接受为非阻断已知限制，下游UI/命令不得把WAITING_CHILD单独当“仍有活跃子任务”的证据；精确区分需后续授权的P018/P023只读seam（非终态子数/标记）或在adapter补充，不在本包私改。次要选择（action boolean严格=requiresConfirm；awaitReasonKey优先级仅TIMED/EXTERNAL/CHILD；view active非空而facts status null判IAE）接受。纯核心未实机/未打包）
- 分支 / worktree：`pkg/P023-task-diagnostics` @ `.agents/worktrees/P023-task-diagnostics`
- 基线：`rewrite-v2` @ `ba83a14`（含 P010/P018/P020、P016 ArchUnit 门禁、P021未合入等已落盘历史）
- 执行者：桃酥（dsh-4）
- 提交：`7731804 feat(r2-task): add task diagnostics, blocking reasons and progress snapshots`（9 生产文件+2 lang）、`f299fa1 test(r2-task): cover reason mapping and diagnostic assembly`（4 测试类）；本交接/README 另 docs 提交。
- 最后更新：2026-12-24 21:56（Asia/Hong_Kong）
- 实际写集：仅新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/diag/` **9** 文件；`src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/diag/` **4** 类；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.taskdiag.lang` 双语文件。无其它源码/构建/API/旧文件修改；docs 进度为例行记录。

## 交付内容

- **9 生产文件**：`package-info`、`TaskBlockKind`（12 值）、`TaskBlockReason`、`TaskProgressSnapshot`、`TaskDiagnosticFacts`（14组件精确按§4，无增删）、`TaskDiagPolicy`（`defaults()==1200`, `stallAfterTicks>0`）、`TaskDiagnosticReport`、`TaskDiagCommands`、`TaskDiagnosticAssembler`。
- **只读/纯**：仅 import JDK(java.util/OptionalDouble)+`api.core`/`api.diag`/`api.nav.ControlOwner`；无 MC/Forge/Gson/旧代码/`core.task.model|store` 实现 import、无时钟/IO/线程/事件/sink/日志/存储/静态可变；输入 record 全部不可变防御复制（含 null 成员即 IAE），输出全部不可变；同输入重复/交替/新 assembler 输出逐字段相等。
- **原因映射**：严格按§5优先级先命中先返回：终态无原因 → RECOVERING→NEEDS_ATTENTION→DRAFT NOT_STARTED→STOPPED EMERGENCY_STOPPED→PAUSED(state/owner)→PLAYER|WAITING_PLAYER→WAITING(child/timed/external)→READY(queueAhead>0 QUEUED→gateBusy WAITING_TURN→else QUEUED)→RUNNING(activeInstruction 则无阻塞→gateBusy WAITING_TURN→AUTO/无等待/超过阈值 STALLED→否则无阻塞)。控制未知 null 不判 PLAYER/PAUSED/STALLED；owner AUTO 才可 STALLED。原因码 `RTS-TASK-001..012` 严格对应枚举顺序；严重度/需玩家动作/建议动作按表，WAITING_TIMED/EXTERNAL/CHILD 的 `messageKey` 优先 `facts.awaitReasonKey`（非空白），NEEDS_ATTENTION 优先在途 `activeInstructionMessageKey`（非空白）否则 `failure.messageKey` 否则默认。默认 `rts.core.taskdiag.reason.<kind lowercase>`；`sinceTick=facts.stateSinceTick`。
- **证据/视图**：内置顺序 `task.state,task.kind,task.sinceTick,progress.done,progress.total,progress.lastTick[,progress.detail][,task.queueAhead>0][,control.owner][,instruction.status/instruction.code][,await.reason][,await.wakeAtTick>0][,recovery.unconfirmed][,failure.code]`，再附 `activeInstructionEvidence` 和 `extraEvidence`；内置标签 `rts.core.taskdiag.field.<key>`/sensitive=false，外部证据保留 labelKey/sensitive。LinkedHashMap 去重保留先出现（内置优先、随后 active/extra 先到）；最多32字段按序截断不抛，只有保留字段可影响 `sensitiveHidden`；敏感证据仍保留在只读 fields 并标 sensitive=true（真实遮蔽/导出归 P010/P026）。`DiagnosticView` id=`taskdiag:<canonical>:<reasonCode>`、taskId canonical、severity/titleKey/actions 与原因一致、exportRef=null。`toDiagnosticView` 可独立由已排序 reason.evidence 映射（>32时防御性取前32）。
- **进度**：`TaskProgressSnapshot(totalKnown=total>=0)`；`fraction()` total>0 返回 `done/total`∈[0,1] 的 OptionalDouble，total<=0（含total0、unknown负数）为空，不伪造百分比；done<0 或已知 total 时 done>total/负ticks/last>observed IAE；`total<0` done仍保留。`stalled` 仅当实际判为 STALLED，`progress.stalled=true`；阈值严格 `observed-last > stallAfterTicks`，等于阈值不 stalled；gateBusy 优先 WAITING_TURN且progress.stalled=false；PLAYER/PAUSED/控制未知不 STALLED。
- **动作**：`TaskDiagCommands` 5常量准确；`action(TaskAction,TaskId,boolean)` 仅 START/PAUSE/RESUME/CANCEL/ACKNOWLEDGE 可映射，CREATE/REORDER/null→异常（IAE；null自然NPE）；`id=commandType`，labelKey=`rts.core.taskdiag.action.<action lowercase>`，target=canonical，requiresConfirm仅 CANCEL true。boolean 按确认标志严格校验：非CANCEL传true或CANCEL传false均IAE，防止给暂停/确认误加确认或给取消漏确认。
- **校验**：facts observed/stateSince/lastProgress 非负且后二≤observed；queueAhead≥0、awaitWakeAtTick≥0；active status/code/messageKey/evidence 一致（status为null时三项必须空、status非null需view.activeInstruction也非null，反向缺失也IAE）；active/extra证据列表非null/无null元素/key非空白；recovery观测tick≥0且≤observed；非法不产出半成品（record构造/assemble前先校验再建结果）。view/facts/policy null用Objects.requireNonNull（NPE），装配失败不吞不写诊断，由调用方tick隔离。record级不校验的字段关系与Report一致性由assembler或Report紧凑构造保证。
- **Report**：progress恒非空且属于同 taskId/revision/state/observedAtTick；reason null⇔views空；reason非null必须恰1 view且reasonCode/taskId/severity/titleKey/fields/actions全一致；`blockingReasonOptional()` Optional.ofNullable。
- **语言**：`core.taskdiag.lang` en/zh 各 **32** 键（12 reason.*+5 action.*+15 field.*，含task.state/task.kind/task.sinceTick/task.queueAhead/progress.*/control.owner/instruction.*/await.*/recovery.unconfirmed/failure.code），UTF-8无BOM、同键集/无重复、仅 `rts.core.taskdiag.*`；en字节2092/zh1985。

## 验证证据（TEMP ASCII 镜像，无头）

> 镜像 `%TEMP%\gtnhrts-r2-p023`：ba83a14 `git archive` + P023源覆盖；真实 ASCII GRADLE_USER_HOME；JDK25 daemon/17 toolchain；未改构建/版本、未正式打包/安装。

| 验证 | 命令 | 结果 |
|---|---|---|
| 核心编译 | `gradlew.bat compileRtsCoreJava --no-daemon --console=plain`（首次定向运行内） | `> Task :compileRtsCoreJava` BUILD SUCCESSFUL；无编译错误 |
| P023 定向纯测 | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.task.diag.*" --no-daemon --console=plain` | **BUILD SUCCESSFUL in 21s**；4类 **30 tests / 0 failures / 0 errors / 0 skipped**：TaskBlockReasonMappingTest **11**、TaskDiagnosticAssemblyTest **6**、TaskProgressSnapshotTest **7**、TaskDiagBoundaryTest **6**。 |
| 整树纯测+P016 arch/language 守卫 | `gradlew.bat rtsPureTest --no-daemon --console=plain` | **BUILD SUCCESSFUL in 37s**；`rtsPureTest` **106 XML suites / 441 tests / 0 failures / 0 errors / 0 skipped**（基线381+新增P02330+既有arch guard均绿）；P016 ArchUnit A3 core闭包、六模块无环、语言配对/前缀/唯一全部通过；新双语32键被实际纳入检查。 |
| r2Test/实机 | — | 按 P023 §8 纯核心不跑 r2Test/无 MC 运行面；**实机未做**；总控合入时整树 r2Check 回归。 |
| 静态 | 文件清单/import扫描/git diff | 仅上述写集；生产无 MC/Forge/Gson/旧代码/task.model/store实现/时钟/IO/线程 import；语言 en/zh各32唯一，无BOM；无旧文件/API/构建改动。 |

## 覆盖与边界（包说明 §6）

| # | 边界 | 测试 |
|---:|---|---|
| 1 | DRAFT→NOT_STARTED START/CANCEL/INFO/玩家动作；不改状态/revision | MappingTest `draftYields...` + Assembly `stateless...` |
| 2 | READY queueAhead3→QUEUED INFO+`task.queueAhead=3`+PAUSE/CANCEL | MappingTest `queueAhead...` |
| 3 | RUNNING+RUN在途→无原因/views空/进度保留/超阈值也不 STALLED | MappingTest `runningWithRunInstruction...` |
| 4 | WAITING wake80>obs30→TIMED4+awaitReasonKey优先+wake证据 | MappingTest `waitingTimed...`、`waitingWithoutTimed...` |
| 5 | WAITING+children非空→WAITING_CHILD6+parent不记账（见 caveat 子状态获取） | MappingTest `waitingParent...` |
| 6 | PLAYER+RUNNING无指令→WAITING_PLAYER7 WARN/需玩家/不 STALLED | MappingTest `playerOwnership...`、ProgressTest `unknownOrNonAuto...` |
| 7 | STOPPED+PAUSED→EMERGENCY_STOPPED9 WARN/仅CANCEL/无RESUME/确认true | MappingTest `emergencyStop...` |
| 8 | UNCERTAIN后NEEDS_ATTENTION→10 ERROR/证据status/code/evidence/failure/ACK+CANCEL/priority msg/不重放（纯只读） | MappingTest `uncertainInstruction...`、Assembly `needsAttentionView...` |
| 9 | RECOVERING+2 unconfirmed→11 WARN/no actions/recovery.unconfirmed=2 | MappingTest `recovering...` |
| 10 | AUTO无指令闸门空闲：等于阈值无原因，超阈值STALLED+progress.stalled；gateBusy优先 WAITING_TURN；PLAYER/未知不STALLED | ProgressTest strict threshold/gateBusy/nonAuto |
| 11 | total<0保留done/fraction empty；total0 known但empty；total>0正确比例含0与1/非法拒绝 | ProgressTest unknown/zero/known/validation |
| 12 | 敏感证据保留&hidden；内置重复优先；>32按序截断不抛；外部敏感在截断外不 hidden | AssemblyTest rich/duplicate/truncate/sensitive |

其它测试：TaskDiagBoundaryTest 6项覆盖动作映射全枚举/确认标志非法、facts全部越界/null成员/空key/状态与证据矛盾、assembler view/facts指令一致性、record防御复制与不可变、reason/report一致性与Optional、跨new assembler确定性无状态。AssemblyTest 另覆盖 terminal无原因仍有进度、独立toDiagnosticView。ProgressTest另覆盖snapshot非法关系/defaults。共30。

## 偏离、NEED_SHARED_CHANGE 与已知限制

1. **WAITING_CHILD 的“非终态”无法从已落盘 P018/P023 事实精确判定（NEED_SHARED_CHANGE，非阻断交付选择）**：P023 §4 `TaskDiagnosticFacts` 固定14组件没有子任务状态聚合/非终态子ID；P018 `TaskView.children()` 是 `TaskRecord.toView(group.orderedChildren())`，实际为任务子组的全部直接子ID（P018 `TaskRuntime.hasNonTerminalChild` 需读文档任务记录判定），终态子任务记录仍保留在文档/子组（P018测试任务生命周期可证）。冻结的 P002 TaskView/P018实现均不在P023写集，不能新增 API/字段。为满足§6边界5“有子任务→WAITING_CHILD”，实现 `WAITING` 且 `!view.children().isEmpty()`→WAITING_CHILD；若 P018某任务的所有子任务均已终态但ID仍列在children，本包无法得知，可能显示 WAITING_CHILD而不是 chronologically WAITING_TIMED/EXTERNAL。建议后继由 P018/P021 适配层在构造 TaskDiagnosticFacts前决定可用性，或另案给 P018/P023增加只读“非终态子任务数/子状态标记”共享seam（保持API只读、不改任务状态）；本包不自行添加共享类型/修改P018。其它等待类只依赖facts.awaitWakeAtTick/awaitReasonKey，字段已由adapter提供，无缺口。总控若要求严格非终态判定，请另批跨包seam；当前按最小可用规则交付并披露。
2. **awaitReasonKey 优先范围**：仅 WAITING_TIMED/WAITING_EXTERNAL/WAITING_CHILD 按等待类优先。WAITING_PLAYER/WAITING_TURN 不使用awaitReasonKey作主消息（默认 reason.*；其证据若facts提供await.reason仍按非空追加）。NEEDS_ATTENTION按在途消息→failure消息→默认顺序。默认原因键固定小写 snake_case。
3. **严格动作boolean**：`TaskDiagCommands.action` 的 boolean 取 `requiresConfirm`；非CANCEL true/ CANCEL false 都按“其它参数IAE”拒绝。若上游只想忽略boolean强制计算，应直接以正确值调用；未放宽以免确认提示误导。
4. **更严一致性**：除§5明文非法项，本实现还把“view.activeInstruction非null但facts.activeInstructionStatus null”当IAE（缺状态无法可靠诊断），Report还要求progress/fields/actions全与原因一致。测试record空taskId等一般null引用用NPE（Objects.requireNonNull）而非法业务组合/列表null元素用IAE；空字符串detailKey合法，非空白key校验沿用原文。
5. **证据“按适用”实现**：对control.owner/instruction.*/await.reason/await.wakeAtTick/recovery/failure按facts提供的非空/>0条件追加（例如facts同时带await值会体现在证据中，即使主原因优先级更高）；只包含稳定ID/状态/码/消息键/tick，不带异常原文/坐标/token/自由文本；敏感只标flag不遮蔽。
6. 未新增测试依赖/未改build；4测试类中有静态工具与包内fixture返回不可变record，无随机/时钟/磁盘/线程。P016 ArchUnit/SourceRules/Language guard在最终 full pure441/0中实际运行通过。
7. 实机不适用（纯核心无运行面）；r2Test未跑（P023 §8范围），由总控合入回归。无契约其他阻塞。

## 回执

```text
P023 完成回执（桃酥）
- 结论：DONE_WITH_CAVEAT（9生产+4纯测类+双语lang；P023定向4类30/0；整树纯441/0含P016 arch/language全绿；待总控复核）
- 写集：仅 core/task/diag 9 java + rtsPureTest core/task/diag 4类 + core.taskdiag.lang en/zh；提交 7731804（feat含lang）、f299fa1（tests）+ docs
- 测试：compileRtsCoreJava成功；P023定向30/30（Mapping11/Assembly6/Progress7/Boundary6）；full rtsPureTest 106 suites/441 tests/0 fail/err/skip；语言32键en=zh无BOM；无实机/未跑r2Test按包§8
- 负向/静态：非法事实/越界/矛盾指令/null证据/空key由IAE或NPE拒绝；不修改视图/任务；重复装配相等；无MC/Forge/Gson/旧代码/存储/线程/IO import
- NEED_SHARED_CHANGE/caveat：WAITING_CHILD仅能由TaskView.children非空判断，P018 children含全部（含终态）子ID且facts无子状态，无法区分终态only→可能误报CHILD而非EXTERNAL/TIMED；已在交接详述，未改API/P018；动作boolean严格确认标志；awaitReason优先范围/更严一致性见交接§偏离1–6
- 给后继：P109/P115只读 TaskDiagnosticReport.diagnosticViews()/blockingReasonOptional()/progress()；动作命令名以TaskDiagCommands常量/DiagnosticAction.commandType为准；P010/P026只做遮蔽/序号/导出，不把本包view当事件；P026/P028不import本包内部；要求严格子状态判定请总控另批P018/P023共享seam
```
