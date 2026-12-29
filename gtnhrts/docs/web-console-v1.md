# Web 控制台（autobuild-web）改造记录 — 2026-12-23 晚

外部页面 `autobuild-web/`：`server.py`（静态托管 + 游戏 API 反向代理）+ Vite 构建的 Vue 3 单页应用。
本次把原来的「单 index.html + 顶部 tab + 手写 CSS」改造成 Vue Router + Ant Design Vue 的 MES 风格页面，
并修了地图的一连串渲染问题。排/槽与蒸汽机的改动见 [workorder-core-v1.md](workorder-core-v1.md) §13–14。

## 1. 最终技术栈与目录

| 项 | 值 |
|---|---|
| 框架 | Vue 3.5.48 |
| 路由 | Vue Router 5.7.6（`createWebHashHistory`） |
| 组件库 | **Ant Design Vue 4.2.6**（曾短暂装过 Element Plus 2.14.10，已卸掉） |
| 构建 | Vite 8.4.5 + `@vitejs/plugin-vue` 6.1.2 |
| 入口 | `index.html` → `/src/main.js`（不再是那个 880 行的单文件） |

```
autobuild-web/
  index.html          新的 Vite 入口（<div id="app"></div> + <div id="toast"></div>）
  vite.config.js      vue 插件、vue→vue.esm-bundler.js 别名、outDir=dist、dev 代理 /api→25575
  package.json        scripts: dev / build / preview
  src/main.js         createApp(App).use(router).use(Antd).mount('#app') + legacy 脚本动态 import
  src/App.vue         a-layout / a-layout-sider(212) / a-menu(router) / a-layout-header / a-layout-content
  src/router/index.js #/build #/tree #/patterns #/jobs #/map
  src/views/BuildView.vue     自动建造（a-card/a-row/a-col/a-button/a-tag 重绘的静态模板）
  src/views/TreeView.vue      合成树（同上）
  src/views/PatternsView.vue  样板·收藏
  src/views/JobsView.vue      工单（v-html → src/views/jobsInner.html，旧 jobs.js 挂载 #jobsApp）
  src/views/MapView.vue       区域地图（v-html → src/views/mapInner.html，旧 map.js 挂载 #mapApp）
  src/views/jobsInner.html / mapInner.html   两个旧 Vue 应用的 in-DOM 模板（原样搬来）
  app.js / tree.js / nei.js / icons.js / jobs.js / map.js / hot.js   旧脚本，仍是 DOM/id 驱动
  server.py           托管 dist（/ 取 dist/index.html，未知路径回退 dist）+ /api/*→25575 + /rtsforeman/*→25576
  style.css           旧 CSS + 末尾追加的 MES/AntD 布局样式
  dist/               npm run build 的产物（.gitignore 忽略 node_modules/、dist/）
```

`vendor/` 里的 element-plus.css/js、`vue.global.prod.js`、`sidebar.js` 已删除（改用 npm 包）。

## 2. 为什么要绕过「旧 DOM 脚本」

`app.js`（自动建造）、`tree.js`/`nei.js`（合成树）是大量 `document.getElementById(...).value/.onclick/.innerHTML`
的命令式代码；`map.js` / `jobs.js` 是各自 `Vue.createApp(options).mount('#mapApp'/'#jobsApp')` 的旧 Vue 应用
（options 没写 template，靠 in-DOM 模板）。所以 SPA 化时做了：

- **五个视图始终都挂在 DOM 里**（`App.vue` 里 `v-show="page==='xxx'"`），不用 `<router-view>`。
  这样旧代码在 `DOMContentLoaded` 时所有 id 都存在。路由只负责让 `page` 改变 → 切 `v-show`、菜单高亮、调用
  `GtnhTree.onShow / GtnhTree.onShowPatterns / GtnhJobs.onShow / GtnhMap.onShow`。
- `main.js` 里 `window.Vue = Vue; window.Antd = Antd;`，并在 `app.mount('#app')` **之后** 才动态
  `import('../app.js') ... import('../map.js') ...`（顺序与旧 index.html 一致），
  然后按当前路由补一次对应 `onShow`。
