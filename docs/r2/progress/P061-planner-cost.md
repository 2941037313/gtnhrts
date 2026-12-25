# P061 · 成本模型、路线排序与确定性 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_DEPUTY_PRE_REVIEW_AND_MERGE**（11 生产源文件 + 3 纯测试类 **14 @Test** 全绿；纯排序/哈希、未实机）
- 分支 / worktree：`pkg/P061-planner-cost` @ `.agents/worktrees/P061-planner-cost`
- 基线：从 `rewrite-v2@9ae6469d`（代码 `d5f8cfd3`，86包）新建；最终 merge `rewrite-v2@a5171e76`（代码 `9dd15f17`，含 P102 等最新主线）；最终 HEAD 见回执
- 执行者：年糕（dsh-3）；按流程最终先请豆沙预复核再报山楂终审。

## 写集（严格 §3；仅新增，未改 README/他包）

- `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/cost/**`：**§3 逐项列出 11 个源文件**（其中 10 个类/枚举 + `package-info.java`；文档头部写“10 生产”疑为未计 package-info，本包按 §3 逐项全落）：
  `package-info, CostCodes, CostOrderValidator, CostVector, RouteCandidate, CostModel, RouteRanking, RouteRanker, TieBreak, DeterministicOrder, PlanHashes`。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/**`：**3 测试类 14 @Test**：
  `PlanDeterminismTest` 5、`CostOrderTest` 5、`TieBreakTest` 4。
- 仅本包交接 `docs/r2/progress/P061-planner-cost.md`；**未改共享 README/其它 docs/API/C04/C02/C05/P005/P050/P057–P060/P062–P064/build/CI/旧代码/旧测试**。无新增语言/资源/错误码/价格/货币/权重字段。生产只 import `api.plan`/`api.recipe`/`api.resource` + JDK（`java.lang.reflect` 用于只读规范化 API record 值）；无 MC/Forge/Gson/旧 `com.gtnhrts.*`/随机/墙钟/线程/IO/静态可变。

## 实现摘要

- **`CostCodes`**：只用既有 C04 码 `RTS-PLAN-002/011/012/018`；`KEY_PREFIX="rts.automation.plan.cost.diag."`；`isKnownPlanCode` 仅接受 `RTS-PLAN-[0-9]{3}` 既有格式；`diagnostic/error/warn` args 仅 String/Integer/Long/Boolean并排序；`sorted` 按 stageIndex→code→nodeKey→messageKey→severity→args canonical 排序去重。
- **`CostOrderValidator`**：`validate(PlanPolicy)` 校验 policy/mode/costOrder 非空/无 null/无重复/末项 RECIPE_ID、tieBreakVersion 恰 `"v1"`、pins 非空 key/recipeId；`effectiveOrder` 校验后返回 `List.copyOf(policy.costOrder())`，不补默认、不重排、不可变。非法在 validator 抛 `IllegalArgumentException` 带 `RTS-PLAN-002`；注意 `PlanPolicy` 公开构造器已先拒绝空/重复/末项非 RECIPE_ID/非 v1（抛无 P061 前缀的 IAE；P061 无法在其构造前加码），本包 validator 仍全部复核，见 caveat。
- **`CostVector` / `RouteCandidate`**：`CostVector(pin,recycle,tinkersUses,materialBase,durationTicks,machineTier,recipeKey)` 归一 `materialBase`（canonical 排序、去零项、负值拒绝、不可变）；`RouteCandidate(recipeId,stageIndex,stageId,depth,pinned,recycle,tinkersUses,materialBase,durationTicks,machineTier,feasible,statusCode)` 校验 recipeId 非空、stageIndex/depth/tinkersUses/durationTicks/machineTier 非负、material 归一、statusCode 空或 `RTS-PLAN-[0-9]{3}`，`costVector()` 提供归一视图；无价格/货币/权重字段。
- **`TieBreak`**：冻结 `(recipeId.canonical(), stageIndex, stageId, ResourceKey.canonical())` 升序；null recipe/resource 视为 `""`，null stageId 规范为 `""`；`key(...)` 长度前缀无歧义稳定串。**契约签名 GAP**：§4 仅写 `static int compare(RecipeId,int,String,ResourceKey)`（单个四元组），无法成对比较；本包提供成对 **8 参** `compare(左侧四元组,右侧四元组)`、`compare(RouteCandidate,RouteCandidate)`，并保留四参 `compare(...)` 对空哨兵元组的确定性比较（排序路径不用四参）。见 caveat。
- **`CostModel`**：`comparator(policy)` 校验一次策略；`compare(a,b,policy)` 逐项按 `effectiveOrder` 做**字典序**比较，首个非零决定，各项不求和/不折算/不加权；全部成本项相等后走 `TieBreak.compare(candidateA,candidateB)`。方向：`PIN` pinned 0/否则1；`RECYCLE` 非回收0/回收1；`TINKERS` 小者优；`MATERIAL` canonical 向量小者优；`DURATION` 小者优；`MACHINE_TIER` 小者优（不给高档机速度抵扣）；`RECIPE_ID` canonical 字典序小者优。`compareMaterial` 对两侧 materialBase 归一后取 union key canonical 升序逐 key 比较 Long（缺项0），不跨 key 求和、不把物品 COUNT 与流体 MB 折价；未列出的成本项（如省略 DURATION）不参与，哪怕候选在这些字段上不同。
- **`RouteRanker` / `RouteRanking`**：`RouteRanker.rank(List<RouteCandidate>,PlanPolicy)` → `RouteRanking(ordered,diagnostics)`。只将 feasible 且策略允许候选放入 ordered（按 CostModel comparator 稳定排序）；`allowRecycle=false` 时排除 recycle=true 候选（包括 pinned 回收候选），为每个排除候选记 `RTS-PLAN-011 ERROR` nodeKey=recipeId.canonical；infeasible 候选不参与排序，仅其 statusCode 为 011/012 时携带同码 ERROR 诊断，不生成半排序。pins：仅可行允许且 `pinned=true` 且 recipeId 等于 policy pin 目标 RecipeId 的候选可满足对应 pin；未满足的每个 pin 记 `RTS-PLAN-012 ERROR`（stageIndex=-1, nodeKey=pin.key.canonical, args recipeId）；不把未 pinned 候选改写为 pinned、不把它放入 ordered 前伪装满足；无 pin 不推断。`RouteRanking` 防御拷贝/排序诊断、ordered 只允许 feasible、不可变；无 007/008/009 等别包码、不新码。`allowRecycle=true` 时回收候选保留，顺序由 costOrder 决定：默认 PIN 在 RECYCLE 前→显式 pinned 回收可优先；`[RECYCLE,PIN,RECIPE_ID]` 时非回收先；不静默允许越权回收。
- **`DeterministicOrder`**：`orderStages(List<PlanStage>)` 排序键=同 `TieBreak` 身份 `(stage.recipeId.canonical(), stage.index, stage.stageId, null)`（recipeId 先于 index，按 §5“阶段按 tie-break 键”实现；见 caveat）；`orderEdges` 按 `(fromStage,toStage,EdgeKind.ordinal,resource.canonical(),amount)`；`canonicalMap` 按 ResourceKey.canonical 排序、非负校验、返回不可变 LinkedHashMap；均复制输入不改原集合。
- **`PlanHashes`**：纯 SHA-256 canonical 编码（UTF-8），返回 **64 位小写 hex**（无 `sha256:` 前缀）；domain 前缀 `r2plan-v1|input|` / `|policy|` / `|plan|`；`field(name,value)` 与 `encode` 均长度前缀/转义；null/primitive/String/Enum/Optional/Record/数组/Map/Set/Collection 全覆盖（Map keys 与 Set 元素按编码排序；List 保留顺序；Record 按 `getRecordComponents` 声明序 + 公共 accessor 只读反射）。无价格/墙钟/随机/身份哈希。
  - `inputHash(PlanRequest)` 覆盖 `generation`、`worldRevision`、`goal`、`confirmedStock`（Map canonical sorted key 编码）、`observation`、`catalog`（仅 `catalogId`、`revision`、`recipes` 全内容；**不含 catalog.diagnostics**）、`stations`（完整列表值）、`topology`（完整值）；**不含 `requestId`、`policy`、`budget`**（policy/budget 归 policyHash）。
  - `policyHash(PlanPolicy,PlanBudget)` 覆盖 PlanPolicy 全部 7 项（mode、pins 排序、allowRecycle、allowChancedTarget、allowUnverifiedStation、costOrder 顺序、tieBreakVersion）与 PlanBudget 全部 6 项（maxDepth/maxNodes/maxMillis/maxStages/maxCandidatesPerNode/maxAlternativesPerIngredient）；校验 policy。
  - `planHash(Plan)` 覆盖 `status`、`goal`、`generation`、`worldRevision`、`inputHash`、`policyHash`、`stages`（按序）、`edges`（按序）、`baseResourcesUsed`（map canonical sorted）、`shortages`（按编码稳定排序）、`diagnostics`（按编码稳定排序）；**排除** `id`、`previewOf`、`elapsedMillis`、`nodesVisited` 与 `planHash` 自身字段。
  - `diff(Plan preview, Plan recomputed)` 只按值比较 `goal`、`stages`、`edges`、`baseResourcesUsed`（阶段/边/数量），返回自有嵌套 record `Diff(boolean changed,List<String> differences)`（`isEmpty()/hasChanges()`），**忽略** id/previewOf/elapsedMillis/nodesVisited/status/inputHash/policyHash/planHash/diagnostics/shortages；用于 P062/P064 判 `RTS-PLAN-006`。返回类型契约未明示，见 caveat。

## 验证（最终合并基线 `rewrite-v2@a5171e76`，代码 `9dd15f17`）

- 环境：`%TEMP%\gtnhrts-p087-ascii` ASCII 镜像；JDK25.0.1；GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-clean`，离线。
- 编译：`.\gradlew.bat compileRtsAutoCoreJava --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 16s**（生产首次编译）。
- 定向：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.PlanDeterminismTest" --tests "com.gtnhrts.rts.test.autocore.plan.CostOrderTest" --tests "com.gtnhrts.rts.test.autocore.plan.TieBreakTest" --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 19s**；**14/14 PASSED**（PlanDeterminism5、CostOrder5、TieBreak4）。
- 合并最新主线：先在 `9ae6469d` 上 `r2Check` 纯绿但 r2Test 1 失败为 `UpdateUrlSecurityTest.packageScriptDoesNotInstallKillProcessesOrDownloadFromTheNetwork`：ASCII 镜像缺仓库根 `package.ps1`（非代码失败），复制根 `package.ps1` 到镜像后重跑全绿；随后合并最新 P102 主线 `a5171e76`（代码 `9dd15f17`）重跑最终整树：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m44s**；纯测试 **1033/1033 PASSED**（241 纯套件 bad0，含 P061 14）+ `r2Test` **686/686 PASSED**（157 类）=总 **1719/1719 PASSED**。
- 生产11/测试3类14；无 lang/资源/新错误码/API/他包/README 修改；红线扫描无 MC/Forge/Gson/旧包/随机/墙钟/IO/静态可变（注释中“no price”字样仅说明无价格字段）。

## 边界表 §7 12 条覆盖（测试名）

1. 同请求同策略/预算两次与乱序输入同顺序/同 planHash：`PlanDeterminismTest.inputHashCovers...`（同输入/映射顺序/排除id）、`policyHashCovers...`、`planHashCoversRouteContent...`（同内容不同id/preview/time/nodes同hash）、`CostOrderTest.recycle...`（乱序 rank 同 ordered）、`TieBreakTest.equalCostCandidates...`（4种输入排列同 ordered）、`PlanDeterminismTest.stagesEdgesMaps...`。
2. `costOrder` 空/重复/末项非RECIPE_ID 拒绝不补默认：`CostOrderTest.invalidPolicyOrder...`（PlanPolicy 公开构造器先拒绝；validator null/有效 omission；见 caveat API 先拒）。
3. `tieBreakVersion!="v1"` 拒绝：`CostOrderTest.invalidPolicyOrder...`（构造器拒 v2，validator校验v1；无默认替换）。
4. MATERIAL 物品+流体混合 canonical 逐key无价：`CostOrderTest.materialVector...`（a/b 混合、fluid vs item、零项、负值拒绝、不可变）。
5. MATERIAL相同/DURATION不同→DURATION小优，再相同MACHINE_TIER小优：`CostOrderTest.eachTerm...`（DURATION/tier单项方向 + 默认顺序）；`omittedDuration...`。
6. 低tier慢 vs 高tier快：`CostOrderTest.omittedDuration...` 与 `eachTerm...`（默认 DURATION 前→快者优；省略DURATION→低tier优；不擅加“更快”权重）；`CostOrderTest.eachTerm` `slowLowTier` 对照。
7. allowRecycle=false 回收候选→排除+011：`CostOrderTest.recycleFilter...` normal/onlyRecycle/pinnedForbidden。
8. allowRecycle=true 回收候选：默认 RECYCLE 后非回收；`[RECYCLE,PIN,RECIPE_ID]` 下非回收先于 pinned回收；显式 pinned 回收在默认 PIN 先于 RECYCLE 优先；不越权（`CostOrderTest.recycleFilter...`）。
9. 显式pin/不可满足→012/不悄悄放宽：`TieBreakTest.explicitPin...`（unpinned不满足、错误pin recipe不满足、infeasible pinned不满足、候选若pinned标记不改写、ordered排除infeasible）；`CostOrderTest.recycleFilter...` pins部分。
10. 成本全等仅 recipeId/stageIndex/stageId/resource 不同→TieBreak升序/乱序相同：`TieBreakTest.tieBreak...`（8类比较方向、key null规范化、distinct key）、`equalCostCandidates...`（stage index/stageId、乱序）、`chainedTieBreakKeys...`、`PlanDeterminismTest.stagesEdges...`（stages/edges canonical）。
11. 插表/换Map序/改elapsed/nodes/id：排序/planHash不变；阶段/边/数量变则planHash变：`PlanDeterminismTest.planHashCovers...`（id/preview/elapsed/nodes不改；diagnostics改planHash变但diff不变；generation/revision/goal/input/policy/stage/edge/base改必变）、`inputHashCovers...`（stock map逆序同hash）、`stagesEdgesMaps...`。
12. 省略DURATION不参与；价格/货币/随机不接受不使用：`CostOrderTest.omittedDuration...`（同tier不同duration比较==0；有tier时仅tier决定）、`eachTerm...`（全CostTerm无价格/权重枚举，纯顺序不求和）、`PlanDeterminismTest.policyHash...`（Section仅C04字段）、生产无价格/货币/随机/时钟字段与调用。

## Caveats / CONTRACT-GAP / 偏离

1. **纯模型/未实机**：仅输入快照/record 的排序/哈希/差异，不读取世界/UI/机器/未来产出/NBT/文件/库存预留；未提交/预算/取消/证明/装配/执行；无真实随机/概率/工时测算/机器速度/物品价格；P057/P058/P060/P062/P063/P064/P142/P147 未接线/未实机/未打包；无独立 reviewer（待豆沙预复核+山楂终审）。
2. **§3 文件数文档矛盾**：头部写“10 生产 + 3 纯测试”，§3 逐项列 **11 `cost/*.java`**（10 类+`package-info.java`）+3测试；本包按逐项写集全部实现11（实际新增14 源文件+本交接）。若总控计数按“不含package-info=10生产”则取10 classes+package-info存疑请裁定；测试确为3类14 @Test。
3. **TieBreak.compare 契约签名缺口**：§4 写 `static int compare(RecipeId,int,String,ResourceKey)` 只有一元四元组，无法比较两候选；本包新增成对8参 `compare(...)` + `compare(RouteCandidate,RouteCandidate)` 作为 CostModel 用，保留四参 `compare(tuple)` 对空哨兵做确定性比较（不用于排序）。`key(...)` 长度前缀串稳定但非字典升序编码；如需四参原意（如 rank/hash）请契约明确；本包未改 API。`TieBreak.key` 不含资源向量（仅单一 ResourceKey 参数）；候选比较只用 recipeId/index/stageId，null resource 为 `""`。
4. **DeterministicOrder.orderStages 主排序**：按 §5“阶段按 tie-break 键”实现为 `(recipeId.canonical(), stage.index, stage.stageId)` 排序；若总控原意是 `index` 先于 recipeId（保持执行序号顺序）需裁定；`orderStages` 结果不重编号 index、不重写 edges.from/to，只重排列表；P057/P064 装配须按此顺序消费或告知修改。`orderEdges` 严格 §5 元组；`canonicalMap` 拒绝负值。
5. **RouteRanker 策略/pin近似**：pins 无独立“不可满足”证明能力；本包只能以 `policy.pins` 目标 RecipeId 是否被至少一个**可行且允许且 `pinned=true`** 候选覆盖来报012；P057 必须正确设置候选 `pinned`（仅满足当前 pin 时 true），并负责真实 pin 不可满足→012/NO_SOLUTION，多资源 pin/同 recipe 多 pin 的语义由 P057/总控定义。非回收策略过滤排除所有 recycle=true（即使 pinned）；infeasible 候选只传播 statusCode 011/012，其他状态码不产诊断（P057/P063负责）。`RouteRanking` 不验证 policy（只接收已排结果），但强制 ordered feasible。
6. **PlanHashes 输入/预算冲突**：本包按 P061 §5 字面 `inputHash` **不含 policy/budget**，`policyHash` 覆盖 policy 所有字段+PlanBudget 六项。**P064 文档 §9 写 inputHash 覆盖 budget**，与本包不一致；若总控采用 P064，需契约修订/重新分配并对齐（本包不擅改）；`inputHash` 不含 catalog.diagnostics、requestId；catalog.recipes/stations 按列表顺序编码（Map/Set 排序，List 不排序；`confirmedStock` 按 canonical map 键排序）；如果期望 stations/recipes 无序集稳定需另裁定。`PlanPolicy` 前先由 API 构造器拒绝空/重复/末项非RECIPE_ID/非v1；P061 validator 对 null/反射异常等抛 IAE `RTS-PLAN-002`，但不能让 API 构造器改成带码异常（API 禁止修改）。TieBreakVersion `v1` 固定。
7. **哈希格式/编码实现**：使用私有反射 canonicalizer 只读 `RecordComponent` accessor（Java record API）覆盖嵌套 API records（PlanRequest 的 Observation/RecipeCatalog/Station/PortTopology/Recipe/MachineSpec等）；若 API 出现非 record 的非 JDK 实现对象则 fallback `toString()` 可能含对象身份，当前 PlanRequest 字段均为 record/接口实现 record（ResourceKey 特判 canonical）；未接受外部任意自定义值；domain prefix `r2plan-v1`+字段前缀/长度编码，**64 lowercase hex 无 `sha256:` 前缀**。P062 现有 `PlanAttempt.policyHash` 仍为本地实现（`"sha256:"+hex`、`rts.p062.policy.v1`编码），与本包 `PlanHashes.policyHash` 不相等；**NEED_SHARED_CHANGE(P062,P061)**：P062 需切到本包 PlanHashes（当前 P062 仅同进程自比较，自验绿不代表与P061一致），P064 文档亦提独立 canonicalizer，后续需统一。P062/P064 的006/018接线以总控为准。
8. **PlanHashes.diff 返回类型未在 §4 指定**：本包返回嵌套 `PlanHashes.Diff(boolean changed,List<String> differences)`（`isEmpty()/hasChanges()`），只比较 goal/stages/edges/baseResourcesUsed；不含 diagnostics/status/hashes/ids/time/nodes/shortages。P062/P064 需用 changed()/differences() 适配后再写006；`PlanHash` 仍包含 diagnostics/shortages（按稳定序），所以只改 diagnostics 时 planHash 变但 diff 不变（P062应据Diff判路线/数量变化，用planHash判整体一致性；需按P062终稿裁定）。
9. **无语言/资源**：§3 无 lang 路径，本包诊断 messageKey `rts.automation.plan.cost.diag.*` 未注册 en/zh；无新错误码/价格/成本枚举/API类型；P061 新增 `PlanHashes.Diff`/方法重载为包内自有，不进 api。整树测试最终绿含 P016 源规则（仅测试 import com.gtnhrts.rts.*；无 main/forge 依赖）。
10. **验证环境**：r2Check 首轮在9ae基线纯绿/r2Test 1失败根因是 ASCII 镜像根缺 `package.ps1`（P150 UpdateUrlSecurityTest依赖）；复制根脚本后重跑全绿（代码未改）。最终合并P102 a5171e76后重跑全绿（1033+686=1719/0）；构建时间1m44s为增量复用缓存，首次生产compile16s；与总控 fresh 镜像结果可能因基线新增不同，以最终总控复核为准。

## 给后继
- **P057**：可行候选用 `RouteRanker.rank(candidates, policy)`，按 ordered 第一最优；保留 diagnostics 中的011/012；不要把 `RouteRanking.diagnostics` 丢失，不根据 pin 宽松/重排。用 `DeterministicOrder.orderStages/orderEdges/canonicalMap` 装配阶段/边/map；按 `PlanHashes.inputHash/policyHash` 填 Plan；tie-break确定前先按 CostModel/candidate规范化。
- **P062/P064**：统一改用 `PlanHashes.policyHash/inputHash/planHash`；特别把 P062 `PlanAttempt.policyHash` 本地旧实现替换为 P061（旧 `"sha256:"` 前缀与本地编码不兼容）；确认 `inputHash` 是否应含 budget（P061与P064文档冲突待总控裁定）；用 `PlanHashes.diff(...).changed()/differences()` 判路线/数量变化记006，`planHash` 判整体；不得把 elapsedMillis/nodesVisited/id/previewOf计入哈希/排序。
- **P063/P064/P142/P147**：复用本包哈希/排序证据；实际机器/世界/基准/实机由后续验证，本包仅无头纯模型。
