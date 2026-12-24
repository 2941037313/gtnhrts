# P028 · 模块管理、降级与数据保留 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `0bea138`**（包分支 `d5e0243`/`108edfc`/`88135c3`；2026-12-24 20:11 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 1m32s，**285 PASSED / 0 FAILED** = 纯测试282（含 P028新增10 + 既有P015后272）+ r2Test3；75个纯测试XML套件 failures/errors/skipped全0，与豆沙分支全量251/0（其基线241+P02810）及定向10/10一致无回归；下方内部签名/后续接线披露保留，非阻断）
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
