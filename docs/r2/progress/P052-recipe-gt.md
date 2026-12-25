# P052 · GT5u 单方块/多方块配方读取 — 交接

- 状态：**DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS · 已合入本地 `rewrite-v2` @ `d887718`**（最终clean分支 `pkg/P052-recipe-gt @ 7a1cb22`，提交 `c525d05`/`e9cc84f`/`7a1cb22`，基118a32c含P032/P033/P131/P031/P141/P050/P051/P023/P016；2026-12-25 10:33 总控复核合入；最新ASCII镜像实际 `compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 2m32s，**728 PASSED / 0 FAILED** = 纯测试602（既有，142纯套件bad0，含P016 ArchUnit/语言/源码守卫全绿）+ r2Test126（既有99 + P05227：Read3/CircuitFluid5/ProbabilityCondition5/Assemblyline5/Boundary9；全部套件bad0），与年糕定向27/27、其基线602+126一致无回归。diff34文件=automation.recipe.gt25生产+src/test5类27+en/zh automation.recipe.gt.lang各23键+docs2；无他包/构建/API改动。**总控裁决：接受 DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS，MC仅部分GT覆盖不得冒称完整真实读取**：真实GT/MC注册表未扫描，27测试均fixture/fake snapshot，realScannerSmoke只证明反射无客户端不抛且fail-closed；McGtRecipeScanner最佳努力部分实现——字段名/ALL_RECIPE_MAPS/sAssemblylineRecipes/GTUtility假设未经实机，带NBT stack→unreadable_nbt，meta32767→unreadable_input，未实现P030矿辞/物品列表/通配展开故GtRaw物品输入仅单ItemKey，stackKey用registry名+meta不走P030 canonical，IC2/其它mod不读；GtRecipeSnapshot第4组件circuitTable(3参默认unavailable)与GtRawRecipe.altFluidInputs List<List<GtRawFluidStack>>按槽分组、fuel_unverified/NON_ELECTRIC分支保留但21条冻结表全ELECTRIC公开不可达、GtRecipeLayout.outputs仅物品输出（流体输出只在Recipe.outputs）均为披露偏离；21机器/特殊槽/cleanroom/heat策略初版需P054/P147对照；P054/P055/P066/P073/P085/P057消费未接线；无独立reviewer仅总控复核；未实机/未打包/未改版本)
- 分支 / worktree：`pkg/P052-recipe-gt` @ `.agents/worktrees/P052-recipe-gt`
- 基线：从 `rewrite-v2@0fb4949` 新建，最终 rebase 最新 `rewrite-v2@118a32c`（含 P031/P032/P033/P131/P141/P050/P051 等合入）
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增）

- `src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/gt/` **25 生产文件**：
  `package-info, GtReadContext, GtReadLimits, GtRecipeSnapshot, GtScanIssue, GtRawRecipe, GtRawItemStack, GtRawFluidStack, GtRawSpecialSlot, GtMapScan, GtMapPolicy, GtMachineGroupTable, GtSpecialSlotRule, GtCircuitTable, GtChanceCodec, GtVoltageTierTable, GtRecipeLayout, GtRecipeLayoutIndex, GtRecipeDiagnostics, GtRecipeMapper, GtRecipeReadResult, GtRecipeReader, GtRecipeSource, GtRecipeScanner, McGtRecipeScanner`。
- `src/test/java/com/gtnhrts/rts/automation/recipe/gt/` **5 测试类 / 27 @Test**：
  `GtRecipeReadTest` 3、`GtCircuitFluidTest` 5、`GtProbabilityConditionTest` 5、`GtAssemblylineTest` 5、`GtRecipeBoundaryTest` 9。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.gt.lang`：各 **23 键**（`rts.automation.recipe.gt.diag.*`，同键、UTF-8 无 BOM）。
- 新增本交接 + README 证据。未改 API/P005/P030/P050/P051/P054/构建/CI/旧源码/旧测试/其它语言/VERSION。

## 实现摘要

