# P060 · 概率、必得副产物、工具耐久与燃料

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P060 · 概率、必得副产物、工具耐久与燃料 |
| 模块 / 源集 | `pure` / `rtsAutoCore`（`autocore.plan.probability`，纯 Java；零 MC/Forge/Gson/旧代码；测试 `rtsPureTest`） |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W3 / W3-D / 60；与 P057–P063 写集不交 |
| 前置 / 后继 | P057（求解/替代）、P058（批数/槽位/工具使用汇总）；后继 P059（流体容量）、P061（排序）、P062（预算）、P063（证明）、P064（计划服务） |
| 契约引用 | C04（配方/机器/规划唯一来源，§4 概率与工具/燃料、§6 错误码、§7 #6/#7/#11/#12/#13）、C02（`ResourceKey`/`ItemKey`/`FluidKey`/`Unit`）、C05（执行按实收/本地补投/重规划；本包不建预留）、C04 §8 测试分层 |
| 写集 | 新增 §3（10 生产 + 4 纯测试）；不改 `rtsApi`、P005/P038/P050/P057/P058/P059/P061–P064、构建/CI/旧代码 |
| 完成后状态 | `compileRtsAutoCoreJava` 通过；概率/必得分类、最坏消耗、概率目标、必得 extras、工具耐久、燃料备料纯测全绿；不读世界/UI/未来产出；不建预留；**未实机** |

## 1. 四层边界
- **做什么**：纯概率与备料 pass：按 C04 `OutputRole`/`chanceBp` 把产出分为必得与概率、把必得 extras 纳入计划/下游；按 `consumeChanceBp` 计算最坏备料 `provision`；按 `toolUsesPerBatch` 校验工具耐久并决定替换/重做或 `008`；按 `FuelSpec` 计算燃料最坏备料/残余信用或 `009`；处理 `013` 概率目标与 `014` 未确认供给；输出 `ProbabilityPlan` 与 `PlanDiagnostic`。
- **不做什么**：不算批数/槽位/整批量子（P058）、不做替代分配/回溯（P057）、不做流体整单元/副产排液（P059）、不排序/成本/哈希（P061）、不预算/取消/提交（P062）、不生成 `ShortageProof`（P063）、不读世界/容器/未来产出、不建预留/收据/机器动作、不做服务端/团队。
- **以什么形式**：`autocore.plan.probability` 纯 Java 不可变 record/enum 与无状态算法类；只消费 C04 `Recipe/Ingredient/OutputSpec/FuelSpec/PlanStage/StageFlag/PlanDiagnostic`、C02 `ItemKey/FluidKey/ResourceKey`；集合 `copyOf`、可重入、无静态可变/时钟/随机/线程/IO/日志。
- **做到什么程度**：`compileRtsAutoCoreJava` + 4 个纯测试类全绿、0 failed；覆盖 C04 §7 #6/#7/#11/#12/#13 与 §7 全部 12 条；`autocore.plan.probability` 零 MC/Forge/Gson/旧 `com.gtnhrts.*` import；**未实机**（执行期补投/重规划/收料归 C05 P066/P067/P073）。

