# P055 · 多方块结构、共享端口与能源/流体端口拓扑

| 字段 | 值 |
|---|---|
| 包 ID | P055 |
| 名称 | 多方块结构、共享端口与能源/流体端口拓扑 |
| 模块 | `rtsAutoCore` + `rtsAutomation` |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-B |
| 顺序 | 见 `03` |
| 前置包 | P029、P038、P054 |
| 后继影响 | P057、P068、P078、P085 |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/machine/topology/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/machine/topology/**`；纯/MC 测试；lang `automation.machine.topology.lang` |
| 完成后仓库状态 | 物理端口/所有者/容量/类型/共享组显式；不凭相邻/共墙推断共享；共享只算一次；未知标记；规划/分派/收料可消费 |

## 1. 目的与四层边界

**做什么**：建立多方块/机器物理端口拓扑：输入/输出总线、流体仓/输入仓/输出仓、能源仓、维护仓、激光/特殊端口；记录每个端口位置/类型/容量/所有者（哪些控制器可访问）/外部连接（箱/罐/管道）/当前占用；显式 `SharedPortGroup`（共享输入/输出/能源）；供规划/分派/共享调度/收料使用。**不做什么**：不凭相邻/共墙猜测共享（P085/绑定确认）；不读容器内容（P031/P038）；不规划/不执行/不占端口（P068）；不把共享能源串行；不写机器/不加载；不写团队/服务端。

**以什么形式**：纯 `autocore.machine.topology`（PortRef/SharedPortGroup/PortTopology/端口容量/冲突校验/共享组）；MC `automation.machine.topology`（从世界快照/控制器结构/绑定扫描物理端口；只读）；`PortTopology` 不可变+revision；显式来源（扫描/手绑/产线）；未知端口保留但不推断共享；诊断。

**做到什么程度**：每台控制器访问的端口/共享组可追溯；共享只由显式绑定/扫描证据产生；同一物理端口不重复计容量；共享燃料/输入容量合并正确；端口类型/容量冲突报诊断；未知/歧义显示；拓扑变化使计划失效；与 P068 占用的 claim 区分。

## 2. 上下文与接口

- `C04`（PortRef/PortKind/SharedPortGroup/PortTopology/Station/PortId）、`C02`（容量/流体）、`C03`（快照/交互）、`C09`；`P029`、`P038`、`P054`、`P057`、`P068`、`P078`、`P085`、`P070`。
- 输入：`StationSnapshot`（P054）、结构/控制器端口扫描、玩家显式绑定（P070）、产线绑定（P069）；不读未加载/不加载。
- 端口：`PortRef(id,pos,kind,capacity,owners,linked,occupiedBy,fluidFilter)`；`kind=ITEM_IN/ITEM_OUT/FLUID_IN/FLUID_OUT/ENERGY/MAINT`；`owners` 是物理挂接（可访问控制器集合）；`linked` 是外部箱/罐/管；`occupiedBy` 是当前占用（由 P068 claim 更新；拓扑只读快照）。
- 共享：`SharedPortGroup(groupId,members,sharedInputs,sharedOutputs,sharedEnergy)`；**只由显式证据**（控制器结构同一物理仓/玩家绑定产线/扫到的共用仓）产生；共墙不等于共享；共享输入可合并投料但同一份不得记给两台；共享输出必须归属明确（P067/P068）；共享能源不参与物料合并/不强制串行；容量冲突/类型不符 → 诊断；不可确认 → `UNKNOWN` 不共享。
- 端口容量：物品槽数/单槽上限/流体 mB/能源 A/V；`capacity` 按物理端口；共享组容量取真实物理容量一次，不乘机器数；能源/维护仓不当作物料容量。
- 扫描：`TopologyScanner` 只读；按控制器/结构/邻接+显式归属；无依据不推断；输出 `TopologySnapshot` + issues + revision；预算/取消；不加载；不读容器内容。
- 修订：`worldRevision`/结构变化/绑定变化/新增机器 → 拓扑 revision 变化 → 计划失效/重算（P062/P064）；端口占用由 P068 不加到拓扑。
- 测试：fake 端口/共墙独立/共享输入/共享输出/多控制器/能源/未知/容量冲突/扫描预算；实机 GT 多方块共墙/共舱/共享总线；记录版本，未实机标注。
- 与 P054 分工：P054 机器能力/站点；P055 端口/共享拓扑；不互相猜。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 相邻/共墙但端口独立 | 不共享；各自调度 |
| 2 | 同物理仓被两控制器访问 | 共享组只算一次容量；归属明确 |
| 3 | 无显式共享证据 | 不推断；UNKNOWN/不共享 |
| 4 | 共享输入合并 | 只投一次；同一份不记两台 |
| 5 | 共享输出 | 归属明确/串行；不猜测各自数量 |
| 6 | 共享能源 | 不串行、不参与物料合并 |
| 7 | 端口类型/容量冲突 | 诊断；不进入默认规划 |
| 8 | 端口容量按机器数乘 | 错误；按物理端口一次 |
| 9 | 结构/绑定变化 | revision 失效；计划重算 |
| 10 | 未加载/不可读 | 不加载；未知；不推断 |
| 11 | 扫描超预算/取消 | 部分+诊断；不当作无端口/无机器 |
| 12 | 注入/脏数据 | 校验/拒绝；不崩溃 |

## 4. 验证与交付

- 纯测试：容量/共享一次/冲突/能源/未知/修订；不依赖 MC。
- MC 测试：fake 结构/控制器/绑定；实机 GT 共墙/共舱/共享总线；记录版本/未实机。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.machine.topology.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.machine.topology.*" --console=plain
```
- GitHub 交付：分支 `pkg/P055-multiblock-topology`；PR `[P055] 共享端口与拓扑`；标签 `r2` `wave-3` `priority-p1` `module-automation`；不改 API/build/CI/旧代码；不读容器内容/不写机器；不写团队/服务端；缺 API 写 BLOCKED。回执：端口/共享规则、容量/冲突/未知、测试、未实机项。