- **Context/Limits/Issue/Raw/Snapshot**：`GtReadContext(catalogId,revision,tick,RecipeModelLimits,GtReadLimits)`；`GtReadLimits.standard()=256/2000/20000/64/24/16` 全 >0；Raw 为纯值不可变（ItemStack/FluidStack/特殊槽/概率原值/als 流体替代按基础槽分组）；`GtScanIssue(severity,messageKey,args)` args 仅 String/Integer；`GtRecipeSnapshot(observedAtTick,maps,issues,circuitTable)` + 3 参便捷构造（默认 circuitTable unavailable），见 caveat。
- **GtMapPolicy（冻结）**：`SKIP={scanner,replicator,massfab,uuamplifier,researchstation,fakeassemblylineprocess,fakecuttingsaw}`；`FAKE_ALLOWED={rockbreaker,multiblockrockbreaker,treefarm}`；`EXCLUDED_TO_OTHER={cokeoven,industrialcokeoven,cauldron,industrialchisel}`（P053 范围）；`recycler→RECYCLE`、`disassembler→DISASSEMBLY`；其余 READ；表/集合不可变。
- **GtMachineGroupTable（冻结 21 条目）**：macerator/compressor/extractor/ore_washer/centrifuge/assembler/recycler/electrolyzer/distillery/circuitassembler/blastfurnace/chemical_reactor/rockbreaker/multiblockrockbreaker/treefarm/cal/bacteriavat/formingpress/wiremill/forgehammer/assemblyline；含 `kind=MACHINE`、machineGroup/machineIds、minTier、specialValueRule（blastfurnace=HEAT_K，其余 NONE）、cleanroom（仅 circuitassembler=true）、requireMaintenance、fuelMode=ELECTRIC、specialSlot（formingpress/wiremill=CATALYST_ALTERNATIVES、forgehammer=TOOL_USE toolUses=1、cal/bacteriavat=CONTROLLER_SLOT、其余 NONE）。多方块/维护=true：blastfurnace/chemical_reactor/rockbreaker/multiblockrockbreaker/treefarm/bacteriavat/assemblyline；cal 为单方块；具体以源码表为准，P054 需登记 `result.groups()` 的 MachineSpec。
- **GtSpecialSlotRule**：NONE/CATALYST_ALTERNATIVES/TOOL_USE/CONTROLLER_SLOT。
- **GtCircuitTable**：不可变 ItemKey→config（config>0；同 config 不同 ItemKey 拒绝）；`available/configOf/keyFor/entries`；不可用表显式 unavailable（不把电路当普通物品）。
- **GtChanceCodec**：`0→10000bp`、`1..10000→原值`、越界(负/>10000) `IllegalArgumentException`/`valid=false`；输入/流体输入/物品输出/流体输出概率数组均解码；数组为空默认全 10000（raw0）、长度非空但不匹配→`chance_mismatch` WARN 跳过。
- **GtVoltageTierTable**：`mEUt<=0→tier0`；阈值32/128/512/2048/8192/32768/131072/524288/2097152→tier1..9；`>UHV`/溢出→empty→配方跳过+`tier_out_of_range` WARN；`tierVoltages()` 返回副本。
- **GtRecipeMapper（纯，@AnyThread 无缓存无静态可变）**：
  - 派生 mapKey：去前缀 `gt.recipe.`/`bw.recipe.`/`gtnhlanth.recipe.`，小写，非 `[a-z0-9]`→`_` 并合并连续 `_`；规范化后同键的不同 registered maps→两组都丢弃+ERROR `map_key_collision`（按 mapKey/reason 聚合 count/sample）。
  - SKIP/excluded 不读不产配方无诊断；禁能/隐藏不发布+WARN `disabled_or_hidden`；NBT 敏感不发布+WARN `unreadable_nbt`；fake 仅 fakeAllowed 映射放行且要求≥1物品/流体/特殊输入否则 `passive_output_unsupported`，其它 fake→`fake_recipe`。
  - 输入顺序：物品 `mInputs` 原序→流体 `mFluidInputs` 原序→特殊槽附加；电路识别后保持输入原位置、`Ingredient(CIRCUIT,count0,chance0,q0,tool0,anyOfItems=[configKey])`、`requiredCircuit=config`；两个不同配置→`multiple_circuits`；配置超出 `maxCircuitConfig`→`unknown_circuit`；普通物品按 CONSUME。
  - 物品输入 count=stackSize>0、CONSUME、chance=解码；流体输入 base `amountMb>0`、与 altFluidInputs[i] 合并 FluidKey canonical 排序去重、count=base.amountMb、chance=解码；alt 组数不匹配/空 alternatives/超 `maxSpecialAlternatives`→`unreadable_input`；`meta==32767` 通配明确 fail-closed `unreadable_input`（见 caveat）。
  - 特殊槽 CATALYST：每槽一个 Ingredient(CATALYST,count0,chance0,q0,tool0,anyOf=排序去重替代)；TOOL：Ingredient(TOOL,count0,chance0,q0,toolUses=表值缺省1)；CONTROLLER_SLOT：不生成 Ingredient，controllerSlot 排序去重、specialSlot 记录、allowedMachineIds 取条目；未登记映射含特殊槽→`special_slot_unverified`；specialValue 非0 仅 HEAT_K（blastfurnace）接受为 requiredHeatK，其它/负数/溢出→`special_value_unverified`。
  - 输出：物品 `mOutputs` 原序后流体 `mFluidOutputs` 原序，count>0；chance 解码；首个 chanceBp==10000 为 PRIMARY，否则首个为 PRIMARY（保留其概率），其余 EXTRA；空输出→`empty_output`；输出/条件均经 P005/P050 校验。
  - 条件：minTier=max(表 minTier, 电压 tier)；requiredHeatK=热值；cleanroom=表登记；requiredCircuit=config 或 -1；controllerAnyOf=[]；allowedMachineIds=表条目的 Set；requireFormedStructure=表 multiblock；requireMaintenance=表登记；flags 由 policy（RECYCLE/DISASSEMBLY）；fuel=null（电动；非 ELECTRIC 分支见 caveat）；durationTicks=raw duration>0 否则 `missing_duration`；`no_input`（无任何物品/流体/特殊 Ingredient）；`empty_output`；`tier_out_of_range`。
  - RecipeId：`gt:<mapKey>/<16hex>`（占位 `gt:<mapKey>/_` 的 P050 contentKey 前16位）；sourceId 恒 `gt.recipe`；machineGroup 表条目或默认 `gt.<mapKey>`；经 P050 CatalogBuilder 归一/合并/冲突拒绝/排序。
  - 诊断：`GtRecipeDiagnostics` 仅复用 `RTS-PLAN-002/010`（实际均002）、键 `rts.automation.recipe.gt.diag.<reason>`、nodeKey=mapKey、stageIndex=-1、args 仅 String/Integer；按 `(mapKey,messageKey)` 聚合，args `{count,[limit],sample<=3排序}`，severity取最高；结果 issues 按 `(messageKey,args canonical)` 排序；总诊断/issue 受 `maxIssues` 限制，超限追加 ERROR `limit_exceeded`。
  - 限额：`maxMaps` 先截断 mapKey 排序后的唯一映射并记 ERROR `limit_exceeded`（sample 首个未处理 mapKey）；`maxRecipesPerMap` 超限整映射不发布+ERROR；`maxRecipesTotal` 按 mapKey 顺序在映射边界停止（当前映射整组不发布，后续不读）+ERROR 列首个未读 mapKey；未发布映射不贡献 groups/layouts。
