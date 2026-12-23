# P004 · API 资源、仓储与预留

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P004 · API 资源、仓储与预留 |
| 模块 / 源集 | `api` / `rtsApi`（纯契约；只依赖 JDK，零 MC/Forge/Gson/旧代码） |
| 重要度 / 波次 / 并行组 | P0 / W0 / W0-C |
| 前置 / 契约 | P002、P003（`api.core.TaskId/InstructionId`）；**C02**（23:35 落盘，本包以 C02 为唯一签名来源）；C03 仅作 `RTS-INT` 窗口侧引用 |
| 写集 | 新增 `src/rtsApi/java/com/gtnhrts/rts/api/{resource,storage,ledger}/` 共 **32** 个 `.java`（§4，只含 API） |
| 后继影响 | P005–P007、P017、P021、P029–P049、P050/P056/P057、P081、P117/P121/P122/P125/P129 |
| 完成后状态 | `compileRtsApiJava` 通过；C02 的 32 个类型/字段/枚举/方法签名逐项落盘；exact/recipe/ore、实体容器/流体双视图、未确认/未知、reserve/markLoaded/confirm/release/markLost 全部有冻结语义；无实现 |
| 说明文件 | `docs/r2/packages/P004-api-resource-storage.md`（索引旧名 `P004-api-resource.md`，由总控统一） |

## 1. 四层边界

- **做什么**：冻结资源身份与匹配、仓储观察/提供者/服务、转移策略/计划/步骤/收据/结果、预留账本与供应认领（`SupplyClaim`）的 API；让 P017/P030–P049/P057 只通过本包类型读写库存与预留。
- **不做什么**：不写实现（P017/P030–P038/P041–P043/P049）；不定义窗口/点击/寻路（P003）、配方/机器/计划（P005）、建筑（P006）、UI/诊断（P007）；不做容器发现/权限策略（P031）、NBT 规范化（P030）、转移规划算法（P032）；不定义 team/server/网络/数据库类型。
- **以什么形式**：只新增 `rtsApi` 下 `record`/`enum`/`interface`/异常类与 `static` 工厂/辅助签名；无方法体（`TransferPolicy.exactDefault()` 仅声明，默认值见 §5）；无资源、无测试、无构建改动。
- **做到什么程度**：C02 §3 的公式/状态迁移/不变量与 §6 的 18 条边界由 P017/P032/P038/P042/P049 以本包类型实现并测试；本包验收为签名与 C02 逐项一致 + `rtsApi` 编译 + ArchUnit 零 MC/零 Gson。**本包无实机验证**。

## 2. 契约对齐（必读）

- **以 C02 为准**：类型名、包、字段、枚举常量与顺序、公开签名逐项照 C02 §2 落盘（`resource` 7 + `storage` 16 + `ledger` 9 = 32 文件）。
- **与 W0 初始清单的差异（以 C02 为准，不设别名）**：`StorageSource` 在 C02 为 `api.storage.Source`；`Confidence` 在 `api.storage`（与 `api.world.Confidence` 独立，二者不得混用）；C02 未定义 `StackSpec`、`AvailabilityQuery`，可用量改由 `ReservationLedger.available(ResourceKey, MatchMode, long)` 提供；C02 新增 `ReceiptState`、`TransferStatus`、`ReservationState`、`ReservationDeniedException`。不新增 C02 未列类型。
- **避免重复账本**：库存唯一事实 = 观察实物（`StorageSnapshot`）+ 在手预留 + 在途未确认（C02 §3/§4）；任何模块不得自建库存/预留缓存或直接调用 MC 点击/库存 API。

## 3. 上下文包（只读）

