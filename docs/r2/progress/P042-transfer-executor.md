# P042 · 转移执行、回执与部分/不确定处理 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · FLUID_EXECUTION_NEED_SHARED_CHANGE（待总控终审/合入；不自行 merge/push）**
- 执行者：豆沙（副队自做自检）；分支/worktree：`pkg/P042-transfer-executor` @ `.agents/worktrees/P042-transfer-executor`，创建基线 `rewrite-v2 @ 68245e74`（代码 `a166b817`，含 P041 恢复/P094 等 92 包）；实现/测试/语言/交接提交见 git log 与最终回执。
- 写集精确为 P042 §3 所列 **25 路径**：新增纯生产10 + 纯测试4（`TransferReceiptTest` + `GesturePlannerTest`/`TransferExecutionMachineTest`/`TransferReconcilerTest`），automation 生产7 + r2 测试2（`TransferExecutorContractTest`/`TransferReconcileTest`），中英语言2（`automation.storage.transfer.lang`，5 键）。无既有文件修改、无 rtsApi/build/旧码/他包。

## 1. 已实现

- **纯状态机/数学（rtsAutoCore `autocore.transfer.exec`）**：`TransferExecPolicy` tick/点击预算（20/2/10/8/10/16，严格正界）；`TransferRunPhase`；`ClickIntent` 只允许 PICKUP/PLACE button0/1；`StepGesture` 只可为有界点击序列或带稳定码的零点击拒绝；`StepObservation` 同端点前后量/游标/点击收据/窗口确认/丢失/tick/dualViewFluid 不可变；`GesturePlanner` 整栈左取左放2击、半栈（含偶数）右取左放2击、精确小批量左取+`want`次右放+余量左放回源（`want<=maxSinglePlaceClicks` 且总击数≤每步预算），否则 INT016；现场源不足/步不匹配 RES017，目的容量/整容器 RES016，非COUNT/游标非空 INT016，窗丢失 INT006/未确认 INT007；均零点击拒绝。
- **收据分类器 `ReceiptClassifier`**：只读端点读回增量，`confirmed=min(requested,dS,dD)`、`lost=min(requested-confirmed,max(0,dS-dD))`；CONFIRMED/PARTIAL(INT015)/LOST(RES012)/CANCELLED/UNCONFIRMED；来源6目的2得 confirmed2/lost4 LOST；来源6目的0得 lost6；游标余量 INT010；窗口丢失已发 UNCONFIRMED006、未发 CANCELLED006；显式拒绝/无增量 CANCELLED INT008；不写账本。证据只含状态/计数/布尔/稳定码，无 item token/坐标/原名。**保守强化**：已发 TIMEOUT/UNKNOWN 即使后续客户端槽位出现预测增量也保持 UNCONFIRMED(INT009)，不把 P041 `SERVER_ACK_UNAVAILABLE` 的客户端观察当成功。
- **单次运行状态机 `TransferExecutionMachine`**：`nextAction` OBSERVE/SEND/STOP/DONE；`planCurrent`→纯手势；`rejectCurrent`；`onStepOutcome` 封存收据，仅 CONFIRMED 进下一步，首个非确认立即停并聚合；`cancel` 未发当前 CANCELLED、已交 SENDING 未回报 UNCONFIRMED(不伪成功)，终态幂等不可改；`receipts()`只增不可变；`result()`冻结。聚合：任意 UNCONFIRMED→UNCERTAIN；LOST→有确认 PARTIAL(RES012)/无确认 FAILED；全部逐步 CONFIRMED→COMPLETED；否则有确认→PARTIAL；全取消→CANCELLED；messageKey 为 `rts.automation.storage.transfer.result.<status小写>`；observedAtTick 取最后读回/结算 tick。
- **只读对账 `TransferReconciler`**：输入已封存收据永不被修改；只对 UNCONFIRMED 且存在 OBSERVED、未超 tick、同来源/目的 snapshot 的条目按“收据证据 before + 新 after”派生确认量，无增量/未知置信/缺快照保持 UNCONFIRMED→UNCERTAIN；LOST/部分/确认派生新收据带 `reconciled=true`，原收据不变；重复调用确定性相同，无点击。
- **automation 主线程编排（rtsAutomation `automation.storage.transfer`）**：
  - `TransferExecutor.start(plan,tick)`：校验非空/步数≤plan.policy.maxSteps、match==EXACT(RES004)、恰一端玩家背包(provider `player.inventory`/`vanilla.player`/可解码 PlayerKey)且另一端容器(INT016)、每步恰按 plan.from→to 且一端玩家、amount/unit 匹配（RES007）；非法返回带零收据 FAILED run、零开窗/点击。同 planId 重放返回同一 run 不再开窗/点击；存在其他非终态 run 拒 RES011；终态缓存上限按 maxCachedRuns 淘汰。`reconcile` 只读 StorageService快照+纯 Reconciler，绝不点击。
  - `TransferRun`：INIT→OPENING→READY→SENDING→READBACK→CLOSING→DONE；每 `advance(tick)` 至多一个 ClickOp，同 tick 幂等、旧 tick 忽略；每次先 P041 `poll(tick)`；READY 经 P041 `read` 确认同 endpoint/windowId/openSeq/layout、fullySynced、OBSERVED，核来源 key/实量、目的 key/容量/整栈整容器策略；不满足用既有 RES017/RES016/INT016 零点击 CANCELLED 封据停。SENDING 每个 intent 前重新 read+owned确认；opId=`planId#step#ordinal`（游标归位 `planId#step#cursor#n`）永不复用；点击 NOT_SENT/REJECTED/PARTIAL/TIMEOUT/UNKNOWN 立停余下 intent 转 READBACK，不补发/不重试。
  - **真实 P041 槽位/游标映射**：直接经 `WindowExecutor.openStorage/read/click/close/poll/owns` 公共面；来源/目的 SlotRef 的 storage index 按玩家侧加 `containerWindowSlots = slotCount-36` 映射到 ClickOp.window slot；ClickIntent/ClickOp.expected token/count 是点击前目标槽内容（P033 授权契约），非放置量。DONE 后仅 own+游标空关闭自己 NORMAL 窗口，记录 closeEvidence；close失败不改收据/结果；YIELDED/丢窗不关玩家窗。
  - READBACK：窗口丢失→已发 UNCONFIRMED/未发 CANCELLED；游标仍持物时每 tick 至多一次新 opId PLACE 到来源/目的/任意可容空槽，最多 cursorResolveTicks 次，绝不 DROP/-999/强关；无合法位或次数耗尽立即 UNCONFIRMED INT010 且 result UNCERTAIN 保留未清游标收据。稳定读回需跨 tick 两次相同视图且距最后点击≥settleTicks，或到 clickTimeoutTicks+settleTicks 截止；分类封据后确认才续下一步，否则停并关闭/让出。
  - `cancel(reason,tick)`：READY 未发当前封 CANCELLED→已确认保留 PARTIAL、清游标后关自己窗口；SENDING/READBACK 已交手势未确认封 UNCONFIRMED→UNCERTAIN，调用 P041 `abortPending` 让出（YIELDED）不强行关玩家窗，无自动回滚/重放。
  - `StorageEndpointSession` 唯一包装 P041 `openStorage(containerRef, OpenPolicy.standard())`。`StepReadback` 只投影同一 WindowSnapshot 槽/游标。`TransferEvidence` 白名单稳定键+有界无控制字符值。`FluidStepBridge` 委托 P038 `FluidTransferMath.planFill/planDrain`、`FluidTransferPlan.moves`，容器单元 move 可经 GesturePlanner 映射；`shellReturnPlaced` 只在 placeable+shellCount>0+allowedDestinations 非空才视为可归壳，否则 RES016。

