# P092 · 拆除、依赖复核与修复单

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P092 · 拆除、依赖复核与修复单（deconstruction） |
| 模块 / 源集 | `architect` / `rtsArchitect`（实现）；`src/test`、`src/minecraftTest`（测试） |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-F |
| 前置包 | P084（结构模板/角色/多方块依赖）、P086（安全/保护/占用/依赖）、P091（身份比较/重试/目标复核复用）；契约 P006/C06、C01/C03、C01/C03 的指令与 `InteractionPort` |
| 后继包 | P090（驱动调用）、P103（拆除/修复诊断）、P112（影响清单/确认展示）；`RepairOrder` 交 P089/P091 作为显式新任务，不自动执行 |
| 写集 | 新增 `src/rtsArchitect/java/com/gtnhrts/rts/architect/build/remove/**` 与 §3 测试；共 15 文件 |
| 完成后仓库状态 | 已确认拆除单可执行；影响清单、顺序/附属/库存使用/危险复核、512 截断、不可撤回与 `RepairOrder` 生成可用；不改 API/计划/驱动/安全/放置 |
| 引用不重定义 | `DemolitionOrder`/`DemolitionTarget`/`BlockIdentity`/`RepairOrder`/`RepairCell`/`BuildWorldView`/`ProtectionPolicy`/`Occupancy`/`ToolCapability` 取 P006/C06；`StructureSpec`/`StructurePart`/`StructureRole` 取 P006/P084；统一指令/`InteractionPort` 取 C01/C03；不定义计划、任务、保护、占用、修复类型 |

## 1. 目的与四层边界
- **做什么**：在 `architect.build.remove` 执行已确认的 `DemolitionOrder`：先出只读影响清单（身份、附属件、容器内容/使用状态、来源产线、保护状态），按依赖逆向顺序经 `InteractionPort`/统一指令逐目标拆除并回读；每目标动作前复核身份/保护/维度/区块/危险/工具；连锁/AoE 按 512 截断；已送达拆除不撤回；取消/失败/部分按当前世界 diff 生成 `RepairOrder`。
- **不做什么**：不生成/改写 `BuildPlan` 或 `DemolitionOrder`（P089/P086 提供），不实现保护裁决/依赖图扫描/占用（P086）、结构模板（P084）、放置/替换（P091）、驱动（P090）、诊断/UI（P103/P112）；不自动恢复或回滚已拆方块；不直接操作世界/背包/容器/AE；不写 MM NBT、不模拟右键、不调 MM 内部包；不写团队/服务端/网络；不改 API/build/CI/旧代码。
- **以什么形式**：`DemolitionExecutor` 消费已确认 `DemolitionOrder`、只读 `BuildWorldView`、`ProtectionPolicy`、结构/依赖/库存使用只读视图，产出不可变 `DemolitionReceipt` 与 `RepairOrder`（P006 API）；副作用只经统一指令/`InteractionPort`；不 sleep、不起线程、不占 tick；错误以 C06 码与字段表达。
- **做到什么程度**：`compileRtsArchitectJava` 与 `r2Test` 通过；边界表 9 条逐条有测试；未确认不执行；身份不符 `019`、不撤回 `020`、危险 `021`、跨维 `015`、未加载 `016`、保护 `017/018`、阻塞 `032`；连锁超限截断 512 并出清单；修复单只含 diff、为显式新任务、不自动执行；不重复拆除/不重复扣料/不静默删容器内容。

## 2. 上下文包与接缝
| 接缝 | 本包提供/约束 | 对方职责（不得另写同名类型） |
|---|---|---|
| P084 | 复用 `StructureSpec`/`StructurePart`/`StructureRole` 判断附属/控制器/可选件 | 结构模板、角色与多方块拓扑；不实现成型/维护 |
| P086 | 每次动作前调 `ProtectionPolicy.check` 与显式 `Occupancy`；依赖/安全查询只读 | 保护裁决、占用、被动线/在制品/危险分类、依赖图；`DENY>UNKNOWN>ALLOW` |
| P091 | 复用 `PlaceBlockMatcher`、`PlaceRetryPolicy` 与复核顺序；不复制身份/重试规则 | 放置/替换执行与回执；P092 不调用其执行路径 |
| P041 / P046 | `InteractionDemolitionBridge` 映射拆除请求与回执；不直接写世界 | 统一指令事务/回执、交互动作；拆除副作用由其送达 |
| P090 / P103 / P112 | 按目标回传回执/修复单；影响清单只读输出 | 驱动 tick/暂停/取消；诊断与 UI 确认、清单展示；不得自动重放 |