- `02` §6.4、§7、§14；`04` §2–§4；`09` ADR-07/08/17/19；研究 `内部研究备忘录 02` §3、§7、§9.4–§9.5；`C02`（唯一签名来源）、`C01`（TaskId/InstructionId）；C03 的窗口身份与收据只作接口衔接。
- P001 的 `rtsApi`/`rtsPureTest` 约定；P030 的 `canonical` 编码；P031/P036/P037 的 provider 注册与目录。旧 `ItemKey`/`JobReservations`/`StorageFetchAction` 只作反例，不照抄。

## 4. 写集（全部新增；每类型一个同名 `.java`；仅 API 文件；均位于 `src/rtsApi/java/com/gtnhrts/rts/api/` 下）

```text
resource/ FluidKey.java ItemKey.java MatchMode.java ResourceAmount.java ResourceKey.java ResourceKind.java Unit.java
storage/ Confidence.java ReceiptState.java SlotRef.java Source.java StorageEntry.java StorageId.java StorageProvider.java StorageRef.java StorageService.java StorageSnapshot.java TransferPlan.java TransferPolicy.java TransferReceipt.java TransferResult.java TransferStatus.java TransferStep.java
ledger/ ClaimState.java Reservation.java ReservationDeniedException.java ReservationId.java ReservationKind.java ReservationLedger.java ReservationRequest.java ReservationState.java SupplyClaim.java
```

合计 **7（resource）+ 16（storage）+ 9（ledger）= 32 个文件**。不创建实现、测试、`package-info`、资源或构建文件；不改 P001/P002/P003；`api.core`、`api.world/interact/nav` 由上游包独占。

## 5. 类型签名与语义

```java
package com.gtnhrts.rts.api.resource;
public enum ResourceKind { ITEM, FLUID }  public enum Unit { COUNT, MB }  // 1 桶/单元=1000 mB；合法单位由 key 决定
public interface ResourceKey { ResourceKind kind(); Unit unit(); String canonical(); }  // canonical 稳定可作 Map/持久键；编码由 P030 唯一实现
public record ItemKey(String itemId, int meta, String normalizedNbt) implements ResourceKey { public static ItemKey of(String itemId, int meta, String normalizedNbt); }  // kind=ITEM/unit=COUNT；normalizedNbt 无则空串；禁止显示名/raw NBT toString
public record FluidKey(String fluidName, String normalizedNbt) implements ResourceKey { public static FluidKey of(String fluidName, String normalizedNbt); }  // kind=FLUID/unit=MB
public record ResourceAmount(ResourceKey key, long amount, Unit unit) { public static ResourceAmount items(ItemKey key, long count); public static ResourceAmount fluid(FluidKey key, long mb); }  // amount>=0；unit 必须匹配 key
public enum MatchMode { EXACT, RECIPE_EQUIVALENT, ORE_EQUIVALENT }  // 取料默认且仅允许 EXACT；后两者只用于规划/替代，用于执行取料→RTS-RES-004
```
- **exact/recipe/ore**：`ItemKey` 相等 = `itemId+meta+normalizedNbt`（exact）；`RECIPE_EQUIVALENT`/`ORE_EQUIVALENT` 只用于规划替代与配方选择；实际取料前必须按 EXACT 重读，缺量报短缺/重规划，不得拿等价物顶替。`normalizedNbt` 由 P030 排序键/统一数值类型/保留列表顺序，不直接依赖 `.toString()`/`hashCode()`（K6）。
- **实体容器/流体双视图**：`FluidKey` 以 mB 计；`ItemKey` 的满单元/空单元/桶是实体物品。两者是同一实物的两个视图，快照/可用量只计一次；流体预留必须锁定承载实体槽（见 `Reservation.sourceSlot`）；`wholeUnitOnly` 时整取整放，不拆桶/单元/不可分容器（`RTS-RES-008`）。

