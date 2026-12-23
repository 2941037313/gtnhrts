# P113 · HUD、灵动岛、通知与地图/投影覆盖层

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P113 · 覆盖层（HUD、灵动岛、通知、地图区域/标记/标签/路径、矿脉/容器标记、投影只读指示；统一 Overlay 与 MapProjection；只读） |
| 模块 / 源集 | `ui` / `rtsUi`（覆盖层宿主：零业务实现 import、零 MC/Forge 绘制 import；经 P107 宿主钩子与 P106 `Canvas2D`/`DrawList` 绘制） |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-E |
| 实现顺序 / 前置包 | 113 / P026、P035、P087、P107（CSV）；消费 P104 层栈/页态、P105/P106、P031/P035/P087 只读视图（经 P026 快照）、P108–P110 发布的 `Overlay` |
| 写集 | 新增 `ui/overlay/**`、4 个无头测试、`ui.overlay.lang`；不写页面/外壳/宿主/NEI/业务实现 |
| 完成后状态 | 唯一覆盖层宿主：HUD/灵动岛/通知/地图区域/标记/标签/路径/投影指示/矿脉与容器标记统一以 `Overlay` 呈现，按 z 序与同一 `MapProjection` 绘制/命中；只读、无业务写命令；关闭/清 owner/失焦释放捕获与悬停；无 UI 不加载；不新增 PageId、不直连世界/任务/仓储/投影实现 |
| 引用不重定义 | `api.ui.Overlay/OverlayKind/Rect/MapProjection/PageId/UiInputEvent/UiInputReply`（C07/P007）、`api.nav.InputOwner`（C03/P003）、P104 层栈/页态/输入路由、P105 `ThemeStyle`/`MotionSpec`、P106 `Canvas2D`/`DrawList`/`Viewport`/`HitTester`/`TextLayout`、P107 `HostServices`/覆盖层渲染钩子、P026 只读视图；不新建覆盖层/地图/投影类型或错误码 |

## 1. 四层边界
- **做什么**：唯一覆盖层宿主与渲染：HUD（自动化/排队/急停/警告摘要）、灵动岛（会话/自动化状态、展开/收起）、通知（队列、去重、按 tick 过期、严重度、静音/关闭）、地图覆盖层（区域、标记、标签、路径、矿脉/资源点、容器/区域轮廓标记）、投影只读指示（P087 五态/缺料/受阻摘要与 2D 标记）；统一 `Overlay`/`OverlayKind`/`MapProjection`；z 序与命中；同一 `Viewport` 绘制/命中；覆盖层输入消费者；分帧与按修订失效；只读视图与本地展开/关闭/选中。
- **不做什么**：不实现业务/世界读取/任务/仓储/投影/布线计算（P026/P031/P035/P087/P015/core）；不读世界/方块/实体/NBT/日志/事件存储；不绘制页面外壳/页面内容（P108–P112/P115）；不实现 MC 屏幕/输入转换/IME/渲染节流（P107）；不做 3D 全息/世界空间投影渲染（P088/P099/P100–P102）；不注册 NEI 监听/按钮/刷物；不自建输入捕获/快捷键监听/全局静态；不发送业务写命令、不确认/取消/执行/重排；不新增 `PageId`/`OverlayKind`/`MapProjection` 之外的 API 类型/`RTS-*` 码。
- **以什么形式**：`com.gtnhrts.rts.ui.overlay` 的 `OverlayHost`（唯一渲染/宿主入口，接 P107 覆盖层钩子）+ `OverlayViewState`/`OverlayInputConsumer`/`OverlayActionHandler`/`OverlayFrameBudget` + 各覆盖层绘制器；所有覆盖层以 `Overlay` 发布到 P104 层栈，绘制只消费层栈与只读视图；无全局静态/单例/ThreadLocal；回调边界 try/catch；`Canvas2D`→`DrawList`，颜色/指标只取 `ThemeStyle`。
- **做到什么程度**：`r2Test` 的 `OverlayHostTest`/`OverlayMapProjectionTest`/`OverlayNotificationTest`/`OverlayInputTest` 绿；`r2Check` 绿；与 P107 钩子/同一 `Viewport`、P104 层栈/输入、P026/P035/P087 视图、P108–P110 弹层与定位提示、P116 NEI 由对应包与 P147 验收；3D 投影/全息与实机性能/观感由 P088/P099/P142/P147 验证，本包**未实机**。

