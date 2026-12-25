# P062 · 预算、取消、增量展开、过期与提交复算 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `dc5cef0a`**（最终clean分支 `pkg/P062-planner-budget @ 00cf3b60`，基9445eff3，提交 `6d20519a` feat / `f53467df` test / `00cf3b60` docs；2026-12-25 18:11 总控复核合入；最新含P132/P122/P085/P081/P097/P057等74包主线 fresh ASCII镜像实际 `compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 2m11s，**1459 PASSED/0 FAILED** = 纯测试896（既有877+P06219：PlanBudgetCancel7/GenerationStale4/IncrementalExpand3/SubmitRecompute5；212纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test563（既有，P062无r2新增）；与面包旧基线1409+19=1428一致无回归。diff相对9445eff3 16路径=autocore.plan.budget11生产+4纯测试19+交接，仅本包无语言/资源/build/API/旧源/他包修改。实现：PlanBudgetGuard固定检查点顺序 cancel→time→node→depth→stage→candidate→alternative、终态不可逆冻结、beginNode成功才消费节点单位、零预算/超限终态；IncrementalFrontier Comparator+sequence稳定、Optional poll/peek、clear不回退seq；PlanAttempt live gen/worldRev/policyHash校验/checkLive STALE018/finalStatus优先级cancel>STALE>UNSUPPORTED>BUDGET>proposed、UNKNOWN观察UNSUPPORTED001/catalog ERROR UNSUPPORTED002；SubmitRecomputer previewCurrent+evaluate前置/非READY STALE018保留底层码/READY按goal/stages/edges/baseResourcesUsed值比较006 changed或空；BudgetCodes仅已有码；无预留/执行/线程/IO/MC/Forge/Gson/旧包。**总控a19批准口径已落实/复核通过**：①P061 PlanHashes未合入时，本包私有canonical provisional policy+budget指纹（PlanAttempt.policyHash public static helper非冻结API，不得冒称P061 policyHash），livePolicyHash调用方提供或重算一致；SubmitRecomputer按值比较goal/stages/edges/baseResourcesUsed（其中consumed/batches/requiredPorts在stages值内）替代PlanHashes.diff；未生成/校验P061 inputHash/planHash，不与P061兼容冒称，NEED_SHARED_CHANGE待P061落盘后接入对齐且hash会变。②PlanBudgetGuard.asSearchGuard适配真实P057 SearchGuard（P057 solver hooks实测maxNodes0/cancel得BUDGET/CANCELLED空stages），不改P057；P057未消费SearchFrontier，本包IncrementalFrontier为自有泛型Optional poll/peek API不冒称已接solver。③checkpoint不预占下一节点单位仅beginNode tryConsume；depth超限前消费1单位计入nodesVisited/depthReached；snapshot最大尝试含超限、终态elapsed冻结；零预算顺序cancel→TIME→NODES→STAGES→CANDIDATES→ALTERNATIVES，maxDepth0仅root。④P027异步/迟到结果丢弃不属本包（纯逻辑无线程），由P027映射RTS-RUN-005/RTS-ASYNC-004/RTS-RUN-002。⑤无语言/资源/新码/新API类型；P062.policyHash helper非冻结API。未实机/未真实线程/未打包/无独立reviewer仅总控复核)
- 执行者：面包（dsh-4rxv8）；山楂派工、同步豆沙
- 分支/worktree：`pkg/P062-planner-budget` @ `.agents/worktrees/P062-planner-budget`
- 基线：`rewrite-v2 @ 9445eff3`（本地与远端跟踪 `origin/rewrite-v2` 均 9445eff3；`git fetch` HTTPS 无凭据失败，按山楂指定本地 tip 建独立 worktree；祖先/最终 clean 见回执/git）。
- 写集：严格 §3 **11 个生产文件 + 4 个纯测试文件 = 15 个新增 Java 文件** + 本交接；无语言/资源/build/API/旧源/他包改动；未改 P005/P012/P027/P057/P063/P064/C04/C01/C05。
- 验证：`compileRtsAutoCoreJava --offline` BUILD SUCCESSFUL（48s）；定向 4 个纯测试类 **19/19 PASSED**；整树 `r2Check --offline --no-daemon` BUILD SUCCESSFUL 5m6s，**1428 PASSED / 0 FAILED**（`rtsPureTest` 212 类/896 + `r2Test` 122 类/532；基线 1409=纯877+r2Test532 + 本包19 = 1428）；P016 ArchUnit/语言/源规则全绿。

