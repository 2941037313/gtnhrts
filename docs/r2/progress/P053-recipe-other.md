# P053 · 匠魂/铁路/NASA/其他配方读取 — 交接

- 状态：**DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS（纯模型/映射/Reader/布局/限制与 fixture 契约全测；真实可选模组扫描仅 GT 特殊映射为部分反射实现，Tinkers/Railcraft/NASA/water 为 probe-only fail-closed，未实机）· DONE_PENDING_MERGE**
- 分支 / worktree：`pkg/P053-recipe-other` @ `.agents/worktrees/P053-recipe-other`
- 基线：从 `rewrite-v2@22e4dfd` 新建，最终 rebase 最新 `rewrite-v2@e244955`（docs tip；代码同 `269ef33`，含 P125/P117/P056/P106/P052/P051/P050 等）
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增）

- `src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/other/` **22 生产文件**：
  `package-info, OtherReadContext, OtherReadLimits, OtherSourceTable, OtherSourceStatus, OtherRecipeSnapshot, OtherScanIssue, OtherRawRecipe, OtherRawInput, OtherRawOutput, OtherLimitation, OtherRecipeLimitations, OtherChanceCodec, OtherRecipeLayout, OtherRecipeLayoutIndex, OtherRecipeDiagnostics, OtherRecipeMapper, OtherRecipeReadResult, OtherRecipeReader, OtherRecipeSource, OtherRecipeScanner, McOtherRecipeScanner`。
