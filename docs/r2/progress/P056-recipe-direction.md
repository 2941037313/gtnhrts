# P056 · 回收/方向过滤与替代料规则 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `361c0cb`**（最终clean分支 `pkg/P056-recipe-direction @ 45ec18d`，基最新750a170，提交 `76cbcc0`/`279686a`/`45ec18d`；2026-12-25 10:58 总控复核合入；独立ASCII镜像在含P106/P052/P033/P131/P051/P016 ArchUnit最新主线实际 `compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 2m52s，**765 PASSED/0 FAILED** = 纯测试639（既有622 + P05617：RecycleDirection7/ProductProtection5/AlternativeSlotOrder5；152纯套件bad0，P016 ArchUnit/语言/源码守卫全绿）+ r2Test126；与年糕17/17、其基线639+126=765一致无回归。diff19路径=autocore.recipe.direction12生产+3纯测/en-zh automation.recipe.direction.lang各1键+docs2，未改他包/构建/API。**总控裁决采纳其§6.2字面优先序**：①正向消耗 target/goal→只记 TARGET_PROTECTED（即使同时自消耗不记 SELF_LOOP）；②pin回收+allowRecycle消耗 goal/target→允许 RECYCLE（§6.4/#8/#10冲突以更具体pin回收放行为准）；③SELF_LOOP用于消耗自身非目标副产物（forward或pin回收）；pin回收被拒转PIN_INFEASIBLE；叠加只记首个原因。pin细化接受：非pin非法候选先INVALID_RECIPE+诊断再PIN_DISABLED；被pin非法→INVALID_RECIPE；pin命中reservedToolKeys保RESERVED_TOOL_PROTECTED；其余pin失败PIN_INFEASIBLE。只有invalid_recipe发双语键诊断，其他拒绝走RouteRejectionReason枚举供P063映射；available原值不预留，CASE占用后更新余量由P057传candidates；WIRE缺槽total0，缺料007归P057/P063；helper负值钳0/DirectionContext拒负。未接P057/P060/P061/P063/P064，纯输入判定无实机面/无独立reviewer仅总控复核/未打包/未改版本。
- 分支 / worktree：`pkg/P056-recipe-direction` @ `.agents/worktrees/P056-recipe-direction`
- 基线：从 `rewrite-v2@95d5589` 新建，最终 rebase 最新 `rewrite-v2@750a170`（含 P050/P051/P052/P106 等已合入包）
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增）

- `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/direction/` **12 生产文件**：
  `package-info, DirectionKind, RouteRejectionReason, RouteOption, RouteRejection, DirectionContext, DirectionDecision, DirectionFilter, ProductProtection, SlotView, AlternativeSlotOrder, DirectionDiagnostics`。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/` **3 测试类 / 17 @Test**：
  `RecycleDirectionTest` **7**、`ProductProtectionTest` **5**、`AlternativeSlotOrderTest` **5**。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.direction.lang`：各 **1 键**（`rts.automation.recipe.direction.diag.invalid_recipe`，同键、UTF-8 无 BOM）。
- 新增本交接 + README 证据。未改 API/P005/P050/P051/P052/P057/P060/P064/构建/CI/旧源码/旧测试/其它语言/VERSION。

## 实现摘要

- **枚举/值对象**：
  - `DirectionKind={FORWARD,RECYCLE}`（无独立 DISASSEMBLY 方向）。
  - `RouteRejectionReason` 12 项按契约稳定序：`INVALID_RECIPE, NOT_PRODUCER, CHANCED_TARGET_DISALLOWED, PIN_DISABLED, PIN_INFEASIBLE, RECYCLE_DISABLED, RECYCLE_NOT_PINNED, PASSIVE_LINE, MANUAL_ONLY, TARGET_PROTECTED, SELF_LOOP, RESERVED_TOOL_PROTECTED`。
  - `RouteOption(recipe,kind,pinned,probabilistic)` / `RouteRejection(recipeId,reason)`：非空校验 IAE、不可变。
  - `DirectionDecision(targetKey,eligible,rejected,diagnostics)`：构造即复制并规范排序：eligible 按 `recipeId.canonical`（tie kind/pinned/probabilistic）、rejected 按 `(recipeId.canonical, reason ordinal)`、diagnostics 按 `(code,nodeKey,messageKey,args 规范串)`；所有 list 不可变；null/元素 null→IAE。