## 2. 上下文与接缝
- **只读**：`02` §7/§14、`04` §3.3/§4、`09` ADR-07/08、C04 §2/§4/§6/§7、C02 §3、C05 §4.2；P005/P050/P057/P058 落盘公开面；不读旧 `ProductionPlanner`/研究。
- **P057 接缝**：P057 提供 `Recipe`、`batches`、已确认库存/已占用、候选路线；消费 `ProbabilityPlan` 写 `PlanStage.consumed`（最坏备料）、`guaranteedOutputs`/`chancedOutputs`、`tools`/`toolUses`、`flags`；P057 负责把 `probability` 的 `statusCode` 映射为候选可行性/短缺证明输入。
- **P058 接缝**：`batches`、每工具总使用次数 `toolUses`（`TOOL`/`CATALYST` 的 `toolUsesPerBatch` 按批汇总）、槽位/整批量子由 P058 给出；P060 不重新算批数；P058 公开入口缺失或不符 → `BLOCKED(P060, P057/P058)`。
- **P059/P061–P064 接缝**：带流体的产出交 P059 校容量/整单元；带必得流体 extras 仍由 P059 入 `guaranteedOutputs`；排序取 P061、预算/取消/过期取 P062、穷尽证明取 P063；P064 只读 READY 计划；`PlanStage.flags` 的 `PROBABILISTIC`/`TOOL_REPLACEMENT` 由本包给出。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/probability/
  package-info.java ProbabilityCodes.java ChanceProvisioning.java ProbabilityInput.java ToolStock.java ToolProvision.java
  FuelStock.java FuelProvision.java ProbabilityPlan.java ProbabilityPlanPass.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/
  ProbabilityExtrasPlanTest.java ChancedConsumptionTest.java ChancedTargetTest.java ToolFuelProvisionTest.java
