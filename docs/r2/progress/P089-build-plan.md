# P089 · build-plan（施工工单、阶段与材料生产衔接）— 交接收口

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P073 MaterialProductionBinding/真实P018 P017 P088宿主接线)**
- 分支/worktree：`pkg/P089-build-plan` @ `.agents/worktrees/P089-build-plan`；从 `9c777a48`（含 P071 代码 `f4611b68`，125包）新建；主线仍 `9c777a48` 无领先增量；提交 `67b283a5` feat、`5b2ed69f` test、`0cf75b20` fix、docs 提交见最终回执；未自行 merge/push `rewrite-v2`。
- 精确写集：严格按 §3 原文 **31 新增路径** + 本交接：
  - `src/rtsArchCore/.../archcore/build/plan/` **15**：`package-info`、`WorkOrderRequest`、`StagePolicy`、`StageKind`、`BuildStage`、`WorkOrder`、`WorkOrderIssue`、`MaterialGap`、`MaterialGapPlan`、`ProductionNeed`、`StageSplitter`、`MaterialGapPlanner`、`WorkOrderPlanner`、`WorkOrderHash`、`BuildTaskKinds`。
  - `src/rtsArchitect/.../architect/build/plan/` **8**：`package-info`、`BuildWorkOrderService`、`BuildWorkOrderContext`、`BuildWorkOrderRegistrar`、`MaterialProductionBinding`、`MaterialProductionLinker`、`WorkOrderRuntime`、`BuildWorkOrderRecovery`。
  - `src/rtsPureTest/.../test/archcore/build/plan/` **4 类 17 测**：`StageSplitTest`(5)、`MaterialGapPlanTest`(5)、`ProductionNeedTest`(3)、`WorkOrderDeterminismTest`(4)。
  - `src/test/.../architect/build/plan/` **2 类 10 测**：`BuildWorkOrderServiceTest`(5)、`MaterialProductionLinkTest`(5)。
  - `rtslang/{en_US,zh_CN}/architect.build.plan.lang` 各 **19** 同键 UTF-8 无 BOM，统一 `rts.architect.build.plan.*` 前缀（title/stage/material/claim/error 诊断说明，无 UI 新命令/服务端/团队）。
  - 无 API/C06/C04/C01/C02/P057/P064/P073/P081/P086/P087/P088/P090–092 源码、build/CI/旧码/他包/旧测试修改；未打包/未实机/未启动客户端。
- 验证（fresh ASCII 镜像 `%TEMP%\gtnhrts-p087-ascii`，JDK25/离线）：
  - 定向 `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.build.plan.*" r2Test --tests "com.gtnhrts.rts.architect.build.plan.*" --offline --console=plain --no-watch-fs`：**17/17 + 10/10 = 27/27**，0 fail/err/skip；`p089-target-5.log`。
  - 最终整树 fresh `.\gradlew.bat r2Check --offline --console=plain --no-watch-fs`（HEAD 代码 `0cf75b20`）：`BUILD SUCCESSFUL in 1m 3s`，退出0；`rtsPureTest` **1335/0/0/0**（315 XML），`r2Test` **1235/0/0/0**（263 XML），合计 **2570 PASSED / 0 FAILED / 0 ERROR / 0 SKIPPED**；P016 ArchUnit/语言/源规则全绿。相对 P071 后基线 2543，增量为 P089 17纯+10 R2。日志 `%TEMP%\p089-r2check-final.log`。
  - 纯/自动化生产静态扫描仅命中 `WorkOrderHash` 的 `java.nio.charset.StandardCharsets`（纯内存编码，无文件/网络），无 MC/AE2/旧代码/Gson/IO/线程/墙钟/Random/console/main；`git diff --cached --check` 通过。

## 纯层实现（`archcore.build.plan`）

