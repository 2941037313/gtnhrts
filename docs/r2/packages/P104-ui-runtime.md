# P104 · UI 运行时：页面、路由、层栈、焦点、弹窗、滚动与草稿

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P104 · UI 运行时（页面、路由、层栈、焦点、弹窗、滚动、草稿与导航状态） |
| 模块 / 源集 | `ui` / `rtsUiCore`（纯 Java；零 MC/Forge/Gson/旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 | P0 / W5 / W5-A |
| 实现顺序 / 前置包 | 104 / P002、P007、P012、P015（P015 传递依赖 P009 的 `DataStore`；不新增前置） |
| 写集 | 新增 `src/rtsUiCore/java/com/gtnhrts/rts/ui/core/runtime/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/ui/core/runtime/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.runtime.lang` |
| 完成后状态 | 纯 `UiRuntime` 可承载路由/层栈/焦点/滚动/草稿/命令跟踪与 `ui-state` 持久化；输入优先级与 IME 规则可无头验证；P106/P107/P108/P109 可直接依赖；不读取世界/任务/仓储 |
| 引用不重定义 | `api.ui.*`（C07/P007）、`api.nav.InputOwner`（C03/P003，**不在 api.ui 定义**）、`api.core.CommandOrigin`、`core.store.DataStore`（C09/P009）、`core.scope.ScopeId`、`P012 Clock`/`DiagnosticSink`；不新增 `UiState`/`UiCommand`/`UiInputEvent` 等别名 |

## 1. 四层边界

- **做什么**：拥有 UI 的纯状态与 reducer：页面注册与路由、返回栈、层栈（模态/弹窗/覆盖层模型）、焦点与焦点恢复、滚动偏移、页签/筛选/折叠/焦点/草稿的 `ui-state` 模型、输入归属解析、命令 pending/结果结算；向 P107/P108/P109 提供只读快照与受控写方法。
- **不做什么**：不绘制、不做布局/命中（P106）；不触 MC/Forge/LWJGL、不开屏、不抢指针（P107）；不注册/实现页面业务（P108–P112、P115）；不实现 NEI（P116）；不直接读写 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`；不提交命令到总线（P015/P107）。
- **以什么形式**：纯 Java 类/record/枚举，位于 `com.gtnhrts.rts.ui.core.runtime`；`UiRuntime implements UiState`，只返回不可变 `UiSnapshot`/集合副本；`DataStore` 只经 P009 接口读写 `ui-state`；无可变 `static`、无单例缓存、无 `ThreadLocal`；错误返回稳定码 + 消息键 + 诊断，不把异常文本当 UI 文案。
- **做到什么程度**：`rtsPureTest` 下输入路由、IME、覆盖层层栈、页面态持久化、命令结果与导航测试全绿；C07 U3/U4/U6/U9/U10/U12 与边界 #2/#6/#7/#8/#10 的纯逻辑由本包覆盖；真实输入法/窗口/NEI 与实机渲染由 P107/P116/P147 验证，本包**未实机**。

## 2. 上下文（只读）

- `C07` 全文（`UiState/UiSnapshot/SessionView/UiCommand/UiResult/UiInputEvent/UiInputReply/Overlay/UiHost/Rect/PageId` 以它为准；`InputOwner` 统一取 `com.gtnhrts.rts.api.nav.InputOwner`，C07 不重复定义）、`C03 §4/§6`（控制让出与输入优先级；本包只做 UI 侧路由影子，不改 `PlayerControl`）、`C09 §2/§5/§6`（`ui-state` 作用域、QUARANTINE、原子写）。
- `02 §10/§14`、`04 §2–§5`、`09 ADR-12/17`；`index/packages.csv` P104 行；P007（API FQCN）、P015（命令幂等/`CommandBus` 入口；以 P015 落盘为准）、P009（`DataStore`/`StoreCodec` 签名）。
- 不读旧 `uiCore/uiKit`/旧指挥台源码；旧设计只作反例，不沿用类名、全局静态与字符串定位。

## 3. 精确写集（新增；其它路径一律禁止）

```text
src/rtsUiCore/java/com/gtnhrts/rts/ui/core/runtime/
  UiRuntime.java UiRuntimeConfig.java PageDescriptor.java PageRegistry.java
  NavigationState.java NavigationController.java LayerStack.java
  FocusTarget.java FocusManager.java ScrollState.java ScrollStore.java
  PageState.java PageStateStore.java DraftState.java DraftStore.java
  PendingCommand.java CommandTracker.java InputConsumer.java ImeState.java InputRouter.java
  UiStateSnapshot.java UiStateCodec.java UiStateRepository.java
