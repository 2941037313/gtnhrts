# P125 · 养蜂数据、物种路线与蜂箱模型 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `a6f48bb`**（最终clean分支 `pkg/P125-bees-model @ 613feea`，基b89e1bc，提交 `8f3359b` feat / `b434948` test / `613feea` docs；2026-12-25 11:12 总控复核合入；最新含P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAddonsJava r2Check --no-daemon` BUILD SUCCESSFUL 1m1s，**901 PASSED/0 FAILED** = 纯测试676（既有，160套件bad0）+ r2Test225（既有174 + P12551：model BeeCatalogVersion4/BeeMutationRules7/BeeRoutePlanner9/BeeHiveModel6/BeeSourceGuard7 + source ForestryAbsentDegrade6/OptionalModProbe6/ReflectionFailureDegrade6；全部bad0）；与面包旧基线602+150=752一致无回归。diff35路径=addons.bees.model24生产+en/zh lang2（42键配对）+src/test8类51+交接；只写本包无API/build/旧源。**总控裁决接受 Option B**：rtsPureTest classpath不含rtsAddons，5个纯模型测试类及source测试均放src/test由r2Test执行，未改构建，记真实NEED_SHARED_CHANGE留P001/P016另案；总控已在整树r2Check实际验证。caveat接受并披露：未实机/未打包/未推送；Forestry API/版本前缀/Gendustry槽位布局为公开资料计划值，基础Forestry tile槽位布局未实机冻结，readHive对未知句柄fail-closed UNKNOWN/PARTIAL+RTS-...102/103；Gendustry工业蜂箱当前只返回unknownSpecies单位+104、真实可用待P147；概率/周期不承诺；无独立reviewer仅总控复核；P126接缝见原交接)
- 执行者：面包（dsh-4rxv8）
- 分支 / worktree：`pkg/P125-bees-model` @ `.agents/worktrees/P125-bees-model`
- 基线：`rewrite-v2 @ b89e1bc`（= 派工时 `8de1266` + 之后合入的 P033 4 个提交；代码树含 `efd587b`）
- 提交：
  - `8f3359b` feat：24 个生产文件 + 2 个双语语言片段
  - `b434948` test：8 个测试类（51 个 `@Test`）
  - 本交接文档提交在末尾（docs）
- 前置与当前依赖：P004/P029/P030/P050 均已合入主线；本包未改 API/build/CI/旧代码/其它包，未推送、未合并、未实机、未打包。
- 写集：仅新增本包文件，共 34 个新增路径（24 生产 + 2 语言 + 8 测试）；见下节。工作树干净。

## 1. 已完成（实现了什么）

### 1.1 纯只读模型与规则（`rtsAddons/.../addons/bees/model`，19 文件）

- `BeeSpeciesId`：稳定 `modId:path`（modId 小写，path 保留 allele UID 大小写/点号）；`parse`/`isValid`/`canonical`/排序；绝不从显示名或相似名称构造物种身份。
- `BeeUnitKind{QUEEN,PRINCESS,DRONE}`、`BeeHiveKind{APIARY,INDUSTRIAL_APIARY,BEE_HOUSE,UNKNOWN}`、`BeeHiveState{EMPTY,BREEDING,PRODUCING,IDLE,BLOCKED,UNKNOWN}`。
- `BeeGenome`：只保存已观测且排序后的 trait 键值，未观测 trait 缺席（不是 unknown/0/false 默认）；不可变。
- `BeeEvidence(source,dataVersion,observedAtTick,Confidence,detail)`：只有 `CONFIRMED/OBSERVED` 的 `actionable()` 为真；`ESTIMATED/UNKNOWN` 可携带但不计入库存/路线/保护。置信度统一用 `api.world.Confidence`（C02 的 storage.Confidence 在 `BeeStock.fromStorage` 按同名枚举映射）。
- `BeeUnit(itemKey,species,kind,traits,evidence)`：`species == null` 显式表示身份未知并保留原 `ItemKey`；不按物品名称猜测。
- `BeeMutationRule(parentA,parentB,child,conditions,chance?,source,version)`：
  - 规则对父母种对称（公主为任一亲本种 + 雄蜂为另一亲本种）；只有目录显式声明的规则才可用，自交 `parentA==parentB` 也必须显式声明；
  - `Condition(key,state)`，`ConditionState{OBSERVED,UNOBSERVED,UNKNOWN,VIOLATED}`（`VIOLATED` 为追加状态，用于观测到条件不满足时阻止蜂箱/规则）；
  - `chance` 可空、仅来源数据、范围 `[0,1]`，不参与“必成”判断或路线排序；`signature` 稳定文本 ID。