```
**禁止**：改 `rtsApi`/C04/C02/C05/P005/P050/P057/P058/P059/P061–P064/构建/CI/旧代码；新增 API 类型/错误码/字段/枚举/成本项；另造 `StockKey`/概率别名/燃料别名；不触碰 `SharedPortPlanningTest`/`BatchQuantumTest`（归 P058）；不写随机模拟/蒙特卡洛/期望值替代最坏备料；不把概率产出当保证。

## 4. 契约与类型（C04/C02）
- 复用 C04：`Recipe`/`Ingredient`/`OutputSpec`/`FuelSpec`/`OutputRole`/`IngredientUse`/`RecipeFlag`/`StageFlag`/`PlanDiagnostic`/`RTS-PLAN-007/008/009/013/014/002`；`OutputSpec.guaranteed()` 只由 `chanceBp==10000` 决定；不复制 C04 字段、不新增错误码。
- 复用 C02：`ResourceKey.canonical()`、`ItemKey`（COUNT）、`FluidKey`（MB）、`Unit`；物品件与流体 mB 不互折、不跨单位求和；库存只来自 `confirmedStock`（C04：未列出按已确认 0，整体 `UNKNOWN` 由上游 `001/UNSUPPORTED`）。
- `ProbabilityInput(int stageIndex, Recipe recipe, int batches, Map<ResourceKey,Integer> confirmedStock, Map<ResourceKey,Integer> committedByOtherStages, Map<ResourceKey,Integer> unconfirmedSupply, Map<ItemKey,Integer> toolUses, List<ToolStock> toolStocks, Set<ItemKey> toolReplacementRoutes, FuelStock fuelStock, boolean allowChancedTarget)`：`batches>=1`；`toolUses` 由 P058 汇总；`toolReplacementRoutes` 为已有替换/重做路线的工具（P057/P075 提供）；`fuelStock` 仅在 `recipe.fuel()!=null` 时使用。
- `ToolStock(ItemKey tool, int itemCount, int remainingUsesPerItem)`：`itemCount>=0`、`remainingUsesPerItem>=0` 为已确认剩余耐久，`-1` 表示耐久未确认（不得当充足）；`ToolProvision(ItemKey tool, int totalUses, int availableUses, int deficitUses, boolean replacementRequired, boolean replacementPlanned)`。
- `FuelStock(Map<ResourceKey,Integer> availableUnits, int confirmedResidualBurnTicks)`：只收已确认单位数/已确认残余燃烧 tick；`FuelProvision(List<ResourceKey> fuelKeys, int unitsPerBatch, int batches, int requiredUnits, int availableUnits, int deficitUnits, int requiredBurnTicks, int creditedResidualTicks, boolean residualAllowed, int burnTicksPerUnit)`。
- `ChanceProvisioning`：`static boolean guaranteed(int chanceBp)`、`static int provision(int batches, int chanceBp)`、`static List<OutputSpec> guaranteed(Recipe)`、`static List<OutputSpec> chanced(Recipe)`；纯函数，供 P057/P063 引用，不复制公式。
- `ProbabilityPlan(boolean feasible, int stageIndex, Map<ResourceKey,Integer> consumed, Map<ResourceKey,Integer> guaranteedOutputs, Map<ResourceKey,Integer> chancedOutputs, List<ToolProvision> tools, FuelProvision fuel, Set<StageFlag> flags, List<PlanDiagnostic> diagnostics, String statusCode)`：`feasible=false` 时 `consumed`/`guaranteedOutputs` 为空、不报“已得”；`statusCode` 为空或 C04 已有码。
- 不变量：`guaranteedOutputs` 只来自 `chanceBp==10000`（含必得 extras，不设关闭开关）；`chancedOutputs` 与 `guaranteedOutputs` 不相交；`consumed` 只含 `CONSUME` 的最坏 `provision`（含 `consumeChanceBp` 折减），`TOOL/CATALYST/CIRCUIT` 不计消耗；`fuel` 的 `requiredUnits` 由 P057 并入 `PlanStage.consumed`（燃料消耗），`tools`/`toolUses` 不扣库存；`requiredUnits`/`creditableTicks` 受已确认库存封顶。

## 5. 实现规格
- **输入/输出与库存**：`ProbabilityPlanPass.plan(ProbabilityInput input)` 纯函数；可用量=`confirmedStock - committedByOtherStages`（按 key 逐项、同单位相减）；`unconfirmedSupply` 永不加入可用；未来产出/计划内概率产出/未确认 `SupplyClaim` 不当现货；缺料 `007`，依赖未确认供给 `014`（见 §6.4）。
- **概率/必得分类**：`chanceBp==10000` 必得，`0..9999` 概率；`OutputRole.PRIMARY` 至多一个（C04）；必得主产物与必得 extras 进 `guaranteedOutputs` 并作为完成条件/下游供给；概率主产物入 `chancedOutputs`，受 `allowChancedTarget` 约束（false → `013` 不可行）；概率 extras 入 `chancedOutputs`，永不进 `guaranteedOutputs`、不供下游、不承诺到账。
- **最坏消耗**：对 `Ingredient.use()==CONSUME` 逐项：`provision = 1 + ceil((batches-1)*consumeChanceBp/10000)`（`10000`→`batches`，`0`→`1` 仅开工存在）；`consumed[key] += provision`；`TOOL/CATALYST` 只预留不消耗、`CIRCUIT` 不消耗（`count=0`）；`provision` 以 `batches` 与已确认可用量封顶校验：可用 < `provision` → `007`，不得少备、不得用未确认供给顶替；`consumed` 记最坏备料，未实际消耗的差额由执行收据回账，不记作产出/已得、不再分配给其它阶段。
- **工具耐久**：`totalUses = Σ toolUses`（P058 汇总）；`availableUses = Σ itemCount * remainingUsesPerItem`（仅已确认耐久；`-1` 不计）；`deficit = max(0, totalUses-availableUses)`；`deficit>0` 且 `toolReplacementRoutes.contains(tool)` → `replacementRequired=true`、`replacementPlanned=true`、标 `StageFlag.TOOL_REPLACEMENT`（替换/重做阶段由 P057 展开）；否则 `008`；工具本身不消耗、不进 `consumed`；不得用回收/拆解工具抵预留；`CATALYST`/模具同样只预留不消耗。
- **燃料备料**：`recipe.fuel()==null` 表示配方显式声明无燃料（不推断、不补默认燃料）；非空时 `unitsPerBatch = max(minUnitsPerBatch, ceil(durationTicks/burnTicksPerUnit))`；`residualAllowed=false` 按批独立向上取整、不信用残余燃烧值；`residualAllowed=true` 仅信用 `FuelStock.confirmedResidualBurnTicks`（已确认量，≤ 上限），其余仍按最坏；`requiredUnits=unitsPerBatch*batches`（扣除可信用残余后不得低于 0）；`anyOfItems/anyOfFluids` 只按 `canonical()` 稳定合计已确认可用单位，缺燃料或总燃烧 tick 不足 → `009`；燃料缺口不得留到执行期。
- **错误/状态**：`007` 材料/流体不足；`008` 工具不足且无替换路线；`009` 燃料不足/未建模；`013` 概率目标不被允许（`allowChancedTarget=false`）；`014` 依赖未确认供给；`002` 工艺/字段不支持（由上游或本包校验）。`feasible=false` 时至少一个 ERROR 码，`consumed`/`guaranteedOutputs` 为空；`013` 在允许概率目标时为 WARN 且 `feasible=true`，`014` 仅在未确认供给未被信用且已确认足够时为 WARN；`statusCode` 取最严重 ERROR，顺序固定（`014` > `008` > `009` > `013` > `007`；同码按 `canonical()` 稳定）。
- **确定性/拒绝半对象**：Map/List 按 `ResourceKey.canonical()`/`ItemKey`/枚举序稳定输出；无随机/期望采样/墙钟/HashMap 迭代序；同输入同结果；构造校验失败抛 `IllegalArgumentException` 带稳定码，不返回半对象、不吞异常；诊断不含显示名/世界对象/NBT 原文。

## 6. 算法预置（概率/必得 extras/最坏消耗/工具/燃料）
1. **概率与必得分类**：遍历 `recipe.outputs()`：`chanceBp==10000` → 必得（`PRIMARY` 或 `EXTRA` 均入 `guaranteedOutputs`）；`<10000` → 概率（入 `chancedOutputs`，标 `PROBABILISTIC`）；概率主产物存在时检查 `allowChancedTarget`，false 记 `013` ERROR；必得 extras 一律纳入，无关闭开关；不得用显示名/描述/旧配置决定必得。
2. **最坏消耗公式**：`provision(batches, chanceBp) = batches<=0 ? 0 : 1 + ceil((batches-1)*chanceBp / 10000)`；例：batches=4、chance=5000 → `1+ceil(1.5)=3`；batches=1、chance=5000 → 1；chance=10000 → batches；chance=0 → 1（开工须存在、不消耗）。逐 key 汇总进 `consumed`；`available=confirmedStock-committedByOtherStages`；`available < provision` → `007`；不得以期望消耗少备，不得把未消耗差额算入 `guaranteedOutputs`/下游。
3. **概率主产物与目标**：目标数量是需求、不是到账承诺；批数由 P058 按最坏/目标上限给出并受已确认库存封顶；`chancedOutputs[target]` 记录上限量而非保证量；`READY` 可带 `013` WARN（`allowChancedTarget=true`）；规划期不因概率欠产报 `NO_SOLUTION`；欠产由执行期本地补投/整单重规划（C05）处理，概率产出永不计入后续阶段投入。
4. **必得 extras 与未确认供给**：必得 extras 与主产物一起作为完成条件并可作下游投入（P057 经 `PlanEdge` 供给）；`unconfirmedSupply` 永不加入可用：若确认库存足够则忽略并记 `014` WARN（提示存在未信用供给）；若必须靠未确认供给才能满足则 `014` ERROR、`feasible=false`，不报 `007` 缺料，也不进入缺料证明；计划内概率产出/未来产出同规则。
5. **工具耐久**：按 `toolUses` 汇总总使用次数，`available = Σ count*remainingUses`；`deficit>0` 时：有替换/重做路线 → `replacementRequired=true`、`TOOL_REPLACEMENT` flag，由 P057 先排替换/新造阶段（P075 匠魂执行），工具不消耗；无路线 → `008` ERROR。`remainingUses=-1`（未知）不计可用；不得用回收/拆解产出抵扣预留工具；`tools` 列表与 `toolUses` 总量写入 `PlanStage` 供预留。
6. **燃料备料**：`fuel==null` → `FuelProvision` 为空/`fuelKeys` 空且不报缺；否则 `unitsPerBatch=max(minUnitsPerBatch, ceil(durationTicks/burnTicksPerUnit))`（`burnTicksPerUnit>0`，否则 `009`/`002`）；`residualAllowed=false` → `requiredUnits=unitsPerBatch*batches`、`creditedResidualTicks=0`；`residualAllowed=true` → `credited=min(confirmedResidualBurnTicks, max(0, requiredBurnTicks - unitsPerBatch? ...))` 仅扣减已确认残余，且不得使单位数低于 `minUnitsPerBatch*batches`；`available=Σ availableUnits`（anyOf 按 `canonical()` 稳定取用）；`available < requiredUnits` 或可用总燃烧 tick < `durationTicks*batches - credited` → `009`。
7. **结果汇总**：`flags`：出现概率产出/概率消耗 → `PROBABILISTIC`；`replacementRequired` → `TOOL_REPLACEMENT`；`guaranteedOutputs`/`chancedOutputs`/`consumed` 仅在 `feasible=true` 填；`diagnostics` 按（stageIndex、code、resource canonical、nodeKey）稳定排序；成本排序/哈希归 P061，预算中止归 P062。

## 7. 边界表（12 条，每条至少 1 个纯测试）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | `chanceBp=10000` vs `9999` | 前者 `guaranteed=true` 入 guaranteed；后者仅入 chanced；不得按必得计 | `ProbabilityExtrasPlanTest` |
| 2 | 80% 主产物、目标 3、已确认矿 4 | `READY`+`013` WARN（允许概率目标）；最坏备料受库存封顶；目标不等于到账承诺 | `ChancedTargetTest` |
| 3 | `allowChancedTarget=false` 且仅概率主产物可到目标 | `013` ERROR、`feasible=false`；不当 `NO_SOLUTION` 缺料，不伪造必得 | `ChancedTargetTest` |
| 4 | 必得 extras（10000 bp, EXTRA） | 入 `guaranteedOutputs`、纳入完成条件并提供下游；无关闭开关；不因产能不足静默丢 | `ProbabilityExtrasPlanTest` |
| 5 | 概率 extras（5000 bp, EXTRA） | 入 `chancedOutputs`，不信用/不供下游；当投入或现货 → `014` | `ProbabilityExtrasPlanTest` |
| 6 | batches=4、`consumeChanceBp=5000` | `provision=3` 计入 `consumed`；未消耗差额不记得、不再分配 | `ChancedConsumptionTest` |
| 7 | `consumeChanceBp=10000/0`、batches=1/3 | 10000 → batches；0 → 1（存在不消耗）；不四舍五入为 0 | `ChancedConsumptionTest` |
| 8 | 概率消耗 `provision=3`、可用仅 2 | `007` ERROR；不少备、不用未确认供给补足；不把差额记已得 | `ChancedConsumptionTest` |
| 9 | 工具总使用 12、可用耐久 8、有替换路线 | `deficit=4`、`replacementRequired=true`、`TOOL_REPLACEMENT`；先排替换/新造阶段，不报 `008` | `ToolFuelProvisionTest` |
| 10 | 工具可用耐久 0/未知、无替换路线 | `008` ERROR；工具不消耗、不进 `consumed`；回收不可吃掉预留工具 | `ToolFuelProvisionTest` |
| 11 | 燃料不足或残余燃烧值未确认 | `009` ERROR；`FuelSpec` 非空按 `minUnitsPerBatch`/燃烧 tick 最坏备料；`residualAllowed=false` 不信用残余，仅 true 且已确认残余可扣减；`fuel==null` 才显式无燃料；不留到执行期 | `ToolFuelProvisionTest` |
| 12 | 未确认供给/未来产出/计划内概率产出当现货 | 不入可用；确认库存足够时 `014` WARN，不足时 `014` ERROR（不报 `007`）；仅 `confirmedStock` 与必得输出可投入 | `ProbabilityExtrasPlanTest` |

## 8. 施工步骤
1. 从含 P057/P058 的最新 `rewrite-v2` 拉 `pkg/P060-planner-probability`；核对 C04 §2/§4/§6/§7、C02、P005/P057/P058 公开面；缺 `Recipe`/`OutputSpec`/`FuelSpec`/`toolUses` 入口 → `BLOCKED(P060, P057/P058/C04)`，不复制批数/替代/API。
2. 先写 `ChanceProvisioning`/`ToolStock`/`FuelStock` 与 `ProbabilityCodes`（只放 C04 已有码），补公式边界单测；再写 `ProbabilityInput`/`ToolProvision`/`FuelProvision`/`ProbabilityPlan`/`ProbabilityPlanPass`；最后补 `ProbabilityExtrasPlanTest`/`ChancedConsumptionTest`/`ChancedTargetTest`/`ToolFuelProvisionTest`。
3. 逐条实现 §7 的 12 行断言；黄金向量取 C04 §8/研究 `03 §6.6` 中概率/必得/工具/燃料项；`RELEASING`/收料/补投/重规划不在本包测试（归 C05）。
4. 运行 §9；确认无 `StockKey`/随机/时钟/旧包 import；PR 写公式、边界覆盖、测试输出、未实机、与 P057/P058/P059/P061/P062/P063 接缝；只改写集内文件。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.ProbabilityExtrasPlanTest" --tests "com.gtnhrts.rts.test.autocore.plan.ChancedConsumptionTest" --tests "com.gtnhrts.rts.test.autocore.plan.ChancedTargetTest" --tests "com.gtnhrts.rts.test.autocore.plan.ToolFuelProvisionTest" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 三条 `BUILD SUCCESSFUL`；4 个测试类全部通过、失败 0；`rtsPureTest` classpath 无 MC；`autocore.plan.probability` 无 Forge/MC/Gson/旧 `com.gtnhrts.*` import；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。**未实机**：实际补投/欠产重规划/工具替换/燃料消耗由 C05/P075 实机验证。

## 10. GitHub 交付
- 分支 `pkg/P060-planner-probability`（从含 P057/P058 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-plan-probability): add chance provisioning, guaranteed extras, tool and fuel reservation`、`test(r2-plan-probability): cover worst-case consume, chanced targets, tool durability and fuel`；不 force push、不自行合并。
- PR 标题 `[P060] 概率、必得副产物、工具耐久与燃料`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；正文按 `04` §5.2：写集/文件数、`provision` 公式与示例、必得/概率/未确认分类、工具/燃料规则、C04 #6/#7/#11/#12/#13 覆盖、测试输出、未实机、偏离/未解决、与 P057/P058/P059/P061–P063 接缝。

## 11. 红线与回执
- 红线：只写 §3；不改 API/C04/C02/C05/P005/P050/P057/P058/P059/P061–P064/构建/CI/旧代码；不新增 API 类型/错误码/字段/别名；不读世界/容器/UI/NBT/注册表/文件；不建预留/收据/任务；不随机/不蒙特卡洛/不按期望值少备；不把概率/未来/未确认产出当可得或已得；不把 `BUDGET_EXHAUSTED`/`CANCELLED`/`UNSUPPORTED` 当缺料；无时钟/线程/IO/静态可变；不写团队/服务端。
- 回执（`04` §5.4）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`（缺 P057/P058 入口或 C04/C02 类型不符 → `BLOCKED` + 缺口）；实际文件与 §3 对照；命令/通过数；未实机；偏离/未解决；给后继：P057 用 `ProbabilityPlan` 填 `PlanStage.consumed/guaranteedOutputs/chancedOutputs/tools/toolUses/flags`，P059 校流体容量，P061 排序，P062 预算，P063 证明，执行期按 C05 收料/补投/重规划。
