# P092 · 拆除、依赖复核与修复单 — 交付交接（A：纯规则 + 可注入桥）

- 状态：**DONE_WITH_CAVEAT · NEED_CONTRACT_CHANGE（真实拆除/统一指令/工具/供料）· BLOCKED_MC_TEST_HARNESS**；按总控 a184 裁决 A 继续：严格 §3 15 文件纯无头规则+可注入 `InteractionDemolitionBridge`，真实副作用绝不伪造；真实 P041/P046/P014 host 未实现。
- 分支/worktree：`pkg/P092-deconstruction` @ `.agents/worktrees/P092-deconstruction`；基线 **`rewrite-v2@685ddc07`**（代码 af12e501，106包）。执行：杏仁（dsh-l2nba），2026-12-26 凌晨通宵。
- §3 精确文件：`src/rtsArchitect/java/com/gtnhrts/rts/architect/build/remove/` **12**（package-info、DemolitionExecutor、DemolitionRequest、DemolitionReceipt、DemolitionOutcome、DemolitionReceiptSink、DemolitionImpactList、DemolitionDependencyGate、DemolitionSafetyGate、DemolitionChainPlanner、RepairOrderFactory、InteractionDemolitionBridge）；`src/test/java/com/gtnhrts/rts/architect/build/remove/{DemolitionRulesTest,RepairOrderTest}.java`；`src/minecraftTest/java/com/gtnhrts/rts/architect/build/DemolitionTest.java`；本交接。未改 API/P091/P084/P086/P089/P036/P041/P044/P046/build/CI/旧码/他包；rtsArchitect 零 MC/Forge/NBT/AE/MM/文件/线程/sleep import调用。

## 已实现纯规则
- 复用真实 P006 `DemolitionOrder`(MAX_CHAIN_REMOVE=512)/`DemolitionTarget`/`RepairOrder`/`RepairCell`/`ToolCapability`/`BlockIdentity`/`BuildWorldView`/`ProtectionPolicy`/`Verdict`/`Occupancy`/`DemolitionRisk`；复用 P091 `PlaceRetryPolicy`（MAX2/backoff20），独立 remove 策略不调用P091执行/放置路径；复用真实 P086 `DemolitionImpact/DemolitionRisk/SafetyVerdict/DependencyNode/DependencyOrder` 数据类型。
- **DemolitionOutcome** REMOVED/ALREADY_REMOVED/BLOCKED/FAILED/STALE/SKIPPED；**DemolitionRequest** 仅confirmed订单可构；**DemolitionReceipt** orderId/dimension/target/expected/observed/outcome/errorCode/attempt/revision/evidence/atTick（immutable 副本，evidence仅reason/retryDecision/backoff/delivered/readback/observedBlockId，无NBT/容器内容/玩家数据）；**Sink**每次新终态一条。
- **DemolitionImpactList.from(P086 DemolitionImpact)** 只保留位置/结构目录身份 targets/attachments/containers/usages/sourceLines/protections/dependents/risks/blockers/truncated列表+计数，无内容转储。`blocksUnsafe(contentsHandled,usageConfirmed,sourcesReadable)`：来源不可读/不完整无风险证据→true；CONTAINER_UNKNOWN/WORK_UNKNOWN/PROTECTION_UNKNOWN **恒拒**；CONTAINER_CONTENTS_PRESENT需显式 contentsHandled；IN_USE/ACTIVE_PROCESS/WORK_IN_PROGRESS需 usageConfirmed；DEPENDENCIES_UNRESOLVED/TOOL_UNSAFE/非空blockers→拒；未知不按空允许。
- **DemolitionSafetyGate.evaluate(target,currentProtection,tool,atPlayerFeet,liquid,unbreakable,aoeRequested,slotsAvailable)**：protection null/非ALLOW不执行（017/018）；脚下/液体/不可破坏/请求AoE/槽位不足/tool null/readOnly/!canExecute/!energySufficient/非空deniedReasons→`RTS-BLD-021` 立即停；默认禁AoE；工具不作为/未知保守拒。
- **DemolitionDependencyGate.plan(order,P086 DependencyOrder)**：依赖单 null/!valid/非空code→`032`；按P086 `ordered` 顺序映射订单 targets，缺任何目标→`032 dependencyIncomplete`；不自行扫描/重排。`isNext(order,depOrder,target,alreadyHandled)` 只允许首个未处理目标（附属/下游先/控制器后由P086顺序决定；控制器提前→false阻止）。不修改P086图。
- **DemolitionChainPlanner.expand(order,world,NeighborSource,Predicate<GridPos> safetyPrefilter)**：按显式目标原序+固定邻居顺序去重BFS；先按safetyPrefilter过滤不纳入；扩展候选必须world.blockAt非null且与显式seed expected identity全等（BlockIdentity含machineId；不是按role但identity+P084角色需host neighbor/prefilter提供）；前面512进executable，其后全部进truncated（继续遍历计数但不执行、不扩邻），`Plan.truncatedCount`显示剩余数；不越过保护/危险由host safetyPrefilter保证，实际逐目标再由executor全复核。
- **DemolitionExecutor**：
  1. 确认门：order.confirmed=false→每目标 BLOCKED032 evidence unconfirmed，零派发零扣料，不改成true。
  2. 全局门：world.revision!=plannedRevision→STALE035；worldDimension!=order.dimension→BLOCKED015；impact.blocksUnsafe(...)→BLOCKED032；任何precheck失败无副作用。
  3. 逐目标：CancelToken前检查→SKIPPED032 cancelledBefore停后续；目标必须匹配订单声明 pos+expected否则BLOCKED032；actual null：仅若本executor内存曾记录该order+target previously delivered才ALREADY_REMOVED（evidence priorDeliveredReadbackEmpty），否则FAILED019不冒领；actual!=expected（含machineId）→FAILED019 identityMismatch不重试停后续；`!world.chunkLoaded`→FAILED016停；ProtectionPolicy.check(pos,"REMOVE",world.revision) DENY→FAILED017、null/UNKNOWN/throw→018停；显式Occupancy同pos→FAILED032停；SafetyGate失败→FAILED021立即停；bridge null或不supports→BLOCKED032停。
  4. 派发/回读：`bridge.submit(DemolitionRequest)` delivered=true 且 `bridge.readback` available且observed==null（空）→**REMOVED** evidence delivered=true/readback=empty；delivered但readback不可用→FAILED032（不重发不APPLIED；内存everDelivered标true）；delivered但readback仍有方块→FAILED019 readbackStillPresent observedBlockId；delivered=false且readback available observed空 + 之前everDelivered→ALREADY_REMOVED；delivered=false否则按dispatch code（033缺料/021等永久码不重试）或BLOCKED032；`supports`/null dispatch fail-closed。
  5. 重试：复用P091 PlaceRetryPolicy 仅 FAILED evidence retryable=true；attempt1/2→RETRY backoff20 code034；attempt3→EXHAUSTED034清retryable标exhausted；之后稳定不submit；永久019/021/033/032等不重试；每次execute重新走完整precheck；每新终态sink一条，验收到已送达不撤回。
  6. 幂等：executor实例内存key orderId+target pos+expected；REMOVED/ALREADY_REMOVED重复execute直接返回last不submit不重复sink；永久失败稳定；仅瞬时FAILED≤2重试；已送达后取消/失败后续未发目标SKIPPED相应停因code；已成功格永不自动恢复/回滚。每目标后CancelToken检查，cancel后当前如实回执、后续SKIPPED032。