```java
package com.gtnhrts.rts.api.storage;
public enum Source { DIRECT, CONTAINER, PLAYER_INVENTORY, MACHINE, AE2_TERMINAL, LP_REQUEST_TABLE, CACHE, INFERRED }
public enum Confidence { CONFIRMED, OBSERVED, ESTIMATED, UNKNOWN }  // 仅 CONFIRMED/OBSERVED 可作预留/执行依据；ESTIMATED 仅预览；UNKNOWN≠0
public record StorageId(String value) {}  // 不透明稳定 id：作用域+位置/网络身份+类型；跨世界不复用；由 P031/P036/P037 生成
public record StorageRef(StorageId id, String providerId) {}  // providerId 如 vanilla.chest/drawer/gt.tank/ae2.terminal/lp.request_table
public record SlotRef(StorageId storageId, int index) {}  // index>=0 具体槽；-1 仓储级聚合/虚拟（不可直接点击）
public record StorageEntry(SlotRef slot, ResourceKey key, long amount, Unit unit, int slotCapacity, Confidence confidence, long observedAt) {}  // slotCapacity 0=未知/不适用
public record StorageSnapshot(StorageId id, long observedAt, long revision, Source source, Confidence confidence, List<StorageEntry> entries, List<String> diagnosticCodes) {}  // 空+CONFIRMED=确认空；空+UNKNOWN=未知；空+ESTIMATED 仅预览
public interface StorageProvider { String providerId(); boolean supports(StorageRef ref); StorageSnapshot read(StorageRef ref, long tick); }  // 只读；不点击/不修改；未知容器只读或拒绝
public interface StorageService { StorageSnapshot snapshot(StorageRef ref); Optional<StorageSnapshot> cached(StorageId id); StorageProvider providerFor(StorageId id); List<StorageRef> knownStorages(); }  // snapshot 重读，未知/无权限→UNKNOWN；cached 仅 UI/预览；无适配器→RTS-RES-003
public record TransferPolicy(MatchMode match, boolean allowPartial, boolean wholeStackOnly, boolean wholeContainerOnly, int maxSteps, int timeoutTicks) { public static TransferPolicy exactDefault(); }  // maxSteps>0、timeoutTicks>0
public record TransferStep(int index, SlotRef from, SlotRef to, ResourceKey key, long amount, Unit unit, boolean wholeContainer) {}  // amount>0；index 从 0 连续
public record TransferPlan(String planId, StorageRef from, StorageRef to, TransferPolicy policy, List<TransferStep> steps, long createdAtTick) {}  // 只读计划，不含执行事实；每批以收据为准
public enum ReceiptState { CONFIRMED, PARTIAL, UNCONFIRMED, LOST, CANCELLED }  // CANCELLED=确认未发出/未产生变化；UNCONFIRMED=已发无证据
public record TransferReceipt(String receiptId, int stepIndex, ResourceKey key, long requestedAmount, long confirmedAmount, long lostAmount, ReceiptState state, Map<String,String> evidence, long observedAtTick) {}  // confirmed+lost<=requested
public enum TransferStatus { COMPLETED, PARTIAL, FAILED, CANCELLED, UNCERTAIN }
public record TransferResult(String planId, TransferStatus status, List<TransferReceipt> receipts, String errorCode, String messageKey, long observedAtTick) {}  // 由收据汇总；任一 UNCONFIRMED→UNCERTAIN；不回滚已确认部分
```
- **观察**：仅 `CONFIRMED/OBSERVED` 条目进入可用量；`StorageSnapshot` 的 `entries` 空 + `CONFIRMED` 才是确认空，`UNKNOWN`/`ESTIMATED` 不计入也不等于 0；旧 `revision` 不覆盖新观察。AE2/LP 仅在服务端确认同步稳定后 `CONFIRMED`；超时/无权限/身份不明 = `UNKNOWN`，不得清旧缓存或合并不同网络（`RTS-RES-013`）。
- **转移**：`TransferPlan` 只是计划；`TransferReceipt` 每步一收据，以来源/目的两端实际变化或服务端回执为证据；`CONFIRMED/PARTIAL` 才记账；`UNCONFIRMED` 保留未知、不重放、不计成功；`LOST` 记 `lostAmount` 与证据（`RTS-RES-012`）；`TransferResult` 由收据汇总，失败/取消不回滚已确认部分。`TransferPolicy.exactDefault()` 返回 `match=EXACT, allowPartial=false, wholeStackOnly=false, wholeContainerOnly=false` 且 `maxSteps>=1、timeoutTicks>=1`（C02 §2 约束）。