- `vite.config.js` 的 `resolve.alias.vue = vue/dist/vue.esm-bundler.js`：旧 `map.js/jobs.js` 的
  `createApp(没有 template 的 options)` 会拿 `#mapApp` 的 innerHTML 当 in-DOM template，只有**带编译器的
  完整版 Vue** 能编译；默认 runtime-only 的 `vue` 会渲染成空注释（实测空白页 + console 报
  "Component is missing template"）。
- `JobsView.vue / MapView.vue` 不能用普通 SFC 模板（里面全是 legacy app 的 `v-if/v-for`，会被外层 Vue
  编译成 undefined）：用 `v-html="html"` 把 `jobsInner.html / mapInner.html`（`?raw` 导入）原样塞进去，
  再由 legacy app 自己 mount。**`v-pre` 不行**（Vue 3 的 v-pre 会把子内容整块丢掉，实测 innerHTML 变 `<!---->`）。
- `app.js` 原来在 `window.addEventListener('DOMContentLoaded', async () => {...})` 里 `bind(); refresh(); ...`：
  改成 `async function boot()`，`if (document.readyState === 'loading') addEventListener else boot()`，
  并挂 `window.__bootLegacy = boot`。`window.__setTab = setTab`，setTab 里额外 `dispatchEvent(new CustomEvent('gtnh-tab'))`
  （留给原来的侧栏菜单联动，现在路由主导，保留无害）。
- `jobs.js` / `map.js` 的定时刷新原来按 `document.getElementById('tabJobs'/'tabMap').classList.contains('active')` 判断；
  新 SPA 没有该 class → 改成 `tab.offsetParent !== null`（v-show 隐藏时 offsetParent 为 null）。
  并在 `app.mount` 前 `if (window.Antd) app.use(window.Antd)`，这样 in-DOM 模板里的 `<a-card>` 能被识别。
- **`index.html` 里必须保留 `<div id="toast" class="toast"></div>`**：新 Vite 入口一开始漏了它，`app.js` 的 toast
  一调用就 `Cannot set properties of null (setting 'textContent')`，boot 直接挂 → 页面 "连接中…" 不动。
- `jobsInner.html` / `mapInner.html` 里旧的 `<section class="card ...">` 用脚本（按 section 配对）换成了
  `<a-card ... :bordered="false">`，其余 markup 不动。

## 3. 页面重绘（Ant Design Vue）

- **自动建造 BuildView**：`mes-page` 版面 + `a-card`（运行概览 / 设备 / 场地整平 / 顶棚 / 订单列表），
  `a-row :gutter` + `a-col` 栅格，`a-button`（提交用 `type="primary"`），`a-tag`（刷新提示 / 计数）。
  原 `div` 表单控件（`#areaSelect` `#layoutSelect` `#facingSelect` `#fillSelect` `#roofItemSelect`
  `#deviceSearch` `#deviceCount` `#y0Input` `#roofYInput` `#placementMode` 等）**保持原生**，因为 app.js
  直接读 `.value` / 赋 `.onclick`，不能换成 a-input/a-select。
- **合成树 TreeView**：`a-card`（生产队列 / 新建队列条目 / NEI 浏览器）、`a-space` 包 `a-button`、`a-row` 分栏；
  `#neiDetails` 的 `<details>` 结构保留（nei.js 要 toggle）。
- **样板 · 收藏 PatternsView**：三列 `a-row/a-col` + `a-card`，计数用 `a-tag`。
- **工单 JobsView**：3 个 section 换 `a-card`；模板在 jobsInner.html。
- **区域地图 MapView**：主区块换 `a-card`（mapInner.html 内）。
- 全局：`.mes-page`（max-width 1440，padding 24，flex column gap 16）、`.mes-head`、`.mes-section-head`、
  `.mes-card`（圆角 12 + 轻阴影）、`.sec-num` 圆形序号；AntD 侧栏微调（`.app-side .ant-menu...`）见 style.css 末尾。

