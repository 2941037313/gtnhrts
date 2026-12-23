# P107 · MC 屏幕宿主、缩放、IME、输入路由与渲染节流

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P107 · MC 屏幕宿主（屏幕/覆盖层宿主、虚拟像素、IME、输入所有权、命令出口与渲染节流） |
| 模块 / 源集 | `ui` / `rtsUi`（唯一 MC 宿主，可依赖 MC/Forge）+ `src/main/java/com/gtnhrts/forge/ui/**`（Forge 客户端入口） |
| 重要度 / 波次 / 并行组 | P0 / W5 / W5-B |
| 实现顺序 / 前置包 | 107 / P029、P104、P106（CSV）；输入/命令/主题接缝取 P003、P007、P015、P019/P044、P105 |
| 写集 | 新增 `ui/host/**`、`forge/ui/**`（仅三入口）、宿主无头测试、`arch.UiBoundaryArchTest`、`ui.host.lang`；不写页面/覆盖层/NEI |
| 完成后状态 | 默认 `UiBackend`（id=`default`）与唯一 MC 屏幕可开合；虚拟像素、IME、单 owner、命令出口、渲染节流可无头验证；P108 场景经 `HostSceneBuilder` 接入；无 UI 时核心兜底不受影响 |
| 引用不重定义 | `api.ui.*`（C07/P007）、`api.nav.InputOwner`（C03/P003，**不在 api.ui 定义**）、`api.core.CommandOrigin`、P015 `CommandBus`、P104 `UiRuntime`、P105 `ThemeStyle`、P106 `Viewport/DrawList/TextMeasurer`；不新建 `RtsUiBackend` 等别名 |

## 1. 四层边界
- **做什么**：MC 屏幕/窗口生命周期、`Viewport` 构建与重建、键鼠/字符/滚轮/焦点/IME 事件转换与 `UiInputReply` 执行、指针捕获、渲染节流、`DrawList`→MC 绘制、`TextMeasurer`、UI 命令唯一出口、覆盖层宿主钩子、异常边界与诊断；默认 `UiBackend` 持有 P104 `UiRuntime`。
- **不做什么**：不写页面外壳/导航/页面业务（P108–P115）；不实现输入优先级/层栈/焦点/命令跟踪（P104）；不做布局/命中/主题值/控件（P105/P106）；不绘制覆盖层/HUD 内容（P113）；不实现 NEI（P116）；不解析/执行命令（P015/core）；不读任务/仓储/世界（U1/U7）；不改 API/build/CI/旧 UI；不定义配置键/语言总表。
- **以什么形式**：`com.gtnhrts.rts.ui.host` 适配类 + `com.gtnhrts.forge.ui` 三入口；`HostSceneBuilder` 经 `ServiceLoader` 取唯一实现（P108）；无全局静态/单例/ThreadLocal；回调边界 try/catch；同一时刻仅 1 个 `UiBackend`，切换需重启（ADR-11）。
- **做到什么程度**：`rtsUi` 可编译；`UiHostInputTest`/`ImeHostBridgeTest`/`UiBoundaryArchTest` 绿；`r2Check` 绿；真实字体、窗口缩放、真实中文 IME、NEI、指针捕获由 P147 实机项验证，本包**未实机**。

