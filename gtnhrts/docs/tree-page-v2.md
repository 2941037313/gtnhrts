# 合成树页改版（2026-12-24）：左树 + 右物品搜索、无队列 UI、两个自动规划按钮

## 用户要求

1. 页面不要合成队列（原来的队列条目下拉 / 新建队列条目 / 改数量 / 删除 / 清空都去掉）。
2. 左侧 = 配方树主体，要是**多叉节点树**（截图那种节点 + 连线），而不是只有缩进列表树；两种视图都要有（可切换）。
3. 右侧 = 物品搜索区；点一个物品，左边的树就换成它。
4. 顶部保留「生产」按钮，并新增两个自动规划按钮：**自动规划**（既有主规划器）和 **仿真求解**（之前实现的
   `FeasibilitySimulator` / `SimulationUiApi` 主动按钮）。

## 实现

### 前端（`autobuild-web`）

- `src/views/TreeView.vue` 重写为两栏布局：
  - 左栏：`配方树` 卡片，顶部 `自动规划` / `仿真求解` / `生产`；`树形｜列表` 视图切换；`收起次级` / `只看缺料` / `生成样板`；
    容器 `#treeView`（多叉节点图）与 `#treeListView`（缩进列表，切换时显隐），`#treeSimInfo` 显示仿真状态。
  - 右栏：`物品搜索` 卡片，`#neiQuery` 搜索框 + 搜索/清空 + 翻页 + `#treePickCount` 目标数量 + `#neiGrid` 物品格子。
  - 恢复 `#treeModal` / `#patternModal` 两个弹窗（Vue 重写时被删掉，但 `tree.js` 还在用）。
  - 整个视图 `id="tabTree"`：`tree.js` 的 tick 从 `.classList.contains('active')` 改成 `offsetParent === null` 判断
    （Vue 路由下没有老 tab 的 `.active` 类）。
- `tree.js`：
  - 新增 `renderTreeGraph()`：把 `S.flat`（flattenTree 结果，path 如 `0/2/1`）按 path 前缀还原成树；每个节点绝对定位
    （`.tg-node`，含 名称×需求、chip、机器/状态文字），父→子用 SVG `<path>` 贝塞尔连线（`.tg-edge`）；子节点展开/折叠（`▸/▾`）；
    容器宽高按布局计算（可滚动）。列表渲染 `renderTreeList()` 用原来的缩进行（图标/箭头/状态）。`renderTree()` 同时画两份，
    `applyViewMode()` 控制显隐。
  - 新增 `pickItem(item)` → `window.GtnhTree.onItemPicked`：右栏点物品后，若队列中有同 itemKey 同 count 的 entry 就
    `autobuild_tree_select` 复用，否则 `autobuild_tree_queue_add { itemKey, count, manual:false }` 新建（**隐藏 entry**，页面不显示队列）。
  - 新增 `simulateCurrent()` / `pollSim()`：`autobuild_tree_simulate { entryId }` → 每 600ms 轮询 `autobuild_tree_sim_status`，
    结果写 `#treeSimInfo`，READY 后 `refreshTree(true)`（仿真成功会把树回填到该 entry）。
  - `renderEntrySelect()`：不再需要 `#treeEntrySelect`（模板已无此元素）；改成 `if (sel)` 包裹，其余头部标签/按钮状态照旧更新；
    去掉了写老 `#treeCountInput` 的那行。
  - `btnTreeManual` 等被删元素的 `on()` 调用本身有空值判断，安全。
  - 新绑定：`btnTreeSimulate` → simulateCurrent；`btnTreeViewGraph` / `btnTreeViewList` → 切 `S.viewMode`。
  - 导出 `window.GtnhTree = { onShow, onShowPatterns, tick, onItemPicked: pickItem }`。
- `nei.js`：`selectItem(it)` 点物品后不再写 `#treeAddQuery`（已删），改为调用 `window.GtnhTree.onItemPicked(it)`；
  提示文字改成「左侧树已换成它」。
