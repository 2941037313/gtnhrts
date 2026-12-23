# P059 · 流体/单元启动、整桶与副产

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P059 · 流体/单元启动、整桶与副产 |
| 模块 / 源集 | `pure` / `rtsAutoCore`（`autocore.plan.fluid`，纯 Java；零 MC/Forge/Gson/旧代码；测试 `rtsPureTest`） |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W3 / W3-D / 59；与 P057–P063 写集不交 |
| 前置 / 后继 | P038、P057、P058；后继 P060（概率/燃料）、P061（排序）、P062（预算）、P063（证明）、P064（计划服务） |
| 契约引用 | C04（配方/机器/规划唯一来源）、C02（`FluidKey`/`Unit.MB`/整桶/整单元/双视图）、C05（执行侧只消费 READY 计划；本包不建预留）、C04 §6 `RTS-PLAN-*`、C04 §8 测试分层 |
| 写集 | 新增 §3（11 生产 + 4 纯测试）；不改 `rtsApi`、P038/P057/P058/P060–P064、构建/CI/旧代码 |
| 完成后状态 | `compileRtsAutoCoreJava` 通过；整桶/整单元启动、流体批量子、双视图去重、副产/排液/返壳约束纯测全绿；不读世界/UI/未来产出；不建预留；**未实机** |

## 1. 四层边界
- **做什么**：纯流体规划 pass：把已解析的流体需求/产出（mB）换算为整桶/整单元启动量、批量子、余量与返壳；产出 `PlanStage` 可用的流体 `consumed`/`guaranteedOutputs`/`chancedOutputs`、`requiredPorts`、`StageFlag.FLUID/SHARED_PORT` 与 `PlanDiagnostic`；校验双视图只计一次、输出容量、共享流体仓/端口、排液去处；供 P057/P058/P060/P063 调用。
- **不做什么**：不做求解/回溯/替代分配（P057）、不算批数/槽位/工具/燃料（P058/P060）、不排序/成本/哈希（P061）、不预算/取消/提交（P062）、不生成 `ShortageProof`（P063）、不建预留/收据/端口 claim（C02/C05/P068）、不读世界/GUI/任务/未来产出/旧代码、不做服务端/团队。
- **以什么形式**：`autocore.plan.fluid` 纯 Java 不可变 record/enum 与无状态算法类；只消费 C04 `Ingredient/OutputSpec/PlanStage/PlanDiagnostic/PortId/StageFlag`、C02 `FluidKey/ResourceKey/Unit.MB`、P038 `FluidUnit/FluidContainerKind` 纯值；集合 `copyOf`、可重入、无静态可变/时钟/随机/线程/IO/日志。
- **做到什么程度**：`compileRtsAutoCoreJava` + 4 个纯测试类全绿、0 failed；覆盖 C04 §7 #8/#14 与 C02 §7 #8/#9 的规划侧及 §7 全部 12 条；`autocore.plan.fluid` 零 `net.minecraft`/`cpw.mods`/`net.minecraftforge`/Gson/旧 `com.gtnhrts.*` import；**未实机**（真实桶/单元/罐读取与收据归 P038/P041/P042/P066/P067/P068）。

## 2. 上下文与接缝
- **只读**：`02` §7/§14、`04` §3.3/§4、`09` ADR-07/08、C04/C02/C05 相关节、P005/P038/P050/P057/P058 落盘公开面；不读旧 `ProductionPlanner`/研究。
- **P038 接缝**：复用 `FluidUnit`（1 桶/单元=1000 mB）、`FluidContainerKind`、`FluidEntity.wholeUnitOnly/capacityMb`、`FluidDualView`（每物理槽一条）、`SuperTankState`；P059 不另造流体键/单位/双视图/返壳数学。缺 `FluidUnit`/`FluidContainerKind` 或整单元规则不符 → `BLOCKED(P059, P038)`。
- **P057/P058 接缝**：P057 负责替代料选择并给出每流体需求（`consumeChanceBp` 最坏备料由 P060 算好后按最坏口径传入，本包不重复套公式）、消费 `FluidPlanResult` 装配 `PlanStage`；P058 提供 `batches`、流体 `batchQuantum`（C04：流体=1）、槽位/端口容量与并行分片、并保证同槽替代总量为 Q 的整数倍。两者公开入口未落盘或不符 → `BLOCKED(P059, P057/P058)`，不复制求解/批数。
- **P060–P064 接缝**：概率分类取 P060（本包只按 `guaranteed` 标记入账，不自行裁量概率信用）；候选排序归 P061、预算/取消/过期归 P062、穷尽证明归 P063；P064 只读 READY 计划；本包只报 `RTS-PLAN-005/007/010/015/002` 证据与原因。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/fluid/
  package-info.java FluidPlanCodes.java FluidCarrier.java FluidDemand.java FluidOutput.java
  FluidStageSpec.java FluidAllocation.java FluidByproduct.java FluidPlanResult.java FluidStartRules.java FluidPlanPass.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/
  FluidPlanningTest.java FluidUnitStartTest.java FluidByproductDrainTest.java FluidDualViewPlanTest.java