- **GtRecipeLayout/Index**：记录 `recipeId,mapKey,machineGroup,machineKind,itemInputs,fluidInputs,circuitConfig,specialSlot,controllerSlot,outputs,euT,durationTicks`；`outputs` 为物品输出键列表（见 caveat）；Index 不可变、`layoutOf/all` 按 recipeId canonical 排序、equals/hashCode；只保留最终目录中存在的 recipes，重复同 recipeId 去重。
- **GtRecipeReadResult**：`record(catalog,groups,layouts,issues)`；groups 为最终目录中发布的 machineGroup 有序去重列表；issues 为聚合/限额后的 GtScanIssue 列表。
- **GtRecipeReader/Source/Scanner**：`readAll/readMap/sources`；`readMap` 过滤对应 mapKey 原始映射、保留全局/该映射 issues，未知映射→空目录+ERROR `map_unsupported`；Source `sourceId=gt.recipe/revision=ctx.revision`、`read()` 每次重扫；`available=false`（电路表不可用或 `gt_api_incompatible`）时返回空目录+显式诊断；无缓存无后台线程。
- **McGtRecipeScanner（唯一 GT/MC 反射适配）**：无 GT/MC import，仅字符串 `Class.forName(...,false)`/字段方法反射并逐项 try/catch；尝试 `GTUtility.getIntegratedCircuit`、`RecipeMap.ALL_RECIPE_MAPS`、`GTRecipe` `mInputs/mOutputs/mFluidInputs/mFluidOutputs/mAltFluidInputs/m*Chances/mSpecialItems/mSpecialValue/mEUt/mDuration/mEnabled/mHidden/mFakeRecipe`、`GTRecipe$RecipeAssemblyLine.sAssemblylineRecipes`；任何类/字段缺失/反射失败 fail-closed 为对应诊断；实际限制见 caveat。

