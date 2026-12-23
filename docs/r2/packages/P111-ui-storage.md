# P111 · 仓储、工作区、名单与产线页

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P111 · 仓储页（仓储目录、工作区、黑白名单/区域/被动保护、产线绑定与权限；只读视图与命令） |
| 模块 / 源集 | `ui` / `rtsUi`（页面向：零 MC/Forge import、零仓储/策略/队列/产线实现 import；经 P108 页面容器与 P106 控件渲染） |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-D |
| 实现顺序 / 前置包 | 111 / P031、P047、P065、P070、P108（CSV）；消费 P026 只读视图、P104/P105/P106、P107 命令出口（经 P108） |
| 写集 | 新增 `ui/page/storage/**`、4 个无头测试、`ui.storage.lang`；不写外壳/宿主/覆盖层/NEI/业务实现 |
| 完成后状态 | `storage` 页四页签（仓储目录/工作区/名单与区域/产线）可无头验证；只读视图、只发 `UiCommand`；目录状态、工作区、区域/名单/被动保护、权限与产线绑定在无头测试下正确；不新增 PageId、不直连仓储/策略/队列/产线实现 |
| 引用不重定义 | `PageId`（只用 `storage`）、P108 `CommanderPage/CommanderPageContext/CommanderDialogs`、P104 页态/草稿/命令跟踪、P031 仓储目录只读视图、P047 工作区/名单/区域/权限只读视图、P065 队列只读视图、P070 外置 IO 绑定只读视图、P007 `UiCommand/UiResult`、`CommandOrigin=PLAYER_UI`；不新建仓储/策略/权限类型或错误码 |

## 1. 四层边界
- **做什么**：`storage` 页与四页签（仓储目录/工作区/名单与区域/产线）；只读消费 P031 仓储目录、P047 工作区/黑白名单/区域规则/被动保护/权限、P065 队列与产线只读、P070 外置 IO 绑定视图；目录筛选与状态展示、工作区选择/新建/重命名/删除、区域规则与名单编辑（对象键选择、`ALLOW/DENY/PASSIVE`、优先级、启停）、权限状态展示与授予/撤销、产线模式与外部 IO 绑定/解绑；`UNKNOWN`/无权限/待核对展示；页态、筛选、选中、滚动、草稿保留；宽多栏/窄单栏。
- **不做什么**：不实现仓储发现/读取/转移、工作区/名单/区域/权限判定、队列、产线外置 IO 收料（P031/P047/P065/P070/P015/core）；不写 `StoragePort`/`WorldQuery`/`TaskService`/`InteractionPort`/策略/队列/产线 store；不读容器 NBT/物品列表/世界/精确坐标；不读取或推断权限结论（只展示视图字段与命令结果）；不实现外壳/导航/确认弹层/覆盖层绘制/NEI；不新增 `PageId`（四个域是 `storage` 页内页签）。
- **以什么形式**：`com.gtnhrts.rts.ui.page.storage` 的 `StoragePage implements CommanderPage`（`PageId=storage`）+ 视图/状态/动作/输入类；四页签共享 `StorageViewState`；只经 `CommanderPageContext` 读快照/页态、发 `UiCommand`、请求确认；无全局静态/单例/ThreadLocal；`Canvas2D` 构建 `DrawList`；不 import MC/业务实现。
- **做到什么程度**：`r2Test` 的 `StorageCatalogTest`/`StoragePolicyTest`/`StorageLineTest`/`StoragePageTest` 绿；`r2Check` 绿；与 P108 容器、P031/P047/P065/P070 只读视图、P113 提示/定位覆盖层由对应包与 P147 验收；真实目录/权限/产线数据联调交 P147，本包**未实机**。

