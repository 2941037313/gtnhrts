# P050 · 配方/配料/输出/条件模型与目录 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `a3c6691`**（最终 clean 分支 `pkg/P050-recipe-model @ 29a7656`，提交 `1731bde` feat / `f196547` test / `29a7656` docs，基于合法最新 `366645e`；曾因消息交叉误删未提交worktree，经年糕TEMP自验镜像与总控rescue `r2-p050-rescue\src`完整恢复全部源码/测试/语言后重新提交，无内容损失；2026-12-25 09:42 总控复核合入；独立 ASCII 镜像实际 `compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 1m21s，**591 PASSED / 0 FAILED** = 纯测试545（既有531含P10413 + P050新增14：RecipeCatalogBuildOrder5/RecipeCatalogModel3/RecipeModelValidation3/RecipeStableKeys3；133纯套件bad0，含P016 ArchUnit/语言守卫全绿）+ r2Test46（含P13017）；与年糕14/14、整树591/0一致无回归。无独立reviewer、纯模型未接P051-P053/P057/P019-P022、未实机/未打包/未改版本）
- 分支 / worktree：`pkg/P050-recipe-model` @ `.agents/worktrees/P050-recipe-model`
- 基线：从 `0c419b2` 新建并最终 rebase 到最新 `rewrite-v2@366645e`（含 P104 合入 `0c351ff`/P130；**不含P141，P141为独立在途分支**）
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增）

- `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/model/` **8 文件**：`package-info.java`、`RecipeModelLimits.java`、`RecipeModelResult.java`、`RecipeModelDiagnostics.java`、`RecipeModelNormalizer.java`、`RecipeContentEncoder.java`、`RecipeStableKeys.java`、`RecipeCatalogBuilder.java`。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/recipe/` **4 测试类 / 14 @Test**：`RecipeCatalogModelTest` 3、`RecipeModelValidationTest` 3、`RecipeStableKeysTest` 3、`RecipeCatalogBuildOrderTest` 5。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.model.lang`：各 30 键 `rts.automation.recipe.model.diag.*`，双语言同键/UTF-8 无 BOM。
- 新增本交接 + README 状态/证据。未改 API/P005/P030/构建/CI/旧源码/旧测试/其它语言/VERSION；无 `StockKey`/资源别名/新错误码。

## 实现摘要

- **Limits/Result**：`standard()=20000/16/16/64/64/128`，全正；`RecipeModelResult` accepted 时 recipe 非空+diagnostics可空转空；rejected 时 recipe=null、diagnostics非空；全不可变。
- **Diagnostics**：仅复用 `RTS-PLAN-002`（模型非法/冲突/超限）、`RTS-PLAN-010`（batchQuantum）；消息键 `rts.automation.recipe.model.diag.<reason>`；`stageIndex=-1`；args 仅 String/Integer/Long/Boolean 不可变；提供确定性 `sortKey=(code,nodeKey,messageKey,args canonical)` 与 `sorted()`。
- **Normalizer**：无状态；`limits==null`→IAE，`raw==null`→rejected `RTS-PLAN-002` `recipe_null`；不抛数据异常、不部分归一；逐项校验并给字段理由（id/source/machineGroup/kind/duration/flags、inputs/outputs计数上限、OutputSpec、Ingredient、batchQuantum、conditions、fuel）。合法则复制不可变：items/fluids各自按 canonical 排序去重、跨 kind 不合并；controller按canonical排序去重、allowedMachineIds去重排序；inputs/outputs顺序保留；flags按enum名排序；fuel归一；不改 raw。
  - 规则按 P050 §5/C04：inputs 1..maxInputs、outputs 1..maxOutputs、至多1 PRIMARY；CONSUME count>0/toolUses=0；CIRCUIT count=0/toolUses=0；TOOL toolUses>0；CATALYST toolUses=0；非CONSUME consumeChanceBp=0；batchQuantum>0 须 count>0 且整除（否则010），count=0 须 q=0；alternatives/ids/字符串长度上限；fuel=null接受，非空须替代非空/minUnits>0/burnTicks>0/alternatives上限；conditions minTier/heat>=0、requiredCircuit>=-1、controller/allowed空串拒绝与上限。
