# P053 · 匠魂/铁路/NASA/其他配方读取 — 交接（整改后）

- 状态：**DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS · 已合入本地 `rewrite-v2` @ `54d1ceb`**（最终clean分支 `pkg/P053-recipe-other @ 432dc9c`，基于最新5a12c6e/代码05b2b53；原链5ceeecc/c07433e/740ec73保留，整改追加 c7c84fe feat实现四源提取/89d0ccd test/143aa29 docs，再merge主线c08badd/c8027f4+docs432dc9c；2026-12-25 11:42 总控复核合入；最新ASCII镜像实际 `compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 3m9s，**946 PASSED/0 FAILED** = 纯测试696（既有，166套件bad0，P016 ArchUnit/语言/源码守卫全绿）+ r2Test250（既有225+P05325：Tinkers4/Railcraft3/GtSpecial4/Nasa4/Water3/Boundary7；全部套件bad0）；与年糕25/25、其基线696+250一致无回归。diff32路径=automation.recipe.other22生产+src/test6类25+en/zh lang各22键+docs2，未改API/build/旧源。**总控复核验收整改**：前轮四源probe-only阻断已关闭——water.fill/Railcraft/NASA/Tinkers均经统一ReflectivePort/默认ReflectionPort（Class.forName(false)/declared field/method只读）实现实际枚举/读取/构造Raw路径，无extraction_unverified无条件；测试以FakePort结构走真实 `new OtherRecipeReader(new McOtherRecipeScanner(fakePort)).readSource(...)`→Mapper→P050全链，正常产出（water 1、Railcraft煤→焦炭+creosote1800、NASA Tier1 3x3、Tinkers冶炼144mB/合金216mB/浇铸3项），缺类provider_unavailable/缺成员api_mismatch/非水未注册等跳过诊断三态；GT特殊四映射同样过端口/FakePort正常产出。**裁决接受为部分覆盖+未实机**：无真实模组JAR/客户端，默认ReflectionPort的具体类名/成员/字段/类型假设（water FluidContainerRegistry#fluidContainers+getContainerForFilledItem；Railcraft RailcraftCraftingManager#cokeOven List+getInput/getOutput/getFluidOutput/getCookTime；NASA RecipeUtil#nasaWorkbenchRecipes List+getTier/getInput/getOutput9格；Tinkers Smeltery#smelteryRecipes/#alloyRecipes/#castingRecipes形状；GT字段部分限制）未实机验证，真实不符会显式unavailable/WARN不伪造；Tinkers fuel lava1000为冻结表值、P030 NBT/矿辞/通配未接、非CONVERT等映射规则以契约原实现/披露为准；P054未登记8机器组、P055/P057/P060/P066/P075未接；其余偏离Snapshot第4组件statuses、layoutHints Map<String,String>、verification String、limitations全量13每active源一次INFO、非CONSUME raw chanceCode须0、Mapper源级语义依赖Scanner/fixture均已披露；未实机/未打包/无独立reviewer仅总控复核)
- 分支 / worktree：`pkg/P053-recipe-other` @ `.agents/worktrees/P053-recipe-other`
- 历史：从 `22e4dfd` 新建；原交付 `740ec73` 被山楂裁决为 WIP（四源仅 probe）。**未改写原提交历史**，追加整改提交并 merge 最新主线：
  - 原链：`5ceeecc` feat → `c07433e` test → `740ec73` docs
  - 整改追加：`c7c84fe feat(r2-recipe): implement reflective water, Railcraft, NASA and Tinkers extraction` → `89d0ccd test(r2-recipe): verify normal extraction and missing class or member states via injected port` → 本 docs commit
  - 同步主线：merge `rewrite-v2@05b2b53`（含 P079、P125/P117/P106 等；merge 保留原提交历史）→ merge commit `c08badd` → docs `143aa29` → 再 merge 最新 docs tip `rewrite-v2@5a12c6e`（代码同 `05b2b53`，仅进度文档）→ merge commit `c8027f4`（最终 HEAD；工作树 clean）。
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增；整改仅修改本包已有文件）

- `src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/other/` **22 生产文件**（未增文件）：
  `package-info, OtherReadContext, OtherReadLimits, OtherSourceTable, OtherSourceStatus, OtherRecipeSnapshot, OtherScanIssue, OtherRawRecipe, OtherRawInput, OtherRawOutput, OtherLimitation, OtherRecipeLimitations, OtherChanceCodec, OtherRecipeLayout, OtherRecipeLayoutIndex, OtherRecipeDiagnostics, OtherRecipeMapper, OtherRecipeReadResult, OtherRecipeReader, OtherRecipeSource, OtherRecipeScanner, McOtherRecipeScanner`。
- `src/test/java/com/gtnhrts/rts/automation/recipe/other/` **6 测试类 / 25 @Test**：
  `TinkersSmelteryReadTest` 4、`RailcraftCokeOvenReadTest` 3、`GtSpecialMapsReadTest` 4、`NasaWorkbenchReadTest` 4、`WaterFillReadTest` 3、`OtherRecipeBoundaryTest` 7。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.other.lang`：各 **22 键**（同键、UTF-8 无 BOM）。
