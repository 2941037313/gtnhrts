# P043 · 取料/存仓/寄存/回仓/余料编排 — 交接

- 状态：**DONE_WITH_CAVEAT（待总控终审；纯逻辑+fake，未实机/未打包）**。
- 分支/worktree：`pkg/P043-fetch-deposit` @ `.agents/worktrees/P043-fetch-deposit`；基于当前 `rewrite-v2@17722776`（含 P032/P034–P038/P041/P042/P020/P021 等已合入树；本包不改它们）。提交：`feat(r2-storage)`、`test(r2-storage)`、docs（哈希见最终回执）。
- 精确写集（§3 全新增，无修改既有文件）：纯 `autocore/storage/flow/**` 11；automation `storage/flow/**` 10；`rtsPureTest/.../autocore/storage/flow/**` 4；`src/test/.../automation/storage/flow/**` 2；`automation.storage.flow.lang` en_US/zh_CN 各7键；本交接1。共 **30 路径全A**。未改 `rtsApi`、P032/P034–P038/P041/P042/P049、build、旧码/旧测试、他包语言。

## 1. 新增生产（21）

### 纯 `com.gtnhrts.rts.autocore.storage.flow`（11）
- `FlowKind`：`FETCH/DEPOSIT/STASH/RETURN/SURPLUS`，`instructionKind()`=`automation.fetch/deposit/stash/return/surplus`。
- `FlowConstraints`：`(allowPartial,wholeStackOnly,wholeContainerOnly,preserveHotbar=true,allowHotbarForFetch=false,maxBatches=8,maxClicksPerStep=10)`；`defaults(kind)` FETCH 的 allowPartial=false，其余 true；maxBatches/maxClicksPerStep 1..64。
- `FlowRequest`：`(flowId,kind,List<ResourceAmount> items,List<Long> keepAmounts,List<StorageId> sources,StorageId target(runtime-nullable),List<StashRecord> stashes,List<ReservationId> reservationIds,FlowConstraints)`；items 1..32 正数；SURPLUS keep与items等长且>=0、其他 kind 无 keep；stashes 只允许 RETURN/SURPLUS。
- `FlowArgs`：§4 精确键（`flow.kind/id`, `item.count`, `item.<i>.key/amount[/keep]`, `source.count/source.<j>`, 可选 `target`, `stash.count/stash.<k>.{id,storage,key,amount,slot,tick}`, `reserve.count/reserve.<k>`, `opt.{allowPartial,wholeStackOnly,wholeContainerOnly,preserveHotbar,allowHotbarForFetch,maxBatches,maxClicksPerStep}`）；canonical ItemKey/FluidKey JSON-safe? 非JSON、精确长度前缀解析含NBT；值字符串纯文本。严格校验缺失/未知/重复/超范围/超长（值≤4096、参数≤512、flowId≤128）/坏 UUID/坏 key/非数 bool；`encode(null)` → IAE。无坐标/聊天/token。
- `StashRecord`：`(stashId,storage,key,amount>0,slotIndex>=-1,recordedAtTick>=0)`，只由收据生成、不落盘。
- `FlowTerminal`：`COMPLETED/PARTIAL/FAILED/CANCELLED/UNCERTAIN`。
- `FlowObservation`：`(tick,storages,playerInventory,unavailable)` 不可变，playerInventory 必填快照（未知用 UNKNOWN 快照而非 null）。
- `FlowState`：`(batchIndex,confirmed,residual,stashes,appliedReceiptIds,anyWorldChange,unknown,lastErrorCode)` 不可变；`initial()`。
- `FlowDecision`：嵌套 `Kind {MOVE,DONE}`；字段 `(kind,from,to,item,amount,constraints,terminal,errorCode,evidence)`；MOVE 要求正数/非空端点、无terminal/error；DONE 无移动字段且有terminal。
- `StorageFlowPlanner`：无状态 `next(request,state,observation)`/`finish(request,state,errorCode,tick)`。源/目标/量选择、部分/严格不足、终态映射见 §2；不读世界/不写账本/不算槽位容量。