- `BeeProductRule(species,outputs,conditions,chance?,source,version)`：输出是 P030/P050 规范 `ResourceAmount`，按 canonical key 排序、去重校验，未知产物键原样保留、不映射猜测；`chance` 同上。
- `BeeHiveSlot(role,index,itemKey?,amount?)`，`Role{PRINCESS,QUEEN,DRONE,FRAME,PRODUCT,OUTPUT}`；空槽 `itemKey=null,amount=null`，有物但数量未知时 `amount=null`。
- `BeeHiveModel`：不可变观测 + 推导状态；`unloaded(...)` 永远 `UNKNOWN` 且带 `103`，不是 `EMPTY`。
  - 状态推导顺序：`UNKNOWN`（未加载/不可用/非 actionable 置信度/kind 未知/PARTIAL 且未观测到任何蜂或产物）→ `BLOCKED`（存在 `VIOLATED` 条件，或全部产物/输出槽已占满）→ `EMPTY`（仅 `READY` 且确认无蜂、无产物/产物槽）→ `PRODUCING`（有蜂且有实际产物列表或已占产物/输出槽）→ `BREEDING`（观测到蜂后，或至少一只公主+至少一只雄蜂）→ `IDLE`（仅单性别/仅残留产物/无进展）。
  - 产物只来自实际观测列表/槽位，`amount=0` 过滤不算产物；`productSlotsFull()` 仅在存在产物槽且全部占用时为真；满槽时仍保留实际 `products()` 供 P126 收取后重读，不预测产物/周期。
  - `PARTIAL` 但实际已观测到蜂后等非空证据时仍可推导出可观测非空状态；`PARTIAL` 空观测保持 `UNKNOWN`+`103`，不伪造空箱。
- `BeeStock`：只统计 actionable 且 `species != null` 的单位；`count/countSpecies/hasUsable`；`merge`/`plusHive`（仅 actionable 蜂箱加供给，未知蜂箱只带诊断）；`fromStorage(StorageSnapshot, Map<ItemKey,BeeUnit>)`：
  - 快照或条目置信度非 `CONFIRMED/OBSERVED` 不计；`ESTIMATED/UNKNOWN` 条目跳过；非 `ItemKey` 跳过；
  - 只有调用方显式给出的 `ItemKey -> BeeUnit` 模板才变成蜂单位，最多 4096 个，超限/身份空/未知给 `108/104`；未识别物品不按名称猜测；
  - 单位证据 `source="storage"`、`dataVersion="rev:<revision>"`、`observedAtTick=snapshot.observedAt()`、`detail="slot=<index>"`、置信度映射自条目 `storage.Confidence`。
- `BeeSourcePolicy(keepLastPrincess,keepLastDrone,keepLastQueen,protectLastOfSpecies)`：每类保留最少数量（整数，`strict()=(1,1,1,true)`，`none()=(0,0,0,false)`）。
- `BeeDiagnostics`：仅冻结码 `RTS-BEES-101..110`、固定消息键 `rts.bees.model.diag.101..110`、`SourceStatus{READY,PARTIAL,UNAVAILABLE,DISABLED}`、不可变诊断条目（仅稳定 token，不含异常原文/玩家文本）。

### 1.2 路线规划与最后种源保护（`BeeRouteStep`/`BeeRoute`/`BeeRoutePlanner`/`BeeSourceGuard`）

- `BeeRouteStep`：`parentA,parentB,child,conditions,uncertain,evidence`；来源 `chance` 只写入 evidence detail（`chance=0.37`/`chance=unknown`）；只要任一条件非 `OBSERVED` 即 `uncertain=true`；`VIOLATED` 规则不会成为步骤。
- `BeeRoutePlanner.plan(catalog,stock,target,policy[,Limits])`：
  - 初始能力仅取目录已知物种的 actionable `PRINCESS`/`DRONE`；目标已有任一 actionable 单位（含蜂后）→ 零步骤 `found/ alreadyInStock`；
  - 规则对父母对称；`VIOLATED` 条件规则跳过；派生出的子代作为后续步骤的“计划中未来亲本”（两角色都可），不代表后代已实际存在；
  - 有界 BFS：`Limits(maxDepth 1..64, maxNodes 1..100000, maxRoutes 1..256)`，默认 `(8,512,16)`；已到达状态按（步数少 → 不确定条件少 → 已知条件多 → 稳定 `ruleSignature` 计划键）保留最佳；同状态不重复展开且不成环；达到预算/深度给出 `searchLimitReached`/`searchBudgetExhausted`；
  - 找不到：`missing` 含 `missingRule:<target>`、`missingPrincess:<species>`、`missingDrone:<species>`、`ruleConditionsViolated:<sig>`、`noUsableRule:<target>`、`unknownTarget:<id>` 等稳定 token；`uncertainties` 含不确定条件键；诊断 `106`（未知目标另 `104`）；
  - 找到：诊断带路由条件不确定 `105`；部分目录带 `catalogPartial` 不确定性与原目录诊断；最后把候选路线交给 `BeeSourceGuard.check(route,stock,policy)`，若严格策略发现最后种源风险，路线仍 found 但附 `guard:RTS-BEES-107:*` 不确定性与 `107` 诊断；
  - 目录 `UNAVAILABLE/DISABLED` 不规划：`missing=["catalogUnavailable:<status>"]`、诊断保留原状态（如 `101`）+ `106`；路线绑定 `catalog.version()`，`isValidFor(catalog/version)` 版本一变即失效。
- `BeeSourceGuard.check(route,stock,policy[,playerConfirmed])` 只读：
  - 按实际 actionable 库存模拟每步消耗（优先实际单位；需要时消耗计划中后代并记 `futureReliance`）；结果 `ALLOW/CONFIRM/BLOCK`、稳定 reasons、受保护物种列表；
  - `BLOCK`（`RTS-BEES-107`）：会低于 `keepLastPrincess/Drone/Queen` 最小值、`protectLastOfSpecies` 下某物种实际单位归零、或目标物种实际单位归零（目标种源保护独立于 policy 开关）；同物种蜂后计入“物种是否归零”；actionable 之外的估算/未知单位永不计数/永不算供给；
  - 父本不足：`BLOCK` + `RTS-BEES-106:insufficientStock:<ruleSig>`（不报 107）；
  - 无保护冲突且无未来依赖：`ALLOW`；存在最后种源冲突但 `playerConfirmed=true` 且**不依赖未发生后代** → `CONFIRM`（reasons 含 `confirmedByPlayer`）；依赖计划中后代时即使明确确认也保持 `BLOCK`（`cannotConfirmFutureReliance`）；不因概率/可能成功放行；
  - 非 found 路线 `BLOCK RTS-BEES-106:noRoute`；已满足零步骤 `ALLOW noConsumption`。方法不修改库存/路线。

