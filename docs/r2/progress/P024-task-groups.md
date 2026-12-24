# P024 · 父子任务、任务组与队列顺序 — 交接

- 状态：**DONE_WITH_CAVEAT / NEED_SHARED_CHANGE(P024→P018/P021/P017) · 已合入本地 `rewrite-v2` @ `1ca9b7d`**（最终 clean 分支 `pkg/P024-task-groups @ 3f351d1`，提交 `78f0be7`/`ae54a1c`/`3f351d1` 基于 `209274a`；2026-12-24 22:49 总控复核合入；独立 ASCII 镜像在最新主线运行 `r2Check --no-daemon` BUILD SUCCESSFUL 1m30s，**547 PASSED / 0 FAILED** = 纯测试518（既有507 + P024新增11：TaskGroupRestoreTest5/TaskGroupAggregationTest2/ChildHandoffTest2/QueueOrderTest2；123纯XML套件bad0，含ArchUnit/语言守卫；旧P018 `TaskGroupOrderTest`4保留未改）+ r2Test29；与年糕新增11、整树547/0一致无回归。**重要：仅纯引擎/只读投影入库，尚未接线生效**——P018 create/reorder/cancel/restore 实际未调用TaskGroupEngine、未持久化TaskGroupSnapshot；P021用自己的TurnOrder不读QueueOrder；P017/收据方未调用ChildHandoff。此为真实 NEED_SHARED_CHANGE，后续须另立授权P018/P021/P017小补丁或集成包接线并端到端测试；此前不宣称“父子组引擎已驱动运行时/调度/claim交接”。无独立reviewer、未实机、延期无半成品（未提交半成品），未打包/未改版本）
- 分支 / worktree：`pkg/P024-task-groups` @ `.agents/worktrees/P024-task-groups`
- 基线：`rewrite-v2@209274a`（含 P022 合入 `d46d9d9`、P030/P021/P018 addendum/P016）
- 执行者：年糕（dsh-3）

## 实际写集

