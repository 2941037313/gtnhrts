# P057 · 规划核心：缺料求解、回溯、循环与替代分配 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `6e911bba`**（最终clean分支 `pkg/P057-planner-core @ 3709eedc`，基b39725e；提交8957d435 feat / 7b542502 test / 3709eedc docs；2026-12-25 14:10 总控复核，与P081@04a8959f、P097@fcca5da3同批合并后整树 `compileRtsArchCoreJava compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 2m3s，**1394 PASSED/0 FAILED** = 纯877（合并前829+P08113=842+P09712=854+P05723=877；208纯套件bad0）+r2Test517既有；P057本包纯5类23：GoalDecomposition5/AlternativeAllocation3/CycleSearch5/RouteBacktracking6/PlanCoreSeam4全绿；P016 ArchUnit/语言/源规则全绿。diff43路径=autocore.plan.core35生产+en/zh自动化规划语言2（各8键）+rtsPureTest5类23+交接，仅本包无API/C04/C02/C05/build/旧源。实现：stock-first目标分解/替代料分配/回溯/循环与回收/产量缺口/站点资格纯规划核心，详原交接。Caveats接受：`active`为信息不淘汰；`controllerAnyOf`非空无站点侧载体直接controller_unverified拒绝，NEED_SHARED_CHANGE交P055/P057契约；slotFit仅按输入输出槽数估算混合item/fluid都占用，未核真实流体容量/槽型；真实配方/机器/端口由P050-P055，执行/缺料重规划C05/P066-P074，纯模型未实机/未打包/无独立reviewer仅总控复核)
- 执行者：党参（dsh-rxy3v，`session-0c5c359b-75d1-4e3c-8faf-034ac7980cf9`）
- 分支 / worktree：`pkg/P057-planner-core` @ `.agents/worktrees/P057-planner-core`
- 基线：`rewrite-v2 @ b39725e`（终验前已 rebase 到最新主线，含 P054 merge `5690a39`、P053/P056/P050/P051/P052/P058–P064 所需只读值；纯 `rtsAutoCore`）
- 提交：`feat(r2-plan-core)` 生产 35 文件 + 双语 lang；`test(r2-plan-core)` 5 测试类 23 测试；docs 本交接
- 写集：仅新增 `src/rtsAutoCore/java/.../autocore/plan/core/**`（35）、`src/rtsPureTest/java/.../autocore/plan/{GoalDecompositionTest,AlternativeAllocationTest,CycleSearchTest,RouteBacktrackingTest,PlanCoreSeamTest}.java`、`automation.plan.core.lang` en/zh、本交接；共 43 路径（生产 35 + 测试 5 + lang 2 + docs 1）。未改 API/C04/C02/C05/P050/P054/P056/构建/CI/旧源/他包。

## 1. 已实现

### 1.1 入口与契约值

- `SearchOutcome`：`READY/EXHAUSTED/BUDGET/CANCELLED/UNSUPPORTED/WAITING_FOR_SELECTION`。
- `PlanCoreSolver.solve(PlanRequest)` / `solve(PlanRequest, PlanCoreHooks)`：无状态、每次新建 ledger/resolver/默认 guard；observation 非 `CONFIRMED/OBSERVED`→`UNSUPPORTED`+`RTS-PLAN-001`；`RecipeCatalog.diagnostics` 中任一 ERROR 透传为 `UNSUPPORTED`；`MANUAL_TREE` 根目标无 pin→`WAITING_FOR_SELECTION`；否则 stock-first 后递归 `NeedResolver.ensure`。所有非 READY 草稿 stages/edges/baseResourcesUsed 为空；只有 EXHAUSTED 带 FailureEvidence；BUDGET/CANCELLED 带对应 `016/017` 诊断，不报缺料。
- `PlanCoreHooks`：`batchPlanner/stagePass/routeOrder/stationSelector/guard/frontier` 可注入，null 回退默认；hooks 不修改内部状态。`RouteOrder.RouteFacts(option,stageIndex)`。
- `PlanCoreDraft`：outcome、不可变稳定排序阶段/边/基础消耗、failure evidence、diagnostics、nodesVisited、elapsedMillis；校验阶段索引连续、READY 无 failure、非 READY 无部分计划、非 EXHAUSTED 无 failure。`PlanCoreDraftAssembler` 装配 READY/EMPTY。
- `PlanCoreDiagnostics`：只复用 C04 码 `001/002/007/008/009/010/013/014/015/016/017/018`，消息键 `rts.automation.plan.core.diag.<reason>`，参数仅 String/Integer/Boolean，稳定去重排序。语言片段 en/zh 各 8 键（实际发出的 reason：observation_unknown/budget_exhausted/cancelled/chanced_target/missing_tool/missing_catalyst/missing_circuit/missing_fuel）。
- `EdgeBuilder`：同 `(from,to,kind,resource)` 合并金额并按 `(from,to,kind,resource,amount)` 稳定排序。

