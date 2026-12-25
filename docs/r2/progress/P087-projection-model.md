# P087 · 投影状态模型与材料汇总 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_MERGE**（纯模型 14 生产文件 + 4 测试类 12 @Test 全部通过；无真实 MC/GT/世界/库存适配、无渲染/执行、无实机）
- 分支 / worktree：`pkg/P087-projection-model` @ `.agents/worktrees/P087-projection-model`
- 基线：从 `rewrite-v2@9445eff3`（代码 `a6237366`）新建；最终 merge `rewrite-v2@29818e8b`（含 P132/P122 等最新主线）；最终 HEAD 见回执
- 执行者：年糕（dsh-3）

## 写集（严格 §3，仅新增 18 文件）

- `src/rtsArchCore/java/com/gtnhrts/rts/archcore/projection/**` **14 生产文件**：
  `package-info, ProjectionConfig, ProjectionStock, ProjectionWorld, ProjectionOccupancy, ProjectionRequest, ProjectionCell, ProjectionReason, ProjectionIssue, ProjectionSummary, ProjectionModel, ProjectionDeriver, ProjectionMaterialAllocator, ProjectionRules`。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/projection/**` **4 测试类 12 @Test**：
  `ProjectionStateTest` 3、`ProjectionMaterialTest` 3、`ProjectionStaleRangeTest` 3、`ProjectionDeterminismTest` 3。
- 无新增语言/资源；仅本交接 + README。未改 `api.*`/P006/P029/P081/P085/P086–P090/P122/build/CI/旧代码/旧测试/其它 docs；生产只 import `api.blueprint/build/resource` + JDK，纯 JDK 无 MC/Forge/GT/Gson/旧 `com.gtnhrts.*`/渲染/文件/网络/线程/随机/墙钟/静态可变状态。

## 实现摘要

- **纯类型/端口**：严格按 §4 记录：`ProjectionConfig(observerPos, rangeBlocks, ownOwnerId)`（ownOwnerId null→空=无自身占用；range<0 不限）；`ProjectionStock(confirmedAvailable, known, observedAtTick)`（防御性有序拷贝/非负/known=false 时忽略数值）；`ProjectionWorld {dimension,worldRevision,chunkLoaded,blockAt,isReplaceable,configObservable,configAt}`（只读端口，无真实适配）；`ProjectionOccupancy {Optional<Occupancy> at(GridPos)}` 仅显式占用；`ProjectionRequest(plan,site,world,protection,occupancy,stock,config)` 非空构造不修改任何输入；`ProjectionReason` 19 枚举、`ProjectionIssue(code,severity,target,detail)`、`ProjectionSummary(total,placeable,alreadyMatched,missingMaterial,blocked,configMismatch,outOfRange,stale,materialKnown)` 校验计数守恒；`ProjectionCell` 全字段防御性拷贝（expectedConfig TreeMap 稳定）；`ProjectionModel` 构造校验 summary/blocked/missing 公式/非负/cells key，`state()` 投影为 API `ProjectionState`（statuses、required/available/missing、blocked、stale）。
- **`ProjectionDeriver.derive` 单遍只读分类**（无静态缓存/不重算锚点阵列/不改计划及世界）：
  1. 读世界 dimension/revision（异常降级为跨维/过期）；stale = 维度不一致（plan/site/world 任一）∨ 修订不一致∨planId/planHash 空∨steps.index 非连续/重复；跨维额外 `015`；stalePlan 额外 `035`；所有受影响格 `BLOCKED`。
  2. 逐格优先级固定：重复目标→跨维/stale→范围→KEEP→chunkLoaded→保护→显式占用→动作分类→材料分配。raw cells 按 `TARGET_ORDER(x,y,z)`+step/sourceLocal/copyIndex/action/expected 等全键规范排序；重复 target 归并为一个 cell，`BLOCKED(CONFLICT,005)`，模型 total/cells 按唯一目标计；blocked 同序。
  3. 范围：Chebyshev `max(|dx|,|dy|,|dz|)>rangeBlocks`→`OUT_OF_RANGE`（`range<0` 不限，0 仅观察者格；distance 用 long 防溢出）；范围优先于 chunk/KEEP，不读世界。
  4. `KEEP`→直接 `ALREADY_MATCHED`/reason KEEP/无料/不读 world；`!chunkLoaded`/异常→`BLOCKED(CHUNK_UNLOADED,016)`（绝不空气）；`ProtectionPolicy.check(target, action, worldRevision)`：DENY→017、UNKNOWN/null/异常→018；VERIFY step 的 action 字符串为 `"VERIFY"`，其余为 `CellAction.name()`；显式 Occupancy 存在 owner!=ownOwnerId→`BLOCKED(OCCUPIED,032)`（at 异常/null → 同样 fail-closed；自身 owner 不阻塞；不邻接推断/不读预留）。
  5. 动作（身份=`blockId+meta`；配置按 expectedConfig 全部键值全等、不猜缺省）：`ALREADY_MATCHED` 身份+配置符→ALREADY_MATCHED 否则 BLOCKED TARGET_STALE 019；`REMOVE` 空气→ALREADY_MATCHED，身份符→PLACEABLE（无料），不符→BLOCKED019；`CONFIGURE` 身份不符→BLOCKED019，配置不可读→BLOCKED(CONFIG_UNREADABLE,032)，同→ALREADY_MATCHED，异→CONFIG_MISMATCH(status/reason，code019)；`PLACE/REPLACE` 身份符：配置同/空→ALREADY_MATCHED、异→CONFIG_MISMATCH、不可读→BLOCKED(CONFIG_UNREADABLE,032)；身份不符且空气/`isReplaceable`→PLACEABLE，否则 BLOCKED(TARGET_OCCUPIED,032)；`VERIFY`（`BuildStepKind.VERIFY`，P006 CellAction 无 VERIFY）符→ALREADY_MATCHED，否则 BLOCKED(VERIFY_MISMATCH,032)。`expectedConfig` 含 `machineId` 与 `BlockIdentity.machineId` 全比（null 不等）；其它键需 `configObservable=true` 且 `configAt` 非 null，缺少期望键即不符；额外实际键忽略；只含 machineId 时不读 configAt；空 expectedConfig 不读配置。
  6. `ProjectionMaterialAllocator` 唯一材料算法：仅 action∈{PLACE,REPLACE,CONFIGURE} 且 status∈{PLACEABLE,CONFIG_MISMATCH} 的待料格参与；按 step.index 升序，含待料格的 step 整步 `materialCost` 全量计入 `required`（同物品累计，不做按格摊分；matched-only/blocked step 不计，REMOVE/VERIFY/ALREADY_MATCHED/KEEP 不计）；`available=stock.known?confirmedAvailable（完整有序 Map）:空`；运行池按 step 整步原子扣料（任一项不足则该步**所有**待料格降 `MISSING_MATERIAL`，若 known=false reason=STOCK_UNKNOWN/detail `stock-unknown`，否则 reason=MISSING_MATERIAL/detail `missing_material:step=<i>`，该步不扣池，后续步继续）；`missing` 对每个 required 键 `max(0, required-available)`（含0值），不包含未 required 的 available-only 键；`materialKnown=stock.known`；缺料格不保留 CONFIG_MISMATCH；stock 未知时不把数值当可用、不伪造确定缺料可生产依据。
  7. `ProjectionModel`/`ProjectionSummary`/issues：summary 按最终 status 六计数守恒（total=unique cells）；blocked 仅 status BLOCKED 同序；issues 外层：dim/stale 全局（target空）015/035；重复 target 每目标 005；其余有非空 code 的最终 cell 逐格 issue（code/severity/detail），已知库存缺料逐格033 `missing_material:step=i`，stock unknown 逐格033 `stock-unknown`；CONFIG_MISMATCH/ALREADY 等无 issue 当 code 空？CONFIG_MISMATCH code019 有 issue；OUT_OF_RANGE code空无 issue；issues 稳定排序+去重。Severity 映射：stale/dim/conflict/protection/occupied/target stale/config unreadable/verify mismatch→BLOCKER；material/stock/chunk unloaded/config mismatch→WARNING；其它 INFO。
  8. `ProjectionRules.modelHash`：长度前缀稳定串（planId/planHash、worldRevision(site)、dimension(site)、canonical cells 全部期望/状态/码/详情、required/available/missing 有序键、blocked、stale/materialKnown、排序 issues）+ SHA-256 lowercase hex；不含 observerPos、stock observedAtTick、墙钟/随机/输入遍历序；同输入同哈希，乱序 steps/cells 同结果。`ProjectionDeriver` 无状态；材料分配无剩余池泄漏；所有返回集合不可变。

## 验证（最终基线 `rewrite-v2@29818e8b`）

- 环境：`%TEMP%\gtnhrts-p087-ascii` ASCII 镜像；JDK25.0.1；GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-clean`（从既有缓存复制离线使用）。
- 编译：`.\gradlew.bat compileRtsArchCoreJava --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 47s**。
- 定向：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.projection.*" --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 48s**；**12/12 PASSED**（ProjectionState3、ProjectionMaterial3、ProjectionStaleRange3、ProjectionDeterminism3）。
- 合并 `29818e8b` 后整树：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m9s**；纯测试 **889/889 PASSED**（212 纯套件 bad0，集成基线877+P08712）；`r2Test` **563/563 PASSED**（128 类）；总 **1452/1452 PASSED**。
- 生产14/测试4类12；无新增 lang/资源/错误码；生产红线扫描无 MC/GT/NBT/文件/网络/线程/随机/墙钟/静态可变（仅 static final 常量/比较器/方法）。

## 边界表 §7 1–9 证据

1. 动作状态矩阵：`ProjectionStateTest.placeReplaceConfigureAlreadyRemoveKeepAndVerify...` 覆盖 PLACE air→PLACEABLE、同块→ALREADY_MATCHED、异块不可替换→BLOCKED TARGET_OCCUPIED032、可替换→PLACEABLE、CONFIG/PLACE 配置异→CONFIG_MISMATCH、配置同→ALREADY_MATCHED、不可读→BLOCKED CONFIG_UNREADABLE032/null config、CONFIGURE 身份不符→019、REMOVE air/匹配/不符、ALREADY_MATCHED 不符019、machineId 同/异、VERIFY step 符/不符032；`ProjectionStaleRangeTest` 的范围/stale 优先覆盖 KEEP/VERIFY 等边界。
2. 同型不同 GT 机（machineId 异）与 expectedConfig 缺键：StateTest machineId 不同→CONFIG_MISMATCH；同 machineId+空 config 键→ALREADY_MATCHED；缺配置键/不可读→CONFIG_MISMATCH/BLOCKED；材料测试多 item 键。
3. 多 step/多物品/部分格匹配/步骤内部分完成：`ProjectionMaterialTest.wholeStep...` 三 step（两 pending+一 matched-only）、整步 STONE2+IRON1 计入 required、匹配-only step GOLD99 不计、后续 step2 不足只降级 step2 待料格、summary/required/available/missing公式；`runningPoolConsumes...` 池扣减/失败不扣/后续成功。
4. stock known=false：`unknownStockIgnoresNumbers...` available空、required整步、missing=required、全部待料格 MISSING_MATERIAL STOCK_UNKNOWN code033 detail stock-unknown、materialKnown=false、summary守恒/无待料仍 false；不编造确定缺料生产结论。
5. 保护 DENY/UNKNOWN/异常/变更：`protectionOccupancy...` 逐格实时检查、DENY017/UNKNOWN018/throw/null018、recheck翻转 ALLOW→DENY 无缓存；KEEP不读保护；PLACE/VERIFY action 名称断言。
6. 显式占用他单/self、重复 target、不可替换：`protectionOccupancy...` 他单 OCCUPIED032、self 不阻塞、throw fail-closed、邻接不推断（none 时正常）；`duplicateTargets...` 重复目标合并一个 CONFLICT005 blocked/total/issue；StateTest 不可替换 TARGET_OCCUPIED032。
7. 距离边界/负0/跨维/未加载：`ProjectionStaleRangeTest.chebyshev...` cases（1,1,1）等、range0/1/2/-1/-100、OUT_OF_RANGE不读world且无blocked/issue；`prioritySeparates...` range>KEEP/chunk、stale>range、duplicate>stale；未加载016不当空气（StateTest/StaleRange）。
8. 修订/site/hash变化、planHash空、计划后世界变：`ProjectionStaleRangeTest.revision...` planRevision6/世界rev8/planId空/planHash空/非连续step→stale035、跨维/世界维度异常→015、dimension/revision读异常、原BuildPlan不变/无世界读；`ProjectionDeterminismTest` world revision变/stock/world改后新 derive（不回滚计划、不缓存）。
9. KEEP不读不计料、REMOVE空气/匹配/无料、VERIFY不符032、乱序同结果：StateTest KEEP blockReads=0/required空，REMOVE匹配/无料，VERIFY；Determinism `shuffledStep...` reverse steps/cells 与正序 model/hash/state/材料/blocked/issues 全等；hash sensitivity/immutability tests。

## Caveats / CONTRACT-GAP / 偏差

1. **纯模型，无真实适配/实机**：14 生产均为纯 JDK；`ProjectionWorld`/`ProjectionOccupancy`/`ProtectionPolicy`/`ProjectionStock` 必须由 P029/P086/P093/真实适配层注入；无 MC/GT/世界/库存/方块实体/配置读取实现、无真实归档/机器/渲染/执行；不预留/不扣料/不写世界/不改 BuildPlan；无独立 reviewer，无实机/未打包。
2. **测试包位置**：C06 §7 可能按域列 `archcore.build` 下 `ProjectionStateTest`，本包按 §3 精确写集落 `src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/projection/*`（4类）；不重复落盘，待总控确认。
3. **`ProjectionWorld` 在 `BuildWorldView` 外补 `dimension()/worldRevision()/configObservable()/configAt()`**（P006 BuildWorldView 无 BE 配置读取），为纯端口；需 P029/P093 适配真实配置/世界；`BlockIdentity.machineId` null 与 expected machineId 不等（严格）；`expectedConfig` 对 `CONFIGURE` 不可读按规范 032，`PLACE/REPLACE` 不可读额外采用 fail-closed 032（契约正文仅显式 CONFIGURE 不可读，保守处理已披露）；`ALREADY_MATCHED`/`VERIFY` 配置不可读实用其 blocked 码019/032。配置读取异常/空 map没默认值，缺键即不符。
4. **P006 CellAction 无 `VERIFY`**：本包用 `BuildStepKind.VERIFY` 表示 VERIFY 语义（`ProjectionCell.action` 保留原 P006 CellAction 值），保护 action 字符串对 VERIFY step 传 `"VERIFY"`、其它传 `CellAction.name()`；若下游以 CellAction/stepKind 判定需按此对齐。
5. **`OUT_OF_RANGE` 无现有 C06 `RTS-BLD-*` 专用码**：本包不借 MM029、不新增码；OUT_OF_RANGE cell `code=""`、无 ProjectionIssue，仅 status/reason/summary.outOfRange 表达；其余映射复用 005/015/016/017/018/019/032/033/035。如需给范围失败稳定错误码需总控/契约补码并与 P088/P103 对齐。
6. **Issue 粒度/severity**：跨维/过期每派生一个全局 issue（target空）；重复目标每目标005；材料/库存/配置/使能/保护/占用等 per-cell issue（unknown stock 每待料格033 `stock-unknown`，不合并单一全局）；severity自定义映射见上；P103 消费若要求别的粒度/severity映射需裁定；PROJECTION_OUT_OF_RANGE无issue。
7. **材料 maps/池**：`available` 为完整 confirmed stock（含未 required 键，known=false 空）；`missing` 只含 required 键的 `max(0,required-available)`（含0值），不含 available-only 键；`required`/`missing` 按 ItemKey.canonical 排序；池按 step index 升序原子扣减、失败不扣、后续继续；stock known=false 全部 pending 格 degrade（即使零成本）；materialKnown=false 在无 pending 时仍保留，不伪造缺料 issue；材料分配无剩余池暴露/无预留/不修改 stock。
8. **重复目标规范为唯一 target cell**：`ProjectionModel.cells` 以 target 为键，重复 target 按 canonical raw 排序选首格但统一标 `BLOCKED(CONFLICT,005)`；summary.total/issue/blocked 以唯一目标计（不是原始重复数）；规范排序固定 target x,y,z 等全键，输入步骤/格乱序同结果；TARGET_ORDER 为字典序 x,y,z，不是计划文本遍历顺序（边界9要求乱序同结果）。
9. **model 修订/维度字段与错误边界**：`ProjectionModel.worldRevision=site.worldRevision`、`dimension=site.dimension`（当前站点观察上下文；不写 plan 原值）；stale 时仍保留该值；世界 dimension/revision 读取抛异常分别归跨维/过期 fail-closed；plan worldRevision 字段未作为 model 字段暴露，保留在 plan 输入。KEEP/空计划 out-of-range 等不触发世界 chunk/protection/occupancy 读取（按优先级）。
10. **`ownOwnerId`/occupancy 接缝**：调用方需按 P089/P090 约定传 orderId 或 planId（空=无自身占用）；显式 Occupancy ownerId!=ownOwnerId 即 block032（不比较 Occupancy.revision/worldRevision，不检查 kind，不读邻接）；`occupancy.at` null/异常 fail-closed OCCUPIED032；不实现 P086 占用存储/预留/claim；需与 P086/P090 对齐。
11. **验证限制**：纯 fake `ProjectionWorld`/policies/stock；无真实库存/能量/可用性/网络/机器；未接 P088（渲染）/P089（生产/任务）/P090（派发）/P103/P147；未实机/未打包。

## 给后继
- **P088**：只按 `ProjectionModel.cells` 的 `ProjectionStatus/ProjectionReason` 上色/裁剪；缓存失效键用 `modelHash`+`worldRevision`（P087 不含观察者坐标/库存 tick，仅状态/计划/材料变化改变哈希）；隐藏投影不暂停执行。
- **P089**：仅当 `materialKnown=true && missing` 有正值（按 required 键 max>0）才开生产；`required/available/missing` 原口径消费；stale/blocked/UNKNOWN 不执行；不重新计算材料/偏移/阵列。
- **P090/P093/P103**：派发前重新 derive（不缓存旧成功），以世界回读/成型验收；消费 ProjectionIssue（stale/dim全局、duplicate目标、per-cell 033/017/018/032等）；P093 真实世界/库存配置适配需提供 `ProjectionWorld`/`ProjectionStock`，P147 实机核对。
