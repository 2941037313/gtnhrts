# P017 · 预留账本

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P017 · 预留账本 |
| 模块 / 源集 | `core`（`rtsCore` 纯 Java；零 MC/Forge/GT/LWJGL/Gson/旧代码） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W1 / W1-A / 顺序 17；前置 P004（`api.resource/storage/ledger`）、P009（`Journal`/`ScopeId`）、P012（`Clock`/tick 约定）；契约 C02 全文；后继 P018（实现任务查询端口）、P020/P021/P022、P029–P049、P057、P064–P076、P121/P125、P143 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/ledger/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/ledger/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.ledger.lang`；修改：无 |
| 完成后状态 | `ReservationLedger` 四类预留/状态机/槽锁/流体双视图/可用量公式/在途/`SupplyClaim`/`observe`/`rebuild` 可纯测；C02 §3–§6 的账本行逐条覆盖；写入先落 P009 意图日志再改内存，坏日志 fail-closed；不写世界/容器/点击/UI/团队/服务端 |
| 契约引用 | C02 §2–§4/§6/§8（最高优先）、C01 §2（`TaskId`/`InstructionId`/`TaskState`）、C09 §7（意图/结果日志）、C07 M6（诊断脱敏边界）、`02` §6.4/§7/§14、`04` §3–§4、`09` ADR-07/08/17/19、P004/P009/P012/P013 |

## 1. 四层边界

- **做什么**：在 `core.ledger` 实现 `api.ledger.ReservationLedger`：`STOCK/TOOL/SUPPLY/OUTPUT` 预留与 `RESERVED→LOADED→CONFIRMED`/`RELEASED`/`LOST`，`markLoaded/confirm/release/markLost` 部分量，TTL 过期，槽/容器实体锁，EXACT/MatchMode 观察汇总，`available = 观察实物 − 在手预留余额 − 在途未确认`，`noteInFlight/clearInFlight`，`SupplyClaim` 全生命周期与父/子/终态清扫，`observe` 最新可用观察，`rebuild` 重建；写入经 P009 `Journal` 意图流先落盘再改内存；诊断走 `DiagnosticSink`。
- **不做什么**：不做转移计划/执行/收据（P032/P042/P049）、容器/AE2/LP 读取与网络语义（P031/P033–P038）、配方等价/矿辞判定（P030/P057 提供 `LedgerMatchResolver`）、任务状态机与父子真相（P018）、权限/审批（P025）、UI/命令（P015/P104）、恢复报告与协调（P022）；不读世界/背包/容器、不点击/开窗/不改 MC；不新增 API 类型/kind/错误码；不把缓存、预览、未交付 SUPPLY/claim、ESTIMATED/UNKNOWN 当现货或已到账；不做团队/服务端协调（仅本玩家 scope）。
- **以什么形式**：`core.ledger` 纯 Java record/class；构造端口 `(ScopeId, LedgerLog, LedgerTaskLookup, LedgerMatchResolver, DiagnosticSink, java.time.Clock)`；仅主线程串行调用，无锁、无后台线程、无可变全局静态；tick 由调用方传入；`observe` 不落盘，其余状态变更以 `record:"ledger"` JSON 行追加。
- **做到什么程度**：`compileRtsCoreJava` 通过；5 个纯测试类全绿（C02 冻结名 4 个 + `LedgerRecoveryTest`）；P018 实现 `LedgerTaskLookup`、P021 装配并把实例注册进 `RtsServices`；P020/P022/P042/P049/P038 只经 `ReservationLedger` 读写；无 UI/无 MC 场景下守恒、部分完成、未确认隔离、流体不双计、claim 归属与重建均可判定。

## 2. 上下文与接缝（只读）

- 只读：C02 全文（冻结签名/公式/状态/错误码）、`02` §6.4/§7、`04` §3–§4、`09` ADR-07/08/17/19、C01 §2（`TaskId`/`InstructionId`/`TaskState`）、C09 §7、`05` §5、P004/P009/P012/P013 已落盘说明；不读旧 `JobReservations`/`ItemKey`/库存扣减实现。**P004**：直接实现 `api.ledger.ReservationLedger` 与 `ReservationDeniedException`；引用 `Reservation/ReservationId/ReservationKind/ReservationState/ReservationRequest`、`SupplyClaim/ClaimState`、`api.resource.*`、`api.storage.*`、`api.core.TaskId/InstructionId/TaskState`；不重定义/不新增 API 类型。
- **P018/P021**：`LedgerTaskLookup { boolean exists(TaskId); Optional<ScopeId> scopeOf(TaskId); boolean isDirectParentChild(TaskId parent, TaskId child); TaskState state(TaskId); }` 由 P018 的 `TaskRuntime` 实现；装配（P014/P021）构造账本时注入；缺失/抛错时预留与 claim 写操作 fail-closed（`RTS-RES-014` 或 `006`）并记诊断，不猜任务关系。P021 还负责按 tick 调 `expire`/`rebuild` 的时机与跨任务调用归属校验。
- **P030/P057/P038/P020/P022/P042/P049**：`LedgerMatchResolver { boolean matches(ResourceKey held, ResourceKey requested, MatchMode mode); }` 供 RECIPE/ORE 汇总；EXACT 内置 `ResourceKey.equals`（P030 的 canonical/normalizedNbt 保证同键相等）；未注入 resolver 时 RECIPE/ORE 一律 `RTS-RES-004`。P020 在发送前 `noteInFlight`、收据核对后 `clearInFlight`/`markLoaded`/`confirm`；P022 先 `observe` 再 `rebuild`；P042/P049 按收据调用变更；P038 提供 mB/容器双视图条目与整单元约束输入；本包不解析收据内容。
- **C02 契约限制（报 `CONTRACT-GAP`，不自行改 API）**：`consumeClaim/markLoaded/confirm/release/markLost` 签名无调用方 `TaskId`，账本无法区分“非父/不属于该任务”的调用者；本包按冻结签名实现，可判定部分（claim 父子/跨 scope 在 `createClaim`、状态/数量/归属字段）由账本强制，调用方归属由 P021/P025 在调用边界校验；不改 C02/P004。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/ledger/  package-info.java LedgerCodes.java LedgerLog.java JournalLedgerLog.java LedgerTaskLookup.java LedgerMatchResolver.java LedgerRecords.java ReservationLedgerImpl.java ReservationStore.java ClaimHold.java LedgerAudit.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/ledger/  ReservationLifecycleTest.java AvailabilityFormulaTest.java SupplyClaimTest.java FluidDualViewLedgerTest.java LedgerRecoveryTest.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/ledger/testkit/  InMemoryLedgerLog.java RecordingSink.java FixedClock.java LedgerFixtures.java FakeTaskLookup.java FakeMatchResolver.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.ledger.lang
```

