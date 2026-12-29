# 工作流 v2：独立菜单 + 图编排器 + 入参机器监控 + 条件→任务列表→工单（2026-12-24 设计稿）

> 状态：**设计定稿（用户已确认规则，等确认后实施）**。
> 取代 `workflow-refuel-v1.md` 里「写死的 refuel 模板 + minWaterMb 守卫」这套；v1 仍然有效的部分继续沿用：
> 工单执行门控（`WorkflowGate` 自动/开/关）、SQLite 持久化、`PutItemAction` 的真实 GUI 交互、`startFetchFromStorage` 取料。
> 本文把用户 2026-12-24 下午连续拍板的结论落下来：工作流从工单独立成菜单（表格 + 图编辑器）；工作流本身不是工单，它按当前条件
> 生成**任务列表 → 工单 → 无需确认自动执行**；入参是设备列表 + 正则或单机；锅炉看护默认逻辑见 §3。

## 0. 用户已确认的结论（原话归纳，不得改）

- 工作流拆成独立菜单：**外层表格枚举所有工作流**，点进去是**图编排器**。
- **工作流本身不再注册为工单**；但**工作流的结果依然是工单**：工作流触发后，根据当前条件得到任务列表，任务列表形成**工单**，**无需确认自动执行**。
- **入参 = 机器监控**：设备列表 + 正则匹配，或单一设备。不用另建规则；配了这个工作流就一定生效；**一个工作流能管多台机器**。
- 工作流由**解析器**解析并加载：分为 **触发条件 / 判断条件 / 任务输出**，不写死在 Java 里。
- 燃煤锅炉看护的规则：**水 < 4 桶 → 补水到 8 桶；煤 < 48 → 补煤；灰 > 32 → 清灰；水低或煤低时顺便清灰。**
- 默认值已确认：1 桶 = 1000 mB（4 桶 = 4000、8 桶 = 8000）；煤补到 64；清灰清空；一张工单内顺序 **补水 → 清灰 → 补煤**。

## 1. 概念模型

| 概念 | 是什么 | 存哪 |
|---|---|---|
| 工作流定义 WorkflowDefinition | 图 + 入参 + 间隔；独立菜单里编辑 | `workflow_definitions.spec_json` |
| watcher（监控绑定） | 「某条工作流 × 某台匹配到的机器」的只读评估器；每 interval 读一次机器状态 | 从定义 + 世界推导（内存，进世界重建） |
| 工作流工单 WorkflowRun | 一次触发生成的任务列表 → 标准工单（`source=workflow`）；自动执行；有任务列表/进度/状态 | `workflow_runs` 表 + 工单库存档 |
| 任务 Task | 工单里的一条：`FILL_WATER` / `CLEAR_ASH` / `REFUEL` | 工单 JSON 内 |

- 工作流定义不是工单 → 不出现在工单页。
- 一次触发 → 一张工单（出现在工单页）。
- 一条工作流 → 多个 watcher（每台匹配到的机器一个）→ 各自独立判断、各自开工单。

## 2. 入参（目标选择器）

定义里的 `input`：

```json
"input": {
  "type": "devices",
  "deviceIds": ["gregtech:gt.blockmachines@100", "gregtech:gt.blockmachines@101"],
  "nameRegex": "燃煤锅炉"
}
```

- `deviceIds`：设备列表（注册 id@meta，如小型/高压燃煤锅炉）；可空。
- `nameRegex`：设备显示名 / 注册 id 的正则；可空。
- 两个都有 → 同时满足（且）；至少一个非空。
- 单一设备：

```json
"input": { "type": "single", "dim": 0, "x": 327, "y": 5, "z": 220 }
```

- 匹配范围：已加载区块里的机器（读 tile entity 的 GT meta tile 名）。不匹配的不管。
- **配了就生效**：加载 / 换世界 / 放置事件 / 周期（如 60 tick）扫描，匹配到就挂 watcher；新放下的自动纳入；拆掉/改名自动移除；区块未加载 → 该目标本轮跳过（不判失效）。
- `workflow_rules` 表废弃（不再需要另建规则）；旧规则行迁移后不再读取。

## 3. 锅炉看护默认图（`wf.coal_boiler_care`）

节点：

- **入参（root / 触发）**：设备列表 `[gregtech:gt.blockmachines@100, …@101]` + `nameRegex: "燃煤锅炉"`（**一个工作流管所有锅炉**）。

判断条件（`field op value`）：

| 条件 | 表达式 |
|---|---|
| C1 水低 | `water.mb < 4000` |
| C2 煤低 | `fuel.count < 48` |
| C3 灰多 | `ash.count > 32` |

任务输出（`kind` + 参数）：

| 任务 | kind | 参数 | 完成判据 |
|---|---|---|---|
| T1 补水 | `FILL_WATER` | `container: minecraft:water_bucket`，`toMb: 8000` | 重读 water.mb ≥ 8000（或明显增加） |
| T2 清灰 | `CLEAR_ASH` | `slot: 3` | 重读 ash.count == 0 |
| T3 补煤 | `REFUEL` | `item: minecraft:coal`，`meta: 0`，`fillTo: 64` | 重读 fuel.count ≥ 64 或缺口已 ≤ 16 |

