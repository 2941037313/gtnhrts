# P089 · 施工工单、阶段与材料生产衔接

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P089 / build-plan |
| 模块 / 源集 | `rtsArchCore`（纯工单/阶段/材料计划）+ `rtsArchitect`（任务/生产/账本衔接适配）；不新增 `rtsApi` |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-E（前置 P057、P064、P081、P086；后继 P090/P091/P103/P112） |
| 写集 | 新增 `archcore/build/plan/**`（15）、`architect/build/plan/**`（8）、`rtsPureTest`（4）、`rtsArchitect` 测试（2）、`architect.build.plan.lang`（2），逐文件见 §3 |
| 完成后仓库状态 | 由 `BuildPlan`+`ProjectionModel` 产出不可变 `WorkOrder`（阶段/材料/缺料/生产 need）；幂等创建生产子任务与 `SupplyClaim`（PENDING）；不扣库存/不写世界/不执行生产；纯+无头测试可验 |
| 引用不重定义 | `BuildPlan`/`BuildSite`/`BuildStep`/`PlacementCell`/`StructureSpec`/`BuildPlanner` 取 `api.build`；`ProjectionModel`/`ProjectionRequest`/`ProjectionDeriver` 取 P087；`Goal`/`Plan`/`PlanService` 取 `api.plan`；`TaskId`/`TaskKind`/`TaskSpec`/`TaskService`/`CancelToken` 取 `api.core`；`SupplyClaim`/`ReservationLedger` 取 `api.ledger`；`Blueprint`/`GridPos`/`Severity` 取 `api.blueprint`；`ItemKey` 取 `api.resource`；不定义配方/规划/任务/指令/账本类型 |

## 1. 四层边界
| 层 | 本包职责 | 禁止 |
|---|---|---|
| 契约（只读） | 消费 C06 `BuildPlan`/`ProjectionState`、P087 模型、C04 `Goal`/`Plan`、C01 任务、C02 `SupplyClaim`；不改 API/C06 | 改/增 `api.*`、C06/C04/C01/C02 类型/错误码；把工单/阶段逻辑写进 API |
| 纯实现 | `archcore.build.plan.*`：拓扑层/区域/阶段拆分、材料缺口、生产 need、工单哈希；纯 JDK | 读世界/库存/任务/账本；MC/Forge/GT/Gson/旧代码；写执行/生产/驱动逻辑 |
| MC/适配 | `architect.build.plan.*`：`WorkOrderRuntime` 装配、建 build task、建生产子任务+claim、消费/释放 claim、恢复与对账 | 直接扣库存/写世界/NBT/开窗/点击；装配 `PlanRequest`/调求解器/`PlanService.submit`；执行生产/放置；建新模块/网络/服务端 |
| 测试 | 纯 4 类（阶段/材料/生产 need/确定性）+ `r2Test` 2 类（服务/生产衔接，假 runtime/假任务/假账本） | 真世界/真生产/真库存冒充实机；墙钟/随机/静态缓存 |

## 2. 上下文
- 契约：C06 §4.4–§4.6（计划唯一权威、缺料 `033`、保护/占用、部分完成重算 `035`、拆除不撤回）；P087 `ProjectionModel`（状态/材料口径/`materialKnown`/`modelHash`）；P081 `BuildPlan`（`steps` DAG、`materialCost`、`CellAction`）；P086 安全（投影 `BLOCKED`/占用/延后）；C04 `Goal`/`Plan`/`PlanService`；C02 `SupplyClaim`/`ReservationLedger`；C01 `TaskService`；C05 生产队列/驱动（经 `MaterialProductionBinding` 衔接）；**接缝**：P081 供 `BuildPlan`/`BuildPlanner`；P086/P087/P029 供投影与安全输入（`WorkOrderRuntime`）；P064 `PlanService`、P057 求解在**生产子任务内**由 P073 调用，P089 不装配 `PlanRequest`、不消费 `Plan`；P073/P065 经 `MaterialProductionBinding` 提供子任务 kind/参数/claim 交付；P088 渲染只读：`BuildWorkOrderService` 实现 `ProjectionRenderSource.currentModel()`（最近一次 create/reevaluate/replan 的 `ProjectionModel`；无单空）；P090 驱动并调用本服务；P091/P092/P096–P098 按 orderId/stage/step 取格；P103 消费工单诊断。

