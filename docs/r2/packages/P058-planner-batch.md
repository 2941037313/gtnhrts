# P058 · 批数、槽位、整批量子与并行分片

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P058 · 批数、槽位、整批量子与并行分片（批数/进位/槽位/工具耐久/并行阶段/分块与余数/共享端口约束） |
| 模块 / 源集 | `pure` / `rtsAutoCore`（`autocore.plan.batch`，纯 Java；零 MC/Forge/Gson/旧代码；测试 `rtsPureTest`） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W3 / W3-D / 58（与 P059、P060 并行；写集不交） |
| 前置 / 后继 | P054、P057；后继 P059（整单元/副产，读本包批数/槽位）、P060（概率/工具/燃料，读批数与工具使用）、P061（工时/成本，读 `batches`/`toolUses`）、P062（预算/阶段数）、P064（装配）、P068（共享端口调度）、P078（并行分派）、P142（基准） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/batch/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/{BatchQuantumTest,BatchSlotShardTest,BatchToolRemainderTest,SharedPortPlanningTest}.java`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.plan.batch.lang`；修改：无 |
| 完成后状态 | 实现 P057 `BatchPlanner`：整批量子/进位/余量/槽位/工具耐久汇总/并行分片/BATCH_SEQUENCE 与 SHARED_PORT 约束纯测全绿；整数运算、无时钟/随机；不读世界/UI/未来产出；**未实机** |
| 引用不重定义 | C04/P005 `Recipe/Ingredient/IngredientUse/OutputSpec/RecipeKind/Station/StationId/MachineSpec/MachineCapability/PortId/PortKind/PortRef/SharedPortGroup/PortTopology/StageFlag/EdgeKind/PlanDiagnostic`；C02 `ResourceKey/ItemKey/FluidKey`；P057 `BatchPlanner/BatchRequest/BatchDecision/BatchShard/BatchChain`；不新增 API/错误码/成本项/`StockKey`/旧 `Use`/单位 |

## 1. 四层边界
- **做什么**：把 P057 的“目标剩余需求 + 配方 + 站点候选 + 管线约束”换算为确定性计划算术：有效整批量子 `Q`（显式/推导）、最小整批 `batches=ceil(need/yield)` 与进位/余量、每批消耗/产出/槽位需求与容量核对、工具使用次数 `toolUses` 按批及按分片汇总、并行分片（批数分配/余数/站点分配）与串并行链（`BATCH_SEQUENCE`/`SHARED_PORT`）、共享输入/输出/能源容量与归属约束、限额与拒绝原因；输出 P057 `BatchDecision`。
- **不做什么**：不求解/回溯/替代分配/库存账（P057）、不挑替代键/不扣库存、不算概率最坏备料/必得信用/工具替换/燃料备料（P060）、不换算整桶/整单元/返壳/排液（P059）、不算工时/成本/排序/哈希（P061）、不预算/取消/提交（P062）、不建 `ShortageProof`（P063）、不选站资格（P057 给已过滤站点，本包只做槽位 `slotFit` 与分片分配）、不建 `PortClaim`/不执行/不写世界、不做服务端/团队。
- **以什么形式 / 做到什么程度**：`com.gtnhrts.rts.autocore.plan.batch` 不可变 record/enum + 无状态算法类（`BatchMath`/`SlotLayout`/`ShardPlanner`/`SharedPortPlanner`/`SlotBatchPlanner`）；只消费 C04/P057 值；`@AnyThread`、可重入、无静态可变/时钟/随机/IO/日志；4 个纯测试类覆盖 §7 全 12 条、C04 §7 #8/#14 与 #5/#6 的批量/工具侧、C05 E01–E05 的共享端口约束；**未实机**（纯算术/约束，执行归 P068/P078/C05）。
- **冻结口径**：`Q` 单位：物品=件、流体=mB；`batches`/`shards`/`toolUses` 整数；槽位容量取 `Station.spec` 与 `Station.capability` 的较小值（保守，不把更小/未知能力当够用）；`PortRef.capacity` 单位：`ITEM_*`=件/槽位当量、`FLUID_*`=mB、`ENERGY`=EU/t、`MAINT`=0/1（P055 冻结同一约定）；`PlanBudget` 仍由 P057/P062 控制，本包 `BatchLimits` 只做算术上限。

