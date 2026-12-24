# P018 · 任务模型、任务存储与生命周期 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `3e0500c`**（最终 clean 分支 `pkg/P018-task-model @ 3b61a56`，提交 `c9bbbd1`/`dbe5f57`/`13f713d`/`ede8f41`/`3b61a56`；独立复审首轮 APPROVE_WITH_NITS 三项已全修、二审 APPROVE；2026-12-24 21:17 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 1m57s，**410 PASSED / 0 FAILED** = 纯测试381（既有P145后359 + P018新增22：TaskLifecycle5/TaskGroupOrder4/TaskPersistence7/TaskRecovery6；96纯测试套件bad=0）+ r2Test29；与年糕自验22/22、整树410/0一致无回归。下方 caveat/接缝保留交接待后继接线，**未实机/未打包/未改版本**）
- 分支 / worktree：`pkg/P018-task-model` @ `.agents/worktrees/P018-task-model`
- 基线：已 rebase 到最新 `rewrite-v2@2a46c1e`（含 P014/P025/P028/P029/P143/P145 等 26 个已合入包）；最终提交（rebase 后）：`c9bbbd1 feat(r2-task): add task model, store, state machine and TaskService`；`dbe5f57 test(r2-task): cover transitions, groups, fail-closed store and recovery`；`13f713d fix(r2-task): reject parent cycles and harden runtime seam`；`ede8f41 test(r2-task): cover parent cycles and internal argument errors`；另本交接/README 的 docs 提交（final HEAD 以 `git log` 为准）
- 执行者：年糕（dsh-3）
- 前置：P002/P009/P012/P017 已合入；P014/P028 remediation/其它在途不触碰。

## 实际写集

