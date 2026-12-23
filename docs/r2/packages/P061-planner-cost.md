# P061 · 成本模型、路线排序与确定性

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P061 · 成本模型、路线排序与确定性 |
| 模块 / 源集 | `pure` / `rtsAutoCore`（`autocore.plan.cost`，纯 Java；零 MC/Forge/Gson/旧代码；测试 `rtsPureTest`） |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W3 / W3-E / 61；与 P057–P063 写集不交 |
| 前置 / 后继 | P057（候选/目标）、P058（工时/批数）、P060（工具/概率）；后继 P062（预算/提交校验）、P063（证明引用排序）、P064（计划装配/服务）、P142（基准） |
| 契约引用 | C04 §4 成本与确定性、§6 错误码、§7 #18、§8 测试；C02 `ResourceKey.canonical()`/`Unit`；C05（执行只消费 READY 计划；本包不建预留）；`04` §3.3/§4 |
| 写集 | 新增 §3（10 生产 + 3 纯测试）；不改 `rtsApi`、P005/P050/P057–P060/P062–P064、构建/CI/旧代码 |
| 完成后状态 | `compileRtsAutoCoreJava` 通过；成本项排序、tie-break、阶段/边顺序、`inputHash`/`policyHash`/`planHash` 纯测全绿；无物品市场价/随机/墙钟；**未实机** |

## 1. 四层边界
- **做什么**：按 C04 `PlanPolicy.costOrder` 对可行路线候选做稳定排序；冻结每个 `CostTerm` 的方向与比较键（含 `MATERIAL` 的 canonical 基础资源向量、`RECIPE_ID` 与 `(recipeId, stageIndex, stageId, ResourceKey.canonical())` 稳定 tie-break）；校验策略/`tieBreakVersion`；提供阶段/边确定性排序与 `PlanHashes`（`inputHash`/`policyHash`/`planHash`）。
- **不做什么**：不求解/回溯/替代/批数/概率/工具/燃料（P057–P060）、不算流体容量/副产（P059）、不预算/取消/提交/过期判定（P062）、不生成短缺证明/诊断树（P063）、不建预留/收据/任务、不读世界/UI/未来产出、不做服务端/团队。
- **以什么形式**：`autocore.plan.cost` 纯 Java record/enum 与无状态算法类；只消费 C04 `PlanPolicy/Plan/PlanStage/PlanEdge/PlanRequest/RouteCandidate` 语义与 `CostTerm`、C02 `ResourceKey`；集合 `copyOf`、可重入、无静态可变/时钟/随机/线程/IO/日志。
- **做到什么程度**：`compileRtsAutoCoreJava` + 3 个纯测试类全绿、0 failed；覆盖 C04 §7 #18 与 §7 全部 12 条；同输入/策略/预算/数据版本得到同阶段顺序、同边顺序、同 `planHash`；`autocore.plan.cost` 零 MC/Forge/Gson/旧 `com.gtnhrts.*` import；**未实机**（纯排序/哈希，无运行面）。

## 2. 上下文与接缝
- **只读**：`02` §7/§14、`04` §3.3/§4、`09` ADR-07/08/17、C04 §4/§6/§7/§8、C02 §2；P005/P050/P057/P058/P060 落盘公开面；不读旧 `ProductionPlanner`/研究。
- **P057 接缝**：P057 产出候选集与每个候选的 `RouteCandidate`（工序/批数/工时/基础资源向量/工具使用/机器 tier/pin/回收标记/可行性）；P061 只排序可行候选并给 `RouteRanking`；P057 负责回溯/替代/循环与缺料；pin 不可满足的 `012` 与仅回收的 `011` 由 P057/P063 归因，P061 只按策略过滤/排序并给同码诊断。
- **P058/P060 接缝**：`durationTicks` 总工时、`tinkersUses`/`toolUses`、`materialBase` 由 P058/P060/P057 汇总后传入；P061 不重新计算它们；概率/必得/燃料不影响成本项语义，除非已落入 `MATERIAL`/`DURATION`/`TINKERS`。
- **P062–P064 接缝**：P062 用 `PlanHashes.policyHash/inputHash` 校验策略/输入变化，用 `planHash` 判定预览与复算是否同结果；`PlanHashes.diff` 可给出阶段/边差异供 P064 记 `RTS-PLAN-006`；`RTS-PLAN-018` 由 P062 在哈希不符/不可执行时返回 `STALE`。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/cost/
  package-info.java CostCodes.java CostOrderValidator.java CostVector.java RouteCandidate.java
  CostModel.java RouteRanking.java RouteRanker.java TieBreak.java DeterministicOrder.java PlanHashes.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/
  PlanDeterminismTest.java CostOrderTest.java TieBreakTest.java
