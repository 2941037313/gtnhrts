# 合成树工单 S1–S3：团队共享契约（2026-12-24，实施中）

设计定稿见 [2026-12-24-craft-tree-machine-placement-workorder.md](2026-12-24-craft-tree-machine-placement-workorder.md)。
本文件是并行实施时的**接口契约**：字段名一旦写到这里，前后端都用这些名字，不要自创同义字段。

## 0. 环境

- 源码 `C:\Users\10067\Documents\gtnhrts\.work\gtnhrts-src`（Windows，PowerShell）。游戏在跑，web `http://127.0.0.1:8787` 托管 `autobuild-web/dist`，工具 API `http://127.0.0.1:25575/api/v1/tools/call`（POST `{name, arguments}`）。
- Java 构建：`$env:JAVA_HOME='...\PrismLauncher\java\java-runtime-epsilon'; $env:GRADLE_USER_HOME='...\gtnhrts\.work\gradle-home'; .\gradlew.bat reobfJar --offline --console=plain`（约 80s）。**只 lead 负责构建/热部署**，其他人不要跑 gradle、不要热载、不要动游戏数据。
- 前端：`cd autobuild-web; $env:npm_config_cache='C:\Users\10067\Documents\gtnhrts\.work\npm-cache'; npm run build`（约 2s；改完要 build 才生效，可直接 build）。
- 只读调查可用 `autobuild_*` 工具。不要下单/取消订单/删数据/放方块。测试需 lead 明确说；不要写测试文件。
- 未提交工作区有很多别人的改动，不要 `git checkout`/`git restore` 别人的文件。

## 1. S1：合成树 JSON 字段（`RtsCraftTreeAdapter.treeNodeJson`）

现有字段：`path,item{displayName,key,registryId,meta,...},required,stock,earlier,crafted,batches,missing,catalyst,unverified,
shortage,stationMissing,statusNote,station{displayName,machineId,tier,type,metaTileId,x,y,z,machineIcon?},recipe{pin,recipeId,machineId,machineName,kind,minTier,durationTicks,eut,requiredCircuit},machineIcon,children[]`。

**新增（S1，缺机器 = ghost 站点）**：

| 字段 | 类型 | 含义 |
|---|---|---|
| `ghost` | bool | 这个步骤用了「待建机器」（无真实站点）。false/省略 = 真实站点或无机器步骤 |
| `ghostMachines` | array | 仅 `SimulationResult` 顶层/工具返回：本次用到的 ghost 机器列表 `[{machineId, machineName, minTier, deviceId, itemKey, count}]` |
| `machineName` | string | 承担该工序的机器名（有 recipe 且有机器时都给；可以是 `recipe.machineName`） |
| `machineItemKey` | string | ghost 时机器物品的 canonical key（`BuildDeviceCatalog.forMachineCandidates(machineId,minTier)` 的第一个候选的 `itemKey.canonicalKey()`）；没有候选则空 |
| `place` | object\|null | ghost 时：`{title:"放置 蒸汽熔炉", machineId, machineName, minTier, deviceId, itemKey}` |
| `machineTree` | object\|null | ghost 时：机器物品(×1)的生产子树（同一套节点 JSON），没有可行路线则为 null |

- `ghost` 节点的 `station` 仍然是 `null`（不要伪造 WorldStation 的坐标）；`machineIcon` 要给出（用 `machineItemKey`，或 recipe kind 兜底）。
- 真实站点节点 `ghost=false`，`machineName`=站点 displayName / recipe.machineName。
- `SimulationResult` 新字段：`ghostMachines`（List，同上）；`ghostCount()`（int）。`replayable()` 在 ghostCount>0 时**必须 false**（不能 replay 成可执行 plan）。`status` 仍是 `FEASIBLE`（有 ghost 的完整树）。
- 成功标准（只读验证）：`autobuild_tree_simulate`→`autobuild_tree_sim_status` 对**需要缺机器的物品**返回 `status=FEASIBLE`、`witness` 里有 `ghost=true` 的步骤且有 `machineTree` / `place`、`hasPlan=false`；对已有机器的不受影响（无 ghost）。

## 2. S2：合成树工单模型（新包 `com.gtnhrts.craftorder`）

新包，纯 lead 之外的新文件，避免和其它并行改动冲突。

