# P112 · 建筑、蓝图、投影、布线与拆建页

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P112 · 建造页（蓝图库、投影/材料、布线、施工/拆建/修复与 MM 只读引导；只读视图与命令） |
| 模块 / 源集 | `ui` / `rtsUi`（页面向：零 MC/Forge import、零蓝图/投影/规划/布线/MM 实现 import；经 P108 容器与 P106 控件渲染） |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-D |
| 实现顺序 / 前置包 | 112 / P079、P087、P089、P097、P108（CSV）；消费 P026 只读视图、P104/P105/P106、P107 命令出口（经 P108）、P113 提示覆盖层 |
| 写集 | 新增 `ui/page/build/**`、4 个无头测试、`ui.build.lang`；不写外壳/宿主/覆盖层/NEI/蓝图/投影/规划/布线/MM 实现 |
| 完成后状态 | `build` 页四页签（蓝图库/投影/布线/施工）与 MM 只读引导可无头验证；只读视图、只发 `UiCommand`；不写 NBT、不调 MM 内部类/网络包、不模拟右键；拆建危险动作二次确认；不新增 PageId、不直连蓝图/投影/规划/布线/MM 实现 |
| 引用不重定义 | `PageId`（只用 `build`）、P108 `CommanderPage/CommanderPageContext/CommanderDialogs`、P104 页态/草稿/命令跟踪、P079 蓝图只读视图、P087 投影/材料只读视图、P089 工单只读视图、P097 布线只读视图、C06 `MmState/MmGuide/MmAcceptance` 只读记录（经 P026 快照）、P007 `UiCommand/UiResult`、`CommandOrigin=PLAYER_UI`；不新建蓝图/投影/布线/MM 类型或错误码，不引用 MM 类型/反射/物品/NBT |

## 1. 四层边界
- **做什么**：`build` 页四页签（蓝图库/投影/布线/施工）与 MM 只读引导面板；只读消费 P079 蓝图模型/捕获规格/锚点/结构角色、P087 投影五态（可放/已匹配/缺料/配置不符/受阻）与材料汇总、P089 工单（阶段/依赖/缺料生产子任务）、P097 布线路由（路径/复用/交叉/拐点/成本）、P026 装配的 MM 只读记录；蓝图选择/捕获请求/删除、投影启停、工单创建/确认/取消/定位、布线预演/应用、拆建与修复单；缺料/受阻/阶段/材料展示；MM 检测/引导/验收只读与降级；页态、筛选、选中、滚动、草稿保留；宽三栏/中单栏/窄单栏。
- **不做什么**：不实现蓝图捕获/变换/投影计算/缺料汇总/工单拆分/布线寻路/拆建/修复/MM 适配（P079/P080/P087/P089/P097/P099–P102/P015/core）；不写 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/蓝图/投影/规划 store；不读方块/世界/NBT/物品/手持物/MM 内部类；不写 NBT、不调 MM 网络包/内部类、不模拟右键、不在 RTS 相机激活时驱动原生输入；不本地换算坐标/变换/阵列/材料/成本/可放性；不执行拆建/放置；不实现外壳/导航/确认弹层/覆盖层绘制/NEI；不新增 `PageId`（四域是 `build` 页内页签）。
- **以什么形式**：`com.gtnhrts.rts.ui.page.build` 的 `BuildPage implements CommanderPage`（`PageId=build`）+ 视图/状态/动作/输入类；四页签共享 `BuildViewState`；只经 `CommanderPageContext` 读快照/页态、发 `UiCommand`、请求确认；无全局静态/单例/ThreadLocal；`Canvas2D` 构建 `DrawList`；不 import MC/业务实现。
- **做到什么程度**：`r2Test` 的 `BlueprintLibraryTest`/`ProjectionWiringTest`/`BuildPlanTest`/`MmGuideTest` 绿；`r2Check` 绿；与 P108 容器、P079/P087/P089/P097 只读视图、P113 施工/提示覆盖层由对应包与 P147 验收；真实蓝图/投影/施工/MM 联调交 P147，本包**未实机**。

