# 工单核心 v1 设计稿（WorkOrder Core）

> 2026-12-23 讨论定稿；v1.1 采集 / 种植 / 补料；v1.2 需求展开；v1.3 曾按 SYNC/ASYNC 分型（**v1.4 作废**）。**v1.4：怎么达成 = 工作流**（节点 = 触发条件 → 派发任务）；补料 / 种植是工作流模板的实例，差别只在参数。**v1.5：产物只属于一次性工单**（生产 / 建造）；**工作流工单没有产物、没有 DONE**，是持续任务，只能暂停 / 取消。**v1.6：异常处理（§1.10）**——故障分级 / 重试 / BROKEN / 任务所有权与级联取消。**第一阶段只做一次性节点（生产 / 建造）**，条件 / 周期节点只规划。所有扩展部分**尚未实现**。基线 `1f008b0`。
> 一句话：**我们的项目核心是一个工单核心**——在外部页面配置任务、由我们的核心拆分/流转/调度，执行时以适配器发布给 RTS（gtnhrts/rtsforeman 现有能力）去跑；RTS 满足的就用，不满足的我们自己写适配器。
>
> **2026-12-23 22:30 进展**：第一条配置驱动工作流（燃煤锅炉补煤）已落地，见 §15 与
> [workflow-refuel-v1.md](workflow-refuel-v1.md)。§6 的“尚未实现（工作流节点等）”是当时的清单，已被推进一部分。

## 0. 定位与原则

- **工单核心是我们的**：工单 / 任务的模型、状态机、依赖、优先级、调度、拆分、进度、阻塞原因、存档、对外 API。
- **RTS 是被适配器包裹的能力提供方**：生产队列与执行器、RecipeSearch/ProductionPlanner（合成器）、建设、供电、维护、放置/拆除等。RTS 的既有内核不重写，只是被调用。
- **页面是唯一操作入口**：当前只有外部页面；游戏内不再新增/保留我们做的界面（之前的游戏内 UI 改动全部回退，见 §5）。
- **UI 只是壳**：以后若要加「游戏内页面」，也只做在我们自己的工单核心/API 之上（我们自己的页面实现），不会去改或寄生 RTS 原有界面。**不是现在**：现阶段不做任何游戏内 UI。
- **逐步解耦**：端口（Port）由我们定义；先给 `adapters.rts.*`，不能满足的由我们写 `adapters.native.*` 替换。适配器**直接指定类**（构造时显式 new/注册，不用反射、不扫包）。
- **流转核心以我们为主**：页面 → 我们的 API → 工单/Task 核心 → 调度 → 端口 → 适配器 → RTS 执行器；RTS 只回传状态/遥测。

## 1. 核心模型

### 1.1 工单 WorkOrder —— 一个工单包含多个任务
一个用户意图/项目（例：`建 3 台熔炉 并接电`）：

```
WorkOrder { id, title, state, createdAt/updatedAt, origin(PAGE|AUTO|AI),
            goal?,                    // 只有一次性工单有：产物 / 完成条件（N 个物品 / 结构建成）。工作流型工单没有产物 → 空
            template: WorkflowTemplate,  // 工作流模板（produce | build | refuel | farm …）
            params { … },             // 模板参数：目标绑定、内容物、阈值、间隔、数量…
            tasks: [ Task, ... ],     // 工作流节点派发出来的任务
            nodes: [ NodeState ] }    // 触发节点 + 运行状态（nextFireAt / lastFiredAt / inFlight），见 §1.7–1.8
```
- **产物（`goal`）只属于一次性工单**（生产 / 建造）：得到 N 个物品 / 结构建成 → 这是它 DONE 的判据。**工作流型工单（补料、种植…）不需要产物**：它是持续任务，没有终点、状态不会 DONE，只能暂停 / 取消；它描述的是「持续做什么」（标题 + template + params + nodes），不是「做出什么」。燃料 ≥ 阈值 / 成熟就收 是触发条件 / 职责描述，不当产物。
- **不按 SYNC / ASYNC 给工单分型**（v1.3 作废）：怎么达成由**工作流**描述（§1.7）——一次性与常驻是同一种模型，只是节点的触发条件不同（`START` / `AFTER` vs `WHEN` / `EVERY`）。
- `template` 是显式登记的 `WorkflowTemplate`（直接指定类），决定参数 schema（页面照它渲染表单）和节点；加模板 = 加一个模板类 + 适配器，不动调度器。

### 1.2 任务 Task —— 可执行单元
```
Task { id, workOrderId, kind, title, state, dependsOn[taskId...],
       parentTaskId?,   // 我是谁的需求展开出来的（只用于渲成树/追溯，调度器不认；见 §1.7）
       needs: [Requirement],  // 可判定的前置需求（材料/工具/站点/场地），未满足时展开子任务，见 §1.7
       owner { workOrderId, nodeId? },   // 归属：谁派发的、谁有权暂停 / 取消 / 重试（§1.10）
       priority, progress{done,total,unit,phase}, blockedReason{code,text,shortages[]},
       lastError{code,text,at,phase}, retryAt?, maxAttempts,   // 异常与重试（§1.10）
       refId,           // 对应 RTS 域对象（队列条目 / BuildOrder / PowerTicket / StationWatch）
       payload,         // 该 kind 专属（CRAFT: {plannerId, target, count, CraftTree, pins}）
       createdAt/updatedAt, attempts }
```
- `kind`（v1.1 扩表）：
  - 生产：`CRAFT`
  - 建造：`BUILD / FLATTEN / ROOF / POWER / MAINTAIN`
  - 采集：`GATHER`（`payload.strategy = MINE` 自动采矿 | `SCAVENGE` 跑路搜集）
  - 种植：`PLANT / HARVEST`
  - 补料：`REFUEL`（机器加燃料）/ `RESTOCK`（容器补货）
- `emittedBy`: watcher id（观察器生成的任务），用于去重与取消联动。
- **Task 一律是同步可执行单元**（一次性、执行到 DONE），由工作流节点派发（§1.7）。不存在「异步 Task」；常驻是节点触发方式为 `WHEN` / `EVERY`（§1.5）。
- 状态（统一词表）：`QUEUED → PLANNING → RUNNING → BLOCKED → DONE | FAILED | CANCELLED`（+ `PAUSED`）。
- `blockedReason.code`: `NO_MATERIAL / NO_SOURCE / NO_SITE / NO_ROUTE / NO_STATION / NO_TOOL / WAITING_DEPENDENCY / USER_PAUSED …`
- 状态映射：RTS 域里的 QUEUED/PLANNING/RUNNING/BLOCKED/DONE/FAILED/CANCELLED（BuildOrder 的 FLATTENING/PLACING/VERIFYING/CONSTRUCTING/ROOFING/POWER_* 等）都压进这一套，细节放 `phase`。

### 1.3 两条主流程

**制造物品**
```
外部页面：输入目标物品 + 数量 → 设计合成树（节点上可手选配方、收藏、样板）
        → 选规划器（RTS 自动 / 我们的仿真）→ 得到 CraftTree
我们的工单核心：生成 CRAFT 任务（payload = CraftTree + plannerId + pins）
        → 发布给 RTS 的合成队列（ProductionQueue entry）
RTS：TaskManager/ProductionJob 按已实现的执行规划跑阶段
        → 状态/进度回传 → 我们的 Task 状态
```
**建造设备**
```
外部页面：选工作区 → 选设备（动态发现）→ 数量/排列/朝向/顶棚/供电
我们的工单核心：生成任务（FLATTEN？/BUILD… → 可选 POWER、MAINTAIN）
        → 增加 RTS 的建设队列（BuildOrderManager.submit…）
RTS：整平 → 投影放置 → 验证 → 站点登记 →（接电 / 监视）
```

一个工单的例子：`建 1 台大化反并接电` = `[BUILD 大化反] → [POWER（dependsOn BUILD）] → [MAINTAIN（dependsOn BUILD）]`。

### 1.4 规划中的三种入口模板（v1.1，非第一阶段）

`template` 是 `WorkflowTemplate`（显式登记的类），决定参数 schema 和节点；**同一个工单可以混合多种 kind**（跨类子任务见 §1.9）。这三种只是规划，**第一阶段不做**（都要条件触发或 native 执行器）：