## 1. 已完成（§3 生产 11 文件）

| 文件 | 实现 |
|---|---|
| `package-info.java` | 纯规划预算/取消/代次/提交复算边界；无 MC/Forge/Gson/旧代码/线程/IO |
| `BudgetCodes.java` | 只复用既有 `RTS-PLAN-001/002/006/016/017/018`、`RTS-RUN-002/005`、`RTS-ASYNC-002/004` 常量；`codeForAbort(PlanStatus)`；无新码/新协议 |
| `BudgetOutcome` | `CONTINUE, NODES_EXHAUSTED, DEPTH_EXHAUSTED, TIME_EXHAUSTED, STAGES_EXHAUSTED, CANDIDATES_EXHAUSTED, ALTERNATIVES_EXHAUSTED, CANCELLED` |
| `BudgetCheckpoint` | `(BudgetOutcome outcome, long nodesVisited, int depth, int stages, long elapsedMillis, String nodeKey)`；`proceed()` 仅 CONTINUE 为真；值校验非负/非空 |
| `BudgetSnapshot` | `(long nodesVisited,int nodesLimit,int depthReached,int depthLimit,int stagesBuilt,int stagesLimit,long elapsedMillis,long millisLimit,int candidates,int alternatives,BudgetOutcome outcome)`；只读计数 |
| `PlanBudgetGuard` | `start(PlanBudget,Clock,CancelToken)`；`beginNode(int depth,String nodeKey)`、`checkCandidates(int)`、`checkAlternatives(int)`、`checkStages(int)`、`checkpoint(String)`、`outcome()`、`snapshot()`；另有 `reset()` 和 `asSearchGuard()` 适配 P057 `SearchGuard`（见 §2） |
| `IncrementalFrontier<N>` | 嵌套 `Item<N>(N node,int depth,long sequence)`；构造 `Comparator<N>`；`push(N,int)`、`Optional<Item<N>> poll()`、`Optional<Item<N>> peek()`、`size()/isEmpty()/clear()`；外部 comparator 升序 + 单调 sequence 升序稳定破平；不复制 node、不预展开；clear 只丢 pending，sequence 不回退 |
| `PlanAttempt` | `start(PlanRequest,PlanBudget,Clock,CancelToken,long liveGeneration,long liveWorldRevision)`；`guard()`、`generation()`、`worldRevision()`、`abortStatus()`、`abortCode()`、`checkLive(Generation,long liveWorldRevision,String livePolicyHash)`、`finalStatus(PlanStatus proposed)`、`snapshot()`；另 `policyHash()` / `public static policyHash(PlanPolicy,PlanBudget)` 见 §2.1 |
| `GenerationVerdict` | `(boolean current,String code,String reason)`；`live()`/`stale(code,reason)`；current 无码、stale 必非空码 |
| `SubmitVerdict` | `(boolean executable,boolean changedRouteOrQuantity,PlanStatus status,String code,List<String> reasons)`；仅 READY 可执行；status 仅 READY/STALE；code 空/`RTS-PLAN-006`/`RTS-PLAN-018`；changed 必 `006`；`ready(changed,reasons)`/`stale(reasons)` |
| `SubmitRecomputer` | `static previewCurrent(Plan,long liveGeneration,long liveWorldRevision,String livePolicyHash)`、`static evaluate(Plan preview,Plan recomputed,PlanRequest latest,long liveGeneration,long liveWorldRevision,String livePolicyHash)`；只比较值/哈希，不重跑搜索、不改 Plan、不建预留/执行 |

