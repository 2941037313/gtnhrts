# P108 · 指挥台外壳、导航、命令输入与窄窗分页 — 完成加固交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS（真实运行时）· NEED_SHARED_CHANGE(P107/P014 装配/入口) · DONE_PENDING_MERGE**；作为 P107 唯一 `HostSceneBuilder` 已可被真实 `ServiceLoader` 发现并由 P107 attach hotfix 传入 `HostServices` 建出非空 `home` 帧；完整 §3 源码/16 生产编译、12 无头测试和整树 `r2Check` 绿；不冒称真实 MC/P014 端到端或完整 §5 全部行为已实机。
- 分支/worktree：`pkg/P108-ui-commander` @ `.agents/worktrees/P108-ui-commander`，从 `rewrite-v2@ceeb5661` 创建，最终对齐 **`rewrite-v2@920e2905`**（代码 **8650b398**，含 P107 hotfix、P114/ext、P068/C05 等；99包主线）。本交接与提交见下方最终回执。
- 执行：杏仁（dsh-l2nba），2026-12-25 通宵；不自行 merge/push。

## 1. 文件（§3 精确写集；源码清单实为 16 生产，§9 的“15源”为文档计数笔误）

- `src/rtsUi/java/com/gtnhrts/rts/ui/commander/` **16 生产**：
  `Breakpoints.java`, `CommanderLayout.java`, `CommanderViewState.java`, `NarrowWindowPager.java`, `CommanderHeader.java`, `CommanderTabStrip.java`, `CommanderNavigation.java`, `CommanderPage.java`, `CommanderPageContext.java`, `CommanderPageRegistry.java`, `CommanderDialogs.java`, `HomePage.java`, `CommanderEntry.java`, `CommandBar.java`, `CommandInputConsumer.java`, `CommanderShell.java`。
