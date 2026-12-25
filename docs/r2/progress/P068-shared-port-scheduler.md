# P068 · 共享输入/输出/能源调度与占用 — 交接（DONE_WITH_CAVEAT 待复核）

- 状态：**DONE_WITH_CAVEAT（待豆沙预复核/山楂终审）**；纯逻辑自动化，未实机/未打包。
- 分支/worktree：`pkg/P068-shared-port-scheduler-impl` @ `.agents/worktrees/P068-shared-port-scheduler-impl`；最终对齐本地 `rewrite-v2@9e4a5f17`（含 P114/P113/P042/P041/P107/P142 等；初始 worktree 建于 `438db594`，交付前已 rebase latest，无冲突；`origin/rewrite-v2` 在本机读取时4620721c，本地主线已快进并合入P114，最终以本地最新主线为验）。旧 `pkg/P068-shared-port-scheduler` worktree@08d777c6 为桃酥历史 blocked docs-only，已保留不动；本实现使用新 `-impl` 分支/worktree。
- C05 §2 类型前置已由总控合入 `rewrite-v2@8ca8d980`；本包消费其 `PortScheduler/PortClaim/SharedGroup/SharedKind/ClaimKind/ClaimState/OutputOwner`，不重定义 C05/C04 类型，不改 API/build/CI/旧码/他包。
- 状态：8 生产 + 4 纯测试（§3 exact），无语言/资源/持久化/网络/团队/服务端。

## 1. 写集