### automation `com.gtnhrts.rts.automation.storage.flow`（10）
- `StorageFlowOrchestrator`：每指令实例；构造注入 `RtsServices/StorageService/ReservationLedger/PlayerControl/Ticker/TransferStepRunner`，加 `StorageFlowPlanner`/`PlanSource` 可测重载（默认 `new TransferPlanner()::plan` 真 P032 调用）。`begin(request,taskId,instructionId)`/`tick(tick)`/`cancel(errorCode,tick)`/`reconcile(request,freshObservation)`/`observeFresh(tick)`/`state()`/`terminal()`。`PlanSource`/`Factory` 为包内公开嵌套接口。
- `TransferStepRunner`：`start(plan,tick)/advance(run,tick)/receipts(run)/result(run)/cancel(run,reasonKey,tick)`；`forExecutor(TransferExecutor)` 提供真实 P042 适配（不自行创建 P041 端口/不开窗/不点击）。
- `StorageFlowHandlerBase`：`InstructionHandler`；decode/kind校验→orchestrator.begin；`tick` 先 cancelRequested→cancel 否则 tick；`reconcile` 只读 fresh observation；状态仅 `InstructionContext.state`；终端 result 映射；异常边界带证据。
- `Fetch/Deposit/Stash/Return/SurplusInstructionHandler`：各自唯一 kind + FlowKind 绑定。
- `StorageFlowWiring`：`handlers(factory)`、`register(existing Registry,factory/deps)`；不创建 registry、不改 TaskService/CommandBus/registration API。
- `package-info`。

## 2. 规则/生命周期摘要