## 4. 地图（区域地图）改造

### 4.1 形状与坐标

- 站点/仓储/供能机位/导航路点原来都是 `<circle>` → 改成 **方块 `<rect>`**；**圆点只留给玩家（实体）**。
  图例同步：玩家=圆点，机器/站点/仓储/设备方块=方块。
- 坐标统一为「方块格 = [x, x+1]」：`map-station` 用 `x=s.x,y=s.z,width=1,height=1`；
  `map-row-supply`、`map-row-machine`、工作区/订单矩形、划区 draftRect 原来的 `-0.5` 偏移全部去掉
  （之前站点圆点 x+0.5 与机器矩形 x-0.5 差半格）。
- 不再在地图上直接画文字（槽位机器名、空槽编号、工作区 label 都删了，改 hover `<title>`）。

### 4.2 槽位方块（边框=槽位，内部=机器）

`map_data.rows[].slots`：`{index,state,deviceId,deviceName,itemRegistryId,itemMeta,machine[3],line[3]}`。
- 每个槽 `<g class="map-slot st-free|st-reserved|st-built">`：外框色 = 槽位状态
  （FREE 虚线灰 / RESERVED 橙 / BUILT 绿）；内部 `slot-inner` 填 `deviceColor(deviceId)`（按型号 hash 色相），
  再叠 `<image href=icons[slotIconKey(s)]>` 的方块贴图。
- 悬浮 title：`槽位 N · 状态 · 设备名 · x,y,z`。
- 站点方块在槽位格上不再重复画（`slotKeys` → `stationMarks` computed）。
- `rowsJson` 过滤 `STATUS_CANCELLED` 的排（之前旧排全画出来一堆灰块）；并补 `supplyItem`（来自
  `StorageAccessConfig.get().getRowSupplyItem()`）。

### 4.3 工作区外设备

- `map_data.devices`：遍历 `mc.theWorld.loadedTileEntityList`，筛「设备」（blockId 以 gregtech:/Railcraft: 开头，
  或 TE 类名含 Pipe/Tank/Machine），输出 `{x,y,z,id,name,te,meta}`；前端画成带边框 + 按类型着色内部的方块
  （`device-border/device-inner`，`deviceColor(id+':'+te)`），`deviceLabel(d)` 特别把 `TileTankWater` 叫
  集水器壁板、TE 含 Pipe 叫管道、普通 `name` 为"机器"时用 TE 类名。
- 另有 `map_data.stations` 的 `outside`/`unregistered` 标记与「已发现但未授权」的站点并集
  （`getStations()` ∪ `getDiscoveredStationsForManagement(feet)`），以及 loadedTileEntity 里 GT 机器
  （`GtMachineInspector.inspectTileEntity`）的 `unregistered` 补漏。

### 4.4 底图演进（最终 = JourneyMap）

1. 最初 = `autobuild_map_slice`（某一 Y 层，'#'/'~'/'?'）→ 1px 色块。
2. 然后 `cellsToDataUrl` 用 `autobuild_item_icon` 的 32×32 方块贴图拼 mosaic（16px/格，`ICON_CACHE`）；
   并在 `map_slice` 的返回里加了 `details` 数组（每个 # 格的 x,z,id,meta,te）。
