# P056 · 回收/方向过滤与替代料规则

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P056 · 回收/方向过滤与替代料规则（回收/拆解/循环/成品保护/替代槽的输入级判定） |
| 模块 / 源集 | `automation`（批次归属）/ `rtsAutoCore`（纯 Java；零 MC/Forge/Gson/旧代码；测试 `rtsPureTest`） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W3 / W3-C / 56（与 P057 并行；写集不交） |
| 前置 / 后继 | P004、P050；后继 P057（求解/分配）、P060（概率/工具/燃料）、P064（计划服务）、P077（收藏/手选）、P110/P116（配方树/解释） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/direction/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/{RecycleDirectionTest,ProductProtectionTest,AlternativeSlotOrderTest}.java`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.direction.lang`；修改：无 |
| 完成后状态 | 对任意目标键给出确定性方向判定：正向/回收/拆解过滤、钉选、成品与预留工具保护、循环与自环标记、替代槽序与候选序；不分配库存、不求解、不读世界；**不使用旧 `StockKey`/旧 `Use`/旧 `RecipeSearch`** |
| 引用不重定义 | C04/P005 `Recipe/RecipeId/RecipeFlag/Ingredient/IngredientUse/OutputSpec/OutputRole/RecipeCatalog/PlanPolicy/Goal/PlanDiagnostic/PlanSeverity`；C02 `ResourceKey/ItemKey/FluidKey`；P050 归一后的配方/目录；不新增 API 类型、错误码、方向别名、成本项、字段或持久化格式 |

## 1. 四层边界
- **做什么**：在“输入级”判定一条配方能否作为某目标键的生产路线：回收/拆解类路线默认不可用（仅 `allowRecycle && 显式钉选`）、被动线/纯手工路线排除、pin 冲突/不可行、成品保护（目标与预留工具/催化剂/电路不被消费）、自环与 `goal` 被吃标记、概率目标开关；给出替代槽稳定排序与槽内候选排序（单元素固定槽最先、固定槽先于灵活槽），并复用 P050 归一后的 `RecipeCatalog`。
- **不做什么**：不分解目标、不回溯、不记库存/分配/预留、不算批数/量子/槽位（P057/P058）、不算概率最坏备料/工具耐久/燃料（P060）、不排序路线成本（P061）、不预算/取消/提交（P062）、不构造 `ShortageProof`/诊断树/错误码映射（P063/P057）、不读世界/容器/站点/注册表/UI/任务/未来产出、不写文件/网络/日志、不做服务端/团队。
- **以什么形式 / 做到什么程度**：`com.gtnhrts.rts.autocore.recipe.direction` 不可变 record/enum + 无状态纯函数（`DirectionFilter`/`ProductProtection`/`AlternativeSlotOrder`）；只读输入、`copyOf` 输出、线程安全、无静态可变/时钟/随机/IO；3 个纯测试类覆盖 §7 全部 12 条与 C04 §7 #9/#10/#13 的输入级判定；`rtsPureTest` 秒级；**无实机项**（纯判定，无运行面）。
- **冻结语义**：`RecipeFlag.RECYCLE/DISASSEMBLY` 为“回收类”；`PASSIVE_LINE` 永不作为可规划供给；`MANUAL_ONLY` 不进入自动求解路线；`RecipeConditions.requireFormedStructure/Maintenance` 属站点条件（P057），不在本包判；`allowRecycle`、`pins`、`allowChancedTarget`、`mode` 只读 `PlanPolicy`，不新增策略字段。

