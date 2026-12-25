# P051 · 工作台/熔炉/IC2/自定义工作台读取 — 交接

- 状态：**DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS · 已合入本地 `rewrite-v2` @ `48622b2`**（最终clean分支 `pkg/P051-recipe-vanilla @ d076555`，提交 `ea227c0`/`c262e00`/`d076555` 基于最新79e1be9；2026-12-25 10:02 总控复核合入；独立ASCII镜像在含P031/P141/P050/P104/P130/P016 ArchUnit最新主线实际运行 `compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 1m7s，**664 PASSED / 0 FAILED** = 纯测试577（既有，140套件bad0）+ r2Test87（既有66 + P05121：RecipeCatalogContract4/Crafting3/Furnace3/Ic2 2/Custom3/Boundary6；全部套件bad0）；与年糕定向21/21一致无回归。**总控裁决：接受为MC部分实现+caveat，但明确不宣称完整真机原版/IC2/custom覆盖**：McVanillaRecipeScanner反射fail-closed，自定义IRecipe动态输出一律INFO unsupported_dynamic_output不猜结果；NBT ItemStack反射stackKey跳过unreadable_input（未接P030 CanonicalNbt）；ore/通配/IC2真实字段仅最佳努力未验证；真实MC/IC2注册表扫描未跑（测试fixture/fake scanner，仅降级探针证明无客户端不崩）；furnace RecipeId格式vanilla:furnace/smelting/<16hex>本包自定（文档未冻结）；P054注册/P066/P073布局索引消费未接线；未实机/未打包/未改版本。无独立reviewer，仅总控复核)
- 分支 / worktree：`pkg/P051-recipe-vanilla` @ `.agents/worktrees/P051-recipe-vanilla`
- 基线：从 `rewrite-v2@f36da94` 新建并最终 rebase 到最新 `rewrite-v2@79e1be9`（含 P050/P031/P141 合入）
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增）

- `src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/vanilla/` **20 生产文件**：
  `package-info, RecipeReadContext, VanillaReadLimits, VanillaRecipeSnapshot, VanillaScanIssue, FuelCandidate, RawCraftingEntry, RawCustomEntry, RawFurnaceEntry, RawIc2Entry, RawIc2Output, CraftingGridLayout, CraftingGridLayoutIndex, VanillaRecipeDiagnostics, VanillaRecipeMapper, VanillaRecipeReadResult, VanillaRecipeReader, VanillaRecipeSource, VanillaRecipeScanner, McVanillaRecipeScanner`。
- `src/test/java/com/gtnhrts/rts/automation/recipe/vanilla/` **5 测试类**：`VanillaCraftingReadTest` 3、`VanillaFurnaceReadTest` 3、`Ic2ReadTest` 2、`CustomWorkbenchReadTest` 3、`VanillaRecipeBoundaryTest` 6；`src/test/java/com/gtnhrts/rts/automation/recipe/RecipeCatalogContractTest` 4；合计 **6 类 / 21 @Test**（无新增 pure test）。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.vanilla.lang`：各 **11 键**（`rts.automation.recipe.vanilla.diag.*`，同键/UTF-8 无 BOM）。
- 新增本交接 + README 证据。未改 API/P005/P030/P050/P054/构建/CI/旧源码/旧测试/其它语言/VERSION。

## 实现摘要