- **RepairOrderFactory.from(order,receipts,world,reason)**：只对 receipts 同order、outcome REMOVED/ALREADY_REMOVED且evidence.delivered="true" 的已送达目标；仅这些目标且world.blockAt(pos)当前可读(非null)且`当前!=原expected`生成 `RepairCell(pos, expectedNow=current, desiredAfter=original expected)`；按order.targets原序；无已送达/无diff/空reason/不可读当前→Optional.empty；repairId确定性`"repair:"+orderId+":"+reason"`，sourceOrderId=orderId、reason保留、dimension原；只读world，不改receipts、不写DemolitionOrder/BuildPlan、不自动派发/执行/扣料/恢复。
- **InteractionDemolitionBridge** 仅接口：supports/submit/readback（nested immutable Dispatch/Readback），默认safeImpactSummary空；无真实实现、不反射/不import P041/P046/Minecraft；未注入或不support failclosed。

## 验证（fresh ASCII `p092-build-ascii`）

| 项 | 命令 | 结果 |
|---|---|---|
| 定向 | `r2Test --tests "com.gtnhrts.rts.architect.build.*" --offline --console=plain` | **BUILD SUCCESSFUL in 27s**；P092 **7/7**：DemolitionRulesTest3、RepairOrderTest3、minecraftTest DemolitionTest1；同glob P091既有8/8无回归；总计15/15，0fail/0err/0skip。 |
| 整树 | `r2Check --offline --console=plain` | **BUILD SUCCESSFUL in 1m17s**；`rtsPureTest` **261 classes/1128 tests/0fail/0err/0skip**（基线不变）；`r2Test` **216 classes/950 tests/0fail/0err/0skip**（基线943+P092新增7：Rules3/Repair3/DemolitionTest1）；合计 **2078 PASSED/0 FAILED**；P016 ArchUnit/语言/源规则全绿。 |
| 实机 | — | **未实机/未runClient/未打包**；无真实MC拆除/工具/服务端ACK/供料/修复执行。 |