- 新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/group/` **7 文件**：`package-info`、`TaskGroupSnapshot`、`TaskGroupEngine`、`TaskGroupDeniedException`、`ParentChildRules`、`ChildHandoff`、`TaskGroupSummary`。
- 新增 `src/rtsCore/java/com/gtnhrts/rts/core/task/queue/` **3 文件**：`package-info`、`QueueSnapshot`、`QueueOrder`。
- 新增语言片段 `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.taskgroup.lang`（各5键 `rts.core.taskgroup.deny.002/004/005/008/012`，UTF-8 无 BOM）。
- 新增测试 **4 文件 / 11 @Test**：`group/TaskGroupRestoreTest` 5（2 restore + 3 group order/reorder/cascade）、`group/TaskGroupAggregationTest` 2、`group/ChildHandoffTest` 2、`queue/QueueOrderTest` 2。
- **路径冲突处置（重要）**：包说明 §3 把 `core/task/TaskGroupOrderTest.java` 列为新增，但 P018 已存在同名 P018 测试（4 @Test）。按“不改 P018 文件”红线，已保留/恢复原 P018 `TaskGroupOrderTest.java` **未修改**，P024 的 3 个 order/reorder/cascade 测试改放在允许的 `TaskGroupRestoreTest` 中；因此没有覆盖或丢失旧4测试。
- 新增本交接 + README 状态/证据。未改 API/C01/C02/C09/P009/P010/P017/P018/P019/P020/P021/P022/P023/构建/旧测试/其它语言/CI/VERSION。

## 实现摘要

- **TaskGroupDeniedException**：`code/messageKey/args/retryable`，`toFailure()` 返回 `TaskFailure`；码仅 `RTS-CORE-002/004/005/008/012`，004 retryable=true，其余false；args仅稳定 taskId/count/revision。
- **TaskGroupSnapshot**：不可变；`of(List<TaskGroup>)` 校验唯一根、唯一子组父id，根在首、非根非空组按 parentId canonical 升序、空子组不落条目；`root()`、`find(TaskId)` Optional。
- **TaskGroupEngine**：根 `(null,[],0)`；`group(id)` 未知返回 `(id,[],0)`（null→root）；`snapshot()`。
  - `register(task,parentOrNull)`：task/id 非空；id 已在任何组→005；`task.spec.parent` 必须等于 parentOrNull id（不符005）；根追加使根 rev+1；父须已登记成员→否则002；父终态/自身→005；子组首次 `(parent,[id],1)`、后续 rev+1；返回受影响组；拒绝无副作用。
  - `reorder(parentOrNull,ordered,expectedRev)`：根恒存在；未知父组→002；revision不符→004；ordered null/长度不符/null/重复/缺失/外来id→005；同顺序返回原组（不涨rev、不换对象）；否则替换并 rev+1。
  - `cascadeCancelOrder(parent,views)`：纯函数不改状态/不处理claim；按组 queue 根先序 DFS，只收集非终态后代、终态后代跳过但其后代仍遍历；父或任一子视图缺失→002；返回不可变列表。
  - `static restore(snapshot,views)`：校验 snapshot/views 非空、唯一根、成员视图存在、spec.parent 与组归属一致、父任务存在、成员不重复且全部视图被组覆盖、无父子环/自环；任何失败抛012不返回半恢复引擎；合法者 root/子组顺序/修订 round-trip，`restore→snapshot` 稳定。
- **ParentChildRules**：`checkAttach(childId,parent)`：parent null→002；父终态/self/父子反向环→005；允许 empty。`checkComplete(parent,children,hasInFlight)`：先 in-flight→008（优先于非终态子），再有非终态子→005；全终态/空子 empty；不改状态。
- **ChildHandoff**：`openClaims` 仅 PENDING/AVAILABLE，按 claimId canonical 升序，返回不可变；`usableByParent` 仅 AVAILABLE 且 parentTaskId 匹配；`linkValid` parent/child 归属匹配（不写账本/不要求现货）；`requiresRelease` 仅 child FAILED/CANCELLED 且 claim PENDING/AVAILABLE 返回true，其它false。PENDING 不当现货；本包不调用 releaseClaim/consumeClaim。
- **TaskGroupSummary**：`aggregate(group,views)` 只读直接子任务；completed/failed/cancelled 分类、active=非终态子数、hasNonTerminal=active>0；done=各 progress.done 和；total=全部 total>=0 时求和，任一 total<0 则 -1；空组 done0/total0；缺失成员视图抛002；不回写父 TaskView。
- **QueueOrder / QueueSnapshot**：`QueueOrder.snapshot(group,views)` 严格按 group.orderedChildren 投影同一 TaskView 实例、不筛状态/不重排/终态保留；缺失视图抛002；QueueSnapshot 不可变，`orderedIds/position(-1不在)/head Optional/next Optional(无回绕)`；QueueOrder 静态委托同名方法；入参 map 不变。
- 无 priority/权重/抢占/删除字段；无文件/时钟/随机/线程/锁/静态可变；无诊断事件/日志/玩家文案（仅 messageKey）。

## 验证证据（TEMP ASCII 镜像，基线 209274a）

- `.\gradlew.bat compileRtsCoreJava --console=plain --no-watch-fs` → BUILD SUCCESSFUL。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.task.TaskGroupOrderTest" --tests "com.gtnhrts.rts.test.core.task.group.*" --tests "com.gtnhrts.rts.test.core.task.queue.*" --console=plain --no-watch-fs` → BUILD SUCCESSFUL；**15/15 PASSED**（原 P018 TaskGroupOrderTest 4 + P024新11：Restore5/Aggregation2/Handoff2/Queue2；0 failed/error/skipped）。
- `.\gradlew.bat compileRtsCoreJava r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 32s**；纯测试 **518/518 PASSED**（集成基线507 + P024新增11；**123** 纯XML套件bad0）；`r2Test` **29/29**；总 **547/547**。P016 ArchUnit/语言/边界门禁通过。
- 生产红线扫描0命中（无 MC/Forge/LWJGL/旧代码/core.task.store/core.sched/core.ledger/Gson/文件IO/线程/锁/concurrent/墙钟/静态可变）；语言片段仅5键、双语同键 UTF-8 无 BOM。

## 覆盖摘要

- `TaskGroupRestoreTest(5)`：合法 snapshot round-trip/顺序/排序；缺父、缺成员视图、spec.parent不符、重复成员、环→012无半恢复；FIFO根/子组 rev；reorder 004/非法005/成功+1/同序幂等；cascade终态跳过但孙继续、缺视图002、入参不变。
- `TaskGroupAggregationTest(2)`：attach/complete 守卫（002/005/008优先/通过/空子）；聚合完成/失败/取消/active、done、total未知-1、全终态total求和、空组0/0、缺失视图002、原 TaskView progress 不变。
- `ChildHandoffTest(2)`：PENDING/AVAILABLE筛选排序不可变；可用父/非父、link parent/child、子失败/取消时 PENDING/AVAILABLE需release、终态/其它子/已消费false。
- `QueueOrderTest(2)`：终态保留顺序/同实例/位置/head/next/unknown/不可变/入参不变；空队列 head empty；缺视图002。

## Caveat / NEED_SHARED_CHANGE（集成接缝）

1. **P018 实际未调用 P024 引擎/未持久化 TaskGroupSnapshot**：已读实际 P018（`TaskRuntime`/`TaskServiceImpl`/`TaskDocumentCodec`/`TaskStorePort`）确认 P018 已有自己的内部 `TaskGroupRecord` 分组逻辑与任务文档持久化，`create/reorder/cancel/restore` 不走 `TaskGroupEngine`，也没有 `TaskGroupSnapshot` 数据字段。按 P024 §2/§10，这是 **NEED_SHARED_CHANGE(P024,P018)**：后续需 P018 授权共享修改才能把其分组/CAS/恢复切到本引擎并持久化快照；本包未改 P018，也未伪称已集成。P024 纯引擎/snapshot/规则可独立验收。
2. **P021 实际按自己的 `TurnOrder` 读取组，不使用 `QueueOrder`**；P017/收据方实际未调用 `ChildHandoff` 做 release 分类。后续 P021/P017/P109 接线需各自授权修改；本包只提供只读规则/投影，不改调度/账本。
3. **TaskGroupOrderTest 路径冲突**：按红线保留 P018 原文件未动，新增测试集中在 `TaskGroupRestoreTest`（见上）；若总控要求新增测试文件必须叫 TaskGroupOrderTest，需要先裁决旧 P018 测试归属/重命名共享变更。
4. **语义选择**：`TaskGroupSummary.active` 取非终态子数（含 DRAFT/READY/RUNNING/WAITING/PAUSED/NEEDS_ATTENTION/RECOVERING）；空组 total=0；`TaskGroupSnapshot.find(null)` 可返回根（Optional）；`TaskGroupEngine.register` 额外要求 `task.spec.parent` 与 parentOrNull 一致（与 restore 的归属校验一致）；`QueueOrder.next` 不回绕。若总控口径不同需调整。
5. **未集成/未实机**：无真实 P018 TaskRuntime adapter 集成测试（P018 未接引擎）；未运行 r2Test（包说明纯核心不要求，但本次整树 r2Check 已顺带通过29/29）；无独立reviewer；未实机/未打包/未递增版本。

## 回执

```text
P024 父子任务/任务组/队列顺序回执（年糕）
- 结论：DONE_WITH_CAVEAT / NEED_SHARED_CHANGE(P024,P018/P021/P017)（纯实现完成待总控复核；P018/P021/P017接线未授权未改）
- 写集：group 7生产 + queue 3生产 + lang 2片段（5键×2）+ 新测试4文件11 @Test；P018 TaskGroupOrderTest原4测试保留未改；docs交接/README；无其它文件修改
- 验证：定向15/15 PASSED（原4+P024新11）；整树 compileRtsCoreJava r2Check BUILD SUCCESSFUL 32s，纯518/518（基线507+P02411，123套件bad0）+r2Test29/29=547/547
- 实机：未做/未打包/未递增版本；无独立reviewer
- 偏离/未解决：P018使用内部TaskGroupRecord未接本引擎/快照，P021 TurnOrder未用QueueOrder，P017未用ChildHandoff；TaskGroupOrderTest路径冲突改放TaskGroupRestoreTest；其余语义选择见上
```

## 给后继

- **P018（需共享授权）**：以 `TaskGroupEngine.restore(snapshot,views)` 恢复、`register/reorder/cascadeCancelOrder` 替换/适配内部 group 逻辑，将 `TaskGroupSnapshot` 随 tasks 持久化并校验；P018 将 `TaskGroupDeniedException.toFailure()` 映射 `TaskOutcome`（失败 code/messageKey/args/retryable）或恢复012。
- **P021**：按 `QueueOrder.snapshot(group,views)` 只读消费顺序（不筛状态）；**P109**：读 `QueueSnapshot`/`TaskGroupSummary`，不回写父进度；**P017/收据方**：按 `ChildHandoff` 分类释放 claim，本包不写账本。
- **P026**：不 import 本包内部引擎状态；仅读公开 snapshot/summary/queue 值。
