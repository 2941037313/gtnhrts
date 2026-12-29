# 合成树：机器放置 + 工单任务模型（2026-12-24 定稿，待实施）

> 用户 2026-12-24 逐轮确认的设计。实现之前所有细节以本文为准；之前聊天里的临时说法（例如"下单时把所有任务定死"）作废。
> 相关文档：[tree-page-v2.md](tree-page-v2.md)（树页面 v1–v3：两栏布局、Vue Flow 节点图）、[workorder-core-v1.md](workorder-core-v1.md)（工单核心 v1 总模型）。
> 当前状态：**设计已确认，S1 未实现**。仓库里已有但未构建/未部署的后端草稿见 §8。

---

## 0. 用户确认过的决定（已定，不再问）

1. **点右侧物品 = 直接渲染左树**，不用先点顶部「仿真求解」；顶部的「仿真求解」保留为「重算」入口，「自动规划」「生产」行为不变。
2. **每个步骤要显示承担工序的机器图标**；点图标弹窗看机器的**当前状态、位置、所属区域**。
3. **缺机器站点选 C**：不只是提示，要往下建机器，机器本身也要走递归合成树。
4. **「放置机器」是树里一种特殊步骤**：依赖「有这个机器的物品」或「能合成这个机器」。
5. 下单后工单拆成任务；**下单时缓存编号任务列表**，但执行到每一步时还要**单任务预测**，失效时沿原因路径重新仿真找最近替代，能修就修，修不了报故障。
6. **任务粒度**：工单任务 = 一个「单步目标」。CRAFT 内部的批次数 / 子合成步骤是任务的内部步骤（phase / progress），不占工单编号。
7. 默认：点右侧新物品时**取消旧求解、以最新点击为准**；放置位置**自动在工作区内找空位**；机器候选取**满足 minTier 的最低 tier**；所有任务串行、受 `WorkflowGate` 门控；「下单」= 现有「生产」按钮。

---

## 1. 总体三层

```
① 长期目标（用户选择）        物品 × 数量（下单时写进工单）
② 单步目标确认（仿真生产）    每个任务执行前，用当前世界状态对这一步重新仿真确认
③ 执行任务列表（缓存的编号列表）执行 → 单任务预测 → 失效就沿原因路径修复 → 修不了报故障
```

- ① 只在用户选物品/数量时变化；② 在每个任务开始前跑；③ 是串行循环。
- 世界状态（库存、站点、工作区）随时可能变，所以 **② 永远用当时的状态算**，不信任下单时的缓存。
- 缓存的编号任务列表只是「当前计划」，不是承诺（§4）。

---

## 2. 合成树：机器节点与缺机器

### 2.1 节点类型

| 节点 | 含义 | 来源 |
|---|---|---|
| `ITEM` / `RECIPE_STEP` | 现有物品节点 + 配方步骤 | 现有 plan / 仿真树 |
| **`MACHINE_REQUIREMENT`**（新） | 某个有配方的步骤「需要的机器」 | 由 `recipe`（machineId / kind / minTier）+ `station` 派生 |
| **`MACHINE_ITEM`**（新） | 机器物品（如 `gregtech:gt.blockmachines@metaTileId`） | `BuildDeviceCatalog.forMachineCandidates(machineId, minTier)` |
| **`PLACE`**（新，特殊步骤） | 把机器放到某处；依赖 = 机器物品可用（库存有或能合成） | 机器需求展开时生成 |

- 有真实可用站点 → `MACHINE_REQUIREMENT` 直接关联真实站点：显示机器图标 + 机器名；点图标 → 弹窗（§3）。
- 没有站点 → 标「**缺机器**」，展开为：
  - `MACHINE_ITEM`：库存有 → 「已有机器物品」叶子；没有 → 走普通配方树**递归求解**（它的配方又要机器 → 继续展开）。
  - `PLACE`：特殊步骤，用单独的节点样式（如带定位标）；依赖机器物品。
- 手工合成（2x2 / 3x3 背包 / 工作台）与凿子类**不算缺机器**。

### 2.2 机器图标

同 `RecipeTreeCanvas.machineIcon` 的思路，但优先按真实站点的方块：

1. 站点有 `metaTileId > 0` → `gregtech:gt.blockmachines@metaTileId`；
2. 否则按配方 kind 兜底：`SMELTING` → `minecraft:furnace`；`CRAFTING_2X2` / `CRAFTING_3X3` → `minecraft:crafting_table`；
3. 其它无图标 → 用通用占位。

节点 JSON（`RtsCraftTreeAdapter.treeNodeJson`）新增：`machineIcon`（canonical itemKey，可空）。
`stationJson` 新增：`x`、`y`、`z`、`metaTileId`（并保留 displayName / machineId / tier / type）。

### 2.3 ghost 站点（待建机器）