### 1.3 可选模组反射隔离（`bees/model/source`，5 文件）

- `BeeReflectionAccess`：不可变 `Whitelist`（允许类 + 字段 + 方法名/参数个数，0..4）；只有白名单内才 `Class.forName(name,false,loader)`/`getField`/`getMethod`；无 `setAccessible`、无字段写、无构造器调用、无 setter/write/remove/clear/delete/drop/insert/put/open/click/use 类方法入白名单；主线程由注入 `BooleanSupplier` 判定；任何缺失/类型不符/目标异常 → `MISSING/FAILED` + `102`（detail 仅稳定 token，不含异常原文）；白名单外/非主线程/被拒绝 → `DENIED` + `110`。
- `OptionalModProbe`：按 `OptionalMod{FORESTRY(main class forestry.Forestry; 版本前缀 4./5.), GENDUSTRY(net.bdew.gendustry.Gendustry; 1.), CROPSNH(com.gtnewhorizons.cropsnh.CropsNH; 2.)}` 懒探测；`Class.forName(...,false,loader)` 不初始化；缺失→`UNAVAILABLE`+`101 optionalModAbsent:<mod>`；版本不匹配→`101 versionUnsupported:<mod>@<version>`；版本查询抛错→`101 versionLookupFailed:<mod>`；非主线程/类加载被拒/异常→`110`；版本 `null/blank/unknown` 不算不匹配；无任何静态缓存，每次 `probe/probeAll` 都重新探测。
- `ForestryBeeSource`：
  - `disabled()`/`enabled(...)`，`enabled=false` 时 `probe/catalog/readHive` 完全不触类加载器/版本查询；`enabled` 默认关，由 P014/P126 在模块配置打开后注入；
  - `catalog()`：`AlleleManager.alleleRegistry.getRegisteredAlleles()` 只读提取蜂种（按 allele UID 的稳定 modId/path，不用显示名）；`IAlleleRegistry.getSpeciesRoot("rootBees").getMutations(false)` 只读提取父母/模板子代/`getBaseChance`(0..100 归一到 [0,1]，非法→null+`105`)/`getSpecialConditions`(不把本地化文本当键；映射为 `specialConditionN` 且状态 `UNKNOWN`，数量上限 32)；`IAlleleBeeSpecies.getProductChances/getSpecialtyChances` 需注入 `Function<Object,ItemKey> itemKeyResolver`（无/解析失败→缺失项不猜，`102/104` + `PARTIAL`），每个产物一个 `ResourceAmount` 数量 1、条件 `productConditions` 为 `UNKNOWN`；上限 species alleles 8192、mutations 16384、每物种产物 32；重复签名跳过并记 `105`；无蜂种可读→`PARTIAL`+`102 noBeeSpeciesFound`；异常边界统一 `102`、`PARTIAL`，不抛给调用方；
  - `readHive(catalog,snapshot,pos,hiveTile)`：先验维度/快照加载/方块 id；维度不符 `108+103`；方块缺失/未加载→不读、不强制加载、`UNKNOWN`+`103`；方块族未知→`UNKNOWN`+`103`；Forestry 源不可用→`UNKNOWN`+探针诊断+`103`；`hiveTile==null`→`103`；**基础 Forestry 蜂箱 tile 槽位布局未经实机冻结，本包拒绝按未核实字段猜槽位**：可读句柄存在时返回 `UNKNOWN/PARTIAL`+`102 baseForestryHiveLayoutUnverified`+`103 hiveReadRefused`（明确 caveat，见 §5）。
- `GendustryBeeSource`：`probe()`/`extensionCatalog()`（Gendustry 不拥有独立蜂种目录，突变由 Forestry root 提取可见；自身扩展目录为空、存在时 `READY`、缺失 `UNAVAILABLE`+`101`）；`readHive(...)` 仅接受 `gendustry:apiary` 工业蜂箱（其余不猜）：
  - 快照未加载/缺块/维度错/模组缺失/无句柄/未注入 itemKey 解析器/`getSizeInventory` 或槽读取失败 → 整个蜂箱 `UNKNOWN/PARTIAL`+`102/103/104`，不返回半真模型，不套用普通蜂箱；
  - 按公开工业蜂箱布局读取：槽 0 蜂后、槽 1 雄蜂、槽 2..5 升级件（忽略）、槽 6..14 输出；通过白名单 `getSizeInventory()/getStackInSlot(int)/ItemStack.stackSize` 只读；空槽用实际数量 0 判断；非蜂后/雄蜂身份不解析物种，单位用 `BeeUnit.unknownSpecies` + `104`，不猜物种；产物按实际槽位/数量进入 `products()`；蜂箱状态仍由 `BeeHiveModel` 推导；`PARTIAL` 原因是蜂种身份未解析/反射未实机，不虚称完整。