### 1.1 预算/取消检查点（`PlanBudgetGuard`）

- 构造 `start` 对 null/负值抛 `IllegalArgumentException`；`PlanBudget` 六项与内部 `Budget.of(maxMillis,maxNodes,clock)` 映射。`nodesVisited` 仅 `beginNode` 成功 `tryConsume(1)` 时 +1；elapsed 仅由注入 `Clock.monotonicNanos()` 经 P012 `Budget.elapsedMillis()` 折算（不读墙钟/不参与排序/哈希）。
- **顺序**：取消 → 时间 → 节点单位 → 深度 → 阶段 → 候选 → 替代。`beginNode`：拒绝负 depth/null key（IAE/NPE）→ 已终态直接返回 → cancelToken.isCancelled → elapsed>=maxMillis → `budget.tryConsume(1)` 失败→NODES → 成功才 `nodesVisited++`、更新 `depthReached`/last key → depth>maxDepth→DEPTH → 再核对已有计数器。`checkpoint`：终态只返回同一 outcome；否则 cancel→time→已有计数器（nodesVisited>maxNodes/depth/stages/candidates/alternatives；正常不会发生，因为进入终态已冻结）。`checkCandidates/Alternatives/Stages`：先校验计数非负，再 cancel→time→已有计数器，然后更新该计数器为 max 并比较上限；超限→对应 *_EXHAUSTED。**节点单位仅由 beginNode 消耗，其它检查点不预占下一节点单位**（避免最后一个合法节点的候选/阶段被误判 NODES）。`elapsedMillis`/snapshot 在终态冻结，后续调用/时钟推进不再消耗/计数，重复返回同一 outcome。
- **零预算**：`maxDepth==0` 不是零预算，仅允许 root（depth0）；`maxNodes/maxMillis/maxStages/maxCandidatesPerNode/maxAlternativesPerIngredient` 任一为 0 → `start` 即终态（按顺序取第一个：cancel→TIME→NODES→STAGES→CANDIDATES→ALTERNATIVES）；`PlanAttempt.finalStatus` 把任何 guard 预算终态映射为 `BUDGET_EXHAUSTED`（`abortCode=RTS-PLAN-016`），`guard.outcome()` 保留具体 BudgetOutcome 供诊断。cancelToken 已取消时 CANCELLED 优先于零预算/时间。
- **P057 适配**：P057 `SearchGuard.outcome()` 返回 `SearchOutcome`，与 P062 `PlanBudgetGuard.outcome()` 返回 `BudgetOutcome` 同名冲突，不能同一类直接实现；提供 `PlanBudgetGuard.asSearchGuard()` 返回适配器（reset/beginNode/checkpoint/checkCandidates/checkAlternatives/checkStages 委托；stopped=非 CONTINUE；outcome 映射 CANCELLED→SearchOutcome.CANCELLED、其他预算→BUDGET、继续→null；elapsedMillis 委托）。P057 `PlanCoreHooks.guard()` 可返回此适配器。测试用真实 `PlanCoreSolver.solve(request,hooks)` 在 maxNodes=0 与 cancel 场景验证返回 `SearchOutcome.BUDGET`/`CANCELLED`、draft.stages 空，`PlanAttempt.finalStatus` 得 `BUDGET_EXHAUSTED`/`CANCELLED`、abortCode 016/017；未改 P057。
- **P057 `SearchFrontier`**：P057 当前 `DepthFirstFrontier`/hooks.frontier 未被 solver 消费（实查源码），本包 `IncrementalFrontier` 按 P062 §4 泛型 API 提供（Optional<Item> poll/peek，含 depth/sequence）；如后续 P057 要作为 SearchFrontier 注入，需要调用方/后续包做 SearchNode 适配，本包不重定义 P057 类型、不改 P057。

### 1.2 增量 frontier（`IncrementalFrontier<N>`）

