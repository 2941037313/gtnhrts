# GTNH-RTS 自动建造 · 外部控制台

用户决定（2026-12-23）：**新功能不再塞进游戏内界面**（游戏内 UI 太难写），统一由外部页面操作，
游戏内只保留「操作桥 + 遥测」。这个目录就是外部服务 + 页面。

```
autobuild-web/
  server.py       外部服务：托管 dist/ + /api/* 反代游戏内 25575 + /rtsforeman/* 反代 25576
  src/            Vite SPA 源码（main.js / App.vue / router / views 五个路由页）
  package.json    Vue 3 + vue-router + Ant Design Vue + Vite 依赖与构建脚本
  app.js / tree.js / map.js / jobs.js / icons.js / nei.js / hot.js / style.css   旧页面脚本，由 main.js 在 SPA 挂载后 import
  dist/           `npm run build` 产物（gitignore；server.py 实际托管这里）
  详细改造记录：../docs/web-console-v1.md
```

## 启动

1. 游戏里开启「AI 本地服务」（默认端口 `25575`；`aiLocalServerPort`）。若设了 token，`server.py` 也要带 `--token`。
2. 运行（需要 Python 3，无第三方依赖）：

   ```powershell
   python autobuild-web\server.py
   # 或： python autobuild-web\server.py --port 8787 --api http://127.0.0.1:25575/api/v1
   ```

3. 浏览器打开 <http://127.0.0.1:8787/>。

前端是 **Vite + Vue 3 + Vue Router + Ant Design Vue 的 SPA**：第一次和改过 `src/` / `*.js` / `style.css` 后要构建：

```powershell
cd autobuild-web
npm install        # 已有 node_modules 可跳过
npm run build      # → dist/
python server.py --port 8787
```

开发时也可以 `npm run dev`（Vite，端口 5173，`/api` 代理到 25575）；要在 8787 上生效必须 `npm run build`。
路由是 hash 模式：`#/build`、`#/tree`、`#/patterns`、`#/jobs`、`#/map`（默认 `#/build`）。

页面通过 `POST /api/tools/call`（body `{"name": "autobuild_*", "arguments": {…}}`）调用游戏内操作桥；
数据全部来自游戏实时状态。页面每 2 秒刷新遥测/订单。

## 页面能做什么

- **遥测**：玩家/维度/世界键、自动建造开关、执行器是否忙、订单数、动态设备数、工作区列表。
- **工单执行开关（全部工单）**：运行概览卡里的「自动 / 开 / 关」三段开关 → `autobuild_workflow_settings {mode}`。
  作用于所有工单（建设 / 供电 / 维护 / 生产队列 / 工作流补水…）：关=所有工单暂停；开=不等用户空闲、按既有调度执行；
  自动（默认）=用户连续 5 秒无操作才执行，执行中 WASD/空格 打断后退避到 15 秒 → 1 分钟（转动视角不算操作）。
  状态来自 `autobuild_status.workflowGate`。
- **工作区**：下拉选工作区（`areas[].index`），显示范围与是否可建设。
- **场地整平**：y0（留空=自动）、填材（自动/圆石/泥土/石头）→ 预览（挖/填/跳过/有效列/填材够不够/警告）→ 提交整平订单。
- **顶棚**：roofY + 材料 → 预览（需铺/可用/跳过/受阻/警告）→ 提交顶棚订单。
- **设备**：搜索设备（名称 / id / machineId / 物品注册名）、数量 1..64、排列 自动/一行/方阵、朝向（多方块控制器正面：不指定=朝玩家 / 北 / 东 / 南 / 西）→ 点某台设备的按钮下建设订单。有排式策略的设备（`rowPolicyId`，GT 单方块 / 蒸汽机）按钮是「按排建设」，走 `autobuild_row_build`（工作排 / 槽位复用 / 供能设备 / 管线）；其它设备按钮「建设」仍走 `autobuild_submit`。
- **建设订单**：状态、详情/失败原因、已建 n/N、进度条、站点、重试次数 → 取消 / 重试。

## 游戏内操作桥（`com.gtnhrts.ai.AutoBuildTools`，也在 `/api/v1/tools` 列表里）

