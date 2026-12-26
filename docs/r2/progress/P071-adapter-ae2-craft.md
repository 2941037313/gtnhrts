# P071 · AE2 网络代工、请求跟踪与续取 — 交接收口

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(真实AE2终端/代工/回执适配与宿主接线)**
- 分支/worktree：`pkg/P071-adapter-ae2-craft` @ `.agents/worktrees/P071-adapter-ae2-craft`；从 `309e8486`（含 P064 代码 `2afb5848`，123包）新建，完整基线核验后把最新主线 `rewrite-v2@50da1f6a`（含 P124）合入功能分支；提交 `e3963fa9` feat、`471cf23f` test、`4d7efc4b` merge；后续测试夹具改名与本文档提交见最终回执，未自行合入/推送 `rewrite-v2`。
- 精确写集：按 P071 §3 新增 **5 纯生产 + 5 适配生产 + 3 纯测(15) + 2 R2 测(15) + en/zh 语言2(各20键)** = **17** 源码/测试/资源路径 + 本交接：
  - `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/ae2/`：`package-info`、`Ae2RequestTracker`、`Ae2NetworkGate`、`Ae2ContinuationPlanner`、`Ae2CraftGate`。
  - `src/rtsAutomation/java/com/gtnhrts/rts/automation/production/ae2/`：`package-info`、`Ae2TerminalReader`、`Ae2RequestPort`、`Ae2WindowVerifier`、`Ae2RequestEvidence`。
  - `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/ae2/`：`Ae2EmptyNetworkTest`(4)、`Ae2RequestStateTest`(6)、`Ae2ContinuationTest`(5)。
  - `src/test/java/com/gtnhrts/rts/automation/production/ae2/`：`Ae2WithdrawalTest`(10)、`Ae2CraftRequestTest`(5)。
  - `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.production.ae2.lang`：各20键（11 state +6 diag +3 evidence），键集完全一致，UTF-8 无 BOM，统一 `rts.automation.production.ae2.*` 前缀；没有 UI 新文案/新命令/新码。en_US 的 `diag` 键为语言资源说明，Java 只写稳定 `RTS-EXEC-*` 码/稳定 detail token，不把文案用于判断。

## 前置/实际接口核对

- **C05 实际已存在**：`api.plan.Ae2Port { submit(Ae2Request draft); poll(String requestId); }`、`Ae2Request`（12组件 record，draft 为 DRAFT，confirmed≤requested）、`Ae2RequestKind { WITHDRAW_EXISTING, CRAFT_REQUEST }`、`Ae2RequestState { DRAFT, RECORDED, SUBMITTED, AWAITING, PARTIAL, CONFIRMED, TIMEOUT, STORAGE_UNAVAILABLE, PERMISSION_DENIED, WINDOW_INTERRUPTED, FAILED }`、`ReceiptStatus`、`PlanDeviation` 均未改，直接复用。
- **C02/P017 实际可调用**：`api.ledger.ReservationLedger`、`ReservationRequest`、`ReservationKind.SUPPLY`、`ReservationId`、`FindReservation`、`Reserve/Confirm/Release/MarkLost`。本包没有复制账本类型/实现，`Ae2RequestPort.reservationLedger(ReservationLedger,TaskResolver,KeyResolver)` 只做薄委托：reserve `kind=SUPPLY,match=EXACT,sourceSlot=null,ttlTicks=0`；confirm 已确认量；partial/terminal 时对剩余 hold释放或丢失；R2 用实现该真实接口的 stub 验证调用参数和剩余量结算（不冒称跑真实账本持久化）。
- **P036 实际只有只读端点**：真实 `automation.storage.ae2` 有 `Ae2TerminalProvider implements StorageProvider`、`Ae2TerminalProbe`、`Ae2TerminalGateway/Catalog/Cache/Bridge`，能读同步稳定库存/`Ae2SyncState`/`canWithdrawExisting`/`emptyConfirmed`；**没有**可制作项/CPU/样板能力，**没有** `CRAFT_REQUEST`/`WITHDRAW_EXISTING` 提交、轮询、收据、权限/电量/接入点字段或真实网络包 API。`Ae2TerminalBridge` 的公开类名探测不是可校准的真实 AE2 交互；本包不读取/反射 `appeng.*`，不修改 P036，不伪称已实机。
- **P064 实际接口已合入**：`api.plan.PlanService/Plan/PlanStatus`、`automation.plan` 的 `PlanServiceAdapter/PlanRequestFactory/PlanSnapshotSource` 可只读消费；本包不调用求解器、不改 Plan、不选择站点/驱动阶段、不取料、不建账本副本、不写 AE2 配置。

