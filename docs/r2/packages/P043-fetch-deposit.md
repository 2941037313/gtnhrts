# P043 · 取料/存仓/寄存/回仓/余料编排

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P043 · 取料/存仓/寄存/回仓/余料编排（`P043-fetch-deposit`） |
| 模块 / 源集 | `automation`；`rtsAutoCore`（纯流程规划/参数编解码/寄存记录）+ `rtsAutomation`（指令处理与编排）；测试 `rtsPureTest` + `r2Test`；driver/addon 经 `autocore.storage.flow` 参数与指令 kind 接入 |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-H |
| 顺序 / 前置 / 契约 | 顺序 43；前置 P032（转移计划）、P034（原版容器/背包/光标）、P035（模组容器）、P036（AE2 终端）、P037（LP 请求桌）、P038（流体双视图）、P042（转移执行器）；契约 C02 §3/§4/§6、C03 §3/§7/§9、C01 §2/§3（`InstructionHandler`/`InstructionResult`）、`04` K4/K5/K8/K10 |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/storage/flow/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/flow/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/storage/flow/**`、`src/test/java/com/gtnhrts/rts/automation/storage/flow/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.storage.flow.lang`；修改：无 |
| 后继影响 | P049（恢复核对）、P067（收料/余料）、P070、P073、P118、P123、P126、P129；指令 kind/args 是 addon 取料/回仓的公开入口 |
| 完成后状态 | 五类流程可按指令执行：取料/存仓/寄存/回仓/余料有确定规则；整批/部分/不足/容量/寄存账/回仓/余料可核对；每批经 P032 计划、P041/P042 执行；收据驱动账本；无重放、无丢地、无未授权容器 |

## 1. 四层边界

- **做什么**：纯 `autocore.storage.flow` 定义 `FlowKind`/`FlowRequest`/`FlowConstraints`/`StashRecord`/`FlowArgs`/`FlowState`/`FlowDecision` 与 `StorageFlowPlanner`（批次、来源/目标、保留、寄存、回仓、余料规则）；`automation.storage.flow` 提供 `StorageFlowOrchestrator` 与 5 个 `InstructionHandler`（`automation.fetch`/`automation.deposit`/`automation.stash`/`automation.return`/`automation.surplus`），负责读快照、预留、调 P032 计划、调 P042 执行、按收据更新账本并返回结果。**不做什么**：不算槽位/堆叠/容量/整栈/整单元/余数/背包保留（P032）；不点击/开窗/产生收据（P041/P042）；不读容器/流体内部（P034–P038）；不写账本内部（P017）；不持久化寄存账/不直接写 `DataStore`（`StashRecord` 交 driver 持久化）；不提交 AE2 合成请求/LP 订单（P071/P072）、不撤单/不重发订单；不做库存 UI（P111）；不写 `main`/网络/团队。
- **以什么形式/程度**：纯侧不可变 record + 确定性 `StorageFlowPlanner` + args 编解码；MC 侧 handler 实现 `api.core.InstructionHandler`，每指令状态只放 `InstructionContext.state`，无静态/跨任务缓存；`TransferStepRunner` 隔离 P042 供 r2 测试替身。§6 10 条逐条测试；真实容器/寄存/回仓/余料按 `04 K10` 记“未实机”+步骤。

## 2. 上下文与接缝（只读）

- 只读：`P032`/`P034`–`P038`/`P042` 落盘说明、C01/C02/C03、`P003`/`P004`、`02` §6.4/§7、`04` K4/K5/K8/K10；不读旧代码、不照抄旧取料/存仓实现。
- **P032**：槽位/整栈/容量/余数/流体整单元/背包保留由 P032 `TransferPlanner` 生成 `TransferPlan`；P043 只决定“哪个物品、从哪个来源、去哪个目标、多少量、什么策略”，不重算槽位与容量；P032 不支持背包保留或整单元约束时 `BLOCKED`/`NEED_SHARED_CHANGE`。**P042**：通过 `TransferStepRunner` 适配 `TransferExecutor.start/advance/receipts/result/cancel`；P043 每 tick 调一次 `advance`，读取新增收据；`planId=flowId+":"+batchIndex`（不复用）；P042 的 `UNCONFIRMED/LOST/CANCELLED/PARTIAL` 原样进入状态与结果，不重放；P043 不点击、不开窗。
- **P034–P038**：`StorageService`/`StorageProvider` 读端点与玩家背包快照（玩家背包 `StorageRef` 由 P034 提供）；`StorageId` 目录与授权以 P031 为准；仅在 `CONFIRMED/OBSERVED` 时作为执行依据，`UNKNOWN` 不当空；AE2/LP 仅按 P036/P037 的稳定/同步条件作为来源，不作为 `STASH/DEPOSIT/RETURN` 目标（虚拟聚合/订单语义不支持），违者 `RTS-RES-003`/`RTS-INT-016`；流体量/壳以 P038 为准。
- **P017/P004**：只经 `ReservationLedger`；FETCH 自建 `STOCK`/`TOOL` 预留（`sourceSlot` 来自计划步骤/物理槽；流体锁实体槽，`wholeUnitOnly`），`markLoaded` 以到账背包收据为准、`markLost` 以丢失收据为准、未满足余量 `release`；DEPOSIT/RETURN 仅对调用方显式 `reservationIds` 按收据 `confirm`；STASH 保持 `LOADED` 不 confirm；SURPLUS 不改预留；未覆盖的转出用 `noteInFlight`/`clearInFlight`；他任务预留不触碰；可移动量 = 本任务 `LOADED` + `available` 未覆盖部分，现场与预留不符→`RTS-RES-017` 重算。**P020/P021/P049**：`InstructionHandler` 按 kind 唯一注册；P043 由 automation 装配（P014/P021 的注册入口）登记 5 个 handler，若 core 未提供可注册入口→`BLOCKED`/`NEED_SHARED_CHANGE`；P043 不自建注册表/不改 `TaskService`/`CommandBus`；P049 恢复时先重开/重读取新观察，再调 `StorageFlowOrchestrator.reconcile(request, freshObservation)`（只读、不重放）。

## 3. 精确写集

```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/storage/flow/
  package-info.java FlowKind.java FlowConstraints.java FlowRequest.java FlowArgs.java StashRecord.java FlowTerminal.java FlowObservation.java FlowState.java FlowDecision.java StorageFlowPlanner.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/flow/
  package-info.java StorageFlowOrchestrator.java StorageFlowHandlerBase.java FetchInstructionHandler.java DepositInstructionHandler.java StashInstructionHandler.java ReturnInstructionHandler.java SurplusInstructionHandler.java TransferStepRunner.java StorageFlowWiring.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/storage/flow/
  FlowArgsTest.java FetchDepositPlanTest.java StashReturnPlanTest.java SurplusPlanTest.java
src/test/java/com/gtnhrts/rts/automation/storage/flow/
  StorageFlowOrchestratorTest.java StorageFlowHandlerTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.storage.flow.lang
```
- 只新增上列文件；语言键只用 `rts.automation.storage.flow.*`，中英同键、UTF-8 无 BOM；禁止改 `rtsApi/**`、P032/P034–P038/P042/P049 文件、`build.gradle.kts`、旧源码/旧测试、其它包语言文件。

## 4. 契约与类型（纯包 `com.gtnhrts.rts.autocore.storage.flow`，除注明外不新增 API）

引用不重定义：`api.resource.{ResourceKey,ResourceAmount,MatchMode,Unit}`、`api.storage.{StorageId,StorageRef,StorageSnapshot,Confidence,TransferPlan,TransferReceipt,TransferResult,TransferStatus}`、`api.ledger.{ReservationLedger,ReservationId,ReservationRequest,ReservationKind,Reservation,ReservationDeniedException}`、`api.core.{Instruction,InstructionContext,InstructionResult,InstructionStatus,InstructionPolicy}`、`api.nav.PlayerControl`、`core.runtime.Ticker`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `FlowKind` | `FETCH, DEPOSIT, STASH, RETURN, SURPLUS` | 取料/存仓/寄存/回仓/余料；对应指令 kind：`automation.fetch`/`automation.deposit`/`automation.stash`/`automation.return`/`automation.surplus` |
| `FlowConstraints` | `allowPartial`、`wholeStackOnly`、`wholeContainerOnly`、`preserveHotbar=true`、`allowHotbarForFetch=false`、`maxBatches=8`、`maxClicksPerStep=10`；`defaults(kind)`：FETCH `allowPartial=false`，其余 `true` | 约束与上限；不写配置键；转交 P032/P042 |
| `FlowRequest` | `flowId`、`kind`、`List<ResourceAmount> items`、`List<Long> keepAmounts`（SURPLUS）、`List<StorageId> sources`、`StorageId target`（可空）、`List<StashRecord> stashes`（RETURN）、`List<ReservationId> reservationIds`、`FlowConstraints constraints` | 一次流程的不可变请求；`items` 非空、≤32；`flowId` 非空、唯一；各 kind 字段适用性见 §5 |
| `FlowArgs` | `Map<String,String> encode(FlowRequest)`；`FlowRequest decode(Map<String,String>)`；键：`flow.kind`、`flow.id`、`item.count`/`item.<i>.key`/`item.<i>.amount`/`item.<i>.keep`、`source.count`/`source.<j>`、`target`、`stash.count`/`stash.<k>.{id,storage,key,amount,slot,tick}`、`reserve.count`/`reserve.<k>`、`opt.{allowPartial,wholeStackOnly,wholeContainerOnly,preserveHotbar,allowHotbarForFetch,maxBatches,maxClicksPerStep}` | args 即 `FlowArgs`；值为规范化 key/十进制数/布尔/`StorageId.value`/`ReservationId.canonical`；缺失/未知/重复/越界/超长→`IllegalArgumentException`；不含玩家坐标、聊天、token（`StorageId` 用不透明串） |
| `StashRecord` | `stashId`、`StorageId storage`、`ResourceKey key`、`long amount`、`int slotIndex`（-1=未知）、`long recordedAtTick` | 寄存凭证；只按实际确认收据生成；由 driver 持久化/回传；P043 不落盘 |
| `FlowObservation` | `long tick`、`List<StorageSnapshot> storages`、`StorageSnapshot playerInventory`、`Set<StorageId> unavailable` | 同 tick 只读观察；`UNKNOWN`/未列出的不参与；不跨 tick 拼接 |
| `FlowState` | `int batchIndex`、`Map<String,Long> confirmed`、`Map<String,Long> residual`、`List<StashRecord> stashes`、`List<String> appliedReceiptIds`、`boolean anyWorldChange`、`boolean unknown`、`String lastErrorCode` | 不可变进度；`appliedReceiptIds` 防重复记账；`batchIndex` 单调 |
| `FlowTerminal` / `FlowDecision` | `FlowTerminal { COMPLETED, PARTIAL, FAILED, CANCELLED, UNCERTAIN }`；`FlowDecision(kind, from, to, item, amount, constraints, terminal, errorCode, evidence)`：`MOVE`/`DONE` | 纯规划输出：下一批移动或终态；不执行、不写账本 |
| `StorageFlowPlanner` | `FlowDecision next(FlowRequest, FlowState, FlowObservation)`；`FlowDecision finish(FlowRequest, FlowState, String errorCode, long tick)` | 无状态纯函数；同输入同输出；按 kind 规则选源/目标/量，未满足即终态 |
| `StorageFlowOrchestrator`（automation） | `begin/tick/cancel/reconcile`；`@MainThread`；构造注入 `RtsServices`/`StorageService`/`ReservationLedger`/`PlayerControl`/`Ticker`/`TransferStepRunner`/`StorageFlowPlanner` | 读快照→预留→P032 计划→P042 执行→按新增收据更新账本/状态→终态；每指令一实例，无静态 |
| `TransferStepRunner` / `StorageFlowHandlerBase` / 5 个 `*InstructionHandler` / `StorageFlowWiring` | `TransferStepRunner.start(plan)/advance(run, tick)/receipts(run)/result(run)/cancel(run, reason, tick)`；handler `kind()/begin/tick/reconcile`；wiring 用 P042 `TransferExecutor` 实现 runner 并注册 handler | `StorageFlowHandlerBase` 解析 args/调 orchestrator；`reconcile` 只读；wiring 由 automation 装配调用；handler 不直接触碰 MC |

## 5. 实现规格

**指令/参数/生命周期**：5 个 handler 的 `kind()` 为 §4 的稳定 kind；driver/addon 用 `FlowArgs.encode` 生成 `Instruction.args` 并提交 `InstructionPolicy.world(timeoutTicks>0, cancelOnYield=true)`；`begin`：`decode` 失败→`FAILED`（`RTS-RES-007`，零动作）→ 校验 `request` 与 `kind` 适用性 → 读 `FlowObservation`（含玩家背包）→ 预检/预留 → 返回 `RUN` 或终态；`tick`：先看 `cancelRequested()`/`PlayerControl.canAutoRun()`；有活动 P042 运行则 `advance(tick)` 并按新增收据调账；否则 `planner.next` → 若 `MOVE` 则调 P032 `TransferPlanner` 生成 `TransferPlan`、调 `TransferStepRunner.start`、进入运行；若 `DONE` 则终态；`InstructionContext.state` 只放本指令运行态（request/state/activeRun/terminal）；`begin` 只执行一次，`tick` 终态后返回同一终态，不重复开窗/计划/点击；`planId=flowId+":"+batchIndex` 不复用。

**五类流程规则**：

| kind | 行为 |
|---|---|
| `FETCH` | `sources` 按序；`maxBatches` 内逐批取到背包（主背包优先，`allowHotbarForFetch` 控制热栏；`preserveHotbar` 保护工具/热栏）；每批前重读来源与背包；按计划来源槽预留 `STOCK`（工具/模具用 `TOOL`；流体锁实体槽、`wholeUnitOnly`；整单元不拆 `RTS-RES-008`）；`CONFIRMED/PARTIAL` 到账背包→`markLoaded(confirmed)`；`LOST`→`markLost(lost)`；`UNCONFIRMED`→停、不记账、结果 `UNCERTAIN`；不足：`allowPartial=false`→预检/首批前 `FAILED`（`RTS-RES-002`，零动作）；`true`→取可用部分、余量 `residual`、`PARTIAL`；终态释放未用预留；AE2/LP 仅在 P036/P037 报稳定 `CONFIRMED` 且窗口可取时作为来源，否则 `RTS-RES-013`；不让 P043 提交 AE2 制作/LP 订单。 |
| `DEPOSIT` | 从玩家背包存到 `target`（`target` 必填）；可移动量=本任务 `LOADED` 预留 + `available` 未覆盖部分；他任务预留/未授权不触碰；目标空间不足：`allowPartial=false`→预检 `FAILED`（`RTS-RES-016`，零动作），`true`→存入可容部分、余量留在背包 `residual`、`PARTIAL`；收据 `CONFIRMED` 后：有 `reservationIds` 则 `confirm(confirmed)`，无则 `clearInFlight`；发送前对未被预留覆盖的转出 `noteInFlight`，收据后 `clearInFlight`；不丢地、不放入未列出的容器。 |
| `STASH` | 目标=`target`（必填）或 `sources` 中第一个可用且有空间的容器（排除玩家背包、AE2/LP、未知/未授权）；只移动本任务 `LOADED`/未覆盖可用部分；寄存不改变归属：不对预留 `confirm/release`（保持 `LOADED`）；每笔 `CONFIRMED` 生成 `StashRecord`（实际 `StorageId`/key/amount/槽/`tick`）放入状态与结果证据；`PARTIAL` 时只记已存部分；无合法目标→`FAILED`（`RTS-RES-003`/`RTS-INT-016`，零动作）。 |
| `RETURN` | 按 `stashes` 顺序回仓，目标为 `stash.storage`；该仓储不可用/已满时仅可退回显式 `target`，不得改投未记录容器；保证回仓量不超过背包中该 key 可移动量；收据 `CONFIRMED` 后按 `reservationIds` `confirm`；余量留背包并记 `residual`；仓储缺失/满→`PARTIAL` + `RTS-RES-003`/`016`，无任何可用目标→`FAILED`（零动作）；不改写 `StashRecord` 历史，成功回仓在证据中记 `stash.<id>.returned`。 |
| `SURPLUS` | `items` 给 `amount`（当前持有）与 `keep`（保留在背包）；移动量=可移动量中超过 `keep` 的部分；工具/装甲/未列出的 key/他任务预留不移动；目标=`target` 或 `stashes`；容量不足或无目标→留在背包并记 `residual`（不丢、不销毁、不强制清空）；`residual=0`→`COMPLETED`，否则 `PARTIAL`；收据驱动 `noteInFlight`/`clearInFlight`；不改预留（除非调用方另给 `reservationIds`）。 |

**终态/错误**：全部请求量达成（SURPLUS/STASH 无 residual）→`COMPLETED`；有确认量且仍有 `residual` 或未完成项→`PARTIAL`（`RTS-INT-015`/`RTS-RES-012`）；预检/预留失败且零世界动作→`FAILED`（`RTS-RES-001/002/003/008/010/016/017`、`RTS-INT-016`、`RTS-INT-007`）；取消/接管且零世界动作→`CANCELLED`；已有确认动作→`PARTIAL`（不报 `CANCELLED`，C01）；任一 `UNCONFIRMED`→`UNCERTAIN`；不改写已确认量、不重放。`InstructionResult` 的 `code` 取首个阻断码，`messageKey=rts.automation.storage.flow.result.<status 小写>`，`evidence` 键稳定：`flow.id/kind`、`batch.index`、`plan.id`、`item.<key>.requested/confirmed/residual`、`stash.<id>`、`reserve.<id>`、`receipt.<id>`、`error`；不放玩家坐标/聊天/NBT 明细；**账本/线程/幂等**：只经 `ReservationLedger`，不建第二套库存/预留缓存；任何 `markLoaded/confirm/markLost/release` 必须有对应 `CONFIRMED/PARTIAL/LOST` 收据且 `amount<=confirmed`；同一 `receiptId` 只应用一次（`appliedReceiptIds`）；`UNCONFIRMED` 不 `markLoaded`/不 `confirm`、不重放，交 P022/P049/玩家核对；预留失败（`ReservationDeniedException`）转 `FAILED`（`RTS-RES-*`），不部分建立，已建立的未用部分释放；不自动回滚已确认部分。handler 全部 `@MainThread`，纯规划/编解码 `@AnyThread`；不建线程、不 sleep、不磁盘/网络、不用墙钟；时间只用 `InstructionContext.tick()`/`Ticker` 与指令 `timeoutTicks`；每 tick 至多推进一批/一次 P042 `advance`（其每 tick 至多一次点击）；异常在 handler 边界转 `UNCERTAIN`/`FAILED` 并带证据，不当作成功、不遗留未记账动作。

## 6. 边界条件表（10 条）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 取 32 库存 20（`allowPartial=false/true`）；两任务争同一批实物 | 前者 `FAILED`（`RTS-RES-002`）零动作；后者取 20、余 12、`PARTIAL`、`markLoaded(20)`、未用 `release`；被拒预留→`FAILED`（`RTS-RES-002`/`010`）、不部分建立、不影响先到者 | `FetchDepositPlanTest`、`StorageFlowHandlerTest`、`StorageFlowOrchestratorTest` |
| 2 | 存 32、目标仅容 20 | `allowPartial=false`→预检 `FAILED`（`RTS-RES-016`）零动作；`true`→存 20、余 12 留背包、`PARTIAL`；无丢地 | `FetchDepositPlanTest`、`StorageFlowHandlerTest` |
| 3 | 寄存目标为 AE2/LP/未列出/未知容器 | 拒绝 `RTS-RES-003`/`RTS-INT-016`，零动作、无 `StashRecord`；不猜容器、不换目标 | `StashReturnPlanTest` |
| 4 | 寄存 16 成功确认 | 生成 `StashRecord`（实际容器/key/16/槽/tick）入结果证据；预留保持 `LOADED` 不 `confirm`；无收据不生成 | `StashReturnPlanTest`、`StorageFlowHandlerTest` |
| 5 | 回仓时记录容器已满/缺失且无显式 `target` | 余量留背包并记 `residual`，`PARTIAL`（`RTS-RES-003`/`016`）；不存入其他容器 | `StashReturnPlanTest` |
| 6 | 回仓成功且给 `reservationIds`；同一收据重复读取 | 按 `confirmed` 调 `confirm`；重复收据不二次入账；返回 `stash.<id>.returned` 证据 | `StorageFlowOrchestratorTest` |
| 7 | 余料：持有 20、`keep=8`、目标仅容 10 | 移 10、余 2 留背包，`PARTIAL`；工具/未列出 key/他任务预留不动；不丢不销毁 | `SurplusPlanTest` |
| 8 | 流体 600mB 需求、只有 1000mB 单元/整单元约束 | P038/P032 拒绝拆分 `RTS-RES-008`，零点击；不部分装；余量/壳按 P038 记，壳未归位不计已存 | `FetchDepositPlanTest` |
| 9 | P042 返回 `UNCONFIRMED`/超时/窗口丢失 | 流程 `UNCERTAIN`；不 `markLoaded`/不 `confirm`；不重放；证据含 `plan.id`/`receipt`/`error`；交 P022/P049 | `StorageFlowOrchestratorTest` |
| 10 | 暂停/急停/接管/取消后有部分批次完成；重登 `reconcile` | 停发新批次、当前批由 P042 收尾/让出；零动作→`CANCELLED`、有确认→`PARTIAL`；`reconcile` 只读不预留/不开窗/不点击：全部在期望处→`COMPLETED`、部分→`PARTIAL`、均未变→`CANCELLED`、否则 `UNCERTAIN`；P049 重开后带新观察复核 | `StorageFlowHandlerTest`、`StorageFlowOrchestratorTest` |

## 7. 施工步骤

1. 读 P032/P034–P038/P042 落盘说明与 C01/C02；确认 P032 计划入口（含背包保留/整单元）、P034 玩家背包 `StorageRef`、P036/P037 稳定判断、P038 流体/壳、P042 `TransferRun` 与 `TransferReceipt` 字段、P020 指令注册入口；缺关键入口→`BLOCKED`/`NEED_SHARED_CHANGE`。
2. 写纯 `autocore.storage.flow`：`FlowKind`/`FlowConstraints`/`FlowRequest`/`StashRecord`→`FlowArgs`→`FlowObservation`/`FlowState`/`FlowTerminal`/`FlowDecision`→`StorageFlowPlanner`；先冻结 args 键、保留/寄存/回仓/余料规则与终态映射。
3. 写 `StorageFlowOrchestrator`：快照读取、预留/记账、P032 计划调用、`TransferStepRunner` 生命周期、状态推进、`reconcile`；再写 `StorageFlowHandlerBase` 与 5 个 handler、`StorageFlowWiring`（用 P042 `TransferExecutor` 实现 runner 并注册）。
4. 写 4 个纯测试与 2 个 r2 测试；用 fake `TransferStepRunner`/`StorageService`/`ReservationLedger`/`PlayerControl`/`Ticker`，不启动客户端、不连真实容器/流体；跑 §8、真实交互按 `04 K10` 写“未实机”+步骤并提 PR，不改写集外文件。

## 8. 验证命令（可复制）

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。

```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.storage.flow.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.flow.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsAutoCore\java\com\gtnhrts\rts\autocore\storage\flow -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)"
```
期望：前三条 `BUILD SUCCESSFUL`、0 failed；末条无匹配（`autocore.storage.flow` 零 MC/旧代码）；`rtsPureTest` 不被破坏；**实机：未做**（无头仅 fake；真实取/存/寄存/回仓/余料按 PR 步骤复核）。

## 9. GitHub 交付

- 分支 `pkg/P043-fetch-deposit`（从含 P038/P042 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-storage): add fetch, deposit, stash, return and surplus flows`、`test(r2-storage): cover batch partial, stash ledger, return and surplus`；PR 标题 `[P043] 取料/存仓/寄存/回仓/余料编排`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`；正文按 `04` §5.2（写集/指令 kind 与 args/五类规则/账本与收据/命令输出/未实机+步骤/偏离）；不合并、不 force push。

## 10. 红线与回执

- 红线：只写 §3；不改 `rtsApi`、P032/P034–P038/P042/P049、构建/CI/旧代码；不重算槽位/容量/整栈/整单元（P032）；不直接点击/开窗/读数（P041/P042/P034–P038）；不写 `ReservationLedger` 内部/第二套库存缓存；不对 `UNCONFIRMED` 记账/重放；不丢地/销毁/强制清空背包；不把物品存进未授权/未记录容器；不提交 AE2 请求/LP 订单、不撤单；不持久化 `StashRecord`、不写 `DataStore`；不建线程/墙钟/静态缓存；不新增 `RTS-*` 码；不写团队/服务端。**回执**（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做+步骤；偏离/未解决（含 P032 计划/背包保留、P020 注册入口、P036/P037 稳定判断、P038 流体入口缺失时的 `NEED_SHARED_CHANGE`）；给后继：P067 用 `automation.surplus`/`FlowArgs`；P049 用 `reconcile(request, freshObservation)` + 重开后的观察；P118/P123/P126/P129 用 `FlowArgs.encode` 与 5 个 kind 提交指令，不 import `automation.storage.flow` 内部实现。