- 仿真器遇到「有配方但没有可用站点」时，生成 **ghost station**：`待建 · <机器名> · T<minTier>`，标 `ghost = true`，继续往下解 → 能看到整条链、要建哪些机器。
- ghost 只能用于**预览与生成缓存任务列表**；带 ghost 的结果 **不算 replayable、不能直接「生产」**（`replayable()` 仍为 false）。
- 真实站点 / 手工合成不受影响。
- 站点可用性仍走现有 `StationCheck`（tier / 炉温 / 超净 / 电路 / 槽位 / 权限），不放松；ghost 只是"假设这里会有一台合格机器"。

---

## 3. 机器弹窗（新工具 `autobuild_station_info`）

合成树里点机器图标 → `autobuild_station_info { x, y, z }`，返回：

- 基本：`found`、`registered`、`hasTileEntity`、`loaded`（区块是否已加载）、`active`（`GtMachineInspector.isMachineActive`，只能说明是否在运行）
- 机器：`name`、`machineId`、`machineType`、`tier`、`metaTileId`、`blockName`
- 位置：`x`、`y`、`z`、`dim`（维度）
- 所属区域：`area { index, label, scope, enabled, facing }`（按当前世界/维度的 `StorageAccessConfig.WorkAreas` 里 `region.contains(pos)` 找）
- 维护：`maintenance { id, state, lastHealth, lastIssueCode, detail, enabled, autoMaintenance }`（若这台机器已被维护监视）

**缺机器（ghost）的弹窗**：显示配方要求的机器名 / minTier / 配方 kind，并给原因（取自 `StationDiagnostics.explain`：未检测到机器 / 未加白名单 / 不在工作区 / 蒸汽不足 / 电压不足 / 缺炉温 / 需超净间 / 不支持电路 / 槽位不足…），列出已发现但不合格的同类型机器（坐标 + tier + 原因）。

---

## 4. 工单任务模型

### 4.1 下单时：缓存编号任务列表

**下单**（用户点「生产」）时做一次求解，把结果**扁平化成带编号的任务列表**，例如：

```
[1] CRAFT(B 物品 ×1)
[2] PLACE(B)
[3] CRAFT(A 物品 ×1)
[4] PLACE(A)
[5] CRAFT(目标 ×1)
```

每条任务记录：

| 字段 | 说明 |
|---|---|
| `seq` | 编号 [1] [2] [3] …（已有编号不重排；见 §4.2 插入规则） |
| `kind` | `CRAFT`（现有）/ `PLACE`（新） |
| 单步目标 | 做什么：合成什么物品 × 数量 / 放置哪台机器 |
| 缓存依据 | 当时的配方 / 机器 / 原料 / 选址估算（供预测对比；过时即旧） |
| 状态 | 待执行 / 执行中 / 已完成 / 已作废 / 已修复 / 失败 |

- 列表只是**缓存的当前计划**，可以在执行中修复/插入（§4.2）。
- 已执行的任务进 `history`，**不可改**；修复只动「当前及之后」。

### 4.2 执行循环：单任务预测（pre-flight）

指针指向当前序号，**一次只执行一个任务**（串行，受 `WorkflowGate` 门控）：

1. **单任务预测**：用**当前**世界状态对当前这一步重新仿真确认——物品/库存还在不在、机器站点还在不在、配方与站点条件是否仍满足、放置位置是否可用。
2. 通过 → **执行** → 成功写 `history` → 指针 +1 → 对下一条重新预测。
3. 不通过 → 拿到失败原因（如「缺某物品」「机器没了」「位置被占」），**沿原因路径继续仿真找最近替代方案**：
   - **最近（同号修复）**：同一步换替代原料 / 换配方 / 改用现有库存 → 改写当前任务（序号不变，标「已修复」）。
   - **上一级（插入）**：缺中间件 / 缺机器 → 在当前任务**之前**插入新任务，例如 `CRAFT(缺的中间件)`、`CRAFT(机器物品)` + `PLACE(机器)`；插入任务用**下一个可用编号**（如 [6]），执行顺序按列表位置（插在当前之前），**不重排已有编号**。
   - **都不行 → 报故障**：工单进入 `BLOCKED` / `FAILED`，写清哪一步、缺什么、候选为什么失败。不硬跑。
4. 修复后对修好的当前任务**再预测一次**，通过才执行。
5. **任务执行中途失效**：暂停当前 `CRAFT`（保留已完成批次/进度），从原因节点重新仿真 → 能修就在它前面插修复任务 → 修完回到原任务继续（进度还在）；修不了 → 报故障。
6. 取消工单 → 取消当前任务（ProductionQueue entry / BuildOrder）。
7. 持久化：工单（目标/参数/状态）+ 缓存任务列表（编号/状态）+ 指针 + `history` + 每次修复的原因记录；重启后从当前指针 + 当前状态重新预测。

### 4.3 示例（含粒度与递归）

- 目标 T×1；T 的配方一个 CRAFT 任务内部有 8 批（每批 20 个原料）；其中某一步需要机器 M；M 物品可合成：

