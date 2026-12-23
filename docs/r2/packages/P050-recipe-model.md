# P050 · 配方/配料/输出/条件模型与目录

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P050 · 配方/配料/输出/条件模型与目录（模型校验/归一、稳定键、目录组装与确定性） |
| 模块 / 源集 | `pure` / `rtsAutoCore`（纯 Java；零 MC/Forge/Gson/旧代码；测试 `rtsPureTest`） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W3 / W3-A / 50（与 P051/P052 并行；写集不交） |
| 前置 / 后继 | P004、P005、P030；后继 P051–P053（读取产出）、P056（替代/方向）、P057（规划输入）、P058/P060、P076/P077、P122/P125 |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/model/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/recipe/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.model.lang`；修改：无 |
| 完成后状态 | C04 配方模型的校验/归一/稳定键/目录构建可纯测；非法/超限/重复冲突显式诊断；同输入（顺序无关）得到同目录、同内容键、同目录键；不读世界/不规划/不读 MC；**不使用旧 `StockKey`** |
| 引用不重定义 | C04/P005 `Recipe/Ingredient/OutputSpec/RecipeConditions/FuelSpec/RecipeCatalog/RecipeSource/PlanDiagnostic`；C02 `ItemKey/FluidKey/ResourceKey`；不新增 API 类型、错误码或持久化格式 |

## 1. 四层边界
- **做什么**：按 C04 校验并把 `Recipe/Ingredient/OutputSpec/RecipeConditions/FuelSpec` 归一为不可变值；拒绝非法/超限并产出 `PlanDiagnostic`；提供内容/位置/目录稳定键与 SHA-256 摘要；`RecipeCatalogBuilder` 把多个读取器的配方/诊断去重、冲突拒绝、稳定排序、限额后组装为 `RecipeCatalog`。
- **不做什么**：不读 MC/注册表/世界/背包/机器（P051–P053/P054）；不规划、不回溯、不分配替代料、不推导量子/概率消耗/工具耐久/燃料备料（P056/P057/P058/P060）；不实现 `RecipeSource` 读取；不写账本/任务/收据/队列；不持久化、不读 Gson/文件、不联网；不做 UI/搜索索引；不定义库存键（无 `StockKey`）、不读旧 `RecipeSearch`/`StockKey`/旧代码；不写团队/服务端。
- **以什么形式 / 做到什么程度**：`com.gtnhrts.rts.autocore.recipe.model` 不可变 record/枚举 + 无状态 `RecipeModelNormalizer`/`RecipeStableKeys`/`RecipeContentEncoder` + 单线程 `RecipeCatalogBuilder`；纯 JDK（SHA-256 用 `MessageDigest`，每次调用新建）；无静态可变状态/无时钟/无随机。4 个纯测试类覆盖 §6；`rtsPureTest` 秒级；**无实机项**（纯模型）。

## 2. 上下文（只读）
- `C04 §2/§4/§6/§7`（配方模型、量子/替代/概率/燃料规则、`RTS-PLAN-*`、确定性、边界表）、`C04 §5`（P050/P056 接缝；P051–P053 只交值/ID 与诊断）、`C02 §2`（`ItemKey/FluidKey` 身份与 `canonical`）、`02 §8/§14`、`04 §3.2/§4`、`09` ADR-08/17、`index/packages.csv` P050 行。
- P005 冻结 API 类型与 `RecipeCatalog` 承载；P030 提供 `canonical`/NBT 规范化（本包不重算 NBT）；P051–P053 读取器把值交本包归一/组装；P056/P057 只读规范化后的 `Recipe`/`RecipeCatalog`；P076/P077 用 `recipeKey`/`contentKey` 做稳定引用。不读旧 `RecipeSearch`/`StockKey`/旧配方代码。

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/model/
  RecipeModelLimits.java RecipeModelResult.java RecipeModelNormalizer.java RecipeStableKeys.java
  RecipeContentEncoder.java RecipeCatalogBuilder.java RecipeModelDiagnostics.java package-info.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/recipe/
  RecipeCatalogModelTest.java RecipeModelValidationTest.java RecipeStableKeysTest.java RecipeCatalogBuildOrderTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.recipe.model.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.recipe.model.lang
```
- 语言片段只含 `rts.automation.recipe.model.*` 键，双语言同键、UTF-8 无 BOM；不改其它 `rtslang/*.lang`/旧语言/配置/文档；禁止改 `build.gradle.kts`/P005/P030/`api.*`/旧源码/CI，禁止 MC/Forge/旧 `com.gtnhrts.*` import、新增错误码/API、定义 `StockKey`/别名。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.autocore.recipe.model`）
引用不重定义：`api.recipe.Recipe/RecipeId/RecipeKind/RecipeFlag/Ingredient/IngredientUse/OutputSpec/OutputRole/RecipeConditions/FuelSpec/RecipeCatalog/RecipeSource`、`api.plan.PlanDiagnostic/PlanSeverity`、`api.resource.ItemKey/FluidKey/ResourceKey`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `RecipeModelLimits` | `maxRecipes, maxInputs, maxOutputs, maxAlternatives, maxIds, maxStringChars`；`standard()=20000/16/16/64/64/128` | 全部 `>0`；null/越界构造 `IllegalArgumentException` |
| `RecipeModelResult` | `accepted, recipe, diagnostics` | `accepted=true` 时 `recipe` 为归一后不可变值且 `diagnostics` 可空；`false` 时 `recipe=null`、`diagnostics` 非空；集合不可变 |
| `RecipeModelNormalizer` | `normalize(Recipe raw, RecipeModelLimits limits)` | 无状态、`@AnyThread`；数据非法返回 rejected+诊断（不抛异常）；`raw==null` 按 `RTS-PLAN-002` 拒绝；不改入参 |
| `RecipeStableKeys` | `recipeKey(Recipe)=id.canonical()`；`ingredientKey(RecipeId,int)=<key>#in/<i>`；`outputKey(RecipeId,int)=<key>#out/<i>`；`contentKey(Recipe)`；`catalogKey(RecipeCatalog)` | 稳定键只由身份/规范化内容决定，不含下标（位置键除外）、显示名、来源顺序、时钟、随机；`contentKey`/`catalogKey` 摘要为 64 位小写 hex |
| `RecipeContentEncoder` | `encode(Recipe)` | 确定性规范串：字段固定顺序、UTF-8 长度前缀（`len:value;`）、null=`~`；inputs/outputs 保序，`anyOf` 按 `canonical` 排序去重，flags 按名排序，数字十进制；不用 `toString()`/`hashCode()`/Map 迭代序；非法形状 `IllegalArgumentException` |
| `RecipeCatalogBuilder` | 构造 `(catalogId, revision, limits)`；`add(Recipe raw)`、`addCatalog(RecipeCatalog source)`、`build()` | 归一→按 `recipeKey` 分组：同 `contentKey` 合并、异 `contentKey` 全组拒绝并报冲突；按 `recipeKey` 排序；超 `maxRecipes` 保留前 N 并报超限；返回新 `RecipeCatalog`，可重复 `build()` 同结果；非线程安全 |
| `RecipeModelDiagnostics` | 码常量 `RTS-PLAN-002`/`RTS-PLAN-010`；消息键 `rts.automation.recipe.model.diag.<reason>`；`diagnostic(...)` | 只复用 C04 码，不新增码/不改码义；`PlanDiagnostic.stageIndex=-1`、`nodeKey=recipeKey\|catalogId`、`args` 仅 String/Integer/Long/Boolean 且不可变 |
## 5. 实现规格
- **校验规则（C04 §2/§6；任一不满足→拒绝并给诊断，不部分归一）**：`id/sourceId/machineGroup` 非空且 `id.canonical()/sourceId/machineGroup/controllerAnyOf.canonical()/allowedMachineIds` 长度 `<=maxStringChars`；`kind/flags` 非空、无 null；`durationTicks>=0`；`inputs` 1..`maxInputs`、`outputs` 1..`maxOutputs`；`OutputSpec` 的 `item`/`fluid` 恰一项非空、`count>0`、`chanceBp∈[0,10000]`、`role` 非空、每配方至多 1 个 `PRIMARY`；`Ingredient` 的 `anyOfItems/anyOfFluids` 非空列表、无 null 键、至少一项、合计去重后 `<=maxAlternatives`、`use` 非空、`consumeChanceBp∈[0,10000]`、`toolUsesPerBatch>=0`、`batchQuantum>=0`：`CONSUME` 要求 `count>0`/`toolUsesPerBatch==0`；`CIRCUIT` 要求 `count==0`/`toolUsesPerBatch==0`；`TOOL` 要求 `toolUsesPerBatch>0`、`CATALYST` 要求 `toolUsesPerBatch==0`；`TOOL/CATALYST` 允许 `count>=0`；非 `CONSUME` 的 `consumeChanceBp` 必须为 0；`batchQuantum>0` 时必须 `count>0` 且 `count%batchQuantum==0`，`count==0` 时 `batchQuantum==0`。`RecipeConditions`：`minTier>=0`、`requiredHeatK>=0`、`requiredCircuit>=-1`、`controllerAnyOf.size()<=maxIds`、`allowedMachineIds.size()<=maxIds`、无 null/空串。`FuelSpec` 可空；非空时两端 `anyOf` 至少一项且去重后 `<=maxAlternatives`、`minUnitsPerBatch>0`、`burnTicksPerUnit>0`。
- **归一**：复制全部集合为不可变；`anyOf` 按 `canonical` 升序去重（item/fluid 各自去重，跨 kind 不合并）；`controllerAnyOf` 按 `canonical` 升序；`allowedMachineIds` 去重排序；`inputs`/`outputs`/`flags` 语义顺序保留（inputs 顺序是固定网格/槽位语义，见 P051；不得排序）；原 `raw` 不被修改；`contentKey` 对归一后值计算。
- **稳定键/摘要**：`recipeKey` 只取 `id.canonical()`（目录内唯一）；`contentKey` 覆盖 `sourceId/id/kind/machineGroup/inputs(顺序与字段)/outputs(顺序与字段)/conditions/fuel/durationTicks/flags`；`catalogKey=catalogId+"@"+revision+"#"+SHA256(按 `recipeKey` 升序的 `recipeKey+"\t"+contentKey+"\n"` 串)`；不纳入 diagnostics、不纳入目录列表顺序；商品市场价/时钟/随机不参与。**不提供/不兼容旧 `StockKey`；资源键统一 C02**。
- **目录组装**：`add` 的 rejected 配方不进目录但诊断进结果；`addCatalog` 保留源诊断并追加源配方；同 `recipeKey` 同 `contentKey`（含同 `sourceId`）合并为一条、不报冲突；同 `recipeKey` 异 `contentKey`（内容或来源不同）→该 `recipeKey` 全部不收录 + `ERROR` `RTS-PLAN-002`、消息键 `...diag.duplicate_conflict`、args `{recipeId,count}`；排序 `recipeKey` 升序；超 `maxRecipes` →保留排序后前 `maxRecipes`、`ERROR` `...diag.limit_exceeded`、args `{maxRecipes,received}`；诊断按 `(code,nodeKey,messageKey,args规范串)` 排序（顺序无关）；模型非法 WARN、`RTS-PLAN-010` WARN、冲突/超限 ERROR；源诊断原样保留。
- **状态/输入输出/错误/线程/幂等**：无跨调用状态（Normalizer/Keys 无状态，Builder 收集至 `build()` 快照）；输入 raw `Recipe`/limits 或源 `RecipeCatalog`，输出归一 `Recipe`/`RecipeModelResult` 与不可变目录；数据问题一律诊断+拒绝，不抛异常、不含异常文本/原始 NBT/显示名；编程错误（null limits、非法 builder 参数、encoder 收到非法形状）→`IllegalArgumentException`；SHA-256 不可用→`IllegalStateException`（JDK 必有，不 catch 吞掉）。Normalizer/Keys/Encoder `@AnyThread`；Builder 单线程；目录构建后不可变可并发只读；无 IO/网络/线程/定时器/墙钟/随机。同输入同 limits→同归一值/诊断/键；同一组配方/源诊断（与 `add` 顺序无关）→同排序目录、同 `catalogKey`、同诊断顺序；`build()` 可重复调用不改变结果。C04/P005 类型不符、需新错误码/新字段→按 `04 §5.4` 报 `BLOCKED/NEED_SHARED_CHANGE`，不改契约。