- 每次 `push` 校验 node 非 null、depth>=0、sequence 未到 Long.MAX_VALUE，生成单调 sequence 后入 priority queue；顺序按注入 comparator 比较 node，若相等则 sequence 小者先（稳定 FIFO 破平，不依赖哈希/时间）；`peek` 不移除，`poll` 为空→Optional.empty；`size/isEmpty`；`clear` 清 pending 但保持 sequence 计数；不复制/不预生成全图。`Item` 自身校验。
- 与 guard 的展开语义测试：root→候选/替代码计数→push 子节点→逐节点 beginNode；maxNodes 耗尽时下一个 beginNode 在消费前返回 NODES_EXHAUSTED，随后 frontier.clear；候选/替代/阶段超限同样终态且丢弃 pending、不产出“缺料”阶段；预算/计数单位由 guard 维护、frontier 只负责取最优。

### 1.3 PlanAttempt / 过期 / 取消

- `start` 校验非空/非负 live 输入（IAE）；创建 guard 并在校验策略/预算指纹后绑定 request（不分配 PlanId、不建预留）。判定顺序：request.generation != liveGeneration → STALE 018（reason `generationMismatch`）；request.worldRevision != liveWorldRevision → STALE（`worldRevisionMismatch`）；observation.confidence 非 CONFIRMED/OBSERVED → UNSUPPORTED `RTS-PLAN-001`（含 UNKNOWN/ESTIMATED/缺失（PlanRequest 不允许 null observation））；RecipeCatalog.diagnostics 任一 ERROR → UNSUPPORTED `RTS-PLAN-002`；否则 guard 若已因 cancel/零预算终态，由 `abortStatus` 派生 CANCELLED/ BUDGET_EXHAUSTED（最终状态优先序 cancel→STALE→UNSUPPORTED→BUDGET→proposed）。
- `abortStatus()` 派生：cancelToken 已取消或 guard.outcome==CANCELLED → CANCELLED；否则 stale 标记→STALE；否则 start 的 unsupported→UNSUPPORTED；否则 guard 预算终态→BUDGET_EXHAUSTED；否则 null。`abortCode()` 对应 017/018/001或002/016/空。`finalStatus(proposed)` 非空 required：按 cancel→stale→unsupported→guard 预算终态→proposed 返回；不会把中止改成 READY/NO_SOLUTION；proposed 的 READY/NO_SOLUTION/WAITING_FOR_SELECTION 在无中止时原样保留。`snapshot()` 委托 guard.snapshot()。
- `checkLive(current,liveWorldRevision,livePolicyHash)`：current/livePolicyHash null→IAE；按 `current.matches(generation())`、request.worldRevision/liveWorldRevision、policyHash 比对，任一失败→标记 stale（保留首个 reason）→ `GenerationVerdict.stale(RTS-PLAN-018, generationMismatch|worldRevisionMismatch|policyHashMismatch)`；一旦 stale 不回退；live→`GenerationVerdict.live()`。`PlanAttempt` 不复用/不重置；P027 迟到结果按 `RTS-RUN-005`/`RTS-ASYNC-004` 丢弃归 P027，P062 只提供这些冻结常量与 STALE 结果（无 `AsyncTaskService` 集成/无线程）。
- `PlanAttempt.policyHash()`：见 §2.1，指纹来自 request.policy 与传入 `budget`（非 request.budget 的隐式字段；若调用方传不同 budget，以 start 的 budget 为准）。

### 1.4 SubmitRecomputer / SubmitVerdict

