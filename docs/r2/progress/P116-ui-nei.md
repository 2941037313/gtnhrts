# P116 · NEI 集成、按钮、收藏、搜索回退 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(真实宿主装配/真实配方校验/真实NEI界面联动)**，待总控终审；未自行 merge/push。
- 分支 / worktree：`pkg/P116-ui-nei` @ `.agents/worktrees/P116-ui-nei`；起点 `3e4451155c98571421f46a9bfa5e381c80026419`（当前 `rewrite-v2` = Merge P103；比派工信息里的 3b2d16cb 更新，含 P111@815d7e87、P103@3e445115）。
- 提交：`feat(r2-ui): add optional NEI bridge, routing, layout and actions`（生产+语言）；`test(r2-ui): cover NEI fallback routing layout favorites and actions`（7类32用例）；docs（本交接）。最终 HEAD 见回执。
- 写集（全部为新增，无既有文件修改）：
  - `src/rtsUi/java/com/gtnhrts/rts/ui/compat/nei/` **9生产**：`package-info` / `NeiEntry` / `NeiActionResult` / `NeiBridge` / `NeiInputPolicy` / `NeiInputConsumer` / `NeiLayout` / `NeiFavorites` / `NeiRecipeActions`。
  - `src/main/java/com/gtnhrts/forge/compat/nei/` **5生产**：`package-info` / `ForgeNeiProbe` / `NeiClientState` / `NeiBookmarkReader` / `ForgeNeiCompat`。
  - `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.nei.lang` 各 **26同键**（UTF-8 无BOM）。
  - `src/test/java/com/gtnhrts/rts/ui/compat/nei/` **7测试类32用例**：NeiBridgeTest 5 / NeiInputPolicyTest 6 / NeiInputRouterIntegrationTest 2 / NeiLayoutTest 7 / NeiFavoritesTest 5 / NeiRecipeActionsTest 5 / NeiOptionalAdapterTest 2。
  - 本交接。合计 24 新增路径。**未创建** `mixins.gtnhrts.rts.nei.json`，未写任何 mixin；无 API/P007/P010/P014/P029/P076/P077/P104/P107/P108/P110/build/CI/旧码/他包修改，无新依赖/新 RTS 错误码/新命令名。

## 实现口径