## 实现

### 纯逻辑（`autocore.production.ae2`，只依赖 JDK + `api.plan`/`api.storage`/`api.resource`）

- **`Ae2NetworkGate`**：`TerminalView` 的纯判定。只接受 `terminalPresent && fullySynced && observationCurrent && gridIdentity` 为服务端确认非未知（null/blank/`unknown`/`unconfirmed*`/`predicted:*` 均拒）且非多网络歧义、`permissionAllowed && inRange`、`powerAvailable && accessPointReady`、`snapshot.source()==AE2_TERMINAL && confidence==CONFIRMED && diagnosticCodes.isEmpty()`、所有 entry confidence 为 CONFIRMED/OBSERVED、`stableSyncTicks>=16 && sinceSyncTicks>=25`。全部满足且所有 entry amount≤0 才 `EMPTY_CONFIRMED`；存在正量则 `CONFIRMED_STOCK`；其余 `UNKNOWN`+`RTS-EXEC-017`。权限/范围→`PERMISSION_DENIED/018`；电量/接入点→`STORAGE_UNAVAILABLE/019`；顺序固定，不把未知当空/0。`confirmedAmount` 只对 confirmed AE2 TERMINAL 快照按 canonical key 汇总，溢出返回0（fail-closed）。
- **`Ae2CraftGate`**：`CraftObservation(confirmed,craftable,sourceRef,code,detail)` + `Decision(allowed,code,detail)`。仅 `kind==CRAFT_REQUEST`、网络 `usable()`、`observation.confirmed()`、`requested>0 && craftable>=requested` 才允许；未确认/不足→`RTS-EXEC-017`（`craftableUnconfirmed`/`craftableInsufficient`）；网络权限/电量状态原码 018/019 透传；非 craft kind 直接拒。没有样板/CPU/配置写入代码或逻辑。
- **`Ae2RequestTracker`**：实例内不可变请求记录 + 连续断窗计数。`record(draft)` 仅新 DRAFT、`requested>0,confirmed==0`；同 id 永远返回原记录，不覆盖/不重开。`DRAFT→RECORDED→SUBMITTED→AWAITING→PARTIAL|CONFIRMED`；`applyReceipt` 仅 `CONFIRMED`（observed 必须==requested）或严格推进的 `PARTIAL` 才改 `confirmed`；`UNCONFIRMED/STALE` 保持原量，`FAILED` 显式失败不计数；非法 receipt/回退/过量抛参数错、无副作用。`timeoutDue` 从 `submittedTick` 起整 120 tick；`markWindowInterrupted` 首次→`WINDOW_INTERRUPTED`，普通 pending/确认进展清零连续计数，连续第二次→`FAILED`（保留证据、不循环）。`fail` 仅显式失败目标且 terminal 幂等；支持从已有不可变 records 恢复 tracker（DRAFT/重复拒绝）。
- **`Ae2ContinuationPlanner`**：只读纯计划，不记录/不预留/不发。`Outcome { CONTINUE, NONE, FAILED }`；`PARTIAL` 或 `STORAGE_UNAVAILABLE/TIMEOUT`（仅 automatic=true 可）且 `observedConfirmed==original.confirmed`、`remaining=requested-confirmed>0` 时，以新 `requestId`、`continuationOf=原id`、`requested=remaining`、`confirmed=0`、`state=DRAFT`、`submittedTick=0` 生成新 draft；`PARTIAL` 同 terminal；`STORAGE_UNAVAILABLE/TIMEOUT` 自动可换同 grid 的其他 terminal、gridIdentity 必须相同；WITHDRAW 需 fresh confirmed stock 覆盖 remaining；CRAFT 需 fresh craftable 确认覆盖 remaining；未确认/不足/权限/网络未知→FAILED 对应码，LIMIT/FAILED/WINDOW_INTERRUPTED/AWAITING/SUBMITTED/RECORDED/CONFIRMED/PERMISSION_DENIED 不产新 draft；手动 STORAGE_UNAVAILABLE 显式 FAILED `019 manualNoFailover`；original 同 id/旧量/旧量不匹配均拒。adapter 额外检查已有任何 `continuationOf==原id` 则 NONE `continuationAlreadyExists`，不开第二笔。