```java
package com.gtnhrts.rts.api.ledger;
public record ReservationId(UUID value) { public static ReservationId of(UUID value); public static ReservationId parse(String text); public String canonical(); }
public enum ReservationKind { STOCK, TOOL, SUPPLY, OUTPUT }  // 现有实物/工具耐久/已下单未来供给/已确认本任务产物
public enum ReservationState { RESERVED, LOADED, CONFIRMED, RELEASED, LOST }
public record Reservation(ReservationId id, TaskId taskId, ReservationKind kind, ResourceKey key, long reservedAmount, long loadedAmount, long confirmedAmount, long releasedAmount, long lostAmount, ReservationState state, SlotRef sourceSlot, long updatedAtTick, long expiresAtTick) { public long remaining(); }  // remaining=reserved-confirmed-released-lost；loaded 含于 remaining；sourceSlot 可空（流体/不可分容器锁定实体槽）；expiresAtTick 0=不过期
public record ReservationRequest(TaskId taskId, ReservationKind kind, MatchMode match, ResourceAmount amount, SlotRef sourceSlot, boolean wholeUnitOnly, long ttlTicks) {}  // amount>0；STOCK/TOOL 的 sourceSlot 必须具体；ttlTicks 0=不过期
public enum ClaimState { PENDING, AVAILABLE, CONSUMED, RELEASED, LOST }  // PENDING 不是现货；AVAILABLE 归父；终态 CONSUMED/RELEASED/LOST
public record SupplyClaim(ReservationId claimId, TaskId parentTaskId, TaskId childTaskId, ResourceKey key, long amount, long deliveredAmount, long consumedAmount, ClaimState state, StorageId deliveryStorage, long updatedAtTick) {}  // delivered+consumed<=amount；deliveryStorage 可空
public class ReservationDeniedException extends RuntimeException { public String errorCode(); public String messageKey(); public Map<String,String> args(); }  // RTS-RES-xxx；调用方转诊断，不把异常文本给 UI
public interface ReservationLedger {
  Reservation reserve(ReservationRequest request, long tick);          // 不足/冲突/未知→ReservationDeniedException；不部分建立
  Reservation markLoaded(ReservationId id, long amount, long tick);   // 仅收据确认已装入手/机器；未确认点击不得调用
  Reservation confirm(ReservationId id, long amount, long tick);      // 已到账/已消耗；部分量
  Reservation release(ReservationId id, long amount, String reasonKey, long tick);
  Reservation markLost(ReservationId id, long amount, String reasonKey, long tick);
  long available(ResourceKey key, MatchMode match, long tick);        // C02 §3 公式；只读，不为负
  Optional<Reservation> findReservation(ReservationId id); List<Reservation> reservations(TaskId taskId);
  void noteInFlight(InstructionId instructionId, ResourceKey key, long amount, long tick); void clearInFlight(InstructionId instructionId, long tick);  // 仅登记未被预留覆盖的在途转出；同 id 幂等
  SupplyClaim createClaim(TaskId parentTaskId, TaskId childTaskId, ResourceKey key, long amount, long tick);  // PENDING；须直接父子且同 scope
  SupplyClaim deliverClaim(ReservationId claimId, long amount, StorageId storageId, long tick);  // PENDING→AVAILABLE（收据确认到账）
  SupplyClaim consumeClaim(ReservationId claimId, long amount, long tick);  // 仅父任务；AVAILABLE→CONSUMED
  SupplyClaim releaseClaim(ReservationId claimId, long amount, String reasonKey, long tick);
  SupplyClaim loseClaim(ReservationId claimId, long amount, String reasonKey, long tick);
  Optional<SupplyClaim> findClaim(ReservationId claimId); List<SupplyClaim> claimsOfParent(TaskId parentTaskId);
  void observe(StorageSnapshot snapshot);  // 登记最新观察；旧 revision 不覆盖新；仅 CONFIRMED/OBSERVED 作预留依据
  void rebuild(long tick);  // 恢复：从最新观察+已确认收据重建；未确认不转 LOADED/CONFIRMED
}
```
- **可用量**：`available(key, match) = 观察实物(key) − 在手预留余额(key) − 在途未确认转出(key)`；`remaining = reserved − confirmed − released − lost`（`loaded` 含于 `remaining`）；`STOCK/TOOL/OUTPUT` 与已交付 `SUPPLY` 且 `RESERVED/LOADED` 的 remaining 计入；`noteInFlight` 只登记未被预留覆盖的转出，同 id 幂等；结果不为负，溢出/不一致报 `RTS-RES-015` 并停写。未交付的 `SUPPLY` 不计观察实物、不扣观察可用量、不可投入机器。
- **生命周期**：`RESERVED → LOADED → CONFIRMED`，或 `RELEASED`/`LOST`；只允许合法单步迁移；未确认点击不计 `LOADED`；`markLoaded/confirm/release/markLost` 可按量部分调用，`remaining>0` 时状态为 `RESERVED`（loaded=0）或 `LOADED`（loaded>0），`remaining==0` 时终态按 `LOST>CONFIRMED>RELEASED` 判定；过期仅释放未占用部分并记诊断（`RTS-RES-009`），不释放 `LOADED/CONFIRMED`。
- **供应认领**：`SupplyClaim` 属父、子产出唯一归父；`createClaim` 为 `PENDING`（非现货，不可投入机器）；`deliverClaim` 到账后 `AVAILABLE` 归父专用，其他任务不可预留/占用；仅父可 `consumeClaim`→`CONSUMED`；子取消/失败或父放弃→`RELEASED`；确认丢失→`LOST`；父终态释放/结算全部未结 claim；claim 与预留不重复计入可用量；非父子/跨 scope/非父消费/超量→`RTS-RES-014`。
- **恢复**：`rebuild` 只从最新观察 + 已确认收据/持久化意图重建：`RESERVED` 未确认部分保持、`LOADED` 须核对实体/机器、`CONFIRMED` 以收据为准、`UNCONFIRMED/LOST` 保留待核对；不自动补 `LOADED/CONFIRMED`、不重放、不重复下单；重建后重算可用量并写诊断。

