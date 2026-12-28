# P110 · 配方页（树 / 搜索 / 收藏 / 预览 / 动作）— 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P064/P076/P077/P015/P116/P147 真实宿主装配) · 已合入本地 `rewrite-v2` @ `1c8ab00d`**（最终 `pkg/P110-ui-recipe @ 27a66b6c`，基9c777a48；糖包开工后停工，成员减少由总控山楂在原WIP收尾修复并commit；2026-12-28 总控复核合入；最新含P089等126包主线 fresh ASCII镜像 `compileRtsUiJava r2Check --no-daemon` BUILD SUCCESSFUL1m40s，**2586 PASSED/0 FAILED = 纯1335 + r2Test1251**（315纯套件bad0；267 r2套件bad0，P110 RecipeAction5/Favorites3/Search5/Tree3=16全绿；P016 ArchUnit/双语17键parity/源规则全绿）；20路径=13生产+4测试类16+双语17键+交接。**总控收尾修复：** SearchView truncated READY空保持READY不EMPTY；FavoritesView visibleItems按favoriteSelected生成selected只读副本并保留sourceReadOnly；UiCommand args map遍历顺序无契约，三处List改为Set断言；搜索失败/重试用例补seqs.add(seq)记录。其余实现/口径/caveats见下；未实机/未打包/无独立reviewer仅总控复核。
- 分支/worktree：`pkg/P110-ui-recipe` @ `.agents/worktrees/P110-ui-recipe`；由糖包自 `9c777a48` 开工，停工后成员减少，总控山楂在原 WIP 上收尾并验证。
- 写集：`src/rtsUi/java/com/gtnhrts/rts/ui/page/recipe/` **13生产**（RecipePage / RecipeTabs / RecipeViewState / RecipeLayout / RecipeInputConsumer / RecipeTreeView / RecipeTreeState / RecipeAlternativesView / RecipePreviewView / RecipeSearchInput / RecipeSearchView / RecipeFavoritesView / RecipeActions）；`src/test/java/com/gtnhrts/rts/ui/page/recipe/` **4测试类16用例**（RecipeTreeTest3 / RecipeSearchTest5 / RecipeFavoritesTest3 / RecipeActionTest5）；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.recipe.lang` 各 **17同键**；本交接。顶部 §3 文件清单列名 13 个；§9 文字“12源”为包文档计数笔误，以 §3 列名为准，未增删生产文件。无API/P108/P114/P076/P077/P064/P026/P015/P104/P010/P007/build/CI/旧码/他包修改。

## 实现口径

- 唯一 `CommanderPage` 页 `PageId("recipe")`，三页内签：树（默认）/搜索/收藏；页内状态用实例 `RecipeViewState` + 真实 P104 `CommanderPageContext` 的 `PageState`/`DraftStore`（activeTab/filters/collapsed/focusedTargetId/query 草稿），不建第二个 store、不写全局/静态缓存、不依赖墙钟/线程/IO/随机。
- 端口/DTO 均作为上述生产文件内嵌套类型，不新增文件：只读配方树/替代投影、搜索 `SearchPort`（返回 `SearchResult(status, items, truncated, revision, querySeq, detailCode)`，原序原分不重排/不算分，重复key首项保留）、收藏 `ReadPort`、命令 `CommandSink`/确认 `ConfirmSink`，由真实宿主适配 P064/P076/P077 等。刷新失败保留旧已确认视图并标 stale/unavailable，`READY + empty && !truncated` 才可进入 `EMPTY`；`FAILED/BUILDING/UNAVAILABLE` 永不显示为无结果，旧 seq/revision 结果丢弃。
- 三断点（≥1080双栏、720–1079单栏详情、<720窄单窗单层）；480×270 不横溢；输入仅消费 P104 PAGE 层事件，不注册全局键/IME/NEI；组合态 Enter 不发搜索，keyCode 0 字符只消费一次；搜索仅由注入 tick 的 4 tick 去抖或显式提交/重试触发，旧 seq/revision 丢弃。
- 树刷新按 key 保展开/选中/滚动，不闪空不重排；预览只读端口，不接受不匹配/过期/缺失 plan；搜索/收藏/动作均不乐观改业务状态。
- `RecipeActions` 仅经 CommanderPageContext 适配器或包内窄 `CommandSink`/`ConfirmSink` 提交 `PLAYER_UI` 的 `UiCommand`：`recipe.select(nodeKey,recipeKey,alternativeKey?)`、`recipe.pick(itemKey,recipeKey)`、`recipe.preview(planId,recipeKey,dryRun=true)`、`recipe.order(planId,recipeKey,confirmToken)`、`recipe.favorite(action,targetKind,targetKey)`；pending 禁重提、`ok=true` 仅表示受理并标待核对（非业务成功）、错误脱敏不落原日志/种子/token；订单先 `ConfirmRequest`，仅一次性 `takeConfirmed` 且预览 plan 未变得匹配 token 后才提交，取消/过期/不匹配不提交。无新增 RTS 错误码/命令名。

## 总控收尾修复

- `RecipeSearchView`：`READY` 空结果仅在 `!truncated` 时进入 `EMPTY`；`truncated READY empty` 保持 `READY` 且不称“无匹配”（原先错误置 EMPTY）。
- `RecipeFavoritesView.visibleItems`：按 `favoriteSelected()` 生成带 `selected=true` 的只读副本（原实现虽匹配选中 id 但返回原 item，selected 恒 false），保留 sourceReadOnly/readback 原件不变。
- 测试：`UiCommand.args()` 是不可变 map，key 遍历顺序无契约意义；三处 `List.copyOf(keySet())` 改为 `Set.copyOf`。搜索失败/重试用例中替换的 handler 未记录 seq（与测试自身断言 seq 增一冲突），补 `seqs.add(seq)`；不改变生产断言。

## 验证

- 定向：`compileRtsUiJava compileTestJava r2Test --tests "com.gtnhrts.rts.ui.page.recipe.*"`（`-PrtsPackageVersion=0.1.15.1 --offline --no-daemon`）→ BUILD SUCCESSFUL，0 fail/error；XML：RecipeActionTest 5、RecipeFavoritesTest 3、RecipeSearchTest 5、RecipeTreeTest 3，共 **16/16 PASSED**。
- 合入后由总控对最新主线再跑整树 `r2Check` 并记录在 README/总览；P016 语言/源规则在该次验证核对。

## Caveats（必须保留）

1. **真实宿主全未接**：rtsUi 不能 import/依赖 P064 实现或 P076/P077 实现（P064 只读公开 API 也不提供配方树/替代/搜索领域视图）；本包 neutral 端口 + 嵌套 DTO 仅 fake 验证，真实 P064 配方投影、P076 SearchIndex/搜索序列/truncated/revision、P077 收藏只读视图、P015/P023 命令 handler、P116 NEI、P114 页注册、P107 渲染/输入/IME/DPI 均未接 → `NEED_SHARED_CHANGE(P064/P076/P077/P015/P116/P147)`、`BLOCKED_MC_TEST_HARNESS`。不冒称真实页面/实机可用。
2. 主线未发现 `recipe.select/pick/preview/order/favorite` 的真实命令处理实现；本包严格按包原文命令名/参数/type 白名单构造 DTO，经窄 sink/真实 CommanderPageContext 适配，fake 仅证 DTO/去重/pending；实 host 可能拒绝，不能声明端到端成功。真实 context 为 final/包内构造，测试用窄 sink 替代非修改 P108。
3. 收藏不写 NEI、不乐观增删；Search 不重排/不算分/不复制 P076 实现，只展示端口返回；不新造 RTS 码/语言键；无全局 static mutable/墙钟/线程/IO/网络/种子/自动执行/实际世界读取/团队服务端。
4. P104 UI 状态能力有限：仅使用 activeTab/filters/collapsed/focusedTargetId 与 DraftStore 草稿，scrollAnchor 等为页内实例态，重开恢复有限；未修改 P104。真实文本/字体/语言加载/IME/输入/画布未实机。
5. 未打包/未安装/未递增版本；无独立 reviewer，仅总控复核。
