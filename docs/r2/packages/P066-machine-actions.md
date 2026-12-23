# P066 · 装料/启动/等待/收料动作

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P066 / machine-actions |
| 模块 | `rtsAutomation`（仅 MC 适配/动作编排；CSV 写集无 autocore） |
| 重要度 / 波次 / 并行组 | P0 / W3 / W3-G |
| 前置包 | P029（世界快照）、P030（ItemKey/FluidKey 身份）、P041（窗口执行器）、P046（机器配置/交互动作）、P054（机器/站点/端口模型） |
| 后继影响 | P067（收料策略/余料/释放）、P068（共享端口 claim）、P073（生产驱动）、P075（匠魂工具）、P078（动态分派） |
| 写集 | `src/rtsAutomation/java/com/gtnhrts/rts/automation/production/actions/**`；`src/test/java/com/gtnhrts/rts/automation/production/actions/**` |
| 完成后仓库状态 | 装料/配置/启动/等待/收料经端口执行并产收据；重读/幂等/防重复/未知不成功；共享端口只经 claim；R2 无头动作测试通过 |
## 1. 目的与四层边界
**做什么**：实现机器动作原语：装料（物品/流体/燃料/催化剂，共享输入合并投料的本单份额）、配置（电路/模式/朝向/配方选择）、启动、等待（只读轮询/超时）、收料（主产物/必得 extras/实收 extras 的本单增量）；每步以收据驱动、读回确认、幂等防重复，只经 `InteractionPort` 与 `StorageService/StorageProvider`（C02；C07/C10 统称 StoragePort）及 C05 `PortClaim`。
**不做什么**：不做站/端口分派（P078）、共享 claim 获取/释放/合并调度（P068）、收料策略/余料/催化剂收尾/释放（P067）、阶段/批次/订单/重规划（P073）、工具耐久/换件（P075）、求解/预算（P057–P064）；不直接操作 MC 窗口/容器/背包，不写预留账本/世界账本。
| 层 | 本包职责 | 禁止 |
|---|---|---|
| API 契约 | 只读 C05 `api.plan.{StageRun,MachineRun,MachinePhase,Receipt,ReceiptKind,ReceiptStatus,PortClaim,ClaimKind,OutputOwner,CollectionResult}`、C03 `api.interact.*`、C02 `api.resource.*`、C04 `api.recipe.*/api.machine.*`、C01 `CancelToken` | 改/增 `api.*`、C05/C04/C03/C02 字段/枚举/错误码；把动作实现写进 API |
| 纯逻辑 | 无独立 autocore 包（CSV 写集仅 automation）；差额/基线增量/幂等键/等待计数等纯函数放本包内静态私有（不读 MC 静态/时钟/随机） | 另建 `autocore.production.actions` 或改 CSV 写集；在动作里写第二套求解/预算/状态机 |
| MC 适配/编排 | `automation.production.actions.*`：`MachineActionExecutor` 编排五类动作；经 `InteractionPort`（P041 实现）、`StorageService/StorageProvider`（C02）、P046 机器配置动作、P029/P030 快照/身份、只读 `PlayerControl`/`PortClaim`/`Station` | 直接调 Minecraft/Forge 点击/开窗/容器/背包 API；跨 tick 持 `Container/GuiContainer`；绕过 `InteractionPort`/`StorageService`；自行建/释 claim；写世界/库存/预留；改 `StageRun/MachineRun` |
| 测试 | R2 无头 `MachineActionTest`（C05 §8 冻结名）、`MachineActionIdempotencyTest`、`MachineActionSharedPortTest`；假 `InteractionPort`/假仓储/假 claim/假时钟，注入故障与延迟 | 真客户端/真窗口/真机器冒充无头；用 sleep/墙钟/随机；`minecraftTest` 重复覆盖 P030/P041 的真实槽位；改既有断言 |
## 2. 上下文
- 契约：`contracts/C05` §1/§2（阶段与机器状态、`Receipt*`、`PortClaim`、`OutputOwner`）、§3 阶段/机器状态机（`LOADING/CONFIGURING/STARTING/WAITING/COLLECTING`；`MachinePhase.PREPARE/LOAD/CONFIGURE/START/WAIT/COLLECT`）、§4.2 机器动作收据驱动、§4.3 输出与释放、§4.4 共享端口、§5 错误码、§6 边界 1–7/11–13/19、§7 E01–E08/X01–X02；`contracts/C03`（`InteractionPort` 唯一世界交互、不跨 tick 持容器、玩家接管/迟到丢弃）；`contracts/C02`（`StorageService/StorageProvider/TransferReceipt`、`available=observed−reserved−inFlight`、未知不是 0）；`contracts/C04`（`Recipe/Ingredient/OutputSpec/FuelSpec/OutputRole`、`MachineSpec/Station/MachineCapability/PortRef`）。
- 接缝：P029 世界快照/机器状态；P030 物品/流体身份与槽位映射；P041 窗口执行器（开窗/点击/回执/拒绝不重放）；P046 机器配置/交互动作；P054 站点能力/端口；P067 收料策略/余料/释放；P068 claim/共享调度；P073 驱动（收据→阶段推进/重规划/补投）；P078 选站/改派；P075 工具耐久/换件。
- 不读旧机器动作实现/研究长文；语义以 C05 与 `03 §6.6` E01–E08、X01–X02 为准。
## 3. 精确写集
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/actions/
  package-info.java MachineActionKind.java MachineActionRequest.java MachineActionResult.java
  ActionOutcome.java ActionEvidence.java ReceiptFactory.java MachineActionPorts.java
  MachineActionExecutor.java LoadAction.java ConfigureAction.java StartAction.java
  WaitAction.java CollectAction.java
