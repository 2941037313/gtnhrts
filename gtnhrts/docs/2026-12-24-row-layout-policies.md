# 排式布局策略：熔炉 / 箱子 / 默认单方块（2026-12-24）

> 用户口径：
> - 熔炉：**一排三层，一层八个**。
> - 箱子：**一排三层，每层六个，每两个之间隔一个空方块**（1.7.10 不允许三个箱子连着放）。
> - 其余没有特殊设定的单方块设备：**第一层、默认工作排、一排八个**。
> - 额外：**GT 单方块是第二层**（现有 `gt.singleblock` 不变）。

## 策略表

| 设备 | 策略 id | 层 | 层 y（相对整平地面 floorY） | 每层数量 | 台间空 | 排距 | 供能/线缆 |
|---|---|---|---|---|---|---|---|
| GT 单方块（蒸汽炉等，`stationKind=GT_SINGLEBLOCK`） | `gt.singleblock`（原有，不变） | 1 | floorY+2（第二层） | 8 | 0 | 5（旧公式） | 保留：最左供能机 + 每台背后线缆 |
| 熔炉（`deviceId=furnace`，`minecraft:furnace@0`） | `vanilla.furnace.stack3x8` | 3 | **floorY+1, +2, +3（从贴地第一层开始）** | 8 | 0（相邻） | 3 | 无 |
| 箱子（新增设备 `chest`，`minecraft:chest@0`，`STORAGE`） | `vanilla.chest.stack3x6gap` | 3 | **floorY+1, +2, +3（从贴地第一层开始）** | 6（3 对双箱，偏移 0,1,3,4,6,7，占 8 格：xx空xx空xx） | 对间 1 格 | 3 | 无 |
| 其它单方块（工作台 / 炼药锅 / 以后新增，没有专门策略的） | `vanilla.singleblock.default`（兜底） | 1 | floorY+1（**第一层贴地**） | 8 | 0 | 3 | 无 |

- 放满顺序：第 0 层从左到右 → 下一层 → … → 下一排。每排沿朝向轴 1 格深，排与排之间沿朝向轴隔 `pitch-1` 格。
- 层 y 连续直接叠：底层下面是空气（≥第二层的策略走现有临时支撑块机制垫一下再撤），上层下面是下一层的机器。
- 箱子：**两个一对、对间空一格 = xx空xx空xx**（1.7.10 两个相邻可并成双箱，三个连着不允许）。箱子竖直叠放不会合并（1.7.10 也允许）。
- 区域沿排方向不够宽：按可放下的台数缩小每层容量（熔炉 floor 宽×1、箱子 `(width+1)/2`）；沿朝向深度不够 / 高度不够 → 返回明确的 failureReason。
- 无供能/线缆的策略：`Row.supply = null`、`Row.lines` 为空，`rowBuild` 不建供能设备与线缆投影，`RowBuildFlow` 不进入 LINES 阶段。

## 代码改动

- 新 `StackedRowPolicy`（抽象，公共几何/`plan`/`planFrom`）：
  - 构造参数 `baseOffset, layers, perLayerMax, gap, pitch`。
  - 覆盖 `machineYFromFloor`、`usesRowSupply()=false`、`fullRowCount`、`maxStartRow`、`pendingCellUsable`（允许下面不是空气）。
  - `planFrom(box, machineY, device, count, facing, view, obstacles, startRow)`：按 `startRow` 起逐排生成，最多 `layers*perLayer` 台/排；
    每个候选格检查 obstacles + `RowLayoutPlanner.usableCellPending(box, p.y, view, p, true)`（忽略下面空气要求）。
- 新 `FurnaceStackedRowPolicy` / `ChestGappedRowPolicy` / `DefaultSingleBlockRowPolicy`（id 见上表）。
- `RowLayoutPolicy`：新增默认方法（默认值 = 旧 `gt.singleblock` 行为，保持不动）
  `machineYFromFloor(floorY)`（默认 floorY+2）、`fullRowCount(box,facing,device)`、`maxStartRow(box,facing)`、
  `pendingCellUsable(box,view,p,belowIsScaffold)`、`usesRowSupply()`（默认 true）。
