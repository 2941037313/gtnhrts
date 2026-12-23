# P073 · 生产任务驱动

| 字段 | 值 |
|---|---|
| 包 ID | P073 |
| 名称 | 生产任务驱动 |
| 模块 | `automation`（纯逻辑 `rtsAutoCore`，MC 适配 `rtsAutomation`） |
| 重要度 | P0 |
| 波次 / 并行组 | W3-J |
| 顺序 | 73（见 `03`） |
| 前置包 | P018、P021、P064、P065、P066、P067、P068、P070、P071、P072 |
| 后继影响 | P074、P075、P078、P144 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/driver/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/production/driver/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/driver/**`；`src/test/java/com/gtnhrts/rts/automation/production/driver/**`；`automation.production.driver.lang` |
| 完成后仓库状态 | `ProductionDriver` 可驱动订单经阶段/批次/机器/收料完成或失败；暂停、恢复、重规划、取消报告可验；只经冻结端口写世界与收据；未确认不重放、不收齐不释放、不自动跳单 |

## 1. 目的与四层边界
**做什么**：实现 C05 `ProductionDriver` 与执行编排：把 P065 队列条目变成 `ProductionOrder`，向 P064 `PlanService` 取可执行 `Plan`，按阶段/批次驱动 P066 机器动作、P067 收料与释放、P068 共享端口、P070 产线/外置 IO、P071 AE2、P072 LP；处理暂停、恢复、重规划、取消/急停与 `CancelReport`。
**不做什么**：不做队列存储/编辑/锁定（P065）、不做配方/规划求解或改 `Plan`（C04/P064）、不实现装料/配置/启动/收料动作（P066/P067）、不实现共享调度（P068）、不做产线绑定/外置 IO 适配（P069/P070）、不实现 AE2/LP 协议（P071/P072）、不写诊断展示（P074）、不写旧 `ProductionPlanner`/任务管理器、不写团队/服务端。
**以什么形式**：`autocore.production.driver.*` 纯 JDK 做订单/阶段/批次编排、暂停恢复决策、恢复计划、重规划触发与取消报告；`automation.production.driver.*` 实现 `ProductionDriver`，用 `RtsContext` 装配 P064–P072 端口、维护订单持久化与收据接入；只持久化意图/基线/进度/已确认项，不持久化 `Plan`、站点或实时快照。
**做到什么程度**：C05 §3 订单/阶段/机器迁移、§4 全部执行规则、§6 边界 1–7、11–13、19 与 E01–E10、D01–D05、X01/X02/X04 的驱动部分逐条可断言；无头/R2 不冒充实机；动态选站后继 P078 只经同一 `MachineRunPort` 接缝，P073 不反向依赖。

## 2. 上下文与接缝
- 契约：C05 §2（`ProductionQueue`/`QueueEntry`、`ProductionOrder`/`OrderState`、`StageRun`/`StageState`、`MachineRun`/`MachinePhase`、`PlanDeviation`、`OutputOwner`、`Receipt`/`ReceiptKind`/`ReceiptStatus`、`OutputPolicy`、`CancelReport`、`ProductionDriver`、`MachineRunPort`/`PortScheduler`、`Ae2Port`/`LpPort`、`QueueService`）、§3 全部状态机、§4.1–§4.10、§5、§6、§7、§8；C04（`Plan`/`PlanStage`/`PlanEdge`/`PlanPolicy`/`PlanBudget`/`PlanService`/`PlanStatus`、`StageFlag`、`ShortageProof`、`PlanDiagnostic`）；C02（`ReservationLedger`、`SupplyClaim`、`StorageSnapshot`、`Reservation`、`TransferReceipt`）；C03（`InteractionPort`、`PlayerControl`、`NavigationService`、`Observation`）；C01（`TaskId`/`CancelToken`/任务与调度）；P005。
- 上下游：P018 任务模型、P021 调度与取消；P064 `PlanService` 的 `READY` 计划与代次；P065 队列快照/锁定/自动衔接；P066 机器动作与 `MachineRunPort.dispatch`；P067 `collect` 与释放闸门；P068 端口 claim/释放；P070 产线/外置 IO/被动线；P071 `Ae2Port`；P072 `LpPort`；P017 账本；P029 世界快照。P074 消费订单/阶段/收据/偏差/取消报告（本包不依赖 P074）；P075 经本包驱动工具工坊；P078 在 `MachineRunPort.dispatch` 接缝增强动态选站；P144 旧队列导入后经本包执行。
- 不读旧 `ProductionPlanner`/收料/任务源码；不改 C02–C05、P065–P072、`api.*`、build/CI；缺 `ProductionDriver`/`MachineRunPort`/`PlanService`/账本等签名写 `BLOCKED`；跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/driver/
  package-info.java DriverState.java DriverTickPlan.java StageSequencer.java BatchAllocator.java MachineRunCoordinator.java
  CollectionCoordinator.java PauseResumePolicy.java RecoveryPlanner.java ReplanTrigger.java DriverCancelPolicy.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/driver/
  package-info.java ProductionDriverImpl.java DriverWiring.java DriverPersistence.java DriverMachinePort.java DriverEvidenceSink.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/driver/
  ProductionDriverStateTest.java StageBatchSequencerTest.java ReplanTriggerTest.java PauseRecoveryTest.java
src/test/java/com/gtnhrts/rts/automation/production/driver/
  MachineDriverContractTest.java ProductionDriverRecoveryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.production.driver.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.production.driver.lang
```
**禁止**：不改 `api.*`、C04、`queue.*`（P065）、`actions.*`（P066）、`collect.*`（P067）、`shared.*`（P068）、`line.*`（P069/P070）、`ae2.*`（P071）、`lp.*`（P072）、`diag.*`（P074）、旧代码、build/CI；不自建账本/库存缓存/计划缓存；不写团队/服务端。

## 4. 契约与类型
- 实现 C05 `ProductionDriver`：`void tick(String orderId)`、`void pause(String orderId)`、`void resume(String orderId)`、`void emergencyStop(String orderId)`、`CancelReport cancel(String orderId)`；不增改 C05 类型、状态、错误码。
- 只消费 `PlanStatus.READY` 且 `generation/worldRevision/policyHash/planHash` 匹配的 C04 `Plan`；`PlanStage.batches/consumed/guaranteedOutputs/chancedOutputs/requiredPorts/flags` 是执行约束；`preferredStation` 只是建议；需要重算时调 `PlanService.preview/submit`，不编辑 `Plan`。
- 端口装配：`QueueService`（P065）、`PlanService`（P064）、`MachineRunPort`/`PortScheduler`/`Ae2Port`/`LpPort`（P066–P072）、`ReservationLedger`（P017）、`InteractionPort`/`PlayerControl`（C03）；只经接口调用，不 import 对端实现包。
- 持久化仅存订单意图（orderId/entryId/targetKey/targetCount）、基线、进度、已确认收据引用、planGeneration；不存 `Plan`、阶段、站点、快照或未确认动作；恢复按最新快照与 `PlanService` 重建。收据是唯一事实：`CONFIRMED/PARTIAL` 才推进，`UNCONFIRMED/STALE` 只作阻塞证据并进 `NEEDS_ATTENTION`；未知不是 0，未确认不是成功。
- 缺接口/类型或与 C04 冲突：不复制类型，写 `BLOCKED`；跨契约冲突回执 `NEED_CONTRACT_CHANGE`。

## 5. 实现规格
- **单入口 tick 与计划门禁**：`tick(orderId)` 在主线程运行；每 tick 顺序：读最新快照/队列/订单/计划代次 → 校验代次与状态 → 推进在途阶段（收料/等待/释放） → 派发下一阶段/批次/机器 → 写收据与持久化 → 判定完成/失败。仅 `READY` 且代次匹配的 `Plan` 可执行；计算中显示“仍在计算”，不派发、不报缺料；`BUDGET_EXHAUSTED` 不输出缺料、不执行；`STALE`/代次变化丢弃旧阶段并重算，禁止复用旧 `PlanId`/旧数量。副作用只经端口；状态只走 C05 迁移，非法迁移报 `RTS-EXEC-030`。
- **队列衔接**：只在订单 `COMPLETED` 后经 P065 启动下一行；`PLANNING` 失败 → `WAITING_MANUAL`、`paused=true`、`running=false`、订单 `WAITING`，不自动跳下一单；玩家修复/确认重算后才回 `PLANNING`；不绕过 P065 的锁定与合并规则。
- **机器与端口**：装料/配置/启动/等待/收料逐动作收据驱动；每次读/投/收前重读来源，`available = observed − reserved − inFlight`；未确认/未知不参与；`CLAIMED` 后、机器已接触输入后不换机；无站等待至 `machineWaitTimeoutTicks`（2400），占用/端口忙退避 `retryBackoffTicks`（60），超时报 `024`；并行阶段不共享物理端口，共享按 P068；共享能源不串行、只查容量；仅共墙不算共享。
- **收料与释放**：消费 P067 `CollectionResult`；主产物与必得 extras 收齐、概率 extras 按策略、余料/催化剂清完、输出口/总线逐口确认空、无 `outputBlockedByInventory`、共享组全员收齐、机器停稳后才进 `RELEASING`；否则保持收料/排空并留 `blockerCode`；释放后不再收本单增量。
- **取消/急停**：只停新指令，不撤回已发生动作；保留在途机器/窗口/已发 AE2 请求与 LP 订单；LP 不撤单、AE2 只核对；未确认动作进 `NEEDS_ATTENTION`；`CancelReport` 如实填 `releasedClaims`、`inFlightUnconfirmed`、`machineLeftovers`、`outstandingOrders`、`recoveryRequired`；不重放旧动作/旧 `opId`。
- **持久化与重启**：启动/重登后按持久化意图与基线恢复，不按 `Plan` 或旧站点恢复；先收在途机器、只认已确认收据；`remaining` 用恢复公式重算；玩家确认后 `RECOVERING → RUNNING` 并以最新快照重算。
- **并发/节流**：`maxConcurrentMachines`（32）；并发阶段不得共用物理端口；空闲 60t 诊断、200t 失败；重试与退避按 C05 数值，可配置覆盖但默认与测试向量不变；不得自建第二套预留/库存账。

## 6. 算法预置
- **阶段**：按 `PlanStage.index` 顺序推进；状态仅走 `PENDING → READY → CLAIMED → LOADING → CONFIGURING → STARTING → WAITING → COLLECTING → DRAINING → RELEASING → DONE`，任一可 `FAILED/CANCELLED`。`READY` 前核对阶段输入/工具/燃料/端口/站点证据；`PENDING/READY` 可改派并记 `PlanDeviation`，`CLAIMED` 后不换；阶段完成以收据为准；失败不自动跳后续阶段，转 `NEEDS_ATTENTION` 或整单失败；计划不可满足时回 `PlanService`，不改 `Plan`。
- **批次**：批次量取自 `PlanStage.batches`，并受 C04 `batchQuantum`/槽容量约束；一批是装料/启动/收料的执行单元；共享输入合并投料只记一次，批次不可整除先降并发（`needsSingleFeed`），仍不可分再串行；共享输出按 `OutputOwner` 归属；计划 `consumed` 是上界，实际每次重读；批数变化只经重规划（新代次），不就地改计划；概率主产物按最坏备料、欠产先本地补投 ≤8，再整单重规划 ≤10，保留已收，不把概率当保证。
- **机器**：经 `MachineRunPort.dispatch` 在计划约束内选站（配方条件、能力、槽位、端口、占用/共墙），无可派站点则等待，占用/端口退避 60t，累计 2400t 失败（`024`）；`maxConcurrentMachines=32`；`PortClaim` 只由 P068 获取/释放，一物一主；机器动作（装/配/启/等/收/排/放）逐动作收据；未确认不重放；失败保留现场与证据，按上限重试或转失败，不静默换机。
- **收料**：每个 `MachineRun` 交 P067 `collect`；完成条件 = 主产物达 `expectedOutputs`、必得 extras 全收、概率 extras 按 `COLLECT_OBSERVED`、余料按 `TailingsDisposition` 处理、催化剂/工具收回、输出口与共享组全员收齐并逐口确认空、机器停稳、无背包阻塞；任一不满足不释放、不判订单完成；概率欠产保留已收；输出箱满/口阻塞显式诊断并停手，不无限等；订单 `COMPLETED` 仅当 `confirmedProduced >= targetCount` 且阶段全 `DONE`、收尾完成。
- **暂停**：`pause(orderId)` 使 `RUNNING/WAITING → PAUSED`；停止派发新动作，在途装料/启动/收料安全收尾；释放未实际占用的预留与未占用端口；已投料机器保留并在暂停/恢复时继续收料/清尾，不丢地；不重放未确认动作；暂停不自动跳下一队列行。
- **恢复**：`resume(orderId)` 或重启后：`remaining = originalCount − max(0, currentObserved − baseline)`；基线取订单开始或恢复快照；先在途机器收料，只计已确认收据；未确认/丢失动作进 `NEEDS_ATTENTION`，不重放、不重发 AE2/LP 请求；玩家确认后 `RECOVERING → RUNNING`，用最新快照经 `PlanService` 重算并 `planGeneration++`；旧代次结果丢弃；不把缓存当现场。
- **重规划**：触发 = 订单开始、阶段完成/失败、恢复后、库存/站点/钉选/配方索引变化超阈值、概率欠产、材料缺口；调用 `PlanService.submit(最新快照, previewId)` 产生新 `PlanId`/代次；路线或数量变化记 `006`，过期 `018`，无解才用 `ShortageProof`；本地补投 ≤8、整单重规划 ≤10、材料重规划 ≤12；重规划期间不派发旧代次、不报缺料；保留已确认产出且不重复计账；新计划仅 `READY` 才执行。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 计划站点被占/不可用/端口忙 | 不锁定计划站点；同级改派记 `PlanDeviation`；无站等待 ≤2400t；占用/端口退避 60t；`CLAIMED` 后不换机 | 004/005/006/024 |
| 2 | `PLANNING` 失败/运行中追加改量 | 失败进 `WAITING_MANUAL` 并暂停，不自动跳下一单；活动行锁定，改量忽略或新行，不打断活动任务 | 002/026 |
| 3 | 提交/执行期缺料 | 最新快照重算；先重读/归仓/回库；60t 诊断、200t 失败并保留订单；缺料不判完成，未知不当 0 | 001/002/003 |
| 4 | 概率主产物欠产 | 保留已收；本地补投 ≤8；仍不足整单重规划 ≤10；不以 2/3 判完成 | 009/011 |
| 5 | 必得 extras/余料/催化剂/输出口未清 | 不释放、不完成；补齐或清尾/回源/显式确认后再交接 | 011/013 |
| 6 | 共享输出/旧货/外置 IO/被动线 | 只收本单增量；`OutputOwner` 归属；全员收齐逐口确认空；旧货不计；被动线不预测；输出箱满显式诊断 | 011/012/015/016 |
| 7 | 并行阶段争同一物理端口/仅共墙 | 共享物理端口不并行；仅共墙不算共享可并行；共享能源不串行；共享输入只记一次 | 007 |
| 8 | 暂停/急停 | 安全收尾、停新动作、释放未占用预留；不撤回已发生动作；在途保留；不重放 | 027/028 |
| 9 | 取消 | 停新指令；保留在途机器/AE2/LP；未确认进 `NEEDS_ATTENTION`；`CancelReport` 完整；LP 不撤单、不删 `.order` | 023/025/027 |
| 10 | 崩溃/重登/部分完成 | 只恢复已确认量；剩余量按公式；先收在途；未确认不重放；玩家确认后重算；缓存不当现场 | 008/024/025/028 |
| 11 | 计划代次变化/重规划/预算耗尽 | 旧代次结果丢弃；以最新快照经 `PlanService` 复算；路线/量变记 `006`；`STALE` 不执行；预算耗尽不报缺料 | 001/006/016/018 |

## 8. 施工步骤与验证命令
1. 核对 C05 `ProductionDriver` 与全部端口、C04 `PlanService`、C02 账本、P065–P072 接口；缺则 `BLOCKED`，不复制/改名类型。
2. 写 `autocore.production.driver.*`：订单/阶段/批次编排、暂停恢复、恢复计划、重规划触发、取消报告；零 MC/Gson/旧代码。
3. 写 `automation.production.driver.*`：`ProductionDriverImpl`、端口装配、仅意图/基线/进度/已确认项持久化、证据接入；不绕过端口直接改世界/库存。
4. 写测试：纯测试 `ProductionDriverStateTest`、`StageBatchSequencerTest`、`ReplanTriggerTest`、`PauseRecoveryTest`；R2 `MachineDriverContractTest`、`ProductionDriverRecoveryTest`；覆盖边界 1–7、11–13、19、E01–E10、D01–D05、X01/X02/X04。
5. 运行（非 ASCII 路径按 `04 §3.1` 改用纯 ASCII 工作副本/映射路径后执行）：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.driver.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.driver.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
6. 真实机器/AE2/LP/共享端口/外置 IO 另列实机步骤与结果；无头测试不冒充实机，未实机项如实记“未实机”。

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P073-production-driver`；PR `[P073] 生产任务驱动`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): drive production orders stages batches and machines`、`test(r2-production): cover pause resume replan and cancel report`。
- 红线：不绕过端口直接操作世界/库存/点击；不编辑或复用旧 `Plan`；不自建账本/缓存；不把未确认当成功、未知当 0；不自动跳失败单；概率不当保证；未收齐/未清尾不释放；LP 不撤单、AE2 不重发；不持久化计划/站点；不改 API/build/CI/旧代码；不写团队/服务端。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；边界 1–7、11–13、19 与 E/D/X 驱动部分证据；实机步骤与结果或未实机项；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