## 6. 边界条件表（12 条；每条至少 1 个纯测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 合法配方（含多替代、TOOL/CATALYST/CIRCUIT、概率输出、燃料） | accepted；inputs/outputs 序保留、anyOf 去重排序；`contentKey` 64 位小写 hex、两次调用相同 | `RecipeCatalogModelTest`、`RecipeStableKeysTest` |
| 2 | 两个 `PRIMARY` / 输出 item+fluid 同时或都空 / `count<=0` / `chanceBp` 越界 | 拒绝 + `RTS-PLAN-002`；不进入目录；不部分归一 | `RecipeModelValidationTest` |
| 3 | `batchQuantum=5,count=7`；`count=0,q>0`；`q=0` 或 `q` 整除 `count` | 首两例拒绝 + `RTS-PLAN-010`；后两例接受（`q=0` 交规划推导） | `RecipeModelValidationTest` |
| 4 | `CONSUME count=0`、`CIRCUIT count=1`、非 `CONSUME` 的 `consumeChanceBp>0`、`TOOL` 无 `toolUses`、`CATALYST` 带 `toolUses` | 拒绝 + `RTS-PLAN-002`；合法 `TOOL`/`CATALYST` 接受且本包不做消耗/耐久计算 | `RecipeModelValidationTest` |
| 5 | 同一配方 anyOf 乱序/重复；跨物品+流体替代；item/fluid 同 canonical | 乱序/重复归一为同一值、同 `contentKey`；跨 kind 均保留且不合并 | `RecipeStableKeysTest` |
| 6 | 同 `recipeKey` 且同 `contentKey` 重复 `add` | 合并为 1 条；无冲突诊断；`byId` 命中 1 条；输入/输出不变 | `RecipeCatalogBuildOrderTest` |
| 7 | 同 `recipeKey` 但内容/来源不同 | 该 key 全部丢弃；`byId` 空；ERROR `duplicate_conflict`；两种添加顺序结果相同 | `RecipeCatalogBuildOrderTest` |
| 8 | 两个不同配方按相反顺序 `add`/`addCatalog` | 目录按 `recipeKey` 排序一致；`catalogKey`、诊断排序一致；不依赖 HashMap/插入序 | `RecipeCatalogBuildOrderTest` |
| 9 | 配方数超过 `maxRecipes` | 保留排序前 N；ERROR `limit_exceeded` 含 `{maxRecipes,received}`；不静默丢；`catalogKey` 可复算 | `RecipeCatalogBuildOrderTest` |
| 10 | 超 `maxInputs/maxOutputs/maxAlternatives/maxIds/maxStringChars` | 该配方拒绝 + 字段 args；不 OOM/不截断后当合法；其它配方继续 | `RecipeModelValidationTest` |
| 11 | `fuel=null`；`fuel` 非空但 anyOf 空/`burnTicksPerUnit<=0`/`minUnitsPerBatch<=0` | null 接受（无燃料要求）；非法拒绝；燃料差异改变 `contentKey` | `RecipeCatalogModelTest` |
| 12 | 同 id 改变 inputs 顺序/输出顺序；改 `catalogId`/`revision`/内容 | inputs 顺序改变→`contentKey` 改变（固定槽位语义）；输出顺序改变→`contentKey` 改变；`catalogKey` 随三者和内容变化 | `RecipeStableKeysTest` |

