# P109 · 任务/队列/总览/诊断中心页

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P109 · 任务页（任务列表、队列顺序、总览聚合、阻塞原因、暂停/继续/取消/定位、诊断中心与脱敏导出） |
| 模块 / 源集 | `ui` / `rtsUi`（页面向：零 MC/Forge import、零服务/世界实现 import；经 P108 页面容器与 P106 控件渲染） |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-C |
| 实现顺序 / 前置包 | 109 / P023、P024、P026、P108（CSV）；消费 P010/P011、P104、P105/P106、P107 命令出口（经 P108） |
| 写集 | 新增 `ui/page/tasks/**`、4 个无头测试、`ui.tasks.lang`；不写外壳/确认弹层/宿主/覆盖层/NEI |
| 完成后状态 | `tasks` 单页四页签（任务/队列/总览/诊断中心）可无头验证；只读视图、只发 `UiCommand`；暂停/继续/取消/定位/导出、pending/待核对/确认/脱敏/页态保留通过测试；不新增 PageId、不直连服务 |
| 引用不重定义 | `PageId`（只用 `tasks`）、P108 `CommanderPage/CommanderPageContext`、P104 页态/草稿/命令跟踪、P023/P024/P026 只读视图、P010 `DiagnosticView/DiagnosticField/DiagnosticAction`、P007 `UiCommand/UiResult`、`CommandOrigin=PLAYER_UI`；不新建任务类型/状态枚举/错误码 |

## 1. 四层边界
- **做什么**：`tasks` 页与四页签（任务/队列/总览/诊断中心）；只读消费 P026 装配的视图与 P023/P024 只读记录、P010 `DiagnosticView`；任务列表/详情/进度/阻塞原因、队列顺序与父子组、总览聚合、诊断筛选/详情/动作；暂停/继续/取消/定位/导出；`pending`/待核对/错误展示；页态、选中、筛选、折叠、滚动保留；宽双栏/窄单栏布局。
- **不做什么**：不实现任务执行/队列排序/取消/定位/导出（P015/P019/P023/P024/P010/core）；不写 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/业务 store；不拼导出文件、不读日志/原始事件/异常堆栈；不移动玩家/视角/相机（定位只发命令，由 core/P113 执行）；不实现外壳/导航/命令栏/确认弹层（P108）、搜索/NEI/覆盖层绘制；不新增 `PageId`（队列/总览/诊断是 `tasks` 页内页签）；不改 API/build/CI/旧 UI。
- **以什么形式**：`com.gtnhrts.rts.ui.page.tasks` 的 `TasksPage implements CommanderPage`（`PageId=tasks`）+ 视图/状态/动作类；四页签共享 `TasksViewState`；只经 `CommanderPageContext` 读快照/页态、发 `UiCommand`、请求确认；无全局静态/单例/ThreadLocal；`Canvas2D` 构建 `DrawList`；不 import MC/服务实现。
- **做到什么程度**：`r2Test` 的 `TasksPageTest`/`TasksQueueTest`/`TasksActionsTest`/`DiagnosticsCenterTest` 绿；`r2Check` 绿；与 P108 容器、P113 定位/提示覆盖层、P026 视图由对应包与 P147 验收；真实任务/诊断数据联调交 P147，本包**未实机**。

