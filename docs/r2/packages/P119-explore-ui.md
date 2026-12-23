# P119 · 探索/矿脉地图标记、路线与扫描页

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P119 · 探索/矿脉地图标记、路线与扫描页 |
| 模块 / 源集 | 可选 `exploration.ui`（默认关）；UI 贡献在 `rtsAddons` 的 `addons/exploration/ui`，纯视图模型与页面逻辑分层；测试 `rtsPureTest` + `r2Test` |
| 重要度 / 波次 / 并行组 | P2 / W6 / W6-B |
| 顺序 / 前置 | 顺序 119；前置 P026（事件/视图）、P107（UI 宿主/投影/输入）、P114（页面/覆盖层/命令贡献）、P117（调查数据/扫描）；契约 C07/C03/C01；不依赖 P120 |
| 后继影响 | 只读展示 P117 的实测/推断与 P120 经 P117 落盘的预测；不写 P117/P118/P120/P144 或其它包 |
| 写集 | 仅 §3；无自有持久数据；页面态归 P107/P114 的 `ui-state`，调查/扫描数据归 P117，预测数据归 P120→P117 |
| 完成后仓库状态 | 默认关；启用后经 P114 贡献地图/扫描页；地图标记、路线、雷达与扫描结果只读展示；预测与实测分层；命令单入口；无种子输入/泄漏；不启动扫描循环或自动行动 |
| 契约引用 | C07 §2–§5/§7（只读页面、单一输入 owner、覆盖层、命令、无静态、诊断与语言）；C03 §4/§6（输入让出、玩家控制）；C01 §3（命令幂等、结果语义） |
## 1. 四层边界
- **做什么**：给地图/探索页增加只读的矿脉/油田/样本标记、证据分层图例、扫描覆盖雷达、已提供路线/路线预览、扫描请求与结果页；按当前 scope/dim 过滤、显示 stale/partial/unknown；经 P114 贡献页面/覆盖层/命令入口。
- **不做什么**：不读世界/区块、不扫描/强制加载、不写 `SurveyStore`/`DataStore`、不预测/读种子、不寻路/判定安全、不创建挖矿任务/自动移动、不渲染底层地图/投影（归 P107/P113）、不注册按键/输入监听/NEI 监听、不自定义第二套 UI/命令/诊断/语言、不做团队/服务端/协作导出。
- **以什么形式**：`addons/exploration/ui` 内纯 Java 视图模型、过滤/排序/分层/状态推导与页面贡献；页面只读不可变 `ExplorationViewModel` 与 `UiState`，只发 `UiCommand`；世界/扫描/路线读取经只读 `ExplorationViewSource`；动作经 `CommandBus`；屏幕像素只经 P107 `MapProjection`，不在页面算投影。
- **做到什么程度**：预测/实测/推断/耗尽不混层、不混计数、不混样式；未加载/未扫描≠空；部分扫描不报完成；页面无业务写、无全局静态/缓存、无直接输入处理；无头 fake 单测与约定测试通过；实机渲染/NEI/IME/大地图性能按“未实机+步骤”交付。
## 2. 上下文与接口（只读）
- **P026/P107/P114**：只读订阅视图修订/`UiState`；页面、搜索/覆盖层、命令贡献走 P114 扩展点；`UiCommand` 经 `CommandBus`，`requestId` 幂等，`UiResult.ok` 只表示受理，`pending` 后按视图完成；输入/IME/NEI/缩放/Esc 由 P107 单一路由，页面不抢键。
- **P117**：`SurveyStore.snapshot`/`OreVision`/`ScanResult` 为唯一调查事实；`MEASURED`/`INFERRED`/`PREDICTED`/`DEPLETED`/`UNKNOWN` 原样保留；`observedAtTick/worldRevision` 用于 stale；未加载、预算耗尽、跳过在 `ScanResult` 中显式显示，不当成“无矿”。
- **P120 经 P117**：预测只作为 `PREDICTED` 记录进入只读视图，来源/模型版本不含种子；P119 不直接 import P120、不接收种子、不把预测提升/合并为实测或推断；预测层开关仅影响展示。
- **路线/扫描接缝**：路线（含可通行/预览状态）与扫描进度由 `ExplorationViewSource`/`ExplorationActions` 的只读/命令端口提供，实际寻路由 P039、扫描与落盘由 P117、任务由 P118/P018；端口或命令 handler 未落盘时置 `UNAVAILABLE` 并报 `BLOCKED`，不在页面内实现扫描/寻路/写库。
- **模块与输入/失败**：未启用不注册任何页面/覆盖层/命令；启用后若 P114 扩展点、P107 宿主、P026 视图或 `CommandBus` 缺失，标记不可用并报诊断；无 UI 时核心急停/暂停仍由 P107/P019 兜底，本包不拦截。
## 3. 精确写集
```text
src/rtsAddons/java/com/gtnhrts/rts/addons/exploration/ui/
  package-info.java  ExplorationUiModule.java  ExplorationPageModel.java  ExplorationViewModel.java
  MapMarker.java  MarkerLayer.java  EvidenceFilter.java  RadarView.java  ExplorationRoute.java  RoutePreview.java
  ScanPanelView.java  ScanStatus.java  ExplorationViewSource.java  ExplorationActions.java  ExplorationUiKeys.java
  ExplorationMapPage.java  ExplorationScanPage.java  ExplorationOverlayContribution.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/exploration/ui/
  ExplorationViewModelTest.java  PredictionSeparationTest.java  RadarAndRouteTest.java  ScanPanelStateTest.java  fakes/
src/test/java/com/gtnhrts/rts/addons/exploration/ui/ExplorationUiContributionTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/exploration.ui.lang
```
- 只新增上列文件；同目录只允许同族小类型/端口。禁止修改：`build.gradle.kts`、`src/rtsApi/**`、P026/P107/P113/P114/P117/P120 文件、`rtsUiCore`/`rtsUiKit`/`rtsUi`/`main`/旧代码、其它源集、共享语言/配置、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.rts.addons.exploration.ui`）
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `ExplorationViewModel` | `scopeKey, dimension, worldRevision, surveyRevision, observedAtTick, markers, radar, routes, scan, stale, partial, unavailableReason` | 不可变只读快照；同一输入确定；`stale` 因世界/视图修订变化或数据过旧；`partial` 因扫描未覆盖；不把旧数据当当前；不保存可变世界引用 |
| `MapMarker` | `markerId, layer, kind, pos/bounds, labelKey, grade, samples, observedAtTick, source, actionability` | `markerId` 稳定；`layer∈{MEASURED,INFERRED,PREDICTED,DEPLETED}` 只由证据等级与来源决定；预测/推断/实测永不合并；`actionability=DISPLAY_ONLY|PREVIEW_ONLY`，预测不可作实测目标 |
| `MarkerLayer` / `EvidenceFilter` | 层默认：实测/推断/耗尽开，预测关；`visibleLayers`、`selectedMarkerId` | 按层独立计数、图例、样式与 z 序；预测即使开启也在独立层，不使用实测颜色/图标/计数；过滤只影响展示不改数据；无随机 |
| `RadarView` | `center, radius, scannedKnown, unscanned, unloaded, measuredCount, inferredCount, predictedExcluded, stale, partial` | 覆盖/扫描进度环；仅实测/推断参与覆盖与计数；预测不扩展覆盖；“无信号”仅在已知扫描覆盖为空时显示；未加载/未扫描为斜线/未知 |
| `ExplorationRoute` / `RoutePreview` | `routeId, revision, worldRevision, walkability∈{CONFIRMED,UNKNOWN}, nodes, labelKey, previewOnly` | 路线由只读源/命令结果提供；`UNKNOWN` 标“未核实/示意”，永不显示为可安全通行或自动执行；无路线时不画假直线；预测终点仅 `previewOnly`；不生成/不寻路 |
| `ScanPanelView` / `ScanStatus` | `requestId, status∈{IDLE,RUNNING,PARTIAL,DONE,FAILED,UNAVAILABLE}, scope, dimension, box, maxBlocks, hits, skipped, unloaded, budgetExhausted, resultMarkerIds, messageKey, observedAtTick` | 只映射 P117 扫描事实；`PARTIAL/预算耗尽/跳过/未加载` 显式展示；`DONE` 必须完整覆盖；`ok` 受理不等于完成；失败/不可用给稳定原因，不伪造结果 |
| `ExplorationViewSource` / `ExplorationActions` / `ExplorationUiKeys` | `read(viewKey)`；`submit(commandType,args)`（经 CommandBus） | 源只读；动作只封装 `UiCommand`；键为 `rts.exploration.ui.*` 常量，全部双语言同键；缺失/异常返回不可用/诊断，不编造数据；不直接调用 P117 写方法或扫描器 |
| `ExplorationUiModule` / 页面/覆盖层贡献 | 模块 id `exploration.ui`，默认关；`PageId("rts.exploration.ui.map")`、`PageId("rts.exploration.ui.scan")`；覆盖层 `MAP_REGION/MAP_MARKER/MAP_LABEL/MAP_PATH` | 只经 P114 贡献点+`RtsContext` 注册；未启用零注册；页面只读视图+`UiCommand`；地图/覆盖层数据只经 `MapProjection`；无静态缓存/定时器/后台线程 |
## 5. 实现规格
- **视图装配**：按 `(scopeKey, dimension, worldRevision, surveyRevision, filter, selected)` 构建不可变视图；实例内有界缓存，修订变化即重建；跨世界/维度清空选择与路线预览；不跨维拼接；标记按层、`grade`、`(y,z,x)`、`markerId` 稳定排序；超过上限（`maxMarkersPerLayer=256`）按区域聚合/截断并明示数量，不丢证据来源、不报假总数。
- **分层与样式**：`MEASURED` 实线/实心+“实测”；`INFERRED` 虚线+“推断”；`PREDICTED` 点线/半透明+“预测（未实测）”；`DEPLETED` 灰叉+“已耗尽/待复查”；`UNKNOWN` 只显示为未知。预测带模型/来源标记、不可用实测操作；同坐标多记录并存，不互相覆盖；计数、图例、雷达、扫描结果各自分层。
- **雷达**：只从已加载/已扫描事实与 P117 覆盖推导；中心/半径来自玩家或选定点（经只读源），超过 `maxRadarRadius=64` 需由扫描方分块，页面不自行扩圈；`unscanned` 与 `unloaded`、`scannedEmpty` 分离；`partial` 置横幅；不在渲染循环查询世界/修改数据；动画仅宿主节流。
- **路线**：只绘制 `ExplorationViewSource`/命令结果给出的节点；`walkability=UNKNOWN` 或 `previewOnly` 用不同线型并标“示意/未核实”；无路线不画直达线、不估算可通行；预测点路线/按钮禁用或仅预览；不创建任务、不启动寻路、不自动走；选择/预览在 `ui-state`，不写调查数据。
- **扫描页**：表单参数受 `ScanRequest` 约束；提交产生 `requestId`，`pending` 时禁用重复提交；进度/结果来自只读源，`ok+accepted` 不得显示“完成”；`PARTIAL/DONE/FAILED` 用状态机与原因映射；重试使用新 `requestId` 且先重读；无自动重试、无轮询写、无强制加载；`cancel` 若 P117 不支持则不提供假取消。
- **输入/宿主/失败**：页面不接受原始键鼠/IME；输入 owner/让出/焦点由 P107 与 C03 控制；渲染/回调异常在边界转诊断并显示错误占位，不拖垮帧；无 NEI 时页面仍可用；无 UI/禁用时零注册且无副作用；不写日志/导出/协作包；诊断仅 `scope?` 计数、层数、命令结果码，不含精确坐标/种子/玩家名。
## 6. 算法预置
- **分层判定**：证据等级+来源决定层，不接受 UI 重新评级；`PREDICTED` 只能来自 P117 的预测记录，不能由扫描/位置/玩家标注升级；`DEPLETED` 不当实测矿点；同点冲突保留所有层并优先显示实测，预测数量单列。
- **预测隔离**：默认 `visibleLayers` 不含 `PREDICTED`；开启后仅独立层/独立计数/独立图例/雷达外；预测不参与“已探明/可挖/路线安全”判断；关闭/切换不触发扫描或数据变更；不显示种子值/模型输入，只显示经 P117 提供的模型版本/来源。
- **雷达覆盖**：已知覆盖=当前 scope/dim 的扫描区域∩已加载；`scannedEmpty` 须有完整成功扫描结果；`unscanned` 无扫描覆盖；`unloaded` 非空；`PARTIAL` 时覆盖只算成功段；预测层不改变覆盖；半径超限分块，预算耗尽显式显示。
- **扫描状态机**：`IDLE→RUNNING→PARTIAL|DONE|FAILED`；`UNAVAILABLE` 用于无命令/无源；`PARTIAL` 不得升为 `DONE`；`DONE` 必须 `budgetExhausted=false` 且无未处理未加载；超时/未知结果保持 `RUNNING` 直到命令结果/视图核对，超时后标待核对，不重放旧请求。
- **路线呈现**：节点按世界坐标经 `MapProjection` 投影；越界/不可投影节点断开线段并标“不可投影”，不夹到屏边误导；线段只表示已提供路线；折线长度仅作显示单位；`UNKNOWN` 和 `previewOnly` 用稳定虚线+文案，不写成功率/耗时/时限。
- **聚合/性能**：每层 `maxMarkersPerLayer=256`、每页标记总上限 `512`；超限按 2×2 区域桶聚合并在标签标数量/层，不跨层合并；聚合仅改变展示，不改数据；达到上限保留实测优先、预测最后；构建 O(n log n)，无每帧世界读取。
## 7. 边界表（9 条）
| # | 输入/触发 | 期望行为 |
|---:|---|---|
| 1 | 仅有 `PREDICTED` 矿点、预测层默认关 | 不显示为实测/推断；开启后仅在独立预测层与计数中出现，图例/雷达/路线操作均标“预测（未实测）” |
| 2 | 实测与预测同位置/同矿种 | 两条独立记录并保留；实测可见且不被覆盖；计数、层、雷达覆盖不合并；预测不能单凭位置变实测 |
| 3 | 雷达范围含未扫描区块/未加载区块/扫描部分成功 | 分别显示未扫描/未加载/部分；不显示“无矿”；不扩展覆盖；不触发扫描/加载 |
| 4 | 扫描预算耗尽、超时、被拒或返回 `PARTIAL` | 保持 `PARTIAL`/`FAILED`/待核对，显示原因；不显示完成、不自动重试、不重放旧 `requestId`；重试需新请求 |
| 5 | 世界/调查修订变化，旧标记/旧路线仍在缓存 | 置 stale 并重建；旧数据不冒充当期结果；切换 scope/维度清空选择和预览；不串世界/维度 |
| 6 | 路线缺失、`UNKNOWN` 或终点为预测矿点 | 无路线不画假直线；`UNKNOWN`/预览用“未核实/示意”线型；禁用“开始/执行”类动作；不自动寻路/移动 |
| 7 | 页面内按 Esc、开 NEI/搜索/IME 组合、缩放/拖拽/失焦 | P107 单一输入 owner 与让出流程接管；页面不抢键/不触发按钮；捕获与滚动状态由宿主清理；不改变调查/任务 |
| 8 | 标记/路线/扫描结果为空或异常、渲染回调抛异常 | 显示空态/错误占位+诊断（计数/层/结果码），不崩溃、不伪造数据、不显示“已完成”；无 UI 时核心兜底不受影响 |
| 9 | 模块禁用/重启用、无 P114 页面接缝、P117/P120 预测源缺失 | 禁用零注册、无后台/定时器；预测源缺失不影响实测/推断；重启用不自动扫描/不自动重载旧视图；缺接缝报 `BLOCKED`，不另建页面/命令/存储 |
## 8. 施工步骤
1. 核对 P026 视图修订、P107 `MapProjection`/页面宿主、P114 页面/覆盖层/命令贡献、P117 只读查询与扫描命令接缝；缺任一项写 `BLOCKED`，不私建 UI/命令/数据通道。
2. 写 `MapMarker`/`MarkerLayer`/`EvidenceFilter`/`RadarView`/`ExplorationRoute`/`RoutePreview`/`ScanPanelView`/`ScanStatus` 与 `ExplorationViewModel`，先锁定分层、stale/partial 与不可变语义。
3. 写 `ExplorationPageModel`/`ExplorationUiKeys`/`ExplorationViewSource`/`ExplorationActions`，实现过滤、排序、聚合、扫描状态映射与命令封装；确认页面不 import 世界/库存/任务/交互实现。
4. 写 `ExplorationMapPage`/`ExplorationScanPage`/`ExplorationOverlayContribution`/`ExplorationUiModule`，只经 P114 注册、只发 `UiCommand`、只经 `MapProjection` 投影；补 fake 源与依赖缺口诊断。
5. 写 §7 九行与预测隔离/扫描状态/路线预览/雷达覆盖测试，跑 §9；实机渲染/NEI/IME/大数据量未做项与步骤写入 PR；不以无头测试冒充实机。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAddonsJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.exploration.ui.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.exploration.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望 `BUILD SUCCESSFUL`、测试 0 failed；fake 视图源覆盖 §7 九行、预测隔离、雷达覆盖、部分扫描、路线 `UNKNOWN`/缺失、无源/禁用。静态检查页面/视图不 import `net.minecraft`、`WorldQuery`、`InteractionPort`、`StorageProvider`、`TaskService`、P117 实现、P120、旧代码；不出现 `seed` 输入/读取与可变 `static`。**实机：未做**；在 GTNH 客户端逐项验证地图标记/图例/预测切换、雷达覆盖、路线线型、扫描页部分/失败、NEI/IME 让出、缩放缩放与 500+ 标记；记录实例/版本/存档/截图/日志到 PR。
## 10. GitHub 交付
- 分支 `pkg/P119-explore-ui`（从含 P026/P107/P114/P117 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-explore-ui): add layered map markers, radar, routes and scan page`、`test(r2-explore-ui): cover prediction separation, partial scans and route fallback`；不合并、不 force push。
- PR 标题 `[P119] 探索/矿脉地图标记、路线与扫描页`；标签 `r2` `wave-6` `priority-p2` `module-addons`；里程碑 `R2 W6`。
- 正文按 `04` §5.2：写集；只读/分层/雷达/路线/扫描状态规则；与 P026/P107/P114/P117/P120 接缝；§7 测试证据与命令输出；实机未做+步骤；偏离/未解决/`BLOCKED`。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；测试通过数；实机未做及步骤；偏离；`NEED_SHARED_CHANGE` 仅当页面/命令/投影/视图/扫描接缝或 P117 预测读取不足时上报。
## 11. 红线与回执
- 红线：只写 §3；不改 `rtsApi`/P107/P114/P117/P120/UI 核心/`main`/build/CI/旧代码；页面不读世界/库存/任务、不写调查/预测/文件、不扫描/寻路/挖矿；预测不冒充实测、不混计数、不促成行动；未加载/未扫描不报空/完成；不抢输入、不另造命令/键位/覆盖层/渲染投影；不做团队/服务端/种子输入/协作导出；不写悬置项、并列备选或时限承诺。
- 回执：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；命令/通过数；实机未做+步骤；偏离；`BLOCKED` 条件：P114 无页面/覆盖层/命令接缝、P107 无投影/页面宿主、P117 无只读快照/扫描进度、P026 无修订订阅、P015 命令处理器未注册；`NEED_SHARED_CHANGE` 只报告，不自行扩 API。
