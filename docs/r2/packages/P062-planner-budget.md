# P062 · 预算、取消、增量展开、过期与提交复算

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P062 · 预算、取消、增量展开、过期与提交复算 |
| 模块 / 源集 | `pure` / `rtsAutoCore`（`autocore.plan.budget`，纯 Java；仅依赖 `rtsApi`/`rtsCore`，零 MC/Forge/Gson/旧代码；测试 `rtsPureTest`） |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W3 / W3-E / 62；与 P057–P063 写集不交 |
| 前置 / 后继 | P027（`AsyncTaskService`/`Budget`/`CancelToken`）、P012（`Clock`/`Budget`/`CancelSource`/`Generation`）、P057（搜索/装配）；后继 P063（预算内证明）、P064（预览/提交/取消）、P073（重规划）、P142（基准） |
| 契约引用 | C04 §4 预算/取消/代次/提交、§6 `RTS-PLAN-001/002/006/016/017/018`、§7 #1/#15/#16/#17、§8；C01 §3/§4（主线程、迟到结果丢弃）；C05 §4.9（预算耗尽/取消不执行、不建预留、保留已确认不重放）；`04` §3.3/§4 |
| 写集 | 新增 §3（11 生产 + 4 纯测试）；不改 `rtsApi`、P005/P012/P027/P057/P063/P064、构建/CI/旧代码 |
| 完成后状态 | `compileRtsAutoCoreJava` 通过；预算/取消/代次/过期/提交复算纯测全绿；`BUDGET_EXHAUSTED`/`CANCELLED`/`STALE` 不输出阶段、不误报缺料、不建预留；**未实机** |

## 1. 四层边界
- **做什么**：把 C04 `PlanBudget` 映射为运行期节点/深度/时间/阶段/候选/替代上限；提供固定顺序的预算与取消检查点、确定性增量 frontier、`PlanAttempt` 代次/过期判定、以及 `submit` 复算结果判定（新 `PlanId`/`previewOf`、`006` 变化、`STALE`/`018` 不可执行）；协调 P027 异步计算的取消/过期/预算耗尽语义。
- **不做什么**：不实现求解/回溯/候选生成/阶段装配（P057）、不计算流体/概率/成本（P059–P061）、不生成 `ShortageProof`（P063）、不实现 `PlanService` 的会话/预览存储/手选/UI（P064）、不建预留/收据/任务/世界动作、不建线程/时钟/定时器、不读世界/UI/未来产出、不做服务端/团队。
- **以什么形式**：`autocore.plan.budget` 纯 Java 类/record/enum；只消费 C04 `PlanBudget/PlanRequest/Plan/PlanStatus/PlanId/PlanDiagnostic` 与 P012/P027 `Clock/Budget/CancelToken/Generation/AsyncTaskService`；集合 `copyOf`、无静态可变/自有线程/墙钟排序/随机/IO。
- **做到什么程度**：`compileRtsAutoCoreJava` + 4 个纯测试类全绿、0 failed；覆盖 C04 §7 #1/#15/#16/#17 与 §7 全部 12 条；预算耗尽/取消/过期时 `stages`/`shortages` 为空且不执行、不建预留；同输入/预算/时钟/取消状态下结果确定；`autocore.plan.budget` 零 MC/Forge/Gson/旧 `com.gtnhrts.*` import；**未实机**。