## 2. 上下文（只读）
- C07（U3/U4/U5/U7/U10/U12、`RTS-UI-001/003/005/007/008`）、C03 §4/§6（`InputOwner` 与让出）、C01（`CommandOrigin` 仅 `PLAYER_UI/HOTKEY`）、P007、P104 §4–§5、P105 §4–§5、P106 §4–§5、P015 命令入口、P019/P044 急停与 `AUTOMATION_GUARD`、P113 覆盖层、P116 NEI、P147 实机；不读旧 `LiquidCommanderScreen`/`RtsUiApi`/旧 ui、forge 源码，不沿用旧类名/静态/散落输入规则。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P104 运行时 | 持有 `UiRuntime`；调用 `onInput`/`tick`/`flush`；应用 `UiInputReply`；只读 `state()` | 路由/层栈/焦点/IME 状态/命令跟踪；不触 MC/窗口/指针 |
| P108 外壳 | `HostSceneBuilder`（场景构建）与 `HostServices`（命令/主题/文本/诊断/运行时访问）；`ServiceLoader` 单实例 | 实现 `HostSceneBuilder`、页面容器、B 入口、命令输入与确认弹层；不实现屏幕/输入转换 |
| P113 覆盖层 | 宿主渲染钩子、同一 `Viewport` 与 z 序；`publish/clearOverlays` 落 P104 层栈 | 唯一覆盖层/HUD 绘制方；不自建输入捕获 |
| P116 NEI | 事件转发与 `owner=NEI` 让出；不 import NEI、不注册 NEI 监听 | NEI 探测/按钮/收藏/搜索回退/待解析 key 清理 |
| P015 命令 | `HostCommandBridge` 为唯一 UI 出口 | 幂等、校验、权限、确认令牌、pending 结算；UI 不执行 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/host/
  McUiBackend.java McUiScreen.java McUiHost.java HostViewport.java HostInputBridge.java
  ImeHostBridge.java PointerCapture.java McTextMeasurer.java McDrawRenderer.java
  RenderThrottle.java HostCommandBridge.java HostSceneBuilder.java HostServices.java
src/main/java/com/gtnhrts/forge/ui/
  ForgeUiBootstrap.java UiKeyBindings.java UiScreenHooks.java
src/test/java/com/gtnhrts/rts/ui/{UiHostInputTest,ImeHostBridgeTest}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/arch/UiBoundaryArchTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.host.lang
```
- 语言键：`rts.ui.host.backendUnavailable`、`rts.ui.host.renderError`、`rts.ui.host.inputError`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`、旧语言/配置总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P104–P106 文件；新增依赖、`rtsApi` 公共类型、配置键；在页面/宿主硬编码主题色；在 `rtsUiCore`/`rtsUiKit` 引入 MC/Forge。

## 4. 类型与契约
- 冻结引用：`UiBackend{id,available,state,attach,detach,onInput,tick}`、`UiHost{requestRender,openScreen,closeScreen,isScreenOpen,capturePointer,setTextInput,publish,clearOverlays}`、`UiInputEvent/UiInputKind`、`UiInputReply`、`Rect/Overlay/PageId`、`UiCommand/UiResult`、`CommandOrigin`；`InputOwner` 只从 `com.gtnhrts.rts.api.nav` 取；`UiBackend.state()` 返回 P104 `UiRuntime`（只读视图）。
- 本包实现类型：`McUiBackend`（id=`default`，持有 `UiRuntime`+`HostServices`+`HostSceneBuilder`）、`McUiScreen`（MC `Screen` 适配）、`McUiHost`（`UiHost` 实现）、`HostViewport`、`HostInputBridge`、`ImeHostBridge`、`PointerCapture`、`McTextMeasurer`、`McDrawRenderer`、`RenderThrottle`、`HostCommandBridge`、`HostSceneBuilder`、`HostServices`；均为实现类型，不进 `rtsApi`。
- `HostSceneBuilder`：`attach(HostServices, UiState)`、`buildScene(RenderFrame)` 返回 `DrawList`、`dispose()`；`RenderFrame` 仅含 `Viewport`、`ThemeStyle`、`TextMeasurer`、快照修订；P108 `CommanderShell` 为唯一实现，`ServiceLoader` 发现 0 个→`RTS-UI-001` 走无 UI 兜底，>1 个→拒绝并诊断，不随机选。
- `HostServices`：`commands()`（`HostCommandBridge`）、`theme()`、`text()`、`diagnostics()`、`runtime()`（受控读写：导航/页态/草稿/层栈/命令跟踪）；命令只经 `HostCommandBridge.submit(UiCommand)`；页面与外壳不得拿到 `CommandBus`、屏幕或 MC 类型。
- 不新增 `api.*`/`rtsApi` 类型；不把 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/MC 类型带入 `HostServices` 或页面上下文；不复制 `InputOwner` 枚举。

