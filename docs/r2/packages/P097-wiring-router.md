# P097 · 布线寻路、复用、交叉、拐点与成本

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P097 · 布线寻路、复用、交叉、拐点与成本 |
| 模块 / 源集 | `architect` 域（纯算法）；`rtsArchCore`（`archcore.wire.router`；零 MC/Forge/GT/Gson/旧代码）；测试 `rtsPureTest` |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-H |
| 前置包 | P006（`api.wire` 类型/常量）、P029（快照/`BuildWorldView` 语义）、P096（族规则/类型/图模型/端点模型） |
| 后继包 | P098（放置/回读/负载）、P112（布线预览/手动经过）、P103（诊断）、P142（基准） |
| 写集 | 见 §3（`archcore/wire/router` 与 `rtsPureTest/.../archcore/wire`） |
| 完成后仓库状态 | 2 端点与多端点（分叉）受限正交 A*、复用旧线、避让/分离、拐点/手动经过、成本/预算/取消可纯测；只读；不放置/不扣料/不判负载 |
| 引用不重定义 | API `api.wire.{WiringSpec,WireEndpoint,WireConstraints,WireRoute,WireResult,WiringRouter,LoadState}`、`api.build.{BuildWorldView,BlockIdentity}`、`api.blueprint.{GridPos,Face}`、`api.resource.ItemKey`、`api.core.CancelToken`；P096 类型；不定义第二套约束/路由/图/成本类型 |

## 1. 四层边界
- **做什么**：在 `archcore.wire.router` 实现 `api.wire.WiringRouter`（唯一实现）与 `WireRoutingPlanner`：经 P096 校验端点/族/站点 → 受限正交 A*（6 邻接、轴对齐、拐弯惩罚、复用优惠、接头/分叉、`avoid`、`minSeparation`、未加载/未知/机器/正面/维护/保护折叠不可入）→ 2 端点或 n 端点树（按端点顺序增量连接、分支=接头格）、`reuseExisting` 安全复用与连接继承、`via` 手动经过点（包内扩展；API 无 via 字段）、整数成本/确定性平局、`WIRE_MAX_NODES/LENGTH/BENDS`、`CancelToken`、`WireRoute`（`path`/`connections`/`requiredBlocks`/`loadStates=UNVERIFIED`/`materialCost`）与 `WireResult`（route 或失败码二选一）。
- **不做什么**：不定义族/连接位/拐角/交叉/复用规则（P096）；不读世界、不实现 `BuildWorldView`/`WireObservedView`（P098 适配 P029）；不放置/拆除/回执/读回验收（P098）；不裁决保护（P098 将保护结果折入 `avoid`/`AVOID`，本包不另判）；不判负载/频道/电压（P098；本包只标 `UNVERIFIED`）；不选型/造 `cableId`（`WiringSpec` 指定）；不做 UI 渲染/手动选点/布局（P112/P095）；不改 API/不新增错误码。
- **以什么形式**：`WireRouter implements WiringRouter` + `WireRoutingPlanner`（`route(spec, via, view, cancel)`）+ 搜索/成本/预算/结果装配纯类；不可变入参/输出；无 IO/线程/全局可变；失败返回 `WireResult`（route 空、`failureCode` 非空）；取消抛 `CancellationException`，不返回半路由。
- **做到什么程度**：`compileRtsArchCoreJava` 与 4 个纯测试通过；2 端点/多端点、复用、避让、拐点、成本、`minSeparation`、预算/取消、确定性可由测试断言；只承诺“满足规则的一条路径”，不承诺最便宜；不声称放置/实机。