## 2. 上下文与接缝（只读）
- 契约：`C04 §2/§3/§4/§6/§7`（整批量子、替代槽 Q 整数倍、批数/概率最坏、槽位/流体容量、`RTS-PLAN-005/010/015/016/002`、共享端口/能源 #14、确定性 #18）、`C04 §5`（P058 接缝）、`C05 §4.4`（共享输入合并/共享输出归属/能源不串行、批次不可整除先减并发）、`C02 §2`、`02 §7/§14`、`04 §3.3/§4`、`09` ADR-07/08、`03 §6.6` P01–P19 批量/共享端口分支；不读旧 `ProductionPlanner`/研究长文。
- P057 接缝：`SlotBatchPlanner implements BatchPlanner`；输入 `BatchRequest(recipe,targetKey,neededAmount,stageIndex,preferredStation,eligibleStations,topology,policy,remainingStageBudget)`；输出 `BatchDecision(feasible,rejectReason,code,batches,yieldPerBatch,surplus,slotFit,shards,perBatchConsumed,guaranteedPerBatch,chancedPerBatch,tools,toolUsesPerBatch,totalToolUses,flags,requiredPorts,chains,diagnostics)`；`BatchShard(index,batches,preferredStation,toolUses)`；`BatchChain(fromShard,toShard,sharedPort)`；字段以 P057 契约为准，本包只填充；缺 P057 类型/入口→`BLOCKED(P058, P057)`。
- P055/P068/P078 接缝：只读 `PlanRequest.topology`（P055 产出的 `PortTopology/SharedPortGroup/PortRef`）；共享组只由显式拓扑产生（不凭相邻/共墙）；`requiredPorts`/`chains` 由本包给出、P057 落 `PlanStage.requiredPorts`/`PlanEdge`；执行期 `PortClaim`/占用/释放/合并投料归 P068，动态换站/并行派发归 P078（可重排分片站点但不改 `batches`/端口约束，P057/P078 契约）。
- P059/P060/P061/P062/P063 接缝：P059 读 `batches`/`perBatchConsumed` 的流体 mB 做整单元/余量，不重算批数；P060 读 `batches`/`tools`/`toolUses`/必得分类做最坏备料/替换/燃料，不重算批数；P061 用 `batches`/工时/工具使用做成本；P062 用 `shards`/阶段数校验预算；P063 消费 `rejectReason`/`code` 归并证明；P064 只装配 READY。
- 语言片段只含 `rts.automation.plan.batch.diag.*`；键双语言同键、UTF-8 无 BOM；`BatchDiagnostics` 消息键稳定、args 只含整数/稳定键。

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/batch/
  package-info.java BatchLimits.java BatchMath.java QuantumResolution.java SlotUsage.java SlotFit.java
  SlotLayout.java ToolDurabilityPlan.java ShardPlan.java SharedPortPlanner.java SharedPortConstraint.java
  BatchDiagnostics.java SlotBatchPlanner.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/
  BatchQuantumTest.java BatchSlotShardTest.java BatchToolRemainderTest.java SharedPortPlanningTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.plan.batch.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.plan.batch.lang