## 7. 施工步骤
1. 读 C04 §2/§4/§6/§7 与 P005/P030/C02，逐条冻结 §4 校验/归一/键格式；确认 `PlanDiagnostic` 字段与 `byOutput/byId` 可用；不符停报 `BLOCKED`。
2. 写 `RecipeModelLimits`/`RecipeModelResult`/`RecipeModelDiagnostics`/`RecipeModelNormalizer` + `RecipeModelValidationTest`（#2/#3/#4/#10/#11）；确保数据非法不抛异常、不部分归一。
3. 写 `RecipeContentEncoder`/`RecipeStableKeys` + `RecipeStableKeysTest`（#1/#5/#12）与 `RecipeCatalogModelTest`；固定字段顺序/长度前缀/摘要 hex。
4. 写 `RecipeCatalogBuilder` + `RecipeCatalogBuildOrderTest`（#6–#9）；写 `automation.recipe.model.lang` 双语言键；跑 §8 与 `r2Check`；P051–P053 接入自查（用 `RecipeCatalogBuilder`/`RecipeStableKeys`，不复制归一规则）。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.recipe.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；4 个纯测试类全绿、0 failed；`com.gtnhrts.rts.autocore.recipe.model` 零 `net.minecraft.*`/`cpw.mods.*`/`net.minecraftforge.*`/旧 `com.gtnhrts.*`/Gson import、零 `System.out`；语言键双语言配对。**实机：未做**（纯模型/摘要，无运行面；仅由 P051–P053 的真实配方读取与 P147 实机验证间接覆盖）。