## 2. 上下文与接缝
- 只读：C06 §3、§4.7–§4.8、§4.10、§5、§6 #16–#18、§7；P006 §4；P096（全部规则/类型/图）；P029（`BuildWorldView` 语义）；P098（回读/保护折叠/负载）；`04 K10`；不读旧代码/研究。
- **P096**：一律经 `WireFamilyRules`/`WireTypeCatalog`/`WireEndpointValidator`/`WireSiteRules`/`WireReuseRule`/`WireJunctionRule`/`WireConnections`/`WireGraphBuilder`；端点模型（`pos`=端点格、`side`=连向端口面、端口格=`pos+δ(side)` 不入路径）、6 位序、拐角/接头/所需件、`connectionCounts` 以 P096 为准；不得复制规则或另造图模型。
- **P029/P098**：`WiringRouter.route(spec, view, cancel)` 的 `view` 由 P098 传入；`view instanceof WireObservedView` 时用完整连接位/站点分类，否则经本包 `WireRouterView.of(BuildWorldView)` 退化（`cableIdAt`/`connectionsAt` 计数/加载/可替换；无机器正面/保护，P098 应传完整视图）；未加载/未知 fail-closed；保护/维护/正面由 P098 折入 `avoid`/`AVOID`，P097 不调用 `ProtectionPolicy`。
- **P098**：消费 `WireRouter`/`WireRoutingPlanner`（含可选 via）；`WireRoute.requiredBlocks/materialCost/connections` 是放置/扣料依据；`loadStates` 全 `UNVERIFIED`，P098 只能按显式证据升级并报 `026`；失败时 `WireRoute` 不产出，P098 不部分放置/不扣料；`WireRouter` 由 P098 的装配注册为 `WiringRouter` 服务。
- **P112/P103/P142**：P112 用 `WiringRouter`/`WireRoutingPlanner` 预览与手动 via，只读 `WireResult`/`WireRoute`；P103 用 `failureCode/failureAt/detail`；P142 用固定输入/成本基准；均不复制 A*/成本；本包不写 UI/渲染/任务。

## 3. 精确写集
```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/wire/router/{package-info,WireCostModel,WireRouterBudget,WireRouterView,WireSearchState,WireSearchQueue,WireHeuristic,WireTieBreak,WireConstraintGuard,WireWaypoints,WireLeg,WireReusePlanner,WireBranchPlanner,WireRouteAssembler,WireFailure,WireRoutingPlanner,WireRouter}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/wire/{WiringRouterTest,WireReuseTest,WireCostTest,WireBranchViaTest}.java
```
- 17 个生产文件 + 4 个测试文件；不建资源/语言片段；禁止修改：`src/rtsApi/**`、`src/rtsArchCore` 其它包、`build.gradle.kts`、P029/P096/P098 文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约、类型与错误码
- 引用不重定义：`WiringSpec`/`WireEndpoint`/`WireConstraints`/`WireRoute`/`WireResult`/`WiringRouter`/`LoadState`/`BuildWorldView`/`BlockIdentity`/`GridPos`/`Face`/`ItemKey`/`CancelToken`；族/连接位/拐角/交叉/复用/图/所需件取 P096；`WireConstraints.WIRE_MAX_NODES=4096`/`WIRE_MAX_LENGTH=1024`/`WIRE_MAX_BENDS=256` 只读。
- 本包类型：`WireCostModel(int stepNew,int stepReuse,int bend,int junction,int crossJunction,int heuristicStep)`（`standard()`=10/4/15/20/25/4）；`WireRouterBudget(int maxNodes,int maxLength,int maxBends)`（`standard()`=4096/1024/256，`effective(constraints)` 取 `min` 但超常量即拒绝不静默放宽）；`WireRouterView`（`loaded`、`site`、`cableIdAt`、`connectionsAt`、`Optional<WireObservedCell> wire`、`revision`、`full`；`of(BuildWorldView)`/`of(WireObservedView)`）；`WireSearchState(pos,incoming,bends,cost,steps)`；`WireSearchQueue`（确定性堆）；`WireHeuristic`；`WireTieBreak`；`WireConstraintGuard`；`WireWaypoints(List<GridPos> via)`；`WireLeg(from,to,path,bends,cost)`；`WireReusePlanner`；`WireBranchPlanner`；`WireRouteAssembler`；`WireFailure(code,at,detail)`；`WireRoutingPlanner`（`route(spec,via,view,cancel)`、`route(spec,view,cancel)`）；`WireRouter`（唯一 `WiringRouter` 实现，委托 planner，`via` 为空）。
- 错误码：仅 C06 `022`（无路/超节点/超长/超弯/被占/未加载/未知/避让/分离不足/预算耗尽/视图变化）、`023`（不支持族/型号/拓扑：多端点但族不支持接头）、`024`（端点/路径/via 非法）、`025`（无合法路且最早阻塞来自异线共格）；`026` 不产（P098）；不新增 `RTS-BLD-*`；取消抛 `CancellationException`；`detail` 用稳定 token（`no-route`、`unloaded`、`avoided`、`occupied`、`cross-not-connected`、`junction-required`、`junction-unsupported`、`max-length`、`max-bends`、`max-nodes`、`min-separation`、`world-changed`、`via-invalid`）；`failureAt` 规则见 §6。