## 2. 上下文（只读）
- C07（U1/U2/U3/U4/U8/U9/U10/U11/U12、`RTS-UI-003/004/005/007/008/009`）、C01（`PLAYER_UI`）、P007、P023（阻塞原因/证据/建议/进度）、P024（父子/任务组/队列顺序）、P026（只读视图/修订/订阅）、P010（`DiagnosticView`/`DiagnosticField`/`DiagnosticAction`/脱敏导出）、P011、P104 §4–§5、P105/P106、P108 `CommanderPage`/`CommanderPageContext`/`CommanderDialogs`、P107 命令出口（经 P108）、P015 命令表、P147 实机；不读旧任务页/旧 `com.gtnhrts.ui` 源码，不沿用旧类名/硬编码色板/直接服务调用。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P026/P023/P024 | 只读任务/队列/总览/诊断视图与 `DiagnosticView`；不复制业务类型、不改视图 | 装配 sections/记录/修订并保证只读、稳定 id；缺字段由视图侧补，不由页面直连服务 |
| P108 外壳 | 实现 `CommanderPage` 并注册；只用 `CommanderPageContext`（快照/页态/提交/确认/Overlay）；页签内返回由本页处理 | 页面容器、页签、焦点、页态/草稿、确认弹层、命令输入、B 入口 |
| P015/core | 只构造暂停/继续/取消/定位/导出/诊断动作命令；参数白名单与 `requestId` | 幂等/校验/权限/确认令牌/执行/队列/定位/导出；UI 不执行、不重排 |
| P010/P011/P113 | 只显示脱敏后的 `DiagnosticView` 与语言键；导出只拿 `exportRef`；定位/导出提示经 Overlay | 脱敏、日志/事件、脱敏导出、失败 fail-closed；覆盖层绘制与输入捕获 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/page/tasks/
  TasksPage.java TasksTabs.java TasksViewState.java TasksLayout.java TasksInputConsumer.java
  TasksListView.java TasksDetailView.java TasksQueueView.java TasksOverviewView.java
  TasksActions.java DiagnosticsCenterView.java DiagnosticsDetailView.java
src/test/java/com/gtnhrts/rts/ui/page/tasks/
  TasksPageTest.java TasksQueueTest.java TasksActionsTest.java DiagnosticsCenterTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.tasks.lang
```
- 语言键：`rts.ui.tasks.title/tab.tasks/tab.queue/tab.overview/tab.diagnostics`、`action.pause`、`action.resume`、`action.cancel`、`action.locate`、`action.export`、`state.pending`、`state.outcomeUnknown`、`empty.noTasks`、`diag.exportFailed`、`confirm.cancel`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`/语言总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P104–P108/P110–P116 文件；新增依赖、配置键、`PageId`、命令 type 注册、`RTS-*` 码；在页面 import 服务/世界/MC/日志/事件存储。

## 4. 类型与契约
- 只读来源：`UiSnapshot.sections`（P026 装配）中的任务/队列/总览/诊断视图 + P023/P024 只读记录 + P010 `DiagnosticView`；键与记录类型由 P026/P023/P024/P010 定义，本包不重定义/不复制；不读 `TaskService`/执行器/`WorldQuery`/`StoragePort`/`InteractionPort`/日志/事件存储。所需字段（阻塞原因、队列顺序、父子组、进度、导出引用）不在只读视图内 → 停工报 `CONTRACT-GAP`/`BLOCKED`，不直连服务补数据。
- `PageId` 只用 `tasks`；四页签为页内状态，不新增 `queue`/`overview`/`diagnostics` 页；`CommanderPage.page()=tasks`，默认页签"任务"；标题/页签文案走 `ui.tasks.lang`；`InputOwner` 只取 `com.gtnhrts.rts.api.nav.InputOwner`（C03/P003），本包不定义/不复制。
- 命令类型（与 P015 命令表一致；不一致→停工 BLOCKED，不改 P015）：`task.pause`、`task.resume`、`task.cancel`、`task.locate`、`diag.export`；`DiagnosticAction.commandType`/`target` 原样透传；参数只含白名单 `taskId`/`groupId`/`actionId`/`exportRef`/`targetKind`/`targetKey`，不含显示名、坐标、日志原文、聊天、密钥；`origin=PLAYER_UI`；每次意图生成一个 `requestId`；`dryRun` 仅预览类（暂停/继续/取消/定位/导出均为 false）；`confirmToken` 只取首次确认结果，不伪造、不显示、不记日志。
- `TasksViewState`：页签、选中 `taskId`、队列展开组、筛选（状态/阻塞原因/严重度/模块/reasonCode）、滚动、折叠、诊断展开 id、页内返回层；持久化走 P104 `PageStateStore`/`DraftStore`（键 `(scope, world, dimension, page=tasks)` 的 `ui-state`），不写业务 store；不持久化 token/命令参数；重开/重进世界保留界面态、业务由新快照重新核对。
- `TasksActions`：构造 `UiCommand`、检查本地前置（当前任务状态、`pending`、必要确认）、调 `CommanderPageContext.submit`；不乐观改状态、不写视图；`DiagnosticAction.requiresConfirm=true` 先经 `CommanderDialogs` 二次确认；`ok=true` 仅受理，结果以视图修订为准；`pending` 来自 P104 命令跟踪。
- `DiagnosticView` 展示：`titleKey`、`severity`、`reasonCode`（映射为原因文案，不直接当玩家文案）、`fields(labelKey,value,sensitive)`、`actions`、`sensitiveHidden`、`exportRef`；`sensitive=true` 或 `sensitiveHidden=true` 的字段恒显示 `***`，不提供"显示原文/复制原文"；`exportRef` 只作显示/重试引用，不拼文件；不读日志/事件/异常文本当文案。