### 适配层（`automation.production.ae2`，无 MC/AE2 类/包/文件/反射/睡眠/墙钟）

- **`Ae2RequestPort implements Ae2Port`**（fake/注入端口）：
  - `submit(draft)`：先 `tracker.record` 落请求记录/收据意图（同 id 幂等返回，不重复）；读只读 terminal facts + network gate，读 window verifier + kind gate。校验失败→写稳定码 evidence/receipt，请求显式 `FAILED/PERMISSION_DENIED/STORAGE_UNAVAILABLE`；不调用 transport、不 reserve。通过后才 `SupplyLedger.reserveSupply`（C02 SUPPLY）；ledger拒绝→显式 FAILED `RTS-RES-*` 并写 `ledgerReserveRejected`，不 dispatch。成功返回 `RECORDED`（稳定引用含 grid/terminal/reservationId/tick/证据引用，不含 UI 文案/NBT/网络地址）。
  - `poll(id)`：未知/null 返回 null，不改造已有记录。`RECORDED` 首 poll 重读 terminal/window/craft/stock 再 gate；通过才 `beginSubmit`（submittedTick=当 tick），调用 `Transport.dispatch` 恰好一次；ACCEPTED→`AWAITING`；UNCERTAIN/异常→`AWAITING` 但绝不再次 dispatch；拒绝/权限/电量失败→显式失败并释放未占用 SUPPLY，或 WINDOW_INTERRUPTED 首中断保留 hold；之后 `AWAITING/WINDOW_INTERRUPTED` 才调用 `Transport.poll` 查回执。`CONFIRMED`→账本 confirm 全量→请求 CONFIRMED；`PARTIAL`→confirm 已确认增量、释放余量 hold→请求 PARTIAL；`UNCONFIRMED/STALE`/异常→不计数；120t 无确认到账→`STORAGE_UNAVAILABLE/019`（`TIMEOUT` receipt，保留已确认量，账本 markLost 剩余 hold）；连续第二次 WINDOW_INTERRUPTED→FAILED（020，markLost 剩余 hold）；权限/存储/显式失败 receipt→显式失败+markLost剩余且终态不再 poll/dispatch。终态 poll/submit 幂等、无重放。
  - `planContinuation/continuationDraft/continueRequest`：只读规划（不 reserve/不发），返回 draft 由调用方提交 或 `continueRequest` 显式 submit（仍只返回 RECORDED，首 poll 才 dispatch）；手动失败不自动换源，自动换仓只产出新证据 draft 交 P073 复算，不自行改 Plan/生成 PlanDeviation。
  - 记账：`reservationLedger(ReservationLedger,TaskResolver,KeyResolver)` 薄委托真实 P017/C02 API；无自有账本/持久化/任务状态。
  - 恢复/重登：tracker 可从 records 恢复；已 `AWAITING` 只 poll 不 dispatch；已 `SUBMITTED`（异常恢复中间态）转 AWAITING不重发；已 `RECORDED` 未发可首 poll dispatch 一次；reservationId 从 evidence 重新绑定账本；window 连续计数在恢复 `WINDOW_INTERRUPTED` 时仍按已有状态+1失败。无持久化文件，重启需宿主提供保存的 records；`receipts()` 是实例内只读副本，非持久收据/不是 C05 全局 Receipt。