- 本交接 + README（整改更新）。未改 API/P005/P030/P050/P054/P051/P052/P056/构建/CI/旧源码/旧测试/其它语言/VERSION。

## 整改核心：可测试的真实提取路径

### ReflectivePort（包内桥/适配器端口，位于 `McOtherRecipeScanner`）

- `McOtherRecipeScanner()` 默认使用 `ReflectionPort`（只读反射实现 `ReflectivePort`）；`McOtherRecipeScanner(ReflectivePort)` 供测试注入 `FakePort` 结构。全部 8 源（含 GT 四特殊映射）的提取逻辑都只经该端口读取 registry/recipe 对象，**不是预造 Raw 直接喂 Mapper**；测试走 `McOtherRecipeScanner(port).scan/readSource → OtherRawRecipe → OtherRecipeMapper → P050 Catalog` 全链路。
- `ReflectivePort` 方法：`probe(class#member)` → `Probe.OK/MISSING_CLASS/MISSING_MEMBER`；`staticField`；`inspectField`；`invoke`；`invokeStatic`；`itemKey`；`itemCount`；`fluidKey`；`fluidAmount`；`isEmptyStack`。
- `ReflectionPort`：`Class.forName(name,false,loader)`、declared field/method 探测与反射读写；不写状态、不调用 fill/drain/add/remove/点击/开窗；NBT tag 非空返回 null（不猜键）；无 MC/模组/GT import，无新增依赖/构建改动。
- 三态：① `probe` 缺 class → `OtherSourceStatus.unavailable(reason=provider_unavailable,verification=unverified)` + WARN `provider_unavailable`；② class 在但 required member 缺失 → unavailable `api_mismatch` + WARN `api_mismatch`；③ required 全过 → 调用真实提取逻辑；registry 静态字段不存在/类型不符等顶层签名问题→WARN `api_mismatch` unavailable；逐条 recipe 异常只跳过该条并聚合 WARN；正常返回 `available=true, verification="reflection"`。正常读取即使 0 条也返回 available（空目录≠不可用）。

### 8 源提取实现（与 `OtherSourceTable.requiredTargets` 对应）

1. **water.fill**（`OtherSourceTable` required：`net.minecraftforge.fluids.FluidContainerRegistry`、`#fluidContainers`、`#getContainerForFilledItem`；ApiMode=REFLECTION）
   - 读 `FluidContainerRegistry#fluidContainers`（Map：已装容器栈→FluidStack）→逐条只读枚举；`getContainerForFilledItem(filledStack)` 只读取得空容器（不调用 fill/drain）。
   - fluidKey 为 `water`（或 `*:water`）、容量 `fluidAmount>0`、filled/empty ItemKey 均可读且不同：产出 `OtherRawRecipe(water.fill, water.source, CUSTOM)`：输入空容器 `CONSUME count1 chance0 batchQuantum1`（不消耗任何流体/水；无水输入）、输出满水容器 `PRIMARY count1 chance0`、duration0、fuel=null、allowedIds `water.source`、formed=false；hints `emptyContainer/filledContainer/containedFluidMb`。
   - 非水→WARN `not_water`（sample=fluid canonical）跳过；容量<=0/无法解析容器→WARN `unregistered_container`（sample=fluidContainers#i）跳过；无任何水容器→available 空目录 + 已发布限制 `water.infinite_source`/`water.non_water_container`。
