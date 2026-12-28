# P065 · 生产队列：追加、改量锁、自动衔接与持久化 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS/真实宿主集成待接(P064/P073) · 已合入本地 `rewrite-v2` @ `8161e12d`**（最终clean `pkg/P065-production-queue @ 073f8514`，基b5e479d3、无冲突rebase到07e12ab8；原党参WIP，团队缩减后豆沙接管完成；2026-12-28 总控复核合入；fresh ASCII镜像 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --offline --no-daemon` BUILD SUCCESSFUL3m，**2667 PASSED/0 FAILED = 纯1380 + r2Test1287**（324纯/275 r2套件bad0；P065纯4类21=QueueStateMachine5/QueuePersistence5/QueueAutoAdvance5/QueueMergeLock6，r2 QueueServiceContractTest8全绿；P016全绿）；21路径=纯autocore.production.queue8（package-info/QueueEntryStateMachine/QueueMergePolicy/QueueLockPolicy/ProductionQueueModel/QueueAutoAdvance/QueuePersistenceModel/QueueRecoverySanitizer）+automation.production.queue7（package-info/QueueServiceAdapter/QueueStore/QueueScopeRegistry/QueueEventPublisher/QueuePlanningBridge/QueueDriverCallbacks）+纯测4类21+r2 1类8+交接；0语言/资源；无修改既有/API/C04/C05/C01/P009/P024/P064/P073/build/CI/旧码/他包。**接管整改**：pins集合断言+canonicalPins键排序[coal,torch]；修正测试拼写/harness sink字段；QueueStore真实使用P009 `currentChecksum()` CAS/load/save新checksum/首写null/重载续存/损坏DATA码corrupt+公开recover STORE旧字节；生产无TODO/stub。**接受caveat**：P073真实driver未落盘/未调用QueueDriverCallbacks，回调端口显式orderId绑定+fake驱动已验，缺binding不猜completion，真实机器/收据→队列进度链路待P073/host，未实机BLOCKED；QueuePlanningBridge真实P064公开PlanService/PlanRequest/Plan类型编译消费但r2 fake PlanService；缺context/异常→NO_CONTEXT不造PlanRequest不调P064，仅READY才submit(preview.id)，非READY→等待手动，不缓存不持久不重算不改Plan，真实P064 host注入未实机；真实P009持久测试用真实DataStoreImpl+NioStoreFileOps+@TempDir，无真实存档/多进程压力，Scope仅SOLO/MULTI其他030无IO，CAS并发以P009为准；取消token仅抑本次自动衔接不丢行不中断active；重载恒running=false paused=true不自动恢复不重放，真实重启未实机；无MC/Forge/网络/线程/墙钟/独立reviewer。
- 执行者：豆沙（接手党参被移除后遗留的 clean-base/untracked WIP）；分支/worktree `pkg/P065-production-queue` @ `.agents/worktrees/P065-production-queue`，原基线 `b5e479d3`，已无冲突 rebase 至 `rewrite-v2 @ 07e12ab8`（含 P009 `StoreHandle.currentChecksum` hotfix、P072/P090/P110 等）；提交见 git log/最终回执。
- 写集严格 §3：**20 代码/测试文件 + 本交接 =21 新增文件**，0 修改既有、0 新增语言/资源/API：纯 `autocore.production.queue` 8（package-info/ProductionQueueModel/QueueEntryStateMachine/QueueMergePolicy/QueueLockPolicy/QueueAutoAdvance/QueuePersistenceModel/QueueRecoverySanitizer）；automation `automation.production.queue` 7（package-info/QueueServiceAdapter/QueueStore/QueueScopeRegistry/QueueEventPublisher/QueuePlanningBridge/QueueDriverCallbacks）；纯测4（QueueStateMachine5/QueuePersistence5/QueueAutoAdvance5/QueueMergeLock6 =21 @Test）；r2 `QueueServiceContractTest` 8 @Test；本交接。无改 C05/C04/C01/api.*/P009/P024/P064/P073/build/CI/旧码/他包。

## 1. 接手核对与整改

- WIP 为20个未跟踪文件，原基线 `b5e479d3`；直接保留原 worktree/文件未回滚未删除，rebase 最新 `07e12ab8` 后补齐本交接并修正测试fixture编译/断言问题：
  1. `QueueMergeLockTest` 原断言 `QueueEntry.pins().keySet()` 按插入序 = API 使用 `Map.copyOf`（顺序未定义）导致失败；改为断言 pins 键集合等价，并单独断言 `QueueMergePolicy.canonicalPins` 按键排序 `[test:coal,test:torch]`（持久化排序由 `QueuePersistenceModel` `TreeMap` 保证）。不是放宽生产契约。
  2. `QueueServiceContractTest` 拼写 `h.apapterRevision()` → 实际 Harness `adapterRevision()`；`Harness.sink` 原 `final ... = new RecordingSink()` 后被 constructor 再次赋值导致编译错误，改为 constructor 初始化 `final RecordingSink sink;`。
