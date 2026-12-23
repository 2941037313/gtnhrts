# P065 · 生产队列：追加、改量锁、自动衔接与持久化
| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P065 / production-queue |
| 模块 | `rtsAutoCore`（纯队列状态机/合并/锁定/自动衔接/持久化模型）+ `rtsAutomation`（P009 存取、`QueueService` 适配、事件/诊断） |
| 重要度 / 波次 / 并行组 | P0 / W3 / W3-F |
| 前置包 | P009（数据存储/原子写）、P024（任务组与顺序）、P064（规划服务：READY/WAITING_FOR_SELECTION/STALE） |
| 后继影响 | P073（生产驱动消费队列/订单）、P110/P111（队列/仓储 UI）、P144（旧队列导入只读队列模型） |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/queue/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/production/queue/**`；测试见 §3 |
| 完成后仓库状态 | 入队/合并/改量锁/移除/顺序/自动衔接/持久化可测；重载降级不自动运行；失败/取消不跳单；坏行/坏文件不扩散 |
## 1. 目的与四层边界
**做什么**：实现 C05 `QueueService` 与队列状态机：入队与空闲合并、活动行锁、带 pin/手选新行、显式/自动衔接、`PLANNING` 失败暂停待处置、版本化持久化与重载恢复、事件/诊断；维护 `ProductionQueue` 的 `selectedEntryId/running/paused/revision` 与 `QueueEntry.orderIndex`。
**不做什么**：不执行机器动作/收料（P066/P067）、不求解/预览计划（P064）、不持有 `ProductionOrder`/阶段/收据（P073）、不建任务/预留、不写世界/库存、不自动重试/自动跳行/自动撤单、不持久化 `Plan`/阶段/站点。
| 层 | 本包职责 | 禁止 |
|---|---|---|
| API 契约 | 实现 C05 `api.plan.QueueService`；只读 `ProductionQueue/QueueEntry/QueueEntryState/ProductionOrder/OrderState` 与 C01 `ScopeId/CancelToken` | 改/增 `api.*`、C05 字段/枚举/错误码；把队列状态机写进 API；另建第二套队列类型 |
| 纯实现 | `autocore.production.queue.*`：入队/合并/改量锁/移除/顺序/状态迁移/自动衔接/持久化模型与恢复清洗；纯 JDK、确定性 | MC/Forge/Gson/旧码；IO/线程/墙钟/随机/静态可变；直接写订单/任务/预留/世界 |
| MC 适配 | `automation.production.queue.*`：`QueueServiceAdapter`（P009 版本化存取、事务顺序）、`QueuePlanningBridge`（按行组装 P064 请求）、`QueueDriverCallbacks`（接收 P073 回调）、事件/诊断 | 在适配层复制状态机或绕过纯引擎改队列；从 GUI 猜状态；持久化 `Plan`/站点；自动重试/撤单 |
| 测试 | 纯：`QueueStateMachineTest`、`QueuePersistenceTest`（C05 §8 冻结名）、`QueueAutoAdvanceTest`、`QueueMergeLockTest`；R2：`QueueServiceContractTest`（假 P009/P064/驱动） | 依赖真实磁盘根目录/墙钟/随机；以 UI/驱动测试替代边界；改既有断言 |
## 2. 上下文
- 契约：`contracts/C05` §2（`ProductionQueue/QueueEntry/QueueEntryState/QueueService`）、§3 队列/订单状态机、§4.9 重算与取消、§5（`026 QUEUE_ENTRY_LOCKED`/`027 CANCEL_PARTIAL`/`030 TRANSITION_ILLEGAL`/`025 RECOVERY_REQUIRED`）、§6 边界 2/3/19/20、§7 D01–D05、X04；`contracts/C01`（`ScopeId/CancelToken`，幂等与不重放）；`contracts/C04`（`READY` 才可执行、`WAITING_FOR_SELECTION` 手选、`STALE` 不可执行）。
- 接缝：P009 存储键/原子写/坏文件保留；P024 任务组顺序对应 `orderIndex`（队列不直接写任务状态，由 P073 建单/建任务）；P064 `PlanService.preview/submit/status/cancel`；P073 持有 `ProductionOrder` 并回调；P110/P111 只读 `snapshot` 并发生命令。
- 不读旧队列实现/研究长文；语义以 C05 与 `03 §6.6` D01–D05、X04 为准。
## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/queue/
  package-info.java QueueEntryStateMachine.java QueueMergePolicy.java QueueLockPolicy.java
  ProductionQueueModel.java QueueAutoAdvance.java QueuePersistenceModel.java QueueRecoverySanitizer.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/queue/
  package-info.java QueueServiceAdapter.java QueueStore.java QueueScopeRegistry.java
  QueueEventPublisher.java QueuePlanningBridge.java QueueDriverCallbacks.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/queue/
  QueueStateMachineTest.java QueuePersistenceTest.java QueueAutoAdvanceTest.java QueueMergeLockTest.java
src/test/java/com/gtnhrts/rts/automation/production/queue/QueueServiceContractTest.java
```
**禁止**：改 C05/C04/C01/`api.*`/P009/P024/P064/P073 包；建第二套队列/订单/持久化格式；写 Gson 到纯包；新增服务端/网络/UI 文案；在队列层写世界或机器。
## 4. 契约与类型（只读冻结，不另造别名）
```java
// C05 §2 冻结；P065 实现 QueueService，不新增 API
public record ProductionQueue(String queueId, ScopeId scope, String selectedEntryId, List<QueueEntry> entries,
    boolean running, boolean paused, long revision) {}
public record QueueEntry(String entryId, String targetKey, String displayKey, int count, List<String> tags,
    boolean manualTree, Map<String,String> pins, int confirmedDone, QueueEntryState state, int orderIndex) {}
public enum QueueEntryState { QUEUED, PLANNING, EXECUTING, WAITING_MANUAL, COMPLETED, FAILED, CANCELLED }
public interface QueueService {
  ProductionQueue snapshot(ScopeId scope);
  QueueEntry enqueue(ScopeId scope, String targetKey, int count, boolean manualTree, Map<String,String> pins,
      boolean pinned, CancelToken cancel);
  boolean setCount(ScopeId scope, String entryId, int count);
  boolean removeEntry(ScopeId scope, String entryId);
  void setRunning(ScopeId scope, boolean running);
  void startEntry(ScopeId scope, String entryId);
}
```
- `ProductionOrder`/`OrderState` 归 P073；P065 只以 `orderId` 关联回调，不写订单/阶段/收据。本包自有类型（`autocore.production.queue`）：`ProductionQueueModel`、`QueueEntryStateMachine`、`QueueMergePolicy`、`QueueLockPolicy`、`QueueAutoAdvance`、`QueuePersistenceModel`（`queue.v1` 模型/校验）、`QueueRecoverySanitizer`；适配层 `QueueServiceAdapter`、`QueueStore`、`QueueScopeRegistry`、`QueueEventPublisher`、`QueuePlanningBridge`、`QueueDriverCallbacks`。
- 错误码只用 C05：`026`（活动行锁定）、`030`（非法迁移/越序/重复回调）、`025`（持久化/恢复异常）、`027`（取消部分）、`011`（完成回调欠产）、`001/002/003`（规划失败回调透传）；不新增码。
## 5. 实现规格
1. **入队**：校验 `targetKey` 非空、`count>0`、pins 键值非空；不解析/验证配方是否存在（归 P064/P057）。空闲且无 pin 的同目标行合并；带 pin / `manualTree` / activity 忙 → 追加新行到队尾；`pinned` 是本次入队的一次性禁止合并标志，后续合并资格以持久化字段 `pins` 非空或 `manualTree=true` 判定（`pins` 非空即视为带 pin）。溢出/非法输入拒绝且无副作用（适配器记 `030`）。
2. **改量/移除/启动锁**：`PLANNING/EXECUTING` 为活动行：`setCount` 忽略（`false`+`026`，无 revision）、`removeEntry` 拒绝（`false`+`026`）、`startEntry` 拒绝（`false`+`026`）；`QUEUED` 可改量/移除/启动；`WAITING_MANUAL` 可改量（须 `count>confirmedDone`）/移除/确认启动；终态行只可移除（其他操作 `false`+`030`）；活动行存在时 `startEntry` 对任何行拒绝（不打断）。
3. **合并规则**：仅当本次入队 `!pinned && !manualTree && pins.isEmpty()` 且存在 `QUEUED`、`!manualTree`、`pins.isEmpty()` 的同 `targetKey` 行时合并：保留既有 `entryId/orderIndex/state/selected`，`count` 相加（溢出拒绝），`tags` 保持既有顺序并追加新标签（不重复），不合并进 `WAITING_MANUAL`/终态/活动行；合并后 `revision+1`。
4. **顺序与选择**：`entries` 即 `orderIndex` 0..n-1 的稳定顺序；新行追加队尾；合并保持原位置；移除后紧凑重排并保持相对顺序；`selectedEntryId` 指向当前活动/待处置行（`PLANNING/EXECUTING/WAITING_MANUAL`），启动时设置、活动行完成/取消/移除后若无后继则 `null`。
5. **启动与自动衔接**：`startEntry` 仅允许 `QUEUED` 或 `WAITING_MANUAL`，且无其它活动行；置 `selectedEntryId=entryId`、行→`PLANNING`、`running=true`、`paused=false`；`setRunning(false)` 只置 `running=false/paused=true`（不打断活动行、不改行状态），`setRunning(true)` 置 `running=true/paused=false` 后若空闲则衔接首个 `QUEUED`；自动衔接只在 `COMPLETED` 回调后、且 `running && !paused && 无 PLANNING/EXECUTING/WAITING_MANUAL` 时，取 `orderIndex` 最小 `QUEUED` 行→`PLANNING` 并发 `PLAN_START_REQUESTED`；`FAILED/CANCELLED` 不触发衔接；`WAITING_MANUAL` 存在时永不自动衔接。
6. **规划失败/手选/失败**：`PLANNING` 失败（`NO_SOLUTION/BUDGET_EXHAUSTED/UNSUPPORTED/STALE/WAITING_FOR_SELECTION` 或超时）→ 行→`WAITING_MANUAL`、保留行与 `confirmedDone`、`paused=true`、`running=false`、`selectedEntryId=entryId`、订单由 P073 置 `WAITING`，不自动跳下一行、不自动重试；`WAITING_MANUAL→PLANNING` 仅由玩家 `startEntry` 确认重算触发。执行失败→`FAILED`、取消→`CANCELLED`，均保留行、`paused=true`、`running=false`，下一行保持 `QUEUED` 直到显式启动；终态不可复活。
7. **完成回调**：仅当行 `EXECUTING`、`orderId` 匹配、`confirmedProduced >= count` 才允许 `COMPLETED`（写 `confirmedDone=confirmedProduced`，置 `selectedEntryId=null`，`revision+1`，持久化后触发衔接）；欠产回调拒绝且不改状态（`011`）；`COMPLETED` 仅由已确认收据汇总的驱动回调触发，队列不自行判定完成。
8. **回调幂等与越序**：重复/迟到回调按 `(entryId, orderId, 当前状态)` 校验：终态重复为无副作用；旧 `orderId`/越序/状态不符 → 拒绝并记 `030`，不改状态、不触发衔接；`onConfirmedProgress` 只单调更新 `confirmedDone`（不跨行/不回退/不越过完成判定）。
9. **持久化**：经 P009 每 scope 一条 `queue.v1` 记录（字段顺序冻结：`schemaVersion, queueId, scope, selectedEntryId, running, paused, revision, entries[]`；每行全字段，pins 按键排序、tags 保持顺序）；写前先构造新快照，**先持久化成功再替换内存/递增可见 revision/发事件**；写失败则内存/快照不变、返回 `false`（void 方法不改状态）、不迁移、记 `025`；缺失 scope 的 `snapshot` 不落盘（空队列、`paused=true`、`revision=0`）；不持久化 `Plan`/阶段/站点/收据/任务状态。
10. **恢复与坏数据**：加载时 `schemaVersion` 未知/整文件损坏 → 保留原文件字节不改写、空队列 `running=false/paused=true`、记 `025`（含文件引用）；坏行（非法枚举/字段/计数/重复 entryId）跳过并保留其余行、记 `025`；重排 `orderIndex`；活动行 >1 时仅首个保持活动、其余降级 `WAITING_MANUAL`；`PLANNING/EXECUTING` 一律降级 `WAITING_MANUAL`；`COMPLETED` 且 `confirmedDone<count` 降级 `WAITING_MANUAL`；`confirmedDone` 夹到 `≥0`；`selectedEntryId` 指向不存在行则清空；重载后恒 `running=false/paused=true`，不自动启动/不重放旧订单；下次写入前先备份损坏原文件再写新文件。
11. **并发与顺序安全**：同 scope 的入队/改量/移除/运行/启动/回调串行化（互斥）；每次变更 `revision+1`（仅成功持久化后可见）；`snapshot` 返回不可变副本（list/map `copyOf`）；按 `entryId` 定位不按 index；并发竞争以先提交者为准，败者无副作用。
12. **与 P064/P073 的衔接**：`QueuePlanningBridge` 在 `PLAN_START_REQUESTED` 后以行 `targetKey/count/manualTree/pins` 组装最新 `PlanRequest`（`manualTree→MANUAL_TREE`，否则 `AUTO`；策略/预算默认取 C04），经 P064 `preview/submit`；READY 则交 P073 建单/推进（→`EXECUTING` 由驱动回调）；不可执行（`WAITING_FOR_SELECTION/NO_SOLUTION/BUDGET_EXHAUSTED/UNSUPPORTED/STALE`）→ 驱动回调 `onOrderWaitingManual`；P065 不缓存/不持久化 `Plan`，复算由 P064/P073 以最新快照执行；队列不自动取消订单、不自动重试。
## 6. 算法预置（队列 / 量锁 / 自动衔接）
1. **入队决策**：`validate → mergeCandidate = 首个满足(state==QUEUED && targetKey 相同 && !manualTree && pins.isEmpty() && 本次 !pinned && !manualTree && pins.isEmpty()) 的行`；有候选则 `count+=count`（溢出拒绝）、tags 合并、`revision+1`；否则新建 `entryId`、`orderIndex=entries.size()`、`state=QUEUED` 追加；持久化成功后提交；若 `cancel.isCancelled()` 仅抑制本次自动衔接（行仍入队、不中断活动行），否则 `advanceIfIdle()`。
2. **操作锁表**：`setCount`：`QUEUED` 接受（count>0）、`WAITING_MANUAL` 接受（count>confirmedDone）、活动行忽略+`026`、终态拒绝+`030`；`removeEntry`：`QUEUED/WAITING_MANUAL/终态` 接受、活动行拒绝+`026`；`startEntry`：`QUEUED/WAITING_MANUAL` 且无活动行接受，活动行/有其它活动行拒绝+`026`，终态拒绝+`030`。
3. **自动衔接** `advanceIfIdle`：`if (!running || paused) return; if (存在 PLANNING/EXECUTING/WAITING_MANUAL) return; next = orderIndex 最小的 QUEUED 行; if (next==null) { selectedEntryId=null; return; } selectedEntryId=next.entryId; next.state=PLANNING; revision+1; persist; emit PLAN_START_REQUESTED;`。
4. **完成回调**：`entry==EXECUTING && orderId 匹配 && confirmedProduced>=count` → `confirmedDone=confirmedProduced; state=COMPLETED; selectedEntryId=null; revision+1; persist; emit; advanceIfIdle()`；否则拒绝（欠产 `011`/状态不符 `030`）且无副作用。
5. **失败/取消回调**：`onOrderWaitingManual`（仅 `PLANNING`）→ `WAITING_MANUAL`、`paused=true`、`running=false`、`selected=entryId`、不衔接；`onOrderFailed`（`PLANNING/EXECUTING`）→ `FAILED`、`paused=true`、`running=false`、不衔接；`onOrderCancelled`（`QUEUED/PLANNING/EXECUTING`）→ `CANCELLED`、活动行取消时 `paused=true/running=false/selected=null`、不衔接；均先持久化后提交。
6. **恢复清洗**：加载 → 校验 schema/JSON → 文件级失败：保留原文件、空队列 `paused`；行级失败：跳过并记 `025`；去重 entryId（保留首个）；重排 `orderIndex`；活动行多于 1 保留首个；`PLANNING/EXECUTING→WAITING_MANUAL`；`COMPLETED && confirmedDone<count→WAITING_MANUAL`；`confirmedDone=max(0,confirmedDone)`；`selectedEntryId` 无效则 `null`；`running=false; paused=true`；`revision` 保留；`queueId` 保留（缺失则新生成）；**持久化序列化**：字段顺序/类型固定（`queue.v1`），枚举写常量名，pins 按键 `canonical` 排序；`QueuePersistenceModel` 纯函数完成 `模型↔Map` 双向转换与不变量校验；序列化后往返相等（除非法输入被清洗处记 `025`）；损坏原文件在下次成功写入前复制保留。
## 7. 边界表（12 条，逐条测试）
| # | 场景 | 必须行为（错误码） |
|---:|---|---|
| 1 | 空闲无 pin 同目标 3+2 | 合并为 1 行 `count=5`，保留 `entryId`/原位置；`revision+1`；仅一次持久化/事件 |
| 2 | 活动行（PLANNING/EXECUTING）`setCount` | 忽略/`false`+`026`；无 revision、不合并、不打断；行与 count 不变 |
| 3 | 活动行同目标再入队（无 pin） | 追加新 `QUEUED` 行于队尾，不并入活动行、不打断；活动行未结束前不启动新行 |
| 4 | 带 pin / `manualTree` / `pinned=true` 入队 | 必新建行、不与空闲行合并；pins 往返持久化一致；同目标空闲行不被合并 |
| 5 | `COMPLETED` 后自动衔接 | 仅 `COMPLETED` 且 `running&&!paused&&无 WAITING_MANUAL` → 首个 `QUEUED`→`PLANNING`；`selectedEntryId` 更新；无后继则 `null` |
| 6 | `PLANNING` 失败/`WAITING_FOR_SELECTION`/预算/过期 | 行→`WAITING_MANUAL`、保留行与 `confirmedDone`、`paused=true/running=false`；订单 `WAITING`；不自动下一行、不自动重试 |
| 7 | 执行失败/取消 | 行→`FAILED`/`CANCELLED`；保留行、暂停、不自动下一行；下一行保持 `QUEUED` 直到显式启动；终态不可复活 |
| 8 | `WAITING_MANUAL` 确认/移除 | `startEntry`（无其它活动行）→`PLANNING`、`running=true/paused=false`；未确认不自动；移除阻断行不自动恢复，需 `setRunning(true)` 或 `startEntry` |
| 9 | 持久化失败/坏行/坏文件 | 写失败：内存/快照/revision 不变、不迁事件、`025`；坏行跳过保留他行+`025`；整文件损坏保留原文、空队列 `paused`、`025`，下次写前备份 |
| 10 | 重载恢复 | 不持久化 `Plan`/阶段/站点/收据；`PLANNING/EXECUTING`→`WAITING_MANUAL`；恒 `running=false/paused=true`；不自动跑、不重放旧订单；玩家确认后由 P073 用最新快照重算 |
| 11 | 重复/迟到/越序回调 | 同 `orderId` 完成重放不二次 COMPLETED、不二次衔接；旧 `orderId`/越序 → 拒绝无副作用+`030`；欠产完成 → 拒绝+`011` |
| 12 | 并发与令牌 | 同 scope 串行、revision 单调；按 `entryId` 定位、移除后相对顺序不变；`snapshot` 不可变；`cancel` 令牌只抑制自动启动、不丢行、不打断活动行 |
## 8. 施工步骤
1. 建 `autocore.production.queue` 与 `automation.production.queue` 包及 `package-info`；按 C05 §2 对齐全部冻结类型与 `QueueService` 签名（只读引用 API，不复制改形）。
2. 实现纯引擎：`QueueMergePolicy`、`QueueLockPolicy`、`QueueEntryStateMachine`、`QueueAutoAdvance`、`ProductionQueueModel`、`QueuePersistenceModel`、`QueueRecoverySanitizer`（全部无 IO/时钟/随机）。
3. 实现适配层：`QueueStore`（P009 原子写/坏文件保留/备份）、`QueueServiceAdapter`（事务顺序：校验→纯引擎→持久化→提交→事件）、`QueueScopeRegistry`、`QueueEventPublisher`、`QueuePlanningBridge`（调 P064）、`QueueDriverCallbacks`（收 P073 回调）。
4. 写纯测试（4 类）与 R2 `QueueServiceContractTest`（假 P009/假 P064/假驱动/假时钟）；逐条覆盖 §7 与 C05 D01–D05、X04；不改既有测试。
5. 跑 §9；若 P009 无原子写、P073 回调无法提供 `orderId`/`confirmedProduced`，回执 `BLOCKED`（`NEED_CONTRACT_CHANGE`），不另建持久化或第二套状态机。
## 9. 验证命令
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.queue.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.queue.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 纯测试秒级、无 MC/Forge classpath；R2 用假存储/假规划/假驱动，不启客户端、不写真实存档；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。
- 证据：命令、通过数/失败 0、§7 与 C05 D01–D05/X04 映射；真实重启/重登恢复属 P073/实机步骤（按 `04 K10` 记“未实机”），不用无头测试冒充。
## 10. GitHub 交付
- 分支 `pkg/P065-production-queue`；PR 标题 `[P065] 生产队列：追加、改量锁、自动衔接与持久化`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；Conventional Commits（如 `feat(r2-production-queue): add merge lock and auto advance`）；PR 列写集、契约对齐、边界 1–12、测试证据、未解决项；不自行合并、不改 CI/分支保护。
## 11. 红线与回执
- 只写 §3 写集；不改 `api.*`/C05/C04/C01/构建/CI/旧代码/既有测试；不持久化 `Plan`/阶段/站点/收据；不自动重试/跳过失败行/自动撤单；不写世界/机器；不写未决项/备选方案/排期；未覆盖行为 fail closed 并出 `RTS-EXEC-xxx`。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；契约偏差数（目标 0）；API 缺口写 `BLOCKED` + `NEED_CONTRACT_CHANGE` 并停手。