## 5. 实现规格
1. **入口校验**：`WireEndpointValidator.check(spec,catalog)` + `WireConstraintGuard.check(spec)` + `WireWaypoints`；失败直接 `WireResult(empty, code, at, detail)`，零搜索、零部分路由；`constraints` 超 `WIRE_MAX_*`、`maxLength<1`、`maxBends<0`、`minSeparation<0`→`022`（不夹取）；`via` 仅 2 端点、互异、不等于端点、不入 `avoid`，否则 `024`。
2. **视图/障碍**：`WireRouterView` 逐格查 `site`/`loaded`/`cableIdAt`/`connectionsAt`/`wire`；`MACHINE`/`AVOID`/`UNLOADED`/`UNKNOWN`、`avoid` 集合、非本型号且不可接头的 `OTHER_WIRE` 均硬阻塞；`SAME_WIRE` 仅当 `reuseExisting` 且 P096 `WireReuseRule` 放行时复用，否则占用；异型共格仅当 `junctionAllowed && 族 supportsJunction` 且 P096 显式接头，否则阻塞并记 `025` 归因；`minSeparation>0` 时非端点/非复用/非 via 候选格与已观察异型号/异网格的 Manhattan 距离须 `≥minSeparation`，否则阻塞。
3. **A*（2 端点）**：状态 `(pos,incomingFace,bends)`；起点=端点 0、目标=端点 1；首步不得等于起点 `side`；邻接 6 向，步成本 `stepNew`/`stepReuse`；拐弯（`incoming` 非空且非对向）加 `bend`；接头/交叉按 P096 规则加 `junction`/`crossJunction`；`g` 为步+弯+接头+交叉之和；`h=Manhattan(pos,target)*heuristicStep`；`f=g+h`；扩展顺序 `DOWN,UP,NORTH,SOUTH,WEST,EAST`，堆比较 `(f,bends,steps,pos,incoming)`；收紧 `bends≤maxBends`、`steps≤maxLength`、展开数 `≤maxNodes`。
4. **端点/连接位/装配**：端点格 mask 含 `side` bit 与路径入边；首尾端点、端口位、拐角/接头/所需件按 P096 `WireGraphBuilder`；`requiredBlocks` 含每路径格所需件 blockId（含复用格既有件）；`connections` 为每格 popcount(mask)（复用格含继承既有 bit）；`materialCost` 只计新增件（`reused` 格不计、每格一件、按 `ItemKey` 规范键排序求和，不双扣）；`loadStates` 每路径格 `UNVERIFIED`，永不产 `VERIFIED`；装配后自检 `WireGraphValidator`（预期图内部一致）。
5. **复用**：`reuseExisting=true` 且同族同 `cableId` 才进入 `WireReuseRule`；完整视图继承 `existingMask|pathBits`；退化视图无方向时用 `max(existingCount,pathDegree)` 作下界并在 `WireFailure`/证据标 `limited-reuse`（P098 回读核对）；激光拐角仅当既有格为 cornerPiece；`reuseExisting=false` 同格占用→`022`；异型→`025`；复用格材料不计；不继承异型/异网连接。
6. **多端点/分叉**：`n>2` 时要求 `junctionAllowed && 族 supportsJunction`，否则族不支持→`023`、仅开关关→`022`；按端点列表顺序从 endpoint0 起维护树集合；每个后续端点从自身 A* 到任意树格（其余端点亦作目标）；附着格生成显式接头，度 `>2` 必须接头件；无可达树格→`022`；`via` 与 `n>2` 组合→`024`；树路径拼接后重算弯数/连接位/网络分量并在装配时校验全端点同网。
7. **成本/平局/确定性**：成本全整数；`standard()`：新格 10、复用 4、弯 15、接头 20、交叉 25、启发 4/格（可采纳：最小单步=4、其余非负）；相同输入（spec/view/revision/via）必得同一路径与同一代价；无随机、无墙钟、无并行；路径按 `WireRoute.path` 顺序；不得以浮点/哈希顺序影响结果。
8. **预算/取消/视图变化**：展开计数达 `maxNodes` 或路径越 `maxLength`/`maxBends`→`022`（`max-nodes`/`max-length`/`max-bends`）；每 64 次展开与装配前查 `cancel.isCancelled()`，取消抛 `CancellationException` 且不产出路由/不扣料；搜索开始/结束比对 `view.revision()`，变化→`022`（`world-changed`），P098 可重路由或报 `019`；不读世界、不缓存。
9. **线程/幂等/失败原子性**：纯 `@AnyThread` 只读不可变入参；无 IO/线程/静态可变；同输入同输出；失败不返回部分 `WireRoute`、不写世界/不扣料；`WireResult` 二选一：route 存在→`failureCode/failureAt/detail` 均 null；route 为空→`failureCode` 非空、`failureAt` 可空、`detail` 稳定 token。

