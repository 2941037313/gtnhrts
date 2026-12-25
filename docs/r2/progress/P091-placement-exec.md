# P091 · 普通放置、替换与回执 — 交付交接（选项A：纯规则+可注入桥）

- 状态：**DONE_WITH_CAVEAT · NEED_CONTRACT_CHANGE（真实放置/统一指令派发/供料批量回读）· BLOCKED_MC_TEST_HARNESS**；按总控对a176早报裁决选项A：不虚造真实副作用适配，交付§3 13文件纯无头规则、可注入 `InteractionPlacementBridge` 契约与fake测试；真实P041/P046/P036/P089桥未闭，后续host实现注入。
- 分支/worktree：`pkg/P091-placement-exec` @ `.agents/worktrees/P091-placement-exec`；基线 **`rewrite-v2@a8f8eaa5`**（代码462ccc6e，104包）。执行：杏仁（dsh-l2nba），2026-12-26凌晨。
- **§3精确13文件全部落盘**：`src/rtsArchitect/java/com/gtnhrts/rts/architect/build/place/` 10（package-info、PlacementExecutor、PlacementRequest、PlacementReceipt、PlacementOutcome、PlacementReceiptSink、PlaceTargetRecheck、PlaceBlockMatcher、PlaceRetryPolicy、InteractionPlacementBridge）；`src/test/java/com/gtnhrts/rts/architect/build/place/{PlacementRulesTest,PlacementReceiptTest}.java`；`src/minecraftTest/java/com/gtnhrts/rts/architect/build/PlacementTest.java`；本交接。未改API/rtsApi/P006值类型/P041/P046/P036/P086/P089/build/旧码/他包。

## 已实现（纯规则）
- 复用实际 `rtsApi.build` P006值类型（BuildPlan/BuildStep/PlacementCell/CellAction/BlockIdentity/BuildSite/BuildWorldView/ProtectionPolicy/ProtectionVerdict/Occupancy/BuildDriver常量）与 `api.core.CancelToken`；不重定义计划/保护/占用。
- `PlaceTargetRecheck` 只读顺序：worldRev!=plan.worldRev或site.worldRev!=worldRev→`RTS-BLD-035`；site.dim!=plan.dim→`015`；target出site bounds→`001`；site.chunksLoaded/world.chunkLoaded false→`016`；ProtectionPolicy.check(action,currentRev) null/throw/UNKNOWN→`018`、DENY→`017`；显式Occupancy同pos→`032`；REMOVE→`032`(交P092)；actual/machineId/基线比对→`019/032`。PLACE显式baseline须等actual否则019；无基线仅允许air/replaceable目标否则019。REPLACE有baseline须actual等baseline，否则仅replaceable目标可继续，非replaceable→032，不把非空当空气；actual已等expectedAfter由executor走已匹配。CONFIGURE需要identity等expectedAfter或显式baseline等actual否则019。ALREADY_MATCHED/KEEP需要identity匹配否则019。expectedAfter的machineId取 `cell.expectedConfig["machineId"]`（或其他配置键同读回），null非通配。
- `PlaceBlockMatcher`：blockId+meta+machineId严格同（null也是值）、expectedConfig map逐键完全等价、差异键集合；缺键/多键/值异均不匹配。
- `PlaceRetryPolicy`：引用 `BuildDriver.MAX_STEP_RETRIES=2`、`STEP_RETRY_BACKOFF_TICKS=20`，不重定义；仅evidence `retryable=true`为瞬时类；`afterFailure(attempts,errorCode,evidence)` attempts第1/2次失败→RETRY_SCHEDULED next+1 delay20 error034；第3次仍瞬时→EXHAUSTED error034（executor清retryable标exhausted不再重发）；永久code→NO_RETRY。不sleep/无线程/无tick。
- `PlacementExecutor.execute(plan,site,step,world,protection,baselines,tick,CancelToken,sink)`：`step.kind`仅PLACE/REPLACE/CONFIGURE；REMOVE→032/交P092，其它kind→032 不派发；先全步/逐格复核；原子atomic先全部复核任一失败整批不提交，各格receipt（失败BLOCKED+其余SKIPPED同code evidence batchPrecheckFailed）；非原子逐格复核后派发。每格副作用前/后CancelToken检查：前取消→SKIPPED032 evidence cancelledBefore，不派发；已送达仍回读如实回执不撤回；下格跳过。`ALREADY_MATCHED`/`KEEP`零副作用零材料：identity由world/回读；expectedConfig为空可身份确认（KEEP→KEPT、已匹配→ALREADY_MATCHED），config非空必须bridge.readback available且identity+config完全匹配，否则FAILED032/019，不派发。PLACE/REPLACE/CONFIGURE若actual已等expectedAfter走同一确认路径（→ALREADY_MATCHED/KEPT）不派发不扣料。
- 派发：bridge null/`supports(action)==false`→BLOCKED032 bridgeUnsupported，无readback不APPLIED。非原子每格 `bridge.submit(PlacementRequest)`；atomic `bridge.submitBatch(List)` 仅一次，batchAvailable=false→每格BLOCKED032不降级单发；batch per-cell按index对应原请求（未返回cell→BLOCKED032 batchResultMissing）。回读：每次有dispatch/确认均调 `bridge.readback(request)`；若available，identity+config逐项匹配expectedAfter/expectedConfig→**APPLIED**（含 delivered=false但已回读匹配的幂等结果），否则若delivered→FAILED019 evidence diffKeys；若readback不可用且delivered→FAILED032 readbackUnavailableAfterDelivery（不重发已送达，不APPLIED）；若readback不可用且未delivered→按dispatch code/evidence，无code→BLOCKED032。绝不直接读写世界/背包/库存/AE、不直接调ConfigService/ModuleRegistry。
- 重试/幂等/回执：executor实例内 memory key=`planId|planHash|stepIndex|target|copyIndex`；APPLIED/ALREADY_MATCHED/KEPT同修订同key重复tick直接返回last且**不重发、不重复sink**；永久FAILED/BLOCKED稳定不重发；仅 FAILED且evidence retryable=true 且attempt≤2允许下一次execute复核后重派，attempt递增1→2→3（第三次失败→034 exhausted）；每个新终态恰一条 `PlacementReceiptSink.accept`；不清计划、不改计划、不写阶段。每次重试都重建recheck读取最新world.revision/protection/occupancy/baseline。
- `PlacementRequest`不可变 plan/step/cell/expectedBefore + idempotency key；`PlacementReceipt`不可变全部字段planId/planHash/stepIndex/target/copyIndex/action/expectedBefore/expectedAfter/expectedConfig/outcome/attempt/observedRevision/errorCode/evidence/atTick；`evidence`仅机器码/原因/keys diff/backoff/delivered等白名单，无玩家隐私/完整容器内容；`observedRevision`取回执时world.revision；atTick调用方传入仅观测不参与hash。
- 全部规则使用实际rtsApi类型；rtsArchitect零MC/Forge/AE/NBT/旧com.gtnhrts.building import；未增加API、不改build/CI。