- **`Ae2TerminalReader`**：`TerminalRead`（terminalPresent/fullySynced/observationCurrent/gridIdentity/terminalRef/ambiguous/permission/inRange/power/accessPoint/stable/since/snapshot）+ `CraftabilitySource`（返回纯 `Ae2CraftGate.CraftObservation`）。所有读取由注入只读 `TerminalSource/CraftabilitySource` 提供；异常/null→`TerminalRead.unavailable()`/`CRAFT_UNCONFIRMED`，不猜0。`matchesRequest` 要求 grid 规范化相同、terminalRef 精确相同；不缓存、不点击、不打开窗口、不写库存。
- **`Ae2WindowVerifier`**：注入只读 `WindowSource`→`WindowFact{State OPEN,INTERRUPTED,PERMISSION_DENIED,OUT_OF_RANGE,UNAVAILABLE}`。只接受 OPEN、非未来 observedAtTick、terminalRef 精确匹配、refs 非空；INTERRUPTED/UNAVAILABLE/身份不符→020；权限/范围→018；异常/null 保守 unavailable/020；不关闭/重开/抢占窗口。
- **`Ae2RequestEvidence`**：稳定证据 `Evidence`（version=1，固定字段 `code/detail/grid/terminal/receipt/reservation/interruptions/tick`，percent-escape 不受分隔符注入，总 token≤16384，值/码/detail 校验）+ `Receipt(receiptId,requestId,action,state,requested,confirmed,observed,tick,evidence)` 只存稳定 token/引用，不回写 UI 文本/异常原文/玩家名/NBT/网络地址。每次提交/拒绝/SUBMITTED/AWAITING/RECEIPT/WINDOW_INTERRUPTED/TIMEOUT/FAILED 均 addReceipt（实例内），可 `receipts()/receiptsFor(id)` 读。

## 边界映射与测试证据

| P071 §7 / C05 边界 | 测试与证据 |
|---|---|
| 1 未稳定/未确认空网络不当空（017） | `Ae2EmptyNetworkTest.emptyRequires...`、`Ae2WithdrawalTest.unsynced...`/`Ae2CraftRequestTest.craftPermission...` 同步空/未 synced 被拒；空/未确认不清其他状态、不 reserve/dispatch |
| 2 稳定 CONFIRMED 空网络仅该网络 | pure `emptyRequires...`/`zeroEntry...`：空 entries/零条目→EMPTY_CONFIRMED，正量→CONFIRMED_STOCK；adapter 无缓存修改/无旧快照覆盖（P036 cache 未触碰） |
| 3 未同步/无终端/多终端身份不明→UNKNOWN017 | `Ae2EmptyNetworkTest.emptyRequires...`（terminalMissing、grid null/sentinel、ambiguous）；adapter identity mismatch/unknown gate 拒 |
| 4 权限/范围/电量/AP 显式失败且不绕 | pure `permissionRangePower...`；R2 `unsyncedEmpty...` permission→018、power→019、window→020 均无 reserve/dispatch；`Ae2CraftRequestTest...` |
| 5 120t 无到账→STORAGE_UNAVAILABLE019；自动/手动 | `Ae2RequestStateTest.timeout...`；R2 `Ae2WithdrawalTest.unconfirmedOrStale...` 到 tick=submitted+120→STORAGE_UNAVAILABLE/lost hold、无重发；`storageUnavailableManual...` 手动019 auto只产 draft；`Ae2CraftRequestTest...` craft timeout |
| 6 部分到货仅记确认量、新id续取余量 | pure `Ae2RequestStateTest.stateTimeline...`/`invalid...`；R2 `partialWithdrawal...`/`craftPartial...`：原单 confirm4/release6、新 requestId requested=6/continuationOf、原 ID dispatch仅1、全量确认合计10；证据009 |
| 7 窗口中断先核对/连续2次失败/不并发 | pure `secondConsecutive...`；R2 `twoConsecutiveWindow...`：首中断 WINDOW_INTERRUPTED020保留 hold，第二次 FAILED/lost、后续 poll 不再 transport、无 continuation |
| 8 手动失败不悄悄换源/自动换仓留证交P073 | `Ae2ContinuationTest.manualStorage...`、R2 `storageUnavailableManual...`：manual FAILED019 manualNoFailover；auto 产 DRAFT 同 grid 可换 terminal，不 reserve/不发；`craftPermission...` 等 |
| 9 craftable 未确认不发 CRAFT_REQUEST/不写样板CPU | pure `craftGateOnly...`、`freshNetwork...`；R2 `craftRequestNeedsConfirmed...`/`craftPartial...`/`craftPermission...`：未确认/不足均无 reserve/dispatch；transport 仅收到 CRAFT_REQUEST kind 的声明请求，无模式/CPU副作用 |
| 10 重登/重启/取消只核对、未确认不重放 | R2 `restartOrRelogin...`：AWAITING 恢复只 poll 不 dispatch，RECORDED 首 poll dispatch一次，确认后不重复；`Ae2RequestStateTest...` terminal 幂等。取消/NEEDS_ATTENTION 归 P073/P042，本包无 cancel API，不伪称已实现取消。 |
| C05 E09 / X03 / X04 / 14–16 | E09：withdraw partial4+续取6、120t超时、不重发；X03：空/未同步未知、未确认craftable不发、craft部分续取；X04：取消/重登：仅完成重登只核对确认部分，不重放；取消报告不属本包。C05 14/15/16 分别对应上表行1/2、5–8、9。 |

