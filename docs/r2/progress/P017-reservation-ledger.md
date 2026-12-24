# P017 · 预留账本 — 交接

- 状态：**DONE_PENDING_MERGE**（包分支已提交并自验，等待总控复核合入 `rewrite-v2`）
- 分支 / worktree：`pkg/P017-reservation-ledger` @ `.agents/worktrees/P017-reservation-ledger`（从最新 `rewrite-v2` @ `2cdc6d4` 独立拉出）
- 提交：`a9452db feat(r2-ledger): add reservation ledger, supply claims and recovery`；`5f9d392 test(r2-ledger): cover conservation, fluid locks, claims and rebuild`
- 最后更新：2026-12-24 19:52（Asia/Hong_Kong）
- 执行者：年糕（dsh-3）
- 前置：P004（`api.ledger/resource/storage`）、P009（`Journal`/`ScopeId`/`core.store`）、P012（tick 约定）均已合入；P027 已合入 `c820171`，P009 已合入 `9b5aa58`。

## 已完成（实际写集）

- **生产 11 文件**（`src/rtsCore/java/com/gtnhrts/rts/core/ledger/`）：
  - `package-info.java`、`LedgerCodes.java`、`LedgerLog.java`、`JournalLedgerLog.java`、`LedgerTaskLookup.java`、`LedgerMatchResolver.java`、`LedgerRecords.java`、`LedgerAudit.java`、`ClaimHold.java`、`ReservationStore.java`、`ReservationLedgerImpl.java`。
- **语言片段 2 文件**：`src/main/resources/assets/gtnhrts/rtslang/en_US/core.ledger.lang`、`zh_CN/core.ledger.lang`，各 9 个 `rts.core.ledger.*` 同键片段。
- **纯测试 11 文件**：`src/rtsPureTest/java/com/gtnhrts/rts/test/core/ledger/` 下 5 个测试类（`ReservationLifecycleTest` 3、`AvailabilityFormulaTest` 6、`SupplyClaimTest` 3、`FluidDualViewLedgerTest` 3、`LedgerRecoveryTest` 5，共 **20 个 `@Test`**）+ `testkit/` 6 个确定性替身（`InMemoryLedgerLog`、`RecordingSink`、`FixedClock`、`FakeTaskLookup`、`FakeMatchResolver`、`LedgerFixtures`）。
- 另加本交接与进度总览。未改 P004/P009/P012/P018/构建/版本/旧代码/其它包文件；未新增共享 API 类型/kind/错误码。

## 实现说明

