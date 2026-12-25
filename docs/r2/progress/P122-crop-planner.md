# P122 · 作物育种规划（目标/亲本/轮次/扩种/突变池/随机不承诺/缺料）— 交接

- 状态：**DONE_WITH_CAVEAT · 待豆沙预复核 + 山楂终审**（自验/整树全绿；未实机；未 push/自合；不声称 CropsNH 实际概率/固定轮次）
- 分支/worktree：`pkg/P122-crop-planner` @ `.agents/worktrees/P122-crop-planner`；执行者：糖包（dsh-z122b）
- 基线与开工：总控派工基线 `rewrite-v2@9445eff3`（代码含 P121/P085 等；`git fetch origin rewrite-v2` 因本机 schannel `SEC_E_NO_CREDENTIALS` 失败，使用已有本地 `origin/rewrite-v2=9445eff3`，新 worktree HEAD 即 `9445eff315d78e2efc756268a877f9bd7fba6eca`；`@{u}` 显示 behind2 为过时 remote-tracking 引用差异，未自行 rebase/merge/push）。开工 2026-12-25 17:13:26 +08:00。
- 提交：`a3363141 feat(r2-crops): add deterministic speculative crop breeding planner`（17 生产 +2 lang）；`931f94e4 test(r2-crops): cover crop modes, retention, mutation routes and budgets`（1 个 Option B 测试类 8 @Test）；本交接 docs 后续提交，最终 tip 见回执。
- 写集：`src/rtsAddons/java/com/gtnhrts/rts/addons/crops/plan/**` **17**；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/crops.plan.lang` **2**；`src/test/java/com/gtnhrts/rts/test/addons/crops/plan/CropPlannerTest.java` **1（Option B）**；本 docs **1**，共 **21 路径**。无 API/build/CI/旧代码/他包改动；未新增共享 API 类型；未改 `rtsApi/crops`（不存在/不需要）；P121 模型只读复用。
- 读入：P122 包说明全文、C05 计划/预算/诊断相关、C09 数据边界、实际 P121 `CropSpecies/Id/Stats/Tier/Requirement/CropCatalog/MutationRule/MutationResolver/CropField/FieldSet/FieldSetValidator/FieldOrder/FieldEvaluation/FieldPriority/FieldCell/CropDataSource`、P120 仅上下文（未调用种子工具）、P006/P122 语言约定。未依赖未合入 P055。真实 CropsNH/世界数据未读、未实机。

## 文件与实现（纯 Java `com.gtnhrts.rts.addons.crops.plan`，无 MC/Forge/Gson/IO/线程/时间/随机）

- `CropPlanMode {ACQUIRE_NEW, CROSS_AND_RAISE, RAISE_ONLY, BATCH}`；`CropPlanStatus {READY, BLOCKED, UNCERTAIN, STOP}`；`CropPlanAction {EXPAND_SEED, EXPAND_PARENT, CROSS_MUTATION, RAISE, BATCH_REPRODUCE}`；`CropUncertainty {MUTATION_UNCERTAIN, STAT_UNCERTAIN, DROP_UNCERTAIN, PARENT_LOSS_RISK}`。
- `CropGoal(target, mode, count, stats)`：count 1..1,000,000；**非 BATCH count=希望得到的目标属性达标个体数量；BATCH count=目标物种可访问种子+植株总数（含已有，无历史种子库）**；stats=目标阈值/亲本资格，`CropStats.meets` 是唯一属性判断，不按名字猜。`CropStock.Seed/Plant/Parent(species, stats, count)`：只含玩家可访问库存；count 1..10,000，parent+plant 展开单元上限 10,000（记忆有界）；Seed/Plant/Parent 每种按独立材料计数、不复制同一袋。`CropStock`/`CropPlanRequest(goal,stock,fields,policy,catalog)` 不可变校验。
- `CropFieldModel(FieldSet fields, Map<String,FieldEvaluation> evaluations)`：不伪造环境；经 P121 `FieldSetValidator`/`FieldOrder`：结构非法→missing `field-structure:<reason>`+诊断；disabled 跳过；每块非 disabled 田必须有当前 `catalog.version()` 的 `FieldEvaluation.VALID` 且有 crop cells，否则 missing `field-unverified/id`/`field-unsuitable/id`/`field-stale/id`/`field-no-crops/id` 并诊断 `FIELD_UNAVAILABLE`（fail-closed，不把未评田当可用）。`policy.fieldPriority` 显式优先序；其余按 P121 `FieldOrder`（priority 数值升序→fieldId）保持稳定；`maxFields` 截断。
- `CropPolicy(maxRounds,maxNodes,maxFields,keepLastParents,allowExpansion,mutationUncertainty,fieldPriority)`：硬上限 ceilings 4096/8192/64；空/重复 fieldPriority 校验；`standard()`=32/256/64 keep=true allowExpansion=false mutationUncertainty=true 空优先列表。`keepLastParents=true`：**任何消费种子的 EXPAND_SEED 不消耗该物种最后一粒种子**（仍可保留成年亲本时不消耗最后种子，改用单亲扩繁）；最后种子无成年亲本且保留开→BLOCKED `parent-retention:<species>`。`allowExpansion=false`：需要扩种时 BLOCKED `expansion:<species>`（不是静默扩种）。`mutationUncertainty` 仅显式配置位，**无论其 false/true，所有依赖随机/结果不确定的轮次仍标注不确定性**，不将 false 当作保证。
- `CropPlanDiagnostic(code,messageKey,detail)`：稳定 `CROPS.PLAN.FIELD_UNAVAILABLE/MISSING_PARENT/MISSING_ROUTE/BUDGET_EXHAUSTED/ALREADY_SATISFIED`；消息键 `rts.crops.plan.diag.*`，detail 是 id/token 非本地化文案。`CropPlanBudget(maxRounds,maxNodes,maxFields,usedRounds,usedNodes,usedFields,exhausted)` 记录硬限与实际用量。
- `CropPlantRef(species,stats)`；`BreedingRound(round,fieldId,action,parents,target,plannedOffspring,expectation,waitFor,uncertainties)`：plannedOffspring=规划意图（1，不保证）；expectation 禁止 guarantee/guaranteed/certain/always 字样且全是 "subject to randomness"/"intent only" 措辞；waitFor∈growth/outcome/none（不写实机 tick 时长/概率）；`CropPlanStep(order,round,action,fieldId,summary)` 平面执行视图；`BreedingPlan(goal,status,rounds,steps,missing,uncertainties,diagnostics,budget)` 不可变，READY 不得带 missing。
- **`CropPlanner.plan(request)` 流程**：
  1. catalog 不可用或无目标 species 条目→BLOCKED `catalog-unavailable:<target>` + MISSING_ROUTE；不猜 species。先判目标是否已满足（已满足→READY 零轮，可无田/零预算，带 ALREADY_SATISFIED 诊断，读入不变）。
  2. 模式边界：`RAISE_ONLY` 只允许目标已有 stock，完全不查/不用突变路线，缺→BLOCKED `parent:<target>`；`BATCH` 同理不突变；`ACQUIRE_NEW`/`CROSS_AND_RAISE` 目标不在可访问 stock 时才从 catalog `mutationsFor` 建路线，无法到达→BLOCKED `mutation-route:<target>`+MISSING_ROUTE，绝不虚构突变规则/权重。
  3. 需要工作但无可用田→BLOCKED，missing 保留全不可用原因（empty→`field:none`）；maxRounds 或 maxNodes 为 0→STOP `budget:max-rounds|max-nodes`。
  4. **确定性 BFS 路线**：读取 catalog 实际 rules（按 species 对，species 按 id，候选按 child species、ruleId 排序；rule.weight 不用于概率声明/不展示概率；同 ruleId 去重），从所有 stock 有种子/植株的物种出发按波次可达；回溯收集目标所需规则链（无随机、无 catalog 名猜）。按链序逐规则：先保证每种亲本至少 1（同种需 2）属性满足 `rule.minParentStats()` 的成年单元；不足则先扩种/REPLACE parent 或 `RAISE` 到所需 minParentStats；然后 `CROSS_MUTATION` 用两个不同 Unit（同种必须两个不同 id，不共袋）；子代规划 stats=ZERO 保守，标 MUTATION_UNCERTAIN/STAT_UNCERTAIN/PARENT_LOSS_RISK。
  5. 扩种：缺成年单元时优先可种植种子（按 stats 降序：growth,gain,resistance→原 lot 顺序），`EXPAND_SEED` 消耗 1 粒、下一轮成为 unit；无可用种子但有 1 成年单元时 `EXPAND_PARENT` 只使用该 1 个亲本一次（单字段/单动作；不把同一单元同时给两块田）；无种子无成年→BLOCKED `parent:<species>`。两者均标 DROP_UNCERTAIN/PARENT_LOSS_RISK；保持种源规则见上。
  6. 属性提升 `RAISE`：需要目标属性阈值时选两个不同成年单元（优先属性高者），每轮一次尝试规划一个达到目标阈值的子代（planning intent，不保证；STAT_UNCERTAIN/PARENT_LOSS_RISK），不声称固定轮数/遗传公式；多步路线中间 species 也按规则 minParentStats 提升；属性规则只调用 P121 `CropStats.meets`、不做名称推理、不发明 P121 之外新属性。
  7. `ACQUIRE_NEW` 目标获得（zero 阈值）即 READY 并停止；有非零 stats 时按阈值继续提升（目标达到即停）；`CROSS_AND_RAISE` 先突变得到目标，再按阈值做 RAISE/扩繁；`RAISE_ONLY` 仅对已有目标做扩种/提升；`BATCH` 按可访问种子+植株总数计数，缺数时先确保有 2 个属性达标亲本（不足先扩种/提升，亲本属性不足不直接批量），然后每轮 `BATCH_REPRODUCE` 用两个不同成年亲本（优先达标/高属性），计划新增 1 个目标个体；BATCH 后代标 DROP_UNCERTAIN/PARENT_LOSS_RISK（非零 stats 时新可育亲本及子代按其阈值计划）。总目标数含现有可访问种子/植株/亲本，不含历史种子库、不含不可访问材料/P120 预测。
  8. 田地：每轮仅 1 个动作、按可用田列表 **round-robin**（显式 fieldPriority→P121 FieldOrder）分配，顺序可预测；不超 `maxFields`，不并行在同一轮多田，因此不会在同一轮重复占同一亲本/种子；不建模 7×7 内部播种位置细节（per-field crop cells 仅结构/可用性判断，P121 evaluator 决定田是否有效）→见下 caveat。
  9. 循环：每步 usedNodes++/usedRounds=round；达到 maxRounds 或 maxNodes 仍未满足目标→**UNCERTAIN**，budget.exhausted=true，missing `budget:max-rounds|nodes`+BUDGET_EXHAUSTED 诊断，不当作无解；max 0→STOP。普通缺亲本/缺田/规则不可达→BLOCKED。READY 也可能带 uncertainties，明确只是尝试计划，不是保证结果/概率。
  10. 不自动开始：只读 P121 stock/fields/catalog 入参、不写任何入参/库存/世界/任务/预留、不写日志/网络/文件；无墙钟/随机/线程/静态可变。相同 request→equals 相同 plan（轮次、田、亲本引用、诊断顺序均稳定）。
- **语言**：`crops.plan.lang` en_US/zh_CN 各 **17 键**（title/4 status/5 diag/4 uncertainty/2 wait，全部 `rts.crops.plan.*`，UTF-8 无 BOM）；不改其它语言/总表。

## 验证证据

- Option B 说明（NEED_SHARED_CHANGE）：包说明写纯测试路径 `src/rtsPureTest/...`，但实测 `rtsAddons` 不在 `rtsPureTest` 编译类路径（与 P120 先例一致；build.gradle.kts rtsPureTest 只含纯模块 outputs，不含 rtsAddons）。**不私改 build**，按派工/包说明 Option B 将 P122 唯一测试类放在 `src/test/java/com/gtnhrts/rts/test/addons/crops/plan/CropPlannerTest.java`，用 `r2Test --tests "com.gtnhrts.rts.test.addons.crops.plan.*"` 跑；生产17仍全在纯 `rtsAddons` 包内且静态无 MC/Forge/Gson/IO/线程/时间/Random/System.out（含只读纯 JDK + P121 模型）。**记 NEED_SHARED_CHANGE：若未来希望 P122 纯测直接进 rtsPureTest，需构建所有者将 rtsAddons 或其纯子集加入 rtsPureTest classpath；本包未改 build**。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.test.addons.crops.plan.*" --console=plain` → **BUILD SUCCESSFUL 1m28s**；`CropPlannerTest` **8/8 PASSED /0 failed/0 errors/0 skipped**：①已满足 RAISE_ONLY→READY 0轮/0预算/ALREADY，重复稳定；②仅一粒种子低属性→keepLastParents true BLOCKED `parent-retention`，false 规划 EXPAND_SEED→EXPAND_PARENT→RAISE 全 UNVERIFIED 不确定/expected不保证/同字段；allowExpansion=false→BLOCKED `expansion`；③无田→`field:none`、无评价→`field-unverified`、INVALID→`field-unsuitable`、旧catalog→`field-stale` 全 BLOCKED，已达标无需田 READY；④ACQUIRE_NEW A(自交规则 A+A→T) 一亲本→EXPAND_PARENT→CROSS_MUTATION，亲本A、targetT、MUTATION_UNCERTAIN/PARENT_LOSS_RISK、无概率、两田稳定 round-robin、重复 equals；⑤minParentStats=(3,0,0) 先两轮 RAISE A/B 再 CROSS_MUTATION，无路线→BLOCKED `mutation-route`+MISSING_ROUTE，catalog无目标→BLOCKED；⑥RAISE_ONLY 不突变、CROSS_AND_RAISE 突变→扩一亲本→RAISE（含 STAT/MUTATION 不确定）；⑦BATCH 1 成年→EXPAND_PARENT→BATCH_REPRODUCE 达标总数3，两田；单粒种子保留→BLOCKED，不保留→EXPAND_SEED→EXPAND_PARENT；无stock→BLOCKED parent；⑧fieldPriority 覆盖→`m-mid,z-low,a-high,m-mid` 四轮 BATCH 从2到6；maxRounds=2/maxNodes=2→UNCERTAIN budget.exhausted/BUDGET诊断/2轮；maxRounds=0→STOP。
- **整树门禁**：ASCII mirror `C:\Users\jiran\AppData\Local\Temp\dsh-i26Bkz\r2-p122`（复制已有 Gradle cache 到本 session temp 后）：`.\gradlew.bat r2Check --console=plain` → **BUILD SUCCESSFUL in 2m 41s**；JUnit XML：`rtsPureTest` **208 suites / 877 tests / 0 failures / 0 errors / 0 skipped**（未改纯测；与 mainline README P085 最终计数一致），`r2Test` **123 suites / 540 tests / 0 failures / 0 errors / 0 skipped**（基线 122 类/532 + P122 1 类/8）；合计 **1417 PASSED / 0 FAILED**（基线 1409=纯877+r2Test532，净增8，无回归；P016 ArchUnit/语言键归属/源规则/全部既有绿）。
- 静态：`rtsAddons/addons/crops/plan` 17 文件仅 JDK + P121 model；无 MC/Forge/Gson/旧 com.gtnhrts/IO/线程/随机/时钟/`System.out`（grep 命中的只是 "randomness" 文案与注释）。无 API/build/CI/旧码/别包/资源/语言总表修改。未实机、未打包、未改版本、未压测。