- `src/test/java/com/gtnhrts/rts/automation/recipe/other/` **6 测试类 / 20 @Test**：
  `TinkersSmelteryReadTest` 3、`RailcraftCokeOvenReadTest` 2、`GtSpecialMapsReadTest` 3、`NasaWorkbenchReadTest` 3、`WaterFillReadTest` 2、`OtherRecipeBoundaryTest` 7。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.recipe.other.lang`：各 **22 键**（`rts.automation.recipe.other.diag.*`，同键、UTF-8 无 BOM）。
- 新增本交接 + README 证据。未改 API/P005/P030/P050/P054/P051/P052/P056/构建/CI/旧源码/旧测试/其它语言/VERSION。

## 实现摘要（纯逻辑/接口）

- **Context/Limits/Issue**：`OtherReadContext(catalogId,revision,tick,RecipeModelLimits,OtherReadLimits)` 非空/>=0 校验 IAE；`OtherReadLimits.standard()=2000/20000/64/16/64` 全>0。`OtherScanIssue(sourceId,severity,messageKey,args)` args 仅 String/Integer 不可变；`OtherChanceCodec` 0→10000bp、1..10000原值、越界 IAE/valid=false。
- **Raw**：`OtherRawInput(anyOfItems,anyOfFluids,count,use,chanceCode,batchQuantum,toolUsesPerBatch)` 纯值不可变；`OtherRawOutput(item,fluid,count,chanceCode,role)`；`OtherRawRecipe(sourceId,machineGroup,kind,inputs,outputs,durationTicks,conditions,fuel,flags,layoutHints,verification)` 深/不可变复制（flags/hints 不可变）。`layoutHints` 为 `Map<String,String>`（约定键 `gridWidth/gridHeight/slotToInput(逗号分隔)/toolInput/castInput/controllerSlot/emptyContainer/filledContainer/containedFluidMb`；物品类 hint 值为对应 ItemKey.canonical()）；`verification` 必须为 `"verified"` 才发布，否则跳过 `unverified`。
- **Limitations**：`OtherRecipeLimitations` 冻结 **13** 条（tinkers3：tool_station/part_assembly/infitool_assembly；railcraft2：full_bucket_fill/canning；nasa1：tier2_plus；chisel2：hand/tool_durability；cauldron1：water_mix；water2：infinite_source/non_water_container；gt.cokeoven/gt.industrialcokeoven 各1：unregistered_special_map），`all()/of(sourceId)` 不可变；`OtherLimitation(sourceId,key,scope,args)` args 仅 String/Integer。Mapper 对结果中 active source 每源发 **一次** INFO 聚合诊断（`reason=limitations`, args `{count}`, nodeKey=sourceId），不重复每个 recipe；`OtherRecipeReadResult.limitations` 始终导出全部13条冻结清单。
- **OtherSourceTable**：冻结 8 源（顺序 tinkers.smeltery、railcraft.coke_oven、gt.cokeoven、gt.industrialcokeoven、nasa.workbench、chisel、cauldron、water.fill），每源 `sourceId/machineGroup/apiMode/probeTargets/requiredTargets/limitations/versionProbe`；machineGroup 映射 `tinkers.smeltery/railcraft.coke_oven/gt.cokeoven/gt.industrialcokeoven/nasa.workbench/gt.industrialchisel/cauldron/water.source`；apiMode：tinkers REFLECTION、railcraft COMPILE_ONLY、gt四源 GT_DIRECT、nasa REFLECTION、water REFLECTION。`all()/frozen()/find/sourceIds` 只读。`OtherSourceStatus(sourceId,available,reason,apiMode,verification)` + available/unavailable 工厂。
- **Snapshot/Result**：`OtherRecipeSnapshot(observedAtTick,sources,issues,statuses)`（第4组件 statuses 为接口扩展，3参便捷构造默认空 statuses；见 caveat）；`OtherRecipeReadResult(catalog,layouts,limitations,statuses,issues)` 不可变。
- **Mapper**（`OtherRecipeMapper.map(ctx,snapshot)` 纯、无状态）：
  - active sources = snapshot raw sourceId ∪ status sourceId，按 sourceId 排序逐源处理；raw 保持 source 内原序；每个 raw 分配稳定 sample `<sourceId>#<source内原序号>`。
  - 源不可用（status.available=false）：跳过该源全部原始行；若 snapshot issues 未含同源同 reason 则补 `OtherScanIssue`（`source_failed/api_mismatch/source_unavailable`→ERROR，其它→WARN），不把不可用当无配方；unknown source→ERROR `source_unavailable`；table 存在但 status 缺失→默认 available（fixture 便利，真实 scanner 总会出 status）。
  - `verification!="verified"`→WARN `unverified` 跳过；条件/flags 防御校验；空 inputs→`no_input`；inputs>maxInputs→WARN `limit_exceeded`；每输入：物品/流体 anyOf 各自 canonical 排序去重（不跨 kind 合并）、空→`invalid_input`、总替代数>maxAlternatives→WARN `limit_exceeded`；CONSUME chanceCode 经 `OtherChanceCodec` 越界→`invalid_chance`；非 CONSUME 要求 chanceCode==0 且 mapper 输出 consumeChanceBp=0；count/use/batchQuantum/toolUses 按 P005/P050 规则校验（CONSUME count>0 tool0；CIRCUIT count0 tool0 chance0；batch>0整除；TOOL/CATALYST chance0）→`invalid_input`；输出保持 raw 序（先物品后流体由 raw/scanner 保证）：恰一 item/fluid、count>0、chance 解码、role 非空、PRIMARY<=1，否则 `invalid_output`/`invalid_chance`；空输出→`empty_output`；duration<0→`invalid_duration`，railcraft 或 gt.*（除 cauldron）duration<=0→`missing_duration`；未知 sourceId→`source_unavailable`。
  - RecipeId：`prefix/<16hex>`（占位 `prefix/_` 的 P050 contentKey 前16位）；prefix = tinkers:smeltery / railcraft:coke_oven / gt:cokeoven / gt:industrialcokeoven / nasa:workbench / chisel:industrial / cauldron:wash / water:fill；sourceId 恒为 raw.sourceId；经 P050 CatalogBuilder 归一/去重/冲突拒绝/排序；碰撞交 P050 冲突规则拒绝并诊断。
  - 布局：`OtherRecipeLayout(recipeId,sourceId,gridWidth,gridHeight,slotToInput,toolInput,castInput,controllerSlot,emptyContainer,filledContainer,containedFluidMb)`；hints 未知键/非整数/宽高不一致/slot 数不符/索引越界/物品 canonical 未在 raw 输入输出键中解析→WARN `unverified` 跳过该配方（不猜）；槽索引指向最终 `Recipe.inputs` 下标；每发布配方产出一条 layout（无 hints 则全默认 grid0/null/0）；Index 不可变、layoutOf/all(recipeId排序)、重复 IAE、equals/hashCode。
  - 限额/诊断：每源有效映射>maxRecipesPerSource→该源整组不发布+ERROR `limit_exceeded`（args count/limit/sample=sourceId）；按 sourceId 顺序总有效数超过 maxRecipesTotal→当前源整组不发布并停止后续+ERROR 列当前首个未发布 sourceId；issues 按 `(sourceId,messageKey)` 聚合，args `{count,[limit],sample<=3排序}`，severity取最高，最终按 `(sourceId,messageKey,args规范串)` 排序；`maxIssues` 同时约束 issues 列表与合并诊断（含 P050 builder诊断/limitations），超限追加 ERROR `limit_exceeded` nodeKey=`other`；`OtherRecipeDiagnostics` 仅复用 `RTS-PLAN-002`、键前缀 `rts.automation.recipe.other.diag.`、stageIndex=-1、nodeKey=sourceId、args String/Integer；不新增错误码/RecipeIssue/旧UNAVAILABLE。
  - P050 Builder 输出最终 catalog；layouts 只为最终 catalog 中保留的 recipeId 输出；同内容重复 raw 被 Builder 合并、layout 去重；result.limitations 全量13，statuses 按 sourceId 排序（含 scanner statuses）。
