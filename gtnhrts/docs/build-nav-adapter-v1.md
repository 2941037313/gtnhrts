# 建设 ↔ 路径规划 适配器 + 更好的放置逻辑（2026-12-23 设计）

> 用户口径：**建设机器按「当前可达的最近方块」摆放**。现在"最近"是欧氏 distSq，不是真实可达/走路距离。
> 目标：加一层 **建设逻辑 ↔ 路径规划** 的适配器（端口 + 适配器），把「下一个放哪个、站哪里、怎么走」交给路径规划算，
> 并使选出来的"最近"是 **真实走得到的最近**。

## 0. 现在是怎么选的（代码现状）

1. `BuildOrderManager` 单方块：`chosen = order.getPendingSites().get(0)`（按 planner 顺序取，与玩家位置无关）。
   → 加 GhostProjection。
2. `TaskManager.tryDispatchNextProjection` → `ProjectionManager.pickNextReadyProjection`：给所有待放投影打分，
   `ProjectionMath.selectNextCandidateIndex / isBetter` 优先级：
   `hasSupport → 非 deferred → 低 Y → inInventory → interiorPriority → inPlaceReady → distSq(欧氏)`。
3. 没有支撑的候选：有相邻待放投影就**等**（`hasAdjacentPendingProjection`），没有就 `recordFailure`。
4. `BlockPlaceAction.tick`：先试原地放（`canPlaceFromCurrentPosition`，含视线/支撑判定）；不行就
   `findBestUnobstructedPlaceVantage` 用静态启发（distSq 等）挑站位 → `NavigationEngine.setGoalAndPath(Goal)` → `AStarPathFinder` 走 → 到了再放。
   实现里还有 `triedVantages`，失败后换下一个站位。

### 问题
- **"最近"= 欧氏 distSq**：隔墙 / 悬崖 / 水 / 门 "近"但走不到；绕路远却可达。选出来的最近经常是选错的。
- **没有路线**：一次只为一个投影找站位，放完重算 → 来回折返、重复 A*。
- **选下一个和可达性无关**：`pendingSites.get(0)` 是固定顺序，可能先让你走到最远的那台。
- **只有失败才知道到不了**：没有「不可达」的诊断，失败要重试/等。

## 1. 端口（Port）：建设逻辑只依赖这个

放在 `com.gtnhrts.building.placement`（纯 Java 模型，无 Minecraft 类型的东西尽量少）：

```java
/** 建设要放的「目标」。 */
final class PlacementTarget {
    BlockPos3 pos;
    PlacementKind kind;     // SUPPORT(脚手架) / SUPPLY / CABLE / MACHINE / LIGHT / ...
    int hintOrder;          // 规划顺序（tie-break 用，不强制）
    String tag;             // 投影 label / 订单 id，回填用
}

/** 从起点出发的一次可达性/代价快照（懒算、带缓存）。 */
interface BuildNavPort {
    /** 站在 from，到 target 的「可达站位」：walkCost + 站位。 null=不可达。 */
    StandChoice reachableStand(BlockPos3 from, PlacementTarget target);

    /** 批量：from 出发到每个 target 的可达站位（一次 flood / A* 多目标；不可达 = cost INF）。 */
    Map<PlacementTarget, StandChoice> reachableStands(BlockPos3 from, Collection<PlacementTarget> targets);

    /** 从 from 走到 stand 的步行代价（块数）；INF=走不到。 */
    int walkCost(BlockPos3 from, BlockPos3 stand);
}

final class StandChoice {
    BlockPos3 stand;   // 玩家脚的格子
    int walkCost;      // 真实步行代价（A* 步数/加权）
    int reachCost;     // 站位→目标的距离（tie-break）
}
```

**两个实现（适配器）**
- `RtsBuildNavAdapter`（真机）：站位候选来自 `BlockPlaceAction` 的 vantage 规则（可站、够得到、视线无遮挡、
  不压目标）；步行代价来自 `GtnhMobilityInspector` + `AStarPathFinder` / `NavigationEngine` 的真实寻路
  （一次多目标 flood，缓存；世界变化/玩家移动才失效）。