src/rtsPureTest/java/com/gtnhrts/rts/test/ui/core/runtime/
  UiInputRoutingTest.java UiImeCompositionTest.java UiOverlayStackTest.java
  UiStatePersistenceTest.java UiCommandResultTest.java UiNavigationFocusTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/ui.runtime.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/ui.runtime.lang
```

- 语言键：`rts.ui.runtime.pageNotFound`、`rts.ui.runtime.stateUnreadable`、`rts.ui.runtime.outcomeUnknown`、`rts.ui.runtime.requestPending`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`、旧语言文件、配置总表。
- 禁止：修改 `build.gradle.kts`/`addon.gradle`/CI/旧源码/旧测试/P007 API/其它包文件；新增依赖或 `rtsUiCore` 外类型；`UiState` 暴露 live 对象。

## 4. 类型与契约

- 只引用冻结类型：`api.ui` 的 `UiState`、`UiSnapshot`、`SessionView`、`UiCommand`、`UiResult`、`UiInputEvent`、`UiInputKind`、`UiInputReply`、`UiHost`（仅类型引用，不实现）、`Overlay`、`OverlayKind`、`PageId`、`Rect`；`com.gtnhrts.rts.api.nav.InputOwner`（C03/P003，含 `IME_COMPOSING/TEXT_FIELD/MODAL/POPUP/OVERLAY/NEI/PAGE/WORLD/AUTOMATION_GUARD`）；`CommandOrigin` 取 C01；持久化走 C09 `DataStore`/`Codec` 与 `DataEnvelope`，不新造信封。
- 本包新增的仅是**实现类型**（非 API）：`PageDescriptor(PageId page, String titleKey, PageId parent, int order, boolean defaultPage)`；`LayerStack` 持有 `Overlay`；`InputConsumer { UiInputReply handle(InputOwner owner, UiInputEvent event, InputRouter.Context ctx); }`；`InputRouter.Context` 只读暴露 `ime/layers/focus/pageOpen`。
- `UiRuntime` 公开面（供 P107/P108/P109）：`registerPage/ registerInputConsumer/ unregisterInputConsumer/ onInput/ tick/ updateSession/ flush/ state()/ snapshot()`；子状态经 `navigation()/layers()/focus()/scroll()/pageState()/drafts()/commands()/ime()` 访问。页面/后端不得直接写内部字段。
- 快照 sections（稳定键，全部不可变）：`route`、`layers`、`focus`、`scroll`、`pageState`、`drafts`、`commands`、`pages`；`UiSnapshot.revision` 单调递增，任何可见状态变化才 `+1`，被拒/无副作用调用不加修订。

## 5. 实现规格

