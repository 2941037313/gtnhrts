# P081 · 蓝图差异、材料表、放置计划与占用 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `04a8959f`**（最终clean分支 `pkg/P081-blueprint-diff @ f39d5349`，基59deb4d；提交15c700dc feat/ cbe1d7cc test/ f39d5349 docs；2026-12-25 14:10 总控复核，与P097/P057同批合并后整树 `compileRtsArchCoreJava compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 2m3s，**1394 PASSED/0 FAILED** = 纯877（合并前829+P08113=842+P09712=854+P05723=877；208纯套件bad0）+r2Test517既有；P081本包纯3类13：BlueprintDiff6/DiffBudget3/MaterialPlan4全绿；P016 ArchUnit/语言/源规则全绿。diff24路径=archcore.blueprint.diff18生产+en/zh architect.diff.lang各8键+3纯测试13+交接，仅本包无API/P079/P080/build/旧源。实现：BlueprintDiffer先P080 Transformer/ArrayExpander，只按ArrayLayout.uniquePlacements逐格目标/材料（不按copies乘），逐格PLACE/REPLACE/REMOVE/KEEP/CONFIG/BLOCKED/UNKNOWN/MATCH，材料bill/removals/unknown/blocked/issues/budget/placement priority依赖Kahn/projection只读，budget超限complete=false plan invalid无steps。Caveats接受：纯BlueprintCell只有block/meta/props/config/beFields无item/fluid/tool/仓室/线圈映射，本包按blockId+meta生成ItemKey、fluids/tools恒空(CONTRACT-GAP)；无库存/可售证据输入required保守报missing供P087注入；CONFIG默认不耗材料仅policy.configureConsumesBlockItem=true计目标block一份；真实流体工具供给交P089/P064；budget仅500格样例无大规模OOM/性能基准、纯模型未实机/未打包/无独立reviewer仅总控复核)
- 分支/worktree：`pkg/P081-blueprint-diff` @ `.agents/worktrees/P081-blueprint-diff`；基线 `rewrite-v2@59deb4d`（含P079/P080合入）
- 执行者：杏仁（dsh-l2nba）；更新：2026-12-25 13:15
- 提交：`15c700d feat(r2-blueprint): add blueprint diff, materials, placement plan and projection`（18生产含package-info + en/zh `architect.diff.lang` 各8键）+ `cbe1d7c test(r2-blueprint): cover diff states, materials, ordering, canonical arrays and budget`（3测试类）+ 本交接docs提交。
- 写集：仅 `src/rtsArchCore/java/com/gtnhrts/rts/archcore/blueprint/diff/**` 18文件、`src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/blueprint/diff/**` 3文件、`rtslang/{en_US,zh_CN}/architect.diff.lang` 各8键、本交接。未改API/构建/CI/P079/P080/旧源/其它docs；零MC/Forge/Gson/旧代码/IO/时钟/线程。

## 关键模型与接口（`com.gtnhrts.rts.archcore.blueprint.diff`）

