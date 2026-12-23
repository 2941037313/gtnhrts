# P078 · 动态站点选择与多机分派

| 字段 | 值 |
|---|---|
| 包 ID | P078 |
| 名称 | 动态站点选择与多机分派 |
| 模块 | `rtsAutoCore` |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-L |
| 顺序 | 见 `03` |
| 前置包 | P054、P055、P057、P068 |
| 后继影响 | P073、P074、P147 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/dispatch/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/dispatch/**`；lang `automation.dispatch.lang` |
| 完成后仓库状态 | 计划阶段只给候选/偏好；执行时可按实时可用/能力/端口/占用/共墙/并行条件分派；不越出等价约束；改派有证据；无候选时回退/重算 |

## 1. 目的与四层边界

**做什么**：在 `PlanStage` 的候选站点/端口约束内，为执行阶段选择实际站点与并行分派：过滤不可用/能力不符/被占用/端口冲突/维护/成型未知；优先空闲/较近/速度合适/不抢共享端口；支持多台并行、同配方分派、共墙共享组、回退到计划站点/其它候选；记录 `PlanDeviation`（改派原因/前后站点/时间）；无候选返回等待/重算，不硬选。

**不做什么**：不修改计划中的配方/材料/批数/共享端口约束；不越过权限/保护/领地；不选未确认/未知站点；不抢占已占用/在制；不凭空创建站点；不执行动作；不写团队/服务端；不读世界（用 P054/P055 快照）；不把“计划建议”当锁定。

**以什么形式**：纯 `SiteDispatcher`：输入 `PlanStage`/`StationSnapshot`/`PortTopology`/`PortClaim`（P068）/策略（距离/速度/偏好/预算）；输出 `Assignment(station, ports, batchCount, deviation, reason)` 或 `NoAssignment(waiting/replan)`；多机并行按批数/容量/共享端口；确定 tie-break；无副作用；`PlanStage.preferredStation` 仅作偏好（除非 `BOUND_STATION`/产线绑定）。**做到什么程度**：候选过滤/多机/共享/回退/改派证据/稳定排序；预算/取消；不可用/占用/未知不选；不重复占用共享端口；`BOUND_STATION` 只允许绑定站；无候选不乱选。

## 2. 上下文与接口

- `C04`（PlanStage/Station/Capability/PortTopology/PortClaim/preferredStation/BOUND_STATION）、`C05`（共享端口/占用/多机/执行）、`C03`（快照）、`C02`（预留）；`P054` 站点、`P055` 端口、`P057` 规划、`P068` 占用、`P073` 驱动、`P074` 诊断。
- 输入：`DispatchRequest(stage, stations, topology, claims, policy, cancel)`；`DispatchPolicy(allowSubstituteStations, preferDistance, preferSpeed, maxParallel, protectSharedOutputs, budgets)`；`DispatchResult(assignments, waitingReason, deviations, diagnostics)`。
- 过滤：站点存在/同维度/加载/成型/维护/能力/电路/电压/温度/洁净；`preferredStation` 优先但不锁；`BOUND_STATION` 只能绑定站；`allowSubstituteStations=false` 只能偏好站；共享端口需 `PortClaim` 可用/容量；被占用/在制不能抢；未知/未确认不选（除非明确策略且执行前复核）。
- 并行：同配方多台（若允许）/不同批；批数按 P058 槽位/容量；共享输入可合并/串行由 P068；共享输出不并行到归属不明；共享能源不串行；多台共墙不因相邻强制串行；不把同一物理端口容量乘机器数。
- 改派：计划站点不可用/占用/能力变化 → 选等价候选；`PlanDeviation(from,to,reasonCode,tick)`；原因：UNAVAILABLE/OCCUPIED/CAPABILITY/PORT/BOUND/UNKNOWN/OTHER；P074 记录；不改变计划配方/批数/材料；若候选都不满足 → `NoAssignment(WAIT_OCCUPIED|WAIT_PORT|NEED_REPLAN|BLOCKED)`，不强行用。
- 顺序/确定：优先级 = 绑定/偏好 > 能力匹配 > 空闲/端口可用 > 距离/速度 > stationId 稳定；同输入/快照稳定；不随机/不墙钟。
- 预算/取消：候选多/端口组合按预算；取消返回无副作用；超预算不当作无候选；未算完标 `BUDGET`。
- 与 P068 分工：P078 选站/分配候选；P068 维护真实占用/共享组调度/claim；P078 不写 claim/P068 不做候选评分。P078 输出给 P073/P068 复核后占用。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 偏好站不可用 | 等价候选；不强行；记录 deviation |
| 2 | 绑定站不可用 | 不选其它；等待/重算；不越界 |
| 3 | 站点能力/成型/维护不符 | 过滤；不选；诊断 |
| 4 | 共享端口被占/容量不足 | 不抢；等待/串行/回退；不乘容量 |
| 5 | 多台并行 | 按批数/容量/共享条件；不重复占同一端口 |
| 6 | 共享输出归属不明 | 不并行；等归属/串行 |
| 7 | 共墙独立端口 | 不强制串行；各自分派 |
| 8 | 无候选 | 返回等待/需重算/阻塞；不硬选 |
| 9 | 快照/占用变化 | 重新选择；旧分配失效；不按旧数据执行 |
| 10 | 预算/取消 | 未算完/取消；无副作用；不当作无候选 |
| 11 | 同分/同候选 | 稳定 tie-break；可复现 |
| 12 | 未确认/未知站点 | 默认不选；策略允许也要执行前复核 |

## 4. 验证与交付

- 纯测试：候选/偏好/绑定/能力/占用/共享/并行/回退/未知/预算/取消/稳定/改派证据；不依赖 MC。
- 实机：多台/共墙/共享输入输出/占用；与 P073/P068 联调；记录未实机项。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.production.dispatch.*" --console=plain
```
- GitHub 交付：分支 `pkg/P078-machine-dispatch`；PR `[P078] 动态站点与多机分派`；标签 `r2` `wave-3` `priority-p1` `module-automation`；不改 API/build/CI/旧代码；不写团队/服务端；缺 API 写 BLOCKED。回执：过滤/并行/回退/改派/测试/未实机、与 P068 边界。