```
- 禁止：改 `rtsApi`/C04/C02/C05/P005/P050/P054/P055/P057/P059–P064/构建/CI/旧代码/其它 `rtslang`；不触碰 `GoalDecompositionTest`/`AlternativeAllocationTest`/`CycleSearchTest`/`RouteBacktrackingTest`/`PlanCoreSeamTest`（P057）、`FluidPlanningTest`（P059）、`ProbabilityExtrasPlanTest`（P060）、`PlanDeterminismTest`（P061）、`PlanBudgetCancelTest`（P062）、`ShortageProofTest`（P063）；不新增 API 类型/错误码/字段/单位/成本项/`StockKey`/旧 `Use`。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.autocore.plan.batch`）
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `BatchLimits` | `(int maxBatchesPerStage, int maxShards, int maxSlotUnits)`；`standard()=4096/32/1024` | 全部 >0；非法构造 `IllegalArgumentException`；超限→`limit_exceeded`（P057 映射 `016`），非缺料 |
| `BatchMath` | `batchesFor(need,yield,limits)`、`carry(need,yield)`、`effectiveQuantum(Recipe,Ingredient)`、`shardDistribution(batches,shardCount)`、`toolUses(usesPerBatch,batches)` | 无状态纯函数；整数/`long` 防溢出；`need>0`、`yield>0`；非法入参 `IllegalArgumentException`；不产生半结果 |
| `QuantumResolution` / `QuantumKind` | `(boolean valid, int quantum, QuantumKind kind, String reason)`；`EXPLICIT/DERIVED_FLUID/DERIVED_FIXED_SLOT/DERIVED_UNIT` | 显式 Q>0 必需整除 `count` 且 `0<Q<=count`；Q=0 按规则推导；非法→`valid=false`（`rejectReason=quantum_invalid`，`code=RTS-PLAN-010`） |
| `SlotUsage` / `SlotFit` | 需求 `(int itemInSlots, int itemOutSlots, int fluidInSlots, int fluidOutSlots, int fluidInMb, int fluidOutMb)`；适配 `(boolean fits, SlotUsage required, SlotUsage capacity, List<String> exceeded)` | 每批槽位/容量核对；容量取 `min(spec,capability)`；负值/缺失/`slotFit` 未知→`fits=false`（`exceeded` 稳定键如 `itemInSlots`） |
| `SlotLayout` | `static SlotFit fit(Recipe, Station, int batches)`；`static SlotUsage perBatch(Recipe)` | 每批口径：物品输入每个 `Ingredient`（任意 `use`）计 1 槽；流体输入每个计 1 槽且 mB=`count` 累加；输出每 `OutputSpec`（必得+概率）计 1 槽、流体 mB 累加；`batches` 只用于校验参数，不乘每批容量 |
| `ToolDurabilityPlan` | `(List<ItemKey> tools, int usesPerBatch, int totalUses, boolean usageKnown, List<ToolShardUses> perShard)`；`ToolShardUses(int shardIndex, int toolUses)` | 每 `TOOL` 槽 `toolUsesPerBatch` 累加为 `usesPerBatch`；`totalUses=batches*usesPerBatch`；`perShard=shardBatches*usesPerBatch`；`TOOL/CATALYST` 不进 `consumed`；工具可用耐久/替换/燃料不在本包判（P060/P057→`008`） |
| `ShardPlan` | `(int shardCount, int remainder, List<BatchShard> shards, List<BatchChain> chains)` | `shardCount=min(batches, eligibleStations.size(), limits.maxShards, remainingStageBudget)`；`1<=shardCount<=batches`；`sum(shards.batches)=batches`；`remainder=batches%shardCount`；前 `remainder` 片各多 1 批 |
| `SharedPortPlanner` / `SharedPortConstraint` | `static SharedPortConstraint constrain(BatchRequest, Recipe, int batches, List<BatchShard> shards)`；结果 `(boolean feasible, Set<PortId> requiredPorts, List<BatchChain> chains, int capacity, int demand, String reason)` | 只读 `PortTopology`/`SharedPortGroup`/`PortRef`；按端口类型与组归属算 `requiredPorts`/串行链/容量；冲突→`feasible=false`、`reason`、`code=RTS-PLAN-015`；不加 `PortClaim` |
| `BatchDiagnostics` / `SlotBatchPlanner` | 诊断消息键 `rts.automation.plan.batch.diag.<reason>`；`code` 只复用 C04 已有码；`SlotBatchPlanner implements BatchPlanner`，`@AnyThread`、无状态 | 结果不可变、集合 `copyOf`；`feasible=false` 时数值字段为 0/空、`rejectReason`+`code` 必有其一；`diagnostics` 稳定排序；同输入同 `BatchDecision` |