边（条件 → 任务 的含义：条件成立 → 把该任务加入本次任务列表）：

```
C1 ──→ T1(补水到 8 桶)
C1 ──→ T2(清灰)
C2 ──→ T3(补煤到 64)
C2 ──→ T2(清灰)
C3 ──→ T2(清灰)
```

- 边语义是 **OR**：一个任务节点可接多个条件（清灰 = 水低 或 煤低 或 灰>32，任一成立即加入）。
- C1、C2 都成立 → T2 只加一次（按任务 kind + 参数去重）。
- **「顺便清灰」**：C1/C2 成立时 T2 进任务列表；执行前重读 `ash.count`，若为 0 → 该任务直接 DONE（no-op），不动手。
- 同一轮命中多个任务 → 一张工单；顺序 **补水 → 清灰 → 补煤**（用户确认）。

例：

- 水 3000 / 煤 40 / 灰 10 → 工单 `[补水到 8000, 清灰, 补煤到 64]`
- 只有灰 40 → 工单 `[清灰]`
- 只水低 → 工单 `[补水到 8000, 清灰(灰为 0 则跳过)]`

## 4. 图与解析器

### 4.1 图 JSON（存 `workflow_definitions.spec_json`）

```json
{
  "schema": 1,
  "id": "wf.coal_boiler_care",
  "name": "燃煤锅炉看护",
  "intervalTicks": 20,
  "input": { "type": "devices", "deviceIds": ["gregtech:gt.blockmachines@100", "gregtech:gt.blockmachines@101"], "nameRegex": "燃煤锅炉" },
  "nodes": [
    { "id": "c_water", "type": "condition", "field": "water.mb", "op": "<", "value": 4000 },
    { "id": "t_water", "type": "task", "kind": "FILL_WATER", "params": { "container": "minecraft:water_bucket", "toMb": 8000 } }
  ],
  "edges": [ { "from": "c_water", "to": "t_water" } ],
  "order": ["t_water", "t_ash", "t_fuel"]
}
```

- 节点类型：`condition`（field / op / value）、`task`（kind + `params` 参数对象）。入参作为图的根（由 `input` 字段生成，编辑器画在最上方）。
- 后置可选：AND 组合（`group` 节点）——本期不必须；当前规则只需 OR。
- `order`：任务优先级（默认 补水 → 清灰 → 补煤）。

### 4.2 解析器（`WorkflowSpecParser`）

- `parse(json) → CompiledWorkflow` 或 `List<SpecError>{path, message}`。
- 严格校验：
  - `schema == 1`；id / name 合法；`intervalTicks > 0`；
  - `input`：type 合法；devices → deviceIds / nameRegex 至少一个非空；regex 能编译；single → 坐标合法；
  - `nodes`：id 唯一；type ∈ {condition, task}；condition 的 field 必须在「字段注册表」里；op ∈ {==, !=, <, <=, >, >=}；value 类型匹配；task 的 kind ∈「任务注册表」且参数合法；
  - `edges`：from/to 存在；本期只允许 condition → task；不能有重复边；
  - 至少一个 condition、一个 task；每个 condition 至少一条出边、每个 task 至少一条入边（否则报「空分支 / 无任务」）；
  - `order` 里的 task 必须存在、不能重复。
- 错误处理：定义标为 invalid + 记录错误；**不加载 watcher、不影响其它定义**；保存失败不动运行中的旧版本。
- 加载：`WorkflowSpecLoader`（DB / 默认资源）→ 解析 → `CompiledWorkflow`（分支求值表）；变更时重编译并重建 watcher。
- 新增只读目录 `autobuild_workflow_meta`：字段（key/label/类型/单位）、算子、任务 kind 及参数 schema —— 给图编辑器下拉用。

### 4.3 字段注册表（锅炉，首批）

| key | 含义 | 来源 |
|---|---|---|
| `water.mb` | 水量 mB | `mFluid.amount`（现有 `readBoilerWaterAmount`） |
| `water.capacityMb` | 16000 | `getCapacity()` |
| `fuel.count` | 2 号槽里「配置的燃料」数量 | `mInventory[2]` |
| `ash.count` | 3 号槽数量 | `mInventory[3]` |
| `temperature` | 温度 | `mTemperature` |
| `dryBoil` | 是否干烧过 | `mHadNoWater`（防干烧爆炸，可作条件） |

### 4.4 任务注册表

| kind | 参数 | 执行器 |
|---|---|---|
| `FILL_WATER` | container, toMb | `TaskManager.startPutItemIntoContainer(target, containerKey, n)`；`PutItemAction` 已有 FluidSlotSyncHandler 倒流体槽的逻辑；桶数 = ceil((toMb − water.mb) / 1000) |
| `CLEAR_ASH` | slot (3) | 新动作：开锅炉 GUI，shift-click 3 号槽把灰烬取到背包 |
| `REFUEL` | item, meta, fillTo | 现有 `startPutItemIntoContainer(coal)`（PutItemAction 已有干烧守卫） |

