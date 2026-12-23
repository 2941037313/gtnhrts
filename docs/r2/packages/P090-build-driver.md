# P090 · 施工任务驱动与完成验收

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P090 / build-driver |
| 模块 / 源集 | `rtsArchitect`（任务驱动/验收；MC/Forge classpath）；不写 `rtsArchCore`/`rtsApi`；**不写执行器 P091** |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-E（前置 P018、P020、P021、P089；后继 P091、P103、P110/P112、P147） |
| 写集 | 新增 `architect/build/driver/**`（16）、`rtsArchitect` 测试（5）、`architect.build.driver.lang`（2），逐文件见 §3 |
| 完成后仓库状态 | `architect.build` 任务可阶段推进：材料门禁→逐指令（P020）→世界回读/成型验收→下一阶段；暂停/恢复/取消/部分完成/恢复只读核对可无头测试；不执行放置/点击/开窗/扣库存；实机未声称 |
| 引用不重定义 | `BuildPlan`/`BuildStep`/`BuildDriver`/`BuildWorldView`/`FormationVerifier`/`StructureSpec`/`BuildStepKind` 取 `api.build`；`TaskDriver`/`TaskContext`/`Instruction`/`InstructionPolicy`/`InstructionResult`/`InstructionStatus`/`TaskId`/`TaskKind`/`TaskService`/`TaskProgress`/`TaskFailure` 取 `api.core`；`WorkOrder`/`BuildWorkOrderService`/`BuildTaskKinds` 取 P089；`ProjectionModel`/`ProjectionDeriver` 取 P087；`SupplyClaim`/`ReservationLedger` 取 `api.ledger`；不定义执行器/handler/指令协议/规划类型 |

## 1. 四层边界
| 层 | 本包职责 | 禁止 |
|---|---|---|
| 契约（只读） | 实现 C01 `TaskDriver`、C06 `BuildDriver`；消费 `Instruction`/`InstructionResult`、P089 `WorkOrder`、P087 投影、P085 `FormationVerifier` | 改/增 `api.*`、C06/C01 类型/错误码；新增任务/指令 kind 以外的协议；把驱动逻辑写进 API |
| 纯决策（architect 内可无头） | `BuildStageMachine`/`BuildStepGate`/`BuildMaterialGate`/`BuildAcceptanceGate`/`BuildDriverPolicy`/`BuildRecoveryReport`/`BuildAcceptanceResult`：阶段/门禁/重试/验收/部分判定 | 读世界/执行器/点击/开窗/容器/库存；MC 实体渲染；写计划/工单 |
| MC/适配 | `BuildTaskDriver`/`BuildDriverImpl`/`BuildDriverEngine`/`BuildInstructionFactory`/`BuildDriverRegistrar`/`BuildDriverDiagnostics`：经 `TaskContext` 提交指令、读世界回读、调 `FormationVerifier`、注册驱动 | 直接改世界/放置/拆除/扣料/预留；执行指令（归 P091）；重放未确认；绕过任务/指令账本；建新模块/网络/服务端 |
| 测试 | `r2Test` 无头 5 类：假 `TaskContext`/假指令执行/假 `BuildWorldView`/假 `FormationVerifier`/假 P089 服务 | 真世界/真放置/真机器/GUI 冒充实机；墙钟/随机/静态缓存 |