- **NeiBridge（rtsUi，纯 Java）**：实例态，无可变静态。`Probe` 返回 `Detection(state=AVAILABLE/ABSENT/INCOMPATIBLE/FAILED, version, detailCode)`；`classifyVersion` 只接受 `2.8.<数字>[-GTNH]` 家族（编译/测试针对 **2.8.171-GTNH**），空/畸形/其它版本一律 `INCOMPATIBLE`。构造时探测一次；`ABSENT` 记 `RTS-UI-006 / INFO`，`INCOMPATIBLE/FAILED` 记 `WARN`，`AVAILABLE` 不记错误。`registerButton` 仅在 `available` 成功并入实例表，`onNeiClosed()` 只清按钮；`readFavorites()/selectedRecipe()` 在不可用或未接读取器时返回 `UNAVAILABLE/empty`，绝不调用端口。探测抛 `RuntimeException`/null 均 `FAILED`，不抛出构造边界。
- **NeiInputPolicy + NeiInputConsumer**：单一 owner 判定，`imeComposing`（宿主 focus 或事件 composing）优先于一切，归 `IME_COMPOSING`；NEI 可用且正在显示时键盘/文本归 NEI（NEI 搜索框聚焦时 B/P/K、Enter、Esc 均不到 R2）；指针事件仅在 `pointerOverNei` 时归 NEI，界面外仍归 PAGE；NEI 不可用/关闭时全部归 PAGE。`escapeOwner` 顺序为 IME → 聚焦/指针在 NEI → R2 自己的 search/detail/page 层；NEI 持有 Esc 时不误关 R2。`Focus` 规范化陈旧标记（不可用/未显示时 NEI 标记清零，IME 保留）。`NeiInputConsumer` 仅在 `InputOwner.NEI` 槽位返回 `handled=true, owner=NEI, stopPropagation/blockWorld=true, capturePointer=false, requestTextFocus=false`；其它情况返回未处理并带实际 owner。未注册任何全局键。
- **NeiLayout（rtsUi，纯几何）**：在虚拟像素视口先扣除 NEI 左侧/右侧面板矩形，再把剩余 `r2Bounds` 交给真实 P110 `RecipeLayout.compute`；不重叠，命中与绘制共用同一组矩形（`hit()` 仅读同一几何）。剩余宽度 < 720 自动进入 `NARROW_PAGED`；无足够宽度（NEI 占满）时 `collapsed=true`、`r2.w=0`、`r2Layout=null`，不伪造命中；无效视口回退 `480x270` SAFE 几何并 `invalid=true` 禁止任何命中；非法/负/NaN NEI 宽度或隐藏时回退为无预留。`scaledWidth` 对 DPR/GUI scale 提供 0.5–4.0 钳制换算（测试覆盖 1/1.5/2）。
- **NeiFavorites**：只读 `ReadPort.read()`；`READY/UNAVAILABLE/UNREADABLE` 显式，异常→`UNREADABLE("read-failed")`、null→`"null-snapshot"`。`plan(r2Favorites)` 按 NEI 原顺序：键已在 R2 且 `kind|recipeKey` 相同→`alreadyPresent`；同键但值不同→`Conflict`，**不加入 additions、不覆盖 R2**；NEI 内部重复键同签名跳过、异签名冲突；`QUANTITY`/坏条目 skip 并报告。`apply(plan, ImportSink)` 只对 `additions` **每键调用一次**，false/异常记 rejected，不重试；状态仅全成功为 `IMPORTED`，否则 `REJECTED`（带 acceptedKeys/rejectedKeys 真相）。`export(selected, ExportPort)` 只有 `port.writable()==true` 才尝试、每次显式调用一次，`UNSUPPORTED/PARTIAL/REJECTED/EXPORTED/EMPTY` 不夸大；本包不写 NEI 收藏文件/格式。R2 无 NEI 时仍用自有 P110 收藏端口。
- **NeiRecipeActions（rtsUi，直接消费真实 P110 类型）**：`RegionButton recipeButton(neiRecipePageOpen, Selection)`：NEI 不可用/页面不显示→`visible=false`；结构非法→disabled `MSG_INVALID_SELECTION`；数量不在 `1..1_000_000`→disabled `MSG_INVALID_QUANTITY`；`RecipeVerifier` 未验证/为 null/抛异常→disabled `MSG_UNVERIFIABLE`（异常另记 `RTS-UI-006` 诊断）；仅通过后 visible+enabled。`onRecipe(Selection)`：先可用性，再结构/数量，再 `RecipeVerifier`，最后调用真实 P110 `RecipeActions.selectNode(page.state(), verifier.nodeKey或selection.nodeKey, recipeKey, "")`（`recipe.select`，PLAYER_UI，无 dryRun，无 confirmToken）；`Outcome.submitted` 才 `OPENED(requestId)`（只代表已受理），P110 等待中（`awaitingVerification/awaitingConfirmation`）→`ERROR RTS-UI-008 / MSG_PENDING` 且不重提；ok=false→`ERROR` 保留 P110 code；异常→`ERROR RTS-UI-008 / MSG_ACTION_FAILED`。**不启动任务/不预留扣料/不自动下单/不绕过确认**。
- `onEntry(NeiEntry)`：仅 ITEM/FLUID；数量 `0..1_000_000`（0=未指定），否则拒绝 `MSG_INVALID_QUANTITY`；ITEM 且带 `recipeKey` → 真实 P110 `RecipeActions.pickManual(state, entry.key, recipeKey)`（`recipe.pick`，经同一 Outcome 映射；pending 不重提）；其余（含 FLUID、无 recipeKey 的 ITEM）→ `page.selectTab(RecipeTabs.SEARCH)`、`searchView().applyDraft(entry.key, now, state)`、`page.tick(now + RecipeSearchInput.DEBOUNCE_TICKS)`，由 P110 的 search 端口发出一次查询（测试含真实 P110 视图状态/去抖）；不提交 order。
- `favoriteImportSink()`：仅把显式导入条目适配成真实 P110 `RecipeActions.favorite(state, true, kind.wire(), key)`（`recipe.favorite` add，PLAYER_UI），返回 `Outcome.submitted` 是否受理；异常/拒绝返回 false 并记诊断，不乐观改收藏。
- **main/forge/compat/nei（仅可选适配，不参与缺 NEI 的类加载路径）**：`ForgeNeiProbe` 仅读 Forge `Loader.isModLoaded("NotEnoughItems")`/`Loader.instance().getIndexedModList()` 的版本，再走 `NeiBridge.classifyVersion`；不加载 NEI 类，异常→`FAILED`。`NeiClientState` 反射读 `LayoutManager.getInputFocused` 与 `Minecraft.currentScreen` 类名，给 `NeiInputPolicy.Focus` 快照；无 MC/反射失败→`Focus.none()`（降级为不抢键）。`NeiBookmarkReader` 经反射只读 `LayoutManager.bookmarkPanel.getGrid().getSortedItems()/getBookmarkItem(i)` 的 `BookmarkItem.itemStack`（公开读取，不调用任何 mutator、不读写 NEI 收藏文件），并用真实 P030 `ForgeItemKeyReader`/`ForgeFluidKeyReader` 把物品/流体转换为 P029 `ItemKey/FluidKey.canonical()`；NEI 未加载/字段不符→`UNAVAILABLE/UNREADABLE` 不抛。`ForgeNeiCompat.createBridge(diag)` 装配 probe+reader。无 mixin：当前范围未注入/改写 NEI 控件；全部依赖可选宿主装配。