| 工具 | 作用 |
|---|---|
| `autobuild_status` | 遥测：世界/玩家/开关/工作区(含 index)/订单/设备数 |
| `autobuild_workflow_settings` | 全局工单执行开关（所有工单）：`{mode}` = `auto` / `on` / `off`（读/改，立即持久化）；返回 `workflowGate`（含空闲门槛、退避、能否执行、在途数） |
| `autobuild_devices` | 设备目录（动态读 GT 元机器注册表）；`query` / `limit` / `offset` |
| `autobuild_preview_flatten` | 整平预览（`areaIndex` 或 `area`、`targetY`、`fillItem`） |
| `autobuild_preview_roof` | 顶棚预览（`roofY`、`roofItem`） |
| `autobuild_submit` | 建设订单：`areaIndex` + `deviceId` + `count` + `layout`(AUTO/ROW/GRID) + 可选 `targetY` / `fillItem` / `facing`(NORTH/EAST/SOUTH/WEST；不传=控制器正面朝玩家；指定了就不会偷偷换朝向) |
| `autobuild_submit_flatten` | 只整平 |
| `autobuild_submit_roof` | 顶棚订单：`roofY` + 可选 `roofItem` |
| `autobuild_cancel` | 取消订单（`orderId`） |
| `autobuild_retry` | 重试订单（`orderId`） |

直接调（不经过本服务）的例子：

```powershell
curl -s -X POST http://127.0.0.1:25575/api/v1/tools/call -H "Content-Type: application/json" -d '{"name":"autobuild_status","arguments":{}}'
```

## 安全

- 游戏内 HTTP API 只监听 `127.0.0.1`；本服务也只监听 `127.0.0.1`。
- 若游戏里设了 token：`python server.py --token <token>`（或环境变量 `GTNHRTS_API_TOKEN`）。

## 备注

- 设备目录是在游戏运行期从 `GregTechAPI.METATILEENTITIES` 动态读的（见 `GtDeviceDiscovery`）；不在游戏里时列表为空（页面会显示共 0 台）。
- 顶棚/批量/动态设备之前的旧游戏内「建设」页仍在（S0/S1 留存），但**新功能只走本页面**；
  以后不再往 ConstructionPage 里加东西。

## S7：创造开关 + 外部合成树

- **顶部 tabs**：`自动建造`｜`合成树`｜`样板 · 收藏`（`index.html` / `style.css` / `app.js` / `tree.js`）。
- **创造免材料建造开关**：遥测卡里的「创造免材料建造（建造不消耗材料）」开关，读 `autobuild_status.creativeFreeBuild / creativeBuildActive / playerCreative`，
  写 `autobuild_creative_set {enabled}`。**只在创造模式生效**：非创造模式时开关禁用并显示提示；已配置开启但当前非创造也会显示「不生效」。
- **合成树 tab（2026-12-24 改版：左侧树 + 右侧物品搜索，不再有队列 UI）**：
  - 布局：左侧配方树（默认「多叉节点图」：节点方块 + 父→子连线；可切「列表」缩进视图）；右侧「物品搜索」（NEI 搜索框/翻页 + 目标数量）。
    **点右侧物品 → 左侧树换成它**（后台用隐藏 entry：已有同物品同数量的条目就复用，否则 `autobuild_tree_queue_add`），页面不再显示生产队列。
  - 顶部按钮：`自动规划`（`autobuild_tree_replan {rescan:true}`）、`仿真求解`（新增 `autobuild_tree_simulate` → 之前实现的
    `FeasibilitySimulator` / `SimulationUiApi`，轮询 `autobuild_tree_sim_status`）、`生产`（`autobuild_tree_start`）。
    另：树形/列表切换、收起次级、只看缺料、生成样板。
  - 树：节点含物品图标、名称 ×需求、chip（合成×N/库存×N/缺料/缺机器/缺前置/已折叠/待核实/待采集/缺中间件/余料/复用）、机器或状态文字；
    点击节点 → 配方面板（`autobuild_tree_recipe_choices` / `autobuild_tree_pick_recipe`）。
  - 配方面板：`可制作`（`autobuild_tree_recipe_choices {mode:"feasible"}`，异步轮询 `finished`）／`全部配方`（`mode:"all"`，含工序分组与筛选）；
    保存模式 `收藏 | 样板 | 仅本单`（`autobuild_tree_pick_recipe {item,pin,save}`）；`撤销本单选择`、`禁用当前配方`（`autobuild_tree_recipe_disable`）。
  - `样板 · 收藏` tab：`autobuild_patterns_list` 列出样板/收藏/已禁用配方，`autobuild_pattern_delete` 删除/取消收藏，`autobuild_tree_recipe_restore` 恢复配方。