## 5. 运行时

### 5.1 watcher 评估

- 每 `intervalTicks`（20）对每台匹配机器读一次快照 → 求值：
  - 每个 condition 求值 → 命中集合；
  - tasks = 命中条件后继 task 的并集，按 `order` 排序、按 kind + 参数去重；
  - 空 → 什么也不做；
  - 该 watcher 已有在制工单 → 不重复开单（更新 lastError / 等待信息）；
  - 否则创建工单（5.2），**自动开始**。
- 一工作流多台机器：每个 watcher 独立、互不串。
- 目标 MISSING / NOT_LOADED → watcher 休眠，不判错。

### 5.2 工单生成与执行

- 工单：`id = wfrun:<uuid>`，`title = "<工作流名> · <目标名> @(x,y,z)"`，`template = "workflow"`，`source = "workflow"`，`goal = null`，`readOnly = false`；
  任务列表 = 上面算出的任务（kind，title 如「补水 8 桶 → 小型燃煤锅炉 @…」，state PENDING）。
- **无需确认**：创建后 state=QUEUED，由 workflow runner 自动开始第一个任务；受现有全局「工单执行」门控（自动/开/关）约束（自动档要空闲 5s；这是暂停开关，不是确认弹窗）。
- 任务串行：一个 DONE 才下一个；每个任务完成用快照重读核验；动作失败 / 条件不满足 → 任务 FAILED/BLOCKED → 工单 BLOCKED/FAILED（带 lastError）。
- 全部任务 DONE → 工单 DONE → 进工单历史。
- 工单活动期间不重复触发；工单终态后 watcher 回到观察（下一 interval 再评估）。
- 重试：失败后建议冷却（interval × N），不要每个 interval 都开新单；具体见 §10。

### 5.3 与现有「工单」的关系

- 删除 `WorkflowRuntime implements WorkOrderSource`（常驻 `flow:*` 行不再出现）。
- 新 `WorkflowRunSource implements WorkOrderSource`，`RtsSources` 里换成它：快照包含上述工单 → `autobuild_jobs_status` / 工单页 / `WorkOrderStore.sync` 归档全走现有通道。
- 工单页里 `o.workflow` 的常驻节点展示删掉；`template=workflow` 的工单按普通工单展示（任务列表、state、进度）。
- 自动建造页的「工单执行」门控保留。
- 旧 `flow:*` 常驻记录：不再作为工单显示；迁成 watcher 状态；旧记录标取消 / 归档。

## 6. UI

### 6.1 菜单

`App.vue` 侧栏在「工单」后加 **「工作流」**；`router` 加 `/workflows`、`/workflows/:id`（编辑）。

### 6.2 工作流表格（`WorkflowsView.vue`）

列：名称 | 入参（设备 / 正则 / 单机）| 条件数 / 任务数 | 间隔 | 启用 | 监控中（匹配机器数）/ 运行中工单 | 最近状态·错误 | 操作（编辑、启用/停用、删除）。

- 顶部「新建工作流」；点行 → 图编辑器；展开行显示匹配机器列表（名称、坐标、watcher 状态、lastError）。
- 「最近工单」→ 跳工单页。

### 6.3 图编辑器（`WorkflowEditorView.vue`，Vue Flow）

- 画布：顶部固定根节点「入参 / 触发」；condition / task 节点可拖、可删；从 condition 右边 handle 拖到 task 左边 handle 建边。
- 左 palette：条件节点、任务节点；右 inspector：选中节点 → condition（字段下拉、op、value）/ task（kind 下拉 → 参数表单，来自 `autobuild_workflow_meta`）。
- 顶部：入参配置（设备列表多选 + 正则 / 单机坐标）、intervalTicks、保存、校验、启停。
- 校验失败：返回的 `SpecError.path` 高亮到节点 / 字段，不保存。
- 保存 → `autobuild_workflow_save {spec}` → 解析校验 → 写 `spec_json` → 重新加载 / 重建 watcher。

### 6.4 工具

`autobuild_workflow_list`（defs + 运行态）/ `autobuild_workflow_get {id}` / `autobuild_workflow_validate {spec}` / `autobuild_workflow_save {spec}` / `autobuild_workflow_enable {id, enabled}` / `autobuild_workflow_delete {id}` / `autobuild_workflow_meta` / `autobuild_workflow_instances {id?}`。
（旧 `workflowConfig` 在 jobs_status 可留一小段时间兼容；新页面用新接口。）

## 7. 数据与迁移

