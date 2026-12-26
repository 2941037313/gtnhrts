# P064 · plan-service（计划服务：预览、提交复算、手选状态）— 交接收口

- 状态：**DONE_WITH_CAVEAT · NEED_SHARED_CHANGE(P062/P064 recompute adapter语义协同、真实PlanSnapshotSource/宿主服务注入、tick/P026/P010装配) · 已合入本地 `rewrite-v2` @ `2afb5848`**（最终clean分支 `pkg/P064-plan-service @ e1b3b281`，基97206f33；提交 `a4eefbdf` feat（8纯生产+6适配生产）/`e2dedf5d` test（纯3类24+r2 1类5）/`6260afbc` merge972/`e1b3b281` docs；2026-12-26 15:09 总控复核合入；最新含P049/P123/P129等122包主线 fresh ASCII镜像实际 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL2m19s，**2499 PASSED/0 FAILED** = 纯1296（既有1272+P06424：PlanHashDeterminismTest3/PlanSessionStateTest10/PlanSubmitRecomputeTest11；302套件bad0）+ r2Test1203（既有1198+PlanServiceContractTest5；全部bad0；P016 ArchUnit/语言/源规则全绿）；与年糕旧基2499一致无回归。相对97206f33 19路径全新增仅P064=autocore.plan.service8生产（package-info/PlanDiff/PlanHashCanonicalizer/PlanRevisionGuard/PlanServiceEngine/PlanSession/PlanSessionStore/PlanValidation）+automation.plan6生产（package-info/PlanEventPublisher/PlanRequestFactory/PlanServiceAdapter/PlanServiceRegistration/PlanSnapshotSource）+rtsPureTest3类24+src/test PlanServiceContractTest5+交接；**原文§3确为8纯生产非派工摘要9，未造第9文件不计偏离**；无API/C04/P057/P062/P063/P026/P027/build/CI/旧码/他包修改。**实现**：复用真实P057 PlanCoreSolver+P062 PlanBudgetGuard/PlanAttempt/SubmitRecomputer+P061 PlanHashes（Canonicalizer全委托含Diff）+P063 ShortageProofBuilder，无平行求解/哈希/证明；四方法状态机/手动无pin WAITING/可行pin READY/不可行pin NO_SOLUTION+012+proof/空配方EXHAUSTED NO_SOLUTION003/未知obs UNSUPPORTED001无shortage/预算截断016空stages+shortages/预览后库存策略预算世界代次复算006 route|quantity|routes/不同步复用/已消费STALE/非READY复算STALE保留根因/过期只读status不重算018/取消幂等017/求解中取消迟到丢弃/并发同预览submit仅一READY一STALE/超预算异常failclosed/完整R2注入快照/未知库存降UNKNOWN/P026事件+P010诊断/注册一次幂等。**重点caveat（接受并披露）**：①P062 `SubmitRecomputer.evaluate`既有前置要求preview与latest同inputHash/policyHash，与C04/P064允许latest新库存/策略/预算复算比较006存在口径冲突；P064内部仅在调用P062时构造**不返回/不存储/不暴露**的`comparisonPreview`（只把hash换成latest canonical哈希，保留旧route/quantities），让P062继续独占judge/diff权威；实际recomputed由latest真实求解得到，原preview仍用于消费/过期判定/诊断，不将合成preview当结果；若上游要求严格P062拒任一latest变化需P062/C04协同（NEED_SHARED_CHANGE(P062/P064)），本包未改P062。②`PlanSnapshotSource`为只读注入缝，真实库存/配方/站点/世界代次/策略读取与`PlanServiceRegistration`宿主服务注册未在本包接线，交P065/P110/P116/宿主装配，记NEED_SHARED_CHANGE；未注入不冒称真实可用。③事件真实tick未注入，adapter headless转发tick=0，可显式调PlanEventPublisher.publish(plan,tick)。④§9文字r2PureTest任务名不存在，实际任务rtsPureTest已跑未改build；无MC实机/未打包/无版本变更/无独立reviewer仅总控复核。
- 分支/worktree：`pkg/P064-plan-service` @ `.agents/worktrees/P064-plan-service`，从 `ca75f28b`（含 P063 代码 `0f2d9d50`）新建；提交 `a4eefbdf` feat、`e2dedf5d` test、`6260afbc` merge `rewrite-v2@97206f33`（仅把最新主线合入功能分支，未自行合入/推送 rewrite-v2）。
- 精确写集：严格按 P064 文档 §3 原文落盘（原文为 **8 纯 + 6 适配 + 3 纯测 + 1 r2 测**，派工摘要写「9 纯」与原文有 1 个计数差，未另造第 9 个文件）：
  - `src/rtsAutoCore/.../autocore/plan/service/` 8：`package-info`、`PlanServiceEngine`、`PlanSession`、`PlanSessionStore`、`PlanValidation`、`PlanDiff`、`PlanHashCanonicalizer`、`PlanRevisionGuard`。
  - `src/rtsAutomation/.../automation/plan/` 6：`package-info`、`PlanServiceAdapter`、`PlanRequestFactory`、`PlanSnapshotSource`、`PlanEventPublisher`、`PlanServiceRegistration`。
  - 测试：`src/rtsPureTest/.../test/autocore/plan/service/` 3 类 24 测 + `src/test/.../automation/plan/PlanServiceContractTest` 1 类 5 测，共 29 测。
  - 仅新增上述 18 源码/测试文件 + 本 handoff；未改 API/C04/C05/C01/C09、P057–P063、P026/P010 实现、build/CI/旧码/他包/版本/JAR。