## 5. 实现规格
- **量子**：`Q` 只对 `CONSUME` 生效；`TOOL/CATALYST/CIRCUIT` 不消耗，Q 无关（标 0/忽略）；显式 `batchQuantum>0`：须 `count>0`、`Q<=count`、`count%Q==0`，否则 `quantum_invalid`→`RTS-PLAN-010`；`batchQuantum==0` 推导：`anyOfFluids` 非空→`1`；物品且 `RecipeKind∈{MACHINE,SMELTERY}`→`count`（机器/匠魂固定槽）；`CRAFTING/SMELTING/LINE/CUSTOM`→`1`（工作台格/流体=1）；推导后仍须整除 `count`；`Q` 与槽容量相容性由 `SlotFit` 与 P057 分配共同保证；`Q=1` 时任意整数拼配等价 Q 整数倍。
- **批数/进位**：`need`=P057 剩余需求（已扣库存/已计划必得，>0）；目标 `yield`=每批该目标键必得输出合计（`chanceBp==10000` 的 `OutputSpec`，含必得 extras 中同键）；`yield>0`：`batches=ceilDiv(need,yield)`，`produced=batches*yield`，`surplus=produced-need`；`surplus` 为余量（可作后续阶段供给/计划余料，不丢弃、不重复记账）；`yield==0`：仅当目标为概率输出且 `policy.allowChancedTarget` 时由 P060/P057 按最坏规划，`SlotBatchPlanner` 返回 `no_yield`（`feasible=false`）除非 P057 以概率目标模式请求；默认不给“无产出的批”。`batches > maxBatchesPerStage`→`limit_exceeded`（`016`）；计算用 `long`，溢出前判上限，不 OOM、不四舍五入。
- **槽位/容量**：`SlotLayout.perBatch`：物品输入槽=`Σ 每个物品 Ingredient（CONSUME/TOOL/CATALYST/CIRCUIT 各 1）`；流体输入槽=`Σ 流体 Ingredient`、mB=`Σ count`；物品输出槽=`Σ 物品 OutputSpec（PRIMARY+EXTRA、必得+概率）`；流体输出槽=`Σ 流体 OutputSpec`、mB=`Σ count`；容量=`min(spec.itemInSlots, cap.itemInSlots)` 等，`fluidInCapMb/fluidOutCapMb` 同；`required<=capacity` 全项成立才 `fits=true`；否则 `slotFit=false`→`rejectReason=slots_insufficient`（`005`，P057 换站或记能力证据），不得把槽不够报成缺料；`TOOL` 计物品输入槽并进 `tools`；流体仅按 mB，不折桶/单元（P059）。
- **工具耐久**：`tools`=去重按 `ItemKey.canonical()` 排序的 `TOOL` 键；`usesPerBatch=Σ TOOL 槽 toolUsesPerBatch`（每槽贡献其值；`CATALYST` 无耐久、不消耗；`TOOL` 的 `toolUsesPerBatch>0` 由 P050 校验）；`totalUses=batches*usesPerBatch`；按分片 `perShard`；`PlanStage.toolUses` 用 `totalUses`、`PlanStage.tools` 用 `tools`；不扣库存/不判耐久是否足够（P060 `ToolProvision`→`008`/`TOOL_REPLACEMENT`；本包不生成替换阶段）。
- **分片/余数**：`eligibleStations` 由 P057 已按资格/成本排好（首项=preferred）；`remainingStageBudget=min(PlanBudget 剩余阶段数, ...)`；`shardCount=min(batches, eligibleStations.size(), limits.maxShards, max(1,remainingStageBudget))`；`shardCount<=1`→单片（`shards=[BatchShard(0,batches,preferredStation,uses)]`、`chains=[]`）；否则 `q=batches/shardCount`、`r=batches%shardCount`，第 i 片 `batches_i=q+(i<r?1:0)`，`preferredStation=eligibleStations[i]`（前 k 个互异站点，顺序即稳定序）；`sum=batches`、每片 ≥1、无空片；`ToolShardUses` 同片批数汇总；输出目标不按片拆分需求（总量满足，片间产出/余量守恒）；阶段数超预算→`limit_exceeded`（`016`）。
- **串并行链**：默认分片并行（不同站点、无共享/工具冲突→`chains=[]`，交 P078 派发）；需串行时按片序加链（前→后）：`sharedPort=false` 用于同工具副本不足/同站串行/需保序（`BATCH_SEQUENCE`）；`sharedPort=true` 用于共享输出或共享输入异种物料/流体（`SHARED_PORT`，P057 落边）；共享能源不加链、只核容量；链不重复（同一对片只一条，`(fromShard,toShard,sharedPort)` 稳定排序）；工具副本是否足够由 P057/P060 可判定信息决定，未知时保守串行（不假设并行）。
- **共享端口/能源**：只由 `BatchRequest.topology` 的显式 `SharedPortGroup`/`SharedPortGroup.sharedInputs/sharedOutputs/sharedEnergy` 决定；`requiredPorts`=站点在组内且配方输入/输出/fuel/能源涉及的端口（按 `PortKind` 对应：物品输入/燃料物品→`ITEM_IN`，物品输出→`ITEM_OUT`，流体输入/燃料流体→`FLUID_IN`，流体输出→`FLUID_OUT`，`powered`/能源→`ENERGY`），去重排序；容量按物理端口去重求和一次（同一 `PortId` 多成员/多片只算一次，不乘成员数/分片数）；`owners` 必须等于 `members`、端口类型/组归属相符、流体过滤器非空且一致、`required<=capacity`，否则 `feasible=false` `RTS-PLAN-015`（`unknown_filter`/`owner_mismatch`/`capacity`）；同组共享输出/异种输入→`SHARED_PORT` 链；共享能源 `demand=Σ 分包每批能源需求` 与 `capacity=Σ 去重 ENERGY 端口容量` 只比容量、不串行；相邻/共墙未声明→无组、无共享（不推断）。
- **限额/拒绝/错误**：`batches`/`shardCount` 超 `BatchLimits` 或阶段预算→`limit_exceeded`（`016`）；输入配方缺关键字段/null→`IllegalArgumentException`（编程/契约错误）；数据问题（量子不合法、槽位不足、端口冲突）→`feasible=false` + `rejectReason` + C04 已有 `code`（`010/005/015/016/002`），不抛；不返回半 `BatchDecision`；`SlotBatchPlanner` 不做 IO/日志/世界/时钟/随机；不缓存跨阶段状态。
- **确定性**：整数/`long` 运算，无浮点/四舍五入（仅整数除法/取模）；`tools`/`requiredPorts`/`chains`/`shards`/`diagnostics` 稳定排序；无 `HashMap` 迭代序/对象 identity/随机/墙钟；同 `BatchRequest`+同 topology → 逐字段相同 `BatchDecision`；输入 `eligibleStations` 乱序时按 P057 给定序使用（若需重排由 P057 负责），本包不改序。

