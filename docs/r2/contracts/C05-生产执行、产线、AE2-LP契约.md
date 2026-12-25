# C05 · 生产执行、产线、AE2/LP 契约
> 状态：**冻结**。P005/P065–P078 照此实现；本文件是唯一契约来源。范围：`com.gtnhrts.rts.api.plan.*`（仅执行部分）与 `api.recipe.*`；队列→订单→阶段→机器动作→收据→收尾/释放、共享端口、产线、AE2/LP、匠魂工坊。  
> 不属本契约：规划/配方图/批数（C04）、任务/指令/预留账本（C01/C02）、世界快照与容器窗口（C03）、配方/机器扫描（P050/P054）。与 02 §6/§8、04、09（ADR-06/07/08/09/19）一致：计划站点不是锁定，收据是唯一事实，MM/团队/服务端延期不涉及。  
> **配方/规划类型冲突裁决：以 C04 为唯一来源。** 本文件中出现的 `Recipe`/`Ingredient`/`OutputSpec`/`RecipeConditions`/`RecipeKind`/`IngredientUse`/`OutputRole`/`RecipeFlag`/`FuelSpec` 一律使用 C04 的类型与字段；早先草稿的 `Output` 仅表示执行侧对 `OutputSpec` 的投影数据，**不另定义**；`Plan`/`PlanStage`/`PlanEdge`/`PlanPolicy`/`PlanBudget` 亦取 C04。C05 只冻结执行侧类型（ProductionQueue/StageRun/MachineRun/Receipt/PortClaim/LineBinding/AE2/LP 等）。  
> `autocore.*`=`com.gtnhrts.rts.autocore.*`，`automation.*`=`com.gtnhrts.rts.automation.*`，`api.*`=`com.gtnhrts.rts.api.*`；`ItemKey`/`FluidKey`/`ScopeId`/`CancelToken` 取 C01–C04，`GridPos` 取 C06 的 `api.blueprint.GridPos`。API 纯 JDK，零 MC/Forge/Gson；不写实现代码，不给“并列备选/占位”，不写工期。
## 1. FQCN 与包边界（覆盖 P065–P078）
| 包 | FQCN | 冻结职责 |
|---|---|---|
| P065 | `autocore.production.queue.*`、`automation.production.queue.*` | 队列、追加/改量锁、自动衔接、版本化持久化 |
| P066/P067 | `automation.production.actions.*`、`autocore.production.collect.*`、`automation.production.collect.*` | 装料/配置/启动/等待/收料；主产物、必得 extras、余料收尾与释放 |
| P068 | `autocore.production.shared.*` | 共享组、容量、合并/串行、端口占用与释放 |
| P069/P070 | `automation.production.line.store.*`、`autocore.production.line.*`、`automation.production.line.*` | 产线/外置 IO 绑定存储；外置 IO、被动线、独立输出箱、增量收料 |
| P071/P072 | `automation.production.ae2.*`、`automation.production.lp.*` | AE2 终端请求/代工/续取/空网络/权限；LP 请求桌/订单文件/超时/不撤单 |
| P073/P074 | `autocore.production.driver.*`、`automation.production.driver.*`、`*.diag.*` | 阶段/批次/机器/收料/暂停/恢复/重规划；失败证据、差异与重规划原因 |
| P075 | `automation.tinkers.*` | 匠魂工具检查、换件、新造、工坊站点与回执 |
| P076/P077 | `autocore.search.*`、`automation.search.*`、`autocore.recipe.favorite.*`、`automation.recipe.favorite.*` | 搜索/收藏（经 C04 进计划）；不是执行事实，不进收据/队列状态 |
| P078 | `autocore.production.dispatch.*` | 动态站点选择、并行分派、占用/共墙回退 |
`rtsApi`/`rtsAutoCore` 不 import MC/旧代码；`rtsAutomation` 实现端口与动作；跨模块只经 API 与 `RtsContext`。
## 2. 冻结类型（不可变 record；集合 `copyOf`；API 纯 JDK）
```java
// 配方与规划类型全部取 C04：com.gtnhrts.rts.api.recipe.* / api.plan.*（Recipe/Ingredient/OutputSpec/RecipeConditions/FuelSpec/RecipeKind/IngredientUse/OutputRole/RecipeFlag；Plan/PlanStage/PlanEdge/PlanPolicy/PlanBudget/PlanService）。
// 本节不重复定义；执行侧对 "Output" 的引用统一为 C04 的 OutputSpec。
package com.gtnhrts.rts.api.plan; // 仅执行部分；规划类型见 C04
record ProductionQueue(String queueId, ScopeId scope, String selectedEntryId, List<QueueEntry> entries, boolean running, boolean paused, long revision) {}
record QueueEntry(String entryId, String targetKey, String displayKey, int count, List<String> tags, boolean manualTree, Map<String,String> pins, int confirmedDone, QueueEntryState state, int orderIndex) {}
enum QueueEntryState { QUEUED, PLANNING, EXECUTING, WAITING_MANUAL, COMPLETED, FAILED, CANCELLED }
record ProductionOrder(String orderId, String taskId, String entryId, ScopeId scope, String targetKey, int targetCount, int confirmedProduced, OrderState state, int planGeneration, String baselineRef, long openedTick) {}
enum OrderState { PLANNING, READY, RUNNING, WAITING, PAUSED, NEEDS_ATTENTION, RECOVERING, COMPLETED, FAILED, CANCELLED }
record StageRun(int stageIndex, String planStageId, int planGeneration, StageState state, Optional<String> assignedStation, Optional<PlanDeviation> deviation, Optional<MachineRun> machineRun, List<Receipt> receipts, int retryCount) {}
enum StageState { PENDING, READY, CLAIMED, LOADING, CONFIGURING, STARTING, WAITING, COLLECTING, DRAINING, RELEASING, DONE, FAILED, CANCELLED }
record MachineRun(String runId, String stationId, String recipeRef, int batches, MachinePhase phase, List<PortClaim> claims, OutputOwner outputOwner, Map<String,Integer> expectedOutputs, Map<String,Integer> receivedOutputs, Map<String,Integer> receivedExtras, long startedTick) {}
enum MachinePhase { PREPARE, LOAD, CONFIGURE, START, WAIT, COLLECT, DRAIN, RELEASE, DONE, FAILED }
record PlanDeviation(String fromStation, String toStation, String reasonCode, long tick) {} // 动态改派证据
record OutputOwner(String orderId, int stageIndex, String claimId) {} // 共享输出归属：一物一主
record Receipt(String receiptId, ReceiptKind kind, String key, int expected, int observed, ReceiptStatus status, String sourceRef, long observedTick, String evidence) {}
enum ReceiptKind { WITHDRAW, DEPOSIT, LOAD, CONFIGURE, START, COLLECT, RETURN, DRAIN, RELEASE }; enum ReceiptStatus { CONFIRMED, PARTIAL, UNCONFIRMED, FAILED, STALE }
record OutputPolicy(OutputDisposition main, OutputDisposition guaranteedExtras, OutputDisposition chancedExtras, TailingsDisposition tailings, boolean releaseRequiresEmptyPorts, int maxLocalTopUps, int maxOrderReplans) {}
enum OutputDisposition { COLLECT_AND_COUNT, COLLECT_OBSERVED, LEAVE_EXPLICIT }; enum TailingsDisposition { RETURN_TO_SOURCE, STORE_TO_OUTPUT, LEAVE_CONFIRMED }
record SharedGroup(String groupId, SharedKind kind, Set<String> memberStations, Set<String> ports, int capacity, String fluidKeyOrNull, String recipeRef) {} // 成员/端口只由扫描或手绑
enum SharedKind { INPUT_ITEM, INPUT_FLUID, OUTPUT_ITEM, OUTPUT_FLUID, SHARED_TANK, ENERGY }
record PortClaim(String claimId, String orderId, int stageIndex, String groupId, Set<String> ports, ClaimKind kind, ClaimState state, long acquiredTick) {}
enum ClaimKind { LOAD, RUN, COLLECT, TOPUP }; enum ClaimState { RESERVED, HELD, RELEASING, RELEASED }
record LineBinding(String lineId, String name, LineMode mode, boolean enabled, int dimension, GridPos machinePos, GridPos inPort, GridPos outPort, String recipeRef, List<String> passiveOutputKeys, int version) {}
enum LineMode { PROXY, BLACK_BOX, PASSIVE }; enum IoRole { INPUT, OUTPUT, PASSIVE_OUTPUT }
record ExternalIoBinding(String bindingId, String lineId, IoRole role, GridPos portPos, Map<String,Integer> baseline, long observedAt) {}
record PassiveLine(String lineId, String recipeRef, List<String> outputKeys, boolean predictable) {} // predictable 恒 false
record Ae2Request(String requestId, String orderId, String stageId, String continuationOf, Ae2RequestKind kind, String gridIdentity, String terminalRef, String key, int requested, int confirmed, Ae2RequestState state, long submittedTick, String evidence) {}
enum Ae2RequestKind { WITHDRAW_EXISTING, CRAFT_REQUEST }; enum Ae2RequestState { DRAFT, RECORDED, SUBMITTED, AWAITING, PARTIAL, CONFIRMED, TIMEOUT, STORAGE_UNAVAILABLE, PERMISSION_DENIED, WINDOW_INTERRUPTED, FAILED }
record LpOrder(String orderId, String worldKey, String playerKey, String itemKey, int remaining, GridPos tablePos, LpOrderState state, long createdAtTick, long lastConfirmedTick, String orderFileRef) {}
enum LpOrderState { RECORDED, SUBMITTED, AWAITING, PARTIAL, FULFILLED, TIMEOUT, WINDOW_INTERRUPTED, STALE }
record ToolJob(String toolId, ToolOperation operation, List<String> partKeys, String stationRef, ToolJobState state, List<Receipt> receipts) {}
enum ToolOperation { INSPECT, REPLACE_PART, BUILD_NEW }; enum ToolJobState { PLANNED, AT_STATION, EXECUTING, VERIFY_OUTPUT, DONE, FAILED }
interface QueueService { ProductionQueue snapshot(ScopeId scope); QueueEntry enqueue(ScopeId scope, String targetKey, int count, boolean manualTree, Map<String,String> pins, boolean pinned, CancelToken cancel); boolean setCount(ScopeId scope, String entryId, int count); boolean removeEntry(ScopeId scope, String entryId); void setRunning(ScopeId scope, boolean running); void startEntry(ScopeId scope, String entryId); }
interface ProductionDriver { void tick(String orderId); void pause(String orderId); void resume(String orderId); void emergencyStop(String orderId); CancelReport cancel(String orderId); }
record CancelReport(List<String> releasedClaims, List<String> inFlightUnconfirmed, List<String> machineLeftovers, List<String> outstandingOrders, boolean recoveryRequired) {}
interface PortScheduler { Optional<PortClaim> tryAcquire(String orderId, int stageIndex, String groupId, Set<String> ports, ClaimKind kind); void beginRelease(String claimId); void confirmReleased(String claimId); }
interface MachineRunPort { DispatchDecision dispatch(StageRun stage, Set<String> busyStations, Map<String,Integer> availableStock, long tick); CollectionResult collect(MachineRun run, OutputPolicy policy); }
record DispatchDecision(Optional<String> stationId, boolean waitRequired, String reasonCode) {}; record CollectionResult(boolean complete, List<Receipt> receipts, String blockerCode) {}
interface Ae2Port { Ae2Request submit(Ae2Request draft); Ae2Request poll(String requestId); } // draft 为 DRAFT 态；续取时 continuationOf=原 requestId
interface LpPort { LpOrder submit(LpOrder draft); LpOrder poll(String orderId); } // draft 为 RECORDED 态
```
**Erratum 2026-12-25（总控山楂批准，C05 唯一字段名修订）**：`DispatchDecision` 的 boolean 组件原名 `wait` 在 Java record 中非法（accessor `wait()` 与 `Object.wait()` final 冲突，无法编译）；组件名修订为 **`waitRequired`**，字段顺序/类型/其余组件与 `MachineRunPort.dispatch` 方法签名保持不变。下游 P078/P073、P065 等一律使用 `waitRequired()`；除此之外类型清单与字段不改。
## 3. 状态机（仅允许下列迁移；其它拒绝并报 `RTS-EXEC-030`）
**队列**：`QUEUED → PLANNING → EXECUTING → COMPLETED`；`PLANNING` 失败 → `WAITING_MANUAL`（保留行、`paused=true`、`running=false`、订单 `WAITING`，**不自动跳下一单**）；`WAITING_MANUAL → PLANNING` 仅玩家修复/确认重算后；`→ FAILED | CANCELLED`。仅 `COMPLETED` 后 `startEntry(next)`。`PLANNING/EXECUTING` 行锁定：`setCount` 忽略、不合并；空闲且无 pin 时同目标合并；带 pin 或忙时新增行且不打断活动任务。
**订单**：`PLANNING → READY → RUNNING ↔ WAITING`；`RUNNING/WAITING → PAUSED → RUNNING`；`RUNNING/WAITING → NEEDS_ATTENTION → RECOVERING → RUNNING | FAILED`；`→ CANCELLED`。`COMPLETED` 仅当 `confirmedProduced >= targetCount` 且阶段全 `DONE`、输出/余料收尾完成。
**阶段/机器**：`PENDING → READY → CLAIMED → LOADING → CONFIGURING → STARTING → WAITING → COLLECTING → DRAINING → RELEASING → DONE`；任一阶段 `→ FAILED | CANCELLED`。`LOADING`=装料（共享输入合并投料）、`CONFIGURING`=配置（电路/模式/朝向）、`STARTING`=启动、`WAITING`=等机器/燃料/输出口、`COLLECTING`=收主产物+必得 extras、`DRAINING`=余料/催化剂/尾料回源或入箱、`RELEASING`=输出口清空核实后释放。`PENDING/READY` 可改派；`CLAIMED` 后、尤其机器已接触输入后不得换机（退避重试或显式失败，不抢占）。
**AE2**：`DRAFT → RECORDED → SUBMITTED → AWAITING → PARTIAL → AWAITING`（续取）`| CONFIRMED`；`AWAITING → TIMEOUT | STORAGE_UNAVAILABLE | PERMISSION_DENIED | WINDOW_INTERRUPTED`。先记账后发送；同一 `requestId` 永不重发；续取生成新 `requestId` 且 `continuationOf=原 requestId`、`requested=原 requested−confirmed`；断窗先 `poll` 确认在途再续取/失败；只有稳定同步后的确认空才是 `EMPTY_CONFIRMED`，否则 `UNKNOWN`。`CRAFT_REQUEST` 仅在终端可制作项/网络能力确认 `craftable >= count` 时发，不写样板、不规划 CPU。
**LP**：`RECORDED → SUBMITTED → AWAITING → PARTIAL → AWAITING | FULFILLED`；`AWAITING → TIMEOUT | WINDOW_INTERRUPTED`。无取消迁移（**不撤单**）：`TIMEOUT` 失败但保留订单与 `remaining`；重进/重启按订单文件恢复 `AWAITING`、复用原桌原量、不重复下单；`FULFILLED` 以“抽屉减少/桌上出现/背包增加”的确认收据为准；满包且已取 >0 → `PARTIAL` 部分成功，零进展失败。
**恢复**：`remaining = originalCount − max(0, currentObserved − baseline)`；基线取订单开始或恢复快照；先在途机器收料，只计已确认收据；未确认动作 → `NEEDS_ATTENTION`，不重放；只持久化意图/基线/进度/已确认项，**不持久化实时计划与站点**；玩家确认后 `RECOVERING → RUNNING` 并用最新快照重算。
## 4. 执行规则（冻结）
1. **动态分派**：计划站点不是锁定；派发时按配方条件、机器/端口/权限、实时占用、速度/距离/共墙重选并写 `PlanDeviation`，约束与计划同级；无站点等待（`machineWaitTimeoutTicks=2400`），占用/端口退避 60 tick，超时报 `RTS-EXEC-024`；并行阶段不共享物理端口；共墙仅外壳不算共享（E01）。
2. **机器动作**：装料/配置/启动/等待/收料均为收据驱动；每次读/投/收前重读来源，`available = observed − reserved − inFlight`；未知不是 0。概率主产物欠产先本地补投（≤8 次），不足再整单重规划（≤10 次），保留已收，不把概率产出当保证。
3. **输出与释放**：`main` 与 `guaranteedExtras` 默认 `COLLECT_AND_COUNT` 且是完成条件；`chancedExtras` 按实收 `COLLECT_OBSERVED`；`tailings` 默认 `RETURN_TO_SOURCE`，清完或 `LEAVE_CONFIRMED` 显式确认后才可释放。释放条件：主产物与必得 extras 收齐、概率/余料按策略处理、相关输出口/总线确认清空、催化剂收回、无 `outputBlockedByInventory`、共享组全员收齐；否则不得 `RELEASING`。
4. **共享端口**：仅 `SharedGroup` 显式成员；共享输入合并投料、一次物理投入只记一次；批次不可整除先减并发（`needsSingleFeed`），仍不可分则串行；共享输出归属 `OutputOwner`，只收本单基线+总批次增量，等全员收齐并逐口确认空后交接，同一总线只查一次；共享流体仓一次一种液体，异种占仓排队/排空；共享能源不串行、只查容量。
5. **产线/外置 IO**：`PROXY` 走绑定机器/端口；`BLACK_BOX` 只按协议投/收并记收据；`PASSIVE` 只读、`predictable=false`，不作为可用库存或供给。外置 IO 用 `ExternalIoBinding` 基线，增量=当前−基线；相邻箱/独立输出箱旧货不计本单产出；主产物与必得 extras 都收；输出箱满显式诊断，不无限等待；停用绑定保留、不删除。
6. **AE2**：只从终端已同步 `ItemRepo` 与已知 `gridIdentity` 读；空快照、未同步、无终端、未知网络均 `UNKNOWN`，不合并未知网络、不覆盖旧快照；未确认 120 tick → `STORAGE_UNAVAILABLE` 并换仓储或明确失败；窗口中断先确认在途再续取；连续 2 次中断失败；权限/范围/电量/接入点不满足显式失败；手动取料失败不悄悄换源（自动才换仓）；不写 AE2 样板。
7. **LP**：仅 LP 已加载、源为抽屉、普通固体、工作区允许、存在相连供货管道且请求桌已加载时启用；27 槽、一次一笔在途；**先写 `.order` 再发包**；到货确认后扣减/删除；超时 600 tick 失败且保留订单；满包部分成功；重启复用原订单；RTS 不撤销/不自动删 `.order`，清理由玩家按手册手动完成。
8. **匠魂（P075）**：先只读检查工具/部件/耐久/槽位；换件、新造、升级按 `ToolJob`；工具站/部件台/熔炼炉回执以可拾取产物验证（`VERIFY_OUTPUT`），不以点击计批；熔炼支持并行熔化/分批浇铸但受炉容/合金/残留液约束；缺件/不安全工具/界面失败显式失败，不伪造成功。
9. **重算与取消**：订单开始、阶段完成/失败、恢复后、库存/站点/钉选/配方索引变化超阈值时以最新快照重算，`planGeneration++`，旧代次结果丢弃；未算完显示“仍在计算”，不进执行、不报缺料。取消/暂停/急停不撤回已发生动作；暂停安全收尾并释放未实际占用预留；取消停新指令、保留在途机器/未结请求并生成 `CancelReport`；未确认动作进 `NEEDS_ATTENTION` 不重放；已投料机器先收料/清尾再释放；LP 订单保留，AE2 已发请求只核对。
10. **冻结数值**：`ae2SyncStableTicks=16`、`ae2SyncMinTicks=25`、`ae2UnconfirmedTicks=120`、`lpQuietTicks=4`、`lpInsufficientQuietTicks=20`、`lpTimeoutTicks=600`、`machineWaitTimeoutTicks=2400`、`retryBackoffTicks=60`、`idleDiagnoseTicks=60`、`idleFailTicks=200`、`maxLocalTopUps=8`、`maxOrderReplans=10`、`maxMaterialReplans=12`、`maxConcurrentMachines=32`；可经配置覆盖但默认与测试向量不得变。
## 5. 错误码（`RTS-EXEC-xxx`，冻结；诊断带 stage/pos/receipt/证据，不用文案做判断）
`001` PLAN_STALE；`002` PLAN_INCOMPLETE；`003` SHORTAGE；`004` STATION_UNAVAILABLE；`005` STATION_BUSY；`006` PORT_BUSY；`007` PORT_TOPOLOGY_UNKNOWN；`008` RECEIPT_UNCONFIRMED；`009` RECEIPT_PARTIAL；`010` RECEIPT_STALE；`011` OUTPUT_INCOMPLETE；`012` OUTPUT_OWNERSHIP_AMBIGUOUS；`013` TAILINGS_UNRESOLVED；`014` LINE_BINDING_INVALID；`015` EXTERNAL_IO_UNSTABLE；`016` PASSIVE_LINE_EXPECTED；`017` AE2_NETWORK_UNKNOWN；`018` AE2_PERMISSION_DENIED；`019` AE2_REQUEST_TIMEOUT；`020` AE2_WINDOW_INTERRUPTED；`021` LP_TABLE_UNAVAILABLE；`022` LP_ORDER_TIMEOUT；`023` LP_ORDER_OUTSTANDING；`024` MACHINE_WAIT_TIMEOUT；`025` RECOVERY_REQUIRED；`026` QUEUE_ENTRY_LOCKED；`027` CANCEL_PARTIAL；`028` NEXT_ACTION_NEEDS_ATTENTION；`029` TINKERS_TOOL_UNSAFE；`030` TRANSITION_ILLEGAL。
## 6. 边界表（20 条，逐条必须有测试）
| # | 场景 | 冻结行为 | 错误码 |
|---|---|---|---|
| 1 | 计划站点被占/不可用 | 不锁定；同级条件内改派并记 `PlanDeviation`；无站点等待，超 2400t 失败；已 CLAIMED/已装机不换机 | 004/005/024 |
| 2 | 运行中追加/改量 | `PLANNING/EXECUTING` 行锁定；带 pin 或忙时新增行；失败暂停不跳单 | 026 |
| 3 | 预览/提交间库存变化、执行期缺料 | 提交前最新快照重算；执行中每 tick 复核，缺料先重读/归仓/回库；60t 诊断、200t 失败并保留订单；缺料不当完成 | 001/002/003 |
| 4 | 多行/并行阶段抢同一库存 | 预留扣减 `available = observed − reserved − inFlight`；未确认不计；概率备料按最坏；不重复花用 | 003 |
| 5 | 概率主产物欠产 | 本地补投 ≤8；不足重规划 ≤10；保留已收；不得以 2/3 判完成 | 009/011 |
| 6 | 概率主产物早收 + 必得 extras | 完成=主产物达标且必得 extras 收齐（或机器停且输出稳定核实）；机器未停不释放 | 011 |
| 7 | 必得副产物/余料/催化剂 | 必得 extras 是完成条件；尾料清完或 `LEAVE_CONFIRMED`；输出口未空、催化剂未收回、背包阻塞不释放 | 011/013 |
| 8 | 相邻箱/独立输出箱旧货 | 只收本次基线增量；旧货不算产出；公共库存不记本单 | 012/015 |
| 9 | 外置 IO/黑盒主产物+extras | 主产物与必得 extras 都收；规划信用 extras 时执行必须收；输出箱满显式；不收齐不释放（E08） | 011/015 |
| 10 | 被动线 | 不预测、不作可用库存/供给；只读与显式收据；被动输出不驱动批次 | 016 |
| 11 | 共享输入口/共享流体仓 | 仅显式成员；合并投料一次记账；容量/批次不可分先减并发再串行；异种流体占仓排队/排空 | 007 |
| 12 | 共享输出口 | 归属 `OutputOwner`；只收本单增量；等全员并逐口确认空后交接；同总线只查一次 | 012 |
| 13 | 共享能源/仅共墙 | 共享能源不串行、只查容量；仅外壳相邻不算共享端口，可并行 | 007 |
| 14 | AE2 空网络/未同步/无终端 | 空快照≠空网络；稳定空才 `EMPTY_CONFIRMED`；未同步/未知返回 `UNKNOWN`，不覆盖旧缓存，不合并未知网络 | 017 |
| 15 | AE2 请求/断窗/重登/权限 | 先记账后发；未确认不重发；断窗先确认在途再续取；120t 无到账→`STORAGE_UNAVAILABLE`+换仓/失败；连续 2 次中断失败；权限/范围显式失败；手动失败不悄悄换源 | 018/019/020 |
| 16 | AE2 代工 | 仅 `craftable` 已确认时发 `CRAFT_REQUEST`；不写样板、不规划 CPU；同走收据/续取/超时 | 017/019 |
| 17 | LP 请求桌/文件/超时 | 先写 `.order` 再发；唯一在途；600t 超时保留订单；到 4/10 保留 `remaining=6`；满包部分成功；重启复用原桌原量不重复下单 | 021/022/023 |
| 18 | LP 取消/停止/手动清理 | RTS 不撤单、不自动删 `.order`；取消只停新动作并记 `LP_ORDER_OUTSTANDING`；清理仅玩家手动确认；未到货不计完成 | 023/027 |
| 19 | 取消/暂停/急停/重登/部分完成 | 暂停安全收尾并释放未占用预留；取消/急停不撤回已发生动作；已发未确认→`NEEDS_ATTENTION` 不重放；恢复只认已确认、先收在途机器、按剩余量重算；缓存不当现场 | 008/024/025/027/028 |
| 20 | 匠魂工坊/工具 | 先只读检查；换件/新造按任务；以可拾取产物验证，不以点击计批；不安全工具/缺件显式失败 | 029/003 |