- `CropsNhKeySource`：只做可选探测与键对齐确认；CropsNH 缺失/版本不符不产生任何诊断、不影响养蜂；`align(amount)` 原样返回同一 `ResourceAmount`；存在时只确认 canonical 非空（空→`104`），不改写/不映射键；从不读取 CropsNH 类判蜂种。
- 所有第三方类名/字段/方法只出现在 `bees/model/source` 的白名单常量/探测表；模型与路线代码无 `forestry/gendustry/cropsnh` 类引用。

### 1.4 语言片段

- `src/main/resources/assets/gtnhrts/rtslang/en_US/bees.model.lang` 与 `zh_CN/bees.model.lang` 各 42 个同键（`rts.bees.model.*`：标题/状态/状态枚举/蜂箱种类/单位/槽位角色/决策/保护提示/诊断 101–110），UTF-8 无 BOM、无重复键。P016 `LanguageFragmentTest` 全绿。

## 2. 实际写集（34 个新增路径）

```text
src/rtsAddons/java/com/gtnhrts/rts/addons/bees/model/
  BeeCatalog.java BeeDiagnostics.java BeeEvidence.java BeeGenome.java
  BeeHiveKind.java BeeHiveModel.java BeeHiveSlot.java BeeHiveState.java
  BeeMutationRule.java BeeProductRule.java BeeRoute.java BeeRoutePlanner.java
  BeeRouteStep.java BeeSourceGuard.java BeeSourcePolicy.java BeeSpeciesId.java
  BeeStock.java BeeUnit.java BeeUnitKind.java
src/rtsAddons/java/com/gtnhrts/rts/addons/bees/model/source/
  BeeReflectionAccess.java CropsNhKeySource.java ForestryBeeSource.java
  GendustryBeeSource.java OptionalModProbe.java
src/main/resources/assets/gtnhrts/rtslang/en_US/bees.model.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/bees.model.lang
src/test/java/com/gtnhrts/rts/addons/bees/model/
  BeeCatalogVersionTest.java BeeHiveModelTest.java BeeMutationRulesTest.java
  BeeRoutePlannerTest.java BeeSourceGuardTest.java
src/test/java/com/gtnhrts/rts/addons/bees/model/source/
  ForestryAbsentDegradeTest.java OptionalModProbeTest.java ReflectionFailureDegradeTest.java
```

- 未改 `rtsApi`、P004/P029/P030/P050/P121/P126、其他包、`build.gradle.kts`、CI、旧代码、`VERSION`；未新增资源/配置/语言片段以外文件。
- 未新增 `src/rtsPureTest/java/.../bees/model/` 文件：见 §4 偏离。

## 3. 验证证据（命令 + 结果）

环境：独立 ASCII 镜像（把本分支 `src/` 与构建脚本复制到纯 ASCII TEMP 目录；真实 ASCII `GRADLE_USER_HOME` 为共享 Gradle 缓存的 ASCII 副本；JDK25 运行 Gradle、工具链 JDK17 编译/测试）。未在中文路径直接跑 Gradle，未改项目构建脚本。

1) 生产编译
```powershell
.\gradlew.bat compileRtsAddonsJava --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 53s`（仅既有 `StoreBatchImpl` 未检查操作提示；本包 0 error）。

2) P125 定向测试
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.bees.model.*" --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL`；8 个测试类，**51 tests / 0 failures / 0 errors / 0 skipped**：

| 测试类 | 用例数 | 覆盖 |
|---|---:|---|
| `BeeRoutePlannerTest` | 9 | 已拥有/自交仅显式、方向对称、少步优先、已知条件优先、违反规则跳过、缺父本/规则/未知目标、环与深度/节点预算、部分/不可用目录、严格 policy 标注、稳定排序与重复调用一致 |
| `BeeSourceGuardTest` | 7 | 严格最小保留公主/雄蜂/蜂后、最后物种/目标种源保护、显式确认→CONFIRM、未来依赖拒绝确认、非 actionable 不计、父本不足 106、只读不改库存 |
| `BeeHiveModelTest` | 6 | 未加载/未知/估算/PARTIAL 空→UNKNOWN 非 EMPTY、EMPTY/BREEDING/IDLE/PRODUCING、满槽/违反条件 BLOCKED、不可变与非法形状、Stock 仅 actionable、C02 `fromStorage` |
| `BeeMutationRulesTest` | 7 | 物种 ID、只含已观测 trait、单位未知身份、证据可执行性、条件四态、规则 nullable chance/不确定、产物规范排序与校验、诊断 10 码与消息键 |
| `BeeCatalogVersionTest` | 4 | 内容确定性 SHA-256 版本、任一内容变化即变版本、声明物种/重复签名校验、不可变集合与查询、空/部分目录状态诊断 |
| `OptionalModProbeTest` | 6 | 真实二进制名假类（测试内编译到私有 TEMP）验证 `initialize=false` 不触发静态块、缺模组 101、版本不符 101 不连带其他源、非主线程/类加载拒绝 110、版本查询异常 101、版本前缀与值对象校验 |
| `ForestryAbsentDegradeTest` | 6 | 禁用源不探测/不读/不查版本、Forestry 缺失目录 UNAVAILABLE+101 不自增缓存、已加载蜂箱缺模组 UNKNOWN+101+103、未加载/缺块/异维度/异方块不读取、Gendustry 缺失只影响自身、CropsNH 缺失不改键/无诊断/不影响规划 |
| `ReflectionFailureDegradeTest` | 6 | 白名单只读成功且不初始化、白名单外/越权/非主线程 110、缺字段/缺方法/异常/类型不符 102 且不泄异常原文、禁止 set/write 等名单、构造器/arity 校验、Forestry/Gendustry/CropsNH 在“模组存在但反射成员缺失”时 PARTIAL/UNKNOWN+102/103 |