- `style.css` 追加：`.tree-layout`（grid 左右两栏，`<1180px` 单栏）、`.tree-canvas`、`.tree-graph`、`.tg-node`、`.tg-name`、
  `.tg-sub`、`.tg-toggle`、`.tg-edges`、`.tg-edge`、`.tree-search-row`、`.tree-count-row`、`.tree-sim-info` 等。
- `npm run build` 已重建 `dist`（`tree-*.js` 等 hash 文件更新）。

### Java（`src/main/java/com/gtnhrts/ai`）

- `AutoBuildTools`：
  - `TOOL_NAMES` 增加 `autobuild_tree_simulate`、`autobuild_tree_sim_status`，`execute` switch 增加两个 case。
  - `treeSimulate(a)`：取 `ProductionQueue` 当前选中条目（或 `entryId`），用条目的 `target` + `count` 调
    `SimulationUiApi.get().request(target, count)`（之前实现的仿真按钮路径），返回 `{started, entryId, targetName, count, state}`。
  - `treeSimStatus(a)`：读 `SimulationUiApi.getSnapshot()`：`state(serial,targetName,count,startedAtMs,finishedAtMs,elapsedMs,
    error,replayFailure,adoption,adoptionNotice,status,summary,feasible,gaps,nodes,hasPlan)`。
- `AiToolSchema`：新增两个工具声明（`autobuild_tree_simulate {entryId?}`、`autobuild_tree_sim_status`）。
- 注：`SimulationUiApi` 的仿真成功后仍走既有 `scheduleAdoptIntoRecipeTree` 回填（原逻辑），页面 READY 时会自动刷新树。

### 验证（未跑自动测试）

- `npm run build` 成功；用浏览器开了 `http://127.0.0.1:8787/#/tree`：新两栏布局可见；点右栏「木棍」→ `autobuild_tree_queue_add` 成功、
  左树出现多叉节点图（木棍→橡木木板→橡木原木，SVG 连线）；切「列表」正常；点「自动规划」→ `autobuild_tree_replan` 后树重新出现。
  测试时加的 2 个 queue entry 已用 `autobuild_tree_queue_remove` 删除（队列恢复为空）。
- `gradlew compileJava --offline` 通过（用游戏 Java 25 运行时做 JAVA_HOME）。
- **未做**：用新 Java 的 `autobuild_tree_simulate` 实机点击（当前运行中的游戏是旧 jar，没有这两个工具）；未打包未装 jar 未重启。

## 注意 / 后续

- 「仿真求解」按钮要生效需要重新 `reobfJar` 装 jar 并重启游戏（运行中的进程还是旧 jar）。
- 「自动规划」用现有 `autobuild_tree_replan`（重扫站点并重算）——就是原「重扫并规划」改名，不带新规划器。
- 页面没有队列 UI，但底层仍用 `ProductionQueue` 的隐藏 entry（用户点物品时自动建/复用）来挂树和「生产」。
- 页面里的「手动树」按钮已去掉（不在用户要求的新按钮里）；`autobuild_tree_manual` 工具仍保留未删。

## v2.1 界面美化（2026-12-24，用户：「好丑，跟游戏内页面没法比」）

设计先行（用户要求）：原则 = 任务第一 / 游戏内视觉语言 / 少即是多 / 层级清晰 / 状态可读 / 一致 / 可用性。
落到的样式：

- 顶栏：`合成树` + 一行说明；右侧 `#treeTargetChips` 显示 目标图标 + 名称 ×数量 + 状态 chip（可制作/不可制作/待规划/执行中/手选）。
- 工具条：自动规划 / 仿真求解 / ▶ 生产 统一 `tree-action-btn`；右端 `树形|列表` segmented；下一行 ghost 小按钮
  （收起次级 / 只看缺料 / 生成样板）+ 缩放 `− 100% + 适应`（`#treeZoom`，列表视图隐藏）。缩放用 `S.zoom` 对
  `.tg-stage` 做 `transform:scale()`（节点+连线同比例），`setZoom` / `zoomFit`。
