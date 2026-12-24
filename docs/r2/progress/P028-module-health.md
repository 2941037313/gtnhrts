# P028 · 模块管理、降级与数据保留 — 交接

- 状态：**DONE_WITH_CAVEAT · 初版已合入 `0bea138`，独立复核整改已合入 `561cc7f`**（初版包提交 `d5e0243`/`108edfc`/`88135c3`；2026-12-24 20:11 合入；整改提交 `0810d53`/`06573dc`/`5443459`，2026-12-24 20:48 总控复核合并到最新 `rewrite-v2`。整改后独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 33s，**382 PASSED / 0 FAILED** = 纯测试353（P028由10增至14项，含新增4回归；既有 P143 后349）+ r2Test29；88个纯测试XML套件 failures/errors/skipped全0。年糕独立复核报告的4项缺口均已由豆沙修复+回归：①高阻断 requestEnable(core) 永远拒 RTS-MOD-010 不写配置/不改状态；②refreshRetention inventory.scan 返回null或refs含null fail-closed UNREADABLE/RTS-MOD-008保留数据；③quiesce后剩非终态任务但attentionTasks为空的孤儿任务拒绝禁用009；④reportRuntimeFailure/幂等禁用仅投影实际变化时递增viewRevision；顺手修 rawFields=null NPE。下方 amendments 保留，非阻断披露仍交后继接线；**年糕独立复审已确认原4项+rawFields null全部关闭、无剩余阻断（2026-12-24 21:20），P028整改复核正式关闭**。复审独立TEMP镜像: 原隔离探针5/5通过（coreEnable遍历FAILED/DISABLED/UNAVAILABLE全拒010且configWrites=[]/control.calls=[]/WARN1；null scan与null refs按RTS-MOD-008 unreadable/present/retained；nonTerminalTasks=2+attention空拒009保持ENABLED；同tick重复reportRuntimeFailure revision不变；rawFields=null安全发1条）；健康回归`Module*`14/14（DegradeQuarantine2/DisablePending4/HealthMonitor2/ManagementView3/Retention3）。非阻断备注：适配器返回attention列表须列全非终态数量，属后续适配器契约校验，不重开。未实机）
- 分支 / worktree：`pkg/P028-module-health` @ `.agents/worktrees/P028-module-health`
- 基线：`rewrite-v2` @ `4ee2e34`（含 P008/P009/P010/P026 等已合入）
- 执行者：豆沙（dsh-2）
- 实际写集：仅新增 `src/rtsCore/java/com/gtnhrts/rts/core/module/health/**` 23 文件 + `src/rtsPureTest/java/com/gtnhrts/rts/test/core/module/health/**` 10 文件（5 测试类 + 5 testkit fake）；无既有/生产其他包/构建/资源修改。
- 提交：`feat(r2-module): add health monitor, disable coordination and retention`、`test(r2-module): cover failure quarantine, pending disable and data retention`、docs 交接（以最终 git HEAD 为准）。

## 已交付类型（23 生产）