- **ContentEncoder**：`encode(Recipe)` 返回确定性规范串：固定字段顺序 `sourceId,id,kind,machineGroup,inputs,outputs,conditions,fuel,durationTicks,flags`；字符串按 UTF-8 字节长度前缀 `len:value;`、null=`~`；inputs/outputs保序；anyOf按canonical排序去重；controller/machineIds/flags按名排序；整数十进制；无 `toString()/hashCode()` 结果参与、不用Map迭代序；非法形状（null/空输入输出/缺字段）→IAE，不读外部状态。
- **StableKeys**：`recipeKey=id.canonical()`；`ingredientKey=<key>#in/<i>`；`outputKey=<key>#out/<i>`；`contentKey=SHA-256(encode(recipe))` 64位小写hex；`catalogKey=catalogId+"@"+revision+"#"+SHA256(按recipeKey升序（同key按contentKey）的 recipeKey+"\t"+contentKey+"\n")`，不纳入诊断/列表顺序；每次 `MessageDigest.getInstance("SHA-256")` 新建；算法缺失→ISE。
- **RecipeCatalogBuilder**：构造校验 catalogId/revision/limits；`add` 归一/拒绝收集诊断；`addCatalog` 保留源诊断并追加源配方（逐条经归一）；内部仅收集不可变输入，`build()` 无副作用可重复。
  - `build()` 按 recipeKey 分组：全组同 contentKey→合并一条；异 contentKey→整组丢弃+ERROR `RTS-PLAN-002` `duplicate_conflict` args `{recipeId,count}`；保留组按 recipeKey 升序；超 `maxRecipes`→保留排序前N+ERROR `limit_exceeded` args `{maxRecipes,received}`；诊断合并源诊断后按 `(code,nodeKey,messageKey,args规范串)` 稳定排序；返回不可变 `RecipeCatalog`；不依赖添加顺序/哈希序。

## 验证证据（TEMP ASCII 镜像，最终基线 366645e）

- `.\gradlew.bat compileRtsAutoCoreJava --console=plain --no-watch-fs` → BUILD SUCCESSFUL。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.recipe.*" --console=plain --no-watch-fs` → BUILD SUCCESSFUL；**14/14 PASSED**（CatalogModel3/ModelValidation3/StableKeys3/CatalogBuildOrder5；0 failed/error/skipped）。
- `.\gradlew.bat r2Check --console=plain --no-watch-fs`（含 P016 ArchUnit/语言守卫、P130/P141 合入）→ **BUILD SUCCESSFUL in 58s**；纯测试 **545/545 PASSED**（基线531含P10413+P05014；**133** 纯XML套件bad0）；`r2Test` **46/46**（16套件）；总 **591/591**。
- 生产红线扫描0命中（无 MC/Forge/LWJGL/旧 com.gtnhrts/Gson/文件IO/线程/锁/concurrent/System.out/墙钟/随机/静态可变）；语言键 en/zh各30、diff0、缺失reason0。

### 覆盖摘要（14）

- **RecipeCatalogModelTest(3)**：合法富配方归一（多替代/TOOL/CATALYST/CIRCUIT/概率输出/燃料；items/fluids/controller/machineIds/flags排序去重、inputs/outputs保序、raw不变；contentKey 64hex两次相同）；null raw/空输入/空输出/超限/超长拒绝且不给半成品；TOOL/CATALYST二次规则拒绝；API构造器直接拒绝双PRIMARY/双item+fluid/非法count/chance/Q整除等；010诊断键/码。
- **RecipeModelValidationTest(3)**：limits/空形状/超alts/超ids/超长返回诊断不抛数据异常，非法limits IAE；API硬形状守卫+TOOL/CATALYST二次校验；合法quantity q=5整除10与q=0推导接受、CATALYST/TOOL合法；fuel=null接受；非法fuel API拒绝；diagnostic stage=-1/非法code/非法arg类型拒绝。
- **RecipeStableKeysTest(3)**：anyOf乱序/重复归一同值/contentKey同，item与fluid跨kind保留不合并，canonical向量/位置键/负下标IAE/null encode IAE；inputs顺序、outputs顺序、duration、flags、fuel任一变化改变contentKey；catalogKey顺序无关、忽略诊断、随catalogId/revision/content变化、64hex格式。
- **RecipeCatalogBuildOrderTest(5)**：同key同content合并1条无冲突/byId/byOutput命中/重复build一致；同key异content整组丢弃+ERROR duplicate_conflict(args recipeId,count)/两种添加顺序同/同content不冲突；不同配方正反添加同recipes/诊断/catalogKey；maxRecipes=1保留排序前缀+ERROR limit_exceeded(args maxRecipes,received)/重复build；addCatalog保留源诊断+无效配方WARN+诊断按sortKey排序。

