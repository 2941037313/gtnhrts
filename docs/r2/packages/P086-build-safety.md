# P086 · 保护、占用、在制品、危险与依赖排序

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P086 · 保护、占用、在制品、危险与依赖排序 |
| 模块 / 源集 | `architect`：`rtsArchCore`（`archcore.safety.*` 纯规则）；零 MC/Forge/GT/旧代码；外部事实只经 API 与端口 |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-C |
| 前置包 | P025（`PermissionService`/`PlayerCheck`/`Capabilities`/`RTS-PERM-*`/`RTS-CORE-015`）、P031（`StorageService`/`StorageSnapshot`/`Confidence`，容器事实）、P047（`api.build.ProtectionPolicy` 被动/被动线来源 + 工作区/名单语义）、P081（`PlacementPlan`/依赖排序与 `OccupancyView`/`ProtectionOracle` 消费本包）；后继 P089/P090/P091/P092/P096–P098/P103/P111 |
| 写集 | `src/rtsArchCore/java/com/gtnhrts/rts/archcore/safety/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/safety/**` |
| 完成后仓库状态 | `SafetyPolicy implements ProtectionPolicy` 六来源合成（`DENY>UNKNOWN>ALLOW`、未知拒绝、默认保护既有建筑/被动线/在制品）；`ScopeGuard` 工作区/名单=自动化范围非保护；`OccupancyLedger` 仅显式占用；`WorkInProgressGuard`；`DemolitionRiskAssessor`/`ToolGuard`；`DependencyPlanner`；纯可测、无 I/O |
| 引用不重定义 | `ProtectionPolicy`/`ProtectionVerdict`/`ProtectionDecision`/`ProtectionSource`/`Occupancy`/`OccupancyKind`/`BlockIdentity`/`DemolitionTarget`/`DemolitionOrder`/`RepairCell`/`RepairOrder`/`BuildStep`/`BuildPlan`/`GridPos`/`MAX_CHAIN_REMOVE=512`（C06/P006）；`PermissionService`/`PlayerCheck`/`Capabilities`（P025）；`StorageService`/`StorageSnapshot`/`Confidence`（C02/P031）；P047 `PolicyEvaluator`/`PolicyVerdict`/`RTS-POL-*`（经端口/来源，不 import `autocore`/`automation`）；工作区/名单/被动线规则归 P047，占用/保护/依赖规则归本包 |

## 1. 目的与四层边界
**做什么**：在 `archcore.safety.*` 实现施工安全纯规则：① `SafetyPolicy implements ProtectionPolicy`：合成六来源（PASSIVE/PASSIVE_LINE/IN_PROGRESS/CLAIM/SERVER_EVENT/SPAWN）+ 既有建筑/不可替换方块默认保护，`DENY>UNKNOWN>ALLOW`、未知拒绝、每次按 revision 现算；② `ScopeGuard`：工作区/白名单/黑名单/方向限制判自动化范围，**不是保护**；③ `OccupancyLedger`：仅显式占用；④ `WorkInProgressGuard`：在制品/运行中机器/非空容器/在途施工；⑤ `DemolitionRiskAssessor`+`ToolGuard`：拆前影响清单、身份复核、连锁/AoE/脚下/液体/不可破坏、不可撤回与修复要求；⑥ `DependencyPlanner`：施工自下而上/控制器后置、拆除反向拓扑/附属件先拆、环拒绝、512 截断；⑦ P025 `build.modify` 权限；诊断字段。
**不做什么**：不读 MC 世界/容器/GT 控制器/文件，不写世界/容器/库存、不点击/不开窗/不模拟右键、不停止/启动机器、不拆除/不放置/不回滚（执行归 P091/P092）；不持久化保护/名单/工作区（P047/P009）；不定义别名；不生成 `RepairOrder`（P092 生成，本包给 `repairRequired`/不可撤回要求）；不做计划/生产/布线路由；不改 API/build/CI/旧代码；无团队/服务端。
**以什么形式**：不可变 record/枚举 + 无状态规则 + 实例化 `SafetyPolicy`/`OccupancyLedger`；外部事实经端口注入（`ProtectionSourceProvider`、`BuildScopePort`、`ContainerFactsSource`、`WorkFactsSource`）；集合 `copyOf`；无 I/O、无静态可变状态、无 MC；时间/修订由调用方传入，诊断走 `DiagnosticSink` 端口字段与 `messageKey`。
**做到什么程度**：`compileRtsArchCoreJava` 通过；`ProtectionPolicyTest`/`ScopeGuardTest`/`OccupancyLedgerTest`/`WorkInProgressTest`/`DemolitionRiskTest`/`DemolitionRepairTest`/`ToolGuardTest`/`DependencyOrderTest` 覆盖边界表 10 行；`DENY>UNKNOWN>ALLOW`、未知拒绝、工作区非保护、默认保护、不猜占用、不可撤回全部正反例；P089/P091/P092 零重写规则直接调用。