## 6. 跨包引用与依赖方向

- 依赖：`rtsApi` 仅 JDK；本包→P002 仅 `com.gtnhrts.rts.api.core.TaskId`、`InstructionId`（`Reservation`/`ReservationRequest`/`ReservationLedger`）；不引用 `api.world/interact/nav` 实现类型（P003 只把规范键字符串透传进 `WindowSlot.itemToken`）。
- 被引用：P005/P057 用 `ResourceKey/ResourceAmount/MatchMode/TransferPolicy`；P006/P081 用 `StorageId/StorageRef/SlotRef`；P007 用 `ClaimState/TransferStatus`；P017 实现 `ReservationLedger`/`ReservationDeniedException`；P030 实现 `canonical/normalizedNbt`；P031/P036/P037 实现 `StorageProvider` 并生成 `StorageId`；P032/P042/P049 实现转移计划/执行/收据；P038 实现流体双视图；P050/P056 用 `ItemKey/FluidKey/MatchMode`；P029 提供观察来源。
- 反向禁止：本包不得 import `core/autocore/automation/architect/ui/addons/main`；实现包不得改名/换包/删字段/改公式；不得另建预留或库存扣减缓存；`api.storage.Confidence` 与 `api.world.Confidence` 不互换（类型不同即编译失败）。