- 同目录只允许新增同族小类型；语言片段只放 `rts.core.ledger.*` 键，en/zh 同键、UTF-8 无 BOM。禁止修改：`build.gradle.kts`、`rtsApi/**`、P001–P016 文件、`core/task/**`、`core/command/**`、`core/sched/**`、`core/action/**`、`core/control/**`、`core/module/**`、`core/store/**`、`core/diag/**`、旧源码/旧测试、语言/配置总表、`VERSION`、`docs/r2` 其它文件。

## 4. 契约与类型

- **实现接口**：`api.ledger.ReservationLedger` 全部 18 个方法逐一实现（`reserve/markLoaded/confirm/release/markLost/available/findReservation/reservations/noteInFlight/clearInFlight/createClaim/deliverClaim/consumeClaim/releaseClaim/loseClaim/findClaim/claimsOfParent/observe/rebuild`）；`ReservationLedgerImpl` 为唯一实现，构造后由装配注册进 `RtsServices`；模块只拿接口。
- **端口**：`LedgerLog { void append(ScopeId, String line); List<String> replay(ScopeId); }`，`JournalLedgerLog` 适配 P009 `Journal.appendIntent/replayIntents`，每行 `recording` JSON：`{"record":"ledger","v":1,"op":...,"atTick":...}`（操作字段随 op）；`LedgerTaskLookup`/`LedgerMatchResolver` 见 §2；`LedgerRecords` 用 Gson 2.2.4 兼容 API（`new JsonParser().parse(String)`、`JsonObject`）编解码并严格校验，禁用 `parseString`/`parseReader`/`asMap`/`toJsonTree`。
- **错误码与语言键**：只用 C02 §5 的 `RTS-RES-xxx`：`001` 无可用观察/未知；`002` 可用量/槽量不足；`004` MatchMode 不允许（reserve 非 EXACT 或未注入 resolver 的 RECIPE/ORE）；`006` 任务/预留/claim 不存在；`007` 非法状态迁移/数量/参数；`008` 整单元/整桶被拆分或数量非 1000 mB 倍数；`009` 过期（诊断，释放未占用）；`010` 槽/实体/在途冲突；`012` 丢失/两端不一致；`014` claim 非法（父子/跨 scope/非终态约束/超量/非全量关闭）；`015` 记录/回放/重建/持久化不一致（fail-closed）；`017` 现场与预留/在途不一致（重读/重算）；`003/005/011/013/016` 由适配器/执行层使用，本包不新增码。语言键 `rts.core.ledger.{expired,lost,rebuilt,loaded-downgraded,inconsistent,persist-failed,claim-released,claim-lost,record-unreadable}`；玩家可见文本由调用方以 `ReservationDeniedException.messageKey()`/诊断码映射，本包不拼 UI 文案。