## 2. 上下文与接缝
- 契约：C06 §4.5（保护/占用：`ProtectionPolicy` 唯一裁决、六来源、`DENY>UNKNOWN>ALLOW`、计划/派发/每次副作用前按当前 revision 重查、变化即停、工作区与仓储白黑名单非保护、仅显式占用、默认保护已有建筑/被动线/在制品）、§4.6（拆前影响清单/确认、`BlockIdentity=(blockId,meta,machineId)`、019/020/021、已送达不可撤回、取消/失败/部分→`RepairOrder`、队列撤销≠世界撤销、连锁 512、默认禁 AoE、每次挖掘前重判、不拆脚下/液体/不可破坏/被动保护）、§4.10（512 等常量）、§5（017/018/019/020/021/007/032）、§6 边界 12–15/11/13；C02（未知≠空/非确认）；C01/C07（`build.modify`、`RTS-CORE-015`）；C10 §1（`rtsArchCore` 仅 `rtsApi`/`rtsCore`，不 import automation/architect/main）。
- 上游：P047 语义与 `PassiveProtectionPolicy`（作为 `ProtectionPolicy` 来源注入）；P031 容器/使用状态与 `StorageService`（未知只读、`Confidence`）；P025 `PermissionService`；P081 `BlueprintDiffer`/`PlacementPlan`（依赖/层序与占用视图；显式 `Occupancy` 由 P089/P091 声明入账）；P029 世界事实由 P089/P091/P092 适配注入；P089/P091/P092 装配端口并每步重查。
- 下游：P081 `BlueprintDiffer` 以 `ProtectionOracle`/`OccupancyView` 消费本包（`SafetyPolicy`/`OccupancyLedger.snapshot(revision)`）；P089 阶段/依赖/占用/保护预检；P090 派发前；P091 每次放置/替换前；P092 拆除影响/依赖/修复；P096–P098 避让/占用；P103 诊断；P111 只读。
- 不读旧保护/拆除实现或研究长文；不改 P047/P031/P025/P081/P089–P092、`api.*`、build/CI/旧代码。

## 3. 精确写集
```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/safety/
  package-info.java SafetyCodes.java SafetyAction.java SafetyRequest.java SafetyVerdict.java SafetyPolicy.java
  ProtectionSourceProvider.java SpawnRegion.java ClaimFacts.java ServerEventFacts.java BuildScopePort.java
  ScopeRequest.java ScopeVerdict.java ScopeGuard.java OccupancyEntry.java OccupancyConflict.java OccupancyLedger.java
  WorkFacts.java WorkFactsSource.java WorkInProgressGuard.java ContainerFacts.java ContainerFactsSource.java
  DemolitionImpact.java DemolitionRisk.java DemolitionRiskAssessor.java ToolFacts.java ToolGuard.java
  DependencyNode.java DependencyOrder.java DependencyPlanner.java SafetyDiagnostics.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/safety/
  ProtectionPolicyTest.java ScopeGuardTest.java OccupancyLedgerTest.java WorkInProgressTest.java
  DemolitionRiskTest.java DemolitionRepairTest.java ToolGuardTest.java DependencyOrderTest.java
```
**禁止**：不改 `archcore.blueprint.*`/`archcore.structure.*`（P079–P085）、`autocore.policy.*`/`automation.storage.policy.*`（P047）、`core.perm.*`（P025）、`api.*`；不 import `rtsAutoCore`/`rtsAutomation`/`rtsArchitect`/`main`/旧代码；不写世界/网络/文件；不新增 `RTS-BLD-*` 码；不写团队/服务端。

