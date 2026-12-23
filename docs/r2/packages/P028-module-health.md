# P028 · 模块管理、降级与数据保留

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P028 · 模块管理、降级与数据保留 |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java；零 MC/Forge/GT/LWJGL/Gson/旧 `com.gtnhrts.*`；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P1 / W1 / W1-I |
| 顺序 / 前置 | 顺序 28；前置 P008（注册/生命周期/配置）、P009（DataStore）、P010（诊断）、P026（事件/视图） |
| 后继影响 | P014（`/rts2 status` 与状态接线）、P115（模块管理页）、P141（诊断采集）、P022（恢复核对）；本包不写这些包 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/module/health/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/module/health/**`；修改：无 |
| 完成后仓库状态 | 模块健康读模型、检查/失败窗口/降级/熔断、带在途检查的禁用与启用协调、数据保留盘点、`RTS-MOD-*` 诊断装配可纯测；不写 `registry/lifecycle/config`（P008）、不删/改数据、不建线程/事件总线 |
| 契约引用 | C07 §2–§7（M1–M7、模块状态机、`RTS-MOD-001..012`）、C01 §3/§5（`NEEDS_ATTENTION`、暂停/急停/未确认不重放）、C09 §5/§7–§9、`04` §3–§4 |
## 1. 四层边界
- **做什么**：在 `core.module.health` 提供模块健康读模型与检查接口、运行期失败窗口/降级/熔断策略、禁用与启用的管理协调（先探测在途与未确认，再经 P008 `disable`）、数据保留盘点与不可读报告、模块管理只读视图与 `RTS-MOD-*` 诊断事件装配；供 P014 状态命令与 P115 模块管理页只读消费。
- **不做什么**：不做候选校验、依赖拓扑、状态机、`onLoad/onEnable/onDisable/onUnload`、卸载逆序、配置 schema/`SecretStore`（P008）；不执行/不暂停任务、不申请指令、不开窗、不处理游标（P019–P022/P041）；不建事件总线、不写视图存储（P026）；不写诊断 sink/脱敏/轮转/导出（P010）；不直接读写磁盘或数据文件（经 P009 接口/注入端口）；不删数据/配置/密钥；不写 UI、团队或服务端。
- **以什么形式**：`com.gtnhrts.rts.core.module.health` 下的不可变 record/枚举、无状态策略类与可注入端口；时间只用 `long tick`；玩家可见文本用 `MessageKey`；无静态可变状态、无后台线程、不执行 IO。
- **做到什么程度**：`compileRtsCoreJava` 通过；P115 可只读 `ModuleManagementView` 并把启用/禁用/核对命令转给本包；P014 可在 tick 中调用 `onTick`；禁用时存在在途/未确认 → 任务转 `NEEDS_ATTENTION` 且报 `RTS-MOD-009`；健康检查/熔断/降级/数据保留/恢复路径全部有纯测试；无 UI、无服务器仍成立。
## 2. 上下文与接缝（只读）
- 只读：`02` §4/§5/§14、`04` §2–§4、`05` §4/§5、`09` ADR-11/16/17、`C07` §2–§7、`C01` §3/§5、`C09` §5/§7–§9、`P008`、`P009`、`P007`、`P003`、`index/packages.csv` 的 P028 行；不读旧代码与旧模块管理实现。
- **P008**：`ModuleRegistry`/`ModuleStatus`/`ModuleState`/`DisableReason`/`ModuleFailure` 与 `ConfigService` 归 P008；本包只经 `ModuleHealthControl` 适配器读取状态、调用 `disable(id, DisableReason.HEALTH/USER)` 与 `reportRuntimeFailure`，不复制状态机、不直接调 `onDisable`、不改配置实现；核心 `core` 不可禁用，按 P008/`RTS-MOD-010` 拒绝。
- **P009/P010/P026**：模块数据目录、备份、隔离与 `recover(...)` 归 P009；本包只消费注入的 `ModuleDataInventory` 只读盘点（键、相对路径、存在/备份/隔离/版本状态），不列目录、不读文件、不执行 `delete`，显式恢复（`RESTORE_BACKUP`/`ABANDON_AND_UNBLOCK`）只能由 P115 在玩家确认后调用 P009；诊断经 `api.diag.DiagnosticSink` 注入（只给 `reasonCode/messageKey/fields`）；事件与视图修订归 P026，健康变更交注入的 `ModuleHealthChangeSink`，不建总线/第二套修订。
- **P019–P022/P041/P014/P115**：在途与未确认事实由注入的 `PendingWorkProbe` 读取、让出/停止由注入的 `PendingWorkQuiescer` 执行（由 P014 用 P019/P020/P021/P041 适配），本包不 import 其实现、不直接改任务/指令状态；P014 的核心装配创建 `ModuleManagementService` 并挂到 `RtsServices`/主线程 tick，P115 只读 `ModuleManagementView` 并发起禁用/启用/核对。P014 早于本包落盘：若 P014 未留服务注册或 tick 接线位，按 `04 §5.4` 报 `NEED_SHARED_CHANGE`，不改 `main`/P014；P026/P009/P010 若未落盘或签名不足，同样报缺口，不新造共享类型。
## 3. 精确写集
```text
src/rtsCore/java/com/gtnhrts/rts/core/module/health/
  package-info.java  ModuleHealthLevel.java  ModuleHealth.java  ModuleHealthView.java
  HealthCheck.java  HealthCheckResult.java  HealthPolicy.java  ModuleHealthMonitor.java
  ModuleHealthControl.java  ModuleHealthChange.java  ModuleHealthChangeSink.java
  PendingWork.java  PendingWorkProbe.java  PendingWorkQuiescer.java
  ModuleDisableOutcome.java  ModuleDisableCoordinator.java
  ModuleRetentionStatus.java  ModuleDataRef.java  ModuleDataInventory.java  ModuleRetentionService.java
  ModuleHealthDiagnostics.java  ModuleManagementService.java  ModuleManagementView.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/module/health/
  ModuleHealthMonitorTest.java  ModuleDegradeQuarantineTest.java  ModuleDisablePendingTest.java
  ModuleRetentionTest.java  ModuleManagementViewTest.java
  testkit/{FakeModuleHealthControl.java,FakePendingWorkProbe.java,FakeQuiescer.java,FakeDataInventory.java,FakeSink.java}
```
- 只新增上列文件；同目录只允许新增健康/保留族小类型；不写 `core/module/registry/**`、`lifecycle/**`、`config/**`、`core/store/**`、`core/diag/**`、`core/event/**`、`core/view/**`。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P008/P009/P010/P026/P014 文件、其它源集、旧源码/旧测试、资源、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（FQCN = `com.gtnhrts.rts.core.module.health`）
引用不重定义：`core.module.registry.ModuleStatus`、`core.module.lifecycle.DisableReason`、`core.module.lifecycle.ModuleFailure`（P008）；`api.diag.DiagnosticSink/DiagnosticEvent/Severity`（P007/P010）；`api.core.TaskId`（P002）；`api.core.TaskState` 仅用于展示字段映射，不直接改。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `ModuleHealthLevel` / `ModuleHealth` | `HEALTHY, DEGRADED, FAILING, STOPPED, UNAVAILABLE, FAILED, UNKNOWN`；快照 `ModuleHealth(id, version, state, level, reasonCode, messageKey, missing, degradedCapabilities, evidence, sinceTick, checkedAtTick, revision)` | 与 `ModuleState` 并存：`ENABLED`→`HEALTHY/DEGRADED/FAILING`；`DISABLED/STOPPING`→`STOPPED`；`UNAVAILABLE`→`UNAVAILABLE`；`FAILED`→`FAILED`；`LOADING/DISCOVERED`→`UNKNOWN`；`reasonCode` 为 `RTS-MOD-*` 或空；`evidence` ≤ `maxEvidence`；集合不可变 |
| `HealthCheckResult` / `HealthCheck` | 结果 `(level, reasonCode, messageKey, degradedCapabilities, evidence)`；检查 `id()`、`appliesTo()`、`check(ModuleStatus, long tick)` | 结果只允许 `HEALTHY/DEGRADED/FAILING`，非法级别/空码/超量字段抛 `IllegalArgumentException`；检查只读、快速、不 IO/不建线程；抛异常由监视器隔离并计为失败 |
| `record HealthPolicy` | `int failureThreshold, int failureWindowTicks, int diagnosticCooldownTicks, int maxEvidence, boolean quarantineOnThreshold`；`standard()`=`3/1200/1200/8/true` | 窗口内失败次数达阈值→`FAILING` 并熔断；字段非正/`maxEvidence<1` 抛 `IllegalArgumentException`；策略值由装配方注入，不写配置键 |
| `class ModuleHealthMonitor` | `void reportFailure(ModuleId, String reasonCode, String messageKey, long tick)`；`List<ModuleHealth> evaluate(List<ModuleStatus>, List<HealthCheck>, long tick)`；`ModuleHealthView view()`；`void reset(ModuleId)`（仅测试/重启） | 内存失败窗口与检查结果；不持久化、不静态；`evaluate` 幂等（同 tick/同输入同结果）；过期失败按窗口淘汰 |
| `interface ModuleHealthControl` | `List<ModuleStatus> statuses()`；`void disable(ModuleId, DisableReason)`；`void quarantine(ModuleId, String reasonCode)`；`void setEnabledConfig(ModuleId, boolean)` | 对 P008 的窄适配；`quarantine` 走 P008 `reportRuntimeFailure`→`FAILED` 并释放资源；实现由 P014/P028 适配器提供，不写 P008 |
| `PendingWork` / `ModuleDisableOutcome` | 待办 `(nonTerminalTasks, intents, inFlightInstructions, unconfirmedInstructions, openWindows, cursorHeld, syntheticInputHeld)`、`hasAny()/hasInFlight()/hasUnsafeUiState()`；结果 `(accepted, state, code, messageKey, attentionTasks, dataRetained, restartRequired, observedAtTick)` | 待办计数全 `>=0`，只读事实不预扣/不重放；`accepted=false` 时 `code` 非空且模块状态未被本包改动；`attentionTasks` 不可变；`restartRequired` 仅在启用配置变更后为真 |
| `record ModuleRetentionStatus` | `ModuleId id, boolean dataPresent, boolean unreadable, boolean tooNew, boolean recoveryAvailable, boolean retained, List<ModuleDataRef> refs, String reasonCode, long checkedAtTick`；`hasData()` | 只读盘点；`retained` 恒真（本包从不删除）；`unreadable/tooNew` 时 `reasonCode=RTS-MOD-008`；`refs` 只含相对路径，不含绝对路径/地址 |
| `class ModuleManagementService` | `void onTick(long tick)`；`ModuleManagementView view()`；`ModuleDisableOutcome requestDisable(ModuleId, long tick)`；`ModuleDisableOutcome requestEnable(ModuleId, long tick)`；`ModuleRetentionStatus refreshRetention(ModuleId, long tick)`；`void reportRuntimeFailure(ModuleId, String code, long tick)` | 管理层唯一入口；不抛领域异常；返回值+诊断表达拒绝；由 P014/P115 调用 |
## 5. 实现规格
- **状态**：健康监视器为每模块保存失败时间戳窗口、最近检查结果、当前级别与 `sinceTick`；`evaluate` 按 `ModuleState` 映射级别，再合并失败窗口与检查结果（`FAILING > DEGRADED > HEALTHY`；`STOPPED/UNAVAILABLE/FAILED/UNKNOWN` 覆盖为对应级别）。达阈值且 `quarantineOnThreshold=true` 时级别 `FAILING` 并经 `ModuleHealthControl.quarantine(id, RTS-MOD-007)` 使模块 `FAILED`；不自动重试、不自动重新启用。`DISABLED/FAILED/UNAVAILABLE` 不实例化、不加载类、不注册/触发任何东西。禁用后数据保留；重新启用只改配置并 `restartRequired=true`，运行期绝不加载实例；重启后由 P014 正常安装并重新评估，旧 `NEEDS_ATTENTION` 任务由 P022 核对，不自动开工。
- **输入/输出**：输入=`ModuleStatus` 列表（P008）、`HealthCheck` 列表、失败信号、`PendingWork` 探测、`ModuleDataInventory` 盘点、`tick`；输出=`ModuleHealth`/`ModuleManagementView`/`ModuleDisableOutcome`/`ModuleRetentionStatus` 与 `DiagnosticEvent`（经 P010 sink）。不写任务/数据/配置（启用配置除外，经 `ModuleHealthControl.setEnabledConfig`）。`view()` 每次返回不可变快照并带递增 revision（仅本包视图修订，不冒充 P026 修订）。
- **禁用协调**：`requestDisable` 顺序=①参数与 `core` 校验（`core`→拒绝，`RTS-MOD-010`，无副作用）②`PendingWorkProbe`（抛异常→fail-closed：`accepted=false`+`RTS-MOD-009`，不动模块）③`hasAny` 时调用 `PendingWorkQuiescer`（停新指令、取消 INTENT、让出合成输入/游标/窗口；未确认 RUN 保持并记 `NEEDS_ATTENTION`）④复测 `PendingWork`：仍 `hasInFlight()`→拒绝 `RTS-MOD-009`，保持原状态；仅剩 `NEEDS_ATTENTION` 任务/数据→允许继续 ⑤`ModuleHealthControl.disable(id, USER)` ⑥返回 `accepted=true`、新状态、`dataRetained=true`；若曾存在未确认，`code=RTS-MOD-009`、`attentionTasks` 列出并只报 1 条诊断。禁用在 `DISABLED` 上幂等返回 `accepted=true`、不重复诊断。`requestEnable` 只对非 `ENABLED/LOADING` 状态写 `enabled=true`，返回 `accepted=true, restartRequired=true`，状态不变；写配置失败→`accepted=false`+`RTS-MOD-006` 且状态不变。
- **错误码（不新增）**：仅用 C07 `RTS-MOD-*`：`001` 描述符非法、`002` 前置不满足、`003` 可选模组缺失、`004` 安装失败、`005` API 不兼容、`006` 配置/schema 失败、`007` 运行期失败/健康熔断、`008` 模块数据不可读/过新、`009` 禁用时仍有在途/未确认、`010` 注册/越权或禁用必需 `core` 被拒、`011` 资源缺失回退、`012` 必需 `core` 失败。P008 已给的 `reasonCode` 原样透传；本包只对自身检查/禁用/保留/诊断产生的 `007/008/009/010` 记账。非法参数（空 id、负 tick、非法 `HealthCheckResult`）抛 `IllegalArgumentException`，不记玩家错误。
- **线程/幂等/诊断**：`onTick`、`evaluate`、`reportRuntimeFailure`、`requestDisable/requestEnable`、`refreshRetention`、`view()` 全部 `@MainThread`，由 P014 的 tick/命令入口调用；检查与探测必须快速、无阻塞、无网络/磁盘；数据盘点如较重由 P009/P014 预先采集为不可变快照，本包只消费；不建线程/定时器、不 sleep、不把可变对象跨线程共享；`HealthCheck`/端口实现由装配方保证线程归属。同 tick 重复 `onTick` 不重复迁移/诊断；同一 `(moduleId, reasonCode, level)` 在 `diagnosticCooldownTicks` 内只发 1 条；级别变化才发诊断，`HEALTHY` 恢复发 INFO 1 条；`reportRuntimeFailure` 每次调用计 1 次失败，达阈值后继续调用不再重复熔断/诊断；`refreshRetention` 幂等只读；`requestDisable` 在 `DISABLED` 幂等；`requestEnable` 重复写同值幂等。诊断字段仅 `moduleId/state/level/reason/check/failureCount/attentionCount/dataRefs/unreadable/tooNew`，不含 token/地址/聊天/坐标/异常文本；`DiagnosticEvent.seq=0` 交 P010 分配，`atMs` 用注入 `java.time.Clock`；不写日志文件。
## 6. 边界条件表（8 条）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 默认关/用户禁用模块 | 仅 `DISABLED/STOPPED`；无实例/线程/监听；`retention` 报告已有数据且 `retained=true`；不写该模块数据；无错误诊断 | `ModuleManagementViewTest`、`ModuleRetentionTest` |
| 3 | 窗口内失败达阈值 | 级别 `FAILING`→`quarantine`→`FAILED`（`RTS-MOD-007` 仅 1 条）；其它模块与核心继续；不自动重试；数据保留 | `ModuleDegradeQuarantineTest` |
| 6 | 禁用时指令在途/未确认 | 先 quiesce：停新动作、取消 INTENT、让出输入/游标；未确认→`NEEDS_ATTENTION`；复测无在途后 `disable`；`RTS-MOD-009`+`attentionTasks`；不重放/不回滚已发生动作 | `ModuleDisablePendingTest` |
| 7 | 禁用时 quiesce 拒绝/超时/仍 `hasInFlight` | `accepted=false`、`RTS-MOD-009`；模块保持原状态（不半禁用）；数据保留；核对后可再次请求 | `ModuleDisablePendingTest` |
| 8 | 探测端口抛异常/超时 | fail-closed：拒绝禁用、`RTS-MOD-009`、不改状态；不把“探测失败”当“无在途” | `ModuleDisablePendingTest` |
| 9 | 请求禁用 `core` | 拒绝 `RTS-MOD-010`；状态/配置/实例不变；其它模块不受影响 | `ModuleManagementViewTest` |
| 10 | 请求启用已禁用/失败/不可用模块 | 只写启用配置；`accepted=true, restartRequired=true`；状态不变、不加载类/实例；写失败→`RTS-MOD-006` 且无半写 | `ModuleManagementViewTest` |
| 11 | 模块数据不可读/过新/损坏 | `retention` 标 `unreadable/tooNew=true`、`reasonCode=RTS-MOD-008`；不覆盖/不删除/不自动 `recover`；仅 P115 确认后走 P009；原件与备份保留 | `ModuleRetentionTest` |
## 7. 施工步骤
1. 核对 P008/P009/P010/P026 落盘接口与 C07/C09/C01；先确定 `ModuleHealthControl`/`PendingWorkProbe`/`PendingWorkQuiescer`/`ModuleDataInventory`/`ModuleHealthChangeSink` 五个端口的适配边界，不改这些包。
2. 写 `ModuleHealthLevel`/`ModuleHealth`/`ModuleHealthView`/`HealthCheck(Result)`/`HealthPolicy`/`ModuleHealthMonitor`；先测状态映射、失败窗口、降级/熔断与检查异常隔离。
3. 写 `PendingWork*`/`ModuleDisableOutcome`/`ModuleDisableCoordinator`、`ModuleDataRef`/`ModuleDataInventory`/`ModuleRetentionStatus`/`ModuleRetentionService`；覆盖在途、未确认、quiesce/探测失败、`core` 拒绝、幂等与只读盘点（不执行恢复/删除）。
4. 写 `ModuleHealthDiagnostics`/`ModuleManagementService`/`ModuleManagementView`/`ModuleHealthChange*` 并接 P010 sink/P026 change sink；用 fake 端口与固定 tick 跑纯测试、静态检查，记录命令与通过数后提交 PR；缺口/冲突写回执，不自行改契约。
## 8. 验证命令（可复制）
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.module.health.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\module\health -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|java\.io\.|java\.nio\.file"
```
期望：均 `BUILD SUCCESSFUL`；5 个测试类全通过、0 failed；`rtsPureTest` classpath 无 MC；最后一条无匹配（无 MC/Forge/旧代码/直接磁盘 IO）。本包不跑 `r2Test`/实机（纯核心，无运行面）；真实模块页/状态命令由 P115/P014 实机验证。
## 9. GitHub 交付
- 分支 `pkg/P028-module-health`（从含 P008/P009/P010/P026 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-module): add module health, degradation and retention`、`test(r2-module): cover failure quarantine, pending disable and data retention`；不合并、不 force push。
- PR 标题 `[P028] 模块管理、降级与数据保留`；标签 `r2` `wave-1` `priority-p1` `module-core`；里程碑 `R2 W1`。
- 正文按 `04` §5.2：写集；健康级别/失败窗口/熔断/禁用/启用/保留规则与 `RTS-MOD-*` 映射；与 P008/P009/P010/P026/P014/P115 的接缝；`ModuleHealthControl` 对 P008 `reportRuntimeFailure/disable` 的调用与缺口；纯测试输出；未实机；偏离/未解决。
## 10. 红线与回执
- 红线：只写 §3；不实现/改 P008 状态机与配置、不写 `registry/lifecycle/config`；不删/改/覆盖任何模块数据、不自动 `recover`；不重放/回滚世界动作，不自动开始旧任务；不建线程/定时器/静态可变状态；不把异常文本当玩家文案；不写 UI/团队/服务端/网络；不写占位选择、不写工期；不改契约/他人写集。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决；`NEED_SHARED_CHANGE` 清单：① P014 未留 `ModuleManagementService` 装配/`/rts2 status` 接线位；② P026 未提供 change sink/视图修订接缝；③ P009 无模块数据盘点/`recover` 只读查询；④ P008 的 `reportRuntimeFailure` 不释放模块资源或 `DisableReason` 签名不符。给后继：P115 只读 `ModuleManagementView` 并调用 `requestEnable/requestDisable/refreshRetention`；P014 在启动装配与 tick 调用 `onTick`，并将 `ModuleHealthChange` 投给 P026；P022 核对 `NEEDS_ATTENTION` 任务，不依赖本包内部类型。
