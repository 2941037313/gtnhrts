# P107 · MC 屏幕宿主、缩放、IME、输入路由与渲染节流 — 完成加固交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS（运行时）· DONE_PENDING_MERGE**；§3 全部生产文件已落盘/真实 MC/Forge 类型编译通过，无头可测部分/整树绿；不冒称真机/实机通过。
- 分支/worktree：`pkg/P107-ui-host-complete` @ `.agents/worktrees/P107-ui-host-complete`；从 **`rewrite-v2@2f6750bb`**（代码59e2e3b1，90包1784/0）创建，完成后fetch/rebase到**最新本地 `rewrite-v2@b0d3ee33`**（代码含P094合入；该tip可能正在由总控推送，以总控实际fetch为准），最终提交 **`6169436d feat(r2-ui): complete Minecraft UI host, screen and Forge adapters`**，diff `b0d3ee33..6169436d` 仅本包21路径。 
- 执行：杏仁（dsh-l2nba）；2026-12-25 通宵续作。恢复原桃酥 WIP `pkg/P107-ui-host@3f3eea0` 的5 host/2测试/双语lang，补齐原先缺的8 host +3 Forge入口。
- 最终文件（全部§3）：`src/rtsUi/java/com/gtnhrts/rts/ui/host/` **13生产**（HostViewport/HostInputBridge/ImeHostBridge/PointerCapture/RenderThrottle + **HostSceneBuilder/HostServices/HostCommandBridge/McTextMeasurer/McDrawRenderer/McUiHost/McUiScreen/McUiBackend**）；`src/main/java/com/gtnhrts/forge/ui/` **3入口**（ForgeUiBootstrap/UiKeyBindings/UiScreenHooks）；`src/test/java/com/gtnhrts/rts/ui/{UiHostInputTest,ImeHostBridgeTest}.java`（原WIP恢复并给UiHostInputTest加HostCommandBridge回归，7+5=12）；`rtslang/{en_US,zh_CN}/ui.host.lang` 各3键（原WIP恢复）；本交接。**未触碰** `UiBoundaryArchTest`（P016既有，回归3/3绿；原WIP也保持原样），未改 API/P104–P106/P015/P014/build/CI/旧UI/旧测试/其它语言。

## 1. 完成内容

### 原WIP恢复（5 host/2测试/2lang）
- `HostViewport`：调用P106 `Viewport.of` 虚拟像素，指标变化重建 generation；屏幕/UI/overlay同变换；连续fallback仅首条RTS-UI-007；480×270/1280×720/1920×1080/DPR1/1.5/2及非法回退被原测试覆盖。
- `HostInputBridge`：键按/放、char/text、键code0只CHAR一次、鼠标按放移动/滚轮经当前viewport screenToUi；不解释页面语义。
- `ImeHostBridge`：影子组合守卫；composing Enter consume/commit/clear、fresh-input要求、ESC先清、reset/focuslost；无组合信号不伪造commit；5原测试覆盖有/无信号/字符/Esc/focus。
- `PointerCapture`/`RenderThrottle`：capture/pressed/hover/drag重置不续拖；dirty-only同tick至多一次build，多request合并；原测试覆盖。
- `ui.host.lang` en_US/zh_CN原3键：`rts.ui.host.backendUnavailable/renderError/inputError`，UTF-8无BOM同键。P016语言守卫整树绿。