## 6. 算法预置
- **代价/启发**：`g` 按步累加；`f=g+Manhattan*4`；`stepReuse=4` 为最小步成本，故启发可采纳；弯、接头、交叉均为非负惩罚；`via` 不额外计费但强制经过；`minSeparation` 为硬约束不是软惩罚（避免“最便宜但贴线”）。
- **端点/路径布局**：`path[0]`/`path[last]` 为两端点；端口格=`pos+δ(side)` 不入 path/材料；首步/末步不得沿 `side` 方向；多端点时每个端点格仍是端点（含 `side` bit）；分叉附着格由 `WireBranchPlanner` 标接头并计 `junction`。
- **复用继承**：完整视图 `mask=existing|path`；退化视图 `count=max(existingCount,pathDegree)`；复用格 `existing=true`、不计材料；继承连接不得导致 `>maxConnections`（P096 规则拒则不可复用）；激光拐角复用要求既有 mirror；安全续接不满足→按占用/交叉处理。
- **失败归因**：搜索中记录按 `(x,y,z)` 最小阻塞格及原因；无路时：拓扑不支持（多端点/接头）→`023`；存在异线共格阻塞→`025`（`failureAt`=最小该格）；否则 `022`（`failureAt`=最小阻塞格；纯预算耗尽时取目标端点；`detail` 对应 `unloaded`/`avoided`/`occupied`/`max-*`/`min-separation`）；`024` 只在入口/via 校验；视图变化→`022` `world-changed`。
- **预算**：`maxNodes` 计弹出的搜索状态数（含不同 `incoming`/`bends` 状态）；`maxLength` 计路径格数；`maxBends` 计拐角数；`WireConstraintGuard` 先拒超常量配置；任何超限不截断、不返回半成品。

## 7. 边界表（9 行）
| # | 边界输入 | 必须结果 | 对应测试 |
|---|---|---|---|
| 1 | 2 端点直线/拐角/绕障碍 | 6 邻接、轴对齐、首尾=端点、端口位正确；避让格不入路径；`connections`/所需件正确 | `WiringRouterTest` |
| 2 | 无路：被占/未加载/机器/未知/保护折叠/全阻塞 | `022`；route 为空；不部分路由/不扣料；未加载不当空气；`failureAt` 符合 §6 | `WiringRouterTest` |
| 3 | 超 `maxLength`/`maxBends`/`maxNodes`、约束值超常量 | `022`（`max-*`）；不截断、不静默放宽；同输入同结果 | `WiringRouterTest` |
| 4 | 复用开/关、同型/异型、继承连接、材料、退化视图 | 关复用同格→`022`；异型→`025`；复用继承 bit、不计材料；退化视图走 `limited-reuse` 下界 | `WireReuseTest` |
| 5 | 异线共格、`junctionAllowed`、族不支持接头 | 无合法路且归因为共格→`025`；族不支持→`023`；仅开关关→`022`；不把交叉当互连 | `WireReuseTest`、`WiringRouterTest` |
| 6 | 多端点（3+）/分叉、缺接头、`via`+多端点 | 需接头且支持才成树，附着格为接头；缺开关 `022`/族不支持 `023`；`via`+多端点→`024`；全端点同网 | `WireBranchViaTest` |
| 7 | 手动 `via` 顺序/不可达/重复/端点/avoid；默认 API 路由 | `via` 按序在路径中；非法→`024`；不可达→`022`；`WiringRouter.route` 无 via 即空 | `WireBranchViaTest` |
| 8 | 成本/平局：绕行 vs 拐弯、复用段、相同代价候选 | 整数成本确定；拐弯惩罚生效；同输入同路径/同代价；不承诺全局最便宜；无随机/墙钟 | `WireCostTest` |
| 9 | 取消、视图 revision 变化、`loadStates` | 取消抛 `CancellationException` 且无路由；revision 变化→`022` `world-changed`；全部 `UNVERIFIED`、绝不 `VERIFIED`；不写世界 | `WiringRouterTest` |