## 2. 上下文（只读）
- C07（U1/U3/U5/U6/U8/U9/U10/U12、`RTS-UI-003/004/005/007/008`）、C06（投影只读；3D 渲染/全息归 P088/P099/P100–P102）、C01（`PLAYER_UI`）、P007、P026（视图/修订/订阅）、P035（容器只读落点/轮廓数据）、P087（投影状态）、P104（层栈/输入/页态）、P105/P106、P107（钩子/`Viewport`/`HostServices`）、P108–P110（`Overlay` 发布/定位提示）、P142（性能预算）、P147；不读旧 HUD/地图/覆盖层源码，不沿用旧类名/静态/硬编码色板。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P107 宿主 | 实现覆盖层渲染钩子（页面之后按 z 序）、同一 `Viewport`/`ThemeStyle`、`HostServices`（层栈/诊断）；只发 `UiHost` 能力 | 屏幕/输入转换/IME/节流/绘制 `DrawList`/命令出口；不绘制覆盖层内容 |
| P104 运行时 | 覆盖层以 `Overlay` 发布到层栈；z 序/`modal`/`passThrough`/owner 清理与输入优先级以 P104 为真源；本包注册单一 `OVERLAY` consumer | 层栈排序、输入路由、`ui-state` 持久化；不绘制 |
| P026/P035/P087/P108–P110 | 只读 HUD/地图/矿脉/投影/容器标记视图与页面发布的 `Overlay`；本包只读绘制/本地交互 | 视图装配、投影状态、发布弹层/通知/定位提示；不直接读世界 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/overlay/
  OverlayHost.java OverlayZOrder.java OverlayViewState.java OverlayInputConsumer.java OverlayActionHandler.java OverlayFrameBudget.java
  HudOverlay.java IslandOverlay.java NotificationOverlay.java NotificationQueue.java
  MapProjectionAdapter.java MapRegionOverlay.java MapMarkerOverlay.java MapLabelOverlay.java MapPathOverlay.java ProjectionOverlay.java
src/test/java/com/gtnhrts/rts/ui/overlay/
  OverlayHostTest.java OverlayMapProjectionTest.java OverlayNotificationTest.java OverlayInputTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.overlay.lang
```
- 语言键：`rts.ui.overlay.hud.title`、`hud.automation.on/off`、`hud.queue`、`hud.paused`、`hud.emergency`、`island.expand/collapse`、`island.session`、`notification.empty`、`notification.dismiss`、`notification.muted`、`map.region`、`map.marker`、`map.label`、`map.path`、`map.ore`、`map.unavailable`、`map.toggle`、`projection.plan`、`projection.missing`、`projection.blocked`、`projection.mismatch`、`overlay.stale`、`error.bounds`、`state.outcomeUnknown`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`/语言总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P104–P112/P114–P116 文件；新增依赖、配置键、`PageId`、`OverlayKind`、API 类型、`RTS-*` 码；覆盖层 import 业务实现/世界/NBT/日志/MC 绘制/NEI。