### 新补 8 host
- **HostSceneBuilder**：`attach(HostServices,UiState)`、`buildScene(RenderFrame)→DrawList`、`dispose()`；`RenderFrame(Viewport,ThemeStyle,TextMeasurer,snapshotRevision)`。`loadUnique(ClassLoader,DiagnosticSink)` 用 `ServiceLoader<HostSceneBuilder>`：0→RTS-UI-001 sceneMissing、>1→sceneAmbiguous、异常→sceneProviderError，不随机选/不猜默认；**P108未在主线提供实现/service文件，故当前主线默认无场景→McUiBackend.available=false，无UI fallback，待P108/装配**。
- **HostServices**：仅 `runtime()`（P104 UiRuntime，受控导航/页态/草稿/层栈/命令跟踪）、`commands()`、`theme()`、`text()`、`diagnostics()`、`state()`；不暴露 CommandBus/屏幕/MC/任务/仓储/世界类型。
- **HostCommandBridge**：唯一UI命令出口。`submit(UiCommand)` 用P104 `CommandTracker.begin(command,currentTick,revision)` 去重；仅PLAYER_UI/HOTKEY，非法origin/type/args→RTS-UI-003 `rts.ui.host.inputError` 并结算tracker，不调用bus；requestId UUID则CommandId.parse，否则nameUUIDFromBytes确定性id；RtsCommand name/args透传，dryRun→attributes `"dryRun"="true"`、confirmToken→attributes `"confirmToken"`（不记日志/诊断/不展示）；`CommandBus.execute(command,attributes)` 仅同步受理；accepted=true→UiResult ok=true,pending=true（仅受理，不假装完成），`CommandTracker.onResult`回填；异常/null→拒绝不重试；`acceptResult(UiResult)`跨线程只入队，`tick(tick)`在客户端tick线程应用，P104 `runtime.tick`超时→RTS-UI-008，无自动重发。诊断字段仅requestId/reason，不含参数/令牌/草稿。
- **McTextMeasurer**：真实 `net.minecraft.client.gui.FontRenderer` `getStringWidth`、实例 `font.FONT_HEIGHT`、codepoint→char width，font.scale参数，不读/打印文字。
- **McDrawRenderer**：真实LWJGL `GL11` + MC `FontRenderer`；虚拟坐标按`viewport.pixelsPerUiUnit()/guiScale`统一缩放；FILL/STROKE/ROUND回退/LINE/TEXT(shadow/nonshadow)/ICON占位/裁剪 scissor；颜色取DrawOp/ThemeStyle（icon用theme.argb(TEXT_MUTED)），无硬编码ARGB；glPushAttrib/Matrix并在finally恢复；异常边界捕获发RTS-UI-001 renderError reason=renderFailed，不发异常文本；缺icon每key一次诊断。真实GL调用/字体/裁剪/DPI未在无头测试执行（P147）。
- **McUiHost implements UiHost**：持有HostServices/HostSceneBuilder/FontRenderer/HostViewport/HostInputBridge/ImeHostBridge/PointerCapture/RenderThrottle/McDrawRenderer；`requestRender`仅dirty；`openScreen` P104 openPage+Minecraft.displayGuiScreen(new McUiScreen)，不可用no-op+诊断；`closeScreen`仅当前McUiScreen时displayGuiScreen(null)；`isScreenOpen`；`capturePointer` 同步PointerCapture+真实`Minecraft.mouseHelper.grabMouseCursor/ungrabMouseCursor`（异常诊断）；`setTextInput`记录区域并请求重绘；`publish/clearOverlays`只走P104 runtime并请求重绘；`routeInput` ImeHostBridge→若consumed IME_COMPOSING blocked/stop，否则`runtime.onInput`一次→applyReply(capture/release/textFocus)，异常捕获发inputError；`onScreenOpened/onScreenClosed`清screen/text/pointer/IME/ throttle/runtime.flush；`onFocusLost`分发+清；`onTick`比较revision+request dirty；`drawScreen` dirty时最多1次buildScene，成功缓存lastFrame、失败保留上一帧并发1条renderError；有lastFrame才交McDrawRenderer；`updateViewport` generation变更清瞬态并invalidate。
- **McUiScreen extends GuiScreen**：真实MC适配。`initGui`同步视口+host.onScreenOpened；`onGuiClosed`host.onScreenClosed；`doesGuiPauseGame=false`；`drawScreen`不调用super（无默认背景/无页面绘制），同步当前ScaledResolution scale（仅指标变化才update）→host.drawScreen；`handleKeyboardInput`用LWJGL Keyboard原始事件→HostInputBridge.keyDown/keyUp（F11交super；不调用super其它键以免默认screen吞键/重复），`handleMouseInput`用Mouse事件→mouseDown/Up/Move/Wheel同步pointer，按钮坐标经mc.displayHeight转top-down；modifier位shift1/ctrl2/alt4/meta8；`keyTyped`空避免重复CHAR；`refreshViewport`/`focusLost`供resize/失焦hook调用；不注册NEI/不写页面。
- **McUiBackend implements UiBackend**：id=`default`；构造HostServices/scene/FontRenderer/diag，ownHost只在scene非空；`available=enabled && ownHost!=null && host.available`，scene null构造时诊断RTS-UI-001 backendUnavailable reason sceneMissing；`state=runtime.state()`；`attach/detach`幂等绑定宿主、detach/disable close；`onInput`委派host.routeInput（异常返回blockWorld owner PAGE保守拒）；`tick` runtime.tick+host.onTick；`setEnabled`禁用close+诊断；只有1后端实例、无静态单例/ThreadLocal。
- **UiScreenHooks**（Forge事件）：`@SubscribeEvent onClientTick(ClientTickEvent END)` 自增clientTick+backend.tick（异常→host.onFocusLost）；`onGuiOpen(GuiOpenEvent)`若RTS屏开着被其它Gui替换/替换时通知host.onFocusLost；只转发，不写页面/输入优先级。**无真实EventBus注册在无头测试；未订阅InputEvent/NEI**。
- **UiKeyBindings**：实例级held键状态+ENTRY_KEY=B/COMMANDER_PATTERN_KEY=P常量，isCandidateEntry仅B且无ctrl/alt/meta（shift允许），observe/reset；**不新增Forge配置键/KeyBinding描述/语言键**，只给入口hook用；无屏B候选键的P108 CommanderEntry消费未接。
- **ForgeUiBootstrap**：实例级持有McUiBackend/UiScreenHooks/bindings；`register()`仅backend.available时注册MinecraftForge.EVENT_BUS并attach ownHost，否则false且不注册（无UI fallback）；`dispose` unregister+backend.detach；`registered`；不自行打开屏/不跑页面。**当前R2Boot/R2Runtime/P014未调用它、也未创建HostServices/P108实现；不冒称已接线或实机。**