- 其余 WIP 生产逻辑保留原实现；复跑源码扫描无 TODO/UnsupportedOperation/占位；代码中的 `return null` 为 C05 API 规定“拒绝返回 null/void”路径或纯模型查找空值，非桩。

## 2. 实现摘要（按 C05 冻结类型）

- **纯模型/策略**：
  - `ProductionQueueModel`：`State(queue, orderBindings transient)`、`empty(scope,queueId)` 空队列 `running=false,paused=true,revision=0`；绑定 orderId 仅用于本次 active PLANNING/EXECUTING 不持久化；`entry/replaceAt/entryById`等纯查询；`Outcome(accepted,changed,state,code,reason,event)`。
  - `QueueEntryStateMachine`：入队/改量/移除/启动/运行/回调 reducer；PLANNING/EXECUTING活动行锁026，终态不可复活/越序030，WAITING_MANUAL确认/移除，完成回调要求EXECUTING+orderId匹配+confirmedProduced>=count否则011/030不改状态；进度只单调、不跨行/不回退；失败/取消暂停不自动衔接。
  - `QueueMergePolicy`：仅非pinned、非manualTree、pins空且候选QUEUED同target、非manual、pins空时合并；count溢出拒绝，tags保序去重追加，保留原entryId/orderIndex/state/selected，pins入队 Map.copyOf不可变+canonical排序序列化；非法空key/count/pin拒绝030无副作用。
  - `QueueLockPolicy` 常量/锁判定 026/030；`QueueAutoAdvance` 仅 running&&!paused且无PLANNING/EXECUTING/WAITING_MANUAL时选orderIndex最小QUEUED→PLANNING、selected=entry，仅COMPLETED回调后触发；旧行完成/取消不跳单，paused/stopped/移除阻断行不自动恢复，须显式 setRunning(true)/startEntry。
  - `QueuePersistenceModel`：schema `queue.v1` 字段冻结顺序 `schemaVersion,queueId,scope,selectedEntryId,running,paused,revision,entries[]`，每行全字段；pins序列化TreeMap按键排序，tags保顺序；枚举常量名、严格类型/范围校验，非法schema/字段/重复entryId等拒绝或由sanitizer处理，不缓存Plan/阶段/站点/收据/任务。
  - `QueueRecoverySanitizer`：文件级损坏拒绝不猜；行级坏行跳过保留其他并issues；去重entryId首有效；重排orderIndex；多活动仅首个活动，其余降WAITING_MANUAL；PLANNING/EXECUTING降WAITING_MANUAL；COMPLETED且confirmedDone<count降WAITING_MANUAL；confirmedDone夹>=0；无效selected清null；重载恒running=false/paused=true且revision/queueId保留；不自动启动/重放旧订单。
- **automation**：
  - `QueueStore`：每scope P009 `DataKey(scope,NO_DIMENSION,"queue","queue")` 单 `queue.v1` 记录；真实 `StoreHandle.load` 后读取 `currentChecksum():Optional<String>`（P009 `31f84a32` hotfix已落盘），Record(stored,checksum)；缺失/损坏/不支持scope/不可用区分；load坏DATA-001/002/003/006/007→corrupt保存原字节不覆盖，DATA-010→unsupported030，其他→unavailable；`save(scope,queue,expectedChecksum)` 首写null、后续当前checksum CAS，返回新checksum；写失败QueueStoreException透传dataCode；`recoverCorrupt` 仅公开 `DataStore.recover(...ABANDON_AND_UNBLOCK...)` 隔离旧字节后解锁，不手写文件格式；无手写磁盘路径/旧队列。
  - `QueueServiceAdapter implements QueueService`：同scope经 `QueueScopeRegistry.withScope` 串行，先ensureLoaded；操作先读/校验→纯状态机产新state→`commit`先P009 save成功→替换slot state/checksum/corrupt标记→仅成功publish；写失败025/底码、内存/快照/revision/事件不变；void setRunning/startEntry失败无状态迁移。snapshot缺失scope只读空队列不落盘；unsupported scope拒绝030无IO；corrupt load空paused025，下次写先quarantine复制保留旧字节再首写null。
  - `QueueScopeRegistry` per-scope slot loaded/checksum/corrupt/unavailable/unsupported/state+synchronized串行；`QueueEventPublisher` 无墙钟/随机，事件QUEUE_CHANGED/PLAN_START_REQUESTED（含state副本/scope/entryId）与稳定诊断callback/reject/recovery；`QueueDriverCallbacks` onOrderOpened/Executing/Progress/Completed/WaitingManual/Failed/Cancelled显式orderId绑定，缺binding拒绝030不猜；onOrderCancelled(CancelReport)按partial/recovery/inflight/machineLeftover/outstanding置partial；只调adapter不改队列状态机。
  - `QueuePlanningBridge`：监听持久化 `PLAN_START_REQUESTED`；仅entry为PLANNING且selected匹配才处理；经注入 `PlanRequestProvider.latest(entry,snapshot)`获取真实C04 PlanRequest，缺/异常NO_CONTEXT不造请求不调P064；调真实P064 `PlanService.preview(latest)`，仅READY才 `submit(latest,preview.id())`；非READY(WAITING_FOR_SELECTION/NO_SOLUTION/BUDGET_EXHAUSTED/UNSUPPORTED/STALE等)交sink.onNotExecutable→驱动WAITING_MANUAL，不自动重试；不缓存/不持久化Plan、不重算计划、不改Plan、不改queue。