### 1.2 目标分解、账本与槽分配

- `GoalDecomposer`：先扣 `confirmedStock[key]` 至目标数，入 `baseResourcesUsed`；余量再 `ensure`。
- `AllocationLedger`：独立 stockPool/producedPool（仅 guaranteed 产出入池）、`baseResourcesUsed`、committed consumed、lot 来源阶段、edges；snapshot/rollback 完整恢复库存/产出/lots/基础消耗/阶段/边/committed。`holdAvailable` 同槽跨候选以库存+已产合并、按最终 Q 总量计量（库存优先、余量由补产补足，不拆 Q、不折单位）。
- `SlotAllocator`：按 P056 `AlternativeSlotOrder.slots` 槽序与 `candidates` 候选序；`CONSUME` 按最坏 provision `1+ceil((batches-1)*consumeChanceBp/10000)` 乘 count 计算 R；R 必须为 Q 整数倍否则失败；先逐候选占现有库存/已产（可跨替代拼配，如 CORE 铜/锡、物品/流体同槽各自计数不折单位），缺口再逐候选递归补产；每个补产候选失败即回滚该候选；成功返回 holds/attempts/steps；失败给 missingResource、required、available、quantumBlocked、quantum。`TOOL/CATALYST/CIRCUIT` 不进入消耗分配。
- `CoreBatchPlanner.effectiveQuantum`：显式 `batchQuantum>0` 优先，否则 MACHINE/SMELTERY 纯物品输入按 count，其它按 1；LCM 合成（不溢写过 Integer.MAX）。`CoreBatchPlanner.decide`：`ceilDiv(need, yieldPerBatch)` 整批进位、surplus、guaranteed/chanced、基础 slotFit、probability-only 允许时标 `PROBABILISTIC`+`013` WARN；budget==0→016；无 station slot fit→005；单分片、无 chains、无 ports。
- `CoreStagePass`：guaranteed outputs（chanceBp=10000，含必得 extras）逐项 `count*batches` 汇总；chanced outputs 仅单列不投入生产池；检查 TOOL/CATALYST/CIRCUIT 库存可用性（不消耗）并累计 toolUses；检查显式 FuelSpec（`minUnitsPerBatch*batches` 任一备选可用，`fuel==null` 表示无燃料不推断）；缺项返回 008/009 与 reason。工具/电路去重排序，CONTROL/工具不扣库存。
- `RouteExpander`：以当前 stock+produced 可用量、reservedToolKeys、子 Goal 调 P056 `DirectionFilter.evaluate`；按注入/P061 `RouteOrder` 稳定排序；P056 的 pin/recycle/成品保护/自环/被动/手工/预留工具保护均被消费。
- `NeedResolver`：
  - `activeKeys` 栈检测自环/传递循环并回滚该路线；guard 先检查节点/深度/候选/阶段；route snapshot 含库存/产出/基础消耗/阶段/边/committed，失败恢复并保留 FailureEvidence（保留节点计数）；深度预算命中为 BUDGET 不记缺料。
  - 站点：对每台 station 跑 `StationEligibility.assess`，过滤后交 `StationSelector`；route 失败记录全部 stationRejects 与 alternatives。
  - 工具：当前 recipe 的非消费键先加入 reservedTools，且自身若消耗自己的 tool/catalyst/circuit 键则 `reserved_tool_protected` 拒绝；嵌套 recipe 消耗祖先工具被 P056 拒绝。
  - 成功：阶段 `index=阶段数`，`stageId="s<index>:<recipeId>:<key>"`；组合 StagePass/Batch flags、route kind/概率、UNVERIFIED_STATION、SHARED_PORT；requiredPorts 合并排序；`recordProducedEdges` 记录 `MATERIAL` 边生产者→消费者；`appendStage` 记录 consumed committed 并仅将 guaranteed 输出入 produced lots；chanced 永不出现在后续可用池。
  - `BatchDecision.chains`：每个 chain 以本 stage 自环边形式写入 `SHARED_PORT` 或 `BATCH_SEQUENCE`（见 caveat），`requiredPorts`/flags 透传。
- `FailureEvidence`/`AltAttempt`/`StationReject`/`SearchNode`：不可变事实记录，供 P063 归类为 ShortageProof；`FailureEvidence` 排序/去重字段稳定（depth 降序、resource canonical、required 降序等）。
- `CoreRouteOrder`：pinned 优先、recycle 后置、recipeId canonical、stageIndex；`StationSelector.defaults`：资格过滤后 tier 升序、StationId 字典序。

### 1.3 站点资格