## 3. 精确写集
```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/build/plan/{package-info,WorkOrderRequest,StagePolicy,StageKind,BuildStage,WorkOrder,WorkOrderIssue,MaterialGap,MaterialGapPlan,ProductionNeed,StageSplitter,MaterialGapPlanner,WorkOrderPlanner,WorkOrderHash,BuildTaskKinds}.java
src/rtsArchitect/java/com/gtnhrts/rts/architect/build/plan/{package-info,BuildWorkOrderService,BuildWorkOrderContext,BuildWorkOrderRegistrar,MaterialProductionBinding,MaterialProductionLinker,WorkOrderRuntime,BuildWorkOrderRecovery}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/build/plan/{StageSplitTest,MaterialGapPlanTest,ProductionNeedTest,WorkOrderDeterminismTest}.java
src/test/java/com/gtnhrts/rts/architect/build/plan/{BuildWorkOrderServiceTest,MaterialProductionLinkTest}.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/architect.build.plan.lang
```
- 共 31 个新文件（15 纯 + 8 适配 + 4 纯测 + 2 r2 测 + 2 语言）；**禁止**：改 C06/P006/P057/P064/P073/P081/P086/P087/P088/P090–P092、`api.*`、build/CI、旧代码/旧测试、其它 docs；不写世界/库存/BE/NBT/执行器/生产驱动/任务调度器；不建静态缓存/线程/团队/服务端。

## 4. 契约与类型
```java
record StagePolicy(int maxCellsPerStage, boolean splitByRegion, boolean splitByPhase) { static StagePolicy defaults(); } // 4096/true/true；不拆步
enum StageKind { DEPENDENCY, REGION, PHASE }
record BuildStage(int index, String stageId, StageKind kind, List<Integer> stepIndexes, Set<Integer> dependsOn, int cellCount, int blockedCells, Map<ItemKey,Integer> materialCost) {}
record WorkOrderIssue(String code, int stageIndex, Optional<GridPos> target, String detail) {} // 严重度按 code（BLOCKER）随 P103 诊断
record MaterialGap(ItemKey key, int required, int available, int missing, List<Integer> stageIndexes) {} // ProductionNeed(key,amount,goal,stageIndexes)：goal.key==key、amount==missing
record MaterialGapPlan(boolean known, Map<ItemKey,Integer> required, Map<ItemKey,Integer> available, Map<ItemKey,Integer> missing, List<MaterialGap> gaps, List<ProductionNeed> productionNeeds) {}
record WorkOrderRequest(BuildPlan plan, BuildSite site, ProjectionModel projection, StagePolicy stagePolicy, List<StructureSpec> structures, long observedAtTick) {}
record WorkOrder(String orderId, TaskId taskId, String blueprintId, String sourceHash, String planId, String planHash, String orderHash, int dimension, GridPos anchorCell, long worldRevision, long observedAtTick, List<BuildStage> stages, List<Integer> deferredSteps, Map<ItemKey,Integer> required, Map<ItemKey,Integer> available, Map<ItemKey,Integer> missing, boolean materialKnown, List<MaterialGap> gaps, List<ProductionNeed> productionNeeds, List<WorkOrderIssue> issues, List<StructureSpec> structures, boolean stale) {}
final class StageSplitter { List<BuildStage> split(WorkOrderRequest request); } // 唯一阶段拆分
final class MaterialGapPlanner { MaterialGapPlan compute(WorkOrderRequest request, List<BuildStage> stages); }
final class WorkOrderPlanner { WorkOrder plan(String orderId, TaskId taskId, WorkOrderRequest request); } // 固定顺序/确定性；WorkOrderHash.orderHash：长度前缀+SHA-256 hex
final class BuildTaskKinds { static final TaskKind BUILD = TaskKind.of("architect.build"); } // 任务参数键：orderId/blueprintId/siteId/dimension/anchor/sourceHash
```
- 适配层：`WorkOrderRuntime{ BuildPlan plan(Blueprint,BuildSite,CancelToken); ProjectionRequest projection(String orderId, BuildPlan, BuildSite, long tick); BuildPlan replan(WorkOrder, long tick); BuildPlan planForRecovery(String orderId, Map<String,String> taskParams, long tick); long tick(); }`（P081/P086/P087/P029 装配）；`MaterialProductionBinding{ TaskKind taskKind(); String titleKey(); Map<String,String> params(ProductionNeed, String orderId); }`（P073/P065 提供，P089 不硬编码生产 kind）；`BuildWorkOrderContext(String orderId, Blueprint blueprint, BuildSite site, StagePolicy stagePolicy, TaskId parentTaskId, CancelToken cancel)`；`MaterialProductionLinker`（子任务/claim 创建与对账）；`BuildWorkOrderService`（`create/find/findByPlan/reevaluate/replan/ensureProduction/consumeClaims/releaseClaims/claimsOf/restore/discard`）；`BuildWorkOrderRegistrar.install(RtsContext)`（注册服务、绑定 runtime/binding，不建模块）；`BuildWorkOrderRecovery`（解析 task params→`restore`，只读）。
- **任务/工单**：`create` 先经 runtime 取 `BuildPlan` 与 `ProjectionRequest`，纯规划后以 `TaskService.create` 建 DRAFT build task（kind=`architect.build`、parent=`parentTaskId`、titleKey=`rts.architect.build.plan.title`、params=§4 键）；`orderHash` 覆盖 `planId/planHash/worldRevision/stages/deferred/material/ProductionNeed/structures`，不含 `orderId/taskId/tick`；同 orderId 重复 create 返回既有（不同 planHash→拒绝 `032`/`035`）；`stale`/空阶段可建但 P090 不得执行；**SupplyClaim 口径**：P089 只为生产子任务创建 `SupplyClaim`（`PENDING`，`parent=buildTaskId`，`child=生产子任务`，`key/amount=need`）；不建无槽位 `STOCK` 预留（C02 要求具体 `SlotRef`，现货预留由 P091/P042 执行前按槽完成）；不调 `deliverClaim/markLoaded/confirm`、不写库存；`consumeClaims` 仅在 P090 阶段派发前消费 `AVAILABLE` claim（父任务代行），`PENDING` 不当现货。