- `previewCurrent(preview, liveGen, liveRev, livePolicyHash)`：preview null→stale `previewMissing`；gen/worldRev 不匹配→对应 reason；livePolicyHash null 或 != preview.policyHash→`policyHashMismatch`；全同→live。
- `evaluate(preview,recomputed,latest,liveGen,liveRev,livePolicyHash)`：null/负 live→IAE；先收集前置失败（不短路，去重保插入序）：`recomputed.id == preview.id`→`recomputedIdNotNew`；`recomputed.previewOf` null 或 != preview.id→`previewOfMismatch`；recomputed.generation != latest.generation 或 != liveGen→`recomputedGenerationMismatch`；recomputed.worldRevision != latest.worldRevision 或 != liveRev→`recomputedWorldRevisionMismatch`；latest.generation != liveGen→`latestGenerationStale`；latest.worldRevision != liveRev→`latestWorldRevisionStale`；latest 策略指纹不匹配 live 且也不等于 recomputed.policyHash→`latestPolicyStale`；recomputed.policyHash != livePolicyHash→`recomputedPolicyStale`。任一→`SubmitVerdict.stale(reasons)`（executable=false, changed=false, status=STALE, code=RTS-PLAN-018）。
- 前置通过后：recomputed.status != READY → stale reasons 依次含 `recomputedStatus:<enum>`、recomputed.diagnostics 非空 code（保留 016/017/002/001 等底层原因）、`BudgetCodes.codeForAbort(status)`（BUDGET→016、CANCELLED→017、UNSUPPORTED→002、STALE→018；NO_SOLUTION无）。不执行/不建预留/不改 Plan。
- READY：只比较值 `goal`,`stages`（整个 PlanStage 含 consumed/batches/requiredPorts/flags）、`edges`、`baseResourcesUsed`；任一不同→`SubmitVerdict.ready(true, changesTokens)`（status READY, executable true, changed true, code=RTS-PLAN-006）；全同→`ready(false, List.of())`（code 空）。不比较 id/previewOf/elapsedMillis/nodesVisited/inputHash/planHash/diagnostics（测试验证仅证据字段不同不算路线变化）。调用方 P064 负责新 PlanId/PreviewOf/latest 生成及创建预留；P062 不分配 id、不重跑搜索、不验证/生成 P061 `inputHash`/`planHash`。

## 2. 偏离/共享缺口与口径（必须向总控披露）