- 画布：`.tree-canvas` 浅点阵底纹（radial-gradient，18px）；图例（缺料红 / 缺前置橙 / 库存绿 / 可合成青 / 其它灰）；
  空状态居中图标（❖）+ 标题 + 一行提示（`.tree-empty`）。
- 节点卡 `.tg-node`：190×58，左 3px 类别色条（按 `chipInfo` 的 tone）、物品图标（GtnhIcons, `.tg-ico`）、
  第一行 名称 + ×需求，第二行 彩色 `tg-chip`（缺原料/缺前置/合成/库存…）+ 状态文字（statusLine）；
  缺料红边浅红底，hover 描边+阴影+上移 1px，折叠按钮右侧，标题 tooltip 仍可点击 → 原配方面板。
- 连线：父底→子顶三次贝塞尔 `.tg-edge`（1.8px `#a9b4c4`，缺料 `#e0796f`）+ 子端点圆点 `.tg-edge-dot`。
- 状态条在画布下方：`#treeStatus`（预览快照 / 上次计划 / 规划中… 带 spinner / 索引准备）→ `#treePlanInfo`
  （一行 summary + 缺口 chip + route 提示 chip + 截断 chip）→ `#treeSimInfo`。
- 右栏 dock（380px）：搜索框带 `⌕` 与清除按钮；数量 input + 匹配计数同排；`nei-grid` 2 列紧凑格（42px 高，
  图标 24px + 名称，`nei-key` 隐藏）；选中蓝描边；翻页 `‹ n / N ›` 紧凑；`neiStatus`/分页文案缩短（nei.js）。
- CSS：`style.css` 原「合成树页」块整段替换为 v2 样式（`.tree-*` / `.tg-*` / `.nei-*` 新样式）。
- 文件：`TreeView.vue`（重排模板）、`tree.js`（render 块重写 + zoom + 状态 chips + target chips）、`style.css`、`nei.js`。
- 实测（浏览器 1440×1000）：空状态截图、点「木棍」后多叉图（图标/色条/chip/连线/状态条）截图；缩放 100→110%、
  适应回 100%；列表视图切换（缩放控件隐藏）。测试用 queue entry 已删（队列恢复为空）。
- 没动 Java、没热部署。
## v2.2 两个问题修复（2026-12-24）

用户截图反馈：①「怎么求解不了」②「为什么显示的是矿辞不是名字+id」。

### ① 仿真求解「求解不了」：FEASIBLE 但 hasPlan=false → 没有回填，页面只剩旧树

- 原因：`SimulationUiApi` 只在 `result.replayable()`（FEASIBLE 且**无缺口**）时 replay 成 `ProductionPlan`，
  成功才 `scheduleAdoptIntoRecipeTree`。像 `minecraft:stone` 这种「可采集」的物品，结果是 FEASIBLE 但带 GATHER 缺口
  （`gaps=1`）→ `hasPlan=false`、`adoption=NONE`，配方树不更新，页面只多了一行 summary，看起来像没解出来。
- 修复：**把仿真见证树 / 残缺树也发给页面**。
  - `AutoBuildTools.treeSimStatus`：`result.witness` → `witness` JSON、`result.partialTree` → `partialTree`
    （`RtsCraftTreeAdapter.treeNodeJson` 提为 public）；`gapList[{itemKey,itemName,missingCount,detail,kind,tier}]`。
  - `tree.js`：新增 `S.simResult / S.simTree`；`pollSim` 在 READY 且 `hasPlan=false` 时取 `witness || partialTree` 作为
    `S.simTree` 直接当画布根渲染（`renderTree` 的 root = `S.simTree || S.plan.root`）。
  - 顶栏 chip：仿真可行 → `仿真可行 · 需采集`（gaps>0）；非可行 → `仿真 INFEASIBLE`。状态条 chip 显示「仿真见证树」，
    `renderPlanInfo` 改显示仿真 summary + gapList chips。
  - `chipInfo` 顺序修正：`shortage==='gather'` 先判 → `待采集 N`（以前被 leaf 抢先判成 `缺原料`）；`statusLine` 的 gather 不再前缀「缺料」。
  - `simulateCurrent` 开始 / `btnTreeReplan` 会清 `simResult/simTree`；换条目（entryId 变化）也清。