## 8. 施工步骤
1. 读 §2；核对 P006 `WireConstraints` 常量、P096 类型/端点模型/`WireGraphBuilder` 实际签名、`BuildWorldView` 字段；缺入口→`BLOCKED`，不改 API/P096。
2. 写 `WireRouterView`/`WireCostModel`/`WireRouterBudget`/`WireConstraintGuard`/`WireWaypoints`/`WireLeg`/`WireSearchState`/`WireHeuristic`/`WireSearchQueue`/`WireTieBreak`；固定位序/代价/比较器。
3. 写 `WireReusePlanner`/`WireBranchPlanner`/`WireFailure`/`WireRouteAssembler`/`WireRoutingPlanner`/`WireRouter`；A* 先单腿，再多端点树/via/复用/预算/取消；装配只用 P096 图规则。
4. 写 4 个纯测试覆盖 §7（fake `WireObservedView`/`BuildWorldView`，固定输入，不 sleep/随机/墙钟）；跑 §9；自检零 MC/Gson/旧代码；提交 PR。

## 9. 验证命令
> 在项目根执行；若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。
```powershell
.\gradlew.bat compileRtsArchCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.wire.*" --console=plain
.\gradlew.bat r2Check --console=plain
Select-String -Path (Get-ChildItem src\rtsArchCore\java\com\gtnhrts\rts\archcore\wire\router -Filter *.java) -Pattern "net\.minecraft|net\.minecraftforge|cpw\.mods|org\.lwjgl|com\.gtnhrts\.(?!rts)|JsonParser\.parse(String|Reader)"
```
期望：编译/`rtsPureTest`/`r2Check` 通过、4 个测试类 0 failed；第 4 条无匹配；`r2Test` 不被本包改动；**实机：未做**（纯搜索，无运行面；真实世界连接位/阻挡/复用由 P098 在 GTNH 实例按 `04 K10` 验证）。

## 10. GitHub 交付
- 分支 `pkg/P097-wiring-router`（从含 P006/P029/P096 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-wire): add constrained orthogonal A* wiring router with reuse, branches and via`；PR 标题 `[P097] 布线寻路、复用、交叉、拐点与成本`；标签 `r2` `wave-4` `priority-p1` `module-archcore` `wire`；里程碑 `R2 W4`；正文按 `04 §5.2`：17+4 文件、A*/成本/复用/分叉/via/预算/取消、端点模型与 P096 接缝、`WireResult` 二选一与失败归因、C06 #16–#18 对应、命令输出、未实机+步骤、偏离/未解决；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写放置/拆除/读世界/回执/负载/UI/任务/网络/团队；不新增 `RTS-BLD-*` 或路由/成本/约束类型；不猜 `cableId`/端口/连接位；不把交叉当互连、不默认合并网络、不伪造既有连接；不承诺最便宜；不静默放宽限额、不返回半路由、不部分扣料；不把未加载当空气；不把 `UNVERIFIED` 写成 `VERIFIED`；不写占位选择/备选方案/排期。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；命令/通过数；实机未做+步骤；偏离/未解决（`BuildWorldView` 无连接位方向→退化复用仅下界；protect/机器正面需 P098 折入；P096 未落盘→`BLOCKED`/依赖 PR；`cancel` 约定为 `CancellationException` 需 P098 一致）；给后继：P098 用 `WireRouter`/`WireRoutingPlanner`，`WireRoute` 即放置/扣料依据，失败不执行；P112 用 planner 预览/via；P142 用固定种子输入。