## 5. 实现规格

1. **预留状态与守恒**：字段语义 `remaining = reserved − confirmed − released − lost`；`loadedAmount` 为当前已装入手/机器且未确认部分（含于 remaining），`loaded ≤ remaining`。`markLoaded(a)` 仅 RESERVED/LOADED 且 `0<a≤remaining−loaded`，`loaded+=a`；`confirm(a)` 仅 RESERVED/LOADED 且 `0<a≤remaining`，`confirmed+=a`、`loaded=max(0,loaded−a)`（先耗 loaded）；`release(a)` 仅 `0<a≤remaining−loaded`（仅未占用），`released+=a`；`markLost(a)` 仅 `0<a≤remaining`，`lost+=a`、`loaded=max(0,loaded−a)`。每次变更后：`remaining==0` 终态按 `lost>0→LOST`、`confirmed>0→CONFIRMED`、否则 `RELEASED`；`remaining>0` 时 `loaded>0→LOADED` 否则 `RESERVED`；终态不再迁移（`007`）。`updatedAtTick` 单调不回退；越界/非法量 `007`；`request.amount<=0`/`sourceSlot` 非法 `007`。所有写方法先校验全部不变量，失败无副作用。
2. **观察与可用量**：`observe(snapshot)` 按 `storageId` 只接受 `revision` 更大者（相等/更旧忽略）；`Confidence.UNKNOWN/ESTIMATED` 快照只记“最近尝试”，不得覆盖最近可用（CONFIRMED/OBSERVED）快照、不得当空、不得据此扣可用；`CONFIRMED` 空快照覆盖旧可用并把该 storage 记为确认空；条目仅取 `confidence ∈ {CONFIRMED,OBSERVED}`，同 `(storageId, slot)` 重复取最后一条并记 `015` WARN 诊断；`observed(key, match)` 按 match 汇总（EXACT 用 equals；RECIPE/ORE 用 resolver，缺 resolver→`004`）。在手余额 = `STOCK/TOOL/OUTPUT` 的 remaining + `SUPPLY` 中 `state==LOADED` 的 remaining + claim backing OUTPUT hold 的 remaining（`RESERVED` 的 SUPPLY 不计）；在途 = `noteInFlight` 未清除量。`available = observed − 在手余额 − 在途`；无任何可用观察 → `001`（UNKNOWN≠0）；溢出或结果 `<0` → `015` 并置 inconsistent（写操作在 `rebuild` 前一律 `015`）。
3. **`reserve(request, tick)`**：先 `expire(tick)`、claim 清扫；`match!=EXACT→004`；`taskId` 不存在/非本 scope→`006`；`STOCK/TOOL` 必须 `sourceSlot` 具体（`index>=0`、storageId 非空）否则 `007`；`SUPPLY` 必须 `sourceSlot==null` 否则 `007`；`OUTPUT` slot 可空、非空则须具体；`SUPPLY` 不要求观察、不扣 available（仍受 task 校验与 `wholeUnitOnly` 约束）；`STOCK/TOOL/OUTPUT` 须对该 slot/key（或 aggregate）有可用观察，缺→`001`。`wholeUnitOnly=true` 且 FLUID：`amount` 必须为 1000 mB 正整数倍，且该预留后续 `markLoaded/confirm/release/markLost` 量均为 1000 倍数，否则 `008`；ITEM 按整数件记账并由槽锁+适配器保证不可分容器。槽锁：活跃预留（remaining>0 且 sourceSlot 非空）锁定 `(storageId,index)`；同槽新预留仅允许同 `taskId` 且同 `key` 且同 `kind`，否则 `010`；槽级校验 `observed(该槽/key, EXACT) − 该槽已有活跃 remaining ≥ amount` 否则 `002`；聚合 `available(key, EXACT, tick) ≥ amount` 否则 `002`；不部分建立。`ttlTicks>0` 时 `expiresAtTick=tick+ttl`（溢出→`007`），`0` 不过期。
4. **`expire(tick)`**：对 `expiresAtTick>0 && tick>=expiresAtTick` 且未过期标记的预留：释放 `max(0, remaining−loaded)`（不释放 LOADED/CONFIRMED），记 `009` 诊断一次；剩余 loaded 或 0 时状态按 §5.1 重算；不释放已确认/已装入部分；不删记录。`available` 与各带 tick 方法入口先过期。
5. **在途**：`noteInFlight(instructionId,key,amount,tick)`：参数空→NPE、`amount<=0→007`；同 instructionId 同 key/amount 幂等（不重复扣、不重复写日志）；同 id 不同参数→`010`；登记未覆盖转出，若导致 `available<0` → `017` 且不登记；追加 `INFLIGHT_NOTE` 再入内存。`clearInFlight(id,tick)`：缺失为 no-op；存在则追加 `INFLIGHT_CLEAR` 再移除；只由收据/核对后调用，账本不自动清在途；`rebuild` 保留未清在途。
6. **`SupplyClaim`**：`createClaim(parent,child,key,amount,tick)`：`amount>0`；`LedgerTaskLookup` 校验两者存在、同 scope（本账本 scope）、`isDirectParentChild`、父非终态、子非 `FAILED/CANCELLED`，否则 `014`/`006`；`PENDING`，`delivered=0,consumed=0`；`PENDING` 不计现货、不扣 available、不可投入机器。`deliverClaim(id,amount,storageId,tick)`：PENDING/AVAILABLE，`amount>0` 且 `delivered+consumed+amount≤amount`，`delivered+=amount`→`AVAILABLE`，并创建/追加该 claim 的 backing OUTPUT hold（parent、key、无槽、remaining=delivered 增量；hold 计入在手余额一次，不出现在 `reservations(taskId)` 与 `findReservation`）。`consumeClaim(id,amount,tick)`：仅 AVAILABLE，`0<amount≤delivered`，`delivered-=amount`、`consumed+=amount`、hold confirm 同量；`consumed==amount`→`CONSUMED`，否则保持 AVAILABLE。`releaseClaim/loseClaim(id,amount,reasonKey,tick)`：仅 PENDING/AVAILABLE，`amount` 必须等于 `amount−consumed`（全量关闭），否则 `014`；release 释放 hold 剩余→`RELEASED`，lose 对 hold `markLost`→`LOST`；`delivered+consumed≤amount` 始终成立。清扫：每个带 tick 方法先按 lookup 将父终态（`COMPLETED/FAILED/CANCELLED`）或子 `FAILED/CANCELLED` 的未结 claim 全量 release（`RELEASED`，记诊断）；已 `CONSUMED`/`RELEASED`/`LOST` 不复活。
7. **持久化/回放/fail-closed/并发**：每次成功变更按“校验→追加日志（P009 `appendIntent` 含 fsync）→应用内存”顺序；追加失败→`015`（`persist-failed`），内存不变、不覆盖旧记录；`observe` 不落盘。构造时回放 `record=ledger` 行并重建；坏 JSON/未知 op/字段缺失/非法迁移/重复冲突→抛 `ReservationDeniedException("RTS-RES-015")`，装配 fail-closed（不注册账本、不追加、不截断日志、诊断 ERROR）；忽略非 ledger 行，不截断/不归档（与 P015/P020 共用意图流；截断保留未结记录，否则 `CONFLICT`）。`rebuild(tick)`：`expire`+清扫；将未核实的 `LOADED` 降为 `loaded=0`（remaining 不变，按 §5.1 重算状态）并逐条记 `017` WARN；保留 `CONFIRMED/RELEASED/LOST` 与在途、claim 与 hold；不自动补 LOADED/CONFIRMED、不重放/不重下单；对所有已观察 key 重算 available，若不一致记 `015` 并保持 inconsistent；幂等、不写日志。全部方法仅主线程串行、无锁；`available` 只读不扣；账本不建线程/定时器，过期与清扫由调用方 tick 驱动。