- **Context/Limits/Raw/Snapshot**：`RecipeReadContext(catalogId,revision,tick,RecipeModelLimits,VanillaReadLimits)`；`VanillaReadLimits.standard()=10000/64/4096` 全正；Raw 值不可变、RawCraftingEntry.Shape SHAPED/SHAPELESS 校验（shaped width/height1..3、slots=w*h；shapeless w/h=0），RawCustomEntry owner 去首尾空白+lowercase `[a-z0-9_.-]+`；RawIc2Entry 允许缺 duration/缺输出进入 mapper 以便显式诊断；Snapshot 不可变。
- **CraftingGridLayout/Index**：shaped 记录 layout `(recipeId,width,height,slotToInput)`，`slotToInput` 长度 w*h、`-1`空位、否则按行优先指向占用输入下标；shapeless 不产 layout；Index `layoutOf/all` 不可变并按 recipeId 排序，`equals/hashCode` 支持结果幂等比较。
- **Mapper**（纯 `@AnyThread`，用 P050 `RecipeCatalogBuilder/Normalizer/StableKeys`）：
  - `vanilla.crafting`：CRAFTING/crafting.table/duration0/fuelnull/flags空/minTier0/heat0/circuit-1/无controller/machineIds空；shaped 每占用格一个 `Ingredient`（替代集canonical排序去重、count1/CONSUME/10000/q=1/tool0）按行优先、layout记录；shapeless 每单位一个 Ingredient（不合并、id不含WxH），无layout；输出 PRIMARY chance10000。ID `vanilla:crafting/shaped/<W>x<H>/<16hex>`、`vanilla:crafting/shapeless/<16hex>`（占位 `_` 的 P050 contentKey 前16位）。
  - `vanilla.furnace`：SMELTING/vanilla.furnace/duration200/allowedMachineIds=[vanilla.furnace]/单输入CONSUME count1 q1/输出PRIMARY count=raw count chance10000；燃料候选去重取最大burnTicks、canonical排序、截断 maxFuelCandidates 并记 `fuel_truncated` WARN，仅 burn>=200 可用，按排序燃料列表与最小burn构成 `FuelSpec(minUnits=1,burnTicksPerUnit=min,residual=false)`；无合格燃料→不产熔炉配方+`fuel_unavailable` WARN；无 furnace entries 时不报 fuel；ID 约定 **`vanilla:furnace/smelting/<16hex>`**（见 caveat）。
  - `ic2`：仅 `macerator/compressor/extractor/ore_washer/centrifuge/metal_former/block_cutter`；MACHINE、`sourceId=ic2`、machineGroup=`ic2.<id>`、allowedMachineIds同样、minTier1/heat0/circuit-1/fuelnull；输入替代canonical排序去重、count=inputCount、CONSUME/10000/q=0；输出按原顺序：首个 chanceBp=10000 为 PRIMARY，否则首个为 PRIMARY（保留概率），其余 EXTRA；duration原值；未知机器 INFO `provider_unavailable`；缺时长/无输出/无替代/数量<=0 跳过并 WARN `missing_duration/empty_output/unreadable_input`；ID `ic2:<machineId>/<16hex>`；不产layout。
  - `custom.workbench`：mapper 支持 RawCustomEntry shaped/shapeless，CRAFTING/crafting.table/source custom.workbench/owner小写；ID **`custom_workbench:<owner>/<16hex>`**（shaped不插WxH）；shaped有layout，shapeless无；与 vanilla 独立 sourceId、不重复收录。
  - **诊断/限额**：issues 按 `(provider,messageKey)` 聚合，`args={count,[limit],sample}`（sample 稳定值最多3个排序逗号连接），severity 取最高；跳过/截断 WARN、provider_unavailable/未知机器 INFO、scan_failed/limit_exceeded ERROR；`maxRecipes` 在全部映射后按 recipeId 排序保留前缀并加 ERROR limit_exceeded（nodeKey vanilla）；`maxIssues` 组合 P050 builder 诊断后再截断并追加 ERROR limit_exceeded；所有诊断经 P050 排序、stageIndex=-1、code仅 `RTS-PLAN-002/010`（实际均002）。
  - 返回 `RecipeCatalog` + 只包含最终保留 recipes 的 `CraftingGridLayoutIndex`；无缓存/无静态可变；每调用新建摘要与对象。
- **Reader/Source/Scanner**：`VanillaRecipeScanner.scan(ctx)` 函数式端口；`VanillaRecipeReader.readAll/readProvider/sources`；`readProvider`/source.read 每次重新调用 scanner 不缓存；`sources` 返回固定4个 `RecipeSource`（vanilla.crafting/vanilla.furnace/ic2/custom.workbench），revision=ctx.revision；IC2 snapshot 出现 provider_unavailable 时 available=false，read 返回空目录+显式 INFO诊断（非“无配方”），`readAll` 同样跳过不可用 IC2 原始配方；provider过滤只保留该provider原始项/诊断。
- **VanillaRecipeDiagnostics**：复用 002/010；键前缀 `rts.automation.recipe.vanilla.diag.`，11 reason 均双语登记；args仅String/Integer；issue/diagnostic 工具。
- **McVanillaRecipeScanner**：不 import 任何 MC/Forge/IC2 类的只读反射适配；`Class.forName(...,false)` + 字段/方法 try/catch；CraftingManager `getRecipeList` 识别 ShapedRecipes/ShapelessRecipes/ShapedOreRecipe/ShapelessOreRecipe，FurnaceRecipes `getSmeltingList`，燃料遍历 `Item.itemRegistry`+meta子类调用 `TileEntityFurnace.getItemBurnTime`，IC2 尝试 `ic2.api.recipe.Recipes` 7 manager；每配方/每注册表项异常隔离，顶层失败 `scan_failed`。具体真实路径限制见下 Caveat。

## 验证证据（TEMP ASCII 镜像，最终基线 79e1be9）