## 2. 验证

- 纯定向：`rtsPureTest --tests "com.gtnhrts.rts.test.autocore.transfer.TransferReceiptTest" --tests "com.gtnhrts.rts.test.autocore.transfer.exec.*"`：`GesturePlannerTest`7 + `TransferExecutionMachineTest`8 + `TransferReconcilerTest`5 + `TransferReceiptTest`8 = **28/28 PASSED**。
- r2 定向：`r2Test --tests "com.gtnhrts.rts.automation.storage.transfer.*"`：`TransferExecutorContractTest`10 + `TransferReconcileTest`4 = **14/14 PASSED**（真实 P041 WindowExecutor + 真实 P033 WindowProtocol + fake WindowGameBridge/StorageService/control/world；不是 fake InteractionPort 绕过）。
- 整树（创建基线最新 ASCII 镜像，未实机/未打包）：`r2Check --no-daemon --console=plain` **BUILD SUCCESSFUL in 1m35s exit0**：`rtsPureTest` **252 suites / 1096 tests / 0 fail / 0 error / 0 skip**；`r2Test` **172 suites / 757 tests / 0/0/0**；合计 **1853 PASSED / 0 FAILED**；相对基线 1811/0 净增 42（纯28+r2 14），P016 语言/ArchUnit 全绿。两次 `compileRtsAutoCoreJava compileRtsAutomationJava` 生产真实编译成功。