#### 采集 GATHER
意图：`采 64 个铁矿石` / `帮我找 32 个黏土`。
```
WorkOrder GATHER { target: 物品/tag, count, sources?[], depositTo? 容器, toolPolicy }
```
两种来源策略（`GATHER.strategy`）：
- **MINE 自动采矿**：找矿（`WorldDataPort` 扫区块/矿物方块）→ 寻路 → 用合适的工具挖 → 捡掉落 →（可选）回仓。**RTS 没有这个能力 → 我们自己的 native 执行器。**
- **SCAVENGE 跑路搜集**：捡地面掉落物、开箱、采花草/泥土等采集点；目标可以是 item 或 tag，按就近/路线代价排序找来源。同样 native。

执行阶段（放 `phase`，不拆成子任务）：`SEARCH → TRAVEL → MINE|COLLECT → PICKUP → RETURN/DEPOSIT → DONE`。
失败原因：`NO_SOURCE / NO_TOOL / NO_ROUTE / NO_SPACE`。
需要的能力：`AgentPort`（寻路/挖掘/交互/拾取）、`BlockOpsPort`、`WorldDataPort.findBlocks / 掉落物 / 容器`。背包与「工具不够」策略（换工具/回家取）后面再定。

#### 种植 FARM（长驻）
```
WorkOrder FARM   template=farm    params{ area(种植区/田块), crop, replant?: true, interval }
  节点: START → PLANT(全部田块) ;  WHEN CropMature(area) every interval → HARVEST(熟的那批)
```
流程：`PLANT`（耕地/播种）跑完 → 任务 DONE，**不占史蒂夫** → 工单进入 WAITING，只剩 watcher 每 N tick 只读扫一次 → 熟了 → 批量生成 `HARVEST` 任务排队给史蒂夫 → 收割完（replant=true）补种 → 回到 WAITING。直到用户取消/关单。成熟度从 `WorldDataPort` 读方块状态/成长值（阈值可配）。

#### 补料 SUPPLY（长驻 / 阈值触发）
```
WorkOrder SUPPLY template=refuel  params{ target: 机器绑定, item: 煤/焦煤…, low, high, interval }
  节点: WHEN FuelBelow(target, item, low) every interval → REFUEL(target, item, 补到 high)
```
- **REFUEL**：给燃煤锅炉等烧燃料的机器加燃料（煤/焦煤…），读机器的燃料仓/储量，低于阈值才触发，补到高水位。
- **RESTOCK**：同机制的通用容器补货（物品 + 阈值）。

读数是静默扫描；补料任务才占执行槽（去开 GUI/插入，或走自动化端口）。

### 1.5 Watcher：周期观察器（工作流的 WHEN 节点，见 §1.7）
```
Watcher { id, workOrderId, kind: CROP_MATURITY | THRESHOLD | ...,
          targetRef / params, intervalTicks, nextScanAt,
          state: ACTIVE | PAUSED | DONE, coalesceKey, lastFiredAt }
```
`WorkflowRuntime`（我们的；跑 `WHEN` 节点的部分，旧称 WatchService）挂在 server tick 上：
- **切片限流**：每 tick 只处理 nextScanAt 到期的 watcher，有预算（最多 K 个 / 限时）；大范围扫描也按 tick 切片（每次扫一批方块）。绝不 sleep、不阻塞 tick。
- **只读**：扫描只调 `WorldDataPort` 的只读方法（读方块/成长值/机器储量），**不占 TaskManager 执行槽，不占用史蒂夫**。
- **触发入队**：条件满足 → `TaskHub` 生成 Task（`emittedBy = watcherId`）→ 与手动任务同一个 `TaskScheduler` 队列/优先级。
- **去重**：同一个 target 已有在途任务就不再生成（coalesce）；一次扫描命中多株 → 合并成一条 HARVEST（payload 里多个田块）。
- **持久化**：watcher 存在我们自己的 store（WorldSavedData），存 nextScanAt；重启后重置为 now+interval，错过的最多补一次。
- 与 RTS 的 `StationWatch/Maintenance` 无关（那是 RTS 维护域的监视）；我们的 watcher 是工作流里的条件节点，先不动 RTS。

### 1.6 这叫协程吗？

思路上是——「种完先让出执行权，等条件满足再接着干」，像 `await 成熟`。但**落地不是协程**，是 **工作流的条件节点（Watcher）+ 周期轮询 + 触发入队**：

| 协程的直觉 | 我们的实现 |
|---|---|
| 种完挂起，条件满足恢复同一个执行流 | 任务结束即 DONE；watcher 命中后生成的是**新 Task** 排队给史蒂夫 |
| 每株一个协程 | 一个 watcher 扫一片田，一次命中批量产出（扇出） |
| await 睡在栈上 | 不能睡：每 tick 切片扫描 + nextScanAt 调度 |
| 内存中的调用栈 | 显式数据，落盘可重启恢复 |

所以：**语义上是协程式的等待，机制上是事件驱动的状态机 + 周期轮询**。好处是存档、限流、去重、批处理都简单。Java 里不需要协程库。

### 1.7 一次性工单 = 目标（产物）；工作流工单 = 持续职责；怎么达成 = 工作流（v1.4 / v1.5）

**v1.2「不分型」、v1.3「按 SYNC / ASYNC 给工单分型」都作废。** 准确的抽象：

- **一次性工单**（生产、建造）：有 `goal`（产物 / 完成条件）：得到 N 个物品；结构建好 → DONE。
- **工作流工单**（补料、种植…）：**没有产物、不填 `goal`、没有 DONE**；它描述持续职责（「给这台锅炉补煤」），靠 template + params + nodes 定义；只能暂停 / 取消。它每一次触发生成的 Task 有自己的 DONE —— 任务完成 ≠ 工单完成。
- **达成目标靠 Workflow（工作流）**：工作流是一组「节点」，每个节点 = **触发条件 → 派发什么任务**（可选：依赖 / 后续）。
- **补料、种植不是两种工单类型，而是两个工作流模板**：结构相同（条件满足 → 派任务），差别只在参数——目标绑定（锅炉/机器 vs 种植区）、条件（燃料阈值 vs 成熟度）、内容物（煤 / 焦煤 / …）、间隔。
- 生产 / 建造也写成工作流：节点 = 开始（一次）→ CRAFT / BUILD 任务；依赖 = 前一任务 DONE 才触发下一节点（`dependsOn`）。
- **一次性与常驻是同一种模型**，只是节点的触发条件不同；Task 仍然都是同步可执行单元（执行到 DONE）。

工作流的最小构成（全部我们自己的类，显式登记，不用 DSL / 外部引擎）：

| 概念 | 取值（预设类型 + 参数） |
|---|---|
| 触发 `Trigger` | `START`（开始即触发一次）/ `AFTER(task)`（依赖的前置 DONE）/ `EVERY(n tick)` 定时 / `WHEN(条件, 每 n tick 查一次)` 条件 |
| 条件 `Condition` | 预设的条件类型（代码里的类）：`FuelBelow(target, item, low)`、`CropMature(area)`、`HasItem(item, n)` … 参数由模板 / 用户填 |
| 目标绑定 `target` | 单个机器 / 容器绑定、区域（种植区 / 田块）、站点 … 都是模板参数 |
| 动作 `emit` | 任务模板（kind + payload 模板）：`REFUEL(target, item, 补到 high)`、`HARVEST(area)`、`CRAFT(…)`、`BUILD(…)` |

### 1.8 配置：预设为主、参数可改；不用重量级工作流引擎

**触发条件是预设还是配置？——两者都要，分层：**
- **条件类型是预设的**（我们写好的条件类，显式登记）；**参数是配置的**：阈值、内容物（物品）、目标绑定、间隔，填在模板的参数 schema 里。页面按 schema 生成表单，带默认值。
- **模板是预设好的工作流「配方」**：如 refuel = 目标某台锅炉、内容物煤、low=8、high=32、间隔 5min；用户可改参数。**不做用户自画的流程图 / 脚本 / 表达式。**
- 新增一种工作流 = 写一个 `WorkflowTemplate` 类（参数 schema + 它构造的节点 / 条件 / 任务模板）+ 需要的新 Task kind 执行器；引擎不变，不动调度器。

**工作流怎么配置（数据在哪）：**
```
WorkOrder { goal?, template: WorkflowTemplate, params{…},        // 模板 + 参数（落盘）；goal 仅一次性工单有
            nodes: [ NodeState{ trigger, nextFireAt, lastFiredAt, inFlightTaskId? } ] }
```
- 定义在代码里（模板类）；**实例只落盘 params + 节点运行状态**（nextFireAt / lastFiredAt / inFlight）。存档 = 参数 + 状态，不含可执行代码；版本 = templateId + version。
- 保存 / 恢复：nextFireAt 存绝对 tick；重启后按 now + interval 重排，错过的最多补一次。