## 2. 上下文（只读）
- C07（U1/U2/U3/U4/U8/U9/U10/U12、`RTS-UI-003/004/005/007/008`）、C01（`PLAYER_UI`）、C02（仓储/预留只读边界）、C05（产线模式/外置 IO 只读）、P007、P031、P047、P065、P070（只读目录/权限/产线）、P026（只读视图/修订）、P104 §4–§5、P105/P106、P108 `CommanderPage`/`CommanderPageContext`/`CommanderDialogs`、P107 命令出口（经 P108）、P015 命令表、P113 提示/定位覆盖层、P147 实机；不读旧仓储/工作区/名单页源码，不沿用旧类名/硬编码色板/直接服务调用。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P031/P047/P065/P070 | 只读仓储目录、工作区/名单/区域/被动保护/权限、队列、产线与外置 IO 绑定视图；只发仓储域命令 | 发现/读取/权限判定/规则存储/队列/外置 IO 收料；缺字段由视图侧补 |
| P108 外壳 | 实现 `CommanderPage` 并注册；只用 `CommanderPageContext`（快照/页态/提交/确认/Overlay）；页签内返回自管 | 页面容器、页签、焦点、页态/草稿、确认弹层、命令输入、B 入口 |
| P015/core | 只构造工作区/区域/名单/权限/产线绑定命令与参数白名单、`requestId` | 幂等/校验/权限/确认令牌/执行/收料；UI 不执行、不判定权限 |
| P026/P104/P106 | 只读快照/修订、页态/草稿、控件/布局/文本输入 | 视图装配；`ui-state` 持久化；控件与 IME 文本模型 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/page/storage/
  StoragePage.java StorageTabs.java StorageViewState.java StorageLayout.java StorageInputConsumer.java
  StorageCatalogView.java StorageWorkspaceView.java StoragePermissionView.java
  StoragePolicyView.java StorageRegionView.java StorageLineView.java StorageActions.java
src/test/java/com/gtnhrts/rts/ui/page/storage/
  StorageCatalogTest.java StoragePolicyTest.java StorageLineTest.java StoragePageTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.storage.lang
```
- 语言键：`rts.ui.storage.title/tab.catalog/tab.workspace/tab.policy/tab.line`、`catalog.empty`、`catalog.unknown`、`catalog.unavailable`、`workspace.none`、`policy.allow`、`policy.deny`、`policy.passive`、`policy.unknown`、`permission.denied`、`permission.unknown`、`line.mode.proxy`、`line.mode.blackbox`、`line.mode.passive`、`line.unbound`、`action.bind`、`action.unbind`、`action.apply`、`action.delete`、`state.pending`、`state.outcomeUnknown`、`confirm.delete`、`empty.noLines`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`/语言总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P104–P108/P110–P116 文件；新增依赖、配置键、`PageId`、命令 type 注册、`RTS-*` 码；页面 import 仓储/策略/队列/产线实现、世界/物品 NBT/日志。