## 2. 上下文与接缝
- **只读**：`02` §14、`04` §3.3/§4、`09` ADR-08/17、C04 §4/§6/§7、C01 §3/§4、C05 §4.9、P005/P012/P027/P057 落盘公开面；不读旧代码/研究。
- **P027 接缝**：`AsyncTaskService.submit(AsyncRequest)` 的 `Compute` 内创建/持有 `PlanAttempt`，检查点查 `ctx.cancelToken().isCancelled()`、以 `ctx.budget()`/注入 `Budget` 计费；结果经主线程 `finish` 校验 `Generation`/`worldRevision`/`revision`，过期丢弃 `RTS-RUN-005`、被覆盖 `RTS-ASYNC-004`、取消 `RTS-ASYNC-002`、预算耗尽 `RTS-RUN-002`；P062 不建线程/时钟、不写事件，迟到结果由 P027 丢弃，不转成缺料/空/成功。
- **P057 接缝**：P057 调用 `PlanBudgetGuard.beginNode/checkCandidates/checkAlternatives/checkStages` 与 `IncrementalFrontier` 展开；用 `PlanAttempt.finalStatus` 决定 `BUDGET_EXHAUSTED`/`CANCELLED`/`STALE`/`UNSUPPORTED`；中止时阶段/短缺为空；P057 公开入口缺失 → `BLOCKED(P062, P057)`。
- **P064 接缝**：P064 持 `PlanId`/预览会话并调 `SubmitRecomputer.evaluate`；`submit` 必用最新请求重新调用 P057 复算后才判定；P062 不生成 `PlanId`（由 P064 分配）、不建预留（C05 在复算通过后按同代次建立）；`PlanService.cancel(id)` 经 `CancelSource` 置取消，P062 只读 `CancelToken`。
- **模块依赖**：`autocore.plan.budget` 仅依赖 JDK + `rtsApi` + `rtsCore`（P012/P027）；若 P001 未给 `rtsAutoCore` 配置对 `rtsCore` 的编译依赖或 P027 公开面不符 → `BLOCKED(P062, P001/P027)` 并报 `NEED_SHARED_CHANGE`，不改 build、不复制时钟/线程/异步服务。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/budget/
  package-info.java BudgetCodes.java BudgetOutcome.java BudgetSnapshot.java BudgetCheckpoint.java
  PlanBudgetGuard.java IncrementalFrontier.java PlanAttempt.java GenerationVerdict.java SubmitVerdict.java SubmitRecomputer.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/
  PlanBudgetCancelTest.java IncrementalExpandTest.java GenerationStaleTest.java SubmitRecomputeTest.java