- `src/test/java/com/gtnhrts/rts/ui/commander/` **4 类/12 用例**：`CommanderShellTest`5、`CommanderLayoutTest`2、`CommandInputTest`4、`CommanderEntryTest`1。
- `src/main/resources/META-INF/services/com.gtnhrts.rts.ui.host.HostSceneBuilder` → `com.gtnhrts.rts.ui.commander.CommanderShell`（P108 唯一 provider，public no-arg，真实 ServiceLoader 集成测试覆盖）。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.commander.lang` 各 **16 键**（UTF-8 无 BOM）：`rts.ui.commander.{title,home,tasks,recipe,storage,build,settings,nav.prev,nav.next,nav.page,command.placeholder,command.rejected,command.pending,confirm.title,confirm.ok,confirm.cancel}`。
- 未改 API/rtsApi/构建/CI/P107/P104–P106/P109–P116/他包语言/旧 UI；commander 源码 **零 net.minecraft/cpw.fml/MinecraftForge/org.lwjgl/TaskService/StoragePort/WorldQuery/InteractionPort/CommandBus import**（rg 检查 0 命中；真实 P015 仅经 P107 HostCommandBridge 间接）。

## 2. 已实现/可独立验证

- **CommanderShell implements HostSceneBuilder**：实例级无全局静态；`attach(HostServices,UiState)` 置 services/runtime/diag，建 Dialogs/Navigation/CommandBar，向 P104 注册 home+页面 `PageDescriptor`，page.attach(context)，注册输入消费者；idempotent；`buildScene(RenderFrame)` 以当前真实 `Viewport/ThemeStyle/TextMeasurer/P104 revision` 组单 `DrawList`（header+tabstrip+page+commandbar+footer），页面异常壳边界捕获→RTS-UI-002 诊断+错误占位不拖垮帧；`dispose` 关 overlay、解注册5个 owner、page.dispose；后续注册/命令贡献经 `register(page)`/`contributeCommand(verb,spec,authorized)`，非法/重复/未授权→RTS-MOD-010。
- **真实 P107 集成（hotfix 8650b398 后）**：`realServiceLoaderProviderAttachesThroughP107BackendAndBuildsNonEmptyHomeFrame` 用真实 `ServiceLoader.load(HostSceneBuilder.class)` 取 CommanderShell，交真实 `McUiBackend`（无显示 FontRenderer shim）→ backend.available=true、shell.attached=true、current=home、`shell.buildScene(Viewport 1280×720…)` 返回非空 DrawList/DrawOp。证明 P107 attach bug 修复+本 provider 真正接通无头场景；非 MC/GL 实机。
- **导航/注册/回退**：HomePage 为内置只读落地页（读 current/key 文本/theme token，不读业务）；Registry 稳定排序 home/tasks/recipe/storage/build/settings + `rts.*` 扩展，隐藏/unregister/重复/unauthorized 规则+诊断；`CommanderNavigation` 只经 P104 `openPage/back/navigation state`，无效/隐藏/卸载目标→RTS-UI-002 回 home，不建并行返回栈；P104 flush/reopen 测试用真实 `UiStateRepository/SliceStore` 内存fake证 navigation+home slice。
- **布局/断点/窄窗**：`Breakpoints` 1080/720/480×270；`CommanderLayout` 仅用真实 P106 `Viewport.uiWidth/uiHeight` 生成 header/tabStrip/content/commandBar/footer/tab rects；480×270/640×360/800×450/1280×720/1920×1080 均在界、顺序不重叠、content≥40；`NarrowWindowPager` 每页3、上下界 clamp/follow 当前页/分页计数；`CommanderTabStrip` 用 TextMeasurer ellipsize、ThemeStyle 颜色，窄窗左右保留箭头槽+`n/m`页脚（nav.page+index/count）；不硬编码 ARGB/页内断点；fontScale 1.5 最小窗仍无越界；无真实字体/窗口实机。
- **真实 P106 HitTester 命中/焦点**：每次 `buildScene` 按当前 layout 重建 `HitTester`+`HitRegion`（tab:* z10、pager:prev/next z11 仅存在边界可用、commandBar z20）；`handlePageInput(PAGE)` 的 MOUSE_MOVE 更新 hoverRegion；MOUSE_DOWN 记录 pressedRegion；MOUSE_UP 同 region 才 activate（拖出取消）；命中 tab→P104 open；pager next/prev→目标页首个 tab（P104 open+view.pagerIndex）；commandBar→focus+向 P104 focus layer `commander.command` push/setTargets/focus 真实 TEXT_FIELD。测试用真实 HitRegion 坐标发 neutral mouse事件验证 commandBar focus、hover tab、点 recipe 切页并 blur command、dispose；P107 `CommandInputConsumer` blur 回调 pop focus layer。`cycleTabFocus(forward)` 按可见页序 wrap，更新 `focusedTab`+P104 FocusTarget page层；Tab 键自动物理事件到 P104 FocusManager 的联调未接（方法+neutral测），见缺口。
- **CommanderDialogs/P113 Overlay**：`request` 发布 `OverlayKind.SCREEN_MODAL`、owner=当前页、modal=true、passThrough=false，data 只 titleKey/messageKey/actionId/dangerous/requiresConfirm；`confirm/cancel/takeConfirmed` 单次幂等，重复点击不回调；`confirmToken` 绝不进 Overlay/data/文案/日志；`CommanderShell` 注册真实 P104 `MODAL`/`POPUP` consumer `handleConfirmationInput`：active dialog 时 Enter→confirm+resolve+drain（仅一次提交）、Esc→cancel+resolve 不发命令、其他键消费且 blockWorld 不落页/NEI/世界（无 active 返回 null交默认）。测试直接+MODAL Enter+同级 POPUP Esc。
- **命令输入 CommandBar**：P106 `TextInputModel`，focus 由 hit/外部调；组合 `TEXT composing` 只存 preedit 不写提交/不发，组合 Enter commit preedit 只上屏，下一次非组合 Enter 才解析/提交一次；`CHAR keyCode0` 一次；聚焦时 B/P/K 可打印为字符不触发入口；未知 verb 保留草稿→RTS-UI-003/`command.rejected`；仅 specs 声明的 verb→P015 type/args（`k=v`），不脚本不执行；经 P107 `HostCommandBridge.submit`；每次意图新 requestId，accepted pending→`command.pending`，同 pending 再次 Enter/重提不发；异步 `acceptResult` 仅匹配 last id 释放，无自动重试；timeout由 P104 tracker RTS-UI-008；`requiresConfirm` 先发 ConfirmRequest（id cmd-confirm-n、titleKey/actionId/危险）不提交，确认后以 attrs `confirmToken` 原样交 bus，取消 0 调用；specs 只在内存，token不记历史/不显示。
- **草稿/历史同步真实 P104 DraftStore**：CommandBar 每次编辑/IME commit/发送/blur 触发 shell `persistCommandState` → `runtime.drafts().edit(home,"commander.draft"|"commander.history",content,0L)`（内容未变不重写）；history仅verb字符串、默认20条、去连续重复，token/args不入history；attach时从 `runtime.drafts().find(home,field)` 恢复 view.draft/history+CommandBar text；`UiRuntime.flush` 后新建 runtime+shell同 store 验证 draft/verb history 恢复（12测之一）。
- **入口 CommanderEntry**：仅接收候选 `KEY_DOWN B(66)`；后端不可用/已开屏/文本焦点/组合态/NEI/TEXT_FIELD/IME_COMPOSING/MODAL/POPUP/OVERLAY/急停/modifier ctrl-alt-meta/非B 全拒；Shift+B可候选；接受时上次页若 available predicate真否则 home；不装全局监听、不抢输入。shell `offerScreenEntry` 调用该门并 navigation.open 候选目标；测试逐gates。
- **安全/边界**：无业务服务/世界/仓储/Task import；页面只获取 CommanderPageContext（snapshot/theme/text/pageState/draft/submit/confirm/publish own overlay/clear own），不暴露 CommandBus/UiRuntime/MC；诊断 fields 不含草稿/参数/token/坐标；P113绘制不重造；UI无后端时只 core，本包不加载（P107 host不实例化/调用）；异常只标准既有码 RTS-UI-001/002/003/004/007/008/MOD-010，无新RTS码。

## 3. 验证（fresh ASCII 镜像 `p108-aligned-ascii`，基最新 `920e2905`）

| 验证 | 命令 | 实际结果 |
|---|---|---|
| commander 定向 | `gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.commander.*" --offline --console=plain` | **BUILD SUCCESSFUL in 4m51s，12/12**：CommanderShellTest5、CommanderLayoutTest2、CommandInputTest4、CommanderEntryTest1；0fail/0err/0skip；含真实 ServiceLoader+McUiBackend attach integration、P106 HitTester clicks、DraftStore flush/reopen、MODAL/POPUP。 |
| 最终整树 | `gradlew.bat r2Check --offline --console=plain` | **BUILD SUCCESSFUL in 2m29s**；`rtsPureTest` **260 classes/1127 tests/0fail/0err/0skip**；`r2Test` **191 classes/839 tests/0fail/0err/0skip**（最新主线基线827+P108新增12）；合计 **1966 PASSED/0 FAILED**；P016 ArchUnit/语言/源规则全绿。 |
| 实机 | — | **未做实机/未打包**：无真实MC屏幕/GL/字体/键鼠/Forge事件/窗口缩放/中文IME/NEI/真实P014/P108装配；BLOCKED_MC_TEST_HARNESS。 |