## 4. 契约与类型
- **直接使用**：`ProtectionPolicy.check(GridPos, String action, long revision)`、`ProtectionVerdict(decision, source, reason)`、`ProtectionDecision{ALLOW,DENY,UNKNOWN}`、`ProtectionSource{PASSIVE,CLAIM,SERVER_EVENT,SPAWN,IN_PROGRESS,PASSIVE_LINE}`、`Occupancy(GridPos, OccupancyKind, ownerId, revision)`、`OccupancyKind{PROJECTION,BUILD_JOB,DEMOLITION,PLAYER_CLAIM,PASSIVE_LINE}`、`BlockIdentity(blockId, meta, machineId)`、`DemolitionTarget`/`DemolitionOrder(confirmed)`、`RepairCell`/`RepairOrder`、`BuildStep.dependsOn/atomic`、`GridPos`、C06 `MAX_CHAIN_REMOVE=512`；P025 `PermissionService`/`PlayerCheck`/`Capabilities.build.modify`；C02/P031 `StorageSnapshot`/`Confidence`（经 `ContainerFactsSource`）。
- **动作/请求/结论**：`SafetyAction{PLACE, REPLACE, CONFIGURE, REMOVE, DEMOLISH, WIRE, CANCEL}`；`SafetyRequest(actor, origin, scope, dimension, worldRevision, action, target, expectedIdentity)`；`SafetyVerdict(decision, source, code, messageKey, detail, conflicts, checkedRevision)`；`code` 只用 C06/P025 既有码，`messageKey` 交 UI，`detail` 不含敏感数据。
- **`SafetyPolicy implements ProtectionPolicy`**：注入 `List<ProtectionSourceProvider>`（P047 `PassiveProtectionPolicy` 为 PASSIVE/PASSIVE_LINE 来源）、既有建筑/不可替换方块保护、`WorkInProgressGuard`；`check(pos, action, revision)`：任一 DENY→DENY；否则任一 UNKNOWN→UNKNOWN（`018`）；否则 ALLOW；DENY 源优先并聚合全部 blocker 证据；工作区/名单不参与保护合成；无副作用、每次现算、不跨 revision 缓存。
- **`ProtectionSourceProvider`**：`ProtectionVerdict check(GridPos, SafetyAction, long revision)`；映射：PASSIVE/PASSIVE_LINE（P047 注入）；CLAIM（`ClaimFacts`：provider 未装→不构成保护；已装但读不到/范围未知→UNKNOWN）；SERVER_EVENT（未登记事件→ALLOW；provider 故障→UNKNOWN）；SPAWN（`SpawnRegion`：已知区域内 DENY、外 ALLOW；区域不可读→UNKNOWN）；IN_PROGRESS（WIP）；未知动作→UNKNOWN。
- **`WorkInProgressGuard`**：`WorkFacts(target, state ∈ {IDLE_EMPTY, RUNNING, HAS_CONTENTS, HAS_ENERGY, ACTIVE_PROCESS, UNKNOWN}, observedRevision, source)`；`RUNNING/HAS_CONTENTS/HAS_ENERGY/ACTIVE_PROCESS`→DENY `IN_PROGRESS`（`017`）；`IDLE_EMPTY` 且 revision 匹配→ALLOW；`UNKNOWN`/陈旧→UNKNOWN（`018`）；不因相邻推断；无 TE/无容器≠空；不停止机器、不读/清库存。
- **`ContainerFacts`**（P031/P029 经端口）：`(present, contentsKnown, empty, inUse, activeProcess, confidence, observedRevision)`；`UNKNOWN`/`confidence` 非确认→拆除风险未决；`empty=false`→影响清单列内容并需确认；未知不当空；不抽空/不销毁内容/废液（ADR-19）。
- **`OccupancyLedger`**：`declare(Occupancy)`/`release(ownerId, positions, revision)`/`snapshot(revision)`/`conflicts(pos, ownerId, kind, revision)`/`recover(List<Occupancy>)`；仅显式声明；`PROJECTION` 不阻塞（只读虚影）；`BUILD_JOB`/`DEMOLITION` 同格异 owner 互斥；`PLAYER_CLAIM`/`PASSIVE_LINE` 转保护 DENY 不作放行；同 owner 同 kind 幂等；不自动覆盖/清理；陈旧/未刷新→`032`；不因相邻猜占用。
- **`ScopeGuard`**：`BuildScopePort.check(ScopeRequest)` 由 P047/P031 适配注入；语义：无工作区=不受限；有工作区=须落任一内；黑名单/更严方向胜；未命中白名单→DENY；工作区/白名单**不放行**被动保护；`DENY`/`UNKNOWN`→`032 BUILD_BLOCKED`（`RTS-POL-*` 作诊断透传），**不映射 017/018**；保护先于范围，独立评估。
- **`ToolGuard`**：`ToolFacts(toolKind, heldItemId, aoe, durabilityRemaining, slotCapacity, range, energy, energySufficient, canBreak, target, playerFeet, playerHead)`；默认禁 AoE；`canBreak=false`/液体/脚下/超距/耐久/槽位/能量不足/AoE→`021`；`DemolitionTarget.expected` 与当前 `BlockIdentity` 全比（`blockId+meta+machineId`）→不符 `019`（STALE，不拆）；同型不同 GT 机型必须区分；每次挖掘前重判，不缓存、不自动换工具、不模拟右键。
- **`DemolitionRiskAssessor`**：输入 `DemolitionOrder`+targets+当前保护/占用/WIP/容器/依赖/工具事实；输出 `DemolitionImpact(orderId, dimension, targets, attachments, containers, usages, sourceLines, protections, dependents, risks, repairRequired, stale, blockers)`；`confirmed=false`→`020` 不执行；影响清单未完成/内容未知/占用未确认→`032` 阻塞不拆；保护→`017`/`018`；连锁/区域按 identity 泛洪 ≤512，超限截断并显示清单（`007`+需确认，不静默丢）；已发生拆除/部分/取消→`repairRequired=true`、`irreversible=true`；本包不生成 `RepairOrder`（P092 按 diff 显式新任务、材料/保护/确认），不自动回滚。
- **`DependencyPlanner`**：`DependencyNode(cell, role, phase, dependsOn)`；构造顺序：底座/低层→外壳→线圈/仓口→控制器→配置/布线（`PLACE` phase 0..4，`VERIFY` 最后）；拆除顺序：布线/配置/附属件→控制器→仓口/线圈→外壳（自上而下）→底座；稳定 tie-break `(phase, y, x, z)`；`dependsOn` 只引用已存在节点；环/重复/未知依赖→`032` 拒绝、零部分执行；`atomic` 成员同 phase；只对拆除链允许 512 截断并显式列出；不重排 P081 `BuildStep` 语义、不改 `planHash`。
- **权限/错误码**：`SafetyPolicy`/`ScopeGuard`/`DemolitionRiskAssessor` 入口先经 P025 `PermissionService.checkPlayer(PlayerCheck(playerId, scope, "build.modify", origin))`；拒绝→`RTS-CORE-015`（附 `RTS-PERM-*`/`messageKey`），无状态改动；不自定义角色/团队/服务端权限。复用 C06 `017/018/019/020/021/032/007/015/016`、P025 `RTS-CORE-015`/`RTS-PERM-*`、P047 `RTS-POL-*`（诊断透传）；本包不新增 `RTS-BLD-*`、不定义 `RTS-SAFE-*`；文案不进判断。