## 2. 上下文（只读）
- `C04 §2/§4/§5/§6/§7`（回收/方向、替代槽、pin、成品保护相关 #6/#9/#10/#13、`RTS-PLAN-002/011/012/013`）、`C04 §5`（P050/P056 接缝：只产出/过滤 `Recipe`，回收/循环规则不写旁路）、`C02 §2`（`ResourceKey.canonical()`/`ItemKey`/`FluidKey`）、`02 §7/§14`、`04 §3.2/§4`、`09` ADR-07/08、`03` / `index/packages.csv` P056 行；不读旧 `RecipeSearch`/`ProductionPlanner`/研究长文。
- 接缝：P050 已归一/校验的 `Recipe`、`anyOf` 去重排序、`RecipeCatalog`；P057 传 `DirectionContext`（goal、policy、当前可用量只读快照、预留工具键）并消费 `DirectionDecision`/槽序/候选序做分配与回溯；P060 结算概率/工具/燃料信用；P064 只装配 READY 计划；P063 把拒绝原因映射为 `ShortageCause`/证明步骤。
- 拒绝原因与 C04 因果（供 P057/P063 映射，不给码）：`PIN_DISABLED`/`PIN_INFEASIBLE`→`DISABLED_BY_PIN`(012)；`RECYCLE_DISABLED`/`RECYCLE_NOT_PINNED`→`ONLY_RECYCLE`(011)；`TARGET_PROTECTED`/`SELF_LOOP`→`CYCLE`(011)；`CHANCED_TARGET_DISALLOWED`→`NO_RECIPE`+`013`；`PASSIVE_LINE`/`MANUAL_ONLY` 且无其它可行路线→`UNSUPPORTED`(002)；`RESERVED_TOOL_PROTECTED` 仅排除路线（工具真缺归 `MISSING_TOOL` 008）。
- 语言片段只含 `rts.automation.recipe.direction.diag.*`；键双语言同键、UTF-8 无 BOM。

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/direction/
  package-info.java DirectionKind.java RouteRejectionReason.java RouteOption.java RouteRejection.java
  DirectionContext.java DirectionDecision.java DirectionFilter.java ProductProtection.java
  SlotView.java AlternativeSlotOrder.java DirectionDiagnostics.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/
  RecycleDirectionTest.java ProductProtectionTest.java AlternativeSlotOrderTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.recipe.direction.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.recipe.direction.lang
```
- 禁止：改 `rtsApi`/C04/C02/C05/P005/P050/P057/P060/P064/构建/CI/旧代码/其它 `rtslang`；不触碰 `ShortageProofTest`/`AlternativeAllocationTest`/`PlanDeterminismTest`/`BatchQuantumTest`/`SharedPortPlanningTest`（归 P057/P058/P061/P063）；不新增 `StockKey`、`DirectionPolicy`、`RecycleManager` 或第二套 `Use`/`Output`。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.autocore.recipe.direction`）
引用不重定义：`api.recipe.{Recipe,RecipeId,RecipeFlag,Ingredient,IngredientUse,OutputSpec,OutputRole,RecipeCatalog}`、`api.plan.{Goal,PlanPolicy,PlanDiagnostic,PlanSeverity}`、`api.resource.{ItemKey,FluidKey,ResourceKey}`。
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `DirectionKind` | `FORWARD`、`RECYCLE` | `RECYCLE` 表示 `flags ∩ {RECYCLE,DISASSEMBLY} ≠ ∅`；不新增 “DISASSEMBLY” 第二方向 |
| `DirectionContext` | `(ResourceKey targetKey, Goal goal, PlanPolicy policy, Map<ResourceKey,Integer> available, Set<ResourceKey> reservedToolKeys)` | `available` 只读快照（stock+已确认必得产出，用于替代槽排序/候选序，不扣减）；`reservedToolKeys` 为 P057/P060 预留的 TOOL/CATALYST/CIRCUIT 键；全不可变 |
| `RouteOption` | `(Recipe recipe, DirectionKind kind, boolean pinned, boolean probabilistic)` | 允许的路线；`pinned`=命中 `pins[targetKey]`；`probabilistic`=目标键仅概率输出（`chanceBp<10000`） |
| `RouteRejectionReason` | `INVALID_RECIPE`、`NOT_PRODUCER`、`CHANCED_TARGET_DISALLOWED`、`PIN_DISABLED`、`PIN_INFEASIBLE`、`RECYCLE_DISABLED`、`RECYCLE_NOT_PINNED`、`PASSIVE_LINE`、`MANUAL_ONLY`、`TARGET_PROTECTED`、`SELF_LOOP`、`RESERVED_TOOL_PROTECTED` | 纯判定原因；不含错误码；稳定枚举序供排序/证明 |
| `RouteRejection` / `DirectionDecision` | 拒绝 `(RecipeId,RouteRejectionReason)`；决策 `(targetKey, List<RouteOption> eligible, List<RouteRejection> rejected, List<PlanDiagnostic> diagnostics)` | `eligible`/`rejected` 按 `recipeId.canonical()` 排序、去重；`recipeId` 不得为 null；决策不可变 |
| `DirectionFilter` | `static DirectionDecision evaluate(RecipeCatalog catalog, DirectionContext context)` | 无状态纯函数；只读 `catalog.byOutput(targetKey)` 与 `pins`；不改入参/不复制配方字段；`catalog == null`/非法入参→`IllegalArgumentException`；单条非法配方→拒绝 `INVALID_RECIPE`（`RTS-PLAN-002` 诊断），不抛、不静默丢 |
| `ProductProtection` | `protectedKeys(Goal, PlanPolicy, Set<ResourceKey> reservedToolKeys)`；`isConsumed(Recipe, Set<ResourceKey> keys)`；`consumesGoal(Recipe, Goal)` | 保护集=`{goal.key} ∪ reservedToolKeys`；`CONSUME` 槽中任一替代键 ∈ 保护集即视为消耗；TOOL/CATALYST/CIRCUIT 的 `use` 不算消耗 |
| `SlotView` / `AlternativeSlotOrder` | 槽 `(ingredientIndex, List<ResourceKey> candidates, int alternativeCount, int availableTotal)`；`slots(Recipe, Map<ResourceKey,Integer> available)`；`candidates(SlotView, Map<ResourceKey,Integer> available)` | 仅排序/展开 `anyOf`（物品+流体同槽，各自 canonical 排序去重、不跨 kind 合并）；不改 `Recipe.inputs` 原序 |
| `DirectionDiagnostics` | 码 `RTS-PLAN-002`；消息键 `rts.automation.recipe.direction.diag.<reason>`；`diagnostic(...)` | 只复用 C04 码；`stageIndex=-1`、`nodeKey=recipeId.canonical()`、`args` 仅 String/Integer/Boolean 且不可变；不新增码/别名 |