## 2. 上下文（只读）
- C07（U1/U2/U3/U4/U8/U9/U10/U12、`RTS-UI-003/004/005/007/008`）、C01（`PLAYER_UI`）、C06（蓝图/投影/规划/布线只读边界；拆建不可撤回只生成修复单；MM 只读/引导/验收、不写 NBT/不调内部类/网络包/不模拟右键/不在 RTS 相机下驱动原生输入）、P007、P079/P087/P089/P097、P026、P104 §4–§5、P105/P106、P108、P107 命令出口（经 P108）、P113 提示覆盖层、P147 实机；不读旧蓝图/建造页源码，不沿用旧类名/静态/硬编码色板。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P079/P087/P089/P097 | 只读蓝图/投影/材料/工单/布线视图；只发选择/捕获/投影/工单/布线命令 | 捕获、变换、投影计算、缺料、工单拆分、寻路与执行；缺字段由视图侧补 |
| P026（MM 只读记录） | 只读展示 `MmState/MmGuide/MmAcceptance` 与降级占位；不写 NBT、不调 MM 内部类/网络包、不读手持物 | 视图装配；P099–P102 负责 MM 探测/引导/验收并只读落盘 |
| P108 外壳 | 实现 `CommanderPage` 并注册；只用 `CommanderPageContext`（快照/页态/提交/确认/Overlay）；页签内返回自管 | 页面容器、页签、焦点、页态/草稿、确认弹层、命令输入、B 入口 |
| P015/core | 只构造蓝图/投影/工单/布线命令与参数白名单、`requestId`、`confirmToken` 只取确认结果 | 幂等/校验/权限/令牌/执行/拆分阶段/施工/拆建/修复；UI 不执行 |
| P113 | 施工/拆建/MM 提示只发布 `Overlay`（经 context/宿主） | 覆盖层绘制与输入捕获；本页不自绘/不自建捕获 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/page/build/
  BuildPage.java BuildTabs.java BuildViewState.java BuildLayout.java BuildInputConsumer.java
  BlueprintLibraryView.java BlueprintDetailView.java ProjectionView.java WiringView.java
  BuildPlanView.java DemolishView.java MmGuideView.java BuildActions.java
src/test/java/com/gtnhrts/rts/ui/page/build/
  BlueprintLibraryTest.java ProjectionWiringTest.java BuildPlanTest.java MmGuideTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.build.lang
```
- 语言键：`rts.ui.build.title/tab.blueprint/tab.projection/tab.wire/tab.build`、`blueprint.empty`、`blueprint.capture`、`blueprint.anchors`、`blueprint.roles`、`projection.placeable`、`projection.matched`、`projection.missing`、`projection.blocked`、`projection.mismatch`、`wire.plan`、`wire.apply`、`wire.corner`、`wire.reuse`、`plan.phase`、`plan.material`、`plan.demolish`、`plan.repair`、`mm.detected`、`mm.unsupported`、`mm.readonly`、`mm.steps`、`mm.confirm`、`state.pending`、`state.outcomeUnknown`、`confirm.build`、`confirm.demolish`、`confirm.wireApply`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`/语言总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P104–P108/P110–P116 文件；新增依赖、配置键、`PageId`、命令 type 注册、`RTS-*` 码；页面 import 蓝图/投影/规划/布线/MM 实现、世界/物品 NBT/日志。