## 7. 状态、不变量与错误码

- 状态：预留 `RESERVED → LOADED → CONFIRMED / RELEASED / LOST`；收据 `CONFIRMED / PARTIAL / UNCONFIRMED / LOST / CANCELLED`；结果 `COMPLETED / PARTIAL / FAILED / CANCELLED / UNCERTAIN`（任一 `UNCONFIRMED` → `UNCERTAIN`）；claim `PENDING → AVAILABLE → CONSUMED / RELEASED / LOST`。
- 不变量（C02 §4）：预留与收据是库存唯一事实；可用量公式唯一且不为负；流体的 mB 与容器实体、同网多终端、缓存与快照均不重复计数；预留/收据只能经 `ReservationLedger` 变更，非法/越权/超量/状态不符无副作用；无观察不预留；未确认点击不 `LOADED`、不 `CONFIRMED`、不重放；失败/取消只释放未确认/未占用部分；同一实物唯一归属；`SupplyClaim` 属父且不与预留重复计入；恢复只重建已确认部分；UI/缓存/预览不得当可用或已到账。
- 错误码（C02 §5，`RTS-RES-xxx`）：`001` 观察缺失/未知；`002` 可用量不足（不部分建立）；`003` 存储/容器/provider 不支持；`004` 匹配模式不允许执行；`005` 槽/容器身份不符或窗口失效；`006` 预留/claim 不存在或不属于该任务；`007` 非法状态迁移/数量超 remaining；`008` 整桶/整单元/不可分容器被拆分；`009` 预留过期；`010` 双重计账/占用冲突；`011` 未确认在途被当确认/重放；`012` 收据丢失或两端不一致；`013` AE2/LP 空网络/同步/权限/身份不明；`014` SupplyClaim 非法；`015` 重建不一致或持久化失败；`016` 容量/槽位/背包空间不足；`017` 现场与预留/收据不一致。异常由实现转诊断（`Diagnostic`，P007/P010），不把异常文本给 UI。

## 8. 边界条件表（15 条；完整 18 条见 C02 §6，由实现包逐条测试）

| # | 场景 | 必须行为（错误码） |
|---:|---|---|
| 1 | 两任务同时预留同一批实物，余额只够一个 | 先到者 `RESERVED`；后者不足→`RTS-RES-002`，不部分建立、不改账本 |
| 2 | 观察 40、他任务已预留 10、本任务另有 20 在途 SUPPLY | `available=30`；20 在途不计现货、不扣 30、不可投入机器/重复下单 |
| 3 | 点击已发出但无收据 / 来源已减、目的未确认 | 不 `markLoaded`、不 confirm；在途已扣减可用；超时→`UNCONFIRMED`；不重放、不记成功（`011/012`） |
| 4 | 来源确认消失、目的无到账 | `markLost`/`lostAmount`；保留证据；可用量按实际重算；不重发同一动作 |
| 5 | 预留 10 后重读来源只剩 7 | 先释放 3 或重算；不得按旧 10 发送；不足则短缺/重规划，记 `RTS-RES-017` |
| 6 | 流体 1000 mB 与满单元为同一实物 | 只计一次；预约 mB 锁定实体槽；他任务不可同时取该单元；空单元/桶按收据（`010`） |
| 7 | 需求 600 mB 而只允许整桶/整单元/不可分容器 | 拒绝拆分 `RTS-RES-008`；`wholeUnitOnly=true` 时仅整取整放 |
| 8 | AE2 空快照但未 `CONFIRMED`（超时/无权限/多终端） | 视为 `UNKNOWN`；不清旧缓存、不当空、不合并不同网络；不据此扣可用（`013`） |
| 9 | AE2 确认空网络（`CONFIRMED` 空快照） | 清该网络旧库存条目；缓存只读；`available` 不含旧值；其他网络不受影响 |
| 10 | LP 订单在途/超时/重启 | 先记账后发送；超时保留订单、不撤单、不重发；重启按原订单续等；未到账不计可用（`013`） |
| 11 | 子任务产出未完成时父任务想使用 | claim 为 `PENDING`，非现货、不可投入机器；子完成 `deliverClaim` 后 `AVAILABLE`，其他任务不可占用 |
| 12 | 父消费/子取消/非父消费 | 父 `consumeClaim`→`CONSUMED`；子取消/失败→`RELEASED`；非父或跨 scope→`RTS-RES-014`；父终态释放未结 claim |
| 13 | 用缓存/预览数量当可用或已到账 | 拒绝；`ESTIMATED/UNKNOWN` 不参与执行预留；执行前必须重读；缓存仅 UI/规划 |
| 14 | EXACT 取料遇到 recipe/ore 等价物 | 不拿等价物顶替；可用量不足报缺；可替代须重规划后按新预留执行（`004`） |
| 15 | 恢复重建时存在 `UNCONFIRMED/LOST/LOADED`；或存料槽位/背包空间不足 | 仅已确认部分恢复，未确认/丢失保留待核对、不重放、不自动补；空间不足记 `RTS-RES-016`，只记已存 `PARTIAL`，不丢地/不超容量 |