## 4. 类型与契约
- 冻结引用：`Overlay(id, kind, owner, modal, passThrough, screenBounds, zOrder, data)`、`OverlayKind`、`Rect`、`MapProjection`、`PageId`、`UiInputEvent/UiInputReply`；`InputOwner` 只取 `com.gtnhrts.rts.api.nav.InputOwner`（`OVERLAY`/`MODAL`/`POPUP` 等，C03/P003），本包不定义/不复制；只经 P104 层栈/`UiHost` 发布与清理，不新增 API 类型、不改 `Overlay` 字段/枚举。
- 归属与 kind：HUD=`HUD`（`modal=false`、`passThrough=true`，不占输入）；灵动岛=`ISLAND`（可交互、`passThrough=false`）；通知=`NOTIFICATION`（`modal=false`，关闭按钮/岛区可交互处 `passThrough=false`，空白处 `passThrough=true` 不挡输入）；地图区域=`MAP_REGION`、路径=`MAP_PATH`、标记/矿脉/容器轮廓=`MAP_MARKER`、标签=`MAP_LABEL`；投影 2D 指示=`MAP_MARKER`/`MAP_LABEL`（`passThrough=true`，只读）；`SCREEN_MODAL`/`POPUP` 由 P108 发布，P113 只绘制/排序；`modal=true` 且 `passThrough=true` 非法，拒绝绘制并记 `RTS-UI-003` 诊断，不崩帧。
- z 档位（`OverlayZOrder`，供 P108–P115 发布者引用）：`HUD=100`、`MAP_REGION=200`、`MAP_PATH=300`、`MAP_MARKER=400`、`MAP_LABEL=500`、`ISLAND=650`、`NOTIFICATION=700`、`POPUP=900`、`SCREEN_MODAL=1000`；同 z 按 id 升序；顺序以 P104 `LayerStack` 为唯一真源，P113 不二次重排；P108 弹层使用 `OverlayZOrder.POPUP/SCREEN_MODAL`（高于全部非模态档位）；未对齐/模态低于非模态档位→记诊断并回执 BLOCKED 级接缝，不擅改 P108/P104。
- 只读数据源：HUD/岛/通知/地图/投影只消费 `UiSnapshot.sections` 的只读视图（P026 装配；P031/P035 提供仓储落点/容器轮廓；P087 提供投影状态；P108–P110 发布 `Overlay`）；不读 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/世界/方块/实体/日志/事件存储；缺字段→占位/空态；字段不足→`CONTRACT-GAP`/`BLOCKED`。
- `MapProjection`：`MapProjectionAdapter` 实现 `MapProjection`，由只读地图视图（锚点/中心/朝向/缩放/维度/虚拟视口，来自 P026 视图）与 P106 `Viewport` 构建；`worldToScreen(x,y,z)` 与 `screenToWorld(sx,sy,anchorY)` 返回长度 3 数组且互逆（容差内）；区域/路径/标记/标签/投影/矿脉/命中共用同一实例；不读相机/世界/实体、不另写投影公式；地图视图缺失/非法→地图覆盖不绘制并记 `RTS-UI-007`，不崩帧；屏幕打开/世界切换后不使用过期投影。
- `OverlayViewState`：地图层开关（区域/路径/标记/标签/矿脉/容器）、HUD 开关、岛展开、通知静音/已读、地图选中标记、滚动/折叠；走 P104 `PageStateStore`（`ui-state` 保留 name `overlay`，不新增 `PageId`）；不存业务数据/坐标/令牌；加载失败回默认、保留原件并 `RTS-UI-004`（P104）；重进世界保留界面态、数据由新快照核对。
- 通知：`NotificationQueue` 按 `Overlay` 幂等去重（同 id 更新不重复入队）、有界（默认 32 条，P113 常量）、按 `data.ttlTicks`/`data.createdTick` 以 tick 过期（不读墙钟）、严重度只决定视觉与是否持久；不读 `DiagnosticEvent`/日志；关闭/静音只改本地界面态与队列、不发业务命令；过期/关闭经 P104 层栈 `remove` 或 `clearOverlays(owner)` 清理（经 P107 运行时访问），不残留捕获/悬停；通知文案键与 `RTS-UI-*` 码由发布者给出，P113 只渲染。