## 偏离 / caveat / 未解决（请评审知悉，非阻断声明）

1. **抽象作物模型，不是 CropsNH 真实机制模拟**：P121 只给冻结 `CropSpecies/CropStats/CropRequirement/MutationRule`，没有真实遗传/生长/掉落/几率函数；本包不发明数值概率/权重结果/固定轮次/真实属性继承。规划把每次 CROSS/RAISE/BATCH 视作一个待观察尝试（plannedOffspring=1 是规划意图），突变子代规划 stats 保守 ZERO；RAISE 子代 stats 是目标意图，不保证。实际结果须 P123/P124 执行观察后重规划（失败/无进展不无限循环，预算到 UNCERTAIN/STOP）。`MutationRule.environment()` 不在此包评估（无世界），可能实际环境不满足导致失败；`MUTATION_UNCERTAIN`/`STAT_UNCERTAIN`/`DROP_UNCERTAIN`/`PARENT_LOSS_RISK` 全列出。`MutationRule.weight()` 仅未用作概率；路线选择按 species/ruleId 稳定排序，不按权重声称最优/更可能。
2. **田/亲本/库存抽象简化**：`CropStock.Plant` 视为可作亲本的成活植株（没有幼苗/成长成熟阶段建模；同 mature）；`CropStock` 只含可访问 stock，不读种子库历史/P120 预测/世界掉落。每轮只执行 **1 个田动作**，多田按稳定优先级 round-robin（无同轮并行多田）；因此保守不重复占用同一亲本/种子，但未最大化并行吞吐，也未建模一块 7×7 田内两株亲本的具体格位/水/耕地摆放。可用田仅通过 P121 结构合法+当前 catalog FieldEvaluation VALID 接受；计划不会重新对目标物种逐格评估环境（P121 evaluation 是每块现有田的作物布局，突变/换种后的新环境需 P123/P098 实际验证）。扩种不明确建模不同物种土壤/水/光照差异，只对给定田 VALID 判据；若向不适用田扩新物种可能实际失败，属未实机限制。
3. **亲本保留/扩种规则为本包策略**：`keepLastParents=true` 只硬约束“不消耗该物种最后一粒种子”；成年亲本用于 RAISE/BATCH/CROSS 不会被消耗（但标 PARENT_LOSS_RISK），`EXPAND_PARENT` 单亲扩繁是抽象策略不保证 CropsNH 可无性繁殖；单粒种子+保留+无成年→BLOCKED，不把同一袋拆给多田。`allowExpansion=false` 全部扩种动作（种/亲本）阻塞；`mutationUncertainty` flag 不用于删除不确定性（始终保留 MUTATION_UNCERTAIN）。P123/P124 应按自身真实机制复核这些策略/失败重规划；不保证这些抽象动作在真实模组都可行。
4. **BATCH 统计口径**：目标总数=可访问 `CropStock` 里目标 species 的 seed+plant+parent 单元（实现把 parent 当成年植株计数）；不含历史种子库/不可访问/未知库存；返回的 READY 是“按每轮 plannedOffspring=1 的规划尝试可达 N”而非真实保证数量；DROPS 可能失败。目标阈值 BATCH 在未达总数时先保证2个达标亲本再扩繁；属性验证仅 P121 CropStats 数值，无真实作物遗传验证。
5. **P121 没有现成 `CropFieldModel`/`CropPlanRequest` 类型**：包说明提到的 `CropFieldModel` 在 P121 实际 API 不存在；本包在自己的写集 `crops.plan` 内定义 `CropFieldModel`（包 P121 `FieldSet`+`FieldEvaluation` 映射）与 `CropPlanRequest/CropPolicy/CropStock/CropGoal` 等规划专用类型，未改共享 API、未新增 `api.crops`、未修改 P121。若评审认为应提升某些类型到共享 API，需另立变更（本包无该写集权限）。
6. **Option B `NEED_SHARED_CHANGE`**：如上，测试在 `src/test/java/com/gtnhrts/rts/test/addons/crops/plan/CropPlannerTest.java` 经 r2Test 跑（内联引用 P121 test fixtures `CropTestFixtures`，仅在测试使用；生产不依赖 fakes）；纯源集 rtsPureTest 无 rtsAddons classpath，是构建层限制非本包可修。未改 build。
7. **未实机/未接 P123/P124/P119**：无真实 CropsNH/世界/任务/种植/收获/掉落验证，未读实时 world snapshot，不调用任何外部 API/网络/团队；不自动开始任何动作；无真实延迟/吞吐/性能基准、无独立 reviewer。所有测试为纯规划 fake catalog/stock/FieldEvaluation；尚未接 P123 执行回执、P124 driver/取消/重规划、P112 UI、P103 诊断（稳定 codes/message keys 已给出供接）。未打包/未升级版本/未 push。

