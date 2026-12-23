# P005 · API 配方、机器与规划

> **本文件已按冻结契约 C04 重写（2026-12-23）。** 早先草稿里的 `StockKey`、`Recipe.recycling`、`PlanPreview/PlanCommit/PlanInvalidation` 等形状作废；**配方/机器/规划类型以 `contracts/C04-配方、机器与规划契约.md` 为唯一来源**。若本文件与 C04 有任何冲突，以 C04 为准并在回执报告；实现包不要同时复制两套。

| 字段 | 值 |
|---|---|
| 包 ID | P005 |
| 名称 | API 配方、机器与规划 |
| 模块 | `rtsApi` |
| 重要度 | P0 |
| 波次 / 并行组 | W0 / W0-C |
| 顺序 | 见 `03`（约 6） |
| 前置包 | P002、P004 |
| 后继影响 | P050–P064、P069、P078、P110、P116、P142 |
| 写集 | `src/rtsApi/java/com/gtnhrts/rts/api/{recipe,machine,plan}/...`；`src/rtsPureTest/java/com/gtnhrts/rts/test/api/recipeplan/...` |
| 完成后仓库状态 | 配方/机器/规划 API 类型可按 C04 编译；纯合约测试通过；不依赖 MC/Gson/实现 |

## 1. 目的与边界

**做什么**：给生产规划、配方读取、机器扫描、UI 配方树/收藏提供稳定、纯 Java、不可变的共享值对象与服务接口：配方/配料/输出/条件；机器/站点/能力/端口拓扑；目标/计划/阶段/依赖/预算/策略/短缺证明/诊断。

**不做什么**：不实现求解器（P057–P063）、不读游戏配方/世界（P050–P056）、不建任务（P002/P018）、不定义仓储/预留/收据（C02/C05）、不写 UI、不处理 AE2/LP（C05）、不含团队/服务端（延期）。

**以什么形式**：`rtsApi` 纯 JDK 包 `api.recipe`、`api.machine`、`api.plan`；record/interface/enum 与显式 Javadoc/文档语义；集合不可变；无 MC 对象、无 Gson、无 I/O、无静态可变状态。

**做到什么程度**：类型与字段逐项符合 C04；编译期可被纯模块与 MC 模块共同引用；纯合约测试覆盖替代/量子/概率/必得 extras/预算/确定性/未知；不承诺规划效果（由实现包验证）。

## 2. 上下文包

- `02` §8、`05` §1–§4、`09` ADR-06/08、`contracts/C04-配方、机器与规划契约.md`（**唯一类型来源**）、`contracts/C02`（ResourceKey/ItemKey/FluidKey）、`contracts/C03`（WorldPos/Observation/Confidence）。
- 实现接缝：`P050`（配方模型/目录）、`P051–P053`（读取器）、`P054–P055`（机器/端口）、`P057–P063`（规划）、`P064`（计划服务/预览）、`P069/P078`（共享端口/动态站点）、`P110/P116`（UI 读计划/搜索）。
- 不需要读旧 `RecipeSearch/ProductionPlanner` 源码；语义由 C04 与测试向量定义。

## 3. 写集（精确）

```text
src/rtsApi/java/com/gtnhrts/rts/api/recipe/
  package-info.java RecipeId.java RecipeKind.java RecipeFlag.java Recipe.java Ingredient.java
  IngredientUse.java OutputSpec.java OutputRole.java RecipeConditions.java FuelSpec.java
  RecipeCatalog.java RecipeSource.java
src/rtsApi/java/com/gtnhrts/rts/api/machine/
  package-info.java MachineSpec.java MachineCapability.java Evidence.java StationId.java Station.java
  PortId.java PortKind.java PortRef.java SharedPortGroup.java PortTopology.java
src/rtsApi/java/com/gtnhrts/rts/api/plan/
  package-info.java Goal.java PlanMode.java CostTerm.java PlanPolicy.java PlanBudget.java PlanRequest.java
  PlanId.java PlanStatus.java PlanEdge.java EdgeKind.java StageFlag.java PlanStage.java Plan.java
  ShortageProof.java ShortageCause.java PlanDiagnostic.java PlanSeverity.java PlanService.java
src/rtsPureTest/java/com/gtnhrts/rts/test/api/recipeplan/
  RecipeModelContractTest.java MachineModelContractTest.java PlanModelContractTest.java
```

