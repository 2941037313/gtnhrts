# P108 · 指挥台外壳、导航、命令输入与页面容器

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P108 · 指挥台外壳（外壳、导航、B 入口、窄窗分页、命令输入、页面容器与确认弹层） |
| 模块 / 源集 | `ui` / `rtsUi`（外壳/页面向：零 MC/Forge import；经 P106 `DrawList` 渲染、经 P107 宿主接入）+ `src/rtsUi/java/.../ui/commander/**`；不写 `main` |
| 重要度 / 波次 / 并行组 | P0 / W5 / W5-C |
| 实现顺序 / 前置包 | 108 / P104、P107（CSV）；消费 P003/P007/P015、P105/P106（经 P107/P104）、P113 覆盖层绘制、P114 页面/命令贡献、P116 NEI 让出 |
| 写集 | 新增 `ui/commander/**`、4 个 commander 无头测试、1 个 `HostSceneBuilder` 服务声明、`ui.commander.lang`；不写页面实现/宿主/覆盖层/NEI |
| 完成后状态 | B 入口、外壳、导航、窄窗分页、命令输入、页面容器、`home` 落地页与确认弹层可无头验证；作为 P107 唯一 `HostSceneBuilder` 接入；P109–P115 页面经 `CommanderPage` 挂载，P108 不 import 任何页面实现 |
| 引用不重定义 | `api.ui.*`（C07/P007）、`api.nav.InputOwner`（C03/P003）、`CommandOrigin`（C01）、P104 `UiRuntime/NavigationController/PageStateStore/DraftStore/CommandTracker`、P105 `ThemeStyle`、P106 `Canvas2D/LayoutEngine/TextInputModel/HitTester`、P107 `HostSceneBuilder/HostServices/HostCommandBridge`、P113 `Overlay` 绘制、P116 NEI；不新建 `CommanderScreen` 等旧同名类型 |