3. 一度新增 `autobuild_map_topdown`（每 X/Z 列取最高非空气方块，details 带命中 y）当俯拍图；
   **用户指出应该直接用 JourneyMap 的图**，于是改成：
   - rtsforeman 遥测服务（25576）已有 `JourneyMapStore`：
     `GET /rtsforeman/v1/map/tiles?layer=day` → `{dim, layer, available, layers:[0,day,night,topo], tiles:[{rx,rz,url}]}`；
     `GET /rtsforeman/v1/map/tile?dim=0&layer=day&rx=0&rz=0` → 512×512 PNG（1 px/方块，world = rx*512+px）。
   - `server.py` 增加 `/rtsforeman/*` → `http://127.0.0.1:25576` 的代理（`_proxy_foreman`）。
   - `map.js`：`data.jmTiles/jmLayers/jmLayer='day'/jmReady/jmErr`；`refresh()` 里 `loadJourneyMap()`（fetch
     `/rtsforeman/v1/map/tiles?layer=day`）；`jmVisible` computed 按当前 view 过滤相交 tile；
     SVG 里 `<template v-if="jmVisible.length"><image class="map-jm-tile" :x="t.rx*512" :y="t.rz*512"
     width="512" height="512" ...></template>`，`v-else-if="slice"` 才画旧的 slice。
     `loadSlice()` 开头：有 jmVisible 就 `slice=null; sliceKey=key; return`（不扫 topdown）。
   - 图例文字：「底图 = JourneyMap 俯拍图（day 图层）」；基准面 Y 现在只影响工作区亮显/划区起点。
   - `autobuild_map_topdown` 工具仍保留（没有 JM tile 时的回退，见 `AiToolSchema` 新增的 schema 与
     `AutoBuildTools` 的 switch case）。

### 4.5 清晰度

- `ItemIconService`：原来 SIZE=32，但 RenderItem 只画 16 逻辑像素（32 画布里 8..24），即实际 16×16；
  改为 **SIZE=64 + `glScalef(2,2,1)`** → 实际 32px 图标；缓存 key 加前缀 `"s64:"`，避免命中旧 32px dataURL。
- CSS：`.map-svg image { image-rendering: pixelated; }`、`.map-jm-tile { image-rendering: pixelated; }`
  （原来只有 `.map-slice` 是 pixelated），JourneyMap 1px/方块放大后是清晰的像素块，不再被双线性插值糊掉。
- `.item-ico img` 原本已是 pixelated。
- 22:45 复核：64×64 PNG 里真正画到物品的只有中间约 28px（四周透明留白），而页面容器只有 18–30px，
  所以上一步只提高了采样分辨率，屏幕上的图标仍然很小。本次不改 Java，只改前端：
  NEI 图标 30→48px、设备 22→30px、合成树 18→24px、队列条目 24→34px；
  `.item-ico img` 用 `transform: scale(1.6)` 在 `overflow:hidden` 的容器里裁掉透明留白，仍用 `pixelated`；
  NEI 格子最小宽 148→160px（小屏 128→150px），合成树行改为垂直居中。

### 4.6 其它

- `showTrail` 默认 `false`（足迹默认不勾选）。
- 设备排线（`map-row-line`）、槽位、设备、站点等顺序保持：JMTile → map-bg → (JM or slice) → grid → trail → path →
  orders → areas → rows/slots → devices → stations → draft → player。

## 5. 新工具 / schema

- `autobuild_map_topdown {x0,z0,x1,z1,y0?,y1?}`：MapTools.topdown，返回 cells + details（details 多 y）。
  AutoBuildTools switch 加了 `autobuild_map_topdown`；AiToolSchema 加了 fnTool 定义。
- `autobuild_map_slice` 返回多了 `details` 数组（每格 x,z,id,meta,te）。
- `autobuild_map_data` 多了：`rows[].slots`、`rows[].supplyItem`、`stations[].outside/unregistered`、`devices[]`。

## 6. server.py 改动

- 静态：`/` → `dist/index.html`（没有则 HERE/index.html）；其它路径先找 HERE、再找 dist，找不到回退
  dist/index.html（SPA fallback）。
- `/api/*` → 25575（原逻辑）。
- `/rtsforeman/*` → `http://127.0.0.1:25576`（新增 `_proxy_foreman`，给 JourneyMap tiles 用）。

## 7. 构建 / 运行 / 部署

```powershell
cd autobuild-web
npm install          # vue vue-router ant-design-vue + vite @vitejs/plugin-vue
npm run build        # → dist/
python server.py --port 8787 --api http://127.0.0.1:25575/api/v1
# 浏览器：http://127.0.0.1:8787/#/build
```