## 验证（fresh ASCII镜像 `p091-build-ascii`）

| 项 | 命令 | 实际 |
|---|---|---|
| 定向 | `gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.build.*" --offline --console=plain` | **BUILD SUCCESSFUL in 24s，8/8**：PlacementRulesTest2、PlacementReceiptTest5、PlacementTest1（minecraftTest源集由test task合并）；0fail/0err/0skip。 |
| compile | 同一构建包含 `compileRtsArchitectJava` 与测试编译 | 成功（实际类型；`PlacementTest` aussi编译并通过其no-real-bridge failclosed探针）。 |
| 整树 | `gradlew.bat r2Check --offline --console=plain` | **BUILD SUCCESSFUL in 1m28s**；`rtsPureTest` **261 classes/1128 tests/0fail/0err/0skip**（baseline不变）；`r2Test` **210 classes/919 tests/0fail/0err/0skip**（基线911+P091新增8：Rules2+Receipt5+MC探针1）；合计 **2047 PASSED/0 FAILED**；P016 ArchUnit/语言/源规则全绿。 |
| 实机 | — | **未实机/未运行runClient/未打包**；无真实MC放置/回读/工具/库存/任务/AE；`PlacementTest`仅边界探针，不是真实统一指令/回读验证。 |

覆盖规则：`PlacementRulesTest` recheck顺序/015/016/017/018/019/032/035/REMOVE032且不触保护、matcher machineId/null、config差异、retry2/backoff20/第三次exhausted/永久不重试；`PlacementReceiptTest` APPLIED读回/expectedBefore/expectedAfter/字段、同executor重复tick不重发不重sink、ALREADY_MATCHED/KEEP零派发+config缺失回读失败032、null bridge BLOCKED032、瞬时1→2→3及第4次不再派发/缺料033一次不重试、atomic批一次submitBatch两APPLIED且batch不可用不降级单发。未逐项独立覆盖：材料预留/扣料（无真实P036桥）、取消前后已实现在代码但测试未专列、CONFIGURE真实容器、部分批量逐格回读差异（部分逻辑在代码可fake后续补）、跨step驱动/P090 backoff tick调度。

