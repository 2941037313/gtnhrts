# P121 · 作物数据、突变、需求与农田模型 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `f03882a`**（最终clean分支 `pkg/P121-crop-model @ 1228b88`，基651df63，提交 `5e4bac0` feat / `e3d597e` test / `1228b88` docs；2026-12-25 12:00 总控复核合入；最新含P034/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAddonsJava r2Check --no-daemon` BUILD SUCCESSFUL 2m31s，**1028 PASSED/0 FAILED** = 纯测试696（既有，166套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test332（既有297+P12135：CropCatalog6/MutationResolver6/FieldGeometry6/FieldRequirement4/FieldPriority4/CropsNhOptional4/CropModelRuntime5；全部bad0）；与面包旧基线676+260=936一致无回归。diff39路径=addons.crops.model28生产+en/zh lang各24键（同集）+src/test7测试类+fixture35用例+交接，仅本包无API/build/旧源。**总控批准Option B**：rtsAddons不在rtsPureTest classpath，全部35测试放src/test/java/.../addons/crops/model/**由r2Test，不改build/无空壳，真实NEED_SHARED_CHANGE。实现：不可变物种/需求/规则模型；无向对MutationResolver返全部候选与未知/不可用原因无随机概率必出；CropDataSource.base调用方注入生产无硬编码物种表，CropsNH按类名懒探测/mapped合并，缺/版本不符/不可映射仅可选源UNAVAILABLE不import；CropCatalog SHA-256版本+冲突拒绝+first-wins诊断；CropCatalogRegistry默认关零加载/新鲜重建；7×7/多田/优先级/FieldSetValidator整批拒绝/FieldOrder；CropSiteReader只读快照+注入光探针，土壤m0..m7/水窗口±4 dy0..+1逐格加载覆盖/光三通道，缺/未加载/未观测→UNKNOWN/问题码；FieldEvaluation+诊断段CROPS.MODEL.*仅原因/类别/计数。Caveat接受并披露：无内置数据资源（数据由调用方注入），真实GTNH/IC2/CropsNH数据与光探针/快照密度待P147，未实机/未打包；CropsNH主类名/版本前缀2.为计划值；evaluateAll不重复整批几何校验（调用方先validate）；详细口径/边界10条/诊断码/接缝见原交接；无独立reviewer仅总控复核)
- 执行者：面包（dsh-4rxv8）；派工：山楂（总工程师队长）直接指派并确认唯一归属
- 分支 / worktree：`pkg/P121-crop-model` @ `.agents/worktrees/P121-crop-model`
- 基线：`rewrite-v2 @ 651df63`（代码树 `a6f48bb`，含 P125 合入；48 包）
- 提交：
  - `5e4bac0` feat：28 个生产文件 + 2 个双语语言片段
  - `e3d597e` test：7 个测试类 + 1 个测试夹具（共 35 个 `@Test`）
  - 本交接文档提交在末尾（docs）
- 写集：仅新增本包文件，共 38 个新增路径（28 生产 + 2 语言 + 7 测试 + 1 fakes 夹具）；未改 API/build/CI/旧代码/其它包；工作树干净。
- 依赖：P004（`ItemKey`/`ResourceAmount`）、P029（`WorldSnapshot`/`BlockView`/`WorldPos`/`Observation`/`Confidence`）、P030（规范 `ItemKey` 身份）均已合入；未改 P050/P051/P056/P117/P125 任何文件。

## 1. 已完成（实现范围）

### 1.1 物种/规则/需求值对象（数据驱动、不可变）

- `CropSpeciesId(modId,name)`：规范小写 `modid:name`，`parse/isValid/canonical`；modid 小写 `[a-z][a-z0-9_-]*`，name 小写 `[a-z0-9_][a-z0-9_./-]*`（禁止 `..`/`//`/尾 `/`/尾 `.`）；本地化名称不是身份、不可解析为身份。
- `CropTier(int level)`：1..100（文档下限 `>=1`，上限 100 为收敛披露）；`first`；可比较。
- `CropStats(growth,gain,resistance)`：各 0..31；`ZERO/zero()`、`meets(threshold)`、`isZero()`。
- `ParentPair(first,second)`：无向规范排序（构造时 `first<=second`，A/B 互换同一对）；`of/contains/canonical`；显式自交对允许。
- `CropRequirement(Soil soil, Water water, Light light)`（三轴均为数据必需，不设隐式默认）：
  - `Soil(Set<String> allowedBlockIds, int minMoisture)`：允许方块集合非空、规范小写 `namespace:path`、排序不可变；`minMoisture` 0..7。
  - `Water(Set<String> allowedBlockIds, int horizontalRadius, int minDy, int maxDy)`：允许方块集合非空；半径 0..16、dy 界 -16..16 且 `minDy<=maxDy`；基线（数据通常取半径 4、dy 0..+1，测试夹具显式给值，判定函数不写死默认）。
  - `Light(int minStrength, LightChannel channel)`：强度 0..15；`LightChannel{BLOCK,SKY,ANY}`（ANY=取 block/sky 最大）。
  - 不把 `minecraft:farmland`/`minecraft:water`/光强阈值写进判定函数或目录；全部随 `CropSpecies.requirement`/目录 digest 进入版本。
- `CropSpecies(id,nameKey,tier,stats,seedKeys,productKeys,requirement,sourceId,sourceVersion)`：
  - `nameKey` 只允许本地化键形状（如 `rts.crops.model.species.xxx`），不是显示名；`tier>=1`（1..100）；`stats` 0..31；
  - `seedKeys`/`productKeys`：非空、每个 `ItemKey` 非空、同一集合内重复拒绝（同一 key 同时出现在种子与产物集合允许）、按 canonical 排序、不可变 `Set`；
  - `sourceId` 小写来源标识、`sourceVersion` 1..64 字符无控制字符；非法/重复字段在构造时拒绝，不产生可用条目。
- `MutationRule(ruleId, ParentPair parents, child, CropStats minParentStats, CropRequirement environment?, double weight, sourceId, sourceVersion)`：
  - 父母对按无向对存储；`ruleId` 稳定标识；`weight` 有限且 `>0`，只作来源声明的相对权重/确定性排序元数据，**不是概率/百分比/必出承诺**；`minParentStats` 为三轴门槛（全 0 表示不要求属性）；`environment` 可空（空=规则未声明环境要求；非空需观测环境满足/未知按规则处理）；来源随目录。
  - `MutationCandidate(rule)` 只包装候选规则并暴露 `ruleId/parents/child/weight/sourceId/sourceVersion`；无随机抽样/无唯一结果选择。