## 5. 实现规格
- **输入/输出**：本页无自由文本输入（筛选为页签/chips/下拉，无 IME 组合态）；仅处理列表/页签/按钮/树的点击与键盘导航（上下、翻页、Enter/Space），经 P106 命中；`Esc` 只按 P104/P108 逐层退出（先关诊断详情/清页内层→关页），页面不自建全局 Esc/快捷键；滚轮/拖拽滚由 P108/P107 转发；输出仅 `DrawList`、`UiCommand`、经 context 的确认/提示 Overlay、诊断；不抢指针/文本焦点。
- **状态**：视图只读；`snapshot.revision` 变化按稳定 id 更新，保留页签/选中/筛选/折叠/滚动/展开；选中任务消失→清选中或显示"已不可用"占位，不崩溃、不对旧任务发动作（命令由 P015 拒→`RTS-UI-003`）；`pending` 不本地臆造；`ok=true` 不提前显示成功；失败保留当前页/筛选/选中并展示 `messageKey`；`RTS-UI-008` 显示"待核对"，不重放、不自动重试。
- **动作**：暂停/继续仅运行态/暂停态可用；点击只发一次命令，`pending` 时按钮禁用并本地拒发；失败保持原状态+原因。取消为危险动作：先二次确认，确认后带 `confirmToken` 提交；取消确认不发命令，过期/不匹配→`RTS-UI-003` 不改状态；重复确认幂等。定位只发 `task.locate`，不读坐标、不移动玩家/视角/相机、不保证传送；目标缺失/未加载/越界→显示失败或待核对，不自动重试。导出只发 `diag.export`，由 core 诊断脱敏导出；UI 不拼文件、不写盘、不读日志；失败 `RTS-UI-009` 显示"导出失败，本地事件保留"，不显示半成品/未脱敏路径；成功只显示 `exportRef`/提示。`DiagnosticAction` 按 `commandType`/`target` 构造命令，`requiresConfirm` 先确认；未知动作→`RTS-UI-003`；任何动作不直接改任务/队列/诊断状态。
- **筛选/诊断中心**：按严重度/模块/reasonCode/任务过滤，仅取视图字段；诊断详情只读字段与动作；`sensitive` 恒 `***`；不提供"打开日志/原始堆栈/复制原文"；导出走命令；结果用 P011 `messageKey`，缺键回退英文+诊断；不新增诊断事件、不把 `reasonCode` 直接当文案。
- **队列/总览**：队列按 P024 只读顺序展示，父子/组缩进+聚合进度+阻塞原因；不客户端重排/改优先级、不发队列命令；总览只汇总只读视图的计数/阻塞 TopN/自动化状态，缺失聚合显示空态/占位，不直连服务重算；点击总览项只切页签/设为筛选，不发业务命令；不向上取整、不重复计数。
- **布局/缩放**：宽（≥1080）列表+详情双栏、队列树+详情；中（720–1079）列表+可展开详情；窄（<720，含 480×270）单栏：列表→详情/页签内返回，无横向溢出；动作按钮可换行但完整可见、不被截断；长标题/阻塞原因列表省略、详情/诊断内换行；列表仅可见行布局/绘制；虚拟像素、断点/`Viewport` 由 P108/P106，本页不读物理像素、不缓存物理布局；尺寸变化保留页签/选中/滚动/展开；颜色/字号/间距只取 `ThemeStyle`，无硬编码 ARGB。
- **输入优先级/IME/NEI**：本页不注册 `IME_COMPOSING`/`TEXT_FIELD` consumer，不处理组合态；仅注册 `PAGE` owner consumer；优先级 `MODAL > POPUP > OVERLAY > NEI > PAGE > WORLD` 由 P104 路由；NEI 与任务页无交互、零 import/监听/占位；无 NEI 时任务/诊断/导出全可用；NEI 聚焦时本页不抢键、不抢焦点（P116/P108）。
- **错误/无 UI**：`RTS-UI-003` 命令拒绝/未知/过期令牌；`RTS-UI-008` 待核对/超时；`RTS-UI-009` 导出失败且保留本地事件、不落未脱敏文件；`RTS-UI-004` 页态损坏回默认、不覆盖原件、该页只读（P104）；`RTS-UI-002` 页未注册回 `home`（P108）；`RTS-UI-005` 文本/主题缺键回退英文/默认（P011/P105）；`RTS-UI-007` 视口回退（P107）；`RTS-UI-001` 无 UI 由 P107/P114 兜底，本页不加载不运行；不新增 `RTS-*` 码；页面边界异常转 1 条诊断、不拖垮帧；诊断字段不含任务标题/日志/坐标/聊天/命令参数/令牌；文案只取语言键。