- 健康读模型：`ModuleHealthLevel{HEALTHY,DEGRADED,FAILING,STOPPED,UNAVAILABLE,FAILED,UNKNOWN}`、`ModuleHealth`（不可变，含 missing/degradedCapabilities/evidence/sinceTick/checkedAtTick/revision）、`ModuleHealthView`。
- 检查/策略：`HealthCheck`、`HealthCheckResult`（仅 HEALTHY/DEGRADED/FAILING；非健康必带 reasonCode；长度/evidence上限校验；healthy/degraded/failing 工厂）、`HealthPolicy`（阈值/窗口/诊断冷却/maxEvidence/quarantineOnThreshold；`standard()=(3,1200,1200,8,true)`）。
- 诊断/变更：`ModuleHealthDiagnostics` 只经注入 DiagnosticSink，seq=0/atMs=Clock 由 P010 sink 填充、sessionId="rts"、fields 白名单、按 module+reason+level cooldown，不携带异常文本/密钥；`ModuleHealthChange`/`ModuleHealthChangeSink` 可选投影钩子（不改 P026 总线）。
- 监控：`ModuleHealthMonitor`：`reportFailure` 失败窗口、`evaluate(statuses,checks,tick)`、`view()`、`reset(id)`。状态映射：ENABLED→按失败窗口/检查结果，DISABLED/STOPPING→STOPPED，UNAVAILABLE→UNAVAILABLE，FAILED→FAILED，DISCOVERED/LOADING→UNKNOWN；失败窗口过期裁剪；未达阈值 DEGRADED，达阈值 FAILING（policy.quarantineOnThreshold=true 时经 `ModuleHealthControl.quarantine(id,"RTS-MOD-007")` 并只触发一次、冷却内仅一条 ERROR RTS-MOD-007）；检查抛 Throwable/返回 null/超 maxEvidence 视为一次失败并隔离继续；多检查取最高严重度合并 degraded caps/evidence 并限长；相同 tick/输入/结果幂等（revision/sinceTick 稳定）；级别/状态变化才发 ModuleHealthChange 且 sink 异常隔离；DEGRADED/FAILING→HEALTHY 发 INFO 恢复诊断（RTS-MOD-007，messageKey healthRecovered）。
- 禁用协调：`PendingWork(nonTerminalTasks,intents,inFlightInstructions,unconfirmedInstructions,openWindows,cursorHeld,syntheticInputHeld)` 全非负、`hasAny/hasInFlight/hasUnsafeUiState/none`；`PendingWorkProbe.read(id,tick)`；`PendingWorkQuiescer.quiesce(id,before,tick)→QuiesceResult(remaining,attentionTasks)`；`ModuleDisableOutcome(id,accepted,state,code,messageKey,attentionTasks,dataRetained=true,restartRequired,observedAtTick)`；`ModuleDisableCoordinator.requestDisable`：core 永远拒绝 RTS-MOD-010；DISABLED 幂等接受；非 ENABLED 拒绝010；probe/quiescer 抛异常返回 RTS-MOD-009 fail-closed 不调用 disable；有 pending 先 quiesce，quiesce 后仍有在途/未确认/输入/窗口则拒绝009 保持 ENABLED、不调用 P008 disable；仅剩 NEEDS_ATTENTION 任务允许 disable，accepted=true + code=RTS-MOD-009 + attentionTasks 非空 + 仅一条诊断；空闲直接 accepted=true code=null；P008 disable 抛异常映射010；不直接调用模块生命周期、不改任务/指令、不重放。
- 数据保留：`ModuleDataRef(key,relativePath,exists,backupAvailable,quarantined,versionState)`（拒绝对/Windows/反斜杠/`..` 相对路径）；`ModuleDataInventory.scan(id)` 只读端口；`ModuleRetentionStatus` 强制 `retained=true`，unreadable/tooNew 必须 RTS-MOD-008；`ModuleRetentionService.refresh(id,tick)`：扫描异常 fail-closed 为 unreadable+dataPresent+retained；UNREADABLE/TOO_NEW refs 分别标 unreadable/tooNew 并发 RTS-MOD-008（冷却去重）；backup/quarantine→recoveryAvailable；绝不删/改/恢复/读真实文件。
- 管理门面：`ModuleManagementService` 构造 `(control,policy,sink,clock,probe,quiescer,inventory)`；`registerCheck` 防重；`onTick(tick)` 调用监控并仅视图变更时递增 revision（同 tick 幂等）；`view()` 返回不可变 `ModuleManagementView(revision,health,retention,restartRequired,observedAtTick)`；`requestDisable` 委托协调器并刷新健康；`requestEnable` 仅非 ENABLED/LOADING 写 enabled=true、成功置 restartRequired=true、重复同请求不重复写配置、FAILED/UNAVAILABLE 可请求但需重启、不热启用；配置写异常返回 RTS-MOD-006+WARN；`requestEnable(core)`/已启用返回 RTS-MOD-010；`refreshRetention(id,tick)` 只读缓存；`reportRuntimeFailure(id,code,tick)` 走监控失败窗口；`healthView()`。无 UI/线程/定时器/静态可变/直接 IO。
- testkit fake：`FakeModuleHealthControl`、`FakePendingWorkProbe`、`FakeQuiescer`、`FakeDataInventory`、`FakeSink`，只用于纯测试。

