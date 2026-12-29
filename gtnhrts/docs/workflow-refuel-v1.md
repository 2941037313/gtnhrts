# 配置驱动工作流 v1：燃煤锅炉补煤（2026-12-23 晚）

> 状态：第一条可运行的配置驱动工作流已实现，目标版本 `0.1.8.29`。**工作区改动尚未 git commit**。
> **2026-12-24 已被 [2026-12-24-workflow-graph-orchestration.md](2026-12-24-workflow-graph-orchestration.md)（工作流 v2：独立菜单 + 图编排器 + 解析器 + 触发成工单）取代**；
> v1 里仍沿用的部分：工单执行门控、SQLite 持久化、PutItemAction 的真实 GUI 交互、取料。
> 设计前身见 [workorder-core-v1.md §1.7–1.8](workorder-core-v1.md)，实施进度见同文件 §15。
> 本文把「规则 / 工单配置 / 实例 / 适配器 / 运行流程 / 事故与遗留」写全，后续改工作流先读这里。

## 1. 需求与最终规则

用户定稿的规则只有两条，且**规则本身也是配置，不写死在 Java 里**：

1. **规则** `TARGET_REGISTERED` + `targetKind=coal_boiler` → 自动开启工单 `wf.coal_boiler_refuel`。
   燃煤锅炉「注册」= 玩家放下新的小型/高压燃煤锅炉（放置事件），或进入世界/切换维度时在已加载
   `loadedTileEntityList` 里发现尚未建单的燃煤锅炉（场景回填）。
2. 工单的参数：`itemId=minecraft:coal`、`triggerGap=16`、`fillTo=64`、`intervalTicks=20`、
   `minWaterMb=500`、`sourcePolicy=inventory_then_storage`。
   **缺口 = fillTo − 槽内该物品数量；只有缺口严格大于 triggerGap 才触发**。缺口刚好 16 不补。
   例如 47 个 → 缺口 17 > 16，补 17 到 64；48 个 → 缺口 16，不动。

### 1.1 何时不触发（判定顺序）

`WorkflowRuntime.revise` 每次检查依次判定：

1. 目标适配器能否读到此方块（READY / MISSING / NOT_LOADED）。NOT_LOADED 本轮跳过。
2. 读燃料槽里的堆叠。槽里非空但不是 `itemId/itemMeta` → `BLOCKED(OTHER_FUEL)`，**不覆盖**其它燃料。
3. 计算 `gap`。`gap <= triggerGap`（或 `!shouldRefuel`）→ **ARMED**，不发任务（并取消尚未开始的旧任务）。
4. **水位守卫**：`gap > triggerGap` 后才看水位；`minWaterMb>0 && waterAmount < minWaterMb`
   → 保持 **ARMED**、写 `lastError=锅炉水位 … < 配置 minWaterMb=500，缺水不触发`、
   **不派 REFUEL、不建取料任务、不打开锅炉**。等下一轮（`intervalTicks`）再看。
   `minWaterMb=0` 表示不设水位门槛。
5. 确实需要补时：背包有该物品 → 直接派 REFUEL（复用合法玩家动作）；
   背包没有且策略为 `inventory_then_storage` → 先走 `TaskManager.startFetchFromStorage` 从附近仓储取，
   取完（`isDirectFetchActive()` 变 false）后 `finishFetching` 重新判断背包；取不到 → `BLOCKED(NO_MATERIAL)`。
   执行器忙 / 有界面打开 → 本轮不动作，`BLOCKED`，下轮重试。

> 缺水判定在「缺口 ≤ 阈值」之后：不需要补料时不会因为水位低而报错或刷日志。

### 1.2 补煤动作与完成判定

- 装填调用 `TaskManager.startPutItemIntoContainer(pos, key, gap)`，复用现有的
  `PutItemAction`：玩家走到锅炉 → 打开真实 GUI → 把背包里配置物品放入 GT 锅炉 2 号燃料槽。
  **不直接改 TileEntity 库存**。
- 调用前检查 `isAutoControlActive() || currentScreen != null`；执行动作本身还会先 `stopAll(false)`，
  所以只在执行器空闲时派发。