## 2. 关键接缝 / 已知缺口 / 偏离

1. **P108场景未合入**：实际主线无`HostSceneBuilder`实现/`META-INF/services`；P107按契约`loadUnique`0→RTS-UI-001→backend unavailable、不注册屏/入口（McUiBackend=available false），不伪造场景/空壳View。等P108 CommanderShell（或后继）提供@ServiceLoader实现并由装配注入真实HostServices。测试只用HostSceneBuilder接口/无场景路径，不把无头测试当场景接线。
2. **P014/Forge装配未改（NEED_SHARED_CHANGE）**：ForgeUiBootstrap是实例作用域入口类，但R2Boot/R2Runtime未调用；无InputEvent/NEI/键位注册，无屏B入口未接P108 `CommanderEntry`；McUiBackend自身不注册为P014 `UiBackend`。需P014/P108/P147装配 P014/服务注册 + HostServices实际构造（UiRuntime需Session/Repository/Theme/Text/Diagnostic等由真实模块提供）+ true Forge bootstrap hook；本包按红线不改P014/build。当前状态**完整§3源码与编译，不是完整实机接入**。
3. **真实MC运行时未实机（BLOCKED_MC_TEST_HARNESS）**：r2Test/纯测试无显示窗口/GL上下文/真实FontRenderer/LWJGL Keyboard/Mouse/Forge EventBus/IME/窗口缩放；所有`Mc*`/Forge类只通过真实API类型编译。真实字体度量、GL绘制/裁剪/颜色/DPR/全屏、键盘char/键up/modifier、鼠标按钮/滚轮坐标、指针grab、真实Forge事件、真实中文IME（1.7.10无组合信号；本包只有有信号影子路径和无信号保守路径，**不向平台伪造上联/不称已支持真实中文合成**）均交P147实机。McUiScreen捕获所有键除F11，未调用super.drawScreen，视觉默认背景/键鼠行为未经实机验证；需P147处理与Forge/LWJGL真实兼容。
4. **输入所有权/guard/NEI边界**：宿主只转发并应用P104 `UiInputReply`（blockWorld/capture/release/textFocus），不重排owner/不复制InputOwner；ImeHostBridge影子consume才发IME_COMPOSING；P/Shift+P/rts2 stop仍由core/命令层处理（McUiScreen只转原始事件，不拦P）；无屏B入口/NEI让出/急停优先由P044/P019/P116和P014装配验证，**本包未接autogaurd/未自建NEI监听/未测试真实NEI**。McUiHost.applyReply只在requestTextFocus=true时置textFocus，不清textFocus（除screen close/focuslost）；真实焦点更新由P104/屏幕继续验证。
5. **命令边界**：HostCommandBridge只负责tracker去重/accept/结果入队/tick应用；P015 `CommandBus.execute`返回的 `CommandResult.accepted/data/revision`到UiResult映射采用 accepted→ok+pending、nextRevision=null（防与UI revision混淆）；真实P015异步完成后由拥有者调用`acceptResult(UiResult)`，旧revision/未知request由P104 CommandTracker丢弃并发RTS-UI-008/未知结果诊断。`dryRun/confirmToken`以attributes `"dryRun"/"confirmToken"`透传（P015未冻结属性名；后继若需不同名由集成适配，绝不打日志/诊断）。无bus实际业务执行/审批/任务验证；HostCommandBridge测试用fake CommandBus只证受理不重发/超时008/非法origin/type/跨线程tick应用。
6. **HostViewport指标**：McUiScreen用真实ScaledResolution factor和mc.displayWidth/Height、DPR固定1.0（MC1.7.10)/仅在指标变化update；真实高DPI OS缩放/font.scale变化能否触发refreshViewport需P147。HostViewport原WIP不改，态回路/fallback诊断已被旧测试验证。
7. **Renderer局限**：`FILL_ROUND_RECT`/`STROKE_ROUND_RECT`回退普通矩形/描边（无圆角几何）；LINE用GL_LINES；TEXT位置由DrawOp已排好，使用DrawOp TextStyle color分量；ICON只作主题色矩形占位并每icon一次诊断，无真实贴图。DrawList由P108场景负责像素对齐（P106 PixelAlign），renderer只按viewport scale和GL；只消费style/op颜色，无硬编码ARGB/GL状态泄漏，finally尽力恢复，真实GL异常/驱动及像素输出未测。
8. **语言/资源**：仅恢复原WIP `ui.host.lang` en/zh各3键，UTF-8无BOM同键；未新语言键，异常文本不充当UI文案。P016整树语言/ArchUnit/Source全绿。
9. **未改** `UiBoundaryArchTest`（既有P016），未修改P104/P105/P106/P015/P007/API/build/旧UI/旧测试；旧WIP分支 `pkg/P107-ui-host@3f3eea0` 未改、保留归档。无旧 `com.gtnhrts.*` 新实现（例如未使用旧RtsUiApi/LiquidCommanderScreen）。
10. **无打包/安装/实机/安全认证**；仅代码/compile/测试/整树r2Check。