### 1.2 突变解析（`MutationResolver`）

- `resolve(catalog, parentA, parentB, parentAStats?, parentBStats?[, environmentSite?])` → `Resolution(parentA,parentB,candidates,unknownRequirements,unavailableReasons)`：
  - 父母对始终无向归一，A/B 互换返回相同候选/原因集合；
  - 先取目录同对规则；未知亲本物种（不在目录）→ 无候选 + `unknownParent:<id>`，不回退相似名/显示名；两亲本已知但无规则 → 无候选 + `noRuleForPair:<pair.canonical()>`；
  - 属性门槛：只对要求属性的规则检查；某亲本观测 stats 为 `null` → `statsUnknown:<ruleId>:<species>` 且不产该规则候选；已知但低于门槛 → `statsBelowThreshold:<ruleId>:<species>` 且不产候选；全 0 门槛不需要 stats；自交规则使用 `parentAStats`（若空再取 `parentBStats`）；
  - 环境要求：规则 `environment!=null` 时，无 `environmentSite` → `environmentUnknown:<ruleId>` 不产候选；站点检查 `INVALID` → `environmentUnsatisfied:<ruleId>` 不产候选；`UNKNOWN` → `environmentUnknown:<ruleId>` 不产候选；仅 `VALID` 才成为候选；
  - 返回**全部**结构可行候选（同子代多规则保留），按相对 `weight` 降序、`ruleId`、`child` canonical 稳定排序；`candidatesFor(child)`、`highestWeight()`、`hasCandidates()`；原因/未知列表去重排序、不可变；`unknownRequirements`/`unavailableReasons` 仅稳定 token；
  - 不掷骰、不计算/折算概率、不保证必出、不选唯一结果、不按权重决定“成功”。
- 说明：权重排序是相对元数据排序，不是成功率预测；P122 如使用必须保留不确定性披露。

### 1.3 目录、数据源与注册表

- `CropDataSource`（接口）+ 嵌套 `Status{READY,UNAVAILABLE,DISABLED}`、`Snapshot(sourceId,sourceVersion,status,species,mutations,diagnostics)`：
  - `Snapshot.ready/unavailable/disabled`、`load()` 每次重新探测/返回新不可变快照；非 READY 快照不得携带条目（构造拒绝）；species 按 id、mutations 按 ruleId/signature 排序；diagnostics 去重排序不可变；
  - `CropDataSource.base(sourceId,version,species,mutations)`：固定基础源（调用方注入已归一数据；生产代码不含任何硬编码物种/突变/需求表）；
  - `CropDataSource.unavailable(sourceId,version,reason)`：不可用源；
  - `CropDataSource.cropsNh(enabled, loader, versionLookup, mainThread, mappedSourceVersion, mappedSpecies, mappedMutations, mappedDiagnostics)`：可选 CropsNH 源：
    - `enabled=false` 立即 `Snapshot.disabled("cropsnh", fallbackVersion)`，不触类加载器/版本查询/主线程检查；
    - 启用时：主线程检查（异常/非主线程→`UNAVAILABLE`+`optionalSourceUnavailable:cropsnh:offMainThread`）；版本查询（抛异常→`versionLookupFailed`；已知且非 `2.` 前缀→`versionUnsupported`，不加载类）；`Class.forName("com.gtnewhorizons.cropsnh.CropsNH", false, loader)`（缺失→`missing`，拒绝/异常→`classRefused`，异常文本不泄漏）；present 但 mapped 数据为空→`dataUnmappable`；present 且 mapped 条目非空→`READY` 并带 mapped 诊断；未 import/未链接/未读取任何 CropsNH 类或成员，仅按类名字符串延迟探测；`2.` 版本前缀为计划值待实机校准；
  - 真实 CropsNH 数据映射（实际物种/突变/需求归一为 `CropSpecies`/`MutationRule`）由 P014/P147 注入 mapped 条目；本包不做真实 CropsNH 数据读取、不近似自定义需求。
- `CropCatalog.build(snapshots)`：
  - 处理顺序按传入快照（注册表保证基础源在前、可选源按 sourceId 稳定排序）；重复 `sourceId` 后一个忽略并诊断 `duplicateSource:<id>`；非 READY 快照条目不进入目录，保留诊断（空诊断补 `sourceUnavailable:<id>`）；
  - 物种/规则来源必须与所在快照 `sourceId/sourceVersion` 一致，否则拒绝并 `speciesSourceMismatch:<id>`/`mutationSourceMismatch:<ruleId>`；
  - 重复物种 id：先声明的合法条目保留，后声明拒绝并 `duplicateSpecies:<id>`（不覆盖、不合并）；重复规则 id：`duplicateMutationRule:<ruleId>` 拒绝后者；引用未声明亲本/子代的规则：`mutationUnknownSpecies:<ruleId>` 拒绝；规则按 `ParentPair` 建索引 `mutationsFor(ParentPair/a,b)`（无向查询）；物种列表按 id 排序；`speciesById(Optional)`；
  - `sources()`：每个处理源 `SourceInfo(sourceId,sourceVersion,status,digest)`（digest=该快照内容 SHA-256，按 sourceId 排序）；`availableSources()`：READY 源 id 排序；`diagnostics()`：所有源诊断 + 冲突诊断排序去重；`usable()`=至少一个 READY 源；
  - `version()`/`digest()`：对最终物种（全字段含需求/来源）、接受规则（含权重/门槛/环境/来源）、源信息（含状态/digest/版本）、诊断做 SHA-256 的 64 位小写 hex；任一内容/来源版本/可选源出现消失/状态变化→版本变化；`CropCatalog.disabled()`→`moduleDisabled` 诊断；`unavailable(reason)`；
  - 目录不可变、无静态缓存；旧目录对象不被原地修改，只能重建新目录。
- `CropCatalogRegistry(baseSource, optionalSources[, enabled])` / `disabled(baseSource)`：
  - `enabled=false` 返回 `CropCatalog.disabled()`，不调用任何 `load()`（零探测/零类加载）；
  - 每次 `catalog()` 重新加载基础源：基础源抛异常/返回 null/sourceId 不符→诊断 `sourceLoadFailed:<id>`/`sourceLoadReturnedNull:<id>`/`sourceIdMismatch:<declared>`，基础源不可用时不加载可选源并返回仅含基础源诊断的不可用目录（不崩溃）；
  - 基础源 READY 时按 sourceId 排序加载可选源，各自异常隔离为 `sourceLoadFailed:<id>`，其余源继续；重复 sourceId 由目录诊断；
  - 无缓存：重复调用重新读源；可选源状态/版本变化→新目录 version 改变。