**要不要重量级工作流引擎？不要。** 我们要的只是一个很小的运行内核（`WorkflowRuntime`，也就是 §1.5 的 WatchService 泛化）：
```
tick → 到期的节点 → 读接口只读求值(条件) → 满足且无在途任务 → TaskHub 生成 Task → TaskScheduler 排队 → 执行器
```
- 不引入第三方引擎 / DSL / 表达式解析；不搞 BPMN 那套（人工节点、并行网关、服务编排）——我们不需要。
- 复用 §1.5 的切片限流 + 去重（在途则不再发）+ 持久化；同一个 TaskHub / TaskScheduler。
- 节点 / 条件都是 Java 类直接写，版本随代码走，简单可控。

**第一阶段**：只做一次性节点（`START` + `AFTER` 依赖）——生产 / 建造 两个模板；条件 / 周期节点（补料、种植）只规划不实现。

### 1.9 需求展开：缺什么就展开什么

**需求展开（prerequisite expansion）**：Task 带 `needs`（可判定的前置条件），由 `OrderExpander` 展开：
```
Task.needs 例：HaveItem(item,count) / HaveTool(toolClass,tier) / HaveStation(machine) / SiteReady(area) / PowerAt(site)
submit → 对每个未满足的 need 找 satisfier → 生成子任务（parentTaskId=父, 父.dependsOn+=子）
       → 子任务的 needs 继续检查/展开 → 直到所有 need 要么已满足、要么给不出办法(BLOCKED)
```
- 检查：`WorldDataPort`（库存 / 现场 / 站点）；材料缺口直接用 CraftTree 的 `missing`。
- 满足器 `RequirementSatisfier`（按 need 类型显式登记）：`CRAFT` 走 `CraftPlanner`（RTS 自动 / 我们的仿真）出 CraftTree；`BUILD` 走建设模板；给不出办法 → 父任务 `BLOCKED(NO_TOOL / NO_SOURCE …)`。
- 子任务是**同一个工单里的普通 Task**（不是嵌在 payload 里的私有结构）：`tasks[]` 平铺，`parentTaskId` 只用于渲成树/追溯；`dependsOn` 管执行顺序。调度器不认识「子任务」这个概念。
- 需求展开只生成 Task（一次性动作），不会展开出工作流 / 常驻节点；需要长期维持的目标 = 另起一个工作流工单。
- 去重：同工单内 need 键（物品+数量/工具等级…）相同 → 只生成一份，多个父任务共用（各自 dependsOn 它）。
- 防环：展开深度 / 任务数上限；无进展（需求还在但生成不出新任务）→ BLOCKED，不乱猜。
- 展开出的子任务先给页面看（草稿 / 可确认），确认后再入队；是否全自动展开由模板配置决定。

**做工具的例子**（采集以后接进来也一样）：`GATHER 铁矿` 的 need = `HaveTool(pickaxe, ≥石)`；背包里没有 → satisfier 用 CraftPlanner 规划石镐 → 同工单加 `CRAFT 石镐`（parent = GATHER，GATHER dependsOn 它）→ 它的 needs 是 木棍×2 + 圆石×3 → 够就继续 CRAFT 木棍/圆石，不够就再展开或 BLOCKED。**采集不需要特殊语法，也不需要新 kind —— 一切都只是 needs 展开。**

### 1.10 异常处理（v1.6 定）

工作流工单没有 DONE，但有 **BROKEN**。异常在开工前就定好：什么算坏、坏了停什么、在途任务怎么办、怎么恢复。

**1）四类故障，处理不同**

| 类别 | 例子 | 处理 |
|---|---|---|
| 校验错误（提交前） | 参数非法、low > high、绑定不存在、模板版本不认 | 提交直接拒绝，不入库 |
| 条件「读不到」 | 区块没加载、机器暂时读不到、目标不存在 | **不算满足、也不直接算失败**：本轮 `NOT_READY` 跳过，下个间隔再查；目标确认不存在 / 持续读不到 → 节点 BROKEN(`NO_TARGET` / `NO_SITE`) |
| 业务失败（可恢复） | 没煤、没工具、背包满、路被堵、机器没电 | Task → `BLOCKED(code)`；工单不换状态；继续按间隔重查 / 等 needs 满足 |
| 执行失败 / 程序异常 | 执行器失败、adapter 抛异常、条件求值抛异常、重试用尽 | 边界 catch，记 `lastError`，按 `RetryPolicy` 重试；用尽 → Task `FAILED`（终态）→ 节点 / 工单进 BROKEN（见 3） |

- 程序异常**绝不允许穿出 tick / 调度循环**：`WorkflowRuntime`、`TaskScheduler`、各 adapter 入口统一 catch → 转成 `FAILED + lastError`；不崩服、也不吞掉（日志 + 页面显示）。
- 条件求值是三值：`SATISFIED / NOT_SATISFIED / NOT_READY`。**只有 SATISFIED 才派任务**；NOT_READY 当未满足处理，等下一轮。

**2）重试**

```
RetryPolicy { maxAttempts(默认 3), backoff(如 200 → 400 → 800 tick), retryOn, recheckBeforeRetry: true }
```

- 重试 = **同一个 Task 重新入队**（`attempts++`，保留 `emittedBy` / `owner`），不是新建任务。
- 重试前先重查条件 / needs：已经不需要（燃料够了、已经建好）→ 作废 `CANCELLED(STALE)` 或 `DONE(无需处理)`，不盲做。
- 用尽 → Task `FAILED`（终态，不再自动重试）。

**3）出问题后工单怎么办**

一次性工单（生产 / 建造）：
- 某 Task `FAILED` 终态 → 依赖它的任务（传递闭包）→ `CANCELLED(UPSTREAM_FAILED)`；互不依赖的照常跑。工单 → `FAILED`（带原因、卡在哪个任务）。
- `BLOCKED` 不拖垮整个工单：工单仍 ACTIVE，blockedReason 挂在任务上。
- 用户可「重试任务」/「重试工单」：只重跑未完成的部分。

工作流工单（补料 / 种植…）：
- 一次 Task 失败**不关单**，别的节点照常跑。
- 派发的 Task 失败 → 节点回 ARMED，下一个间隔条件仍满足就再派一次；连续失败 `consecutiveFailures` 达上限（默认 3）→ 该节点 `BROKEN(code, since)`，停止再派。
- 部分节点坏 → 工单 `DEGRADED`（坏节点停，正常节点继续）；坏的多了 / 全坏 → `BROKEN`。
- 目标绑定失效（机器被拆、种植区没了）→ 节点 BROKEN(`NO_TARGET`)，不空转、不刷屏。
- 恢复：用户修好后「恢复」→ 清 consecutiveFailures、节点回 ARMED、立刻查一次；或重新绑目标。
- 工作流工单状态：`ACTIVE / PAUSED / DEGRADED / BROKEN / STOPPED` —— **没有 DONE**。

**4）工单产生的任务怎么管（所有权）**

- Task 带 `owner {workOrderId, nodeId?}`：谁派发的、谁有权暂停 / 取消 / 重试。一次性工单的 owner 没有 nodeId。
- **暂停**工单 → 不再派新任务；**在途任务默认让它跑完**（别把史蒂夫卡在半路），页面可单独「取消在途」。恢复 → 下个间隔重新评估。
- **停止 / 取消**工单 → 级联取消它名下所有未终结任务：QUEUED 直接撤；RUNNING 走 `TaskExecutionPort.cancel`；撤不掉的等安全点（`CANCEL_PENDING`）。已放的方块、已加的煤**不回滚**。
- **删除**工单 → 必须先取消；有未终结任务时不允许删（或强制 = 先取消）。
- 节点被停用 / 条件消失 → 只取消**该节点**派生的在途未开始任务，不动兄弟节点。
- **重启恢复**：在途 Task 重启后向执行器对账；执行器已不认识它（如 RTS 队列没了）→ `FAILED(ORPHANED)` 走重试 / 告警；没有 owner 的任务挂到「孤儿任务」列表，不自动认领。
- **去重**：节点有在途任务时不再派；两个节点撞到同一目标 → 按 `coalesceKey` 合并 / 第二个来源挂依赖或跳过。
- 所有故障可见：`lastError{code,text,at,phase}`、`attempts`、`consecutiveFailures`、blockedReason 都在页面能看到。

## 2. 端口 / 适配器（解耦）