## 4. 类型与契约
- 只读来源：`UiSnapshot.sections` 中由 P026 装配、P031/P047/P065/P070 暴露的只读视图（目录条目含来源/范围/置信度/可用性/只读标志；工作区与权限；名单/区域规则/被动保护；队列摘要；产线模式与 `ExternalIoBinding` 只读）；键与记录类型以 P031/P047/P065/P070/P026 落盘为准，本包不重定义/不复制/不重算；不读 `StoragePort`/仓储实现/`WorldQuery`/`TaskService`/`InteractionPort`。所需字段（权限结论、区域规则、外置 IO 绑定、可用性/置信度）不在只读视图内 → 停工报 `CONTRACT-GAP`/`BLOCKED`，不直连实现补数据。
- `PageId` 只用 `storage`；仓储目录/工作区/名单与区域/产线为页内页签，不新增 `workspace`/`policy`/`line` 页；`CommanderPage.page()=storage`，默认"仓储目录"（或上次页签）；标题/页签文案走 `ui.storage.lang`；`InputOwner` 只取 `com.gtnhrts.rts.api.nav.InputOwner`（C03/P003），本包不定义/不复制。
- 命令类型（与 P015/C02/C05 命令表一致；不一致→停工 BLOCKED，不改 P015）：`storage.workspace`（action=select|create|rename|delete，`workspaceId`/`name`）、`storage.region`（action=create|update|delete|enable|disable，`regionId`/`rule`/`priority`/`listMode`）、`storage.list`（action=add|remove|clear，`listId`/`targetKind`/`targetKey`）、`storage.permission`（action=grant|revoke，`workspaceId`/`subject`/`permissionKey`）、`storage.line`（action=bind|unbind|mode，`lineId`/`endpointId`/`containerRef`/`mode=PROXY|BLACK_BOX|PASSIVE`）；`origin=PLAYER_UI`；每次意图一个 `requestId`；参数只含白名单 id/key/action/mode/priority，不含坐标、NBT、物品列表、玩家名、令牌、权限判定结果；`confirmToken` 只取首次确认结果，`dryRun=false`。
- 区域几何不由本页读写：区域只按 `regionId` 引用，规则几何/选区由 C03 选区工具与 P047 维护；本页不显示/不提交精确坐标；需要选区时只发对应 `storage.region` 动作或提示走选区流程，不读取世界。
- `StorageViewState`：页签、选中仓储/工作区/区域/产线、筛选（来源/可用性/置信度/权限/模式）、折叠、滚动、编辑草稿（重命名、名单目标、优先级）、页内返回层；走 P104 `PageStateStore`/`DraftStore`（键 `(scope, world, dimension, page=storage)` 的 `ui-state`）；不存 token/权限结论/敏感参数；重开/重进世界保留界面态，业务由新快照重新核对。
- `StorageActions`：构造 `UiCommand`、检查本地前置（`pending`、只读可用性、危险动作确认）、调 `CommanderPageContext.submit`；不乐观改工作区/名单/区域/权限/绑定；删除工作区、清空名单、删除区域、解绑产线先经 `CommanderDialogs` 二次确认；`ok=true` 仅受理，结果以视图修订为准；`pending` 来自 P104 命令跟踪；不直接写策略/队列/产线/权限 store。

## 5. 实现规格
- **输入/输出**：过滤/搜索框、工作区重命名、名单目标键输入为 `TEXT_FIELD` consumer（P106 `TextInputModel`）；其余为鼠标+键盘的列表/页签/按钮（上下、翻页、Enter/Space）；所有事件由 P104 路由；`keyCode==0` 字符只一次；组合态 `Enter` 只上屏/确认候选，不提交重命名/不新增名单/不触发策略动作；下一次非组合 `Enter` 只触发当前焦点动作一次；`Esc` 顺序=清组合→清输入焦点/关详情→页内层→关页（本页只处理 `PAGE` 层）；输入框聚焦时 B/P/K 是字符；`Tab` 当前层循环；输出仅 `DrawList`、`UiCommand`、经 context 的确认/提示 Overlay、诊断；不抢指针/文本焦点。
- **只读视图（目录/工作区）**：目录只读展示来源、范围、可用性、置信度、只读标志；`UNKNOWN`/`UNAVAILABLE`/`MISSING_MOD` 显示占位与原因码映射，不当空、不当 0、不推断；工作区列表/当前项/权限摘要只读展示；未知/无权限工作区不展示内部内容，仅显示占位；选中项消失→清选中/占位，不对旧 id 发命令（由 P015 拒→`RTS-UI-003`）。
- **名单/区域/被动保护**：只读展示规则列表（`ALLOW`/`DENY`/`PASSIVE`、优先级、启停、命中目标键）；编辑只改本地草稿，应用时发 `storage.region`/`storage.list`；区域几何只按 `regionId` 引用，不显示/提交坐标；`PASSIVE` 明确标注"不预测、不作为可用库存"；冲突优先级以视图为准，不本地重排/判优；保存失败保留草稿并显示原因；取消不改业务。
- **权限**：只展示视图给出的权限状态（允许/拒绝/未知）与来源；不本地判定、不因缺失字段默认允许；无权限动作禁用/隐藏并给出原因占位；命令被拒 `RTS-UI-003` 就地提示；权限授予/撤销仅发 `storage.permission`，`pending` 不重发、不乐观改；不显示/不提交令牌与玩家身份细节；`UNKNOWN` 权限不作"有权限"处理。
- **产线**：只读展示产线模式（`PROXY`/`BLACK_BOX`/`PASSIVE`）、队列摘要、外置 IO 绑定（端点/容器引用/基线状态）；`PASSIVE` 只读不预测；绑定/解绑/切模式只发 `storage.line`，`pending` 时禁用并本地拒发；输出箱满/未收齐/未知按视图状态展示，不本地判断收料；不写队列、不改优先级、不触发收料；队列展示不提供编辑按钮（编辑归配方/任务页命令）。
- **布局/缩放**：宽（≥1080）目录/工作区+详情、名单列表+规则/权限侧栏、产线列表+绑定详情；中（720–1079）单栏+可展开详情；窄（<720，含 480×270）单栏逐层返回，无横向溢出，动作按钮完整不截断；长名称/原因/目标键省略、详情换行；列表/规则虚拟化；断点/`Viewport` 由 P108/P106，不读物理像素/不缓存物理布局；尺寸/主题/语言/字体缩放变化保留页签/筛选/选中/草稿/滚动；仅重排+换文本+换 token，不重算业务、不重发查询；颜色/字号/间距只取 `ThemeStyle`，无硬编码 ARGB。
- **优先级/IME/NEI**：本页输入框聚焦时为 `TEXT_FIELD`，优先级 `IME_COMPOSING > TEXT_FIELD > MODAL > POPUP > OVERLAY > NEI > PAGE > WORLD` 由 P104 路由；本页不注册 `IME_COMPOSING`；NEI 与仓储页无交互、零 import/监听/占位；NEI 拥有输入时本页不抢键/焦点；无 NEI 时仓储/工作区/名单/产线全可用。
- **错误/无 UI**：`RTS-UI-003` 命令拒绝/未知/越权/过期令牌；`RTS-UI-008` 待核对/超时；`RTS-UI-004` 页态损坏回默认、不覆盖原件、该页只读（P104）；`RTS-UI-002` 页未注册回 `home`（P108）；`RTS-UI-005` 文本/主题缺键回退英文/默认（P011/P105）；`RTS-UI-007` 视口回退（P107）；`RTS-MOD-010` 仅在页面/命令由扩展贡献且冲突时由 P114 发，本页内置页不触发；`RTS-UI-001` 无 UI 由 P107/P114 兜底，本页不加载；不新增 `RTS-*` 码；页面边界异常转 1 条诊断、不拖垮帧；诊断字段不含坐标/NBT/物品列表/玩家名/命令参数/令牌；文案只取语言键，异常文本与 `reasonCode` 不当玩家文案。