2. **railcraft.coke_oven**（required：`mods.railcraft.common.util.crafting.RailcraftCraftingManager`、`#cokeOven`、`mods.railcraft.common.carts.ICokeOvenRecipe#getInput/#getOutput/#getFluidOutput/#getCookTime`；ApiMode 标 COMPILE_ONLY，实现仅反射探测）
   - 读静态 `RailcraftCraftingManager#cokeOven` 列表；每条调用 `getInput/getOutput/getFluidOutput/getCookTime`：输入物品→`CONSUME count=stackCount chance0 batchQuantum1`；输出物品 `PRIMARY` 必得 chance10000bp；`getFluidOutput` 非空→流体 `EXTRA` 必得 mB 原值；`getCookTime` 必须 Number>0→duration，否则 WARN `missing_duration` 跳过；空/不可读输入→WARN `unreadable_input`；item count<=0→`empty_output`。条件 railcraft.coke_oven minTier0 formed=true maintenance=false fuel=null flags空；不生成满桶直灌/装罐配方（限制 `railcraft.full_bucket_fill`/`railcraft.canning`）。
3. **nasa.workbench**（required：`micdoodle8.mods.galacticraft.core.util.RecipeUtil`、`#nasaWorkbenchRecipes`、`micdoodle8.mods.galacticraft.core.recipe.NasaWorkbenchRecipe#getTier/#getInput/#getOutput`；ApiMode=REFLECTION）
   - 读 `RecipeUtil#nasaWorkbenchRecipes` 列表；每条 `getTier`：非 Number→WARN `unverified` 跳过；Tier≠1（Tier-2+）不发布，仅保留 `nasa.tier2_plus` 限制；Tier1 取 9 格 `getInput`（List/Object[]，null/空栈视为空格）与 `getOutput`。
   - 输入按 3×3 行优先，仅非空格生成 `CONSUME count=stackCount chance0 batchQuantum1`（空格不入 inputs），生成 hints `gridWidth=3,gridHeight=3,slotToInput`（空格=-1，占用格=输入下标）；`getInput` 非列表/长度≠9/空输入/null 输出→WARN `non_static_output` 跳过；非空栈不可读→WARN `unreadable_input`；输出 count<=0→`empty_output`。duration0、fuel=null、kind=CUSTOM、group nasa.workbench、conditions allowed nasa.workbench formed=false maint=false；动态/随机/未验证输出不发布。
4. **tinkers.smeltery**（required：`tconstruct.library.crafting.Smeltery`、`#smelteryRecipes`、`#alloyRecipes`、`#castingRecipes`；ApiMode=REFLECTION）
   - **冶炼**：`smelteryRecipes` Map 逐条枚举（key 单栈 / List/Object[] 多输入；元素为 List 视为该槽替代集）：每输入物品→`CONSUME count=stackCount chance0 batchQuantum1`，value FluidStack→`PRIMARY` 流体 mB 原值；不可读/量<=0→WARN `unreadable_input` 跳过。
   - **合金**：`alloyRecipes` 列表；每条 `getResult`（回退 `getOutput`）取流体产物，`getInputs`（回退 `getFluidInputs`/字段 `inputs`）逐流体栈取 mB（必须 >0）→多个 `CONSUME` 流体 Ingredient（保序，batchQuantum1）→`PRIMARY` 流体结果 mB。
   - **浇铸**：`castingRecipes` 列表；每条 `getInput` FluidStack（熔融 mB）+`getCast` ItemStack（铸模→`CATALYST count0 chance0 batch0 toolUses0`，不消耗）+`getOutput` ItemStack（`PRIMARY` count=itemCount）→hints `castInput` 指向铸模 canonical；缺字段/不可读→WARN `unreadable_input`，输出 count<=0→`empty_output`。
   - 全部 kind=SMELTERY、source/group `tinkers.smeltery`、duration0、allowedIds `tinkers.smeltery`、formed=true maintenance=false；fuel 冻结 `FuelSpec(anyOfItems=[], anyOfFluids=[minecraft:lava], minUnitsPerBatch=1, burnTicksPerUnit=1000, residualAllowed=false)`（测试/本包冻结表值，非真实模组公式验证）；限制 `tinkers.tool_station`/`tinkers.part_assembly`/`tinkers.infitool_assembly`。