- **`StagePolicy`/`StageKind`/`BuildStage`**：`defaults()=new StagePolicy(4096,true,true)`；`maxCellsPerStage>0`。`StageKind` 为阶段打开边界：每个依赖层首阶段 `DEPENDENCY`；同层换 region 为 `REGION`；同组同 region 因 `splitByPhase` 的 kind 边界或容量边界为 `PHASE`。stageId `s<index>-<KIND>-<regionToken>`，确保 token 化；同输入确定。
- **`StageSplitter`（唯一拆分/延后逻辑，`analyze` 供 WorkOrderPlanner，`split` 供外部）**：
  - 校验 step 索引从 0 连续且唯一、`dependsOn` 仅更小且存在；非法 DAG/越界引用 → stale=true、空 stages、all deferred、`RTS-BLD-035`(`invalid-dependencies`)，不抛半成品。
  - 维度（plan/site/projection）不一致另记 `RTS-BLD-015`；修订/投影 stale/planId/hash 空或与模型不等/非法 DAG → `RTS-BLD-035`，`stale=true`，stages 空，deferred=全部 step indices。非 stale 才拆阶段。
  - 按最长依赖路径得拓扑层；层内按 `cell.group`（空则 16×16 chunk key）分区，跨区单个 step 独组（`splitByRegion=false` 时单区合并 `all`，跨区仍独组）；组内按 step index 升序，同 `BuildStepKind` 连续（`splitByPhase`）累计 `cells.size()`，超过 `maxCellsPerStage` 仅在新 step 前断开，**永不拆 BuildStep/atomic**；跨层依赖 stage 只在更早 stage。
  - `ALREADY_MATCHED`/`KEEP`（由 P087 ProjectionStatus/动作映射）整步剔除，不占阶段不产料；含 `BLOCKED`/`OUT_OF_RANGE`/投影缺 cell 的 step 直接 deferred 并沿 dependsOn 传递全部依赖者，不产生部分阶段。非延后非全匹配 step 进入阶段；`blockedCells=0`（受阻 step 整体 deferred，不混入 active stage）。
  - 映射用真实 `ProjectionRules`/ProjectionCell.code：`PROTECTION_DENIED→RTS-BLD-017`、`PROTECTION_UNKNOWN→RTS-BLD-018`、`CHUNK_UNLOADED→RTS-BLD-016`、`CONFIG_UNREADABLE/OCCUPIED/TARGET_OCCUPIED/VERIFY_MISMATCH→032`、`CONFLICT→005`、`TARGET_STALE/CONFIG_MISMATCH→019`、`DIMENSION_MISMATCH→015`、`STALE_PLAN→035`、`MISSING_MATERIAL/STOCK_UNKNOWN→033`；`OUT_OF_RANGE` 在 P087 无专用 code，本包仅作延后并以实际 `RTS-BLD-032` 记录（不发明码/字符串推断原因）；缺失 model cell 记 035。issues 去重排序（code/stageIndex/target/detail）。
  - 阶段 `cellCount`=阶段内 BuildStep.cells 总数；`materialCost`=阶段内 step.materialCost 正量按 canonical key 汇总；`stage.dependsOn`=成员 step 依赖映射到的更早 stage indexes；全匹配/空 step 被剔除不占阶段。