**端口（我们定义，core 只依赖它们）：**
- `TaskExecutionPort`：按 kind 执行任务（开始/查询/取消/重试），返回统一的进度/结果。
- `WorldDataPort`：站点、机器、容器、库存；**绑定容器/机器**（`bindContainer/bindMachine`，RTS 的 rtsforeman 账本只是其一个实现）。v1.1 还要能只读查：指定区域作物成熟度、机器燃料/储量、可采方块、掉落物——watcher 的扫描只用它的只读方法。
- `RecipePlannerPort`：合成器（CraftPlanner，见 §3）。
- `BlockOpsPort`：放方块/拆/右键/扳手拧面/开 GUI（需要时）。
- `AgentPort`（v1.1 新）：史蒂夫代理——寻路/移动/挖掘/右键交互/拾取/背包。native 实现由我们自己写（采矿/收割/加燃料都靠它）。
- `TelemetryPort`：状态、进度、事件流。

**适配器：**
- `adapters.rts.*`：包 RTS 现有 `TaskManager / ProductionQueue / ProductionPlanner / RecipeSearch / BuildOrderManager / PowerTicketManager / MaintenanceService / StationRegistry / RtsForemanBridge …`
- `adapters.native.*`：RTS 不满足时我们自己的实现（例：自己的容器/机器绑定表，不走 rtsforeman 账本）。
- 新增 native 执行器（v1.1 规划）：`adapters.native.gather.*`（GatherExecutor：MINE/SCAVENGE）、`adapters.native.farm.*`（Plant/Harvest）、`adapters.native.supply.*`（Refuel/Restock）。RTS 没有自动采矿，这几个一开始就自己写。
- `WorkOrderEngine`/`TaskScheduler` 构造时**显式 new** 并注册适配器，直接指定类。

**先切出去的顺序**（绑得最紧 → 最该有边界）：
1. 站点/库存数据（StationRegistry / StorageAccessConfig / rtsforeman 账本）
2. 容器/机器绑定（RtsForemanBridge.bindAt —— RTS 的对账会清掉不在账本里的站点，这是 RTS 的规则，不是我们的）
3. 合成器（ProductionPlanner/RecipeSearch）——先当黑盒
4. 执行（TaskManager 的 job / projection / StructureLib / 维护动作）
5. 放置/拆除/扳手（BlockPlaceAction 等）

## 3. 合成树（CraftTree）与规划器接口

### 3.1 CraftTree —— 统一数据格式（沿用游戏内配方树）
节点字段沿用现有 `ProductionPlan` / `RecipeTreeNode` 数据：
`item / requiredCount / fromStockCount / fromEarlierStages / craftedCount / recipe(machineId, …) / station / batches / missing / statusNote / children[]`（另带 stages 等执行信息）。
**页面渲染、展开/折叠、只看缺料、点选，全部只认这份 CraftTree**，不关心它由哪个规划器产生。

### 3.2 CraftPlannerPort —— 接口，两个实现
```java
interface CraftPlanner {
    String id();                              // "rts.auto" | "sim"
    CraftTree plan(CraftRequest req);          // target, count, stock, stations + 各实现自己的选项
    List<RecipeChoice> choices(node, req);     // 页面上点节点列可选配方
}
```
| 实现 | 来源 | 看什么 | 不看什么 |
|---|---|---|---|
| `RtsAutoPlannerAdapter` | RTS `ProductionPlanner` / `RecipeSearch` | 库存/站点；**收藏 + 样板（pin/pattern）** | 电压 |
| `SimPlannerAdapter` | 我们的 `FeasibilitySimulator` → 同一 CraftTree | **电压**（最高电压档）、维度、可采集资源 | 样板 |

- 两者**输出同一份 CraftTree**；页面有「规划器」下拉：自动(RTS) / 仿真(按电压)。
- 请求里带各实现需要的选项：RTS（收藏/样板/手动 pin）；仿真（voltageTier、dimensions、gatherable）。
- 页面点选：从任一棵 CraftTree 起步 → 点节点 → `choices()` → 改我们自己的树模型（pin 覆盖 / route pin）→ 可重新规划或执行。「样板/收藏」是 RTS planner 的语义；仿真 planner 没有这个概念。
- 换规划器 = 重新出一棵树；手选 pin 属于树/任务状态。

### 3.3 执行
合成树的**执行规划 RTS 已经实现**，我们只调用：CraftTree → `ProductionPlan` → `TaskManager.launchQueueEntry` / `PreparedPlanPolicy` / `ProductionJob`（分阶段执行）。对应 `RtsCraftExecutorAdapter`（`TaskExecutionPort` 的一个实现）。

### 3.4 现状（S7 已有原型）
`autobuild-web` 已有「合成树」tab（缩进树、展开/折叠、只看缺料、节点配方选择、保存模式 收藏|样板|仅本单、样板模态、禁用/恢复、队列编辑），配套 19 个 `autobuild_tree_*` 工具和 `com.gtnhrts.external.CraftTreePort ← RtsCraftTreeAdapter`。
**下一步**：把 S7 的“树”抽象成 §3.1 的 CraftTree、规划器换成 §3.2 的接口与两个实现。

## 4. 外部页面 / API

- 页面 `autobuild-web/`（`server.py` + `index.html/app.js/tree.js/style.css`）→ `/api/*` → 游戏内 `127.0.0.1:25575/api/v1/tools/call` 的 `autobuild_*` 工具。
- 页面：自动建造（工作区/整平/顶棚/设备/订单）、合成树、样板·收藏、维护监视等。
- 待加：**工单/Task 中心**（统一列表/依赖/优先级/状态）→ `autobuild_jobs_status` 等。
- 工单中心（规划）：按 **模板** 分组 / 筛选；一次性工单显示产物，工作流工单显示节点状态（下次触发 / 最近触发）；采集/种植/补料的下单表单（照模板的参数 schema 生成）。
- 以后若做游戏内页面：另建在我们自己的核心/API 上，不碰 RTS 界面（见 §0）。

## 5. 游戏内界面：全部回退

用户决定：之前做的游戏内界面修改全部删掉。要回退（回到会话前 `f5edf04`）的 UI 文件：
- `ui/screen/ConstructionPage.java`（整页删除）、`assets/.../pixel_icons/nav_construction.png`、`ui/glass/RtsPixelIcons.NAV_CONSTRUCTION`
- `ui/screen/LiquidCommanderScreen.java`：`Route.CONSTRUCTION` + 建设页接线、`仿真求解` 按钮与反馈 toast 等 → 整个文件还原 `f5edf04`
- `ui/screen/LiquidOverlays.java`：仿真设置页 → 还原 `f5edf04`
- `test/.../ui/screen/CommanderLayoutTest.java`：相应的改动 → 还原

**保留**（不是 UI，是 RTS 内核的增强 / 我们的 planner 实现）：仿真求解器（`FeasibilitySimulator` 等）、`CraftingUiApi/ProductionQueue/TaskManager` 等内部逻辑、`BuildOrder/PowerTicket/Maintenance` 代码、`RtsConfig` 的配置项。
今后新功能只做外部页面。

## 6. 现状清单（截至 v1 第一阶段，2026-12-23）

已实现（作为 RTS 增强 / 页面）：
- 仿真求解器（`FeasibilitySimulator`、`GatherableResources`、回填配方树等）
- 建设 S0-S3：建设订单（整平/设备/批量/顶棚/多方块）、动态设备发现（GT 元机器注册表）、供电 P0-P3（PowerTicket、steam）、维护 P0-P2（StationWatch、探针/自动修复）、S6 创造免材料、S7 外部合成树 + 创造开关。
- 外部页面 + `autobuild_*` 工具（操作桥/遥测）。
- **v1 第一阶段（已实现）**：`com.gtnhrts.task` 模型 + `TaskHub` 只读聚合
  - `TaskKind / TaskState / WorkOrderState / BlockedReason / Task / WorkOrder / WorkOrderSource / TaskHub / TaskSnapshotJson`
  - `task.adapters.rts.*` 四个只读快照适配器：BuildOrder → BUILD/FLATTEN/ROOF（供电阶段 + POWER 任务）、独立 PowerTicket → POWER、StationWatch → MAINTAIN、ProductionQueue → CRAFT；`RtsSources.hub()` 显式装配
  - 工具 `autobuild_jobs_status` + 外部页面「工单」tab（`jobs.js`）；全量 1588 tests
  - **当前 RTS 任务遥测**（`runtime` 块）：`TaskReport`、`activeJob`（state / target / step / stageIndex / completedStages / stageCount / runningMachines / failureReason / paused…）、`activeProjection` / `activeDemolition` / `activeMaintenance`、`queueRunning` / `hasPausedOrSuspendedJob` / `hasRecoverableJob`；正在执行的 CRAFT 任务带 step 文案与 stage 进度。页面「工单」tab 顶部「当前 RTS 任务」卡。
  - 仍只是看：**没有自己的 WorkOrderStore / 提交 / 取消 / 调度 / 工作流节点**
    *2026-12-23 晚更新：已有 SQLite 镜像的 `WorkOrderStore` 和第一条配置驱动工作流运行时，见 §15 与 [workflow-refuel-v1.md](workflow-refuel-v1.md)。*
  - **区域规划器（v1 第二阶段）**：`autobuild_map_data`（工作区矩形 / 站点机器 / 仓储位置 / 建设订单矩形 / 投影 / 玩家）+ `autobuild_map_slice`（基准面 Y 一层切片：`.` 空气 `#` 固体 `~` 液体 `?` 未加载，≤128×128）+ `autobuild_area_add` / `autobuild_area_remove`；外部页面「地图」tab（`map.js`，Vue 3 + SVG）：滚轮缩放 / 拖动平移 / 适配全部 / 回到玩家 / 划区（拖 X/Z 矩形 → 填 name + scope + Y 底顶 → 保存）/ 工作区列表定位·删除 / **基准面 Y**（默认玩家 Y；穿过基准面的工作区亮显其余淡显；新划区 Y 默认 基准面..基准面+11，层高可改；底图画该层切片）。写的是 `StorageAccessConfig` 的同一份工作区配置。