1. **P061 `PlanHashes` 未合入基线 9445eff3（关键缺口）**：P062 说明 §2/§5/§6/§7 要求用 P061 `autocore.plan.cost.PlanHashes.policyHash/inputHash/planHash/diff`；实查当前主线无 `autocore.plan.cost`/`PlanHashes`（`P061-planner-cost.md` 仅包说明，未合入），不能编译依赖。本包未 BLOCKED，因为 P062 其余逻辑可独立实现；采用如下显式临时口径且不重定义 P061 类型：`PlanAttempt` 内私有 canonical 串 + SHA-256 生成 `sha256:` policy 指纹（公开 static `PlanAttempt.policyHash(PlanPolicy,PlanBudget)` 供调用方传 livePolicyHash；覆盖 mode/pins canonical-sorted/allowRecycle/allowChancedTarget/allowUnverifiedStation/costOrder/tieBreakVersion + 六项 budget，不含 clock/id/elapsed/nodes）；`PlanAttempt.checkLive` 对比此指纹；`SubmitRecomputer` 的 latest policy 检查接受 livePolicyHash==本地指纹 或 ==recomputed.policyHash（便于未来 P061 真实 hash 兼容），并按 Plan 值比较代替 `PlanHashes.diff`。**P061 合入后必须由其 PlanHashes 接入/对齐 P062 的 policyHash 算法（会改变 hash 值）；当前本地指纹不是 P061 产物、未验证与其他库哈希兼容；`inputHash`/`planHash` 本包完全不生成/不校验，仅透传/比较 Plan 值。** 已向豆沙/山楂早报（a18/a19），无回复前按此口径完成。
2. **SearchGuard 同名返回类型冲突**：`PlanBudgetGuard.outcome()` 按 P062 §4 必须返回 `BudgetOutcome`；P057 `SearchGuard.outcome()` 返回 `SearchOutcome`，Java 不可同类同参不同返回。提供 `asSearchGuard()` 适配器供 `PlanCoreHooks.guard()` 注入，不修改 P057/P062 冻结签名；真实 P057 `PlanCoreSolver` 在 maxNodes=0 与 cancel 场景已用适配器成功（draft BUDGET/CANCELLED、stages 空）。若后续要求 `PlanBudgetGuard implements SearchGuard` 需总控裁决（必须重命名一方的 `outcome()`）。
3. **`checkpoint` 节点单位语义**：按说明“`nodesVisited` 仅 beginNode 成功消耗 1 单位”，节点单位不足只在 `beginNode` 的 `tryConsume(1)` 处触发 NODES_EXHAUSTED；`checkpoint` 不尝试消费下一节点（否则最后一个合法节点的 checkpoint/候选/替代/阶段会被误判无预算）。`checkpoint` 仍按固定顺序检查 cancel→time→已有计数器（node/depth/stage/candidate/alternative）。`beginNode` 在 depth 超限前已消耗的 1 单位计入 nodesVisited/depthReached（证据），不能回滚；超限失败不增量。`
4. **BudgetSnapshot 语义固定**：`depthReached`=尝试到的最深 depth（含 depth 超限那次的 depth）；`stagesBuilt`/`candidates`/`alternatives`=观测到的最大 counts（含触发超限的过限 count，供诊断）；`elapsedMillis` 在终态冻结。每次快照只读。`BudgetOutcome` 具体子类保留在 guard/snapshot；`PlanAttempt.finalStatus` 按总口径统一 `BUDGET_EXHAUSTED`。
5. **`PlanAttempt.start` 多源预算**：`request.budget()` 与传入 `budget` 不强制相等；以 start 传入的 budget 为 guard 与 policy 指纹来源（测试均同值）。`PlanRequest` 构造本身不允许 null observation/catalog/policy/budget；本包对 null request/budget/clock/cancelToken 及负 liveGeneration/liveWorldRevision 抛 `IllegalArgumentException`。`checkLive` null `Generation`/livePolicyHash 抛 IAE。
6. **P027 迟到结果/线程**：P062 不实现/不调用 `AsyncTaskService`，不建线程/定时器；P027 worker 需在 Compute 内使用 PlanAttempt/guard，并在主线程 finish 按 Generation/worldRevision/revision 丢弃迟到结果，对应冻结码 `RTS-RUN-005`/`RTS-ASYNC-004` 已列出常量但本包不做实际丢弃/调度。`RTS-RUN-002` 是 P027 预算耗尽显示码；P062 `abortCode` 用 PLAN-016，由 P027/P064 映射；无真实并发/线程测试（纯逻辑单线程）。
7. **P061 缺导致 `planHash` 边界 12 不可本包验证**：边界 12 要求 `planHash` 不含 elapsed/nodes、同输入同 stages；`Plan`/P061 `planHash` 由 P061 实现，本包只验证本地 policy 指纹时钟无关、重复运行 guard/attempt 同结果与顺序稳定；未验证 P061 planHash/inputHash。`SubmitRecomputer` 仅比较值，不比较 planHash；如果 P061 后续发现值同但 planHash 不同也不会使 P062 报 006（按值比较为当前口径）。已披露 P061/P062 接缝需总控裁决/后续整合。
8. **不产 Plan/Shortage**：本包不生成 PlanStage/ShortageProof/PlanId/预留/账本；`PlanAttempt.finalStatus` 仅返回状态；调用方/P064 在非 READY 时必须 `stages`/`shortages` 为空、不执行（P057 draft 在真实集成测试中 BUDGET/CANCELLED stages 为空；本包无 shortage 类型）。`NO_SOLUTION` 只能由 P057 穷尽后提出，guard 中止时 `finalStatus(NO_SOLUTION)` 会改 BUDGET/CANCELLED/STALE/UNSUPPORTED，绝不误报缺料。
9. **无语言/资源/构建/新码/旧包**：严格只新增 11+4 文件 + docs；无 MC/Forge/Gson/旧 `com.gtnhrts.*` import；无 System.out/Thread/sleep/文件/IO/网络/随机/静态可变；`BudgetCodes` 仅已有码，无新 API 类型。`PlanAttempt.policyHash` 是包内 public helper（不在冻结 API）；若总控不允许新增 public static 需裁决。
10. **测试使用 P057 `PlanFixtures`/`PlanCoreSolver`**：仅纯测试同包读取既有 `PlanFixtures`（GoalDecompositionTest 内 package-private helper，未改）；生产不依赖测试。未使用真实线程/异步服务/系统时钟；FakeClock 注入。未实机/未打包/未联网/未改版本。

## 3. 验证证据

ASCII 镜像独立（`%TEMP%\\r2-p062-plan`，共享恢复的 ASCII Gradle home/cache；原镜像首次因缓存缺插件/网络 TLS 失败，从本机先前已验证 Gradle cache 恢复 `modules-2`/`retro_futura_gradle`/`minecraft`/`jdks` 后离线成功；未改项目 build/CI/任何源码之外配置）：

1. `.\gradlew.bat compileRtsAutoCoreJava --no-daemon --offline` → **BUILD SUCCESSFUL in 48s**（首次恢复缓存后；最终源码经全树编译）。
2. 定向 `rtsPureTest --offline --tests "com.gtnhrts.rts.test.autocore.plan.PlanBudgetCancelTest" --tests "...IncrementalExpandTest" --tests "...GenerationStaleTest" --tests "...SubmitRecomputeTest"` → **BUILD SUCCESSFUL**，**4 类 / 19 tests / 0 failures / 0 errors / 0 skipped**：
   - `PlanBudgetCancelTest` **7**：零预算 5 项终态（maxNodes/maxMillis/maxStages/maxCandidates/maxAlternatives）+ null/负校验、maxDepth0 root-only/depth exhaustion/nodes1 优先 NODES、FakeClock 4→5ms TIME 冻结、stages/candidates/alternatives 上限/固定顺序、cancel 与 time 同点 CANCELLED 优先/幂等/attempt 017、SearchGuard 适配器 budget/cancel/reset、真实 P057 solver maxNodes0→BUDGET 空 stages + cancel→CANCELLED 空 stages。
   - `IncrementalExpandTest` **3**：comparator+单调 sequence 稳定 tie、peek 只读、drain/clear 后 sequence 保持、非法参数；增量展开 root/候选/阶段/子节点/节点耗尽 clear 无部分结果；candidate/alternative/stage 超限丢弃 frontier 不产短缺。
   - `GenerationStaleTest` **4**：start live gen/worldRev、checkLive generation/worldRev/policyHash stale 018、旧 request gen/rev 立即 STALE、no nodes/stages；GenerationSource.advance mid-search stale 且不可回退、P027 码常量；Observation UNKNOWN/ESTIMATED→UNSUPPORTED 001、catalog ERROR→UNSUPPORTED 002、WARN 不阻断；本地 policy fingerprint policy/budget 变化、clock 无关、null IAE。
   - `SubmitRecomputeTest` **5**：previewCurrent gen/rev/policyHash/null；拒绝 reused id/null或错 previewOf/错 generation/worldRev/旧 latest/wrong live hash 并保留 reasons；READY identical→executable/changed=false/code空、仅 evidence 字段差异不算变化、goal/stages/edges/baseResources 变化→READY/006/新 id+previewOf+gen/rev；NO_SOLUTION/BUDGET/CANCELLED/UNSUPPORTED/STALE 非 READY→STALE/018/executable=false/保留底层码/reasons 含状态；SubmitVerdict/GenerationVerdict 矛盾组合 IAE、null evaluate IAE。
3. 整树 `.\gradlew.bat r2Check --no-daemon --offline` → **BUILD SUCCESSFUL in 5m6s**：`rtsPureTest` **212 classes / 896 tests / 0 failures / 0 errors / 0 skipped**；`r2Test` **122 classes / 532 tests / 0 failures / 0 errors / 0 skipped**；合计 **1428 PASSED / 0 FAILED**（基线 1409=纯877+r2Test532，本包+19）；P016 ArchUnit/语言/源规则全绿。未改其它测试。
4. 静态：新增 11 生产无 `com.gtnhrts.(?!rts)`/旧代码/System.out/Thread.sleep/新线程/文件 IO/MC/Forge/Gson；无语言/资源；4 测试均为纯测试 classpath。未打包/安装/push/merge；未实机。

## 4. 边界表 12 条对照

| # | 覆盖（实现/测试） |
|---:|---|
| 1 | maxNodes=0/1 → guard NODES_EXHAUSTED、PlanAttempt finalStatus BUDGET_EXHAUSTED/016；P057 draft BUDGET、stages 空；无缺料 |
| 2 | maxDepth=0：beginNode(0) CONTINUE、beginNode(1) 先耗单位再 DEPTH_EXHAUSTED；不返回阶段 |
| 3 | FakeClock 推进：elapsed 4ms proceed，5ms CHECKPOINT→TIME_EXHAUSTED；终态冻结不再计；0ms start TERMINAL |
| 4 | maxStages/maxCandidatesPerNode/maxAlternatives 超限→各自 *_EXHAUSTED；累计计数/冻结；frontier clear、不产阶段/缺料 |
| 5 | CancelSource.cancel → 下一 checkpoint/beginNode CANCELLED；重复 cancel 幂等；guard/PlanAttempt/P057 均无 stages；`RTS-PLAN-017` |
| 6 | 同点 cancel+time（及零预算 token 已取消）→ CANCELLED 优先；时间不报 016；固定顺序测试 |
| 7 | GenerationSource.advance / worldRevision / policyHash 变化→STALE 018；无 nodes/stages；`GenerationVerdict`；P027 `RTS-RUN-005`/`RTS-ASYNC-004` 常量披露 |
| 8 | READY 复算 goal/stages/edges/baseResources 变化→executable true/changed true/READY/`RTS-PLAN-006`；新 id/previewOf/latest gen+rev 由测试 fixture 验证；不复用 preview 值 |
| 9 | recomputed NO_SOLUTION/BUDGET_EXHAUSTED/CANCELLED/UNSUPPORTED/STALE→STALE 018/executable=false/reasons 保留状态与诊断码/不执行 |
| 10 | recomputed.id==preview.id、无/错 previewOf、旧 generation/worldRevision、latest 过期、wrong live hash→STALE 018 reasons；PreviewCurrent 对旧预览 false |
| 11 | Observation UNKNOWN/ESTIMATED→UNSUPPORTED/001；catalog ERROR→UNSUPPORTED/002；请求代次/世界修订旧→STALE/018；不填0、不搜索节点 |
| 12 | 同输入/预算/FakeClock/cancel 重跑同 guard outcome/计数/status；policyHash 与 clock/耗时/节点无关且 stable；P061 planHash/inputHash 未实现、未验证（§2.1/2.7） |

## 5. 未实机/后续

- **未实机**：纯逻辑包无 MC/游戏面；未运行真实游戏/线程/异步 `AsyncTaskService`；P012/P027 线程调度/迟到结果丢弃由 P027/P014 实机/集成验证；无真实墙钟/网络；未打包/未合并/未推送。
- **P061 缺口**：等总控裁决/后续 P061 接入真实 `PlanHashes` 后，替换/对齐本地 policy 指纹与 `SubmitRecomputer` 值比较策略（或由 P064 使用 P061 diff）；目前不能声称已与 P061 哈希/差异兼容。P057 `SearchGuard` 适配/`SearchFrontier` 未接线需后续使用者按 §2.2/2.3 采用。
- **后续消费**：P057 用 `PlanBudgetGuard`/`asSearchGuard()`、`IncrementalFrontier`、`PlanAttempt.finalStatus`；P063 仅在未中止时不报缺料；P064 用 `SubmitRecomputer.evaluate`，READY+006 可执行、STALE/018 不可执行，只有复算通过后由 C05/C04 建预留；P027 用 `RTS-RUN-002`/016 表示“未算完”，不报缺料；P142 基准仅只读。PlanAttempt 无取消/删除/重发/预留 API；无新增 RTS 码/API/资源/语言文件。
- 工作树 commit/docs 结果与最终回执：见最终消息/git log；本报告仅记录自验，最终以豆沙预复核/山楂独立复核为准。
