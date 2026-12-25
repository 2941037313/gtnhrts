# P113 · HUD、灵动岛、通知与地图/投影覆盖层 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_API_INTEGRATION/BLOCKED_MC_TEST_HARNESS（真实P107宿主/绘制/输入/实机未接） · 已按总控a131整改并复核合入 `rewrite-v2` @ `438db594`**（整改分支pkg/P113-ui-overlays@148f8364：51f8cbb9 fix+148f8364 merge；相对78ecd202整改6路径=3生产OverlayViewState/MapProjectionAdapter/OverlayHost+2测试OverlayHostTest/OverlayMapProjectionTest+本交接；2026-12-25 23:08 总控复核合入；最新含P042等97包主线 fresh ASCII镜像实际 `compileRtsUiJava r2Check --no-daemon` BUILD SUCCESSFUL59s，**1922 PASSED/0 FAILED** = 纯1108（既有255套件bad0）+ r2Test814（既有+P113整改17：OverlayHostTest5/OverlayInputTest4/OverlayMapProjectionTest4/OverlayNotificationTest4；全部bad0；P016全绿）；P113旧版5c0/5e67已被整改版取代并最终结案。**整改落实a131最终边界（以此版为准，旧5c0验收记录已supersede）**：①P107无overlay hook/HostServices无capability，McUiHost未调用，保留独立实例级OverlayHost不冒称端到端/实机，记NEED_SHARED_CHANGE(P107/P014/P108)；②Overlay真实构造只允许HUD非modal passThrough=true，本包仅构造合法HUD透传，其余NOTIFICATION/ISLAND/MAP_*/Projection一律passThrough=false+自身按screenBounds/HitTester子区消费，不伪透明穿透；测试确认非HUD passThrough=true被API IAE拒绝；与§4/P104 UNHANDLED不回PAGE冲突记NEED_SHARED_CHANGE(P007/P104/P113)；③**已彻底删除persisted(PageStateStore...)及全部store/filters/page/PageId读写**；OverlayViewState只memory()实例内存开关/展开/静音/选中/折叠，无全局/静态/repository/持久化，跨会话持久化缺口记NEED_SHARED_CHANGE(P026/P104/P113)，不称落盘；④**已删除snapshot.sections固定overlay.map.view Map契约/SECTION/fromSections/readViewSection**；MapProjectionAdapter改显式of(Viewport,anchorX/Y/Z,screenX/Y,scale>0,verticalScale>0)+同包Factory只读端口；OverlayHost构造/attach由调用方注入真实P026/P087适配器或neutral fixture，默认null→地图不绘制+007；paint(UiSnapshot)只取revision/sessionGeneration缓存不读sections；无typed视图明确007/不画/不伪数据，其他内容仅显式Overlay.data；NEED_SHARED_CHANGE(P026/P035/P087/P113 typed views)；⑤保留§3全部16生产+4类17测试+双语26键+交接；无新PageId/OverlayKind/API/RTS码/业务命令/世界/服务/日志/MC/Forge/硬编码ARGB/线程/墙钟/静态；无language loader seam仅TextLayout key占位；P108–110弹层未合POPUP/SCREEN_MODAL仅theme占位/截断仅诊断/标签仅clip；无真实MC/GL/输入/IME/帧率/3D/实机/打包/无独立reviewer仅总控复核。
- 分支/worktree：`pkg/P113-ui-overlays` @ `.agents/worktrees/P113-ui-overlays`
- 基线：从总控指定 `rewrite-v2@9e31ec0d`（代码 `6d96a188`，94包）新建；后 merge 最新主线 `rewrite-v2@35bf3ed8`（C05/P039/P041/P107/P142 等）于 `f0fff692`，再 merge `rewrite-v2@f2b338cc`（P095 selection tools 等）于 `9a90f7e9`；最终 HEAD 见回执。
- 执行者：年糕（dsh-3）；2026-12-25 22:36 开工，22:55 完成；不自行 merge/push。