尚未实现（工单核心的本体）：
- 我们自己的 `WorkOrderStore`（持久化）、submit / cancel / retry、`TaskScheduler`；端口 `TaskExecutionPort` / `WorldDataPort` / `BlockOpsPort` / `TelemetryPort`（`RecipePlannerPort` 见 §3）；
- CraftTree 统一 + 两个 planner 实现；需求展开（§1.9）；
- 工作流节点（§1.7–1.8）：`WorkflowTemplate` / `WorkflowRuntime`、`EVERY` / `WHEN` 触发；*2026-12-23 晚已有第一个配置驱动的 `TARGET_REGISTERED → refuel` 实例，见 §15。*
- v1.1 的 采集 / 种植 / 补料：只有规划。
- 游戏内 UI 回退：**已完成**（`d2d0eac`，见 §5）。

## 7. 迁移路线

1. **核心骨架**：`WorkOrder / Task` 模型 + `WorkOrderStore` + `TaskHub`（统一 list/submit/cancel/retry）；页面「工单」tab。—— v1 第一阶段已落：模型 / TaskHub 只读聚合 / 页面 tab / `autobuild_jobs_status`；**还差** WorkOrderStore + submit/cancel/retry + TaskScheduler。
2. **端口/适配器**：`TaskExecutionPort`、`WorldDataPort` 等接口 + `adapters.rts.*` 先包现有能力。
3. **合成树统一**：CraftTree + `CraftPlanner` 接口；RTS 实现 + 我们的仿真实现；`CraftTree → ProductionPlan → RTS executor`。
4. **调度/依赖**：TaskScheduler 单执行槽（或可配置并发）、优先级、让位、任务依赖（BUILD → POWER → MAINTAIN）、预留（材料/功率/站点）。
5. **逐个替换**：先做自己的「绑定/站点数据」适配器（不再依赖 rtsforeman 账本），然后其它；RTS 变成可移除的 adapter。
6. **第一阶段范围**：只做工作流的「一次性节点」（`START` + `AFTER` 依赖）——生产 / 建造 两个模板（kind 见 §1.2 生产、建造两组），加上需求展开（§1.9）。采集 / 种植 / 补料（条件触发节点）暂不开工。
7. **条件 / 周期节点（v1.1 规划，暂不开工）**：先把 §1.5 的 Watcher 收进 `WorkflowRuntime`（`WHEN` / `EVERY` 节点），再按由小到大的顺序：
   - `SUPPLY/REFUEL`：最小闭环（绑锅炉 → 读燃料 → 阈值触发 → 加燃料），复用现有机器数据；
   - `FARM`：PLANT + 成熟 watcher + HARVEST + 补种；
   - `GATHER`：MINE / SCAVENGE。最大块，需要 native `AgentPort`（寻路/挖/拾取），单独分阶段。
   每类都先出小设计再写。

## 8. 不变量

- 工单/Task 核心不 import RTS/MC 类型（值对象/接口在自己的层）；只有 adapter 碰 RTS。
- 不重写 RTS 内核；RTS 现有数据格式与存储保持兼容（域存储是 payload 权威，工单只存信封/引用）。
- 取消/重试语义沿用各域（不丢已放方块/线缆）。
- 游戏内不再加 UI；所有操作为外部页面 / API。
- 适配器直接指定类，不用反射/扫包。
- 一次性工单有 `goal`（产物 / 完成条件）；工作流工单**没有产物、没有 DONE**（持续职责，只能暂停 / 取消）。执行由 Workflow 描述（节点 = 触发条件 → 派发任务）。补料 / 种植 = 工作流模板的不同参数，不是工单类型。Task 一律同步；一次性 / 常驻只是节点 trigger 不同。
- 工作流 = 模板类（代码）+ 参数 / 节点状态（落盘）；条件类型预设、参数配置；不用表达式 / 脚本 / 重型引擎。需求展开只生成 Task，不展开出工作流节点。
- Watcher 只读、按 tick 切片、有限流；不占执行槽、不阻塞服务器 tick。
- 史蒂夫相关的执行默认串行（单执行槽）；watcher 生成的 Task 与手动任务走同一个队列和优先级。
- 异常不穿出 tick：`WorkflowRuntime` / `TaskScheduler` / adapter 入口统一 catch → `FAILED + lastError`。条件三值 `SATISFIED / NOT_SATISFIED / NOT_READY`——读不到不派任务。
- Task 必有 `owner`（workOrderId, nodeId?）：工单停止 / 取消级联取消其未终结任务；暂停不自动取消在途。工作流工单没有 DONE，有 `DEGRADED / BROKEN`（可恢复）。

## 9. 实施进度（2026-12-23 夜，SQLite / 排式布局）

**已做**
- 统一 SQLite：com.gtnhrts.storage.RtsDatabase（config/gtnhrts/gtnhrts.db，schema_migrations，SCHEMA_VERSION=7），内嵌 sqlite-jdbc 3.46.1.3（libs/ + jar 内打包）。
- 表：work_orders / work_tasks / work_order_history / work_task_history / work_order_events / work_rows / work_row_cells / build_orders / power_tickets / station_watches / storage_kv / production_queue / production_blobs。
- WorkOrderStore：TaskHub 快照同步（非终态 upsert 当前表；终态同事务归档 + events；快照消失 → STOPPED 归档）；utobuild_jobs_status 每次同步，返回 archivedNow/storedActive/storedHistory。
- BuildOrderStore / PowerTicketStore / StationWatchStore：load 先读 SQLite，空则旧 JSON 首次导入；save 写库（事务整批）+ 老 JSON 兼容快照。StorageAccessConfig：storage_kv（load 先从库拉回再走原 properties 解析；save 写文件后镜像）。ProductionQueue：production_queue（useQueueWorld 先拉库，flushQueue 写库）。成功路线/样板/pin/禁用：production_blobs 写镜像，读前 pullFromDb。
- RowRegistry（work_rows + work_row_cells，已并入 RtsDatabase 同一连接）：register/list/get/updateStatus；utobuild_rows_list；utobuild_row_plan {register:true} 登记；地图 tab 渲染设备排（机器格按状态着色、线格折线、供能机位；「设备排」勾选）。
- 工作区 facing（WorkArea 记录加 facing，默认 SOUTH，持久化到 properties 的 workArea.N.facing；utobuild_area_facing；row_plan 默认用工作区朝向）。
- 排式布局：RowLayoutPlanner（每排 ≤8、无间隔、第二格、背面线、排距 3、最左供能机位）；策略层 RowLayoutPolicy / GtSingleBlockRowPolicy（gt.singleblock，只认 stationKind=GT_SINGLEBLOCK）/ RowLayoutPolicies 注册表——熔炉、工作台、炼药锅、其它 mod 不套用（需各自登记策略）。
- 建设流程：utobuild_row_build {deviceId,count,areaIndex?} = 找工作区 → 策略排布 → 提交 BuildOrder（pendingSites=机器位）→ 登记工作排。