## 验证证据（独立 ASCII 镜像）

- 环境：`C:\Users\jiran\AppData\Local\Temp\dsh-AcnzbZ\wt-p028-build`（源码副本 + 物理 ASCII GRADLE_USER_HOME；JDK25 daemon，Azul JDK17 编译/测试；未改共享 worktree、未实机、未打包安装）。
- `.\gradlew.bat compileRtsCoreJava --console=plain` → **BUILD SUCCESSFUL**（生产编译通过）。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.module.health.*" --console=plain` → **BUILD SUCCESSFUL in 27s，10/10 PASSED / 0 FAILED**：`ModuleHealthMonitorTest`（2）、`ModuleDegradeQuarantineTest`（2）、`ModuleDisablePendingTest`（3）、`ModuleRetentionTest`（2）、`ModuleManagementViewTest`（1）。
- 全量 `.\gradlew.bat rtsPureTest --console=plain` → **BUILD SUCCESSFUL in 37s，251 PASSED / 0 FAILED**（含本包新增10；无回归）。
- 包覆盖：状态→健康映射/幂等/窗口过期/证据上限；失败降级→阈值熔断→quarantine 一次→RTS-MOD-007 一条→重复失败不再隔离；probe抛错/ quiesce抛错/清理后仍 in-flight 均拒绝009且不 disable；未确认任务转 attention 后允许 disable 并只报一条009；core 永不 disable；空闲 disable 无009；retention 正常/备份可恢复/隔离/UNREADABLE/TOO_NEW/扫描异常/无数据/路径穿越；门面只读视图不可变/revision单调/这不热启用/重复 enable 配置写一次/配置失败006/运行失败不改非启用状态。
- 静态边界：生产 23 文件无 MC/Forge/LWJGL/Gson/旧包/System.out/java.io.File/java.nio.file.Files/线程/静态可变；全部只在 core.module.health（不改 P008/P009/P010/P026 写集）。
- 未跑 `r2Test`/实机（P028 纯核心；P028 §8 只要求编译+纯测试）。

## 偏离、接缝与 NEED_SHARED_CHANGE（非阻断，交总控/P014/P115/P022）