## 验证（全部真跑）

- 镜像说明：工作目录含非 ASCII，按 04 §3.1 用 ASCII 副本 `%TEMP%\rts-p116-ascii` + ASCII 拷贝的 Gradle home（原主目录 `.gradle-user-home` 同步而来）；测试/结果与工作树内容一致；源文件改动回写真实 worktree，由 git 提交，无脚本/真实路径写入源码。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.compat.nei.*" --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 59s**；7类 **32 tests / 0 failures / 0 errors / 0 skipped**（实际 XML：NeiBridgeTest5/NeiFavoritesTest5/NeiInputPolicyTest6/NeiInputRouterIntegrationTest2/NeiLayoutTest7/NeiOptionalAdapterTest2/NeiRecipeActionsTest5）。
- 整树：`.\gradlew.bat r2Check --offline --no-daemon --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m 24s**；`rtsPureTest` **324 suites / 1380 tests / 0 fail/0 err/0 skip**；`r2Test` **296 suites / 1385 tests / 0 fail/0 err/0 skip**；合计 **2765 PASSED / 0 FAILED**（基线 3e445115 为 1380+1353=2733，本包 +7类32例全部在 r2Test）。P016 `UiBoundaryArchTest`、`SourceRulesTest`（含排除 main-forge import 的测试源约束）、`LanguageFragmentTest`（26键双语 parity/UTF-8-noBOM/归属 `rts.ui.nei.*`）、`ForgeShellSourceTest` 在该整树门禁均绿。`compileJava`（main，含新 forge 包）在同一镜像真实编译成功（当轮 BUILD SUCCESSFUL 1m12s；后续 r2Check 里 UP-TO-DATE 确认未跳过编译失败）。
- 尝试过 P116 §4 的纯测试选择器 `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.compat.nei.*"` → Gradle `No tests found for given includes`（见偏离1）；未改 build/未越写集硬塞。
- **实机：未做**。没有启动 MC/NEI 客户端，无截图/日志；真实 NEI 2.8.171-GTNH 的配方页/按钮/收藏/IME/窄窗/停靠全部未实机，不能宣称实机可用。

## Caveats / 未解决（必须保留）