- **DirectionContext**：`(targetKey,goal,policy,available,reservedToolKeys)` 全不可变副本；targetKey 非空且 canonical 非空、必须 equals `goal.key()` 否则 IAE；policy/available/reserved 非空，available 值必须 >=0、键/值非空，reserved 元素非空，canonical 非空。
- **DirectionDiagnostics**：仅复用 `RTS-PLAN-002`；键前缀 `rts.automation.recipe.direction.diag.`；`diagnostic(reason,RecipeId|nodeKey,args)` 及带 code 校验重载；severity=WARN、stageIndex=-1、nodeKey=recipeId.canonical；args 仅允许 String/Integer/Boolean 并返回不可变 Map；`argsCanonical` 稳定编码；不支持码/非法参数→IAE。当前唯一诊断 reason=`invalid_recipe`（args `{recipeId}`），语言双语1键。
- **DirectionFilter.evaluate(catalog,context)**：纯无状态、无缓存/静态可变。
  - null catalog/context→IAE。候选只取 `catalog.byOutput(targetKey)`（按 RecipeId 首次出现去重）；不复制 `catalog.diagnostics()`。`pins` 只读 `policy.pins().get(targetKey)` 一项；`mode` 不改变方向语义。
  - **pin 最高优先分支**：存在 pin 时，候选里非 pin 的有效配方→`PIN_DISABLED`；非 pin 的非法配方仍先按①记 `INVALID_RECIPE`+诊断（见 caveat）。用 `catalog.byId(pin)` 取钉选配方：不存在→`PIN_INFEASIBLE`；非法形状→`INVALID_RECIPE`+诊断（不记 PIN_INFEASIBLE，见 caveat）；有效但任何规则拒绝（非产出目标/仅概率且不允许/被动/手工/回收未允许/成品或工具保护/自环等）→`PIN_INFEASIBLE`，**唯一例外**预留工具命中保留 `RESERVED_TOOL_PROTECTED`（§7 #9）；从不悄悄放宽 pin/回退默认路线。
  - **无 pin 分支**：每个有效候选按 §6.2 顺序：产出目标（至少一个匹配目标输出；物品/流体键精确 equals，PRIMARY/EXTRA均可）→保证性（目标输出至少一个 `chanceBp==10000` 才 guaranteed，否则仅概率：`allowChancedTarget=false`→`CHANCED_TARGET_DISALLOWED`，true→`RouteOption.probabilistic=true`）→`PASSIVE_LINE`→`MANUAL_ONLY`→回收规则（`RECYCLE`/`DISASSEMBLY` flags 任一即回收类；未 pin且!allowRecycle→`RECYCLE_DISABLED`；未 pin且allowRecycle→`RECYCLE_NOT_PINNED`）→预留保护（任何方向 CONSUME 替代命中 reservedToolKeys→`RESERVED_TOOL_PROTECTED`）→pin回收+allowRecycle 放行→正向消耗 goal→`TARGET_PROTECTED`→自环→`SELF_LOOP`→`RouteOption`。
  - `RouteOption`：正向 `kind=FORWARD,pinned=(该配方被pin),probabilistic=目标仅概率`；回收 `kind=RECYCLE,pinned=true,probabilistic同规则`；无 pin 的回收永不放行。
  - **非法配方**：`isValidRecipe` 防御校验 id/sourceId/kind/machineGroup/conditions/flags/duration；inputs/outputs 非空且无 null；OutputSpec 恰一物品/流体、count>0、chance0..10000、role非null、PRIMARY<=1、键 canonical 非空；Ingredient use非null、anyOf 非空、键非空、count/tool/batch>=0、CONSUME count>0&tool=0、CIRCUIT count=0&tool=0&chance=0、非CONSUME chance=0、batch>0整除；conditions minTier/heat>=0/requiredCircuit>=-1/列表非null；flags元素非null。非法→拒绝 `INVALID_RECIPE` + WARN `invalid_recipe` 诊断（每个 invalid recipeId 一条），隔离不影响其它配方。公共 `Recipe`/`Ingredient`/`OutputSpec` 构造器已前置拒绝许多形状，故只能经公开 API 构造的空 inputs/outputs 等防御分支可测（同 P050 caveat）。
