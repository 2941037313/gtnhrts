# P068 · 共享输入/输出/能源调度与占用

| 字段 | 值 |
|---|---|
| 包 ID | P068 |
| 名称 | 共享输入/输出/能源调度与占用 |
| 模块 | `automation`（纯逻辑，仅 `rtsAutoCore`；无 MC 适配） |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-H |
| 顺序 | 68（见 `03`） |
| 前置包 | P021、P055、P058 |
| 后继影响 | P067（共享输出归属消费）、P073、P078 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/shared/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/shared/**` |
| 完成后仓库状态 | `PortScheduler` 纯实现可按显式共享组申请/释放端口、合并共享输入、串行不可分批次、锁定共享输出归属、只查容量放行能源；不凭相邻推断共享；冲突显式阻塞 |

## 1. 目的与四层边界
**做什么**：实现 C05 `PortScheduler` 与共享组/容量/合并/串行/占用/释放决策：共享组解析、共享输入合并投料、共享输出归属与交接、共享流体仓单液占仓、共享能源只查容量、端口占用/退避/释放与恢复核对；为 P073/P078 提供可派发判定。
**不做什么**：不读世界/存档/GUI/机器实体（只消费显式 `SharedGroup`/`PortTopology`/`PortRef` 与入参快照）；不做配方/规划/选站（P058/P078）；不执行点击/取放/收料（P042/P043/P066/P067）；不持久化计划或站点；不推断未声明的共享组；不写团队/服务端。
**以什么形式**：`autocore.production.shared.*` 纯 JDK 确定性状态机；实现 `PortScheduler` 并提供组解析、容量模型、共享输入合并、共享输出协调、共享能源闸门与 claim 账本；输入输出取 C05/C04/C02 冻结值；零 MC/Forge/Gson/旧代码/静态可变状态。
**做到什么程度**：C05 §7 E01–E05、E10、X02 与 §6 边界 11–13 逐条正反例通过；共享输入一次物理投入只记一次；共享输出未全员收齐并逐口确认空不交接；共享能源不串行；仅共墙可并行；未覆盖冲突 fail closed 并报错误码。

## 2. 上下文与接缝
- 契约：C05 §2（`PortClaim`、`ClaimKind{LOAD,RUN,COLLECT,TOPUP}`、`ClaimState{RESERVED,HELD,RELEASING,RELEASED}`、`PortScheduler`、`SharedGroup`、`SharedKind{INPUT_ITEM,INPUT_FLUID,OUTPUT_ITEM,OUTPUT_FLUID,SHARED_TANK,ENERGY}`、`OutputOwner`）、§3、§4.4、§6（E01–E05/E10、X02、边界 11–13）、§10（`maxConcurrentMachines=32`、`retryBackoffTicks=60`、`machineWaitTimeoutTicks=2400`）；C04 `SharedPortGroup`/`PortRef`/`PortTopology`/`EdgeKind.SHARED_PORT`/`StageFlag.SHARED_PORT`；C02（`ReservationLedger.available`、`StorageSnapshot`）。
- 上游：P055 提供 `PortTopology`/`SharedPortGroup`/`PortRef` 快照（成员/端口只来自扫描或手绑）；规划在 `PlanStage.requiredPorts`/`PlanEdge(SHARED_PORT)` 标出共享约束；P073 申请/释放；P067 消费 `OutputOwner` 收料。
- 下游：P073 依据本包等待/退避/超时决定 `WAITING`/`NEEDS_ATTENTION`；P078 用 `tryAcquire` 与占用集合做动态分派；`DispatchDecision`/`MachineRunPort` 由 P078 实现，本包只给占用与容量依据。
- 不读旧端口/共享代码；不改 C04/C05/P055/P058/P067/P078、`api.*`、build/CI。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/shared/
  package-info.java SharedGroupRegistry.java SharedCapacity.java SharedInputMerger.java
  SharedOutputCoordinator.java SharedEnergyGate.java ClaimLedger.java PortClaimScheduler.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/shared/
  SharedPortSchedulerTest.java SharedInputMergeTest.java SharedOutputOwnershipTest.java SharedEnergyCapacityTest.java
```
**禁止**：不改 `api.*`；不改 P055/P058/P067/P073/P078；不定义/复制 C05 类型；不写 MC/Gson/持久化/网络/团队/服务端；不改 build/CI/旧代码；不新增“按相邻/共墙推断共享”的逻辑。

## 4. 契约与类型
- 直接实现 C05 `PortScheduler`：`Optional<PortClaim> tryAcquire(String orderId, int stageIndex, String groupId, Set<String> ports, ClaimKind kind)`、`void beginRelease(String claimId)`、`void confirmReleased(String claimId)`；`PortClaim` 字段与枚举原样使用。
- 组与端口：`SharedGroup(groupId, kind, memberStations, ports, capacity, fluidKeyOrNull, recipeRef)` 仅由显式拓扑/手绑给出；`PortRef.occupiedBy`、`PortTopology.revision`、`OutputOwner(orderId, stageIndex, claimId)` 为只读输入；本包不创建/修改拓扑。
- 对外查询：`occupiedPorts()`、`heldBy(groupId)`、`canDispatch(...)`、`waitReason(...)` 只读返回给 P073/P078；不落库、不读世界、不改 `Plan`。
- 缺 C05 执行侧 API 类型时 `BLOCKED`，不自行建同名类型；不修改 C05 签名。

## 5. 实现规格
- **组解析**：按 `groupId` 查显式 `SharedGroup`；组不存在、端口不属于该组、成员不符、`capacity<=0` → 拒绝并报 `007`；拓扑 revision 变化使旧占用核对失效，需重读确认。
- **申请/占用**：`tryAcquire` 仅当组内目标端口无他人持有且不违容量；成功建立 `RESERVED`→`HELD` 并登记占用，失败返回 empty 与原因（忙/容量/未知），不部分占用；同一 `(groupId, ports)` 不重入；同 `(orderId, stageIndex, groupId)` 重试幂等返回原 claim；`busyStations`/`availableStock` 只读入参，不查世界；并发上限 `maxConcurrentMachines=32`。
- **共享输入**：`INPUT_ITEM`/`INPUT_FLUID` 合并投料，一次物理投入只记一次、按订单/阶段归账，不重复扣 `available`；`needsSingleFeed`（批次量子/槽容/流体容量不可整除或不足）先减并发，仍不可分转串行，不拆批。
- **共享流体仓**：`SHARED_TANK`/`INPUT_FLUID` 一次只一种液体；`fluidKeyOrNull` 不符时异种占仓排队或排空后换液；混液/未排空禁止换液。
- **共享输出**：`OUTPUT_ITEM`/`OUTPUT_FLUID` 用 `OutputOwner` 一物一主，只收本单基线+总批次增量；等全体成员收齐并逐口确认空才 `beginRelease`；同一总线只查一次（记录已查 revision）；前阶段未确认清空前不得给后阶段 claim（X02）；归属不明 `012`、未确认空 `013`。
- **共享能源**：`ENERGY` 不串行、只查容量；容量足可并行；不足等待；`ENERGY`/`MAINT` 不参与物料合并、不占物料端口；仅共墙（E01）不算共享端口，可并行。
- **释放**：`beginRelease` 置 `RELEASING`（停新 claim、保留本单已占）；`confirmReleased` 仅在输出口/端口读回确认空且成员收齐后置 `RELEASED` 并释放容量与所有权；取消/暂停保留在途 claim，先收料/清尾再释放；非法迁移报 `030` 并保持原状态。
- **等待/超时/恢复**：端口忙/组冲突退避 `retryBackoffTicks=60`；无站点等待 `machineWaitTimeoutTicks=2400` 超时报 `024`；重试不重复持有；纯内存状态可由已确认收据与现场重建，未确认占用保留阻塞、不重放，旧 `acquiredTick` 不用于超时判定。

## 6. 算法预置
- **共享组**：仅显式成员/端口/容量；`INPUT_*` 可合并、`OUTPUT_*` 归属唯一、`SHARED_TANK` 单液、`ENERGY` 只查容量；仅共墙/相邻一律不推断（E01）。
- **容量**：`capacity` 按组生效；`needsSingleFeed` 由批次量子、槽容、流体容量推导；不足先减并发（不超过 `maxConcurrentMachines`），仍不可分则串行。
- **合并/串行**：共享输入合并投料一次记账；共享输出全员收齐并逐口确认空后交接；同一总线只查一次；不可整分批次串行。
- **占用**：`RESERVED/HELD → RELEASING → RELEASED` 单向；`tryAcquire` 不返回部分占用；同键幂等；`claimId` 稳定且唯一；同输入顺序确定（按 `groupId`/端口/`orderId` 排序），不用墙钟/随机/HashMap 序。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 两台机器争同一共享输入口 | 先到者 `HELD`；后者不派发、退避等待；不并发占同一物理端口 | 005/006 |
| 2 | 组内两台各需同批输入 | 合并投料一次物理投入只记一次；不重复扣 `available`、不分给两台 | 006 |
| 3 | 批次不可整除/容量不足 | 先减并发（`needsSingleFeed`）；仍不可分串行；不拆批、不按分数分 | 006 |
| 4 | 共享流体仓异种液体 | 一次一种；异种占仓排队或排空后换液；混装拒绝 | 006 |
| 5 | 共享输出多成员先后收料 | `OutputOwner` 一物一主；只收本单增量；归属不明拒绝 | 012 |
| 6 | 前阶段未收齐/未确认清空 | 后阶段不得 claim；等全员收齐并逐口确认空后交接 | 013 |
| 7 | 同一输出总线多次查空 | 记录已查 revision，只查一次；不重复交接/重复计数 | 012 |
| 8 | 共享能源容量不足 | 不串行、只查容量；不足等待；不占物料端口、不做物料合并 | 006 |
| 9 | 仅共墙/相邻但无显式共享组 | 不算共享端口；可并行；不推断共享 | 007（仅未知拓扑） |
| 10 | 释放时输出口未确认空/成员未收齐 | 不得置 `RELEASED`；保留 claim；不提前交接 | 013 |
| 11 | 非法状态迁移/重复释放 | 拒绝并保持原状态；不释放容量与所有权 | 030 |
| 12 | 取消/暂停/恢复→旧 claim | 停新 claim、保留在途；核对后释放；未确认保留阻塞、不重放 | 024/008 |

## 8. 施工步骤与验证命令
1. 核对 C05 执行侧 API 类型与 `PortTopology`/`SharedPortGroup` 可用；缺则 `BLOCKED`。
2. 写 `autocore.production.shared.*`：组解析、容量、合并、输出归属、能源闸门、claim 账本与 `PortScheduler` 实现；零 MC/Gson/持久化。
3. 写 4 个纯测试（C05 §8 冻结名 `SharedPortSchedulerTest` 必须存在）；覆盖 E01–E05、E10、X02 与边界表 12 行正反例。
4. 运行验证：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.shared.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P068-shared-port-scheduler`；PR `[P068] 共享输入/输出/能源调度与占用`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): shared groups, claims, merge/serial and output ownership`、`test(r2-production): cover shared port scheduler boundaries`。
- 红线：不凭相邻/共墙推断共享；不并发占同一物理端口；不重复记同一份输入；不提前交接共享输出；不串行化共享能源；不读世界/不改计划；不写 MC/持久化/团队/服务端；不改 API/build/CI/旧代码；不留未决项。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；E01–E05/E10/X02 证据；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