- 实测（stone ×1）：`tree_sim_status` 返回 `status=FEASIBLE, hasPlan=false, witness=true, gaps=1`；页面顶栏「石头 ×1 · minecraft:stone@0 · 仿真可行 · 需采集」，
  画布节点 `石头 ×1 / 待采集 1 / 需采集 石头 ×1（不限维度，T0）`，状态条「仿真见证树 / 缺口 石头 ×1 …」。
  测试用 entry 已删。

### ② 名字显示成注册名（minecraft:stone）而不是「名字 + id」

- 原因：页面点物品传的是 NEI 的 `itemKey` 字符串 → `RtsCraftTreeAdapter.resolveItemArg` 走 `ItemKey.fromCanonicalKey`，
  该函数只带回 registryId 当 `displayName`（没有本地化名字）。NEI 列表的 `name` 则来自游戏内 ItemKey 的本地化名。
- 修复：
  - `RtsCraftTreeAdapter.localizeItem(ItemKey)`：`displayName==registryId` 时用 `CraftingUiApi.resolveExactItem(registryId, meta)`
    补回本地化名（失败原样）；`resolveItemArg` 的 itemKey 分支、`entryJson` 的 displayName / item、`AutoBuildTools.treeSimulate`
    的 request target 都用它。
  - 页面目标栏：`tree-target-name` 后面加 `#tree-target-id`（`minecraft:stone@0`，等宽小字）→ 名字 + id 都有。
- 实测：`autobuild_tree_queue_add {itemKey:'minecraft:stone@0'}` 后 `entry.displayName=石头`，仿真 `targetName=石头`，
  总结为「可生产 石头 ×1…」。

### 部署

- `reobfJar` 成功；把 `AutoBuildTools`、`RtsCraftTreeAdapter`（4 个 class）拷入 hot classes → HSA 09:44:36/37 RELOAD；
  浏览器确认页面生效并截图；测试 entry 已删（队列 0）。`npm run build` 重建 dist。
## v2.3 可采集物品也要继续看下一组配方（2026-12-24）

用户：「石头可采集但是 可以被另一个可采集的烧制 原石烧石头 所以你需要再仿真中自动的去看下一组求解 这不是我们之前的设定吗」。

- 原因：`FeasibilitySimulator.produceInner` 的候选循环里，`opt.gather` 且 accessible 时 **直接 `return gatherOutcome(...)`**。
  石头的 `est`（gather：steps=0）排在「圆石→(熔炉)→石头」前面，于是直接给出 FEASIBLE 的「需采集 石头 ×1」叶子，**根本不会去看后面的配方**（圆石）。
- 修复（`FeasibilitySimulator.java` produceInner）：
  - gather 选项命中的可采集结果先记到 `gatherSuccess`，**`continue` 继续试后面的配方候选**；
  - 任何 `attemptCandidate` success（配方路线）**优先返回**（没有配方成功时才在循环结束后返回 gatherSuccess）；
  - `usable.isEmpty()` 的旧分支（无可选用配方→gather）不变。
  - 这样石头会得到：根「石头 ×1 · 合成 ×1 · 蒸汽熔炉」→ 子「圆石 ×1 · 待采集 1 · 需采集 圆石 ×1（不限维度，T0）」的见证树
    （若圆石在库存里，则配方路线无缺口 → replayable → 回填成可执行 plan）。
- 实测：`stone ×1` 仿真 `summary=可生产 石头 ×1；需采集：需采集 圆石 ×1（不限维度，T0）`，witness root=石头 recipe=熔炉 children=1
  （圆石 gather leaf），页面显示「仿真可行 · 需采集」，节点「石头 合成 ×1 蒸汽熔炉」→「圆石 待采集 1」。
- 部署：`reobfJar` 成功；`FeasibilitySimulator*` 20 个 class 拷入 hot classes → HSA 09:49:51 RELOAD；测试用 entry 已删（队列 0）。
- 未跑单测（用户之前要求「不用测试」）；**现有 `FeasibilitySimulatorTest` 里基于「gather 第一就立刻返回」的断言可能受影响，如要回归需先确认测试授权**。
## v3 引入 Vue Flow 节点图（2026-12-24，用户选 B）