## 6. 边界条件表（10 条，每行至少 1 个纯测试；完整 18 行见 C02 §6）

| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 两任务同时预留同一批实物，余额只够一个 | 先到者 `RESERVED`；后者 `RTS-RES-002`，不部分建立、账本与日志不变 | `AvailabilityFormulaTest`、`ReservationLifecycleTest` |
| 2 | 观察 40、他任务已预留 10、本任务另有未交付 20 `SUPPLY` | `available=30`；20 不计现货、不扣 30、不可投入机器；SUPPLY `RESERVED` 在 `reservations(task)` 可见；不重复下单由调用方据可见项防重 | `AvailabilityFormulaTest`、`ReservationLifecycleTest` |
| 3 | 预留 10，取 6 已确认到账（`markLoaded(6)`+`confirm(6)` 或直接 `confirm(6)`） | `remaining=4`、`confirmed=6`、state `RESERVED`/`LOADED`；可用量按实收重算；不按整批完成；`confirm` 后 loaded 不超 remaining | `ReservationLifecycleTest` |
| 4 | 点击已发出无收据；来源已减/目的未确认；来源确认消失、目的无到账 | 不 `markLoaded`/不 `confirm`；`noteInFlight` 扣减可用、超可用报 `017` 不登记；`markLost` 记 `lostAmount` 并 `LOST`、保留证据；不自动重放/不发同一动作 | `AvailabilityFormulaTest`、`ReservationLifecycleTest` |
| 5 | 预留 10 后重读来源只剩 7 | 先 `release(3)` 或重算；不得按旧 10 发送；不足报 `002`/`017`；`release` 仅释放未占用，超 `remaining−loaded` 报 `007` | `ReservationLifecycleTest` |
| 6 | EXACT 取料遇等价物；流体 1000 mB 与满单元为同一实物；他任务取同槽单元 | `reserve` 非 EXACT→`004`；EXACT 不拿等价物顶替；mB 预约锁定承载槽，同槽跨任务/跨 key（物品↔流体）→`010`；同槽同任务同 key 才可叠加且受槽量约束；空单元/桶按收据量；每 key 汇总只计一次 | `FluidDualViewLedgerTest`、`AvailabilityFormulaTest` |
| 7 | 需求 600 mB 且 `wholeUnitOnly=true`；`markLoaded/confirm/release/markLost` 非 1000 倍数 | `RTS-RES-008`，无部分建立/无状态变化；整桶/整单元/不可分容器仅整取整放 | `FluidDualViewLedgerTest`、`ReservationLifecycleTest` |
| 8 | AE2 空快照为 UNKNOWN（超时/无权限）；确认空快照（CONFIRMED 空 entries）；旧 revision | UNKNOWN 不覆盖旧可用、不当空、不扣可用、记尝试；CONFIRMED 空清该 storage 旧条目、其他 storage 不受影响；旧/等 revision 忽略；无可用观察 `available`→`001` | `AvailabilityFormulaTest` |
| 9 | 子任务产出未完成/`PENDING` 时父使用；交付→`AVAILABLE`；父消费；非父子/跨 scope；父终态/子失败/取消；非全量关闭 | `PENDING` 非现货、不扣可用；`deliver` 后 hold 计入在手且其他任务不可预留；`consume`→`CONSUMED`；非直接父子/跨 scope→`014`；父终态或子失败/取消→清扫 `RELEASED`；`release/lose` 非全量→`014`；claim 与 hold 不重复计数 | `SupplyClaimTest` |
| 10 | 重启用 `rebuild`：存在 `LOADED`/`CONFIRMED`/`LOST`/在途/`claim`；坏日志/写入失败 | 未核实 `LOADED` 降 `RESERVED` 记 `017`；`CONFIRMED/LOST`/在途/claim 保留；不自动补/不重放；可用量重算，`<0`/溢出记 `015`；坏日志构造抛 `015`、不截断不覆盖；追加失败内存不变；`rebuild` 幂等 | `LedgerRecoveryTest` |