## 4. 类型与契约
- 只读来源：`UiSnapshot.sections` 中 P079 蓝图（蓝图 key/尺寸/锚点/结构角色/捕获规格/不可复制排除说明）、P087 投影（`PLACEABLE/ALREADY_MATCHED/MISSING_MATERIAL/BLOCKED/CONFIG_MISMATCH` 与材料汇总）、P089 工单（阶段/依赖/缺料生产子任务/预留只读）、P097 布线（路径/复用/交叉/拐点/成本/避让）、P026 装配的 MM 只读记录（`MmState/MmGuide/MmAcceptance`）；键、变换、阵列、材料、成本、可放性、阶段归 P079/P087/P089/P097，本包不重定义/不复制/不重算；不读蓝图/投影/规划/布线/MM 实现、世界/方块/NBT/物品/手持物。缺字段 → `CONTRACT-GAP`/`BLOCKED`，不直连实现补数据。
- `PageId` 只用 `build`；蓝图库/投影/布线/施工为页内页签，不新增 `blueprint`/`projection`/`wire`/`plan` 页；`CommanderPage.page()=build`，默认"蓝图库"（或上次页签）；标题/页签文案走 `ui.build.lang`；`InputOwner` 只取 `com.gtnhrts.rts.api.nav.InputOwner`（C03/P003），本包不定义/不复制。
- 命令类型（与 P015/C06 命令表一致；不一致→停工 BLOCKED，不改 P015）：`build.blueprint`（action=select|capture|delete，`blueprintId`/`selectionRef`）、`build.project`（action=start|stop，`blueprintId`/`projectionId`/`anchorRef`）、`build.plan`（action=create|confirm|cancel|locate，`planId`/`blueprintId`/`kind=BUILD|DEMOLISH|REPAIR`/`placementRef`/`phaseId`）、`build.wire`（action=plan|apply|cancel，`wirePlanId`/`routeKey`/`planId`；`plan` 用 `dryRun=true` 只读预演，`apply` 经确认后 `dryRun=false`）；`origin=PLAYER_UI`；每次意图一个 `requestId`；参数只含白名单 id/key/action/kind/phaseId/dryRun/confirmToken，不含坐标/方块清单/NBT/材料明细/玩家名/令牌明文；`confirmToken` 只取首次确认结果，不伪造/不显示/不记日志。
- `BuildViewState`：页签、选中蓝图/投影/工单/布线方案、筛选（蓝图标签/投影状态/工单阶段/缺料）、展开阶段/材料/布线步骤、滚动、MM 引导步骤索引、页内返回层；走 P104 `PageStateStore`/`DraftStore`（键 `(scope, world, dimension, page=build)` 的 `ui-state`）；不存 token/选区/坐标/方块数据；重开/重进世界保留界面态，业务由新快照重新核对。
- `BuildActions`：构造 `UiCommand`、检查本地前置（`pending`、只读可提交性、必要确认）、调 `CommanderPageContext.submit`；不乐观改蓝图/投影/工单/布线/世界；`BUILD` 确认、拆建请求、布线应用先经 `CommanderDialogs` 二次确认；`ok=true` 仅受理，结果以视图修订为准；`pending` 来自 P104 命令跟踪；不直接写规划/任务/世界，不调 P015/服务实现。
- 不新增蓝图/投影/布线/MM 类型；MM 记录只读，不修改 `MmState`/`MmGuide`/`MmAcceptance`，不读手持物、不写 NBT；不 import MM 实现/物品/反射；MM 业务失败码按 C06 视图/`UiResult` 展示，不改义、不新增 `RTS-*` 码。