- `CellKey(int dimension,GridPos pos)` 自然序dim/x/y/z；`SiteStatus PRESENT/AIR/UNLOADED/UNREADABLE/UNKNOWN_BLOCK/CROSS_DIMENSION/OUT_OF_BOUNDS`；`SiteCell(status,blockId,meta,props,config,air,replaceable,inventoryDevice)`不可变，静态 `emptyAir/present/replaceable/of`。`WorldSiteView {dimension(); revision(); Optional<SiteCell> read(worldPos);}`；`OccupancyView {List<Occupancy> at(worldPos); static none()}`（复用P006 `api.build.Occupancy`）；保护直接用P006 `api.build.ProtectionPolicy.check(pos,action,revision)`/`ProtectionVerdict`，不另造裁决。
- `DiffPolicy(allowReplaceOtherBlocks,allowReplaceInventoryDevices,allowReconfigure,treatReplaceableAsAir,configureConsumesBlockItem,maxCells,chunkSize)`：`standard()`=(false,false,true,true,false,262144,4096)保守；`permissive()`允许替换其它方块（库存设备仍默认false）；`withMaxCells`。所有非法policy参数fail IAE。
- `DiffStatus MATCH/KEEP/PLACE/REPLACE/REMOVE/CONFIG/BLOCK/UNKNOWN`；`DiffReason`结构化（ALREADY_SAME_STATE/TARGET_AIR/SITE_AIR/REPLACEABLE_AS_AIR/DIFFERENT_BLOCK/META_MISMATCH/PROPS_MISMATCH/CONFIG_MISMATCH/REPLACE_NOT_ALLOWED/CONFIG_NOT_ALLOWED/UNLOADED/UNREADABLE/UNKNOWN_BLOCK/NO_SITE_DATA/CROSS_DIMENSION/WORLD_BOUNDARY/INVENTORY_DEVICE/PROTECTED_DENY/PROTECTION_UNKNOWN/OCCUPIED/BUDGET_EXCEEDED/TARGET_AIR_KEEP）；全enum有双语status8键；reason英文枚举即稳定语义。
- `CellDiff(key,copyIndex,local,sourceLocal,targetBlockId,targetMeta,roles,status,action,reasons,changedFields,siteBlockId,siteMeta,needsMaterial,inRemovals)`不可变；`action`用现有 `api.build.CellAction`（MATCH→ALREADY_MATCHED,KEEP→KEEP,PLACE/REPLACE/REMOVE/CONFIG→同名/ CONFIGURE；BLOCK/UNKNOWN→null）。`DiffSummary(total,counts,materialCells,removalCells)`；`DiffBudget(limit,visited,chunks,exceeded)`。
- `MaterialBill(items:Map<ItemKey,Integer>,fluids:Map<FluidKey,Integer>,tools:Map<ItemKey,Integer>,total)`不可变按 canonical 排序、正值、total=items总数；`empty()`。`PlanStep(order,key,copyIndex,local,action,blockId,meta,roles,phase,dependencies)`；`PlacementPlan(steps,anchorCell,array,layout,valid,complete,issues)`——invalid不得有steps（构造强制）。
- `BuildProjection(planId,cells:Map<CellKey,ProjectionStatus>,required,missing:Map<ItemKey,Integer>,blocked,stale)`只读；`toApiProjection()`桥到现有 `api.build.ProjectionState`（available空、missing=required、blocked含BLOCK+UNKNOWN）。**无库存/可售证据输入，P081保守把required报missing；P087可注入实时available。**
- `BlueprintDiff(layout,cells,summary,materials,removals,unknown,blocked,issues,budget,plan,projection,complete)`不可变bundle；`complete=false`=部分结果（budget/异常）不得当完整。
- **`BlueprintDiffer`**：`diff(Blueprint,Transform[,TransformOptions],GridPos anchor,ArraySpec,WorldSiteView,ProtectionPolicy,OccupancyView,DiffPolicy[,CancelToken])` 以及 `diff(ArrayLayout,……[,CancelToken])`。先P080 `BlueprintTransformer→ArrayExpander`，只以 `ArrayLayout.uniquePlacements` 为逐格目标/材料依据（每目标world一格；不按copies乘）；无效P080结果直接failed no steps。结果cells按CellKey排序，removals/unknown/blocked键稳定。

## 逐格语义 / 材料 / 计划