## 写集（严格 §3，新增 22 文件 + 本交接 = 23）

- `src/rtsUi/java/com/gtnhrts/rts/ui/overlay/` **16 生产文件**：`OverlayHost, OverlayZOrder, OverlayViewState, OverlayInputConsumer, OverlayActionHandler, OverlayFrameBudget, HudOverlay, IslandOverlay, NotificationOverlay, NotificationQueue, MapProjectionAdapter, MapRegionOverlay, MapMarkerOverlay, MapLabelOverlay, MapPathOverlay, ProjectionOverlay`。
- `src/test/java/com/gtnhrts/rts/ui/overlay/` **4 测试类 17 @Test**：`OverlayHostTest` 5、`OverlayMapProjectionTest` 4、`OverlayNotificationTest` 4、`OverlayInputTest` 4。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.overlay.lang` **2 文件**，各 **26 键**完整同键（§3 清单去重后 26 个 `rts.ui.overlay.*` 键：hud.title / hud.automation.on,off / hud.queue / hud.paused / hud.emergency / island.expand,collapse / island.session / notification.empty,dismiss,muted / map.region,marker,label,path,ore,unavailable,toggle / projection.plan,missing,blocked,mismatch / overlay.stale / error.bounds / state.outcomeUnknown）；UTF-8 无 BOM；未改其它 `ui.*.lang`/语言总表。
- 本交接：`docs/r2/progress/P113-ui-overlays.md`。
- **未修改**：API/P007/P104/P107/P108–P110/P116/P026/P035/P087/P142/build/CI/旧 UI/旧测试/共享 README/他包；无新 API 类型/`RTS-*` 码/`PageId`/`OverlayKind`/`MapProjection`/配置键/依赖。`rtsUi` 新包无 MC/Forge/业务实现/世界/仓储/日志/NBT/NEI import、无硬编码 ARGB/颜色字面量、无静态可变/线程/墙钟；颜色/指标只取 `ThemeStyle`/`ThemeKeys`。

## 实现摘要

- **`OverlayZOrder`**：冻结 HUD100/MAP_REGION200/MAP_PATH300/MAP_MARKER400/MAP_LABEL500/ISLAND650/NOTIFICATION700/POPUP900/SCREEN_MODAL1000；`slot(kind)`、`aligned`（popup<900/屏幕模态<1000→不擅改，仅拒绝/诊断）、`aboveNonModal`；排序仍唯一由 P104 `LayerStack`（z 降序、id 升序）提供。
- **`OverlayHost`**：独立可调用宿主，非 MC 渲染器；构造 `HostServices` 适配 `attach(services, viewport, state)` 或 neutral 构造 `(UiRuntime,ThemeStyle,TextMeasurer,DiagnosticSink,HostViewport,OverlayViewState)`；向 P104 `InputRouter` 注册**唯一 `OVERLAY` consumer**；`publish/remove/clearOwner` 经 runtime 层栈；`paint()`/`paint(UiSnapshot)` 按层栈顺序画到新 `Canvas2D`→`DrawList`（真实 P106 Canvas2D/DrawList/Viewport/TextLayout/TextStyle/ThemeStyle）；每帧固定 `OverlayFrameBudget`；快照源为传入 `UiSnapshot.sections`（默认 runtime.snapshot）；缓存键=snapshot revision+runtime revision+sessionGeneration+Viewport 尺寸/PPU+theme id，`invalidate()` 清除；状态/输入/层级变化失效；异常在每覆盖层边界 try/catch→`RTS-UI-001` 一条诊断、跳过该层；已有上一有效帧则保持返回它、不崩主线程；`publish` 非法/未对齐 modal 返回 false+`RTS-UI-003`（绕过宿主直接 P104 发布的未对齐层绘制时同样跳过+诊断）；`close/dispose` 注销 consumer/清缓存/恢复默认指针（不影响他人层）；`onFocusLost/onScreenClosed/onWorldChanged/onDimensionChanged/onEmergencyStop` 释放本地捕获/悬停/按下并清选择（不关闭无关层）；不读世界/业务/日志/文件/时钟/线程。
- **`OverlayFrameBudget`**：默认 maxOverlays=64/maxMarkers=1024/maxPathPoints=2048/maxLabels=256；显式计数/截断标志；超限按固定顺序截断，不发无界集合、不静默丢关键错误（诊断 `RTS-UI-001` reason=`frameTruncated`，含计数快照）。
- **`OverlayViewState`**：本地 HUD 开关、island 展开、通知静音、区域/路径/标记/标签/矿脉/容器开关、选中 marker、折叠集合；**按总控裁决仅实例内存 `memory()`**，不持 PageStateStore/UiStateRepository、不写 filters/name/key、不新增 PageId/不改 P104/P026、不存业务数据/坐标/令牌；跨会话/重建持久化缺口记 NEED_SHARED_CHANGE(P026/P104/P113)，不得声称落盘；未实机持久化由后续装配。
- **`OverlayActionHandler`**：函数式本地动作接口，`NONE`；仅 `island.toggle/notification.dismiss/map.selectMarker/overlay.escape` 本地动作；不发送命令/确认/取消/执行/重排。
- **`OverlayInputConsumer`**：实现 P104 `InputConsumer`，只处理 `owner==OVERLAY`；`HitTester`+`HitRegion` 在 UI 虚拟坐标做命中（事件已由 P107 HostInputBridge 转 UI 像素），仅命中 top interactive 的 island 全区域 / notification 关闭按钮盒 / marker 区域；HUD pass-through 不被选中；点击 island 切换本地展开、关闭按钮 `runtime.removeOverlay(id)`（经 P104 层栈）、点击 marker 本地 selectMarker；Esc(keyCode 256) 仅关顶层可交互层/清选择；MOUSE_MOVE 仅 hover 命中目标；DOWN 捕获，UP 释放；FOCUS_LOST/宿主生命周期/关闭清 hover+pressed+capture；不处理键字符/滚轮/不抢 IME/TEXT_FIELD/MODAL/POPUP/NEI/PAGE；更高层由 P104 InputRouter 在此前分流，本 consumer 对非 OVERLAY owner 返回 unhandled overlay 不伪装；异常边界诊断 `RTS-UI-003` 不崩路由。
- **`NotificationQueue`**：默认容量32、上限256；LinkedHashMap 同 id 原位更新/相同内容不重复入队；新 id 达上限优先丢最旧非 ERROR/persistent 项并计数+`RTS-UI-003` reason=overflow；ERROR 或 data.persistent=true 仅用户 dismiss 才删；INFO/WARN 按 data.createdTick+ttlTicks tick 过期（无墙钟），ERROR 永不自动过期；静音只本地布尔、不删/不改内容；`dismiss/expire` 返回被删项；不读日志/诊断事件原文/业务，文案键由发布者 data.messageKey 提供。
- **绘制器（均只读 Overlay.data + 只读视图、不改 Overlay）**：
  - `HudOverlay`：HUD 仅 HUD 合法 passThrough=true；按 theme bg/border/radius/status 色绘制状态点+标题（紧凑 <300×36 只留状态点/不画文字），data.automation/paused/emergency/queue；无坐标为玩家数据。
  - `IslandOverlay`：ISLAND 药丸/展开面板，展开状态来自 OverlayViewState；只读摘要条/标题 key，无执行/取消/确认按钮；不重叠由布局发布者/调用方控制（本包不自造位置）。
  - `NotificationOverlay`：按 severity INFO/WARN/ERROR 取 theme accent/warn/danger；关闭盒绘制；muted 用 muted 色；文本用 `TextLayout` 2行省略；错误保留视觉。
  - `MapProjectionAdapter`：实现冻结 `MapProjection`；**显式 `of(Viewport, anchorX/Y/Z, screenX/Y, pixelsPerUnit>0, verticalScale>0)` 工厂**与同包 `Factory` 只读投影端口（由调用方/真实 P026/P087 适配器或 neutral fixture 提供；不读/不发明 snapshot.sections schema）；使用同一 P106 `Viewport`（含 DPR/uiWidth）；非法/fallback/缺失→`IllegalArgumentException("RTS-UI-007:...")`；`worldToScreen(x,y,z)` 与 `screenToWorld(sx,sy,anchorY)` 正交俯视互逆（测试 480×270、1280×720、1920×1080、DPR1/1.5/2 多锚点 y 容差1e-9）；区域/路径/标记/标签/投影共用同一实例；不读相机/世界/实体。
  - `MapRegionOverlay`/`MapPathOverlay`：只读 data.points 投影折线/区域闭合线，颜色 theme map.region/map.path；共享 `OverlayFrameBudget` 路径点上限，超限 markTruncated；不扫描/推算区域或寻路。
  - `MapMarkerOverlay`：只读 data.x/y/z 投影 2D 图标/形状，markerKind MARKER/ORE/CONTAINER/WARNING 用 theme 语义色；选中用 theme focus 描边；可选 iconKey；先检查 shape 在投影视口内再消耗 marker 预算（视口外零绘制/零计数）；不扫描区块/矿脉/容器/NBT。
  - `MapLabelOverlay`：投影标签，`TextLayout.layout` 省略/2行/宽度上限、theme 面板与文字样式；受 label 预算与 clip。
  - `ProjectionOverlay`：只读 2D 状态指示（PLAN/MISSING/BLOCKED/MISMATCH/UNKNOWN→最多五态；颜色 theme OK/WARN/DANGER/ACCENT+theme 文本 layout），宿主对 `kind=MAP_MARKER` 且 data.state 或 markerKind=PROJECTION 的 Overlay 派发此绘制器；**仅 2D 指示，不做 3D 全息/世界空间投影**。

## 实际 API 接缝 / CONTRACT-GAP（早报已发山楂/豆沙；未改他包）

1. **P107 没有 overlay 渲染钩子**：实际 `HostSceneBuilder` 仅 `attach/buildScene(RenderFrame)->DrawList/dispose`，`McUiHost.drawScreen` 只调 `buildScene` 后绘制，源码无 `renderOverlay/OverlayHook/paintOverlay`；`HostServices` 仅 runtime/commands/theme/text/diagnostics/state。故本包提供可独立调用的 `OverlayHost`（真实 P104 层栈/P106 绘制/命中/HostServices 适配），但 **McUiHost 当前不会调用它**；未改 P107，不冒称端到端屏幕/实机接线。NEED_SHARED_CHANGE(P107/P113/P014/P108 装配)。
2. **冻结 `Overlay` 构造器只允许 HUD 的 passThrough=true**：`if (passThrough && (modal || kind != HUD)) throw IAE`。因此 P113 §4“NOTIFICATION 空白 passThrough、MAP_* 只读 passThrough=true”在现有 API 不能表达；本包不改 API/P104，只构造合法 HUD passThrough=true，地图/通知/岛用 passThrough=false（可交互矩形=Overlay.screenBounds/hit 子区）；通知正文外/地图空白无法通过 P104 顶层 single-owner 回落页面（P104 InputRouter 对 OVERLAY unhandled 不回 PAGE，仅顶层 interactive 命中）。测试 `OverlayHostTest` 明确断言非HUD passThrough=true 被 API 拒绝；**此项为未解决契约冲突，需总控/P104/P007裁决，不能宣称已实现透明穿透**。
3. **P104 PageStateStore 无任意 name `"overlay"` slice**：实际只按已注册 PageId 存 tab/filters/collapsed/focused；HostServices 未暴露 `UiStateRepository`/save；`UiRuntime.flush` 只持久化 navigation+pages。按总控裁决本包 `OverlayViewState` **仅实例内存**，不写 store/filters、不造假持久化 name/key、无新 PageId；跨会话/重建保留缺口记 NEED_SHARED_CHANGE(P026/P104/P113)，不声称已落盘。
4. **P026 `UiRuntime.snapshot().sections` 无 HUD/地图/通知/投影的 typed 只读视图**：实际仅有 route/layers/focus/scroll/pageState/drafts/commands/pages；P035/P087 无 overlay 给用的 typed view key。按总控裁决本包**不发明 snapshot.sections 固定 Map 契约**；`MapProjectionAdapter.of(...)` 与嵌套 `MapProjectionAdapter.Factory` 只读投影端口由调用方注入（真实适配器或 neutral fixture），Overlay 内容仅消费真实 `Overlay.data` 与 runtime layers；无工厂/非法→`RTS-UI-007` 跳过地图并占位/不报“无标记”；未读世界/业务/服务。NEED_SHARED_CHANGE(P026/P035/P087/P113 typed views/port 实现)。
5. **无语言解析器 seam**：本包仅提供规范 `ui.overlay.lang` 26 同键 en/zh 片段；绘制器读 data.titleKey/messageKey/textKey 并作为 `TextLayout` 占位 key 绘制（缺省回退固定 key），不读取 bundle/不改 P105/P107 loader；P011/P105 语言解析接入后应传实际本地化文案；未硬编码自然语言文案（英文/中文只在 lang 资源）。NEED_SHARED_CHANGE(P011/P105/P113 本地化装配)。
6. **P108–P110 弹层/定位提示未合入**：宿主对 POPUP/SCREEN_MODAL 只绘 theme 面板/边框占位、z 仍由 P104；实际弹层内容/定位提示由 P108–P110/P116 发布，本包未接。
7. **未实机/BLOCKED_MC_TEST_HARNESS**：无 Forge/MC/GL/FontRenderer/真实屏幕/输入/缩放/鼠标抓取/IME/帧率；P107 真实屏幕与渲染链未调用本宿主；无法验证真实观感、DPI/全屏、P104 输入实际世界、实机性能；无独立 reviewer，只无头 neutral tests。`r2Ui` 真实类型编译/无头测试绿不代表真实 MC 挂接。
8. **其它 caveat**：截断只给诊断/计数，无可见“已截断”文案（`RTS-UI-001 reason=frameTruncated`；`lastFrameBudget()` 可取计数，测试可断言）；`OverlayHost` 缓存不感知调用方绕过 host 直接 mutate ThemeStyle/未 bump revision 的 data map（Overlay immutable，ThemeStyle immutable；本地 state 通过 input/host.invalidate 失效）；`OverlayActionHandler` 外部可自定义回调异常被 consumer catch；地图碰撞/标签避让无产品布局引擎，仅 clip/TextLayout 省略；无 3D 全息；无稳定 60fps 承诺；P016 ArchUnit/语言守卫全绿是结构门禁不等于实际集成。

## 自验结果（ASCII 镜像 `%TEMP%\gtnhrts-p087-ascii`）

- 编译 `compileRtsUiJava --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL 46s**（真实 P107/P104/P106 类型编译；P107 P108 场景缺失不影响编译）。
- 定向 `r2Test --tests "com.gtnhrts.rts.ui.overlay.*" --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL 31s，17/17 PASSED**（Host5/MapProjection4/Notification4/Input4；实际 P104/P106/P107 类型无 mock 业务）。
- `r2Test --tests "com.gtnhrts.rts.ui.*" --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL 28s**，P107原有 UI host/IME 与 P113 overlay 共绿（含 P016 ArchUnit/语言/源规则）。
- 合并最新主线 `35bf3ed8` 后 `r2Check --offline --console=plain --no-watch-fs`：BUILD SUCCESSFUL in 1m44s；XML：纯 1080/1080 PASSED（251套件bad0；既有1076+P142等主线，P113不新增pure）+ r2Test 779/779 PASSED（177类；基线755+P11317+主线更新7）=总 1859/1859 PASSED；P016全绿。基线9e31自验纯1076+r2Test772=1848/0（+P11317）亦绿。
- **再 merge `rewrite-v2@f2b338cc`（P095 等）后最终 `r2Check --offline --console=plain --no-watch-fs`：BUILD SUCCESSFUL in 1m18s**；XML：纯 **1080/1080 PASSED**（251套件bad0）+ `r2Test` **800/800 PASSED**（181类）=总 **1880/1880 PASSED**；P113 17/17（Host5/MapProjection4/Notification4/Input4）、P016 ArchUnit/语言/源规则全绿；待总控 fresh 复核。相对当前主线有效diff **23路径全新增**（16生产+4测试+2语言+本交接；无API/P104/P107/build/CI/旧UI/他包/README修改）。