1. **P014 装配/`/rts2 status` 接线位**：P014 尚未落盘（属后续包）；本包只提供 `ModuleManagementService`/`ModuleManagementView`/`onTick/reportRuntimeFailure`。后继 P014 需创建服务并注册到 RtsServices/主线程 tick、`/rts2 status` 读 `view()`，并把 `ModuleHealthControl` 适配到 P008 `ModuleRegistry`（statuses、disable(id,DisableReason.USER/HEALTH)、quarantine→P008 `reportRuntimeFailure`+释放资源策略、setEnabledConfig→ConfigService.set 并检查 ConfigUpdate.accepted，失败抛异常让门面映射 RTS-MOD-006）。**P008 的 `reportRuntimeFailure` 不直接释放资源且无 `quarantine` 方法，需 P014 适配器明确映射到报告失败/禁用；本包不修改 P008。**
2. **P026 change sink/视图修订接缝**：P026 事件总线/视图已落盘，但 P028 不 import/调用其内部写接口；提供 `ModuleHealthChangeSink` + 不可变 `ModuleHealthChange`，P014 可选用 P026 EventBus 投影；本包只维护自身只读 `ModuleHealthView`/`ModuleManagementView` revision。若要求由 P026 统一修订号，需 P014 将变更发布到 P026，本包 revision 仅作内部快照版本。**不新造共享事件类型，沿用 P026 总线由 P014 映射。**
3. **P009 模块数据盘点适配**：P009 已提供 DataStore/Backup/隔离路径，但没有按模块汇总只读 inventory 的查询；本包按 P028 定义 `ModuleDataInventory` 端口，P014/P143 适配器从 P009/模块清单装配 `ModuleDataRef`（相对路径、exists/backup/quarantine/versionState），本包不列目录/读文件/不执行 recover/delete。**未直接调用 P009 私有目录；后继适配器负责。**
4. **内部签名自定**：P028 表未逐方法冻结内部类型；`ModuleDisableCoordinator.requestDisable(id,tick)`、`ModuleManagementService` 构造/facade 方法、`ModuleHealthDiagnostics.emit`、`PendingWorkQuiescer.QuiesceResult` 等为本包定义。`ModuleHealthControl.setEnabledConfig` 为 void，失败由适配器抛异常；若需要返回 P008 `ConfigUpdate.code` 可在 P014 适配器内映射006，不需要改 P008。
5. **诊断/保留语义 caveat**：仅在达到阈值触发隔离时发 ERROR RTS-MOD-007（冷却内一条）；DEGRADED 未达阈值不刷诊断；恢复HEALTHY发 INFO RTS-MOD-007 recovered；`reportRuntimeFailure` 的 `code` 非空时用于 DEGRADED reason，但阈值隔离固定 RTS-MOD-007；`policy.quarantineOnThreshold=false` 时达阈值 FAILING 不调用 control.quarantine，且当前不发送隔离诊断（仅测试/默认 true）。`ModuleHealthDiagnostics` 不负责脱敏规则（字段白名单且调用方仅传安全模块/状态/计数）；诊断输出由 P010 sink 统一 seq/atMs/存储。`ModuleRetentionStatus.retained` 恒真由紧凑构造强制；refresh 重复调用只读且 cooldown 内不重复 RTS-MOD-008，revision 仅在内容变化（含 tick 检查时间）时递增，调用方可忽略 checkedAtTick 做幂等比较。
6. 未实机、未触及 UI/服务端/团队；不写计划/工期占位。

## 回执

```text
P028 完成回执（豆沙）
- 结论：DONE_WITH_CAVEAT（实现/编译/10项定向纯测试/全量251均通过；待总控复核合入）
- 写集：新增 core.module.health 23 生产文件 + 5 测试类 + 5 testkit fake；无越界源码/构建/资源修改
- 测试：compileRtsCoreJava BUILD SUCCESSFUL；rtsPureTest --tests core.module.health.* 10/10 PASSED；全量 rtsPureTest 251 PASSED/0 FAILED
- 实机：未做（纯核心）
- 偏离：内部签名自定；控制适配器 setEnabledConfig void失败抛异常；P026投影/ P009 inventory / P014接线为外部适配；policy.quarantineOnThreshold=false时不发隔离诊断；见上 NEED_SHARED_CHANGE 清单
- 未解决：无契约阻塞；P014/P026/P009 适配与接线待后续包落地；等待总控复核/合入/推送
- 给后继：P115 只读 ModuleManagementView，写操作仅 requestEnable/requestDisable/refreshRetention；P014 构造 ModuleManagementService 并每 tick onTick、报告运行失败、映射 health changes 到 P026；P022 对 NEEDS_ATTENTION 任务核对不重放；P115 显式恢复仍走 P009 recover
```

## 独立复核缺陷修复（2026-12-24 20:46，追加于分支 `pkg/P028-module-health`，不改写已合入历史）

年糕对 `88135c3` 做只读独立复核，现有10项测试通过但隔离探针复现4项缺口；总控要求不得带高阻断留给 P014/P115。豆沙逐项复现、修复并补回归，均在同一 P028 写集内：

