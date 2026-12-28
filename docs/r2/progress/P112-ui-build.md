# P112 · 建筑、蓝图、投影、布线与拆建页 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P026/P079/P087/P089/P097真实只读快照装配,P108/P113/P147宿主与覆盖层,P015真实命令handler) · 已合入本地 `rewrite-v2` @ `f6c6cecf`**（最终clean `pkg/P112-ui-build @ c73e0fd3`，基3e445115；原山楂/糖包WIP由青团完成并commit；提交243bc893 feat/cecf1a8d test/c73e0fd3 docs；2026-12-28 总控复核合入；fresh ASCII镜像 `compileRtsUiJava r2Check --offline --no-daemon` BUILD SUCCESSFUL1m50s，**2746 PASSED/0 FAILED = 纯1380 + r2Test1366**（324纯/293 r2套件bad0；P112四测试类13全绿：BlueprintLibraryTest3/BuildPlanTest4/MmGuideTest2/ProjectionWiringTest4；P016 ArchUnit/语言/源规则全绿）；20路径=13生产（BuildPage/BuildTabs/BuildViewState/BuildLayout/BuildInputConsumer/BlueprintLibraryView/BlueprintDetailView/ProjectionView/WiringView/BuildPlanView/DemolishView/MmGuideView/BuildActions）+4测试13+en/zh ui.build.lang+交接；无API/P108/P114/P079/P087/P089/P097/P013/P107/build/CI/旧码/他包修改。**总控移交修补和青团收尾**：测试import move to api.ui SessionView/ThemeTokens；BuildActions.confirm先takeConfirmed+pending valid再remove（unconfirmed不消耗pending，用户确认后可用）；窄屏Esc事件key=1/button=0按真实UiInputEvent参数修正；其余实现/测试全绿。**接受caveat**：真实P026/P079/P087/P089/P097快照装配、P015真实handler、P108/P113/P147宿主/覆盖层联调未接，neutral只读端口+fake；只读视图/白名单DTO，不执行放置拆除/不改Plan/不直连服务；未实机/未打包/无独立reviewer仅总控复核。
- 写集：§3 原文 **19 新增 + 本交接** = 20 路径。13 生产 `src/rtsUi/java/com/gtnhrts/rts/ui/page/build/`（BuildPage、BuildTabs、BuildViewState、BuildLayout、BuildInputConsumer、BlueprintLibraryView、BlueprintDetailView、ProjectionView、WiringView、BuildPlanView、DemolishView、MmGuideView、BuildActions）；`src/test/java/com/gtnhrts/rts/ui/page/build/` 4 类 13 用例（BlueprintLibraryTest 3、ProjectionWiringTest 4、BuildPlanTest 4、MmGuideTest 2）；`rtslang/{en_US,zh_CN}/ui.build.lang` 各 32 同键（UTF-8 无 BOM）；`docs/r2/progress/P112-ui-build.md`。未改 API/P007/build/CI/旧 UI/他包/P108/P104–P106/P113。
- 接续：本 WIP 原由山楂在停工前收尾，用户新分工后由青团接替施工完成；未回滚、未删除原 WIP。

## 实现口径