## Caveat / 偏离

1. **P005 API 已前置拒绝部分非法形状**：`OutputSpec` 双item+fluid/空/count<=0/chance越界、`Ingredient` 非法use/count/quantum/非CONSUME概率、`FuelSpec` 空/<=0、`RecipeConditions` 负值/空机器ID、`Recipe` 双PRIMARY等在 `api.recipe` record 构造器已抛 IAE，无法通过公开API构造非法 `Recipe` 给 Normalizer 观察；测试对这些断言 API IAE，对 Normalizer 可达规则（空inputs/outputs、limits、TOOL toolUses<=0、CATALYST toolUses>0、字符串/集合上限等）实测返回诊断。Normalizer 仍保留防御性 Q/形状检查（若未来通过反序列化/反射绕过 API 可捕获，正常公开路径不可达）。`RTS-PLAN-010` 的非法 Q 无法经 P005 构造器到达 Normalizer，故以 `RecipeModelDiagnostics.quantum` 单测键/码并断言 API 拒绝。
2. **flags 空集**：P050 §5 “flags 非空”存在歧义；P005 `Recipe` 允许空 Set 且多数普通配方无特殊flag，本实现将空 flags 视为合法（非空仅要求非null元素），编码按名排序空集。若总控要求 flags 必须非空需一行调整并补测试。
3. **Diagnostic reason 名**：P050 只冻结消息键前缀 `rts.automation.recipe.model.diag.<reason>` 与总码，未逐项冻结 reason 字符串；本实现自定义30个稳定reason（recipe_null/id_invalid/.../duplicate_conflict/limit_exceeded），均在双语片段成对登记，后继 P051–P053/P057 应按既有码+键消费，不另造别名。
4. **未实机/未接后继**：纯模型与摘要，无 P051–P053 真实配方读取、无 P057 规划接入、无 P019/P021/P022 运行；未实机、未打包、未递增版本；无独立reviewer，待总控复核。

## 回执

```text
P050 配方模型回执（年糕）
- 结论：DONE_WITH_CAVEAT（待总控复核合入；纯模型）
- 写集：8 生产 + 4 测试类14 @Test + 双语各30键 + 交接/README；严格§3，无其它文件修改
- 验证：autocore.recipe.* 14/14 PASSED；r2Check on 366645e BUILD SUCCESSFUL 58s，纯545/545（基线531含P10413+P05014，133套件bad0）+r2Test46/46=591/591
- 实机：未做/未打包/未递增版本；无独立reviewer
- 偏离：P005 API 预拒绝部分非法形状（Normalizer 防御代码不可从公开API到达）；空 flags 接受；reason 名称自定义30键；未接 P051-P053/P057；详见上
```

## 给后继

- **P051–P053**：只读产出 C04 `Recipe/Ingredient/OutputSpec/RecipeConditions/FuelSpec`，交 `RecipeModelNormalizer.normalize(raw, RecipeModelLimits)` 或 `RecipeCatalogBuilder.add/addCatalog`；不要复制归一/校验规则；用 `RecipeModelResult.diagnostics()`/`catalog.diagnostics()` 转读侧诊断。
- **P056/P057**：消费归一 `Recipe`、`RecipeStableKeys.recipeKey/ingredientKey/outputKey/contentKey`、`RecipeCatalogBuilder.build()` 的不可变目录；`catalogKey` 仅依赖目录身份/修订与内容，用于稳定引用/失效；诊断码只读 `RTS-PLAN-002/010`，不新增。
- **P076/P077**：用 `recipeKey`/`contentKey` 做稳定索引/收藏引用；`Recipe` 不可变可并发只读，纯函数无静态可变。