- **`ReservationLedgerImpl implements api.ledger.ReservationLedger`**：逐一实现全部 19 个接口方法；构造 `(ScopeId, LedgerLog, LedgerTaskLookup, LedgerMatchResolver /*可空*/, DiagnosticSink, java.time.Clock)`；只主线程串行，使用私有状态克隆，无锁、无静态可变、无自有线程/定时器/墙钟/IO 依赖（P009 日志实现可落盘）。
- **预留状态机/C02 §5.1**：`RESERVED→LOADED→CONFIRMED`、部分 `confirm/release/markLost`、`remaining=reserved-confirmed-released-lost`、`loaded<=remaining`；状态按剩余与 loaded/lost/confirmed 冻结重算；终态不可再迁移；`updatedAtTick` 单调不回退；越界/非法参数量→`RTS-RES-007`。
- **观察/可用量/C02 §5.2**：`observe` 按 storageId 只接受 revision 更大尝试；`UNKNOWN/ESTIMATED` 只记最近尝试，不覆盖 usable、不当空、不扣可用；`CONFIRMED/OBSERVED` 条目过滤估计值，重复 `(storageId,slot)` 取最后并记 `RTS-RES-015` WARN；`CONFIRMED` 空快照覆盖该 storage 为空，其他 storage 不受影响。`available(key, match)=observed(所有 usable 快照匹配条目)−在手余额−在途`；在手余额=`STOCK/TOOL/OUTPUT remaining` + `SUPPLY(state==LOADED) remaining` + claim backing hold `remaining`；在途为未清 `noteInFlight`；无任何 usable 观察→`001`；溢出或结果 `<0`→`015` 并置 inconsistent；EXACT 用 `ResourceKey.equals`，RECIPE/ORE 仅用注入 resolver（缺失→`004`）。
- **`reserve`/槽锁/整单元/C02 §5.3–5.4**：入口先过期+claim 清扫；`match!=EXACT→004`；任务存在且同 scope、不存在/跨 scope→`006`；`STOCK/TOOL` 必须具体 slot、`SUPPLY` slot 必须 null、`OUTPUT` slot 可空且非空须具体，否则 `007`；`ttlTicks` 溢出→`007`；活跃预留按 `(storageId,index)` 锁槽，同槽仅同 taskId+同 key+同 kind 可叠加，否则 `010`；槽级 `observed(slot,key,EXACT) − 已锁 remaining ≥ amount` 且聚合 `available(EXACT) ≥ amount`，否则 `002`（不部分建立）；`SUPPLY` 不要求观察、不扣 available；FLUID 且 `wholeUnitOnly`：创建 amount 与后续 markLoaded/confirm/release/markLost 均须为 1000 mB 正整数倍，否则 `008`，ITEM 按整数件。过期释放 `max(0,remaining-loaded)`，不释放已装入/已确认，状态重算，`009` 诊断每个预留一次；不删除记录。
- **在途**：`noteInFlight` 同 instructionId 同 key/amount 幂等（不扣不写日志），不同参数→`010`；登记前可用不足（`available<amount`）→`017` 不登记；`available` 扣除后为负由公式→`015` inconsistent；`clearInFlight` 缺失 no-op，存在才追加 `INFLIGHT_CLEAR` 再移除；rebuild 保留在途，不自动清。
- **`SupplyClaim`/hold/C02 §5.6**：`createClaim` 校验二者存在、同 scope、直接父子、父非终态、子非失败/取消，不符合→`014`/`006`；`PENDING` delivered=consumed=0，不计现货、不扣可用、不出现在 `reservations(parent)`/`findReservation`；`deliverClaim` PENDING/AVAILABLE 且累计不超 amount，追加/合并 backing OUTPUT hold `remaining=delivered`；`consumeClaim` 仅 AVAILABLE 且 `0<a<=delivered`，交付量减、已耗增、hold 同量确认，累计到 amount→`CONSUMED`，否则保持 `AVAILABLE`；`releaseClaim/loseClaim` 必须 `a==amount-consumed` 全量关闭→`RELEASED`/`LOST`，否则 `014`；终态不复活；每次带 tick 入口先清扫父终态或子失败/取消的未结 claim 为 `RELEASED` 并记诊断，已 `CONSUMED/RELEASED/LOST` 不动。`ClaimHold` 对 `AVAILABLE && delivered>0` 只计一次在手余额，关闭移除。
- **持久化/回放/恢复/C02 §5.7**：每次成功变更在状态克隆上完成→按序 `LedgerLog.append` 全部 `record:"ledger",v:1,op:...,atTick:...` 行→全部成功后才替换内存 state→发诊断。追加失败→`015` `rts.core.ledger.persist-failed` ERROR，内存不变（含多行过期/清扫），不覆盖旧记录；`observe` 不落盘。构造回放只应用 `record=ledger` 行，非 ledger JSON 忽略不截断；坏 JSON/版本/未知 op/缺字段/非法状态迁移/重复 ID 或冲突→抛 `ReservationDeniedException("RTS-RES-015", "rts.core.ledger.record-unreadable")` 并发 ERROR，不注册/不追加/不截断。为保留每预留 `wholeUnitOnly` 语义，内部 `RESERVE` 行与后续 reservation 行带 `wholeUnitOnly` 布尔字段。`rebuild(tick)` 先过期/清扫（其日志照常写），再将所有未核实 `LOADED` 降为 `loaded=0, remaining` 不变并重算状态，逐条 `017` WARN `loaded-downgraded`（不写降级日志），保留 `CONFIRMED/RELEASED/LOST`、claim/hold、在途与观察；随后重算全部已观察/活跃 key 的 available，负值/溢出记 `015` ERROR `inconsistent` 并保持 inconsistent；全部非负则清除；幂等。
- **诊断/日志**：`LedgerAudit` 使用注入 `DiagnosticSink`/`Clock`，字段含 `messageKey` 与安全 id/canonical/数量，不写路径/敏感数据；诊断异常吞掉。`LedgerRecords` 仅用 Gson 2.2.4 兼容 `new JsonParser().parse(String)`/`JsonObject`/`JsonPrimitive`，逐层校验键集合、整数范围、枚举、UUID、引用/状态迁移；`LedgerCodes` 只用 C02 `RTS-RES-001/002/004/006/007/008/009/010/012/014/015/017`；语言键 `expired/lost/rebuilt/loaded-downgraded/inconsistent/persist-failed/claim-released/claim-lost/record-unreadable` 中 `rebuilt` 为保留片段，实际 rebuild 逐条使用 loaded-downgraded/inconsistent。

## 验证证据（无头；TEMP ASCII 镜像）