- fresh 验证（`%TEMP%\gtnhrts-p087-ascii` 纯 ASCII 镜像，`JAVA_HOME=JDK25`、离线、`--no-watch-fs`）：
  - 定向：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.service.*" r2Test --tests "com.gtnhrts.rts.automation.plan.*" --offline --console=plain --no-watch-fs` → `BUILD SUCCESSFUL in 21s`，**29/29**（24 纯 + 5 R2，0 fail/err/skip）。
  - 整树：在 merge 最新主线 `97206f33` 的 `6260afbc` 同步镜像跑 `.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → `BUILD SUCCESSFUL in 2m 34s`（退出 0）。XML 汇总：`rtsPureTest` **1296/0/0/0**（302 XML 文件），`r2Test` **1203/0/0/0**（258 XML 文件），合计 **2499 PASSED / 0 FAILED / 0 ERROR / 0 SKIPPED**。P064 自身套件：`PlanHashDeterminismTest` 3、`PlanSessionStateTest` 10、`PlanSubmitRecomputeTest` 11、`PlanServiceContractTest` 5，均 0 fail/err/skip。
  - 文档 §9 写的 `r2PureTest` 在本仓库不存在同名任务；实际纯任务名是 `rtsPureTest`（`r2Check` 依赖它）。未修改 build 脚本来迎合文档笔误。
  - `git diff --cached --check` 退出 0。无打包/安装/版本递增，无真实客户端/服务端/窗口/容器/世界写入。

## 实现与契约对齐

- **四方法/状态**：`PlanServiceEngine implements api.plan.PlanService`（`preview/submit/status/cancel`），未改 API。会话仅内存；`REQUESTED→PLANNING→READY/NO_SOLUTION/BUDGET_EXHAUSTED/CANCELLED/UNSUPPORTED/WAITING_FOR_SELECTION` 与 `READY→STALE` 由 `PlanSession` + CAS/互斥流转；`PlanId` 是本引擎生成的唯一不透明 id（UUID+单调序号），永不复用且不参与哈希。`status` 只读、对未知 `PlanId` 返回 `STALE`，不自动重算；`cancel` 幂等、终态无副作用。
- **复用 P057–P063（无平行求解/哈希/证明）**：默认 planner 调真实 `PlanCoreSolver.solve`；预算/代次/取消/政策哈希用真实 `PlanAttempt` + `PlanBudgetGuard`（通过 `PlanCoreHooks.guard()` 接入 solver）；诊断与缺料证明只用真实 `ShortageProofBuilder` + `DiagnosticText`；`PlanHashCanonicalizer` 只委托 `PlanHashes`（`inputHash` 不含 policy/budget，`policyHash` 含 policy+budget，`planHash` 含 status/goal/generation/worldRevision/inputHash/policyHash/stages/edges/base/shortages/diagnostics，排除 id/previewOf/nodes/elapsed）；`SubmitRecomputer.evaluate` 作提交判定/差异权威。`PlanDiff` 只把已由 P062 判定的值差异归类成冻结错误码 `RTS-PLAN-006` 的 `args.changed`（`route`、`quantity`、`route|quantity`；预览非 READY→复算 READY 记 `routes`），不再造哈希或求解。
- **只读预览/最新请求复算**：`preview` 不写世界/库存/队列/预留、不落盘；READY 才有 stages，NO_SOLUTION 才有 shortages（且必须 P063 完整权威 proof）；BUDGET_EXHAUSTED/TRUNCATED → `RTS-PLAN-016` 空 stages/shortages；UNKNOWN/ESTIMATED observation → `UNSUPPORTED` + `RTS-PLAN-001`（无 007/零填充）；真实空配方 solver 穷尽 → `NO_SOLUTION` + `RTS-PLAN-003` 证明；手工 `MANUAL_TREE` 无 pin → `WAITING_FOR_SELECTION` 空 stages/shortages；可行 pin → 真实 solver READY；不可行 pin → `NO_SOLUTION` + `RTS-PLAN-012` + proof。`submit(latest, previewId)` 必用 latest 全量重算新 `PlanId`、`previewOf=previewId`，消费预览为 STALE；覆盖库存/批数/配方/策略/预算/世界代次变更；复算非 READY（BUDGET/TRUNCATED/WAITING/UNSUPPORTED/NO_SOLUTION）或最新代次/世界回退、预览过期/未知/已消费、live revision 已前进均 `STALE`/`RTS-PLAN-018` 且不返回旧 stages/shortages；最新 observation 未知在启动复算前直接 `UNSUPPORTED`/`001`。失败保留根因诊断（如 016/003/002）并追加 018。
- **P062 适配说明（请终审重点看）**：P062 `SubmitRecomputer.evaluate` 的既有前置校验要求 preview 与 latest 共享同一 `inputHash/policyHash`；而 P064/C04 §5/§6 要求 submit 接受**更新**的 latest 快照/策略/预算并全量复算和比较 006。为同时满足两者，引擎仅在调用 P062 时构造一个**内部、不返回不存储**的 `comparisonPreview`：保留原预览的 status/goal/stages/edges/baseResources，仅把 hash 字段换成 latest 的 canonical 哈希并重算其 planHash。这样 P062 仍独占判 executable/STALE/diff 的权威；原预览对象、诊断 006 的 `changed` 归类、消费与陈旧判定仍基于原预览。无新 API/状态/哈希/证明实现；若总控认为 P062 必须拒绝任何 latest 快照变化，则需要上游正式协调 C04/P062 口径，本包不私改 P062。
- **并发/迟到**：会话按 PlanId 同步与 CAS；`cancel` 在 `PLANNING`/求解中置取消，迟到 READY 被丢弃为 `CANCELLED`/`RTS-PLAN-017` 空 stages/shortages；`submit` 求解中取消 preview 或新 PlanId 同样 CANCELLED 017；同一 preview 并发提交仅一个 READY（CAS 消费），其余 STALE 018 且不再次调 planner；取消/失败/异常不落 ready、不半写。
- **自相矛盾/超预算/异常 fail-closed**：planner 返回 READY 但节点/耗时/阶段数超预算、返回 null、抛异常、最终 PlanValidation 不通过 → 不返回 READY，按 `BUDGET_EXHAUSTED`/`RTS-PLAN-016`（或取消 017）关闭且不泄漏异常文本/秘密、不产短缺。
- **适配层 6 文件**：`PlanSnapshotSource` 只接收注入的只读快照（confirmedStock/observation/catalog/stations/topology/policy/budget）；`PlanRequestFactory` 当 `confirmedStockKnown=false` 或 observation 未知时把 effective confidence 降为 `UNKNOWN`、保留空库存让 P057 报 001，绝不以 0 猜库存；新鲜请求 ID 只由适配器生成，不参与哈希。`PlanEventPublisher` 仅发布有界 planId/status/generation/worldRevision/stages/shortages/code 到 P026 `DomainEventBus`（`EventTopics.PLAN`）并把各 `PlanDiagnostic` 转 `DiagnosticEvent` 到注入的 `DiagnosticSink`，bus 关闭/sink 异常隔离，不令计划失败或泄漏 args/秘密。`PlanServiceAdapter` 委托引擎、暴露 `latestRequest/previewLatest` 便捷装配（源不可用返回 Optional.empty，不猜快照）；`PlanServiceRegistration` 提供单次发布 port（重复注册返回 false、失败可重试）。未自动安装到宿主服务注册表。

## P064 §7 / C04 §7 映射（第 13–18 条）

| §7 行 | 覆盖测试（P064 自身） |
|---:|---|
| 1 两次预览只读同 hash 异 id | `PlanHashDeterminismTest.identical...`、`PlanSessionStateTest.previewReturns...` |
| 2 预览后库存/路由/数量/策略变化再 submit | `PlanSubmitRecomputeTest.submitUsesLatest...`、`policyOrBudgetChange...`；P062 bridge |
| 3 复算不可执行 → STALE 018 保留根因空 proof | `PlanSubmitRecomputeTest.recomputeNonReady...` |
| 4 同预览二次/未知/已消费 submit | `PlanSubmitRecomputeTest.reusedOrUnknown...` |
| 5 求解中/READY cancel、迟到丢弃、幂等 | `PlanSessionStateTest.cancelReady...`、`cancelWhilePlanning...`、`PlanSubmitRecomputeTest.cancelDuringSubmit...` |
| 6 READY 后代次/revision 变化 → STALE 018 | `PlanSessionStateTest.statusExpiry...`、`PlanSubmitRecomputeTest.olderLatestOrAdvanced...` |
| 7 observation UNKNOWN / 库存不完整 → UNSUPPORTED 001 无 shortage | `PlanSessionStateTest.unknownOrEstimated...`、`PlanSubmitRecomputeTest.unknownLatest...`、`PlanServiceContractTest.unknownOrUnavailable...` |
| 8 预算/超时/截断 → BUDGET_EXHAUSTED 016 空 | `PlanSessionStateTest.budgetAndTruncated...`、`PlanSubmitRecomputeTest.overBudgetThrowing...` |
| 9 MANUAL_TREE 无 pin / 有效 pin / 不可行 pin | `PlanSessionStateTest.manualWithoutPins...`、`infeasibleManualPin...` |
| 10 策略/预算变化 policyHash 最新复算 | `PlanHashDeterminismTest.inputHash...`、`PlanSubmitRecomputeTest.policyOrBudgetChange...` |
| 11 未知 PlanId status/cancel；迟到旧代次 | `PlanSessionStateTest.cancelReady...`、`cancelWhilePlanning...`；`PlanSubmitRecomputeTest` 并发/取消 |
| 12 自相矛盾/超预算 fail-closed | `PlanSubmitRecomputeTest.overBudgetThrowing...` |
| C04 13 未确认供给侧不进入现货 | `PlanRequestFactory` only confirmedStockKnown=true; `PlanServiceContractTest.unknownOrUnavailable...`; 没有 SupplyClaim/probability 输入 |
| C04 14 共享端口仅显式拓扑 | `PlanSnapshotSource` 原样传递 topology（不推断邻接）；端口冲突求解本身仍由 P057 既有测覆盖，本包不改不重造 |
| C04 15 预算耗尽/截断无缺料结论 | 同 §7 行 8 测试；真实 solver 无路线对照 `PlanSessionStateTest.realExhausted...` |
| C04 16 取消/代次/旧结果到达 | §7 行 5/6/11 测试 |
| C04 17 预览后最新快照复算/006/不可执行 STALE | §7 行 2/3 测试与 P062 bridge 说明 |
| C04 18 同输入/策略同 planHash/阶段顺序 | `PlanHashDeterminismTest` 3 测；`PlanSubmitRecomputeTest.policyOrBudgetChange...` |

## 验证命令与证据

```powershell
# fresh ASCII mirror (%TEMP%\gtnhrts-p087-ascii), JDK 25, GRADLE_USER_HOME 本地干净 home
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.plan.service.*" `
  r2Test --tests "com.gtnhrts.rts.automation.plan.*" --offline --console=plain --no-watch-fs