- 派发后节点 `IN_FLIGHT`，每 tick 看 `TaskManager.isDirectPutActive()`；结束后由
  `CoalBoilerAccess.inspect` 重读真实燃料槽并比较：`added=max(0, nowCount-beforeCount)`。
  - `added>0` 且缺口已 ≤ 阈值 → Task `DONE`，节点回 `ARMED`。
  - `added>0` 但背包不够（缺口仍大）→ 本次 `DONE`，detail 写明「槽内 before→now，缺口仍为…，稍后重试」；
    下一轮继续补差。
  - `added==0` → `FAILED`，节点 `BLOCKED`，`lastError` 取装填失败原因或 `TaskManager.getLastNotice()`。
- 任务用尽后 `nextTaskSeq` 仍递增；实例只保留最近 8 条 Task，但**绝不裁剪当前在途任务**。

### 1.3 全局工单执行门控：自动 / 开 / 关（自动建造页三段开关，2026-12-23 深夜追加）

用户口径（已修正）：这个开关管的是**所有工单**，不是只补水工单。涉及：建设订单（设备 / 整平 / 顶棚）、供电工单、
维护工单（StationWatch / 自动维修）、自动合成 / 生产队列、工作流工单（补水）等——工单页里的全部来源。

自动建造页「运行概览」卡新增 **工单执行（全部工单）** 三段开关（`自动`｜`开`｜`关`，默认 `自动`）：

| 档位 | 行为 |
|---|---|
| `关` | **永不执行工单**：所有工单都不推进、不派发新动作（暂停）。 |
| `开` | **工单优先**：不等用户空闲，工单按既有调度执行；物理 WASD 也不会让 `manualProductionMovement` 把导航让位给用户。 |
| `自动` | 用户连续空闲 **5 秒** 才允许推进 / 派发任何工单。任意物理键盘键、鼠标按键、滚轮都算「操作」并重置空闲计时；**转动视角（鼠标位移）不算**。 |

自动档的两个输入规则：

- **暂停**：用户有任何「操作」→ 空闲计时清零 → `gate.allows(now)` 为 false → 所有工单执行暂停（冻结，不取消订单 / 不丢生产状态）。
  用户停手、满足空闲门槛后，从原状态继续。
- **打断 + 退避**：`TaskManager.isAutoControlActive()` 为真（有自动化在跑）时按 **WASD（前后左右，按当前键位绑定）或 空格（跳跃）**
  → `gate.onUserInterrupt(now)`：空闲门槛升级为 **首次 5 秒 → 第 1 次打断后 15 秒 → 第 2 次及以后 60 秒（封顶）**，
  gate 关闭 → 所有工单执行暂停。不会调用 `stopAll`（避免丢生产状态）。
- 门槛归零：门控已放行且当前没有自动化工序在跑（上一轮工单已恢复完成）时回到 5 秒；
  切换档位 / 进入世界也归零。退避计数只在内存中（不落库），重启后从 5 秒开始。

实现 / 接线：

- `workflow/WorkflowGate.java`（纯 Java，全局单例 `WorkflowGate.get()`）：三档 + 空闲门槛
  `AUTO_IDLE_STEPS_MS = {5000,15000,60000}` 的状态机，`allows(nowMs)`、`noteActivity`、`onUserInterrupt`、
  `onRequirementSatisfied`、`snapshotJson`、`describe`。
- 新增 `workflow/WorkOrderGateRuntime.java`：`poll(mc, nowMs)` 每 tick 调一次（在 `TaskManager.onClientTick` 最前面，进世界后）：
  同步 `StorageAccessConfig.workflowMode` 档位；`Keyboard.isKeyDown` 扫全部键、`Mouse.isButtonDown`、`Mouse.getDWheel()`；
  用 `gameSettings.keyBindForward/Back/Left/Right/Jump` 判断打断键；自动档 + 自动化在跑 + WASD/空格 → `onUserInterrupt`。
- 统一执行门控：
  - `TaskManager.onClientTick` 在「推进动作 / 派发下一个投影、拆除、生产、维护」之前检查 `WorkflowGate.get().allows(now)`；
    不放行就 `NavigationEngine.input.stopAll(mc)` 并 return（**冻结**，不推进任何动作 / 不派发）。
  - `BuildOrderManager.tickInternal` / `PowerTicketManager.tickInternal` / `MaintenanceService.tickInternal` 开头同样提前 return。
  - `WorkflowRuntime.revise` 保留 `gate.allows(nowMs)` 检查（`deferForGate`：节点 ARMED，lastError 写等待信息）。