3) 整树复核
```powershell
.\gradlew.bat r2Check --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 41s`；JUnit XML 计数：

- `rtsPureTest`：**142 classes / 602 tests / 0 failures / 0 errors / 0 skipped**（基线 `b89e1bc` 的纯测试套件 + P016 ArchUnit/源码/语言守卫全绿；含新语言片段配对/所有权/UTF-8 无 BOM 检查）。
- `r2Test`：**38 classes / 150 tests / 0 failures / 0 errors / 0 skipped**（基线 99 + P125 51；既有 addons/automation 测试无回归）。
- 合计 **752 PASSED / 0 FAILED**。无红灯测试被提交。

未执行/未声称：
- `rtsPureTest --tests "com.gtnhrts.rts.test.addons.bees.model.*"` 因 §4 构建缺口无对应目录，不能运行；改由 `r2Test` 定向运行全部 8 个测试类。未改 build 强行使其可编译。
- 未实机、未接真实 Forestry/Gendustry/CropsNH、未联网、未打包、未安装 JAR、未递增版本、未 push、未合并。

## 4. 偏离与待裁定/待披露

- **NEED_SHARED_CHANGE（构建类路径）— 已早报总控**：`build.gradle.kts` 的 `rtsPureTest` 编译/运行类路径只含 `rtsApi/rtsCore/rtsAutoCore/rtsArchCore/rtsUiCore/rtsUiKit`，不含 `rtsAddons`；而 P125 §3 要求生产与纯模型测试都在 `rtsAddons`（`addons.bees.model`）。因此 5 个纯模型测试类无法放在 §3 指定的 `src/rtsPureTest/java/com/gtnhrts/rts/test/addons/bees/model/` 编译。按 P131/P130 的 **Option B 先例**，5 个模型测试类改放 `src/test/java/com/gtnhrts/rts/addons/bees/model/`，与 §3 允许的 3 个 source 测试同由 `r2Test` 运行；未改构建、未在 `rtsPureTest` 放任何文件。若总控裁定迁移路径或由 P016 统一扩 `rtsPureTest` 类路径，可在不改测试主体的情况下迁移。已向总控报备，未收到单独回复；以总控复核裁决为准。
- **测试/模型类型命名**：§4 给出的是契约草图，部分附加嵌套类型为不新增 §3 之外的顶层文件而作为既有类型成员实现：`BeeDiagnostics.SourceStatus/BeeDiagnostic`、`BeeMutationRule.Condition/ConditionState`、`BeeStock.ProductObservation`、`BeeRoutePlanner.Limits`、`BeeSourceGuard.Decision/GuardResult`、`BeeReflectionAccess.Whitelist/Outcome/ReadResult`、`OptionalModProbe.OptionalMod/ProbeResult`、`GendustryBeeSource`/`CropsNhKeySource` 的嵌套返回记录。`ConditionState` 追加第四态 `VIOLATED`，`SourceStatus` 含 `DISABLED`+`PARTIAL`。
- **`BeeHiveModel` 字段口径**：用 `WorldPos pos`（含 dimension）并提供 `dim()`；`queen()` 可空直接返回、另有 `queenOptional()`；`products()` 仅实际观测且正值；未加载时无任何槽/单位/产物伪造。`slots()` 规范化按角色 ordinal+index 排序，units 按 species canonical/itemKey canonical 排序，便于稳定输出。
- **`BeeHiveModel` 的 PARTIAL 口径**：`PARTIAL` 空观测 → `UNKNOWN`+`103`（不确认空箱）；`PARTIAL` 但已有实际观测到的蜂后/蜂/产物 → 可推导对应非空状态并 `actionable()`（如 PARTIAL+蜂后=BREEDING；PARTIAL 带实际产物=PRODUCING），证据仍携带 `102`。这是为了“字段缺失只让该字段 UNKNOWN，其余可读字段仍可用”，同时不把缺失字段当空。
- **`BeeSourceGuard` 确认语义**：默认 `check`（无显式确认）对任何 107 保护冲突返回 `BLOCK`；`playerConfirmed=true` 且不依赖计划中未来后代才返回 `CONFIRM`；依赖未来后代永远 `BLOCK`（`cannotConfirmFutureReliance`）；无保护冲突时即使 `playerConfirmed=true` 仍 `ALLOW`（不虚标 CONFIRM）。`keepLastQueen` 最小值在 policy 与守卫计数中支持，但 P125 路线步骤只消耗公主/雄蜂，故纯路线不会消耗蜂后；蜂后仍计入“物种是否归零”与库存计数。
- **路线排序/未来依赖**：路线 found 后不在 `uncertainties` 中显式加“未来依赖”token（守卫结果才带 `futureReliance`）；仅条件不确定/目录部分/守卫风险进 `route.uncertainties`。后代作为计划中亲本不保证实际产生，不参与概率承诺。
- **`BeeStock.fromStorage` 显式映射**：非蜂单位物品（未出现在调用方 `identifiedUnits` 映射的 `ItemKey`）静默忽略，不报 104；只有模板有但 `species==null` 才报 `104`，避免把普通库存物品当未知蜂种刷诊断。`plusHive` 对非 actionable 蜂箱不增加供给但保留其诊断。
- **反射/模组版本白名单为计划值**：Forestry API 成员形状/类名、Gendustry `TileApiary` 类名/槽位布局、CropsNH 主类、版本前缀均为规划/公开 API 知识，**未在真实安装上验证**；见 §5 caveat。