5. **GT 四特殊映射**（保留原部分反射并迁到端口）：`RecipeMap#ALL_RECIPE_MAPS` 中 `gt.recipe.cokeoven`/`gt.recipe.industrialcokeoven`/`gt.recipe.industrialchisel`/`gt.recipe.cauldron`；缺 map→WARN `source_unavailable` unavailable；逐 GTRecipe 字段经 `ReflectivePort` 读 `mInputs/mOutputs/mFluidInputs/mFluidOutputs/mInputChances/.../mSpecialItems/mDuration/mEUt`；Chisel 特殊工具`mSpecialItems`非空→WARN `tool_semantics_unverified` 跳过；非 chisel 特殊项作 CATALYST；`mAltFluidInputs`非空→WARN `unverified` 跳过；条件按源硬编码（cokeoven minTier0 formedtrue maintfalse；industrial/chisel 按 EU/t 档位，industrial formedtrue mainttrue、chisel group gt.industrialchisel formedfalse maintfalse；cauldron minTier0 duration>=0 formedfalse）；NBT 栈/tag→`unreadable_input`。

### 纯模型/Mapper/Reader（保留，整改未改语义，仅表 probe 目标同步）

- `OtherReadContext/Limits`（2000/20000/64/16/64）；`OtherRawRecipe/Input/Output/Limitation/ScanIssue` 不可变纯值；`OtherChanceCodec` 0→10000bp、1..10000原值、越界拒；`OtherSourceTable` 8 源冻结（本次将 probe/required 目标更新为上述真实提取所用 class#member）；`OtherRecipeLimitations` 13 条冻结限制（active source 每源一次 INFO `limitations` 聚合诊断，result.limitations 全量13）。
- `OtherRecipeMapper.map(ctx,snapshot)` 纯逻辑：按 sourceId 排序、raw 保 source 内原序；不可用源跳过并显式诊断；verification=`"verified"` 才发布否则 WARN `unverified`；输入/输出计数/替代/chance/PRIMARY<=1/条件/时长（railcraft 与 gt.* 除 cauldron 要求 >0；cauldron>=0）校验；`OtherChanceCodec`；`anyOf` 各自 canonical 去重；layoutHints 解析/未知键或越界→`unverified` 跳过；ID `<prefix>/<16hex>`（prefix tinkers:smeltery/railcraft:coke_oven/gt:cokeoven/gt:industrialcokeoven/nasa:workbench/chisel:industrial/cauldron:wash/water:fill）；P050 Builder 归一/去重/冲突拒绝/排序；每源/总量/输入/替代/诊断限额（per-source/total 整组不发布+ERROR limit_exceeded；maxInputs/maxAlternatives 单条 WARN limit_exceeded；maxIssues 同时约束 issues 与合并诊断）；issues 按 `(sourceId,messageKey,args)` 聚合/排序；diagnostics 仅 RTS-PLAN-002、stage -1、nodeKey=sourceId、args String/Integer；layouts 仅最终目录 recipeId；layoutIndex 不可变、layoutOf/all排序、重复 IAE、equals/hashCode。
- `OtherRecipeReader.readAll/readSource/sources`：readSource 只接受 8 已知源（否则 IAE）；每次重扫无缓存；过滤该源 raw/status/issues（无 status 时合成 unavailable `provider_unavailable` 显式诊断）；sources 固定 8 `OtherRecipeSource(revision=ctx.revision, available=本次 status)`；不可用源 `read()` 空目录+显式诊断。