## 5. 实现规格
- **输入/输出**：`HostInputBridge` 把 MC 键按/键放/字符/鼠标按下/抬起/移动/滚轮/失焦转 `UiInputEvent`，鼠标坐标先经 `HostViewport.screenToUi`；`KEY_DOWN` 与 `CHAR` 不重复投递，`keyCode==0` 仅走 `CHAR/TEXT` 且只发一次；修饰键/按钮/滚轮原样映射；每个物理事件只调一次 `onInput`；`McUiHost` 执行 `blockWorld`、`capturePointer`、`releasePointer`、`requestTextFocus`、`stopPropagation`；宿主不解释页面语义、不二次分发。
- **优先级/守卫**：优先级冻结为 `IME_COMPOSING > TEXT_FIELD > MODAL > POPUP > OVERLAY > NEI > PAGE > WORLD`，由 P104 `InputRouter` 判定；宿主不重排、不抢 owner；`AUTOMATION_GUARD` 由 P044/P019 在 UI 链前仅拦物理输入，急停/菜单/暂停不被拦；合成输入不进 UI 链；`P`/`Shift+P`/`/rts2 stop` 归 core，宿主不吞不拦；无屏 B 入口只转发候选键，由 P108 `CommanderEntry` 消费，NEI/TEXT_FIELD/IME 优先。
- **IME**：`ImeHostBridge` 跟随当前文本焦点维护组合态/预编辑；`composing=true` 的 `Enter` 只上屏/确认候选并由 `IME_COMPOSING` 消费，绝不触发按钮/搜索/下单/发送；下一次非组合 `Enter` 才可到焦点/页面；`keyCode==0` 字符只经字符通道，一次不重不漏；`Esc` 先清组合与候选再逐层退出；失焦、关页、关屏、切维、急停先清组合/预编辑/按键缓冲；预编辑仅显示（P106 `TextInputModel`），不写提交值；平台不提供组合信号时不得伪造上屏，一次提交后须收到新的非组合输入才允许 `Enter` 触发动作；`ImeHostBridgeTest` 覆盖有信号/无信号两条路径。
- **缩放/命中**：`HostViewport` 用 P106 `Viewport.of(fw, fh, guiScale, dpr)` 生成虚拟像素；帧缓冲/窗口尺寸、GUI 缩放、DPR、全屏、`font.scale` 变化立即重建并同帧生效；绘制、命中、滚动、拖拽、覆盖层、NEI 对齐共用同一变换；不按物理像素缓存布局/命中；鼠标与拖拽每次按当前 `Viewport` 换算；`<480×270` 或非法尺寸触发 P106 fallback，宿主每段连续回退只发 1 条 `RTS-UI-007`；覆盖 480×270、1280×720、1920×1080 与 DPR 1/1.5/2。
- **渲染/节流**：`requestRender` 仅置脏；每帧至多 1 次 `buildScene`+绘制，多请求合并；`tick` 每客户端 tick 一次，驱动 P104 超时与 P106 动画，不用墙钟；`McDrawRenderer` 消费 `DrawList`，裁剪/像素对齐（P106 `PixelAlign`）、MC 字体、图标占位+诊断、颜色只取 `ThemeStyle`，不硬编码 ARGB/GL 状态；P113 覆盖层渲染钩子在页面之后按 z 序调用；渲染/文本度量/输入回调异常在边界捕获并计 1 条诊断，保留上一有效帧/占位，不拖垮帧或主线程；不在构造器渲染。
- **命令出口**：`HostCommandBridge.submit(UiCommand)` 经 P104 `CommandTracker` 去重后交 P015 `CommandBus`；仅 `PLAYER_UI/HOTKEY`；`requestId` 幂等，同 id 仍 pending 时拒发；`dryRun`/`confirmToken` 原样透传，不展示、不记日志；`ok=true` 仅受理；旧 revision/未知请求 id 的结果丢弃+诊断；超时按 tick 记 `RTS-UI-008`，不自动重发、不显示成功；未知/非法/过期令牌按 `RTS-UI-003` 回填；结果回填 `UiRuntime` 命令跟踪并驱动重绘；跨线程结果排队到客户端 tick 应用，UI 状态只由主线程改；UI 不执行命令。
- **生命周期/无 UI**：`McUiBackend.available()` 在 UI 禁用、依赖/资源缺失、场景缺失、初始化失败时为 false；此时不注册屏幕/入口键/NEI 监听，`RTS-UI-001` 提示原因，core 的 `P`/`Shift+P`/`/rts2 stop`/提示/日志照常；`attach/detach` 幂等；关屏、被他人 `setScreen` 替换、切维、急停均清组合/预编辑/指针捕获/pressed/hover/drag 并 `flush` `ui-state`，不丢草稿，恢复后不续拖；不可用时 `openScreen` no-op+原因；不开线程。
- **NEI/错误**：宿主不 import NEI、不注册 NEI 监听、不刷物、不读 NEI 收藏；NEI 拥有输入由 P116 经 P104 `InputConsumer` 声明，`owner=NEI` 时 B/P/K 不进 RTS、`Esc` 只让 NEI 失焦；NEI 缺失无专属分支，RTS 搜索/收藏/树/下单/覆盖层全可用；错误码只用既有：`RTS-UI-001`（不可用/初始化/场景缺失）、`RTS-UI-007`（视口回退）、`RTS-UI-005`（主题/文本缺失回退默认/英文，P105/P011 发出）、`RTS-UI-003/008`（命令）；`RTS-UI-006` 由 P116 发；不新增 `RTS-*` 码；诊断字段仅 id/reason/页/修订/请求 id 等白名单，不含草稿、命令参数、`confirmToken`、坐标、聊天、异常文本；异常文本不充当 UI 文案。