## 5. 实现规格
- **唯一宿主/渲染**：`OverlayHost` 实现 P107 暴露的覆盖层渲染钩子，在页面之后按 P104 层栈顺序绘制；每帧只读层栈快照+只读视图，不建业务对象；`Canvas2D` 使用同一 `Viewport`/`ThemeStyle`；各覆盖层 `paint(...)` 裁剪到 `screenBounds` 与视口，只读 `data`、不改 `Overlay`；绘制异常在宿主边界捕获→1 条诊断、跳过该覆盖层并保留上一有效帧，不拖垮页面/主线程；P107 未提供可注入钩子→停工报 `CONTRACT-GAP`/`BLOCKED`，不改 P107。
- **命中/输入**：向 P104 注册单一 `OVERLAY` owner 的 `InputConsumer`；只有顶层可交互覆盖层（`modal=false`、`passThrough=false`）参与命中，用 P106 `HitTester` 与同一 `Viewport`/`screenBounds`；`MODAL`/`POPUP`/`NEI`/`TEXT_FIELD`/`IME_COMPOSING` 更高优先级由 P104 路由，本包不抢；通知关闭/展开、岛展开/收起、地图标记选中、地图层开关只改本地 `OverlayViewState`；不发业务写命令、不确认/取消/执行；只读导航只经 `UiHost.openScreen` 到已注册 `PageId`（`data.pageId` 必须命中已注册页，未知则忽略并诊断），不新增 `PageId`；`Esc` 只关顶层可交互覆盖层/清选中；关闭/清 owner/`FOCUS_LOST`/关屏/切维/急停释放捕获、清悬停与按下，不残留"按住"；`AUTOMATION_GUARD` 不参与本包。
- **HUD**：`passThrough=true`、`modal=false`、`HUD`；显示自动化开停/暂停/急停、队列摘要、最近错误摘要（只读视图）；世界内且无模态遮挡时显示，开屏隐藏、关屏恢复不销毁状态；480×270 紧凑布局只留关键项、长文本省略；无数据/不可用显示占位；不显示令牌/坐标/玩家名/聊天/异常文本；不接收输入、不修改状态。
- **灵动岛**：`ISLAND`；显示会话/自动化/任务计数摘要；点击展开/收起，仅本地状态；展开面板只读展示会话/队列/警告摘要，不提供执行/取消/确认按钮；`modal=false`、`passThrough=false`（仅岛区域占输入）；与 HUD/通知不重叠；无世界不显示；展开状态存 `OverlayViewState`；不读服务、不发命令。
- **通知**：`NOTIFICATION`；队列/去重/TTL/有界/严重度；`ERROR`/`RTS-UI-008` 待核对通知保留到用户关闭（不自动消失），`INFO` 按 TTL 消失；静音只本地；同 id 更新原位不重复；关闭/过期清理；不读日志/诊断事件原文；发布者未给语言键→回退英文/占位并诊断；队列溢出丢最旧非错误项并计数/诊断，不 OOM；槽位外 `passThrough=true` 不阻塞输入。
- **地图/路径/区域/标记/标签/矿脉/轮廓**：全部经 `MapProjectionAdapter` 投影到虚拟像素，数据来自只读视图；区域裁剪绘制 `map.region`，路径按 `map.path` 与拐点，标记/矿脉/容器轮廓用 `MAP_MARKER`（图标键经 P107 占位+诊断），标签用 `MAP_LABEL`（`TextLayout` 省略/避让、不重叠到不可读）；矿脉/资源点只消费只读点集，**不扫描区块、不推算矿脉、不预测**；容器/区域轮廓只消费 P035/P031 只读落点，不解析容器/NBT、不点击/不取放；投影指示只消费 P087 只读状态（五态/缺料/受阻摘要与 2D 标记），**不渲染 3D 全息/世界空间投影**（归 P088/P099/P100–P102）；地图层开关影响绘制与命中；无数据/不可用显示占位或隐藏，不显示为"无标记"；地图覆盖仅在世界内、非模态遮挡时绘制。
- **分帧/性能（P142）**：每帧有界：只绘制视口内元素，数量/路径点/标签/标记有上限，超限按优先级截断并标"已截断"提示/诊断（不静默丢关键错误）；地图/通知/投影按帧预算增量构建（`OverlayFrameBudget`，默认常量，不读墙钟），未完成部分下帧续画并保留上一有效帧；按 `revision`/会话代次/`Viewport` 变化键控失效，缓存只在实例内、不跨会话、不按物理像素缓存；不整表重建、不每帧分配无界集合；不阻塞主线程/不建线程；性能数值由 P142 度量，本包不承诺数值。
- **NEI/无 UI**：零 NEI import/监听/按钮/刷物；NEI 拥有输入时 B/P/K/`Esc` 归 NEI，HUD/地图不抢；NEI 缺失时 HUD/岛/通知/地图/路径/投影全可用；无 UI（`available()==false`/UI 禁用/无后端）时本包不加载/不注册钩子/consumer，核心 `P`/`Shift+P`/`/rts2 stop` 仍可用（P107/P114）。
- **错误**：`RTS-UI-003` 非法覆盖层/输入被拒；`RTS-UI-007` 地图投影/视口非法回退不绘制；`RTS-UI-004` 层/页态不可读回默认（P104）；`RTS-UI-005` 文本/主题缺键回退（P011/P105）；`RTS-UI-008` 待核对通知显示"待核对"不显示成功、不重放；`RTS-UI-001` 无 UI 兜底（P107/P114）；不新增 `RTS-*` 码；诊断字段不含坐标/玩家名/聊天/令牌/业务参数；文案只取语言键，异常文本不当文案。