- **begin**：`begin` only once；decode 失败（缺/多/错值/kind 不匹配 args）→`FAILED RTS-RES-007` 零动作；读取同 tick `FlowObservation`（玩家 provider=`vanilla.player`/`player.inventory`/id含`/player/`；其余 known storages 逐个重读；null 或 UNKNOWN/ESTIMATED 入 unavailable）；`control.canAutoRun=false` → CANCELLED 无动作；planner.next DONE 直接终态；MOVE→P032 PlanSource→预留/在途→runner.start→RUN。
- **计划/预留**：`planId=flowId+":"+batchIndex`，每批递增不复用。FETCH 按 P032 steps 的实体源槽 `ledger.reserve(STOCK,EXACT,ResourceAmount,sourceSlot,wholeUnitOnly=流体或wholeContainerOnly,ttl=0)`；PARTIAL/CONFIRMED 收据→`markLoaded(confirmed)`；LOST/PARTIAL lost→`markLost(lost)`；批终/失败释放未用余量 `remaining-loaded`；不 confirm FETCH。非 FETCH 每 plan step 先 `noteInFlight`；批终 `clearInFlight`；DEPOSIT/RETURN（及 SURPLUS 若给 reservationIds）按本批 CONFIRMED/PARTIAL 的 confirmedAmount 对 `reservationIds` 逐个 `confirm`至 remaining 用尽；STASH 从不 confirm/release loaded，只清 in-flight。
- **收据**：同一 receiptId 在 `appliedReceiptIds` 只应用一次；`unknown` 在 UNCONFIRMED receipt 或 runner UNCERTAIN 时置位并停跑；终态 `UNCERTAIN`，不重放；`anyWorldChange` 仅来自实际确认/丢失收据；终态后 `tick` 返回同一 DONE，不再 advance。runner 每次 tick 至多一次 `advance`；完成批可在同 tick 规划/start 下一批但不 advance 下一批。
- **snapshot/来源**：USABLE=StorageSnapshot confidence CONFIRMED/OBSERVED 且 source 非 CACHE/INFERRED；AE2_TERMINAL/LP_REQUEST_TABLE 来源必须 snapshot confidence CONFIRMED（stable/gating按快照证据；未直调P036/P037内部）。目标必须是非虚拟、非玩家、可观察物理存储；未知不充当空。AE2/LP/玩家不作 STASH/DEPOSIT/RETURN/SURPLUS 目标。
- **RETURN/STASH 坏目标 fallback**：RETURN 优先 `stash.storage`；若 P032 拒绝/无计划且给了显式 `target`（物理可观察）则仅重试 explicit target；STASH target空时尝试 `sources` 顺序下一个可用物理存储。纯 planner 对缺失/虚拟存储按 RTS-RES-003/RTS-INT-016；不猜容器。STASH 成功后 `StashRecord(stashId 稳定hash, actual storage, receipt.key, confirmedAmount, slot=-1, receipt.observedAtTick)` 追加 state.stashes 及结果证据。
- **部分/余量**：FETCH/DEPOSIT/STASH/RETURN 默认除 FETCH 外 allowPartial=true；严格不足在 planner起手拒绝（RTS-RES-002）或 P032 refusal（RTS-RES-016）零动作；允许部分则逐批处理，P032 plan partial仅当 allowPartial 才执行；批 receipt PARTIAL 可推进下一批；后续 FAILED/不足终态 PARTIAL，`residual=target-confirmed` 保留且不丢地。SURPLUS 目标量=`max(0,item.amount-keep)`；实际可移=`max(0,observedPlayer-keep)`；保留背包，不改预留；无目标/容量不足→不丢、残差保留，若已有确认→PARTIAL（无确认零动作→FAILED RTS-RES-016）。
- **取消/接管**：handler cancelRequested 或 orchestrator tick 发现 `!canAutoRun` → runner.cancel（如有活动 run）并应用实际新增收据；不推进新批；零确认→CANCELLED（错误 RTS-INT-017，不伪报 PARTIAL）；有确认→PARTIAL；ledger unused FETCH release/在途清理；之后 tick 不重放。
- **reconcile（只读）**：不调用 runner/ledger reserve/mark/confirm/release/noteInFlight/clearInFlight，不写 state/world；`observeFresh` 只读 StorageService。已知 begin baseline 时按 fresh−baseline 玩家库存变化（FETCH 增加，其余减少；反向/超目标→UNCERTAIN；0→CANCELLED；全目标→COMPLETED；中间→PARTIAL RES-012）。无 baseline（P049 重开新实例）时采用 **position-only** 启发式：FETCH 看 fresh 玩家持有；其余看目标/寄存目标 fresh 库存；0→CANCELLED、全→COMPLETED、中间→PARTIAL、不可观察→UNCERTAIN；证据 `reason=position-only`。**限制：无 baseline 不能区分既有库存，必须由 P049/玩家核对或提供基线**。
- **错误/证据**：终态消息键 `rts.automation.storage.flow.result.{running,completed,partial,failed,cancelled,uncertain}`；progress=`rts.automation.storage.flow.progress`；结果 code 取首个阻断（预检/计划/预留/批结果）；FAILLED/UNCERTAIN 非空。证据稳定键：`flow.id/kind`、`batch.index`、`plan.id`、`item.<safe-token>.{requested,confirmed,residual}`（RECONCILE 加 `.observed`；safe-token=itemId替代冒号+@meta+NBT hash 或 fluidName+NBT hash，不含NBT原文/坐标/聊天）、`reserve.<id.canonical>`、`receipt.<id>`、`stash.<id>`（STASH 凭证 storage|amount|safe-token）、`stash.<id>.returned`（RETURN 成功确认量）、`error`、`world.changed/unknown/stashes.count`（辅助）。stash id=`stash-<hash(flowId,batchIndex,receiptId)>`，slot=-1（收据未给明确物理槽，未知按契约-1）。

## 3. 测试（6 文件；40 @Test）

