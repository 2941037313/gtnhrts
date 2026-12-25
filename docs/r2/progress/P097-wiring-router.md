# P097 · 布线寻路、复用、交叉、拐点与成本 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `fcca5da3`**（最终clean分支 `pkg/P097-wiring-router @ 3d90a697`，基b39725e；提交6bcf537d feat/后续test+3d90a697 docs；2026-12-25 14:10 总控复核，与P081/P057同批合并后整树 `compileRtsArchCoreJava compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 2m3s，**1394 PASSED/0 FAILED** = 纯877（合并前829+P08113=842+P09712=854+P05723=877；208纯套件bad0）+r2Test517既有；P097本包纯4类12：WiringRouter4/WireReuse3/WireCost2/WireBranchVia3全绿；P016 ArchUnit/源规则全绿。diff22路径=archcore.wire.router17生产+rtsPureTest4类12+交接，仅本包无API/build/旧码/资源/lang，不依赖P055。实现：constrained orthogonal A*，P096 WireObservedView/WireTypeCatalog/WireFamilyRules/WireReuseRule/WireGraphBuilder/WireResult，复用旧线避让/成本/bends/via legs，仅P096/C06四码RTS-BLD-022/023/024/025失败无部分route，via仅2端点，多端点按列表顺序链式路由且中间可为degree3接头，history禁重复/终点除外，最终由P096 builder验path。**总控裁决接受重大范围限制**：多端点仅支持端点顺序链式，不支持任意星型/分叉树（WireGraphBuilder单path限制；星型/树形失败不作成功）；不调用ProtectionPolicy/不读世界负载，保护/正面/维护由P098折入avoid或站点；loadStates全UNVERIFIED、不部分放置/不扣料；无P098/P103/P112接线、未实机/未压测p95/无独立reviewer仅总控复核)
- 分支/worktree：`pkg/P097-wiring-router` @ `.agents/worktrees/P097-wiring-router`；执行者：糖包（dsh-z122b）
- 基线/HEAD：`rewrite-v2@b39725e05f26b0b11466952ef9705998b507e7e0`（代码 8367c85，61 包 1225/0）；开工 **2026-12-25 12:58:13 +08:00**
- 提交：`6bcf537 feat(r2-wire): add constrained orthogonal A* wiring router with reuse, via and legs`（17 生产 +4 测试）；`docs` 交接为本分支后续提交；最终 tip 见回执
- 写集：`src/rtsArchCore/java/com/gtnhrts/rts/archcore/wire/router/**` **17**；`src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/wire/{WiringRouterTest,WireReuseTest,WireCostTest,WireBranchViaTest}.java` **4**；本 docs **1**。共 **22 路径**全新增。无 API/build/旧码/他人/资源/语言改动；测试正常进 `rtsPureTest`，**无需 Option B / 无 NEED_SHARED_CHANGE**。
- 读入：P097 包说明、C06/C09、P006 API，实际 P096 `WireObservedView/WireTypeCatalog/WireFamilyRules/WireReuseRule/WireGraphBuilder`、`WireConstraints/WireEndpoint/WiringSpec/WireResult/WireRoute/LoadState/WiringRouter/CancelToken/BuildWorldView`；未依赖在途 P055；未改 P096。

## 生产实现（FQCN 前缀 `com.gtnhrts.rts.archcore.wire.router`）

