# P051 · 工作台/熔炉/IC2/自定义工作台读取

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P051 · 工作台/熔炉/IC2/自定义工作台读取（固定网格、替代槽位、燃料、静态产物；只读读取器） |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；scanner+mapper；无头测试 `r2Test` 不启动客户端）；类型取 C04/P005/P050 |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W3 / W3-A / 51（与 P052 并行；写集不交） |
| 前置 / 后继 | P029、P050（并依赖 P030 身份/规范化、P004/P005 类型）；后继 P052/P053（同契约读取器）、P054（机器组/站点）、P056/P057（规划）、P073/P076/P110/P116 |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/vanilla/**`、`src/test/java/com/gtnhrts/rts/automation/recipe/vanilla/**`、`src/test/java/com/gtnhrts/rts/automation/recipe/RecipeCatalogContractTest.java`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.vanilla.lang`；修改：无 |
| 完成后状态 | 只读扫描并输出 `RecipeCatalog`：固定 2×2/3×3 工作台（shaped/shapeless/矿辞/列表替代）、熔炉+燃料、IC2 基础加工机、自定义 `IRecipe` 静态产物；固定网格布局索引随读取结果导出；不支持/动态/超限/读取失败显式诊断；不读世界、不写注册表、不执行 |
| 引用不重定义 | C04/P005 `Recipe/RecipeId/Ingredient/OutputSpec/RecipeConditions/FuelSpec/RecipeCatalog/RecipeSource/PlanDiagnostic`；C02 `ItemKey/FluidKey`；P050 `RecipeCatalogBuilder/RecipeStableKeys/RecipeModelLimits`；P030 身份；不新增 API/错误码/机器类型 |
## 1. 四层边界
- **做什么**：只读扫描原版工作台（`CraftingManager` 的 shaped/shapeless 与 Forge 矿辞/列表替代）、熔炉（输入/输出/燃烧值）、IC2 基础加工机（`macerator/compressor/extractor/ore_washer/centrifuge/metal_former/block_cutter`）、自定义工作台（非原版/非矿辞 `IRecipe` 的静态产物）→ 不可变 `VanillaRecipeSnapshot`；`VanillaRecipeMapper` 按 C04 归一为 `Recipe`，用 P050 构建 `RecipeCatalog`、合成 `RecipeId`、生成固定网格 `CraftingGridLayoutIndex` 与诊断。
- **不做什么**：不读世界/玩家/方块/容器/背包/任务/账本；不写注册表/`ItemStack`/NBT、不调用合成/熔炼/机器动作；不登记 `MachineSpec`/站点（P054）；不做规划/替代分配/量子/概率/燃料备料（P056/P057/P058/P060）；不读 GT5u/匠魂/铁路/NASA/其它模组配方（P052/P053）；不读动态产物、不从显示名/NBT 猜 `ItemKey`、不用旧 `StockKey`/旧 `RecipeSearch`；不建缓存/持久化；不写团队/服务端。
- **以什么形式 / 做到什么程度**：`McVanillaRecipeScanner` 只读 MC/Forge/IC2 注册表（只读反射必须 `try/catch` 降级）产出快照；`VanillaRecipeMapper`/`VanillaRecipeReader` 不 import MC，只用 API+P050 值；`RecipeCatalogBuilder` 输出不可变目录；每 provider 失败隔离为诊断，不崩核心。5 个 fixture 测试 + `RecipeCatalogContractTest` + 无头真实注册表扫描（不启动客户端）；IC2/自定义工作台/模组注册表的真实实例**未实机**，交 P147 实机步骤。
## 2. 上下文（只读）
- `C04 §2/§5/§6/§7`（配方/配料/输出/条件/燃料、`RTS-PLAN-002/010`、P051–P053 接缝、边界表）、`02 §8`（真实配方读成不可变值、失败显式诊断）、`04 §3.2/§4`、`09` ADR-08/17、`index/packages.csv` P051 行；P050 的模型/稳定键/目录规则；P030 的 `ItemKey` 规范键与 NBT 规范化；P004/P005 类型；P001 测试配置（`r2Test` 有 MC classpath）；不读旧配方实现。
- 接缝：每 provider 一个 `RecipeSource`（`sourceId=vanilla.crafting/vanilla.furnace/ic2/custom.workbench`），配方 `sourceId` 与所属 source 一致；消费者必须查 `available()`，`available=false` 不是“无配方”。机器组固定 `crafting.table`/`vanilla.furnace`/`ic2.<machine>`，P054 必须登记对应 `MachineSpec`，否则规划报 `RTS-PLAN-004`（缺站点，不误报缺料）。**固定网格**：`Recipe.inputs` 按行优先列占用格（每格一个 `Ingredient`），`CraftingGridLayout` 记 `width/height` 与 `slotToInput`；`CraftingGridLayoutIndex` 是 P051 对同模块执行层的只读导出（不进 `rtsApi`/`Plan`/持久化），P066/P073 的工作台摆格必须按此索引；若执行层未声明该接缝，按 `NEED_SHARED_CHANGE` 报总控，不得从 flat inputs 猜位置。
## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/vanilla/
  RecipeReadContext.java VanillaReadLimits.java VanillaRecipeSnapshot.java VanillaScanIssue.java FuelCandidate.java
  RawCraftingEntry.java RawCustomEntry.java RawFurnaceEntry.java RawIc2Entry.java RawIc2Output.java
  CraftingGridLayout.java CraftingGridLayoutIndex.java VanillaRecipeDiagnostics.java VanillaRecipeMapper.java VanillaRecipeReadResult.java
  VanillaRecipeReader.java VanillaRecipeSource.java VanillaRecipeScanner.java McVanillaRecipeScanner.java package-info.java
src/test/java/com/gtnhrts/rts/automation/recipe/vanilla/
  VanillaCraftingReadTest.java VanillaFurnaceReadTest.java Ic2ReadTest.java CustomWorkbenchReadTest.java VanillaRecipeBoundaryTest.java
src/test/java/com/gtnhrts/rts/automation/recipe/RecipeCatalogContractTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.recipe.vanilla.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.recipe.vanilla.lang
```
- 语言片段只含 `rts.automation.recipe.vanilla.*` 键，双语言同键、UTF-8 无 BOM；不改其它 `rtslang/*.lang`/旧语言/配置/文档；禁止改 `build.gradle.kts`/P005/P030/P050/`api.*`/旧源码/CI，禁止非只读注册表访问、旧 `com.gtnhrts.*`/`StockKey`、新增错误码/API/机器类型。
## 4. 契约与类型（FQCN = `com.gtnhrts.rts.automation.recipe.vanilla`）
引用不重定义：`api.recipe.Recipe/RecipeId/RecipeKind/RecipeFlag/Ingredient/IngredientUse/OutputSpec/OutputRole/RecipeConditions/FuelSpec/RecipeCatalog/RecipeSource`、`api.plan.PlanDiagnostic/PlanSeverity`、`api.resource.ItemKey/FluidKey`；P050 `RecipeModelLimits/RecipeCatalogBuilder/RecipeStableKeys`。
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `RecipeReadContext` / `VanillaReadLimits` | 上下文 `catalogId, revision, tick, RecipeModelLimits, VanillaReadLimits`；限制 `maxRecipes, maxIssues, maxFuelCandidates`，`standard()=10000/64/4096` | 全非空/非负且限制 `>0`；非法 `IllegalArgumentException`；`tick` 只作快照观测标记，不读墙钟 |
| `VanillaScanIssue` / `VanillaRecipeSnapshot` | issue `severity, messageKey, args`；快照 `observedAtTick, crafting, custom, furnace, furnaceFuels, ic2, issues` | 全不可变；`args` 仅字符串/整数；issue 按 `(messageKey,args)` 聚合/排序；快照不含 MC 对象 |
| `RawCraftingEntry` / `RawCustomEntry` | `shape`（shaped/shapeless）、`width/height`、`slots`（`List<List<ItemKey>>`，shaped 行优先含空格；shapeless 每单位一格）、`output, outputCount`；custom 另有 `ownerId` | shaped `slots.size()==width*height`、`width,height∈[1,3]`；shapeless `width=height=0`；空列表=空格/不可读；非法项不进入快照并记 issue |
| `RawFurnaceEntry` / `FuelCandidate` / `RawIc2Entry` / `RawIc2Output` | 熔炉 `input, output, outputCount`；燃料 `fuel, burnTicks`；IC2 `machineId, inputAlternatives, inputCount, outputs, durationTicks`；输出 `item, count, chanceBp` | 不可变；`outputCount>0`、`burnTicks>0`、`inputCount>0`、`durationTicks>0`；缺值由 scanner 记 issue，不猜 |
| `CraftingGridLayout` / `CraftingGridLayoutIndex` | 布局 `recipeId, width, height, slotToInput`（长度 `w*h`，`-1`=空，否则 `Recipe.inputs` 下标）；索引 `layoutOf(RecipeId)`、`all()`（按 recipeId 排序） | 仅 shaped 配方有布局；shapeless 无条目；索引不可变、只读，不持久化 |
| `VanillaRecipeDiagnostics` | 码 `RTS-PLAN-002`/`RTS-PLAN-010`；消息键 `rts.automation.recipe.vanilla.diag.<reason>`；`diagnostic(code, severity, reason, sourceId, args)` | 只复用 C04 码；`nodeKey=sourceId`、`stageIndex=-1`、`args` 有界；不新增码 |
| `VanillaRecipeMapper` | `map(RecipeReadContext, VanillaRecipeSnapshot)` → `VanillaRecipeReadResult(catalog, layouts)` | 纯逻辑、`@AnyThread`；经 P050 归一/摘要/构建；按 provider→sourceId/machineGroup 映射；跳过项给聚合诊断 |
| `VanillaRecipeReader` / `VanillaRecipeSource` / `VanillaRecipeScanner` | Reader：`readAll(ctx)`、`readProvider(sourceId, ctx)`、`sources(ctx)`；Source：`sourceId/revision/available/read`；Scanner：`scan(ctx)` | `read()` 每次重新扫描、不缓存；`available=false`（如 IC2 缺失）时 `read()` 返回空目录+显式诊断，不等同“无配方”；`McVanillaRecipeScanner` 是唯一 MC 适配类 |
- **映射规则**：`vanilla.crafting`：`kind=CRAFTING`、`machineGroup=crafting.table`、`durationTicks=0`、`fuel=null`、空 flags、`conditions` 为 `minTier=0,heat=0,cleanroom=false,requiredCircuit=-1,controllerAnyOf=[],allowedMachineIds=[],formed=false,maintenance=false`；shaped 每个占用格一个 `Ingredient`（该格替代集去重按 canonical 排序，`count=1,CONSUME,chance=10000,batchQuantum=1,toolUses=0`），按行优先；shapeless 每单位一个 `Ingredient`（`count=1`），单位按其替代集 canonical 排序（重复保留）；`RecipeId=vanilla:crafting/shaped/<W>x<H>/<16hex>` 或 `vanilla:crafting/shapeless/<16hex>`（`<16hex>`=`contentKey` 前 16 位，预置 id 以 `_` 占位，碰撞按 P050 冲突规则拒绝并诊断）。
- `vanilla.furnace`：`kind=SMELTING`、`machineGroup=vanilla.furnace`、`allowedMachineIds=[vanilla.furnace]`、`durationTicks=200`、输入单个 `Ingredient(anyOf=[input],count=1,CONSUME,chance=10000,batchQuantum=1)`、输出 `PRIMARY`（`chance=10000`）、`sourceId=vanilla.furnace`；燃料取 `furnaceFuels` 中 `burnTicks>=200` 的候选按 `ItemKey.canonical` 排序，`FuelSpec(anyOfItems=上述列表,anyOfFluids=[],minUnitsPerBatch=1,burnTicksPerUnit=最小 burnTicks,residualAllowed=false)`（不信用炉内残余，最坏备料）；无任何合格燃料→不产出熔炉配方并记 `fuel_unavailable`（不从显示名/硬编码表造燃料）。
- `ic2`：`sourceId=ic2`、`kind=MACHINE`、`machineGroup=ic2.<machineId>`、`allowedMachineIds=[ic2.<machineId>]`、`conditions` 为 `minTier=1,heat=0,cleanroom=false,requiredCircuit=-1,controllerAnyOf=[],formed=false,maintenance=false`、`fuel=null`（电能/功率由 P054 机器能力与站点 `powered` 约束，不伪造燃料）；输入单 `Ingredient(anyOf=去重排序替代,count=inputCount,CONSUME,chance=10000,batchQuantum=0)`（机器固定槽，量子交规划推导）；输出取 `RawIc2Output`：首个 `chanceBp==10000` 为 `PRIMARY`，否则首个为 `PRIMARY`（保留其概率），其余 `EXTRA`；`RecipeId=ic2:<machineId>/<16hex>`；`durationTicks<=0`/无输出/无替代→跳过并诊断（不设 0 时长）；仅上述 7 个基础机器，其余 IC2 机器不读取/不伪造，运行期缺某 manager 跳过并记 `provider_unavailable`。
- `custom.workbench`：只收非原版/非矿辞 `IRecipe` 且 `getRecipeOutput()` 非空、`getCraftingResult(按输入构造的网格)` 与输出同 `ItemKey/count/NBT` 的静态产物；`kind=CRAFTING`、`machineGroup=crafting.table`、`sourceId=custom.workbench`、`RecipeId=custom_workbench:<owner>/<16hex>`；输入/布局同工作台；动态产物/不可读输入/`getCraftingResult` 不一致或抛异常→不产出条目并记 `non_static_output`/`unreadable_input`；owner 小写规范化且非空，否则跳过。
- **诊断/可用性**：跳过项按 `(provider,reason)` 聚合为一条 `PlanDiagnostic`，`args={count,limit,sample}`（sample 为稳定配方键/机器 id，最多 3 个）；消息键 `unsupported_dynamic_output/unreadable_input/non_static_output/invalid_grid/empty_output/missing_duration/fuel_unavailable/fuel_truncated/provider_unavailable/limit_exceeded/scan_failed`；缺失可选 provider 或未知 IC2 机器 INFO、跳过/截断 WARN、provider 整体扫描失败/限额 ERROR；`issues`/诊断数受 `maxIssues` 限制，超限追加一条 `limit_exceeded`，不无限增长；每配方/每注册表项 `try/catch` 隔离，单个坏项不拖垮 provider；不静默丢。
## 5. 实现规格
- **状态/输入输出**：无状态读取（每次 `scan`/`read` 得新快照/目录，不缓存、不复用旧快照）；`VanillaRecipeReader` 由 scanner 注入；`VanillaRecipeSource` 固定 `sourceId/revision/available`（`revision=ctx.revision`）；`available` 由 provider 探测（vanilla/custom 恒 true；IC2 缺 API/manager 时 false）；输出 `RecipeCatalog`（经 P050 builder 组装）+ 布局索引；不产生任何世界/注册表变更。
- **固定网格与替代**：`RecipeId` 合成摘要覆盖 shaped/unshaped 形状、`width/height`、原始格位与替代集（空格位置参与摘要），故同一物品集合的不同摆放不会合并；`Recipe.inputs` 只列占用格，执行摆格只认 `CraftingGridLayoutIndex`；替代来自 `ItemStack[]`/`Object[]`（`ItemStack`、`List<ItemStack>`、矿辞名经 `OreDictionary.getOres` 只读展开）与 IC2 `IRecipeInput.getInputs()`；通配 meta/子类型与 NBT 变体由 P030 只读展开/规范化，P030 无法展开/超限→该槽不可读并跳过配方+诊断，不猜 `ItemKey`。
- **熔炉燃料探测**：遍历已注册物品（`Item.itemsList`）及其子类型（`getHasSubtypes()` 时 meta 0..15，否则 0），只用 `TileEntityFurnace.getItemBurnTime(new ItemStack(item,1,meta))` 只读探测 `burnTicks>0`；结果按 `ItemKey.canonical` 排序、去重、截断至 `maxFuelCandidates`（截断记 `fuel_truncated`，仍用排序后的前 N 个）；探测异常记 `scan_failed` 并停止该轮燃料集合；不硬编码燃料表、不读玩家背包。熔炉配方 `durationTicks=200`；`burnTicks<200` 的燃料剔除。
- **IC2/自定义读取**：只经 `ic2.api.recipe.Recipes` 的公开 manager 做只读迭代（缺类/缺字段/版本不符→`provider_unavailable`，反射只读并 `try/catch`）；`RecipeOutput` 概率字段按万分比换算（无概率字段=10000）；`durationTicks` 缺失/非法→跳过；自定义 `IRecipe` 输入仅从可静态读取的元数据/只读反射获得，产物静态性用构造网格的 `getCraftingResult` 校验；不调用 `matches` 依赖世界副作用、不写 NBT/注册表。
- **错误/线程**：数据问题（无效条目/不可读/动态产物/超限）→跳过+诊断，不抛；编程/配置错误（null context/limits、非法 `sourceId`、负 `tick`、非法 limits）→`IllegalArgumentException`；顶层 `CraftingManager`/`FurnaceRecipes`/IC2 注册表读取异常→该 provider 空目录+ERROR `scan_failed`，其它 provider 继续；不吞异常为静默空。`McVanillaRecipeScanner`/`read`/`RecipeSource.read` `@MainThread`（MC 注册表非线程安全）；`VanillaRecipeMapper`/布局索引构造 `@AnyThread`；无后台线程/定时器/IO/网络/阻塞/墙钟；不写文件/日志。
- **幂等/只读**：同一注册表状态+同一 `ctx` 重复 `read` → 同配方集合、同 `RecipeId`/`contentKey`/排序/布局/诊断（诊断排序后比较）；只读访问，不修改 `ItemStack`/NBT/注册表/矿辞；不保留旧次快照；注册表变化后按新内容重算 ID，旧 ID 不残留；无缓存故无陈旧数据。同 provider 内 `RecipeId` 摘要碰撞由 P050 builder 拒绝并诊断，不静默覆盖。
- **依赖缺口**：P030 无 `ItemKey` 规范化/只读展开入口、P005 `RecipeId`/`Recipe` 字段不符、P050 归一/构建接口未落盘、P051 无法只读取得固定网格输入/静态产物证据、P054 不接受上述机器组名 → 按 `04 §5.4` 报 `BLOCKED/NEED_SHARED_CHANGE`，不改 C04/P054/不绕过 API 直接发动作。
## 6. 边界条件表（12 条；fixture/无头覆盖）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | shaped 3×3 含空格与替代；2×2 配方 | 每个占用格一个 `Ingredient(count=1)` 行优先；`CraftingGridLayout` 空位 `-1`、占用格指向正确输入下标；空格不生成 Ingredient | `VanillaCraftingReadTest` |
| 2 | shapeless 4 个同物品单位 | 4 个单位各一个 `Ingredient(count=1,batchQuantum=1)`，按替代集 canonical 排序；无布局条目；不合并成 count=4 | `VanillaCraftingReadTest` |
| 3 | 替代为列表/矿辞/通配；某槽替代为空或 P030 无法展开 | 可读替代去重排序进 `anyOfItems`；不可读/空→该配方跳过 + `unreadable_input` 聚合诊断，不猜键 | `VanillaCraftingReadTest`、`VanillaRecipeBoundaryTest` |
| 4 | 同配方重复读取、改物品集合/摆放、摘要碰撞 | 同输入→同 `RecipeId`/`contentKey`/布局；不同摆放/替代→不同摘要；碰撞由 P050 拒绝并诊断，不覆盖 | `VanillaCraftingReadTest`、`VanillaRecipeBoundaryTest` |
| 5 | 熔炉配方 + 燃料候选（含 burn<200） | `durationTicks=200`；输入/输出/`chance=10000`；燃料仅 `burn>=200` 按 canonical 排序；`minUnitsPerBatch=1`、`burnTicksPerUnit=最小燃烧值`、`residualAllowed=false` | `VanillaFurnaceReadTest` |
| 6 | 熔炉无合格燃料 / 探测异常 / 候选超 `maxFuelCandidates` | 无燃料→不产熔炉配方 + `fuel_unavailable`；探测异常→`scan_failed`，不造假燃料；超限保留排序前 N + `fuel_truncated` | `VanillaFurnaceReadTest`、`VanillaRecipeBoundaryTest` |
| 7 | IC2 基础机器配方（替代/数量/概率输出/时长） | `machineGroup=ic2.<id>`、`allowedMachineIds=[ic2.<id>]`、`minTier=1`、`fuel=null`；输入任一替代/数量；首必得为首个 PRIMARY，其余 EXTRA；时长取配方；`batchQuantum=0` | `Ic2ReadTest` |
| 8 | IC2 缺时长/无输出/缺 manager/非覆盖机器 | 缺时长/无输出→跳过 + `missing_duration`/`empty_output`；缺 manager→`provider_unavailable`；非覆盖机器不伪造、不读取 | `Ic2ReadTest`、`VanillaRecipeBoundaryTest` |
| 9 | 自定义 `IRecipe` 静态产物 vs 动态产物 vs 输入不可读 | 静态且输入可读→`custom_workbench:<owner>/...`、`machineGroup=crafting.table`、布局同工作台；动态/校验不一致→跳过+`non_static_output`；不可读→`unreadable_input`；不与 vanilla 重复收录 | `CustomWorkbenchReadTest` |
| 10 | 配方数/诊断数/燃料候选超限；单个坏项抛异常 | 限额显式诊断/确定截断、不 OOM；坏项隔离只影响该项；其它配方/provider 继续；不静默丢 | `VanillaRecipeBoundaryTest` |
| 11 | IC2 缺失或注册表读取抛异常；`available=false` | `available=false`、空目录 + 显式诊断；消费者不得当“无配方”；核心/其它 provider 不受影响；不崩溃 | `VanillaRecipeBoundaryTest`、`RecipeCatalogContractTest` |
| 12 | 重复读取、只读性、线程与旧实现 | 同状态+ctx 结果相等；不写注册表/NBT/世界/文件；无缓存/无静态可变；`read` 主线程；无 `StockKey`/旧 `com.gtnhrts.*` import；不执行/不点击 | `RecipeCatalogContractTest`、`VanillaRecipeBoundaryTest` |
## 7. 施工步骤
1. 读 C04 §2/§5/§6/§7、P050 模型/键、P030 身份、P054 机器组约定与 P005 类型；冻结 provider 映射/合成 ID/燃料规则/布局索引与诊断键；缺接口按 §5 报 `BLOCKED`，不改契约。
2. 写 `VanillaRecipeSnapshot`/Raw 类型/`CraftingGridLayout*`/`VanillaRecipeDiagnostics`/`VanillaRecipeMapper`/`VanillaRecipeReadResult`（先 fixture 覆盖 #1–#5/#7/#9），再写 `VanillaRecipeReader`/`VanillaRecipeSource`。
3. 写 `McVanillaRecipeScanner`（只读注册表/矿辞/IC2/自定义静态校验；每项 try/catch、限额/聚合诊断）与 5 个无头测试 + `RecipeCatalogContractTest`；写双语言键；接入 P050 builder；跑 §8 与 `r2Check`；实机项交 P147。
## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.vanilla.*" --tests "com.gtnhrts.rts.automation.recipe.RecipeCatalogContractTest" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；6 个测试类全绿、0 failed；无头真实注册表扫描不启动客户端/不读存档、不写注册表；`rtsAutomation` 包内零旧 `com.gtnhrts.*`/`StockKey` import、零 `ClickOp`/世界动作；语言键双语言配对。**实机：未做**（真实客户端中的 IC2/自定义工作台/模组注册表、配方实际匹配与摆格由 P147 按 `04 K10` 记录实例/版本/步骤/证据）。
## 9. GitHub 交付
- 分支 `pkg/P051-recipe-vanilla`（从含 P029/P050/P030 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-recipe): read vanilla crafting, furnace, IC2 and custom workbench recipes`、`test(r2-recipe): cover fixed grids, fuel and static outputs`；不 force push、不自行合并。
- PR 标题 `[P051] 工作台/熔炉/IC2/自定义工作台读取`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；正文按 `04 §5.2`：provider/机器组/合成 ID、固定网格与布局索引、替代/燃料规则、静态产物校验、诊断聚合与 `available` 语义、测试输出、未实机、与 P050/P054/P066 接缝。
## 10. 红线与回执
- 红线：只写 §3；不改 C04/P005/P030/P050/P054/`api.*`/旧源码/构建/CI；不新增 API/错误码/机器类型/燃料表；不读世界/玩家/容器/任务/账本；不写注册表/NBT/文件/日志；不执行/不点击/不放置；不读 GT/匠魂/铁路/NASA 等（P052/P053）；不伪造动态产物/不可读输入/缺失机器的配方；不改 P054 机器组以迁就自己；反射仅只读且 `try/catch`；无静态可变/无缓存/无后台线程；不写团队/服务端。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；实机未做（附待验证的 IC2/自定义/模组注册表项）；偏离（无/列表）；未解决（P054 对 `ic2.<machine>`/`crafting.table`/`vanilla.furnace` 的 `MachineSpec` 登记、P066/P073 对 `CraftingGridLayoutIndex` 的消费、P030 通配/矿辞展开能力、IC2 API 版本字段）；给后继：`VanillaRecipeReader.readAll/readProvider`、`VanillaRecipeSource`、`CraftingGridLayoutIndex.layoutOf`、`VanillaRecipeDiagnostics`、布局/诊断键约定。