## 6. 边界表（10 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 页面试图直读 `TaskService`/日志/事件/世界或改任务状态 | 无访问权；只读视图+`UiCommand`；字段不足→`CONTRACT-GAP`，不直连服务 | `UiBoundaryArchTest`（P107）、`TasksPageTest` |
| 2 | 暂停/继续/取消：`pending` 重复点击、旧结果晚到、失败/超时 | 同 `requestId` 不重发；`ok=true` 不显示成功；失败保持原状态+原因；超时 `RTS-UI-008` 待核对；不自动重试 | `TasksActionsTest` |
| 3 | 取消/`requiresConfirm=true` 动作：取消确认、过期令牌、连续确认 | 不确认不发命令、不取令牌；过期/不匹配 `RTS-UI-003` 不改状态；确认幂等只回调一次 | `TasksActionsTest`、`DiagnosticsCenterTest` |
| 4 | 定位：只发命令；目标缺失/未加载/越界 | 不读坐标、不移动玩家/视角/相机；显示失败/待核对；不重试、不传送 | `TasksActionsTest`、`UiBoundaryArchTest`（P107） |
| 5 | 导出：敏感字段、`sensitiveHidden`、导出失败 | 显示 `***`、无"显示原文"；只经 core 诊断导出命令；失败 `RTS-UI-009`、保留本地事件、不落未脱敏文件；UI 不拼文件/不读日志 | `DiagnosticsCenterTest` |
| 6 | 诊断动作/字段：`requiresConfirm`、隐藏字段、异常文本 | 二次确认后发 `UiCommand`；`***` 强制；不显示堆栈/异常原文/原始日志；未知动作→`RTS-UI-003` | `DiagnosticsCenterTest` |
| 7 | 任务消失、选中过期、快照过旧、队列顺序变化 | 清选中或占位；不对旧任务发动作；保留页签/筛选/滚动；不崩溃 | `TasksPageTest`、`TasksQueueTest` |
| 8 | 关页重开、重进世界、提交中关闭 | 页签/选中/筛选/展开/滚动/草稿保留；业务重新核对；`SUBMITTING` 不重复提交；失败原因保留 | `TasksPageTest` |
| 9 | 480×270/窄窗/缩放/主题/语言/字体缩放切换 | 单栏、无横向溢出、动作不被截断；省略/换行规则；token 替换；页签/选中/滚动保留；不重算业务 | `TasksPageTest` |
| 10 | 无 NEI/NEI 存在；NEI 聚焦按 B/P/K/`Esc`；无 UI | 任务页不依赖/不监听 NEI；NEI 拥有输入时页面不抢键；无 UI 不运行、核心兜底 | `TasksPageTest`、`NeiRoutingTest`/`NeiFallbackTest`（P116）、`UiNoBackendFallbackTest`（P114） |