## 5. 实现规格
- **输入与归一边界**：`catalog`/`context` 非空；`targetKey`/`goal.key` 非空且相等（不等→`IllegalArgumentException`）；`available` 缺键按 0 仅在调用方确认快照完整时成立（未知由 P057 报 `001`/`UNSUPPORTED`，本包不猜）；`policy` 的 `pins` 只取 `targetKey` 一项判定，其余键不参与；`mode` 不改变方向规则（`MANUAL_TREE` 仍先过 pin/回收/成品保护，实际选择由 P057/P064 处理）。
- **候选来源**：只用 `catalog.byOutput(targetKey)`（按输出索引）与 `recipe.outputs()` 判定，不猜显示名/旧注册表/旧配方；`RecipeCatalog` 携带的 `diagnostics` 不在此复制（P057 原样透传）。
- **目标输出判定**：`targetKey` 必须是该配方的输出键（`OutputSpec` 物品/流体按 C02 投影到 `ResourceKey`，物品件与流体 mB 不互换）；`PRIMARY`/`EXTRA` 均可作输出键；至少一个输出为 `chanceBp==10000` 才可作必得路线；仅概率输出时 `allowChancedTarget=true` 才可列为 `probabilistic` 候选；`false` 拒绝 `CHANCED_TARGET_DISALLOWED`（不把概率当必得）。
- **pin（最高优先）**：`pins.containsKey(targetKey)` 时只有 `pins[targetKey]` 对应配方可为候选；其它配方（含同键它配方）一律 `PIN_DISABLED`；被钉选配方不在 `byOutput`/不产出目标/仅概率而 `allowChancedTarget=false`/被回收或保护规则拒绝→`PIN_INFEASIBLE`（不悄悄放宽 pin、不回退默认路线）。
- **回收/拆解**：回收类路线仅当 `policy.allowRecycle()==true` 且 `policy.pins().get(targetKey)==recipe.id()` 时允许（返回 `RouteOption(kind=RECYCLE,pinned=true)`）；`allowRecycle=false` 且被钉选→`PIN_INFEASIBLE`；`allowRecycle=false` 未钉选→`RECYCLE_DISABLED`；`allowRecycle=true` 未钉选→`RECYCLE_NOT_PINNED`；不生成回收购物单、不自动选回收。
- **被动/手工**：`PASSIVE_LINE` 路线永不进入 `eligible`（被动线不预测、不供给；P069 绑定归执行/产线）；`MANUAL_ONLY` 路线不进入自动路线；二者若与其它路线并存仅记入 `rejected` 供证明；若仅有此类路线，P057 判 `UNSUPPORTED`（`002`），不报缺料。
- **成品/工具保护**：`SELF_LOOP`：配方任一 `CONSUME` 替代含 `targetKey` 且输出含 `targetKey`（如消耗自身产物）→ 拒绝；`TARGET_PROTECTED`：正向路线 `CONSUME` 任一保护键中的 `goal.key` → 拒绝；回收类路线被显式钉选且 `allowRecycle=true` 时允许消费 `goal.key` 与钉选成品（C04“显式选择且规则允许”），仍不得消费 `reservedToolKeys`；任何路线（正向或回收）的 `CONSUME` 槽含 `reservedToolKeys` 任一键 → `RESERVED_TOOL_PROTECTED`（C04 #6：不得用回收吃掉预留工具）；`TOOL/CATALYST/CIRCUIT` 槽不算消耗、不受此限。
- **替代槽规则**：`candidates` 对同槽 `anyOfItems ∪ anyOfFluids` 按 `canonical()` 升序去重（物品/流体各自比较、同名不合并），`available` 降序优先、再 `canonical()` 升序（等库存稳定）；`slots` 顺序=`(alternativeCount 升序, availableTotal 升序（受限/缺库存槽优先）, 候选规范签名升序, ingredientIndex 升序)`；单元素固定槽永远先于多元素槽；不得把固定槽唯一变体让给更灵活槽（CORE/CASE 场景由 P057 按此序占用）。
- **错误/线程/确定性**：数据非法（空 outputs、null 键、非 CONSUME `count<=0` 等）→ 拒绝该配方 + `RTS-PLAN-002` WARN 诊断（不抛、不进入 eligible）；编程错误（null catalog/context/policy/available）→ `IllegalArgumentException`；`@AnyThread`、无状态、无缓存；所有列表/Map 稳定排序；无随机/时钟/IO/日志/静态可变；同输入必同 `DirectionDecision`（eligible/rejected/diagnostics 顺序逐项相等）。