**禁止**：`StockKey`（未冻结；统一用 `ResourceKey`/`ItemKey`/`FluidKey`/`ResourceAmount`，见 C02/P004）；`api.machine.TriState`（**`TriState` 在 `api.world`，C03/P003**；C04/P005 引用它，不重复定义）；`RecipeKey`、`RecipeSourceKind`、`RecipeIssue`、`PlanPreview`、`PlanCommit`、`PlanInvalidation`、`PlanFingerprint`、`SupplyOrderId/SupplyOrder`（旧草稿；生产执行侧需要的工作单元由 C05/P065–P074 定义，不放在本包）；不改 P002/P004 API、C04、构建/CI/旧代码。

## 4. 类型与语义（逐项；与 C04 一致）

### 4.1 `api.recipe`

```java
public record Recipe(RecipeId id, String sourceId, RecipeKind kind, String machineGroup,
    List<Ingredient> inputs, List<OutputSpec> outputs, RecipeConditions conditions,
    FuelSpec fuel /*可空*/, int durationTicks, Set<RecipeFlag> flags) {}
public enum RecipeKind { CRAFTING, SMELTING, MACHINE, SMELTERY, LINE, CUSTOM }
public enum RecipeFlag { RECYCLE, DISASSEMBLY, PASSIVE_LINE, MANUAL_ONLY }
public record Ingredient(List<ItemKey> anyOfItems, List<FluidKey> anyOfFluids,
    int count, IngredientUse use, int consumeChanceBp, int batchQuantum, int toolUsesPerBatch) {}
public enum IngredientUse { CONSUME, TOOL, CATALYST, CIRCUIT }
public record OutputSpec(ItemKey item, FluidKey fluid, int count, int chanceBp, OutputRole role) {
    public boolean guaranteed() { return chanceBp == 10000; }
}
public enum OutputRole { PRIMARY, EXTRA }
public record RecipeConditions(int minTier, int requiredHeatK, boolean cleanroom, int requiredCircuit,
    List<ItemKey> controllerAnyOf, Set<String> allowedMachineIds,
    boolean requireFormedStructure, boolean requireMaintenance) {}
public record FuelSpec(List<ItemKey> anyOfItems, List<FluidKey> anyOfFluids,
    int minUnitsPerBatch, int burnTicksPerUnit, boolean residualAllowed) {}
public record RecipeCatalog(String catalogId, long revision, List<Recipe> recipes,
    List<PlanDiagnostic> diagnostics) { ... byOutput(ResourceKey); byId(RecipeId); }
public interface RecipeSource { String sourceId(); long revision(); boolean available(); RecipeCatalog read(); }
```

- `RecipeId`：`namespace:path`，`parse`/`canonical` 往返；`sourceId` 指向 `RecipeSource`；`machineGroup` 必须与 `MachineSpec.machineGroup`/站点能力匹配才可执行。
- **替代料**：`anyOfItems`/`anyOfFluids` 至少一项非空；`CONSUME` 的 `count>0`（物品件/mB）；`CIRCUIT` 不消耗（`count=0`）；`TOOL`/`CATALYST` 只预留不消耗；`toolUsesPerBatch>0` 按耐久/使用次数扣。
- **概率/必得**：`chanceBp ∈ [0,10000]`，`10000` 为必得；每配方至多一个 `PRIMARY`，其余 `EXTRA`；概率主产物允许但不得当必得；概率 extras 不得按必得计；`guaranteed()` 只由 `chanceBp` 决定。
- **整批量子**：`batchQuantum=0` 由 P058 按机器/槽位推导；显式值必须整除 `count` 且与槽位容量相容；不足一个 Q 不拆批。
- **概率消耗**：`consumeChanceBp` 按最坏情况备料，未消耗量不得记作已得；`10000`=必耗，`0`=开工存在但不消耗。
- **工具/燃料/回收**：`TOOL`/`CATALYST` 不消耗，按 `toolUsesPerBatch` 占耐久；缺工具报规划缺口，不留到执行期；`FuelSpec` 可空但必须显式，`minUnitsPerBatch` 按最坏备料，`residualAllowed=false` 不信用残余燃烧值。`RECYCLE/DISASSEMBLY` 仅 `PlanPolicy.allowRecycle` 且显式钉选时可进入；只回收/循环路线判不可用并给出证明。
- **只做有证据的工艺**：`RecipeSource.available=false`、读取失败、超限或不支持必须写入 `RecipeCatalog.diagnostics` 或返回 `UNSUPPORTED`；不得静默丢配方，不得凭缓存/显示名伪造配方。