1. site同block/meta/props/config全等→`MATCH`/ALREADY_MATCHED，无材料无步骤；targetAir且site空/可替换→`KEEP`（不进入步骤）。
2. site空(`AIR`/air=true)或可替换且policy允许→PLACE需1份目标方块ItemKey；可替换但policy.false按普通不同方块处理；非同方块仅policy.allowReplaceOtherBlocks→REPLACE需目标材料并进removals（旧block不抵料），否则BLOCK reasons DIFFERENT_BLOCK+REPLACE_NOT_ALLOWED。
3. 同block同meta但props/config不同→changedFields稳定子集(blockId/meta/props/config)；默认policy.allowReconfigure→CONFIG/CONFIGURE，记录META/PROPS/CONFIG_MISMATCH，不产拆除；若allowReconfigure=false→allowReplaceOtherBlocks则REPLACE+removal，否则BLOCK CONFIG_NOT_ALLOWED。CONFIG默认不耗方块；policy.configureConsumesBlockItem=true则同目标ItemKey计1份。目标air而site实块→REMOVE（action REMOVE，仅policy/protection允许；材料0，移除不产可用库存）；site实块但replaceable且policy.treatReplaceableAsAir=false按不同块处理。
4. `UNLOADED/UNREADABLE/UNKNOWN_BLOCK`/read缺失/ null→`UNKNOWN` reasons对应，绝不当air、不产材料/步骤；`CROSS_DIMENSION/OUT_OF_BOUNDS`→BLOCK，原因CROSS_DIMENSION/WORLD_BOUNDARY。未知blockId不改名/不删除。
5. 任何修改动作(PLACE/REPLACE/CONFIG/REMOVE)保护/占用/库存校验：site.inventoryDevice且!allowReplaceInventoryDevices→追加INVENTORY_DEVICE并BLOCK；`OccupancyView.at(world)`非空→追加OCCUPIED并BLOCK；`ProtectionPolicy.check(world, "PLACE"/"REPLACE"/"CONFIGURE"/"REMOVE", revision)` DENY→PROTECTED_DENY、UNKNOWN/null→PROTECTION_UNKNOWN并BLOCK。**多原因同时累积**（不因先命中而漏报）；BLOCK时action=null/material=false/removal=false/changedFields空但保留基础+守卫reasons。不调用保护final裁决以外的写入；不写世界/蓝图。
6. 材料：仅对最终PLACE/REPLACE(及opt-in CONFIG)的 `needsMaterial` CellDiff各1份，按其最终unique placement的blockId+meta生成 `ItemKey(blockId,meta,"")`；meta越界[0,32767]时改 `ItemKey(blockId,0,"rts:meta:<原meta>")`避免非法/错误合并；同key TreeMap合并。MATCH/KEEP无材料；REPLACE拆除产物不计库存；同预期共享/allowOverlap最高copy覆盖后每world只按最终unique代表计一次。fluids/tools映射保留接口但当前蓝图模型无来源数据，恒空。**
7. 计划：仅当 `complete && unknown空 && blocked空` 且action非MATCH/KEEP才产出可执行步骤；否则valid=false steps空（阻止执行部分计划）。步骤priority phase：REMOVE→1；有CONTROLLER→4；OPTIONAL→5；CASING→1；HATCH/COIL→2；其它最低y→0否则3；同phase按y升序再CellKey(dim,x,y,z)。依赖仅为同dim目标世界正下方(y−1)也存在可执行step的CellKey；Kahn拓扑用phase/y/key priority保证支撑先，即使下方phase数值更高也先满足依赖；控制器/功能phase靠后，附件最后。写入dependencies为原始快照（不随后续拓扑变化）。异常环→RTS-BLD-009 no steps。
8. Budget/cancel：先按CellKey排序unique目标；若总数>policy.maxCells只处理前maxCells，`complete=false,budget.exceeded=true,visited=maxCells,chunks=ceil(visited/chunkSize)`, issue RTS-BLD-007 BLOCKER；material为部分且complete=false；plan invalid无steps; projection.stale=true。CancelToken入口/每diff cell/内部P080变换展开均检查，取消抛CancellationException不返回部分。完整运行时visited=全部unique目标。
9. Projection映射：MATCH/KEEP→ALREADY_MATCHED；PLACE/REPLACE且needsMaterial→MISSING_MATERIAL(否则PLACEABLE)；CONFIG→CONFIG_MISMATCH；BLOCK/UNKNOWN/REMOVE→BLOCKED；blocked列表含BLOCK+UNKNOWN；required=missing=材料bill.items；stale=!complete||!plan.valid。planId=`bp-plan-`+SHA256(source contentHash + **P080 canonical transform** + size + anchor + array + site.dim:revision)前16hex，同内容stable，等价T不同descriptor共享canonical身份。

## 偏离 / caveat / 契约接缝