- 持久化：`StorageAccessConfig` 的 `workflowMode` 字段（properties `workflow.mode` + SQLite `storage_kv` 镜像，按世界/维度），
  默认 `auto`；`getWorkflowMode()` / `setWorkflowMode("auto"|"on"|"off")`。
- 工具 / 状态（名字沿用，避免牵动已有调用）：`autobuild_workflow_settings { mode?: "auto"|"on"|"off" }`；
  `autobuild_status.workflowGate` 与 `autobuild_jobs_status.workflowGate` 返回
  `{mode,modeLabel,autoIdleStepsMs,requiredIdleMs,idleForMs,waitRemainingMs,interruptLevel,maxInterruptLevel,allowed,inFlight,reason}`。
- 页面：`autobuild-web/src/views/BuildView.vue` 运行概览卡里的 `#workflowModeSwitch`（三个按钮 `data-workflow-mode=auto|on|off`）+
  `#workflowGateHint`；`app.js` 的 `renderWorkflowGate()` 渲染选中态与提示，点击调 `autobuild_workflow_settings` 并 toast。
  文案已改成「工单执行（全部工单）」。
- 之前的补水专用逻辑（ON 关闭界面 / 绕过忙检查、OFF 取消在途、WorkflowRuntime 自己 poll）已撤销：统一走同一个 gate。
## 2. 三层持久化模型

| 层 | 类 | SQLite 表 | 作用 |
|---|---|---|---|
| 工单配置（definition） | `task/workflow/WorkflowDefinitionRecord` | `workflow_definitions`（schema v9） | 模板名 + 参数 JSON + enabled；一次配置可被多条规则/目标复用 |
| 规则配置（rule） | `task/workflow/WorkflowRuleRecord` | `workflow_rules`（schema v9） | `triggerKind` + `targetKind` → 开启哪个 definition；`enabled` |
| 工单实例（instance） | `task/workflow/WorkflowOrderRecord` | `workflow_orders`（schema v8） | 绑定到一个世界/维度/坐标的具体目标，保存解析后的参数 + 节点运行态 + 最近 Task |

`RtsDatabase.SCHEMA_VERSION = 9`：

```sql
workflow_definitions(id PK, name, template, enabled, params_json, updated_at)
workflow_rules(id PK, name, enabled, trigger_kind, target_kind, workflow_definition_id, updated_at)
workflow_orders(id PK, world_key, dim, state, updated_at, json)  -- 整条记录 Gson JSON
```

v8 建 `workflow_orders` + `ix_workflow_orders_world(world_key,dim)`；v9 建配置两张表。
正常启动时 `RtsDatabase.migrate()` 自动执行；热部署期间旧连接没跑迁移，是手工补的 DDL 和
`schema_migrations` 版本行（踩坑 §7）。

### 2.1 默认配置（首次两表为空时自动导入）

资源 `src/main/resources/assets/gtnhrts/workflow-defaults.json`：

```json
{
  "definitions": [{
    "id": "wf.coal_boiler_refuel",
    "name": "燃煤锅炉补煤",
    "template": "refuel",
    "enabled": true,
    "params": {
      "targetKind": "coal_boiler",
      "itemId": "minecraft:coal",
      "itemMeta": 0,
      "triggerGap": 16,
      "fillTo": 64,
      "intervalTicks": 20,
      "minWaterMb": 500,
      "sourcePolicy": "inventory_then_storage"
    }
  }],
  "rules": [{
    "id": "rule.coal_boiler.refuel_on_registered",
    "name": "燃煤锅炉注册时开启补煤工单",
    "enabled": true,
    "triggerKind": "TARGET_REGISTERED",
    "targetKind": "coal_boiler",
    "workflowDefinitionId": "wf.coal_boiler_refuel"
  }]
}
```