## 6. 边界表（10 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 页面试图直读 `StoragePort`/策略/队列/产线实现、世界或容器 NBT | 无访问权；只读视图+`UiCommand`；字段不足→`CONTRACT-GAP`，不直连实现 | `StoragePageTest`、`UiBoundaryArchTest`（P107） |
| 2 | 仓储 `UNKNOWN`/`UNAVAILABLE`/缺模组/无权限 | 显示占位与原因码映射；不当空/不当 0、不推断可用性、不默认有权限 | `StorageCatalogTest` |
| 3 | 工作区选择/新建/重命名/删除：`pending` 重提、旧结果、失败/超时、删除取消 | 不重发；`ok=true` 不显示成功；删除须二次确认、取消不发命令；失败保留草稿/原状态；`RTS-UI-008` 待核对不重试 | `StoragePageTest`、`StoragePolicyTest` |
| 4 | 区域/名单编辑：冲突优先级、`PASSIVE`、目标键不存在、保存失败、取消 | 不本地判优/重排；`PASSIVE` 标注不预测；失败保留草稿+原因；取消不改业务；未知目标→`RTS-UI-003` | `StoragePolicyTest` |
| 5 | 权限：无权限/`UNKNOWN`、授予/撤销 `pending`、越权提交 | 无权限禁用/隐藏并给原因；`UNKNOWN` 不作有权限；不本地判定；命令拒绝 `RTS-UI-003`、不改状态 | `StoragePolicyTest` |
| 6 | 产线：`PROXY`/`BLACK_BOX`/`PASSIVE`、绑定/解绑/切模式、输出箱满/未知 | 只读展示与绑定详情；不发收料/不改队列；`pending` 不重发；失败保留原绑定；不预测 `PASSIVE` | `StorageLineTest` |
| 7 | 区域几何/精确坐标、容器物品/NBT、玩家名尝试进入页面或命令 | 页面不显示/不提交坐标与 NBT；只按 id/key 引用；诊断不带坐标/NBT/玩家名 | `StoragePageTest`、`UiBoundaryArchTest`（P107） |
| 8 | 关页重开、重进世界、提交中关闭、快照过旧/选中消失 | 页签/筛选/选中/折叠/草稿/滚动保留；业务重新核对；`SUBMITTING`/`pending` 不重发；旧选中清占位、不发旧 id 命令 | `StoragePageTest` |
| 9 | 480×270/窄窗/缩放/主题/语言/字体缩放切换；缺文本 | 单栏、无横向溢出、动作不截断；省略/换行；token/文本替换；状态保留、不重算业务 | `StoragePageTest` |
| 10 | 输入框聚焦按 B/P/K、组合态 `Enter`、NEI 聚焦、无 UI | 字符进输入框不触发快捷键；组合态 `Enter` 只上屏、下一次非组合 `Enter` 才提交一次；NEI 不抢；无 UI 不加载、核心兜底 | `StoragePageTest`、`ImeHostBridgeTest`（P107）、`NeiRoutingTest`（P116）、`UiNoBackendFallbackTest`（P114） |