用户：「页面不能滚动 你看看是不是要引入一些工作流的组件」→ 选 B「引入工作流/节点图组件（Vue Flow 之类）」。

- 依赖：`@vue-flow/core@1.48.2`、`@vue-flow/background@1.3.2`、`@vue-flow/controls@1.1.3`（`npm install --ignore-scripts`，因为沙箱下 npm 跑 postinstall spawn 报 EPERM；
  安装后手动 `node node_modules/@vueuse/{core,shared}/node_modules/vue-demi/scripts/postinstall.js` 把 vue-demi 切到 Vue3）。注意 core 1.48.2 的 deprecation 提示说已迁到 `@xyflow/vue`（v2）——本轮仍用 @vue-flow。
- 新增 `autobuild-web/src/components/TreeFlowChart.vue`：
  - `<VueFlow :nodes :edges …>` + `<Background pattern-color="#dbe3ee" :gap="18">` + `<Controls :show-interactive="false">`；
  - 自定义节点 `#node-tree` slot：`.vf-node`（色条/图标/名称 ×数量/chip/状态；Handle target top / source bottom；折叠按钮）；
    click → `GtnhTree.openPath(id)`；折叠 → `GtnhTree.toggleCollapse(id)`；
  - `setGraph(nodes, edges, {fit})` / `zoomIn` / `zoomOut` / `fitView`；`@viewport-change` 写 `#treeZoomLabel`；
  - `defineExpose(...)`；`TreeView.vue` 里 `ref="treeFlow"`，mounted `window.__treeFlow = this.$refs.treeFlow`。
- `TreeView.vue`：`#treeView` 里放 `<TreeFlowChart>`；新增 `#treeEmpty` overlay（`hidden` 由 tree.js 控制）代替直接清空 #treeView。
- `tree.js`：`renderTreeGraph()` 现在只做 **布局 → nodes/edges**（沿用原 walk 算法），然后 `window.__treeFlow.setGraph(nodes, edges, {fit})`；
  不再手写绝对定位 DOM/svg/scale。`S.flowToken = entryId|sim|plan` 变化时 fit（折叠展开不重置视角）。
  `toggleCollapse(path)` / `openPath(path)` 导出进 `window.GtnhTree`。zoom 按钮 → 调 flow 的 zoomIn/zoomOut/fitView。
  空状态走 `#treeEmptyTitle/#treeEmptySub`。`S.simTree` 等上一版逻辑保留。
- `style.css`：`.tree-canvas` 改为固定高度 `min(70vh, 680px)`（Vue Flow 需要确定高度）；`.tree-graph`/`.tree-flow` height 100%；
  新增 `.vf-node/.vf-strip/.vf-chip/.vf-toggle/.vf-ico` 等样式；Vue Flow controls/handle 覆盖；全局 `[hidden]{display:none!important}`（`.tree-empty`/`.nei-selected` 的 display 类会盖掉 UA hidden）。
- 实测（1440×1000，stone 仿真树 石头→圆石）：Vue Flow 渲染 2 nodes / 1 edge，节点居中 fit；点节点 → 打开配方面板（标题「配方 · 圆石」）；
  `#btnTreeZoomIn` 100%→120%，`fit` 回 100%；切「列表」再回「树形」后 2 nodes 仍在；鼠标在画布上滚轮 = Vue Flow 缩放（100%→54%，页面 scrollY 不变）；
  页面 `document.scrollHeight=1101>1000`，`window.scrollTo(0,300)` 后 scrollY=100.7 → 整页可滚（滚轮在画布外）。
  console 无 warning/error。测试用 queue entry 已删。
- 注意：Vue Flow 默认 `preventScrolling=true`、滚轮在画布上=缩放（这是 B 的预期）；要「滚轮=页面滚动」可设 `:zoom-on-scroll="false"` + `:prevent-scrolling="false"`，用 Controls / 双击缩放。