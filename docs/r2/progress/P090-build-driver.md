# P090 · build-driver（施工任务驱动与完成验收）— 交接收口

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P006/P089/P090/P091/P096–P098/P018/P020/P021宿主接线)**
- 分支/worktree：`pkg/P090-build-driver` @ `.agents/worktrees/P090-build-driver`；开工基 `b5e479d3`（P089 merge，主线 docs `ef7d7462`），交付前 merge `rewrite-v2@ef7d7462` → `3493eaee`。代码提交：`42742052` feat、`94c6bdac` test、`3493eaee` merge、`fa0aba51` fix（P016 source rule）；docs 提交见最终回执。未自行 merge/push `rewrite-v2`。
- 精确写集：严格 P090 §3 原文 **23 新增文件** + 本交接：
  - `src/rtsArchitect/java/com/gtnhrts/rts/architect/build/driver/` **16 生产**：`package-info`、`BuildTaskDriver`、`BuildDriverImpl`、`BuildDriverEngine`、`BuildStageMachine`、`BuildStepGate`、`BuildMaterialGate`、`BuildAcceptanceGate`、`BuildAcceptanceResult`、`BuildInstructionKinds`、`BuildInstructionArgs`、`BuildInstructionFactory`、`BuildRecoveryReport`、`BuildDriverPolicy`、`BuildDriverRegistrar`、`BuildDriverDiagnostics`。
  - `src/test/java/com/gtnhrts/rts/architect/build/driver/` **5 测试类 17 @Test**：`BuildDriverStageTest`(4)、`BuildDriverPauseResumeTest`(4)、`BuildDriverPartialTest`(3)、`BuildAcceptanceTest`(3)、`BuildDriverRecoveryTest`(3)。
  - 双语 `rtslang/{en_US,zh_CN}/architect.build.driver.lang` 各 **23** 同键 UTF-8 无 BOM，前缀 `rts.architect.build.driver.*`（title/progress/waiting/failure 诊断说明；无新 UI 命令/服务端/团队）。
  - 无 API/C01/C06/P006/P018/P020/P021/P022/P057/P063/P085/P087/P088/P089/P091/P092/P096–P098/build/CI/旧码/他包修改。未打包/未安装/未实机/未启动客户端。
- 验证（fresh ASCII 镜像，JDK25，`GRADLE_USER_HOME` 离线；未改构建脚本）：
  - 定向 `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.build.driver.*" --offline --console=plain --no-watch-fs`：**5 类 / 17 tests / 0 failures / 0 errors / 0 skipped**（4+4+3+3+3）。
  - 最终整树 fresh `.\gradlew.bat r2Check --offline --console=plain --no-watch-fs`（代码与 `fa0aba51` 相同）：**BUILD SUCCESSFUL in 1m 56s**；`rtsPureTest` **315 XML / 1335 tests / 0 fail/0 err/0 skip**；`r2Test` **268 XML / 1252 tests / 0 fail/0 err/0 skip**；合计 **2587 PASSED / 0 FAILED / 0 ERROR / 0 SKIPPED**（基线 2570 + P090 17）。P016 ArchUnit/语言配对/源规则全绿；P090 各套件全绿。
  - 静态：生产无 MC/Forge/LWJGL/AE2/LP/Gson/旧代码/rtsAutomation/rtsUi/IO/file/network/time/线程/Random/System.out/err；无世界写入/开窗/点击/放置/拆除/容器/库存/NBT/执行 handler 调用。无 `.asMap(` 生产或测试调用（P016 GSON-02 启发式）；`asMap()` 方法保留，生产用同义 `toMap()`，测试用反射验证 `asMap` 存在。

## 实现边界与行为