## 9. 测试类与命令

- 本包只冻结 API，**不写测试文件**；C02 §7 冻结类名由实现包补齐：`core.ledger.ReservationLifecycleTest`、`AvailabilityFormulaTest`、`SupplyClaimTest`、`FluidDualViewLedgerTest`（P017）；`autocore.transfer.TransferPlanTest`、`TransferReceiptTest`、`TransferRecoveryTest`（P032/P042）；`autocore.fluid.FluidDualViewTest`（P038）。每类覆盖正常、边界、失败/恢复，使用 `FakeClock`、内存快照与固定输入。
- 可复制验收（ASCII 映射盘或 CI 根）：`.\gradlew.bat compileRtsApiJava --console=plain`；实现包落地后 `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.ledger.*" --tests "com.gtnhrts.rts.test.autocore.transfer.*" --console=plain`。实机：**未做**；AE2/LP/抽屉/GT 罐/背包双视图由 P034–P037/P041–P043 按 `04 K10` 记录，不得以无头测试冒充。

## 10. GitHub 交付

- 分支 `pkg/P004-api-resource`（从最新 `rewrite-v2` 拉出，只含 §4 写集）；提交 `feat(r2-api): freeze resource, storage and reservation contracts`；PR 标题 `[P004] API 资源、仓储与预留`；标签 `r2` `wave-0` `priority-p0` `module-api`；里程碑 `R2 W0`。
- PR 正文：写集 32 文件；`compileRtsApiJava` 输出；C02 逐项对照与 §2 差异说明（`Source`、无 `StackSpec/AvailabilityQuery`）；测试未做、实现归后继包、实机未做；`docs/r2/packages/P004-api-resource-storage.md` 为说明文件。

## 11. 红线与回执

- 不改 C02/C01/C03、不改 P001–P003 文件、不改其它包说明；不新增 MC/Forge/Gson/旧代码 import；不写实现、不写测试、不改构建；不定义 team/server/网络/数据库类型；不另造 `StorageSource/StackSpec/AvailabilityQuery` 别名；与 C02 不可调和时 → `NEED_CONTRACT_CHANGE` 停工报告。
- 回执：`DONE`；写集 32 个 API 文件；测试：`compileRtsApiJava` 通过（无实现/测试）；实机：未做；偏离：无（逐项照 C02；§2 列明与 W0 初始清单的差异）；未解决：P017/P030/P032/P038 按 C02 实现并补测试，`api.world.Confidence` 与 `api.storage.Confidence` 不得互换。