`RefuelParams.fromJson` 严格校验字段：缺字段 / 类型不对 / 负数 / `intervalTicks<=0` / `fillTo<=0`
→ 返回 null（该定义跳过并告警），**不会回退到代码常量**。
`WorkflowRuntime.loadConfig` 在 `definitions` 和 `rules` 两表都空时从上述资源导入。资源缺失只告警；
因为此时两表仍空，tick 会继续重试加载（热部署时类加载器看不到资源就是这种情况，见 §7）。

### 2.2 实例记录 `WorkflowOrderRecord`

`id = flow:<32hex>`, `worldKey`, `dim`, `x/y/z`, `targetName`, `title`,
`definitionId`, `ruleId`, `template`, `targetKind`,
`itemId/itemMeta/triggerGap/fillTo/intervalTicks/minWaterMb/sourcePolicy`,
`state`（ACTIVE/…）, `createdAt`, `updatedAt`, `nextTaskSeq`,
`node{id,state,lastCount,lastGap,beforeCount,lastCheckedAt,nextCheckAt,lastFiredAt,
consecutiveFailures,lastError,currentTaskId}`, `tasks[]`。

- 工单实例**无 goal、没有 DONE**；`toWorkOrder()` 的 `source="workflow"`、`readOnly=false`、`template="refuel"`。
- Task：`kind=REFUEL`, `emittedBy="refuel"`, `state=QUEUED/RUNNING/BLOCKED/DONE/FAILED/CANCELLED`,
  `phase`、`progressDone/Total/Unit`、`blockedReason{code,text}`、`detail`、`attempts`、`createdAt/updatedAt`。
- `node.state` 四态：`ARMED`（等下次检查）→ `FETCHING`（在从仓储取料）→ `IN_FLIGHT`（在装填）→ `BLOCKED`（需补但缺料/忙/其它燃料等）；
  取料或装填动作结束后必重新读真实状态再决定回 ARMED 还是 BLOCKED。
- 启动/换维度：`listForWorld(worldKey,dim)` 取本世界本维度 active 记录；重开时 `IN_FLIGHT`/`FETCHING`
  统一改 `ARMED`，并把当时的当前 Task 标 FAILED（detail：游戏重载，上一轮动作中断，未确认结果）。
- 旧写死版本留下的、没有 `definitionId` 的 `workflow_orders` 行在 load 时删除；`definitionId` 为空的实例不再运行。
- `refreshParamsFromDefinitions` 每次 tick（配置已载入时）把实例的 `itemId/itemMeta/triggerGap/fillTo/intervalTicks/minWaterMb/sourcePolicy/targetKind`
  重新从绑定定义覆盖，所以改了 DB 里的 definition 后重启/重新载入配置即对旧实例生效，不必重建工单。
  注意当前**没有**热读 DB：改库之后要重启游戏或换世界触发 loadConfig。
- 目标被拆/换方块：`stopBecauseTargetGone` 取消未完成 Task，实例 `STOPPED` 并从 `workflow_orders` 删除。
  `autobuild_jobs_status` 的 `WorkOrderStore.sync` 下一次会把「从快照消失」的工作流归档成 `STOPPED`
  （工作流没有 DONE，这是正常归档路径）。

## 3. 目标能力适配器（不写死在运行时）

`workflow/WorkflowTargets.java` 维护 `targetKind → Adapter` 注册表：
`Adapter.inspect(World,x,y,z)` / `inspectTile(TileEntity)` 返回燃料槽 `ItemStack` 和水位。
`coal_boiler` 适配器由 `CoalBoilerAccess` 实现（`KIND="coal_boiler"`），它只负责：

- 识别 `MTEBoilerBronze`（小型燃煤锅炉）和 `MTEBoilerSteel`（高压燃煤锅炉；继承 Bronze）；
  岩浆/太阳能/大型多方块不匹配。
- 读 `CommonMetaTileEntity.mInventory[2]` 这个燃料槽（GT 单方块锅炉的 2 号槽）。
- `GtMachineInspector.readBoilerWaterAmount(mte)` 读 `mFluid` 水量。
- 不决定补什么物品、阈值、满量、周期、是否取料——这些在定义参数里。

新增同能力目标只需：新增 Adapter 并注册进 `WorkflowTargets` 静态表、在配置里写 targetKind 和规则；
不用改 `WorkflowRuntime` 的判定逻辑。

## 4. 运行时装配 / 调用链