- **冻结指令面**：`BuildInstructionKinds` 仅 `build.place/build.replace/build.configure/build.remove/build.wire`（P090 唯一来源；`VERIFY` 是回读步骤，不产指令，`of(VERIFY)` 抛 IAE）。`BuildInstructionArgs` 恰 8 键 `orderId/planId/planHash/stageIndex/stepIndex/stepKind/worldRevision/cellsDigest`，`parse` 严格键集合/数值/文本校验，`asMap`/`toMap` 不可变；`cellsDigest` 为长度前缀规范串（target/action/expectedBlockId/expectedMeta/expectedConfig 排序）SHA-256 小写 hex。`BuildInstructionFactory.create` 走 `TaskContext.newInstructionId`，`InstructionPolicy.world(timeout,false)`；`BuildDriverPolicy` 2 次重试/20 tick 退避，超时 `min(2400,100+20*max(1,cells.size()))`。**不执行指令/handler/放置**。
- **BuildTaskDriver / BuildDriverEngine**：`BuildTaskDriver.kind()=BuildTaskKinds.BUILD`，委托单实例引擎。`ServiceOrderPort` 直接薄委托真实 P089 `BuildWorkOrderService.find/findByPlan/restore/reevaluate/replan/ensureProduction/consumeClaims/releaseClaims/claimsOf/currentModel`；不重定义 P089 `WorkOrder`/stage/need/claim。引擎态全部为实例 `Map<TaskId,RunState>`，无 static/线程/墙钟/数字随机/持久化。
  - `onStart`：取 `spec.params.orderId`，`find` 否则 `restore`；调用 `reevaluate` 确保当前模型属于本单；缺/`stale`→fail `RTS-BLD-035`；`ensureProduction`；失败（含 P073 binding 缺失→P089 `RTS-BLD-033`）→fail 033，不造子任务/不绕过。有 needs 且 stages 非空→`WAITING_MATERIAL`，否则 `DISPATCHING`；进度 total 为可执行格（不含投影 `ALREADY_MATCHED` 格）；等待时 `ctx.await`，不写世界。
  - `onTick`：同 tick 仅一次（`lastTick`），在途时直接等结果；每次重新 `reevaluate`。若 world/order revision 或 planId/planHash 变化→调 P089 `replan`（旧 035 由 P089 记录），重置到新阶段/新 orderHash 继续，不重放旧步骤；replan 失败/仍 stale→035。否则 stale→035。随后按当前 stage/step 顺序执行（不跳阶段）：`BuildStepGate`→`BuildMaterialGate`（`AVAILABLE` 先 `consumeClaims` 后重新取 claims；`PENDING` 等待；`LOST`/无有效 claim→`ensureProduction` 重开，仍无则 fail033；未知等待）；就绪才建 `Instruction` 经 `ctx.requestInstruction`（一次仅一条，拒绝则下 tick 重试不置 inFlight）；`VERIFY` 不建指令，直接 `BuildAcceptanceGate.verifyStep` 回读。阶段/步骤完成仅按回读/验收。
  - `onInstructionResult`：仅接受与在途 `instructionId` 匹配结果（不匹配只诊断、不清在途）；`RUN` 保持；证据必须回带同组 8 键且值相同，缺失/不符→`uncertain=true`/await，不重放、不解除在途、不判完成；`COMPLETED` 后必须 `BuildAcceptanceGate.verifyStep` 世界回读通过才计格/推进（`PARTIAL`/`COMPLETED` 回执本身不充当验收）；`PARTIAL` 只按世界回读新增确认的可执行格计进度（不计已匹配格/不超步格数），调 P089 `replan` 重置到新阶段/新计划继续，不丢已确认计数；`FAILED` 最多重试 2 次并按 20 tick 退避，第 3 次失败 fail `RTS-BLD-034`；`CANCELLED` 停、不 complete；`UNCERTAIN` 置 uncertain/await，NEEDS_ATTENTION 留给 P021/P020，驱动不判完成、不重放。
  - `onResume`：重新 `reevaluate`；world/order revision 或 plan 身份变化→`replan` 再继续，不重放；仍 stale→035；在途未决时保留在同一步骤等待其结果（不另发），恢复后读世界+新投影再检查。`onPause` 只停新派发、不撤回已发；`onCancel` 停新动作、调 P089 `releaseClaims`（已交付/消费由 P089 保留），不继续新指令。`onRecover` **只读** `find/restore`+`reevaluate`+世界回读（`BuildAcceptanceGate` 对当前订单 stages 逐 step 验证）输出 `BuildRecoveryReport(orderId,confirmedCells,remainingCells,uncertainSteps,stale,evidence)`；不调用 `requestInstruction`、不点击/不重放/不自动完成，不持久化报告（内存 `lastRecoveryReport` 仅查询）。
  - 进度 `TaskProgress.done` 只计验收/确认的可执行格（不含 ALREADY_MATCHED），total 为可执行格；每次 `reportProgress` 使用冻结 detailKey。`ctx.complete()` 仅在所有阶段完成、无在途、`BuildAcceptanceGate.verifyFormation` 通过（或 structures 为空）、order 非 stale 后；`BuildStageMachine` 拒绝非法迁移，ACCEPTED 只能经 STAGE_DONE。