- `.\gradlew.bat compileRtsAutomationJava --console=plain --no-watch-fs` → BUILD SUCCESSFUL（含 Forge/patched MC 编译与 Injection）。
- `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.vanilla.*" --tests "com.gtnhrts.rts.automation.recipe.RecipeCatalogContractTest" --console=plain --no-watch-fs` → BUILD SUCCESSFUL；**21/21 PASSED**（Crafting3/Furnace3/Ic2 2/Custom3/Boundary6/Contract4；0 failed/error/skipped）。
- `.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m40s**；纯测试 **577/577**（140类，未新增纯测）；`r2Test` **87/87**（27类 = 集成基线66 + P051 6类21）；总 **664/664 PASSED**。
- 语言键 en/zh各11、diff0；生产文件20、测试类6（5 vanilla + 1 contract）；静态：automation/vanilla import 零 MC/Forge/Gson/旧 `com.gtnhrts.*`/StockKey/ClickOp/文件IO/线程/墙钟/静态可变；`McVanillaRecipeScanner` 仅以字符串形式引用 MC/Forge/IC2 反射名（无 import）。

## Caveat / 未完成与实机

1. **真实 MC/IC2 注册表扫描未实机验证（BLOCKED_MC_TEST_HARNESS 先例）**：测试全部使用 fixture `VanillaRecipeSnapshot`/fake scanner，不启动客户端、不触碰真实 CraftingManager/FurnaceRecipes/OreDictionary/IC2 manager。`realScannerDegradesFailClosedWithoutInitializingClientOrWritingRegistries` 只证明真实反射扫描在无客户端时返回非空快照且 fail-closed 不崩，**不等于真实原版/IC2 配方已成功读取**。
2. **McVanillaRecipeScanner 为 fail-closed 部分实现**：
   - 自定义 `IRecipe` 静态产物：因需从任意自定义对象构造 `InventoryCrafting` 并调用 `getCraftingResult` 校验，当前真实 scanner **一律 fail-closed** 记为 INFO `unsupported_dynamic_output`（不伪造动态产物）；mapper/reader 对 `RawCustomEntry` 的静态 shaped/shapeless 映射已实现并有测试，但真实 MC 自定义发现待补/P147。
   - 带 NBT 的 `ItemStack` 当前在反射 `stackKey` 返回不可读（跳过 + `unreadable_input`），未调用 P030 `ItemKeyFactory/CanonicalNbt` 展开；wildcard meta/子类型/矿辞 List 展开仅实现常见反射形态，未实机验证。
   - IC2 真实字段名/概率换算/时长来源按公开 API 反射猜测（`getInputs/getOutput/getChance/getDuration`；缺 manager → INFO provider_unavailable；缺时长→missing_duration），未在 GTNH 实例验证。真实 GT5u/匠魂等其它模组配方不在本包。
   - 反射名以字符串出现于 `McVanillaRecipeScanner`（适配器必要，生产无 `net.minecraft` import）；若总控要求该文件零任何 MC 字符串，需要把反射异常处理再抽层或授权 MC import 白名单。
3. **RecipeId 约定补充**：P051 文档冻结 crafted/custom/IC2 的 `<16hex>` 规则但未给 furnace 精确模板；本实现采用 `vanilla:furnace/smelting/<16hex>`（占位 `vanilla:furnace/smelting/_`）。若总控/后继有不同冻结格式需统一调整并更新 P050 contentKey 期望。
4. **P054/P066/P073 接线未做**：本包仅返回 machineGroup `crafting.table/vanilla.furnace/ic2.<machine>` 与 `CraftingGridLayoutIndex`；P054 尚未登记这些 MachineSpec、P066/P073 尚未消费布局索引，按包说明记 NEED_SHARED_CHANGE 给后继；未私改 P054。P051 的 `RawCustomEntry.ownerId` 限定 `[a-z0-9_.-]+`（不含冒号以符合 P005 RecipeId），真实自定义 mod owner 若含冒号需映射。
5. 未实机、未打包、未递增版本；无独立 reviewer。后继 P147 实机步骤：放置箱子/工作台/熔炉/IC2 基础机器/自定义工作台→记录实例/版本/存档→比对 `VanillaRecipeReader.sources/available`、crafting shaped/shapeless 布局、熔炉燃料列表与 IC2 映射，失败项保留诊断。

## 回执

```text
P051 recipe-vanilla 回执（年糕）
- 结论：DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS（映射/读取器/契约测试完成；真实 MC/IC2 扫描与自定义静态产物发现待实机/补强）
- 写集：vanilla 20 生产 + 6 测试类21 @Test + 双语各11键 + 交接/README；严格§3，未改其它文件
- 验证：compileRtsAutomationJava 成功；定向 r2Test 21/21 PASSED；整树 r2Check on 79e1be9 BUILD SUCCESSFUL 1m40s，纯577/577（140类）+r2Test87/87（27类）=总664/664
- 实机：未做/未打包/未递增版本；无独立reviewer
- 偏离/缺口：furnace RecipeId格式自定; 自定义IRecipe真实扫描fail-closed INFO；NBT/ore/IC2真实路径仅反射最佳努力；P054/P066/P073接线未做；详见Caveat
```

## 给后继

- **P052/P053**：按同样 `Raw*`/`VanillaRecipeSnapshot`/`VanillaRecipeMapper` 结构接自己的 provider，不复制 P050 归一/摘要；`VanillaRecipeReader` 可扩展 sourceId，但要保持 sourceId↔配方一致与可用性语义。
- **P054**：登记 `crafting.table`、`vanilla.furnace`、`ic2.{macerator,compressor,extractor,ore_washer,centrifuge,metal_former,block_cutter}` 的 MachineSpec；P066/P073 以 `CraftingGridLayoutIndex.layoutOf(recipeId)` 摆固定网格，禁止从 flat inputs 猜格。
- **P147 实机**：按上 Caveat5 记录客户端/版本/存档/诊断；重点补齐 custom IRecipe 静态校验、P030 NBT/矿辞展开与 IC2 字段适配。