- **新表 `workflow_specs`**（`id` PK, `spec_json`, `enabled`, `updated_at`）—— v2 的定义存储。由 `WorkflowSpecStore` 第一次使用时 `CREATE TABLE IF NOT EXISTS` 自建（不动 `RtsDatabase.SCHEMA_VERSION`，热部署不必手工 DDL）。旧的 `workflow_definitions` / `workflow_rules` 两表**不再读**（legacy 保留原样）。
- **新表 `workflow_runs`**（`id` PK, `workflow_id`, `updated_at`, `json`）—— 整条 {@code WorkflowRun} JSON 覆盖写（`WorkflowRunStore`，同样自建表）。工单页/历史仍由 `TaskHub.snapshot` → `WorkOrderStore.sync` 归档。
- `workflow_orders`（v1 常驻记录）：不再读、不再显示为工单（旧 `flow:*` 记录留在表里/旧归档里）；旧 5 个 ACTIVE（`327,5,217/218/219/220/225`）自然由新 watcher 接管（设备选择器匹配 `gregtech:gt.blockmachines@100/@101` + 正则「燃煤锅炉」）。
- 默认定义：`WorkflowDefaults.defaultSpec()`（Java 内嵌图，`wf.coal_boiler_care`，§3）——首次 `workflow_specs` 为空时种子写入并解析校验。
- 迁移：旧 `template=refuel` 定义不再加载；旧 instance 不沿用。**不删旧表**。

## 8. 实施顺序（建议）

1. **解析器 / 模型**：spec 类型、parser、字段 / 任务注册表、meta 工具、单测（纯 Java）。
2. **读数与执行器**：`CoalBoilerAccess.Inspection` 扩展（water capacity / temp / dryBoil / ash）；`CLEAR_ASH` 动作；`FILL_WATER` 走 PutItem 流体路径验证。
3. **运行时**：watcher 评估 → 生成工单 → 自动执行；`WorkflowRunSource` + 取消 `WorkflowRuntime` 的 WorkOrderSource；旧规则退役。
4. **UI**：菜单 / 表格 / 图编辑器；工单页清理。
5. 迁移与默认资源；实机验证。
（中间可保留 v1 的 `refuel` 路径直到 3 验证通过 —— 若新定义未加载则 fallback。）

## 9. 风险 / 回滚

- 解析失败不能炸运行：invalid 定义不注册，保留上次有效；错误展示在表格里。
- 反复触发：任务做完条件仍成立（比如水补了但水位没上去）→ 会反复开单；需冷却 / 重试上限（§10）。
- 水容器来源：`minecraft:water_bucket` GUI 倾倒是否被锅炉 ModularUI 接受，需实机验证；若不行 fallback：水桶右键 `onRightclick`（1000 mB/桶）。
- 灰烬取出：新动作走 shift-click，背包满时需要阻塞或存箱。
- 热载：schema 变更（v10）热载下需手工补 DDL；先备份 DB。
- 回滚：备份改动文件 + DB 行；保留 v1 定义 / 数据不删；撤掉新菜单路由即恢复原状（jobs page 恢复 workflow source 即可）。

## 10. 待定（下一轮问用户）

1. 失败 / 阻塞后的重试策略（冷却多久、连续几次后停）。
2. 正则匹配的具体对象（显示名 / 注册 id / 都算）。
3. 新建工作流是否从空白图开始（还是先只改内置锅炉图）。
4. 是否要 AND / OR 条件组节点（当前 only OR of conditions）。
5. 灰烬清出来放背包还是存附近箱子。

---

## 附录 A：另一条未决线 —— 槽位策略与状态监测（不在本稿范围，待确认）

用户 2026-12-24 下午的口径（原话归纳）：

- 规则：**槽位全序 = 行优先、行内槽号优先**：`11 → 12 → 13 → 21 → 22 …`；拿全序里第一个没被占用的槽。
- 若该槽「台账被占用 / 状态是坏的（世界里的方块已失效）」→ **先把它的状态重置（含管道状态）→ 回到未占用 → 再在这里搭**；
  **不能**跳去 `12`，也不能另开一行做 `21`。
- 只有符合规定的排1 **完全不能用了**（没有任何可用空槽）才去排2 / 新排。
- 根因在「**槽位策略 + 状态监测**」：当前 `syncRowStatuses` 不会把被拆的 `BUILT` 槽清回 `FREE`，台账与世界不一致；
  不能再加「整排已死跳过 / 管线无依附跳过」这类补丁（上一轮加的要去掉），也不做孤立管线垫支撑的补丁。

待落地的方向（详见上一轮对话的规划，尚未动手）：

1. **状态监测**：每 2 秒 + 分配前对账（已加载区块）；`BUILT` 槽机器格空、或有管线的排管线格空 → 槽失效 → 清空记录：`state=FREE`、`order_id/device_id=NULL`、写日志 `[RowReclaim]`；重算排状态；不受 `WorkflowGate` 门控影响。
2. **重置含管道状态**：清 `RowSupplyScaffolds.REWIRED_COUNTS[rowId]`（行级「已重连」缓存）；清该槽 machine/line 格上的旧投影（含 FAILED 的「建设管线 / 建设供能」）；残留旧管线保留并重连。
3. **槽位分配**：`AutoBuildTools.rowBuild` 删掉「整排已死 → 跳过」「管线无依附 → 跳过该槽」；按排登记顺序 + 槽号顺序取全序第一个 FREE 且 `pendingCellUsable` 的槽；没有任何可用空槽才看下一条排 / 新排。
4. 数据：只改 `work_row_slots` 失效记录（回 FREE、清 order_id/device_id）；不动 schema、不手动改世界方块。