## 验证证据（最终代码树基线 `05b2b53` = 最新 `5a12c6e` 代码树，含 P079）

- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.other.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 40s**；**25/25 PASSED**（Tinkers4/Railcraft3/GtSpecial4/Nasa4/Water3/Boundary7；0 failed/error/skipped）。
  - 其中新增的真实提取适配器测试（均注入 `FakePort` 走 `McOtherRecipeScanner(port).readSource → 提取 → OtherRawRecipe → OtherRecipeMapper → P050`）：
    - `WaterFillReadTest.reflectiveExtractionReadsWaterContainersAndHonoursMissingThreeStates`：正常→1 水容器配方（含 not_water/unregistered_container 跳过）、缺 class→provider_unavailable、缺 member→api_mismatch。
    - `RailcraftCokeOvenReadTest.reflectiveExtractionReadsCokeOvenListAndDegradesOnMissingClassOrMember`：正常→煤→焦炭+杂酚油（cookTime1800），cookTime0→missing_duration、null 输入→unreadable_input；缺 class/member 三态。
    - `NasaWorkbenchReadTest.reflectiveExtractionReadsTier1RecipesSkipsTier2AndDynamicAndHonoursMissingStates`：正常 Tier1→3×3 slotToInput `[0,1,-1,2,3,-1,4,5,6]` 1 配方；Tier2 跳过、dynamic→non_static_output；缺 class/member 三态。
    - `TinkersSmelteryReadTest.reflectiveExtractionReadsSmeltingAlloyAndCastingFromRegistryAndHonoursMissingThreeStates`：正常→冶炼(144mB)/合金(216mB)/浇铸(铸模 CATALYST+castInput)3 配方，fuel=lava 1000；缺 class/member 三态。
    - `GtSpecialMapsReadTest.reflectiveGtSpecialMapExtractionReadsFourMapsThroughTheSamePort`：正常→GT 四特殊 map 各 1 配方（coke/industrial/chisel/cauldron）条件/时长/档位。
- 合并 P079 后整树：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m 18s**；纯测试 **696/696 PASSED**（166 纯 XML 套件 bad0）；`r2Test` **250/250 PASSED**（57 类 = 集成基线 225 + P053 25）；总 **946/946 PASSED**。
- 语言 en/zh 各 **22** 键 diff0；生产22/测试6类；`other` 生产 import 仅 `api.*`/`autocore.recipe.model`/JDK；无 MC/GT/模组/Gson/旧`com.gtnhrts.*`/StockKey/ClickOp/IO/线程/墙钟/System.out；无静态可变/缓存。

## Caveat / 未验证与偏离（整改后）