- **门禁/验收**：
  - `BuildStepGate`：order stale/projection stale/缺模型/planId/hash 不符/revision 变/维度不符/缺 projection cell→拒绝/035/015；`BLOCKED`/`OUT_OF_RANGE` 映射实际 code（017/018/016/032/019 等，OUT_OF_RANGE 用 BUILD_BLOCKED 032）；CHUNK_UNLOADED 或 `world.chunkLoaded=false`→wait `RTS-BLD-016`；配置不符→019。不读库存/不写世界；实际读世界只读 `BuildWorldView`。
  - `BuildMaterialGate`：按订单 `ProductionNeed` 对 claims 逐 key 核对；累计 `consumedAmount` 达到 need 才视为已覆盖；有 `AVAILABLE` 且 actually delivered→要求先 consume；有 `PENDING`→等待；无有效可用/未覆盖（含 LOST/RELEASED/空 claim）→033 blocked 交引擎重开/失败；`materialKnown=false`/stale fail-closed。不扣库存，只调用 P089 `consumeClaims`。
  - `BuildAcceptanceGate`：逐格 `ALREADY_MATCHED` 跳过可执行/确认；其他实际读 `world.chunkLoaded`、`blockAt.blockId/meta/machineId`；WIRE 以 `cableIdAt` 非空及 `connectionsAt`（expectedConfig 有 `connections` 时比对）验收，负载只记 `wire-load-unverified` 证据、不伪 VERIFIED；非 WIRE expectedConfig 除 `machineId` 外无法从 `BuildWorldView` 读取→fail-closed `RTS-BLD-032 config-unreadable`（不失冒充配置验收）；FORMATION 仅由注入 `FormationVerifier.verify(spec,site,copyIndex,world)` 决定 `FORMED` 才通过；INCOMPLETE→`RTS-BLD-012/013` 依据 issue code、UNKNOWN→014；不缓存成功；多 copy 逐 copy 核验。
- **BuildDriverImpl**：`tick(planId)` 经 P089 `findByPlan` 找当前订单→引擎状态按该 task 推进（幂等）；`pause/cancel(planId)` 只经 P018 `TaskService.find/apply(PAUSE/CANCEL, currentRevision)`，不直接改任务，不绕过，不重复终态；无自行回滚/重放。
- **BuildDriverRegistrar**：`install(RtsContext)` 取 `ctx.services().find(TaskKindRegistry.class)` 注册 `BuildTaskKinds.BUILD`→`BuildTaskDriver`（真实 `rtsCore` registry），并 best-effort `ServiceRegistry.register(BuildDriver.class, impl, moduleId)`；缺 registry/注册冲突捕获并诊断，不建模块/线程/网络/服务端；`uninstall()` 只能丢弃本实例引用，实际 registry 无 unregister 接口。组装需宿主注入 `BuildWorkOrderService`、`PlanSource`、`BuildWorldView`、`FormationVerifier`、`TaskService`。
- **BuildDriverDiagnostics**：`DiagnosticSink` 适配；实例 seq/字段白名单截断；稳定码/证据字段，不使用文案做控制流；`atMs=0`（无墙钟），无 sink 为 noop。