## 11. 实施记录（2026-12-24 下午，已热载；未打正式包 / 未 git commit）

### 11.1 槽位重构（已落地）

- `RowRegistry.clearSlot(rowId, slotIndex)`：`state=FREE, order_id=NULL, device_id=NULL`。
- `RowSupplyScaffolds.reconcileInvalidSlots(mc, force)`：每 2 秒 + `rowBuild` 分配前 force 对账；`BUILT` 槽机器格空 /
  有管线的排 line 格空（仅已加载区块）→ clearSlot + `REWIRED_COUNTS.remove(rowId)` + 清 machine/line 格旧投影
  （`ProjectionManager.removeProjectionsIn`，含 FAILED）+ 重算 row 状态 + 日志 `[RowReclaim] … → 清空记录回 FREE`。
  由 `WorkflowRuntime.onClientTick` 调用（不受 WorkflowGate 门控）。
- `AutoBuildTools.rowBuild`：**删掉**上一轮两条跳过（整排已死 / 管线无依附）；分配前 force 对账；按排登记顺序 + 槽号从小到大取
  第一个 FREE 且 `pendingCellUsable` 的槽；无非 => 才下一条排 / 新排。`AutoBuildTools` 的 rowBuild 还会走 `RowBuildApi` 的
  PLACE 路径（同一条策略）。
- 实测：热载后 14:02:51–52 对账把排 `786e6e11` 槽 0–5（328–333,5,221）清空回 FREE（排变 PLANNED），另有多条旧排被清；
  `autobuild_row_build {areaIndex:0, deviceId:gt-mte-109, count:1}` → `reused=1, new=0, rows=0`，槽 **index 0 @(328,5,221)**
  （排1 槽0，不再是 334 或排2 的 330,5,226）；随后 cancel，槽回 FREE。该次测试短暂放下了槽0 的管线 (328,5,220)（正常补线）。

### 11.2 工作流 v2（已落地）

- 新 `com.gtnhrts.workflow.spec`：`WorkflowSpec / WorkflowSpecParser / WorkflowParseResult / WorkflowMeta / WorkflowDefaults`
  （Gson 2.2.4 兼容；默认图 `wf.coal_boiler_care` 解析通过）。
- `WorkflowRuntime` 重写：`workflow_specs`（spec_json）加载/种子；区块扫描（按 `chunkTileEntityMap`，不用 loadedTileEntityList ——
  GT5U 客户端的 loadedTileEntityList 里没有 BaseMetaTileEntity）；设备匹配（deviceIds `gregtech:gt.blockmachines@100/@101` +
  nameRegex 燃煤锅炉，实测 5 台锅炉全部匹配：327,5,217/218/219/220/225）；字段表（water.mb/water.capacityMb/fuel.count/
  ash.count/temperature/dryBoil）→ 条件命中 → `tasksToRun`（OR 入边、order 排序、去重）→ 生成 `WorkflowRun`
  （`wfrun:<16hex>`，自动 QUEUED→RUNNING）；在制同目标不重复开单；失败 3 次 suspend、next check 冷却 2×interval。
- 新 `WorkflowRun / WorkflowRunStore(workflow_runs) / WorkflowSpecStore(workflow_specs) / WorkflowRunSource`；
  `RtsSources` 改用 `WorkflowRunSource`；`WorkflowRuntime` 不再 implements WorkOrderSource（常驻 flow:* 不再出现在工单页）。
  `Task.kindText`（FILL_WATER/CLEAR_ASH/REFUEL 文字 kind，不改 TaskKind 枚举）；TaskSnapshotJson / WorkOrderStore 用 kindText。
- `CoalBoilerAccess.Inspection` 扩展（waterCapacity/temperature/hadNoWater/ashStack）；`ClearAshAction` + `TaskManager`
  `startClearContainerSlot/isDirectClearActive`（GUI shift-click 3 号槽）；FILL_WATER 走 `startPutItemIntoContainer(水桶)`；
  REFUEL 走原 PutItemAction。
- 工具：`autobuild_workflow_list/get/validate/save/enable/delete/meta/instances`（`validate` 永 `ok:true,valid,...`；
  `save` 校验失败 `ok:true,valid:false,errors`）。
- UI（wf-ui）：`WorkflowsView.vue`（表格：名称/入参/条件·任务/间隔/启用/监控中·运行中/最近错误/操作 + 行展开 watcher 与 runs）
  + `WorkflowGraphEditor.vue`（Vue Flow：入参根 + 条件/任务节点 7 个、5 条边、属性面板、order 上下移、校验高亮）；侧栏「工作流」；
  jobsInner 去掉 `o.workflow` 常驻节点展示。build：`dist/assets/index-B43xgJpJ.js`。