- `StationEligibility.assess`：machineGroup/capability.recipeGroups、recipe.kind、allowedMachineIds、capability.evidence==CONFIRMED、tier>=minTier、heat>=requiredHeatK、cleanroomCapable==true 才可、requiredCircuit 在 capability.circuits、powered、`controllerAnyOf` 非空报 `controller_unverified`（无站点侧载体，NEED_SHARED_CHANGE）、structure/maintenance `NO` 永不入选、`UNKNOWN` 仅 `policy.allowUnverifiedStation` 允许并标 `UNVERIFIED_STATION`；item/fluid in/out 槽数取 spec/capability 较小值检查。结果 `(eligible, flags, stationRejects)`；拒绝字段排序稳定。

## 2. 测试（5 类 23）

- `GoalDecompositionTest`（5）：库存足→READY/0 阶段/base；无路线→EXHAUSTED+failure；pin 不可行与 catalog ERROR；库存 2+需 5/每批产 4→1 批、余 1、consumed/base/edge 正确；observation UNKNOWN→UNSUPPORTED 001。Fixtures 在本文件包级 `PlanFixtures`。
- `AlternativeAllocationTest`（3）：CASE 固定铜先占、CORE 铜/锡用锡、缺 WIRE 类失败且不误报铜/锡；Q=4 库存 3→`required=4/available=3/quantum=4/quantumBlocked=true`；库存 3+补产 1→2 阶段 MATERIAL 铜边且 consumed=4；跨物品替代拼配、物品/流体同槽不折单位、重复求解相等。
- `CycleSearchTest`（5）：自耗配方 SELF_LOOP 拒绝；A→B→A 截断并留 cycle 证据；深度预算命中 BUDGET 非 cycle/缺料；回收默认拒/未 pin 拒/显式 allowRecycle+pin 标 RECYCLE 通过；嵌套消耗预留工具键被 RESERVED_TOOL_PROTECTED 拒绝。
- `RouteBacktrackingTest`（6）：前一路线扣库存后 StagePass 缺工具失败，回滚后下一配方成功且两次相同；仅 eligible 站点选中/错组记录 machine_group；站点多字段缺失 reject 全列；UNKNOWN 结构仅策略允许且标 UNVERIFIED_STATION、NO 结构/维护永不允许；零预算→BUDGET、取消 guard→CANCELLED（空计划/空失败）；MANUAL_TREE 无 pin→WAITING，有 pin→READY。
- `PlanCoreSeamTest`（4）：注入 BatchPlanner/StagePass 计数且 shared port/两条 shard chain 透传为 requiredPorts/SHARED_PORT flag+edge；概率目标允许时 READY+PROBABILISTIC+013，不允许 EXHAUSTED+CHANCED_TARGET_DISALLOWED；必得 extras 计入 guaranteed，概率 extra 永不被下游消费导致 EXHAUSTED；缺工具/燃料/电路规划期失败（008/009）并有资源证据，提供后 READY 且工具/电路不扣库存。

## 3. 实际验证

- ASCII 镜像（非 ASCII 根 worker 失败故用 ASCII 副本）运行：
  - `compileRtsAutoCoreJava` BUILD SUCCESSFUL。
  - 5 类定向 `rtsPureTest --tests ...`：**23/23 PASSED，0 failed/error/skipped**。
  - 整树 `r2Check --console=plain --no-daemon`（rebase 到 `b39725e` 后完整重跑）：**BUILD SUCCESSFUL in 3m38s**；`rtsPureTest` **826 tests / 0 failed / 0 errors / 0 skipped**（194 套件；P057 23），`r2Test` **422 / 0 / 0 / 0**（93 套件；P057 0），合计 **1248 PASSED / 0 FAILED**；基线 803+422=1225 + P057 23 =1248，无回归；P016 ArchUnit/纯模块/语言/源码规则全绿。
- 未实机、未打包、未递增版本、未触碰主工作区/其他 worktree。

## 4. Caveat / 未解决（交总控与后继）