- `WireCostModel` 纯整数 cost：stepNew/stepReuse/bend/junction/crossJunction/heuristicStep；standard `(10,4,15,20,25,4)`，heuristicStep≤stepReuse 保证可采纳；负值拒绝。`WireRouterBudget` standard `4096/1024/256`，`effective(constraints)` 超冻结上限直接 IAE（不静默放宽）；`WireConstraintGuard.violation(spec)` 返回 022 `max-length`/`max-bends`/`min-separation` 约束失败，入口先验。
- `WireFailure(code,at,detail)`：仅允许 P096/C06 四码 `RTS-BLD-022/023/024/025`，detail 只接受稳定 `[a-z][a-z0-9-]{0,63}`；`fromIssue`/`normalize`；`result()` 产生无 route 的 `WireResult`。`WireWaypoints(points)` 不可变；只允许 2 端点；via 不得为 null/重复/端点/端点 port 格/constraints.avoid，否则 024 `via-invalid`；n≠2 且 via 非空同样 024。
- `WireSearchState(pos,incoming,bends,cost,steps)`、`WireLeg(from,to,path,bends,cost)` 数据记录；`WireHeuristic.manhattan/estimate` long 算术（overflow 饱和）；`WireTieBreak.compare` 固定总序 **f, bends, steps, x,y,z, incoming ordinal**（f=g+Manhattan*heuristicStep）；`WireSearchQueue` Java PriorityQueue 仅按该总序，无 hash/随机影响。`WireSearchState`/leg 构造校验。
- `WireRouterView`：只读适配。优先 `of(WireObservedView)` 保留完整 6-bit mask/站点；`of(BuildWorldView)` 退化：加载/`blockAt`/`isReplaceable`/`cableIdAt`/`connectionsAt`/revision，air→FREE、可替换→REPLACEABLE、机器→MACHINE、普通实心→AVOID、同 cableId→SAME_WIRE、异 cableId→OTHER_WIRE；不加载区块不写。`observedFor(spec,catalog)` 对退化视图合成只读 cell（mask 0、同族 type block/meta，用于 P096 builder 下界），不伪称方向位。
- `WireReusePlanner.decide`：全视图委托 `WireReuseRule.evaluate(type,spec,existing,pathBits,endpoint,junction,view.revision(),expectedRevision)`；退化视图仅保留下界（`existing count > type.maxConnections`/必选 endpoint piece → UNSUPPORTED，否则 REUSE），不查询方向。
- `WireBranchPlanner.eligibility`：多端点预检（无 junction 族→023 `junction-unsupported`；开关关→022 `junction-required`）；`isBranchEndpoint`。**实际多端点见 caveat：仅支持按端点列表顺序串接的链。**
- `WireRoutingPlanner`：`route(spec,BuildWorldView,CancelToken)`、`route(spec,WireObservedView,CancelToken)`、`route(spec,via,BuildWorldView/CancelToken)`、`route(spec,via,WireObservedView,CancelToken)`、`route(spec,via,WireRouterView,CancelToken)`。入口：取消立即 `CancellationException`；`WireEndpointValidator.check(spec,catalog)` 错→原 023/024；constraints/guard/via/多端点 eligibility；family/type 由 catalog 查得（空 catalog→023）。对每段 leg 做确定性受限正交 A*：
  - 6 邻接；按 `Face.values()`（DOWN,UP,NORTH,SOUTH,WEST,EAST）展开；每邻居候选必须过 `WireSiteRules` 等价准入：FREE/REPLACEABLE 新放；SAME_WIRE 复用仅当 `reuseExisting` 且 P096 复用决定 REUSE（否则 blocker 022 occupied/025/023，激光拐角等由 P096 拒）；OTHER_WIRE 共格仅当族 supportsJunction、spec.junctionAllowed、type.junctionPiece present（否则 023 `junction-unsupported`/022 `junction-required`/023 `junction-piece-missing`）；MACHINE→022 machine、AVOID→022 avoided、UNLOADED→022 unloaded、UNKNOWN→022 unknown-site；端点 port 格/avoid 格→022 avoided；`minSeparation`（>1，非端点、非 via、非同线复用）扫描其他 cableId 在曼哈顿距离<min 的已观察格→022 min-separation。
  - first move 不得等于起点 endpoint side；进入目标 endpoint 时前驱方向不得等于其 side（不把此约束误记为 blocker，避免把 022 blocker 错归因为 024）；内点/端点 path bits 用于复用/P096 检查。端口端点本身未自动豁免 avoid/machine/unloaded（先验证，失败显式 022）。
  - 限额：展开节点数 `maxNodes` 达限→022 `max-nodes`；候选 steps>maxLength→跳过并记 `max-length`；bend 超过 maxBends→跳过并记 `max-bends`；硬上限 `WIRE_MAX_NODES/LENGTH/BENDS` 经 guard。blockers 按位置排序：023 拓扑优先，其次 025，其次 022 最小格；无 blocker 且 sawMaxBends/maxLength→022 对应 detail at goal，否则 022 `no-route` at goal。取消每 64 展开检查一次，另在入口/完成后检查；任何取消抛 `CancellationException`（不返回半 route）。view.revision 与起始不同→022 `world-changed`（搜索每 64 展开和完成后检查）。
  - via 路由：仅 2 端点；路径点序列 = 起点 + via… + 终点；各 leg 顺序 A* 拼接（后续 leg 起点为上一段终点，累积 bends/cost/steps，`history` 禁止重复经过旧格）；A* 完成最终由 P096 builder 验全 path。端点侧约束同样适用于 via 后的目标端点。多端点按 endpoints 列表顺序依次路由（链），每段是新 A*；不允许重复格（history + 终点除外），因此非顺序/星型分叉见 caveat。
  - 成本增量：新格 stepNew、复用格 stepReuse；转向且已有 incoming + bend；OTHER_WIRE 共格额外 +junction+crossJunction；junction 检查的成本按需加 junction。同一 StateKey(pos,incoming,bends) 仅保留更低 cost（同 cost 保留 steps 少者）；输出由 g 累计决定，相同输入顺序稳定。