## 6. 边界表（10 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 模态/弹窗/岛/通知/地图/投影/HUD 同时存在；z 相同/不同 | 统一 `Overlay`；按 P104 层栈（z 降序、id 升序）；仅顶层可交互覆盖层命中；HUD/`passThrough` 不占输入；`modal+passThrough` 拒绝并诊断 | `OverlayHostTest`、`UiOverlayStackTest`（P104） |
| 2 | 弹层/通知/岛/标记关闭；`Esc`；`clearOverlays(owner)`；失焦/关屏/切维/急停 | 只关顶层；释放捕获、清悬停/按下；不残留"按住"；owner 清理不影响他人；不跳层、不关玩家窗口 | `OverlayInputTest` |
| 3 | 模态/`POPUP` 与 HUD/地图 z 交叉；页面弹层 z 低于非模态档位 | 模态/`POPUP` 始终在非模态之上；低于档位记诊断并回执 BLOCKED 级接缝，不擅改 P108/P104 | `OverlayHostTest` |
| 4 | 480×270/1280×720/1920×1080、DPR 1/1.5/2、缩放/窗口变化 | 绘制/命中/地图投影同一 `Viewport`；无 1 帧错位；HUD 紧凑、通知/岛不越界不重叠；`MapProjection` 与命中互逆 | `OverlayMapProjectionTest`、`OverlayHostTest` |
| 5 | 地图投影非法/缺失、世界切换、屏幕打开、地图数据 `UNKNOWN` | 不绘制/占位隐藏，不报"无标记"；过期投影不使用；`RTS-UI-007`/诊断；恢复后按新快照重建，不崩帧 | `OverlayMapProjectionTest` |
| 6 | 通知：同 id 重复、TTL 到期、错误持久、队列溢出、静音/关闭 | 同 id 原位不重复；`INFO` 到期清理、`ERROR` 保留到关闭；溢出丢最旧非错误并诊断/计数；关闭/静音只本地；不残留捕获 | `OverlayNotificationTest` |
| 7 | 输入归属：IME 组合/文本焦点/命令栏/NEI 聚焦按 B/P/K/`Esc`；覆盖层栈空 | 更高优先级归 IME/TEXT_FIELD/NEI；覆盖层不抢键；无覆盖层时 consumer 返回未处理，不阻断页面/世界 | `OverlayInputTest`、`NeiRoutingTest`（P116） |
| 8 | 覆盖层绘制/数据回调抛异常；超限标记/路径点；分帧未完成 | 仅 1 条诊断、跳过该覆盖层、保留上一有效帧，页面/主线程继续；超限截断有提示；下帧续画、不闪空、不整表重建 | `OverlayHostTest` |
| 9 | 关屏重开/重进世界/主题/语言/字体缩放切换 | HUD/地图层开关/岛展开/通知静音等界面态保留；token/文本替换并在变化时重排；不重算业务、不重读世界；开关不丢状态 | `OverlayHostTest` |
| 10 | 页面/覆盖层试图读世界/服务/日志或发写命令/自建捕获；无 NEI；无 UI | ArchUnit/编译阻止；只读视图、无业务写命令、不读世界；NEI 缺失全可用；无 UI 不加载、核心兜底 | `UiBoundaryArchTest`（P107）、`OverlayHostTest`、`UiNoBackendFallbackTest`（P114） |