## 边界表覆盖（§6 10条）

- #1 统一Overlay/层栈排序/仅顶层可交互命中/非法modal+passThrough/HUD不占输入：`OverlayHostTest.legal...`、`OverlayInputTest.hudPassThrough...`、`OverlayInputTest.island...`；`Overlay`构造器拒绝非HUD passThrough另测（见 gap2）。
- #2 通知/岛/Esc/clear owner/失焦/关屏/切维/急停清 hover/pressed/capture、不残留、不关无关层：`OverlayInputTest`全部4、`OverlayHostTest.localViewState...`。
- #3 modal/popup z错位诊断不擅修：`OverlayHostTest.misaligned...`。
- #4 480×270/1280×720/1920×1080/DPR/缩放与映射互逆：`OverlayMapProjectionTest.projectionRoundTrips...`、`OverlayHostTest.frameCaches...`。
- #5 非法/缺失投影 RTS-UI-007 不绘制/恢复新快照：`OverlayMapProjectionTest.missing...`、`projectionRoundTrips...`。
- #6 通知去重/TTL/错误持久/溢出/静音/关闭：`OverlayNotificationTest`4。
- #7 输入归属/高优先 owner不进入/无层空栈：`OverlayInputTest.hudPassThrough...`、`OverlayInputTest.marker...`；P116 NEI 联调未做（P116未合）。
- #8 绘制异常一诊断跳层保上一有效帧；超限截断：`OverlayHostTest.painterFailure...`、`OverlayMapProjectionTest.pathAndMarkerBudgets...`。
- #9 关屏重开/重进世界/主题等本地态保留、切维不重算业务：`OverlayHostTest.localViewState...`、`OverlayHostTest.frameCaches...`（仅本地状态/缓存；实机世界重进未测）。
- #10 只读视图/无业务写命令/无世界服务日志 import/无 UI 不加载：静态 import 扫描零命中、P016 ArchUnit全绿、`OverlayViewState`/绘制器无业务端口；无 UI 时不构造宿主/不注册由P107/P114调用方保证（本包无全局静态）；NEI缺失全功能按无NEI依赖。

## 未解决 / 给后继接口

- `OverlayHost` 可供 P108/P107/P014 装配：`attach(HostServices, HostViewport, OverlayViewState)`、`paint(UiSnapshot)`、`invalidate`、`onScreenClosed/onFocusLost/onWorldChanged/onDimensionChanged/onEmergencyStop`、`close`；需 P107 新增覆盖层绘制钩子并实际调用；未改 P107。
- 需 P104/P007 裁决 Overlay passThrough 语义（当前 API 仅 HUD 允许）、P026/P035/P087 typed overlay read-only sections、P104 overlay state slice（当前用 existingPage filters）、P011/P105 language resolver；这些写为 NEED_SHARED_CHANGE，未擅改共享代码。
- P108–P110 弹层/定位、P116 NEI、P147 实机/观感/性能、P142 基准未接；3D 投影/全息归 P088/P099/P100–102。