## 9. GitHub 交付
- 分支 `pkg/P050-recipe-model`（从含 P004/P005/P030 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-recipe): add recipe model normalization, stable keys and catalog builder`、`test(r2-recipe): cover recipe validation and deterministic catalog assembly`；不 force push、不自行合并。
- PR 标题 `[P050] 配方/配料/输出/条件模型与目录`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；正文按 `04 §5.2`：校验/归一则、键/摘要格式与向量、冲突/限额/排序语义、`RTS-PLAN-002/010` 映射、诊断排序、测试输出、未实机、与 P051–P053/P056/P057 接缝。

## 10. 红线与回执
- 红线：只写 §3；不改 C04/P005/P030/`api.*`/旧源码/构建/CI；不新增 API/错误码/字段/存储格式；不定义 `StockKey` 或资源键别名；不读 MC/世界/注册表/文件、不规划、不分配替代/量子/概率/耐久/燃料备料、不写账本/任务/收据；无静态可变/无时钟/随机/线程/IO；诊断不含原始 NBT/显示名/异常文本；不写团队/服务端。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；实机未做；偏离（无/列表）；未解决（P005 `RecipeCatalog.byOutput` 顺序/不可变实现、P051–P053 的 `PlanDiagnostic` args 约定、P057 对 `contentKey` 稳定性的依赖）；给后继：`RecipeModelNormalizer.normalize`、`RecipeCatalogBuilder.add/addCatalog/build`、`RecipeStableKeys.recipeKey/ingredientKey/outputKey/contentKey/catalogKey`、诊断码映射。