## 6. 算法预置（批数/量子/槽位/分片/共享容量）
1. **有效量子**：`Q = (batchQuantum>0) ? batchQuantum : (fluids非空 ? 1 : (kind∈{MACHINE,SMELTERY} ? count : 1))`；校验 `count>0 && Q>0 && Q<=count && count%Q==0`，否则 `quantum_invalid`→`010`；例：`MACHINE count=2,Q=0`→Q=2；`CRAFTING count=1`→Q=1；`count=8,Q=2`→Q=2（每批耗 8，2 的整数倍）；`count=8,Q=5`→拒绝 `010`；`MACHINE count=4` 每批耗 4 → 库存 3 时不足一个 Q，P057 记 `010` 证据而非拆批。
2. **批数/进位**：`batches=ceilDiv(need,yield)`（`need=5,yield=4`→2 批、产 8、余 3；`need=4`→1 批、余 0）；`yield` 只计必得输出；`batches` 上限 `4096`、`long` 防溢出；余量 `surplus` 随 `BatchDecision` 返回并计入阶段产出（可被 P057 后续分配）；不得为“凑整”多算批、不得按期望/概率折减；概率目标另由 P057/P060 标 `013`、不在此按必得。
3. **槽位/容量**：每批统计 `SlotUsage`（物品输入每 `Ingredient` 1 槽、流体输入每 `Ingredient` 1 槽且 mB 累加；输出每个 `OutputSpec` 1 槽、流体 mB 累加；概率输出同样占槽）；`capacity=min(spec,capability)`；任一项 `required>capacity` 或容量为负/缺失→`slots_insufficient`（`005`，P057 排除该站/换站，不报缺料）；例：9 格工作台 10 个物品输入→不通过；IC2 单槽 `count=2`→1 槽通过；流体系 3 种 > `fluidInSlots=2` 或 mB 超 `fluidInCapMb`→不通过。
4. **工具耐久**：`usesPerBatch=Σ TOOL.toolUsesPerBatch`；`totalUses=batches*usesPerBatch`；分片 `perShard_i=shardBatches_i*usesPerBatch`；`tools` 去重排序；例：2 个工具各 `usesPerBatch=3`→`usesPerBatch=6`、5 批→30 次、3+2 片→18/12 次；`TOOL/CATALYST` 绝不进 `perBatchConsumed`；工具缺/耐久不足由 P060/P057 报 `008`，替换阶段由 P057/P060/P075。
5. **分片/余数**：`k=min(batches, eligibleStations.size(), 32, 剩余阶段预算)`；`q=batches/k,r=batches%k`；第 i 片 `q+1` 若 `i<r` 否则 `q`；例：5 批 2 站→3+2；10 批 4 站→3,3,2,2；7 批 3 站→3,2,2；2 批 5 站→1+1；1 站→单片全部；每片 ≥1、总和=batches；站序取 P057 候选序，不使用坐标/随机。
6. **串并行**：默认并行（不同站、无冲突→`chains=[]`）；同工具且可用副本 `< shardCount`、共享输出口、共享输入异种物料/流体、或 P057 标需保序→按片序 `BatchChain(0→1→…)`；`sharedPort=true` 用于共享口（P057 落 `SHARED_PORT`），否则 `BATCH_SEQUENCE`；共享能源不加链；共享输入同物料可合并（不串行、只记一次）；未知共享/过滤→`015` 不猜测。
7. **共享容量**：`capacity(group,kind)=Σ_{distinct port∈group 对应集合且该 kind 类别} port.capacity`（去重一次）；`requiredPorts` 只列实际需要且站点为成员/owners 匹配的显式端口；`owners!=members`、端口不在拓扑、类型不符（如 `ENERGY` 放入 `sharedInputs`）、同端口多组、流体过滤冲突→`feasible=false` `015`；共享输出不在此分配归属/释放（P068/`OutputOwner`），只串行+容量；只看显式拓扑，相邻/共墙不共享。
8. **边界/确定性**：`BatchLimits.standard()` 冻结 `4096/32/1024`；超限 `limit_exceeded`→`016`（不报缺料、不 OOM）；`BatchRequest`/`topology` 为空/非法→`IllegalArgumentException`；无 `StockKey`/旧 `Use`/MC/IO；同输入两次决策逐字段相等；`SharedPortPlanningTest` 用 C04 值夹具覆盖共享输入/输出/能源/冲突/相邻不共享与 C05 E01/E02 规划侧（执行 claim 归 P068）。