## 5. 实现规格
- **评估顺序**：① 权限（P025）→ ② 维度/加载/修订新鲜度（`015`/`016`/UNKNOWN）→ ③ 目标身份与预期（`019`）→ ④ 保护（六来源+既有建筑+WIP，`DENY>UNKNOWN>ALLOW`）→ ⑤ 占用（显式 ledger，冲突 `032`）→ ⑥ 范围（工作区/名单，`032`，非保护）→ ⑦ 工具/连锁/AoE/危险（`021`/`020`/`007`）→ ⑧ 依赖（`032`）→ 通过；任一步 DENY/UNKNOWN/拒绝立即返回，不继续后续、不部分放行。
- **重查**：计划、派发、每次副作用前按当前 revision 重新调用 `check`/`ScopeGuard`/`OccupancyLedger`/`WorkInProgressGuard`/`ToolGuard`；禁止复用旧 verdict；保护/占用/范围变化→立即 BLOCKER/停止；暂停/取消只停发新动作，不撤销已发生动作；已发生拆除→修复单；未知→拒绝。
- **默认保护/既有建筑**：目标格已有非空气且非 `isReplaceable` 方块→`PASSIVE` DENY `017`；仅当请求为 `REPLACE` 且携显式确认的替换计划/链路、保护检查通过时才放行；工作区/白名单不能放行；空气/可替换方块可放行；液体另按 `021` 不拆；既有建筑/被动线/在制品默认保护。
- **占用/在制品**：只从显式声明/事实；未知不当空闲、陈旧 revision 不当当前；不因相邻机器/箱子推断；不自动清占用；owner 完成/取消/失败时由 P091/P092 释放；ledger 仅内存，重启由 P081/活动任务显式 `recover`；无活动证据不猜。
- **拆除**：影响清单先出后确认；`confirmed=false` 不执行；`BlockIdentity` 全比（含 machineId）；附件（线缆/管道/仓/浇筑口/覆盖板等）与依赖先于父块；容器内容/使用状态未知→阻塞；非空→列明并确认，不抽空/不销毁；被动线/被动保护/在制品→拒绝；连锁泛洪 512；不拆脚下/液体/不可破坏/AoE；每次挖掘前重判工具；不可撤回；部分/取消→`repairRequired`；队列撤销只撤标记/虚影、非世界撤销。
- **依赖**：环/重复/未知依赖→`032`；确定排序；不改变 P081 `planHash`/步骤语义；`dependsOn` 必须小于 index（P081/P089 保证，本包复核）；`atomic` 组整体成功/失败由 P091 执行，本包只校验顺序与依赖。
- **诊断/线程**：`SafetyDiagnostics` 经 P010 端口：`code/action/dimension/revision/source/occupancyKind/ownerRef(不透明)/counts`；坐标/内容按 P010 脱敏，不含容器内容/玩家数据；`messageKey` 交 UI；`OccupancyLedger` 单线程或同步；规则对象无状态、可并发只读；缓存/结论由调用方持有并按 revision 失效。