- **`MaterialGapPlanner`/`MaterialGapPlan`/`MaterialGap`/`ProductionNeed`**：只读 `ProjectionModel.required/available/missing/materialKnown`，不重算/改 Plan、不扣库存。`known = materialKnown && !projection.stale()`；未知/过期返回 known=false、空 gaps/productionNeeds，保留模型三张表且不伪造料。已知时每个 `missing>0` 的 canonical key 恰一 `MaterialGap(key,required,available,missing,stageIndexes)` 与一 `ProductionNeed(key,missing,new Goal(key,missing),stageIndexes)`；`stageIndexes` 取该 key 在阶段 materialCost 中正量的 stages 升序；零缺料无 gap/need。记录构造校验 non-negative、missing==max(0,required-available)、一 key 一 need、need.amount==missing、Goal key/amount 相同、map 按 `ItemKey.canonical` 排序不可变。
- **`WorkOrderHash`**：`r2-build-order-v1|` 长度前缀（`len:value|`）规范串 + SHA-256 小写 hex。覆盖 `blueprintId/sourceHash/planId/planHash/worldRevision/dimension/anchorCell`、stages 全部字段、deferredSteps、required/available/missing、materialKnown、gaps、productionNeeds、structures（含 parts/roles/acceptedBlockIds/controller/pivot/mods 排序编码）；**不含 orderId/taskId/observedAtTick/orderHash 字段，也不含 issues/stale**。同输入同 hash，结构/阶段/缺料/凭证改变 hash。
- **`WorkOrder`/`WorkOrderIssue`/`WorkOrderRequest`/`BuildTaskKinds`**：记录字段按 §4；不可变副本/排序；orderId/taskId/orderHash 非空，plan/blueprint/source token 非 null（允许空值进入 stale 诊断）。`WorkOrderIssue` 仅稳定 `RTS-BLD-NNN` code、stageIndex>=-1、Optional target、无异常文本。`BuildTaskKinds.BUILD=TaskKind.of("architect.build")`、`TITLE_KEY="rts.architect.build.plan.title"`、参数键 `orderId/blueprintId/siteId/dimension/anchor/sourceHash`；anchor 为 `x,y,z` 解析/编码。
- **`WorkOrderPlanner.plan(orderId,taskId,request)`**：stale 时 stages 空、deferred 全部、保留模型材料表/恢复 known 标志，不产 gaps/needs；非 stale 由 StageSplitter+MaterialGapPlanner 产出完整不可变 WorkOrder；`materialKnown=false`（模型未知/过期）额外记 `033 stock-unknown`。先以 `pending` orderHash 构 draft 再以 `WorkOrderHash` 回填 hash。**`blueprintId` 取 `plan.sourceHash()`**（P081 BuildPlan 无单独 blueprintId 字段，见 caveat）。

## 适配层实现（`architect.build.plan`）

- **`WorkOrderRuntime`（注入只读缝）**：`plan(Blueprint,BuildSite,CancelToken)`、`projection(orderId,plan,site,tick)`、`replan(WorkOrder,tick)`、`planForRecovery(orderId,taskParams,tick)`、`tick()`。P089 不构造 `PlanRequest`、不调用 P064 `PlanService`/P057 求解器/BuildPlanner；真实 P081/P086/P087/P088/P147 由宿主注入；R2 fake runtime 返回真 `ProjectionRequest`，服务用真实 `ProjectionDeriver` 得模型。
- **`MaterialProductionBinding`**：P073/P065 所有绑定接口；`taskKind()/titleKey()/params(ProductionNeed,orderId)`，冻结键 `orderId/materialKey/materialAmount/goalKey/goalAmount`（后五加入 P089 参数集且 binding 冲突即 invalid/Blocked033）；P089 不硬编码真实生产 kind/driver。
- **`MaterialProductionLinker`**：
  - `ensureProduction(order,binding,tick)`：stale/无 needs 返回 `claimsOf`，不产新；每个 ProductionNeed 按 canonical key 一未结 `PENDING/AVAILABLE` claim（同 key 已存在则幂等）；无 binding 且需新建→`MaterialProductionBlockedException(code="RTS-BLD-033",detail="binding-missing")` 在创建任何 task/claim 之前抛出；已有 claim 的 LOST/RELEASED/CONSUMED 或 delivered/consumed 历史按 `deliveredAmount+consumedAmount` 计覆盖，避免重放；已交付/已消费不撤回；需要新建时创建 child task + `ledger.createClaim(parent=order.taskId, child, key, remainingAmount, tick)`（PENDING）→ `tasks.apply(child,START,revision)`。
  - 失败补偿：child create 被拒/异常→Blocked033 `child-create-rejected/failed`，无 claim；claim create 异常→取消 child（若活跃）并 Blocked033 `child-start-or-claim-failed`，无 claim；START 被拒/异常→尝试按剩余额 `releaseClaim` 回滚半建 claim 并取消 child，Blocked033；后续可重新建 link。child 任务失败/取消且 claim 未交付未消费→释放旧 claim 并重新建（新 child/新 claim，旧 claim RELEASED）；amount 改变且未交付未消费→释放旧 claim+取消 child→按新差额重建；部分交付/消费后金额变更不撤旧、少于新需→Blocked033 `claim-delivered-short`，多余不重复建。补偿清理异常最佳努力并保留原失败，不吞成成功；不调用 `deliverClaim/markLoaded/confirm/loseClaim`。
  - `consumeClaims(order, keys,tick)`：仅 `ClaimState.AVAILABLE && deliveredAmount>0` 才调用 `ledger.consumeClaim(claimId, deliveredAmount,tick)`；PENDING/UNAVAILABLE/无交付不调；重复调用 delivered=0 不再调；支持分次到货逐次消费（部分消费后 state 仍 AVAILABLE，全量 consumed 后 CONSUMED）；返回消耗后的 claims 排序。
  - `releaseClaims(order,reason,tick)`：仅 `PENDING/AVAILABLE && deliveredAmount==0 && consumedAmount==0` 调用 `ledger.releaseClaim(claimId, amount-consumed, reason,tick)` 并取消非终态 child；已有 delivered/consumed/CONSUMED/RELEASED/LOST 跳过（不撤回）；重复释放不再调用；取消失败→Blocked033 `child-cancel-failed`。
  - `claimsOf(order)` 从真实 `ReservationLedger.claimsOfParent(order.taskId)` 读并按 key canonical/claimId canonical 排序，不建副本账本/不缓存状态；异常/缺失 child 保守（不伪造交付）。