1. **[高/阻断] `requestEnable(core)` 在 core 非 ENABLED/LOADING 时漏拒 → 已修**：`ModuleManagementService.requestEnable` 现在取得观测状态后、任何 ENABLED/LOADING/restart/写配置判断之前直接对 `"core".equals(id.value())` 返回 `accepted=false, code=RTS-MOD-010, messageKey=rts.core.module.coreUndeletable, restartRequired=false, dataRetained=true`，保留当前状态并只发 WARN RTS-MOD-010 诊断（fields 白名单），绝不调用 `setEnabledConfig`。回归 `ModuleManagementViewTest.coreEnableIsAlwaysDeniedWithoutConfigWriteForEveryNonEnabledState` 遍历 core=`FAILED/DISABLED/UNAVAILABLE`，断言配置写0、enabledValue null、control.calls空、状态保持、诊断1条。
2. **[中] `refreshRetention` 把 `inventory.scan` 返回 null 当无数据 → 已修**：`ModuleRetentionService.refresh` 在 try 内将 null 扫描转 `IllegalStateException`，捕获 `Throwable` 标 `scanFailed=true`；结果 `unreadable=true,dataPresent=true,recovered=false,retained=true,reasonCode=RTS-MOD-008` 并冷却发诊断。同时 refs 内 null 元素也按 unreadable+present fail-closed。回归 `ModuleRetentionTest.nullInventoryScanAndNullRefsAreUnreadableAndRetainedNotTreatedAsEmpty`；`FakeDataInventory` 新增 `returnNull` 开关/允许 null ref 测试。
3. **[中] quiescer 返回剩余非终态任务但 attentionTasks 为空被当干净禁用 → 已修**：`ModuleDisableCoordinator.requestDisable` 在 quiesce 后除 `remaining.hasInFlight()/hasUnsafeUiState()` 外，新增 `remaining.nonTerminalTasks()>0 && attention.isEmpty()` 即 fail-closed 拒绝 RTS-MOD-009（messageKey pendingUnconfirmed，保持 ENABLED，无 control.disable，报告 attention空、诊断1条 attentionCount=0）。仅剩 NEEDS_ATTENTION 且适配器明确给出非空 attentionTasks 时才允许 disable并带009。回归 `ModuleDisablePendingTest.remainingNonTerminalTasksWithoutAttentionFailClosedAsPendingUnconfirmed`。
4. **[中/低] `reportRuntimeFailure` 内容不变仍递增视图 revision → 已修并统一**：`ModuleManagementService` 新增 `refreshRevision(before)`，仅当 `health` 列表、`retention` 列表、`restartRequired`、`observedAtTick` 任一真正变化时才 `viewRevision++`；`onTick/requestDisable/requestEnable成功/refreshRetention/reportRuntimeFailure` 全部统一由投影内容变化驱动，移除无条件/手工 bump。隔离后同 tick 重复 `reportRuntimeFailure`（窗口新增被 FAILED 映射覆盖、诊断冷却、健康内容/observedAtTick不变）revision稳定；DISABLED 上重复 requestDisable 幂等 revision稳定。回归 `ModuleManagementViewTest.repeatedQuarantinedFailureAtSameTickAndDisabledRequestDoNotBumpRevisionWithoutContentChange`。
5. **[低] `ModuleHealthDiagnostics.emit` rawFields=null NPE → 顺手已修**：cooldown key 构造与字段遍历均空安全；`ModuleHealthDiagnostics.emit(...,null)` 正常发事件。已含于 retention 新回归。

修复后自验（独立 ASCII 镜像 `wt-p028-build`）：`compileRtsCoreJava` 成功；`rtsPureTest --tests "com.gtnhrts.rts.test.core.module.health.*"` **14/14 PASSED / 0 FAILED**（原10 + 回归4）；全量 `rtsPureTest` **255 PASSED / 0 FAILED**（本分支基线251 + 新回归4；主线合并后基线更大，由总控用主线重跑复核）。未实机/未打包/未跑 r2Test（无MC改动）。修复提交追加在 `88135c3` 之后（不改历史），请总控复核后合入/摘取修复提交并通知年糕复审。