- `StubBuildNavAdapter`（测试/无头）：传入一个假的代价表（欧氏或手写矩阵），规划器测试不碰 Minecraft。

建设逻辑（`BuildOrderManager`、`TaskManager` 的投影调度、`BlockPlaceAction` 的站位选择）**只调端口**，不直接调 A*。

## 2. 更好的放置逻辑（算法）

### 2.1 「当前可达的最近方块」
```
候选 = 当前可安装的目标：
       hasAdjacentSupport(world,pos)  或  hasAdjacentPendingProjection(dim,pos)（支撑链，现有规则）
对每个候选：choice = port.reachableStand(playerPos, target)      // 不可达 → 跳过
选 walkCost 最小的；打平用 hintOrder（规划顺序）/ reachCost
```
- **walkCost 是真实步行代价**，不是欧氏。隔墙的近目标会被判不可达/更贵；绕路可达的会被选中。
- 若所有候选都不可达 → 不空转：报 blocked 原因（每个 target 的 `UNREACHABLE / NO_STAND / NO_LOS / NO_SUPPORT`）。
- 结果就是用户说的「当前可达的最近方块摆放」——只是"最近"改成走得到的最近。

### 2.2 一次算一批 + 站位复用
- `reachableStands(from, 所有候选)` 一次多目标搜索（限制预算，不逐个 A*）。
- **站住不动先放完**：同一个站位（够得着 + 有视线）能放的 target 全部放掉，再决定下一个站位（批量）。
- 放完/世界变化只局部更新（新出现的支撑让邻居变「可安装」）。

### 2.3 路线（不只下一个）
- 对「可安装的站位」做路线：从当前点起 **最近邻 + 2-opt（N 小）/ 蛇形 hint**，
  尽量减少折返；按排方向做 snake 作为 tie-break（不是硬顺序）。
- 边放边走：站在一个站位时把够得着的都放完 → 沿路线走到下一个站位。
- 每次 `setGoalAndPath(Goal)` 的目标 = 选好了的站立格（不是方块本身）；`BlockPlaceAction` 到达后再验证
  LOS / 支撑 / 位移（现有安全判定全部保留）。

### 2.4 依赖 / 支撑波
- 只让「可安装」的参选：`hasSupport` 或 有相邻待放投影。
- 典型波（验证过的排式流程）：圆石脚手架 → 供能设备 → 线缆（相邻长链）→ 机器（背面靠线）。
  这些依赖不是靠顺序，是 `hasAdjacentPendingProjection` 的等待规则自然形成的。

### 2.5 失败 / 回退
- 每个 target 记 `blockedReason`（不可达 / 无站位 / 无视线 / 无支撑），`triedVantages` 已有要保留，
  同一站位/同一 target 不重复试。
- 换站位再试 → 全部不行就按原规则 recordFailure / failOrder（上限不变）。
- 计划（row_plan / 预览）可以顺带报「可达性 / 预计步行距离」，不可达的规划直接给警告。

## 3. 接哪里（改动点）

| 位置 | 现在 | 改成 |
|---|---|---|
| `BuildOrderManager` 单方块选址 | `pendingSites.get(0)` | 调 `ReachablePlacementPlanner.next(...)` 选「可达最近」的 pendingSite（顺序不再是硬规则；hint 仅 tie-break） |
| `TaskManager.tryDispatchNextProjection` | `pickNextReadyProjection`（欧氏） | 候选 = 投影集合；用同一个 planner 的可达性打分选下一个（供能/线/脚手架/机器统一） |
| `BlockPlaceAction.findBestUnobstructedPlaceVantage` | 静态启发（distSq）选站位 | 站位候选由 `BuildNavPort` 给出（真实步行代价最优），再跑现有 LOS/支撑验证 |
| 新文件 | — | `com.gtnhrts.building.placement`: `PlacementTarget`, `StandChoice`, `BuildNavPort`, `ReachablePlacementPlanner`, `RtsBuildNavAdapter`, `StubBuildNavAdapter` |

- 保持现状不动的：`hasAdjacentPendingProjection` 等待规则、`interiorPriority`/安全验证（LOS/不压玩家/EnclosureSafety）、
  支撑块/脚手架重建、退避与失败上限。

## 4. 分步实施