```java
// CraftOrderTask（缓存任务列表里的一行）
class CraftOrderTask {
  int seq;                 // 1-based 工单编号 [1][2][3]…
  String kind;             // "CRAFT" | "PLACE"
  String title;            // 展示："合成 熔炉 ×1" / "放置 熔炉"
  String itemKey;          // CRAFT：物品 canonical key（有的话）
  String itemName;         // 物品本地化名
  int count;               // CRAFT 数量
  int startStock = -1;     // CRAFT（根）：真正开始执行前的目标库存基线；-1=未记录（旧工单/尚未开始）
  boolean root;            // true=根目标 CRAFT（×N=新合成 N 个）；false=机器物品子树 CRAFT（库存已有即可跳过）
  String machineId;        // PLACE / 机器相关：machineId（如 gt.recipe.furnace）
  String machineName;      // 机器名（如 蒸汽熔炉）
  int minTier;
  String deviceId;         // PLACE：BuildDeviceCatalog 的 device id
  String state;            // PENDING / RUNNING / DONE / FAILED / BLOCKED / SKIPPED
  String detail;           // 原因 / 说明
  boolean repaired;        // 是否被「同号修复」改写过
  String origin;           // "INITIAL" | "REPAIR"
  String createdAt; // ISO 字符串或 long ms，展示用
}

class CraftOrder {
  String id;               // uuid
  String title;            // "合成 石头 ×1"
  String targetItemKey; String targetName; int targetCount;
  String state;            // ACTIVE / BLOCKED / DONE / FAILED / CANCELLED
  String pointerTaskId;    // 当前任务 seq（int）或 -1
  List<CraftOrderTask> tasks;
  List<CraftOrderHistory> history;   // {seq, kind, title, state, detail, at}
  String lastError; String createdAt; String updatedAt; String worldKey;
}
```

- **`CraftOrderPlanner.flatten(witnessJson, targetItemKey, targetName, targetCount)`**：把 witness 树（`RtsCraftTreeAdapter.treeNodeJson` 产出的那套）压成缓存任务列表：
  - **【2026-12-24 16:40 修正，以 `2026-12-24-craft-tree-machine-placement-workorder.md` §4.3 为准】** 一条 CRAFT 任务 = 一个目标物品；
    它的中间产物 / 子合成 / 批次都属于这条任务**内部**（多阶段 ProductionPlan），不再各自编号。
  - 只生成缺机器的 `PLACE`（后序，先内层机器；`ghost=true` 节点；`machineName/deviceId/machineId/minTier` 来自 `place`）与
    （若 `machineTree` 可解）其前的 `CRAFT 机器物品 ×1`。
  - 最后一条：`CRAFT 目标物品 ×targetCount`（**唯一**的 CRAFT）。
  - 示例（目标 A，A 要机器 B，B 物品可造且 B 的配方也要机器 N 可造）：
    `[1] CRAFT(N物品) → [2] PLACE(N) → [3] CRAFT(B物品) → [4] PLACE(B) → [5] CRAFT(A)`；
    若 B、N 机器物品都在库存 → `[1] PLACE(N) → [2] PLACE(B) → [3] CRAFT(A)`（3 条，正好「缺机器 3 步」）。
- 同一台机器（machineId + minTier）只放一次（去重）。
- **【2026-12-24 20:30 口径：「目标是合成，不是合成到」】** 根目标 CRAFT ×N = **新合成 N 个**（根目标库存不抵扣；
  库存已有 21 个橡胶条时「×128」仍做 128 个，完成库存 149）。中间原料照旧可吃库存。`CraftOrderTask.root=true` 的
  根任务：`startStock` 在真正起队列条目前记录目标库存基线，完成判定 = `当前库存 − startStock >= count`（不是绝对库存）；
  `root=false` 的机器物品子树 CRAFT 保持旧口径（库存已有即跳过，不额外多造机器）。
  对应仿真：`FeasibilitySimulator.Options.craftGoal=true`（`SimulationUiApi` / `CraftOrderRuntime.simulateForPreflight`）
  → 根目标 `stockCovered=0、needed=targetCount`；旧测试/旧调用方默认 `craftGoal=false` 不受影响。
- **`CraftOrderStore`**（单例，`get()`）：`list()`, `get(id)`, `put(order)`, `remove(id)`, 持久化到 `config/gtnhrts/craft_orders.json`（参考 `StorageAccessConfig` 怎么拿 mcDataDir；Gson 序列化）；加载容错。
- **`CraftOrderService`**（单例 `get()`）：`createFromSimulation(entryId)`/`create(targetItemKey, targetName, count)` → 用当前 `SimulationUiApi.getSnapshot()` 的 `witness/partialTree` 扁平化建单并保存；
  `cancel(id)`, `retry(id)`，`snapshot()` → JSON 数组给 jobs 页。
  - 首发：**下单只负责建单 + 缓存任务列表**（pointer=-1 / 第 1 条 PENDING 状态即可；真正执行由 S3 的 runtime）。
- **JSON（给 jobs 页和工具）**：
  ```
  { orders: [ { id,title,targetItemKey,targetName,targetCount,state,pointer,lastError,createdAt,updatedAt,
                tasks:[{seq,kind,title,itemKey,itemName,count,machineId,machineName,minTier,deviceId,state,detail,repaired,origin}],
                history:[{seq,kind,title,state,detail,at}] } ] }
  ```