- **Reader/Source/Scanner**：`OtherRecipeReader.readAll/readSource/sources`；`readSource` 仅接受 OtherSourceTable 已知 sourceId（未知/null IAE），过滤 raw/status/issues 到该源，若扫描无该源 status 则合成 unavailable `provider_unavailable` 显式诊断；`sources(ctx)` 对 8 源各返回 `OtherRecipeSource`（`sourceId/revision=ctx.revision/available/read`），available 来自本次扫描 status；`read()` 每次调用 `readSource` 重新 `scanner.scan`，无缓存；不可用源返回空目录+显式诊断；编程错误 null ctx/scanner/未知 source IAE。

## 真实适配器 McGtRecipeScanner（唯一 MC/模组适配）

- 无 MC/模组/GT import；全反射 `Class.forName(...,false)`/字段/方法，全部 try/catch；只读不调用 fill/drain/add/remove/点击/开窗。无依赖/编译配置改动。
- **GT 特殊映射（gt.cokeoven/gt.industrialcokeoven/chisel/cauldron）部分反射实现**：读取 `RecipeMap.ALL_RECIPE_MAPS` 中 `gt.recipe.cokeoven/gt.recipe.industrialcokeoven/gt.recipe.industrialchisel/gt.recipe.cauldron`；缺 class/map→status unavailable `provider_unavailable`/`source_unavailable` + issue；从 RecipeMap `getRecipeList`/`mRecipeList` 逐 GTRecipe 反射 `mInputs/mOutputs/mFluidInputs/mFluidOutputs/mInputChances/mFluidInputChances/mOutputChances/mFluidOutputChances/mSpecialItems/mDuration/mEUt`；构造 OtherRawRecipe（验证状态 `verified`）；条件按源硬编码：cokeoven minTier0 formedtrue maintfalse、industrial EU/t 档位 minTier+formedtrue+mainttrue、chisel 电压档 machineGroup gt.industrialchisel formedfalse maintfalse、cauldron minTier0 duration>=0 formedfalse maintfalse；fuel=null flags空 hints空。chisel `mSpecialItems` 非空→不发配方+WARN `tool_semantics_unverified`；`mAltFluidInputs` 非空→WARN `unverified` 跳过；NBT stack/tag→`unreadable_input`；机会数组长度不符→`chance_mismatch`；空输出/缺时长/tier越界→对应 WARN 跳过；单配方异常隔离。
- **Tinkers/Railcraft/NASA/water.fill 仅 probe-only fail-closed（未实现真实提取）**：`OtherSourceTable.requiredTargets` 逐 class/member `Class.forName(false)`/declared字段方法探测；缺类→status unavailable `provider_unavailable`+WARN；缺成员→`api_mismatch`+WARN；即使全部探测通过，本包仍未验证其真实提取 schema，故统一 fail-closed unavailable `api_mismatch` + WARN `api_mismatch` sample `extraction_unverified:<sourceId>`，**不发射伪造/猜测配方**。因此真实模组环境目前只有 GT 四特殊映射可能发布，其余四源全部显式 unavailable，需后续 P147/后续补真实适配。
- scan 逐源生成 8 个 status；issues 受 maxIssues 限制并超限追加 ERROR `limit_exceeded`；issues 最终按 `(sourceId,messageKey,args)` 排序；无后台线程/缓存/文件/网络/日志。