## 6. 边界表（9 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 窗口/GUI 缩放/DPR/全屏/字体缩放变化后点击、拖拽、滚动 | 同帧重建 `Viewport`；绘制/命中/滚轮/拖拽/覆盖层同一变换，无 1 帧错位；覆盖 480×270、1280×720、1920×1080 与 DPR 1/1.5/2；`<480×270` 回退并发 1 条 `RTS-UI-007` | `UiHostInputTest`、`UiLayoutHitTest`（P106） |
| 2 | IME 组合态按 `Enter`，随后组合结束再按 `Enter` | 首次仅 `IME_COMPOSING` 上屏/确认候选，不触发按钮/搜索/下单/发送；下一次非组合 `Enter` 才到焦点/页面 | `ImeHostBridgeTest`、`UiImeCompositionTest`（P104） |
| 3 | `keyCode==0` 字符与按键同到、组合上屏 | 字符只经 `CHAR/TEXT` 一次，不重复/不漏；上屏不重复插入 | `ImeHostBridgeTest`、`UiImeCompositionTest`（P104） |
| 4 | 组合态/弹窗/模态/页内/根页按 `Esc` | 先清组合与候选，再按层栈与路由逐层退出；仅根页 `back` 才关屏；不跳层 | `ImeHostBridgeTest`、`UiInputRoutingTest`（P104） |
| 5 | 拖拽/按住中失焦、切屏、切维、关页、急停 | 释放捕获、清 hover/pressed/drag/组合/预编辑；恢复后不续拖；急停不被 UI/IME/模态拦截 | `UiHostInputTest`、`UiInputRoutingTest`（P104） |
| 6 | NEI 搜索框聚焦按 B/P/K、`Esc`；NEI 缺失启动 | NEI 拥有输入时 RTS 入口/快捷键不触发（急停除外）；`Esc` 仅 NEI 失焦；宿主零 NEI import/监听；无 NEI 时 RTS 全可用 | `NeiHostRoutingTest`（P116）、`NeiFallbackTest`（P116） |
| 7 | 后端不可用/场景缺失/UI 禁用/无后端 | 不开屏、不注册入口/监听；`RTS-UI-001`；core 的 `P`/`Shift+P`/`/rts2 stop`/提示/日志可用 | `UiNoBackendFallbackTest`（P114）、`UiHostInputTest` |
| 8 | 渲染/输入/命令回调抛异常；同 `requestId` 重复提交、旧结果晚到、超时 | 仅 1 条诊断，帧/事件链/主线程继续并保留上一有效帧；不重复发、旧结果丢弃、超时 `RTS-UI-008` 不显示成功 | `UiHostInputTest`、`UiCommandResultTest`（P104） |
| 9 | 页面/渲染代码试图 import 世界/任务/仓储实现或 MC；宿主直读业务 | 无访问权；只读快照+`UiCommand`；宿主仅经 `HostServices` 暴露白名单能力 | `UiBoundaryArchTest` |