.\gradlew.bat r2Check --offline --console=plain --no-watch-fs
```

- 定向 log：`%TEMP%\p064-target-3.log`，`BUILD SUCCESSFUL in 21s`，`rtsPureTest` 24/24、`r2Test` 5/5。
- 整树 log：`%TEMP%\p064-r2check-1.log`，`BUILD SUCCESSFUL in 2m 34s`；P064 合并 mainline 后无任何失败/跳过。
- 写集检查：`git diff --name-only 97206f33..HEAD` 仅上述 18 文件（handoff 另计；合并提交前一版 `6260afbc` diff 已核）；`git diff --cached --check` 通过；纯生产目录扫描无 MC/Forge/Gson/java.io/nio/net/time/Random/System.currentTimeMillis/nanoTime/main 引用。

## Caveats / 未解决与后续接缝

1. **DONE_WITH_CAVEAT / NEED_SHARED_CHANGE（宿主接线）**：本包只提供只读 `PlanSnapshotSource` 注入缝，不含真实世界/库存/站点/配方/网络/配置来源组装，也没有把 `PlanServiceRegistration` 自动注册进模块/服务注册表；真机/新 UI/任务触发及 P026/P010 实机接线应由 P029/P031/P051–P055/P065/P110/P116 与宿主装配层完成。无真实 MC/Forge/GUI/世界/机器测试，按片内假快照/假时钟/假求解器/纯求解器验证；不冒充实机。
2. **事件 tick**：`PlanEventPublisher.publish(plan,tick)` 可传显式 tick；`PlanServiceAdapter` 当前没有注入游戏 tick 源，预览/提交后转发 P026 事件使用 `tick=0`（headless 确定性证据，不是世界时钟）；宿主接入时应确保使用实际 tick 或后续注入 tick 源，不改 API。
3. **P062 bridge**：见上；若终审要求严格禁止最新库存/策略变化的 submit（与 C04/P064 §7 行2/10 冲突），需上游协调 P062，不在本包私改。
4. 仅此分支，未自行合并/推送到 `rewrite-v2`；`PlanServiceAdapter`/`PlanServiceRegistration` 未接到真实宿主。P064 文档 §3 原文 8 纯与派工摘要「9 纯」差 1，按原文逐项完成并留证。

## 交付回执（供总控）

- 写集：8 纯生产 + 6 适配 + 3 纯测（24）+ 1 R2 测（5）+ 本 handoff；无越界。
- 验证：目标 29/29；整树 fresh **2499/0**（1296+1203），退出 0；分支 clean。
- API/契约偏差：无新增/修改 API 或 C04–C10；实现行为按 C04/P064，唯 P062 bridge 与宿主接线/事件 tick 已列 caveat。