- 纯 4 文件/21：`FlowArgsTest`（4：五类 roundtrip/canonical含NBT/严格缺未知重复越界/坏UUID/坏bool/坏key/超长/FlowRequest约束）；`FetchDepositPlanTest`（6：FETCH量/多来源优先完整/部分/严格零动作/UNKNOWN与不可用/虚拟需CONFIRMED/DEPOSIT量/目标缺失未知虚拟/未知状态UNCERTAIN）；`StashReturnPlanTest`（6：显式target与自动sources/非法虚拟未知目标/CONFIRMED→StashRecord?纯只验规则/回仓顺序/足额/显式fallback/不可跳序/严格不足/不超记录量/缺失后续PARTIAL）；`SurplusPlanTest`（5：20-keep8=12、keep≥amount零动作COMPLETED、部分余量PARTIAL、物理目标/显式stashes、流体mB、UNKNOWN/不可观察）。`FlowTestSupport` 为 FlowArgsTest.java 内 package-private helper（无额外 §3 外文件）。
- r2 2 文件/19：`StorageFlowOrchestratorTest`（13：FETCH reserve→receipt markLoaded→COMPLETED/release unused、PARTIAL收据→下一批→FAILED保残差PARTIAL、DEPOSIT部分容量、严格P032拒绝零动作、UNKNOWN receipt停跑不重放、取消前零动作/确认后PARTIAL、控制接管零advance CANCELLED、reconcile只读COMPLETED/PARTIAL/CANCELLED/UNCERTAIN、默认真P032简单FETCH、显式DEPOSIT reservation confirm与STASH保持LOADED+StashRecord、RETURN full fallback explicit target+returned证据、reservation denial失败零run、重复同一receipt只confirm一次）；`StorageFlowHandlerTest`（6：wiring恰好五kind且重复注册拒绝、fetch RUN→COMPLETED→后续tick幂等、decode/错kind/reused/stale拒绝零run、cancelRequested CANCELLED不advance不应用未来收据、fresh reconcile只读COMPLETED/CANCELLED/坏args UNCERTAIN、五具体handler kind+编码接受）。Fakes（`FakeStorage/FakeLedger/FakeRunner/FakeControl/FakeTicker/FakeServices`）都在2个r2测试源文件内；无客户端/世界/文件/网络。

## 4. 验证命令/结果

- ASCII 镜像 `%TEMP%\r2-p043-flow` 迭代：`compileRtsAutomationJava --offline --no-daemon` **BUILD SUCCESSFUL**；定向纯 `rtsPureTest --offline --tests "com.gtnhrts.rts.test.autocore.storage.flow.*"` **4类/21 tests/0 fail/0 err**；定向 r2 `r2Test --offline --tests "com.gtnhrts.rts.automation.storage.flow.*"` **2类/19 tests/0 fail/0 err**（FakeRunner/Storage/Ledger/Control/Ticker；默认真 P032 simple fetch 已覆盖）。
- 最终基于当前主线 `rewrite-v2@17722776`（含 P127 等本轮后续合并；08:56 rebase clean）在新建 ASCII 镜像 `%TEMP%\r2-p043-final` 同步完整源运行 **`r2Check --offline --no-daemon --console=plain` → BUILD SUCCESSFUL in 3m32s**：`rtsPureTest` **271类/1177 tests/0 fail/0 err/0 skip**（基线267类/1156 + 本包4类/21），`r2Test` **237类/1070/0/0**（基线235/1051 + 本包2类/19）；合计 **2247 PASSED / 0 FAILED**（基线2207 +40）。P016 ArchUnit/SourceRules/语言全绿（en/zh `automation.storage.flow.lang` 各7键成对）；纯包§8正则静态扫描 `net.minecraft|cpw.mods|net.minecraftforge|org.lwjgl|com.gtnhrts.(?!rts)` **0 匹配**；未改写集外文件；无实机/未打包。

## 5. 偏离/缺口（必须知悉）