1. P081包说明未给精确 §3文件清单/方法签名/错误码/语言键清单（只给diff/**及高层语义）；本包定义并公开上述API、DiffStatus/DiffReason、双语status8键，未新增RTS-BLD码，预算用既有RTS-BLD-007，模型失败透传P080/P079 issue。若后继期望不同命名，请总控裁决在P081写集内适配，不改API/其它包。
2. **材料来源限制**：纯BlueprintCell只有blockId/meta/props/config/beFields，没有item/fluid/tool/仓室/线圈/附件映射或库存。本实现按blockId+meta生成ItemKey，fluids/tools恒空；机器/仓室等分类不另造猜测，不把已有MATCH计入、不把拆产物当库存。CONFIG默认不耗材料，仅policy.configureConsumesBlockItem=true时计目标block一份。真实流体/工具/部件供给由P089/P064适配/裁决；如认为必须从现有数据推导流体/工具，属包输入缺口（CONTRACT-GAP）。
3. 没有库存视图；BuildProjection保守 required=missing（available空），不声称材料足够；P087接入实时库存后替换。ProjectionState桥只按单WorldSiteView dimension，GridPos键无跨维碰撞（接口本身单dim）。
4. SiteCell.config被定义成“可比较机器配置/方向摘要（可含适配导出的BE摘要）”，P081不解析NBT/显示名/捕获；真实snapshot适配由P086/P093/P091提供并负责把实际方向/config放入props/config。未知/未加载/不可读不得映射AIR，需显式SiteStatus/SiteCell。
5. 保守策略默认不替换其它块/库存设备；需显式policy。计划没有真实世界支撑/结构成型/可达/工具耐久/保护最终裁决；支撑依赖仅“下方目标有step”局部规则，实际结构语义及跨层/世界保护由P086/P091/P098再验。计划包含PLACE/REPLACE/CONFIGURE/REMOVE；REMOVE只对targetAir实块，REPLACE的旧块移除记录inRemovals但不单独拆成两步。无真实施工/拆放/回退承诺。
6. Diff cells只覆盖unique目标world格（来自P080）；不枚举区域外的额外现场残块（没有区域世界枚举接口），因此不会自动清理蓝图外多余方块。P081不写世界/不改蓝图；同预期overlap P080代表最低copy、allowOverlap最高copy；材料/步骤只依unique，不双扣；plan阶段排序为纯规则，不宣称最优/真实拓扑。
7. budget超过时返回部分诊断cells/materials但`complete=false`、plan invalid无steps、projection stale；调用方不得当完整执行或提料。未做大规模OOM实证/率 benchmark，仅500格样例预算/完整两路验证；纯模型未实机未打包，无独立reviewer。
8. Lang `architect.diff.lang` en/zh各8个status键（rts.architect.diff.status.*），UTF-8无BOM同键；P016 Language守卫已绿。未改README/其它docs/语言文件。

## 验证证据

> 当前会话TEMP ASCII镜像 `p081-build-ascii` + 离线完整GRADLE_USER_HOME；JDK25 daemon/JDK17工具链。

| 验证 | 命令 | 结果 |
|---|---|---|
| P081定向（最终源码） | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.blueprint.diff.*" --console=plain` | `BUILD SUCCESSFUL in 42s`；3类 **13 tests/0fail/0err/0skip**：BlueprintDiffTest6、MaterialPlanTest4、DiffBudgetTest3。覆盖§3全部12边界：同状态MATCH不耗/不步骤；同block异props/config CONFIG/替换/阻断+差异字段+opt-in耗料；异block保守BLOCK/许可REPLACE+旧块removals+只计新料；air/可替换PLACE+材料；UNLOADED/UNREADABLE/UNKNOWN_BLOCK/缺失→UNKNOWN不可执行；保护DENY/UNKNOWN、占用、库存设备、跨维/越界多原因BLOCK；identity/rotation/mirror/array逐格与canonical planId；同预期共享unique3 vs placements4只计3/已有MATCH不扣/拆产物不抵；phase顺序0..5+deps base→casing→hatch、pipe→controller、附件最后；500格预算5只处理5、partial/complete双路；确定性+等价描述符同输出；未知/阻止计划无半成品。 |
| 全树门禁（最终提交树） | `gradlew.bat compileRtsArchCoreJava r2Check --console=plain` | **BUILD SUCCESSFUL in 4m 4s**；JUnit XML `rtsPureTest` **191 classes /810 tests /0 failures/0 errors/0 skipped**（基线797+P08113；含P016 ArchUnit/Language/Source全绿），`r2Test` **92 classes /417 tests /0 failures/0 errors/0 skipped**；合计 **1227 PASSED/0 FAILED**。 |
| 静态/越界 | 文件计数/import/git diff --cached --check | 18生产（含package-info）+en/zh lang8键+3测试+交接；只依赖api.blueprint/api.build/api.core.CancelToken/api.resource/P079 model/P080 transform/JDK；零MC/Forge/GT/Gson/旧代码/architect实现/IO/时钟/线程；未改API/P079/P080/构建/CI/其它docs。 |
| 实机 | — | **未实机**（纯diff/plan/projection；无真实世界读取/库存/流体/工具/保护oracle/放置拆除/结构成型）。 |

## 给后继 / 回执

```text
P081 回执
- 结论：DONE_WITH_CAVEAT（自验/整树全绿，待总控复核；未实机）
- 文件：18生产 archcore.blueprint.diff + 2 lang各8键 +3纯测试+本交接
- 测试：P081 3类13/13；整树 rtsPureTest810/0（191类）、r2Test417/0（92类），合计1227/0
- 实机：未做；未写世界/蓝图；无捕获/NBT/格式/施工/保护最终裁决
- 给后继：P086/P091消费BlueprintDiff.cells/reasons/changedFields、removals、plan.valid+steps+dependencies、materials、unknown/blocked、complete/budget；只有plan.valid&&complete才执行；P087消费BuildProjection/required/missing/toApiProjection；P089/P064消费MaterialBill.items（blockId+meta→ItemKey），fluids/tools空及CONFIG材料policy需适配；P080 uniquePlacements唯一目标来源、canonical T用于planId；不改P079/P080。
```

## 下一步

- 待总控复核合入；若需调整API/材料推导请在本包写集内追加修正，未自行合并/push rewrite-v2。