- **`BuildWorkOrderService`**（内存实例、无持久化；`implements ProjectionRenderSource`）：
  - `create(BuildContext)`：经 runtime 取最新 plan+projection 并真实 derive，纯 planner 后用临时 TaskId 构候选（orderHash 不含 taskId）；同 orderId 已存在则重算候选并比较 planHash/orderHash，完全一致返回既有（不建新任务），不同→`WorkOrderConflictException code RTS-BLD-035`；新订单先验 plan/source/hash/blueprint token 非空（否则035），以 `TaskService.create(TaskSpec(BUILD,TITLE_KEY,parent,六参数))` 建 **DRAFT** build task，返回 taskId 为实际 id 的 WorkOrder（orderHash 不含 taskId，hash/字段一致）。TaskService拒绝→`WorkOrderConflictException(CODE RTS-BLD-032)` 且不登记。成功登记 entries/currentModel；不发 claim、不 START build task、不执行任何世界/放置/生产。
  - `find/findByPlan/replan/reevaluate/restore/discard/currentModel`：`findByPlan` 当前/被取代 stale 均可查；`reevaluate(orderId)` 取同 plan 新 projection+derive+重算，保留 planId/planHash/taskId，更新当前成员工单与 currentModel，不新建任务；`replan(orderId|WorkOrder)` 调 runtime.replan 必须返回新 planId/planHash 且不是已 superseded plan；用新 plan/window/rev 重算，旧 plan 存 supersededByPlan 的 stale 工单（空 stages、全 deferred、issues 加 `035 superseded-by:<newPlanId>`），新工单换新 orderHash；若注入 binding 则 `linker.ensureProduction` 按新 need 对账（变更差额释放重建/已交付消费不重放）。`reevaluate` 不自动调 linker（由 P090 ensureProduction/releaseClaims 决定）。`restore(orderId,taskParams)`：严格解析 BuildWorkOrderRecovery 六参数；内存没有则 `runtime.planForRecovery` 新 plan+用 TaskService.list(kind=BUILD)+params.orderId 查既有 build task（不新建任务），以恢复参数重建 synthetic site/projection/新 WorkOrder（新 planId/planHash/orderHash，不恢复旧计划）；内存仍在则幂等返回既有。`discard(orderId)` 只清服务内登记/current 映射，**不删任务/claim/世界**。`currentModel()` 最近一次 create/reevaluate/replan/restore 的模型；无单 `Optional.empty()`，discard 后更新/清空。
  - `ensureProduction/consumeClaims/releaseClaims/claimsOf` 委托 linker；每次取 runtime.tick（非负检查），不读墙钟/随机。
- **`BuildWorkOrderRegistrar`**：通过冻结 `RtsContext.services().find(TaskService/ReservationLedger)` 取宿主服务，构造内存 service；best-effort 调 `register` 注册 `BuildWorkOrderService/WorkOrderRuntime/MaterialProductionBinding/ProjectionRenderSource`（不改 `ServiceRegistry` 实现/不建 Module/线程/命令）。宿主缺 TaskService/Ledger→`IllegalStateException("RTS-MOD-010 ...")`；注册拒绝/重复被捕获，仍返回内存 service 供直接使用，边界留宿主处理。

## 边界映射与测试