- 实测：`/#/workflows` 表格 1 行（监控 5 / 运行中 0）；点编辑进入 `/#/workflows/wf.coal_boiler_care`，Vue Flow 节点 7 / 边 5 正常。
  默认图当前读数：water 16000/15999、fuel 63/64、ash 0/1、温度 20、dryBoil 0 → 条件全不成立 → 无工单（健康）。
  冒烟：临时单机工作流 `wf.smoke_ash`（condition ash.count>0 → CLEAR_ASH）→ 生成 `wfrun:98116e96a3a54f45`
  → 14:16:13 清灰完成（灰烬 1 → 0，DONE）；`autobuild_jobs_status` 里出现该 wfrun 工单（CLEAR_ASH DONE），`flow:*` 数量 0；
  冒烟定义已删除（历史 run 仍在 workflow_runs / 工单历史，名字因测试时 PowerShell 编码显示为 `??-??`）。

### 11.3 已知 / 未完成

- 热载小坑：`WorkflowTargets`（旧匿名类）热换时 AnonymousClassPatchPlugin 报 `net.minecraft.world.World` NotFound，
  导致那一批 reload 卡住；已把 `WorkflowTargets*.class` 移出 hot-deploy 目录并重新触发 reload 后恢复（旧类未改动，新运行时不用它）。
  热载后新增实例字段为 null：`WorkflowRuntime.ensureInit()` 兜底（新字段非 final）。
- 自动化执行会等 `mc.currentScreen == null` 且 `TaskManager.isAutoControlActive()==false`（旧逻辑同样）；冒烟时等待约 1 分钟待
  用户界面关闭后才执行。历史 pending 记录：无。
- 未实机验证：FILL_WATER 的水桶 GUI 倾倒路径（当前 5 台水都是 16000 满，不触发）；REFUEL 的 v2 工单路径（现 63/64、未到 48 阈值）。
  两条都走既有 PutItemAction（此前 v1 实测过补煤 64 成功）。
- 待定：失败重试冷却/上限细节（现：失败 run 2×interval 后再评估、连续 3 次 suspend 直到条件恢复）、AND 组节点、灰烬去向
  （现进玩家背包；背包满则失败并给原因）。

### 11.4 2026-12-24 15:1x 追修：服务端真值朝向 + 「有货才去收」的输出槽感知

- **朝向事故根因**：`RowBuildFlow.ensureRowFacings` 原来只改 `mc.theWorld`（客户端 TE）。单人集成服里服务端还有一份
  TileEntity，服务端朝向没变 → 客户端每 2 秒被覆盖回来（日志 `排气口 NORTH → UP` 反复出现）→ 服务端排气口仍堵 → stalled。
  修：`ensureRowFacings` 改对 `MinecraftServer.getServer().worldServerForDimension(dim)` 的服务端 TE 做朝向修正 + markBlockForUpdate。
  验证：把服务端 frontFacing 强设 NORTH，5 秒内自动回到 UP，日志只出现一次。
- **输出槽感知（用户：不要再每秒去取货，能感知输出槽有没有东西）**：新增 `GtMachineInspector.truthWorld(World)`（集成服读服务端世界，
  多人服退回客户端）；`ActiveMachineRun.isWorkingInWorld` / 输出槽读取（`getSingleblockOutputItemCount/FluidAmount`、
  `getSingleblockOutputFluidAmount`）都改读服务端真值（实测客户端 active=false/36 个 而服务端 63 个）。
  `isReadyForVisit` 的「刚停机就收」「空闲达到 waitIdle 就收」两条，对 GT 单方块改为**先读输出槽**：空 → 不去开 GUI；
  只有输出槽有货（或读不到该类型 → 退回旧逻辑）才去收。`nextOutputCheck` 周期性核对仍保留（每 ≥100 tick，作 stall 探测）。
  非 GT 单方块（熔炉/焦炉/多方块）读不到输出槽 → 返回 -1 → 全程按旧逻辑放行。
- 另：`autobuild_status` 临时加 `currentScreen` / `openContainerWindowId`（诊断用）；`station_info.diag` 保留（client/server
  frontFacing/mainFacing/storedSteam/mStuttering/mNeedsSteamVenting/mProgresstime/mMaxProgresstime/mOutputBlocked/inventory…）。
  （【后记】1.2 之后已按用户口径改成「看机器状态」：`isReadyForVisit` 不再读输出槽阈值/不再空闲兜底；`singleblockOutputCountTruth` /
  `shouldVisitForSolidOutputSlot` 已无调用（本段只剩 `truthWorld/truthTile` 用于补料 active 真值仍有效）。）
- 实测状态：15:12 重试 `b4da96b0`（指针 [2] CRAFT 384 生橡胶粉）后，`get_status.autoActive=true` 但
  `currentScreen=GuiContainerCreative`（玩家开着创造物品栏）→ `等待玩家完成容器交互`，生产等待玩家关掉 GUI。

### 11.5 2026-12-24 15:25 用户定稿的两条「去收」规则