1. **P057 完整规格中的部分后继接缝仅提供类型/最小默认，不是完整实现**：
   - `SearchFrontier`/`SearchNode`/`DepthFirstFrontier` 已提供不可变值/LIFO，但当前 `PlanCoreSolver` 使用递归 DFS 与 ledger snapshot，**未使用注入的 frontier**；`CountingGuard.checkAlternatives`/`maxAlternativesPerIngredient` 未被 solver 调用；`maxMillis` 默认 guard 不做墙钟检查（按 P057 默认无时钟；P062 需注入带取消/时钟的 guard，并适配 frontier）。
   - `CoreBatchPlanner` 只做最小整批/量子/基础 slotFit/单 shard；**perBatchConsumed 只列单候选槽**（多候选槽由 SlotAllocator 决定，避免虚报）；不拆 shard、不生成 chains、不查共享端口容量/共享能源/工具耐久/分片槽位；P058 必须注入正式 `BatchPlanner`（P058 的 `BatchDecision/字段` 可按本包挂钩返回，P057 不复制 P058 算法）。
   - `CoreStagePass` 只做最小概率分类/工具/电路/显式燃料检查；不实现 P059 流体整单元、P060 概率最坏备料账/工具替换/燃料残余；`extraOutputs` 恒空；**若注入的 StagePass 返回非空 `extraStages`，solver 当 `stage_hook_unsupported` 回滚该路线**；P060 需在适配层/后续任务补完整 extraStages 排序（或由总控裁定扩展）。燃料只做可用性检查，不在 `PlanStage.consumed`/ledger 扣除（P060 需补）。`toolUses` 仅计 TOOL 的 `toolUsesPerBatch*batches`。
   - `BatchDecision.chains` 当前以**同 stage 自环边**表示 `SHARED_PORT`/`BATCH_SEQUENCE` 并加 flag；未把 shards 展开为独立 `PlanStage`，不能表达跨阶段分片排序；`requiredPorts` 已透传，但共享能源容量、共享输入/输出同/异种物料容量核对未实现，需 P058/P068 适配；本包不建 PortClaim。
   - 站点 `active` 不作规划淘汰条件（P054 定义其为信息/不参与可用性），`controllerAnyOf` 非空直接 `controller_unverified` 拒绝（无站点侧载体，NEED_SHARED_CHANGE 留 P055/P057 契约整改）；`slotFit` 仅按输入/输出槽数、混合 item/fluid 槽按两种都占用估算，未核流体容量与真实槽型；`allowedMachineIds`/capability.recipeGroups/machineGroup 已核。
   - `WAITING_FOR_SELECTION` 只识别根目标 `MANUAL_TREE` 且无 pin；不递归判定嵌套关键键；P064/P058 完整手工树交互需补。
   - 失败证据为事实值，未造 `ShortageProof`/主码/`routesConsidered`；对缺工具/燃料/电路用 `need`（目标需求）作 required 事实、不保证与 P063 起算单位一致；P063 需按资源/原因归类（`SELF_LOOP` 兼作传递 cycle 证据，无 CYCLE 新枚举）。`NO_MACHINE` 由 P063 从 stationRejects 空/无组映射；`BUDGET/CANCELLED/UNSUPPORTED` 已保持空失败，不会被当缺料。
2. **未实机**：纯逻辑包无运行面；真实配方/机器/端口读取仍归 P050–P055，执行期缺料/补投/重规划归 C05/P066–P074，待 P147 实机场景验证。未改任何 API/契约/构建/CI/旧源。
3. 默认 `CoreBatchPlanner` 的 slotFit 需要至少一个 eligible station；本包已先经 StationEligibility 过滤。若 P058 的 BatchPlanner 返回 infeasible，直接记 AltAttempt 并回滚该路线，不产 stage。
4. Hook 异常/返回 null 被当作该路线失败（不抛出数据异常、不泄漏旧路线库存）；编程性错误（null request/hooks）仍由 `Objects.requireNonNull` IAE 立即拒绝。

## 5. 给后继

- 入口：`PlanCoreSolver.solve(request[,hooks])` → `PlanCoreDraft`；`PlanCoreHooks` 六个 seam；`CoreBatchPlanner.effectiveQuantum(recipe)` 可复用量子推导（P058 可覆盖）。
- 读事实：`FailureEvidence` / `AltAttempt` / `StationReject`；P063 可消费 `resource/required/available/depth/stageIndex/routeRejects/alternatives/stationRejects/quantumBlocked/quantum/steps` 生成 `ShortageProof`；P061/P064 用 draft.stages/edges/baseResourcesUsed 装配 `Plan`。
- P058 实现 `BatchPlanner`：按 P057 `BatchRequest/BatchDecision` 字段扩展 `shards/chains/requiredPorts/flags/tools/toolUsesPerBatch/totalToolUses/perBatchConsumed/guaranteedPerBatch/chancedPerBatch/slotFit`；P057 已处理 `feasible=false`、`slotFit=false`、batches/yield 不足为路线失败并回滚。
- P059/P060 实现 `StagePass`：必须保持 `result.consumed` 等于实际 SlotAllocator 已占用集合、当前返回的 guaranteed 才能入 produced；extraStages 非空需在适配层等待 P057 后续扩展（本包已如实拒绝）。
- P061 实现 `RouteOrder`；P062 实现 `SearchGuard`（取消/时钟）并适配 `SearchFrontier`；P064 负责 `Plan` id/generation/worldRevision/hash、ShortageProof、PlanStatus 映射；P057 不造这些值。