| P089 §7 边界 | 覆盖（测试/实现） |
|---|---|
| 1 阶段按层/区/kind/maxCells，不拆 step | `StageSplitTest.dependencyRegionsKindsAndCapacity...`、`maxCellsSplitsBetweenStepsButNeverInsideAStepEvenWhenAtomic`、`allMatched...` |
| 2 blocked/out-of-range/stale/dim/未知证据映射 032/017/018/016/035/015 | `StageSplitTest.blockedAndOutOfRange...`（017/016/032+传递）、`staleDimensionMismatch...`（035/015+invalid DAG）；`MaterialGapPlanTest.unknownMaterial...`(033)、`ProductionNeed...` |
| 3 ALREADY_MATCHED/KEEP 整步不计料不执行 | `StageSplitTest.allMatchedAndKeepStepsAreExcludedButMixedStepsRemainStages` |
| 4 materialKnown=false 不产 need，未知不猜0，033 | `MaterialGapPlanTest.unknownMaterialNeverInventsGaps...`断言 gaps/needs 空、映射保留、issue033；`staleProjection...` |
| 5 每缺料 key 一个 Goal/amount=missing/ProductionNeed | `ProductionNeedTest.oneOrderedNeed...`、`MaterialGapPlanTest.knownProjection...`、`WorkOrderDeterminismTest` 材料变化 |
| 6 同输入确定性/hash 字段/顺序/无orderId-taskId-tick | `WorkOrderDeterminismTest` 全部4测、`StageSplitTest` stage顺序/hash |
| 7 ensureProduction 幂等 PENDING claim+child+params，缺binding033 | `MaterialProductionLinkTest.missingBinding...`（零child零claim）、`ensureProductionCreates...`、service测试create六参数与DRAFT |
| 8 claim/START失败补偿清理不半建 | `MaterialProductionLinkTest.failedClaimOrStartCompensates...`（claim失败cancel child；START失败release claim+cancel child；重新ensure成功） |
| 9 partial/已交/已消费计量不重放，release不撤已交付/消费 | `MaterialProductionLinkTest.onlyAvailableDelivered...`、`failedChildReopensAndReleaseNeverRetracts...` |
| 10 replan差额释放重建/restore新plan/discard仅内存 | `BuildWorkOrderServiceTest.replanCreatesNewIdentity...`（旧PENDING释放+child取消+新claim差额）、`restoreUsesFreshRecoveryPlan...`、`reevaluate...`、`discard` |
| 11 registrar/服务不建模块/任务驱动，TaskService 真实接口注入 | `BuildWorkOrderServiceTest.registrarInstalls...`（fake registry 记录4类型、内存 currentModel 空）；`FakeTasks/FakeClaimsLedger`实现真实 P018/P017 接口 |
| 12 禁止世界/库存/预留写入/BE/NBT/执行/调 PlanService | 静态扫描+所有代码无对应写方法；`BuildWorkOrderServiceTest.reevaluate...` 断言 runtime.plan 调用不增、tasks.create不增；linker无 deliver/markLoaded/confirm 调用（fake计数 deliverCalls在linker不增） |

## 验证命令与证据

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.build.plan.*" `
  r2Test --tests "com.gtnhrts.rts.architect.build.plan.*" --offline --console=plain --no-watch-fs