## 7. 施工步骤
1. 先落 `TasksPage`/`TasksTabs`/`TasksViewState`/`TasksLayout` 与 `CommanderPage` 接线；用 fake 快照与命令端口写 `TasksPageTest`（页签/选中/状态保留/#7/#8/#9）。
2. 落 `TasksListView`/`TasksDetailView`/`TasksQueueView`/`TasksOverviewView`（列表虚拟化、双栏/单栏）；写 `TasksQueueTest`（#1/#7/#8）。
3. 落 `TasksActions`/`DiagnosticsDetailView`/`DiagnosticsCenterView` 与确认/导出/定位路径；写 `TasksActionsTest`、`DiagnosticsCenterTest`（#2–#6）。
4. 落 `ui.tasks.lang` 双语键；跑 `r2Test`/`r2Check`；只读视图缺字段或命令表不匹配→停回报 `CONTRACT-GAP`/`BLOCKED`，不改 P015/P023/P024/P026/P007。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.tasks.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：4 个 tasks 测试绿；`r2Test` 全量在 P108–P116 合入后通过；`r2Check` 绿；`ui.page.tasks` 零 MC/Forge/服务实现/日志/事件 import；**实机未做**（真实任务/诊断数据、定位覆盖层与真实 IME/NEI 并存由 P147 记录）。

## 9. GitHub 交付
- 分支 `pkg/P109-ui-tasks` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add tasks, queue, overview and diagnostics center page`。
- PR 标题 `[P109] 任务/队列/总览/诊断中心页`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：11 源 + 4 测试 + 2 语言片段、C07 U1/U2/U9/U11 映射、命令与参数白名单、确认/待核对/导出失败语义、与 P108/P026/P010/P015/P113 接缝、命令输出、未实机声明；不合并、不 force push。
- 不修改 P108/P026/P010/P015/P107、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段；发现缺口→`CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不写任务/队列/诊断/定位/导出实现；不 import 服务/世界/MC/日志/事件存储；不写业务 store、不改任务/队列/诊断状态；不读取或展示未脱敏字段/异常文本/原始日志；不拼导出文件/不落未脱敏文件；不新增 `PageId`/命令 type/`RTS-*` 码/配置键；不绕开 `CommanderPageContext`/确认弹层/命令出口；不自绘覆盖层/自建捕获；不动玩家/视角；无全局静态/单例；不改冻结 API、构建、CI、旧 UI/旧测试。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`r2Check` 命令与通过/失败数；实机“未做（交 P147）”；偏离（无/列表）；未解决（P026 视图 sections 形状、P023/P024 只读记录字段、P015 命令 type、P113 定位覆盖层、P108 页面注册）；给后继接口：`TasksPage`、`TasksViewState`、命令参数白名单、`ui.tasks.lang` 键、`DiagnosticsCenterView` 只读约定。