## 5. 未完成 / caveat / 实机待验

1. **未实机**：无真实 Forestry/Gendustry/CropsNH；未启动游戏、未读真实蜂箱/物品 NBT、未验证 Forestry/Gendustry 版本。所有“存在模组时”的正向反射路径仅由测试内真实二进制名占位类/缺失成员降级测试覆盖，不能宣称真实模组养蜂读取已支持。
2. **真实版本前缀/类名待 P147 冻结**：`OptionalModProbe` 的探测主类 `forestry.Forestry`/`net.bdew.gendustry.Gendustry`/`com.gtnewhorizons.cropsnh.CropsNH` 与版本前缀 `4./5.`、`1.`、`2.` 是计划值；真实安装版本若不同可能被判 101，需 P147 记录实际版本后由总控裁决更新白名单表（表集中在 `source` 包，不影响模型/接口）。
3. **Forestry API 实读待实机校验**：`AlleleManager.alleleRegistry.getRegisteredAlleles()`、`getSpeciesRoot("rootBees")`、`getMutations(false)`、`IMutation.getAllele0/getAllele1/getTemplate/getBaseChance/getSpecialConditions`、`IAllele.getUID`、`IAlleleBeeSpecies.getProductChances/getSpecialtyChances` 按公开 API 形态实现且故意 fail-closed（任一缺失→102/ PARTIAL，不猜）；真实映射蜂种 UID、产物 ItemStack→P030 ItemKey 仍需注入 `itemKeyResolver` 与实机验证，未在实机执行。`getSpecialConditions` 的本地化字符串不直接作稳定键，统一 `specialConditionN` + `UNKNOWN`（路线因此 uncertainty+105），信息量受限但避免本地化/敏感文本进模型。`getBaseChance` 假定 Forestry 0..100 百分比口径，>1 归一到 [0,1]；若实际已是 0..1 则原样保留。
4. **基础 Forestry 蜂箱在线读取被有意拒绝猜测**：`ForestryBeeSource.readHive` 对已加载 apiary/beeHouse/alveary 但未冻结 tile 槽位布局的句柄返回 `UNKNOWN/PARTIAL`+`102/103`，不把普通字段/槽位当蜂窝；P147 记录实际版本/字段/槽位布局后需补冻结白名单与布局适配。`GendustryBeeSource.readHive` 按公开文档 15 槽（0 蜂后、1 雄蜂、2..5 升级、6..14 输出）尝试读取，但同样未实机验证；物种身份不从 NBT 解析，统一 `BeeUnit.unknownSpecies`（species=null）+104，因此真实工业蜂箱的单位不会被计入路线/保护库存，直到 P147 接 P030/Forestry 种群解析。
5. **产物规则覆盖有限**：Forestry 产物每个 ItemStack 映射为单个 `ResourceAmount` 数量 1 + 来源 `chance`，条件固定 `productConditions=UNKNOWN`；概率只作来源数据展示，不是产出保证；产物实际数量只认槽位/库存观测。未接 P050 配方目录，不虚称产物概率/周期预测。
6. **P126/P147 接缝**：P125 不写世界/库存/NBT/区块加载、不持久化、不启动线程/静态缓存、不接 UI/命令/服务端。P126 需从 `ForestryBeeSource`/`GendustryBeeSource`（默认关，经 P014 模块启用注入 loader/versionLookup/mainThread/itemKeyResolver）取目录与蜂箱；`BeeStock.fromStorage` 接 P009/P031 的 `StorageSnapshot` + P030 明确物品解析；规划用 `BeeRoutePlanner.plan`，执行前/每步重读后用 `BeeSourceGuard.check(route,stock,policy,playerConfirmed)` 校验并按 `route.isValidFor(catalog)` 处理目录重建；旧 `catalog.version()` 变化旧路线立即作废（`109` 语义，具体重建由 P014/P126 触发）。
7. **验证边界**：所有 51 个 P125 测试运行时在 `r2Test`（MC 类路径由 Gradle 提供，但测试本身只使用 API 值类型、JDK 反射/编译器和 JUnit，不引用 MC/Forge/第三方模组类）。`r2Check` 整树 752/0 已过，但未由总控独立复核；未实机/未打包/未推送。工作树最终干净后交总控复核。

## 6. 边界表覆盖（§7 十条逐条）