> 环境：Gradle 9.4.0、daemon JDK25、工具链 Azul JDK17、ASCII `GRADLE_USER_HOME`；源从 worktree 同步到 TEMP ASCII 镜像，实际提交只在 worktree。未打包/未安装。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 生产编译 | `.\gradlew.bat compileRtsCoreJava --console=plain --no-watch-fs` | `BUILD SUCCESSFUL`（随 r2Check 复跑；11 生产文件，无新增依赖） |
| P017 专项纯测试 | `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.ledger.*" --console=plain --no-watch-fs` | `BUILD SUCCESSFUL in 27s`；**20 passed / 0 failed / 0 errors / 0 skipped**：Availability 6、FluidDual 3、Recovery 5、ReservationLifecycle 3、SupplyClaim 3 |
| 全量 R2 门禁 | `.\gradlew.bat compileRtsCoreJava r2Check --console=plain --no-watch-fs` | `BUILD SUCCESSFUL in 1m30s`；`rtsPureTest` **219/219 passed**（基线 199 + P017 20），失败/错误/跳过 0；`r2Test` **1/1 passed**；总 220 |
| 静态红线 | 扫描生产 11 文件 `net.minecraft|cpw.mods|net.minecraftforge|org.lwjgl|com.gtnhrts.(非rts)|JsonParser.parseString|parseReader|new Thread|ThreadLocal|java.util.concurrent|System.out|Thread.sleep|System.currentTimeMillis|System.nanoTime` | **0 命中**；Gson 只用 `new JsonParser().parse(String)`、`JsonObject`、`JsonPrimitive`、`JsonElement`、`JsonNull`；无 MC/Forge/旧代码/新依赖/自有线程 |
| 语言片段 | en_US/zh_CN 逐行键比较 | 各 9 行、同 9 键、UTF-8 无 BOM；仅 `rts.core.ledger.*` |
| 写集 | `git status` / `git show --stat a9452db 5f9d392` | 13 个生产+语言文件（11 ledger 源码 + 2 lang）；11 测试文件（5 类 + 6 testkit）；仅新增 docs 交接/README；无越界修改 |

### P017 §6 / C02 边界覆盖映射

| # | 覆盖用例 |
|---:|---|
| 1 余额只够一个 | `AvailabilityFormulaTest.slotLockAndAggregateLimitsRejectPartialEstablishment`（先到 6 成功，后续 5 拒 002 不部分建立、日志不变）、`slotLocksRejectCrossTaskAndCrossKeySharing`（跨任务同槽 010） |
| 2 40/预留10/SUPPLY20 | `AvailabilityFormulaTest.formulaCountsOnHandOnceAndOnlyLoadedSupplyOrDeliveredHold`：observed40−stock10=30；SUPPLY `RESERVED`20 可见且不扣；`LOADED` 后才计在手；`CONFIRMED` 释放；重复在途/清除/超额 017 |
| 3 预留10取6 | `ReservationLifecycleTest.reserveConfirmPartialReleaseConservesRemainingBalance`（confirm6→remaining4、confirmed6、RESERVED；available 按实收；不整批完成）与 `loadedPortionOnly...` |
| 4 无收据不确认/在途/丢失 | `AvailabilityFormulaTest.formula...`（noteInFlight 扣可用、重复幂等、冲突 010、超额 017）；`ReservationLifecycleTest.loadedPortionOnly...`（markLost 记 lost 保留其他证据、009/012 诊断） |
| 5 重读只剩 7/只释放未占用 | `ReservationLifecycleTest.loadedPortionOnlyReleasesUnoccupiedAmountAndKeepsEvidence`（已 loaded 的 6 不得 release5；只释放 unoccupied；越界 007）；`LedgerRecoveryTest` inconsistency |
| 6 EXACT/等价物/流体双视图/槽锁 | `AvailabilityFormulaTest.recipeAndOreModesUseInjectedResolverAndStillDeductReservations`（resolver 汇总、非 EXACT reserve 004、无 resolver 004）；`FluidDualViewLedgerTest.fluidMilliBucketAndContainerViewsShareSlotLockButNotKeyOrAmount`（mB vs 容器物品键不互算、同槽跨任务/跨 key 010、同任务同 key 可叠、虚拟 OUTPUT） |
| 7 非整桶 500mB 全拒 | `FluidDualViewLedgerTest.wholeUnitFluidReservationRejectsNonMultipleMutationsWith008`（markLoaded/confirm/release/markLost 与 reserve 全部 008、无日志/状态）；`nonWholeUnitFluidUsesMilliBucketAmountsWithoutRounding`（false 时可分数 mB） |
| 8 UNKNOWN/ESTIMATED/确认空/旧 revision | `AvailabilityFormulaTest.unknownEstimatedAndStaleRevisionsNeverOverrideUsableObservation`；`duplicateSlotUsesLastEntryAndEmitsConsistencyWarning`（最后一条生效+015 WARN） |
| 9 SupplyClaim 全生命周期/清扫/归属 | `SupplyClaimTest` 3 项：PENDING 非现货/不扣；deliver hold 单计且不出现在 reservation 查询；consume→CONSUMED；release/lose 全量；非直接父子/跨 scope/父终态/子失败或取消 014；查找异常 014；清扫 RELEASED、已 CONSUMED 不复活、hold 清除；`LedgerRecoveryTest` 回放保留 claim/hold |
| 10 重启用 rebuild/坏日志/追加失败 | `LedgerRecoveryTest` 5 项：日志回放恢复 LOADED/LOST/CONFIRMED/claim/inflight；rebuild 仅降 LOADED→RESERVED、保留其余、不写降级日志、幂等；坏 JSON/未知 op/缺字段/重复缺失败→015 不改日志；append 失败→015 内存不变、过期重试成功；负可用→015 inconsistent→rebuild 成功清除；仍负/溢出保持 inconsistent、再次观察+rebuild 恢复 |