| 位置 | 作用 |
|---|---|
| `workflow/WorkflowRuntime` | 只实现 `WorkOrderSource`（id=`workflow`）+ 手工注册的 Forge/FML 监听；tick 推进所有事 |
| `TaskManager.onClientTick` 最前 | 调 `WorkflowRuntime.ensureRegistered()`：`MinecraftForge.EVENT_BUS.register` + `FMLCommonHandler.instance().bus().register`；热部署补进来的类也能挂上 |
| `client/lifecycle/ClientEventRegistrar.accepts` | 显式跳过 `com.gtnhrts.workflow.WorkflowRuntime`，正常启动不重复注册；其他类照旧扫描 `@SubscribeEvent` |
| `RtsSources.hub()` | 在四个 RTS 快照源后追加 `WorkflowRuntime.get()` |
| `production/execution/TaskManager.isDirectPutActive()` / `isDirectFetchActive()` | 给工作流判断它派出的 `startPutItemIntoContainer` / `startFetchFromStorage` 动作是否已经结束；**不用**范围更宽的 `isAutoControlActive` 当完成信号 |
| `ai/JobStatusTools.status()` | `autobuild_jobs_status` 顶层增加 `workflowConfig:{definitions,rules}`（当前内存里的配置） |
| `task/TaskSnapshotJson` / `task/WorkflowInfo` / `task/WorkOrder.workflow` | 订单 JSON 增加 `workflow` 块（模板/节点/目标坐标/物品/阈值/满量/周期/水位门槛/上次读数/错误/当前任务） |
| `autobuild-web/src/views/jobsInner.html` | 工单卡增加一行「工作流节点 refuel · ARMED · 煤炭 x / 64，缺口 y（>16 触发补满）· lastError」 |

`WorkflowRuntime` 生命周期：

- `onBlockPlace`（可在集成服务端线程）：只把坐标入 `ConcurrentLinkedQueue<PendingPlacement>`（dim,x,y,z,时间戳），
  不在事件里碰库存。
- `onClientTick(START)`：保存事件队列 → 检查 `loadedWorldKey/dim` 变化 → `loadContext` + `backfillExisting` →
  加载配置（如果没加载或为空）→ `refreshParamsFromDefinitions` → drain 放置队列（4 秒 TTL；区块未加载则放回队列）
  → 对 active 记录逐个 `tickRecord`。
- `onBlockPlace` 与 `backfillExisting` 共用 `createForRegisteredTarget(kind, targetName, dim, x,y,z)`：
  遍历已启用规则（triggerKind=TARGET_REGISTERED，targetKind 匹配）→ 取已启用 definition（template=refuel，参数合法且
  targetKind 匹配）→ 如果同 definition/同维度/同坐标已有 active 记录就跳过 → 新建实例（带 ruleId/definitionId/参数）并
  持久化。日志 `[Workflow] 规则 … 命中 … → 开启工单 …`。

## 5. 对外 JSON / API 示例

`POST /api/v1/tool/autobuild_jobs_status`（或页面 `server.py` 代理的 `/api/tool/autobuild_jobs_status`）返回：

```json
{
  "ok": true,
  "readOnly": true,
  "workflowConfig": { "definitions": [ ... ], "rules": [ ... ] },
  "orders": [
    {
      "id": "flow:474d…",
      "title": "燃煤锅炉补煤 · 小型燃煤锅炉 @ (327, 5, 220)",
      "template": "refuel",
      "source": "workflow",
      "state": "ACTIVE",
      "readOnly": false,
      "workflow": {
        "templateId": "refuel", "definitionId": "wf.coal_boiler_refuel",
        "ruleId": "rule.coal_boiler.refuel_on_registered",
        "nodeId": "refuel", "nodeState": "ARMED",
        "target": {"dim":0,"x":327,"y":5,"z":220,"name":"小型燃煤锅炉"},
        "itemId":"minecraft:coal","itemMeta":0,
        "triggerGap":16,"fillTo":64,"intervalTicks":20,"minWaterMb":500,
        "sourcePolicy":"inventory_then_storage",
        "lastCount":64,"lastGap":0,"lastError":"",
        "lastCheckedAt":939200,"nextCheckAt":939220, "currentTaskId":""
      },
      "tasks": [ {"id":"flow:…:t1","kind":"REFUEL","state":"BLOCKED","emittedBy":"refuel",
                  "blockedReason":{"code":"NO_MATERIAL","text":"…"}} ]
    }
  ]
}
```