```
**禁止**：改 `rtsApi`/C04/C02/C05/P005/P038/P050/P057/P058/P060–P064/构建/CI/旧代码；新增 API 类型/错误码/单位/流体键/双视图/返壳数学；新增 `StockKey` 或与 C04 并行的别名；不触碰 `SharedPortPlanningTest`（共享端口并行分片归 P058/P068，本包仅在自身测试中断言流体/共享流体仓侧约束）。

## 4. 契约与类型（C04/C02）
- 复用 C04：`Ingredient`（`anyOfFluids`、`count`=mB、`consumeChanceBp`、`batchQuantum`、`use`）、`OutputSpec`、`StageFlag`、`PortId`、`PlanDiagnostic`、`PlanEdge`、`RTS-PLAN-005/007/010/015/002`；不新增错误码、不复制 `Recipe`/`PlanStage` 字段。
- 复用 C02/C03：`FluidKey`（unit=MB）、`ItemKey`、`ResourceKey.canonical()`、`Unit.MB`、`Observation`/`Confidence`；未知不当 0；mB 与容器实体是同一实物，只计一次；不跨物品件/流体求和、不折价。
- `FluidCarrier(FluidKey fluid, FluidContainerKind kind, int capacityMb, int count, int containedMb, boolean wholeUnitOnly)`：已确认物理形态标注；`count>=1`、`capacityMb>0`、`0<=containedMb<=count*capacityMb`，`wholeUnitOnly` 时只 0 或满；**只注解形态，不加入库存合计**。
- `FluidDemand(FluidKey fluid, int mbPerBatch, FluidContainerKind carrierKind, int containerCapacityMb, boolean wholeUnitOnly)`、`FluidOutput(FluidKey fluid, int mbPerBatch, boolean guaranteed, FluidContainerKind carrierKind, int containerCapacityMb)`：P057 已解析的每批流体行；`guaranteed` 取 P060（`chanceBp==10000` 的主产物/必得 extras）；`UNKNOWN` 容器不可用。
- `FluidStageSpec(int stageIndex, int batches, int batchQuantum, List<FluidDemand> demands, List<FluidOutput> outputs, int fluidInCapMb, int fluidOutCapMb, Set<PortId> fluidPorts, Set<PortId> sharedPorts)`：只含流体侧输入；容量为 P058 汇总后的可用余量（燃料流体不重复计）。
- `FluidAllocation(int stageIndex, ResourceKey fluid, int requiredMb, int startMb, int consumedMb, int residueMb, int wholeUnits, int returnedShells, FluidContainerKind carrierKind, int containerCapacityMb)`；`FluidByproduct(int stageIndex, ResourceKey fluid, int producedMb, int collectedMb, int residueMb, boolean guaranteed, int wholeUnits, FluidContainerKind carrierKind)`。
- `FluidPlanResult(boolean feasible, List<FluidAllocation> allocations, List<FluidByproduct> byproducts, Map<ResourceKey,Integer> consumedMb, Map<ResourceKey,Integer> guaranteedOutputsMb, Map<ResourceKey,Integer> chancedOutputsMb, Map<ResourceKey,Integer> drainResidueMb, Set<PortId> requiredPorts, Set<StageFlag> flags, List<PlanDiagnostic> diagnostics, String statusCode)`：`feasible=false` 时 `consumedMb`/`guaranteedOutputsMb` 为空，不报“已得”；`statusCode` 为空或 C04 已有码。
- 不变量：`requiredMb=mbPerBatch*batches`（`consumedMb` 即最坏备料口径；执行未耗部分按收据回账、不计产出）；`startMb` 为整单元上取整（或 `requiredMb`）；`startMb=consumedMb+residueMb`；`wholeUnits=startMb/unitMb`；`drainResidueMb` 只含待排液/回源余量，永不计入本阶段消耗、产出或下游可用；输出 `collectedMb+residueMb=producedMb`。

## 5. 实现规格
- **输入/输出**：`FluidPlanPass.plan(FluidStageSpec spec, Map<ResourceKey,Integer> confirmedStockMb)` 只读入参与已确认库存（C04：仅 `confirmedStock`）；输出 `FluidPlanResult`；不读世界/容器/UI/预留/未来产出；重复调用同输入同结果（纯函数、线程安全）。
- **单位与整批量子**：mB 整数运算；流体 `batchQuantum` 固定为 1，显式 Q>1 且不整除 `mbPerBatch` 或与槽容不相容 → `010`；整桶/整单元启动与收集才按 `capacityMb` 取整；不把分数 mB/半只当可用；`BUCKET/CELL` 满只整取整放，`TANK/SUPER_TANK` 可按实际 mB，`ITEM_CONTAINER` 不可分，`UNKNOWN` 拒绝 `002`。
- **整单元启动与余量**：`unitMb=capacityMb`（`wholeUnitOnly`）；`startMb=ceil(requiredMb/unitMb)*unitMb`；`residueMb=startMb-requiredMb` 留在机器/罐内，需在阶段末排液回源或有确认去向；`returnedShells=wholeUnits`（仅 `BUCKET/CELL` 且满只排空计壳；部分容器/罐不计壳）；不得把余量提前算作下游可用或本阶段消耗。
- **双视图与去重**：库存只由 `confirmedStockMb` 计一次，`FluidCarrier` 仅校验形态：容器 mB 与库存不符、同物理槽同时以 ITEM/FLUID 入账、同槽双占 → `015`；空桶/空单元不是流体，只按返壳处理；`SuperTankState` 混合/未知流体 → `002`；不凭容器数再加一份 mB。
- **副产与输出容量**：`producedMb=mbPerBatch*batches`；必得项入 `guaranteedOutputsMb` 并纳入完成条件/下游供给（不设关闭开关）；概率项入 `chancedOutputsMb`，不计入下游投入、不当到账保证；`wholeUnitOnly` 收集时 `collectedMb=floor(producedMb/unitMb)*unitMb`，`residueMb=producedMb-collectedMb`，否则 `collectedMb=producedMb`；容量按最坏可能产出（必得+概率+余量）核对，不足 → `015`，不得溢出不报。
- **共享流体/排液/端口**：共享只取显式 `PortTopology`/`SharedPortGroup`，不凭相邻/共墙推断；`requiredPorts` 仅列本阶段实际需要的 `FLUID_IN`/`FLUID_OUT`，属共享组则加 `StageFlag.SHARED_PORT`；共享输入合并投料只记一次；共享流体仓一次只装一种流体，异种占仓 → `015`；共享输出等全员收齐再交接（执行归 P068），共享能源不串行、不参与流体合并；余量无合法回源/排液/存储 → 候选不可行 `015`，不得丢料/倒掉/记作已得。
- **确定性与拒绝半对象**：输出 Map/List 按 `canonical()`/`stageIndex`/`PortId.value()` 稳定排序；无时钟/随机/HashMap 迭代序；构造校验失败抛 `IllegalArgumentException` 并带稳定码，不返回半初始化、不吞异常；`Observation=UNKNOWN` 或未知库存由 P057/P062 报 `001/UNSUPPORTED`，本包不当空。

## 6. 算法预置（整桶/整单元/双视图/副产/排液）
1. **整桶/整单元启动**：先按 `FluidDemand` 求 `requiredMb=mbPerBatch*batches`；确定容器规则（`wholeUnitOnly` 或 `kind` 为 `BUCKET/CELL/ITEM_CONTAINER`）；`startMb=ceilDiv(requiredMb, capacityMb)*capacityMb`；`consumedMb=requiredMb`；`residueMb=startMb-consumedMb`；`wholeUnits=startMb/capacityMb`；`returnedShells=kind∈{BUCKET,CELL}?wholeUnits:0`。例：600 mB/批×2 批=1200 mB，1000 mB 单元 → start=2000、consumed=1200、residue=800、2 只、返 2 壳；不得拆成 1.2 只，也不得把 800 记作消耗或下游可用。
2. **整桶/整单元收集（副产）**：`producedMb=count*batches`；整单元收集取 `collectedMb=floorDiv(producedMb, capacityMb)*capacityMb`、`residueMb=producedMb-collectedMb`、`wholeUnits=collectedMb/capacityMb`；罐/管道按实际 mB 收集。例：1200 mB 必得副产、1000 mB 单元 → 收 1000 + 余 200；不得造 1.2 只或四舍五入成 2 只；余 200 须有排液/存储去向。
3. **双视图**：库存 mB 与 `FluidCarrier` 形态是同一实物；`confirmedStockMb` 是唯一数量来源，carrier 校验“存在/容量/整单元/同槽唯一”；`containedMb` 总和超过或少于 `confirmedStockMb` 对应量、或同一槽双重呈现 → `015`；空单元/空桶只出现在返壳，不进 mB 库存。
4. **概率副产**：`guaranteed` 只由 P060 给出（`chanceBp==10000` 的主产物与必得 extras）；必得副产入 `guaranteedOutputsMb` 并计入完成条件；概率副产入 `chancedOutputsMb`，不供下游、不承诺到账，但最坏输出容量仍须容纳；概率主产物按最坏批数备料但受已确认库存封顶，目标数量不等于到账承诺（P060/P063）。
5. **排液与返壳**：输入余量、未满单元产出余量统一进 `drainResidueMb`，必须回源/回罐/入允许的输出箱或显式确认留存；返壳只在容器确被排空时计（`BUCKET/CELL`），部分容器/罐/超级缸不造壳；排液前不得 `RELEASING`（执行归 C05/P068）；无合法去处或容量不足 → `015`，禁止丢地/删除/倒掉/记为已得。
6. **共享流体仓/端口**：仅 `SharedPortGroup` 显式成员可合并投料；共享输入一次物理投入只记一次；共享流体仓一次一种流体，异种占仓排队/排空（`015` 冲突）；共享输出归属与逐口确认清空由执行态负责，本包只给 `requiredPorts`/`SHARED_PORT` 与容量证据；共享能源不串行；不凭相邻/共墙推断，默认并行分片归 P058。

## 7. 边界表（12 条，每条至少 1 个纯测试）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 600 mB/批×2 批，整单元 1000 mB | start=2000、consumed=1200、residue=800、2 只、返 2 壳；不拆半、不把余量记消耗 | `FluidUnitStartTest` |
| 2 | 1000 mB 满单元以 ITEM/FLUID 双视图出现 | 每物理槽只计一次；重复计/同槽双占 → `015`；空单元不进 mB | `FluidDualViewPlanTest` |
| 3 | 库存 1500 mB 对整单元 start=2000 mB | `007` 缺流体；不提前回账剩余 800；不报“已得” | `FluidPlanningTest` |
| 4 | 整单元不可拆、需求 600 mB、库存仅 600 mB | `010`（不足一个整单元）；补足一只 1000 mB 后整取+余量回流可用 | `FluidUnitStartTest` |
| 5 | 整单元收集 1200 mB 必得副产 | `collected=1000`+`residue=200`；不造 1.2 只；容量不足 → `015` | `FluidByproductDrainTest` |
| 6 | 概率流体副产 5000 bp | 进 `chancedOutputsMb`，不进 guaranteed、不供下游；当现货归 P060 `014` | `FluidByproductDrainTest` |
| 7 | 输出罐容量 < 必得+概率产出+余量 | `015`；不得溢出不报或只按必得算容量 | `FluidByproductDrainTest` |
| 8 | 共享流体仓两单异种流体，仅显式 `SharedPortGroup` | 一次一种；异种占仓排队/`015`；相邻共墙不推断共享 | `FluidPlanningTest` |
| 9 | 共享输入两单合并投料 | 一次物理投入只记一次 consumed；同份不得记给两台 | `FluidPlanningTest` |
| 10 | 输入/输出余量无回源/排液/存储去处 | 候选不可行 `015`；不丢料/不倒掉/不记已得；返壳仅满只排空计 | `FluidByproductDrainTest` |
| 11 | 未知容器/混合超级缸/未知流体 | `002`/不可用；不当 0、不当空、不猜；不缓存旧视图 | `FluidDualViewPlanTest` |
| 12 | 流体 mB 与物品件混算或跨单位求和 | 拒绝：不跨单位折算/求和；流体只按 mB 与整单元规则（`007/010/015`） | `FluidPlanningTest` |

## 8. 施工步骤
1. 从含 P038/P057/P058 的最新 `rewrite-v2` 拉 `pkg/P059-planner-fluid`；核对 C04/C02/C05 与 P038 公开面；缺 `FluidUnit`/`FluidContainerKind`/`FluidDualView` 或 P057/P058 入口 → `BLOCKED`，不复制求解/批数/双视图。
2. 先落 `FluidCarrier`/`FluidDemand`/`FluidOutput`/`FluidStageSpec`/`FluidStartRules`（校验与整单元公式）并补 `FluidUnitStartTest`；再落 `FluidAllocation`/`FluidByproduct`/`FluidPlanResult`/`FluidPlanPass`（双视图、副产、排液、共享流体仓）；`FluidPlanCodes` 只放 C04 已有码。
3. 写 4 个测试类，覆盖 §7 与 C04 §8 黄金向量中整单元/双视图/副产项；`BatchQuantumTest`/`SharedPortPlanningTest` 归 P058，本包只引用其批数与容量结果。
4. 运行 §9；确认无 MC/旧包 import、无 `StockKey`、无第二套单位；PR 写公式示例、测试输出、未实机、与 P057/P058/P060–P064 接缝；提交后不改写集外文件。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.FluidPlanningTest" --tests "com.gtnhrts.rts.test.autocore.plan.FluidUnitStartTest" --tests "com.gtnhrts.rts.test.autocore.plan.FluidByproductDrainTest" --tests "com.gtnhrts.rts.test.autocore.plan.FluidDualViewPlanTest" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 三条 `BUILD SUCCESSFUL`；4 个测试类全部通过、失败 0；`rtsPureTest` classpath 无 MC；`autocore.plan.fluid` 无 Forge/MC/Gson/旧 `com.gtnhrts.*` import；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。**未实机**：真实桶/单元/罐/超级缸/共享流体仓由 P038/P041/P042/P066/P067/P068 在实机手册验证，本包不写“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P059-planner-fluid`（从含 P038/P057/P058 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-plan-fluid): add whole-unit fluid start, byproduct and drain constraints`、`test(r2-plan-fluid): cover fluid start, dual view and byproduct drain`；不 force push、不自行合并。
- PR 标题 `[P059] 流体/单元启动、整桶与副产`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；正文按 `04` §5.2：写集/文件数、整单元公式与示例、双视图/副产/排液/共享流体规则、C04 #8/#14 与 C02 #8/#9 覆盖、测试输出、未实机、偏离/未解决、与 P057/P058/P060–P064 接缝。

## 11. 红线与回执
- 红线：只写 §3；不改 API/C04/C02/C05/P038/P057/P058/P060–P064/构建/CI/旧代码；不新增 API 类型/错误码/单位/流体键/双视图/返壳数学；不读世界/容器/UI/NBT/注册表/文件；不建预留/收据/端口 claim/任务；不把概率产出/残液/空单元当可用；不丢料/不拆整桶整单元/不重复计 mB；无时钟/随机/线程/IO/静态可变；不写团队/服务端。
- 回执（`04` §5.4）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`（缺 P038/P057/P058 入口或 C04/C02 类型不符 → `BLOCKED` + 缺口）；实际文件与 §3 对照；命令/通过数；未实机；偏离/未解决；给后继：P057/P058 传 `FluidStageSpec` 并用 `FluidPlanResult` 填 `PlanStage`/`requiredPorts`/`FLUID`，P060 决定概率信用，P061 排序，P062 预算，P063 证明，P068 共享端口 claim。