- `RowLayoutPolicies.resetToDefaults()`：依次登记 gt.singleblock、furnace、chest、default；`forDevice` 先匹配专用策略，
  `DefaultSingleBlockRowPolicy` 仅兜底（不抢以后新登记的专用策略）；`ensureBuiltInDefaults()` 自愈（见热部署）。
- `BuildDeviceCatalog`：新增 `chest` 固定设备（`minecraft:chest@0`、`stationKind=STORAGE`、`stationType=minecraft:chest`、
  需要下方支撑、PLAYER 朝向、默认 1）；`get()` 里 `ensureBuiltIns()`（热部署不重跑构造器时补 chest）。
- `AutoBuildTools`：
  - `rowPlan` / `rowBuild`：`machineY = policy.machineYFromFloor(fp.y0)`；`rowPlan` 里 `supply==null` 不再 NPE。
  - `rowBuild`：`maxStart = policy.maxStartRow`、`rowCap = policy.fullRowCount`、续用槽检查走 `policy.pendingCellUsable`。
  - `rowBuild` 的供能设备 + 线缆投影段改为 `if (policy.usesRowSupply() && ...)`。
  - 错误文案更新（不再是「目前只有 gt.singleblock」）。
- `RowBuildFlow`：
  - 没有线缆的行（`r.lines.isEmpty()`）不进入 LINES 阶段（槽位的 `line` 只是占位 = machine）。
  - MACHINES 阶段：若某个待建槽正下方还是本排待建槽（上层下面那台还没建）→ 该槽暂时筛掉；下面建好后自动放行。
    （避免先放上层机器、临时支撑块占掉下层槽位；GT 同层不受影响。）
- `BuildOrderManager.advanceToNextSite`：`isRowOrder` 时用该设备族 `policy.pendingCellUsable(order.box, view, next.pos, scaffoldBelow)`
  复核槽位（不再只有 `next.pos.y == placeY+1` 才走排式规则；多层 / 第一层贴地都能过）。

## 只读预览验证（未下建造订单，未跑自动测试）

用 `autobuild_row_plan`（只读）在 area 0 上预览：

- 熔炉 24 台 NORTH：`policy=vanilla.furnace.stack3x8, machineY=5, rows=1, machines=24`；
  层 y=5×8 / y=6×8 / y=7×8；第 1 层 `327,5,280 … 334,5,280`（相邻）；第 9 台 = `327,6,280`（第二层）。
  25 台 → rows=2（24+1）。
- 箱子 18 个 NORTH：`policy=vanilla.chest.stack3x6gap, machineY=5, rows=1, machines=18`；
  层 y=5/6/7 各 6；第 0 层 x=327,329,331,333,335,337（箱间 1 格空）。
- 工作台 8 台 NORTH：`policy=vanilla.singleblock.default, machineY=4`（第一层），`327..334,4,280` 相邻 8 台。
- GT 单方块 `gt-mte-103` 8 台：仍 `policy=gt.singleblock, machineY=5`，8 台。
- `autobuild_devices ?query=chest`：`chest | 箱子 | rowPolicyId=vanilla.chest.stack3x6gap`。

## 部署

- `reobfJar` 成功 3 次（`row-policy-build*.log`）；把改动的 41 个类（构筑/策略/流程/catalog/工单/AutoBuildTools 等）拷入
  `.work/hot-deploy/hot/classes`，HSA 10:51 重载。旧 hot classes 备份在 `.work/backup/hot-classes-before-rowpolicy-105400`。
- 热重载的两个坑 & 自愈：
  - `RowLayoutPolicies.REGISTRY` 是静态字段，热重载不重跑 <clinit> → `forDevice` 第一次调用时 `ensureBuiltInDefaults()` 发现
    默认策略实例不在表里就 `resetToDefaults()` 补回（首次调用 `row_plan` 报「没有策略」→ 加自愈后重载 → 正常）。
  - `BuildDeviceCatalog.byId` 是构造器里填的实例字段，热重载不会再有 chest → `get()` 里 `ensureBuiltIns()` 懒补登记 chest。