（`workflowConfig` 是顶层；`workflow` 是每条 `source="workflow"` 的订单字段。
`WorkOrderStore` 归档后还会在 `ordersByState` 中可见 `ACTIVE` 计数；业务页用 `jobs.js` 的 `currentOrders` 渲染。）

## 6. 文件清单（本轮）

新增：

- `src/main/java/com/gtnhrts/workflow/WorkflowRuntime.java` — 通用工作流运行时（配置解析、规则匹配、节点状态机、REFUEL）
- `src/main/java/com/gtnhrts/workflow/WorkflowTargets.java` — targetKind 适配器注册表
- `src/main/java/com/gtnhrts/workflow/CoalBoilerAccess.java` — `coal_boiler` 适配器（只认锅炉、读燃料槽 & 水量）
- `src/main/java/com/gtnhrts/workflow/CoalBoilerRefuelRuntime.java` — **已废弃的空壳**，仅留着让之前 HSA 已注册的旧监听器变成 no-op；新逻辑不在里面
- `src/main/java/com/gtnhrts/task/workflow/WorkflowDefinitionRecord.java`、`WorkflowRuleRecord.java`、`WorkflowOrderRecord.java`
- `.../task/workflow/RefuelParams.java`（参数解析/校验）、`RefuelMath.java`（缺口/阈值/水位数学）、`WorkflowNodeState.java`
- `src/main/java/com/gtnhrts/task/WorkflowInfo.java`（订单 JSON 的 workflow 块值对象）
- `src/main/java/com/gtnhrts/storage/WorkflowConfigStore.java`、`WorkflowOrderStore.java`
- `src/main/resources/assets/gtnhrts/workflow-defaults.json`
- `src/test/java/com/gtnhrts/task/workflow/WorkflowConfigTest.java`（8 个测试）

修改：

- `storage/RtsDatabase.java` — schema v9（v8 已有 workflow_orders）
- `task/WorkOrder.java` — 新增 `workflow` 字段（默认 null，旧构造不变）
- `task/TaskSnapshotJson.java` — 写 workflow 块与 workflowConfig 字段
- `task/adapters/rts/RtsSources.java` — 追加 `WorkflowRuntime.get()`
- `production/execution/TaskManager.java` — `ensureRegistered()` 调用 + `isDirectPutActive()`/`isDirectFetchActive()`
- `client/lifecycle/ClientEventRegistrar.java` — 跳过 WorkflowRuntime 的启动扫描
- `ai/JobStatusTools.java` — `workflowConfig` 进 jobs 响应
- `autobuild-web/src/views/jobsInner.html` — 工作流信息行（由 Vite 迁移从旧 `index.html` 的 #jobsApp 模板带过来）
- `VERSION` 0.1.8.29；`build/libs/gtnhrts-0.1.8.29.jar` 已安装到实例 mods（旧 0.1.8.28 在 `.work/backup`）

## 7. 本轮踩过的坑（都是我的操作失误/教训，后补记录）

1. **先写死后配置化**：第一版把「coal、16、64、20 tick、coal_boiler」写死在 `CoalBoilerRefuelRuntime` 里，
   被用户指出「这是规则，规则应该是新配置」。已删业务常量，改上述三层配置；旧类只剩空壳。
2. **HSA 热部署放了 dev class（导致崩溃）**：曾把 `build/classes/java/main/com/gtnhrts/workflow/WorkflowRuntime.class`
   复制进 `.work/hot-deploy/hot/classes`。dev 名 `Minecraft.getMinecraft()` 在运行时（SRG `func_71410_x`）
   不存在 → 21:52:26–21:55:55 共 379 次 `NoSuchMethodError`（每次 FML 打印 listener 列表），
   生成 `crash-2026-12-23_21.52.46..50-client.txt`、日志超过 9 万行并触发 Prism「已停止监视日志」。
   **热部署必须只复制 `build/libs/` 的 reobf JAR 里的 class，不能复制 `build/classes/…` 的 dev class**。
   后来换成 reobf 版本；最终把本轮放进 hot 的所有 class + 资源移出（backup）并在关游戏后装正式 jar。