## 验证

```powershell
# fresh ASCII mirror: %TEMP%\gtnhrts-p087-ascii；JDK25，离线
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.ae2.*" `
  r2Test --tests "com.gtnhrts.rts.automation.production.ae2.*" --offline --console=plain --no-watch-fs
.\gradlew.bat r2Check --offline --console=plain --no-watch-fs
```

- 定向：`BUILD SUCCESSFUL in 35s`；pure **15/15**（Empty4+RequestState6+Continuation5），R2 **15/15**（Withdrawal10+Craft5）；0 fail/err/skip；日志 `%TEMP%\p071-both-2.log` 及最终重跑。
- 整树 fresh（合入 `rewrite-v2@50da1f6a` 后，HEAD merge `4d7efc4b` + 最终 docs/测试命名整理）：`r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**；XML 汇总 `rtsPureTest` **1318 PASSED/0 fail/0 err/0 skip**（311 XML 文件；含 P071 15），`r2Test` **1225 PASSED/0 fail/0 err/0 skip**（261 XML 文件；含 P071 15），合计 **2543/0/0/0**；P016 ArchUnit/语言配对/源码规则全绿。最终重跑日志 `%TEMP%\p071-r2check-final.log`（见最终回执；counts 如无变化以此为准）。
- 静态核对：纯层仅 JDK+rts API，无 MC/AE2/旧代码/Gson/IO；适配层无 `appeng`/`net.minecraft`/旧 `com.gtnhrts.*`/main/网络/线程/sleep/System.out/墙钟/Random/文件；语言20键 en/zh 同键、无 BOM、前缀合法；未改 API/C05/C02/P036/P064/P018/P009/P010/P026/P017/build/CI/旧码/他包/版本。

## 实机步骤与结果 / Caveats