- 前端改 `src/`/`map.js`/`style.css` 后必须 `npm run build`（server.py 托管 dist；只改源文件不生效，hot.js 也只负责 reload）。
- Java 侧：`gradle-lock.ps1 compileJava` → `reobfJar` → 从 `build/libs/` **最新的非 dev jar** 里取 class
  复制到 `.work/hot-deploy/hot/classes/...`（HSA autoHotswap）。
- 坑：`reobfJar` 可能报 `build/tmp/reobfJar/working.jar 另一个程序正在使用`（并发 gradle 抢文件）→ 等一会重试；
  VERSION 可能被并行任务改过 → 取最新 jar 别写死 0.1.8.28；
  `compileJava` 可能报删 `build/classes/java/main` 失败（并发）→ 重试。
- 热部署目录里是**混淆后（reobf）**的 class；不要复制 `build/classes/java/main` 里的 dev class
  （见 §9 的 `getMinecraft()` 事故）。

## 8. 验证

- `npm run build` 成功（1610 modules）；浏览器 Playwright 验证：`#/build` 五个视图正常，`#/map` 有 8 个
  g.map-slot、156 个 map-device、64/16px 贴图；点击菜单路由切换 `#/map`、`.ant-menu-item-selected` 正确。
- `autobuild_map_data` 返回 stations/rows(slots)/devices；`autobuild_map_topdown`、`autobuild_map_slice.details`
  可在工具列表看到；JourneyMap 代理 `/rtsforeman/v1/map/tiles` 200、`/tile` 200 image/png。
- 地图截图：JourneyMap day 图层作底，槽位圆点→方块＋真实图标，外区集水器/管道为设备方块。

## 9. 事故记录：log 刷屏（不是 gtnhplanner）

- 日志 21:52:26–21:55:55 出现 379 次
  `Exception caught during firing event TickEvent$ClientTickEvent`
  → `java.lang.NoSuchMethodError: net.minecraft.client.Minecraft.getMinecraft()`
  → `at com.gtnhrts.workflow.WorkflowRuntime.onClientTick(WorkflowRuntime.java:178)`。
  每次 FML 还会打印整个 listener 列表（其中就有 `ASM: com.gtnhplanner.ui.world.LinkPicker@... onTick` 等 3,032 行），
  这就是日志过 9 万行的原因，**不是 gtnhplanner 抛的**。
- 根因：hot classes 里放了 dev 名（MCP `getMinecraft()`）编译的 `com.gtnhrts.workflow.WorkflowRuntime`，
  运行时是 SRG 名 `func_71410_x`。后来（22:06 前）被修掉：hot classes 换成 reobf 版本，
  `WorkflowRuntime` 仍有 `onClientTick`，但来自 reobf JAR、调用的是 `func_71410_x`，不含 `getMinecraft()`。
  之后（22:17）本轮 workflow 的 hot class/资源已全部移出 hot 目录到 `.work/backup/hot-workflow-workaround-20261223-221738`，
  并安装了 reobf 的 `gtnhrts-0.1.8.29.jar`。
- 另有 `[Workflow] persist failed` 1,554 次（21:30→22:06）：先 `SQLiteException no such table: workflow_orders`，
  后 `IllegalArgumentException: Can not get ... field WorkflowOrderRecord.worldKey`（Gson 对 record 反射失败）。
  22:06:18 日志 `loaded 1 persisted workflow record(s)` 后不再出现（并行任务修了）。
- 归属：`src/main/java/com/gtnhrts/workflow/*`、`task/workflow/*`、`WorkflowOrderStore`、`workflow-defaults.json`
  等**全是未提交(untracked)文件**，创建时间 21:41–22:09，是并行任务加的「燃煤锅炉补煤工作流」；
  git log 里没有 workflow 提交。不是本次 web/map 改动。

## 10. 相关提交（本段）