## 2. 上下文
- 契约：C06 §4.4–§4.6（计划唯一权威、每次动作前复核目标/身份/保护/维度/区块/预期、重试 ≤2 退避 20 超限 `034`、部分完成按新 revision 重算 `035`、放完/投影 DONE≠成型、`FORMED` 只由 `FormationVerifier`、保护 `017/018`、跨维 `015`、未加载 `016`、目标 `019`）；C01（`TaskDriver` 回调、`requestInstruction` 仅 RUNNING 且本 tick 无在途、`UNCERTAIN` 不重放、完成仅无在途指令）；C06 §4.9（MM 只读不在此）；P089 `WorkOrder`/`BuildWorkOrderService`（阶段/材料/claim/重规划/恢复）；P087（派发前重查）；P085（成型验收）；P022（恢复）；**接缝**：P091 注册 `build.place/build.replace/build.configure/build.remove` handler，P096–P098 注册 `build.wire` handler，均以本包 `BuildInstructionKinds`/`BuildInstructionArgs` 为唯一来源；P091 不在此包，P090 不直接执行；P103 消费进度/验收/失败/证据；P110/P112 只经 `BuildDriver`/`TaskService` 控制；P089 提供 `find/restore/reevaluate/replan/ensureProduction/consumeClaims/releaseClaims/claimsOf`；不读旧 `ProjectionManager`/旧施工研究长文。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/build/driver/{package-info,BuildTaskDriver,BuildDriverImpl,BuildDriverEngine,BuildStageMachine,BuildStepGate,BuildMaterialGate,BuildAcceptanceGate,BuildAcceptanceResult,BuildInstructionKinds,BuildInstructionArgs,BuildInstructionFactory,BuildRecoveryReport,BuildDriverPolicy,BuildDriverRegistrar,BuildDriverDiagnostics}.java
src/test/java/com/gtnhrts/rts/architect/build/driver/{BuildDriverStageTest,BuildDriverPauseResumeTest,BuildDriverPartialTest,BuildAcceptanceTest,BuildDriverRecoveryTest}.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/architect.build.driver.lang
```
- 共 23 个新文件（16 生产 + 5 测试 + 2 语言）；**禁止**：改 C06/C01/P006/P018/P020/P021/P022/P085/P087/P088/P089/P091、`api.*`、build/CI、旧代码/旧测试/其它 docs；不写放置/拆除/点击/开窗/容器/库存/BE/NBT；不写规划/阶段拆分/claim 创建（归 P089）；不建静态缓存/线程/模块/团队/服务端。

## 4. 契约与类型
```java
final class BuildInstructionKinds { static final String PLACE="build.place", REPLACE="build.replace", CONFIGURE="build.configure", REMOVE="build.remove", WIRE="build.wire"; static String of(BuildStepKind kind); } // P090 冻结；P091/P096–P098 handler 唯一来源
record BuildInstructionArgs(String orderId, String planId, String planHash, int stageIndex, int stepIndex, String stepKind, long worldRevision, String cellsDigest) { Map<String,String> asMap(); static BuildInstructionArgs parse(Map<String,String>); } // 只引用，不内联格/坐标/密钥
final class BuildInstructionFactory { Instruction create(TaskContext ctx, WorkOrder order, BuildStage stage, BuildStep step); } // InstructionPolicy.world(timeout, false)
final class BuildDriverPolicy { static final int MAX_STEP_RETRIES = BuildDriver.MAX_STEP_RETRIES; static final int STEP_RETRY_BACKOFF_TICKS = BuildDriver.STEP_RETRY_BACKOFF_TICKS; static int timeoutTicks(BuildStep step); } // 2/20；timeout=100+20*max(1,cells)，上限 2400
record BuildAcceptanceResult(boolean accepted, int verifiedCells, int remainingCells, List<GridPos> failedCells, String code, String evidence) {} // BuildRecoveryReport(orderId,confirmedCells,remainingCells,uncertainSteps,stale,evidence)
final class BuildStageMachine { /* IDLE→WAITING_MATERIAL→DISPATCHING→AWAITING_RESULT→VERIFYING→STAGE_DONE→…→ACCEPTED|FAILED|CANCELLED；仅允许迁移，非法→诊断 */ }
final class BuildStepGate { /* 派发前：order/stale/revision/维度/区块/保护/占用/目标/材料就绪；不通过不提交 */ }
final class BuildMaterialGate { /* 缺料：PENDING 等待；AVAILABLE→consumeClaims；LOST/子任务失败→033；未知→等待 */ }
final class BuildAcceptanceGate { /* COMPLETED 仅前提；世界回读逐格；WIRE connectionsAt；VERIFY；多方块 FORM；产出 AcceptanceResult */ }
final class BuildTaskDriver implements TaskDriver { /* kind=BuildTaskKinds.BUILD；onStart/onTick/onInstructionResult/onPause/onResume/onCancel/onRecover */ }
final class BuildDriverImpl implements BuildDriver { void tick(String planId); void pause(String planId); void cancel(String planId); } // 经 TaskService/TaskContext，不绕过
final class BuildDriverEngine { /* 每任务运行态：stage/step/retry/backoff/verified/lastTick/orderHash；实例态，无静态 */ }
final class BuildDriverRegistrar { void install(RtsContext ctx); void uninstall(); } // 注册 TaskDriver(architect.build)+BuildDriver 服务；不建模块；BuildDriverDiagnostics：DiagnosticSink 适配，带 orderId/stage/step/code/证据，不用文案做判断
```
- **唯一冻结面**：`BuildInstructionKinds`（5 kind）与 `BuildInstructionArgs`（8 键）由本包冻结；handler 按 `kind()` 注册，以 `orderId+stageIndex+stepIndex` 从 P089 取格并校验 `planHash/cellsDigest/worldRevision`，不符→`RTS-BLD-035` 不动作；`cellsDigest` 为 step 格（target/expected/action）长度前缀+SHA-256；结果 `evidence` 必须回带同组字段，缺失/不匹配→丢弃并诊断。
- **状态/进度**：`TaskProgress.done` 只计“指令确认+世界回读/成型确认”的格；`total`=可执行格（含已匹配？不含，已匹配不计进度）；`detailKey` 用语言键；`task.complete()` 仅在无在途指令、全部阶段/格验收通过、多方块 `FORMED`、新 revision 下 `stale=false` 且无 `BLOCKED/OUT_OF_RANGE` 时调用；`PARTIAL`/`UNCERTAIN`/`UNKNOWN` 永不判完成。

## 5. 实现规格
1. **启动/加载**：`BuildTaskDriver.onStart` 读 `spec.params().get("orderId")`；经 `BuildWorkOrderService.find`/`restore(params)` 得 `WorkOrder`；找不到/`stale`→`fail(TaskFailure(RTS-BLD-035,...))`；`ensureProduction` 建缺料生产链；置阶段为 `WAITING_MATERIAL`（有 `ProductionNeed`/待消费 claim）或 `DISPATCHING`；不写世界。
2. **阶段/指令推进**：`onTick` 每 tick 至多一次（`BuildDriverEngine.lastTick` 去重）：若在途指令→等 `onInstructionResult`；否则 `reevaluate` 重取投影，`BuildStepGate` 复核 `worldRevision/维度/区块/保护/占用/目标/材料`，未过→等待/失败（`015/016/017/018/019/032/033/035`）；`BuildMaterialGate` 对 `AVAILABLE` claim 先 `consumeClaims`、`PENDING` 等待不派发、`LOST`/子任务失败→缺料重开 `033`；就绪→`BuildInstructionFactory` 建 `Instruction`（per step；`WIRE` 用 `build.wire`；`VERIFY` 不建指令，直接回读）→`ctx.requestInstruction`；`false`→本 tick 等待；无在途时不得重复申请。
3. **结果处理**：`onInstructionResult` 校验 `instructionId/taskId` 与 `evidence`（§4）；`COMPLETED`→`BuildAcceptanceGate` 世界回读（blockId+meta+expectedConfig/machineId、区块已加载；WIRE：`connectionsAt` 等连接位确认，负载 `UNVERIFIED` 只记证据不当失败/成功）；`PARTIAL`→只计已确认格，剩余格交 P089 `replan`/`reevaluate`（新 `planId/planHash/orderHash`，旧 `035`）；`FAILED`→重试 ≤2、退避 20 tick，超限 `fail(RTS-BLD-034)`；`CANCELLED`→停止；`UNCERTAIN`→不重试/不重放，等 P020/P022 reconcile，任务转 `NEEDS_ATTENTION`（由 P021 映射），驱动不判完成。
4. **暂停/恢复/取消/恢复核对**：`onPause` 停发新指令，在途由 P021 安全收尾/取消，不撤回已发生；`onResume` 重读世界、`reevaluate`，revision 变→P089 `replan` 后从剩余阶段继续，不重放未确认；`onCancel` 停发新指令、不撤回，调 P089 `releaseClaims`，已交付/已消费不处理；`onRecover` 只读：`restore`+`reevaluate`+世界回读，输出 `BuildRecoveryReport`（confirmed/remaining/uncertain/stale），不发指令/不点击/不重放，`UNCERTAIN` 留 P020/P022。
5. **验收/完成**：每 step 以 `BuildAcceptanceGate` 通过才推进；全部 step 完成后对 `order.structures()` 每份按 `plan.array` 的 `copies` 逐 copy 调 `FormationVerifier.verify(spec, site, copyIndex, view)`：仅 `FORMED` 通过；`INCOMPLETE`→`012/013`、`UNKNOWN`→`014` 均不判完成、不缓存成功；最终须 `stale=false`、无 `BLOCKED/OUT_OF_RANGE`、revision 一致；通过→`ctx.complete()`；否则 `fail` 带码/证据；`BuildDriverImpl.tick/pause/cancel` 只做同一引擎的幂等 tick 与 `TaskService.apply(PAUSE/CANCEL)`，不绕过任务/指令；`BuildDriverRegistrar.install` 在 `TaskKindRegistry` 注册 `architect.build`、在 `ServiceRegistry` 注册 `BuildDriver`、绑定 P089 服务与 `FormationVerifier`（未绑定→登记诊断，不绕过指令执行）。

## 6. 算法预置
- **阶段**：阶段顺序执行、不跳阶段；每阶段前材料/保护/世界门禁；一次仅 1 条在途指令；阶段内按 step 顺序；step 通过“指令确认+回读”才推进；阶段失败/等待不误报完成。
- **指令**：kind/args 唯一来源，`cellsDigest` 绑定计划快照；结果证据校验；`UNCERTAIN` 不重试；`FAILED` ≤2/退避 20/超限 `034`；`VERIFY` 只回读；`WIRE` 负载未核实只记 `UNVERIFIED`。
- **暂停/恢复/部分/验收**：暂停只停新动作；在途安全收尾/取消；恢复必重读世界+重投影，revision 变即重规划（新计划/旧 `035`）；不重放、不自动回滚、不丢已确认格；PARTIAL/世界变化只计已确认格并重算剩余；`complete` 必须回读+多方块 `FORMED`+新 revision 全通过；`INCOMPLETE/UNKNOWN`/部分/未确认不算成功；进度只计已确认+已验收。

## 7. 边界表（8 条）
| # | 边界输入 | 必须结果 | 错误码 | 对应测试 |
|---|---|---|---|---|
| 1 | 多阶段/依赖/阶段内多 step | 逐阶段推进、不跳阶段；每阶段材料/保护/世界门禁；一次 1 在途；step 验收后推进 | — | `BuildDriverStageTest` |
| 2 | 缺料/claim `PENDING`/`AVAILABLE`/`LOST`、未知库存 | `PENDING` 等待不派发不扣料；`AVAILABLE` 派发前 `consumeClaims`；`LOST`/子任务失败→`033` 重开；未知等待 | 033 | `BuildDriverStageTest` |
| 3 | 指令 `COMPLETED` 但回读不符/目标被换/配置不符 | 不推进、不计完成；按 `019/032` 停止/重读/重规划；回执不充当验收 | 019/032 | `BuildAcceptanceTest` |
| 4 | `PARTIAL`/世界变化/保护变化 | 只计已确认格；新 revision 重算剩余（P089 `replan`，新 plan/orderHash，旧 `035`）；保护变立即停/重查；不重放旧步骤 | 035/017/018 | `BuildDriverPartialTest` |
| 5 | 暂停/恢复/取消 | 暂停停发新指令、在途安全收尾；恢复重读世界+重投影，变则重规划；取消停新动作、不撤回、不自动重放 | — | `BuildDriverPauseResumeTest` |
| 6 | 重启/`UNCERTAIN`/`RECOVERING` | 只读 `restore`+`reevaluate`+回读；不点击/不发指令/不重放；`UNCERTAIN`→`NEEDS_ATTENTION`；报告 confirmed/remaining/uncertain；旧计划 `035` 重算 | 035 | `BuildDriverRecoveryTest` |
| 7 | 保护 `DENY`/`UNKNOWN`、跨维、未加载、目标陈旧 | 每次派发前重查；`DENY/UNKNOWN`→停（`017/018`）；跨维 `015`；未加载 `016` 等待/拒绝；目标变 `019`；工作区/名单非保护 | 015/016/017/018/019 | `BuildDriverStageTest` |
| 8 | 验收：普通格/线缆/多方块/失败重试 | 世界回读 + 多方块 `FORMED` 才通过；`INCOMPLETE/UNKNOWN` 不算成功不缓存；WIRE 负载 `UNVERIFIED` 只记证据；重试 ≤2 退避 20 超限 `034`；取消不撤回 | 012/013/014/026/034 | `BuildAcceptanceTest`、`BuildDriverStageTest` |

## 8. 施工步骤
1. 建包与 `BuildInstructionKinds/Args/Factory`、`BuildDriverPolicy`、`BuildStageMachine`、`BuildStepGate`、`BuildMaterialGate`、`BuildAcceptanceGate`、`BuildAcceptanceResult`、`BuildRecoveryReport`；先写 5 个无头测试（假 `TaskContext`/假世界/假 `FormationVerifier`/假 P089 服务，必要时接真实 P018/P020 内存实现）。
2. 落 `BuildDriverEngine`、`BuildTaskDriver`、`BuildDriverImpl`、`BuildDriverDiagnostics`、`BuildDriverRegistrar`（注册 `architect.build` TaskDriver + `BuildDriver` 服务；不建模块）；接 P089 `BuildWorkOrderService` 的 `find/restore/reevaluate/replan/ensureProduction/consumeClaims/releaseClaims/claimsOf`；加 `architect.build.driver.lang` 双语键（`rts.architect.build.driver.title/progress.*/waiting.*/failure.*/error.*`，成对同键 UTF-8 无 BOM）；跑 §9；核对无放置/点击/开窗/库存/重放代码；不实机。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.build.driver.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；5 个无头测试 0 failed/0 skipped；`r2Check` 静态门通过；测试用假 handler/假世界/假 verifier/假 P089，不启动客户端/真实放置/真机器；真实 `build.*` handler 由 P091/P096–P098 注册后由 P147 实机验证。若工作目录含非 ASCII 字符导致 Gradle 失败，按 `04 §3.1` 改用纯 ASCII 工作副本/映射路径重跑并记录。

## 10. GitHub 交付
分支 `pkg/P090-build-driver`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-build): drive build stages with instruction gates and readback acceptance`；PR 标题 `[P090] 施工任务驱动与完成验收`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04 §5.2` 写 23 文件、阶段/指令/暂停恢复/部分/验收口径、与 P018/P020/P021/P085/P087/P089/P091 接缝、零执行器/零世界写证据；不合并、不 force push。

## 11. 红线与回执
- 红线：只写 §3 的 23 文件；不写放置/拆除/替换/配置/线缆执行器/handler/点击/开窗/容器/库存/BE/NBT；不改 `api.*`、C06、P018/P020/P021/P022/P085/P087/P088/P089/P091、build/CI/旧代码/旧测试/其它 docs；不新增 `RTS-BLD-*` 码；不重放 `UNCERTAIN`、不把 `COMPLETED`/`PARTIAL`/投影 DONE/放完当验收；不绕过 `TaskService`/`Instruction` 直接改任务/世界；不建静态缓存/线程/模块/团队/服务端；不自动回滚已发生拆除/改动。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 23 文件；§9 命令与通过数；未实机（无头 5 类 + 编译）；偏离/未解决：① **CONTRACT-GAP**：`build.place/build.replace/build.configure/build.remove/build.wire` handler 与结果证据协议由本包冻结，须由 P091/P092/P096–P098 以 `BuildInstructionKinds/Args` 注册并回带证据；handler 缺位时任务等待/`NEEDS_ATTENTION`（`RTS-CORE-017` 由 P020 报），P090 不绕过指令直接改世界；② `architect` 模块装配（P103/模块入口）须调 `BuildDriverRegistrar.install(ctx)`；未装配则 `architect.build` kind 未注册、任务创建被 P018 拒（`RTS-CORE-001`），本包不定义模块/不改 P014；③ 依赖 P089 服务方法与本包 `BuildInstructionArgs` 的 `cellsDigest` 由 P091 解析校验（orderId/stageIndex/stepIndex）；④ `FormationVerifier` 由 P085 提供；`UNKNOWN` 不缓存成功；`WIRE` 负载 `UNVERIFIED` 仅记证据；⑤ 真实客户端/实机验收由 P147 记录。
- 给后继：P091/P092/P096–P098 用 `BuildInstructionKinds`/`BuildInstructionArgs` 注册 handler、从 P089 按 orderId/stage/step 取格并校验 digest/planHash；P103 消费 `BuildAcceptanceResult`/`BuildRecoveryReport`/诊断；P110/P112 只经 `BuildDriver`/`TaskService` 暂停/取消/查询；`UNCERTAIN`/`UNKNOWN` 一律不判成功、不自动重放。