1. **§4 纯测试口径与 §3 写集冲突（文档/命令偏离）**：§3 写集不含 `src/rtsPureTest/java/**`，而 `rtsUi` 不在 `rtsPureTest` classpath（其纯输出仅 rtsApi/Core/AutoCore/ArchCore/UiCore/UiKit）。故 §4 的 `rtsPureTest --tests "com.gtnhrts.rts.test.ui.compat.nei.*"` 无类可选；本包 32 例全在 `src/test/java/com/gtnhrts/rts/ui/compat/nei/**`、经 `r2Test` 运行（无 MC 启动）。`NeiBridge/NeiFavorites/NeiLayout/NeiInputPolicy` 自身为纯 Java（仅 JDK + rtsApi/rtsUiCore/P110 纯类），若总控要 pure 隔离证据，需另授权/改 §3 写集与 build 加纯源集（本包未越权修改）。
2. **真实宿主/事件/界面装配全未接**：无 P014/R2Boot 启动调用 `ForgeNeiCompat.createBridge`；无 P107/P108 把 `NeiInputConsumer` 注册/摘除到真实 `McUiHost`/`InputRouter`（P104 `InputRouter` 已存在 NEI owner 槽与优先级，本包测试直接用真实 `InputRouter` 证 NEI consumer 在页前消费；但 InputRouter 对已注册 NEI consumer 无“未处理则落 PAGE”的 fallthrough，宿主必须在 NEI 不再 claim 时 `unregisterConsumer(NEI)`，这是 `NEED_SHARED_CHANGE(P104/P107)`）；无 NEI 配方页按钮的真实绘制/点击/热键回调（没有 `GuiContainerManager.addInputHandler/addDrawHandler` 或 `IConfigureNEI` 注册），无把 `NeiRecipeActions.recipeButton/onRecipe/onEntry` 接到真实 NEI 事件与 R2 `RecipePage` 的装配；无 P108/P114 页面/扩展注册。当前仅提供可装配的桥/策略/动作与 main 适配类，不能宣称“有 NEI 时页面/收藏联动端到端可用”。
3. **真实校验/收藏/搜索适配未接**：`RecipeVerifier` 只是端口；未实现基于 P064 配方目录/替代/树的真实 verifier（host 需返回 verified+canonical `nodeKey`，否则 fail-closed disabled）；`NeiEntry` 进入 `RecipeActions` 的 `itemKey/recipeKey` 期望 P076/P064 稳定键，本包 `NeiBookmarkReader` 现用真实 P030 规范 `ItemKey.canonical()/FluidKey.canonical()` 作为 key，但未证与 P064/P076 真实搜索索引/收藏 targetKey 的键格式完全一致（需宿主映射/验收）；R2→NeiEntry 的 P077 收藏投影、把 R2 选定条目真正导出到 NEI 的写 API 均未实现（`ExportPort` 为空/不可写即 `UNSUPPORTED`，不写文件格式）；真实 Bookmarks/收藏读数为反射只读实现，**未在运行中的 NEI 上验证**（headless 只证无 NEI 时不崩并显式非 READY）；读到的 NEI bookmark 数量/配方收藏语境/液体容器识别可能与真实 NEI 2.8.x 有差异。
4. **输入/IME/指针真实信号有限**：`NeiClientState` 用 `currentScreen` 类名前缀 + `LayoutManager.getInputFocused` 启发式判定 NEI 打开/搜索聚焦/配方页；`pointerOverNei`、真实 IME combining 未从 MC/NEI 采样（恒 false），由宿主补；真实中文输入法/候选、NEI 自带文本框、Esc 全链路未实机。策略与消费器本身按 C07 U3/U4/U6 做了单测与真实 InputRouter 集成测试（NEI 槽优先于 PAGE、composing Enter 归 IME 且不触 NEI），但真实客户端键位/焦点/指针未证。
5. **布局只在虚拟像素 model 成立**：`NeiLayout`/P110 `RecipeLayout` 的避让、左右侧、窄窗分页、DPR 1/1.5/2、边界命中有纯逻辑测试（无 MC 渲染）；真实 NEI 面板实际宽度/停靠/缩放、真实屏幕渲染命中与 NEI 自绘控件是否完全不重叠未实机；`NeiLayout` 不修改 NEI 本身的布局/绘制。无 mixin json（满足“仅如需”，当前未注入）。
6. **版本/诊断**：支持版本家族仅 `2.8.<数字>[-GTNH]`（编译/TESTED `2.8.171-GTNH`），其它版本有意 `INCOMPATIBLE` 并记 `RTS-UI-006`（未实现所有 NEI 版本）；诊断字段仅 state/detail/version 有界白名单、atMs=0/实例递增 seq，不写日志原文；未新增诊断事件类型或注册中心。无 NEI 的 fallback 是 R2 既有 P110 搜索/收藏/下单路径；本包不修改它们，仅证 absent 时自己的入口隐藏且不发命令/不搜。
7. **测试/环境边界**：本包只新增 `src/test`（含 `NeiOptionalAdapterTest` 对 main-forge reader 用反射按类名加载，规避 P016 测试源只许 import `com.gtnhrts.rts.*` 的约束）；未在 `src/minecraftTest` 增测（写集允许但未用）；未运行真实 MC/实机/性能/安装/打包；未改 VERSION、未打 JAR、未安装模组。`r2Test` 中的 `NeiOptionalAdapterTest` 只覆盖“无实时 NEI 时 reader 显式 non-READY”，不证明真实 NEI 路径。
8. 无独立 reviewer；仅本执行者自验 + 等待总控山楂终审。未自行 merge/push。

## 回执

```text
P116 完成回执
- 结论：DONE_WITH_CAVEAT（BLOCKED_MC_TEST_HARNESS；真实宿主装配/真实NEI联动/真实P064校验未接）
- 写集：24 新增（rtsUi production 9 + main forge 5 + 双语 lang 2 + r2Test 7类32例 + 本交接）；无既有修改、无越界
- 测试：定向 r2Test ui.compat.nei.* 32/32 PASSED；整树 r2Check SUCCESS，rtsPureTest 1380/0 + r2Test 1385/0 = 2765/0/0/0
- 实机：未做（未启动客户端，未截图/日志；不宣称实机）
- 偏离：§4 pure selector 与 §3 写集冲突导致无 pure 类；其它无契约/命令/依赖偏离
- 未解决：真实 P014/P107/P108/P110 装配、真实 NEI 按钮/事件/收藏/IME/窄窗实机、P064 verifier、P077→NeiEntry 投影与可写导出、InputRouter NEI 槽 fallthrough 的宿主约定 → NEED_SHARED_CHANGE
- 给后继包/总控的接口：NeiBridge (probe/version/buttons/readFavorites/selectedRecipe/all隐藏降级)；NeiInputPolicy + NeiInputConsumer (P104 InputOwner.NEI 槽)；NeiLayout (rects→P110 RecipeLayout)；NeiFavorites (read/plan/apply/export)；NeiRecipeActions (recipeButton/onRecipe/onEntry/favoriteImportSink→P110 recipe.select/pick/favorite/search)；main forge：ForgeNeiProbe/ForgeNeiCompat/NeiClientState/NeiBookmarkReader（可选、反射、只读）
```