- `BuildPage implements CommanderPage`，`PageId` 只用 `build`（四域为页内 `BuildTabs` 页签：blueprint/projection/wire/build，默认蓝图库）；无新增 PageId、命令 type、RTS 错误码或配置键；无全局静态/单例/ThreadLocal；只 import P007/P104/P105/P106/P108 公开 UI 类型与 `api.nav.InputOwner`，不 import MC/Forge/蓝图/投影/规划/布线/MM 实现/世界/物品/NBT/NEI。
- 状态 `BuildViewState` 走 P104 draft（`CommanderPageContext.draft/editDraft`，键 `build.view`；scope/world/dimension/page=build 由 P104 区分）：页签、蓝图/投影/工单/布线选中 id、筛选、展开标志、滚动、`wireStepIndex`、独立 `mmStepIndex`、`detailLayer`；不含 token/选区/坐标/方块数据；损坏 draft 回默认并只读不覆盖。
- 只读视图记录（嵌套于 13 个生产文件内，不新增文件/类型包）：`BlueprintLibraryView.Entry` 名称键/尺寸/锚点/角色/排除键/标签；`ProjectionView.Projection` 五态之一（`PLACEABLE/ALREADY_MATCHED/MISSING_MATERIAL/BLOCKED/CONFIG_MISMATCH`）与材料 required/available/missing/shortage、原因键、placementRef；`WiringView.Routing` 路由 id/planId/routeKey/步骤（拐点/复用/交叉/避让/成本）；`BuildPlanView.Plan` kind BUILD/DEMOLISH/REPAIR、phase、依赖、材料、缺料子任务、repairLinked；`MmGuideView.Guide` detected/supported/readOnly/步骤/确认项/acceptanceState/formedConfirmed。数值只展示不解算，字段缺失/占位由宿主提供视图；不本地算可放性/缺料/成本/路线/阶段。
- `BuildActions`：仅构造 `UiCommand(requestId, PLAYER_UI, type, args, confirmToken, dryRun)` 并 `CommanderPageContext.submit`；type 仅 `build.blueprint|build.project|build.plan|build.wire`。白名单 args（action/blueprintId/selectionRef/projectionId/anchorRef/planId/kind/placementRef/phaseId/wirePlanId/routeKey），值仅 bounded token；显式拒绝坐标/方块/NBT/材料/成本/token 明文等未知键。同一 intent key pending 不重提；`ok=true` 仅受理并记录 lastAcceptedRequestId，非业务成功；`result.ok` 失败/超时（RTS-UI-008）保留失败码与消息键，不自动重试；`refresh()` 仅对 P104 命令跟踪中的本页 request 对账，结果只观察一次。
- 确认只走 P108 `CommanderDialogs`：删除蓝图、BUILD 工单创建、DEMOLISH 工单创建、工单确认、布线 apply 先 `ConfirmRequest`（dangerous=true，dialogId 作为 `confirmToken`）；`confirm()` 先 `takeConfirmed(dialogId)` 且本地 pending 匹配后才 `remove` 再 submit，令牌一次性；未确认/未知/过期/重放 → `RTS-UI-003` 零提交。取消/过期不发命令；拆除不承诺回滚，仅只读说明修复单。
- 布局 `BuildLayout`：宽（≥1080）三栏（primary/detail/materials），中（720–1079）与窄（<720，含 480×270）单栏；`detailLayer` 时非宽屏显示 detail（窄屏逐层返回），命中区只保留页签与详情动作按钮；`Esc` keyCode=1 仅由 `BuildInputConsumer` 在 PAGE owner 下关闭页内详情层，不新建全局 Esc；NEI owner 不抢键；滚轮仅本地滚动；无输入命令除非点动作。
- 文本全部为 `ui.build.lang` 语言键（页面不自建文案）；MM 只读引导只渲染 `Guide`，未检测/不支持显式占位，RTS 原生施工不依赖 MM；验收未确认（formedConfirmed 且 acceptanceState=FORMED）前不显示 `FORMED`；不写 NBT、不调 MM 网络/内部类、不模拟右键、不驱动原生输入。`mm.confirm` 只作为只读验收检查项标签；不产生修改变更。

## 接手修复（青团）

1. 保留山楂已做修补：`BlueprintLibraryTest` 两处旧 `SessionView/ThemeTokens` import 迁到 `com.gtnhrts.rts.api.ui.*`；`BuildActions.confirm` 改为先 `takeConfirmed` + 本地 pending 有效才 remove，再 submit（修复原“未确认 confirm 提前消耗 dialog → 用户确认后重试永远 null”的真实 bug）。
2. 复跑 13 个定向用例仅剩 `BlueprintLibraryTest.draftSurvives...` 第 227 行失败，根因在**测试夹具构造参数错位**而非生产 Esc 语义：`UiInputEvent(kind, keyCode, ch, mouseX, mouseY, button, wheel, modifiers, composing, text)` 里原用例把 `1` 放在第 6 参 `button`、`keyCode` 为 0；按契约 P109 `TasksInputConsumer`/P108 `CommanderShell`/`ImeHostBridge.KEY_ESCAPE` 均为 keyCode=1。已把该 Esc 事件改为 `(KEY_DOWN, 1, '\0', 0,0,0,0,0,false,"")`（不弱化断言，仍断言 handled=true、detailLayer 清空、再次 closeDetail=false），并同样纠正 MmGuideTest 的 Esc、NEI 事件与 WHEEL 事件字段位置（WHEEL 事件现 wheel=2 并断言 handled）。这是修正 WIP 测试夹具事实，不是降低验收阈值。
3. 补全窄/中单栏详情层真实行为：`BuildPage.render` 在非宽屏 `detailLayer=true` 时渲染 detail 而不是列表；`regionsFor` 此时不生成列表行命中、改为生成详情动作按钮命中（BlueprintDetailView.buttons）；`activate` 在页签切换时关 detailLayer，点行时非宽屏均开 detailLayer；`closeDetail/openSelected` 加 stateReadOnly 护栏；`BlueprintLibraryTest` 增加“详情层无行命中、有动作命中；Esc 后行恢复”的实际行为断言（不再只断言布尔位）。
4. `BuildViewState` 新增独立 `mmStepIndex`（序列化/恢复/拷贝），`MmGuideView` 改用该索引高亮只读步骤，不再复用 `wireStepIndex`；`BlueprintLibraryTest` 断言两索引恢复后互不覆盖。

## 验证

