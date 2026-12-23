# P053 · 匠魂/铁路/NASA/其他配方读取

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P053 · 匠魂/铁路/NASA/其他配方读取（反射/compileOnly/缺失降级/未验证显式限制；只读读取器） |
| 模块 / 源集 | `automation` / `rtsAutomation`（可选模组与 GT 特殊映射适配；scanner+mapper；无头测试 `r2Test`；类型取 C04/P005/P050） |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W3 / W3-B / 53（与 P054 并行；写集不交） |
| 前置 / 后继 | P029、P050（并依赖 P030 身份/规范化、P004/P005 类型）；后继 P054（机器组/站点，并行）、P055、P056/P057/P060（规划/工具燃料/概率）、P064、P066/P073/P075（执行/匠魂工坊）、P147（实机） |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/other/**`、`src/test/java/com/gtnhrts/rts/automation/recipe/other/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.other.lang`；修改：无 |
| 完成后状态 | 按显式来源表读取匠魂冶炼/浇铸、Railcraft 焦炉、GT 焦炉/工业焦炉、NASA Tier-1 工作台、GT 工业凿子、炼药锅清洗、接水/满水容器；每源 `available`/限制清单/诊断；缺模组/签名不符→`available=false`（不是无配方）；未验证字段/能力不发布；不读世界、不执行、不重复 P051/P052 配方 |
| 引用不重定义 | C04/P005 `Recipe/RecipeId/RecipeKind/RecipeFlag/Ingredient/IngredientUse/OutputSpec/OutputRole/RecipeConditions/FuelSpec/RecipeCatalog/RecipeSource/PlanDiagnostic`；C02 `ItemKey/FluidKey`；P050 `RecipeCatalogBuilder/RecipeStableKeys/RecipeModelLimits`；P030 身份；不新增 API/错误码/机器类型；**不使用 `RecipeIssue`/旧 `UNAVAILABLE` 枚举/旧 `StockKey`** |

## 1. 四层边界
- **做什么**：按冻结 `OtherSourceTable` 读取 8 个来源：`tinkers.smeltery`（冶炼炉熔炼/合金/浇铸；反射）、`railcraft.coke_oven`（Railcraft `ICokeOvenRecipe`；compileOnly 或反射）、`gt.cokeoven`/`gt.industrialcokeoven`（`gt.recipe.cokeoven`/`gt.recipe.industrialcokeoven`，fake 全表放行；GT 只读）、`nasa.workbench`（NASA Tier-1 工作台；反射）、`chisel`（`gt.recipe.industrialchisel`；GT 只读）、`cauldron`（`gt.recipe.cauldron`，fake 全表放行；GT 只读）、`water.fill`（空容器→满水容器；Forge/GT 只读容器事实）→ 不可变 `OtherRecipeSnapshot`；`OtherRecipeMapper` 归一为 `Recipe` 并经 P050 建 `OtherRecipeReadResult`（目录/布局/限制/状态/诊断）。
- **不做什么**：不读世界/玩家/方块/容器/背包/任务/账本；不写注册表/`ItemStack`/NBT/模组数据/文件；不执行/不点击/不打开 GUI/不放置；不登记 `MachineSpec`/站点/端口（P054/P055）；不规划/替代/量子/概率备料/燃料计算（P056–P060）；不读原版/IC2/GT 通用映射（P051/P052）；不做匠魂工具站/部件 NBT 组装（P075）、ProductionLine（P069）、AE2/LP；不发布动态产物/随机/不可读输入；不写团队/服务端。
- **以什么形式 / 做到什么程度**：每来源一个 `RecipeSource`（sourceId 见 §2）；可选模组类只出现在 `McOtherRecipeScanner` 与包内 `*Bridge`；`OtherRecipeMapper`/`OtherRecipeReader`/布局/限制模型不 import MC/模组类；反射目标全部在 `OtherSourceTable` 白名单内、只读、逐项 `try/catch`；compileOnly 仅限构建已提供的模组 API；缺类/缺字段/签名不符/初始化失败→`available=false` + 显式诊断，不静默空；6 个 fixture/降级/无头测试类；真实客户端配方执行按 P147 实机记录（**未实机**）。
- **未验证显式限制**：`OtherRecipeLimitations` 按 `(sourceId, limitationKey, scope)` 列出不发布/不支持能力（无显示名/异常文本），并同时写一条 `PlanDiagnostic`；限制项含：匠魂工具站/部件/InfiTool 组装、Railcraft 满桶直灌/装罐、NASA Tier-2+、Chisel 模组手工雕琢/工具耐久、炼药锅到接水的混合、接水无限源语义、非水容器、未登记 GT 特殊映射；未验证字段→该配方不发布 + 聚合诊断，不猜不降级为 CONSUME/10000bp。

## 2. 上下文（只读）
- `C04 §2/§5/§6/§7`（配方/替代/量子/概率/燃料/条件、`RTS-PLAN-002/008/009/010/013/014`、P051–P053 接缝、边界表）、`02 §8`、`04 §3.2/§4`、`09` ADR-08/17、`index/packages.csv` P053 行、`08` 基线（旧 `TinkersRecipeBridge`/`ChiselRecipeBridge`/Railcraft 反射均无真实运行时测试；目标 JAR 签名核对通过不等于实机）；P050/P030/P004/P005 类型；P001 `r2Test` 配置；不读旧实现源码；C06 类型不涉及（本包不产蓝图/结构/世界布局，`OtherRecipeLayout*` 仅为包内只读索引）。
- 接缝：`sourceId` = `tinkers.smeltery`/`railcraft.coke_oven`/`gt.cokeoven`/`gt.industrialcokeoven`/`nasa.workbench`/`chisel`/`cauldron`/`water.fill`；`machineGroup`/`allowedMachineIds` = `tinkers.smeltery`/`railcraft.coke_oven`/`gt.cokeoven`/`gt.industrialcokeoven`/`nasa.workbench`/`gt.industrialchisel`/`cauldron`/`water.source`；P054 必须登记这些 `MachineSpec`（P053 不登记）；P054 未登记→P057 `RTS-PLAN-004`（站点缺口），不误报缺料。P052 独占通用 GT 映射并排除 `gt.recipe.cokeoven`/`gt.recipe.industrialcokeoven`/`gt.recipe.cauldron`/`gt.recipe.industrialchisel` 给本包；P051 原版/IC2 不在本包；`gt.recipe.industrialcokeoven` 仅当实例存在该映射时读取，缺映射记 `source_unavailable` 不算错误。

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/other/
  OtherReadContext.java OtherReadLimits.java OtherSourceTable.java OtherSourceStatus.java OtherRecipeSnapshot.java OtherScanIssue.java
  OtherRawRecipe.java OtherRawInput.java OtherRawOutput.java OtherLimitation.java OtherRecipeLimitations.java OtherChanceCodec.java
  OtherRecipeLayout.java OtherRecipeLayoutIndex.java OtherRecipeDiagnostics.java OtherRecipeMapper.java OtherRecipeReadResult.java
  OtherRecipeReader.java OtherRecipeSource.java OtherRecipeScanner.java McOtherRecipeScanner.java package-info.java
src/test/java/com/gtnhrts/rts/automation/recipe/other/
  TinkersSmelteryReadTest.java RailcraftCokeOvenReadTest.java GtSpecialMapsReadTest.java
  NasaWorkbenchReadTest.java WaterFillReadTest.java OtherRecipeBoundaryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.recipe.other.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.recipe.other.lang
```
- 语言片段只含 `rts.automation.recipe.other.*` 键，双语言同键、UTF-8 无 BOM；不改其它 `rtslang/*.lang`/旧语言/配置/文档；禁止改 `build.gradle.kts`/P005/P030/P050/P054/`api.*`/旧源码/CI，禁止新增依赖、旧 `com.gtnhrts.*`/`StockKey`/旧 `RecipeIssue`、新增错误码/API/机器类型/配方表。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.automation.recipe.other`）
引用不重定义：`api.recipe.*`（同 P005）、`api.plan.PlanDiagnostic/PlanSeverity`、`api.resource.ItemKey/FluidKey`；`TriState` 取 C03 `api.world.TriState`（本包不产出站点）；P050 `RecipeModelLimits/RecipeCatalogBuilder/RecipeStableKeys`、P030 适配。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `OtherReadContext` / `OtherReadLimits` | 上下文 `catalogId, revision, tick, RecipeModelLimits, OtherReadLimits`；限制 `maxRecipesPerSource, maxRecipesTotal, maxIssues, maxInputs, maxAlternatives`，`standard()=2000/20000/64/16/64` | 全非空/`>0`；非法 `IllegalArgumentException`；`tick` 只作观测标记，不读墙钟 |
| `OtherScanIssue` / `OtherRecipeSnapshot` / `OtherRaw*` / `OtherChanceCodec` | issue `sourceId,severity,messageKey,args`；快照 `observedAtTick, sources, issues`；raw `OtherRawRecipe(sourceId,machineGroup,kind,inputs,outputs,durationTicks,conditions,fuel,flags,layoutHints,verification)`、`OtherRawInput`、`OtherRawOutput`；`OtherChanceCodec`（`0`→10000bp、正数 bp、越界拒绝） | 全不可变；`args` 仅字符串/整数；issue 按 `(sourceId,messageKey,args)` 排序；不含 MC/模组/ItemStack 对象；概率约定与 P052 同值但本包自带、不 import P052 |
| `OtherSourceTable` / `OtherSourceStatus` | 每源 `sourceId,machineGroup,apiMode(GT_DIRECT/COMPILE_ONLY/REFLECTION),probe targets,requiredTargets,limitations,versionProbe`；状态 `sourceId,available,reason,apiMode,verification` | 来源表冻结；探测全部 `requiredTargets` 存在且签名匹配才 `available`；缺类/缺方法/`NoClassDefFoundError`→`available=false`+`provider_unavailable`/`api_mismatch`；不逐个猜字段 |
| `OtherLimitation` / `OtherRecipeLimitations` | `sourceId, key, scope, args`；`OtherRecipeLimitations.all()/of(sourceId)` | 未验证/不支持能力显式列出（见 §1）；上限 `maxIssues`；同时发 INFO/WARN 诊断；不视为缺料 |
| `OtherRecipeLayout` / `OtherRecipeLayoutIndex` | 布局 `recipeId,sourceId,gridWidth,gridHeight,slotToInput,toolInput,castInput,controllerSlot,emptyContainer,filledContainer,containedFluidMb`；索引 `layoutOf(RecipeId)`、`all()` | 只读导出，不进 `rtsApi`/`Plan`/持久化；P066/P075 执行按此索引摆格/放模具 |
| `OtherRecipeDiagnostics` | 码 `RTS-PLAN-002`（不支持/缺 API/不可读/未验证）；消息键 `rts.automation.recipe.other.diag.<reason>`；`diagnostic(code,severity,reason,sourceId,args)` | 只复用 C04 码；`nodeKey=sourceId`、`stageIndex=-1`；不新增码 |
| `OtherRecipeMapper` / `OtherRecipeReadResult` | `map(ctx, snapshot)` → `result(catalog, layouts, limitations, statuses, issues)`；`limitations`/`statuses` 随结果只读导出 | 纯逻辑、`@AnyThread`；经 P050 归一/摘要/构建；按 `sourceId` 聚合诊断 |
| `OtherRecipeReader` / `OtherRecipeSource` / `OtherRecipeScanner` / `McOtherRecipeScanner` | Reader：`readAll(ctx)`、`readSource(sourceId,ctx)`、`sources(ctx)`；Source：`sourceId/revision/available/read`；Scanner：`scan(ctx)` | `read()` 每次重扫、不缓存；`available=false` 时 `read()` 返回空目录 + 显式诊断，不等同“无配方”；`McOtherRecipeScanner` 是唯一 MC/模组适配类 |

- **通用映射**：`RecipeId=<ns>:<path>/<16hex>`（`tinkers:smeltery/...`、`railcraft:coke_oven/...`、`gt:cokeoven|industrialcokeoven|industrialchisel|cauldron/...`、`nasa:workbench/...`、`chisel:industrial/...`、`cauldron:wash/...`、`water:fill/...`；`<16hex>`=占位 id 的 `contentKey` 前 16 位，碰撞按 P050 冲突规则拒绝并诊断）；输入先物品后流体并保来源序；概率按 `OtherChanceCodec`（`0`→10000bp 必得、`1..10000`→原值、越界/长度不符→跳过 + `invalid_chance`/`chance_mismatch`）；`batchQuantum`：工作台/容器/匠魂固定批=1，机器固定槽=0（交 P058 推导）；`controllerAnyOf=[]`；`kind`：匠魂=`SMELTERY`，铁路/GT 焦炉/工业凿子=`MACHINE`，NASA/炼药锅/接水=`CUSTOM`；`flags` 仅表内登记（回收/拆解映射不属本包；默认空）。
- **来源规则**：`tinkers.smeltery`：熔炼（物品→流体 mB）、合金（多流体 mB→流体 mB）、浇铸（流体 mB+铸模→物品）；铸模/模具=`Ingredient(use=CATALYST,count=0,toolUses=0,anyOfItems=表内)`（不消耗）；`fuel=FuelSpec(anyOfFluids=[lava], minUnitsPerBatch/burnTicksPerUnit=表内显式冻结换算, residualAllowed=false)`（缺岩浆燃料规划期 `009`，不 fuel=null 拖到执行）；`requireFormedStructure=true`、`requireMaintenance=false`、`minTier=0`。`railcraft.coke_oven`：`getInput()`→输入物品、`getOutput()`→`PRIMARY` 物品（必得）、`getFluidOutput()`→`EXTRA` 流体（`chanceBp=10000`；mB 原值）、`getCookTime()`→`durationTicks>0`；`fuel=null`（煤作为输入自供热）；`requireFormedStructure=true`、`requireMaintenance=false`；不造 `coke_bucket` 直灌配方。`gt.cokeoven`/`gt.industrialcokeoven`：按 GT 映射字段（同 P052 的物品/流体/EU/t/概率/特殊槽规则）读取，fake 全部放行；`gt.cokeoven` 非电力（`minTier=0`、`requireMaintenance=false`），`gt.industrialcokeoven` 电力多方块（`minTier` 由 EU/t、`requireMaintenance=true`），均 `requireFormedStructure=true`、`fuel=null`。`nasa.workbench`：仅 Tier-1 工作台静态配方（输入矩阵按行优先占用格、每格 `count=1,batchQuantum=1`，静态输出 `PRIMARY` 必得，`durationTicks=0`、`fuel=null`、`requireFormedStructure=false`）；Tier-2+ 不发布进限制；动态/随机/不可读→跳过 + `non_static_output`/`unreadable_input`。`chisel`：`gt.recipe.industrialchisel` 按 GT 映射读取（`machineGroup=gt.industrialchisel`、`MIN_TIER=电压档`、`batchQuantum=0`），确认不消耗的凿子/模具→`CATALYST`；工具耐久语义未核对→该配方跳过 + `tool_semantics_unverified`；Chisel 模组手工雕琢不发布（限制 `chisel.hand`）。`cauldron`：`gt.recipe.cauldron` 全 fake 放行；物品/流体输入输出与时长按 GT 字段（`durationTicks>=0`，允许 0），`machineGroup=cauldron`、`minTier=0`、`fuel=null`、`requireFormedStructure=false`。`water.fill`：只读枚举已注册流体容器（Forge `FluidContainerRegistry` 与 GT 只读查询/`GTUtility` 只读校验），仅**水**且容量 `>0`：空容器→满水容器（`PRIMARY` 必得），`machineGroup=water.source`、`minTier=0`、`durationTicks=0`、`fuel=null`、`requireFormedStructure=false`、`batchQuantum=1`；不消耗水输入（无限水源语义，限制 `water.infinite_source`）；非水/未注册/容量非法→跳过 + `not_water`/`unregistered_container`。

## 5. 实现规格
- **状态/输入输出**：无状态；每次 `read()` 重新探测来源表并扫描，不缓存、不复用旧快照；`OtherRecipeSource.revision=ctx.revision`、`available` 由来源探测决定；`readAll` 汇总全部源（单源失败不影响其它源）；输出 `OtherRecipeReadResult`；不产生注册表/模组数据/物品/NBT/世界变更。
- **反射/compileOnly**：反射目标为 `OtherSourceTable` 白名单的类/方法/字段（如 `RailcraftCraftingManager.cokeOven`、`ICokeOvenRecipe` 的 `getInput/getOutput/getFluidOutput/getCookTime`、TConstruct 冶炼炉索引、Galacticraft NASA 配方表、炼药锅/焦炉 GT 映射）；只读查询，不调用会改状态的 `fill`/`drain`/`add`/`remove`/点击/开窗；编译期 API 仅用构建已提供的类（Railcraft/GT），不新增依赖；缺类/缺方法/签名不符/静态初始化抛错→该源 `available=false`+ `provider_unavailable`/`api_mismatch`；回退链（compileOnly→反射）仅表内显式允许，不无限重试。
- **失败隔离**：单条配方异常→只跳过该配方 + 聚合诊断，其它配方/来源继续；单源扫描/初始化异常→该源空 + ERROR `source_failed`，其它源继续；`available=false` 不被当作“无配方”；限额：超 `maxRecipesPerSource`→整源不发布 + ERROR `limit_exceeded`（不截断），超 `maxRecipesTotal`→按 sourceId 排序到边界停止 + ERROR；`issues`/诊断数受 `maxIssues`；`limitations` 每源只发一次聚合诊断；数据问题不抛异常，编程/配置错误（null ctx/limits、非法 sourceId、负 tick）→`IllegalArgumentException`。
- **线程/幂等/只读**：扫描/反射/`read` `@MainThread`（模组注册表/客户端状态非线程安全）；`OtherRecipeMapper`/布局索引 `@AnyThread`；无后台线程/定时器/IO/网络/墙钟；不写文件/日志/`System.out`；同来源表状态+同一 `ctx` 重复读取→同快照/ID/排序/限制/诊断；不修改 `ItemStack`/NBT/注册表/模组表/世界；无缓存故无陈旧。
- **依赖缺口**：P030 无 `ItemKey`/`FluidKey` 构造或 NBT/矿辞只读入口、P050 归一/构建接口不符、P054 不接受 §2 机器组、Railcraft/GT 编译期 API 不在构建 classpath 且无法反射、`RecipeConditions` 缺容器/限制承载 → 按 `04 §5.4` 报 `BLOCKED/NEED_SHARED_CHANGE`，不改 C04/P054/构建/旧代码；不把限制伪装成 0 配方或成功计划。

## 6. 边界条件表（10 条；fixture/降级/无头覆盖）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 模组缺失（TConstruct/Railcraft/NASA/Chisel 类缺） | 该源 `available=false`+`provider_unavailable`；其它源正常；空目录不是“无配方”；不崩溃 | `OtherRecipeBoundaryTest` |
| 2 | 类存在但签名不符/初始化失败/回退链 | `available=false`+`api_mismatch`/`source_failed`；不从不完整发射/不猜字段；compileOnly 失败按表允许才回退反射 | `OtherRecipeBoundaryTest` |
| 3 | 匠魂熔炼/合金/浇铸（mB、铸模、岩浆燃料） | `kind=SMELTERY`、`tinkers.smeltery`；流体 mB 原值；铸模 `CATALYST` 不消耗；`FuelSpec` 岩浆按表最坏备料；未验证→不发布 | `TinkersSmelteryReadTest` |
| 4 | Railcraft 焦炉（煤→焦炭+杂酚油，cookTime） | `railcraft.coke_oven`；物品 `PRIMARY` 必得 + 流体 `EXTRA` 必得（mB 原值）；`duration=cookTime>0`；无满桶直灌配方；`fuel=null` | `RailcraftCokeOvenReadTest` |
| 5 | GT 焦炉/工业焦炉（fake 全放行） | `gt.cokeoven`（非电力）与 `gt.industrialcokeoven`（电力多方块）条件按表；不因 fake 过滤丢配方；`requireFormedStructure=true` | `GtSpecialMapsReadTest` |
| 6 | NASA Tier-1 vs Tier-2+ vs 动态/不可读 | 仅 Tier-1 静态配方发布（`CUSTOM`、`nasa.workbench`、矩阵布局）；Tier-2+ 入限制+诊断；动态/不可读→跳过；不回退猜 | `NasaWorkbenchReadTest` |
| 7 | Chisel 工业映射 vs 手工雕琢 vs 工具语义未验证 | `gt.industrialchisel` 按 GT 字段发布；工具耐久未确认→跳过 + `tool_semantics_unverified`；手工雕琢不发布 + `chisel.hand` | `GtSpecialMapsReadTest`、`OtherRecipeBoundaryTest` |
| 8 | 炼药锅与接水：fake 放行、容器枚举、非水/未注册 | cauldron 静态输入输出/时长 0 合法；`water.fill` 仅水容器→满水容器（不消耗水、容量入布局）；非水/未注册/无容器→跳过+诊断；`water.source` 缺站点→P057 `004` | `GtSpecialMapsReadTest`、`WaterFillReadTest` |
| 9 | 超限/坏项/冲突/重复读取 | 单条异常隔离；超 per-source 整源不发布+ERROR；total 边界停止；P050 冲突/去重；诊断/限制有界；不静默丢、不把超限当无配方 | `OtherRecipeBoundaryTest` |
| 10 | 只读/线程/幂等/旧实现 | 同状态同结果；不写注册表/NBT/模组数据/世界/文件；不点击/开窗/不 `fill`/`drain`；无缓存/静态可变；无旧 `TinkersRecipeBridge`/`ChiselRecipeBridge`/`RecipeIssue`/`StockKey` import；扫描主线程 | `OtherRecipeBoundaryTest` |

## 7. 施工步骤
1. 读 C04 §2/§5/§6/§7、P050 模型/键、P030 身份、P005 类型与目标实例模组版本；冻结 `OtherSourceTable`（sourceId/machineGroup/反射白名单/限制键）与概率/容器/燃料规则；核对目标 JAR 签名与反射项；缺 API 按 §5 报 `BLOCKED`，不改契约。
2. 写 `OtherRaw*`/`OtherSourceTable`/`OtherSourceStatus`/`OtherRecipeLimitations`/布局/诊断/`OtherRecipeMapper`（先 fixture 覆盖 #3–#8）；再写 `OtherRecipeReader`/`OtherRecipeSource`。
3. 写 `McOtherRecipeScanner`（GT 特殊映射、Railcraft/TConstruct/NASA 反射、容器枚举、每源/每配方隔离、限额、限制聚合）与 6 个测试类；写双语言键；接入 P050 builder；跑 §8 与 `r2Check`；实机项交 P147，未核对源不得写“已支持”。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.other.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；6 个测试类全绿、0 failed；缺模组降级用 fake/无类探测覆盖（不启客户端、不读存档、不写模组数据）；`rtsAutomation` 本包零旧 `com.gtnhrts.*`/`StockKey`/`ClickOp`、零 `System.out`；语言键双语言配对。**实机：未做**（真实客户端 TConstruct 冶炼炉、Railcraft 焦炉、NASA 工作台、Chisel 工业凿子、炼药锅、接水/容器与非法源降级由 P147 按 `04 K10` 记录实例/模组版本/步骤/证据；未核对项在 PR 标“未实机/未验证”）。

## 9. GitHub 交付
- 分支 `pkg/P053-recipe-other`（从含 P029/P050/P030 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-recipe): read Tinkers, Railcraft, NASA and special GT recipes`、`test(r2-recipe): cover optional-mod degradation and explicit limitations`；不 force push、不自行合并。
- PR 标题 `[P053] 匠魂/铁路/NASA/其他配方读取`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；正文按 `04 §5.2`：来源表/反射与 compileOnly 边界、各源字段/条件/工具/燃料规则、限制清单与 `available=false` 语义、测试输出、未实机、与 P052/P054/P066/P075/P147 接缝。

## 10. 红线与回执
- 红线：只写 §3；不改 C04/P005/P030/P050/P054/`api.*`/旧源码/构建/CI；不新增依赖/API/错误码/机器类型/配方表；不读世界/玩家/容器/背包/任务/账本；不写注册表/NBT/模组数据/文件；不执行/不点击/不开窗/不 `fill`/`drain`/不放置；不读 P051/P052 已有映射；不伪造动态/概率/工具/容器；不把未验证当已支持/不把缺模组当无配方；不猜字段/不过度反射；无缓存/静态可变/后台线程；不写团队/服务端。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；实机未做（附各源待核对项）；偏离（无/列表）；未解决（P054 对 8 个机器组的登记、`water.source` 站点来源、`gt.industrialcokeoven`/`gt.industrialchisel` 机器形态以实例核对、`controllerAnyOf` 无站点侧载体）；给后继：`OtherRecipeReader.readAll/readSource`、`OtherRecipeSource`、`OtherRecipeLayoutIndex.layoutOf`、`OtherRecipeLimitations`、`OtherSourceTable` 与限制键。