## 7. 施工步骤

1. 拉分支 `pkg/P017-reservation-ledger`；核对 C02 §2–§3 与 P004/P009/P012 已落盘签名；确认 `core.ledger` 未被占用；**只按 C02 冻结签名实现**，所有失败先写 `ReservationDeniedException` 映射表。
2. 写 `LedgerCodes`/`LedgerLog`/`JournalLedgerLog`/`LedgerTaskLookup`/`LedgerMatchResolver`/`LedgerRecords`/`LedgerAudit`/`ClaimHold`/`ReservationStore`（纯状态与校验、日志 op 回放）/`ReservationLedgerImpl`（tick 入口→过期/清扫→校验→追加→应用→诊断）；`observe`/`available` 读路径单独实现并覆盖不一致检测。
3. 写 5 个纯测试类与 testkit（`InMemoryLedgerLog` 注入追加失败/坏行、`FixedClock`、`LedgerFixtures` 构造快照/请求、`FakeTaskLookup`、`FakeMatchResolver`）；按 §6 10 行 + C02 §6 其余项覆盖正常/边界/失败恢复；写 `core.ledger.lang` 双语言片段；运行 §8，检查 `src/rtsCore` 无 MC/Forge/旧代码/Gson 新 API；记录输出并提交 PR。实机：**未做**（纯核心，无 MC 运行面）；世界容器/AE2/LP 读取与收据核对由 P031–P049/P147 实机覆盖。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；不打包、不递增 `VERSION`。