## 3. 验证（fresh ASCII镜像 `p107-build-ascii`，本会话离线缓存）

| 验证 | 命令 | 实际结果 |
|---|---|---|
| 恢复WIP单编译 | `gradlew.bat compileRtsUiJava --offline` | **BUILD SUCCESSFUL in 3m21s**（旧5文件与当前P104/P106 API相容） |
| 全部生产编译 | `gradlew.bat compileRtsUiJava compileJava --offline` | **BUILD SUCCESSFUL in 2m55s**；13 host（含真实MC `GuiScreen/FontRenderer/ScaledResolution/GL11/Keyboard/Mouse/Minecraft/MouseHelper`）+3 Forge入口（Forge `SubscribeEvent/TickEvent/GuiOpenEvent/MinecraftForge`）真实API类型编译通过。 |
| P107定向 | `r2Test --tests "com.gtnhrts.rts.ui.UiHostInputTest" --tests "com.gtnhrts.rts.ui.ImeHostBridgeTest" --offline` | **BUILD SUCCESSFUL in 1m16s，12/12**：UiHostInputTest **7**（原6+HostCommandBridgeTracker/fakebus去重/非法origin·type拒/跨线程tick/超时008无重发）、ImeHostBridgeTest **5**；0fail/0err/0skip。 |
| Arch边界 | `rtsPureTest --tests "com.gtnhrts.rts.test.arch.UiBoundaryArchTest" --offline` | **BUILD SUCCESSFUL in 48s，3/3**（既有P016 arch；未改其源码）。 |
| **最终整树（rebase b0d3ee33后fresh镜像）** | `r2Check --offline --console=plain` | **BUILD SUCCESSFUL in 4m38s**；`compileJava`/`compileRtsUiJava`/`r2Test`/`rtsPureTest`/`r2Check`实际执行；`rtsPureTest` **248 classes/1068 tests/0fail/0err/0skip**；`r2Test` **170 classes/741 tests/0fail/0err/0skip**（最新基线729+P107新增12）；合计 **1809 PASSED/0 FAILED**；P016 ArchUnit/语言/源全绿。rebase前2f6750bb fresh镜像为pure1068+r2Test728=1796/0，无回归；P094新增测试使基线到729。 |
| 实机 | — | **未实机/未打包**：无GL/字体/真实键鼠/IME/Forge事件/窗口缩放/指针grab/NEI/世界；**BLOCKED_MC_TEST_HARNESS**；需P147 + P108/P014装配。 |