## 5. 实现规格
1. **阶段拆分**：按 `BuildStep.dependsOn` 求拓扑层（环/越界引用→`035` 拒绝）；全格 `ALREADY_MATCHED/KEEP` 的 step 剔除（不计料）；含 `BLOCKED/OUT_OF_RANGE` 格或投影 `stale` 的 step 记入 `deferredSteps` 并传递其依赖者；其余按“层→区域内（`cell.group` 非空用 group，否则 chunk `(x>>4,z>>4)`；跨区 step 单独成组）→阶段（同 `BuildStepKind` 连续段）→`maxCellsPerStage` 累计”拆分；单步超限不拆（`atomic`/普通步都整步保留）；`stage.index` 连续、`dependsOn` 只指更小 index；`stageId=s<index>-<kind>-<regionKey>`；不重排/不改计划。
2. **材料/受阻/stale**：`MaterialGapPlanner` 只读 `ProjectionModel.required/available/missing/materialKnown`（P087 口径，不重算库存/不读预留/未确认 claim）；`missing>0` 的键按 `ItemKey` 排序生成 `MaterialGap` 与 `ProductionNeed`（`Goal(key, missing)`、`stageIndexes`=含该键的 stage）；`materialKnown=false` 时 `gaps` 可为空、不产 `ProductionNeed`、`issues` 记 `033+stock-unknown`，`required/available/missing` 原样保留；**投影/stale/受阻**：`stale` 或 plan/site/world 维度或修订不一致 → `order.stale=true`、`stages` 空、`deferredSteps` 含全部 step、`issues` 记 `035`；跨维另记 `015`；受阻 step 延后并记 `032/017/018/016`（取投影格原因/码）；`reevaluate` 用同一 plan 重取投影并重算，`replan` 才换 plan（新 `planId/planHash/orderHash`，旧计划 `035`）。
3. **生产衔接**：`ensureProduction` 幂等：对每个 `ProductionNeed`，若 `claimsOf(order)` 中无该 key 的未结 claim（`PENDING/AVAILABLE`）→ 取 binding（缺失→`RTS-BLD-033`+BLOCKED，不开子任务）→ `TaskService.create` 建子任务（kind=binding.taskKind、titleKey=binding.titleKey、parent=buildTaskId、params=binding.params+orderId/materialKey/materialAmount/goalKey/goalAmount）→ `ReservationLedger.createClaim(buildTaskId, childTaskId, key, missing, tick)`→`TaskService.apply(child, START, rev)`；claim 创建或启动失败→取消子任务/释放 claim，无半建；生产子任务驱动（P073）以 `claimsOfParent(spec.parent())` 匹配 `childTaskId==ctx.taskId()` 定位 claim，并在收据确认到账后 `deliverClaim`；`LOST/RELEASED` 或子任务失败→缺料重开 `033`，不伪造到账。
4. **消费/释放/重规划/恢复**：`consumeClaims(orderId, keys)` 在阶段派发前只消费 `AVAILABLE`（一次/键，记录到 order 的已消费状态；不改库存）；`releaseClaims(orderId, reasonKey)` 释放未消费的 `PENDING/AVAILABLE` claim 并取消非终态子任务，已 `CONSUMED`/已交付不再处理；`replan` 按新 need 对账（不再需要→释放+取消；仍需且金额变化→释放旧 claim 后按新缺额重建；已交付/已消费不重放）；`restore(orderId, taskParams)` 内存无单则经 `planForRecovery` 重建（新 planId/planHash/orderHash，旧 `035`），不持久化 `BuildPlan`/投影/进度/claim 状态；`discard` 清服务内登记、不删任务/claim/世界。