src/test/java/com/gtnhrts/rts/automation/production/actions/
  MachineActionTest.java MachineActionIdempotencyTest.java MachineActionSharedPortTest.java
```
**禁止**：改 C05/C04/C03/C02/C01/`api.*`/P029/P030/P041/P046/P054/P067/P068/P073/P078 包；新增 `minecraftTest` 或真实开窗夹具；写 Gson/网络/服务端/团队/UI 文案；在动作层直调 MC 类；重复实现 `MachineRunPort.dispatch/collect`（分派归 P078、收料策略归 P067）。
## 4. 契约与类型（只读冻结，不另造别名）
```java
// C05 §2 冻结（只读）；P066 提供动作原语，不新增 API、不实现 dispatch/collect 策略
// StageState: LOADING/CONFIGURING/STARTING/WAITING/COLLECTING；MachinePhase: PREPARE/LOAD/CONFIGURE/START/WAIT/COLLECT
// Receipt(receiptId, kind, key, expected, observed, status, sourceRef, observedTick, evidence)
// ReceiptKind: WITHDRAW/DEPOSIT/LOAD/CONFIGURE/START/COLLECT/RETURN/DRAIN/RELEASE
// ReceiptStatus: CONFIRMED/PARTIAL/UNCONFIRMED/FAILED/STALE
// PortClaim(claimId, orderId, stageIndex, groupId, ports, kind, state, acquiredTick)；ClaimKind: LOAD/RUN/COLLECT/TOPUP
```
本包内部类型（`automation.production.actions`，非 API）：`MachineActionKind { LOAD, CONFIGURE, START, WAIT, COLLECT }`；`MachineActionRequest`（`orderId/stageIndex/planGeneration/runId/actionId/run/stage/stationId/planStage/recipe/batches/claims/tick/deadlineTick/baselines/cancel`）；`MachineActionResult`（`kind/actionId/outcome/receipts/code/messageKey/evidence/observedTick`）；`ActionOutcome { CONFIRMED, PARTIAL, UNCONFIRMED, FAILED, BLOCKED, STALE }`；`MachineActionExecutor`（`load/configure/start/wait/collect/execute/reconcile`）；`MachineActionPorts`（`InteractionPort`/`StorageService`/`StorageProvider`/只读世界与 `PlayerControl` 门面）；`ReceiptFactory`（确定性 `receiptId = <orderId>:<stageIndex>:<runId>:<kind>:<keyOrSeq>`）；`ActionEvidence`（稳定 `key=value` token）。
- 错误码只用 C05：`003 SHORTAGE`、`004 STATION_UNAVAILABLE`、`005 STATION_BUSY`、`006 PORT_BUSY`、`007 PORT_TOPOLOGY_UNKNOWN`、`008 RECEIPT_UNCONFIRMED`、`009 RECEIPT_PARTIAL`、`010 RECEIPT_STALE`、`011 OUTPUT_INCOMPLETE`、`012 OUTPUT_OWNERSHIP_AMBIGUOUS`、`024 MACHINE_WAIT_TIMEOUT`、`028 NEXT_ACTION_NEEDS_ATTENTION`、`030 TRANSITION_ILLEGAL`；C03 `RTS-INT-*`/C02 `RTS-RES-*` 只进 evidence，不重定义。
## 5. 实现规格
1. **幂等与防重复**：每个动作以 `actionId` 唯一；先查幂等记录：`CONFIRMED` → 返回原结果（不重复点击/投料/启动/收料）；`UNCONFIRMED` → 返回原状态+`008`，禁止重发；同 `actionId` 参数不同 → 拒绝 `030`；每个物理动作只发一次、只记一张收据；新尝试必须新 `actionId` 且由驱动决定（P066 不自动重试、不自动跳步）。
2. **前置守卫**：`PlayerControl` 必须 `AUTO` 且本任务持租约（非 AUTO 不发动作；未发→`028`；已发未确认→`008` 并交驱动进 `NEEDS_ATTENTION`）；复核 `Station`：`evidence==CONFIRMED`、结构/维护可用（`UNKNOWN` 不得当 `YES`）、`tier/heat/cleanroom/circuit/槽位/容量/powered` 与 `RecipeConditions` 相符，不符 → `004`（不换站，P078 负责）；端口拓扑 revision 变化/未知 → `007/010`。
3. **端口授权**：只操作 `PortClaim.state==HELD` 且 `ClaimKind` 匹配的 `ports`（装料→`LOAD`，启动/运行→`RUN`，收料→`COLLECT`）；claim 缺失/未持有 → `006`；共享组/端口归属/流体类型未知 → `007`；不创建/不释放/不改 claim（P068）；共享只来自显式 `SharedPortGroup/PortTopology`，不凭相邻/共墙推断。
4. **窗口与交互**：只经 `InteractionPort.open/read/click/close/abortPending`（P041）与 P046 机器配置动作；开窗前重读目标并核对 `WindowIdentity` 坐标/类型/槽位；错窗/无窗 → 关窗 + `004`（evidence 保留 C03 码）；每次重开 `openSeq++`、每次点击唯一 `opId`；同一时刻仅一个 in-flight 窗口/点击；不跨 tick 持 `Container/GuiContainer`；玩家接管/关窗 → 已发未确认记 `UNCONFIRMED`（`008`），未发交驱动重试；迟到回执按窗口/会话身份丢弃。
5. **重读与可用量**：每次读/投/收前重读来源（`StorageSnapshot`/`WindowSnapshot`/机器态）；`available = observed − reserved − inFlight`；未知不是 0；未知/过期 → 不动作（`007` 或 `010`）；不超计划量、不装/不收他单物品；概率消耗按最坏备料（P058/P060 已定）；概率产出不得当必得。
6. **`LOAD`**：读回机器输入槽/共享输入口与来源；`需装 = 计划应投 − 已装(读回) − inFlight`；需装 ≤ 0 → 只读确认（`CONFIRMED`，evidence `alreadyLoaded`）；按 `Ingredient` 逐 key（`CONSUME` 装料；`TOOL/CATALYST` 放槽不消耗；`CIRCUIT` 归 `CONFIGURE`；替代 `anyOf` 按计划选定项）+ `FuelSpec` 装料；共享输入按 P068 合并量/本单份额，一次物理投入只记一张 `LOAD/DEPOSIT` 收据（`expected=本单份额`、`observed=确认投入`、`claimId` 入 evidence），不替他单记账；每次投放后重读确认；全部确认 → `CONFIRMED`；部分 → `PARTIAL`（`009`）；来源确认不足 → `FAILED`（`003`）；已发未确认 → `UNCONFIRMED`（`008`）。
7. **`CONFIGURE`**：经 P046/窗口槽设置电路（`requiredCircuit`）、模式、朝向、配方选择；电路/工具不消耗；重读确认槽位/模式/朝向与计划一致 → `CONFIGURE CONFIRMED`；不一致且无未知副作用 → `FAILED`（`004/005`，不启动）；缺件 → `FAILED`（`003`）；已发未确认 → `UNCONFIRMED`（`008`）不重发。
8. **`START`**：先只读核对输入/燃料已装、配置一致、输出口容量可用且无 `outputBlockedByInventory`、结构/维护/供电满足；机器已在目标运行态且配方/输入匹配 → 只读确认（`alreadyRunning`，不点击，恢复/重放不重复启动）；否则经 P046/`InteractionPort` 触发启动并重读运行态/进度；确认运行 → `CONFIRMED`；点击已发读回未知 → `UNCONFIRMED`（`008`）；确认未启动且无未知副作用 → `FAILED`（`004/005/024`）。
9. **`WAIT`**：只读轮询（`WindowSnapshot`/世界快照/机器进度/燃料/输出槽），不点击/不投/不收、不改预期输出；连续无变化 `idleDiagnoseTicks=60` → 仅诊断事件；确认原因（缺输入/燃料耗尽、输出满/阻塞、停电/结构失效、机器停）且 `idleFailTicks=200` 无进度 → `FAILED`（`003`/`011`/`004`）；总等待 `≥ machineWaitTimeoutTicks=2400` → `FAILED`（`024`）；有进度重置计数；暂停/取消 → 只读停止（`CANCELLED`，无世界动作）。
10. **`COLLECT`**：只读读回机器输出槽/输出口/外置输出/共享输出；`增量 = 当前观察 − 基线`；只收本单增量，不扫旧货/他单；`toCollect = min(应剩收量, 增量)`；主产物与必得 extras 必收，概率 extras 按实收（`COLLECT_OBSERVED`）、未观察不记；逐 key 取出并重读确认槽位/库存差，`observed`=本动作确认取出量；全部收齐且相关槽位/输出口读回清空 → `CONFIRMED`；部分 → `PARTIAL`（`009`）；输出口/背包阻塞且确认 → `BLOCKED`（`011`，不无限等待）；归属不明/他单增量 → `012`；仍未知 → `UNCONFIRMED`（`008`）；动作层 `complete` 仅提示，最终完成/释放/余料/催化剂归 P067/P068。
11. **共享输出/能源**：只收 `OutputOwner` 命中本单/本阶段且 claim 覆盖的输出；待全员收齐并逐口确认空后由 P068/P067 释放，P066 不提前释放、不越口；同一总线只读一次并缓存于本次动作（不跨 tick）；共享能源只查容量、不串行；共享输出归属歧义 → `012`。
12. **只读核对 `reconcile`**：恢复/重登/重放路径只读窗口/库存/机器/收据证据，不点击/不投放/不收料；证据充分确认 → 补记 `CONFIRMED` 收据；确认未发生 → `FAILED`（无副作用）；无法判定 → 保持 `UNCONFIRMED`（`008`），不重发；不重放旧 `opId`/旧 `openSeq`。
13. **失败关闭与诊断**：未知/自相矛盾（窗口身份漂移、槽位不可读、增量负值、收据与计划不符、端口归属冲突）→ 不记成功、不继续下一步；`messageKey`/证据码稳定；经 P010 诊断（无 `System.out`、无用户文案、无文案判断）；不自动重试/不跳过/不改进度或预留账本。
## 6. 算法预置（装料 / 启动 / 等待 / 收料）
1. **幂等与收据**：`actionId = <orderId>:<stageIndex>:<planGeneration>:<runId>:<kind>:<attempt>`；`receiptId = <actionId>:<keyOrSeq>`；`execute` 判定：命中 `CONFIRMED` → 返回原结果；命中 `UNCONFIRMED` → 原结果+`008` 不动作；参数不一致 → `030`；未命中 → 先 `reconcile` 只读预检，再按 kind 分派。
2. **`LOAD`**：对计划投入每 key：`already=读回机器槽/共享口已确认量`；`remaining=planned−already−inflight`；`remaining≤0` → 记 `alreadyLoaded`；否则 `take=min(remaining, available)`；`take≤0` → 缺料 `003` 或未知 `007/010`；投放 `take` → 重读确认 → 记收据；汇总：全满足 → `CONFIRMED`；有未满足且无未知 → `PARTIAL`（`009`）；任一未确认 → `UNCONFIRMED`（`008`）。
3. **共享输入份额**：`feed = P068 合并投料量`，本单 `share`；一次物理投放只记 `expected=share, observed=本单确认份额`，物理量/合并记录入 evidence；不重复计入他单；`share` 不变时重入不二次投放（幂等）。
4. **`WAIT`**：初始化 `lastProgress=读回进度/输出/燃料`、`idleTicks=0`、`waited=0`；每 tick 只读：`progress` 变化 → `idleTicks=0`；否则 `idleTicks++`：`=60` 发一次诊断；`≥200` 且原因已确认 → 对应失败；`waited≥2400` → `024`；机器失联/站点失效 → `004`；取消 → `CANCELLED`。
5. **`COLLECT`**：对每个应收 key：`delta=max(0, observedNow−baseline)`；`remaining=expected−collected`；`want=min(remaining, delta)`；`want>0` → 逐次取出并重读，确认量计入 `observed`；取出中数量下降/被玩家/他单改动 → 停并 `UNCONFIRMED`/`012`；每 key 一张收据（seq 稳定）；全收齐且槽位/口清空 → `CONFIRMED`，否则 `PARTIAL`（`009`）/`BLOCKED`（`011`）。
6. **`RECONCILE` 与超时**：按 `actionId` 查幂等记录 → 无记录则只读推断（窗口/库存/机器态/收据）→ 已发生 `CONFIRMED`、未发生 `FAILED`、不明 `UNCONFIRMED`；不发新 `opId`、不写世界；所有动作在 `deadlineTick`/`CancelToken` 检查点停止新世界动作、关窗/`abortPending`、保留已确认收据；未确认按 `008` 报告，不补发、不重放。
## 7. 边界表（12 条，逐条测试）
| # | 场景 | 必须行为（错误码） |
|---:|---|---|
| 1 | 重放已确认动作（LOAD/START/COLLECT 同 `actionId`） | 返回原收据，不重复点击/投料/启动/收料；机器已运行只读 `alreadyRunning`；不新开窗/不新 `opId` |
| 2 | 点击已发但读回未知/窗口丢失/玩家接管 | `UNCONFIRMED`（`008`）；不重发同 `actionId`；`reconcile` 只读；确认未发生后才由驱动以新 `actionId` 重试 |
| 3 | 装料已有量 | 机器槽已装 2、计划 5 → 只装 3；收据 `expected=5, observed=5`（已装 2+新装 3）；evidence `alreadyLoaded=2`；不超装 |
| 4 | 共享输入/端口授权 | 合并投料一次物理投入、一张本单份额收据；两单不重复记账；claim 未持有 → `006`；拓扑/归属未知 → `007`；`LOAD` 不用 `COLLECT` claim；共享能源不串行 |
| 5 | 启动幂等与配置失配 | 机器已在目标运行态 → 只读 `START CONFIRMED`（`alreadyRunning`）；电路/模式/朝向不符 → `004/005` 不启动；电路缺件 → `003` |
| 6 | 执行期缺料/缺燃料 | 重读确认来源不足/燃料耗尽 → `FAILED 003`，不空等；来源未知/过期 → 不动作（`007/010`）；不拿未知当 0 继续投 |
| 7 | 等待无进展/超时 | 60t 无变化仅诊断；200t 且原因确认 → `024`/`003`/`011`/`004`；2400t 硬超时 → `024`；WAIT 不点击/不投/不收 |
| 8 | 收料增量与旧货/他单 | 输出口基线 10、本次新增 4 → 只收 4；旧货不收；他单/归属不明增量 → `012` 不越权收；主产物与必得 extras 均按计划收 |
| 9 | 收料部分/阻塞/概率 | 只取出一半或背包满 → `PARTIAL 009`+`BLOCKED 011`，不判完成/不释放；概率主产物按 `observed` 计、欠产不补造；概率 extras 实收、不算必得 |
| 10 | 错窗/无窗/多窗 | 关窗+`004`（evidence 含 C03 `RTS-INT-*`）；不跨 tick 持窗；重开 `openSeq++`；同一时刻仅一个 in-flight 窗口/点击；迟到回执丢弃 |
| 11 | 玩家接管/暂停/取消 | 非 AUTO/无租约 → 不发动作（未发 `028`；已发未确认 `008`+`NEEDS_ATTENTION`）；取消/暂停不撤回已发生动作；已投料机器保留，先收/清尾归 P067/P073，P066 不释放/不抢占 |
| 12 | 并发/乱序/自相矛盾 | 同 `runId` 串行动作；乱序/迟到回执按 window/op/`actionId` 丢弃；增量负值/槽位回退/收据与计划不符 → 不记成功（`008/010/012`），不写坏收据 |
## 8. 施工步骤
1. 建 `automation.production.actions` 包与 `package-info`；定内部类型 `MachineActionKind/Request/Result/Outcome/ActionEvidence/MachineActionPorts/ReceiptFactory`；只读引用 C05/C03/C02/C04 冻结类型，不新增 API。
2. 实现 `MachineActionExecutor`（幂等表→前置守卫→`reconcile` 预检→分派；收据/结果构造）；实现 `LoadAction/ConfigureAction/StartAction/WaitAction/CollectAction`（差额、基线增量、等待计数内聚，不读静态/墙钟/随机）。
3. 写 R2 `MachineActionTest`（五类动作正常路径）、`MachineActionIdempotencyTest`（重放/未确认/错窗/恢复/配置失配）、`MachineActionSharedPortTest`（claim 授权/共享输入份额/输出增量/归属歧义）；用假 `InteractionPort`/假 `StorageService/StorageProvider`/假快照/假时钟；不启客户端、不开真实窗口/容器。
4. 跑 §9；若 `InteractionPort`/`StorageService` 或 P041/P046 接口与 C03/C02 不一致，或 `MachineRun` 无法携带 claim/基线，回执 `BLOCKED`（`NEED_CONTRACT_CHANGE`），不绕端口直调 MC、不改 C05/C03。
5. 实机：真机器/真窗口/真流体/共享端口按 `04 K10` 另列实例/步骤/结果；无头 `MachineActionTest` 只算逻辑证据，不写成实机通过。
## 9. 验证命令
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.actions.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- R2 无头（MC/Forge classpath、不启动客户端、不开真实窗口/容器）；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录；C05 §8 的 `r2Test --tests "com.gtnhrts.rts.automation.production.*"` 可作全生产回归。
- 证据：命令、通过数/失败 0、§7 与 E01–E08/X01–X02 映射、故障注入清单；实机项单列，不把无头当实机。
## 10. GitHub 交付
- 分支 `pkg/P066-machine-actions`；PR 标题 `[P066] 装料/启动/等待/收料动作`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；Conventional Commits（如 `feat(r2-machine-actions): add receipt-driven machine actions`）；PR 列写集、契约对齐、边界 1–12、测试证据、实机/未实机结论；不自行合并、不改 CI/分支保护。
## 11. 红线与回执
- 只写 §3 写集；不改 `api.*`/C05/C04/C03/C02/构建/CI/旧代码/既有测试；不直接调 MC 点击/开窗/放置/容器；不绕过 `InteractionPort`/`StorageService`；不自动重试/重放未确认动作/释放 claim；不写未决项/备选方案/排期；未覆盖行为 fail closed 并出 `RTS-EXEC-xxx`。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；契约偏差数（目标 0）；API 缺口写 `BLOCKED` + `NEED_CONTRACT_CHANGE` 并停手。