## 7. 测试向量（fixture 用抽象 `ItemKey`/`FluidKey`；研究 03 §6.6 的 E01–E10、D01–D05 全部纳入，另加 X01–X05）

| 向量 | 期望（可断言） |
|---|---|
| E01–E02 | 共享任一物料口：第二台 `usesOccupiedPort=true` 不派发；仅共墙可并行；独立氧仓 <1000 时 `needsSingleFeed` 减控制器，1000/2000 或共享仓可分 2 台 |
| E03–E05 | 四台串联共享输出 `pendingOutputBuses={A,B,C,D}`，缺一或背包阻塞不释放；流体主产物+固态 extra 只收固态且不超订单；16 批到 260/300t 未收齐不释放 |
| E06–E08 | 80% 主产物 3 个：本地补投后仍不足转重规划、保留已收，不以 2 判完成；1A+4B 等 B 齐且机器停稳；外置 IO 的 P+Q 必须收 Q 或规划不信用 Q 并告警 |
| E09–E10 | AE2 10 请求断窗后到 4 再续取 6、不重发；120t 无到账→`storageUnavailable`+换仓；LP 10 单到 4/超时/满包/重启复用，全部不重复下单 |
| D01–D05 | 3+2 空闲合并、执行中 +1 忽略、带 pin 新行、忙时新行不打断、成功后自动下一行、失败暂停；队列 JSON 坏行跳过/坏文件保留；产线三模式往返/停用保留/端口隔离；恢复剩余量公式与在途回收 |
| X01 动态分派 | 计划站点被占→改派同级站点且 `PlanDeviation` 有记录；无同级站点→等待/超时，不降级到不满足条件的机器 |
| X02 共享输出归属 | 两阶段先后共用一个输出总线：前阶段未确认清空前后阶段不得 claim；归属只记一单；交接后旧单不再计增量 |
| X03 AE2 空网络/代工 | 空/未同步快照不覆盖旧缓存且报 `UNKNOWN`；`craftable` 未确认不发 `CRAFT_REQUEST`；代工部分到货走续取 |
| X04 取消/重登/LP | 取消后 LP 订单仍在、`.order` 未删；重登只恢复确认部分；已发未确认不重发并进 `NEEDS_ATTENTION` |
| X05 匠魂 | 工具站 3 次文件工具+换件/新造：以可拾取产物/耐久变化为回执；点击不计数；缺件显式失败 |