## 6. 算法预置
- **工单/阶段**：拓扑层保证依赖，区域避免跨区来回，阶段按 `BuildStepKind` 分离；不拆步/不重排/不改计划；同输入同 `stage` 序列与 `orderHash`；`blocked/deferred` 传递闭包；`stale` 优先于一切。
- **材料生产子任务**：缺料键→1 `ProductionNeed`（Goal/amount）→（若绑定存在）1 子任务+1 PENDING claim；不重复、不半建；`materialKnown=false` 不开生产；现货不建 STOCK 预留（C02 槽位要求）。
- **SupplyClaim/幂等对账**：仅生产子任务凭收据 `deliverClaim`；父任务仅经 `consumeClaims` 在派发前消费 `AVAILABLE`；`PENDING` 不是现货；`LOST/失败` 重开缺料；取消/重规划释放未消费；不伪造、不重复、不代执行；以 `(orderId,key,claimId,childTaskId,state)` 对账；重复 `ensureProduction`/`create`/`restore` 不重复建任务/claim；重规划/恢复按最新世界与 claim 状态；不重放已确认收据。

## 7. 边界表（8 条）
| # | 边界输入 | 必须结果 | 错误码 | 对应测试 |
|---|---|---|---|---|
| 1 | 多步 DAG/同层多区域/多 kind/超 `maxCellsPerStage` | 拓扑保序；不拆步（含 atomic）；stage 连续、dependsOn 只指更早；同输入同序列/哈希；环/越界引用拒绝 | 035 | `StageSplitTest`、`WorkOrderDeterminismTest` |
| 2 | 全匹配/保留、受阻/超距、跨维、投影 stale | 全匹配 step 剔除不计料；受阻 step 延后且依赖者延后；跨维 `015`；stale 无可执行 stage、全部 deferred | 015/032/035 | `StageSplitTest`、`WorkOrderDeterminismTest` |
| 3 | 缺料/现货/部分缺料/多阶段同键 | `required/available/missing` 按 P087；每缺料键 1 `ProductionNeed`；`Goal.amount==missing`；不扣库存、不建 STOCK 预留 | 033 | `MaterialGapPlanTest`、`ProductionNeedTest` |
| 4 | 库存未知（`materialKnown=false`） | 不产 `ProductionNeed`、不报确定缺料；`required/available` 原样、`materialKnown=false`、`033+stock-unknown`；P090 等待观察 | 033 | `MaterialGapPlanTest` |
| 5 | 建子任务/claim、重复 `ensureProduction`、claim 创建或 START 失败 | 每 (order,key) 至多 1 未结 claim+子任务；重复幂等不新建；失败取消子任务/释放 claim，无半建；binding 缺失→`033` 不开子任务 | 033/RTS-RES-014 | `MaterialProductionLinkTest` |
| 6 | 子任务成功/失败、claim `AVAILABLE`/`LOST`、P090 消费 | 仅子任务凭收据 `deliverClaim`；`AVAILABLE` 才可 `consumeClaims`；`PENDING` 不当现货；`LOST/失败` 缺料重开；不伪造到账、不重复消费 | 033 | `MaterialProductionLinkTest` |
| 7 | 部分完成/世界变化/重规划/恢复 | 新 `worldRevision` 重算剩余；新 `planId/planHash/orderHash`、旧 `035`；已匹配剔除；claim 按新缺额对账；已交付/已消费不重放 | 035/033 | `BuildWorkOrderServiceTest` |
| 8 | 暂停/取消/失败/解除 | 暂停只停新动作；取消/失败释放未消费 claim+取消非终态子任务；已交付/已消费不撤回；已发生世界改动不由本包回滚（P090/P092） | 035/033 | `BuildWorkOrderServiceTest` |