- **路由**：`PageId` 合法值为 `home/tasks/recipe/storage/build/settings` 或 `rts.<module>.<page>`（`[a-z0-9._-]`、≤64）；未注册/非法 → 拒绝、发 `RTS-UI-002` 诊断并回退 `home`（无 `home` 则空页，不崩溃）；`open` 先把当前页压入返回栈（容量 `maxBackStack`，默认 16），同页不重复入栈；`back()` 回到上页并恢复该页保存的焦点/滚动；根页 `back()` 返回空并由 P108/P107 关屏；切换页面清除旧页 owner 的覆盖层、释放捕获、保存旧页状态，不丢草稿。
- **层栈**：`publish(Overlay)`、`remove(id)`、`clearOwner(page)`；同 id 更新须同 owner/kind，否则拒绝（`RTS-UI-003` 语义，不改栈）；`modal=true` 且 `passThrough=true` 拒绝；排序 `zOrder` 降序、同 z 按 id 升序，输入只命中顶层可交互层；`SCREEN_MODAL→MODAL`、`POPUP→POPUP`、其余非 `passThrough`→`OVERLAY`，`passThrough` 的 HUD/标记不占输入；`clearOverlays`/关页同步清悬停与捕获。
- **焦点**：每层维护 `FocusTarget(id, owner, focusable, textInput, bounds)`；压层保存旧焦点并聚焦新层首个可聚焦项，弹层恢复旧焦点；Tab/Shift+Tab 只在当前层内循环且跳过不可聚焦/禁用项；`textInput=true` 的当前焦点决定 `TEXT_FIELD`；关闭/失焦清空文本焦点与预编辑；不按物理像素缓存焦点命中（命中由 P106 用同一 `Viewport`）。
- **输入归属（C07 U3/U4）**：严格 `IME_COMPOSING > TEXT_FIELD > MODAL > POPUP > OVERLAY > NEI > PAGE > WORLD`；`AUTOMATION_GUARD` 不进入该链，由 P044/P019 处理。`InputRouter` 按 `ImeState`（组合中）→ 文本焦点 → 层栈 → 外部 `NEI` 声明（`InputConsumer` 注册 NEI，未注册即无声明）→ 页面（已开屏/已开页）→ `WORLD` 解析唯一 owner；仅调用该 owner 的 consumer，其余 consumer 收不到；无 consumer 时返回 `handled=false`、非 WORLD owner `blockWorld=true` 并记诊断，不泄漏到世界。
- **IME**：`ImeState` 仅在 `UiInputEvent.composing=true` 或宿主 `TEXT` 事件下进入组合；`composing` 时 `Enter` 由 `IME_COMPOSING` consumer 上屏/确认候选，绝不交给按钮/页面/命令，返回 `owner=IME_COMPOSING`、`blockWorld=true`；上屏后组合结束，下一次非组合 `Enter` 才可到 `TEXT_FIELD`/`PAGE`；`keyCode==0` 的字符只经 `CHAR`/`TEXT` 通道一次，不合成按键；`Esc` 先清组合（消费、不弹层），再按层栈/路由逐层退出；`FOCUS_LOST`、关页、关屏、切维/急停先清组合、预编辑与指针捕获，再处理其余。
- **指针/捕获**：`InputRouter` 记录 `pressed`/`dragging`/`hover`；consumer 可请求 `capturePointer`/`releasePointer`；`FOCUS_LOST`、关屏、切页、弹模态、`onEmergencyStop` 全部清 `pressed/dragging/hover` 并置 `releasePointer=true`；恢复后不续拖、不续按。
- **命令 pending（C07 U2/U9）**：`CommandTracker.begin(UiCommand)` 以 `requestId` 去重；同 `requestId` 仍 pending 时不得重复提交（返回 `RTS-UI-003`/待核对，不调用网关）；`onResult` 校验 `requestId` 与当前修订/期望修订，旧修订/旧结果丢弃并记诊断，不写新状态；`pending=true` 保持 pending，只由匹配的完成事件/快照结算；超时（`commandTimeoutTicks`，默认 200 tick，用 tick 不读墙钟）→ `RTS-UI-008`，不显示成功、不自动重发；`ok=true` 仅是受理。
- **滚动**：`ScrollStore` 按 `(page, regionId)` 保存 `offset/maxOffset/viewport/content`；`scrollBy/scrollTo` 按内容与视口钳制到 `[0,max]`；内容/视口缩小立即重钳，不产生负偏移/越界命中；由 P106 提供 measure/布局结果、P107/P108 转发滚轮与拖拽；偏移随 `ui-state` 持久化。
- **草稿**：`DraftState { CLEAN, DIRTY, SUBMITTING, SAVED, FAILED }`；`edit` 只置 `DIRTY`；`beginSubmit` 在 `SUBMITTING` 或已有 pending `requestId` 时拒绝重复提交；`markSaved` 清内容；`markFailed(code, messageKey)` 保留文本与原因；关页/重开保留未提交草稿，提交中不被关闭丢弃；失败不自动重试。
- **布局/缩放/NEI 边界**：本包只用虚拟像素坐标（`Rect` 来自 C07），不读屏幕/DPR/缩放，不做物理像素换算（P106/P107）；`NEI` 仅作为外部 owner 声明，不 import NEI 类型、不注册监听；无 NEI 时该声明恒为 false。
- **持久化（C09）**：每页一个 `ui-state` key（`<scope>/ui-state/<pageName>.rtsd`，`navigation` 为保留 name）；`UiStateCodec dataVersion=1`，严格白名单字段；加载失败/损坏/过新/超限 → 保留原件、回退默认页态、`RTS-UI-004` + 底层 `RTS-DATA-*` 诊断、该页进入只读不覆盖；保存失败不覆盖旧文件、保留内存态可重试；不写业务 store、不写日志/文件（走 `DataStore`）；`pageName` 不合法拒绝（`RTS-UI-004`）。
- **错误**：`RTS-UI-002` 页面未注册/路由非法；`RTS-UI-003` 命令/覆盖层/请求被拒；`RTS-UI-004` 页态不可读/不可写；`RTS-UI-008` 已提交未确认超时；诊断字段只放 id/页名/请求 id/修订等白名单项，不放草稿正文/敏感文本。