DemolitionRulesTest覆盖：unconfirmed不派发；happy delivered+readback空→REMOVED；identity mismatch019；保护DENY017/UNKNOWN018；stale035/dim015/chunk016；脚下/液体/工具/AoE/unsafe impact→021/032整步停止后续SKIPPED；contents不确认拒032；P086 DependencyOrder反向顺序/控制器提前拒/invalid032；ChainPlanner 600链只exec512、truncated88、总600。RepairOrderTest覆盖：只已送达格diff、当前可读非空、期望/现在方向、顺序、无diff/无送达/空reason/foreign receipt不产单、cancel后第二个SKIPPED且不submit、已送达REMOVED receipts保留不自动恢复、只读diff；DemolitionTest仅无真实bridge时supports false/submit delivered false/readback unavailable failclosed探针。

## 必须保留的缺口 / 偏离
1. **真实副作用桥未实现**：rtsArchitect无rtsAutomation依赖，P041/P046真实拆除/统一指令不可见；InteractionPort只窗口无块拆除；本包仅§3接口由P041/P046/P014 host注入；无真实MC/工具/NBT/MM/库存/AE/供料/扣料/ACK回读；真实拆除/自动修复未执行未验证，不冒称实机。
2. **P086服务未直接实例化**：本包直接消费真实 `DemolitionImpact/DemolitionRisk/DependencyOrder/DependencyNode/SafetyVerdict` 数据类型，但影响清单由host把P086 `DemolitionRiskAssessor.assess` 的结果传入（本包不创建Assessor/不扫描）；依赖顺序由host传P086 `DependencyPlanner.demolish` 结果；DemolitionImpactList仅安全投影+保守proof门，不替代P086审计。
3. **ChainPlanner未直接读P084 StructureSpec角色**：采用world identity+host NeighborSource+safetyPrefilter扩展（required same identity as explicit seed），未调用P084结构模板解析；P084角色用于P086 DependencyNode输入/依赖顺序；"同identity/角色规则"完整P084角色过滤需host prefilter/后继集成，当前不完整。
4. **SafetyGate不调用P086 SafetyPolicy/ScopeGuard/ToolGuard**：使用真实ToolCapability快照+explicit danger booleans（脚下/液体/不可破坏/槽位等由host提供）；每目标前未重新获取新工具capability（一次execute共享ToolCapability），只按当前world revision重查ProtectionPolicy/Occupancy；真实工具耐久/槽位/电源/AoE选择/被动保护来源仍需host每tick提供，未实机；未知只保守拒不全。
5. **真实dedup/扣料**：无真实供料/统一指令事务/ACK，同修订幂等仅executor实例内存；重复REMOVED不submit；失败/retry仅fake dispatch验证（Rules未逐项独立测重试耗尽可能；P091 RetryPolicy已单测但P092 executor瞬时重试/034链未专测？本次测试主要覆盖确认/身份/保护/维度/过期/危险/影响/依赖/截断/修复单；重试/部分批次/已送达后readback unavailable、ALREADY_REMOVED prior delivered分支代码实现但未全部独立用例）。无直接库存/AE、不扣料；真实扣料/预留/撤销未验。
6. **RepairOrder只读工厂**：reads world.blockAt当前非null；若当前读取null（air）不猜identity、不产该格修复单；只含REMOVED/ALREADY_REMOVED且evidence delivered="true"；自动恢复/执行/确认/材料预留均不做；真实P089/P091新任务接线未做；outcome ALREADY_REMOVED由prior delivered世界空回执时evidence无delivered键不会纳入修复单（合理未拆新效果）。
7. **DemolitionTest** minecraftTest源集由test task编译运行，仅no-real-bridge failclosed探针，不是真实MC统一指令/回读/工具/容器验证；runClient/GTNH2.9.3未启动无实机记录。
8. 无API/P091/P084/P086/P089/P041/P046/build/CI/旧码修改、无新RTS码/无反射/无文件网络/无独立安全认证；真实修复需后继P089/P091/P090/P103/P112。

## 回执摘要
- 结论：`DONE_WITH_CAVEAT · NEED_CONTRACT_CHANGE · BLOCKED_MC_TEST_HARNESS`；§3 15文件全落盘；定向7/7（+P091既有8绿）；整树2078/0（pure1128+r2Test950）；真实拆除桥/工具/供料/实机未闭；未自行merge/push。
