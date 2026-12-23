# P052 · GT5u 单方块/多方块配方读取

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P052 · GT5u 单方块/多方块配方读取（电路/流体/特殊槽/概率/机器条件/布局；只读读取器） |
| 模块 / 源集 | `automation` / `rtsAutomation`（GT5u 适配；scanner+mapper；无头测试 `r2Test`；类型取 C04/P005/P050） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W3 / W3-A / 52（与 P051 并行；写集不交） |
| 前置 / 后继 | P029、P050（并依赖 P030 身份/规范化、P004/P005 类型）；后继 P053（同契约读取器）、P054（机器组/站点）、P055（多方块拓扑）、P056/P057/P058/P060（规划/量子/概率/燃料）、P064（计划服务）、P066（机器动作）、P076/P110/P116 |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/gt/**`、`src/test/java/com/gtnhrts/rts/automation/recipe/gt/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.gt.lang`；修改：无 |
| 完成后状态 | 只读扫描 GT5u 已注册加工映射 → `RecipeCatalog`：物品/流体输入输出、概率（含概率输入）、电路配置、特殊槽、时长/EU/t、机器条件（电压档/炉温/洁净/维护/成型）与布局索引；装配线读真实 AL 列表；fake/隐藏/跳过/排除映射显式策略；不支持/超限/读取失败显式诊断；不读世界/不执行 |
| 引用不重定义 | C04/P005 `Recipe/RecipeId/RecipeKind/RecipeFlag/Ingredient/IngredientUse/OutputSpec/OutputRole/RecipeConditions/FuelSpec/RecipeCatalog/RecipeSource/PlanDiagnostic`；C02 `ItemKey/FluidKey`；P050 `RecipeCatalogBuilder/RecipeStableKeys/RecipeModelLimits`；P030 身份；不新增 API/错误码/机器类型 |

## 1. 四层边界
- **做什么**：只读遍历 GT5u 已注册配方映射（`RecipeMap.ALL_RECIPE_MAPS`，含 `gt.recipe.*`、`bw.recipe.*`、`gtnhlanth.recipe.*` 等注册项）与装配线真实配方列表，读取 `GTRecipe` 物品/流体/替代流体/输入输出概率/特殊槽/`mSpecialValue`/`mEUt`/`mDuration`/使能与可见位 → 不可变 `GtRecipeSnapshot`；`GtRecipeMapper` 按 C04 归一为 `Recipe`，经 P050 构建 `RecipeCatalog`，合成 `RecipeId`，生成 `GtRecipeLayoutIndex` 与聚合诊断。
- **不做什么**：不读世界/玩家/方块/容器/背包/任务/账本；不写注册表/`ItemStack`/NBT/配方表；不执行/不点击/不打开 GUI；不登记 `MachineSpec`/站点/端口（P054/P055）；不做规划/替代分配/量子/概率消耗/燃料备料（P056–P060）；不读原版/IC2（P051）与匠魂/铁路/NASA/Chisel/焦炉/炼药锅/接水（P053）；不读 `gt.recipe.fakeAssemblylineProcess` 视觉镜像；不用显示名/旧 `GtRecipeReader`/`StockKey`；不缓存/不持久化；不写团队/服务端。
- **以什么形式 / 做到什么程度**：`McGtRecipeScanner` 是唯一 GT/MC 适配类（只读、反射处 `try/catch`）；`GtRecipeMapper`/`GtRecipeReader`/`GtRecipeLayout*` 不 import GT/MC，只消费快照+API+P050 值；每映射/每配方失败隔离为诊断；5 个 fixture/无头测试类 + 无头真实 GT 注册表扫描（GT5u 在 dev classpath，不启客户端）；真实客户端中配方/上限/概率形态与 NEI 对照、AL/CAL/BioVat/多方块实际执行按 P147 实机记录。

## 2. 上下文（只读）
- `C04 §2/§5/§6/§7`（配方/量子/概率/条件、`RTS-PLAN-002/008/009/010/013/014`、P051–P053 接缝、边界表）、`02 §8`、`04 §3.2/§4`、`09` ADR-08/17、`index/packages.csv` P052 行、`08` U13（真实 GT 索引规模/表名/概率形态/上限需实例核对）；P050 模型/稳定键/目录、P030 身份、P004/P005 类型、P001 `r2Test` 配置；不读旧 `GtRecipeReader` 源码。
- 接缝：单一 `RecipeSource`（`sourceId=gt.recipe`，`available`=GT 映射与电路表可读）；`machineGroup=gt.<mapKey>`（`mapKey`=映射 unlocalized 名去 `gt.recipe.`/`bw.recipe.`/`gtnhlanth.recipe.` 前缀、小写、非 `[a-z0-9]`→`_`、合并连续 `_`；不同映射撞键→两组都不发布 + `map_key_collision`）；配方 `sourceId` 恒为 `gt.recipe`。P054 以同键登记 GT 单方块/多方块 `MachineSpec`；P054 未登记的组配方仍入目录，由 P057 报 `RTS-PLAN-004`（站点缺口），不因站点缺登记丢配方。装配线 `machineGroup=gt.assemblyline`；`gt.recipe.cokeoven`/`gt.recipe.industrialcokeoven`/`gt.recipe.cauldron`/`gt.recipe.industrialchisel` 归 P053，本包不读。

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/gt/
  GtReadContext.java GtReadLimits.java GtRecipeSnapshot.java GtScanIssue.java GtRawRecipe.java
  GtRawItemStack.java GtRawFluidStack.java GtRawSpecialSlot.java GtMapScan.java GtMapPolicy.java
  GtMachineGroupTable.java GtSpecialSlotRule.java GtCircuitTable.java GtChanceCodec.java GtVoltageTierTable.java
  GtRecipeLayout.java GtRecipeLayoutIndex.java GtRecipeDiagnostics.java GtRecipeMapper.java GtRecipeReadResult.java
  GtRecipeReader.java GtRecipeSource.java GtRecipeScanner.java McGtRecipeScanner.java package-info.java
src/test/java/com/gtnhrts/rts/automation/recipe/gt/
  GtRecipeReadTest.java GtCircuitFluidTest.java GtProbabilityConditionTest.java GtAssemblylineTest.java GtRecipeBoundaryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.recipe.gt.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.recipe.gt.lang
```
- 语言片段只含 `rts.automation.recipe.gt.*` 键，双语言同键、UTF-8 无 BOM；不改其它 `rtslang/*.lang`/旧语言/配置/文档；禁止改 `build.gradle.kts`/P005/P030/P050/`api.*`/旧源码/CI，禁止非只读 GT 访问、旧 `com.gtnhrts.*`/`StockKey`、新增错误码/API/机器类型/配方表。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.automation.recipe.gt`）
引用不重定义：`api.recipe.*`（同 P005）、`api.plan.PlanDiagnostic/PlanSeverity`、`api.resource.ItemKey/FluidKey`；`TriState` 取 C03 `api.world.TriState`（C04 §0）；P050 `RecipeModelLimits/RecipeCatalogBuilder/RecipeStableKeys`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `GtReadContext` / `GtReadLimits` | 上下文 `catalogId, revision, tick, RecipeModelLimits, GtReadLimits`；限制 `maxMaps, maxRecipesPerMap, maxRecipesTotal, maxIssues, maxCircuitConfig, maxSpecialAlternatives`，`standard()=256/2000/20000/64/24/16` | 全非空/`>0`；非法 `IllegalArgumentException`；`tick` 只作观测标记，不读墙钟 |
| `GtScanIssue` / `GtRecipeSnapshot` / `GtRaw*` | issue `severity,messageKey,args`；快照 `observedAtTick, maps, issues`；Raw 为纯值（物品栈/流体栈/特殊槽/概率数组原值） | 全不可变；`args` 仅字符串/整数；issue 按 `(messageKey,args)` 聚合排序；快照不含 GT/MC 对象 |
| `GtMapPolicy` | `SKIP`（`scanner/replicator/massfab/uuamplifier/researchStation/fakeAssemblylineProcess/fakecuttingsaw` 等表）、`read`、`recycle`（`gt.recipe.recycler`→`RECYCLE`）、`fakeAllowed`（`gt.recipe.rockbreaker`/`gt.recipe.multiblockrockbreaker`/`gt.recipe.treefarm`）、`excludedToOther`（预留给 P053 的 4 个映射） | 表为冻结常量；未登记映射默认 `read`；`fake`/`hidden`/`disabled` 语义集中在本类，不散落 |
| `GtMachineGroupTable` / `GtSpecialSlotRule` | 每映射：`mapKey,machineGroup,kind,machineIds,multiblock,minTier,specialValueRule,cleanroom,requireMaintenance,fuelMode,specialSlot` | 显式冻结表；`specialValueRule` 仅 `HEAT_K`/`NONE`；`cleanroom` 仅表登记映射（如 `gt.recipe.circuitassembler`）为 true；`specialSlot`=`CATALYST_ALTERNATIVES`/`TOOL_USE`/`CONTROLLER_SLOT`；未登记映射含特殊槽或 `mSpecialValue!=0`→不发布+诊断 |
| `GtCircuitTable` / `GtChanceCodec` / `GtVoltageTierTable` | 电路：`getIntegratedCircuit(n)`（`n=1..maxCircuitConfig`）只读探测得到 `ItemKey→config`，`configOf(ItemKey)`；概率：`0`→10000bp、`1..10000`→原值、越界/长度不符→拒绝；电压：`mEUt<=0`→tier 0，`32/128/512/2048/8192/32768/131072/524288/2097152`→tier 1..9（LV..UHV），`>UHV`/溢出→该配方跳过+`tier_out_of_range` | 三表均冻结并有 fixture；电路表不可用→`available=false`（不把电路当普通物品）；`GtChanceCodec` 处理 `mInputChances`/`mFluidInputChances`/`mOutputChances`/`mFluidOutputChances`；`GtVoltageTierTable` 只做 EU/t→tier，机器能力在 P054 |
| `GtRecipeLayout` / `GtRecipeLayoutIndex` | 布局 `recipeId,mapKey,machineGroup,machineKind,itemInputs,fluidInputs,circuitConfig,specialSlot,controllerSlot,outputs,euT,durationTicks`；索引 `layoutOf(RecipeId)`、`all()`（按 recipeId 排序） | 只读导出，不进 `rtsApi`/`Plan`/持久化；P066 机器动作、P055/P085 结构相关消费；多方块结构布局不是本包 |
| `GtRecipeDiagnostics` | 码 `RTS-PLAN-002`/`RTS-PLAN-010`；消息键 `rts.automation.recipe.gt.diag.<reason>`；`diagnostic(code,severity,reason,mapKey,args)` | 只复用 C04 码；`nodeKey=mapKey`、`stageIndex=-1`、`args` 有界；不新增码 |
| `GtRecipeMapper` / `GtRecipeReadResult` | `map(ctx, snapshot)` → `result(catalog, groups, layouts, issues)`；`groups()` 为发布的 `machineGroup` 有序集 | 纯逻辑、`@AnyThread`；经 P050 归一/摘要/构建；同映射聚合诊断；`groups()` 供 P054 覆盖核对 |
| `GtRecipeReader` / `GtRecipeSource` / `GtRecipeScanner` / `McGtRecipeScanner` | Reader：`readAll(ctx)`、`readMap(mapKey,ctx)`、`sources(ctx)`；Source：`sourceId/revision/available/read`；Scanner：`scan(ctx)` | `read()` 每次重扫、不缓存；`available=false` 时 `read()` 返回空目录 + 显式诊断，不等同“无配方”；`McGtRecipeScanner` 是唯一 GT/MC 适配类 |

- **映射/过滤**：`SKIP`/`excludedToOther`/`mEnabled=false`/`mHidden=true` 不读；`fake` 仅 `fakeAllowed` 映射放行（`rockbreaker`/`treefarm` 须能读出 ≥1 个输入，否则跳过 + `passive_output_unsupported`，被动线归 P069；其它 fake→跳过 + `fake_recipe`）；`gt.recipe.recycler`→`flags={RECYCLE}`，拆解映射按表 `DISASSEMBLY`；装配线只读 `GTRecipe$RecipeAssemblyLine.sAssemblylineRecipes` 真实条目（`machineGroup=gt.assemblyline`、`multiblock=true`、`requireMaintenance=true`），不读视觉 fake 映射。
- **输入**：物品按 `mInputs` 原序 → `Ingredient(anyOfItems, count=stackSize, CONSUME, consumeChanceBp=GtChanceCodec(mInputChances[i]), batchQuantum=0, toolUsesPerBatch=0)`；流体按 `mFluidInputs`（与 `mAltFluidInputs` 合并替代）→ `Ingredient(anyOfFluids, count=mB, CONSUME, consumeChanceBp=GtChanceCodec(mFluidInputChances[i]), batchQuantum=0)`；概率数组长度不符→跳过 + `chance_mismatch`；`mInputs` 缺省空但必须至少 1 项物品/流体/特殊输入，否则跳过 + `no_input`；通配 meta/矿辞替代按 P030 只读展开去重，超 `maxAlternatives` 或不可展开→跳过 + `unreadable_input`（不猜键）。
- **电路**：`GtCircuitTable` 识别的输入 → `Ingredient(use=CIRCUIT, count=0, consumeChanceBp=0, batchQuantum=0, toolUsesPerBatch=0, anyOfItems=[该配置键])`，保持在输入原位置，并置 `conditions.requiredCircuit=config`；同配方出现两个不同配置→跳过 + `multiple_circuits`；未识别为配置电路的普通电路物品按 `CONSUME` 处理；`maxCircuitConfig` 之外或表不可用→不发布该配方/源 + `unknown_circuit`/`circuit_table_unavailable`。
- **特殊槽**：`mSpecialItems` 空→无；非空按 `GtSpecialSlotRule`：`CATALYST_ALTERNATIVES`→每个特殊槽一个 `Ingredient(use=CATALYST, count=0, toolUsesPerBatch=0, anyOfItems=表内替代集)`；`TOOL_USE`→`use=TOOL, toolUsesPerBatch=表内显式值（缺省 1）`；`CONTROLLER_SLOT`（`bw.recipe.cal`、`bw.recipe.BacteriaVat`）→不生成库存 `Ingredient`，写 `GtRecipeLayout.controllerSlot` 并收窄 `allowedMachineIds`；未登记映射含特殊槽→不发布 + `special_slot_unverified`；不把控制器槽物品当玩家库存催化剂。
- **输出/概率**：输出按物品（`mOutputs`）后流体（`mFluidOutputs`）保序；`count>0`；`chanceBp=GtChanceCodec(...)`；首个 `chanceBp==10000` 的输出为 `PRIMARY`，全概率时首个输出为 `PRIMARY`（保留其概率），其余 `EXTRA`；`OutputSpec` 恰一非空（流体为 mB）；无输出→跳过 + `empty_output`；`guaranteed()` 只由 `chanceBp` 决定，概率 extras 不按必得当。
- **条件/时长/ID**：`minTier` 取 `GtVoltageTierTable(|mEUt|)` 与表内 `minTier` 较大者；`requiredHeatK` 仅 `specialValueRule=HEAT_K`（如 `gt.recipe.blastfurnace`）取 `mSpecialValue`，未登记且 `mSpecialValue!=0`→跳过 + `special_value_unverified`；`cleanroom` 按表；`requireFormedStructure`=多方块（单方块 false）；`requireMaintenance`=表内值；`allowedMachineIds`=表内 `machineIds`（缺省 `[gt.<mapKey>]`），`controllerAnyOf=[]`；`fuel=null`（电动；需燃料的非电动映射须表登记 `fuelMode`，未登记不发布 + `fuel_unverified`）；`durationTicks=mDuration>0`，否则跳过 + `missing_duration`；`kind=MACHINE`；`RecipeId=gt:<mapKey>/<16hex>`（以占位 id 计算 `contentKey` 前 16 位；碰撞按 P050 冲突规则拒绝并诊断）。
- **诊断/限额**：跳过项按 `(mapKey,reason)` 聚合为一条 `PlanDiagnostic`，`args={count,limit,sample}`（sample 为稳定配方键/物品键，最多 3 个）；消息键 `fake_recipe/disabled_or_hidden/unreadable_input/unreadable_nbt/chance_mismatch/invalid_chance/multiple_circuits/unknown_circuit/special_slot_unverified/special_value_unverified/tier_out_of_range/missing_duration/no_input/passive_output_unsupported/empty_output/fuel_unverified/map_scan_failed/map_unsupported/limit_exceeded/circuit_table_unavailable/map_key_collision`；超 `maxRecipesPerMap`→整映射不发布 + ERROR `limit_exceeded`（不截断，避免被截配方误报 `003`）；超 `maxRecipesTotal`→按 mapKey 排序读到边界即停 + ERROR 列出首个未读映射；`issues`/诊断数受 `maxIssues` 限制，超限追加一条；每配方/每栈 `try/catch` 隔离。

## 5. 实现规格
- **状态/输入输出**：无状态读取；每次 `read()` 重扫 GT 注册表并重建快照/目录，不缓存、不复用旧快照；`GtRecipeSource.revision=ctx.revision`；`available` 由 GT 映射注册表与电路表探测；输出 `GtRecipeReadResult`（`RecipeCatalog`+组清单+布局+issues）；不产生任何注册表/物品/NBT/世界变更。
- **失败隔离**：单配方异常（坏栈/空输出/越界/不可读键）→只跳过该配方 + 聚合诊断；单映射异常→该映射不发布 + ERROR `map_scan_failed`，其它映射继续；顶层 GT API 不兼容/字段缺失→`available=false` + `gt_api_incompatible`（不反射猜字段、不降级成“无配方”）；装配线真实列表不可读→AL 映射跳过 + `assemblyline_unavailable`，其余继续；不吞异常为静默空。
- **线程/幂等/只读**：`McGtRecipeScanner`/`read`/`RecipeSource.read` `@MainThread`（GT 注册表非线程安全）；`GtRecipeMapper`/布局索引构造 `@AnyThread`；无后台线程/定时器/IO/网络/阻塞/墙钟；不写文件/日志；同一注册表状态+同一 `ctx` 重复读取→同快照（按稳定键排序后比较）、同 `RecipeId`/排序/布局/诊断；不修改 `ItemStack`/NBT/配方表；无缓存故无陈旧数据。
- **确定性**：映射先按 `mapKey` 排序再遍历；输入/输出顺序保 GT 语义序；同 `sourceId` 内 `RecipeId` 摘要碰撞由 P050 拒绝并诊断；诊断按 `(code,nodeKey,messageKey,args规范串)` 排序；不依赖 HashMap 迭代序/时钟/随机/显示名。
- **依赖缺口**：`GTRecipe` 字段（`mInputs/mOutputs/mFluidInputs/mFluidOutputs/mAltFluidInputs/mInputChances/mFluidInputChances/mOutputChances/mFluidOutputChances/mSpecialItems/mSpecialValue/mEUt/mDuration/mEnabled/mHidden/mFakeRecipe/isNBTSensitive`）或 `GTRecipe$RecipeAssemblyLine`、`GTUtility.getIntegratedCircuit` 与目标 GT5u 2.9.0 不符→`BLOCKED/NEED_SHARED_CHANGE`（PR 注明实际签名）；P030 无 NBT/矿辞展开入口、P050 归一/构建接口不符、P054 不接受同键机器组→同样停报，不改 C04/P054/旧代码/构建。

## 6. 边界条件表（10 条；fixture/无头覆盖）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 普通单方块映射（macerator/assembler 等）输入/输出/时长/EU/t | `kind=MACHINE`、`gt.<mapKey>`、`minTier` 按电压档、`batchQuantum=0`、输入保序；`duration>0` | `GtRecipeReadTest` |
| 2 | 电路 1..24、两个不同配置、电路表不可用 | 配置输入→`CIRCUIT count=0` + `requiredCircuit=n`；双配置→跳过 + `multiple_circuits`；表不可用→`available=false`，不把电路当普通物品 | `GtCircuitFluidTest`、`GtRecipeBoundaryTest` |
| 3 | 流体输入/输出、`mAltFluidInputs` 替代、mB 计数、概率流体 | `anyOfFluids` 合并去重按 canonical；流体输出 mB；概率按 `GtChanceCodec`；长度不符→跳过 + 诊断 | `GtCircuitFluidTest` |
| 4 | 概率输出：`0`/正数/全概率/越界 | `0`→10000bp 必得；正数→原值；全概率时首个输出 `PRIMARY` 保留概率；其余 `EXTRA`；越界→跳过 + `invalid_chance`；概率 extras 不当必得 | `GtProbabilityConditionTest` |
| 5 | 概率输入 `mInputChances`/`mFluidInputChances` | `consumeChanceBp` 原值映射（`0`→必得）；不被当 10000 丢弃；不计算备料（P060） | `GtProbabilityConditionTest` |
| 6 | 特殊槽：模具/形状、TOOL、CAL/BioVat 控制器槽、未登记映射 | `CATALYST` 不消耗；`TOOL` 按表 `toolUses`；控制器槽不生成库存 Ingredient、写布局/收窄 allowedMachineIds；未登记→不发布 + `special_slot_unverified` | `GtProbabilityConditionTest`、`GtRecipeReadTest` |
| 7 | 多方块条件：EBF 炉温、电路装配洁净、维护/成型、非电动燃料、未登记 `mSpecialValue` | `requiredHeatK=mSpecialValue`；`cleanroom` 按表；多方块 `requireFormedStructure/requireMaintenance` 按表；未登记非零 `mSpecialValue`/燃料→跳过 + 诊断 | `GtProbabilityConditionTest`、`GtRecipeBoundaryTest` |
| 8 | 装配线/fake/回收/skip/排除映射 | AL 读真实列表不读视觉 fake；`rockbreaker`/`treefarm` 有输入才发布，无输入→`passive_output_unsupported`；`recycler`→`RECYCLE`；skip 与 P053 排除映射不读 | `GtAssemblylineTest` |
| 9 | 超限/坏项/碰撞：超 per-map、超 total、单配方/单映射异常、键碰撞 | per-map 超限整映射不发布 + ERROR；total 边界停止 + ERROR；坏项隔离；键碰撞两组不发布；不静默丢、不把超限当无配方 | `GtRecipeBoundaryTest` |
| 10 | 重复读取/只读/线程/确定性/旧实现 | 同状态同结果；不写注册表/世界/文件；无缓存/静态可变；无旧 `com.gtnhrts.*`/`StockKey`/`ClickOp`；GT API 不兼容→`available=false`；扫描主线程 | `GtRecipeBoundaryTest`、`GtRecipeReadTest` |

## 7. 施工步骤
1. 读 C04 §2/§5/§6/§7、P050 模型/键、P030 身份、P005 类型与 `03`/`04` 规则；冻结 `mapKey`/`GtMapPolicy`/`GtMachineGroupTable`/电路/概率/电压表与诊断键；GT5u 字段与 `GTRecipe$RecipeAssemblyLine` 只读签名核对；缺口按 §5 报 `BLOCKED`，不改契约。
2. 写 `GtRaw*`/`GtRecipeSnapshot`/`GtMapPolicy`/`GtCircuitTable`/`GtChanceCodec`/`GtVoltageTierTable`/`GtRecipeLayout*`/`GtRecipeDiagnostics`/`GtRecipeMapper`（先 fixture 覆盖 #1–#7），再写 `GtRecipeReader`/`GtRecipeSource`。
3. 写 `McGtRecipeScanner`（映射/配方隔离、AL 真实列表、特殊槽/概率/条件/限额聚合）与 5 个无头测试；写双语言键；接入 P050 builder；跑 §8 与 `r2Check`；实机与 U13 核对交 P147/实例导出。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.gt.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；5 个测试类全绿、0 failed；无头真实 GT 注册表扫描不启动客户端/不读存档、不写注册表；`rtsAutomation` 本包零旧 `com.gtnhrts.*`/`StockKey` import、零 `ClickOp`/世界动作；语言键双语言配对。**实机：未做**（真实客户端 GT 全映射规模/上限/概率形态与 NEI 对照、AL/CAL/BioVat/多方块执行由 P147 按 `04 K10` 记录实例/GT 版本/步骤/证据；U13 需在目标 2.9.0 实例导出 map 表与计数）。

## 9. GitHub 交付
- 分支 `pkg/P052-recipe-gt`（从含 P029/P050/P030 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-recipe): read GT single-block and multiblock recipe maps`、`test(r2-recipe): cover circuits, fluid chances, special slots and assembly line`；不 force push、不自行合并。
- PR 标题 `[P052] GT5u 单方块/多方块配方读取`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；正文按 `04 §5.2`：mapKey/组/合成 ID、skip/排除/fake 策略、电路/流体/特殊槽/概率/条件映射、限额与聚合诊断、AL 真实列表、测试输出、未实机、与 P053/P054/P057 接缝。

## 10. 红线与回执
- 红线：只写 §3；不改 C04/P005/P030/P050/P054/`api.*`/旧源码/构建/CI；不新增 API/错误码/机器类型/配方表；不读世界/玩家/容器/任务/账本；不写注册表/NBT/文件/日志；不执行/不点击/不放置；不读 P051/P053 范围（原版/IC2/匠魂/铁路/NASA/Chisel/焦炉/炼药锅/接水）；不伪造动态/隐藏/不可读配方；不把 fake 当普通配方；不把电路当普通物品；不猜概率/炉温/特殊槽语义/机器组；反射仅只读且 `try/catch`；无静态可变/无缓存/无后台线程；不写团队/服务端。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；实机未做（附待验证的 GT 映射表/上限/概率形态/AL/CAL/BioVat）；偏离（无/列表）；未解决（P054 对 `gt.<mapKey>` 的登记范围、P053 排除映射边界、P057 对 `RTS-PLAN-002` 诊断触发 `UNSUPPORTED` 的消费、`controllerAnyOf` 无站点侧载体）；给后继：`GtRecipeReader.readAll/readMap`、`GtRecipeSource`、`GtRecipeLayoutIndex.layoutOf`、`GtRecipeReadResult.groups`、诊断键与概率/电压表。