## 验证证据

- 环境：TEMP ASCII 镜像 `%TEMP%\gtnhrts-p052-ascii`，JAVA_HOME jdk-25.0.1，GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-ascii`。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.gt.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**；**27/27 PASSED**（Read3/CircuitFluid5/ProbabilityCondition5/Assemblyline5/Boundary9；0 failed/error/skipped）。
- 最终 rebase `118a32c` 后整树：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m 49s**；纯测试 **602/602 PASSED**（142 纯 XML 套件 bad0）；`r2Test` **126/126 PASSED**（35 类 = 集成基线 99 + P052 5类27）；总 **728/728 PASSED**。
- 语言键 en/zh 各 **23**、diff0，全部 reason 对应键已登记；生产 25 文件，测试 5 类；`automation/recipe/gt` import 零 MC/Forge/GT/Gson/旧 `com.gtnhrts.*`/StockKey/ClickOp/文件IO/线程/墙钟/System.out；`McGtRecipeScanner` 仅字符串反射名（无 MC/GT import）；无静态可变、无缓存。

## Caveat / 未完成与实机

1. **真实 GT/MC 注册表未实机（BLOCKED_MC_TEST_HARNESS）**：全部 27 个测试使用 fixture/fake `GtRecipeSnapshot` 与 `GtCircuitTable`，不启动客户端、不读写真实 GT `RecipeMap`/`GTUtility`/`sAssemblylineRecipes`。`realScannerSmokeReturnsFailClosedSnapshotWithoutThrowing` 仅证明 McGtRecipeScanner 在当前 r2Test classpath 下不会抛异常、返回快照并 fail-closed；**不等于真实 GT5u 配方表/AL/概率/特殊槽/机器条件读取成功**。真实映射表/上限/概率形态/AL/多方块执行按 P147 实机步骤补验。
2. **McGtRecipeScanner 为最佳努力 fail-closed 部分实现**：
   - 反射字段名依据冻结文档假设（`mInputs/mOutputs/mFluidInputs/mFluidOutputs/mAltFluidInputs/mInputChances/mFluidInputChances/mOutputChances/mFluidOutputChances/mSpecialItems/mSpecialValue/mEUt/mDuration/mEnabled/mHidden/mFakeRecipe`、`RecipeMap.ALL_RECIPE_MAPS`、`GTRecipe$RecipeAssemblyLine.sAssemblylineRecipes`/`mRecipe`、`GTUtility.getIntegratedCircuit`）；真实 GTNH 版本字段/容器形态/概率数组可能不同，未逐项对照；缺失时 fail-closed 记 `unreadable_input`/`gt_api_incompatible`/`circuit_table_unavailable`/`assemblyline_unavailable`。
   - NBT 敏感 ItemStack 当前 fail-closed `unreadable_nbt`；通配 meta(32767) mapper 明确 `unreadable_input`；**未实现按 P030 的 ItemKeyFactory/CanonicalNbt 只读展开通配 meta、矿辞/物品列表替代**（`GtRawRecipe` 物品输入仅单个 ItemKey/GtRawItemStack；流体替代已分组支持）；未把 ore/List 输入展开为 anyOfItems；IC2 非本包。
   - 反射 `stackKey` 直接用 Item.itemRegistry 名+itemDamage，不调用 P030 规范化；实际 registry/meta/NBT 还原待实机。
   - 反射流体 `FluidStack.getFluid().name/amount` 假设；真实 GT 流体替代组形态未验证；`mAltFluidInputs` 在 Raw 中为 `List<List<GtRawFluidStack>>`（按基础输入槽分组），非简单平铺。
   - `scanCircuits` 若 GTUtility 反射返回 null/失败会以 INFO `circuit_table_unavailable` 或 ERROR `gt_api_incompatible` fail-closed；circuit config 超出 `maxCircuitConfig` 的实际表由 mapper 拒 `unknown_circuit`。
3. **字段偏差（已据实披露）**：
   - `GtRecipeSnapshot` 增加第4组件 `circuitTable`（3参便捷构造默认 `unavailable`），用于让纯 `GtRecipeMapper.map(ctx,snapshot)` 取得 `getIntegratedCircuit(n)` 探测表；文档表格快照字段列为 `observedAtTick,maps,issues`，此为接口扩展偏离，需总控确认接受或调整装配。`GtReadContext/GtRecipeReadResult` 未扩展额外公共 API。
   - `GtRawRecipe.altFluidInputs` 类型为 `List<List<GtRawFluidStack>>` 保留基础槽替代分组；文档未冻结该 Raw 子字段类型，如实列。
   - `GtMachineGroupTable.Entry.fuelMode` 枚举有 `NON_ELECTRIC`，但冻结表 21 条目均为 ELECTRIC；`fuel_unverified` 分支为防御性保留，公开冻结表不可达（无真实非电动映射表/策略，需后续按 C04/P054 补登记与实机）。`GtRecipeLayout.outputs` 仅物品输出键（`List<ItemKey>`）；流体输出保留在 `Recipe.outputs`，layout 未重复存流体输出字段（文档未明确类型）。
   - `GtMachineGroupTable` 的 21 映射/condition/specialSlot 归属为本包冻结策略初版，未与 P054 机器表逐项对齐；`allowedMachineIds` 由表条目给出，CONTROLLER_SLOT 的“收窄”在单 machineId 条目下无可观察额外收窄。
4. **后继接线未做**：P054 尚未登记 `gt.<mapKey>`/`gt.assemblyline` 的 MachineSpec（P052 不擅自登记）；P055 多方块结构、P066 机器动作、P057 对 `RTS-PLAN-002` 诊断的 `UNSUPPORTED` 消费、P058/P060 概率/备料、P064 计划服务均未接；P053 仅通过 `EXCLUDED_TO_OTHER` 排除 4 映射，本包不读其真实配方；被跳过的 fake/hidden/excluded 不发布不伪造。
5. 未实机、未打包、未递增版本；无独立 reviewer。

## 回执

```text
P052 recipe-gt 回执（年糕）
- 结论：DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS（纯映射/策略/布局/诊断与 fixture 契约完成；真实 GT/MC 注册表扫描未实机，scanner 部分 fail-closed）
- 写集：automation.recipe.gt 25生产 + 5测试类27 @Test + 双语各23键 + 交接/README；严格§3
- 提交：feat c525d05 + test e9cc84f（rebase 后） (+docs HEAD)；基线118a32c
- 验证：定向 r2Test 27/27 PASSED；整树 r2Check BUILD SUCCESSFUL 2m49s；纯602/602（142类）+r2Test126/126（35类）=总728/728
- 实机：未做；未打包/未递增版本；无独立reviewer
- 偏离：GtRecipeSnapshot +circuitTable 第4组件; altFluidInputs 分组类型; fuel_unverified/unregistered non-electric 不可达; layout.outputs仅物品; layout fluids in Recipe only; 真实GT反射/NBT/通配/矿辞部分未实现
```

## 给后继

- **P053 recipe-other**：复用 `GtRaw*`/`GtRecipeDiagnostics`/策略分层思路但不得复制本包写集；P053 处理本包 `EXCLUDED_TO_OTHER` 的 cokeoven/industrialcokeoven/cauldron/industrialchisel 及匠魂/铁路/NASA 等；不私改 P052 表。
- **P054 machine-catalog**：按 `GtMachineGroupTable.all()`/`result.groups()` 登记 `gt.*`/`gt.assemblyline` MachineSpec；对特殊槽/热值/洁净/维护/多方块条件提供机器能力；未登记组由 P057 报 `RTS-PLAN-004`。
- **P055/P066/P073/P085**：读取 `GtRecipeLayoutIndex.layoutOf(recipeId)` 的 fluidInputs/circuitConfig/controllerSlot/euT/duration 等；不把 layout 放 `api.*`/Plan/持久化。
- **P147 实机**：核对真实 GT5u `RecipeMap.ALL_RECIPE_MAPS`/`GTRecipe` 字段/概率/特殊槽/AL/CAL/BioVat/多方块，补 P030 规范化/矿辞通配展开，记录客户端/GT版本/存档与 NEI 对照。