### 4.2 `api.machine`

```java
public record MachineSpec(String machineId, String machineGroup, Set<RecipeKind> recipeKinds,
    int maxTier, int maxHeatK, boolean cleanroomCapable, boolean circuitCapable,
    int itemInSlots, int itemOutSlots, int fluidInSlots, int fluidOutSlots,
    int fluidInCapMb, int fluidOutCapMb) {}
public enum Evidence { CONFIRMED, UNVERIFIED, UNKNOWN }
public enum TriState { NO, YES, UNKNOWN }
public record MachineCapability(int tier, int heatK, boolean cleanroom, Set<Integer> circuits,
    int itemInSlots, int itemOutSlots, int fluidInSlots, int fluidOutSlots, int fluidInCapMb,
    boolean powered, Set<String> recipeGroups, Evidence evidence) {}
public record Station(StationId id, WorldPos pos, MachineSpec spec, MachineCapability capability,
    TriState structure, TriState maintenance, boolean active, Set<PortId> ports,
    Observation observation) {}
public record PortRef(PortId id, WorldPos pos, PortKind kind, int capacity, Set<StationId> owners,
    Set<PortId> linked, Set<StationId> occupiedBy, String fluidFilter /*可空*/) {}
public enum PortKind { ITEM_IN, ITEM_OUT, FLUID_IN, FLUID_OUT, ENERGY, MAINT }
public record SharedPortGroup(String groupId, Set<StationId> members, Set<PortId> sharedInputs,
    Set<PortId> sharedOutputs, Set<PortId> sharedEnergy) {}
public record PortTopology(String topologyId, long revision, List<PortRef> ports,
    Map<StationId, Set<PortId>> attachments, List<SharedPortGroup> groups, Observation observation) {}
```

- 只有 `Evidence.CONFIRMED` 可用于规划；`UNVERIFIED/UNKNOWN` 不得猜能力。机器条件逐项核对：`tier>=minTier`、`heatK>=requiredHeatK`、`cleanroom`、`requiredCircuit`（`-1` 不需）、`controllerAnyOf`、`allowedMachineIds`、槽位/容量、欠压/`powered`。
- 结构/维护三态：`NO` 永不可用；`UNKNOWN` 仅在 `PlanPolicy.allowUnverifiedStation` 时进入并标 `StageFlag.UNVERIFIED_STATION`，执行前必须确认；不得把 `UNKNOWN` 当 `YES`。
- 共享端口只由显式 `PortTopology` 得出，**不凭相邻/共墙推断**；`owners` 是物理挂接，`linked` 是外部箱/桶/管道，`occupiedBy` 是当前占用。共享输入可合并投料但同一份不得记给两台；共享输出必须归属明确后释放；能源/维护不参与物料合并。C04 只标 `requiredPorts`/`PlanEdge(SHARED_PORT)`；`PortClaim` 在 C05/P068。

### 4.3 `api.plan`