3. **热部署跳过了 schema 迁移**：旧进程的 RtsDatabase 实例在 v7 且不重跑 `migrate`，热更新新代码后先报
   `no such table: workflow_orders`（1554 次 persist failed）。手工执行了 v8/v9 DDL + 写 schema_migrations 行，
   之后正常启动由迁移代码处理。
4. **Gson 静态字段反射缓存**：`WorkflowOrderStore` 原来缓存 `static final Gson`，热重定义
   `WorkflowOrderRecord` 加字段后，Gson 缓存的旧 Field 报 `Can not get … field worldKey on …` → 写库一直失败 → 
   工单列表看不到。已改成每次 `new Gson()`，用当前类定义反射。
5. **热部署的 class 看不到新增资源**：资源 `/assets/gtnhrts/workflow-defaults.json` 起初在 hot classloader 里缺失，
   config 没种进去；把资源也复制进 hot 目录；随后又加 `CODE_REVISION` 重置内存态。正常 jar 无此问题。
6. **HSA 后静态字段保留**：加 `CODE_REVISION`/`activeCodeRevision`，新代码第一次 tick 清空旧内存态并重新
   loadContext/loadConfig/backfill。
7. **RtsForeman/gtnhplanner 无责**：22:21 的 `docs/web-console-v1.md` §9 已记该事故；里面一句
   「WorkflowRuntime 也不再含 onClientTick」应修正为「仍是 onClientTick，但来自 reobf 类、调用 func_71410_x」。
8. **手动 DB 操作清单**（供复盘）：创建 workflow_orders(v8)；创建 workflow_definitions/workflow_rules(v9)；
   给 `wf.coal_boiler_refuel` 的 params 追加 `minWaterMb:500`；删除 4 条无 definitionId 的旧实例；清掉它们的旧 hot class。

## 8. 验证状态 / 遗留

- 纯 Java 单测：`WorkflowConfigTest` 8/8 通过（缺口水位数学、参数 JSON 解析、默认配置资源、记录/JSON 序列化、
  config store 持久化、TaskHub→WorkOrderStore 归档）。`PureClientAndCacheTest` 通过
  （WorkflowRuntime 不直接引用 `WorldServer`/`MinecraftServer`/`EntityPlayerMP` 类名，调用 `mc.getIntegratedServer().worldServerForDimension` 只使用 World 接口）。
- 全量测试在更早一轮跑过 1633 个：唯一失败 `ShortagePlanningTest.smallSharedStockOrdersAgreeWithExhaustiveEnumeration`
  是已有随机枚举用例，单独重跑通过；与 workflow 无关。之后只跑了 targeted tests。
- 实机（22:06–22:11，热部署修复后）：`autobuild_jobs_status` 能看到 1 条
  `flow:474d258c…` @(327,5,220)，`lastCount=64 gap=0 nodeState=ARMED minWaterMb=500`；
  当年 21:30 第一次错误实机时曾对 3 台空煤锅炉反复 `BLOCKED NO_MATERIAL` / 试补被安全拦截，属旧逻辑。
- **尚未验证**：装 0.1.8.29 正式 jar 后的全新启动（之前崩溃进程退出后已把 jar 安装到 mods、并把我们的 hot class 移走）。
  之后需要确认：配置表从 v9 自动载入/种入、旧实例 param 刷新、缺水门、放置新锅炉自动建单、取料+补煤完整闭环。
- 当前只支持 `template=refuel`、`triggerKind=TARGET_REGISTERED`、`targetKind=coal_boiler`（MTEBoilerBronze/Steel）。
  配置可通过 SQLite 改后重启生效；**没有**写配置的 API/页面（`autobuild_jobs_status.workflowConfig` 只读展示）。
  不自动改其它燃料、不会跨维度/跨存档；没有暂停/取消工单的工具（拆目标自然 STOPPED）。
- 旧 `CoalBoilerRefuelRuntime` 空壳可以随下次清理直接删掉；本轮装有 `java -PrtsPackageVersion=…` 临时命令构建的 0.1.8.29，
  `VERSION` 已被手动改成 0.1.8.29（package.ps1 的 VERSION 原失败在 Replace，不算一次完整发布流程）。