1. **无真实 P038 流体/壳/热栏/工具槽契约入口**：`FlowRequest` 无 tool 标记、热栏/装备/tag 列表，`TransferPlanRequest` 也无完整真实布局；默认 `StorageFlowOrchestrator` 确实实例化并调用 P032 `TransferPlanner`，但自建的最小 layout 仅由观察到的 entries + 一个按请求量合成的目标槽构成；生产接入真实容器容量/工具槽/热栏保护/整单元需要注入真实 P032 layout/PlanSource（公开 `PlanSource` 与 `StorageFlowOrchestrator(...planner,planSource)` 重载）。这是 **P034/P036/P037/P038→P043 的共享入口缺口**，非重定义 P032/P038；不声称真实布局/热栏已生效。默认 FETCH 按证明确认流体每步 entire MB/wholeContainerOnly 由 P032 处理，但 P038 壳未归位/装载方等语义未接入，应视为未覆盖并交后继接线。
2. **TOOL 预留未实现**：FETCH 目前一律 `ReservationKind.STOCK`；FlowRequest/§4 未携带工具/模具类型，不能凭空判定 itemId 为 TOOL，未添加输入字段（避免越契约）；后继需显式工具角色元数据或由 P057/P073 注入。`preserveHotbar`/`allowHotbarForFetch` 字段被 codec保留但默认 planner/布局未实现真实热栏保护，需 P032/玩家布局接入。
3. **SURPLUS 工具/装甲/未列出 key 不自动识别**：planner只按显式 `items` 顺序移动，不按 tag/工具/装甲猜测；调用方必须只列普通可移动库存。他任务预留由 ledger.available 的编排侧未完整扣除：当前 orchestrator 只写本任务 reservation/in-flight，未在计划前调用 `ledger.reserve` 对 SURPLUS/已有预留逐 key竞争检测（仅实际写入路径）；这是现有输入无 owner/ledger 余额快照下的保守子集，真实并发他任务预留需 P021/P049/账本适配补充。
4. **回仓已满/无显式 target 的部分**：纯 planner 无容量信息，只有 P032 失败时 orchestrator 重试显式 target/下一 STASH sources；对 RETURN 记录容器满且无 target，若有前批确认→PARTIAL保 residual，若首批零确认→FAILED零动作（不存其他容器）；RETURN 的 `stash.<id>.returned` 在本实现按成功确认量写入，缺失存储的记录不生成 returned（符合只在成功确认）。真实容器容量依赖 P032 layout。
5. **AE2/LP 稳定判断**：只核对 StorageSnapshot source=AE2_TERMINAL/LP_REQUEST_TABLE 且 confidence=CONFIRMED（CACHE/INFERRED 排除）；未直接 import P036/P037 的同步状态（P036较新接口窗口/稳定状态在 snapshot 中仅以 confidence/source 表示）；真实稳定/窗口可取缺失时应 `RTS-RES-013`/`NEED_SHARED_CHANGE`，本实现无来源/不可用多归 `RTS-RES-002/003`；不提交 AE2 制作/LP 订单。
6. **reconcile 无 baseline 是 position-only 启发式**（见§2），有既有库存误判风险；P049 集成必须提供/保存基线或人工复核。`FlowDecision.Kind`/orchestrator 返回形态、`PlanSource/observeFresh` 是 P043 内部实现选择（§4只给关键字段/方法而非精确签名）；C05 `InstructionHandler`/`InstructionResult` 未改。
7. **未实机/未真实集成**：无 MC/Forge/Gson/旧码/world/StorageProvider实现；只通过 fake Storage/Ledger/Runner/Control/Ticker + 默认真 P032 简单 fetch 测试；未接真实 P042 `TransferExecutor`（`forExecutor` 已编译适配，未启动客户端/窗口，未用P042的真实点击/收件轨迹）；未持久化 StashRecord（driver职责）；未走 P020 注册表装配调用、P049恢复/重登核对、真实 AE2/LP/tonk/流体/热栏/工具；未实机/未打包/未网络/未团队服务端。
8. **错误码/证据细节**：使用既有 RTS-RES-*/RTS-INT-*，不新增；某些零动作错误码按具体路径可能为 RTS-RES-002/003/007/016/017 或 RTS-INT-016/017；`FlowArgs` 值上限/参数上限为防滥用设定（4096/512/128）并严格拒绝超长。StashRecord slot=-1（收据未结构化槽号）、stashId hash 稳定但非持久化规范 ID，driver若需持久化唯一性建议以 flowId+batch+receiptId+storage 复核。语言键7对（en/zh同集无BOM）。
9. 无独立 reviewer；待山楂终审/豆沙按总控要求。P043 不改 P032/P034–P038/P041/P042/P049/P020；不自行 merge/push。