- **ProductProtection**：`protectedKeys(goal,policy,reservedToolKeys)` 返回 `{goal.key} ∪ reservedToolKeys`（按 canonical 排序的不可变 LinkedHashSet，重复合并且 goal 在集合中）；`isConsumed(recipe,keys)` 只看 `CONSUME` 槽的 anyOfItems/anyOfFluids 是否命中保护键，TOOL/CATALYST/CIRCUIT 不算消耗；`consumesGoal(recipe,goal)` 等价于 `isConsumed(recipe,{goal.key})`；null/非法键 IAE；`protectedKeys` 的 policy 仅做非空校验（不新增策略字段）。
- **SlotView / AlternativeSlotOrder**：
  - `SlotView(ingredientIndex,candidates,alternativeCount,availableTotal)`：index>=0、candidates 非空无null并复制、`alternativeCount==candidates.size`、availableTotal>=0。
  - `slots(recipe,available)`：按原 inputs 下标遍历，每槽 `anyOfItems ∪ anyOfFluids` 各 kind 内按 canonical 去重（key 为 kind+canonical，不跨 item/fluid 合并；统一 canonical 排序），`availableTotal=Σ max(0,available[k])`（missing=0，long中间量防溢出）；槽排序键 `(alternativeCount↑, availableTotal↑, candidates canonical join("|")↑, ingredientIndex↑)`；不改 Recipe/available；返回不可变 SlotView 列表。
  - `candidates(slot,available)`：按 `(available[k]↓, canonical↑, kind名↑)` 稳定排序并返回不可变新列表；不修改 SlotView；不删除零/负库存候选。
- **线程/确定性**：全部纯函数，无静态可变/缓存/时钟/随机/IO/线程；所有结果排序稳定；输入 map/list 顺序不改变结果。

## 验证证据

- 环境：TEMP ASCII 镜像 `%TEMP%\gtnhrts-p056-ascii`，JAVA_HOME jdk-25.0.1，GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-ascii`。
- 定向：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.RecycleDirectionTest" --tests "com.gtnhrts.rts.test.autocore.plan.ProductProtectionTest" --tests "com.gtnhrts.rts.test.autocore.plan.AlternativeSlotOrderTest" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 43s**（最后一次加入空 outputs pin 用例后）；**17/17 PASSED**（Recycle7/Product5/Alternative5；0 failed/error/skipped）。
- 最终 rebase `750a170` 后整树 `.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 52s**（最终测试树复跑；此前同一代码树 2m9s 亦通过）；纯测试 **639/639 PASSED**（**152** 纯 XML 套件 bad0；= 既有 622 + P056 17）；`r2Test` **126/126 PASSED**（35 类，未新增 r2Test）；总 **765/765 PASSED**。
- 语言 en/zh 各1键、diff0；生产12文件、测试3类；`autocore.recipe.direction` import 仅 `api.*` + JDK，无 MC/Forge/Gson/旧 `com.gtnhrts.*`/StockKey/ClickOp/IO/线程/墙钟；无静态可变。

## Caveat / 契约歧义与解释