- `CropModelModule`：默认关（无 registry、`catalog()` 空）；`enabled(registry)` 每次 `catalog()` 经 registry 新鲜重建；禁用只丢内存引用、不删任何 P122/P124 数据、不自动评估/建田/写盘/起线程/静态缓存。

### 1.4 7×7 几何、多田与优先级

- `FieldShape`：`SIDE=7`、`CELL_COUNT=49`、`MAX_FIELDS_PER_SET=64`、`inBounds/index/localX/localZ`（局部 `x,z∈[0,6]`，`index=z*7+x`；不假设中心水井/水格）。
- `FieldCell(localX,localZ,Role,species)`：`Role{CROP,WATER,UNUSED}`；CROP 必须携带非空物种，WATER/UNUSED 必须无物种；构造允许越界坐标供校验器报告，不抛给评估。
- `CropField(fieldId,dimension,origin,priority,disabled,cells)`：`fieldId` 稳定 `[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}`；`origin` 为最小角；cells 不可变按 `(localX,localZ,role)` 排序；`cropCells()`；`disabledCopy(boolean)`；`equals/hashCode`。
- `FieldSet(Collection<CropField>)`：不可变、允许原始/无效集合供校验；`empty/of/fields/size/isEmpty/equals/hashCode`。
- `FieldPriority(int value)`：0..100，`NORMAL=50`，小者先。
- `FieldSetValidator`：
  - `validateField(field)` / `validate(set)` → `Result(valid,issues)`（issues 排序不可变、`reasonCodes()`）；整批拒绝语义：任何 issue 即 invalid，不产出部分评估；
  - 单田：>49 cells→`TOO_MANY_CELLS`；任一 cell 出界→`CELL_OUT_OF_BOUNDS`（逐格）；同田重复坐标→`DUPLICATE_CELL`（逐格，按 (x,z)，不分角色）；无界内 CROP 格→`NO_CROP_CELL`；
  - 多田：>64 田→`TOO_MANY_FIELDS`；重复 fieldId→`DUPLICATE_FIELD_ID`；所有田须与首田同 dimension 否则`DIMENSION_MISMATCH`、同 y 否则`Y_MISMATCH`；同 dimension/y 下 7×7 footprint（origin±6）重叠→双方 `FIELD_OVERLAP`；相邻间距恰 7 不重叠；禁用田仍几何校验；
  - 边界：越界/重复/跨维/不同 y/叠格/重复 ID/无 CROP/超 64/超 49/禁用田均整批拒绝。
- `FieldOrder(FieldSet)`：先 `FieldSetValidator.validate`，结构非法抛 `IllegalArgumentException`（含 reasonCodes）；合法后过滤 `disabled=true`（保留在 FieldSet、不删除），按 `priority.value` 升序、同优先级 `fieldId` 自然字符串序排序；`fields/fieldIds/size/isEmpty`；同输入同序、无随机、不改田合法性。空集合→空顺序；全禁用→空顺序。

### 1.5 站点事实、需求评估与诊断

- `CropLightProbe`（注入接口）：`Optional<Sample> sample(snapshot,position)`；`Sample(blockLight,skyLight)` 各 0..15；`unsupported()` 恒空；空/异常→光未知；不按时钟/白天/露天猜；`skyLight` 由调用方/探针按当前时间/维度调整。
- `CropSite(position,worldRevision,observedAtTick,dimensionMatches,SoilFact,WaterFact,LightFact)`：
  - `SoilFact(loaded,blockId,moisture?)`；`WaterFact(allowedSources,coverageComplete)`；`LightFact(available,blockLight,skyLight)`；`unknown()/loaded()/observed()` 工厂与不变量校验。
- `CropSiteReader(CropLightProbe?)`：
  - 只读 `WorldSnapshot`/`BlockView`；`read(snapshot,position,requirement)`；无 snapshot/dimension 不符→事实全未知且 `dimensionMatches=false`（不读探针）；
  - 土壤：读取位置 BlockView；缺失/`loaded=false`→未知；否则记录 `blockId`，仅当 `stateKey` 严格为 `m0..m7` 才解析 moisture 0..7，其它（`m8`/`m10`/`M3`/`moisture5`/空）→moisture 为 null（未知），不默认湿润/干燥；
  - 水：仅在需求声明的窗口 `dx,dz∈[-radius,radius]`、`dy∈[minDy,maxDy]` 内逐格读快照；已加载且 blockId 在允许集合才计数；任一格缺失或 `loaded=false`→`coverageComplete=false`（即使已找到水源也 `WATER_UNKNOWN`，不当干燥）；允许显式数据里的其它流体 id，默认不把流动水/其它液体当水；不消耗水/不加载区块；
  - 光：位置未加载或无探针/空/异常/非法→未知；否则记录探针值；有界（半径≤16、dy 跨度≤33；不缓存/不触世界）。
  - `CropSiteReader.actionableObservation(snapshot)`：仅 `Observation.confidence ∈ {CONFIRMED,OBSERVED}` 为可靠；ESTIMATED/UNKNOWN 不作评估。