## 7. 边界条件表（12 条；每条至少 1 个纯测试）
| # | 输入/触发 | 必须行为 | 测试 |
|---:|---|---|---|
| 1 | 显式 Q 合法/非法；Q=0 推导（流体/机器/工作台） | 合法用 Q；`Q=5,count=8`/`Q>count`/`Q=0` 非流体非机器→`quantum_invalid`→`010`；流体=1；`MACHINE/SMELTERY` 物品=`count`；`CRAFTING`=1 | `BatchQuantumTest` |
| 2 | `need=5,yield=4`；`need=4,yield=4`；`yield=0` | 2 批/产 8/余 3；1 批/余 0；`yield=0` 默认 `no_yield`（概率目标另由 P057/P060）；不多算批/不按期望折减 | `BatchQuantumTest` |
| 3 | 每批需 4 铜（Q=4）、库存 3；补 1 可运行；Q 不整除 | 不拆批、零头不计；P057 证据 `required=4,available=3,quantum=4`→`010`；补 1 后 1 批可行（P057 分配 3 库存+1 产出）；Q 不整除→`010`；不按分数分配 | `BatchQuantumTest` |
| 4 | 物品输入 10>9；IC2 单槽 `count=2`；流体槽 3>2 或 mB 超 `fluidInCapMb`；容量取 min | 10>9→`slots_insufficient`（`005`，换站）；单槽 count=2→1 槽通过；流体超限→不通过；`spec/capability` 取较小、负值/缺失不通过；不报缺料 | `BatchSlotShardTest` |
| 5 | 输出：必得+概率物品/流体每批槽位/mB 超限 | 概率输出也占输出槽；超 `itemOutSlots`/`fluidOutSlots`/`fluidOutCapMb`→`slots_insufficient`（`005`）；不因“概率不信用”而少算容量；不溢出不报 | `BatchSlotShardTest` |
| 6 | 2 个工具各 3 次/批，5 批，3+2 分片；TOOL/CATALYST 槽 | `usesPerBatch=6`、`totalUses=30`、分片 18/12；`tools` 去重排序；`TOOL/CATALYST` 不入 consumed；不扣库存/不判耐久（P060→`008`） | `BatchToolRemainderTest` |
| 7 | 分片：5 批 2 站；10 批 4 站；2 批 5 站；1 站；batches=1 | 3+2；3,3,2,2；1+1；单片全部；单片=1；每片 ≥1、和=batches、站互异且取候选序前 k 个 | `BatchSlotShardTest` |
| 8 | 余数：7 批 3 片；乱序站/重复调用 | 3,2,2（前 r=1 片多 1）；余数 `r=1`；不空片/不浮点；同输入两次同分片/同序；`remainingStageBudget` 限制分片数 | `BatchToolRemainderTest` |
| 9 | 不同站无冲突；共工具副本不足；共享输出；共享输入异种物料；共享能源 | 无冲突→无链（并行）；工具不足/共享输出/异种输入→按片序链：共享口 `sharedPort=true`、工具/保序 `false`；能源不加链；同物料共享输入可合并不串行 | `SharedPortPlanningTest` |
| 10 | 共享拓扑：仅显式组；同端口多成员；owner 不符/类型不符/过滤冲突/未知过滤/容量不足；仅相邻/共墙 | 去重一次算容量（2 成员×容量 8→8 非 16）；owner/类型/过滤/容量→`015` 不可行；未知过滤不猜；仅相邻无组→不共享、可并行；共享输出归属/释放不在此（P068） | `SharedPortPlanningTest` |
| 11 | 批数 > `maxBatchesPerStage`；分片超 `maxShards`/阶段预算；超大 `need` 溢出边界；超 `maxSlotUnits` | `limit_exceeded`（`016`），不返回半决策/不 OOM；`long` 防溢出；不报缺料、不当 `NO_SOLUTION`；`maxSlotUnits` 超限拒绝（`002`/`limit`） | `BatchQuantumTest`、`BatchSlotShardTest` |
| 12 | 重复调用/乱序输入；只读/边界 | 同请求逐字段相等；整数运算无浮点；无 HashMap 迭代序/随机/墙钟；不改入参；不读世界/UI/未来产出；不折桶（P059）/不信用概率与燃料（P060）/不算成本哈希（P061）/不建预留；不改 API | `BatchQuantumTest`、`SharedPortPlanningTest` |

