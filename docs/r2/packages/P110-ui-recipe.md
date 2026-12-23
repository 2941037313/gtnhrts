# P110 · 合成树、搜索、选方、收藏页

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P110 · 配方页（合成树、搜索、选方/替代、手选、预览/下单、收藏；只读视图与命令） |
| 模块 / 源集 | `ui` / `rtsUi`（页面向：零 MC/Forge import、零索引/计划/收藏实现 import；经 P108 容器与 P106 控件渲染） |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-D |
| 实现顺序 / 前置包 | 110 / P064、P076、P077、P108（CSV）；消费 P026/P104/P105/P106、P107 命令出口（经 P108）、P116 NEI 让出与收藏只读（接缝） |
| 写集 | 新增 `ui/page/recipe/**`、4 个无头测试、`ui.recipe.lang`；不写外壳/索引/计划/收藏实现/宿主/覆盖层/NEI |
| 完成后状态 | `recipe` 页（合成树/搜索/收藏、选方/手选/预览/下单命令）可无头验证；NEI 缺失/存在功能一致；搜索不可用不误报无结果、树刷新不闪空、状态保留；不新增 PageId、不直连索引/计划/收藏实现 |
| 引用不重定义 | `PageId`（只用 `recipe`）、P108 `CommanderPage/CommanderPageContext/CommanderDialogs`、P104 页态/草稿/命令跟踪、P064 预览/选择视图、P076 `SearchItem`/只读搜索、P077 收藏/手选视图、P007 `UiCommand/UiResult`、`CommandOrigin=PLAYER_UI`；不新建配方/搜索/收藏类型或错误码，不引用 NEI 类型 |