```java
public record Goal(ResourceKey key, int amount) {}
public enum PlanMode { AUTO, MANUAL_TREE, PROJECTION }
public enum CostTerm { PIN, RECYCLE, TINKERS, MATERIAL, DURATION, MACHINE_TIER, RECIPE_ID }
public record PlanPolicy(PlanMode mode, Map<ResourceKey,RecipeId> pins, boolean allowRecycle,
    boolean allowChancedTarget, boolean allowUnverifiedStation, List<CostTerm> costOrder,
    String tieBreakVersion) {}
public record PlanBudget(int maxDepth, int maxNodes, long maxMillis, int maxStages,
    int maxCandidatesPerNode, int maxAlternativesPerIngredient) { public static PlanBudget standard(); }
public record PlanRequest(PlanId requestId, long generation, long worldRevision, Goal goal,
    Map<ResourceKey,Integer> confirmedStock, Observation observation, RecipeCatalog catalog,
    List<Station> stations, PortTopology topology, PlanPolicy policy, PlanBudget budget) {}
public enum PlanStatus { READY, NO_SOLUTION, BUDGET_EXHAUSTED, CANCELLED, STALE, UNSUPPORTED, WAITING_FOR_SELECTION }
public record PlanStage(int index, String stageId, RecipeId recipeId, int batches,
    Map<ResourceKey,Integer> consumed, Map<ResourceKey,Integer> guaranteedOutputs,
    Map<ResourceKey,Integer> chancedOutputs, List<ItemKey> tools, int toolUses,
    Optional<StationId> preferredStation, Set<PortId> requiredPorts, Set<StageFlag> flags) {}
public record PlanEdge(int fromStage, int toStage, ResourceKey resource, int amount, EdgeKind kind) {}
public enum EdgeKind { MATERIAL, TOOL, SHARED_PORT, BATCH_SEQUENCE }
public enum StageFlag { UNVERIFIED_STATION, RECYCLE, PROBABILISTIC, SHARED_PORT, FLUID, TOOL_REPLACEMENT, BOUND_STATION }
public record Plan(PlanId id, long generation, long worldRevision, PlanStatus status, Goal goal,
    String inputHash, String policyHash, String planHash, PlanId previewOf,
    List<PlanStage> stages, List<PlanEdge> edges, Map<ResourceKey,Integer> baseResourcesUsed,
    List<ShortageProof> shortages, List<PlanDiagnostic> diagnostics,
    long nodesVisited, long elapsedMillis) {}
public record ShortageProof(ResourceKey resource, int required, int available, ShortageCause cause,
    List<RecipeId> routesConsidered, List<ResourceKey> alternatives, List<String> proofSteps) {}
public enum ShortageCause { NO_RECIPE, NO_MACHINE, MISSING_CAPABILITY, MISSING_CIRCUIT, MISSING_TOOL,
    MISSING_FUEL, ONLY_RECYCLE, DISABLED_BY_PIN, CYCLE, BATCH_QUANTUM }
public record PlanDiagnostic(String code, PlanSeverity severity, String messageKey,
    Map<String,Object> args, int stageIndex, String nodeKey) {}
public interface PlanService {
    Plan preview(PlanRequest request); Plan submit(PlanRequest latestRequest, PlanId previewId);
    PlanStatus status(PlanId id); void cancel(PlanId id);
}
```

- **只读输入**：`PlanRequest` 是唯一输入；`confirmedStock` 只含已观察/已确认库存；`Observation` 整体 `UNKNOWN` 时 `UNSUPPORTED`；不读世界/GUI/任务/预留/未来产出。`Reservation` 由提交/执行时创建，不在预览产生。
- **预览/提交**：`preview` 无副作用；`submit` 必须用最新快照复算并校验 `generation/worldRevision/policy/hash`，过期返回 `STALE`；`cancel` 是协作式取消，最长在下一预算检查点生效。
- **预算**：`PlanBudget.standard()` 冻结 `48 / 120000 / 6000ms / 2048 / 300 / 64`。预算耗尽/超时/搜索截断 → `BUDGET_EXHAUSTED`，`stages` 为空、`shortages` 为空，不得报缺料、不得执行；显示“未算完”。
- **短缺证明**：仅 `NO_SOLUTION` 且搜索穷尽/证明完整时输出 `ShortageProof`；必须给缺什么、为何、考虑过的路线、可替代与证明步骤；不得把“未算完”伪装成缺料。
- **确定性**：同一 `PlanRequest`/策略/预算/数据版本得到同一 `stages/edges/hash`；排序按 `PlanPolicy.costOrder` 与 `tieBreakVersion`；无物品市场价、无墙钟/随机影响排序。
- **概率/必得**：`guaranteedOutputs` 只放必得项；概率项进 `chancedOutputs`或诊断，不按必得计；概率主产物 `allowChancedTarget` 决定是否可作目标。
- **工具/燃料/流体**：`tools`/`toolUses` 预留；燃料缺口为 `MISSING_FUEL`；流体 mB 与容器整单元按 C02/C05，不在本包重复记账。
- **不锁站点**：`preferredStation` 是建议；`BOUND_STATION` 仅用于绑定产线/预配置；执行可在 `eligible` 约束内换站并记录偏差（P078）。
- **错误码**：实现包按 C04 的 `RTS-PLAN-001..018` 与 `RTS-RECIPE-*` 输出；本包只冻结类型/字段。

## 5. 不变量

1. 所有 record 字段不可变，集合 `copyOf`；`ItemKey`/`FluidKey`/`ResourceKey` 来自 C02；`Observation`/`WorldPos`/`Confidence` 来自 C03/C02。
2. `OutputSpec.item` 与 `fluid` 恰一项非空；`count>0`；`chanceBp∈[0,10000]`；每配方至多一个 `PRIMARY`。
3. `Ingredient.anyOfItems`/`anyOfFluids` 至少一项非空；`count`/`batchQuantum` 关系合法；`CIRCUIT` 不消耗。
4. 规划不读世界；`PlanStatus` 与 `Plan.stages/shortages` 的组合必须合法（`READY` 才可能有 stages；`BUDGET_EXHAUSTED` 不得有 shortages）。
5. 概率产物不计必得；未来产出不是 `confirmedStock`；预估产出不作为库存。
6. 纯 API 无 MC/Gson/静态可变状态/日志副作用。