1. **SELF_LOOP / TARGET_PROTECTED / 回收优先级（P056 文档内部冲突，已选 §6.2 字面顺序）**：
   - 文档 §6.2 单配方顺序把 `TARGET_PROTECTED` 放⑩、`SELF_LOOP` 放⑪，且回收被 pin 且 allowRecycle 在⑨先放行；同时 §6.4 写“SELF_LOOP 独立于保护（任何方向先查自消耗）”，§7 #8 要求正向消耗 goal→TARGET_PROTECTED、钉选允许回收消耗 goal→放行，§7 #10 又要求自消耗→SELF_LOOP。由于 `targetKey==goal.key`（§5 强制），正向配方消耗 target 必同时命中 goal 保护；钉选回收消耗 target 又是 §7 #8 明确放行，故按字面无法同时让“正向消耗 goal”得到 TARGET_PROTECTED 且“消耗 target 自环”得到 SELF_LOOP。
   - 本实现遵循 §6.2 顺序：① 正向配方 CONSUME 含 target/goal → **TARGET_PROTECTED**（即使它同时自消耗 target，也只记该首个原因；不记 SELF_LOOP）；② pin 回收 + allowRecycle 消费 goal/target → **允许 RECYCLE**（但 CONSUME 含 reservedToolKeys 先被 RESERVED_TOOL_PROTECTED 拒绝，且不得消费自身非目标副产物）；③ **SELF_LOOP 可达**：任何路由（正向或钉选回收）CONSUME 了其自身产出的**非目标输出**（如配方同时产出 target 与 byproduct，又消耗 byproduct）→ `SELF_LOOP`（回收被pin时按 pin 规则转 PIN_INFEASIBLE，见下）；④ `SELF_LOOP` 与 goal 保护叠加的正向配方只记录首个 `TARGET_PROTECTED`。测试 `ProductProtectionTest.boundary10...` 覆盖该解释。若总控要求不同优先级（如自消耗 target 先报 SELF_LOOP 并覆盖 TARGET_PROTECTED），需裁决后调整本包及测试，不改外部契约。
2. **pin 路径原因细化**：非 pin 候选先查非法形状→`INVALID_RECIPE`+诊断再 `PIN_DISABLED`（§6.2 ①先于⑥）；被 pin 配方不存在/不产出/仅概率不允许/被动/手工等→`PIN_INFEASIBLE`；被 pin 配方自身结构非法→`INVALID_RECIPE`+诊断（不额外记 PIN_INFEASIBLE）；pin 回收/正向被保护规则拒→`PIN_INFEASIBLE`，**但 reservedToolKeys 命中保留 `RESERVED_TOOL_PROTECTED`**（§7 #9 明确“即使 allowRecycle+pin 也拒绝”且该行要求 `RESERVED_TOOL_PROTECTED`；与 §5 “被保护规则拒→PIN_INFEASIBLE”字面有张力，选择保留具体工具保护原因）。所有拒绝无 eligible 回退。
3. **SELF_LOOP 定义扩展**：契约 §5 以 `targetKey` 定义自消耗，本实现将“自身任一输出（target 或非 target 输出）被自己的 CONSUME 槽消耗”纳入 `SELF_LOOP` 检查（目标消耗在正向已被 TARGET_PROTECTED 提前截获；回收 pin 的目标消耗显式放行）。这是为满足 §7 #10 可达并避免非目标副产物循环，属于比字面 target-only 更宽的防御判定，后继 P057 可据此跳过循环。
4. **无效配方可构造范围**：`Recipe`/`Ingredient`/`OutputSpec`/`RecipeConditions` 公共构造器已前置校验许多非法形状，公开 API 只能构造 `inputs` 空/`outputs` 空等结构；`DirectionFilter` 防御校验覆盖更多不可由 API 到达的 null/形状分支（代码保留，实测到达空 inputs 的普通候选与空 outputs 的 pin-byId 候选两类非法）。`DirectionDiagnostics` 当前仅发出 `invalid_recipe` 单一 reason（语言1键成对）；其它拒绝原因通过 `RouteRejectionReason` 枚举返回、不生成诊断键，由 P063 按 §2 因果表映射。
5. **替代槽/分配边界**：`AlternativeSlotOrder.slots/candidates` 不分配库存、不扣减可用量、不预算；`slots.availableTotal` 基于传入 `available` 原值求和，不预留其它槽。§6.3 “CASE 占铜后 CORE 候选锡优先”需 P057 先按槽序占用 CASE，再把更新后的可用量（铜0锡1）传给 `candidates(coreSlot, afterCase)`；直接以初始等量 copper=1,tin=1 调 `candidates` 时并列走 canonical 顺序。`WIRE` 缺料槽仍保留 SlotView（total0、候选仍列出），是否判缺料/`007` 由 P057/P063，不在本包。`available` 直接 helper 对负值按 max(0) 处理（DirectionContext 已拒绝负值）。
6. **未接后继**：不分解/不回溯/不分配/不扣库存/不算量子/耐久/燃料/概率最坏备料/成本；P057 `activeKeys` 循环、`available/reservedToolKeys` 传入时点、P063 因果归并、P061 成本排序（槽序先于成本）、P060 信用均未接。`available` 缺键按0由调用方保证快照完整（P057 对未知键报001/UNSUPPORTED）。
7. 无实机面（纯输入判定，无运行面）；未打包/未递增版本；无独立 reviewer。