1. **真实模组提取仍未实机（BLOCKED_MC_TEST_HARNESS）；正常读取由 FakePort 结构验证而非真实 JAR**：25 项测试中新增 5 项通过测试注入 `FakePort`（Map 结构模拟 registry/recipe 对象与 item/fluid 栈）驱动实际 `McOtherRecipeScanner` 提取逻辑，证明“探测成功→正常读取→OtherRawRecipe→Mapper→P050”路径存在且可工作；但默认 `ReflectionPort` 对真实 Tinkers/Railcraft/NASA/GT/Forge 类的字段/方法/类型签名未在游戏或真实模组依赖上验证。`realOptionalModScannerSmokeFailsClosedWithoutThrowing` 仅证明真实反射默认路径不抛异常并返回有界快照；真实客户端/存档/模组版本按 P147 实机记录，若真实类名/成员/字段与下列假设不符将显式 unavailable provider_unavailable/api_mismatch 或逐条 unreadable_input，不伪造配方。
2. **四源真实 API 反射目标假设（未核对目标 JAR；如不符需按 P147 校正 table/提取器）**：
   - water.fill：假设 Forge `FluidContainerRegistry#fluidContainers` 为 Map（已装容器→FluidStack）且静态 `getContainerForFilledItem(filledStack)` 返回空容器；流体名判水用 `water`/`*:water`；未接 GTUtility 只读查询备用路径；若 map 语义相反（容器→?) 或方法名不同则可能空/不可用。禁止 fill/drain。
   - railcraft：假设 `mods.railcraft.common.util.crafting.RailcraftCraftingManager#cokeOven` 为 List，条目实现 `getInput/getOutput/getFluidOutput/getCookTime`；实际 Railcraft 包名/注册表字段/条目接口名可能不同；`getFluidOutput` 可空已支持；未生成桶/装罐。
   - nasa：假设 `micdoodle8.mods.galacticraft.core.util.RecipeUtil#nasaWorkbenchRecipes` List，条目 `getTier/getInput/getOutput`，getInput 为 9 格 List/Object[]；真实 Galacticraft 表名/条目形状/Tier 表达/动态配方判定可能不同；动态输出用形状/null 检测并报 `non_static_output`，未调用真实动态方法；Tier2+ 仅以 tier!=1 跳过并保留限制。
   - tinkers：假设 `tconstruct.library.crafting.Smeltery#smelteryRecipes` Map（key 单栈/多栈/槽替代 List→FluidStack）、`#alloyRecipes` List（getResult/getInputs 或字段 inputs，流体栈带 mB）、`#castingRecipes` List（getInput 熔融流体/getCast 铸模/getOutput 产物）；真实 TConstruct 1.7.10 这些注册表的字段名/元素形状/合金输入表达（可能为流体名/固定量）可能不同；全部假设字段缺失会 api_mismatch 不可用，条目缺方法/栈不可读则 WARN 跳过；浇铸已实现假设结构，不宣称真实 TConstruct 浇铸签名已验证。Tinkers 燃料 `lava minUnits1/burnTicksPerUnit1000/residualfalse` 是本包冻结表值，未从模组校验。
   - GT 四特殊映射：同前，`RecipeMap.ALL_RECIPE_MAPS`/GTRecipe 字段假设未实机；`mAltFluidInputs` 非空→`unverified` 跳过；chisel 特殊工具→`tool_semantics_unverified` 跳过；非 chisel 特殊项→CATALYST；热值/洁净/电路/特殊槽未完整解析；NBT/矿号通配未接 P030；item/fluid 只取 registry名+meta / fluid.name+amount；GT 条件/档位按硬编码 EU/t 表。
3. **接口/类型偏离**：
   - `OtherRecipeSnapshot` 增加第4组件 `statuses`（3参便捷构造默认空 statuses）——文档快照字段仅 observedAtTick,sources,issues；为使 Mapper 纯函数取得每源 available/reason/apiMode/verification 的扩展，需总控确认。
   - `OtherRawRecipe.layoutHints` 类型采用 `Map<String,String>`（约定键 gridWidth/gridHeight/slotToInput/toolInput/castInput/controllerSlot/emptyContainer/filledContainer/containedFluidMb；物品值为 ItemKey.canonical 或十进制整数），`verification` 为 String `"verified"`；文档未冻结具体类型。
   - `OtherRawRecipe` 构造器不校验 source-specific kind/machineGroup/fuel/conditions 语义，Mapper 通用校验+源级 duration；Scanner/fixtures负责合理填充（真实 Scanner 构造时已按源设置）。
   - `OtherSourceTable.Entry` 的 probe/required 目标已更新为上述提取实现所用 class#member 假设；Railcraft apiMode 仍标 COMPILE_ONLY 但实现仅反射（无 compileOnly 依赖/新增依赖）。`ReflectivePort`/`FakePort` 为嵌套端口/测试桩，未新增顶层文件/API。