## 8. 施工步骤
1. 从含 P054/P057 的最新 `rewrite-v2` 拉 `pkg/P058-planner-batch`；核对 C04 §2–§4/§6/§7、C02、P057 `BatchRequest/BatchDecision/BatchShard/BatchChain` 与 P055 `PortTopology` 字段；缺入口/字段不符→`BLOCKED(P058, P057/C04)`，不复制类型/改契约。
2. 先落 `BatchLimits`/`BatchMath`/`QuantumResolution`，补 `BatchQuantumTest`（#1–#3、#11）；再落 `SlotUsage`/`SlotFit`/`SlotLayout`/`ToolDurabilityPlan`/`ShardPlan`，补 `BatchSlotShardTest`（#4/#5/#7）与 `BatchToolRemainderTest`（#6/#8）。
3. 写 `SharedPortPlanner`/`SharedPortConstraint` 与 `SharedPortPlanningTest`（#9/#10/#12），只消费 C04 值夹具（显式 `PortTopology/SharedPortGroup/PortRef`）；再写 `SlotBatchPlanner`（实现 P057 `BatchPlanner`、填 `BatchDecision`）与 `BatchDiagnostics`；写 `automation.plan.batch.lang` 双语言键。
4. 跑 §9 与 `r2Check`；与 P057/P059/P060/P061/P062/P064 联调只经 `BatchDecision` 字段，不改他包；PR 列写集、算法/公式/示例、边界覆盖、测试输出、未实机、与 P057/P055/P068 接缝。