```
**禁止**：改 `rtsApi`/C04/C02/C05/P005/P012/P027/P057/P063/P064/构建/CI/旧代码；新增 API 类型/错误码/预算字段/状态名；另造时钟/线程/异步服务/取消 token/`Generation`；不触碰 `ProbabilityExtrasPlanTest`/`PlanDeterminismTest`/`BatchQuantumTest`（归 P060/P061/P058）；不写 `PlanService` 实现/UI 文案。

## 4. 契约与类型（C04/C02）
- 复用 C04：`PlanBudget`（`standard()` 冻结 `48/120000/6000/2048/300/64`；字段 `maxDepth/maxNodes/maxMillis/maxStages/maxCandidatesPerNode/maxAlternativesPerIngredient`）、`PlanRequest`（`requestId/generation/worldRevision/goal/confirmedStock/observation/catalog/stations/topology/policy/budget`）、`Plan`（`id/generation/worldRevision/status/.../inputHash/policyHash/planHash/previewOf/...`）、`PlanStatus`（`READY/NO_SOLUTION/BUDGET_EXHAUSTED/CANCELLED/STALE/UNSUPPORTED/WAITING_FOR_SELECTION`）、`PlanId`、`PlanDiagnostic`、`RTS-PLAN-001/002/006/016/017/018`；不改字段/码义。
- 复用 P012/P027：`Clock.monotonicNanos()`（仅耗时/预算）、`Budget.of(maxMillis, maxNodes, clock)`/`tryConsume`/`elapsedMillis()`/`remainingUnits()`、`CancelToken`/`CancelSource`、`Generation`/`GenerationSource`、`AsyncTaskService`/`AsyncRequest`/`AsyncContext`；复用 `RTS-RUN-002/005`、`RTS-ASYNC-002/004`，不新增错误码。
- `BudgetOutcome { CONTINUE, NODES_EXHAUSTED, DEPTH_EXHAUSTED, TIME_EXHAUSTED, STAGES_EXHAUSTED, CANDIDATES_EXHAUSTED, ALTERNATIVES_EXHAUSTED, CANCELLED }`：终态不可逆；`BudgetCheckpoint(BudgetOutcome outcome, long nodesVisited, int depth, int stages, long elapsedMillis, String nodeKey)`，`proceed()` 仅 `CONTINUE` 为 true。
- `PlanBudgetGuard`：`static start(PlanBudget, Clock, CancelToken)`；`beginNode(int depth, String nodeKey)`、`checkCandidates(int count)`、`checkAlternatives(int count)`、`checkStages(int count)`、`checkpoint(String nodeKey)`、`outcome()`、`snapshot()`；一经终态，后续调用不再消耗/计数，重复返回同 outcome。
- `IncrementalFrontier<N>`（含嵌套 `Item<N>(N node, int depth, long sequence)`）：`push(N node, int depth)`、`poll()`、`peek()`、`size()`、`isEmpty()`、`clear()`；按外部 `Comparator<N>` + 单调 `sequence` 稳定排序；单次尝试内使用、非线程安全；不复制节点/不预生成全图。
- `GenerationVerdict(boolean current, String code, String reason)`；`SubmitVerdict(boolean executable, boolean changedRouteOrQuantity, PlanStatus status, String code, List<String> reasons)`：`executable` 仅 `READY` 为 true；`code` 为空/`RTS-PLAN-006`/`RTS-PLAN-018`；`status` 仅 `READY`/`STALE`。
- `PlanAttempt`：`static start(PlanRequest request, PlanBudget budget, Clock clock, CancelToken cancelToken, long liveGeneration, long liveWorldRevision)`；`guard()`、`generation()`、`worldRevision()`、`abortStatus()`、`abortCode()`、`checkLive(Generation current, long liveWorldRevision, String livePolicyHash)`、`finalStatus(PlanStatus proposed)`、`snapshot()`；只读绑定请求，不分配 `PlanId`、不建预留。
- `SubmitRecomputer`：`static evaluate(Plan preview, Plan recomputed, PlanRequest latest, long liveGeneration, long liveWorldRevision, String livePolicyHash)`、`static GenerationVerdict previewCurrent(Plan preview, long liveGeneration, long liveWorldRevision, String livePolicyHash)`；只比较值/哈希，不重跑搜索、不改 `Plan`、不建预留。
- 不变量：`BUDGET_EXHAUSTED`/`CANCELLED`/`STALE`/`UNSUPPORTED` 的计划 `stages`/`shortages` 为空且不可执行；`NO_SOLUTION` 才可有 `shortages`；仅 `READY` 可交执行；`submit` 结果的 `id != preview.id()`、`previewOf == preview.id()`、`generation/worldRevision` 取 latest；`planHash` 含结果、不含 `id/previewOf/elapsedMillis/nodesVisited`。

## 5. 实现规格
- **预算映射与校验**：`PlanBudget` 六项必须 `>=0`；`maxDepth==0` 仅允许根节点（depth 0），`maxNodes/maxMillis/maxStages/maxCandidatesPerNode/maxAlternativesPerIngredient` 任一为 0 视为零预算，`start` 即终态且 `finalStatus` 返回 `BUDGET_EXHAUSTED`（016），不搜索、不报缺料；负值/nulls → `IllegalArgumentException`（P064 映射 `UNSUPPORTED/002`）；`Budget.of(maxMillis, maxNodes, clock)` 把 `maxNodes` 映射为可用单位、`maxMillis` 映射为时间预算；`nodesVisited` 仅 `beginNode` 成功消耗 1 单位；`elapsedMillis` 只由注入 `Clock.monotonicNanos()` 折算，测试用 P013 `FakeClock`，不读 `System.currentTimeMillis`、不参与排序/哈希。
- **检查点固定顺序**：① 终态直接返回；② `cancelToken.isCancelled()` → `CANCELLED`（先于预算/深度，取消即终态）；③ 时间 `elapsedMillis >= maxMillis`（含零预算）→ `TIME_EXHAUSTED`；④ 节点单位不足/`tryConsume(1)` 失败 → `NODES_EXHAUSTED`；⑤ `depth > maxDepth` → `DEPTH_EXHAUSTED`；⑥ `stages > maxStages` → `STAGES_EXHAUSTED`；⑦ `candidates > maxCandidatesPerNode` → `CANDIDATES_EXHAUSTED`；⑧ `alternatives > maxAlternativesPerIngredient` → `ALTERNATIVES_EXHAUSTED`；顺序固定保证同输入同 outcome；检查点在 `beginNode`/`checkpoint` 及每批候选/替代/阶段前后执行；取消/超时最长在下一检查点生效（C04 协作式取消）。
- **增量展开**：`IncrementalFrontier` 每次 `poll` 取当前最优节点（成本/tie-break 来自 P061，`sequence` 稳定破平），P057 展开后逐个子节点 `push`；`PlanBudgetGuard` 在 `beginNode` 扣节点、`checkCandidates` 限每节点候选、`checkAlternatives` 限每替代槽、`checkStages` 限阶段数；不一次性生成全图；中止时 `frontier.clear()`、丢弃部分节点/部分阶段，`Plan.stages`/`shortages` 保持为空，不建预留、不交执行；预算耗尽后可经 P064 新请求/新预算重试（新 `PlanAttempt`），旧 attempt 不复活、部分结果不复用。
- **代次/过期**：`PlanAttempt.start` 校验 `request.generation == liveGeneration` 且 `request.worldRevision == liveWorldRevision`，否则直接 `STALE`（018）；`observation` 为 `UNKNOWN`/null、`catalog` 不可用/读取失败 → `UNSUPPORTED`（001/002），不填 0、不启动搜索；搜索中 `checkLive(current, liveWorldRevision, livePolicyHash)`：代次不匹配/`worldRevision` 变/策略哈希变 → `STALE`（018）并中止；`Generation` 由 P012 `GenerationSource.current()` 读取；P027 侧迟到结果按 `RTS-RUN-005`/`RTS-ASYNC-004` 丢弃，不应用、不改状态、不建预留；`STALE` 不伪装成缺料/预算耗尽。
- **取消**：`cancelToken` 来自 P012 `CancelSource.token()`（P064 `cancel(id)` 触发 `CancelSource.cancel()`）；协作式，不中断线程、不回滚已确认结果、不写预留/世界；`CANCELLED`（017）`stages`/`shortages` 为空、不可执行、重复取消幂等；取消与预算同时命中时按检查点顺序取 `CANCELLED`；`PlanAttempt.finalStatus(proposed)`：已取消→`CANCELLED`；已过期→`STALE`；预算终态→`BUDGET_EXHAUSTED`；unsupported→`UNSUPPORTED`；否则保留 `proposed`（`READY/NO_SOLUTION/WAITING_FOR_SELECTION` 等由 P057/P064 给出）。
- **提交复算**：`PlanService.submit(latestRequest, previewId)`（P064）必须以最新请求完整重跑 P057 得 `recomputed`（新 `PlanId`、`previewOf=previewId`、`generation/worldRevision` 取 latest），**不得复用预览阶段/旧数量/旧哈希**；`SubmitRecomputer.evaluate`：① 预检 `recomputed.id!=preview.id`、`recomputed.previewOf==preview.id`、`generation/worldRevision` 等于 latest，违者 `STALE/018`；② `latest` 本身过期（generation/worldRevision/policyHash 与 live 不符）→ `STALE/018`；③ `recomputed.status!=READY` → `STALE/018`（`executable=false`，保留其底层 `016/017/002/001` 原因，不执行、不建预留）；④ `READY` 时按值比较 `goal/stages/edges/consumed/batches/requiredPorts`：有变化 → `changedRouteOrQuantity=true`、`code=RTS-PLAN-006`、`status=READY`（新计划可执行，`006` 记入诊断/回执）；无变化 → `code=""`、`READY`。旧预览提交后失效，不可再执行；旧预览 `Plan.previewOf` 不参与新计划执行。
- **错误/并发/拒绝半对象**：`001`/`002` 输入未知/不支持，`006` 复算变化，`016` 预算耗尽，`017` 取消，`018` 过期/不可执行/哈希不符；`BUDGET_EXHAUSTED` 不得报缺料或 `NO_SOLUTION`；`STALE` 不得复用旧阶段；构造/入参非法抛 `IllegalArgumentException` 带稳定码；`PlanBudgetGuard`/`PlanAttempt` 单次尝试内单线程使用（P027 worker 线程内），不共享给其他 attempt；无静态可变/日志/IO。

## 6. 算法预置（预算/取消/代次/过期/提交复算）
1. **预算检查点**：`checkpoint` 依次判取消 → 时间 → 节点 → 深度 → 阶段 → 候选 → 替代；`beginNode(depth,nodeKey)` 先做取消/时间/节点判定，成功 `tryConsume(1)` 后 `nodesVisited++` 再判 `depth>maxDepth`（root depth=0）；任一失败写终态并返回；之后调用恒返回同一 outcome；`snapshot()` 返回只读计数（`nodesVisited/nodesLimit/depthReached/depthLimit/stagesBuilt/stagesLimit/elapsedMillis/millisLimit/candidates/alternatives/outcome`）。
2. **上限语义**：`maxNodes` 为成功展开节点总数上限；`maxDepth` 为最大节点深度（0 仅根）；`maxStages` 为已装配阶段上限；`maxCandidatesPerNode` 为单节点候选数上限；`maxAlternativesPerIngredient` 为单替代槽展开数上限；超限一律 `BUDGET_EXHAUSTED`，不截断后继续、不返回半计划、不把“未算完”当缺料；`Plan.stages`/`shortages` 置空，`diagnostics` 记 `016`（文案由 UI 映射“未算完/仍在计算”）。
3. **取消**：每检查点首查 `CancelToken`；取消后立即终态 `CANCELLED`（017），不再扣节点/时间；`cancel()` 幂等；取消与预算/过期同点命中时：取消→`CANCELLED`；仅取消 token 由 P064 的 `CancelSource` 管理，P062 不自建取消源/不中断线程。
4. **增量展开**：`frontier.poll()` 取最小（`Comparator` 由 P061 成本/tie-break 提供，`sequence` 递增稳定破平）；对每个节点：`beginNode` → `checkCandidates` → 逐个候选 `checkAlternatives` → 展开子节点 `push`；每装配一阶段前 `checkStages`；节点/候选/替代计数与 frontier 同步；中止即 `clear()`；重复状态由 P057 去重（P062 不实现求解闭包）；部分结果不写入 `Plan`、不建预留、不交执行。
5. **代次/过期**：`start` 预检最新代次/`worldRevision`/`Observation`/`catalog`；`checkLive` 在节点/阶段/提交检查点复核；`Generation` 比较用 `matches/equals`（P012）；`worldRevision` 取自 `Request` 与 live 供给；`policyHash` 取自 P061 `PlanHashes.policyHash(policy,budget)`；任一不符 → `STALE`（018），不再展开，P027 迟到结果丢弃（`RTS-RUN-005`/`RTS-ASYNC-004`）；`NO_SOLUTION` 只能在未中止且搜索穷尽时产生。
6. **提交复算**：`submit` 必须新算 `recomputed`（新 `PlanId`、`previewOf=previewId`）；`evaluate` 先校验新 id/`previewOf`/latest 代次与 live 一致，再要求 `recomputed.status==READY`；否则 `STALE/018`、不执行、不建预留（底层 `016/017/002/001` 原因保留）；`READY` 时按值比较阶段/边/数量：变化记 `006`（新计划仍 READY、可执行），无变化 `code=""`；预览阶段/旧数量永不复用；路线/数量“已变化”以 `PlanHashes.diff` 与阶段/边值比较为准，不以 `elapsedMillis`/节点数/诊断文案差异判变化。
7. **状态与错误映射**：`BUDGET_EXHAUSTED`（016，不静默缺料）、`CANCELLED`（017）、`STALE`（018，旧预览/过期/复算不可执行/哈希不符）、`UNSUPPORTED`（001/002，未知/不支持）、`READY`（唯一可执行）、`NO_SOLUTION`（穷尽证明，P063）；`finalStatus` 不把中止状态改写为 `NO_SOLUTION`/`READY`，不把 `WAITING_FOR_SELECTION` 当缺料；错误码只复用 C04/P012/P027 既有码。

## 7. 边界表（12 条，每条至少 1 个纯测试）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | `maxNodes=0` 或极小（如 1） | `BUDGET_EXHAUSTED`（016）；`stages`/`shortages` 为空；不报缺料、不执行 | `PlanBudgetCancelTest` |
| 2 | `maxDepth=0` 且需展开子节点 | 仅根可用；展开 depth=1 → `016`；不返回半阶段 | `PlanBudgetCancelTest` |
| 3 | `FakeClock` 推进使 `elapsedMillis>=maxMillis` | 下一检查点 `016` 并停止；不等线程/不读墙钟 | `PlanBudgetCancelTest` |
| 4 | 超 `maxStages`/`maxCandidatesPerNode`/`maxAlternativesPerIngredient` | 均 `016`；部分节点/阶段丢弃；incomplete 不写成缺料 | `IncrementalExpandTest` |
| 5 | 搜索中 `CancelSource.cancel()` | 下一检查点 `CANCELLED`（017）；无 stages/shortages；重复取消幂等 | `PlanBudgetCancelTest` |
| 6 | 取消与预算耗尽同点命中 | 固定顺序取 `CANCELLED`；不报 `016` | `PlanBudgetCancelTest` |
| 7 | 搜索中 `GenerationSource.advance()` 或 `worldRevision` 变化 | `STALE`（018）；停止展开；迟到结果按 `RTS-RUN-005`/`RTS-ASYNC-004` 丢弃；无预留/执行 | `GenerationStaleTest` |
| 8 | 预览后库存/站点/端口变化再 `submit`，路线/数量改变 | 以 latest 复算、新 `PlanId`、`previewOf=previewId`、`READY`+`006`；不复用预览阶段/旧数量 | `SubmitRecomputeTest` |
| 9 | 复算结果 `NO_SOLUTION`/`BUDGET_EXHAUSTED`/`CANCELLED`/`UNSUPPORTED` | 提交判定 `STALE`（018）、`executable=false`；保留底层原因；不执行、不建预留 | `SubmitRecomputeTest` |
| 10 | 提交传入未复算的预览（同 `PlanId`/`previewOf` 不符/旧代次） | 拒绝：`STALE`（018）；不得复用预览阶段或旧数量；旧预览不再可执行 | `SubmitRecomputeTest` |
| 11 | `Observation=UNKNOWN`/catalog 不可用/请求代次旧于 live | `UNSUPPORTED`（001/002）或 `STALE`（018）；不填 0、不搜索、不报缺料 | `GenerationStaleTest` |
| 12 | 同输入/预算/`FakeClock`/取消状态重复运行；改 `elapsedMillis`/`nodesVisited` | 同 outcome/stages；`planHash` 不含耗时/节点数；无墙钟/HashMap 迭代序影响 | `PlanBudgetCancelTest` |

## 8. 施工步骤
1. 从含 P027/P012/P057 的最新 `rewrite-v2` 拉 `pkg/P062-planner-budget`；核对 C04 §4/§6/§7、C01 §3/§4、P012/P027 公开面；缺 `rtsCore` 编译依赖或 `AsyncTaskService/Budget/CancelToken` 不符 → `BLOCKED(P062, P001/P027)`，不改 build/不复制。
2. 先写 `BudgetOutcome`/`BudgetCheckpoint`/`BudgetSnapshot`/`PlanBudgetGuard`（固定检查点顺序）与 `PlanBudgetCancelTest`；再写 `IncrementalFrontier`/`PlanAttempt`/`GenerationVerdict` 与 `IncrementalExpandTest`/`GenerationStaleTest`；最后写 `SubmitVerdict`/`SubmitRecomputer` 与 `SubmitRecomputeTest`；`BudgetCodes` 只放已有码。
3. 逐条覆盖 §7 与 C04 §7 #1/#15/#16/#17；黄金向量 `P16–P19` 及预算/取消项用 P013 `FakeClock`/手动 `CancelSource`/`GenerationSource` 驱动；不依赖真实线程/墙钟。
4. 运行 §9；确认无 MC/旧包 import、无新线程/时钟/取消源/API 类型；PR 写检查点顺序、预算映射、代次/取消/提交复算规则、测试输出、未实机、与 P027/P057/P064 接缝；只改写集内文件。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.PlanBudgetCancelTest" --tests "com.gtnhrts.rts.test.autocore.plan.IncrementalExpandTest" --tests "com.gtnhrts.rts.test.autocore.plan.GenerationStaleTest" --tests "com.gtnhrts.rts.test.autocore.plan.SubmitRecomputeTest" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 三条 `BUILD SUCCESSFUL`；4 个测试类全部通过、失败 0；`rtsPureTest` classpath 无 MC；`autocore.plan.budget` 无 Forge/MC/Gson/旧 `com.gtnhrts.*` import；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。**未实机**：异步线程/主线程应用由 P014/P027 实机或集成测试验证，本包不写“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P062-planner-budget`（从含 P012/P027/P057 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-plan-budget): add guard checkpoints, incremental frontier, stale and submit recompute`、`test(r2-plan-budget): cover budget exhaustion, cancel, stale and submit recompute`；不 force push、不自行合并。
- PR 标题 `[P062] 预算、取消、增量展开、过期与提交复算`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；正文按 `04` §5.2：写集/文件数、检查点顺序与预算映射、取消/代次/迟到结果、提交复算判定与 `006/018`、不误报缺料证据、测试输出、未实机、偏离/未解决、与 P027/P057/P063/P064 接缝。

## 11. 红线与回执
- 红线：只写 §3；不改 API/C04/C01/P005/P012/P027/P057/P063/P064/构建/CI/旧代码；不新增错误码/预算字段/状态/时钟/线程/取消源/异步服务；不读世界/UI/未来产出/NBT/文件；不建预留/收据/任务；不把 `BUDGET_EXHAUSTED`/`CANCELLED`/`STALE`/`UNSUPPORTED` 当缺料、空或成功；不执行非 `READY`/已过期/取消计划；不复用预览阶段/旧数量；不用墙钟/随机/HashMap 迭代序判结果；不写团队/服务端。
- 回执（`04` §5.4）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`（缺 `rtsCore` 依赖/P027 或 P057 入口 → `BLOCKED` + `NEED_SHARED_CHANGE`）；实际文件与 §3 对照；命令/通过数；未实机；偏离/未解决；给后继：P057 用 `PlanBudgetGuard`/`IncrementalFrontier`/`PlanAttempt.finalStatus`，P063 在未中止时出证明，P064 用 `SubmitRecomputer` 判 `006/018` 并在复算通过后由 C05 建预留；P027 侧预算耗尽按 `RTS-RUN-002`/`016` 显示“未算完”，不报缺料。