```
[1] CRAFT(M 物品 ×1)    ← 它自己内部也可能有几批，不另编号
[2] PLACE(M)           ← 区域里找空位放下
[3] CRAFT(T ×1)        ← 内部 8 批是它的 progress（如 3/8 批），不占编号
```

共 **3 个工单任务**。

- 若 M 物品的配方又需要机器 N（N 物品也可合成）→ 再插 2 条：

```
[1] CRAFT(N 物品) → [2] PLACE(N) → [3] CRAFT(M 物品) → [4] PLACE(M) → [5] CRAFT(T)
```

共 **5 个**（每层 +2：合成机器 → 放置机器）。

- 若 M 物品已在库存 → `[1] PLACE(M) → [2] CRAFT(T)` 共 2 个。
- 若机器已存在（已登记可用）→ 不插任何机器任务，只有 `CRAFT(T)` 一个。
- 若 T 内部某步缺的是原料而不是机器 → 按 §4.2 同号替换或插入修复任务。
- **"20 个物品 8 次合成合成 1 个" 是用户比方**：内部批次/子合成都只是任务的内部步骤（phase / progress），**不**各自编号成工单任务。

---

## 5. 执行器映射（复用现有能力）

- `CRAFT` → 现有 `ProductionQueue` 条目（`autobuild_tree_start` / ProductionQueue entry）。
- `PLACE` → `BuildDeviceCatalog.forMachine(machineId, minTier)` 得 deviceId → 现有 `BuildOrderManager` 的 `BUILD` 订单（count = 1；单方块机器走 `GtSingleBlockRowPolicy`）。
  - 选址：工作区（`MACHINES` / `BOTH`）+ `BatchSitePlanner` / `GtSingleBlockRowPolicy` 自动找空位；`facing` 用区域朝向。
  - 没工作区 / 没空位 → 任务 `BLOCKED`（「缺工作区 / 无空位」）。
  - 建成后 `requestStationScan` → 站点注册 → 解锁后续任务。
  - 同一台机器（同 machineId + tier）只建一次；已有真实可用站就不建任务。
- 机器物品由 `CRAFT(M 物品)` 走现有生产队列产出（或库存已有则跳过）。
- 选候选设备默认取**满足 minTier 的最低 tier**（`forMachineCandidates`）。
- 工单任务种类：`TaskKind` 需新增 `PLACE`（工单页展示、依赖关系）。
- 全部仍受现有 `WorkflowGate`（自动 / 开 / 关，所有工单）门控；同一时刻只有一个当前任务。

---

## 6. 实施阶段

| 阶段 | 内容 | 验收画面 |
|---|---|---|
| **S1** | 点右侧物品 → 自动仿真出树（不用点「仿真求解」）；节点显示真实机器图标 + 点击弹窗（状态/位置/区域）；缺机器节点展开成机器物品子树 + `PLACE` 节点（ghost 预览，标「待建」） | 石头/木棍等可见；缺机器时能看到机器物品子树 |
| **S2** | 下单 → 生成并缓存带编号的任务列表；工单页显示任务列表（序号/单步目标/状态/已修复）+ `history`；持久化 + 修复记录 | 5 个任务的例子能看到 [1]…[5] |
| **S3** | 执行循环：单任务预测 → 执行 → 失败沿原因路径重仿真 → 同号修复 / 插入任务 / 报故障；`PLACE` 走 BuildOrder 单机放置；机器物品 `CRAFT` 接 ProductionQueue | 中途拿掉某物品 → 预测失败 → 自动修复或报故障 |

S1 先做；S2 / S3 依用户确认逐个解锁。

---

## 7. 不做 / 边界（这一版）

- 不做采集 `GATHER` 的执行（修复需要"去挖矿"时 → 只能报故障 / 阻塞，原因写清）。
- 不预先在下单时把所有批次/子合成钉死成任务；内部 steps 只是 progress。
- 不放松 `StationCheck` 的 tier/炉温/超净/电路/槽位判定；ghost 只是"假设以后这里会有"。
- 不改现有生产队列 / BuildOrder 的执行语义，只加外壳调度与任务模型。

---

## 8. 已改未构建的后端草稿（S1 的一部分，2026-12-24 上午）

- `RtsCraftTreeAdapter.java`：`treeNodeJson` 加 `machineIcon`；`stationJson` 加 x/y/z/metaTileId；新增 `machineIconKey()` / `localizeItem()` / `entryJson` 名称本地化（后两项为 09:44 热载，已生效）。
- `AutoBuildTools.java`：新工具 `autobuild_station_info` + `stationInfo()`；`TOOL_NAMES` / switch 已注册（**未构建**）。
- `AiToolSchema.java`：`autobuild_station_info` schema（**未构建**）。
- 尚未改：`tree.js`（pickItem 自动仿真、节点机器图标）、`TreeFlowChart.vue`（节点模板加机器图标 + 点击弹窗）、`style.css`（机器行/弹窗样式）、`FeasibilitySimulator`（ghost station）、任务模型（S2/S3）。