## 6. 算法预置（方向过滤 / 成品保护 / 替代槽序）
1. **方向分类**：`RECYCLE` 当且仅当 `flags` 含 `RECYCLE`/`DISASSEMBLY`；`PASSIVE_LINE`、`MANUAL_ONLY` 独立标记；其余为 `FORWARD`。
2. **单配方判定顺序（首个命中即拒绝，稳定）**：① 非法形状→`INVALID_RECIPE`(002)；② 不含 target 输出→`NOT_PRODUCER`；③ 仅概率输出且 `!allowChancedTarget`→`CHANCED_TARGET_DISALLOWED`；④ `PASSIVE_LINE`→`PASSIVE_LINE`；⑤ `MANUAL_ONLY`→`MANUAL_ONLY`；⑥ `pins[targetKey]` 存在且 ≠ 本配方→`PIN_DISABLED`；⑦ 回收类：被钉选且 `!allowRecycle`→`PIN_INFEASIBLE`，未钉选且 `!allowRecycle`→`RECYCLE_DISABLED`，未钉选且 `allowRecycle`→`RECYCLE_NOT_PINNED`；⑧ `CONSUME` 含 `reservedToolKeys`→`RESERVED_TOOL_PROTECTED`；⑨ 回收类被钉选且 `allowRecycle`→放行（覆盖成品保护）；⑩ 正向且 `CONSUME` 含 `goal.key`→`TARGET_PROTECTED`；⑪ 含 target 自消耗→`SELF_LOOP`；⑫ 放行→`RouteOption`。
3. **CORE/CASE 示例**：目标配方槽 `CASE`（替代 1，固定铜）+ `CORE`（替代 2，铜/锡），库存铜 1、锡 1；`slots` 先 CASE 后 CORE；CASE 占铜，CORE 候选序按可用量（铜 0→锡 1）取锡；若另一输入 WIRE 缺，拒绝/缺口落在 WIRE，不得报缺铜。
4. **成品/工具保护判定**：保护集=`{goal.key} ∪ reservedToolKeys`；`CONSUME` 槽任一替代 ∈ 保护集才算命中；`TOOL/CATALYST/CIRCUIT` 不计消耗；回收类被显式钉选且 `allowRecycle` 时对 `goal.key`/成品放行，但 `reservedToolKeys` 永不赦免；`SELF_LOOP` 独立于保护（任何方向先查自消耗）。
5. **槽序与候选序**：`availableTotal = Σ_{k∈candidates} max(0, available[k])`；`slots` 排序键 `(altCount↑, availableTotal↑, join(canonical("|")), ingredientIndex↑)`；`candidates` 排序键 `(available[k]↓, canonical(k)↑)`；`anyOf` 先 canonical 去重；物品/流体不同 kind 不合并、不相加 mB 与件。
6. **确定性/拒绝半对象**：`eligible`/`rejected` 按 `(recipeId.canonical(), reason ordinal)` 排序；诊断按 `(code, nodeKey, messageKey, args 规范串)` 排序；不返回半判定、不吞异常；非法配方只影响自身；同输入两次 `evaluate` 逐字段相等。