- `src/rtsCore/java/com/gtnhrts/rts/core/task/model/` 8 文件：`package-info.java`、`TaskRecord.java`、`TaskDocument.java`、`TaskGroupRecord.java`、`TaskFacts.java`、`TaskStateMachine.java`、`TaskRuleException.java`、`TaskIdSource.java`。
- `src/rtsCore/java/com/gtnhrts/rts/core/task/store/` 8 文件：`package-info.java`、`TaskStorePort.java`、`TaskStoreStatus.java`、`DataStoreTaskStore.java`、`TaskDocumentCodec.java`、`TaskKindRegistry.java`、`TaskRuntime.java`、`TaskServiceImpl.java`。
- `src/main/resources/assets/gtnhrts/rtslang/en_US/core.task.lang`、`zh_CN/core.task.lang`：仅 `rts.core.task.*`，各 11 键、UTF-8 无 BOM。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/core/task/` 4 测试类：`TaskLifecycleTest` 5、`TaskGroupOrderTest` 4、`TaskPersistenceTest` 7、`TaskRecoveryTest` 6 = **22 个 `@Test`**；同目录 `testkit/` 5 个确定性替身：`FakeTaskStore`、`ManualTicker`、`SequenceTaskIds`、`RecordingSink`、`TaskFixtures`。
- 另加本交接与 `docs/r2/progress/README.md` 状态/索引。未改构建、`rtsApi/**`、P004/P008/P009/P010/P012/P017 文件、其它包、旧代码、VERSION；未新增公共 API/状态/动作/错误码/依赖。

## 实现摘要

### 模型/不变量（model）

- **`TaskRecord`**：冻结 14 字段；`revision>=1`、ticks 非负；`spec.params` ≤32 项、键≤64、值≤1024；`WAITING` 必须非空 `waitReasonKey` 且 `waitUntilTick>=0`，非 WAITING 的 wait 字段必空/false；failure 仅在 `FAILED/NEEDS_ATTENTION` 对外有效，`RECOVERING` 可内部保留；`>=` 关系不跨重登强加（created 旧值可大于重启新 tick）。`facts()` 投射 P023 所需只读 fact；`toView(children)` 仅在 `FAILED/NEEDS_ATTENTION` 暴露 failure。
- **`TaskGroupRecord`**：`(parent可空, orderedChildren唯一不可变, revision>=0)`；根 `parent=null`。
- **`TaskDocument`**（dataVersion=1）：`tasks` id 唯一；`groups` 根唯一、每个任务（含叶/根任务）恰有一个子组、每组 parent 存在、每任务按 `spec.parent` 恰放入对应组一次；随后从根组做带 visited 的 DFS，重复到达或 `visited.size()!=tasks.size()`（双节点环/自环/脱离根的环）立即拒绝；父为终态时不得有非终态直接子任务；全量校验失败抛 `IllegalArgumentException`，codec 转 `DataCodecException`。`orderedTasks()` 为根组先序 DFS（父在子前、组内显式排队序），终态任务保留。
- **`TaskFacts`**：7 冻结字段 + 非负 tick 校验。
- **`TaskStateMachine`**：冻结用户动作表；DRAFT/READY+START→READY，READY 幂等；PAUSE READY/RUNNING/WAITING→PAUSED；RESUME PAUSED→READY；ACK NEEDS_ATTENTION→PAUSED；CANCEL 任意非终态→CANCELLED；RECOVERING 仅 CANCEL；CREATE/REORDER 经 apply→003；终态无迁出。
- **`TaskRuleException`**：`code(RTS-CORE-NNN),messageKey,args,taskId可空,revision`，`toFailure()` 转 `TaskFailure`（016 retryable=true，其余 false），仅供内部控制流。`TaskIdSource` 为 `@FunctionalInterface next()` + `random()`（生产 UUID.randomUUID；测试 `SequenceTaskIds`）。

### 服务与运行时（store）

- **`TaskServiceImpl implements api.core.TaskService`** 7 个冻结方法；构造 `(TaskRuntime)` 或 `(ScopeId, TaskStorePort, Ticker, MainThread, java.time.Clock, DiagnosticSink[, TaskIdSource[, TaskKindRegistry]])`；`runtime()`/`registerDriver(driver)` 供装配。内部默认自建 `TaskKindRegistry`；P014 也可自行构造/持有共享 `TaskKindRegistry` 并在构造时注入（不暴露内部可变 registry getter，避免绕过主线程守卫）。把 `TaskRuleException` 映射为 `TaskOutcome(false, taskId, action, 当前state或DRAFT, exception.revision, TaskFailure)`；null id/action/spec 的 NPE 与主线程违例不被吞；不调用 driver 回调。
- **`create(spec)`**：主线程+非 blocked；kind 已注册、参数限长否则 `001`（taskId=null/rev0/无保存）；`parent` 必须在本 PLAYER 文档且非终态否则 `005`（taskId=parent；跨 scope 等同不存在）；新确定性/随机新 id（重复 id→001），六 tick 初值=当前 `Ticker.tick()`，progress `(0,-1,"")`、DRAFT、failure/active/wait 空、rev=1；入父组/根组尾，组 rev+1，非根父 task rev+1+updatedAtTick；新任务自己的组 rev0；一次 save；成功 `(true,id,CREATE,DRAFT,1,null)`。
- **`apply(id,action,expectedRevision)`**：`CREATE/REORDER→003`；未知→`002`（outcome id/state DRAFT/rev0）；CAS 不匹配→WARN `RTS-CORE-004` 诊断 + `004`，无副作用；READY+START 幂等接受不写不加 rev；其余按状态表，成功 rev+1/stateSinceTick=tick/updatedAtTick=tick/离开 WAITING 清 wait 字段，ACK 清 failure；CANCEL 对目标及全部非终态后代级联 CANCELLED（逐任务 rev+1、stateSince/updated tick、清 failure/wait，保留 active/progress/lastProgress），父 WAITING 仅置 wakeRequested=true（不改父 TaskView revision）；一次持久化→`(true,id,action,target,newRev,null)`。
- **`reorder(parentOrNull,ordered,expectedRevision)`**：parent 非空须存在否则002；`ordered` 必须恰好当前组成员无重复/漏/多/空，否则005；组 CAS 不匹配→004+WARN；同序接受且不写不增 rev；异序组 rev+1，非根父任务 rev+1/updated tick；根可用 taskId=null、state=DRAFT 占位，非根返回父当前状态和父 taskId、revision=新组 rev；一次持久化。
- **`find/list/rootGroup/group`**：主线程、不可变快照；`find` 缺失 Optional.empty；`list(TaskFilter)` 按根先序 DFS 排队序过滤 states（空=不限）/kind/parent/topLevelOnly；`TaskFilter` 自身拒绝 parent+topLevelOnly（IAE）；`rootGroup()` 恒返回根组；`group(未知)` 返回 `(id,[],0)`。
- **`TaskRuntime implements LedgerTaskLookup`** 并是内部迁移唯一入口：`exists`、`scopeOf`（存在返回注入的 PLAYER scope，缺失 empty）、`isDirectParentChild`（child.spec.parent==parent 且都存在）、`state`（缺失 null）；`TaskRuntime.registerDriver/driver`（均主线程守卫；构造可注入外部 `TaskKindRegistry` 供 P014 注册）。内部 seam：`enterRunning` 仅 READY→RUNNING；`enterWaiting` 仅 RUNNING、非空 reason、wakeAt≥0→WAITING；`wake` 仅 WAITING→RUNNING；`reportProgress` 非终态、校验由 `TaskProgress` + 同值 no-op（不写不加 rev），否则 rev+1+lastProgressTick/updated tick；`setActiveInstruction` 仅 RUNNING 且当前无在途、非空→rev+1；`clearActiveInstruction` 仅非终态且 id 精确匹配当前在途，否则 `007`；`completeTask` RUNNING/WAITING、无在途(008)、无非终态直接子(005)→COMPLETED；`failTask` RUNNING/WAITING、无在途(008)→FAILED+取消非终态后代+父唤醒；`needsAttention` RUNNING/WAITING/PAUSED+failure非空→NEEDS_ATTENTION（保留 active、清 wait）；`finishRecovery` 仅 RECOVERING+无在途(008)，false→PAUSED(failure清空)，true→NEEDS_ATTENTION（显式 failure 优先，否则使用记录加载保留的 failure；两者皆无→001）；`failRecovery` RECOVERING+无在途→FAILED+级联取消+父唤醒；`facts` 缺失002；`storeStatus`。内部非法迁移/非法参数无副作用抛 `TaskRuleException`：状态类003、在途008、错指令007、缺任务002；内部 seam 的 id/failure/progress/reason 为 null 映射 `001 invalid-spec`（带可空 taskId 与已有记录 revision），`setActiveInstruction` 的 null instruction/非 RUNNING/已有在途→`006`，`clearActiveInstruction` null/错 id/终态→`007`（不再以 NPE 作为内部 seam 参数错误；公开 TaskService 的 null spec/id/action/reorder list 仍按契约 NPE）。不调用 driver/不改指令对象/不自动重试。
- **唤醒**：子任务因 complete/fail/failRecovery/CANCEL/级联进入终态，仅其直接父处于 WAITING 且 `wakeRequested=false` 时置 true 并更新父 updatedAtTick，父状态仍 WAITING、父 TaskView revision 不变；不自动 RUNNING，须显式 `wake`；父非 WAITING 不改。
- **`TaskKindRegistry`**：LinkedHashMap kind→driver；重复 kind、同一 driver 实例重复注册、`driver.kind()!=kind`、null 抛 `IllegalArgumentException`/NPE，原值不变；注册不触发任何回调。
- **`DataStoreTaskStore implements TaskStorePort`**：仅接受 `ScopeId.kind()==PLAYER`（否则 IAE）；key=`new DataKey(scope, DataKey.NO_DIMENSION, "tasks", "tasks")`，`DataStore.handle(key, new TaskDocumentCodec())`；不 list/read/write 文件、不 recover/delete、不调 driver；`DataStoreException`（加载/保存）映射 `TaskRuleException(016,"persist-failed",args.data.code)`。
- **`TaskStorePort`**：`Optional<StoredTasks> load()`、`String save(TaskDocument,String expectedChecksum)`；`StoredTasks(doc,checksum)` 非空校验。`TaskStoreStatus(blocked,code,messageKey)` 校验 blocked 必带非空 code/key，健康状态两者 null。
- **`TaskDocumentCodec implements Codec<TaskDocument>`（dataVersion=1）**：只使用 `api.data.Json`/Codec，无 Gson；对象字段名与冻结 record 组件一致；严格精确键集（未知/缺失→DataCodecException 带 `$...` 路径）、类型（只接受 Json.Str/Num/Bool/Nil/Obj/Arr）、整数 exact range、枚举、UUID 格式、nullable 位置、失败字段结构；随后 `TaskDocument` 全量引用/组/环/终态父不变量；encode/decode 往返等值，无写盘。

### 持久化/fail-closed/诊断

- **加载**：构造主线程断言后 `store.load()`；空→空文档（根组 rev0）checksum=null；有值→文档先由模型/Codec 严格校验，随后**仅内存派生**：所有非终态（DRAFT/READY/RUNNING/WAITING/PAUSED/NEEDS_ATTENTION/RECOVERING）→`RECOVERING`、rev+1、stateSinceTick/updatedAtTick=当前 Ticker.tick()、清 wait/wake 字段；保留 createdAt、lastProgressTick、progress、activeInstruction、已存 failure、终态记录、组顺序/rev；任何非法结构由校验抛错→blocked。checksum 保持原持久值，不写盘，raw 文件字节不变。
- **写入**：每次操作在完整新文档/新 maps 上完成→`store.save(next, lastLoadOrSaveChecksum)` 成功返回新 checksum 后才替换内存 document/checksum；保存抛任何 RuntimeException→内存与 checksum 完整回滚、置 `TaskStoreStatus.blocked(true,"RTS-CORE-016","rts.core.task.store-blocked")`、发且仅发一条 ERROR `RTS-CORE-016`，之后写操作全部 `016/store-blocked` 不再调用 store/不再重复诊断；find/list 仍读回滚后的内存；load blocked 时内存为空、groups 根空。不自动重试/覆盖/删除/恢复；不调用 P009 recover。
- **诊断**：`moduleId="core"`、`operationId=taskId.canonical()`（无 task 时 null）、`sessionId="task"`、`seq=0`、`atMs=注入 Clock.millis()`；保存/加载错误 Severity.ERROR reason `RTS-CORE-016`；CAS 冲突 Severity.WARN reason `RTS-CORE-004`。fields 仅允许 `taskId/code/revision/tick/state` 及底层 `data.code`（P018 §4 指定的来源码）；不含 params/title/args/异常文本/路径/玩家名；`code` 为 `RTS-CORE-016/004`，`tick`=Ticker 当前 tick，revision 为当前/失败前旧 rev；诊断 sink 自身抛 RuntimeException 被吞，不阻断后续持久化或 diagnosis。
- **checksum 派生适配（P009 缺口）**：P009 `StoreHandle.load()` 只返回解码值，不暴露 checksum；`DataStoreTaskStore.load()` 对已加载文档经 P009 public `EnvelopeCodec.encode/decode`（固定合法时间、同一 `TaskDocumentCodec`/kind/scope）从 canonical payload 重算并取 checksum。真实 P009 测试证明：重启派生 RECOVERING 后仍以原 checksum 为 expectedChecksum 成功真实 CAS save；未读/写私有文件或 P009 内部状态。若未来 P009 提供带 checksum 的 load 可替换此小段。
- **FAIL_CLOSED**：坏 JSON/未知字段/错误类型/枚举/越界/重复 id/组-parent 不一致/悬空/非法序/过新 dataVersion 等均由 P009/Codec 变 `RTS-DATA-*`→adapter/运行期 blocked；P009 自身对其存储域的隔离/诊断由 P009 负责（共享 sink 时可能同时看到 P009 的 RTS-DATA 诊断与 P018 的 RTS-CORE-016 诊断）；P018 不再写同一 key。

## 验证证据

> 环境：年糕 TEMP ASCII 镜像 + ASCII `GRADLE_USER_HOME`，JDK25 daemon/Azul JDK17 工具链；不改 shared worktree 外其他包。未实机、未打包、未递增 VERSION。

| 验证 | 结果 |
|---|---|
| `.\gradlew.bat compileRtsCoreJava --console=plain --no-watch-fs` | `BUILD SUCCESSFUL`（生产 16 文件编译） |
| `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.task.*" --console=plain --no-watch-fs` | **BUILD SUCCESSFUL in 22s；22/22 PASSED**（Lifecycle 5、GroupOrder 4、Persistence 7、Recovery 6；0 failed/error/skipped） |
| `.\gradlew.bat compileRtsCoreJava r2Check --console=plain --no-watch-fs`（最终 rebase `2a46c1e` 后整树） | **BUILD SUCCESSFUL in 1m43s**；`rtsPureTest` **381/381 PASSED**（集成基线 359 + P018 22；96 个纯测试 XML 套件 failures/errors/skipped 全 0）；`r2Test` **29/29**（9 个 XML 套件：P029 world 23、P143 migrate 3、ScaffoldMc 1、McTestKit 2）；总 **410/410**，0 failed/error/skipped |
| 生产红线扫描（model+store 16 文件） | 0 命中：无 MC/Forge/LWJGL/旧包/Gson/`java.io.File`/`java.nio.file`/`Files`/线程/`ThreadLocal`/`java.util.concurrent`/`synchronized`/`System.out`/`Thread.sleep`/墙钟；无静态可变字段（仅枚举/常量）。测试可用 FakeStore/P013 FakeFileOps/FakeClock，不依赖真实磁盘/墙钟/随机。 |
| 语言片段 | en_US/zh_CN 各 11 行、同 11 键，仅 `rts.core.task.{invalid-spec,not-found,illegal-transition,revision-conflict,parent-child,instruction-pending,stale-instruction,recovery-failed,persist-failed,store-blocked,driver-duplicate}`，UTF-8 无 BOM。 |
| 写集 | `git diff --name-status <base>..HEAD`：仅 model 8、store 8、lang 2、测试 9（4类+testkit5）、docs 交接/README；无其它改动。 |

### P018 §6 边界表覆盖映射

| # | 实现/测试证据 |
|---:|---|
| 1 create 合法/非法 | `TaskLifecycleTest.createAndApplyTransitions...`（root rev1/DRAFT/组尾/父 rev1）；`createValidatesKindParamsAndParentAndNeverInvokesDriver`（未知 kind/33参数/超长值001无保存；缺父/终态父005、无任务无组变化；合法子追加父组尾+父rev+1）；`TaskGroupOrderTest.groupedCreation...`（根/父/祖父组顺序与rev）。 |
| 2 apply 合法/幂等/非法 | `TaskLifecycleTest.createAndApply...`（DRAFT START READY rev+1；READY 再 START 无保存无 rev；PAUSE/RESUME）；`invalidActions...`（DRAFT PAUSE/RESUME/ACK、apply CREATE/REORDER→003 无保存无副作用）；`TaskRecoveryTest.internalTransitions...`（RUNNING/WAITING/NEEDS_ATTENTION/ACK 等）。 |
| 3 未知/CAS/保存失败 | `TaskLifecycleTest.invalidActions...`（unknown task 002 输出 taskId/stateDRAFT/rev0；CAS mismatch 004 WARN 诊断字段完整、无保存无状态变化）；`TaskPersistenceTest.saveFailureRollsBack...`（016、内存/旧文档不变、blocked、后续写不再保存不再重复诊断）；`externalChecksumConflict...`（真实 DATA005→016 blocked data.code）。 |
| 4 在途/父完成/级联 | `TaskLifecycleTest.cancelCascades...`（根/子/孙全 CANCELLED、逐任务 rev+1/tick、终态动作全003）；`TaskRecoveryTest.internalTransitions...`（active 时 complete/fail→008、重复 setActive→006、错 id/终态 clear→007）；`completionFailureCascade...`（parent 有非终态子 complete→005；子A clear 后 complete；子B fail 级联 cancel grand、active 时 fail→008）；`finishRecovery...`（active 时 finish→008）。 |
| 5 子终态唤醒父 | `TaskRecoveryTest.completionFailureCascade...`（父 WAITING 下 childA complete→父 WAITING/rev不变/wake true/updated tick；显式 wake→RUNNING清 wait/flag/rev+1；READY 父面对 child2 cancel 不改；RUNNING 父面对 childB fail 不改；终态子清空后 WAITING 父可 complete）；`reloadedNeedsAttention...` 额外验证 RECOVERING 保留 failure。 |
| 6 reorder/组 CAS/同序/根父 | `TaskGroupOrderTest.reorderValidates...`（根：缺失/重复/漏/跨组/含空/错CAS→005/004 无副作用且 WARN；同序 no-op 无保存；合法逆序组 rev+1、根 taskId null/DRAFT 占位、order持久、子任务 rev 不变）；`nonRootReorder...`（非根父 taskId/父当前状态/revision=新组rev、非法005、错CAS004、同序no-op、合法后父rev+1/updated tick、子记录rev不变）。 |
| 7 group/find/list/filter | `TaskGroupOrderTest.listUsesRootFirstPreorder...`（未知 find empty/未知 group `(id,[],0)`/根先序 DFS、states/kind/parent/topLevelOnly/组合过滤、快照及子列表不可变、parent+topLevelOnly IAE）；`groupedCreation...`（空根初始 `(null,[],0)`、各组 rev）。 |
| 8 重载/恢复收尾/ACK+RESUME | `TaskRecoveryTest.loadDerivesEveryNonTerminal...`（11 状态中全部非终态→RECOVERING rev+1/stateSince50/updated50/wait清理，终态/记录不变；原 raw doc/checksum 不变且 saveCalls0；RECOVERING 仅 CANCEL accepted、START003 不保存；CANCEL后 save 用原 seed checksum）；`finishRecovery...`（finish true/false、ACK clears failure→PAUSED、RESUME→READY、failRecovery→FAILED级联+父唤醒、非 RECOVERING 003）；`reloadedNeedsAttention...`（保留 failure/active，清 active 后 finish true 使用保留 failure）。 |
| 9 activeInstruction 重载/错id/在途拦截 | `loadDerives...`（RUNNING 的 active 保留到 RECOVERING）；`reloadedNeedsAttention...`（NEEDS 的 active 重载到 RECOVERING，finish 被008拒，clear 正确 id 后才能 finish）；`internalTransitions...`（clear 错 id 007、重复 clear007、终态带 active cancel 保留且 clear007）；`completionFailureCascade...`/`finishRecovery...`（complete/fail/finish/failRecovery 有 active→008无副作用）。 |
| 10 坏存储/保存失败/冲突/内部非法迁移 | `TaskPersistenceTest.codecRoundTrips...`（往返、未知字段 `$.extra`、错误类型、过新/错误版本、未知枚举、重复ID、缺根组全部 DataCodecException）；`realP009AdapterRoundTrips...`（真实 P009 DataStoreImpl+FakeFileOps+FakeClock：PLAYER key 保存/原始字节、重启 RECOVERING 不写、派生 checksum 再真实保存成功、子级联）；`corruptFile...`（P009 隔离坏文件后 P018 blocked空、ERROR16 data.code、后续写不再调用任何 store op）；`loadFailureAndTooNew...`（001/002/006 均 blocked空/一ERROR/016写）；`saveFailure...`/`externalChecksumConflict...`；`invalidActions...` 等内部非法迁移断言无副作用。 |

### 独立只读复审

- 复审代理 `review-p018` 首轮只读审查原 `82bfa60` 及当时未提交增量，结论 **APPROVE_WITH_NITS（无阻断）**，指出 1 中 2 低：①中：`TaskDocument` 仅检查每任务放置一次，能接受脱离根的互父/自父环，导致 find 有记录而 list 为空；②低：内部 seam null 原抛 NPE 未按 TaskRuleException；③低：当时新增的 `kindRegistry()` 暴露可变注册表可绕主线程守卫。另认可真实 P009 checksum workaround 非阻断（残余风险是依赖 public EnvelopeCodec，长期建议 P009 提供带 checksum 的 load）。
- 处置（最终 rebase `2a46c1e` 后提交 `13f713d`/`ede8f41`，前身 `284a36a`/`f8067f9`、`105f06c`/`66cb9c3`）：①`TaskDocument` 根可达 DFS+visited 拒绝双节点/自父/脱离环；`TaskPersistenceTest` 新增完整 tasks/groups JSON 双节点环 codec 拒绝、双节点/自父直接构造 IAE；②全部内部 seam null 参数改 TaskRuleException（001/006/007），更新/增加断言；③移除内部 registry getter，改为构造注入外部 `TaskKindRegistry`（默认仍内部 new），测试验证共享注入与 guarded register。定向 **22/22 PASSED**，最终整树 `2a46c1e` 全绿。
- 第二轮由 `review-p018b` 只读复核当时 HEAD `f8067f9`（相同内容最终 rebase 后为 `ede8f41` 等，仅换父提交）：结论 **APPROVE**。确认根DFS/visited拒绝双节点/自父/脱离环且无误拒合法树，codec把构造异常转DataCodecException；内部null均TaskRuleException且包含id/revision语义、公开TaskService NPE保留；无返回内部可变registry的public getter，注入实例生效；未发现新阻断。

## 偏离、接缝与注意事项

1. **`NEED_SHARED_CHANGE / workaround (P018 ↔ P009)`**：`StoreHandle.load()` 不返回 checksum，而冻结 `TaskStorePort.StoredTasks(doc,checksum)` 与 P009 CAS 保存需要上次 checksum。本包未改 P009；`DataStoreTaskStore` 用 P009 public `EnvelopeCodec` 重新编码已校验文档并由 P009 解码取 canonical payload checksum。真实 P009 往返/重启后 CAS 保存已验证一致；长期可在 P009 增加带 checksum 的 load 以避免重复编码。
2. **装配归 P014/P021（不自动注册）**：P018 未自行调用 `ServiceRegistry.register`（本包不持有装配期 registry，且不新增 bootstrap 文件）。后继 P014 自行创建 `TaskKindRegistry drivers = new TaskKindRegistry()`，用 `TaskServiceImpl(scope, store, ticker, mainThread, clock, sink, ids, drivers)`（或 `TaskRuntime(..., ids, drivers)`）注入同一实例，`service.registerDriver(driver)`（内部走守卫）按需注册；以 owner `ModuleId("core")` 将 `TaskService`、`TaskRuntime`、`TaskKindRegistry`（P014 自有的 `drivers`）注册到 P008 `ServiceRegistry`，并把 `TaskRuntime` 注入 `ReservationLedgerImpl` 的 `LedgerTaskLookup`。不提供 `kindRegistry()` getter，避免外部从 runtime 拿到可变内部表绕过主线程守卫；装配期直接持用外部 registry 的主线程约束由 P014 保证。P021 用 `registerDriver/driver/enterRunning/enterWaiting/wake/reportProgress/setActiveInstruction/clearActiveInstruction/completeTask/failTask/needsAttention`；P020/P022 用对应 active/finish/failRecovery；P023 只读 `facts`；以上均未在本包外接线。
3. **`setActiveInstruction` 归属校验的签名限制**：P018 §4 seam 仅 `setActiveInstruction(TaskId, InstructionId)`，没有 `Instruction`/其 `taskId` 可供比对；本包验证任务 RUNNING、当前无 active、id 非空，无法验证 `instruction.taskId==id`（以及“本 tick 每任务至多一次”的 tick gate/全局单指令）。P020/P021 必须在调用前验证 instruction 归属与申请频率，结果按 active id 校验；P018 不替 P020 管理指令生命周期/世界动作。
4. **默认 tick 语义**：新任务 `createdAtTick=stateSinceTick=lastProgressTick=updatedAtTick=当前 Ticker.tick()`；恢复派生将 stateSince/updated 设为重启当前 tick（不要求大于旧 createdAt，避免跨会话 tick 归零误拒）。`reportProgress` 同值 no-op；组/父 revision 只在相应视图字段变化时加一；wakeRequested 只影响 TaskFacts/持久化，不影响 TaskView/rev。`list` 的“根先序”采用 DFS preorder（父先于子、根组/子组显式 queue 序）。
5. **P002 “START 入组尾”措辞**：按 P018 §9 回执说明执行——`create` 入父组/根组尾，`START` 不改变顺序；根 `reorder` TaskOutcome `taskId=null,state=DRAFT` 占位，调用方读 `rootGroup()`；非根返回父任务当前状态。请在 C01 后续明确时保持该口径。
6. **保留 failure / active**：RECOVERING 记录可内部保留 failure 与 activeInstruction（TaskRecord/TaskDocument/Codec 接受）；`TaskView` 受 P002 约束仅在 FAILED/NEEDS_ATTENTION 暴露 failure。`finishRecovery(true,failure)` 优先显式 failure；显式 null 时沿用加载保留的 failure，二者皆无→001；false 无条件清 failure 转 PAUSED。active 必须在 finish/failRecovery 前由 P020 用正确 id 清除。
7. **Codec/存储格式**：`tasks` JSON 字段与冻结 record 组件同名，nullable 用 Json.Nil；TaskDocument 必须含根组+每个任务的自己的组（叶为空组），组顺序/队列顺序原样持久化；未知/多余/缺失字段/非标准类型/坏枚举/越界/坏引用全部 fail-closed。Codec/dataVersion=1；内部格式变更须新 dataVersion，不改 P009。`TaskDocumentCodec.encode(null)` 抛 DataCodecException；测试验证 encode/decode 等值。
8. **错误/诊断**：只使用 C01 `RTS-CORE-001/002/003/004/005/006/007/008/012/016` 等既有码，不新增；`TaskRuleException.messageKey`/语言文件 11 键为本包消息锚点；P018 DiagnosticEvent 不带 messageKey 字段（遵守白名单），`data.code` 为需求明确的额外底层来源码；P009 自身在共享 sink 的诊断不在本包控制。`IllegalArgumentException`/NPE 用于明确非法 API 参数（null spec/id/action/ordered/progress/failure 等），非玩家错误。
9. **未实机/未打包**：仅纯核心/纯测试/FakeFileOps；真实存档/服务端/客户端/Forge 事件/任务恢复 UI 联调未做，由 P147/P022/P021/后续实机验收；不把 P013 `FakeFileOps` 内存测试当实机。P014/P028 等其它在途包未触碰；最终 rebase 后以最新主线基线为准。

## 回执

```text
P018 完成回执（年糕）
- 结论：DONE_WITH_CAVEAT（待总控复核合入；实现/22测试/全量门禁通过；独立复审两轮：首轮 APPROVE_WITH_NITS 3项全修，终审 APPROVE）
- 写集：model 8 + store 8 + lang 2 + 测试 9（4类+5 testkit）+ docs；无越界/无冻结 API 修改
- 验证：compileRtsCoreJava成功；core.task.* 22/22 PASSED；最终 rebase `2a46c1e` 整树 compileRtsCoreJava r2Check BUILD SUCCESSFUL 1m43s，纯测试381/381（基线359+P01822，96套件）+ r2Test29/29 =410/410，失败/错误/跳过0
- 实机：未做（纯核心；未打包/未递增版本）
- 偏离/缺口：P009 StoreHandle.load不暴露checksum的public EnvelopeCodec派生workaround；P014/P021接线未在本包自动注册；setActiveInstruction无Instruction对象不能校验taskId归属/每tick gate（P020/P021负责）；P002 START/root REORDER占位按P018 §9口径；其余见上
- 未解决：无包内契约阻塞；P009 checksum workaround/P014接线/P020 active归属等外部接缝按上披露；等待总控复核合入
```

## 给后继

- **P014**：装配 TaskServiceImpl/TaskRuntime/TaskKindRegistry（见上）；构造时 owner core；每 tick 由调度入口调用 runtime/service 方法；不绕过 TaskRuntime 写 TaskRecord；读取 `storeStatus()` 决定 fail-closed。
- **P020/P021/P022/P023/P024**：P021 负责 AUTO+ControlLease 后才 `enterRunning`、driver 回调/TaskContext 实现与指令归属；P020 管 activeInstruction（set 前确保 RUNNING/无在途且 instruction.taskId==taskId，每 tick 申请 ≤1；clear 用精确 id，COMMIT/UNCERTAIN 先持久化），P022 清理后 finishRecovery/failRecovery 并提供已保留或新的 failure；P023 只读 facts；P024 只读 rootGroup/group 队列顺序，经 service reorder 写；均不直接改 model/store 状态。
- **总控复核**：请检查 `DataStoreTaskStore` checksum workaround 是否接受；若接受可直接合入并让 P014 后续接线；若不接受需 P009 增加 load-with-checksum 或授权跨包小修（当前未改 P009）。

## 调度器接缝补丁授权（2026-12-24 21:24，总控裁决 P021 BLOCKED）

- 年糕在 P021 只读核验确认：P021 §2/§4 冻结的 `TaskSchedulePort` 所需 `bindContext`/`WaitInfo`/`markRunning`/`markWaitingWoken`/`markPaused`/`markNeedsAttention`/`markRecovering`/`deliverRecover` 等公开入口，当前已合入 P018（3e0500c）不存在，属真实 NEED_SHARED_CHANGE；P021 未写产品/测试代码。
- 总控批准 **无环方案A**：年糕另建独立 worktree/分支 `pkg/P018-scheduler-seam` 从最新主线追加 P018 addendum——在 `core.task.store` 增补调度器所需原语/上下文绑定与P018自测，**不得 import `core.sched.*`**，不改旧行为/API/P009/P012/P019/P020/P021；P021 自己定义 TaskSchedulePort/InstructionAdmission/WaitInfo 并在自身写集内新增 `TaskRuntimeScheduleAdapter` 通过P018原语/受理lambda映射，依赖方向只允许 P021→P018。先交P018 addendum给总控复核合入，P021再同步继续，禁止复制任务状态机/存储。

### P018 scheduler-seam 原语语义裁决（2026-12-24 21:32，总控对年糕 a103 三歧义点）
- **通用 CAS 口径**：`mark*` 返回 true 当且仅当本次调用真实完成状态迁移并写入；已处于目标态（PAUSED/RECOVERING）即使 rev 匹配也返回 **false、无写入/无 rev/无 driver 调用**。非法来源、不存在、rev 失配均 false 且零状态/修订/事件/诊断副作用；存储失败沿用 P018 既有 TaskRuleException/错误语义并保持内存不变，不伪装成 CAS false。driver 回调从不由 raw mark* 发起。
- **markPaused**：允许 `{READY,RUNNING,WAITING,RECOVERING}`→PAUSED（原提案漏 RECOVERING，P022 R1 后所有任务为 RECOVERING，R7 干净任务必须能落 PAUSED）。READY/RUNNING/WAITING：rev+1、时间取当前 ticker、清 wait/wake、保留 active/progress/failure、不唤醒父组、不调 driver。RECOVERING→PAUSED：**总控2026-12-24 21:35修订**——不要求旧 active 为空；成功由raw seam清除旧 activeInstruction/wait/wake与retained failure、保留progress、rev+1/ticker，不调driver（旧finishRecovery原行为不变）；失配/终态false无副作用。DRAFT/NEEDS_ATTENTION/终态/失配→false。driver.onPause/onResume 由 P021 在实际迁移成功后负责；P022 不调 driver。
- **markRecovering**：`{DRAFT,READY,RUNNING,WAITING,PAUSED,NEEDS_ATTENTION}`→RECOVERING；rev+1、stateSince=updated=当前ticker、清 wait/wake、保留 activeInstruction/progress/failure、不调 driver、既有持久化路径；已 RECOVERING→false（P022 R1 本就跳过）。
- **markNeedsAttention**：来源至少 `{RUNNING,WAITING,PAUSED,RECOVERING}`。前3保持 P018 needsAttention 语义并CAS化；RECOVERING→NEEDS_ATTENTION 供 P022 R7 落位未确认任务：**不得要求旧active为空，成功时由raw seam清除旧activeInstruction/wait/wake**，保存传入failure为证据、保留progress、rev+1/ticker、不调driver；LIVE来源RUNNING/WAITING/PAUSED→NEEDS_ATTENTION仍保留active/progress并保存传入failure。理由：P022只经port.markPaused/markNeedsAttention落位、port无clearActiveInstruction，若保留旧active会使RESUME后永久拒发；旧finishRecovery/failRecovery行为不变。其余状态/失配false。
- **deliverRecover(id,report)**：对现存且状态∈`{RECOVERING,PAUSED,NEEDS_ATTENTION}` 的任务，以当前 ticker+内部空受理器（requestInstruction 恒 false）经同一 bindContext 实现调用已注册 driver.onRecover(ctx,report) 恰一次；其他状态/不存在 no-op；driver缺失抛 IllegalStateException fail-closed；driver 的 RuntimeException（及 Error 等 unchecked）原样传播供 P022 记012/落 NEEDS_ATTENTION；方法自身不改状态/修订/存储。必须同时支持 PAUSED/NEEDS_ATTENTION，因 P022 R7 后 R8 的“非终态”就是这两类。
- **TaskContext.services()**：允许新增可选构造重载注入 RtsServices，默认空实现（find→Optional.empty，require→IllegalStateException，has→false）；旧构造保持原行为，P014 装配时注入真实服务。用于 deliverRecover 的内部上下文仍禁止新指令申请。