# 自动建造页重新排布（2026-12-24）

> 用户：「重新排布 自动建造 这个页面 现在很怪」→ 确认方案后「改好看点」。

## 之前的问题

- 顶部「运行概览」卡占半屏：8 个 176px 的大统计格 + 创造开关 + 放置路径规划 + 工单执行，先要滚一大段才能到页面主体。
- 工作区单独占一整段（section 头 + 整张卡）；还有 1/2/3 蓝色圆号大标题和重复标题。
- 主体用 a-row 14:10：左边设备卡只有 2 个约 300px 的列、内嵌滚动 470px；右边「场地整平」「顶棚」各占一张很窄的卡（字段被挤成 2 列、下拉很小）。
- 页面 78 条「建设订单」每条 3–4 行的大卡（一个内嵌 540px 滚动），整页约 2200px 高。

## 新排布

```
自动建造 · 数据每 2 秒自动刷新
┌ 状态条（细的一行 chip）：玩家 · 维度 · 世界 · 自动建造 · 自动拆除 · 执行器 · 订单 n/32 · 设备 · 工作区 · 玩家模式
│  工单执行（自动/开/关）+ hint（常驻）
│  ▸ 高级设置（折叠；默认收）：创造免材料建造、放置路径规划
└
当前工作区 [select …………………………] ● 可建设   范围 (…)→(…) · 尺寸 · BOTH
┌──────────── 设备（左，1fr）─────────────┐ ┌──── 场地类订单（右，330–380px）────┐
│ 搜索设备 [____] 数量 [1] 排列 [自动] 朝向 […] │ │ [场地整平 | 顶棚] 两个页签               │
│ 设备卡 2 列网格（max-height 520 内滚）+ 加载更多 │ │ 说明 + (高度 y0 | 填充材料) + 预览/提交 + 预览区 │
└────────────────────────────────────────┘ └────────────────────────────────┘
建设订单（标题 + 「最新在前 · …」副标题）            [全部|进行中|失败|完成]  78 条
┌ 紧凑订单行（padding 8×12、head/detail/meta 小字、440px 内滚）… ┐
```

## 改动

- `autobuild-web/src/views/BuildView.vue`（重写模板）：
  - `.build-status-bar`：`#telemetry` 一行 chip；`#workflowModeSwitch` + `#workflowGateHint` 常驻；`<details id="buildAdvanced">` 折叠收 `#creativeRow` 与 `#placementMode`（元素/ID 全部保留）。
  - `.build-areabar`：工作区 select + `#areaBadge` + `#areaInfo` 并成一行。
  - `.build-main`：CSS grid（`minmax(0,1fr) minmax(330px,380px)`，≤1280 单列）；左设备卡 `.device-toolbar` 用 grid 排 搜索/数量/排列/朝向；右 `.site-card` 把整平/顶棚合并成 `.site-tabs` → `#sitePaneFlatten` / `#sitePaneRoof`。
  - 订单：`.build-orders-head`（h2 + 副标题 + `#orderFilters` 筛选 + `#orderCountLabel`），`#orders` 直接是 `.order-list`（不再包一张 a-card），去掉 1/2/3 `.sec-num`。
- `autobuild-web/app.js`：
  - `renderTelemetry()` 改成 `st-chip`（标签 + 值）chips（不再用 8 个 kv 格）；`state.orderFilter='all'`。
  - `ORDER_FILTER = {all,running(!terminal),failed(FAILED|CANCELLED),done(DONE)}`；`renderOrders()` 按筛选过滤、更新 `#orderCountLabel`（筛选时 n / total）、按钮 active、空态文案「没有符合筛选的订单」；`detail.title = detailText`。
  - `setSiteTab(name)` + `bind()` 里绑 `[data-site-tab]` 与 `#orderFilters [data-order-filter]`（不改后端/不改任何工具调用）。
- `autobuild-web/style.css`：末尾新增 `自动建造页重新排布（2026-12-24）` 段（`.build-status-bar / .st-chip / .build-gate / .build-advanced / .build-areabar / .build-main / .device-toolbar / .site-* / .order-filters / .build-page .order-list/.order` 等及 1280/760 两个断点）。
- 未改后端、未改其它页。

## 构建后观察（1440×1000，Playwright 截图）

- 页面 scrollHeight 从 ~2200 降到 **1650**。
- 状态条一行 chip ~ 34px；「高级设置」默认收起（点开后读到 创造 生效中 / placement=reach）。
- 设备卡 2 列，每卡较紧凑；「布局策略」角标仍在卡片右上、按钮仍叫「建设」。
- 场地页签：点「顶棚」→ `sitePaneFlatten.hidden=true, sitePaneRoof.hidden=false, active=roof`；点回整平正常。
- 订单筛选 `失败` → 11 条，label「11 / 78 条」，active=failed；点 `全部` 回 78。
- 订单列表 440px 内滚（scrollHeight ~6687）；console 无 warning/error。
- `npm run build` 成功（`dist/assets/app-DE3r_4tM.js` / `index-CtvsrU2b.js`）。

## 顺带发现（不是这次排布引入的）

11:26:26 那条旧的 chest 订单 `0313767e` 被**重试**了（它 11:19 已被取消并释放了排槽）。重试后它的 pendingSites 还是旧几何：
顺序又出现 `335,5 → 337,4 → 337,5 → 331,6`（+ 脚手架 @331,5），停在 y=6、`PLACING` 卡住。
→ 我又 `autobuild_cancel` 取消了一次（现在 busy=false）。**旧单的槽位已释放，别点它的「重试」**——要重下请直接点设备的「建设」生成新单（会按新 policy/新几何）。
世界残留 3 个旧几何箱子：`(337,4,229)`、`(335,5,229)`、`(337,5,229)`（旧排，不在新排里；要不要拆由用户决定）。
可选后续：给「槽位已释放的排式订单」的重试加一个拦截（返回「请重新下新单」）——本次未做。

---

## v2（用户：「任务依然看不见 还得往下滚 设置依旧挂在顶部」）

第一版（上面）只是压缩了高度，但**订单还在最底下、设置还在顶部** → 不对。改成：

- **设置全部收进右上角「⚙ 设置」**（`<details class="build-settings">` 弹出面板，默认收起）：
  里面有「运行状态」chip 行（`#telemetry`）、工单执行开关 + hint（`#workflowModeSwitch`/`#workflowGateHint`）、
  创造免材料（`#creativeRow`）、放置路径规划（`#placementMode`）。顶部不再常驻这些。
- **标题右边只留**：`数据每 2 秒自动刷新` 的 tag + `⚙ 设置` 按钮。
- 顶部只留：标题、**当前工作区一行**（`#areaSelect/#areaBadge/#areaInfo`）。
- **主区左 设备，右 建设订单（订单在最上面）**：右栏 `.build-side` = `建设订单` 头（筛选 chips + 数量）→ `#orders`（372px 内滚）→ 场地类订单（整平/顶棚页签）。
- `.build-main` 列宽 `minmax(0,1fr) minmax(340px,400px)`；页面底部 padding 收到 18px。
- 1440×1000 实测：`document.documentElement.scrollHeight = 1000`（正好一屏，不需要整页滚）；`建设订单` 标题 top=209，订单列表 top 209→657 完整在首屏；
  `⚙ 设置` 点开：pop 620×326 在右上，里面 自动/开/关 开关当前 active=auto、创造=生效中、placement=reach；筛选「进行中」→ 0/78 条（正确）。
  console 无错误。再次 `npm run build` 成功（`index-Dw8GyzkP.js`）。