## 必须保留缺口 / 裁决依据
1. **真实侧面适配未提供且不可提供（NEED_CONTRACT_CHANGE）**：rtsArchitect Gradle deps=`rtsApi,rtsCore,rtsAutoCore,rtsArchCore`，不含`rtsAutomation`；P041 `WindowExecutor implements InteractionPort`与P046 `ActionInstructionKinds`/5 handler/Place/Configure动作都在rtsAutomation，本包不能import/构造。`InteractionPlacementBridge`为**本包§3允许的纯接口**，真实实现须后继P041/P046/P014 host注入；本包不提供真实stub/占位类冒充。
2. **P041 InteractionPort只有窗口容器open/read/click/close，不能block place**；P046 `automation.place`走P044 SyntheticInput/BlockActionPort、`automation.configure`走InteractionPort；P046交接明确真实MC未实机、host probes/registration未落盘、P044无offhand/sneak通道、真实回读/保护未验。P091 `PlacementCell`/BuildStep缺face/itemToken/containerType/slot/click/taskId等映射，无法仅由cell确定真实P046 args；`InteractionPlacementBridge`抽象把这一缺口明确留给host，本次不伪造args映射。
3. **无真实批量统一指令/可信服务端回读/供料扣料契约**：P091§8“统一指令返回批量结果”无已合并公开API；P041交接无真实server-confirm桥、真实点击不可确认成功；P036命令级供料/预留扣料桥找不到对P091公开接口。因此fake `Dispatch/BatchDispatch/Readback`仅证规则；真实批量事务、逐格回读、回滚、扣料、AE库存未闭环，不能称真实放置可用/完成实机。
4. **材料033仅由远端bridge回执code驱动**：本包不直接读库存/AE/P036，也不自行扣料；真实材料检查/预留/失败退款由未实现的host/P041/P036负责；在fake中测033返回不重试，未测真实扣料一次/预留释放。
5. **原子批次**仅调用一次`submitBatch`；batchAvailable=false绝不降级单发（已测），但真实统一指令如何做批量事务/部分成功未有实现；代码按per-cell index拆回执，缺结果→BLOCKED032、delivered未回读→FAILED032/回读差异→FAILED019；真实部分批量未验证。
6. **expectedConfig读取**依赖bridge.readback；`BuildWorldView`本身无config观察API。expectedConfig为空时identity-only接受KEEP/ALREADY；非空时必须bridge trusted readback；machineId用expectedConfig["machineId"]（P006 PlacementCell无单独machine字段，P091合同要求machineId不同019，故取配置键；若后继计划把machineId另置需合同确认）。真实GT机器meta/config/MM机器ID未验证。
7. `PlacementTest`在test task真实类型classpath编译/运行，仅证明无真实bridge时default submitBatch fail-closed032；没有真实MC兼容环境动作/服务端回读成功断言，不冒称实机。runClient GTNH2.9.3存档未启动未记录版本/存档/步骤/结果。
8. 无API/build/CI/旧码/P041/P046/P086/P089修改；无新RTS码；无外部I/O/线程/sleep；无独立安全认证/未打包。

## 后继
- P041/P046/P014 host：实现 `InteractionPlacementBridge`（真实 `supports/submit/submitBatch/readback`），采用统一指令事务/InteractionPort/真实可信回读/供料预留；若需P046 args映射（face/itemToken/containerType/slot等）必须先由计划/驱动/动作合同补字段或由host从驱动上下文提供，不能由P091猜；未注入→fail-closed032不APPLIED。
- P090：保留本executor实例以获幂等/重试状态，按20tick退避驱动重试execute；每新终态收一条sink入P103/P112；不改计划。
- P092/P103：复用PlaceTargetRecheck/PlaceBlockMatcher/PlaceRetryPolicy规则；P103诊断只读PlacementReceipt evidence；P112 UI只读展示。
- P089/P041/P036 owner：需补可信 placement batch/ack/commit + material reserve/receipt + world config observation契约后再接真实bridge；P091本分支只完成裁决A的纯无头部分。