- `WireRouteAssembler.assemble(spec,path,catalog,view)`：最终一律交 **P096 `WireGraphBuilder.build(spec,path,catalog,view.observedFor(spec,catalog))`**；invalid→首个 `WireRuleIssue` 转 `WireFailure`（保留 P096 025/024/023/022，且 exact detail 规范化）；valid 后由 graph.nodes 生成 `WireRoute`：
  - path 原样不可变；`connections` 每 node `Integer.bitCount(node.mask)`；`requiredBlocks` 优先 `requiredPieces.blockId`，复用/无新件格按 P096 规则推导（endpointEndPoint piece > junctionPiece > 激光 cornerPiece > type blockId）；`loadStates` 全 **UNVERIFIED**（不读到负载、不声称 VERIFIED）；`materialCost` 仅 `graph.requiredPieces` 逐件计数按 `ItemKey.canonical` 排序（新端点/接头/激光拐角/新 cable；复用格不重复计料；同 ItemKey 累加）。退化 view 若复用格 `connectionsAt > bitCount(final mask)` 则 022 `limited-reuse`（下界不足，fail-closed，不静默少算）。
- `WireRouter implements WiringRouter`：唯一实现；构造 `WireRouter(WireTypeCatalog)`（standard cost）或 `(WireCostModel, WireTypeCatalog)`；`route(spec, BuildWorldView view, cancel)`：null→022 invalid-request；`view instanceof WireObservedView` 走完整 view，否则退化 `WireRouterView.of(view)`；委托 `WireRoutingPlanner.route(spec, WireWaypoints.empty(), ..., cancel)`。没有新增 Router/Route/Result/约束类型，不改 API。

## 测试（4 文件 12 @Test，全部通过）

