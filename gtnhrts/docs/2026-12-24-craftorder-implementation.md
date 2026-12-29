# 合成树工单：实施记录（2026-12-24，S1–S3 第一版）

设计定稿：[2026-12-24-craft-tree-machine-placement-workorder.md](2026-12-24-craft-tree-machine-placement-workorder.md)；
并行契约：[2026-12-24-craftorder-contract.md](2026-12-24-craftorder-contract.md)。

## 已落地

### S1 合成树：自动求解 / 机器图标 + 弹窗 / 待建机器（ghost）

- **自动求解**：`tree.js` 点右侧物品（`pickItem`）→ 建/选条目 → 自动 `autobuild_tree_simulate` + 轮询 → witness 树直接渲染；
  顶部「仿真求解」保留为手动重算；旧条目的迟到回包按 token/entryId 丢弃。
- **机器图标**：每个配方步骤节点（真实站点）显示机器图标（itemKey 由 `RtsCraftTreeAdapter.machineIconKey` 给：站点 metaTileId → `gregtech:gt.blockmachines@id`；否则配方 kind 兜底 熔炉/工作台）。
  点图标（`.vf-machine-ico`）→ `autobuild_station_info {x,y,z}` → 「机器状态」弹窗：机器名 / 机器 ID / 类型 / Tier / 方块名 / MetaTileId / 配方工序 / 坐标 / 维度 /
  所属区域(label,#index,scope,enabled,facing) / 已找到·已登记·已加载·方块实体·是否运行 / 维护监视。
- **ghost（待建机器）**：`FeasibilitySimulator` 在「有配方、无可用站点」时继续求解（`Options.allowGhostStations` 默认 true；`CRAFTING_2X2/3X3/CHISEL` 与电压超上限除外）。
  - `SimulationResult.ghostMachines`（`GhostMachine{machineId,machineName,minTier,deviceId,itemKey,count}`）+ `ghostCount()` + `hasGhosts()`；
    `replayable()` 在 ghost>0 时 false（不会 replay 成 plan / adoption）。
  - 树节点新增：`ghost`、`machineName`、`machineItemKey`、`place{title,machineId,machineName,minTier,deviceId,itemKey}`、
    `machineTree`（机器物品 ×1 的生产子树节点 JSON，可为 null）。ghost 节点 station=null、statusNote「待建 · 名 · Tn」。
  - `autobuild_tree_sim_status` 新增 `ghostMachines/ghostCount/hasGhosts`（AutoBuildTools.treeSimStatus）。
  - 前端：ghost 节点琥珀虚线「待建机器」chip；展开显示 `machineTree` 子树 + `place` 的「放置」节点；顶栏「仿真可行 · 待建机器 N」；
    不显示可制作。「待建」弹窗不调用 station_info。

### S2 合成树工单（新包 `com.gtnhrts.craftorder`）

- `CraftOrderTask / CraftOrder / CraftOrderHistory / CraftOrderPlanner / CraftOrderStore / CraftOrderService / CraftOrderRuntime / CraftOrderUtil`（8 文件）。
- **下单**（树页「生产」按钮已改为 `autobuild_craftorder_create {entryId}`）：用当前仿真快照的 witness 展平成**缓存编号任务列表**：
  后序遍历；有 recipe 的节点 → `[n] CRAFT 物品 ×required`；ghost 节点在自身 CRAFT 前插入「机器物品的 CRAFT（machineTree 展平）」+「PLACE 机器」；
  同 machineId+minTier 只放一次。例：`[1] CRAFT(N物品) → [2] PLACE(N) → [3] CRAFT(B物品) → [4] PLACE(B) → [5] CRAFT(A)`。
  建单 → state=ACTIVE、pointer=第一个 PENDING 的 seq。持久化 `config/gtnhrts/craft_orders.json`。
- **工具**（AutoBuildTools 已注册 + AiToolSchema）：
  `autobuild_craftorder_create {entryId?}` / `autobuild_craftorder_status` / `autobuild_craftorder_cancel {id}` / `autobuild_craftorder_retry {id}`。
- **工单页**：顶部新增「合成树工单」区块（`jobs.js` + `src/views/jobsInner.html` + JobsView.vue 内 scoped style）：状态 pill、目标、进度、
  **编号任务列表** `[seq] CRAFT/PLACE · title · state · 已修复/修复任务 · detail`、历史折叠、取消按钮；轮询 2s；工具缺失时静默隐藏。

### S3 执行循环（`CraftOrderRuntime`，第一版）

- 每个客户端 tick 由 `WorkflowRuntime.onClientTick` 调 `CraftOrderRuntime.tick(mc)`；受 `WorkflowGate.allows(now)` 门控（不阻塞已 RUNNING 的监视）。
- 只推进第一条 ACTIVE 工单（worldKey 匹配）：当前 seq →
  - **CRAFT**：库存已够 → DONE；否则**单任务预检**（FeasibilitySimulator.simulate 1200ms/3000 nodes）→ 可行 → ProductionQueue 建条目 + `CraftingUiApi.startQueueEntry` →
    监控 `isExecutingEntry`；条目消失 → DONE；taskReport FAILED/HELD → FAILED；15 分钟超时 FAILED。
  - **PLACE**：已有可用站点 → DONE；否则选第一个启用的 MACHINE/BOTH 工作区 → `BuildOrderManager.submitOrder(area, device, 1, AUTO, …)` → 监控 `findOrder`：
    DONE → 任务 DONE + `requestStationScan`；FAILED/CANCELLED → FAILED；POWER_BLOCKED 等待；20 分钟超时。
  - 预检失败（INFEASIBLE/UNKNOWN/需采集/未核实工具/仍 ghost 超 30s 宽限）→ 任务 + 工单 `BLOCKED`，写 detail/lastError/history，指针停住。
  - `retry(id)`：当前任务重置 PENDING、工单回 ACTIVE；`cancel(id)`：停掉队列条目/BuildOrder、当前任务 SKIPPED、CANCELLED。

## 验证（实际运行，只读 + 一次建单/取消测试）

- 构建：`reobfJar` 两次成功（`craftorder-build1.log` / `craftorder-build2.log`）；热部署：46 个 class（`craftorder/*` 9、FeasibilitySimulator 25、RecipeTreeNode、RtsCraftTreeAdapter、
  AutoBuildTools, AiToolSchema, WorkflowRuntime×2, TaskKind）。HSA 11:52 重载。
- **`autobuild_craftorder_status`** → `ok:true, orders:[], count:0`（新工具已生效）。
- **点物品自动仿真**（Playwright，`#/tree`）：点「石头」→ 不点仿真求解 → 2 节点 witness「仿真可行 · 需采集」。
- **机器图标弹窗**（Playwright）：点蒸汽熔炉图标 → 「机器状态」弹窗：蒸汽熔炉 / gt.recipe.furnace / GT_SINGLEBLOCK / T1 / MetaTileId 103 /
  坐标 328,5,221 / dim 0 / 工作区域 #0 已启用 BOTH 朝向 SOUTH / 已找到·已登记·已加载·有方块实体·未在运行 / 未纳入维护监视。
- **建单（真实）**：石头 ×1 仿真 FEASIBLE(gather gap) → `autobuild_craftorder_create` → ok，order「合成 石头 ×1」ACTIVE pointer=1，tasks `[1] CRAFT 合成 石头 ×1`。
  3s 内 runtime 预检 → `BLOCKED`：`单任务预检：仍需先采集缺口材料（自动采集未实现）。…[GATHER ×1]`（history 记录）。→ `autobuild_craftorder_cancel` → CANCELLED，任务 SKIPPED。
- **工单页**（Playwright）：显示「合成树工单 1」卡片：状态 BLOCKED、目标 石头 ×1、缓存任务列表 [1] CRAFT 合成 石头 ×1 · BLOCKED、最近错误、历史 1。
- 清理：测试队列条目已删（entries=0）；测试工单保留为 CANCELLED 记录（工单页可见）。
- 游戏日志：CraftOrder created / BLOCKED 记录正常，无异常。
- **未验证**：ghost 的运行时路径（需要「有配方但没有站点」的物品；当前电压上限 = 0（最高站点 T0 蒸汽机），T1+ 配方被电压上限拦下、
  电路板/卷板机等又因预算 6000 节点 UNKNOWN）——见下「缺口」。

## 缺口 / 下一步

1. **自动修复未做**：预检失败只 `BLOCKED` + 原因 + history，不自动沿原因路径插 `CRAFT(缺料/中间件)` 或 `CRAFT(机器)+PLACE`、也不改同号配方。
   `repaired/origin` 字段已有但恒 false/INITIAL。
2. **ghost 的电压门槛**：`minTier > maxVoltageTier` 仍是硬失败（VOLTAGE_TOO_LOW），不会 ghost。自动电压档 = 当前最高站点档（现在是 T0），
   所以 T1+ 配方目前不会出现 ghost。若希望 ghost 无视电压上限（只要配方存在就显示「待建」），改 `FeasibilitySimulator` 的电压过滤即可（未做，等用户定）。
3. 真实 ghost 效果还没在游戏里看到（见上）；`machineTree` 预算/递归保护：10 层、1600 节点、≤1s；超限时 machineTree=null（仍 FEASIBLE）。
4. **既有 FeasibilitySimulatorTest** 里「缺站点 → INFEASIBLE」的用例会因 ghost 默认 true 而改变，未改/未跑测试（需用户授权）。
5. 预检在客户端主线程同步跑（≤1.2s）可能短卡顿；busy 等待无超时；CRAFT 15 分钟 / PLACE 20 分钟超时只置 FAILED 不自动取消底层。
6. S3 重启恢复：RUNNING CRAFT 认领「同 target、同 count 且正在执行」的队列条目（同目标多条有歧义）；RUNNING PLACE 回 PENDING 重预检。
7. `SimulationUiApi.order()` 的 ghost 提示仍走旧的 NOT_REPLAYABLE / NEED_GATHER 文案（未改，无碍）。

## 重要事故：热重载枚举 `TaskKind` 导致工作流持久化 NPE（已恢复）

- 为 S2 给 `task/TaskKind.java` 加了 `PLACE`，热载该枚举后 HSA 报 `ERROR ClassInitPlugin — Error initializing redefined class com.gtnhrts.task.TaskKind`。
- 结果：内存里旧 `TaskEntry.kind` / `TaskEntry.state` 的枚举常量 `name` 变 null → `WorkflowOrderStore.upsert` 的 Gson 序列化 NPE，
  日志每 tick 刷 `[Workflow] persist failed (flow:…): NullPointerException`（11:53–11:55 共 ~160 条）；refuel 工作流持久化失效。
- **处置**：craftorder 并未真正用到 `TaskKind.PLACE`（CraftOrderTask.kind 是 String）→ 撤回 `TaskKind` 的 PLACE，并用 mods 里旧 jar 的 `TaskKind.class`
  重新热载（11:55:40）→ `persist failed` 立即停止（11:56+ 0 条），工作流恢复正常。`TaskKind.java` 源码已恢复原样（`git diff` 为空）。
- **教训**：热重载**被其它类实例引用/持有的枚举**（TaskKind 在 WorkflowOrderRecord.TaskEntry 里）会把旧枚举常量的 name 打空；改枚举要慎重。
  本会话的 FeasibilitySimulator 内部枚举（Status/Gap.Kind 等）热载后没观察到问题（其值多为当场构造/比较），但仍有同类风险。
- 建议：下次方便时**重启一次游戏**，让所有类干净加载（当前会话是热载状态，S1/S2/S3 新类均已在运行中生效）。

---

## 12:00–12:15 实测（用户：「测一下」）

### 1) CRAFT 真实执行成功（煤炭块 ×1）

- 建条目 `minecraft:coal_block@0 ×1` → 仿真 `READY/FEASIBLE/hasPlan=true/gaps=0` → `autobuild_craftorder_create` → 工单 `c9f053e8…`：
  `[1] CRAFT 合成 煤炭块 ×1` PENDING。
- 运行时（约 1s 后）预检通过 → 建队列条目 f7f4f5c8… → `startQueueEntry` → 日志：
  `[CraftOrder] … [1] CRAFT minecraft:coal_block@0 x1 -> queue entry f7f4f5c8…`；
  `[CraftPlan] … stations=55`；`Stage: #1 [蒸汽压缩机] 1x -> 1x 煤炭块`；3 秒后 `[MachineProcess] Completed 蒸汽压缩机 (1/1 煤炭块)`；
  `12:04:47 [CraftOrder] … [1] CRAFT DONE: 生产队列已完成（条目已移除；当前库存 1/1） → order DONE`。
- 库存核对：煤炭 507→498（-9），煤炭块 0→1。工单页显示 DONE / 进度条全满 / 任务 [1] DONE /「全部完成 · 共 1 条任务」。
- **结论：S3 的「建单 → 预检 → CRAFT → 队列执行 → 完成检测 → 工单 DONE」闭环已实测通过。**

### 2) ghost（待建机器）实测通过（调高仿真电压档）

- 原配置 `simulationMaxVoltageTier=0`（T0=只有蒸汽机/熔炉），T1 配方被电压上限硬拦，所以先前看不到 ghost。
- 新增小工具 `autobuild_sim_voltage {tier?}`（AutoBuildTools `simVoltage()` 调 `ConfigUiApi.setSimulationMaxVoltageTier`，读 `RtsConfig.simulationMaxVoltageTier`）+ AiToolSchema 一条；
  临时 `tier=1` → 测完已设回 **0**（与用户原配置一致）。
- 目标 `gregtech:gt.blockmachines@1240`（1x锡导线）×1，tier=1 仿真：
  `READY / status=FEASIBLE / hasPlan=false / ghostCount=1 / hasGhosts=true / gaps=1`；
  `ghostMachines=[{machineId:gt.recipe.wiremill, machineName:基础线材轧机, minTier:0, deviceId:gt-mte-351, itemKey:gregtech:gt.blockmachines@351, count:1}]`；
  summary：`可生产 1x锡导线 ×1；需待建机器 1 台：基础线材轧机 ×1；另需采集：粗锡矿石 ×1 …（ghost 预览…）`。
- witness：根 `1x锡导线 ghost=false machineName=工作台` → 子 `2x锡导线 ghost=true machineName=基础线材轧机`（`station=null`）。
- **树页**（Playwright，#/tree，onItemPicked 锡导线）：顶部 chip「仿真可行 · 待建机器 1」；7 个节点：
  `1x锡导线 → 2x锡导线 [待建机器] → (放置 基础线材轧机 [放置]) + 锡锭 → 含杂锡粉 → 粉碎的锡矿石 → 粗锡矿石`；
  ghost 节点琥珀虚线、子节点含 PLACE「放置 基础线材轧机」；无「可制作」chip。截图 `.work/mcp-playwright-output/ghost-tree2.png`。
- 从 ghost witness 建单 `52859850…` → **6 个编号任务**：
  `[1] CRAFT 粉碎的锡矿石 → [2] CRAFT 含杂锡粉 → [3] CRAFT 锡锭 → [4] PLACE 基础线材轧机 → [5] CRAFT 2x锡导线 → [6] CRAFT 1x锡导线`；
  运行时预检 [1] → BLOCKED「仍需先采集缺口材料…粗锡矿石 ×1」→ 取消工单 → CANCELLED 且 [1] SKIPPED。测试条目已全部删除，电压档已还原 0。

### 3) 本轮发现的问题（已修/待做）

- **已修**：取消时若当前任务已是 BLOCKED/FAILED，原来不会置 SKIPPED → `CraftOrderService.cancel` 条件补上 BLOCKED/FAILED（已重新 reobfJar + 热载 `CraftOrderService`，12:06:59）；实测取消后任务为 SKIPPED。
- **已修**：换条目时机器弹窗没关（`selectEntry`/`pickItem` 先改了 S.entryId，applyStatus 的「换了条目」分支不再触发）→ 在 selectEntry 和 pickItem 新条目路径里显式 `closeMachineModal()`；已 build（`index-BoVOoGq4.js`），复测换条目后无残留弹窗。
- **待做（重要）**：`machineTree` 对「锡导线」这个 ghost 返回 **null** → 建单列表里**没有** `CRAFT 基础线材轧机(机器物品)`，只有 `PLACE 基础线材轧机`。
  直接仿真 `gregtech:gt.blockmachines@351`（基础线材轧机 ×1）→ `UNKNOWN`（6000 节点/候选上限 64 预算耗尽，缺 橡胶 ×16 …）。
  嵌套 machineTree 求解器预算很小（`MAX_NODES_PER_TREE=900`，总量 1600 节点，≤1s）根本不够 → 机器物品子树缺失，PLACE 前的「造机器 CRAFT」任务也不会出现。
  → 下一步要么放大 machineTree 预算（需评估主线程耗时），要么对复杂机器物品给 partial/unverified 标记而不是 null。
- ghost 的「待建机器」电压门槛仍是硬性（`minTier > maxVoltageTier` 不 ghost）：把 `simulationMaxVoltageTier` 提高到 1 后 ghost 才出现；T0 配置下只有 T0 配方能 ghost。
- `autobuild_sim_voltage` 是新加的读/写仿真电压档工具（写等同游戏内设置，持久化到 gtnhrts.cfg）。

## 4. 2026-12-24 16:40 修正：回到最初规划（整树任务粒度 + 整树 prepared plan）

### 事故（15:53 「128 橡胶条」工单）

- 15:53:17 建单 4 条：`[1] PLACE 蒸汽提取机 → [2] CRAFT 生橡胶粉×384 → [3] PLACE 蒸汽合金炉 → [4] CRAFT 橡胶条×128`。
  这条列表违反 §4.3：**中间子合成（生橡胶粉）被单独编号成 CRAFT 任务**，整棵树被拆成两个独立 job。
- `[2]` 跑完后 384 粉成了库存；`[4]` 重新按库存规划 → 日志 `开始自动生产 128x …（共 1 阶段）… Stage #1 [蒸汽合金炉] 128x -> 128x 橡胶条`。
  合金炉 2 个输入槽只能装 64 粉 + 64 硫 → 做 21 条后粉剩 1（<3）→ 缺料停机 → 15:53:46.5–58.8 每 2.5s 一次「收货/补料」共 8 次，
  没有一次 `Loading`、没有一次 `Partial collect` → `collectedOutput` 0/128 → 第 8 次 `emptyCollectVisits>=8` → 15:54:00 `stalled (0/128…)`。
- 另：15:53:01 的仿真快照（serial 46，14:56:46 算的）里两台机器已不在（14:55:52 RowReclaim）→ `ghostCount=2`、`hasPlan=false`，
  树页显示「缺机器」；15:53:17–42 PLACE 补好机器后没有再仿真 → 页面一直是旧快照。

### 修正（本轮代码）

1. **`CraftOrderPlanner.flatten`**（重写）：只出 `PLACE`（缺机器，后序，同一 machineId+minTier 去重）
   ＋（`machineTree != null` 时）其前的 `CRAFT 机器物品 ×1` ＋ **最后唯一一条** `CRAFT 根目标 × targetCount`。
   中间节点不再生成 CRAFT 任务。示例：`[1] PLACE 提取机 → [2] PLACE 合金炉 → [3] CRAFT 橡胶条×128`。
2. **`CraftOrderRuntime.startPendingCraft`**：预检通过后走整树路线 ——
   `FeasibilitySimulator.replayWitness(result, stock, stations, InGameRecipeSource.get(), cell, feet, cancel)` →
   多阶段 `ProductionPlan` → 建队列条目 → `TaskManager.startQueueEntryWithPreparedPlan(index, plan, stock, context)`
   （= `SimulationUiApi.order()` 同一条路；`QueuePlanCache.context(...)` 组装 context）。
   启动成功记日志 `CRAFT … -> queue entry …（整树 plan，N 阶段）`；`replayWitness` 为 null 或 prepared 启动返回 false 时回退原 `CraftingUiApi.startQueueEntry(index)`。
3. **补料诊断 + active 真值**（`MachineProcessAction`）：
   - `WAIT_AND_COLLECT` 里 GT 单方块的 `active` 改读**服务端真值 TE**（新 `truthTile(te)`，走 `GtMachineInspector.truthWorld`；
     原 `isStationWorking(te)` 读的是客户端 TE，可能滞后）。
   - 每次访问首次遇到 `hasRemainingInputsToLoad()` 时打一条 `[MachineProcess] TopUpCheck <机器>: active(truth)=… active(client)=… tried=… insertSolid=… emptyInputSlots=… remaining=[物品 need= carried= inMachine=]`
     —— 用来实机确认「为什么有剩余原料却不补料 / 不收料」。
4. 文档：contract 的 flatten / CRAFT 执行描述已按 §4.3 更新。

### 状态

- `reobfJar` 构建成功（`build-treeplan2.log`，16:31，`build/libs/gtnhrts-0.1.8.29.jar`）。
- 游戏已停 → **未热载、未实测**（用户：先做，不启动）。下次开游戏后：热载 `craftorder/*` + `MachineProcessAction`，重跑一单「橡胶条×128」看
  日志里是否出现 `整树 plan，N 阶段`，以及 `TopUpCheck` 输出。

---

## 5. 2026-12-24 20:30 修正：「目标是合成，不是合成到」（`craftGoal`）+ 审计修正

用户口径：目标 ×N = **新合成 N 个**（不是把库存凑到 N）。根目标库存不抵扣；中间原料照旧可吃库存。

### 改动
- `FeasibilitySimulator.Options.craftGoal`（默认 false 保留旧口径/旧测试）；`Engine.run()`：
  `covered = craftGoal ? 0 : takeRootStock(...)`、`need = targetCount - covered`；`SimulationResult.craftGoal` 随结果传递
  （`withElapsed` 也要带）；`replayWitness` 的库存兜底分支加 `!craftGoal` 条件。
- `SimulationUiApi`（`runSimulation` 的 Options）与 `CraftOrderRuntime.simulateForPreflight` 设 `craftGoal=true`。
- `CraftOrderTask`：加 `public int startStock = -1;`、`public boolean root;`。
- `CraftOrderPlanner.craftTask`：`t.root = root;`（根目标 task=root；机器物品子树=false）。
- `CraftOrderRuntime.startPendingCraft`：
  - 根任务不再因「库存 >= count」跳过（「库存已满足」只留给 `root=false` 的机器物品子树 CRAFT，不额外多造机器）。
  - `startStock` **只在真正要起队列条目前**记录（预检 BLOCKED / busy 等待不记，免得期间别人产出的目标库存被算成「已新产出」）。
  - 完成判定（条目消失 / 条目还在但无自动任务）：根任务看 `have − startStock >= count`；非根保持旧 `have >= count`。
  - 不再做「按已产差额只补差额」的 `activeNeed` 方案（审计：重试残留旧队列条目 + transient 重启失效）→ 重试仍按整 count 预检/起单；
    已知限制：**执行中途失败后 retry 会再合 count 个（不扣上次已产差额）**。
- `WorkflowRuntime`（W6）：FILL_WATER 三处倒水 `take = min(缺口, 已有)` 之后 `task.progressTotal = Math.max(1, take)`
  （L927 start→put、L1119 fetch→put、L1173 waterfill→put）；进度显示「本单请求/最多倒几桶」，不再缺口 8 桶却显示 8/8。
  （`take` 是传给 PutItemAction 的请求量，不保证全倒；`REFUEL/CLEAR_ASH` 的同类口径与「到水位已达标」no-op 未改。）

### 审计结论（三位只读审计，改前）
- `FeasibilitySimulator` 的 craftGoal 方案通过；`JobReservations` 不会为固体目标额外保留 target（旧稿说法已纠正；无需改）。
- 修正了 `startStock` 记录时机、机器物品子树误按新口径多造、以及重试差额方案的复杂度（改为不做差额）。
- `CraftOrderRuntime.countStock` 只 `equals`（矿辞/通配 key 目标在差额场景不精确；首跑仍按 count 做）→ 已知限制。
- 若目标本身是熔炉燃料（煤/木炭等）且走熔炉：`checkFurnaceFuel`/燃料选取不排除目标，可能把已有目标当燃料烧掉 → 已知边界（既有，未改）。
- 行为变化：有库存但无配方且不可采的目标 → 旧「FEASIBLE/已有库存」变为 INFEASIBLE；可采且有库存 → FEASIBLE+GATHER（不可下单）。与新口径一致。

### 状态
- `reobfJar --offline` 20:33 成功；`gtnhrts-0.1.8.29.jar` 24,238,769 B，SHA-256 `DE62E9EA…FBE75`；
- hot/classes 已同步为**新 jar 全部 3572 个 gtnhrts class**（0 mismatch / 0 notInJar；原本今天的 166 个热载类被整体升级成完整新包）；
  实例 mods 的 gtnhrts jar **未换**（仍 12-23 旧包）。游戏关着换的 jar/类；**未实测**。
