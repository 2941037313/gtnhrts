# 文档缺口审计 — 2026-12-23 22:30

审计对象：`.work/gtnhrts-src` 的 git 历史 + 当前未提交工作树。
当时 HEAD：`aefa1ea docs(web): 记录 autobuild-web 改造…`（22:21:19）。

## 怎么查的

- `git log --oneline --stat -- docs README.md DEVELOPMENT.md autobuild-web/README.md` 找最后一篇文档改动；
- `git log --reverse --format='%h %ci %s' 8a1b7fc..HEAD` 对工作流/工单这一大期的所有提交逐条和 docs 对；
- `git status --short` 看还没进 git 的改动（工作流这一整批就是）。

## 查到的缺口 / 处理

| 缺口 | 证据 | 处理 |
|---|---|---|
| **20:57–22:12 的 12 个 web/map 提交没有文档**：d545e8b、be261f5、7d97f11、17f57d2、5650c3d、f9641aa、4139728、ba1ca0c、9f3012d、9f0f0d1、fffea49、44191e5 | 上一篇 doc commit 是 2991ce1（20:20）；此后直到 aefa1ea 之前没有改过 docs | 并行任务已在 **aefa1ea（22:21）** 补了 [web-console-v1.md](web-console-v1.md) 并在 workorder-core 加 Web 控制台一节。本次核对后补了 §9 的一处错误（见下）和 §11 的更早遗漏。 |
| **更早的地图辅助功能 / NEI 物品浏览没有文档**：2368025（浅色 UI）、6d84cc9（路径+足迹）、1fa0f48（map_data 采样足迹 + TOOL_NAMES 兜底）、48be861（autobuild_items/autobuild_item_icon）、88d2fe6（NEI 浏览器/icons.js/MES 工单）、ae1d12c（favicon） | 这些提交没有改 docs；workorder-core §6/§9 只写了地图 tab/基准面/rows，没有这些 | 已补到 [web-console-v1.md](web-console-v1.md) **§11**。 |
| **build-nav 只有设计稿，没有实施记录**：f609f33 之后 ee3bd66、399c998、b49bd65、b7cb27f、b151e12、90d11e6、e1b4e64 的实现不在任何文档 | `docs/build-nav-adapter-v1.md` 最后改动是 f609f33（18:29），之后没有追加；workorder §13 只带过一句 | 已追加 `build-nav-adapter-v1.md` **§6 实施结果**（实际类名/接线/开关/没做的）。 |
| **`autobuild-web/README.md` 已过时**：还写「Vue 3 本地 vendor、无构建步骤、sidebar.js 等」，最后改动是 cd71693（14:22） | `ba1ca0c` 之后已是 Vite + Vue Router + Ant Design Vue，vendor 和 sidebar 已删；README 与 docs/web-console-v1 §1/§7 矛盾 | 已更新 README 顶部目录、启动章节、页面框架、本地启动；链接到 web-console-v1；补 §晚更新摘要。 |
| **workorder-core 顶部状态 / §6 清单过时**：还写「所有扩展部分尚未实现」「没有自己的 WorkOrderStore / 工作流节点」 | §15 的配置驱动工作流已实现，虽然只是第一小闭环 | 顶部加 22:30 进展说明；§6 两处加更新注；末尾追加 **§15** 并链接新文档。 |
| **本次燃煤锅炉补煤工作流（全部未提交）**：没有 git 记录，旧文档还写补料只有规划 | `git status` 一整批 modified + untracked（见下） | 新增 [workflow-refuel-v1.md](workflow-refuel-v1.md)（规则/配置/适配器/运行/API/踩坑/遗留）；workorder-core §15 摘要；README 核心特性加一条。 |
| **web-console-v1 §9 说「WorkflowRuntime 也不再含 onClientTick」不准确** | `WorkflowRuntime` 仍有 `onClientTick`；修的是 HSA 里换成了 reobf 版本（调用 `func_71410_x`，不是 dev 名 `getMinecraft()`） | 已在 §9 改写为准确说法，并补「22:17 本轮 workflow hot class 已全部移出到 backup，装了 0.1.8.29 jar」。 |

## 仍未单独入文档的提交（小 / 覆盖于别处）

- `33d758c`（最早 Vue vendor 无构建）→ 已被 `ba1ca0c` Vite SPA 取代；web-console §1 记了最终技术栈。
- `b121500` / `ae1d12c` 的 `/__hot` 自动刷新 / favicon 404：README 更新后的「本地开发」有提到（`hot.js` 仍只 reload）；
  `ae1d12c` 已在 web-console §11 一行带过。
- `dfb553d` 只是 WorkOrderStore SQLite 测试，无行为变更，workorder §9 已写该 Store 与测试。
- 其余 storage/rows 提交（fdd290b、6c6ea0d、092cc29、8bc7ad0、93af90f、3ca5d1b、d930013、29e7e4b 等）
  均在 workorder §9/§10 的「SQLite schema v2..v7 / Store 迁移 / 排式布局」里成组记录了，逐条未列 hash。
- 213 个更早提交（0.1.8 之前及历史 release）在本审计范围外，README / 旧 release doc 是它们的记录。

## 本次新增/改动的文档（也尚未 commit）

- 新增 `docs/workflow-refuel-v1.md`
- 改 `docs/workorder-core-v1.md`（顶部、§6、§15）
- 改 `docs/web-console-v1.md`（§9 更正、§11 补记）
- 改 `docs/build-nav-adapter-v1.md`（§6 实施结果）
- 改 `autobuild-web/README.md`（更正前端现状）
- 改 `README.md`（核心特性补配置驱动工作流）
- 新增 `docs/doc-gap-audit-2026-12-23.md`（本文）

## 仍未在 git 记录的代码

`git status --short` 在 22:30 仍显示（全部是本轮工作流任务，未 commit）：

```
 M VERSION
 M src/main/java/com/gtnhrts/ai/JobStatusTools.java
 M src/main/java/com/gtnhrts/client/lifecycle/ClientEventRegistrar.java
 M src/main/java/com/gtnhrts/production/execution/TaskManager.java
 M src/main/java/com/gtnhrts/storage/RtsDatabase.java
 M src/main/java/com/gtnhrts/task/TaskSnapshotJson.java
 M src/main/java/com/gtnhrts/task/WorkOrder.java
 M src/main/java/com/gtnhrts/task/adapters/rts/RtsSources.java
?? src/main/java/com/gtnhrts/storage/WorkflowConfigStore.java
?? src/main/java/com/gtnhrts/storage/WorkflowOrderStore.java
?? src/main/java/com/gtnhrts/task/WorkflowInfo.java
?? src/main/java/com/gtnhrts/task/workflow/
?? src/main/java/com/gtnhrts/workflow/
?? src/main/resources/assets/gtnhrts/workflow-defaults.json
?? src/test/java/com/gtnhrts/task/workflow/
```

（当时工作树还有别人的 `tmp-*.py` / `tmp-*.txt`，与本任务无关，没动。）
本次文档改动也还没 commit；如果用户要「git 记录有」，需要把这些 docs 和 workflow 代码一起 commit。