## 验证证据（TEMP ASCII 镜像，最终基线 e244955；代码同 269ef33，r2Check 在该代码树执行）

- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.recipe.other.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 36s**；**20/20 PASSED**（Tinkers3/Railcraft2/GtSpecial3/Nasa3/Water2/Boundary7；0 failed/error/skipped）。
- 整树：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m 51s**；纯测试 **676/676 PASSED**（160 纯 XML 套件 bad0）；`r2Test` **245/245 PASSED**（57 类 = 集成基线 225 + P053 6类20）；总 **921/921 PASSED**。
- 语言 en/zh 各 **22** 键 diff0；生产22/测试6类；`other` 生产 import 仅 `api.*`/`autocore.recipe.model`/JDK，无 MC/GT/模组/Gson/旧`com.gtnhrts.*`/StockKey/ClickOp/IO/线程/墙钟/System.out；无静态可变/缓存。

## Caveat / 未验证与偏离

1. **真实模组扫描大面积未实现（BLOCKED_MC_TEST_HARNESS）**：6 测试类全 fixture/fake snapshot；`realOptionalModScannerSmokeFailsClosedWithoutThrowing` 只证明 McGt 无异常返回快照/status/issue 有界，不等于真实 Tinkers/Railcraft/NASA/GT/Chisel/接水/炼药锅成功读取。Tinkers/Railcraft/NASA/water 四源为 probe-only unavailable（即使类在也 `api_mismatch extraction_unverified`）；GT四特殊映射反射为最佳努力，字段名/RecipeMap 结构/特殊槽/工具语义/概率/电压条件未实机；真实客户端/存档/模组版本按 P147 实机记录。
2. **GT 反射限制**：`mAltFluidInputs` 直接 `unverified` 跳过（无替代流体展开）；`mSpecialValue`/热值/洁净/电路/特殊槽未按 GT 完整规则解析，非 chisel 的 `mSpecialItems` 仅反射为 CATALYST 输入；`mSpecialItems` 对 chisel 一律 `tool_semantics_unverified` 跳过；NBT stack/tag/fluid 跳过 `unreadable_input`；item/fluid 只取 registry名+meta / fluid.name+amount，不经 P030 CanonicalNbt/矿辞通配展开；GT map 未注册/其它 GT 映射不读；无 compileOnly Railcraft/NASA/Tinkers API 依赖（仅反射/探测）。
3. **接口/类型偏离与未冻结细节**：
   - `OtherRecipeSnapshot` 增加第4组件 `statuses`（3参便捷构造默认空），文档表列快照字段仅 observedAtTick,sources,issues；为使 Mapper 纯函数能表达每源 available/reason/apiMode/verification，扩展接口需总控确认。
   - `OtherRawRecipe.layoutHints` 具体类型未在文档冻结，本包采用 `Map<String,String>`（约定键/值为 canonical 或十进制整数）；`verification` 采用 String `"verified"`；`OtherRawRecipe` 构造器不校验 source-specific kind/machineGroup/fuel/conditions 语义，Mapper 通用校验+源级 duration 规则，依赖 Scanner/raw 正确填充；真实 scanner 部分未必满足。
   - `OtherSourceTable.Entry` 的 probe/required target 字符串（class#member）为本包初版近似清单，未与目标模组 JAR 逐一核对；Railcraft apiMode 标 COMPILE_ONLY 但实现仅反射探测且未添加 compileOnly 依赖。
   - `OtherRecipeReadResult.limitations` 始终全量13条（含不活跃源）；诊断只为 active source 各发一次 `limitations` INFO。`available=false` 时若 status.reason 为空用 `provider_unavailable`；reason 非本包已知键时可能没有对应语言键（scanner 只发已知键）。语言22键仅覆盖本包代码实际发出的 reason 与 limitations。