## 6. 边界条件表

| # | 情况 | 输入 | 期望 | 测试 |
|---:|---|---|---|---|
| 1 | 概率=10000 | OutputSpec chanceBp=10000 | guaranteed=true；进 guaranteed 输出 | `outputSpecGuaranteedBoundary` |
| 2 | 概率=9999 | chanceBp=9999 | guaranteed=false；不得按必得计 | `outputSpecChanceNotGuaranteed` |
| 3 | 一个配方两个 PRIMARY | 两个 OutputRole.PRIMARY | 拒绝/诊断；不静默选一个 | `recipeRejectsMultiplePrimary` |
| 4 | 物品/流体同时非空 | OutputSpec item+fluid 都非空 | 拒绝/诊断 | `outputSpecExactlyOneKind` |
| 5 | 替代料跨物品/流体 | anyOfItems+anyOfFluids | 合法；至少一项非空 | `ingredientAcceptsCrossKindAlternatives` |
| 6 | 整批量子不整除 | batchQuantum=5,count=7 | 拒绝/诊断；不拆半批 | `batchQuantumMustDivideCount` |
| 7 | 工具/催化剂误设消耗 | use=TOOL/CATALYST | 只预留不消耗；不得扣数量 | `toolAndCatalystAreNotConsumed` |
| 8 | 概率消耗 | consumeChanceBp=5000 | 最坏备料；计划不得少备 | `chanceConsumptionProvisionsWorstCase` |
| 9 | 回收/拆解未允许 | RecipeFlag.RECYCLE，allowRecycle=false | 路线不可用/降权并说明 | `recycleRequiresPolicy` |
| 10 | 机器证据非 CONFIRMED | Evidence.UNVERIFIED/UNKNOWN | 不得当可用；UNKNOWN 需策略显式允许并标 flag | `unverifiedStationNotExecutable` |
| 11 | 结构/维护 UNKNOWN | TriState.UNKNOWN | 默认不可用；不得当 YES | `unknownFormationNotAvailable` |
| 12 | 共享端口未显式 | 仅相邻/共墙 | 不推断共享；无 PortTopology 则无共享组 | `sharedPortsMustBeExplicit` |
| 13 | 预算耗尽 | 极小 maxNodes/预算 | `BUDGET_EXHAUSTED`，stages/shortages 为空，不执行 | `budgetExhaustedIsNotShortage` |
| 14 | 预览过期 | 快照/版本/策略变化后 submit | `STALE`；不执行旧计划 | `stalePreviewRejectedOnSubmit` |
| 15 | 确定性 | 两次相同输入 | stages/edges/hash 相同 | `sameRequestSamePlan` |
| 16 | 缺料证明 | 无配方/无机器/缺工具/缺燃料 | `NO_SOLUTION` + 对应 cause/proof；不伪造替代 | `shortageProofCauses` |
| 17 | 纯 API 隔离 | 编译/ArchUnit | 无 MC/Gson/实现依赖 | P016 |

## 7. 施工步骤与验证

1. 按 C04 建 `api.recipe`/`api.machine`/`api.plan` 类型；写集内逐文件。
2. 为 record 写紧凑构造/校验（不引入业务逻辑）；`byOutput`/`byId` 等简单查找可在 API 实现或由 P050 扩展；若需要序列化不在此包加 Gson。
3. 写 3 个合约测试类（纯测试）：类型/边界/确定性/静态不变量。
4. 运行：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.api.recipeplan.*" --console=plain
```
5. 若 P002/P004 类型名不符，停工报告；不得改 C04。

## 8. GitHub 交付与红线

- 分支 `pkg/P005-api-recipe-plan`；PR 标题 `[P005] API 配方、机器与规划`；标签 `r2` `wave-0` `priority-p0` `module-api`；里程碑 `R2 W0`。
- 不实现 `RecipeSearch`/`ProductionPlan`；不改 P002/P004/C04/C05；不改 build/CI/旧代码；不写 MC/Gson/静态单例；不写 `StockKey`/旧草稿类型。
- 回执：`DONE`/`BLOCKED`；类型清单；测试命令/通过数；任何与 C04 的偏差（应为 0）。