- 工具清单见 `AutoBuildTools.TOOL_NAMES`；JSON 工具层只依赖 `com.gtnhrts.external.CraftTreePort` / `CreativeModePort`，RTS 适配器是
  `com.gtnhrts.external.RtsCraftTreeAdapter` / `RtsCreativeModeAdapter`（显式绑定，无反射）。

## v1 第一阶段：工单 / 任务中心（只读聚合）

- 顶部新增 `工单` tab（`jobs.js`）→ `autobuild_jobs_status {}`，2.5 秒刷新（只在 tab 激活时拉取）。
- 把 RTS 现有域只读快照成我们的 WorkOrder / Task 视图（`com.gtnhrts.task`）：
  - `BuildOrder` → `build` / `flatten` / `roof` WorkOrder（kind：BUILD / FLATTEN / ROOF）；进入供电阶段（Stage.POWER / POWER_*）时主任务记 DONE 并追加一条 `POWER` 任务；
  - 独立 `PowerTicket`（不属于现有建设订单）→ `power` WorkOrder + POWER 任务；
  - `StationWatch`（维护监视）→ `maintain` WorkOrder + MAINTAIN 任务（无 goal，工作流型）；
  - `ProductionQueue` 条目 → `produce` WorkOrder + CRAFT 任务（正在执行的条目 RUNNING，其余 QUEUED）。
- 模型：`WorkOrder{id,title,template,source,state,goal,createdAt,updatedAt,tasks[]}`、
  `Task{id,kind,state,phase,progressDone/Total,blockedReason,attempts,refId,detail}`；全部 `readOnly=true`。
- **当前 RTS 任务遥测**（`autobuild_jobs_status.runtime`，页面工单 tab 顶部「当前 RTS 任务」卡）：
  `taskReport{state,task,step,reason,advice,detail}`、`activeJob{state,target,targetCount,step,stageIndex,stageCount,completedStages,runningMachines,failureReason,paused,...}`、
  `activeProjection` / `activeDemolition` / `activeMaintenance`（当前动作）、`queueRunning` / `hasPausedOrSuspendedJob` / `hasRecoverableJob`。
  正在执行的 CRAFT 任务另外带 step 文案与阶段进度（`progressUnit=stage`）。
- **只是看**：还没有我们自己的工单存储 / 提交 / 取消 / 调度，那些是后续阶段。
- 代码边界：`com.gtnhrts.task` 核心（不 import RTS / Minecraft）+ `com.gtnhrts.task.adapters.rts.*` 四个快照适配器；
  显式装配在 `RtsSources.hub()`（无反射）。

## 页面框架（2026-12-23 晚更新）

- 已迁到 **Vite + Vue Router + Ant Design Vue**（`src/main.js` `createApp(App)` + `createRouter(createWebHashHistory)`；
  `src/views/` 五个路由页：Build / Tree / Patterns / Jobs / Map）。历史 UMD vendor（vue.global、Element Plus）与
  `sidebar.js` 已删除；`package.json` 管依赖。
- 旧的原生 JS 页面脚本（`app.js`/`tree.js`/`map.js`/`jobs.js`/`icons.js`/`nei.js`/`hot.js`）仍保留，由 `main.js` 等 SPA
  挂载后 import；`window.Vue = Vue`、`window.Antd = Antd` 仍挂回全局供它们使用。五个视图用 `v-show` 常驻，
  `document.getElementById` 仍能找到旧 DOM。
- `jobs.js` 的模板现在在 `src/views/jobsInner.html`（由旧 `index.html` 的 `#jobsApp` 模板迁入）；工单卡新增
  `o.workflow` 一行（节点 / 状态 / 数量 / 缺口 / lastError），见 `docs/workflow-refuel-v1.md`。`autobuild_jobs_status`
  顶层还返回 `workflowConfig{definitions,rules}`。
- 公共约定：`window.__rts.tool(name, args)` 走 `POST /api/tools/call`；`server.py` 的 `/api/*` 反代到 25575 的 `/api/v1/*`，
  `/rtsforeman/*` 反代到 25576（JourneyMap tile 用）。

## 本地启动 + 开发