## 5. 实现规格
- **输入/输出**：无自由文本输入（筛选为页签/chips/下拉）；仅列表/页签/树/按钮点击与键盘导航（上下、翻页、Enter/Space、左右展开折叠），经 P106 命中；`Esc` 只按 P104/P108 逐层退出（先关详情/清页内层→关页），页面不自建全局 Esc/快捷键；滚轮/拖拽由 P108/P107 转发；输出仅 `DrawList`、`UiCommand`、经 context 的确认/提示 Overlay、诊断；不抢指针/文本焦点、不注册 `IME_COMPOSING`/`TEXT_FIELD`。
- **蓝图库**：只读展示名称/尺寸/锚点/结构角色/不可复制排除说明；选中/删除只发 `build.blueprint`；捕获只发 `capture` 并传选区引用，不读方块/NBT、不本地生成蓝图；删除须二次确认；空库/加载中/不可用显示占位，不闪空；稳定 key 保留选中/滚动；未知/失效蓝图→`RTS-UI-003`，清选中/占位；不修改蓝图。
- **投影/材料**：只读展示五态与材料汇总（缺料/配置不符/受阻明细）；只发 `build.project` 启停；不本地计算可放性/缺料/成本；投影刷新按修订键控增量，保留旧视图+陈旧标记，不闪空、不重排；`BLOCKED`/`CONFIG_MISMATCH`/`MISSING_MATERIAL` 按视图与原因码映射，不显示为成功；缺料生产子任务只读展示，不创建任务（由确认后的工单由 core 派生）；不显示/不提交精确坐标与方块清单。
- **布线**：只读展示路径、复用/交叉/拐点/成本与避让结果；`build.wire` 的 `plan` 只读预演（`dryRun=true`），`apply` 须确认后提交；不本地寻路/改路线/重算成本；失败保留方案与选中；`pending` 不重发；不写方块、不执行布线。
- **施工/拆建/修复**：工单只读展示阶段、依赖、缺料生产子任务、预留与进度；创建/确认/取消/定位只发 `build.plan`；`BUILD` 确认前二次确认；`DEMOLISH` 不可撤回，必须明确二次确认，只生成/关联修复单，不承诺回滚、不显示为可撤销；`REPAIR` 只展示修复单与进度；取消确认不发命令、过期令牌 `RTS-UI-003`；`ok=true` 仅受理，待核对不显示成功；失败保留工单/选中/筛选并显示原因；不本地改阶段/进度/队列/世界。
- **MM 只读引导**：仅在只读视图提供检测/工具/锚点/步骤/确认项/验收状态时展示，明确标注"只读引导"；步骤/确认项按只读结果渲染，不写 NBT、不调 MM 内部类/网络包、不模拟右键、不在 RTS 相机激活时驱动原生输入；未检测/非 MM/版本不支持/读取失败显示"未检测/不支持"占位，RTS 原生施工不受影响、无"仅 MM"路径；`MmAcceptance` 未确认为 `FORMED` 前不显示成型；缺只读记录→占位并回执 `CONTRACT-GAP`，不回退直读 MM/物品/NBT。
- **布局/缩放**：宽（≥1080）蓝图列表+详情+材料、投影概览+材料/受阻明细、布线方案+路径/步骤、施工阶段+材料/MM 三栏；中（720–1079）单栏+可展开详情；窄（<720，含 480×270）单栏逐层返回，无横向溢出，动作按钮完整不截断；长名称/原因省略、详情换行；蓝图/材料/路径/阶段列表虚拟化；断点/`Viewport` 由 P108/P106，不读物理像素/不缓存物理布局；尺寸/主题/语言/字体缩放变化保留页签/筛选/选中/展开/滚动/MM 步骤索引；仅重排+换文本+换 token，不重算业务；颜色/字号/间距只取 `ThemeStyle`，无硬编码 ARGB。
- **优先级/NEI**：本页仅注册 `PAGE` owner consumer；优先级 `MODAL > POPUP > OVERLAY > NEI > PAGE > WORLD` 由 P104 路由；零 NEI import/监听/占位；NEI 拥有输入时本页不抢键/焦点；无 NEI 时蓝图/投影/布线/施工/MM 全可用；MM 引导不驱动原生输入、不抢 NEI/键盘。
- **错误/无 UI**：`RTS-UI-003` 命令拒绝/未知 key/过期令牌；`RTS-UI-008` 待核对/超时；`RTS-UI-004` 页态损坏回默认、不覆盖原件（P104）；`RTS-UI-002` 页未注册回 `home`（P108）；`RTS-UI-005` 文本/主题缺键回退英文/默认（P011/P105）；`RTS-UI-007` 视口回退（P107）；蓝图/投影/布线/MM 的业务失败与原因码按 C06 视图/`UiResult` 展示，不新增 `RTS-*` 码、不改 C06 码义；`RTS-UI-001` 无 UI 由 P107/P114 兜底，本页不加载；页面边界异常→1 条诊断、不拖垮帧；诊断字段不含坐标/方块清单/NBT/材料明细/选区/命令参数/令牌；文案只取语言键，异常文本与原因码不当文案。

