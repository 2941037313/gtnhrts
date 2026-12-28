# R2 UI 确认弹窗 / 页面 tick 接缝 hotfix（P108/P110/P111/P112）

- 结论：**DONE（hotfix范围）· 已合入本地 rewrite-v2 @ 1ff6abf7**（最终clean分支HEAD 65feb5c7；提交ffb6ef9a fix/09c169cc test/65feb5c7 docs；2026-12-28总控独立复核：merge当前main d3f07739后 `compileRtsUiJava r2Check --offline --no-daemon` BUILD SUCCESSFUL2m11s：**2931 PASSED/0 FAILED=纯1419+r2Test1512**（334纯/325 r2套件bad0；P108/110/111/112四个ConfirmationTickTest共11全绿；P016全绿）；16路径=13生产（CommanderDialogs/Page/Context/Shell；HostSceneBuilder/McUiHost；RecipeActions/Page；StoragePage；BuildActions/Page）+4测试11+hotfix报告；无其他包/API/build/VERSION改。**修复**：页面确认弹窗经真实CommanderShell modal/popup路径确认/取消，命令栏dialog行为保留；CommanderShell.tick仅调度当前页/HostSceneBuilder/McUiHost tick转发；P110 RecipePage.tick先搜索去抖再确认一次；P111 StoragePage.tick pollConfirmation；P112 BuildPage/Actions确认接线；一次takeConfirmed消费者仅page actions；无重复提交/取消清等待；真实宿主/客户端/窗口未实机（hotfix范围只覆盖代码与无头测试）；未打包/未安装/无独立reviewer。详见下方报告。
- 缺陷：`CommanderShell` 把 MODAL/POPUP 全交给 `handleConfirmationInput`，但它只处理 `commandBar.activeDialog`；页面通过 `CommanderDialogs.request` 开的确认框不设 activeDialog，导致 P110/P111/P112 的确认框按键无法确认/取消。`CommanderPage` 无 tick，生产宿主无 `RecipePage.tick`/`StoragePage.tick`/`BuildPage.tick` 调用，导致 P110 搜索去抖、确认后订单/删除/建单等不推进。
- 文件范围：仅 P108 `CommanderShell/CommanderDialogs/CommanderPageContext/CommanderPage`；P107 `HostSceneBuilder/McUiHost` 的 tick 转发；P110 `RecipePage/RecipeActions`；P111 `StoragePage`；P112 `BuildPage/BuildActions`；以及新增的 P108/P110/P111/P112 集成测试。未改 P116/P075/P144/P148、API、build、CI、07/VERSION；未碰 #1 键码改动。

## 修复内容

- **P108 确认路由**：`CommanderDialogs` 新增 `isConfirmed(id)`（confirmed 且未 delivered）、`isCancelled(id)`（unknown 或 resolved 且未 confirmed）；`CommanderPageContext` 暴露 `isDialogConfirmed/isDialogCancelled`。`CommanderShell.handleConfirmationInput` 按真实 `UiRuntime.layers().topInteractive()` 取最上层 `confirm:` overlay（SCREEN_MODAL/POPUP，按既有 zOrder/id 排序，不另造优先规则）：
  - 顶层为命令栏对话框：Enter `dialogs.confirm(id)` 后照旧 `commandBar.resolveDialog()`（原 token/命令链路保留）；Esc `dialogs.cancel(id)` 后 `resolveDialog()` 清理，原焦点/取消语义不变；
  - 顶层为页面对话框：Enter/Esc 只 `dialogs.confirm/cancel(id)` 并返回 handled，**不碰 commandBar、不提交、不消费确认**；确认令牌只由页面 actions 在其 tick 里一次 `takeConfirmed` 取走；
  - 没有顶层 confirm overlay（或顶层不是 confirm）返回 null，不抢其它层输入。