4. **规则/数据细节**：Node `OtherRecipeMapper` 非 CONSUME raw chanceCode 必须为0（主映射输出0）；CONSUME chanceCode走0→10000；tinkers fixture 的燃料换算 `minUnits=1,burnTicksPerUnit=1000` 为测试显式冻结值，非真实模组公式验证；tinkers/railcraft/nasa/water 语义（百毫桶 mB、cast/tool/container layout hints、batchQuantum=1、duration=0）为 fixture 契约示例；真实数据映射未验证。
5. **P050/P054/P057 后继未接**：P054 尚未登记 8 机器组（`tinkers.smeltery/railcraft.coke_oven/gt.cokeoven/gt.industrialcokeoven/gt.industrialchisel/cauldron/water.source/nasa.workbench`）；P055/P057/P060/P066/P075/water.source 站点来源/概率与燃料/工具耐久/回收购物单等均未接；不发布动态/随机/不可读/未验证；`water.fill` 仅水容器且不消耗水输入（无限源限制已公布），非水/未注册由 scanner issue 表达；P053 不重复 P051/P052 通用映射；GT 四特殊映射已由 P052 排除，本包映射但未实机。无独立 reviewer/未打包未递增版本。

## 回执

```text
P053 recipe-other 回执（年糕）
- 结论：DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS（纯映射/Reader/布局/限制与fixture契约完成；真实Tinkers/Railcraft/NASA/water提取未实现，GT四特殊映射反射部分实现未实机）
- 写集：automation.recipe.other 22生产 + 6测试类20 @Test + 双语各22键 + 交接/README；严格§3
- 提交：feat 5ceeecc + test c07433e（最终 rebase 后；docs acd943b）；最终基线e244955（代码同269ef33）
- 验证：定向 r2Test --tests other.* 20/20 PASSED（BUILD SUCCESSFUL 36s）；整树 r2Check BUILD SUCCESSFUL 2m51s；纯676/676（160类）+r2Test245/245（57类）=总921/921；语言diff0；静态红线0命中
- 实机：未做；未打包/未递增版本；无独立reviewer
- 偏离/限制：真实四源probe-only api_mismatch extraction_unverified；GT反射字段/替代流体/工具语义限制；Snapshot+statuses第4组件；layoutHints Map<String,String>；SourceTable探测清单近似；limitations全量13/诊断仅active source；非CONSUME chanceCode仅0；P054/P057/P060/P066/P075未接
```

## 给后继

- **P054 machine-catalog**：登记上述8个机器组 MachineSpec；`result.statuses`/`OtherSourceTable.machineGroup` 为机器组键源；未登记组由 P057 报 `RTS-PLAN-004`（站点缺口），不误报缺料；`water.source` 站点来源与 `gt.industrialcokeoven`/`gt.industrialchisel` 形态需实例核对。
- **P057/P060/P066/P075**：读取 `OtherRecipeReadResult.catalog`（P050 归一配方）、`layouts.layoutOf(recipeId)`（grid/tool/cast/controller/empty/filled/containedFluidMb）与 `limitations`；GC/IC2/GT 不重复读取；回收/方向/概率/工具耐久/燃料/成本分别归 P056/P060/P061；不可用源必须按 status/诊断显式传播，不当无配方。
- **P147 实机**：按 `04 K10` 记录实例/模组版本/步骤/证据；优先补 Tinkers Smeltery（熔炼/合金/浇铸）、Railcraft 焦炉（cookTime/creosote）、NASA Tier-1/2 区别、Chisel 工具耐久、GT 特殊映射字段、炼药锅/接水容器枚举；未核对前保持 fail-closed 限制。