- `WiringRouterTest` **4**：自由世界两点直连路径 `[A,M,B]`、6 邻接、endpoint端口件/中段cable件、materialCost 计数、connections 2/2/2、全部 LoadState.UNVERIFIED、无 failure；障碍 AVOID 绕行不经过 M 且六邻接；unloaded 只留 M 且 maxLength=3 时失败 022 at M detail unloaded；maxLength=2→022 max-length，L 形 min bend0→022 max-bends，取消→CancellationException，revision 变化→022 world-changed；退化 `BuildWorldView` 自由世界经 `WireRouter` 仍可直连且 loads UNVERIFIED。
- `WireReuseTest` **3**：同线既有 mask48 中点安全复用→path `[A,M,B]`、connections 2、requiredBlocks 中段 gt:cable、materialCost 不复计 cable；reuseExisting=false + maxLength3 紧约束→022 occupied at M；OTHER_WIRE 共格（junctionAllowed=true）→connections M=4、requiredBlocks M gt:junction、材料 junction 1、3节点；开关关→022 junction-required at M；GT_LASER 不支持 junction→023 junction-unsupported；minSeparation=2 邻线→022 min-separation。
- `WireCostTest` **2**：standard cost/heuristic admissible/拒绝负值与超 bounds/budget effective；Manhattan 6、estimate24；长 f→bend/steps/坐标/incoming 总序；priority queue 弹出顺序；相同输入重复 `route` 结果相等、直连三点路径；AVOID 中点后 detour 路径更长且重复仍相同。
- `WireBranchViaTest` **3**：via 点(1,0,0) 在路由内且非端点，端点/重复 via→024 via-invalid；三端点 A(0,0,0)-mid(2,0,0)-end(4,0,0) 链含显式中点 side NORTH 接头（connections mid=3、端点为 endpointPiece、全部 UNVERIFIED）；多端点 switch off→022 junction-required，多端点 via→024 via-invalid，GT_LASER 多端点→023 junction-unsupported。

## 验证命令/数字

- 定向：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.wire.WiringRouterTest" --tests "com.gtnhrts.rts.test.archcore.wire.WireReuseTest" --tests "com.gtnhrts.rts.test.archcore.wire.WireCostTest" --tests "com.gtnhrts.rts.test.archcore.wire.WireBranchViaTest" --console=plain` → **BUILD SUCCESSFUL in 55s**, **12/12 PASSED /0 failed/0 error/0 skipped**（4+3+2+3）。构建初轮编译错误已修（WireRouter构造），首轮测试失败已修旧断言/障碍归因后全绿。
- 整树 ASCII mirror：`C:\Users\jiran\AppData\Local\Temp\dsh-JYshmm\r2-p097`；`.\gradlew.bat r2Check --console=plain` → **BUILD SUCCESSFUL in 3m 32s**；JUnit XML：`rtsPureTest` **193 suites / 815 tests / 0 failures / 0 errors / 0 skipped**（基线803+P09712），`r2Test` **93 suites / 422 tests / 0 failures / 0 errors / 0 skipped**（未改）；合计 **1237 PASSED / 0 FAILED**（基线1225，净增12，无回归；P016 ArchUnit/语言/源规则/既有全部绿）。
- 静态：17 生产仅 P097 `archcore.wire.router`，纯 JDK + API/P096 类型；grep 无 net.minecraft/Forge/Gson/System.out/新线程/旧 com.gtnhrts。无 API/build/资源/语言/旧码/别包修改。未实机/未打包/未压测 p95。

## 偏离 / caveat / 未解决（必须让后继与评审知悉）