- **未真正下 BUILD 订单**（用户未要求试建），未跑单测 / 自动 UI 检查。真实建造（放块、供能等）还需用户点头再试。

## 已知待确认 / 风险

- 箱子的站点是 `STORAGE`：`tickVerify` 要求 `StationRegistry.getStationAt(pos)` 允许访问（`storageAccess` 要求
  该坐标在 STORAGE 或 BOTH 工作区内、且通过箱子读取过滤规则）。当前两个工作区都是 BOTH；若目标区不是 BOTH 或
  箱子不在读取范围内，验证可能不通过（「已放置但未登记为站点」）。真试建时看结果；必要时为箱子单独放宽验证。
- 熔炉/箱子上层的放置依赖 `RowBuildFlow` 的「先下后上」筛序 + `ensureScaffoldForSite` 的临时支撑块机制，未实际试建。
- 供能设备/线缆的投影只对 `gt.singleblock` 走；其它策略没有线缆。

---

## 11:05 修正：熔炉/箱子从「第一层贴地」开始叠

**用户反馈**：「你先建上面后建下面 这怎么可能嘛」。

**实际日志（fml-client-latest.log）**：
- 10:59:50 `df0b0071 furnace x3`（按排订单）site=(329,5,223)（floorY=3 → 5=floorY+2 第二层），
  `Projection Added 脚手架 @(329,4,223)`，`Projection Added 熔炉 @(329,5,223)`。
- 11:01:58 `Order df0b0071 FAILED: 设备放置失败：周围无实体支撑方块`。
- 稍早 f9a6742a 是在页面热重载前（设备列表缓存没有新 rowPolicyId）走的旧 `autobuild_submit` 普通批量下单，落在
  (333,4,223/225/227)（第一层贴地），说明**第一层是可以直接放的**。

**根因**：上一版把熔炉 / 箱子的 baseOffset 设成了 2（floorY+2，跟 GT 单方块一样）。
但 GT 单方块有「供能机 + 背后线缆」相邻撑着；熔炉 / 箱子没有线缆，底层 y=5 悬空 → `ensureScaffoldForSite`
在 y=4 加临时支撑投影；而 `RowBuildFlow.projectionGate` 此时 stage=MACHINES（allowed 为空）会把
label 是「建设支撑:」的排式投影也拦掉 → 支撑块永远放不下 → 「周围无实体支撑方块」失败。用户看到的就是
第二层先放、下面（第一层）空着。

**修正**：
- `FurnaceStackedRowPolicy` / `ChestGappedRowPolicy` 的 baseOffset 2 → **1**：三层 = floorY+1, +2, +3
  （y=4,5,6 相对 floorY=3）。底层直接坐在整平地面上 → 有相邻实体支撑，不再需要脚手架。
- **GT 单方块仍是 floorY+2（第二层）**，原 `gt.singleblock` 不变。
- `RowLayoutPolicies.ensureBuiltInDefaults()` 加签名校验：`machineYFromFloor(0) != 1`（热重载后旧实例的
  baseOffset 字段还是 2）→ `resetToDefaults()` 重建内置策略实例（只重载类不会重跑构造器）。
- 只读预览再次验证（`autobuild_row_plan`，area 0，NORTH）：
  - 熔炉 24：`machineY=4`，层 y=4×8 / y=5×8 / y=6×8。
  - 箱子 18：`machineY=4`，层 y=4×6 / y=5×6 / y=6×6。
- 数据：上一次失败订单 `df0b0071` 的 row `2f4e161e…` 已自动回到 `PLANNED`、24 槽全 FREE（machineY=5）；
  新策略用 y=4 的排，不会复用它（reuse 检查 machineY）。未动这条旧排，未重新下单。
- 部署：`reobfJar` 成功；热载 `FurnaceStackedRowPolicy`、`ChestGappedRowPolicy`（11:04:48）、
  再热载 `RowLayoutPolicies`（11:06）后预览生效。**未自动下单/未跑测试**；是否再试建由用户决定。
---

## 11:14 修正：箱子排列是 xx空xx空xx（两个一对）

**用户更正**：「箱子不对 我说的是两个隔一个 你懂我意思吗 xx空xx空xx 这是完整的一排」。