1. **未实机**：没有真实 GTNH/AE2 jar 校准、没有真实 AE2 `ItemRepo`/craftable/CPU/request 网络集成；`Ae2TerminalReader`/`Ae2WindowVerifier`/`Ae2RequestPort.Transport`/`TerminalSource`/`CraftabilitySource` 目前全部由注入 fake/测试实现，接收真实 `ReservationLedger` 的薄委托已由 stub 验证但未跑真实 P017 `ReservationLedgerImpl` 持久化端到端。真实步骤（未执行）：GTNH 真实存档打开 item terminal→同步稳定（≥25/16）读已同步库存；空网络/未稳定观察应 UNKNOWN017；安全终端/无权/越界/断电/AP 不满足应 018/019 无发请求；CRAFT_REQUEST 前核 craftable/CPU 可制作项，未确认不得发；真实初始化后 submit→poll 观察 RECORDED→SUBMITTED→AWAITING→CONFIRMED/PARTIAL；120t无到账/切窗/关闭/玩家抢占必先核对再续取、不重发；退出重登只核对在途。当前结论：**未实机、未打包、未启动客户端**。
2. **`P071` 无真实 AE2 交互 API**：P036 只读快照/Probe 不提供 craftable/请求/回执；真实 AE2 host/adapter（含窗口/电量/AP/权限/craftable/CPU能力/网络身份校准）需后续 P147/真实 AE2 适配/宿主注册，记 `BLOCKED_MC_TEST_HARNESS`/`NEED_SHARED_CHANGE`。本包不反射/不发真实包/不写样板/不规划 CPU/不改 AE2 配置，故 neutral 注入+fake。
3. **状态时序约定**：遵循 P071 §4 `submit` 返回 `RECORDED`/显式失败；为使“先记账后发送”且可恢复，transport 真正 dispatch 延到首次 `poll(RECORDED)`，成功后转 AWAITING（SUBMITTED 仅瞬时/receipt 中可见），之后 poll 仅查回执。若下游要求 submit 内部立刻发送，需 P073/P071 联调口径，但同 id 永不重发原则已由测试锁定。
4. **记账恢复/失败**：`Ae2RequestPort` 无持久化；重启恢复依赖宿主提供保存的 `Ae2Request` records 重建 tracker。reservationId 存于 evidence（稳定 token）；若 ledger settlement 在 partial 的 confirm 后释放剩余失败，请求置 FAILED、不把未确认量当可用、不重试/重放，可能保留账本已确认增量和旧 hold（若 release/markLost 被异常吞掉）供宿主/P017 核对；`safeRelease/safeLose` 对释放/丢失异常保守保留 hold，不伪称已回收。`reservationLedger` 需宿主提供 P030 风格 `KeyResolver` 与 P018 `TaskResolver`，未提供时显式抛错不 reserve。
5. **收据**：本包内部 `Ae2RequestEvidence.Receipt` 列表是实例内证据/测试可读，不是新增 C05 `Receipt`/API、不持久化、不写团队/服务端；P073/P074 若需共享 typed 收据/NEEDS_ATTENTION，需要共享契约/上游协同。`Ae2RequestState.TIMEOUT` 保留枚举但本实现超时按 P071 §5 边界落 `STORAGE_UNAVAILABLE`(019)（`TIMEOUT` 也可由纯 tracker 显式 fail 目标使用）供审阅。
6. **自动换仓只产 draft**：`planContinuation/continuationDraft` 不自行 submit/改 Plan/写 `PlanDeviation`；`continueRequest` 显式 submit 后仍等首 poll dispatch。自动换仓不换 gridIdentity；手动 STORAGE_UNAVAILABLE 失败不产 draft。P071 不实现取消/NEEDS_ATTENTION/Plan 重算，交 P073/P074。
7. **P036 cache / 其他网络**：P071 不读/不清 P036 缓存、不合并网络；EMPTY_CONFIRMED 只证明输入该 confirmed 稳定快照此刻空，其他网络/未知缓存不受影响（因为没有被本包触碰）；旧缓存不能当作本单可用（terminal snapshot 必须 fresh confirmed 且命令由 gate 检查）。真实多终端同网/缓存隔离仍归 P036。
8. **语言/资源**：20 键 en/zh 对称，无新增服务端/UI 命令/网络/团队；detail token 作为证据，不把 UI 文案用于判断。无新增/修改 API；未自行 merge/push `rewrite-v2`。

## 给后继（P073/P074/宿主）

- `Ae2RequestPort` 构造需注入 `TickSource`、`Ae2TerminalReader`、`Ae2WindowVerifier`、`Transport`、`SupplyLedger`（`reservationLedger` 可包真实 P017）+可选恢复 `Ae2RequestTracker`。调用 `submit` 后按固定 tick 节拍 `poll`；`receipts()/find()` 可取证据投影。
- `Ae2RequestPort.planContinuation(...)` 返回纯 `Ae2ContinuationPlanner.Result`；`continuationDraft`/`continueRequest` 用于驱动新 requestId；所有结果仍是 DRAFT/自有 `Ae2Request`，不改 Plan/站点/阶段。P073 负责将结果接 `NEEDS_ATTENTION`/重算/自动换仓审批；P074 可消费 `Ae2Request.state()/evidence()` 与 receipts 生成失败证据。