## 3. 验证

- 定向纯：`rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.queue.*" --offline`：QueueAutoAdvance5 + QueueMergeLock6 + QueuePersistence5 + QueueStateMachine5 = **21/21 PASSED**（修正pins-map不可变遍历断言后 BUILD SUCCESSFUL；4类 XML failure/error=0）。
- 定向 r2：`r2Test --tests "com.gtnhrts.rts.automation.production.queue.*" --offline`：`QueueServiceContractTest` **8/8 PASSED**（真实P009文件Store+reload/CAS/corrupt恢复、真实C05冻结类型、fake P064/驱动/clock）：enqueue合并先persist后events/missing scope只读、active locks+save failure无副作用、completion underproduction/replay/partial cancellation、planning failure WAITING_MANUAL+cancel token只抑本次、corrupt reload空paused+next write quarantine原字节+recover、unsupported scope无store读写、planning bridge READY/failclosed缺context或非READY、real P009 store preserve corrupt bytes+reload+CAS。
- 整树最终验证（rebase `07e12ab8` 后同步完整源码至可写ASCII镜像，`r2Check --offline --no-daemon --console=plain`）：**BUILD SUCCESSFUL in 1m31s exit0**；`rtsPureTest` **324 suites / 1380 tests / 0 fail/error/skip**；`r2Test` **275 suites / 1287 tests / 0 fail/error/skip**；合计 **2667 PASSED / 0 FAILED**。相对main基线2638/0净增29（纯21+r2 8），P016 ArchUnit/源规则/语言全绿；未实机/未打包。

## 4. 缺口/caveat

1. **真实宿主/P073绑定未接**：P073 driver未在本包落盘/未真实调用 QueueDriverCallbacks；适配器暴露显式回调端口+orderId绑定并由测试fake驱动调用，缺binding不猜completion；真实任务执行/机器/收据→队列进度 linkage 待P073/宿主编排。取消/暂停/急停回调接口已纯/契约测试，真实游戏实机未接按 `BLOCKED_MC_TEST_HARNESS`。
2. **真实P064 PlanService未在本包r2测试实例化**：`QueuePlanningBridge` 依赖真实冻结 `PlanService/PlanRequest/Plan` 类型，测试为fake PlanService/P127?实际C04类型。缺PlanRequestProvider.latest上下文/异常/非READY全部NO_CONTEXT/NOT_EXECUTABLE，不造请求、不缓存Plan、不重算；真实P064 PlanService接线需host注入，未实机/未全链验证。
3. **P009恢复语义**：采用已落盘P009 `StoreHandle.currentChecksum()`+`recover(ABANDON_AND_UNBLOCK)`公开API；坏文件隔离依赖P009真实行为，未伪造/未手写格式；真实P009持久化在测试用真实DataStoreImpl/NioStoreFileOps + @TempDir（如WIP test），**无真实游戏存档/服务器/多进程并发**；P009 checksum/恢复API为共享hotfix，已合31f84a32。Scope仅SOLO/MULTICOMPATIBLE（Worker按supports），其他030无IO；跨进程并发由P009 CAS败者025无副作用（未多进程压力实测）。
4. `QueuePlanningBridge` 只根据事件当前 snapshot 调preview/submit，异步/最新P064 snapshot与真实P073建单尚未接；P064 submit在preview后若策略失效由P064负责，bridge不改Plan；真实WAITING_FOR_SELECTION手动重算由玩家startEntry触发由host接。
5. cancel token只抑制本次enqueue后的自动衔接，不丢行/不中断活动行，不自动撤单/跳行；Queue `paused` 持久化；reload强制空paused不自动恢复，planned旧订单不重放；这些均按契约，真实重启/重登实机未做。
6. 无新增语言键/资源（§3无lang），无真实MC/Forge/GL/网络/线程/墙钟/独立reviewer；未打包。纯层未读旧代码/未用Gson/MC（已复核WIP扫描）；仅真实测试文件/生产代码在本包写集。

## 5. 后继步骤

- P073/真实host：实现driver调用 `QueueDriverCallbacks.onOrderOpened/Executing/ConfirmedProgress/Completed/WaitingManual/Failed/Cancelled`，orderId只来自真实P073订单；完成仅凭已确认收据汇总；不重试/不跳单/不撤单。
- P064/P110/P111/P144：host注入PlanRequestProvider.latest（来自最新计划快照，不造/不缓存Plan），消费QueueEventPublisher PLAN_START_REQUESTED；UI只读snapshot并发命令；旧队列只读导入模型。
- P147实机：真实P009根/多进程CAS/坏文件quarantine、实际重启/重登恢复paused不自动跑、cancel token与显式startEntry、真实P064/P073链路。未实机项不得以无头fake替代。