## 7. 边界条件表（12 条；每条至少 1 个纯测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 普通正向配方（非回收/非被动/非手工），目标为必得输出 | `eligible` 含 `FORWARD` 路线、`pinned=false`、`probabilistic=false`；不被 pin/回收/保护误拒 | `RecycleDirectionTest` |
| 2 | 回收/拆解配方，默认 `allowRecycle=false` 且未钉选 | 拒绝 `RECYCLE_DISABLED`；不进入 `eligible`；不生成回收购物单 | `RecycleDirectionTest` |
| 3 | `allowRecycle=true` 但未钉选；或 `allowRecycle=false` 但显式钉选回收 | 前者 `RECYCLE_NOT_PINNED`；后者 `PIN_INFEASIBLE`；仅 `allowRecycle && pin==该配方` 放行 `RECYCLE` | `RecycleDirectionTest` |
| 4 | 目标键被钉选到另一配方 / 钉选配方不产出目标 | 其它配方 `PIN_DISABLED`；钉选不可行 `PIN_INFEASIBLE`；不悄悄放宽 pin | `RecycleDirectionTest` |
| 5 | 仅有回收/拆解路线可达，或仅有自环/循环路线 | 仅回收→`ONLY_RECYCLE` 证据；自环/循环→`SELF_LOOP`/`CYCLE` 证据；不伪造正向路线 | `RecycleDirectionTest` |
| 6 | 目标仅概率输出（`chanceBp<10000`） | `allowChancedTarget=true`→`probabilistic=true` 候选（不急报缺料）；`false`→`CHANCED_TARGET_DISALLOWED`，不按必得 | `RecycleDirectionTest` |
| 7 | `PASSIVE_LINE`/`MANUAL_ONLY` 路线 | 不进入 `eligible`；`rejected` 记录 `PASSIVE_LINE`/`MANUAL_ONLY`；不生成被动产量承诺 | `RecycleDirectionTest` |
| 8 | 正向配方消耗 `goal.key`；回收配方被钉选且 `allowRecycle=true` 消耗 `goal.key` | 正向→`TARGET_PROTECTED`（循环类）；回收被钉选且允许→放行（显式选择）；未钉选→`RECYCLE_*`；不自动拆成品 | `ProductProtectionTest` |
| 9 | 配方 `CONSUME` 槽含预留的 TOOL/CATALYST/CIRCUIT 键 | `RESERVED_TOOL_PROTECTED`，即使 `allowRecycle`+pin 也拒绝；工具缺失另由 P057/P060 判 `008`；`TOOL` 槽本身不算消耗 | `ProductProtectionTest` |
| 10 | 配方同时消耗自身输出（自环） | `SELF_LOOP`；与 `goal` 保护叠加时按 §6.2 顺序只记首个原因；不无限递归 | `ProductProtectionTest` |
| 11 | CORE 铜/锡 + CASE 固定铜；库存铜 1 锡 1；另缺 WIRE；同槽跨物品/流体替代 | `slots` 先 CASE 后 CORE；CORE 候选序锡优先；缺 WIRE 由 P057/P063 报 `007`、不误报铜；`anyOf` 物品/流体不合并、不跨单位求和 | `AlternativeSlotOrderTest` |
| 12 | 非法配方/空 `anyOf`/null 参数/重复求值/乱序输入 | 非法配方拒绝+`RTS-PLAN-002`，不拖垮其它；null 入参 `IllegalArgumentException`；两次求值逐字段相等；乱序 `anyOf`/Map 迭代序不影响结果；无 `StockKey`/旧 `Use`/MC/IO import | `AlternativeSlotOrderTest`、`RecycleDirectionTest` |