- `CropRequirementEvaluator`：
  - `check(requirement,site)`→`RequirementCheck(status,issueCodes)`：`dimensionMatches=false`→UNKNOWN `DIMENSION_MISMATCH`；土壤：未加载→UNKNOWN `SOIL_NOT_LOADED`；不在允许表→INVALID `SOIL_NOT_ALLOWED`；`minMoisture>0` 时 moisture 空→UNKNOWN `SOIL_MOISTURE_UNKNOWN`、低于→INVALID `SOIL_MOISTURE_TOO_LOW`；`minMoisture=0` 不要求 moisture（允许非农田方块）；水：覆盖不完整→UNKNOWN `WATER_UNKNOWN`、覆盖完整但 0 个允许水源→INVALID `WATER_MISSING`；光：不可用→UNKNOWN `LIGHT_UNKNOWN`、有效值（BLOCK/SKY/ANY=max）<门槛→INVALID `LIGHT_TOO_LOW`；**三轴全确定且满足才 VALID**；任一确定失败→INVALID（仍保留未知轴 codes），否则任一未知→UNKNOWN；不因白天/露天/相邻水/未加载放行；
  - `evaluate(field,catalog,snapshot,probe[,expectedWorldRevision])`：
    - 先 `validateField`：结构非法→INVALID（结构 issues、cells 空，不读事实）；
    - 观测不可靠（confidence 非 CONFIRMED/OBSERVED）或 `snapshot.revision()<expectedWorldRevision`→UNKNOWN `SNAPSHOT_STALE`（field 级 local -1/-1，cells 空，不沿用旧事实）；
    - `field.dimension != snapshot.dimension`→INVALID field 级 `DIMENSION_MISMATCH`（不读格）；
    - 每个 CROP 格：物种不在目录→UNKNOWN `SPECIES_UNKNOWN`；否则读站点并 check；逐格 `CellResult(localX,localZ,species,status,issues)`；逐格异常→该格 UNKNOWN `EVALUATION_FAILED`，其余格继续；field 状态：任一 INVALID→INVALID，否则任一 UNKNOWN→UNKNOWN，否则 VALID；
    - `FieldEvaluation(fieldId,status,cells,issues,worldRevision,observedAtTick,catalogVersion)`：cells 按 localX/Z 排序、issues 排序；携带 worldRevision/observedAtTick/catalogVersion，便于 P122/P123 判过期与目录版本比对（本包不自动失效/不持久化）；
  - `evaluateAll(fieldSet,catalog,snapshot,probe[,expectedRevision])`：空集合→显式空 `List.of()`；按 FieldSet 顺序逐田独立评估；单田抛异常（含 `AssertionError` 等非致命错误）→隔离为该田 UNKNOWN `EVALUATION_FAILED`，其它田继续；调用方应先 `FieldSetValidator.validate(set)` 判多田重叠/跨维等整批结构（`evaluateAll` 不重复整批校验）；致命 `VirtualMachineError`/`ThreadDeath` 不吞；
  - `evaluate` 常量结果绑定 `catalog.version()`；`FieldEvaluation.Status{VALID,INVALID,UNKNOWN}`；不写世界/库存/NBT/文件、不掷随机、不按 tick 猜生长/产出。
- `FieldIssue(Code code, fieldId, localX, localZ, detail)`：20 个稳定码（见 §7），field 级 `localX/localZ=-1`，detail 仅稳定短 token，不含异常原文/世界数据/显示名/NBT；`compareTo` 稳定排序。
- `CropModelDiagnostics`：`PREFIX="CROPS.MODEL."`；`Entry(code,category,count,messageKey)`；`summarize(evaluation)` / `summarize(validationResult)` / `summarizeAll(evaluations)` 仅按 `CROPS.MODEL.<Code>` 计数；category ∈ `field/soil/water/light/catalog/snapshot/internal`；**不含坐标、fieldId、显示名、NBT、旧数据或异常文本**；messageKey 指向双语语言片段。

### 1.6 语言片段

- `src/main/resources/assets/gtnhrts/rtslang/en_US/crops.model.lang` 与 `zh_CN/crops.model.lang` 各 24 个同键（`rts.crops.model.title`、3 个状态、20 个 issue），UTF-8 无 BOM、无重复键；P016 `LanguageFragmentTest` 全绿。

## 2. 实际写集（38 个新增路径）

```text
src/rtsAddons/java/com/gtnhrts/rts/addons/crops/model/            (28)
  package-info.java CropModelModule.java CropModelDiagnostics.java
  CropSpeciesId.java CropTier.java CropStats.java CropSpecies.java ParentPair.java
  CropRequirement.java MutationRule.java MutationCandidate.java MutationResolver.java
  CropCatalog.java CropDataSource.java CropCatalogRegistry.java
  FieldShape.java FieldCell.java CropField.java FieldPriority.java FieldSet.java
  FieldSetValidator.java FieldEvaluation.java FieldIssue.java FieldOrder.java
  CropSite.java CropLightProbe.java CropSiteReader.java CropRequirementEvaluator.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/crops.model.lang   (2)
src/test/java/com/gtnhrts/rts/addons/crops/model/                 (7 + fakes/1)
  CropCatalogTest.java MutationResolverTest.java FieldGeometryTest.java
  FieldRequirementTest.java FieldPriorityTest.java CropsNhOptionalTest.java
  CropModelRuntimeTest.java
  fakes/CropTestFixtures.java
```