**未完成 / 待实机确认**
- 游戏自 16:34 热部署崩溃退出后未重启（热部署目录已清空，下次启动走新 jar）。schema v2..v7 迁移、SQLite 读写、策略、row_build 都还没在游戏里跑过。
- row_build 的两个风险：pendingSites 的 Y=y0+2（BuildOrderManager 自己算的是 y0+1）；第二格下面是空的 → BlockPlaceAction 的相邻支撑面要求（第一台很可能找不到可点击的支撑面）。需要「临时支撑块放→放机器→撤」或相邻供能设备先放之类的规则。
- 供能设备：型号设置（默认 + 可改）、「供能机位」只登记了坐标；供能设备实际放置、线缆/管道、蒸汽出口/排气孔尚未实现。
- 「建设工单」目前是 RTS 的 BuildOrder + 工作排登记，不是我们自己的 WorkOrder 提交/调度（WorkOrder 仍是只读聚合 + SQLite 镜像）。
- 找空排（扫过已占用的排）未做——row_plan / row_build 都从区角重算。
- 部分旧持久文件（storage cache、topdown 的 RtsWorkflowStore/TaskStore、生产产线、PassiveBlacklistStore、chestPartners 等）还没迁 SQLite。

## 10. 实施进度（2026-12-23 17:15，代码阶段收尾）

上一节「未完成」里能在代码层做完的，这一轮补齐（全部通过 `test`：1618 tests / 0 failures；`reobfJar` 产物已装）：

- **排式布局设备型号设置**：`StorageAccessConfig` 新增 `row.supplyItem / row.cableItem / row.steamPipeItem / row.steamVentItem / row.supportItem`
  （properties + storage_kv，有默认、可改、重载保留；supportItem 默认 `minecraft:cobblestone`，其余默认空 = 还没选，不自动放）。
  新工具 `autobuild_row_settings {supplyItem?,cableItem?,steamPipeItem?,steamVentItem?,supportItem?}`：不带字段=读；带任一字段=改并立即持久化。物品用 canonical key（`registryId@meta`）。
- **planner 更严**：`RowLayoutPlanner.plan/planFrom` 现在也校验 每排的供能机位 与 每个管线格（用途/被占/未加载/受保护/下方必须空气）；
  `planFrom(..., startRow)` 可从第 N 排起排；`maxStartRow(box, facing)` 给搜索上界；`usableCell(...)` 暴露单格可用性给「下一台」复核用。
  `RowLayoutPolicy.planFrom(...)` 默认实现 + `GtSingleBlockRowPolicy` 覆盖（其它族策略照旧只实现 plan）。
- **找空排**：`autobuild_row_build` 先读 `RowRegistry.list(worldKey,dim)`（未取消、machineY 相同），把已登记排的 机器/线/供能 格当障碍，
  从第 0 排起 `planFrom(...)` 逐排往后试到 `maxStartRow`，第一排排得下的就用；返回增加 `startRow`。
- **临时支撑块（第二格机器的支撑问题）**：`BuildOrderManager` 单方块放置前 `ensureScaffoldForSite`：
  站点 6 邻没有实心方块、周围也没有待放投影时，在站点正下方加一块 `row.supportItem` 的 GhostProjection 垫块
  （groupLabel `建设支撑:<order>`；正常订单有地面支撑 → 不触发）。机器放好进 VERIFYING 并 `markSiteBuilt` 后 `releaseScaffold`：
  交给 `DemolitionManager.addTargetsBatch` 撤掉；自动拆除没开则 detail 留警告。**机器下面最终仍是空气**。每排第一台各垫一次。
- **「下一台」复核修正**：`advanceToNextSite` 原来对 pendingSites 用 `BatchSitePlanner.isUsable`（要求 `pos.y == placeY` 且要下方实心支撑）
  → 会把 y0+2 的排式机器位全丢掉退回 AUTO。现在 `next.pos.y == placeY+1` 时改用 `RowLayoutPlanner.usableCell`（无间距检查，相邻是故意的）。
- **还没做**：供能设备 / 线缆 / 蒸汽管 / 排气孔的**实际投影生成**（现在只到 设置 + 规划格 + 注册表；row_build 只下机器订单）；
  「自己的 WorkOrder 提交/调度」；剩余旧持久文件的 SQLite 迁移（storage cache、topdown RtsWorkflowStore/TaskStore、生产产线、PassiveBlacklistStore、chestPartners）。
- 仍未在游戏里跑过：schema 迁移、SQLite 各 Store、排式布局、row_build、临时支撑链。下次启动直接用已装的新 jar。

## 11. 2026-12-23 17:40 实机跑通 + 接线/供能做进 row_build

实机（新 jar 0.1.8.28）：`autobuild_row_build` gt-mte-301 基础研磨机 ×10 → 1 次重试后 DONE：
第 1 排 8 台 (328..335,5,221)，第 2 排 2 台 (328..329,5,226)，10 个站点登记成功，y=4 全部空气（临时圆石支撑块撤干净了）。
第一次失败的原因是「周围无实体支撑方块」重试后正常（支撑投影链能跑，但首轮会失败一次，待查）。
两排 work_rows 仍是 PLANNED（状态未回写 → 本次补上）。

- `autobuild_row_build` 现在在设了 `row.supplyItem` + `row.cableItem` 时会顺带加投影：
  每排最左供能设备格 + 每台机器背面线格的 GhostProjection（标签 `建设供能:<order8>` / `建设管线:<order8>`）。
  供能机位没支撑时在正下方加一块 `row.supportItem` 的临时支撑投影（`建设供能支撑:`）。
  返回多了 supplyProjections/lineProjections/supplyScaffolds。
- 新类 `RowSupplyScaffolds`（由 BuildOrderManager.tickInternal 每 tick 调）：供能设备落地后自动拆除它下面的支撑块；
  同时每 2s 把 work_rows.status 跟 orderId 对应的 BuildOrder 对齐：DONE→BUILT、其它终态→CANCELLED、其它→BUILDING。
- 新工具 `autobuild_rows_clear`：当前世界/维度 `work_rows` 全部标 CANCELLED（只动登记表，不动方块）→ 找空排不再被旧排挡。
- 供能/线缆型号（已设为默认选择，可改）：`row.supplyItem=gregtech:gt.blockmachines@171`（低压电池箱）、
  `row.cableItem=gregtech:gt.blockmachines@1249`（8x锡线缆，LV，够 8 台机）。蒸汽管/排气孔仍未接。
- 旧测试的 10 台研磨机已 demolish_blocks 拆掉；重启后还需调 autobuild_rows_clear 把两条旧 work_rows 标 CANCELLED。

### 热部署实机（17:38–17:43）
- HSA 热部署可用：把 8 个改动 class 复制进 `.work/hot-deploy/hot/classes` 后自动重载
  BuildOrderManager / Runtime / AutoBuildTools / AiToolSchema / PropDef 成功；新逻辑（供能/线缆投影、状态回写）立刻生效。
  例外：`TOOL_NAMES` 是 static final 数组，热重载不重跑 <clinit> → 新工具 `autobuild_rows_clear` schema 里有、执行白名单里没有（未知工具）；
  这次旧排的 CANCELLED 是用 python sqlite3 直接改 work_rows 的（重开新 jar 后该工具正常）。
- 第二次 row_build（清掉旧排后）: 2 排：z=220 供能 327 + 线 328..335（对 z221 的 8 台）；
  z=225 供能 327 + 线 328..329（对 z226 的 2 台）。order DONE。**供能=低压电池箱，线=8x锡线缆。**
- 热部署实测抓到一个 bug：RowSupplyScaffolds.tick 刚 watch 时支撑块还没落地（空气）→ 一看到空气就把记录删了 →
  供能设备下面的 2 块原石没被撤。已改成「空气就继续等」（只在支撑块出现且供能设备也出现时才拆除）；热重载修好的类 + 手动 demolish 两块 → y=4 已全空。

## 12. 2026-12-23 18:05 线缆「对链接」

- 实测：放置完成后 8x锡线缆的 mConnections 残缺（8/16/40/56…），不是每根都连到相邻线/机器/电池箱。
  原因（GT MetaPipeEntity.checkConnections）：gt6 风格电缆（GTProxy.gt6Cable）下只重试「本来已连接」的边
  → 放置顺序造成的半连不会自己长好；setCheckConnections 只置标志，也没用。
- 修法：对每排 BUILT 且线格都是线缆的行，在服务端世界对每根线缆六向 connect()；再 disconnect 掉没有邻居的边
  （去掉 GT6 对空气的开放口）；markBlockForUpdate 同步客户端。目标掩码：中间 56 (E|W|S)、行尾 24 (W|S)。
  实测 3 排：56×7,24 | 56,24 | 56,24（最后一排是自动重连，没有手工调）。