## 6. 边界表（12 条；每条至少 1 个纯测试）

| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 未注册/非法 `PageId` 或缺失 `home` | `RTS-UI-002`、回退 `home`/空页；返回栈不被破坏 | `UiNavigationFocusTest` |
| 2 | 同页重复 `open`、根页 `back`、栈满 | 不重复入栈；栈满丢最旧项；根 `back` 返回空交宿主关屏 | `UiNavigationFocusTest` |
| 3 | 同 id 覆盖层被异 owner/kind 发布、modal+passThrough、清 owner | 非法发布拒绝且栈不变；`clearOwner` 只清该页；z 序稳定 | `UiOverlayStackTest` |
| 4 | 模态+弹窗+覆盖层+页面同时存在，事件命中多层 | 仅最高优先级 owner 消费；其余 consumer 计数为 0；回复 owner 可核对 | `UiInputRoutingTest` |
| 5 | 组合态按 `Enter`，随后组合结束再按 `Enter` | 首次仅 `IME_COMPOSING` 上屏，不触发按钮/页面/命令；下一次 `Enter` 才到焦点页 | `UiImeCompositionTest` |
| 6 | `Esc` 在组合态/弹窗/模态/页内/根页 | 清组合 → 顶层弹层 → 页内 → 返回/关屏逐层；不跳层、不关玩家窗口 | `UiImeCompositionTest`、`UiInputRoutingTest` |
| 7 | 拖拽/按住中 `FOCUS_LOST`、关页、弹模态、急停 | 清 `pressed/dragging/hover`、`releasePointer=true`；恢复后不续拖 | `UiInputRoutingTest` |
| 8 | 同 `requestId` pending 再提交、旧修订结果、超时 | 不重复提交；旧结果丢弃且不回写；超时 `RTS-UI-008` 不显示成功 | `UiCommandResultTest` |
| 9 | 页态损坏/过新/超限、保存失败 | `RTS-UI-004`；默认页态启动、原件不覆盖、该页只读；其余页正常 | `UiStatePersistenceTest` |
| 10 | 关页/重开、重进世界、提交中关闭 | 页签/筛选/折叠/滚动/焦点/未提交草稿保留；`SUBMITTING` 不重发；失败保留文本 | `UiStatePersistenceTest` |
| 11 | 内容/视口缩小、滚动越界、列表重排后旧偏移 | 偏移重钳到 `[0,max]`，不出现负值或越界命中 | `UiNavigationFocusTest` |
| 12 | 无 consumer 的模态/页面、`AUTOMATION_GUARD`、`WORLD` 事件 | 无 consumer 的 UI owner 不落世界且记诊断；`WORLD` 返回 `handled=false` 交宿主；守卫不进入优先级链 | `UiInputRoutingTest` |