- **工具**（由 lead 在 `AutoBuildTools` 注册；你只要提供静态入口给 lead 调用）：
  - `autobuild_craftorder_create {entryId?}` → `CraftOrderService.get().createFromSnapshot(...)`
  - `autobuild_craftorder_status {}` → `CraftOrderService.get().snapshotJson()`
  - `autobuild_craftorder_cancel {id}`
  请在 `CraftOrderService` 上写 `public static String statusJson()` / `public JsonObject/JsonElement ...` 供 `AutoBuildTools` 一行调用。JSON 里带 `ok:true`。具体方法名在完成报告里写清。
- **TaskKind**：`src/main/java/com/gtnhrts/task/TaskKind.java` 新增 `PLACE`（枚举 + isPhase1 可留 false）。这个文件只有 s2-model 改。

## 3. S3：执行循环（`CraftOrderRuntime`，s2-model 之后）

- 轮询挂在 `TaskManager.onClientTick`/或由 lead 接 line；受 `WorkflowGate.get().allows(now)` 门控。
- 指针指向当前 seq：
  - **pre-flight**：用当前状态重新仿真当前任务的目标（CRAFT：该 item ×count 的 `FeasibilitySimulator`/`SimulationUiApi` 快照）；仍可行 → 执行；不可行 → 原因路径修复/报故障。
  - **执行**：`CRAFT` → 确保 ProductionQueue 有该 item ×count 的 entry（无则加）→ **整树路线**：`FeasibilitySimulator.replayWitness` 得多阶段 `ProductionPlan` →
    `TaskManager.startQueueEntryWithPreparedPlan(index, plan, stock, context)`（= `SimulationUiApi.order()` 同一条路；失败再回退 `CraftingUiApi.get().startQueueEntry(idx)`）；
    `PLACE` → `BuildOrderManager.submitOrder(...)`/`autobuild_row_build` 用 BuildDeviceCatalog.byId(deviceId) count=1（找可用工作区、facing 用区域）。
  - 完成检测：CRAFT → 队列 entry 状态 / 库存；PLACE → BuildOrder DONE（`findOrder`）。轮询间隔 ~1-2s。
  - 失败 → 修复：记录 detail、写 history、`state=BLOCKED` 或 `FAILED`；最小实现：把失败原因写进 `lastError` 并 BLOCKED（不做自动插入修复也可，但要在 detail 明说）。
- 最小可用版优先：能建单 + 号码列表 + 单任务预测 + 顺序执行 CRAFT、PLACE。先把骨架写出来，逐项补齐。

## 4. 前端

- **树页（s1-frontend）**：`tree.js`、`src/components/TreeFlowChart.vue`、`src/views/TreeView.vue`、`style.css`（**只有 s1-frontend 改 style.css**）。
  - 点右侧物品 = 直接自动求解（`autobuild_tree_simulate`+轮询），不用点「仿真求解」。顶部「仿真求解」保留为「重算」。
  - 每个有机器的步骤显示机器图标（`machineIcon`，用 `window.GtnhIcons.make(key, ...)`）。
  - 点机器图标 → 调 `autobuild_station_info {x,y,z}` → 弹窗显示：机器名/类型/tier、坐标、维度、所属区域（label/scope/enabled）、是否已登记/已加载/是否在运行、维护状态、原因（ghost 时）。
  - ghost 节点：虚线样式「待建 · 机器名 T⌈tier⌉」，展开时显示 `machineTree` 子树与 `place` 的 PLACE 节点（小 chip「放置」）。`machineTree` 节点同样递归显示。
  - 有 `ghost` 的桥不应显示「可制作」；顶栏 chip 显示「仿真可行 · 需待建机器 N」之类。
- **工单页（s2-ui）**：`autobuild-web/jobs.js`、`jobsInner.html`（`src/views/JobsView.vue` 若需要）。在「工单」页顶部/单独区块显示 **合成树工单**：
  - 调 `window.__rts.tool('autobuild_craftorder_status', {})`（先容错：没有就隐藏该区块）。
  - 每条工单：标题、状态 pill、目标、进度（pointer/total）；展开/默认显示**编号任务列表** `[1] CRAFT … PENDING`、`[2] PLACE …`，带状态颜色、已修复标记、detail；history 可折叠。
  - 轮询（复用页面的 onShow 时取 + 每 2s）。
  - 保留原工单页逻辑不动。

## 5. 文件归属（避免并行冲突）

| owner | 文件 |
|---|---|
| s1-backend | `production/recipe/FeasibilitySimulator.java`, `production/recipe/RecipeTreeNode.java`, `external/RtsCraftTreeAdapter.java`（+可新增小类） |
| s1-frontend | `autobuild-web/tree.js`, `src/components/TreeFlowChart.vue`, `src/views/TreeView.vue`, `autobuild-web/style.css` |
| s2-model | 新包 `src/main/java/com/gtnhrts/craftorder/**`, `task/TaskKind.java`, S3 新文件 |
| s2-ui | `autobuild-web/jobs.js`, `jobsInner.html`, `src/views/JobsView.vue`（需要 css 时写在内联 style / jobsInner） |
| lead | `ai/AutoBuildTools.java`, `ai/AiToolSchema.java`, 其它接线、构建、热部署、只读验证 |