## 6. 算法预置
- **保护合成**：`DENY > UNKNOWN > ALLOW`；六来源 + 既有建筑默认保护；provider 缺失（未安装/未配置）≠故障：未装 claim 模组不构成保护，已装但读不到/范围未知→UNKNOWN；未知动作→UNKNOWN；每次按 revision 现算；工作区/名单不参与；保护变化即停。
- **占用**：显式声明；`PROJECTION` 不阻塞；`BUILD_JOB`/`DEMOLITION` 互斥；`PLAYER_CLAIM`/`PASSIVE_LINE` 归保护；同 owner 幂等；陈旧/未刷新→`032`；`recover` 仅显式；不猜、不自动清理。
- **在制品**：运行/非空/能量/流程→`017 IN_PROGRESS`；未知/陈旧→`018`；空且刷新→ALLOW；不猜、不停止、不清空；已有建筑默认 `PASSIVE`。
- **拆除/依赖**：影响清单→确认→逐目标身份/保护/占用/工具复核→按依赖顺序执行→失败/取消生成修复要求；连锁 ≤512，超限截断+清单+确认；build：自下而上、控制器后置；demolish：反向拓扑、附属件先、控制器先于结构、底座最后；环→`032`；稳定 tie-break `(phase, y, x, z)`。
- **权限/未知**：`build.modify`；拒绝 `RTS-CORE-015`；未知一律拒绝；不以工作区/白名单/保护缺失当放行；不以相邻/缓存/推测当事实。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 被动保护/被动线区域内放/拆/配；工作区/白名单试图放行 | `DENY` `PASSIVE`/`PASSIVE_LINE`；工作区/白名单不能放行；区域外按其他来源 | 017 |
| 2 | 未知保护/provider 故障/未知动作/保护范围读不到 | `UNKNOWN` 按拒绝；不缓存放行；不把“没查到”当 ALLOW | 018 |
| 3 | 既有建筑/不可替换方块；显式 REPLACE | 默认 `PASSIVE` DENY；仅显式 REPLACE+确认+保护通过才放行；空气/可替换可放行 | 017 |
| 4 | 六来源合成与保护变更：ALLOW+DENY、DENY+UNKNOWN、仅 UNKNOWN、revision 变化 | DENY 胜；次 UNKNOWN；仅 UNKNOWN→UNKNOWN；revision 变化后重查立即生效 | 017/018 |
| 5 | 工作区外/黑名单/未命中白名单/无工作区/名单 UNKNOWN | 范围拒绝→`032`（非保护）；无工作区不受限；名单 UNKNOWN 拒绝；被动保护优先于范围 | 032、POL-* |
| 6 | 占用：显式声明、PROJECTION 同格、异 owner BUILD_JOB/DEMOLITION、陈旧/相邻 | 显式才生效；PROJECTION 不阻塞；异 owner 冲突→`032`；陈旧→`032`；不因相邻/缓存猜占用 | 032 |
| 7 | 在制品：运行/非空/能量/流程、未知/陈旧、空且刷新、相邻机器 | 运行/非空/能量/流程→`017`；未知/陈旧→`018`；空且刷新→ALLOW；不停止/不清空/不推断 | 017/018 |
| 8 | 拆除：未确认、身份不符/同型不同机、容器非空/未知、保护、依赖未清 | 未确认→`020`；身份不符→`019` 不拆；容器非空列清单确认、未知→`032` 阻塞、不抽空；保护→`017/018`；依赖未清→`032` | 019/020/032/017/018 |
| 9 | 连锁/AoE/工具：>512、默认 AoE、脚下/液体/不可破坏/耐久/槽位/能量 | >512 截断+显示清单+确认（`007`）；默认禁 AoE；不安全→`021`；每次挖掘前重判；不自动换工具/不模拟右键 | 007/021 |
| 10 | 依赖：构建自下而上/控制器后置；拆除反向/附属件先/底座最后；环/重复/未知依赖 | 按顺序执行；环/重复/未知依赖→`032` 拒绝、零部分执行；不改变 `planHash`/步骤语义 | 032 |