| # | 边界 | 实现与测试证据 |
|---:|---|---|
| 1 | Forestry 未安装/版本不符 | `OptionalModProbeTest.absentModIsUnavailableWith101`、`unsupportedVersionIsUnavailableWith101AndDoesNotAffectOtherMods`；`ForestryAbsentDegradeTest.absentForestryCatalogIsUnavailableWith101AndEmptyData`/`loadedForestryHiveWithoutModIsUnknownPartialNeverEmpty`；`GendustryBeeSource` 缺失不连带；`CropsNhKeySource` 缺失无影响（`gendustryAbsent...CropsNh...`） |
| 2 | 反射字段缺失/改名 | `ReflectionFailureDegradeTest.presentModWithMissingApiMembersDegradesSourcesToPartial102`（模组存在、API 类缺→PARTIAL+102 而非崩溃/默认）；`missingMembersAndFailedInvocationDegradeTo102WithoutLeakingExceptionText`；BeeReflectionAccess 缺失/异常/类型不符→102；白名单外/非主线程→110 |
| 3 | 区块未加载/蜂箱不可见 | `ForestryAbsentDegradeTest.unloadedMissingOrForeignDimensionHivesAreNeverReadOrForced`（未加载/缺块/异维度/异方块：不读、不强制、不返回 EMPTY，加载计数 0）；`BeeHiveModelTest.unloadedOrUnknownHiveIsNeverEmpty`、`...PARTIAL空观测...` |
| 4 | 蜂种身份不明/名称像某物种 | `BeeMutationRulesTest.unitsKeepUnknownIdentityExplicit...`（species=null 保留 itemKey）；`BeeRoutePlannerTest.missingParentsRulesAndUnknownStockAreExplainedExplicitly`（null/未声明物种不计库存、unknownTarget 不猜）；`BeeHiveModelTest.stockCountsOnlyActionable...`（unknown 不计）；`GendustryBeeSource` 读蜂后/雄蜂用 unknownSpecies+104 |
| 5 | 突变/产物规则缺或条件不全 | `BeeRoutePlannerTest.knownConditionsBeatUnknownConditionsAndViolatedRulesAreNeverUsed`（uncertain 条件标 uncertainty+105；VIOLATED 规则跳过、不造边）；`BeeMutationRulesTest.mutationRules.../productRules...`（chance 空未知、条件不全只标不确定）；`ForestryBeeSource` 缺成员 102/105、条件 `specialConditionN` UNKNOWN |
| 6 | 路线需亲本但只剩最后一只公主/雄蜂/蜂后 | `BeeSourceGuardTest.consumingTheLastPrincessOrDroneBlocksWith107ByDefault`（默认 BLOCK 107）、`explicitConfirmation...`（确认仅在不依赖未来后代时 CONFIRM，否则 BLOCK）、`protectLastOfSpeciesAndTargetProtection...`（最后物种/目标种源保护，蜂后使物种不归零）、`nonActionableUnitsNeverCount...`；`BeeRoutePlannerTest.strictPolicyAnnotatesLastSourceRisk...`（路线 found 仍附加 107 风险不隐藏） |
| 7 | 蜂箱产物槽满/未成熟/无产物 | `BeeHiveModelTest.fullProductSlotsOrViolatedConditionsBlockWithoutPredictingProducts`（9/9 满→BLOCKED，留一空→PRODUCING，仅实际产物、零量过滤、不预测未成熟/掉落）；`emptyBreedingIdle...`（PRODUCING 需实际产物+蜂；无蜂残留/单性别 IDLE；满槽与部分槽区分） |
| 8 | Gendustry 工业蜂箱字段不同/缺失 | `ReflectionFailureDegradeTest.presentModWithMissingApiMembers...`（Gendustry 存在但 tile 类/方法缺→INDUSTRIAL_APIARY UNKNOWN/PARTIAL+102+103，不套普通蜂箱；错方块族不认）；`GendustryBeeSource` 仅接受 `gendustry:apiary`，任一槽/库存大小失败整箱 UNKNOWN、不返回半真；实机 caveat 见 §5 |
| 9 | CropsNH 缺失或存在 | `ForestryAbsentDegradeTest.gendustryAbsent...CropsNh...`（缺失：probe 101 但 align 原样、无诊断、Bee 路线/保护结果不变）；`ReflectionFailureDegradeTest...`（存在且版本支持：原样 aligned=true；版本不符：aligned=false、无诊断）；CropsNH 不判蜂种 |
| 10 | 模组升级/目录版本变/模块禁用重启用 | `BeeCatalogVersionTest.versionIsStable.../violations...`（内容/条件/chance/来源版本/物种变化→新 SHA-256 版本）；`BeeRoutePlannerTest.simpleRoute...`（旧路线 `isValidFor(rebuilt)=false`，新路线绑定新 catalogVersion）；`ForestryAbsentDegradeTest.disabledSourceNeitherProbesNorReads...`（禁用零加载零版本查询、DISABLED 状态；重启用后新探测不沿用旧规则由无缓存实现保证）；目录 UNAVAILABLE/DISABLED 规划不沿用旧规则（`partialAndUnavailableCatalogs...`） |

## 7. 诊断码（仅冻结追加）