- 前端改动 → `npm run build`（或开发用 `npm run dev` :5173）；`server.py` 服务的是 `dist/`，不是源文件。
- `hot.js` 仍会轮询 `/__hot` 的 mtime 摘要并自动 reload（`--no-hot` 关闭），但**只 reload 不编译**。
- 仍需要游戏里开启 AI 本地服务（默认 25575）才有数据；游戏没开时页面能打开，只是显示连接失败（502 / 连接失败）。
- Java 模组不在前端热部署范围：重新 `reobfJar` 并重启游戏。**热部署只准从 reobf JAR 取 class，严禁把
  `build/classes/java/main` 的 dev class 拷进 HSA 目录**（2026-12-23 21:52 `Minecraft.getMinecraft()` NoSuchMethodError
  刷屏/崩溃事故，详见 `docs/web-console-v1.md` §9）。

## 2026-12-23 晚的界面/地图改造（详见 docs/web-console-v1.md）

- 五页 Ant Design Vue 重绘、Vue Router 侧栏（`#/build` `#/tree` `#/patterns` `#/jobs` `#/map`）、toast/轮询可见性修复。
- 地图：站点/仓储/供能机位/路点画成方块，圆点只留给玩家；槽位方块 = 外框状态 + 内部真实设备图标（槽位以外设备也画）；
  去掉图内文字（悬浮提示）；足迹默认不勾选；`autobuild_map_topdown` 每列最高方块的俯拍图（后作回退）；
  最终底图 = JourneyMap 俯拍图（rtsforeman `/rtsforeman/v1/map/tiles` + `/tile` 经 server.py 反代 25576，失败回退 topdown/slice）；
  图标 32→64px（`s64:` 缓存键）、地图 image 使用 `image-rendering: pixelated` 最近邻清晰度。
- 22:45 物品图标再清晰化（仅前端）：因 PNG 四周有透明留白，页面用 `transform: scale(1.6)` 裁剪后显示；
  NEI 30→48px、设备 22→30px、合成树 18→24px、队列条目 24→34px；仍保持 `pixelated`。Java 侧未改。
- 地图代码拆分：`map.js` 可读逻辑 + `src/views/mapInner.html` 模板；`jobs.js` + `src/views/jobsInner.html`。
- 迟到补记（22:21 `aefa1ea`）：这一组的完整记录已补进 `docs/web-console-v1.md`；本 README 开头的旧说明（无构建/Vue vendor）
  已按现状更正。相关提交见 web-console-v1 §10。

## 区域规划器：俯视地图（v1 第二阶段）

- 顶部新 tab「地图」（`map.js`，Vue 3 + SVG）→ `autobuild_map_data`（只读）：
  工作区矩形、站点 / 机器位置（`StationRegistry`）、仓储位置（STORAGE 站点 + 有库存缓存的容器）、
  建设订单矩形、当前放置投影、玩家位置。
- 操作：滚轮缩放 / 浏览模式拖动平移 / 适配全部 / 回到玩家；网格随缩放自适应；
  工作区按 scope 上色（机器蓝 / 仓储黄 / BOTH 绿，停用虚线），仓储点黄色，建设订单虚线框，玩家绿点。
- 划区：点「划区」→ 在图上按住拖动出 X/Z 矩形 → 在右侧填名称 / scope / Y 底 / Y 顶 → 保存
  → `autobuild_area_add { name, scope, x1,y1,z1, x2,y2,z2 }`（写 `StorageAccessConfig` 的工作区配置，
  和游戏内原来的区域配置是同一份数据）。
- 工作区列表：「定位」居中、「删除」→ `autobuild_area_remove { index }`。
- **基准面 Y**（地图右侧，`datumY`，默认 = 玩家 Y；可输入或 ±1 / ±16 / 「玩家 Y」）：
  俯视图是 X/Z，基准面决定三件事——① 哪些工作区「穿过这一层」（亮显；其余淡显，可勾「只显示穿过基准面的工作区」，
  列表里仍能看到全部）；② 新划区的 Y 起点（默认 基准面 .. 基准面+11，右侧「层高」可改，也可以直接改 Y 底 / Y 顶）；
  ③ 底图切片：`autobuild_map_slice {y,x0,z0,x1,z1}` → 每行一个字符串（`.` 空气、`#` 固体、`~` 液体、`?` 未加载），
  窗口最大 128×128；页面把它画成像素底图铺在基准面那一层。