## 给后继 / 回执

```text
P122 crop-planner 回执（糖包 dsh-z122b）
- 结论：DONE_WITH_CAVEAT（抽象规划，不模拟真实 CropsNH 概率/遗传/成长；未实机）· 待豆沙预复核→山楂终审
- worktree .agents/worktrees/P122-crop-planner / branch pkg/P122-crop-planner；基线9445eff3；开工17:13:26；clean未push/自合
- 提交：a3363141 feat（rtsAddons/addons/crops/plan17生产 + en_US/zh_CN crops.plan.lang2，各17键）、931f94e4 test（src/test OptionB CropPlannerTest8 @Test）、本docs交接；总21路径
- 定向 r2Test `com.gtnhrts.rts.test.addons.crops.plan.*` BUILD SUCCESSFUL 1m28s → 8/8 PASSED
- 整树 ASCII r2Check BUILD SUCCESSFUL 2m41s → rtsPureTest 208 suites/877 tests/0fail；r2Test 123 suites/540 tests/0fail；总1417/0（基线1409=877+532，净增8无回归；语言/P016全绿）
- 输入 API：P121 CropCatalog/FieldSet/FieldEvaluation/FieldOrder/CropStats.meets/MutationRule；规划类型在crops.plan；不依赖P055/不改API/build；测试Option B记 NEED_SHARED_CHANGE
- 行为：4模式；目标/缺料/缺亲本/路线不可达→BLOCKED+missing+diagnostics；预算→UNCERTAIN/STOP；keepLastParents只护最后种子；allowExpansion=false阻塞；扩种种子/单亲；规则minParentStats先RAISE；BATCH统计可访问seed+plant+parent；重复/输入只读/无随机墙钟；随机轮次全标不确定、不承诺概率/轮次
- Caveats：抽象作物机制/L3环境不评估/单动作round-robin不并行多田/Plant均视为成熟/策略扩种非真实验证；真实CropsNH实机未做、P123/P124未接、无独立reviewer
```

## 下一步

- 等待豆沙预复核 + 山楂终审；若要求更强 CropsNH 机制/田内并行动作/真实适配，按指示在本包写集新增修正提交（不自行越界到 P121/API/build/旧码，不自行 push/merge）。