## 回执

```text
P056 recipe-direction 回执（年糕）
- 结论：DONE_WITH_CAVEAT（纯输入级判定完成，无实机面）
- 写集：autocore.recipe.direction 12生产 + 3测试类17 @Test + 双语各1键 + 交接/README；严格§3
- 提交：feat 76cbcc0 + test 279686a（rebase 后；docs 51cd996）；最终基线750a170
- 验证：定向 rtsPureTest 17/17 PASSED（BUILD SUCCESSFUL 43s）；整树 r2Check BUILD SUCCESSFUL 52s；纯639/639（152类）+r2Test126/126（35类）=总765/765；语言diff0；静态红线0命中
- 实机：未做（纯判定无运行面）；未打包/未递增版本；无独立reviewer
- Caveat/解释：SELF_LOOP与TARGET_PROTECTED/回收规则文档冲突，按§6.2顺序（正向目标消耗TARGET_PROTECTED优先；pin回收allow目标消耗放行；SELF_LOOP由非目标副产物自消耗可达，且叠加时只记首因）；pin-reserved保留RESERVED_TOOL_PROTECTED；pin-invalid返INVALID_RECIPE；SELF_LOOP扩展到任一自有输出；仅invalid_recipe有诊断键；availableTotal不分配，CORE/CASE候选序需P057更新数量；未接P057/P060/P061/P063/P064
```

## 给后继

- **P057 planner-core**：调用 `DirectionFilter.evaluate(catalog,context)` 得到 `eligible`/`rejected`；按 `RouteRejectionReason` 映射 C04 因果（§2 表：PIN_DISABLED/PIN_INFEASIBLE→012；RECYCLE_*→011；TARGET_PROTECTED/SELF_LOOP→011 CYCLE；CHANCED_TARGET_DISALLOWED→NO_RECIPE+013；PASSIVE_LINE/MANUAL_ONLY 且无其它可行路线→002 UNSUPPORTED；RESERVED_TOOL_PROTECTED 仅排除路线，工具真缺008）；回溯时将 reservedToolKeys 传入 `DirectionContext`，使用 `AlternativeSlotOrder.slots` 选槽、`candidates` 按当前剩余库存选替代；activeKeys 循环可参考 SELF_LOOP 解释并在祖先栈再次截断；不自动回收购物单/不把概率当必得。
- **P063**：消费 `DirectionDecision.rejected` 的稳定原因枚举；`INVALID_RECIPE` 对应诊断 `RTS-PLAN-002` WARN `invalid_recipe`；不要重定义枚举/错误码。
- **P060/P061/P064**：槽序/候选序为输入级规则，先按 `AlternativeSlotOrder` 与方向候选过滤，再谈成本排序/批量量子/概率信用；`DirectionOption` 仅路线候选，不含成本/批数；`ProductProtection` 仅键集/消耗判定，实际工具预留/耐久由 P057/P060 维护。
- **P147/验收**：无实机面；真实回收/拆解配方过滤由 P050–P053 真实读取及 P147 场景间接验证；优先核对本交接 caveat1/2 的优先级解释是否与 C04 最终裁决定义一致。