1. **多端点仅支持“链式”而非任意分叉树（重大范围限制，非阻断口径请裁决）**：P096 `WireGraphBuilder` 只接受一条不重复 path；本包 `WireRoutingPlanner` 对 n>2 依次路由 endpoint[0]→endpoint[1]→…→endpoint[n-1]，仅当所有端点可按列表顺序串成一条无重复正交路径（中途端点可为 degree3 接头）时成功；任意星型/树形分支需要重复接头格或非单 path 图，本实现没有自定义树图组装，会在 history/P096 path 校验失败（可能报 022 occupied/max-length/path重复等）。P097 包说明要求“n 端点树/分叉”，此项未完整实现，请评审决定是否接受为 caveat 或要求补做。多端点 via 不支持（024 via-invalid）；多端点成本逐 leg 贪心非全局最优。`WireBranchPlanner` 目前只是 eligibility/isBranchEndpoint，没有完整树规划。
2. **不承诺全局最便宜，且按 P096 最终验收可能拒绝 A* 早先允许的复用/共格组合**：A* 逐候选以局部 pathBits（仅入向+端点 side）查 P096 复用规则；SAME_WIRE 激光拐角/既有 junction 升级等只在最终 `WireGraphBuilder` 用完整 path bits 检查，未通过时本包直接返回 P096 失败而不回溯找替代路径。因此“无路”可能是局部验收拒绝而非绝对不存在另一条路；正向简单复用/共格已测，完整搜索完备性未证明。拒绝结果不会返回半路由。
3. **退化 BuildWorldView 只能下界复用**：`WireObservedView` 的 6-bit 方向位/接头/块身份未提供时，`WireRouterView.of(BuildWorldView)` 按 cableId/count/site 退化；合成来复用 cell mask=0、不能判断既有 junction/激光弯折方向；最终若既有连接数 > 新 path bit 数则 022 `limited-reuse`，不伪造既有连接。只据 P006 无方向位的退化视图，真实 P098 应传 `WireObservedView`（本轮未接真实 P029/P098 适配）；`WireRouterView.observedFor` 退化推断的 block/meta 使用 catalog 类型，非真实世界精确 block，不保证实机复现。
4. **P098/protection 折入未做**：不调用 ProtectionPolicy、不读世界/负载；只消费 constraints.avoid/site class；机器正面/维护/保护必须由 P098 折入 `avoid`/站点，路由器不另判。`loadStates` 全 UNVERIFIED，失败不部分放置/不扣料，放置/回读/诊断归因接线 P098/P103/P112 未接；未实机/未打包。`WireRouteAssembler` 不做 P096 `WireGraphValidator` 对放置后实测的二次验证（预期图已经 `WireGraphBuilder` 校验；最终 P098 回读应由 P098 用 validator 完成），且无`WireGraphValidator` overlay 自检；不声称验证过真实负载/连接。
5. **A* 细节/安全**：展开顺序固定 Face.values、blockers/min separation/limit 判断按上述实现；`minSeparation` 扫描是 O(minSep^3) 平方邻居，超大 minSeparation 可能耗时但受节点硬上限/约束，无可测大库存基准或 p95。`WireSearchQueue` 同 f tie 不比较 pos? 通过 WireTieBreak可重现；死路径不缓存失败。 canceled 只在入口、每64次展开、完成后抛 `CancellationException`；不会返回部分结果。多端点顺序敏感（与端点列表顺序有关）；不承诺最便宜，只保证经过 P096 验收的一条路径，合法输入也可能因上述限制返回失败。无独立 reviewer，仅待总控/副队复核。

## 给后继 / 回执

```text
P097 wiring-router 完成回执（糖包 dsh-z122b）
- 结论：DONE_WITH_CAVEAT（重大范围限制：多端点只支持端点列表顺序链式/中点接头，不支持任意星型分叉树；其余见交接）· 待豆沙预复核→山楂终审
- 分支/worktree：pkg/P097-wiring-router @ .agents/worktrees/P097-wiring-router；基线 b39725e（代码8367c85）；开工12:58:13；提交6bcf537 feat（17生产+4测试）+本docs；clean，未push/未自合
- 写集：rtsArchCore archcore.wire.router17 + rtsPureTest archcore.wire4测试（WiringRouterTest4/WireReuseTest3/WireCostTest2/WireBranchViaTest3=12 @Test）+docs1 =22新增；无API/build/旧码/别包/资源/语言
- 测试：定向12/12 PASSED；整树ASCII r2Check 3m32s BUILD SUCCESSFUL → rtsPureTest 193套件/815 tests/0fail/r2Test 93套件/422 tests/0fail，总1237/0（基线1225，净增12无回归）
- 给P098/P112/P142：WireRouter(WireTypeCatalog)/WireRoutingPlanner.route(spec,via,WireObservedView,cancel)；WireResult.route -> WireRoute(path/connections/requiredBlocks/loadStates全UNVERIFIED/materialCost)；只读不放置不扣料；P098应传完整WireObservedView并用WireGraphValidator回读；via仅2端点；多端点当前仅链式
- 未实机/未打包/无真实P098适配/无protect folding/无p95；多端点任意树与搜索完备性/退化复用下界、成本最优性等caveat见交接，请评审裁决是否接受
```

## 下一步

- 等待豆沙预复核/山楂终审；如需补真正的多端点树组装、回溯或真实适配，仅在本包写集内新增提交并先同步；保持 clean、不自行 reabase/merge/push。