## 边界覆盖（P090 §7）

| # | 场景 | 覆盖 |
|---:|---|---|
| 1 | 多阶段/依赖/一在途/验收推进 | `BuildDriverStageTest.multiStage...`（stage0 1 指令、同 tick 去重、回读后 stage1，最后 complete/formation） |
| 2 | 缺料 PENDING/AVAILABLE/LOST/未知 | `BuildDriverStageTest.materialGateWaits...`；engine onTick consume/reopen 路径与 `BuildDriverPartialTest` |
| 3 | COMPLETED 回执但世界不符 | `BuildAcceptanceTest.completedReceiptWithoutMatchingWorld...`（fail032，不 complete）；`wire...`（load unverified 仅证据）；`formationIncomplete...`（fail012） |
| 4 | PARTIAL/世界 revision 变化→replan 旧 035 | `BuildDriverPartialTest.partialCounts...`（世界回读 1 格→replan→新 planId 指令→complete）；`onTickRevisionChangeReplans...` |
| 5 | 暂停/恢复/取消/不重放 | `BuildDriverPauseResumeTest` 4 测：暂停停派发；在途暂停恢复不重放；取消 releaseClaims 不 complete；world revision 变更 resume→replan 新计划 |
| 6 | 重启/UNCERTAIN/RECOVERING只读 | `BuildDriverRecoveryTest.recoverIsReadOnly...`（restore/reevaluate/世界回读、report uncertain、不发指令/不 complete）；`staleOrderFails035...`；UNCERTAIN/证据不符实现为 await/不重放（无真实 P020/P022 映射，见 caveat） |
| 7 | 保护 017/018、跨维015、未加载016、目标陈旧019、035 | `BuildDriverStageTest.stepGate...`（017/032/015/016/035）；`BuildAcceptanceTest` formation/readback；`recovery.staleOrder...` |
| 8 | 验收/线缆/多方块/失败重试 | `BuildAcceptanceTest` 3 测；`BuildDriverPartialTest.failedInstructionRetries...`（2次后退避20，第3次 fail034）；WIRE 负载 UNVERIFIED 证据；无真实多方块/线缆执行实现 |

## Caveats / 缺口 / 未解决