```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.ledger.*" --console=plain
.\gradlew.bat rtsPureTest --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\ledger -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|JsonParser\.parseString|parseReader"
```

- 期望：前三条 `BUILD SUCCESSFUL`；`core.ledger.*` 5 个测试类全通过、0 failed；全量 `rtsPureTest` 不被破坏；最后一条无匹配（自身 `com.gtnhrts.rts.` 除外）。纯测试不依赖墙钟/真实容器/磁盘根目录；日志用 `InMemoryLedgerLog`。

## 9. GitHub 交付、红线与回执

- 分支 `pkg/P017-reservation-ledger`（从含 P001–P016 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-ledger): add reservation ledger, supply claims and recovery`、`test(r2-ledger): cover conservation, fluid locks, claims and rebuild`；不合并、不 force push。PR 标题 `[P017] 预留账本`；标签 `r2` `wave-1` `priority-p0` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、C02 §3/§6 映射、`available`/SLOT/claim 规则、写前日志与 fail-closed、错误码表、`LedgerTaskLookup`/`LedgerMatchResolver` 接缝、纯测试输出、未实机、CONTRACT-GAP 与偏离/未解决。
- 红线与回执：只写 §3；不改 C02/P004/P009/P017 以外文件；不新增 API/kind/错误码；不把缓存/预览/未交付 SUPPLY/claim/UNKNOWN 当现货或已到账；不自动重放/自动补 LOADED/CONFIRMED/自动截断日志；不读世界/容器、不点击/开窗；不引 Gson 新 API/MC/Forge/旧代码/新依赖；不建线程/可变全局静态；不伪造实机。回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过/失败数；未实机；偏离/未解决（`CONTRACT-GAP(P017, C02)` 调用方归属、`SUPPLY` 交付判定按 state=LOADED、日志保留依赖 C09 §7 约定）；给后继：P018 实现 `LedgerTaskLookup`，P020 用 `noteInFlight/clearInFlight`，P022 先 `observe` 再 `rebuild`，P042/P049 按收据调用 `markLoaded/confirm/release/markLost`，P038 提供双视图与整单元约束。