## 7. 施工步骤

1. 先落 `PageDescriptor`/`PageRegistry`/`NavigationState`/`NavigationController` 与 `UiRuntimeConfig`/`UiRuntime` 骨架，编译 `rtsUiCore`；写导航测试（边界 #1/#2）。
2. 再落 `LayerStack`/`FocusManager`/`ScrollStore`，对 `Overlay` 的排序、owner 清理与焦点恢复写表驱动测试；接 `InputRouter` 的 owner 解析与 `InputConsumer` 注册。
3. 落 `ImeState`/`DraftStore`/`CommandTracker`，按 C07 U4/U9 与边界 #5/#6/#7/#8 写失败/恢复用例；所有 tick/超时注入，不读墙钟。
4. 最后落 `UiStateSnapshot`/`UiStateCodec`/`UiStateRepository`（只依赖 C09 `DataStore` 接口与测试内存 fake）、`ui.runtime.lang` 双语键；核对 `UiSnapshot` 不可变与修订单调。
5. 全程不引业务/旧代码；如发现 `DataStore`/`Codec` 签名或 `UiInputEvent` 缺少组合态字段，停工报 `CONTRACT-GAP`/`BLOCKED`，不改 P007/P009。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.core.runtime.*" --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：本包 6 个测试类全绿（每个边界表行至少一正一反）；`r2Check` 在 UI 后继包合入后通过；无 MC/Forge/Gson/旧代码 import。**实机：未做**（纯状态层，无屏幕/输入法/NEI 运行面；由 P107/P147 按 `04 K10` 补）。

## 9. GitHub 交付

- 分支 `pkg/P104-ui-runtime` 从最新 `rewrite-v2` 拉出；只含 §3 写集；提交 `feat(r2-ui): add pure UI runtime state, routing and input ownership`。
- PR 标题 `[P104] UI 运行时：页面、路由、层栈、焦点、弹窗、滚动与草稿`；标签 `r2` `wave-5` `priority-p0` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`，列出 23 个源文件 + 6 个测试 + 2 个语言片段、C07 不变量映射、命令输出、未实机声明、遗留接缝（P107/P108/P109）。

## 10. 红线与回执

- 只写 §3；不改 P007 API、P009/P015、构建/CI/旧 UI/旧代码/他人语言片段；不新增公共 API 类型或 `sealed`；不用可变全局静态/单例缓存/`ThreadLocal`；不读世界/任务/仓储、不写业务 store、不开窗/不发命令；不把异常文本当 UI 文案（用码 + 键 + 诊断）。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增文件；`rtsPureTest` 命令与通过/失败数；实机未做；偏离（无/列表）；未解决（`DataStore`/`Codec` 实际签名、P015 `UiCommand` 提交入口、P107 宿主接线）；给后继接口：`UiRuntime` + `InputConsumer` + 快照 sections，P106 用 `ScrollStore`/`Rect`、P107 用 `InputRouter`/`LayerStack`、P108/P109 用 `NavigationController`/`PageStateStore`/`DraftStore`/`CommandTracker`。