生产 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/shared/`：

- `package-info.java`
- `SharedGroupRegistry.java` — 显式 `SharedGroup` 不可变注册表（groupId 唯一、kind/ports/members/capacity/fluid key 校验；不可按相邻/共墙推断；显式 `PortTopology` 可选校验 revision/ports/stations）；`SharedGroupRegistry.Rejection` 带 `RTS-EXEC-xxx`。
- `SharedCapacity.java` — `MAX_CONCURRENT_MACHINES=32`、`RETRY_BACKOFF_TICKS=60`、`MACHINE_WAIT_TIMEOUT_TICKS=2400`；`admit(totalBatches, requestedMachines, capacity)` 先降并发到最大可整除整批的机器数（≤32/容量），无多机整除则 serial，不拆批；`retryAtTick`/`machineWaitTimedOut`（后者用显式 wait-start，不用 `acquiredTick`）。
- `SharedInputMerger.java` — `Contribution(orderId,stageIndex,amount)`/`Feed`/`Result`；`merge` 合并 INPUT_ITEM/INPUT_FLUID 一次物理投料、一次 `availableBefore` 扣减、按订单/阶段归账；相同逻辑合并（含输入顺序无关）重放返回原 feed、`newlyDeducted=0/newlyCommitted=false`；异种流体 key/重复贡献/不足/非 input group 拒绝 006；不读实际库存。
- `SharedOutputCoordinator.java` — `OutputOwner` 单主登记（group/port/claim 唯一）；`recordMemberCollected`、`confirmPortEmpty(claimId,port,topologyRevision)`、`canRelease/release`、`claimable`（只计 baseline 增量并封顶 totalBatches×perBatchAmount，不碰库存）；同 claim/port/revision 查空缓存只计一次，不同 revision 必须同一 revision 全部端口确认；未全员收齐/未逐口确认空不得 release。
- `SharedEnergyGate.java` — ENERGY 仅容量闸门，不串行、不物料合并、不占物料端口；`Decision`/`evaluate/allows`。
- `ClaimLedger.java` — 确定性 `claimIdFor`（order/stage/group/kind/ports 的 SHA-256 长度前缀文本）；`reserve`(RESERVED)→`hold`(HELD)→`beginRelease`(RELEASING)→`confirmReleased`(RELEASED) 单向；非法迁移/未知/重复释放 030 保原状态；active/RELEASING 保留端口/容量；`occupiedPorts/heldBy/findByLogicalKey/all` 确定性排序；无墙钟/持久化。
- `PortClaimScheduler.java` — 实现 C05 `PortScheduler` (`tryAcquire/beginRelease/confirmReleased`)；`SharedGroupRegistry/ClaimLedger/SharedInputMerger/SharedOutputCoordinator/SharedEnergyGate` 组合；`occupiedPorts()`（不含 ENERGY 端口）、`heldBy(groupId)`、`canDispatch(...,ports,kind)`、`waitReason(...)`（空=可派发/幂等；否则 `RTS-EXEC-code:reason`）；显式 tick/revision、`observeTopologyRevision`/`reconcile` 恢复核对；失败 `tryAcquire` 不部分占用；同 `(orderId,stageIndex,groupId)` 且 ports/kind 一致重试幂等；非法已释放/键不符 030；输出冲突优先 012；未确认占用 008；未知/端口不属于组/拓扑过期 007；忙/容量/能源/流体冲突 006。

纯测试 `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/shared/`：

- `SharedPortSchedulerTest.java`（4 @Test）：E01 先到者 HELD/后者等待不并发同物理端口；显式组外端口/未知组 007 不推断；幂等、不同键 030；容量含 RELEASING；释放单向/重复释放 030；revision 变化 stale 007 → reconcile 确认/未确认保留阻塞 008 不重放；旧 acquiredTick 不超时；registry 非法/重复组 007。
- `SharedInputMergeTest.java`（4 @Test）：E02 合并一次物理投料/一次扣账、按订单阶段归账、重放不重复扣/不重复计；重复贡献/不足/错 kind/流体 key/非法参数 006/IAE；INPUT_FLUID 成功；SharedCapacity 正例/降并发/不可整除 serial/32 上限/不拆批；retry/backoff/timeout 显式 wait-start。
- `SharedOutputOwnershipTest.java`（4 @Test）：E03–E04、X02：首 owner 锁端口、第二单/后阶段 012、同单重试幂等；必须全员收齐（成员重复不重复计）且每口空在同 revision；查空缓存不重复计数；before-ready beginRelease 013 保 HELD；RELEASING 保留 owner/占用，确认后 RELEASED 释放并可交接下一 owner；旧确认不授权新 owner；只计 baseline 增量/整批上限、旧货不计；直接非法调用 012/013/030。
- `SharedEnergyCapacityTest.java`（4 @Test）：energy gate 容量足并行/不足 006/非 ENERGY 007；scheduler 同能源端口可并行至容量、RELEASING 仍占容量、confirmed 后放行、不进入物料 occupiedPorts；ENERGY 不参与输入合并/空端口也可容量准入；SHARED_TANK 单液占用，异种 006 fluid-conflict，RELEASING 未确认禁止换液，confirmed 后可换；只读无世界。

## 2. 验证

- 独立 ASCII 镜像 `%TEMP%\r2-p068-shared`（完整 `src` 同步，离线共享 Gradle cache）；`compileRtsAutoCoreJava --offline --no-daemon` 初次 **BUILD SUCCESSFUL in 1m16s**；定向 `rtsPureTest --offline --tests "com.gtnhrts.rts.test.autocore.production.shared.*"` **BUILD SUCCESSFUL in 45s，4 类 / 16 tests / 0 fail / 0 err / 0 skip**：SharedPortSchedulerTest4、SharedInputMergeTest4、SharedOutputOwnershipTest4、SharedEnergyCapacityTest4。
- 终验草稿/交付前已 rebase 到最新本地 `rewrite-v2@9e4a5f17`（含 P114；`origin/rewrite-v2`本机读462仅文档/远端稍旧）；同步镜像完整源后 `r2Check --offline --no-daemon --console=plain` → **BUILD SUCCESSFUL in 2m53s，1951 PASSED / 0 FAILED**：`rtsPureTest` **260 类/1127**（基线 1111 + 本包 1 类4×4=16）+ `r2Test` **186 类/824**（基线不变）；P016 ArchUnit/语言/源规则全绿。
- 写集静态：新增仅 `autocore.production.shared` 8 文件（package-info+7实现）与 `rtsPureTest/.../autocore/production/shared` 4 测试类；生产无 MC/Forge/Gson/旧代码/System.out/线程/IO/文件/网络/随机/墙钟；`git diff --name-only`相对交付基线应仅这12新增+本交接；未实机/未打包。

## 3. 偏离/契约歧义/未覆盖（必须披露）

1. **旧 blocked branch 名称占用**：`pkg/P068-shared-port-scheduler` 旧 worktree 为历史 blocked docs-only（08d777c6，非本实现）；本实现用新 `pkg/P068-shared-port-scheduler-impl` 分支，未覆盖/未合并旧分支；总控合入时请按本分支对象处理。
2. **P068 §1 提到 C05 §7 E10，但 C05 E10 属 AE2/LP 请求/订单向量**，不在 P068 §3 的 shared 写集/接口；本包不实现 AE2/LP/P072（不越界），已独立覆盖 shared tank/energy；如需 literal E10 绑定请总控澄清/归属后继 P071/P072。
3. **方法名/附加 API**：C05 固定的 `PortScheduler` 三方法与 record/enum 原样实现；P068 §4 只给 `occupiedPorts()/heldBy(groupId)/canDispatch(...)/waitReason(...)` 名称未给完整签名，本包采用显式 `(orderId,stageIndex,groupId,ports,kind)` 签名，返回 `Set<String>`/`List<PortClaim>`/`boolean`/`String`（空串表示可派发）。`SharedInputMerger/SharedOutputCoordinator/SharedCapacity/ClaimLedger` 的辅助 record/方法为本包自定纯 API（未新增顶层契约类型文件），供 P067/P073/P078 消费；若总控要求不同签名可裁定调整。
4. **语义口径**：`SharedGroup.capacity` 作为该组最大并发 active claim（含 RELEASING）；`SharedCapacity.admit` 以 capacity/requested/32 上限选最大整批 divisor，否则 serial；`needsSingleFeed` 并非所有容量不足都必然 serial，能整除则降并发；调用方 P073/P078 负责把 admission 与实际机器数结合。ENERGY 只走 capacity gate，不经过 SharedCapacity serial/merge。`SharedInputMerger` 是显式入账，不读实际库存/预留账本；`availableBefore` 由调用方给。`SharedOutputCoordinator` 是显式成员收据/空口观测，不读世界；每输出组同时仅一个 OutputOwner（按 claimId 排序/确定性），同组多阶段按 X02 交接；不做实际取物/计数。
5. **恢复口径**：`observeTopologyRevision` 变化使新 claim stale(007)；`reconcile(observedRevision, confirmedStillHeldIds)` 由调用方给现场核对集合，未确认 active claim 保留 HELD/占用并标 unconfirmed(008)，不重放/不自动释放；`acquiredTick` 不用于超时，`SharedCapacity.machineWaitTimedOut` 用显式 wait-start。未实现后台定时器/自动退避线程；`retryAtTick` 仅纯算术，退避等待由上层 P073/P078 驱动。
6. **未实机/未持久化/未接真实快照**：纯内存、纯 JDK，不读世界/存档/网络/文件/GUI；不改 `PortTopology`/不创建拓扑；`SharedGroupRegistry(groups,PortTopology)` 只读校验 revision/ports/stations，不读取实际端口流体/占用/GGUI；真实 P055/P058/P021/世界接线未实机、未做真实机器/兑换/预留/执行；本包未调用 P055/P058/P021 实现（只消费其公开类型/显式值）；未实机/未打包；真实执行由 P042/P043/P066/P067/P073/P078 接续。
7. **测试数量/来源**：4 纯测试类全部 `rtsPureTest` 同包；E01–E05/E10-ish/X02 与边界表 12 条正反例映射见上；C05 §7 的 E01–E05/E10/X02 文字中 E10 的 AE2/LP 部分不属本包，不冒称已测真实 LP/AE2。无独立审核者；仅总控复核/豆沙预复核流程。