## 3. 未做/缺口（如实，不冒称完整）

1. **流体执行入口 NEED_SHARED_CHANGE**：`TransferExecutor` 当前只完成物品 COUNT 手势/读回；对 Unit.MB 的 TransferStep 在开窗读后以零点击 CANCELLED `RTS-INT-016` 拒绝，**不能完成流体转移**。`FluidStepBridge` 已委托 P038 数学并可映射单个容器单元 move/校验归壳，但 P041 `WindowSnapshot` 只有物品槽/游标，没有 P038 `FluidEntity` 双视图/超级缸/壳位观察入口，也没有真实 P038 执行适配给 P042 消费；真实流体需共享适配后再接 TransferRun READBACK/收据（mB 与容器实体只计一次、壳未归位不计已存）。勿称 P042 已支持流体实际执行。
2. **真实 MC/服务器确认 BLOCKED_MC_TEST_HARNESS / SERVER_ACK_UNAVAILABLE**：P041 真实桥 `clickOutcome` 恒空→所有真实点击收据为 provisional UNKNOWN；本包按 P041 边界严格把 TIMEOUT/UNKNOWN 保持 UNCONFIRMED，不把客户端预测增量当成功。因此真实/实机路径可规划/发安全点击/读回/超时 UNCERTAIN，但**不会完成 CONFIRMED 成功终态**；COMPLETED/PARTIAL 成功路径仅由 fake bridge 返回 ACCEPTED 并实际改槽/游标的无头集成测试证明。真实容器拒绝/回滚/延迟/流体/游标归位/窗口让出均未实机，不冒称运行。
3. 只支持 item COUNT 的 PICKUP/PLACE button0/1；不实现 QUICK_MOVE/SWAP_HOTBAR/PICKUP_ALL/DROP 手势。半栈/整栈/小批量规则覆盖 §6，但未处理容器特殊槽（输出/燃料/饰纹）语义，仅 P041 P033角色授权拒发兜底。单步最大64物品/目标容量按 observed maxStack；整容器整单元有预检但未实机复杂 modded 容器。
4. player ref 识别是公开 providerId/PlayerKey 约定，未接真实 P031/P034-P037目录；缺目录/不能开窗由 P041 FAILED→CANCELLED INT004，真实 non-vanilla adapter 仍受 P041 仅 vanilla 范围限制。
5. `TransferExecutor` 注入 StorageService 只用于 reconcile 新观察；运行期读回以 P041 同窗口快照为权威，不合并外部缓存；真实 `StorageService.snapshot` 对玩家/端点返回 UNKNOWN 时不冒险确认。`RtsServices` 注入已保存但本版未动态查找服务；`Ticker` 仅 `tickerTick` 暴露，advance 用显式 tick（调用方需传同源世界 tick），无墙钟/线程/sleep/磁盘/网络。
6. 动态 P043/P049/P067 账本/恢复/caller 未接；不写 ReservationLedger/可用量/noteInFlight，不改预留；`TransferRun.receipts()`/`result()`供后继做增量应用且不得重复应用。无实机、无真实 MC、无独立 reviewer、未打包。
7. 偏离/解释：`TransferExecutionMachine.NextAction/ActionKind`、`ReceiptClassifier.Classification`、`TransferRun` 为 P042 新包自有 API 形状（不改冻结 API）；`start` 同 planId 重放返回原 run（不往不可变终态结果写 RES011），其他 run 冲突才 RES011；`UNKNOWN` 即便有客户端读回增量仍不确认（较表更保守，与 P041 SERVER_ACK_UNAVAILABLE 一致）；`TransferReconciler` 派生新收据不改原封存收据。

## 4. 实机/后继步骤（未做）

P147/真实客户端提供同源 Ticker/WorldQuery/PlayerControl/P041 McWindowGameBridge，先补齐可信服务器事务确认与 P038 流体双视图观察；用真实 vanilla chest/furnace/hopper 逐项：真开窗身份/布局→整栈2击→半栈→小批量余额回源→目的拒绝/部分/回滚/超时 unknown→游标无位 INT010 不强关→玩家接管 YIELDED 不关玩家窗→重登 reconcile 新 snapshot 只读。当前全部未做。