```
**禁止**：改 `rtsApi`/C04/C02/C05/P005/P050/P057–P060/P062–P064/构建/CI/旧代码；新增/改名/重排 `CostTerm`、`PlanPolicy`、`EdgeKind`、`StageFlag`；新增错误码/排序别名/价格字段；不触碰 `BatchQuantumTest`/`ProbabilityExtrasPlanTest`/`PlanBudgetCancelTest`（归 P058/P060/P062）；不写实现代码到其它包。

## 4. 契约与类型（C04/C02）
- 复用 C04：`PlanPolicy`（`mode/pins/allowRecycle/allowChancedTarget/allowUnverifiedStation/costOrder/tieBreakVersion`）、`CostTerm`、`Plan/PlanStage/PlanEdge/PlanRequest`、`RecipeId.canonical()`、`ResourceKey.canonical()`、`PlanDiagnostic`、`RTS-PLAN-002/011/012/018`；不复制 C04 字段、不定义第二套策略或成本枚举。
- 复用 C02：`ResourceKey` 的 `Unit`（COUNT/MB）与 `canonical()`；`MATERIAL` 向量的每个 key 只按自身单位比较，不把件与 mB 相加、不折价；`canonical()` 是唯一稳定排序键。
- `RouteCandidate(RecipeId recipeId, int stageIndex, String stageId, int depth, boolean pinned, boolean recycle, int tinkersUses, Map<ResourceKey,Long> materialBase, long durationTicks, int machineTier, boolean feasible, String statusCode)`：`stageIndex>=0`、`durationTicks>=0`、`tinkersUses>=0`、`machineTier>=0`；`materialBase` 不可变、按 canonical 排序、去零项；`feasible=false` 不参与排序；`statusCode` 为空或 C04 已有码。
- `CostVector(boolean pin, boolean recycle, int tinkersUses, Map<ResourceKey,Long> materialBase, long durationTicks, int machineTier, String recipeKey)`：由 `RouteCandidate` 归一；`recipeKey=recipeId.canonical()`；不引入价格/货币/权重字段。
- `RouteRanking(List<RouteCandidate> ordered, List<PlanDiagnostic> diagnostics)`：`ordered` 只含可行且被策略允许的候选；诊断顺序稳定；`CostCodes` 只放 C04 已有码。
- `CostOrderValidator`：`static void validate(PlanPolicy policy)`（非法抛 `IllegalArgumentException` 带稳定码）、`static List<CostTerm> effectiveOrder(PlanPolicy policy)`（返回 `costOrder` 副本；不自动补默认项）；`CostModel`：`static Comparator<RouteCandidate> comparator(PlanPolicy)`、`static int compare(RouteCandidate a, RouteCandidate b, PlanPolicy)`。
- `TieBreak`：`static int compare(RecipeId, int, String, ResourceKey)` 与 `static String key(...)`；`DeterministicOrder`：`orderStages(List<PlanStage>)`、`orderEdges(List<PlanEdge>)`、`canonicalMap(Map<ResourceKey,Integer>)`；`PlanHashes`：`inputHash(PlanRequest)`、`policyHash(PlanPolicy, PlanBudget)`、`planHash(Plan)`、`diff(Plan preview, Plan recomputed)`（只读值比较，不参与排序）。
- 不变量：`costOrder` 非空、无重复、末项必须 `RECIPE_ID`；`tieBreakVersion` 仅 `"v1"`；同一候选集与策略排序结果与输入顺序无关；`planHash` 不含 `id`/`previewOf`/`elapsedMillis`/`nodesVisited`；`CostModel` 只读 `PlanPolicy` 与候选，不读世界/时钟/随机。

## 5. 实现规格
- **策略校验**：`PlanPolicy` 非空；`mode` 非空；`costOrder` 非空、无 null、无重复、末项为 `RECIPE_ID`；`tieBreakVersion` 必须等于 `"v1"`（其它版本 → `RTS-PLAN-002`，不以默认顶替）；`pins` 的 key/`RecipeId` 非空且一一对应；`allowRecycle/allowChancedTarget/allowUnverifiedStation` 视为显式值。非法策略在排序前拒绝（`IllegalArgumentException`，P057/P064 映射 `UNSUPPORTED/002`），不产出半排序结果、不静默回落默认策略；默认值即 C04：`AUTO`、空 pin、`allowRecycle=false`、`allowChancedTarget=true`、`allowUnverifiedStation=false`、`[PIN,RECYCLE,TINKERS,MATERIAL,DURATION,MACHINE_TIER,RECIPE_ID]`、`"v1"`。
- **候选过滤与 pin**：只排序 `feasible=true` 候选；`policy.allowRecycle=false` 时排除 `recycle=true` 候选并记 `011` 诊断（仅回收路线由 P057/P063 判 `011`/`NO_SOLUTION`）；`allowRecycle=true` 时保留，回收候选由 `RECYCLE` 成本项排非回收之后，但显式 pin 的回收候选可经 `PIN` 优先；`pinned` 只表示“满足当前 pin”，不满足 pin 的候选不得标 `pinned`，pin 不可满足的 `012` 由 P057/P063 给证明；P061 不悄悄放宽 pin。
- **逐项比较**：按 `effectiveOrder` 依次比较，首个非零差值决定；`costOrder` 未列出的项不参与（例如省略 `DURATION` 则工时不影响排序）；各成本项方向见 §6；相等进入下一项；全部相等进入 `TieBreak`。禁止把多个成本项相加/加权/折算成单一分数。
- **MATERIAL**：`materialBase` 向量按 `ResourceKey.canonical()` 升序；比较时对两侧 key 并集按 canonical 升序逐 key 比较 `Long` 值（缺项为 0），小者优；全等则向量等；不跨 key 求和、不把 COUNT 与 MB 相加、不折价、不引入市场价；同 key 才比较数量。
- **稳定 tie-break 与顺序**：所有成本项相等后按 `(recipeId.canonical(), stageIndex, stageId, ResourceKey.canonical())` 升序（`stageId` 空串按 `""`，`ResourceKey` 缺省按 `""`）；`stageIndex` 从 0 连续；输入候选先复制并按同一键排序，再稳定排序，保证输入乱序/重复给同结果；阶段按 tie-break 键排序，边按 `(fromStage, toStage, EdgeKind 枚举序, resource.canonical(), amount)` 排序；Map 输出按 canonical 排序，禁止依赖 `HashMap`/`HashSet` 迭代序、对象 identity、线程调度、随机数或墙钟。
- **哈希与差异**：`inputHash` = SHA-256(UTF-8, 长度前缀/转义 canonical 文本)，覆盖 `PlanRequest` 的 `generation`、`worldRevision`、`goal`、`confirmedStock`（canonical 排序）、`observation`、`catalog`（id/revision/配方 canonical 内容）、`stations`、`topology`；不含 `requestId`、`previewOf`、`elapsedMillis`、`nodesVisited`。`policyHash` 覆盖 `PlanPolicy` 全部字段与 `PlanBudget` 全部六项。`planHash` 覆盖 `status`、`goal`、`generation`、`worldRevision`、`inputHash`、`policyHash`、`stages`（按序）、`edges`（按序）、`baseResourcesUsed`、`shortages`（稳定序）、`diagnostics`（稳定序）；排除 `id`/`previewOf`/`elapsedMillis`/`nodesVisited`。哈希为小写十六进制 64 字符；相同内容必同哈希、不同内容必不同哈希（不承诺抗碰撞外的语义）；`diff` 只按值比较阶段/边/数量，供 P062/P064 判 `RTS-PLAN-006`。
- **无市场价/无随机**：禁止任何物品价格表、货币、汇率、权重系数、随机扰动、期望值折价、墙钟耗时权重；`elapsedMillis` 只作 `Plan` 字段记录，不参与成本/排序/哈希；`DURATION` 只指配方/总工时 `durationTicks`；`PlanMode` 对排序无影响（候选集由 P057 决定）；确定性失败（哈希/策略异常）走 `RTS-PLAN-002/018`，不重试/不随机重排。
- **拒绝半对象**：构造校验失败抛 `IllegalArgumentException` 并带稳定码；不返回半初始化候选/排序/哈希；不吞异常；不打印日志/诊断到文件；诊断只含码/键/step，不含显示名/NBT/对象引用。

## 6. 算法预置（成本/tie-break/无市场价）
1. **策略校验与有效顺序**：校验 `costOrder` 非空、无重复、末项 `RECIPE_ID`；`tieBreakVersion=="v1"`；返回 `effectiveOrder` 副本；默认策略按 C04 冻结；非法直接拒绝（`002`），不补默认、不重排用户顺序。
2. **逐项方向**：`PIN`：满足 pin 的候选成本 0、否则 1（不满足者实际由 `pinned` 标记/上游过滤，但比较方向固定）；`RECYCLE`：非回收 0、回收 1；`TINKERS`：`tinkersUses` 小者优；`MATERIAL`：canonical 基础资源向量按 §5 比较，小者优；`DURATION`：`durationTicks` 小者优；`MACHINE_TIER`：`machineTier` 小者优（不使用“更高级机器更快”等隐含权重）；`RECIPE_ID`：`recipeId.canonical()` 按 UTF-16 码元字典序小者优。每项独立比较，不相加/不加权。
3. **MATERIAL 向量**：`materialBase` 去零并按 canonical 排序；比较 `union(keysA,keysB)` 的 canonical 升序；首个 `A[k]!=B[k]`（缺项 0）决定；如 A=`{copper:4}`、B=`{copper:4,tin:1}` → 首差 `tin`：0<1，A 优；A=`{copper:5}`、B=`{copper:4,tin:9}` → copper 5>4，B 优；不因 tin 少而抵消 copper 多，不做总件数/总 mB/总价求和。
4. **tie-break 与阶段/边顺序**：成本全等后依次比较 `recipeId.canonical()`、`stageIndex`、`stageId`、`ResourceKey.canonical()`；阶段/边按 §5 键排序，保证同输入多次规划、不同 JVM、不同 HashMap 容量下顺序相同；对重复候选保留稳定输入序作为最后手段（去重后不应有重复；若重复，按相同键保留先出现者并给诊断，不随机选）。
5. **哈希**：`inputHash`/`policyHash`/`planHash` 用同一 canonical 编码器（字段名前缀+长度/转义，集合先稳定排序）与 SHA-256；`planHash` 不含 `id/previewOf/elapsedMillis/nodesVisited`；两次相同输入/策略/预算必须同 `planHash` 与同 `stages/edges`；`preview` 与 `submit` 复算若阶段/边/数量变化则 `planHash` 变，由 P062 记 `006` 或 `STALE`（018）。
6. **无市场价与确定性**：不读取/不接受任何价格、货币、汇率、玩家偏好权重、随机源、当前时间；`costOrder` 之外的量（如 `elapsedMillis`、节点数、显示名、距离、坐标）不参与排序；同输入/策略/预算/数据版本必得同一排序与哈希；违反即按 `RTS-PLAN-018` 拒绝执行（P062/P064），不得“重试碰运气”。

## 7. 边界表（12 条，每条至少 1 个纯测试）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 两次相同 `PlanRequest`/策略/预算 | 同 `stages`/`edges` 顺序与同 `planHash`；不同 JVM/乱序输入一致 | `PlanDeterminismTest` |
| 2 | `costOrder` 为空/重复/末项非 `RECIPE_ID` | 拒绝 `002`；不自动补默认项、不重排；不产出排序结果 | `CostOrderTest` |
| 3 | `tieBreakVersion` 非 `"v1"` | 拒绝 `002`；不静默用 `v1` 顶替；不执行 | `CostOrderTest` |
| 4 | MATERIAL 物品+流体混合向量 | 按 canonical 逐 key 比较；不跨单位求和、不折价、无市场价 | `CostOrderTest` |
| 5 | 两候选 MATERIAL 相同、DURATION 不同 | 由 `DURATION` 小者优；再相同由 `MACHINE_TIER` 小者优 | `CostOrderTest` |
| 6 | 低 tier 慢机器 vs 高 tier 快机器（未列权重） | 只按 `costOrder` 各项；`MACHINE_TIER` 低者优；不因“更快”擅自换序 | `CostOrderTest` |
| 7 | `allowRecycle=false` 的回收候选 | 排除并记 `011`；仅回收路线由 P057/P063 判 `011`/`NO_SOLUTION`；不排后面充数 | `CostOrderTest` |
| 8 | `allowRecycle=true` 回收候选（非 pin/显式 pin） | 非 pin 排非回收之后；显式 pin 可经 `PIN` 优先；不静默允许越权回收 | `CostOrderTest` |
| 9 | 显式 pin 与候选/不可满足 pin | 满足 pin 者优先；不可满足 pin → `012`（P057/P063 证明）；P061 不悄悄放宽 pin | `TieBreakTest` |
| 10 | 成本项全等、仅 recipeId/stageIndex/stageId/resource 不同 | 按 `(recipeId, stageIndex, stageId, ResourceKey.canonical())` 升序；输入乱序结果相同 | `TieBreakTest` |
| 11 | 插表/换 Map 迭代顺序/改 `elapsedMillis`/`nodesVisited`/`id` | 排序与 `planHash` 不变；阶段/边内容变化则 `planHash` 变 | `PlanDeterminismTest` |
| 12 | `costOrder` 省略 `DURATION`；或尝试注入价格/货币/随机 | 省略项不参与排序；价格/货币/随机不被接受/不使用；仅 C04 `CostTerm` | `CostOrderTest` |

## 8. 施工步骤
1. 从含 P057/P058/P060 的最新 `rewrite-v2` 拉 `pkg/P061-planner-cost`；核对 C04 §4/§6/§7、C02、P005/P057/P058/P060 公开面；缺 `RouteCandidate` 所需字段或 C04 `CostTerm`/`PlanPolicy` 不符 → `BLOCKED(P061, P057/P058/C04)`，不复制候选/求解/API。
2. 先写 `CostOrderValidator`/`CostVector`/`CostModel`/`TieBreak` 与单测（方向/MATERIAL/非法策略）；再写 `RouteCandidate`/`RouteRanking`/`RouteRanker`、`DeterministicOrder`/`PlanHashes`；`CostCodes` 只放 C04 已有码。
3. 写 3 个测试类覆盖 §7 与 C04 §8 黄金向量中排序/确定性项（`P06–P14` 相关项由 P057 夹具提供）；`PlanDeterminismTest` 断言同输入两次/乱序输入/不同迭代序同结果。
4. 运行 §9；确认无 `StockKey`/随机/时钟/价格表/旧包 import；PR 写成本方向表、哈希覆盖字段、tie-break 示例、测试输出、未实机、与 P057/P058/P060/P062/P063/P064 接缝；只改写集内文件。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.PlanDeterminismTest" --tests "com.gtnhrts.rts.test.autocore.plan.CostOrderTest" --tests "com.gtnhrts.rts.test.autocore.plan.TieBreakTest" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 三条 `BUILD SUCCESSFUL`；3 个测试类全部通过、失败 0；`rtsPureTest` classpath 无 MC；`autocore.plan.cost` 无 Forge/MC/Gson/旧 `com.gtnhrts.*` import；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。**未实机**：纯排序/哈希无运行面，由 P064/P142/P147 间接覆盖。

## 10. GitHub 交付
- 分支 `pkg/P061-planner-cost`（从含 P057/P058/P060 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-plan-cost): add deterministic cost order, tie-break and plan hashes`、`test(r2-plan-cost): cover cost vectors, pins, recycle order and determinism`；不 force push、不自行合并。
- PR 标题 `[P061] 成本模型、路线排序与确定性`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；正文按 `04` §5.2：写集/文件数、成本项方向/`MATERIAL` 向量规则、tie-break 键、哈希覆盖字段与排除项、无市场价/无随机证据、C04 #18 覆盖、测试输出、未实机、偏离/未解决、与 P057/P058/P060/P062/P063/P064 接缝。

## 11. 红线与回执
- 红线：只写 §3；不改 API/C04/C02/C05/P005/P050/P057–P060/P062–P064/构建/CI/旧代码；不新增/改名/重排 `CostTerm`、错误码、价格/货币/权重字段；不读世界/UI/未来产出/NBT/文件；不建预留/收据/任务；不随机/不用墙钟/不依赖 HashMap 迭代序/对象 identity；不把 `elapsedMillis`/节点数/显示名/距离当成本；不写团队/服务端。
- 回执（`04` §5.4）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`（缺 P057/P058/P060 候选字段或 C04 类型不符 → `BLOCKED` + 缺口）；实际文件与 §3 对照；命令/通过数；未实机；偏离/未解决；给后继：P057 用 `RouteRanker.rank` 选最优路线并按 `DeterministicOrder` 装配，P062 用 `PlanHashes.policyHash/inputHash/planHash` 做过期/复算判定，P063 引用排序/哈希证据，P064 只按 READY 计划建预留并记录 `006/018`。