4. **限制/诊断细节**：`OtherRecipeReadResult.limitations` 始终全量13条（含不活跃源），诊断只为 active source 每源发一次 `limitations` INFO `{count}`；限制项含 tinkers3/railcraft2/nasa1/chisel2/cauldron1/water2/gt2。`available=false` 且 reason 空时用 `provider_unavailable`；scanner 只发语言已登记 reason（22 键）。非 CONSUME raw chanceCode 必须0；Tinkers duration固定0；chance0→10000。
5. **未接后继**：P054 尚未登记 8 机器组（tinkers.smeltery/railcraft.coke_oven/gt.cokeoven/gt.industrialcokeoven/gt.industrialchisel/cauldron/water.source/nasa.workbench）；P055/P057/P060/P066/P075、water.source 站点来源、概率/工具耐久/燃料规划/回收购物单均未接；P053 不重复 P051/P052 通用映射；无独立 reviewer（仅山楂复核）；未实机/未打包/未递增版本。

## 回执

```text
P053 recipe-other 整改回执（年糕，追加提交不改写原历史；非DONE，待山楂复核）
- 整改前：740ec73 被裁 WIP（四源 probe-only）
- 追加提交：c7c84fe feat(r2-recipe): implement reflective water, Railcraft, NASA and Tinkers extraction；89d0ccd test(r2-recipe): verify normal extraction and missing class or member states via injected port；docs 143aa29；merge 05b2b53/c08badd 与 docs tip 5a12c6e/c8027f4（最终 HEAD）保留原历史
- 整改：McOtherRecipeScanner.ReflectivePort/ReflectionPort/FakePort注入；water.fill/Railcraft/NASA/Tinkers 8源真实提取实现（registry枚举→校验→OtherRawRecipe→Mapper→P050），缺类provider_unavailable/缺成员api_mismatch/正常available三态；GT四特殊保留并端口化
- 写集：22生产（未增文件）+6测试类25 @Test（Tinkers4/Railcraft3/GtSpecial4/Nasa4/Water3/Boundary7）+双语各22键+交接/README；严格§3
- 验证：定向 r2Test other.* 25/25 PASSED（40s）；合并05b2b53后整树 r2Check BUILD SUCCESSFUL 2m18s；纯696/696（166类bad0）+r2Test250/250（57类）=总946/946；语言diff0；静态红线0命中
- 实机：未做（真实模型JAR/字段签名未验证）；未打包/未递增版本/无独立reviewer
- 仍存caveat：ReflectionPort真实API字段/方法名为假设（water Forge fluidContainers/getContainerForFilledItem；Railcraft RailcraftCraftingManager.cokeOven/ICokeOvenRecipe getters；NASA RecipeUtil.nasaWorkbenchRecipes/getTier/getInput/getOutput；Tinkers Smeltery smelteryRecipes/alloyRecipes/castingRecipes及条目形状；GT同前部分）；FakePort结构测试证明提取正常路径但非真实JAR；Snapshot+statuses第4组件/layoutHints Map<String,String>/SourceTable目标近似/limitations全量13；P054/P057/P060/P066/P075未接
```

## 给后继

- **P054 machine-catalog**：登记上述8机器组 MachineSpec；`result.statuses`/`OtherSourceTable` 为键源；未登记由 P057 报 `RTS-PLAN-004`，不因站点缺失丢配方。
- **P057/P060/P066/P075/P085**：消费 `OtherRecipeReadResult.catalog`（P050）、`layouts.layoutOf(recipeId)`、`limitations`；方向/回收/概率/工具耐久/燃料/成本分别由 P056/P060/P061 处理；不可用源按 status/诊断传播，不当“无配方”。
- **P147 实机**：按 `04 K10` 记录实例/模组版本/步骤/证据；重点核对并修正上述真实类名/字段/方法/类型/条目形状（先 water/Railcraft/NASA/Tinkers 四源，再 GT 特殊字段）；未核对前真实 ReflectionPort 可能显式 unavailable，不宣称真实支持；实机通过后补更多真实栈/容器/动态输出测试。