## 7. 施工步骤
1. 落 `OverlayZOrder`/`OverlayViewState`/`OverlayInputConsumer`/`OverlayActionHandler`/`OverlayFrameBudget` 与 `OverlayHost` 骨架，接 P107 钩子与 P104 层栈/输入；写 `OverlayHostTest`（#1/#3/#8/#9）。
2. 落 `MapProjectionAdapter`/`MapRegionOverlay`/`MapMarkerOverlay`/`MapLabelOverlay`/`MapPathOverlay`/`ProjectionOverlay`；写 `OverlayMapProjectionTest`（#4/#5）；核对投影与命中同变换。
3. 落 `HudOverlay`/`IslandOverlay`/`NotificationOverlay`/`NotificationQueue`；写 `OverlayNotificationTest`（#6）与 `OverlayInputTest`（#2/#7）。
4. 落 `ui.overlay.lang` 双语键；跑 `r2Test`/`r2Check`；P107 钩子/`HostServices` 层栈访问/只读视图/`MapProjection` 接缝不足→停回报 `CONTRACT-GAP`/`BLOCKED`，不改 P107/P104/P026/P035/P087/P108/P007；实机/性能交 P142/P147。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.overlay.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：4 个 overlay 测试绿；`r2Test` 全量在 P107/P108–P110/P116 合入后通过；`r2Check` 绿；`ui.overlay` 零 MC/Forge/业务实现/NEI import、零硬编码 ARGB；**实机未做**（真实地图/投影观感、3D 全息与 480×270 实机渲染、性能预算由 P088/P099/P142/P147 记录）。

## 9. GitHub 交付
- 分支 `pkg/P113-ui-overlays` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add unified overlay host, HUD, island, notifications and map projection`。
- PR 标题 `[P113] HUD、灵动岛、通知、地图覆盖层与路径`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：16 源 + 4 测试 + 2 语言片段、C07 U3/U5/U8/U9/U10/U12 映射、`Overlay`/z 档位/TTL/分帧/`MapProjection` 规则、与 P107/P104/P026/P035/P087/P108–P110/P116 接缝、命令输出、未实机声明；不合并、不 force push。
- 不修改 P104/P107/P108–P110/P116/P026/P035/P087、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段；发现缺口→`CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不写业务/世界读取/3D 全息；不 import 业务实现/世界/NBT/日志/MC 绘制/NEI；不发业务写命令、不确认/取消/执行；不自建输入捕获/快捷键/全局静态；不硬编码 ARGB/文案/z 公式；不新增 `PageId`/`OverlayKind`/API 类型/`RTS-*` 码/配置键；不绕开 P104 层栈/输入路由与 P107 宿主；不改冻结 API、构建、CI、旧 UI/旧测试。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`r2Check` 命令与通过/失败数；实机“未做（交 P142/P147）”；偏离（无/列表）；未解决（P107 覆盖层渲染钩子接口、`HostServices` 层栈访问、P026 地图/通知视图键、P035 容器轮廓数据、P087 投影指示字段、P108 弹层 z 对齐）；给后继接口：`OverlayHost`、`OverlayZOrder`、`MapProjectionAdapter`、`OverlayViewState`、通知 TTL/队列上限、`ui.overlay.lang` 键。
