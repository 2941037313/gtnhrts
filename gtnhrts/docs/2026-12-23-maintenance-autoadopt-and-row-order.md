# 2026-12-23 深夜：维护监视自动重建 / 页面下单不走排式布局（已修，未编译未测试）

> 用户口径：①「删除维护任务的触发器和工单」后又回来了——「这个没有解决」；②「在页面上下单不会按照我的设定去建造，而是回到了随机建造」；
> 「找一下原因 写到文档 可以自己改 我睡觉了 这两个问题修复一下 不用测试编译」。

## 问题 1：删掉的维护触发器 / 工单又回来了

**现象**：`station_watches` / `work_orders(template=maintain)` / `work_tasks` / `work_order_events` 与
`config/gtnhrts/maintenance/<world>_d0.json` 的 watches 删掉后，又出现了（8 个 watches、8 条 maintain 工单）。

**根因**：`BuildOrderManager` 在站点验证成功（多方块 / 单方块两条路）时都会调
`MaintenanceService.onSiteBuilt(order, site, device, station)` —— S5 的「建成即登记维护目标」。
`onSiteBuilt` 对每个 site 新建 `StationWatch`（`StationWatch.create` → 随机 UUID，`autoMaintenance=true`），
然后 `RtsMaintenanceSource` 把它快照成 `maintain` 工单（机器被拆/缺失 → `BLOCK_GONE` → `MISSING` → 工单 `BROKEN`）。
所以只要还有建设订单完成，watch 就会回来，**删数据不是解法**。

**证据**（`fml-client-latest.log`）：

```
23:28:07…23:28:13 [Maintenance] adopted built site 蒸汽提取机 @(329,4,228) … from order 2fe28121-…
23:28:30 [Maintenance] alert 蒸汽提取机 @(327,4,228) state=MISSING issue=BLOCK_GONE
```

第一次删除时游戏还在跑（23:27:56 页面下了 gt-mte-109 ×8 的订单并逐台建成），新站点的 `onSiteBuilt` 又把 watch 建回来了。

**修复**：
- `BuildOrderManager` 两处 `MaintenanceService.get().onSiteBuilt(...)` 调用删除：**建成不再自动纳入维护监视**。
  需要监视时用现有工具 `autobuild_watch_add` 显式纳入；`MaintenanceService` 的巡检 / 自动维修 / 手动 watch 工具本身没动。
- 再次清数据（游戏已退出时做的）：`station_watches` 8→0、`work_orders` maintain 8→0、`work_tasks` 8→0、
  `work_order_events` 8→0；`maintenance/sp_______1__1d6c6837_d0.json` 的 watches → `[]`。未备份（用户说不用）。

## 问题 2：页面「建设」不按排式设定，变回随机建造

**现象**：用页面设备列表的「建设」下单蒸汽机（gt-mte-109 ×8）时，没有用工作排 / 槽 / 供能 / 管线这一套设计，
而是像普通批量那样散点放。

**根因**：页面的「建设」按钮 `app.js submitDevice()` 调的是 `autobuild_submit` —— 它走
`BatchSitePlanner`（AUTO/ROW/GRID 普通批量选址，AUTO 就是按自动/随机式规划）。
排式布局（`work_rows` / `work_row_slots`、供能设备、蒸汽管、槽位复用、按排工序门控）只接在
`autobuild_row_build` 这一条工具入口上，页面从来没有调它。

**证据**：DB 中 23:27:56 的订单 `2fe28121-…`：deviceId `gt-mte-109`、count 8、layout `AUTO`，
pendingSites 从 `(341,4,228)` 起（facing NORTH），不是工作排的槽（machine_y=5 的那套）；随后日志里
`adopted built site … @(329..337,4,228)`，机器散落在 y=4。

**修复**：
- `AutoBuildTools.deviceJson()`：`autobuild_devices` 每条设备新增 `rowPolicyId`
  （`RowLayoutPolicies.forDevice(d)` 的 id；空串 = 该设备没有排式策略）。
- `app.js renderDevices()`：有 `rowPolicyId` 的设备，按钮显示「按排建设」（title 写明走排式设定）；
  没有策略的设备仍是「建设」。
- `app.js submitDevice()`：设备有 `rowPolicyId` → 调 **`autobuild_row_build`**（走工作排 / 槽位复用 / 供能设备 / 管线），
  toast 报 排数 / 复用槽 / 新槽；其它设备照旧 `autobuild_submit`。
- 页面「排列（layout：自动 / 一行 / 方阵）」下拉对排式设备不生效（排式流程自己决定排）。

## 改动文件

- `src/main/java/com/gtnhrts/building/construction/BuildOrderManager.java` — 删两处 `onSiteBuilt` 调用（建成不再自动纳入维护监视）
- `src/main/java/com/gtnhrts/ai/AutoBuildTools.java` — `deviceJson` 加 `rowPolicyId`
- `autobuild-web/app.js` — 设备按钮「按排建设」；`submitDevice` 走 `autobuild_row_build`
- 本文档 + `docs/workorder-core-v1.md` 末尾的指引
- `autobuild-web/dist` — 前端重新 `npm run build`

## 没做 / 风险

- **按用户要求没有编译、没有跑测试**：`AutoBuildTools.deviceJson` 与 `BuildOrderManager` 的 Java 改动尚未用 Gradle 验证；
  前端 `npm run build` 做了，让 app.js 改动可被 server.py 托管。
- 直接调 `autobuild_submit` 的工具/API 仍是普通批量选址（只有页面「建设」改走 `autobuild_row_build`）。
- 维护：本次只停掉「建成即自动登记」；已存在的 watch 已清掉，之后不会再自动生成。手动 `autobuild_watch_add` 仍可纳入。