## 7. 施工步骤
1. 落 `StoragePage`/`StorageTabs`/`StorageViewState`/`StorageLayout`/`StorageInputConsumer` 与 `CommanderPage` 接线；用 fake 只读视图/命令端口写 `StoragePageTest`（#2/#8/#9/#10）。
2. 落 `StorageCatalogView`/`StorageWorkspaceView`/`StoragePermissionView`；写 `StorageCatalogTest`（#1/#2/#5）并覆盖工作区路径（#3）。
3. 落 `StoragePolicyView`/`StorageRegionView`/`StorageLineView`/`StorageActions` 与确认/绑定/模式路径；写 `StoragePolicyTest`、`StorageLineTest`（#4–#6）。
4. 落 `ui.storage.lang` 双语键；跑 `r2Test`/`r2Check`；只读视图/权限字段/命令表不满足→停回报 `CONTRACT-GAP`/`BLOCKED`，不改 P031/P047/P065/P070/P015/P108/P007。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.storage.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：4 个 storage 测试绿；`r2Test` 全量在 P108–P116 合入后通过；`r2Check` 绿；`ui.page.storage` 零 MC/Forge/仓储/策略/队列/产线实现 import；**实机未做**（真实目录/权限/产线数据、选区与提示覆盖层由 P147 记录）。

## 9. GitHub 交付
- 分支 `pkg/P111-ui-storage` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add storage catalog, workspace, policy and line page`。
- PR 标题 `[P111] 仓储、工作区、名单与产线页`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：12 源 + 4 测试 + 2 语言片段、C07 U1/U2/U3/U4/U8/U9/U10/U12 映射、命令与参数白名单、权限/`UNKNOWN`/`PASSIVE` 语义、与 P031/P047/P065/P070/P108/P015/P113/P114 接缝、命令输出、未实机声明；不合并、不 force push。
- 不修改 P031/P047/P065/P070/P108/P107/P113/P114、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段；发现缺口→`CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不写仓储/策略/队列/产线/权限实现；不 import 实现/世界/NBT/MC/日志；不写业务 store；不本地判权限/优先级/可用性；不展示/提交精确坐标；不新增 `PageId`/命令 type/`RTS-*` 码/配置键；不绕开 `CommanderPageContext`/确认弹层/命令出口/IME/NEI；不自绘覆盖层/自建捕获；无全局静态/单例；不改冻结 API、构建、CI、旧 UI/旧测试。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`r2Check` 命令与通过/失败数；实机“未做（交 P147）”；偏离（无/列表）；未解决（P031/P047/P065/P070 只读视图形状、P015 命令 type、P108 页面注册、P113 提示/定位覆盖层、P114 页面/命令贡献）；给后继接口：`StoragePage`、`StorageViewState`、`StorageActions` 参数白名单、`ui.storage.lang` 键、只读视图约定。