- 自动：RowSupplyScaffolds.ensureCableLinks（tick 每 2s，每行一次 REWIRED_ROWS）；工具 autobuild_rows_cables {fix?} 诊断/重算。
- 热部署坑：把 server world 逻辑挪进 topdown 新类 RtsCableLinkFixer → hot/classes 里的新类加载不到（NoClassDefFoundError）→
  回退成留在 AutoBuildTools + RowSupplyScaffolds，并给 PureClientAndCacheTest 的「纯客户端不许碰服务器世界」加了这两个文件的例外
  （注释：专用服 getServer()==null → 空操作）。
- isAutoBuildTool 放行所有 autobuild_* 前缀（TOOL_NAMES 静态数组热部署不刷新，新工具之前报「未知工具」）。
- 新工具：autobuild_rows_cables（查线缆掩码 / fix 重算）。

## 13. 2026-12-23 19:50 — 排 / 槽 两概念 + 按排工序（一排做完再做下一排）

排 = 共享持久资源（`work_rows`：区域、policy_id、device_id、tier、机器 facing、line_dir、machine_y、supply、status）；
槽 = 一个机器位（`work_row_slots`：背面线格 + 机器格，state FREE/RESERVED/BUILT，order_id）。
**不同 device_id 不能同排**（同区、同朝向、同 machineY、同区界才复用）。

- `RowRegistry`：`policy_id` / `line_dir` 列（老库自动 ALTER）；`work_row_slots` 表；`Slot{index,line,machine,state,orderId}`；
  `reserveSlot` / `reserveSlots` / `releaseSlotsForOrder` / `setSlotState`；`findReusableRow`。
- 新排按**整排容量**登记（`RowLayoutPlanner.rowCapacity`，最多 8 槽；不够整排时退回旧的小排）。
  `autobuild_row_build` 先找同区/同设备/同朝向/同 machineY 的可续排 → 从 FREE 槽里续 `count` 个（世界可用才要），
  不够才开新排；`pendingSites` = 本次预留槽的机器格。返回多了 reusedSlots/newSlots/slots。
  第二个 1 台工单复用同一排：共用 1 台电池箱，只补 1 格线 + 1 台机器（实测）。
- 供能设备 facing = `RowLayoutPlanner.lineDirection(machineFacing)`（机器朝 S/N → EAST，朝 E/W → SOUTH）。
- 新类 **`RowBuildFlow`**（每 tick 由 BuildOrderManager 调）：从库里的预留槽 + 世界现状**现算**当前排/阶段：
  `SCAFFOLD`（供能 + 本排未建槽的临时支撑）→ `SUPPLY`（供能设备，最左）→ `LINES`（本排槽的线）→ `MACHINES`
  （本排槽的机器）→ 下一排。工单还在 FLATTEN 时返回 stage NONE（把排式投影全压住）。
- 门控：`TaskManager` 的投影派发用 `RowBuildFlow.projectionGate`（只放行当前阶段格；非排式投影照旧）；
  `BuildOrderManager.pickReachableSite/advanceToNextSite` 用 `RowBuildFlow.filterSites`（机器只在 MACHINES 阶段可选）。
  「可达最近/步行代价」只在同一阶段的允许集合内用，不跨阶段。
  `advanceToNextSite` 里「下方不是空气」的复核允许下面是我们垫的临时支撑（`RowSupplyScaffolds.isWatched`，否则
  支撑先垫好的槽会被当成不可用而跳过 → 退回 BatchSitePlanner 乱放，实测踩到）。
  排式工单待建槽缺失时 fail，不退回普通排布（`RowBuildFlow.isRowOrder`）。
- 状态回写按槽：机器格已有方块 → 槽 BUILT；槽的工单终结 → 槽 RESERVED→FREE 可续；排：全槽 BUILT→BUILT、
  有 BUILT/RESERVED→BUILDING、无→PLANNED。`ensureCableLinks` 按「已分配槽的线都放好」触发（不再等整排 BUILT），
  续用新槽后会再对一次链接（REWIRED_COUNTS）。
- `autobuild_rows_list`：每排多 `slots` / `policyId` / `lineDir`，顶层 `flow`（当前排/阶段诊断）。
- 热部署坑：**改 ProjectionManager 会热重载失败**（AnonymousClassPatchPlugin: net.minecraft.world.World NotFound →
  redefine 失败，类还是旧的）。所以没有给它加 filter 重载：门控候选改在 TaskManager 侧
  （`pickGatedReadyProjection`，按有支撑优先+距离），ProjectionManager 保持旧类。
- 实测（创造免材料，gt-mte-301 基础研磨机）：
  ① 1 台新排：脚手架(328..330,4,221 + 327,4,220) → 电池箱(327,5,220, facing EAST) → 线 328..330 → 机器 328..330；
  ② 再下 1 台（复用槽1）→ 复用 1 槽，无新供能，只放 1 线 + 1 机；③ 3 台复用槽 2..4 一次完成；
  ④ 5 台填满槽 3..7 → 排 BUILT；⑤ 下一单 1 台自动开下一排（z=225/226）；
  ⑥ 10 台跨两排：先把本排 7 槽机器 (329..335,5,226) 全做完，才转下一排 scaffolds(4)→supply(327,5,230)→lines→
  机器 (328..330,5,231)。全程 slot 状态/排状态回写正确。
- 注意：本轮到 19:53 为止的 24 台（3 排，其中第 3 排只见证了 3/8 槽）是测试留下来的；`autobuild_rows_clear` +
  demolish 可清理。

## 14. 2026-12-23 20:10 — 蒸汽机：锅炉 + 管道；同族可同排（device_id 下放到槽）

- 用户纠正：**蒸汽机不是 LV 机器**。「低压蒸汽的产能设备」= 小型燃煤锅炉（`gregtech:gt.blockmachines@100`），
  蒸汽机的「线」= 流体管道（用 青铜流体管道 `gregtech:gt.blockmachines@5122`）。
  `autobuild_row_settings {supplyItem:"...@100", cableItem:"...@5122"}` 后 `autobuild_row_build` 就是
  锅炉(左) + 管道(背面线格) + 蒸汽机。**这两个设置是全局的**，之后建电力机要改回 低压电池箱@171 + 8x锡线缆@1249。
- 第一次按 `device_id` 复用 → 六种蒸汽机是 6 个 device_id → 6 排、每排 1 台（7 槽空着）。用户问
  「为什么每个机器都放一排」→ 把同排条件放宽成**同族**：同工作区/同朝向/同 machineY/同 policy/tier，
  且 `isSteamDevice(显示名含"蒸汽")` 相同（蒸汽族 ↔ 电力族 不能同排，因为供能/管线不同）。
  `work_row_slots.device_id` 记每个槽实际放的设备；`reserveSlot(s)/reserveSlots` 多带 deviceId；
  释放时一并清空。`autobuild_rows_list` 的 slot 也带 deviceId。
- 重新建（清掉 6 排后）：6 张 1 台工单（蒸汽熔炉/研磨机/提取机/锻造锤/压缩机/合金炉）→ **同 1 排**：
  slot0..5 = 328..333,5,221 各自不同型号；供能 1 台小型燃煤锅炉 327,5,220；管道 328..333,5,220 一条。
  管道连接掩码：328..332 = 56 (W|E|S)，333 = 24 (W|S) —— 自动对链接成功（没有手工 fix）。
- 修了自动对链接的一个抢跑：REWIRED_COUNTS 原按「RESERVED+BUILT」计数 → 线刚放好、机器还没放时
  就记成已对完，机器来了不再连。现在只在 `RESERVED == 0 && BUILT > 0` 时按 BUILT 数对链接。
- 实测：6 张单（每张 1 台不同型号）依次 DONE；row.status=BUILDING，6 槽 BUILT、2 槽 FREE；
  slot.device_id 与型号一一对应（103,106,109,112,115,118）。

### 20:20 修正：机器下面那排脚手架是多余的
- 用户指出「机器下面那一排脚手架多余放了」：`RowBuildFlow` 的 SCAFFOLD 阶段之前给本排每台机器都垫了
  圆石（328..333,4,221 六块），而 LINES 阶段先把背面线/管放好 —— 线缆/管道方块本身就满足
  `hasAdjacentSupport`（非空气、非液体、不可替换），机器直接贴着它放即可；只有最左的供能设备
  在空地上还需要垫一块。
- 改：SCAFFOLD 只对供能设备 `addScaffoldIfNeeded`，机器不再预垫（`ensureScaffoldForSite` 兜底还在，
  但这时 hasAdjacentSupport 已为 true → 不会触发）。清掉重建实测：日志 0 条 `建设支撑:`，1 条
  `建设供能支撑:`；6 台全部 DONE，管道掩码 56×5 + 24，y=4 最终为空。