```
d545e8b 地图: 站点/仓储/供能机位/路点改方块，圆点只留玩家
be261f5 地图: 槽位=外框状态+内部设备；渲染工作区外设备方块
7d97f11 地图: 去掉图上文字；外区设备按设备块渲染
17f57d2 地图: 足迹默认不勾选
5650c3d 地图: 底图切片改画方块贴图
f9641aa 地图: 槽位/供能/设备叠加方块贴图；map_data 补 itemRegistryId/itemMeta/supplyItem/device meta
4139728 web: MES 左侧栏(Element Plus UMD)
ba1ca0c web: 换 Ant Design Vue + Vue Router/Vite SPA；修全量 Vue 编译器
9f3012d web: 五个页面 Ant Design Vue 重绘；修 toast；jobs/map 可见性刷新
9f0f0d1 map: autobuild_map_topdown（俯拍图，后作回退）
fffea49 map: 底图改用 JourneyMap 俯拍图（rtsforeman /rtsforeman/*；server 代理 25576）
44191e5 清晰度: 图标 32→64px；map image pixelated
```

（更早的排/槽 46f9c8c、同族同排 86f6de0、脚手架 2991ce1 见 workorder-core-v1.md §13–14。）

## 11. 补记：更早的地图辅助功能与 NEI 物品浏览（此前没有入文档）

> 2026-12-23 22:25 文档缺口审计时补记。下面这些在 2991ce1 之前提交，但原 README/本文/工单文档都没记到。

- `2368025`（15:26）**浅色管理后台 UI 重做**：浅色主题变量、按钮/表单/pill/卡片/空态/滚动条统一；
  自动建造改「1 工作区 → 2 建设（设备/整平/顶棚）→ 3 订单」；工单 runtime 卡/状态 chips/阻塞原因 callout；
  地图工具栏/浅色 SVG/深色切片/图例/右侧 sticky；修复「适配全部」裁掉工作区、2 秒重绘导致滚动重置/点击丢失
  （保留原 DOM id 与事件绑定）。
- `6d84cc9`（14:57）**地图路径显示 + 历史足迹**：
  `autobuild_map_data` 增加 `navPath`（NavigationEngine 当前路径）与 `trail`（玩家轨迹）。
  `MapTrailTracker` 每 250ms 最多采样一点，断档 >30s 或换维度开新段，环形缓冲最多 4000 点；
  页面画成折线/多边形；`autobuild_map_trail_clear` 只清页面轨迹记录，不改游戏状态。
  足迹默认**不勾选**是 `17f57d2` 才改的。
- `1fa0f48`（15:28）两处修补：`autobuild_map_data` 调用时顺手采样一次足迹（热部署 tick 监听器未注册也不丢）；
  `isAutoBuildTool` 对热部署后旧 `TOOL_NAMES` 不认识新工具做前缀兜底（`autobuild_` 开头放行）。
- `48be861`（15:42）**NEI 物品浏览**：
  - `autobuild_items {query?,offset?,limit?}`：来自 NEI `codechicken.nei.ItemList.items`，名称/注册名关键词排序，
    默认 60/页、最大 300；返回 `{total,matched,offset,limit,items:[{key,registryId,meta,name}]}`。
  - `autobuild_item_icon {itemKey?|registryId+meta?}`：离线帧缓冲渲染成 PNG data URL，LRU 缓存。
    初始 32×32；`44191e5` 改 `ItemIconService` SIZE=64 + `glScalef(2,2,1)`、缓存键前缀 `s64:`（实际显示更清晰，
    文档见 §4.5）。注意 `AiToolSchema` 的工具描述文字还写「32×32」，只是文案滞后。
- `88d2fe6`（15:55）**NEI 浏览器 + 共享图标 + MES 工单视图**：新增 `icons.js`（和 Map 共享图标缓存、
  并发≤3 队列、IntersectionObserver 懒加载、失败回退首字）、`nei.js` + 合成树 NEI 物品浏览器卡
  （搜索防抖 24/页、点选填 itemKey、加入队列）；设备列表/树节点/队列下拉加图标；
  工单 tab：`summary.ordersByState` KPI 条 + 当前工单（非终态卡片）与历史工单（终态表格，可搜索/筛选/排序/展开）
  分段，品牌改 `GTNH MES`。
- `ae1d12c`（14:34）加 `data:` favicon 占位，去掉控制台唯一 404（纯清理，不单列设计文档）。