## 8. 施工步骤
1. 建 `archcore.build.plan` 包与纯类型（Request/Policy/Stage/Gap/Need/WorkOrder/Issue/Splitter/GapPlanner/Planner/Hash/BuildTaskKinds）；写 4 个纯测试锁拆分/材料/need/确定性。
2. 建 `architect.build.plan`：`WorkOrderRuntime`、`MaterialProductionBinding`、`MaterialProductionLinker`、`BuildWorkOrderService`、`BuildWorkOrderRecovery`、`BuildWorkOrderRegistrar`；接 P018 `TaskService`、P017 `ReservationLedger`、P081/P086/P087 输入；写 2 个 r2 测试（假 runtime/任务/账本）；加 `architect.build.plan.lang` 双语键（`rts.architect.build.plan.title/stage.*/material.*/claim.*/error.*`，成对同键 UTF-8 无 BOM）；跑 §9；核对无世界/库存/执行器写入与旧代码 import。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchCoreJava compileRtsArchitectJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.build.plan.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.build.plan.*" --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；4 纯测试 + 2 r2 测试 0 failed/0 skipped；r2 用假 runtime/假任务/假账本，不启动真实生产/P057/P064/P073 链路、不实机；真实子任务交付/plan 复算由 P073/P064/P147 集成验证。非 ASCII 路径按 `04 §3.1` `ASCII 映射路径` 后从 项目根 执行。

## 10. GitHub 交付
分支 `pkg/P089-build-plan`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-build): plan work orders, stages and production links`；PR 标题 `[P089] 施工工单、阶段与材料生产衔接`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04 §5.2` 写 31 文件、阶段/材料/生产 need/claim 口径、与 P057/P064/P073/P081/P086/P087/P090 接缝、零库存扣减/零执行器证据；不合并、不 force push。

## 11. 红线与回执
- 红线：只写 §3 的 31 文件；不写世界/库存/NBT/开窗/点击/放置/拆除/生产执行/驱动/执行器；不改 `api.*`、C06、P057/P064/P073/P081/P086/P087/P088/P090–P092、build/CI/旧代码/旧测试/其它 docs；不新增 `RTS-BLD-*` 码；不装配 `PlanRequest`/调求解器/`PlanService.submit`；不建无槽位 STOCK 预留、不 `deliverClaim/markLoaded/confirm`；不建静态缓存/线程/团队/服务端；不把 PENDING claim 当现货。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 31 文件；§9 命令与通过数；未实机（纯+无头）；偏离/未解决：① **CONTRACT-GAP**：生产子任务 kind/参数与“子任务凭收据交付 claim”未在 C05/P073 冻结；本包冻结 `MaterialProductionBinding` 与参数键（`orderId/materialKey/materialAmount/goalKey/goalAmount`），要求 P073/P065 装配绑定：子任务驱动以 `claimsOfParent(parent)`+`childTaskId` 定位 claim 并 `deliverClaim`；未绑定时不开子任务、记 `033`+BLOCKED，不自造生产驱动；② P089 不直接调用 P064 `PlanService`/P057 求解（无“按 Goal 从最新快照组 `PlanRequest`”的冻结 API，且 `rtsArchitect` 不依赖 `rtsAutomation`）；P057/P064 在生产子任务内由 P073 使用，`ShortageProof` 经 P074/P103 回传；若总控要求 P089 预览缺料证明，需补该 API；③ 现有现货的 `STOCK` 预留归 P091/P042（C02 要求具体 `SlotRef`），P089 只建 `SupplyClaim`；④ `architect.build` 任务 kind 与参数键由本包冻结，P090 必须引用 `BuildTaskKinds.BUILD`。
- 给后继：P090 调 `create/ensureProduction/consumeClaims/releaseClaims/reevaluate/replan/restore` 并对 `claimsOf` 判状态；P091/P092/P096–P098 handler 以 `orderId+stageIndex+stepIndex` 从本服务取格并校验 `planHash`；P103 读 `WorkOrderIssue`；旧计划 `stale` 一律不得执行，缺料未知不得开生产。