## 8. 施工步骤与验证命令
1. 核对 C06 保护/占用/拆除类型与常量、P047 注入面（`ProtectionPolicy`、`RTS-POL-*`、工作区/名单语义）、P031 `StorageSnapshot`/`Confidence`、P025 权限、P081 `PlacementPlan`/`OccupancyView` 消费面（显式 `Occupancy` 由 P089/P091 声明）；缺则 `BLOCKED`（不另造保护/占用/权限模型）；写纯模型与端口：`SafetyCodes`/`SafetyAction`/`SafetyRequest`/`SafetyVerdict`、`ProtectionSourceProvider`/`SpawnRegion`/`ClaimFacts`/`ServerEventFacts`、`BuildScopePort`/`ScopeRequest`/`ScopeVerdict`、`WorkFacts`/`WorkFactsSource`/`ContainerFacts`/`ContainerFactsSource`、`OccupancyEntry`/`OccupancyConflict`、`DemolitionImpact`/`DemolitionRisk`、`ToolFacts`、`DependencyNode`/`DependencyOrder`。
2. 写规则：`SafetyPolicy`（六来源+默认保护+优先级）、`ScopeGuard`、`OccupancyLedger`、`WorkInProgressGuard`、`ToolGuard`、`DemolitionRiskAssessor`、`DependencyPlanner`、`SafetyDiagnostics`；冻结评估顺序/重查/未知拒绝/512/环/不可撤回。
3. 写纯测试（8 类）覆盖边界表 10 行 + 默认保护/工作区非保护/未知拒绝/不猜占用/修复要求；`ProtectionPolicyTest`、`DemolitionRepairTest` 为 C06 §7 冻结名；纯 `rtsPureTest`。
4. 运行验证：
```powershell
.\gradlew.bat compileRtsArchCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.safety.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：`compileRtsArchCoreJava` 为 `BUILD SUCCESSFUL`；纯测试全通过；本包无实机面（世界/容器/GT/拆除实机由 P091/P092/P147 另记），不把无头测试写成实机通过。
## 9. GitHub 交付
- 分支 `pkg/P086-build-safety`；提交 `feat(r2-archcore): add build protection, occupancy, demolition risk and dependency order`、`test(r2-archcore): cover six protection sources, WIP, chain truncation and dependency cycles`；PR `[P086] 保护、占用、在制品、危险与依赖排序`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04` §5.2：写集、规则/优先级/边界证据、无 I/O/无 MC/无 automation import 证据、与 P047/P031/P025/P081/P089–P092 接缝；不合并、不 force push；缺口→回执。
## 10. 红线与回执
- 红线：只写 §3；不读世界/容器/GT、不写世界/库存/文件、不停止/启动机器、不拆/不放置/不回滚（执行归 P091/P092）；不把工作区/名单当保护；不把未知当 ALLOW/空/空闲；不因相邻猜占用；不把已发生拆除当可撤回/已回滚；不自动抽空/销毁容器/废液；不默认 AoE；不改 P047/P031/P025/P081/API/build/CI/旧代码；不 import automation/architect/main/旧代码；不新增 `RTS-BLD-*`（复用）；不写团队/服务端；无 占位/两方案/工期。
- **CONTRACT-GAP**：① P047 `PolicyEvaluator`/`PassiveProtectionPolicy` 在 `rtsAutoCore`/`rtsAutomation`，`rtsArchCore` 不能 import（C10 §1）；P086 以 `ProtectionPolicy`/`ProtectionSourceProvider`/`BuildScopePort` 端口消费，装配在 `rtsArchitect`（P089/P091/P092）完成；若无法注入则 `BLOCKED`。② `CLAIM`/`SERVER_EVENT`/`SPAWN` 无独立 provider 落盘在 P086 依赖内；P086 冻结“未装/未配置=不构成保护；已装但读不到=UNKNOWN”语义，P089 装配时注入空实现须在回执记录，不由 P086 读世界猜。③ 拆除 512 截断与 `007` 的对应未在 C06 错误表逐条点名；P086 用 `007` 警告+清单+需确认，超限不静默丢，如总控另定以修约为准。④ `RepairOrder` 生成归 P092；P086 只产出 `repairRequired`/`irreversible` 与要求；`DemolitionRepairTest` 覆盖不可撤回/必须修复规则，不生成文件。
- 回执（`04` §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；变更文件清单；命令与通过数；边界表 10 行证据；未实机项（实机由 P091/P092/P147）；偏离/缺口如上；后继入口：`SafetyPolicy`/`ScopeGuard`/`OccupancyLedger`/`WorkInProgressGuard`/`DemolitionRiskAssessor`/`ToolGuard`/`DependencyPlanner`，P089/P091/P092 每次派发/动作前重查，不得把旧结论当当前事实。