- 定向：`.\gradlew.bat compileRtsUiJava compileTestJava r2Test --tests "com.gtnhrts.rts.ui.page.build.*" --offline --no-daemon --console=plain --no-watch-fs`（`-PrtsPackageVersion=0.1.15.1` 以 `ORG_GRADLE_PROJECT_rtsPackageVersion=0.1.15.1` 传入）→ **BUILD SUCCESSFUL in 1m 9s**；4 类 13 tests 全 PASSED / 0 failed / 0 error / 0 skipped（BlueprintLibraryTest 3、ProjectionWiringTest 4、BuildPlanTest 4、MmGuideTest 2）。
- 整树（最终 rebase 后，基线 `rewrite-v2 @ 8a06b5e8` P111 的 ASCII 镜像 + 本 WIP，含 P016 ArchUnit/语言配对/源规则）：`.\gradlew.bat r2Check --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m 55s**；`rtsPureTest` **324 XML / 1380 tests / 0 fail / 0 error / 0 skip** + `r2Test` **289 XML / 1350 tests / 0 / 0 / 0** = **2730 PASSED / 0 FAILED**；基线 2717（P111 合入后）+ 新增 P112 13 = 2730；P112 四套件 XML：BlueprintLibraryTest 3、ProjectionWiringTest 4、BuildPlanTest 4、MmGuideTest 2，全绿；P016 ArchUnit/语言配对/源规则全绿。另：rebase 前在 `3b2d16cb`+本 WIP 上亦已跑过一次整树 r2Check 绿（2713/0 = 纯1380+r2Test1333）。
- 实机：**未做**（无真实 MC 宿主/P147 联调；交 P147 与真实宿主）。未打包/未安装/未启动客户端。

## Caveats / 未解决（必须保留）

1. **NEED_SHARED_CHANGE/BLOCKED_MC_TEST_HARNESS（真实宿主全未接）**：本包仅是无头 UI 页面/只读投影/命令 DTO 层；真实 P026 快照装配 `MmState/MmGuide/MmAcceptance`、P079 蓝图/捕获规格投影、P087 投影五态+材料、P089 工单阶段/依赖/缺料子任务、P097 布线路径/复用/拐点/成本、P108 页注册/命令提交/确认弹层、P113 覆盖层、P015/宿主真实 `build.*` handler 与 `CommanderPageContext` 的生产注入均未接 → r2 测试使用 fake `BuildSource`/真实现有 P108/P104/P007/P109 `CommanderShell`/`HostServices`；未冒称真实页面或实机可用。真实 `Owner`/快照、P147 3D 全息/提示覆盖层由宿主装配。
2. **命令端到端未证**：P015/真实命令表是否已实现 `build.blueprint/build.project/build.plan/build.wire` 的全部 action 未在主线核实；如未实现，真实命令会被拒绝。本包只按 §3/P015 契约构造白名单命令，不新增 handler/错误码。
3. **视图为有界简化投影**：BlueprintLibraryView 最多渲染 96 行、无完整虚拟滚动；Public 列表/详情省略换行依赖 TextLayout 单行截断；MM/布线步骤只作只读行渲染；键盘导航目前覆盖翻页/上下选择/Enter/Esc 与滚轮本地滚动；未实现“失效蓝图自动清选中/回显 RTS-UI-003”等需要真实快照修订键的细节（本包无业务数据源，由后续宿主/快照修订键补齐）；不以本交接冒称达到 §5 全部交互细节或性能验收。
4. **未实机/未打包/无独立 reviewer**：仅青团定向 13/13 + 基于最新 3b2d16cb 的整树 r2Check 证据；最终由山楂总控复核。

## 给后继接口

- `BuildPage`：`PageId build`、`titleKey=rts.ui.build.title`、`PAGE=build`、`DRAFT_FIELD=build.view`；构造 `BuildPage(BuildSource)` 注入只读视图；`attach(CommanderPageContext)`；输入 `BuildInputConsumer`；页内命中前缀 `build:tab:*`、`build:blueprint-row:<id>`、`build:blueprint-action:<select|capture|delete>:<id>`。
- `BuildActions`：`blueprintSelect|blueprintCapture|requestBlueprintDelete|confirm`、`projectStart|projectStop`、`requestPlanCreate|requestPlanConfirm|planCancel|planLocate|planCreateRepair`、`wirePlan|requestWireApply|wireCancel`、`allowedArgs`、`refresh`、`pendingRequestId/pendingCount`；`confirmToken` 仅取 `takeConfirmed(dialogId).id()`，页面不显示/不存储原 token。
- `BuildViewState` draft 键见上；`BuildTabs` id/titleKey；`BuildLayout.compute(Rect, themeScale, spacing)`。
- `MmGuideView.Guide` 只读约定：仅由 P026 快照的只读 `MmState/MmGuide/MmAcceptance` 装配（建议 P147/P099–P102 宿主提供）；本包不定义 MM 类型，只消费该记录。
- `ui.build.lang` 32 键见文件；后续如需新增文案须双语同键并由 P011 规则校验。