## 4. 必须保留的缺口 / 偏离（不虚称全部§5完整）

1. **P107/P014 无屏 B 入口/屏幕打开仍 NEED_SHARED_CHANGE**：P107 hotfix只解决 scene.attach；`HostServices`没有 `openScreen/UiHost`回调、`McUiBackend`未把候选B转给 `CommanderEntry`，`McUiScreen`只在屏幕已开后转原始输入；`ForgeUiBootstrap`仍未由R2Boot/P014注册/订阅InputEvent，无真实UI模块装配/P109–P115页面加载/控制器实例注入。CommanderEntry只做真实候选门，offerScreenEntry仅navigation.open不实际displayGuiScreen；真实无屏B/NEI并存/急停交P014+P147，绝不装全局监听绕过。
2. **真实MC/Forge/GL/IME/窗口 BLOCKED_MC_TEST_HARNESS**：全部 neutral/fake runtime无显示；真实GL拷贝/字体/键鼠/组合输入中文IME/窗口缩放DPR/NEI焦点/P014装配待P147；1.7.10无真实composition信号，组合路径仅neutral事件测。
3. **P108 §5 细分未全达**：①Tab/Shift+Tab物理键未接P104 InputRouter focusNext/Previous，仅提供 `cycleTabFocus`公开方法+neutral测试；焦点恢复仅 `focusedTab`字段/P104 FocusTarget设置，重开真实screen后自动恢复未实机；滚动/折叠/筛选/主题语言切换后的布局保持未有专项实现/测试（P104 stores可用但shell未消费全部）；②页签/箭头/命令栏鼠标仅neutral PAGE consumer+HitTester验证，真实McUiScreen mouse→P104 owner/overlay capture下优先级未实机；③CommandBar specs需P114/页面显式 `contributeCommand(verb,spec,requiredConfirm,danger,confirmToken)`，尚未自动消费P114 `ModuleCommandHost/UiCommandContribution` catalog；未知默认全UI003；confirmToken来源/Spec配置由集成方提供，token只存spec内存；④CommandHistory草稿已同步P104 DraftStore并flush/reopen测；但pager/focus/commandBarOpen未持久化，历史仅verb去重非完整20条UI滚动列表；⑤Dialogs确认键已接MODAL/POPUP Enter/Esc neutral，但真实点击确认/取消由P113 OverlayHost/P114 UI按钮回调到 confirm/cancel API 未联调；Overlay rect固定(120,80,240,110)未按窄窗/Theme自适应；⑥文本/语言只文件+绘制key，无P105/P011翻译服务/缺键RTS-UI-005实测；Theme换style需由Host/装配传新RenderFrame（buildScene消费frame theme/text，但本实例无主题订阅）；⑦`RTS-UI-002`页面回退/未注册已测，`RTS-UI-004`读失败仅catch诊断；flush写失败由P104/E2E；⑧P109–P115真实页面/NEI/P113绘制由各包/装配未合，Home只只读占位。
4. **模板真实实现 vs 页业务**：HomePage只最小只读标题/key文本；CommanderHeader显示session worldKey/automation/rev（状态字段非业务服务）；页面渲染/输入/业务由P109–P115提供，本包不写页面实现/不 import任何页面服务。
5. **P107 hotfix阶段已单独结案`8650b398`**不计新包；本包只计P108新增。无实机/打包/安全认证。

## 5. 回执 / 后继入口

- 结论：`DONE_WITH_CAVEAT`（无头源码/编译/12测/整树绿；真实MC/P147与P107/P014共享装配仍未完成；明细见§4）。
- 给P109–P115：实现 `CommanderPage`（page/titleKey/order/attach(context)/render(Canvas2D,PageFrame)/input()/dispose），经 `shell.register(page)` 或 P114贡献，Context只读snapshot/theme/text/pageState/draft+submit/confirm/publishOverlay/clearOwnOverlays；命令规范用 `shell.contributeCommand("verb", CommandSpec("area.action",requiresConfirm,dangerous, confirmToken), authorized)` 声明，P114 catalog需装配适配。
- 给P107/P014/P147：需受控无屏B入口转发+HostServices/assembly openScreen、真实McUiBackend/HostServices/theme/text/commandBus/scene装配、Forge生命周期register；实机验证 hit tabs/pager/commandbar、IME组合/Enter、MODAL Esc/Enter、DraftStore flush/reopen、NEI让出；未接前只无头能力可用。
- 经典命令：`gradlew.bat r2Check --offline --console=plain`；定向 `r2Test --tests "com.gtnhrts.rts.ui.commander.*" --offline`。