1. **P089 WorkOrder 不携带 plan/site/cells**：P090 §4 的 `BuildInstructionFactory.create(TaskContext,WorkOrder,BuildStage,BuildStep)` 需要 `BuildPlan`/`BuildStep`/`BuildSite`，但 P089 `WorkOrder` 没有 `BuildPlan`/`BuildSite`/step cells。§3 内新增 neutral `BuildDriverEngine.PlanSource`（`plan(WorkOrder)`/`site(WorkOrder)`）注入当前不可变 `BuildPlan/BuildSite`，真实宿主由 runtime/P081/P087 提供；未改 P089。真实 P089 `BuildWorkOrderContext` 无 structures 源→service 生成 WorkOrder `structures` 为空，故真实 service 路径 `verifyFormation` 无结构可验（no-structures 视为通过）；纯层/引擎用带 `StructureSpec` 的 WorkOrder 在 `BuildAcceptanceTest` 验证 `FORMED` 门禁。真实非空 structures 的 P089→P090 装配缺口记 `NEED_SHARED_CHANGE(P084/P089/P090)`；不伪全构造。
2. **P006 BuildWorldView 无 config 读取 API**：`BuildAcceptanceGate` 可验 blockId/meta/machineId 和 WIRE cable/connections；非 WIRE 其它 expectedConfig 无法回读（未新增/修改 API）→ fail-closed `RTS-BLD-032 config-unreadable`，真实 CONFIGURE 配置不匹配的精确验收需 P006/P090 共享扩充，记 `NEED_SHARED_CHANGE(P006/P090)`。WIRE 负载 `UNVERIFIED` 只证据，不当成功/失败。
3. **真实执行器/handler 未落盘**：P091/P092/P096–P098 的 `build.place/replace/configure/remove/wire` handler 与本包冻结 `BuildInstructionKinds/Args` 的注册/回带证据协议需后继提供；当前真实宿主若未注册，P021/P020 将无 handler/等待/`RTS-CORE-017`，P090 不绕过指令直接改世界，不写执行器。真实 P018/P020/P021 scheduler、P017/P009 持久化/恢复、P088 渲染源接线均未端到端。
4. **未实机/未真实验证**：R2 5 类 17 测全用 fake `OrderPort`（不构造真实 P089 `BuildWorkOrderService`）、fake `PlanSource`/`BuildWorldView`/`FormationVerifier`/`TaskContext`/`DiagnosticSink`；没有真实世界、真实 P089 service、真实 P018 TaskService/P020/P021、真实 handler/指令执行/放置/拆除/开箱/库存/多方块/线缆验证，也未打包/装mod/启动客户端。`BLOCKED_MC_TEST_HARNESS`；不冒充实机。
5. **P073 生产绑定缺失**：`onStart` 捕获 P089 `ensureProduction` 的 `MaterialProductionBlockedException(RTS-BLD-033 binding-missing)` 并 fail 033；不造生产 child/driver，不调用 deliverClaim。真实 P073 绑定接线 `NEED_SHARED_CHANGE(P073/P089/P090)`。
6. **恢复/重连语义限制**：`onRecover` 只读世界回读当前 stages 汇总 confirmed/remaining，查询 `lastRecoveryReport` 仅实例内存，不持久化；restore/replan 依赖宿主 P089 runtime 提供新 plan/planId/hash，`onRecover` 不触发 replan、不完成；`onTick/onResume` 只根据 `world.revision`/order revision/plan 身份变化触发 P089 replan，不在驱动内重算计划；P020 `RecoveryReport` 中的 tasksToPause/uncertain 处置不由本包执行（由 P021/P022 接线）。无真实重启 E2E。
7. **P091/P098 协作细节**：`cellsDigest` 哈希覆盖 target/action/expectedBlockId/expectedMeta/expectedConfig（非源坐标/角色/组），P091 handler 必须用同算法/同字段回带；当前实现无独立 P091 校验。`VERIFY` 不产指令直接回读；`BuildInstructionArgs.stepKind` 为穷举枚举名大写；`toMap()` 为 `asMap()` 等价别名，因 P016 源规则把生产/测试中的 `.asMap(` 误判为 Gson JsonObject.asMap（Gson 2.2.4 无该方法）——保留 API `asMap()` 并用反射测试存在，生产/测试调用改用 `toMap()`。
8. **断言/覆盖边界**：`BuildDriverImpl` 的 `pause/cancel` 实际只调用注入 TaskService `find/apply(PAUSE/CANCEL,currentRevision)`，`tick` 依实例已绑定 TaskContext；`BuildDriverRegistrar` 仅 best-effort `TaskKindRegistry`/`ServiceRegistry` 安装并捕获拒/重，`uninstall` 不能反注册 core registry；`BuildDriverDiagnostics.atMs=0`；这些适配/注册器由编译和静态门验证而非真实宿主测试；无 independent reviewer/未实机/未打包。未新增任何 RTS 码/任务 kind 外协议/API。

## 给后继

- P091/P092/P096–P098：以 `BuildInstructionKinds` 五 kind 注册 handler；解析 `BuildInstructionArgs`，按 `orderId+stageIndex+stepIndex` 从 P089 取 step/plan 复核 `planHash/cellsDigest/worldRevision`，结果 evidence 必须回带同组字段；不匹配由 P090 丢弃/uncertain，不重放。P103 读 `BuildAcceptanceResult`/`BuildRecoveryReport`/诊断。
- P110/P112：经 `BuildDriver`/`TaskService` 做暂停/取消/查询，不绕过 TaskService 改状态。
- 真实托管装配需同时提供 P089 service、PlanSource（P081/P087/runtime）、BuildWorldView、FormationVerifier、TaskService；真实 P006 config API/非空 P089 structures/真实 P018 P020 P021 host 为共享后续缺口。
