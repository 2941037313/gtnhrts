# P042 · 转移执行、回执与部分/不确定处理

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P042 · 转移执行、回执与部分/不确定处理（`P042-transfer-executor`） |
| 模块 / 源集 | `automation`；`rtsAutoCore`（纯执行状态机/手势/核账分类）+ `rtsAutomation`（`InteractionPort` 执行器）；测试 `rtsPureTest` + `r2Test` |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-G |
| 顺序 / 前置 / 契约 | 顺序 42；前置 P032（`TransferPlan`）、P033（窗口协议）、P038（流体双视图/整单元/返壳）、P041（窗口执行器）；契约 C02 §2–§4/§6/§7、C03 §3/§6/§9、C01 §3/§5；`04` K4/K5/K6/K10 |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/transfer/exec/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/transfer/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/**`、`src/test/java/com/gtnhrts/rts/automation/storage/transfer/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.storage.transfer.lang`；修改：无 |
| 后继影响 | P043（取/存编排按收据推进）、P049（恢复核对）、P067、P070、P072、P098；经 `TransferReceipt`/`TransferResult` 与 C02 账本衔接 |
| 完成后状态 | 给定 `TransferPlan` 可逐步执行并产出每步收据与汇总；成功/部分/失败/取消/未确认按仅确认量记录；拒绝/超时/未知不重放；不自动回滚已确认；不直接改预留账本 |

## 1. 四层边界

- **做什么**：纯 `TransferExecutionMachine` 把 `TransferPlan` 拆成逐步手势、前后核账与收据分类；MC `TransferExecutor` 经 P041 打开单一容器端点，读前后快照、发点击、读回、封存收据、聚合 `TransferResult`，并提供只读 `reconcile` 供 P043/P049 恢复核对。**不做什么**：不生成/重排/合并 `TransferPlan`（P032）；不创建/确认/释放预留或写可用量（P017，账本由 P043/caller 按收据更新）；不开窗协议/身份/重放判定（P033/P041）；不做流体换算/整单元/返壳数学（P038）；不做取/存/寄存编排与指令（P043）；不重开窗口做恢复（P049）；不读配方/规划；不写 `main`/Forge 事件/网络/团队。
- **以什么形式/程度**：纯侧只放不可变 `record`/枚举、无状态 `GesturePlanner`/`ReceiptClassifier`/`TransferReconciler` 与单次运行状态机；MC 侧 `TransferExecutor` 只持本次 `TransferRun` 进度与封存收据，无静态/跨服缓存；`TransferPlan`/`TransferResult` 用 C02 原类型，不新增 API。§6 11 条边界逐条测试；真实容器/流体/拒绝/游标/重登按 `04 K10` 记“未实机”+步骤。

## 2. 上下文与接缝（只读）

- 只读：C02、C03、`P032`/`P033`/`P038`/`P041` 落盘说明与 `P003`/`P004`；`02` §6.4/§7、`09` ADR-07、`04` K4–K6；不读旧代码、不照抄旧转移实现。
- **P032**：`TransferPlan(planId, from, to, policy, steps, createdAtTick)` 是只读计划；P042 按 `steps` 原序执行，不改 `from/to/amount`、不追加步骤；现场与计划不符时不自行改数，停下交调用方重读重规划。
- **P033/P041**：开窗/身份/`opId`/拒绝不重放/游标/关闭/让出由 P041 执行；P042 只调用 `InteractionPort`（`openStorage`/`read`/`click`/`close`/`poll`/`abortPending`）并使用其收据与身份，不直接触碰 `Minecraft`/`Container`。**P031/P034–P037** 提供 `StorageRef`（玩家背包 ref 由 P034 固定 providerId 给出）、`StorageId` 目录与端点可开性；计划须恰一端为玩家背包（`PLAYER_INVENTORY`）、另一端为可开容器，否则 `RTS-INT-016` 零点击。
- **P038**：流体步的双视图、整单元、超级缸、返壳与余量用 P038 的 `FluidTransferPlan`/`FluidMove`/`ContainerReturn`/`FluidDualView` 数学与观测；P042 把 `FluidMove` 映射为点击/容器操作并核账；mB 与容器实体只计一次；壳归位失败按 `RTS-RES-016` 且不计“已存”。**P043/P049**：P043 在 `TransferRun` 新增收据时调 `ReservationLedger`（`markLoaded/confirm/markLost/release`）并负责 `noteInFlight`/`clearInFlight`；P042 不复制账本、不把 `UNCONFIRMED` 当到账。P049 先经 P041 重开窗口取新观察，再把“计划+已封存收据+新观察”交 `TransferReconciler`；P042 的 `reconcile` 不打开窗口、不点击。

## 3. 精确写集

```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/transfer/exec/
  package-info.java TransferExecPolicy.java TransferRunPhase.java ClickIntent.java StepGesture.java GesturePlanner.java StepObservation.java ReceiptClassifier.java TransferExecutionMachine.java TransferReconciler.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/transfer/
  package-info.java TransferExecutor.java TransferRun.java StorageEndpointSession.java StepReadback.java FluidStepBridge.java TransferEvidence.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/TransferReceiptTest.java   # C02 §7 冻结
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/exec/
  GesturePlannerTest.java TransferExecutionMachineTest.java TransferReconcilerTest.java
src/test/java/com/gtnhrts/rts/automation/storage/transfer/
  TransferExecutorContractTest.java TransferReconcileTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.storage.transfer.lang
```
- 只新增上列文件；语言键只用 `rts.automation.storage.transfer.*`，中英同键、UTF-8 无 BOM；禁止改 `rtsApi/**`、P032/P033/P038/P041/P043 文件、`build.gradle.kts`、旧源码/旧测试、其它包语言文件。

## 4. 契约与类型

引用不重定义：`api.storage.{TransferPlan,TransferStep,TransferPolicy,TransferReceipt,TransferResult,TransferStatus,ReceiptState,StorageRef,StorageSnapshot,SlotRef,Confidence}`、`api.resource.{ResourceKey,ResourceAmount,Unit,MatchMode}`、`api.interact.{InteractionPort,InteractionSession,ClickOp,ClickReceipt,ClickStatus,CloseReceipt,OpenPolicy}`、`api.world.Observation`、`api.nav.PlayerControl`、`core.runtime.Ticker`；P038 `FluidTransferPlan/FluidMove/ContainerReturn/FluidDualView`。

| 类型（包） | 关键字段/方法 | 语义 |
|---|---|---|
| `TransferExecPolicy`（exec） | `clickTimeoutTicks=20`、`settleTicks=2`、`maxClicksPerStep=10`、`maxSinglePlaceClicks=8`、`cursorResolveTicks=10`、`maxCachedRuns=16` | 全部 tick 计数、>0；不写配置键，由调用方显式传入 |
| `ClickIntent` / `StepGesture` | `ClickIntent(ClickKind, int slot, int button, String expectedItemToken, int expectedCount)`；`StepGesture(int stepIndex, List<ClickIntent> intents, String unsupportedCode)` | 仅 `PICKUP`/`PLACE`（button 0/1）；`DROP`/`QUICK_MOVE`/`SWAP_HOTBAR`/`PICKUP_ALL` 不作首版手势；`intents.size<=maxClicksPerStep` |
| `GesturePlanner` | `StepGesture plan(TransferStep, StepObservation before, TransferExecPolicy)` | 纯函数；整栈/半栈/受 `maxSinglePlaceClicks` 限制的精确小批量；不可安全达成→`unsupportedCode` |
| `StepObservation` | `stepIndex`、`before/afterSource/Amount`、`before/afterDestAmount`、`cursorBefore/AfterToken/Count`、`clickReceipts`、`windowConfirmed`、`windowLost`、`observedAtTick`、`dualViewFluid` | 同一步前后事实；只能来自同一次 `read`/同一端点；`unit` 由 `ResourceKey` 决定 |
| `ReceiptClassifier` | `StepOutcome classify(TransferStep, StepGesture, StepObservation, TransferExecPolicy)` | 纯函数；产出 `TransferReceipt`、`errorCode`、`evidence`；不改账本 |
| `TransferExecutionMachine` / `TransferReconciler` | `nextAction(plan, tick)`、`onStepOutcome(...)`、`cancel(tick)`、`receipts()`、`result()`；`TransferResult reconcile(TransferPlan, List<TransferReceipt>, List<StorageSnapshot>, long tick)` | 顺序推进、首个非 `CONFIRMED` 步即停、不重试/不重放；`reconcile` 只读，仅有证据的步可结为确认/部分/丢失，无证据保持 `UNCERTAIN` |
| `TransferExecutor`（automation） | `TransferRun start(TransferPlan, long tick)`、`TransferResult reconcile(TransferPlan, List<TransferReceipt>, long tick)`；`@MainThread` | 注入 `RtsServices`、`StorageService`、`InteractionPort`、`PlayerControl`、`Ticker`、P038 `FluidStepBridge`；同一时刻一次运行 |
| `TransferRun` | `planId`、`phase`（`INIT/OPENING/READY/SENDING/READBACK/CLOSING/DONE`）、`receipts()`、`result()`、`advance(long tick)`、`cancel(String reasonKey, long tick)` | `advance` 每 tick 至多发一个 `ClickOp`；`receipts()` 只增不改；`result()` 终态后非空、`DONE` 后不可再点 |
| `StorageEndpointSession` / `StepReadback` / `FluidStepBridge` / `TransferEvidence` | 端点打开/校验/关闭；读数构 `StepObservation`；P038 流体步适配；稳定证据键 | 仅桥层触碰容器与流体适配；`FluidStepBridge` 是 P042 唯一引用 P038 执行面的类 |

## 5. 实现规格

**输入与启动**：`start` 校验：`plan.steps` 非空且 `index` 从 0 连续、`steps.size<=policy.maxSteps`、`amount>0`、单位与 key 一致、`policy.match==EXACT`（否则 `RTS-RES-004`）、恰一端为玩家背包且另一端可定位可开、每步 `from/to` 落在 `plan.from`/`plan.to` 且仅容器↔背包；不合法→`FAILED`/`CANCELLED` 收零收据、零点击，`errorCode=RTS-RES-007/004` 或 `RTS-INT-016`。`OPENING` 用 P041 `openStorage` 打开非玩家端；打开失败/错窗/让出→`CANCELLED`（`RTS-INT-004/005/006/011`），零点击；确认后进入 `READY`。P041 `poll` 由 `advance` 每 tick 调用。

**逐步执行**：仅按 `steps` 顺序且上一步 `CONFIRMED` 才进入下一步。每步：① `READY`：`read` 窗口与背包/端点快照，要求身份全等、`fullySynced`、端点 `CONFIRMED/OBSERVED`；取 `before`；`UNKNOWN`/未同步→不发包，收据 `CANCELLED`（`RTS-RES-001`/`RTS-INT-007`），停。② 预检：来源槽实 key/实量（EXACT）与计划一致、目的槽同 key 或空、容量足够、整栈/整容器约束成立；现场不符→不发包，`CANCELLED`（`RTS-RES-017`），停并交调用方重规划；容量/整单元不满足→`CANCELLED`（`RTS-RES-016`/`008`）。③ `GesturePlanner`：整栈或 PICKUP 右半栈可完成时用最少点击；精确小批量（`want<stack` 且非半栈）用“左 PICKUP + `want` 次右 PLACE + 余量 PLACE 回源”，仅当 `want<=maxSinglePlaceClicks` 且总点击数 `<=maxClicksPerStep`；否则 `unsupportedCode=RTS-INT-016`，零点击。④ `SENDING`：每个 `intent` 前重新 `read` 并在该 tick 至多发一个 `ClickOp`（`opId=planId+"#"+stepIndex+"#"+ordinal`，不复用）；`ACCEPTED` 才发下一个；`NOT_SENT/REJECTED/PARTIAL/TIMEOUT/UNKNOWN` 立即停发剩余 intent，转 `READBACK`（不补发、不换 opId 重试）。⑤ `READBACK`：等待窗口/槽位稳定（连续两次一致，且不超过 `clickTimeoutTicks+settleTicks`）；若游标仍持物，按预置 `PLACE` 归位到来源槽/计划目标槽/合法空格（新 opId，`<=cursorResolveTicks`），不得丢地/`-999`；无法归位→`RTS-INT-010`，该步 `UNCONFIRMED`、停、结果 `UNCERTAIN`，不强行关窗。⑥ 分类（见下表），封存收据；`CONFIRMED` 才继续下一步，否则停剩余步骤（未尝试步不出收据）。

| 观测 | 收据/码 |
|---|---|
| 未发包（预检/不支持/取消）或服务端明确拒绝/无变化且游标不变 | `CANCELLED`；码取预检原因（`RTS-RES-017/016/008`、`RTS-INT-007/016/008`） |
| 来源减少 `dS`、目的增加 `dD`、游标已清空 | `confirmed=min(dS,dD,requested)`；`confirmed==requested`→`CONFIRMED`；`0<confirmed<requested` 且 `lost=0`→`PARTIAL`（`RTS-INT-015`）；`lost=min(requested,dS-dD)>0`→`LOST`（`RTS-RES-012`，`confirmed=min(dD,requested)`） |
| 已发点击 `TIMEOUT/UNKNOWN`，读回无匹配增量 | `UNCONFIRMED`（`RTS-INT-009`）；即使读回无变化也不判 `CANCELLED`；不重放、不计成功 |
| 窗口丢失/身份变化/玩家接管 | 已发未确认→`UNCONFIRMED`，未发→`CANCELLED`；`RTS-INT-006/005/011`；不关玩家窗口 |

**聚合与结果**：任一 `UNCONFIRMED`→`UNCERTAIN`；否则任一步 `LOST`→有确认量则 `PARTIAL`（`RTS-RES-012`）、无则 `FAILED`；否则全部 `CONFIRMED`→`COMPLETED`；否则有确认量→`PARTIAL`（`RTS-INT-015`）；否则全 `CANCELLED`→`CANCELLED`（首个阻断码或 `RTS-INT-017`）；不自动回滚已确认部分。`messageKey=rts.automation.storage.transfer.result.<status 小写>`；`observedAtTick`=最后一次读回 tick；`receiptId=planId+"@"+stepIndex`（确定、唯一、封存后不改）；`confirmed+lost<=requested`。正常结束/取消时在游标清空后由 P041 `close(NORMAL)`；关闭失败（`CURSOR_PENDING`/`WRONG_WINDOW`）不改收据、记录证据与 `RTS-INT-010/005`；玩家接管 `YIELDED` 时不关玩家窗口；**核账/线程/幂等**：P042 只以“端点读回确认的增量”记 `confirmed`，`UNCONFIRMED` 不计到账、`LOST` 记录；不写 `ReservationLedger`/可用量；收据与结果交 P043/P049，由 P043 按新增收据更新账本并做 `noteInFlight`/`clearInFlight`，同一收据不得重复应用；流体 `confirmed` 以 P038 的 mB/壳规则为准，mB 与容器实体不重复计数；壳未归位不计“已存”。纯函数 `@AnyThread`；`TransferExecutor` 全部 `@MainThread`，不建线程、不 sleep、不磁盘/网络、不用墙钟；超时只用 tick；每 tick 至多一次点击以让取消/让出及时生效；`start` 同一 `planId` 第二次返回已存在/已终结结果（`RTS-RES-011`），不重开/不重点击；`advance` 同 tick 重复调用幂等；`reconcile` 只读、可重复、相同输入相同结果、无证据保持 `UNCERTAIN`；内存去重仅本进程有效，跨重启不重放由 C01 指令与 P049 保证。

## 6. 边界条件表（11 条）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 空/乱序 `steps`、`match!=EXACT`、两端皆非玩家背包 | 拒绝，零收据/零点击；`RTS-RES-007/004` 或 `RTS-INT-016` | `TransferExecutionMachineTest`、`TransferExecutorContractTest` |
| 2 | 计划取 32 现场只剩 20；目的空间不足/整栈不成立/整单元 600mB 对 1000mB | 不发包；`CANCELLED`（`RTS-RES-017`/`016`/`008`）；停并交调用方重规划；不拆整桶、不部分装 | `TransferExecutionMachineTest`、`GesturePlannerTest`、`TransferExecutorContractTest` |
| 3 | 整栈来源→空目的：PICKUP+PLACE 均 ACCEPTED，读回匹配 | `CONFIRMED`；全步成功→`COMPLETED`；收据 `confirmed=requested` | `TransferReceiptTest` |
| 4 | 点击受理但目的只增加部分 | `PARTIAL`（`RTS-INT-015`）记实际量；停后续；不重放余量 | `TransferReceiptTest` |
| 5 | 服务端拒绝且两端/游标无变化 | `CANCELLED`（`RTS-INT-008`）；不重试旧点击；`read` 后新 `opId` | `TransferExecutorContractTest` |
| 6 | 点击已发 `TIMEOUT/UNKNOWN`，读回无匹配增量 | `UNCONFIRMED`（`RTS-INT-009`）；结果 `UNCERTAIN`；不记成功、不重放 | `TransferExecutionMachineTest` |
| 7 | 来源减 6、目的增 2、游标空 | `confirmed=2, lost=4`，`LOST`（`RTS-RES-012`）；结果按聚合规则 `PARTIAL`/`FAILED`；不重试 | `TransferReceiptTest` |
| 8 | PICKUP 后 PLACE 失败、游标余量无合法位可放 | `RTS-INT-010`；该步 `UNCONFIRMED`；`UNCERTAIN`；不丢地/不强行关窗 | `TransferExecutionMachineTest` |
| 9 | 执行中窗口丢失/被玩家切窗/玩家接管 | 已发未确认→`UNCONFIRMED`，未发→`CANCELLED`；`RTS-INT-006/005/011`；停；不关玩家窗口 | `TransferExecutorContractTest` |
| 10 | 前一步已确认后暂停/急停/取消 | 已确认收据保留、不重放；当前未发→`CANCELLED`；结果 `PARTIAL`；关自己的窗口、游标归位 | `TransferExecutionMachineTest`、`TransferExecutorContractTest` |
| 11 | 同 `planId` 二次 `start`、同 tick 二次 `advance`、重复 `reconcile` | 不第二次开窗/点击；返回原运行/结果；收据不变；`reconcile` 只读且结果稳定 | `TransferExecutorContractTest`、`TransferReconcilerTest` |

## 7. 施工步骤

1. 读 P032/P033/P038/P041 落盘说明与 C02/C03；确认 `TransferPlan`/`TransferStep`、P041 `InteractionPort`/`openStorage`、P038 `FluidTransferPlan`/`ContainerReturn`、玩家背包 `StorageRef` 与 P031 目录；缺关键入口→`BLOCKED`/`NEED_SHARED_CHANGE`。
2. 写纯 `exec`：`TransferExecPolicy`→`ClickIntent`/`StepGesture`→`GesturePlanner`→`StepObservation`/`ReceiptClassifier`→`TransferExecutionMachine`→`TransferReconciler`；先固定手势上限、收据判定与聚合规则。
3. 写 automation：`StorageEndpointSession`（用 P041 `openStorage`，恰一端玩家背包）、`StepReadback`（窗口+背包+端点快照、双视图）、`TransferRun`、`FluidStepBridge`、`TransferEvidence`、`TransferExecutor`；`advance` 每 tick 至多一次点击。
4. 写 `TransferReceiptTest`（C02 冻结）、3 个纯测试与 2 个 r2 测试；用 fake `InteractionPort`/`StorageService`/`PlayerControl`/`Ticker`，不启动客户端、不连真实容器/流体；真实交互按 `04 K10` 写“未实机”+步骤；跑 §8、记录输出并提 PR，不改写集外文件。

## 8. 验证命令（可复制）

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。

```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.transfer.TransferReceiptTest" --tests "com.gtnhrts.rts.test.autocore.transfer.exec.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.transfer.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsAutoCore\java\com\gtnhrts\rts\autocore\transfer\exec -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)"
```
期望：前三条 `BUILD SUCCESSFUL`、0 failed；末条无匹配（`autocore.transfer.exec` 零 MC/旧代码）；`rtsPureTest` 不被破坏；**实机：未做**（无头仅 fake 端口；真实开窗/点击/拒绝/超时/游标/流体按 PR 步骤复核）。

## 9. GitHub 交付

- 分支 `pkg/P042-transfer-executor`（从含 P038/P041 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-transfer): add transfer execution, receipts, partial and unknown handling`、`test(r2-transfer): cover gesture limits, lost/unknown and aggregation`；PR 标题 `[P042] 转移执行、回执与部分/不确定处理`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`；正文按 `04` §5.2（写集/手势与聚合规则/与 P032/P041/P038/P043/P049 接缝/不写账本边界/命令输出/未实机+步骤/偏离）；不合并、不 force push。

## 10. 红线与回执

- 红线：只写 §3；不改 `rtsApi`、P032/P033/P038/P041/P043、构建/CI/旧代码；不重排/改数 `TransferPlan`；不直接点击/开窗（只经 `InteractionPort`）；不写 `ReservationLedger`/可用量/第二套库存缓存；不把 `UNCONFIRMED` 当到账或重放旧点击/旧 `opId`；不丢地/`-999`/自动回滚已确认；不强行关玩家窗口；不建线程/墙钟/静态缓存；不新增 `RTS-*` 码；不写团队/服务端。**回执**（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做+步骤；偏离/未解决（含 P032 计划 / P038 流体执行入口 / P031 玩家背包 ref 缺失时的 `NEED_SHARED_CHANGE`）；给后继：P043 读 `TransferRun.receipts()` 增量更新账本、`start` 同 `planId` 不重放；P049 用 `TransferReconciler` + 重开后的新观察；P067 直接复用 `TransferExecutor`，不复制收据逻辑。