.\gradlew.bat r2Check --offline --console=plain --no-watch-fs
```

- 定向最后日志 `%TEMP%\p089-target-5.log`：`BUILD SUCCESSFUL in 27s`（17纯+10 R2全绿）。
- 整树最后日志 `%TEMP%\p089-r2check-final.log`：`BUILD SUCCESSFUL in 1m 3s`；纯1335/0/0/0（315文件），R2 1235/0/0/0（263文件），P016/语言/源规则全绿；P089套件：`StageSplitTest`5、`MaterialGapPlanTest`5、`ProductionNeedTest`3、`WorkOrderDeterminismTest`4、`BuildWorkOrderServiceTest`5、`MaterialProductionLinkTest`5全0 fail/err/skip。
- 追加文档/提交不改测试；最终 HEAD/clean 以回执为准。

## Caveats / 未解决 / 后继接缝

1. **P073 MaterialProductionBinding 契约缺口**：P073/C05 未冻结 production 子任务 kind/title/params；本包以 §3 内 neutral `MaterialProductionBinding` 适配，冻结本包要求的五参数并明确要求 P073/P065 装配（`claimsOfParent(parent)`+`childTaskId` 定位并由子任务侧 `deliverClaim`）；无绑定时 `ensureProduction` 抛 `MaterialProductionBlockedException RTS-BLD-033(binding-missing)`，不创建任何 child/claim、不造生产驱动、不执行生产。真实绑定由后继 P073/P065 实现；若需要 P073 公共类型/收据交付契约，须共享协调 `NEED_SHARED_CHANGE`。
2. **P089 不调 P064/P057**：无冻结“从最新快照按 Goal 装配 PlanRequest”的 P089 API，且 `rtsArchitect` 不依赖 `rtsAutomation` 的 PlanRequest 适配；本包 `WorkOrderRuntime` 仅注入只读 BuildPlan/ProjectionRequest/replan/recovery；真实 P081/P086/P087/P088/P147 组装与 plan 预览证明由后继/宿主完成，P057/P064 在 P073 生产子任务内使用；未改 API/求解器。
3. **真实运行时未实机/未接真实实现**：R2 用 fake `WorkOrderRuntime`（但 service 调真实 `ProjectionDeriver`、真实 `ProjectionModel`/`ProjectionRules`/`ProjectionSummary`），用 fake `TaskService`/`ReservationLedger` 实现真实 P018/P017 API；未运行真实 `TaskServiceImpl`/`ReservationLedgerImpl`/P017 持久化/journal、真实 P029/P086/P087/P088 世界/库存/安全/渲染源，也未启动 MC/GT/客户端/打包。`BLOCKED_MC_TEST_HARNESS`；fake 不冒充实机。
4. **结构素材来源缺口**：`BuildWorkOrderContext` §4 字段无 structures 输入；service create/restore 使用空 structures（纯 WorkOrder/WorkOrderHash 支持非空并测试绑定）；真实 P084/P090 宿主若要附着结构规格需后续共享扩展 Context/Runtime，本包不新增 API/字段（记 NEED_SHARED_CHANGE）。
5. **blueprintId 映射**：P081 `BuildPlan` 无单独 blueprintId 字段；WorkOrder/任务参数 `blueprintId` 取 `plan.sourceHash()` 作蓝图身份 token（sourceHash 同时存于 sourceHash），未改 P081；若 P081/宿主有独立 blueprintId，后续可在共享口径替换。
6. **service restore/replan 的 synthetic site**：Runtime 接口未提供恢复 siteId/target bounds，本包以恢复任务参数构造只读 BuildSite（siteId/dim/anchor，bounds=anchor，worldRevision=新 plan.worldRevision，chunksLoaded=true）交 projection；真实 P090 需以真实 site 观测重算/验证。replan 会将旧 site 的 dimension/anchor/worldRevision 对齐新 plan（保留 target bounds/chunksLoaded）后 projection；真实世界观测以 host runtime 为准。
7. **失败边界**：P018/ReservationLedger 真实持久化失败语义未跑；create child/claim 或 START 失败补偿为 best-effort，释放/取消失败不会回滚已成功 ledger 动作（不伪造成功/半建保留证据，抛 Blocked033）；TaskService.create 成功但返回 null taskId、TaskOutcome 被拒、ledger.createClaim 返回 null 均 fail-closed；linker 不调用 `loseClaim`/`deliverClaim`/`markLoaded`/`confirm`，只由 P073/P074 负责交付/lose；已交付/已消费异常/过期不撤不回放（保守）。
8. **P089 不持久化进度/计划/模型/receipt/claim 镜像**；service 重启需宿主重新构造 runtime/services/tracker；restore 仅内存重建并查既有 build task，不创建新 build task；`discard` 不触碰任务/claim/世界；旧 plan 只在同一 service 的 supersededByPlan 可查 stale035，跨重启旧 plan 查不到即宿主按 stale/035处理。
9. **未实机/未打包/无独立安全评审**，语言19键仅资源说明，代码/诊断不依赖文案；P090/P091/P092/P096–098/P103 消费工单/阶段/claim/issue、P088读取当前模型由后继接线。