## 偏离、缺口与注意事项（回执披露）

1. **`CONTRACT-GAP(P017, C02)` 调用方归属**：`consumeClaim/markLoaded/confirm/release/markLost` 冻结签名无调用方 `TaskId`，账本只能强制自身状态/数量/claim 父子/scope/归属字段，不能判断调用者是否确为该 task；调用方归属由 P021/P025 在调用边界校验。未改 C02/P004 签名。
2. **`SUPPLY` 到账判定**：按 P017 口径 `state==LOADED` 的 `SUPPLY.remaining` 才计入在手余额；`RESERVED`/`UNCONFIRMED` 不计；未把交付/未确认点击当成功；整桶后续量按 1000 mB 检查。
3. **日志保留**：与 P015/P020 共用意图流；本包仅识别 `record=ledger` 并忽略其它有效 JSON，不截断/不归档；截断与未结保留归 C09 §7/装配层。日志 schema 为内部实现，额外 `wholeUnitOnly` 仅用于回放后继续执行整单元约束。
4. **重建诊断**：`rebuild` 本身不写降级日志，但若入口触发过期/清扫会按“每次状态变更先追加”写对应 EXPIRE/CLAIM_RELEASE 行；`loaded-downgraded`/`inconsistent` 仅诊断。`rebuilt` 语言键为保留片段，未额外发噪声诊断。
5. **未新增 API/kind/错误码**；复用 C02 码。无实机、无 UI/世界/容器读取/点击；真实读取、收据核对、任务关系端口由 P018/P029–P049/P020/P022/P038/P147 等实现/实机验收。测试使用 TEMP 内存日志/固定时钟/fake lookup/resolver，不依赖磁盘根目录、墙钟、真实容器。

## 回执

```text
P017 完成回执
- 结论：DONE_WITH_CAVEAT（实现/20测试/全量门禁通过，待总控复核合入；caveat=调用方归属缺口、SUPPLY判定/日志保留按上节披露）
- 写集：11 个 core.ledger 生产文件 + 2 个语言片段 + 5 测试类 + 6 testkit + 进度文档；无越界修改
- 测试：rtsPureTest --tests com.gtnhrts.rts.test.core.ledger.* = 20/20 PASSED（Availability6/Fluid3/Recovery5/Lifecycle3/Supply3）；compileRtsCoreJava r2Check BUILD SUCCESSFUL 1m30s；全量纯测试 219/219 + r2Test 1/1，失败/错误/跳过 0
- 实机：未做（纯核心账本，无 MC/世界运行面）
- 偏离：无公共 API/状态/错误码偏离；CONTRACT-GAP 调用方归属见上；内部日志额外 wholeUnitOnly 布尔字段；无其它未解决
- 给后继接口：P018 实现 LedgerTaskLookup 并接入任务/父子/terminal 状态；P021 构造 ReservationLedgerImpl 注册 RtsServices、按 tick 调 expire/rebuild；P020 用 noteInFlight/clearInFlight，P022 先 observe 再 rebuild，P042/P049 按收据调用 markLoaded/confirm/release/markLost，P038 提供双视图/整单元约束；P025/P021 负责调用方归属
```

## 未完成 / 下一步

- 等总控复核并合入 `rewrite-v2`；本分支不自行合并/推送主链。
- 合入后 P020/P021/P022/P038/P042/P049 等消费本实现；真实容器/AE2/LP/GT 罐与收据核对按各适配器实机验证，不能以本包无头测试冒充。