## 9. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.BatchQuantumTest" --tests "com.gtnhrts.rts.test.autocore.plan.BatchSlotShardTest" --tests "com.gtnhrts.rts.test.autocore.plan.BatchToolRemainderTest" --tests "com.gtnhrts.rts.test.autocore.plan.SharedPortPlanningTest" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；4 个纯测试类全绿、0 failed；`rtsPureTest` classpath 无 MC；`autocore.plan.batch` 零 MC/Forge/Gson/旧 `com.gtnhrts.*` import、零 IO/线程/静态可变；语言键双语言配对。**未实机**：纯算术/约束，无运行面；真实共享端口/能源/合并投料/并行派发由 P055/P068/P078 与 C05 实机场景验证。

## 10. GitHub 交付
- 分支 `pkg/P058-planner-batch`（从含 P054/P057 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-plan-batch): add quantum, carry, slots, tool uses, parallel shards and shared-port constraints`、`test(r2-plan-batch): cover batch quantum, slots, shards, remainder and shared ports`；不 force push、不自行合并。
- PR 标题 `[P058] 批数、槽位、整批量子与并行分片`；标签 `r2` `wave-3` `priority-p0` `module-pure`；里程碑 `R2 W3`；正文按 `04 §5.2`：写集/文件数、量子推导/进位/槽位/分片/余数公式与示例、工具使用、共享端口容量与串并行规则、C04 #8/#14 与 C05 E01–E05 覆盖、测试输出、未实机、与 P055/P057/P059–P064/P068 接缝。

## 11. 红线与回执
- 红线：只写 §3；不改 API/C04/C02/C05/P005/P050/P054/P055/P057/P059–P064/构建/CI/旧代码；不新增 API/错误码/字段/单位/成本项/`StockKey`/旧 `Use`；不求解/回溯/替代分配/库存账；不概率/工具替换/燃料/成本/排序/哈希/预算/证明/预留/claim；不读世界/容器/UI/任务/未来产出/NBT/文件；不随机/不用墙钟/HashMap 迭代序/浮点折整；不凭相邻/共墙推断共享；不把槽位/预算/限额问题当缺料；无静态可变/线程/IO/日志；不写团队/服务端；不写占位、不二选一、不写工期。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；未实机；偏离（无/列表）；未解决（P057 `BatchRequest/BatchDecision` 最终字段与 `remainingStageBudget`/工具副本输入、P055 `PortRef.capacity` 单位约定与 `SharedPortGroup` 成员/owner 规则、P068 对共享输入合并/输出归属/异质的承接、P059/P060 对 `perBatchConsumed`/`tools`/`toolUses` 的消费）；给后继：`SlotBatchPlanner`（`BatchPlanner`）、`BatchMath.effectiveQuantum/batchesFor/shardDistribution`、`SlotLayout.fit`、`SharedPortPlanner.constrain`、`BatchDecision.shards/chains/requiredPorts`、`BatchLimits.standard()`。