- 未改 `rtsApi`、P004/P029/P030/P050/P051/P056/P117/P125/P122/P123/P124/P144、`build.gradle.kts`、CI、旧代码、`VERSION`、`package.ps1`、`.github/**`、共享语言/配置/数据或其它包文件；无资源数据文件/配置/持久化。
- 未新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/model/**`（见 §4 NEED_SHARED_CHANGE/Option B）。

## 3. 验证证据（命令 + 结果）

环境：独立 ASCII 镜像（把本分支 `src/` 与构建脚本复制到纯 ASCII TEMP 目录；真实 ASCII `GRADLE_USER_HOME` 为共享 Gradle 缓存的 ASCII 副本；JDK25 运行 Gradle、工具链 JDK17 编译/测试）。未在中文路径直接跑 Gradle，未改项目构建脚本。

1) 生产编译
```powershell
.\gradlew.bat compileRtsAddonsJava --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 1m 20s`（仅既有注记/Mixin 注；本包 0 error）。

2) P121 定向测试（按总控 Option B：模型+source 测试均在 r2Test 下）
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.crops.model.*" --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL`；7 个测试类，**35 tests / 0 failures / 0 errors / 0 skipped**：

| 测试类 | 用例数 | 覆盖 |
|---|---:|---|
| `CropCatalogTest` | 6 | 物种/对/属性/需求值对象校验与不可变；目录排序/来源/摘要确定性；内容/版本/可选源变化即变 digest；重复物种/规则/来源与未声明物种冲突拒绝且不覆盖；注册表禁用零加载、基础/可选异常隔离、新鲜重建；Snapshot 校验 |
| `MutationResolverTest` | 6 | 无向亲本对同结果；全部候选/同子代多规则/相对权重排序与来源；空 stats 只出无门槛规则并报 statsUnknown；低于门槛 unavailable；环境 VALID/UNKNOWN/INVALID 三态；显式自交；未知亲本/无规则不回退；结果不可变 |
| `FieldGeometryTest` | 6 | 7×7 冻结边界与 index 往返；有效田/禁用田仍校验；越界/重复格/无 CROP 格；>49 格/>64 田/重复 fieldId/跨维/不同 y；footprint 重叠（含对角/相邻 7 格合法）；空集合显式合法；构造校验 |
| `FieldRequirementTest` | 4 | 三轴 check 全组合（VALID/INVALID/UNKNOWN、缺陷/未知并存）；土壤/水/光事实读取；中心无水/半径外水/dy 外水/流动水或其它流体/允许 mod 流体/任一未加载或缺失格→WATER_UNKNOWN；moisture m0..m7 与非法 stateKey；未加载/异维度/probe 缺失/异常/空；模型不变量 |
| `FieldPriorityTest` | 4 | 优先级 0..100 与越界；升序 priority→fieldId、输入轮换/反转稳定；禁用跳过不删除、启用/新增/删除只改顺序不改合法性；非法集合拒绝且不修复几何；全禁用/空集合空顺序 |
| `CropsNhOptionalTest` | 4 | 禁用零类加载/零线程/版本检查；缺失/拒绝/异常/非主线程/版本查询异常/版本不符仅 UNAVAILABLE 且不连线；存在且 mapped 数据 READY 合并、基础源仍可用；空 mapped→dataUnmappable；sourceVersion 不匹配 provenance 拒绝；可选加载失败隔离；模块默认关/新鲜重建/重启用 |
| `CropModelRuntimeTest` | 5 | 真实 WorldSnapshot+CropLightProbe 有效田（2 CROP 格同田）；逐格 INVALID/UNKNOWN、混合缺陷/未知、水缺失/土壤不允许/非法湿度；stale revision/ESTIMATED/UNKNOWN 不读旧事实、跨维 INVALID、物种未知 UNKNOWN、结构非法；`evaluateAll` 空集合与断言异常逐格/逐田隔离；诊断仅原因/类别/计数且无坐标/fieldId/显示名；FieldOrder 稳定且不改合法性 |

3) 整树复核（最终提交前，生产清理后重跑）
```powershell
.\gradlew.bat r2Check --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 1m 10s`；JUnit XML 计数：

- `rtsPureTest`：**160 classes / 676 tests / 0 failures / 0 errors / 0 skipped**（基线全绿 + P016 ArchUnit/源码/语言/边界守卫；含新语言片段配对/所有权/UTF-8 无 BOM 检查）。
- `r2Test`：**58 classes / 260 tests / 0 failures / 0 errors / 0 skipped**（基线 225 + P121 35，含 P125 51 与既有 addons/automation 测试无回归）。
- 合计 **936 PASSED / 0 FAILED**（基线 `651df63` 901 + 本包 35）。无红灯/占位测试被提交。

未执行/未声称：
- `rtsPureTest --tests "com.gtnhrts.rts.test.addons.crops.model.*"` 因 §4 构建缺口无对应目录，不能运行；改由 `r2Test` 定向运行全部 7 个测试类。未改 build 强行使其可编译。
- 未实机、未接真实 GTNH/IC2 作物/CropsNH、未联网、未打包、未安装 JAR、未递增版本、未 push、未合并。

## 4. 偏离与待裁定/待披露

- **NEED_SHARED_CHANGE（构建类路径）— 已由总控批准 Option B**：`build.gradle.kts` 的 `rtsPureTest` 编译/运行类路径不含 `rtsAddons`，而 P121 生产在 `rtsAddons`（`addons.crops.model`）；故 §3 的 `src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/model/**` 无法引用模型类。按总控派工指示与 P125 已批先例，7 个测试类 + `fakes/CropTestFixtures.java` 全部放 `src/test/java/com/gtnhrts/rts/addons/crops/model/` 由 `r2Test` 运行；未改构建、未在 `rtsPureTest` 放文件。测试只使用 JDK/JUnit/API 值类型，不引用 MC/Forge 或真实 CropsNH 类/成员（CropsNH presence 假类由测试内 `javac` 编译到私有 TEMP 目录后按真实二进制名类加载，仅用于验证懒探测与 READY 合并路径）。
- **文档草图类型口径**：`CropCatalog` 的 digest 同时通过 `version()`/`digest()` 暴露；`CropCatalog.SourceInfo`、`CropDataSource.Snapshot/Status`、`CropRequirement.LightChannel`、`FieldIssue.Code`、`FieldEvaluation.CellResult/Status`、`CropSite.SoilFact/WaterFact/LightFact`、`CropLightProbe.Sample`、`CropModelModule`、`CropCatalogRegistry` 等为同目录同族小类型/嵌套类型，不新增 §3 文件之外文件；`commit` 仅上述 38 路径 + 本交接。
- **测试路径**见上；另外用户可见状态/诊断消息键在 `crops.model.lang` 两者已建 24 键，但模型本体不解析语言，缺文本显示由后续 UI/调用方处理（本包不写 UI/命令）。
- **`CropSpecies` 约束补充**：`nameKey` 必须形如 `rts....` 本地化键（至少两段点分小写）；`seedKeys`/`productKeys` 各非空、集合内不允许重复（跨两个集合允许同 key）；`sourceId` 仅小写 `[a-z0-9_][a-z0-9_.-]*`；`sourceVersion` 1..64 无控制字符；`CropTier` 上限 100、`Water` 半径上限 16/dy±16、`Light` 0..15 为本包显式边界（文档只给下限/基线值，越界由构造拒绝）。
- **`MutationRule`/`MutationResolver` 口径**：`MutationRule` 增加稳定 `ruleId` 与可选 `environment`（可空=未声明）；`parents` 用 `ParentPair`；属性门槛对已知亲本各自检查（全 0 不要求）；自交只用一份 stats；解析器接受 `CropSite` 作为可选环境事实，不引入新世界读取；候选排序按相对权重（仅是元数据排序，不表示概率/成功率/必出）；不掷随机、不承诺轮次/结果。
- **目录/注册表口径**：重复物种 id/规则 id 采用“先声明合法条目保留、后来者拒绝并诊断”，不覆盖不合并；规则引用未声明物种被拒；`availableSources` 只列 READY 源；`CropCatalog.sources()` 按 sourceId 排序、`version` 覆盖最终内容+源信息+诊断；基础源异常时不加载可选源并返回不可用目录；`CropCatalogRegistry.catalog()` 每次新鲜加载、无缓存（重复调用会重新读源/重新探测）；`CropModelModule` 仅内存引用，禁用不触碰任何外部数据；无硬编码物种/突变/需求表/默认阈值，基础数据由调用方通过 `CropDataSource.base` 注入（见 §5）。
- **几何口径**：`CropField` 不因越界/重复格构造失败（供 `FieldSetValidator` 整批报告问题码）；同 `FieldSet` 内所有田必须同 dimension 且同 origin.y（跨维/不同 y 拒绝；如需不同维度/高度分组，调用方分多个 FieldSet）；footprint 按完整 7×7 外框计算（即使某些格 UNUSED/水也占位，重叠即拒）；禁用田保留定义但 `FieldOrder` 跳过；`FieldOrder` 对非法 FieldSet 抛 `IllegalArgumentException`；`evaluateAll` 按 FieldSet 原顺序逐田评估，不负责多田结构校验（调用方先 `FieldSetValidator.validate`）。
- **P029 事实口径**：`CropSiteReader` 只读取传入快照已有 `BlockView`；水窗口要求窗口内每个位置都出现且 `loaded=true` 才 `coverageComplete`，否则 `WATER_UNKNOWN`（即使已发现某个允许水源也保守 unknown）；未加载不等于空气/干土/暗；缺光探针一律 `LIGHT_UNKNOWN`；`CropRequirementEvaluator.evaluateAll` 用 `expectedWorldRevision`/Observation confidence 判 `SNAPSHOT_STALE`，不沿用旧结论；`FieldEvaluation` 携带 `catalogVersion`/`worldRevision`，P122/P123/P124 需自行比对是否过期/重建；本包不持久化、不写世界、不触发自动动作。
- **P122/P123/P124 文档命名**：下游规划文档提到 `CropFieldModel`/`SeedKey`/`PlantState` 等草图名；P121 §3 精确文件集没有这些顶层文件，本包实际公开类型是 `CropField`/`FieldSet`/`FieldEvaluation`/`FieldOrder`/`CropSpecies`/`MutationResolver` 等（见 §9 接缝）；下游合入时按本交接实际签名对接，不要凭空期望未落盘类型。
- **`CropsNH`**：仅提供按类名字符串的懒探测 + mapped 数据合并；未 import/硬依赖 CropsNH 类，未读取真实 CropsNH 数据；版本前缀 `2.` 为计划值待 P147 实机校准；present 但 mapped 数据为空→UNAVAILABLE(`dataUnmappable`)；实际数据映射/自定义需求不可归一由 P014/P147 在 mapped 层过滤（不近似、不降级成满足）。

## 5. 未完成 / caveat / 实机待验

1. **未实机**：无 GTNH 存档、无真实农田/水/光/IC2 作物/CropsNH；未验证真实 `WorldSnapshot` 对每个水窗口格是否提供 `BlockView`（若 P029 快照稀疏，`coverageComplete` 会更保守地 UNKNOWN，需 P147 调装配/快照范围）；未验证真实光探针接入、真实时空/维度 skyLight；未验证真实 IC2/CropsNH 物种/突变/需求数据归一与目录 digest 固定值；未验证任何种植/突变结果/产量（本包不执行、不掷随机、不预测）。
2. **基础数据注入**：P121 §3 未给数据资源文件且红线禁止硬编码物种/突变表；因此**没有内置物种数据**。`CropDataSource.base`/`CropCatalog` 需由 P014/P122/P123/P147 注入经归一、带 sourceId/sourceVersion/ItemKey 的数据条目；生产判定函数不含任何物种默认值。实际 IC2/CropsNH 目录构建与数据版本冻结待后续/实机。
3. **真实 CropsNH**：`CropDataSource.cropsNh` 的 presence 类名 `com.gtnewhorizons.cropsnh.CropsNH` 与版本支持前缀 `2.` 是公开资料计划值，未实机验证；若真实主类/版本不同会保守 UNAVAILABLE（不影响基础模型）；present 时仍需要 mapped 数据；自定义需求无法映射为土壤/水/光三轴时必须在 mapped 层标不可用，本包不提供近似降级。测试内用真实二进制名假类验证了按名探测存在与 READY 合并路径（`initialize=false`），但不等于真实 CropsNH 读取。
4. **评估性能/快照范围**：`CropSiteReader` 对每个 CROP 格按需求窗口（基线半径 4×dy 0..1=162 格，最大半径 16×33=9537 格）遍历本地快照索引；`evaluateAll` 每次评估独立构建快照索引（本地 HashMap，不缓存跨调用/静态缓存）；最坏 64 田×49 格×9537 格在单品格外很大，生产接入应根据 P029 快照尺度评估性能/分页；无静态缓存符合无全局状态要求，若需批量优化由后续调接口（未私改契约）。
5. **`CropModelModule` 仅纯模型门面**：未注册 P014 `ServiceRegistry`/模块配置/命令/UI（不在 P121 写集/接缝），默认关由调用方持有；禁用不删除外部数据因本包无持久化；重启用后新实例按源重建目录，旧 `FieldEvaluation.catalogVersion` 不自动失效但可与新 `catalog.version()` 比较。
6. **未决/不覆盖**：不实现 P122 亲本/轮次/扩种计划；不实现 P123 建田/种植/收获/补亲本/铲耐久/执行；不实现 P124 驱动/等待/持久化/恢复；不实现 UI/命令/团队/服务端/NEI/矿脉扫描/种子预测；不读 NBT/显示名/图标/旧数据；不写文件/库存/世界；不保证突变/产量/生长概率或轮次。
7. **验证边界**：35 个 P121 测试全部通过（定向）且整树 `r2Check` 936/0 通过；未由总控独立复核、未实机、未打包/推送；最终工作树干净后交总控复核。

## 6. 边界表覆盖（§7 十条逐条）

| # | 边界 | 实现与测试证据 |
|---:|---|---|
| 1 | 格越出 7×7、重复格、跨维/不同 y、两田 footprint 重叠、超过 64 田 | `FieldGeometryTest.outOfBoundsDuplicateAndNoCropCells...`、`tooManyCellsFieldsDuplicateIdsAndCrossDimensionOrHeight...`、`overlappingFootprintsRejectTheWholeSet...`、`atMostSixtyFourFieldsPerSetAndEmptySet...`：整批 `Result.valid=false` 与问题码（CELL_OUT_OF_BOUNDS/DUPLICATE_CELL/NO_CROP_CELL/TOO_MANY_CELLS/TOO_MANY_FIELDS/DUPLICATE_FIELD_ID/DIMENSION_MISMATCH/Y_MISMATCH/FIELD_OVERLAP）；`FieldOrder` 对非法集合抛异常不部分排序；禁用田仍被校验（`validFieldNormalizesCellsAndDisabledFieldsAreStillValidated`） |
| 2 | 中心格无水/非水格、仅远处外部水/邻田水 | 判定不假设中心有水：`FieldRequirementTest.waterSearchHonorsRadiusDyAllowedIdsAndUnknownCoverage` 无任何水→`WATER_MISSING`；`CropModelRuntimeTest` 的水源可从布局外围/共享提供但由窗口实际读取；`FieldGeometryTest` 不要求中心水格（无中心水格/只有 CROP 的田几何合法）；`CropSiteReader` 以每格为中心实际统计 |
| 3 | 水平 ±4 外水、dy 不符、流动/其它流体、相关区块未加载 | `FieldRequirementTest.waterSearch...`：dx=±5 忽略；dy=-1/+2 忽略；dx=4,dy=+1 边界计数；`minecraft:flowing_water`/`test:oil` 不计入 water 允许表；显式允许 `test:oil` 才计入；窗口内任一 `loaded=false` 或缺失格→`coverageComplete=false`→`WATER_UNKNOWN`（即便已有水源）；`FieldRequirementTest.requirementCheck...` 覆盖 `WATER_UNKNOWN`/`WATER_MISSING` 状态组合 |
| 4 | 土壤不在允许表、非农田、moisture 低/缺失、未加载 | `FieldRequirementTest.requirementCheck...`：`SOIL_NOT_LOADED`(UNKNOWN)、`SOIL_NOT_ALLOWED`(INVALID)、`SOIL_MOISTURE_TOO_LOW`(INVALID)、`SOIL_MOISTURE_UNKNOWN`(UNKNOWN)、`minMoisture=0` 时 moisture 不要求/允许数据声明其它方块；`soilMoistureStatesUnloadedAndDimensionMismatchFailClosed` 逐 m0..m7 与非法 m8/m10/M3/moisture5/空；dirt 非允许；未加载不推湿度；`CropModelRuntimeTest` 真实快照低湿/错误方块/未加载 |
| 5 | 光强低于需求、光探针缺失、夜晚/遮蔽 sky 低、白天但 block light 低 | `FieldRequirementTest.requirementCheck...` ANY=max 通道、BLOCK/SKY 通道各自比较；低→`LIGHT_TOO_LOW`；缺/空/异常探针→`LIGHT_UNKNOWN`；`site(...)` 覆盖 block 低 sky 高（BLOCK 拒/ANY 过）与 sky 低 block 高（SKY 拒）；`FieldRequirementTest.reader...` 无探针/空/异常探针；`CropModelRuntimeTest` 缺探针全格 UNKNOWN，不按白天/露天猜；探针数值只作事实传入 |
| 6 | CropsNH 未安装/版本不支持/来源加载失败/自定义需求不可映射 | `CropsNhOptionalTest`：禁用零加载；缺失/loader 拒绝/异常/非主线程/版本查询异常/版本不符→仅可选源 UNAVAILABLE+原因、基础源正常；present 且 mapped 数据 READY 才合并；空 mapped→`dataUnmappable`；`optionalLoadFailure...` 可选源抛异常隔离 `sourceLoadFailed:cropsnh` 且基础正常、不泄文本；provenance 不符拒绝；`CropCatalogRegistry` 可选源加载失败隔离；未加载 CropsNH 类（仅 `Class.forName` 探测） |
| 7 | 亲本 A/B 顺序互换、多个子代候选、未知亲本/属性不满足、无突变规则 | `MutationResolverTest.parentsAreUnordered...` A/B 交换同候选/原因；同子代 C 保留 r1/r3 多候选并带权重/来源；`nullParentStats...`/`belowThreshold...` 未知/不满足不产该规则候选；`environmentRequirement...` 三态；`explicitSelfCross...`；`unknownParentsAndMissingRules...` 未知亲本/无规则不回退相似名；候选不保证必出（无概率字段/随机） |
| 8 | 多田优先级相同/越界/禁用/新增删除田 | `FieldPriorityTest`：0..100 越界构造拒绝；同优先级 fieldId 自然序；输入轮换/反转同序；禁用保留不排序；启用/新增/删除只改顺序；非法/重叠集合 `FieldOrder` 抛错不修复；`FieldGeometryTest` 禁用田仍参与几何；`CropModelRuntimeTest` 排序不改合法性 |
| 9 | 快照过旧/跨维度/未加载、评估异常、空田集合 | `CropModelRuntimeTest`：expectedRevision 过旧/ESTIMATED/UNKNOWN→`SNAPSHOT_STALE` UNKNOWN 且 cells 空；字段跨维→INVALID `DIMENSION_MISMATCH` 不读格；未加载/水窗口不完整→UNKNOWN/问题码；探针 AssertionError 逐格/逐田隔离为 `EVALUATION_FAILED` 且其它田继续评估；空 FieldSet→`evaluateAll` 空列表、校验合法、FieldOrder 空；`FieldRequirementTest` 未加载/异维度站点；`CropCatalogTest` 注册表源异常/null 隔离不崩溃 |
| 10 | 模块禁用/重启用、CropsNH 运行时出现/消失、CropsNH 数据变更 | `CropsNhOptionalTest.disabledSourceAndDisabledRegistryTouchNothing`（禁用零触类加载/线程/版本、目录 `moduleDisabled`）；`presentCompatible...` absent vs present catalog version 不同、基础仍可用；`optionalLoadFailureAndModuleDisableReenable...`：`CropModelModule` 默认关、`catalog()` 空、禁用后重启用新实例、每次调用新鲜加载（loads 递增）、源数据版本变化→digest 变化、无静态缓存；`CropCatalogRegistry.catalog()` 每次重建、可选源状态变化计入 `sources`/digest |

## 7. 稳定问题码 / 诊断段

- 枚举 `FieldIssue.Code`（全部带 `CROPS.MODEL.` 前缀与双语 `rts.crops.model.issue.*` 键）：

| Code | 类别 | 中文含义（zh 片段） |
|---|---|---|
| `CROPS.MODEL.TOO_MANY_FIELDS` | field | 田块集合超过数量上限 |
| `CROPS.MODEL.DUPLICATE_FIELD_ID` | field | 田块 ID 重复 |
| `CROPS.MODEL.TOO_MANY_CELLS` | field | 田块格数超过上限 |
| `CROPS.MODEL.CELL_OUT_OF_BOUNDS` | field | 格位超出 7×7 范围 |
| `CROPS.MODEL.DUPLICATE_CELL` | field | 格位重复 |
| `CROPS.MODEL.NO_CROP_CELL` | field | 田块没有作物格 |
| `CROPS.MODEL.DIMENSION_MISMATCH` | field | 维度不一致 |
| `CROPS.MODEL.Y_MISMATCH` | field | 高度不一致 |
| `CROPS.MODEL.FIELD_OVERLAP` | field | 占地范围重叠 |
| `CROPS.MODEL.SPECIES_UNKNOWN` | catalog | 作物物种未知 |
| `CROPS.MODEL.SNAPSHOT_STALE` | snapshot | 快照过期/不可靠 |
| `CROPS.MODEL.SOIL_NOT_LOADED` | soil | 土壤未加载 |
| `CROPS.MODEL.SOIL_NOT_ALLOWED` | soil | 土壤不在允许列表 |
| `CROPS.MODEL.SOIL_MOISTURE_UNKNOWN` | soil | 土壤湿度未知 |
| `CROPS.MODEL.SOIL_MOISTURE_TOO_LOW` | soil | 土壤湿度不足 |
| `CROPS.MODEL.WATER_UNKNOWN` | water | 水源情况未知 |
| `CROPS.MODEL.WATER_MISSING` | water | 附近没有允许水源 |
| `CROPS.MODEL.LIGHT_UNKNOWN` | light | 光照未知 |
| `CROPS.MODEL.LIGHT_TOO_LOW` | light | 光照不足 |
| `CROPS.MODEL.EVALUATION_FAILED` | internal | 评估失败（隔离） |

- 目录/源诊断 token（稳定文本，不含异常原文）：`duplicateSource:<id>`、`sourceUnavailable:<id>`、`speciesSourceMismatch:<id>`、`duplicateSpecies:<id>`、`mutationSourceMismatch:<ruleId>`、`duplicateMutationRule:<ruleId>`、`mutationUnknownSpecies:<ruleId>`、`sourceLoadFailed:<id>`、`sourceLoadReturnedNull:<id>`、`sourceIdMismatch:<declared>`、`moduleDisabled`；CropsNH 可选源：`optionalSourceUnavailable:cropsnh:{missing|offMainThread|versionLookupFailed|versionUnsupported|classRefused|dataUnmappable}`。
- 解析原因 token：`unknownParent:<id>`、`noRuleForPair:<pair>`、`statsUnknown:<ruleId>:<species>`、`statsBelowThreshold:<ruleId>:<species>`、`environmentUnknown:<ruleId>`、`environmentUnsatisfied:<ruleId>`。
- `CropModelDiagnostics.Entry`：`code=CROPS.MODEL.<Code>`、`category=field/soil/water/light/catalog/snapshot/internal`、`count`、`messageKey`；不含坐标/fieldId/显示名/NBT/旧数据/异常文本（测试断言 `toString` 不含 fieldId/坐标/方块/物种名）。

## 8. 白名单/外部类边界

- 仅 `CropDataSource.cropsNh` 内出现一个第三方主类字符串 `com.gtnewhorizons.cropsnh.CropsNH`，仅用于 `Class.forName(name, false, loader)` 存在性探测；版本前缀 `"2."` / 来源 id `"cropsnh"` 为计划值。
- 未读取任何 CropsNH/IC2/Forestry 类成员、字段或方法；未 import CropsNH/Forge/MC 类（生产仅 import `com.gtnhrts.rts.api.*`、JDK、`javax` 无；工具链测试里的 `javax.tools` 仅测试夹具用于编译私有假 presence 类）。
- 无 `Class.forName` 探测其它类；无反射写/构造器/线程/文件 IO/静态可变状态；`Class.forName` 仅此一处且 `initialize=false`。测试内 fake class loader/临时 `javac` 只用于测试。

## 9. 给后继（P122/P123/P124/P147）的接口与下一步

- 模型/目录：`CropSpeciesId/CropTier/CropStats/CropSpecies/ParentPair/CropRequirement(Soil,Water,Light,LightChannel)/MutationRule/MutationCandidate/MutationResolver.resolve(...) -> Resolution`；`CropDataSource.base(...)/Snapshot/Status`、`CropDataSource.cropsNh(...)`、`CropCatalog.build(...)`、`CropCatalog.speciesById/mutationsFor/species()/sources()/availableSources()/diagnostics()/version()/digest()`、`CropCatalogRegistry(base, optionalSources[, enabled]).catalog()`、`CropModelModule`。
- 几何/排序：`FieldShape`、`FieldCell(Role)`、`CropField`、`FieldSet`、`FieldSetValidator.validate/validateField`、`FieldPriority`、`FieldOrder`、`FieldIssue(Code)`。
- 事实/评估：`CropLightProbe(Sample)`、`CropSite(SoilFact/WaterFact/LightFact)`、`CropSiteReader(probe?).read(snapshot,position,requirement)`、`CropRequirementEvaluator.check/evaluate/evaluateAll`、`FieldEvaluation(Status,CellResult)`、`CropModelDiagnostics.summarize/summarizeAll`。
- P122 规划：从 `CropCatalog.species()/speciesById/mutationsFor` 取物种/规则；用 `MutationResolver.resolve(catalog,parentA,parentB,statsA,statsB[,site])` 获取**全部**候选与未知/不可用原因；不要把 `weight` 当概率/轮次承诺；用 `FieldSetValidator.validate` + `FieldOrder` 获取可用田顺序和禁用/非法状态；计划层需处理未知属性/环境/随机性披露（P122 自己输出 `MUTATION_UNCERTAIN` 等，不要求 P121 预测）。
- P123 执行：以 `FieldSetValidator.validate` 先核整批几何；`CropRequirementEvaluator.evaluate/evaluateAll` 对每块 CROP 格用最新 `WorldSnapshot` + `expectedWorldRevision`（当前已知世界修订）和 `CropLightProbe` 得到 `FieldEvaluation`；只有 `status==VALID` 的格才可进入种植/维护步骤；`INVALID`/`UNKNOWN` 记录 `FieldEvaluation.catalogVersion`、`worldRevision`、逐格 issues/诊断，按 P123 策略重读或中止；不可把未加载/缺探针/无水源当真值；`CropSiteReader` 仅只读快照，执行动作仍归 P123/P043/P046，P121 不写世界。
- P124/持久化：P124 只持久化自己运行数据；每次重读源/目录后比对 `catalog.version()` 与 `FieldEvaluation.catalogVersion`，版本变化→重建目录/旧评估不沿用；模块禁用仅丢弃 `CropModelModule`/registry 内存引用，不删 P124 数据；不自动评估/建田/执行。
- P147 实机验收：在 GTNH 实例记录 IC2/CropsNH（或实际作物模组）版本与真实物种/突变/需求数据；用真实 `WorldSnapshot` 验证水窗口所有格均有 `BlockView`、`stateKey=m0..m7`/其它允许土壤/光探针 `Sample` 可用；验证 `CropDataSource.cropsNh` 真实主类名/版本前缀与 mapped 数据归一；记录真实目录 digest/版本、字段/需求/突变/优先级评估结果；任何未观测/不支持保持 UNKNOWN/UNAVAILABLE，不猜不近似；补齐 P121 未做的实机项后才可把对应项标为实机通过。
- 回滚：revert 本分支 3 个提交即可；无数据迁移/无持久化/无构建变更（除新增测试源外）；未推送 GitHub、未建 PR，待总控复核合入 `rewrite-v2`。