## 回执 / 后继入口

```text
P107 完成加固回执（杏仁）
- 结论：DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS（源码全§3+真实API编译+无头测试/整树绿；实机及P108/P014装配未完成）
- 文件：13 host +3 forge.ui +2测试(7+5)+2 lang(各3键)+handoff；未改P104–P106/P014/API/build/旧源/其他语言/旧WIPpkg
- 测试：P107定向12/12；UiBoundaryArchTest3/3；最终rebase后整树 pure1068/248 + r2Test741/170 =1809/0；P016全绿
- 给P108：实现HostSceneBuilder（ServiceLoader META-INF/services，唯一；attach/buildScene(RenderFrame)/dispose）；仅经HostServices使用runtime/commands/theme/text/diagnostics；画DrawList交McDrawRenderer；不自己建Screen/硬件输入。
- 给P014/P147：装配McUiBackend(id=default)+HostServices(HostCommandBridge(runtime,P015 CommandBus,diag))+ThemeStyle/TextMeasurer/McTextMeasurer(FontRenderer)+真实scene@ServiceLoader；ForgeUiBootstrap.register/dispose需从真实客户端生命周期调用；验证GL/font/键盘鼠标/IME/Esc/pointer/fullscreen/DPR/NEI/no-UI fallback/真实命令重放/过期；未接即无UI fallback(RTS-UI-001)，不冒称已接。
- 已知边界：P108不存在→unavailable；真实MC/Forge仅compile；ImeHostBridge保守影子/1.7.10无真实composition；McUiScreen不super.drawScreen/无默认背景；ICON矩形占位+诊断；attribute key dryRun/confirmToken；NEI/InputEvent/无屏B未接。
```