> 规则 1：**输出堵塞 → 去收**，不再判断 64 / 剩余需求等阈值（旧的输出产物占位也算）。
> 规则 2：**完成合成 → 也去收**。

实现（`ActiveMachineRun.isReadyForVisit` / `observeActivity`，`ProductionJob` wasCollect）：

- **规则 1**：GT 单方块输出槽（服务端真值）> 0 → 去收（`sinceVisit >= 10` 防同一趟连发）。原 4b 的「≥ 剩余需求 / ≥64 整组」
  阈值不再作为必要条件（逻辑仍保留，恒被「>0」覆盖）。
- **规则 2**：`completionCollectArmed` 边沿标记——观测到机器 active 时置 true；一次 `wasCollect` 收料结束清 false。
  `sawActive && !active && sinceVisit >= 5` 只在 armed 时触发 → 机器停着不动（比如排气口被堵）不会把「空闲」当成
  「刚完成」反复开 GUI 空收。
- GT 单方块的「空等到 waitIdle 就去看一眼」旧条件取消（改由规则 1/2 驱动）；熔炉/焦炉/多方块读不到输出槽 → 全按旧逻辑。
- `nextOutputCheck` 周期核对（≥100 tick）仍保留，用于 stall 探测。

### 11.6 2026-12-24 15:40「63 就会堵」+ 残留原料接手

- **用户纠正**：输出槽常常 63 就堵（本配方每批产 3 个：剩 1 格放不下下一批 → `checkRecipe` 不开工 → 机器停）→
  「判断 64」是错的。早已改成 **输出槽 > 0 即去收**（11.5 规则 1，读服务端真值），61/62/63 一律会收；阈值判断不再使用。
- **15:38 玩家关掉创造物品栏后暴露的新循环**：`Dispatching ASYNC` 每 3 秒一次（15:38:09–15:38:39）。
  原因：机器里残留上一轮的 **22× 粘性树脂（输入槽）+ 63× 生橡胶粉（输出槽）** → 新 job 的 LOAD_ONLY 打开 GUI →
  `deferOccupiedMachine` 因为输入槽有东西判 `occupiedBeforeLoad=true` → FAILED → `dispatch.defer` 60 tick → 又试 → 循环；
  `clearOldOutputs`（收旧产物）在它后面，永远走不到。
- **修**（`MachineProcessAction.deferOccupiedMachine`，15:44 热载）：输入槽里的东西若是**本工序自己的消耗品**
  （`stage.consumedInputs` 命中）→ 不算「机器被别人占用」→ 放行 → 先 `clearOldOutputs` 收掉 63 旧产物 → 再补料继续。
  别的物品 / 别的订单原料仍视为占用（照旧 defer）。
- 现状：玩家又开着创造物品栏（`GuiContainerCreative`），并取消了生产（`autoActive=false`，craftorder 0 条）；
  机器仍是 22 树脂 / 63 生橡胶粉。待再次生产验证。

### 11.7 2026-12-24 15:49 用户定稿：**不要按数值，按机器状态**

> 「不要按数值来看，我都说了机器的状态。」

GT 单方块的去收触发改为纯**机器状态**（服务端真值 `isActive`）+ 输入槽是否还有本工序原料（不数个数、不设阈值）：

- **规则 1 — 输出堵塞**：机器**没在转**（`isActive=false`）且输入槽里还留着本工序的原料（`stage.consumedInputs` 命中；
  `ActiveMachineRun.singleblockHasInputWork` 读服务端 TE 输入槽）→ 机器被堵住（输出塞满 / 缺蒸汽 / 缺电…）→ 去收。
  `sinceVisit >= 10` 防同一趟连发。
- **规则 2 — 完成合成**：`completionCollectArmed` 边沿（观测到 active 置位；一次 wasCollect 结束清位）→ active→inactive 时去收。
- **删掉的旧数值判断**：
  - 4「流体 ≥ 剩余需求 / ≥64000」提前取；
  - 4b「固体 ≥ 剩余需求 或 >64 一批时 ≥64 整组」提前取；
  - `isReadyToCollectNow` 里 GT 单方块的 `inTank/inOut` 阈值提前取（仍在运转 → 直接 false）；
  - GT 单方块「空闲等 waitIdle 到了就瞄一眼」的兜底。
- 保留：`hasRemainingInputsToLoad` 的补料访问、`nextOutputCheck` 周期核对（≥100 tick，stall 探测）、多方块/熔炉/焦炉旧逻辑不变。
- 语义：**机器在转就不去打扰；机器停了（堵塞 or 完成）才去收**。63/62/任何「差一点」的堵塞都由状态判定，不再有魔法数字。

### 11.8 2026-12-24 17:0x–17:1x：FILL_WATER 复用 WATER_FILL + 取消 / 重试挂起 / P 急停