## 8. 施工步骤
1. 读 C04 §2/§4/§5/§6/§7、C02 §2、P050 归一/目录规则与 P005 类型；确认 `PlanPolicy/Goal/RecipeCatalog` 字段与 `byOutput` 可用；不符按 `04 §5.4` 停报 `BLOCKED`，不改契约。
2. 写 `DirectionKind`/`RouteRejectionReason`/`RouteOption`/`RouteRejection`/`DirectionContext`/`DirectionDecision`/`DirectionDiagnostics`，再写 `ProductProtection`/`AlternativeSlotOrder` 与 `DirectionFilter.evaluate`（严格按 §6 顺序）。
3. 写 `RecycleDirectionTest`（方向/pin/回收/被动手工/概率）、`ProductProtectionTest`（成品/工具/自环）、`AlternativeSlotOrderTest`（槽序/候选序/CORE-CASE/跨 kind/确定性）；覆盖 §7 全 12 条。
4. 写 `automation.recipe.direction.lang` 双语言键；接入自查（P057 传 `reservedToolKeys`、用 `slots/candidates` 分配、把 `RouteRejectionReason` 交 P063 映射）；跑 §9 与 `r2Check`；不改写集外文件。

## 9. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.RecycleDirectionTest" --tests "com.gtnhrts.rts.test.autocore.plan.ProductProtectionTest" --tests "com.gtnhrts.rts.test.autocore.plan.AlternativeSlotOrderTest" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；3 个纯测试类全绿、0 failed；`autocore.recipe.direction` 零 `net.minecraft.*`/`cpw.mods.*`/`net.minecraftforge.*`/Gson/旧 `com.gtnhrts.*` import、零 IO/线程/静态可变；语言键双语言配对。**实机：未做**（纯输入级判定，无运行面；真实回收/拆解配方过滤由 P050–P053 读取与 P147 实机场景间接验证）。

## 10. GitHub 交付
- 分支 `pkg/P056-recipe-direction`（从含 P004/P050 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-recipe): filter recycle, direction and finished-product protection`、`test(r2-recipe): cover pin, recycle, protection and alternative slot order`；不 force push、不自行合并。
- PR 标题 `[P056] 回收/方向过滤与替代料规则`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；正文按 `04 §5.2`：判定顺序表、pin/回收/成品/工具保护、槽序与候选序及 CORE/CASE 示例、拒绝原因→C04 因果映射、C04 #6/#9/#10/#13 覆盖、测试输出、未实机、与 P050/P057/P060/P063 接缝。

## 11. 红线与回执
- 红线：只写 §3；不改 C04/C02/P005/P050/P057/P060/P064/`api.*`/旧源码/构建/CI；不新增 API/错误码/方向别名/策略字段/成本项/`StockKey`/旧 `Use`；不分配库存/不求解/不算批数/量子/概率/耐久/燃料/不算成本；不读世界/容器/UI/任务/未来产出/NBT/文件；不随机/无时钟/HashMap 迭代序/静态可变/线程/IO；不写团队/服务端；不把概率目标当必得、不自动拆成品/吃预留工具。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；未实机；偏离（无/列表）；未解决（P057 传入的 `available`/`reservedToolKeys` 时点、P063 对拒绝原因的因果归并、P061 成本排序与槽序的先后——槽序先于成本，成本只在同候选集内排序）；给后继：`DirectionFilter.evaluate`、`ProductProtection.protectedKeys/isConsumed`、`AlternativeSlotOrder.slots/candidates`、`RouteRejectionReason` 枚举与 §2 映射表。