| 码 | 触发（本包实现） |
|---|---|
| `RTS-BEES-101` | OptionalModProbe 缺模组/版本前缀不符/版本查询失败（`ForestryBeeSource.catalog/readHive` 与 `Gendustry/CropsNh` 透传） |
| `RTS-BEES-102` | BeeReflectionAccess 成员缺失、类型不符、调用失败；Forestry 提取缺 alleleRegistry/allele UID/产物 key/目录装配失败/反射上限；Gendustry 库存大小/槽/stackSize 不可读或 itemKey 解析器缺失；`baseForestryHiveLayoutUnverified` |
| `RTS-BEES-103` | BeeHiveModel 未加载/不可读/未 actionable/未知 kind/PARTIAL 无蜂产物/`hiveNotLoaded`/`hiveHandleMissing`/`hiveReadRefused`/`hiveSourceUnavailable`/`hiveSourceDisabled` 等 |
| `RTS-BEES-104` | 蜂单位/物种/目标未知或被忽略（`BeeStock`/`BeeRoutePlanner`）；Forestry UID 不可映射/产物 key 未解析；Gendustry 蜂后/雄蜂 NBT 物种未解析（unknownSpecies）；CropsNH 空 canonical |
| `RTS-BEES-105` | 路线步骤条件不确定/产物规则条件 `productConditions=UNKNOWN`/chance 非法/特化条件缺失/重复规则跳过/上限截断 |
| `RTS-BEES-106` | 无可用路线（缺规则/亲本/目标未知/目录不可用/预算深度）；Guard 父本不足/非 found 路线 |
| `RTS-BEES-107` | 最后种源保护：`keepLastPrincess/Drone/Queen`、`lastOfSpecies`、`lastOfTargetSpecies`（默认 BLOCK；显式确认且不依赖未来→CONFIRM；否则仍 BLOCK） |
| `RTS-BEES-108` | 维度不符/库存快照或条目非 actionable/`BeeStock.fromStorage` 快照非 CONFIRMED/OBSERVED/单位数上限截断 |
| `RTS-BEES-109` | 目录版本不一致需重建由 `BeeRoute.isValidFor`/`catalog.version` 语义承载；本包未直接发 109 的事件（留给 P126/P014 在重建检查时发） |
| `RTS-BEES-110` | BeeReflectionAccess 白名单外/非主线程/反射被拒；OptionalModProbe 非主线程/类加载拒绝或异常 |

## 8. 白名单表（全部集中在 `bees/model/source`，未实机冻结）

- 探测类（仅 `Class.forName(name,false,loader)`，不初始化/不读成员）：`forestry.Forestry`、`net.bdew.gendustry.Gendustry`、`com.gtnewhorizons.cropsnh.CropsNH`。
- Forestry（`ForestryBeeSource`）：
  - 类字段：`forestry.api.genetics.AlleleManager#alleleRegistry`（static）。
  - 接口方法（arity）：`forestry.api.genetics.IAlleleRegistry#getRegisteredAlleles/0`、`#getSpeciesRoot/1`；`forestry.api.genetics.ISpeciesRoot#getMutations/1`；`forestry.api.genetics.IAllele#getUID/0`；`forestry.api.genetics.IMutation#getAllele0/0`、`#getAllele1/0`、`#getTemplate/0`、`#getBaseChance/0`、`#getSpecialConditions/0`；`forestry.api.apiculture.IAlleleBeeSpecies#getProductChances/0`、`#getSpecialtyChances/0`。
- Gendustry（`GendustryBeeSource`）：`net.bdew.gendustry.machines.apiary.TileApiary#getSizeInventory/0`、`#getStackInSlot/1`；`net.minecraft.item.ItemStack#stackSize`（instance field）。
- CropsNH：无反射成员读取，仅探测主类存在/版本。
- 通用网关本身不含第三方名字；所有调用公开、无 `setAccessible`、无构造器、无 setter/写操作。

## 9. 给后继（P126/P147）的接口与下一步

- 模型/规划：`BeeSpeciesId`、`BeeDiagnostics`（码/`SourceStatus`/`BeeDiagnostic`）、`BeeGenome`/`BeeEvidence`/`BeeUnit`、`BeeMutationRule.Condition(+State)`、`BeeMutationRule`/`BeeProductRule`、`BeeHiveSlot(Role)`/`BeeHiveKind`/`BeeHiveState`/`BeeHiveModel`、`BeeStock`、`BeeSourcePolicy`、`BeeSourceGuard.check(...)`、`BeeCatalog`、`BeeRouteStep`/`BeeRoute`/`BeeRoutePlanner.plan(...)`。
- 数据源：`OptionalModProbe(OptionalMod,ProbeResult)`、`BeeReflectionAccess(Whitelist)`、`ForestryBeeSource.enabled/disabled.catalog()/readHive(...)`、`GendustryBeeSource.enabled/disabled.probe()/extensionCatalog()/readHive(...)`、`CropsNhKeySource.enabled/disabled.probe()/align(amount)`。
- P126 消费建议：从最新基线合并本包后，先按 P014 模块配置启用 bees（默认关）并注入装载器/版本查询/主线程判定/`ItemKey` 解析器；读取 `catalog()`：若 `UNAVAILABLE/DISABLED` 或诊断含 101/102，按暂停/只读处理不猜；用 `BeeStock.fromStorage` 接实际库存（仅 actionable）+ `plusHive` 接 actionable 蜂箱；规划前 `BeeRoutePlanner.plan`，执行前/每步重读后用 `BeeSourceGuard.check(route,stock,policy,playerConfirmed)`，保护冲突默认 BLOCK，只有玩家明确确认且不依赖未发生后代才按 CONFIRM 记录；`route.isValidFor(catalog)` 为 false 立即作废旧路线并重建（发 109），不沿用旧规则；`Gendustry` 蜂箱物种身份目前 UNKNOWN，不要将其单位计入可用亲本/保护库存，等待 P147 实机补足。
- P147 实机验收项：装/缺 Forestry、Gendustry 变体、CropsNH 存在/缺失、真实蜂箱/工业蜂箱读取；记录确切模组版本、主类与 API/槽位字段名，复核 §5 caveat 1–4 并冻结白名单；验证实机产物 ItemStack→P030 ItemKey、真实槽位到角色映射、`getBaseChance` 口径、特殊条件处理；任何字段缺失必须保持 UNKNOWN/PARTIAL+102，不猜。
- 本次未推送 GitHub、未创建 PR（与团队本地分支复核流程一致）；请总控复核后合入 `rewrite-v2`。回滚：revert 本分支 3 个提交即可；本包不持久化、无数据迁移。