**FILL_WATER 接水（用户：「复制到自己的mod」）**
- 以前：`FILL_WATER` 只查背包/仓储有没有现成 `minecraft:water_bucket`，没有 → BLOCKED（「背包里没有水容器…」），无路可走。
- 现在（`WorkflowRuntime.startTask` / `monitorTask` FILL_WATER）：库存没有水桶 → 复用 RTS 合成的 `WATER_FILL` 路径：
  `emptyKey = InGameRecipeSource.WaterContainer` 里对应空容器（water_bucket → `minecraft:bucket`）→
  没有空桶就从仓储取（`phase=fetch_empty`）→ `TaskManager.startWaterFillBuckets(empty, filled, count)` →
  `WaterFillAction`（走水源站/蓄水池/水罐/无限水池接满）→ `phase=waterfill` → 接满后回到原 `put` 倒进锅炉。
  `TaskManager` 新增 `activeWaterFill` 动作位（tick 链 / isAutoControlActive / stopAll / 门控等待 / 诊断），`WaterFillAction` 两个构造器改 public。
- 实机前提：要有**空桶**（现在库存只有水 32000 mB + 铁储罐，没有空桶也没有水桶 → 仍会 BLOCKED，原因文案会带「也没可用的空桶 + 水源」）。

**无限重试**
- `blockRun()` 失败 3 次会把 watcher `suspended=true`，但 `evaluateWatcher()` 每次新建 run 时又 `w.failStreak = 0` → 永远到不了 3。
- 修：删掉 `evaluateWatcher` 里的 `w.failStreak = 0`（成功 completeRun / 条件恢复 tasks.isEmpty 时才清零）。3 次 BLOCKED → suspended，等条件恢复。

**取消工单**
- 新增 `WorkflowRuntime.cancelRun(runId)` + 工具 `autobuild_workflow_cancel {runId}` + `WorkflowsView` 的每条 run 上一个「取消」按钮：
  工单/未完成任务 → CANCELLED；调用 `TaskManager.stopWorkflowDirectActions()` 只停直接动作（装填/清灰/接水/取物/存仓/连接/拆除/使用）不动生产任务；
  清 `watcher.activeRunId` 并 `suspended=true`（条件恢复前不会再自动开单，避免「取消 → 马上又开一张」）。

**P 急停后工单卡 RUNNING**
- `TaskManager.stopAll(notify=true)` 末尾 → `WorkflowRuntime.get().onUserStop(now)`：
  在制工单的 RUNNING 任务 → BLOCKED（「用户急停：已停止当前动作…」），watcher 挂起、failStreak 归 0。
  `stopAll(false)`（内部动作切换）不触发，避免把正常在跑的工单误标。

**部署**：`build-wfcancel1.log` 17:11 构建成功（含上一条 WATER_FILL）；热载 17:11:18–22（AiToolSchema/AutoBuildTools、TaskManager、WorkflowRuntime…）。
前端 `npm run build` 成功（`index-DMW__2Au.js`）。17:11:47 游戏退出（日志里是 GT `GTProxy.onWorldUnload` 自己的 ConcurrentModificationException，与本轮无关）→ **取消/重试/P停 未实机验证**。

**17:14 重启后实测（只读日志）**：新代码生效（日志「检测到工作流 v2 代码更新」）。
- **重试挂起 ✅**：两个 watcher 各 3 次 BLOCKED 后停止（17:14:28/31/34/35 共 6 张；修复前几分钟 60 张）。
- FILL_WATER 新文案出现：`…也没有可用的空桶 + 水源（存储中未找到 minecraft:bucket）`（当前没空桶）。
- 17:35:55 游戏退出；取消 / P 停 / WATER_FILL 实跑仍未验。汇总见 `2026-12-24-session-handover.md`。

### 11.9 2026-12-24 20:30 追加：FILL_WATER 进度按本单请求量（W6）+ 站点登记自愈

- **W6 部分桶进度**：FILL_WATER 三处倒水（start→put `WorkflowRuntime:927`、fetch→put `:1119`、waterfill→put `:1173`）在
  `take = min(缺口, 已有)` 后设 `task.progressTotal = Math.max(1, take)`；只补 1 桶时显示 1/1 而非 8/8（`doneTask` 仍把
  `progressDone=progressTotal`）。`take` 是传给 PutItemAction 的请求量、不保证全倒（「实倒」口径未做）；REFUEL/CLEAR_ASH 的
  同类口径与「水位已达标」no-op 未改。
- **站点登记自愈**（rtsforeman `ForemanStations`，与工作流无直接关系但同批）：`verifyLoaded` 新增连续缺席确认
  （`Entry.goneSinceTick` 时间戳：缺块已加载 + 进世界/换维度 5s 宽限后，连续 ≥20 tick 读空气/液体 → 删账本 + 同 tick sync 清注册表）；
  `reportMissingOnUse` 加宽限；`processPendingBreaks` 重试 20→100 tick。导火索是 19:40 运行中覆盖 rtsforeman jar 导致
  `ForemanStations$PendingBreak` 等延迟类 `ClassNotFoundException`（见 `2026-12-24-rtsforeman-jar-overwrite-incident.md`）。
  详细与验收见 `2026-12-24-remaining-details-plan.md` §3 与 `2026-12-24-remaining-audit-exec-report.md`。