## 种植区 v1

- 设计稿：[docs/farm-zone-v1.md](farm-zone-v1.md)（2026-12-23 定稿：页面配单作物、禁骨粉、光照/锄地按作物性质、光源火把、水坑复用布局；种植 ≠ 杂交）。

## Web 控制台改造（2026-12-23 晚）

- 详见 [docs/web-console-v1.md](web-console-v1.md)：Vue Router + Ant Design Vue 的 MES 侧栏 SPA（`src/views` 五个路由页）、
  五个页面重绘、地图方块/槽位/设备/贴图渲染、JourneyMap 俯拍图底图（rtsforeman `/rtsforeman/v1/map/*` + server 代理）、
  `autobuild_map_topdown`、图标 64px 与 pixelated 清晰度修复，以及 hot class 用 dev 名导致 `getMinecraft()` 刷屏的事故记录。

## 15. 2026-12-23 22:20 — 第一条配置驱动工作流：燃煤锅炉补煤（已落地，待重启实机复验）

详细文档：[docs/workflow-refuel-v1.md](workflow-refuel-v1.md)。本节只记进度。

**规则（用户定稿）**：规则是配置，工单参数也是配置，不写死在代码里。
- 规则 `rule.coal_boiler.refuel_on_registered`：`TARGET_REGISTERED` + `targetKind=coal_boiler` → 开启工单定义
  `wf.coal_boiler_refuel`。燃煤锅炉“注册”= 玩家放置（PlaceEvent）或进世界/换维度时从 `loadedTileEntityList` 回填发现。
- 工单定义 `wf.coal_boiler_refuel`（模板 `refuel`）：`itemId=minecraft:coal, itemMeta=0, triggerGap=16,
  fillTo=64, intervalTicks=20, minWaterMb=500, sourcePolicy=inventory_then_storage`。
- **缺口 = fillTo − 槽内该物品数，严格大于 triggerGap 才补**（47 个→缺口 17→补到 64；48 个→缺口 16→不补）。
  **缺水不触发**：缺口>阈值后，`waterAmount < minWaterMb(500)` 则保持 ARMED、只写 lastError，不派补料也不取料；
  水位达标才补。`minWaterMb=0` 可关闭水位门槛。
- 补料用 `TaskManager.startPutItemIntoContainer` 走真实玩家装填（走到→开窗→点击 2 号燃料槽），不直接改库存；
  完成以重读燃料槽实际增量 `added>0` / 缺口≤阈值为准。背包没有时按策略 `inventory_then_storage` 先调用已有的
  `TaskManager.startFetchFromStorage` 从附近仓储取，取完重判；取不到=BLOCKED NO_MATERIAL；其它燃料不覆盖=OTHER_FUEL。

**数据模型与持久化**（SQLite schema **v9**）：
- v8 `workflow_orders(id,world_key,dim,state,updated_at,json)`：每个实例整条 JSON（解析后的参数 + 节点运行态 + 最近 8 条 Task）。
- v9 `workflow_definitions(id,name,template,enabled,params_json,updated_at)`、`workflow_rules(id,name,enabled,trigger_kind,target_kind,workflow_definition_id,updated_at)`。
- 默认配置在资源 `assets/gtnhrts/workflow-defaults.json`；首次两表都空时由 `WorkflowRuntime.loadConfig` 导入；
  参数用 `RefuelParams.fromJson` 严格校验，缺字段/非法不回退代码常量。改 DB 后重启（或换世界重新载入）生效；
  当前没有写配置的 API/UI。
- `WorkflowOrderRecord.toWorkOrder()`：`source="workflow", template="refuel", goal=null, readOnly=false`；
  `WorkflowRuntime implements WorkOrderSource`，在 `RtsSources.hub()` 里追加，TaskHub→`WorkOrderStore` 继续做镜像/归档。
  目标方块消失→实例 STOPPED、删 `workflow_orders` 行；下一轮 WorkOrderStore sync 把它归档为 STOPPED（工作流无 DONE）。

**代码**：
- 新增 `workflow/WorkflowRuntime`（通用运行时：规则匹配 / 节点状态机 / REFUEL / 取料 / 水位门 / 刷新配置参数）、
  `workflow/WorkflowTargets`（targetKind 适配器注册表）、`workflow/CoalBoilerAccess`（`coal_boiler` 适配器：只认
  `MTEBoilerBronze/Steel`，读 mInventory[2] 与水量，不写业务数值）、`workflow/CoalBoilerRefuelRuntime`（已废弃的空壳，
  仅为卸载旧 HSA 监听器留的 no-op，下一次清理可删）。
- 新增 `task/workflow/{RefuelParams,RefuelMath,WorkflowNodeState,WorkflowDefinitionRecord,WorkflowRuleRecord,WorkflowOrderRecord}`、
  `task/WorkflowInfo`、`storage/{WorkflowConfigStore,WorkflowOrderStore}`、`workflow-defaults.json`、`WorkflowConfigTest`。
- 改：`RtsDatabase.SCHEMA_VERSION=9`（v8+v9）；`WorkOrder.workflow`；`TaskSnapshotJson` 的 workflow / workflowConfig；
  `RtsSources` 加 runtime；`TaskManager` 加 `ensureRegistered()`（每 tick START 最前，手工注册 Forge/FML 事件监听）
  和 `isDirectPutActive()`/`isDirectFetchActive()`；`ClientEventRegistrar` 跳过 WorkflowRuntime 的启动扫描避免重复注册；
  `JobStatusTools` 在 `autobuild_jobs_status` 加顶层 `workflowConfig{definitions,rules}`；
  工单页 `src/views/jobsInner.html` 的工作流信息行。
- `WorkflowNodeState`：ARMED / FETCHING / IN_FLIGHT / BLOCKED。重载时 IN_FLIGHT/FETCHING→ARMED、原 Task→FAILED。
  `refreshParamsFromDefinitions` 每次 tick 用绑定定义刷新实例参数（旧实例自动拿到新加的 minWaterMb）。

**验证与事故**：
- `WorkflowConfigTest` 8 个测试通过；`PureClientAndCacheTest` 通过。全量 `test` 早一轮的
  `ShortagePlanningTest.smallSharedStockOrdersAgreeWithExhaustiveEnumeration` 是已有随机枚举偶发失败（单独重跑过），
  非本次；之后只跑 targeted。**装 0.1.8.29 正式 jar 后的全新启动仍待实机验收**。
- 热部署事故（详见新文档 §7 与 web-console-v1 §9）：曾把 dev class 放进 HSA → `NoSuchMethodError: Minecraft.getMinecraft()`
  每 tick 一次、FML 刷完整 listener 名单 → 生成 crash report 21:52:46–50、日志超 9 万行（gtnhplanner 只是名单里被连带打印，无责）。
  已换 reobf 类修复并把本轮 hot class/资源移到 `.work/backup/hot-workflow-workaround-*`，之后把 **0.1.8.29 正式 jar 装进 mods**
  并把 `VERSION` 写成 0.1.8.29。热部署期间还手工做过：建 v8/v9 表、补 `schema_migrations`、给定义追加 `minWaterMb=500`、
  删 4 条无 definitionId 的旧实例。`WorkflowOrderStore` 的 static Gson 反射缓存也因热重定义字段而报 worldKey 错误，
  已改每次 `new Gson()`。**以后热部署只准从 `build/libs/` reobf jar 取 class，不许从 `build/classes` 取 dev class。**

**未做**：配置编辑 API/页面、暂停/取消工具、任意 WHEN/EVERY 节点、其他模板（种植/采集等）和更多 targetKind 适配器；
目前只有 `TARGET_REGISTERED` + `coal_boiler` + `refuel` 这一条闭环。

本次文档缺口审计（git 记录 vs docs）见 [doc-gap-audit-2026-12-23.md](doc-gap-audit-2026-12-23.md)。

## 16. 2026-12-23 深夜：维护监视自动重建 / 页面下单走排式（修复记录）

见 [2026-12-23-maintenance-autoadopt-and-row-order.md](2026-12-23-maintenance-autoadopt-and-row-order.md)：
删掉维护 watch 又被建设订单的 `onSiteBuilt`「建成即登记」重建 → 已停止自动纳入（显式 `autobuild_watch_add` 才加）；
页面「建设」只调 `autobuild_submit`（BatchSitePlanner）不走排式 → 设备有 `rowPolicyId` 时页面改调 `autobuild_row_build`。