## 6. 边界表（10 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 页面试图直读蓝图/投影/工单/布线/MM 实现、世界/方块/NBT/手持物或写 NBT | 无访问权；只读视图+`UiCommand`；MM 不写 NBT、不调内部类/网络包、不模拟右键；字段不足→`CONTRACT-GAP` | `MmGuideTest`、`ProjectionWiringTest`、`UiBoundaryArchTest`（P107） |
| 2 | 蓝图库：选中/捕获/删除、捕获传选区引用、取消删除、失效蓝图 | 只发命令、不读方块/NBT、不本地生成；删除二次确认、取消不发命令；失效→`RTS-UI-003` 清选中；空/加载占位不闪空 | `BlueprintLibraryTest` |
| 3 | 投影五态与材料：缺料/配置不符/受阻/刷新中、旧修订晚到 | 只读展示五态与材料；不本地计算；刷新保留旧视图+陈旧标记、不闪空/不重排；旧结果丢弃；不显示为成功 | `ProjectionWiringTest` |
| 4 | 布线：`plan` 预演/`apply`、`pending` 重提、失败、旧结果 | `plan` 以 `dryRun=true` 只读；`apply` 须确认后发；`pending` 不重发；失败保留方案/选中；`ok=true` 不显示成功；不本地寻路/不改路线 | `ProjectionWiringTest` |
| 5 | 施工：创建/确认/取消/定位、`pending`、过期令牌、重复确认 | 确认幂等一次；取消不发命令；过期/不匹配 `RTS-UI-003` 不改状态；超时 `RTS-UI-008` 待核对不重试；不本地改阶段/进度/队列 | `BuildPlanTest` |
| 6 | 拆建：`DEMOLISH` 确认/取消、连续确认、修复单 | 不可撤回须明确二次确认；取消不发命令；只生成/关联修复单、不承诺回滚、不显示可撤销；确认幂等 | `BuildPlanTest` |
| 7 | MM：未检测/非 MM/版本不支持/读取失败/验收未确认；MM 引导步骤 | 显示"未检测/不支持"占位与 RTS 原生施工，无"仅 MM"路径；只读步骤/确认项；不写 NBT/不调内部类/网络包/不模拟右键；未确认不显示 `FORMED` | `MmGuideTest` |
| 8 | 关页重开、重进世界、提交中关闭、快照过旧/选中消失 | 页签/筛选/选中/展开/滚动/MM 步骤保留；业务重新核对；`SUBMITTING`/`pending` 不重发；旧选中清占位、不发旧 key 命令 | `BuildPlanTest` |
| 9 | 480×270/窄窗/缩放/主题/语言/字体缩放切换；缺文本 | 单栏、无横向溢出、动作不截断；省略/换行；token/文本替换；状态保留、不重算业务 | `BlueprintLibraryTest`、`ProjectionWiringTest` |
| 10 | NEI 聚焦按 B/P/K/`Esc`；无 NEI；无 UI；页面 import 业务实现 | NEI 拥有输入时本页不抢键；无 NEI 全可用；无 UI 不加载、核心兜底；ArchUnit/编译阻止业务 import | `MmGuideTest`、`NeiRoutingTest`（P116）、`UiNoBackendFallbackTest`（P114）、`UiBoundaryArchTest`（P107） |
## 7. 施工步骤
1. 落 `BuildPage`/`BuildTabs`/`BuildViewState`/`BuildLayout`/`BuildInputConsumer` 与 `CommanderPage` 接线；用 fake 只读视图/命令端口写 `BlueprintLibraryTest`（#2/#8/#9/#10）。
2. 落 `BlueprintLibraryView`/`BlueprintDetailView`/`ProjectionView`/`WiringView`；写 `ProjectionWiringTest`（#1/#3/#4），刷新/旧结果/预演路径全表驱动。
3. 落 `BuildPlanView`/`DemolishView`/`MmGuideView`/`BuildActions` 与确认/拆建/MM 只读路径；写 `BuildPlanTest`（#5/#6/#8）、`MmGuideTest`（#1/#7/#10）。
4. 落 `ui.build.lang` 双语键；跑 `r2Test`/`r2Check`；只读视图/命令表/MM 只读记录不满足→停回报 `CONTRACT-GAP`/`BLOCKED`，不改 P079/P087/P089/P097/P015/P108/P007。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.build.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：4 个 build 测试绿；`r2Test` 全量在 P108–P116 合入后通过；`r2Check` 绿；`ui.page.build` 零 MC/Forge/蓝图/投影/规划/布线/MM 实现/NEI import；**实机未做**（真实蓝图/投影/施工/MM 数据、3D 全息与提示覆盖层由 P088/P099/P147 记录）。

## 9. GitHub 交付
- 分支 `pkg/P112-ui-build` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add blueprint library, projection, wiring, build and MM guided page`。
- PR 标题 `[P112] 建筑、蓝图、投影、布线与拆建页`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：13 源 + 4 测试 + 2 语言片段、C07 U1/U2/U3/U9/U10/U12 映射、命令与参数白名单、五态/拆建/MM 只读语义、与 P079/P087/P089/P097/P108/P113/P015 接缝、命令输出、未实机声明；不合并、不 force push。
- 不修改 P079/P087/P089/P097/P108/P107/P113/P114、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段；发现缺口→`CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不写蓝图/投影/工单/布线/拆建/修复/MM 实现；不 import 实现/世界/NBT/物品/手持物/MM/MC/日志；不写 NBT、不调 MM 内部类/网络包、不模拟右键、不驱动原生输入；不写规划/任务/世界 store、不本地算可放性/材料/成本；不新增 `PageId`/命令 type/`RTS-*` 码/配置键；不绕开 context/确认弹层/命令出口/NEI；不自绘覆盖层/自建捕获；无全局静态/单例；不改冻结 API、构建、CI、旧 UI/旧测试。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`r2Check` 命令与通过/失败数；实机“未做（交 P147）”；偏离（无/列表）；未解决（P079/P087/P089/P097 只读视图形状、C06 MM 只读记录的所属模块/快照键、P015 命令 type、P108 页面注册、P113 提示/施工覆盖层）；给后继接口：`BuildPage`、`BuildViewState`、`BuildActions` 参数白名单、`MmGuideView` 只读约定、`ui.build.lang` 键。