## 1. 四层边界
- **做什么**：默认指挥台外壳——标题/会话/自动化状态、页签导航、内容容器、页脚；页面契约与挂载；B 入口；窄窗页签分页与断点；命令输入（文本草稿/历史/解析/提交）；统一确认弹层；`home` 只读落地页；主题/语言/字体缩放切换后的重排与状态保留。
- **不做什么**：不实现 MC 屏幕/窗口/输入转换/IME/渲染（P107）；不实现路由/层栈/焦点/命令跟踪/持久化（P104）；不画控件/布局算法/命中（P106）；不写主题值（P105）；不写任务（P109）、配方（P110）、仓储/建造/设置（P111/P112/P115）；不绘制覆盖层/HUD（P113）；不实现 NEI（P116）；不解析/执行命令（P015）；不读 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`；不改 `PageId` 集合/API/build/CI/旧 UI。
- **以什么形式**：`com.gtnhrts.rts.ui.commander` 的 `CommanderShell`（实现 P107 `HostSceneBuilder`）+ `CommanderPage` 页面契约 + `CommanderPageRegistry`/`CommanderDialogs`/`CommanderEntry`；`ServiceLoader` 单例注册到 P107；页面经 `rts.ui.commander.page` 扩展点/启动贡献注册；无全局静态/单例缓存；页面渲染/输入/命令回调在壳边界 try/catch。
- **做到什么程度**：`r2Test` 的 `CommanderShellTest`/`CommanderLayoutTest`/`CommandInputTest`/`CommanderEntryTest` 绿；`r2Check` 绿；与 P109–P115 页面、P113 弹层、P116 NEI 的集成由对应包与 P147 验收；真实 B 键、窗口缩放、中文 IME 实机项交 P147，本包**未实机**。

## 2. 上下文（只读）
- C07（U2/U3/U4/U5/U6/U8/U9/U10/U11/U12、`RTS-UI-002/003/005/007/008`、`RTS-MOD-010`）、C03 §6（输入让出）、C01（`PLAYER_UI/HOTKEY`）、P007、P104 §4–§5、P105 §4–§5、P106 §4–§5、P107 `HostSceneBuilder`/`HostServices`、P113 覆盖层绘制、P114 页面/命令贡献、P116 NEI 让出、P011/P010、P147 实机；不读旧 `LiquidCommanderScreen`/旧 `com.gtnhrts.ui` 源码，不沿用旧类名、硬编码色板或散落键位。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P107 宿主 | 唯一 `HostSceneBuilder` 实现：`attach` 取 `HostServices`/`UiState`，`buildScene` 产单帧 `DrawList`；B 入口只消费宿主转发的候选键 | 屏幕/输入转换/IME/渲染节流/命令出口/失效兜底；不 import 页面 |
| P104 运行时 | 用 `navigation()`/`pageState()`/`drafts()`/`layers()`/`commands()`/`focus()`/`scroll()`；页面态/草稿只走 `ui-state`；路由/层栈/焦点/命令跟踪以 P104 为真源 | 不触 MC/页面；不持久化业务 |
| P109–P115 页面 | `CommanderPage`/`CommanderPageContext`/`CommanderPageRegistry`；页面只读快照、只发 `UiCommand`、经 `confirm` 二次确认 | 各自实现页面与页内业务视图；不 import 其它页面/服务/世界 |
| P113/P114 | 弹层只发布 `Overlay`（P113 绘制）；页面/命令/覆盖层贡献只经扩展点（P114 校验冲突/权限） | 统一绘制与输入捕获；贡献注册与 `RTS-MOD-010` |
| P116/P015 | 命令只经 `HostServices.commands()`；NEI 拥有输入时入口/快捷键让出 | NEI 声明/探测/收藏与待解析 key 清理；命令幂等/校验/结算 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/commander/
  CommanderShell.java CommanderPage.java CommanderPageContext.java CommanderPageRegistry.java
  CommanderNavigation.java CommanderLayout.java CommanderHeader.java CommanderTabStrip.java
  NarrowWindowPager.java Breakpoints.java CommanderEntry.java CommandBar.java CommandInputConsumer.java
  CommanderDialogs.java HomePage.java CommanderViewState.java
src/test/java/com/gtnhrts/rts/ui/commander/
  CommanderShellTest.java CommanderLayoutTest.java CommandInputTest.java CommanderEntryTest.java
src/main/resources/META-INF/services/com.gtnhrts.rts.ui.host.HostSceneBuilder
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.commander.lang
```
- 语言键：`rts.ui.commander.title/home/tasks/recipe/storage/build/settings`、`nav.prev`、`nav.next`、`nav.page`、`command.placeholder`、`command.rejected`、`command.pending`、`confirm.title`、`confirm.ok`、`confirm.cancel`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`/语言总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P107/P104–P106/P109–P116 文件；新增依赖、配置键、`PageId`、`rtsApi` 类型、命令 type 名（命令表由 P114/页面贡献）；`main` 下除服务声明外不写资源。

## 4. 类型与契约
- 冻结引用：`PageId` 仅 `home/tasks/recipe/storage/build/settings` 与扩展 `rts.<module>.<page>`（不新增 `queue`/`overview`/`diagnostics` PageId；它们是 P109 `tasks` 的页内页签）；`UiSnapshot`/`SessionView`、`UiCommand`/`UiResult`、`UiInputEvent`/`UiInputReply`、`Overlay`/`OverlayKind`、`Rect`、`DiagnosticView`（如展示摘要）；`InputOwner` 只取 `com.gtnhrts.rts.api.nav.InputOwner`；`CommandOrigin` 仅 `PLAYER_UI`（点击/输入）或 `HOTKEY`（快捷键触发的命令）。
- `CommanderPage`：`PageId page()`、`String titleKey()`、`int order()`、`attach(CommanderPageContext)`、`render(Canvas2D, PageFrame)`、`InputConsumer input()`（可空）、`dispose()`；`CommanderPageContext` 只暴露只读快照、`ThemeStyle`、文本解析、页框、`ui-state` 页态/草稿访问、`submit(UiCommand)`、`confirm(ConfirmRequest)`、`publishOverlay`/`clearOwnOverlays`（经 P104 层栈）；不暴露 `CommandBus`/`UiRuntime` 内部/屏幕/MC 类型/服务。
- `CommanderShell`：实现 P107 `HostSceneBuilder`；`attach(HostServices, UiState)` 建 `CommanderViewState`、注册 B 入口/命令输入/弹层消费者、挂载 `CommanderPageRegistry` 页面与 `HomePage`；`buildScene(RenderFrame)` 返回单帧 `DrawList`；`dispose()` 释放消费者/弹层/草稿；每帧不建业务对象、不读世界。
- `CommanderPageRegistry`：按 `PageId` 注册/查询/排序；重复、非法、越权贡献拒绝并 `RTS-MOD-010`（P114）；缺页/未注册 → `RTS-UI-002` 回退 `home`；`home` 恒由 P108 提供；扩展页排在内置页之后按 `order` 稳定排序；禁用/卸载页隐藏页签，不显示死入口。
- `CommanderViewState`：当前页、页签分页索引、命令栏展开/草稿/历史、焦点页签、最近断点；页面/返回栈以 P104 `NavigationController` 为真源；页态/草稿走 P104 `PageStateStore`/`DraftStore`（`ui-state`），不写业务 store；重进世界保留界面态、业务由新快照重新核对；`CommanderEntry`/`CommandBar`/`CommandInputConsumer`/`CommanderDialogs`/`HomePage` 均无静态字段；弹层数据只放 titleKey/messageKey/action id/危险标记，不放 token、参数、业务对象。

## 5. 实现规格
- **输入/输出**：B 入口：无屏、无 `IME_COMPOSING`/`TEXT_FIELD`/`NEI` 占用且无 RTS 模态时，开屏到上次页（无记录/无效→`home`）；不抢文本焦点、不关屏、不绕过弹层；文本/NEI 聚焦时 B 是字符或 NEI 输入，不开屏；后端不可用只提示原因；急停/暂停不受影响；入口只接收 P107 转发的候选键，不自建全局按键监听。输出仅 `DrawList`、`UiCommand`、`Overlay`、诊断。
- **导航/页面**：页签顺序 `home/tasks/recipe/storage/build/settings` + 扩展页；切页/返回经 P104 `NavigationController`；页签、分页、滚动、折叠、筛选、焦点、草稿跨切页/关屏重开保留；根页 `back` 交 P107 关屏；非法/未注册页 `RTS-UI-002` 回退 `home`；页面 `render`/`input`/`submit`/`confirm` 异常在壳边界捕获→1 条诊断+错误占位，不拖垮帧、不重复提交；页面不得绕过 `CommanderPageContext` 直接发布覆盖层或拿 `CommandBus`。
- **布局/窄窗**：虚拟像素，经 P106 `LayoutEngine`/`Viewport`；断点为 P108 常量：`w≥1080` 全量页签（图标+完整标题）、`720≤w<1080` 紧凑页签（图标+短标题/省略、当前页完整）、`w<720` 窄窗分页（每页 3 个页签+前后按钮+`n/m`，当前页自动跟随并夹取）；`w<480`/非法由 P106 回退 480×270 并 `RTS-UI-007`（P107 发）；480×270 下头部/页签/内容/页脚不重叠、不越界，内容区纵向滚动；尺寸变化只重排、不重算业务、不丢状态；`font.scale` 影响文本度量，标签省略+内容换行；页面不得硬编码断点/宽度。
- **命令输入**：命令栏由页签/按钮聚焦（不占用聊天 `/`、NEI、B/P/K；聚焦后 B/P/K 为文本字符）；文本/草稿用 P106 `TextInputModel` + P104 `TEXT_FIELD`，组合态 `Enter` 只上屏/确认候选，下一次非组合 `Enter` 只解析/提交一次；`Esc` 先清组合/草稿焦点，再收栏/关页；`keyCode==0` 字符一次；输入只匹配命令 type/参数，不执行任意脚本；未知/非法/越权/过期令牌 → `RTS-UI-003` 就地提示；每次意图生成一个 `requestId`，pending 时同 id 禁止再发；`dryRun` 仅预览类；危险/需确认命令先经 `CommanderDialogs` 二次确认，确认后才以 `confirmToken` 提交，取消不发命令；`ok=true` 仅受理，pending 显示“待核对”不显示成功；超时 `RTS-UI-008`，不自动重发；历史默认 20 条（P108 常量）存 `ui-state`，不记令牌/敏感参数；错误只取 `messageKey`/语言键。
- **确认弹层**：`CommanderDialogs.request` 发布 `SCREEN_MODAL`/`POPUP` `Overlay`（`owner=当前页`、`modal=true`、`passThrough=false`），注册对应输入消费者；`Esc`/取消只关弹层并释放捕获/悬停；确认幂等只回调一次，重复点击忽略；关闭后不残留捕获；绘制归 P113，P108 不自建捕获/不自绘；`requiresConfirm=true` 的诊断/危险动作必须走本弹层；`confirmToken` 只进 `UiCommand`，不进 Overlay data/文案/日志。
- **聚焦/状态**：开屏默认焦点在页签或内容，不自动聚焦命令栏（避免 IME 误触）；`Tab/Shift+Tab` 按 P104 在当前层循环；切页/弹层/返回恢复焦点；`ui-state` 键按 `(scope, world, dimension, page)`；加载/保存失败按 `RTS-UI-004` 回默认且不覆盖原件（P104）；`SUBMITTING`/pending 不重复提交；失焦/关屏清悬停与捕获。
- **主题/语言/缩放**：切换只替换 `ThemeStyle`/文本快照并重建壳与受影响布局，页面/草稿/焦点保留；颜色/间距/圆角/动画只取 token；`animation=false` 无过渡、无闪烁；`font.scale` 变化重排、关键动作（页签/按钮/确认按钮）不截断；省略的页签保留完整标题供焦点/可访问文本；无硬编码 ARGB/字面文案。
- **NEI/无 UI/错误**：NEI 由 P116 声明，`owner=NEI` 时 B 入口/快捷键不触发、`Esc` 只让 NEI 失焦；本包零 NEI import/监听/布局依赖；NEI 缺失时页签、页面、命令、确认全可用；无 UI（P107 `available()==false`）时本包不加载、不注册按键；`RTS-UI-002` 未注册页回 `home`；`RTS-UI-003` 命令拒；`RTS-UI-005` 缺主题/文本回退默认/英文（P105/P011 发）；`RTS-UI-007` 布局/视口回退；`RTS-UI-008` 待核对；`RTS-UI-001` 后端不可用（P107）；`RTS-MOD-010` 页面/命令贡献冲突（P114）；`RTS-UI-009/010` 由 P109/P110 展示；不新增码；不把异常文本当文案；诊断字段不含命令原文、草稿、令牌、坐标。

## 6. 边界表（10 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 无屏按 B（无 NEI/文本/组合）；NEI 搜索框或命令栏/搜索框聚焦按 B；急停/暂停 | 前者开屏到上次页/默认 `home` 且不抢文本焦点；聚焦态 B 作为字符/交 NEI，不开屏；急停/暂停不受入口影响 | `CommanderEntryTest`、`NeiHostRoutingTest`（P116） |
| 2 | 上次页已卸载、`PageId` 非法、页面未注册 | `RTS-UI-002` 回退 `home`；无死页签；不崩溃、不破坏返回栈 | `CommanderShellTest` |
| 3 | 切页/返回/关屏重开/重进世界 | 页签、分页索引、滚动、折叠、筛选、焦点、草稿保留；业务由新快照核对；不重复提交 | `CommanderShellTest` |
| 4 | 480×270、640×360、1280×720、1920×1080 及缩放/DPR 变化 | 三种断点正确；窄窗每页 3 页签+前后/`n/m`；无重叠越界；当前页始终可见；状态保留且业务不重算 | `CommanderLayoutTest` |
| 5 | 窄窗翻页、当前页在其它分页、页面卸载/重排 | 分页索引夹取、自动跟随当前页；无空白页/死按钮；返回行为稳定 | `CommanderLayoutTest` |
| 6 | 命令栏聚焦按 B/P/K；中文组合态按 `Enter`，随后非组合 `Enter` | 字符进文本框，不触发全局快捷键；首次 `Enter` 只上屏/确认候选，下一次才解析/提交一次；`keyCode==0` 仅一次 | `CommandInputTest`、`ImeHostBridgeTest`（P107） |
| 7 | 未知命令、非法参数、过期令牌、pending 重提、超时、旧结果 | `RTS-UI-003` 就地提示、草稿保留；pending 不重发不显示成功；超时 `RTS-UI-008` 待核对、不自动重试；旧结果丢弃 | `CommandInputTest` |
| 8 | 危险命令/诊断动作 `requiresConfirm=true`；连续点击确认/Esc/关闭 | 必须弹层二次确认；取消不发命令、不取令牌；确认只回调一次；`Esc`/关闭只关弹层并释捕获；`confirmToken` 不进 Overlay data/文案 | `CommandInputTest`、`DiagnosticsCenterTest`（P109） |
| 9 | 主题/语言/字体缩放切换；缺文本；NEI 缺失；无 UI/后端不可用 | 仅替换 token/文本并重排；页面/草稿/焦点保留；缺键回退英文+`RTS-UI-005`；NEI 缺失页全可用；无 UI 不加载不注册 | `CommanderLayoutTest`、`UiNoBackendFallbackTest`（P114） |
| 10 | 页面/壳试图直读服务/世界、直接 publish 覆盖层、绕开命令入口或 MC import | 编译/ArchUnit 阻止；只读快照+`UiCommand`；覆盖层只经 `CommanderPageContext`；命令只经 `HostServices.commands()` | `UiBoundaryArchTest`（P107） |

## 7. 施工步骤
1. 先落 `CommanderPage`/`CommanderPageContext`/`CommanderPageRegistry`/`CommanderViewState`/`HomePage` 与 `CommanderShell` 骨架，接 P107 `HostSceneBuilder`/`HostServices` 与 P104 运行时访问器；写 `CommanderShellTest`（#2/#3）。
2. 落 `CommanderHeader`/`CommanderTabStrip`/`CommanderNavigation`/`NarrowWindowPager`/`Breakpoints`/`CommanderLayout`、`CommanderEntry` 与 B 入口消费者；写 `CommanderLayoutTest`（#4/#5）与 `CommanderEntryTest`（#1），从 480×270 起覆盖，并与 P107 无屏转发、P116 NEI 让出联调。
3. 落 `CommandBar`/`CommandInputConsumer`/`CommanderDialogs`/`ui.commander.lang` 与 `HostSceneBuilder` 服务声明；写 `CommandInputTest`（#6–#8），经 `HostServices.commands()` 接命令出口，不 import P015；跑 `r2Test`/`r2Check`；若 `HostSceneBuilder` 拿不到导航/页态/命令或 `CommanderPage` 缺只读视图 → 停回报 `CONTRACT-GAP`/`BLOCKED`，不改 P107/P104/P007。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.commander.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：4 个 commander 测试绿；`r2Test` 全量在 P109–P116 合入后通过；`r2Check` 绿；`ui.commander` 零 MC/Forge/服务实现 import；**实机未做**（B 键、真实中文 IME、窗口缩放、NEI 并存由 P147 记录）。

## 9. GitHub 交付
- 分支 `pkg/P108-ui-commander` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add commander shell, navigation, narrow pager and command input`。
- PR 标题 `[P108] 指挥台外壳、导航、命令输入与页面容器`；标签 `r2` `wave-5` `priority-p0` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：15 源 + 4 测试 + 1 服务声明 + 2 语言片段、C07 U3/U4/U5/U8/U9/U10/U11 映射、断点表、命令生命周期、确认弹层、与 P107/P104/P109–P115/P113/P114/P116 接缝、命令输出、未实机声明；不合并、不 force push。
- 不修改 P107、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段；发现缺口→`CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不写 P109–P115 页面、P107 宿主、P113 绘制、P116 NEI；不 import 页面实现/服务/世界/MC；不硬编码颜色/文案/页面内断点；不新增 `PageId`/命令 type/配置键；不绕开 `HostServices.commands()`/确认弹层/IME/NEI；不自绘覆盖层、不自建捕获；无全局静态/单例；不自动重发、不伪造成功；不改冻结 API、构建、CI、旧 UI/旧测试。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`r2Check` 命令与通过/失败数；实机“未做（交 P147）”；偏离（无/列表）；未解决（P107 场景接缝、P104 导航/页态访问器、P113 弹层绘制与输入归属、P114 贡献注册）；给后继接口：`CommanderPage`、`CommanderPageContext`、`CommanderPageRegistry`、`CommanderDialogs`、`CommanderEntry`、断点常量、`ui.commander.lang` 键、`HostSceneBuilder` 服务声明。