1. **P1**：端口 + `ReachablePlacementPlanner`（纯 Java）+ `StubBuildNavAdapter` + 单测。
   测试：隔墙的"A 近但不可达" vs "B 远但可达" → 选 B；打平用 hintOrder；全部不可达 → null+原因。
2. **P2**：`RtsBuildNavAdapter` 接 `AStarPathFinder`/`MobilityMath`，候选站位复用 BlockPlaceAction 的 vantage 规则；
   接 `TaskManager` 的投影选择（先只读对比日志：旧选择 vs 新选择，不马上切）。
3. **P3**：切 `BlockPlaceAction` 的站位 → 用适配器给的站位（真实 path 代价）作 Goal。
4. **P4**：批量/路线（同站位连放、最近邻+2-opt、蛇形 hint）、可达性预算与缓存。

## 5. 验收
- 换「可达最近」后，建设不再在不可达的近目标上卡住；选中的下一个方块 = 从当前站位真实走得到的最省步数的那个（打平按规划顺序）。
- 同一站位能放的多个方块一次放完（不折返）。
- 原有安全不变量（不会压玩家、不会穿墙放、支撑链/等待规则）不回归。
- 全量 `test` 通过（新增适配器/规划器单测）。

## 6. 实施结果（2026-12-23 18:30–20:20 落地，补记）

> 上面是设计稿；下面补记最终代码和命名，和设计不完全同名。相关提交：
> `ee3bd66`（适配器 P1）、`399c998`（修 markSiteBuilt 按 equals 移除）、`b49bd65`（接 TaskManager + BlockPlaceAction）、
> `b7cb27f`（开关 + 持久化）、`b151e12`（页面下拉）、`90d11e6`（usableCellPending）、`e1b4e64`（route）。

- 实际类在 `com.gtnhrts.building.placement`：`BuildNavPort`（接口）、`PlacementTarget`、`StandChoice`、
  `ReachablePlacementPlanner`（`next` / `orderAll` / `route`）、`LocalWalkNavAdapter`（本地步行 BFS 代价，替代设计里的
  `RtsBuildNavAdapter` 名字；无单独 `StubBuildNavAdapter` 文件，测试用假端口内联）、`PlacementNavConfig`（开关）。
- `ReachablePlacementPlanner.next(port, from, candidates)` 选 `walkCost` 最小的可达候选（打平按 hintOrder / reachCost）；
  `orderAll` 排可达顺序；`route` 按「最近邻逐次 next」给出路线（不是 2-opt）。`ReachablePlacementPlannerTest`
  6 个用例（隔墙不可达 vs 可达、打平、全不可达返回 null+原因、orderAll、默认 port 循环）。
- **建设选址**：`BuildOrderManager`（约 L1920+）在 `placement.reach=true` 时把 pendingSites 用 `route` 重排
  （可达的按 walkCost 往前，其余保持原序；下一台仍取 get(0) 的逻辑不变）；`markSiteBuilt` 按 equals 移除修复了
  选中的站点不是 index 0 时漏删 pending 的问题。
- **投影调度**：`TaskManager` 选下一个待放投影时（约 L2532+）用 `ReachablePlacementPlanner.next` 选真实步行可达的格；
  仍保留按阶段 / 有支撑优先等现有门控。
- **放置站位**：`BlockPlaceAction` 的 vantage 评分（约 L848）用 `LocalWalkNavAdapter.shared(world).walkCost(feet,candPos)`
  把欧氏距离换成真实步行步数（走不到则保留原评分，不因此排除候选）。原有 LOS / 支撑 / 不压玩家 / enclosure 安全判定不变。
- **开关**：`PlacementNavConfig` 内存缓存默认 true；真值落 `StorageAccessConfig`（properties `placement.reach` +
  storage_kv），`autobuild_placement_settings {reachPlacement:true|false}` 读写并立即持久化。
  自动建造页的「放置路径规划」下拉读这个工具，切换即保存。`false` 完全回到旧欧氏 / 规划顺序。
- 尚未做（设计里的后续）：同站位连放批量、2-opt、可达性预算/大规模缓存、规划时可达性预告。当前靠
  `route` 的最近邻顺序 + 原有站位评分达到可用。