## 3. 写集（精确，逐文件）
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/build/remove/{package-info,DemolitionExecutor,DemolitionRequest,DemolitionReceipt,DemolitionOutcome,DemolitionReceiptSink,DemolitionImpactList,DemolitionDependencyGate,DemolitionSafetyGate,DemolitionChainPlanner,RepairOrderFactory,InteractionDemolitionBridge}.java
src/test/java/com/gtnhrts/rts/architect/build/remove/{DemolitionRulesTest,RepairOrderTest}.java
src/minecraftTest/java/com/gtnhrts/rts/architect/build/DemolitionTest.java
```
- 共 15 个文件（12 实现 + 3 测试）；禁止修改：`build.gradle.kts`、`src/rtsApi/**`、`src/rtsCore/**`、`src/rtsArchCore/**`、P084/P086/P089/P090/P091/P041/P046 文件、旧 `com.gtnhrts.building.*` 与旧测试、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 契约与类型
- 输入：`DemolitionOrder`（`orderId`/`dimension`/`targets`/`confirmed`）、`DemolitionTarget`（`pos`/`expected`/`reason`）、`BlockIdentity`（`blockId`/`meta`/`machineId`）、`BuildWorldView`、`ProtectionPolicy`/`ProtectionVerdict`、`Occupancy`、`ToolCapability`；同型不同 GT 机型以 `machineId` 区分，无机器型号方可为空。
- 输出：`DemolitionReceipt`（architect 内部）：`orderId`、`dimension`、`target`、`expected`、`observed`、`outcome`、`errorCode`、`attempt`、`revision`、`evidence`、`atTick`；终态 `REMOVED/ALREADY_REMOVED/BLOCKED/FAILED/STALE/SKIPPED`；`RepairOrder`/`RepairCell` 直接取 P006：`expectedNow` 为当前世界身份，`desiredAfter` 为原 `DemolitionTarget.expected`。
- 判定码：跨维 `015`；未加载 `016`；保护 `017/018`；身份不符/被替换/同型不同机/无先例已空 `019`；不可撤回/队列撤销/请求恢复 `020`；脚下/液体/不可破坏/工具与 AoE/耐久/槽位不安全 `021`；未确认/依赖未满足/影响清单不可读/容器使用中未确认/阻塞 `032`；重试耗尽 `034`；计划/基线过期 `035`。
- 常量引用：`MAX_CHAIN_REMOVE=512` 取 P006 `DemolitionOrder`；`MAX_STEP_RETRIES=2`、`STEP_RETRY_BACKOFF_TICKS=20` 取 P006 `BuildDriver`；不新增 `RTS-BLD-*` 码；不定义/不修改 API 类型与公式。

## 5. 实现规格
1. **确认门**：`order.confirmed` 必须为 `true`；否则不发任何副作用，回执 `BLOCKED(032)`，单保持未确认；不默认改成 `true`，确认动作属 P112/P090。
2. **影响清单**：执行前生成本包 `DemolitionImpactList`：每目标身份（`blockId+meta+machineId`）、附属/依赖件（P084 角色）、容器内容与使用状态（只读、只取类型/数量/是否使用，不转储 NBT）、来源产线/被动线（P086 只读）、保护状态（当前 revision）；不可读/未知不按空处理→`032` 阻止该目标，不静默丢内容。
3. **顺序与附属**：按依赖逆向执行——附属/下游先、主体后，控制器最后；每目标前向 P084/P086 只读复核是否仍有未移除的附属/依赖方；仍在或控制器将被先拆→`032` 阻止，不重排世界、不跳过。
4. **逐目标复核**：派发前固定顺序：基线/过期 `035` → 维度 `015` → 区块 `016` → 保护当前 revision `017/018` → 身份全比 `019`（`blockId+meta+machineId`）→ 依赖 `032` → 库存/使用 `032` → 危险/工具 `021`。任一失败只发失败回执，不产生副作用。
5. **危险门**：每次挖掘前重判：目标不在玩家脚下、非液体/不引流、非不可破坏、非被动保护；手持工具/AoE/耐久/槽位经 C03 只读读取并对照 `ToolCapability`（`readOnly=true` 或 `canExecute=false`→`021`）；默认禁 AoE；不安全→`021` 立即停，不继续后续目标；保护类归 `017/018`。
6. **连锁/AoE**：`DemolitionChainPlanner` 以 identity+P084 角色/依赖做确定性扩展；前缀 512 个目标执行，其余截断并随清单/回执给出截断数与剩余；不静默扩围、不越过保护/液体/脚下/不可破坏；每个连锁目标仍走完整逐目标复核，不批量跳过。
7. **不可撤回**：已送达并回读确认的拆除只增不减，永不自动恢复/重放；暂停/取消/失败只停发新动作；队列撤销只撤销标记/虚影、不改世界，遇到恢复请求回 `020`；`ALREADY_REMOVED` 仅当同一 `orderId+target` 有先前已送达回执且回读为空时成立，否则空目标按 `019` 处理，不冒领。
8. **修复单**：取消/失败/部分后，对已送达目标用当前回读构造 diff：`expectedNow=world.blockAt(pos)`、`desiredAfter=原目标身份`，只保留二者不同的格；`RepairOrder(sourceOrderId=orderId, reason=cancel/fail/partial)`，按目标原序、确定性；修复单不执行、不扣料、不自动派发，是需材料/保护/确认的显式新任务（交 P089/P091）；无已送达格或无 diff 不生成；未送达格不进修复单。
9. **回执/重试**：每次尝试恰一条终态回执；无回读不判 `REMOVED`；瞬时失败按 P091 策略重试（≤2、20 tick 由 P090 调度、耗尽 `034`）；`015/016/017/018/019/021/032/035` 不重试；同目标不重复拆除/不重复扣料；回执不改单、不改计划。

## 6. 算法预置
1. **入口流**：确认门 → 影响清单 → 依赖/顺序校验 → 逐目标（复核顺序→危险门→派发→回读→回执）→ 结束/取消/失败 → 生成修复单 diff。
2. **依赖逆向**：以 P084 角色与 P086 依赖 oracle 建有向图，附属→主体、下游→上游、控制器最后；成环/未知依赖→`032` 阻止，不猜顺序；执行中每次复核受影响边。
3. **连锁扩展**：同 identity/角色规则的确定性邻接扩展，按目标原序+固定邻接序；计数达 `MAX_CHAIN_REMOVE=512` 即停并输出截断清单；每个候选先过保护/危险，再入执行队列。
4. **危险快路径**：玩家位置/脚下、手持物/AoE/耐久/槽位、液体/不可破坏/被动保护、容器使用状态；任一命中即回 `021`/`017/018`/`032` 且不派发；每次挖掘前重取，不复用上一格结论。
5. **修复 diff 与证据**：只对已送达集合，读当前世界身份与原 `expected` 比较，生成 `RepairCell`；`sourceOrderId` 必填；不生成“反向拆除/自动放置”动作，不写入 `BuildPlan`；`orderId+target` 为幂等键，已有 `REMOVED` 回执不重发，重试前重走复核；`evidence` 含世界格、身份、首因码与回读结果，不含玩家数据/容器内容/坐标隐私；`atTick` 仅观测。

## 7. 边界表（9 条）
| # | 边界输入 | 必须结果 | 测试 |
|---|---|---|---|
| 1 | `confirmed=false` | 不派发、不拆、不扣料；`032`，保持未确认，不默认 true | `DemolitionRulesTest` |
| 2 | 身份不符/被替换/同型不同 `machineId`/无先例已空 | `019`；不拆、不冒领、不静默成功 | `DemolitionTest` |
| 3 | 保护 `DENY`/`UNKNOWN`，含执行中变更 | 每目标动作前按当前 revision 重查；`017/018` 停 | `DemolitionRulesTest` |
| 4 | 跨维/未加载/基线过期 | `015`/`016`/`035`；不拆、不跳过、不先扣料 | `DemolitionRulesTest` |
| 5 | 脚下/液体/不可破坏/工具/AoE/耐久/槽位不安全 | `021` 立即停；默认禁 AoE；被动保护 `017/018` | `DemolitionTest` |
| 6 | 附属/依赖顺序颠倒或控制器先拆 | `032` 阻止；附属/下游先、控制器最后，不重排世界 | `DemolitionRulesTest` |
| 7 | 容器内容/使用状态/来源产线不可读 | `032`；不静默丢内容、不转储 NBT、不自行转移物品 | `DemolitionTest` |
| 8 | 连锁/AoE 超 512 | 截断 512 并显示剩余清单；不静默扩围；每格重判危险/保护 | `DemolitionRulesTest` |
| 9 | 已送达后取消/失败/部分/队列撤销 | 已拆不撤回、不自动恢复（`020`）；修复单为 `expectedNow→desiredAfter` 显式新任务、不自动执行；未送达格不入单 | `RepairOrderTest` |

## 8. 施工步骤
1. 建 `remove` 包骨架与内部值对象（请求/回执/终态/回执汇/影响清单）；复用 P091 的 `PlaceBlockMatcher`/`PlaceRetryPolicy`，不复制比较/退避规则。
2. 实现 `DemolitionImpactList`、`DemolitionDependencyGate`、`DemolitionSafetyGate` 与 `DemolitionChainPlanner`：只读 P084 角色/P086 依赖与保护，输出清单与顺序校验；脚下/液体/不可破坏/工具/AoE/耐久/槽位与 512 截断，每次目标前重判；不实现扫描/裁决。
4. 实现 `InteractionDemolitionBridge`、`DemolitionExecutor`、`RepairOrderFactory`：确认门、复核、派发、回读、回执、幂等、取消/失败/部分 diff；仅生成修复单，不执行。
5. 写测试：`DemolitionRulesTest`/`RepairOrderTest` 用假视图/假指令覆盖 9 条边界与 diff；`DemolitionTest` 在 MC 兼容环境验证统一指令与回读；再在 `runClient`（GTNH 2.9.3 存档）复核 EBF/Railcraft 多块、容器、管线与保护格，记录版本、存档、步骤与结果。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.build.*" --console=plain
```
- 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档），CI 用 ASCII 路径；期望两条 `BUILD SUCCESSFUL`，`DemolitionTest` 与 `remove.*` 用例全过；实机复核用 `.\gradlew.bat runClient --console=plain` 并记录版本、存档、步骤与结果；无头测试不得标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P092-deconstruction`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-architect): execute demolition with dependency checks and repair orders`；PR 标题 `[P092] 拆除、依赖复核与修复单`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文：15 个新文件、对应 C06 §4.6 与边界 10–15 及 `015/016/017/018/019/020/021/032/034/035`，证据为不自动恢复/不直接写世界/无 NBT 与 MM/无 API/构建/CI/旧代码改动/修复单 diff 测试向量；不合并、不 force push；缺 API/契约→回执 `BLOCKED`，不改契约或包外文件。

## 11. 红线与回执
- 红线：只写 §3 文件；不改 `src/rtsApi/**`、`rtsCore`、`rtsArchCore`、构建/CI/旧代码/其它 docs；不写计划/驱动/保护/放置/布线/MM/捕获；不直接触碰世界/背包/容器/AE/服务端/团队/网络包；不自动恢复已拆、不把队列撤销当世界撤销、不静默删除容器内容、不把未回读当成功；不写悬置项、不做备选取舍、不估算排期。回执（按 04 §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 15 文件；命令与通过数；实机记录；偏离与缺口；未解决项与后继（P090 调度、P103 诊断、P112 确认展示、修复单交 P089/P091）；缺 API/契约时停在 `BLOCKED`，不自行造类型。