- **tick 接缝**：`CommanderPage` 增默认 `tick(long now)`；`HostSceneBuilder` 增默认 `tick(long clientTick)`；`McUiHost.onTick` 在 client tick 把 `scene.tick(tick)` 转给当前场景后再按 revision dirty 重绘；`CommanderShell.tick` 按 `navigation.current()` 只调度当前页 tick（异常落既有 `RTS-UI-002`，不拖垮宿主）。
- **P110 配方页**：`RecipeActions.bind(CommandSink, ConfirmSink)`；`RecipePage.attach` 把 actions 的 commands/confirmations 重绑到真实 `CommanderPageContext`（已有 fake 注入测试保持可用）。`RecipePage.tick` 先 `inputConsumer.tick(now)` 驱动 P110 4-tick 搜索去抖/发查询，再在 `awaitingOrderConfirmation` 时调用 `takeOrderConfirmation(state)`：确认后只提交一次 `recipe.order`（带 confirmToken、PLAYER_UI）；取消/过期由 context.isDialogCancelled 清 pending；未确认不发命令、重复 tick 不重放。
- **P111 仓储页**：`StoragePage.tick` 在 `actions.awaitingConfirmation()` 时调 `pollConfirmation(state)` 更新 `lastOutcome`；确认后只提交一次由 actions 生成的 `storage.*` 命令；取消由 context.isDialogCancelled 调 `cancelConfirmation()` 清等待，之后可重新请求确认；已有命令 pending 防重语义不变。
- **P112 建造页**：`BuildActions.cancelConfirmation(dialogId)`；`BuildPage.tick` 先 `actions.refresh()`，对 `lastConfirmationId`：`isDialogConfirmed` → 清 id 后 `actions.confirm(id)` 一次（提交带 confirmToken）；`isDialogCancelled` → `cancelConfirmation` 清 pending/id；未决保持等待。已接真实可见的蓝图删除确认路径；其它请求动作若调用方设置 `lastConfirmationId` 后共用同一路径。

## 验证

- 定向（实际执行）：`.\gradlew.bat compileTestJava r2Test --tests "com.gtnhrts.rts.ui.commander.*" --tests "com.gtnhrts.rts.ui.page.recipe.*" --tests "com.gtnhrts.rts.ui.page.storage.*" --tests "com.gtnhrts.rts.ui.page.build.*" --tests "com.gtnhrts.rts.ui.compat.nei.*" --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m17s，101 tests / 0 failed / 0 error / 0 skipped**。
  - 新增 4 个集成测试类 **11 测全绿**：`CommanderConfirmationTickTest` 4（真实 runtime.onInput 的页面确认/取消与模态 owner、tick 只调度当前页、命令栏 dialog 经 runtime 仍带 token 确认）；`RecipeConfirmationTickTest` 3（订单确认 tick 一次提交、Esc 清等待、宿主 tick 驱动搜索去抖）；`StorageConfirmationTickTest` 2（删工作区确认 tick 一次提交/不重放、取消清等待）；`BuildConfirmationTickTest` 2（删蓝图确认 tick 一次提交带 confirmToken、取消后可再请求）。
  - 既有 P108/P110/P111/P112/P116 相关测试全部通过。
- 整树强制 fresh（全部 task 实际执行，非 UP-TO-DATE）：`.\gradlew.bat r2Check --rerun-tasks --offline --no-daemon --console=plain --no-watch-fs`（基 `8bbf5534` + 本 hotfix 的 ASCII 镜像）→ **BUILD SUCCESSFUL in 9m40s，25 actionable tasks 25 executed**；`rtsPureTest` **331 XML / 1407 tests / 0 fail / 0 error / 0 skip** + `r2Test` **317 XML / 1503 tests / 0 / 0 / 0** = **2910 PASSED / 0 FAILED**；P016 ArchUnit/语言/源规则全绿；新增 4 套件测试数 4/3/2/2。

## Caveats / 余缺

1. 未启动真实 Minecraft 客户端/实机验证；仅有真实 `CommanderShell`+`CommanderDialogs`+`UiRuntime`+`HostCommandBridge` 的 headless 集成测试。`McUiHost.onTick` 的一行 tick 转发未在真实 GUI 中手测。
2. `CommanderShell.tick` 按派工口径只 tick **当前导航页**，非当前页不后台推进；P116 既有 `NeiRecipeActions` 主动 `page.tick(now+DEBOUNCE)` 未改，强制查询后宿主 tick 不会重复发同一次查询（P116 测试绿）。
3. 本轮未改 `CommanderPage.tick` 之外的页面业务逻辑；P112 非删除类的 `BuildActions.request*` 仍需调用方沿用既有约定设置 `lastConfirmationId` 才会由本 tick 自动消费（不伪造未知 dialog id）；真实复杂多对话框叠放依赖 P104 LayerStack 既有排序，测试覆盖页面/命令栏确认主路径，未做真实多弹窗压力交织。
4. 无 API/build/CI/07/VERSION/其他包改动；无独立评审；本报告为 hotfix handoff。分支基线 `8bbf5534` 后 main 已前进（P144/P148 等），未自行 rebase/merge/push，等待总控复核合入。