## 7. 施工步骤
1. 先落 `HostViewport`/`RenderThrottle`/`McDrawRenderer`/`McTextMeasurer`、`McUiScreen`/`McUiHost` 骨架与 `HostInputBridge`/`ImeHostBridge`/`PointerCapture`；`UiHostInputTest` 覆盖缩放/命中、节流、捕获清理，#2–#5 交 `ImeHostBridgeTest`。
2. 接 P104 `UiRuntime`：`onInput`/`tick`/`flush`、`HostSceneBuilder` ServiceLoader、`HostCommandBridge` 接 P015；覆盖 #6–#8；NEI 声明与无 UI 用例交 P116/P114 联调。
3. 落 `ForgeUiBootstrap`/`UiKeyBindings`/`UiScreenHooks`（仅注册与转发，不写页面语义）与 `ui.host.lang` 双语键；跑 `r2Check`、`UiBoundaryArchTest`；冻结类型/签名不足（`UiInputEvent` 缺组合态、`UiHost` 缺能力、P015 无提交入口）→ 停工报 `CONTRACT-GAP`/`BLOCKED`，不改 C07/P007/P104/P015；实机项交 P147。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.UiHostInputTest" --tests "com.gtnhrts.rts.ui.ImeHostBridgeTest" --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.arch.UiBoundaryArchTest" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：宿主测试与 ArchUnit 绿；`r2Check` 在 P108–P116 合入后通过；`ui.host`/`forge.ui` 零硬编码 ARGB、零 NEI import、零页面实现 import；无 UI 兜底与实机由 P114/P147 验收，本包**未实机**。

## 9. GitHub 交付
- 分支 `pkg/P107-ui-host` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add Minecraft UI host, viewport, IME bridge and render throttling`。
- PR 标题 `[P107] MC 屏幕宿主、缩放、IME、输入路由与渲染节流`；标签 `r2` `wave-5` `priority-p0` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：13 源 + 3 入口 + 2 无头测试 + 1 ArchUnit + 2 语言片段、C07 U3/U4/U5/U7/U10/U12 映射、`HostSceneBuilder`/`HostCommandBridge` 接缝、命令输出、未实机声明；不合并、不 force push；发现缺口→`CONTRACT-GAP`/`BLOCKED`。
- 不改 P108–P116 文件、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段。

## 10. 红线与回执
- 红线：只写 §3；不写页面业务/导航/输入优先级/布局/主题值/覆盖层绘制/NEI；不改冻结 API、`rtsApi`、构建、CI、旧 UI/旧测试/他人语言片段；不新增配置键；不建 `RtsUiBackend` 别名；不引入团队/服务端类型/协议；不把异常文本当文案；无全局静态/单例/ThreadLocal；不自动重发命令、不伪造成功、不绕过 IME/NEI；不直读任务/仓储/世界。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`rtsPureTest`/`r2Check` 命令与通过/失败数；实机“未做（交 P147）”；偏离（无/列表）；未解决（P108 场景装配、P015 提交入口、P116 NEI 声明、P114 无 UI 用例）；给后继接口：`HostSceneBuilder`、`HostServices`、`HostCommandBridge`、`ImeHostBridge`、`HostViewport`、`UiHostInputTest` 向量。