- 之前理解成「每个相邻箱子之间都空 1 格」→ 偏移 0,2,4,6,8,10（单箱 ×6，占 11 格）。**错了**。
- 正确：每层 6 个箱子 = **3 对双箱**，对与对之间空 1 格：`xx空xx空xx`
  → 偏移 **0,1,3,4,6,7**（占 8 格；1.7.10 两个相邻并成双箱是允许的，三个连着才不允许）。
- `StackedRowPolicy` 新增 `protected int layerOffset(int idx)`（默认仍 `idx*(1+gap)`）；`perLayerFit` 改为按 layerOffset 的几何放得下几台。
- `ChestGappedRowPolicy` 覆盖 `layerOffset(idx) = (idx/2)*3 + (idx%2)`，构造参数 gap=0。
- 只读预览（area 0, NORTH, 18 个, machineY=4）：层 y=4/5/6 各 6；第 0 层 x = **327,328,330,331,333,334**
  （= 327,328 | 空329 | 330,331 | 空332 | 333,334；后面 335 起是空余列）。
- 熔炉 24 回归预览：仍 y=4/5/6 各 8，未受影响。
- 部署：reobfJar 成功；HSA 11:14:00 重载 `StackedRowPolicy`、`ChestGappedRowPolicy`。未重新下单。
---

## 11:19 修正：严格的「整层先下后上」+ 不复用旧几何的排

**用户反馈**：「你现在依然是先加二层再放一层的 箱子」。

**日志核实**（3ce5126f chest x12，11:10:09 起）放置顺序：
`327,4 → 329,4 → 331,4 → 327,5 → 329,5 → 331,5 → 333,4 → 333,5 → 335,4 …`
= 底层的 327/329/331 三列刚放完，就跳去放这三列的第二层，底层的 333/335/337 还没放。用户看到的就是「上面先于下面」。

**根因 1（层序）**：11:05 那版的筛序是「**这一列**的下面那台建好，这一列上层就放行」→ 不是「整层放完再上一层」。
→ 改成 `RowBuildFlow.computeNow` MACHINES 阶段：取所有 pending（待建）槽里 **最低的 y**（当前还没放完的最低一层），
只有这一层的槽进 `a.machines`（allowed）；整层 pending 清空后才轮到上一层。GT 单方块全在同一层 → 行为不变。

**根因 2（旧排被复用）**：11:15:03 的 0313767e chest x11 复用到了 11:10 那条按**旧几何**（0,2,4,6,8,10）登记的排
37be3aec（上次失败后还留着 9 个 FREE 槽）；同 deviceId 时 `rowBuild` 的复用分支**没核对 policyId**，所以
第一个 site 变成 `(335,5,229)`（旧几何里的第二层，其下面 (335,4,229) 已建过）。
→ 修：
- `rowBuild` 的复用一个槽前**一律要求 `policy.id().equals(rr.policyId)`**（以前只有 deviceId 不同时才查）。
- 箱子策略 id 从 `vanilla.chest.stack3x6gap` 换成 **`vanilla.chest.stack3x6pair`**（几何变了 → id 换，旧排自动不匹配）。
- 旧两条 chest 排（37be3aec / ab3bc454，policyId 都还是 ...gap）仍在表里但**不会被复用**；新排的 occupied 计算仍占用它们的位置，不会叠到旧位置上。
- 用户当前那条 0313767e 还在旧排的槽上 → 已通过 `autobuild_cancel` 取消（state→CANCELLED，槽释放）。
  9 个旧几何的箱子（11:10 那单）如果还在世界里，需要拆掉（不是新策略的一部分）。
- 只读预览：`autobuild_row_plan` chest → `policy=vanilla.chest.stack3x6pair, machineY=4, 18 台`，第 0 层 x=327,328,330,331,333,334（xx空xx空xx）。
- 部署：reobfJar 成功；HSA 11:19:29 重载 RowBuildFlow(+内部类)/AutoBuildTools/ChestGappedRowPolicy。
- **未重新下单**（等用户重试，新的排会是新 policy id / 新的 z 位置、底部整层先建）。