## 8. 测试类、命令与冻结规则

- 纯测试（`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/...`）：`QueueStateMachineTest`、`QueuePersistenceTest`、`ReceiptLedgerTest`、`OutputPolicyTest`、`SharedPortSchedulerTest`、`LineDeltaTest`、`DynamicDispatchTest`、`Ae2RequestStateTest`、`LpOrderStateTest`、`RecoveryPolicyTest`。
- R2 无头/MC 兼容（`src/test/java`、`src/minecraftTest/java` 的 `com.gtnhrts.rts.automation.production...`）：`MachineActionTest`、`ExternalIoTest`、`Ae2WithdrawalTest`、`RequestTableOrderFileTest`、`TinkersWorkshopTest`、`MachineDispatchHeadlessTest`。
- 命令（按 04 §3.1；非 ASCII 路径改用纯 ASCII 工作副本/映射路径后执行）：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.*" --console=plain`；`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.*" --console=plain`。AE2/LP/GT/匠魂须另列实机步骤与结果，不把无头测试写成实机通过。
- 冻结：类型/包/FQCN/枚举/错误码/默认数值冻结，修改需修订 C05 并同步 P005/P065–P078；`rtsApi`/`rtsAutoCore` 不依赖 MC/Gson/旧代码，状态机不读世界、只经端口与收据；`Plan` 不持久化，队列/恢复只存意图/基线/进度/已确认项；收据是唯一事实，未知不是 0，未确认不是成功。
- 禁止：自动重发/自动撤单/自动跳过失败行/把概率产出当保证/把空网络当空/把计划站点当锁定/自动清理 `.order`/把点击当产出；跨契约冲突（C01–C04、C06）停工报告，不自行选边。