## 1. 四层边界
- **做什么**：`recipe` 页与页签（合成树/搜索/收藏）；只读消费 P064 配方树/选方/手选/预览视图、P076 `SearchItem` 只读搜索结果、P077 收藏/常用方案视图；搜索输入（P106 `TextInputModel`+P104 `TEXT_FIELD`，遵循 IME 规则）；选方/替代/手选/预览/下单/收藏命令；树展开折叠与稳定 key；刷新增量更新不闪烁；宽双栏/窄单栏；NEI 缺失/存在行为一致。
- **不做什么**：不实现配方求解/搜索索引/计划计算/收藏存储/下单执行（P064/P076/P077/P015/core）；不写计划/任务/收藏 store/索引；不 import 索引/计划/收藏实现、`TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/MC；不手算配方/材料/成本/可替代性；不做 NEI 探测/按钮/收藏写入/刷物；不实现外壳/导航/确认弹层/覆盖层绘制；不新增 `PageId`；不改 API/build/CI/旧 UI。
- **以什么形式**：`com.gtnhrts.rts.ui.page.recipe` 的 `RecipePage implements CommanderPage`（`PageId=recipe`）+ 视图/状态/动作/渲染类；只读搜索视图/端口与快照；只经 `CommanderPageContext` 提交/确认；无全局静态/单例/ThreadLocal；`Canvas2D` 构建 `DrawList`；不 import MC/服务实现/NEI。
- **做到什么程度**：`r2Test` 的 `RecipeTreeTest`/`RecipeSearchTest`/`RecipeFavoritesTest`/`RecipeActionTest` 绿；`r2Check` 绿；与 P064/P076/P077 数据、P108 容器、P116 NEI 并存的联调交 P147；真实 NEI/中文 IME/配方面板实机由 P147 记录，本包**未实机**。

## 2. 上下文（只读）
- C07（U1/U2/U3/U4/U5/U6/U8/U9/U10/U12、`RTS-UI-003/005/006/007/008/010`）、C01（`PLAYER_UI`）、P007（`SearchItem`/`UiCommand`/`UiResult`）、P064（预览会话/选择/手选/策略/计划版本）、P076（中英/拼音/首字母/注册名/模组索引与稳定排序/截断）、P077（收藏/常用方案/手选/版本化导入导出）、P026（只读视图/修订）、P104 §4–§5、P105/P106、P108、P107 命令出口、P116（NEI 只读收藏/无刷物/离开清待解析 key）、P147 实机；不读旧配方/NEI/搜索源码，不沿用旧类名/静态/硬编码色板。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P064/P076/P077 | 只读树/选方/手选/预览视图、`SearchItem` 结果、收藏视图；不重算/不排序二次加工；只发选择/手选/预览/下单/收藏命令 | 求解、索引与排序、计划版本/预览/提交、收藏存储与导入导出；缺字段由视图侧补 |
| P108 外壳 | 实现 `CommanderPage` 并注册；只用 `CommanderPageContext`（快照/页态/提交/确认/Overlay）；搜索焦点/页内返回自管 | 页面容器、页签、焦点、命令输入、确认弹层、B 入口、命令出口 |
| P116 NEI/P015 | 零 NEI import/监听；NEI 让出由 P116 声明；命令只经 context 出口 | NEI 探测/按钮/收藏只读/搜索回退/待解析 key 清理；命令幂等/权限/令牌/执行 |
| P026/P104/P106 | 只读快照/修订、页态/草稿、控件/布局/文本输入 | 视图装配；`ui-state` 持久化；控件与 IME 文本模型 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/page/recipe/
  RecipePage.java RecipeTabs.java RecipeViewState.java RecipeLayout.java RecipeInputConsumer.java
  RecipeTreeView.java RecipeTreeState.java RecipeAlternativesView.java RecipePreviewView.java
  RecipeSearchInput.java RecipeSearchView.java RecipeFavoritesView.java RecipeActions.java
src/test/java/com/gtnhrts/rts/ui/page/recipe/
  RecipeTreeTest.java RecipeSearchTest.java RecipeFavoritesTest.java RecipeActionTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.recipe.lang
```
- 语言键：`rts.ui.recipe.title/tab.tree/tab.search/tab.favorites`、`search.placeholder`、`search.unavailable`、`search.truncated`、`empty.noMatch`、`action.select`、`action.pick`、`action.preview`、`action.order`、`favorite.add`、`favorite.remove`、`state.pending`、`state.outcomeUnknown`、`confirm.order`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`/语言总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P104–P108/P116 文件；新增依赖、配置键、`PageId`、命令 type 注册、`RTS-*` 码；页面 import 索引/计划/收藏实现、世界/物品 NBT/NEI/日志。

## 4. 类型与契约
- 只读来源：P064 配方树/选方/手选/预览视图（配方 key、产物/输入/步骤/替代/缺口/可用性、计划版本、可提交性）、P076 只读搜索 `SearchItem(key,kind,names,modId,iconKey,badgeKey,score)`、P077 收藏/常用方案/手选视图、P026 快照/修订；键、排序、去重、分数规则归 P076/P064，本包不重定义/不复制/不重算；不读配方注册表/物品 NBT/世界。所需字段不在只读视图内 → 停工报 `CONTRACT-GAP`/`BLOCKED`，不直连实现补数据。
- `PageId` 只用 `recipe`；树/搜索/收藏为页内页签/面板，不新增 `search`/`favorites` 页；`CommanderPage.page()=recipe`，默认"合成树"（或上次页签）；标题/页签文案走 `ui.recipe.lang`；`InputOwner` 只取 `com.gtnhrts.rts.api.nav.InputOwner`（C03/P003），本包不定义/不复制。
- 命令类型（与 P015/P064 命令表一致；不一致→停工 BLOCKED，不改对方）：`recipe.select`（nodeKey/recipeKey/alternativeKey）、`recipe.pick`（itemKey/recipeKey）、`recipe.preview`（planId/recipeKey，`dryRun=true`）、`recipe.order`（planId/recipeKey，`dryRun=false`，确认后带 `confirmToken`）、`recipe.favorite`（action=add/remove、targetKind、targetKey）；参数只含白名单 key/id/action/dryRun/confirmToken，不含显示名、NBT、坐标、日志/令牌明文；`origin=PLAYER_UI`；每次意图一个 `requestId`。
- `RecipeViewState`：页签、搜索查询草稿、选中 nodeKey、手选 key、展开节点集合（稳定 key）、折叠、滚动锚点、收藏选中、预览 planId、页内返回层；走 P104 `PageStateStore`/`DraftStore`（键 `(scope, world, dimension, page=recipe)` 的 `ui-state`）；查询是草稿/筛选，结果不持久化为业务状态；不存 token/敏感参数；重开/重进世界保留界面态，业务由新快照重新核对。
- `RecipeActions`：构造 `UiCommand`、检查本地前置（`pending`、可提交性只读、必要确认）、调 `CommanderPageContext.submit`；不乐观改选择/收藏/计划/预览；`recipe.order` 先经 `CommanderDialogs` 二次确认；`ok=true` 仅受理，结果以视图修订为准；`pending` 来自 P104 命令跟踪；不直接写计划/任务/收藏/队列。
- 不新增 `SearchItem`/配方/收藏类型；NEI 收藏读取/合并由 P116/P077 视图提供，本包零 NEI 类型引用；`SearchItem` 只读，不修改其 `names`/`score`。

## 5. 实现规格
- **输入/输出**：搜索框为 `TEXT_FIELD` consumer（P106 `TextInputModel`）；树/列表支持鼠标+键盘（上下、翻页、Enter/Space、左右折叠）；所有事件由 P104 路由；`keyCode==0` 字符只一次；组合态 `Enter` 只上屏/确认候选，不触发搜索/选方/预览/下单；下一次非组合 `Enter` 只触发当前焦点动作一次；`Esc` 顺序=清组合→清搜索焦点/关详情→页内层→关页（P104/P108；本页只处理 PAGE 层）；搜索框聚焦时 B/P/K 是字符，不触发全局快捷键；`Tab` 当前层循环；输出仅 `DrawList`、`UiCommand`、经 context 的确认/提示 Overlay、诊断。
- **搜索**：查询经 tick 防抖（P110 常量，默认 4 tick，不读墙钟）后走 P076 只读搜索视图/端口；不 import 索引实现、不做拼音/别名匹配；结果保持 P076 顺序（`score` 降序、`key` 升序）、同 key 1 条、不重复计数、不四舍五入；截断有提示；仅可见项布局；更新按 key 稳定保留选中/滚动；旧查询结果晚到（序号/修订不匹配）→丢弃，不回写新查询/新选中；`RTS-UI-010`：索引缺失/超时/超限→显示"搜索暂不可用/可重试/已截断"，保留上次结果或明确不可用，绝不显示"无结果"；仅成功且 0 条显示"无匹配"；空查询显示收藏/最近只读，不显示"无结果"；组合态不提交查询；离开页面清本页查询、不持有 NEI 待解析 key。
- **合成树**：只读 P064 树/预览；UI 只控制展开/折叠/选中/滚动，不求解、不重算、不改替代/缺口/材料；稳定 key（配方/物品/路径）跨修订保留展开/选中/滚动锚点；`revision` 更新按键做键控增量：不清空再填、不整树重建、不重排；刷新/加载保留旧视图+轻量陈旧标记/占位，不闪空；展开/折叠不改业务、不发命令；选中/替代/手选只经 `recipe.select`/`recipe.pick` 并等视图确认后高亮；替代配方只读对比，不本地判优。
- **选方/预览/下单**：选方/手选/替代切换只发命令；`pending` 时禁用并本地拒发重复；预览只读（`dryRun=true`）显示缺口/材料/步骤/版本，不本地计算；`recipe.order` 只在预览就绪、可提交、二次确认后发，确认即带 `confirmToken`；取消/过期令牌→不发或 `RTS-UI-003`；`ok=true` 仅受理，显示"待核对"不显示成功；超时 `RTS-UI-008`；不自动重放；失败保留选定/预览/草稿并显示原因；不写计划/任务/队列、不改玩家/世界；未知/失效 key→`RTS-UI-003`，清选中/占位。
- **收藏**：只读 P077 视图；收藏/取消收藏只发 `recipe.favorite`，`pending` 不重发、不乐观改列表、视图确认后更新；空态/稳定顺序/失败保留原状；NEI 缺失时收藏完整可用；NEI 存在时 NEI 收藏只读由 P116/P077 提供，本页不写 NEI、不刷物；导入/导出不在本页拼文件（P077/设置页负责），本页不读外部路径。
- **布局/缩放/NEI**：宽（≥1080）搜索/树+详情/替代/预览双栏；中（720–1079）单栏+页内详情；窄（<720，含 480×270）单栏逐层返回，无横向溢出，动作按钮完整不截断；长名称省略、详情换行；树/列表虚拟化；断点/`Viewport` 由 P108/P106，不读物理像素/不缓存物理布局；尺寸/主题/语言/字体缩放变化保留页签/查询草稿/选中/展开/滚动；仅重排+换文本+换 token，不重算业务、不重发查询；颜色/字号/间距只取 `ThemeStyle`，无硬编码 ARGB。
- **NEI**：本包零 NEI import/监听/按钮/收藏写入；NEI 缺失/版本不支持/桥接失败→RTS 搜索/收藏/树/选方/手选/预览/下单全部可用，无"仅 NEI"路径；`RTS-UI-006` 由 P116 记录，本页不重复发；NEI 拥有输入时 B/P/K 归 NEI、`Esc` 只让 NEI 失焦（P116/P108），本页不抢；离开配方页不持有 NEI 待解析 key；不刷 NEI 物包。
- **错误/无 UI**：`RTS-UI-010` 搜索不可用/超时/超限；`RTS-UI-003` 命令拒绝/未知 key/过期令牌；`RTS-UI-008` 待核对/超时；`RTS-UI-006` 由 P116 发、本页展示 RTS 兜底；`RTS-UI-005` 文本/主题缺键回退英文/默认（P011/P105）；`RTS-UI-007` 视口回退（P107）；`RTS-UI-004` 页态损坏回默认、不覆盖原件（P104）；`RTS-UI-002` 页未注册回 `home`（P108）；`RTS-UI-001` 无 UI 由 P107/P114 兜底，本页不加载；不新增 `RTS-*` 码；页面边界异常→1 条诊断、不拖垮帧；诊断字段不含搜索原文/NBT/玩家数据/命令参数/令牌；文案只取语言键，异常文本不当文案。

## 6. 边界表（10 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 搜索框聚焦按 B/P/K；组合态 `Enter`；随后非组合 `Enter`；`keyCode==0` 字符 | 字符进搜索框、不触发快捷键；首次 `Enter` 只上屏/确认候选，下一次只触发一次搜索/焦点动作；字符仅一次；不抢 NEI 输入 | `RecipeSearchTest`、`ImeHostBridgeTest`（P107）、`NeiRoutingTest`（P116） |
| 2 | 搜索索引缺失/超时/超限；成功但 0 条 | 失败显示 `RTS-UI-010` 可重试/截断并保留上次结果或明确不可用，不显示"无结果"；仅成功 0 条显示"无匹配" | `RecipeSearchTest` |
| 3 | 快速输入、旧查询结果晚到、离开页面 | 丢弃旧结果、不回写新查询/选中；最新查询优先；离开后不持有待解析 key、不再回调已释放视图 | `RecipeSearchTest` |
| 4 | 搜索结果重复/排序/分数/截断 | 按 P076 `score` 降序+`key` 升序；同 key 1 条；不重复计数/不四舍五入；截断有提示 | `RecipeSearchTest` |
| 5 | 选方/手选/预览/下单：`pending` 重提、旧结果、过期令牌、取消确认 | 不重发；`ok=true` 不显示成功；`RTS-UI-003`/`008`；取消不发命令；不改计划/任务/队列；不自动重放 | `RecipeActionTest` |
| 6 | 树刷新/展开折叠/滚动/选中/加载中 | 稳定 key 保留展开/选中/滚动锚点；不闪空、不整树重建、不重排、不重算；加载保留旧视图 | `RecipeTreeTest` |
| 7 | 收藏/取消收藏 `pending`/失败；NEI 缺失/存在 | 只读 P077、只发命令、不乐观改；NEI 缺失时搜索/收藏/树/选方/预览/下单全可用；不写 NEI、不刷物 | `RecipeFavoritesTest`、`NeiFallbackTest`（P116） |
| 8 | 损坏/过旧快照、选中节点/配方消失、预览失效 | 清选中/占位；不发旧 key 命令（`RTS-UI-003`）；保留页签/查询草稿/展开/滚动；不崩溃 | `RecipeTreeTest`、`RecipeActionTest` |
| 9 | 480×270/窄窗/缩放/主题/语言/字体缩放切换 | 单栏、无横向溢出、关键动作不截断；省略/换行；token/文本替换；页签/查询草稿/选中/展开/滚动保留；不重算/不重查 | `RecipeTreeTest`、`RecipeSearchTest` |
| 10 | 页面尝试 import 索引/计划/收藏实现或世界/NBT；NEI 专属路径；无 UI | ArchUnit/编译阻止；只读视图+`UiCommand`；无"仅 NEI"；无 UI 不运行、核心兜底 | `UiBoundaryArchTest`（P107）、`RecipeSearchTest`、`UiNoBackendFallbackTest`（P114） |

## 7. 施工步骤
1. 落 `RecipePage`/`RecipeTabs`/`RecipeViewState`/`RecipeLayout`/`RecipeInputConsumer` 与 `CommanderPage` 接线；用 fake 视图/命令端口写 `RecipeTreeTest`（#6/#8/#9）。
2. 落 `RecipeSearchInput`/`RecipeSearchView`（P106 文本模型、`TEXT_FIELD`、防抖、旧结果丢弃、`RTS-UI-010`）；写 `RecipeSearchTest`（#1–#4）。
3. 落 `RecipeTreeView`/`RecipeTreeState`/`RecipeAlternativesView`/`RecipePreviewView`/`RecipeFavoritesView`/`RecipeActions`；写 `RecipeFavoritesTest`、`RecipeActionTest`（#5/#7）。
4. 落 `ui.recipe.lang` 双语键；跑 `r2Test`/`r2Check`；只读搜索/树/收藏视图或命令表不满足→停回报 `CONTRACT-GAP`/`BLOCKED`，不改 P064/P076/P077/P015/P007/P108/P116。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.recipe.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：4 个 recipe 测试绿；`r2Test` 全量在 P108–P116 合入后通过；`r2Check` 绿；`ui.page.recipe` 零 MC/Forge/索引/计划/收藏实现/NEI import；**实机未做**（真实 NEI 并存、中文 IME 搜索、配方面板刷新观感由 P147 记录）。

## 9. GitHub 交付
- 分支 `pkg/P110-ui-recipe` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add recipe tree, search, alternatives and favorites page`。
- PR 标题 `[P110] 合成树、搜索、选方、收藏页`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：12 源 + 4 测试 + 2 语言片段、C07 U1/U2/U6/U9/U10 映射、命令与参数白名单、搜索失败/截断与不闪烁策略、与 P064/P076/P077/P108/P116 接缝、命令输出、未实机声明；不合并、不 force push。
- 不修改 P064/P076/P077/P108/P107/P116、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段；发现缺口→`CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不写配方求解/索引/计划/收藏/下单实现；不 import 索引/计划/收藏实现、世界/NBT/NEI/MC/日志；不写计划/任务/收藏 store；不手算/不本地判优；不刷 NEI 物包、不注册 NEI 监听、不留待解析 key；不显示未脱敏数据/异常文本；不新增 `PageId`/命令 type/`RTS-*` 码/配置键；不绕开 `CommanderPageContext`/确认弹层/命令出口；不自绘覆盖层/自建捕获；不动玩家/世界；无全局静态/单例；不改冻结 API、构建、CI、旧 UI/旧测试。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`r2Check` 命令与通过/失败数；实机“未做（交 P147）”；偏离（无/列表）；未解决（P064 预览/选择视图形状、P076 页面只读搜索端口、P077 收藏/NEI 合并视图、P015 命令 type、P108 页面注册）；给后继接口：`RecipePage`、`RecipeViewState`、`RecipeSearchView` 只读约定、命令参数白名单、`ui.recipe.lang` 键、稳定 key 规则。
