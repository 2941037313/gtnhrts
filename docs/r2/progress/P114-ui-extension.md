# P114 · 插件页宿主、贡献注册与 UI 后端兜底 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_API_INTEGRATION · 未实机 · 待豆沙预复核/山楂终审**
- 分支/worktree：`pkg/P114-ui-extension` @ `.agents/worktrees/P114-ui-extension`
- 基线：从总控指定 `rewrite-v2@78ecd202`（代码 `5c0fb697`，96包）新建；后 merge 最新主线 `rewrite-v2@4620721c`（含 P113 整改、P042 等）于 `895e7451`；最终 HEAD 见回执。
- 执行者：年糕（dsh-3）；2026-12-25 23:05 开工，23:27 完成；不自行 merge/push。

## 写集（严格 §3，新增 23 文件 + 本交接 = 24）

- `src/rtsUi/java/com/gtnhrts/rts/ui/ext/` **17 生产源文件**：`UiExtensionPoints, UiExtensionHost, ExtensionRegistryAdapter, ContributionValidator, ContributionIndex, UiPageContribution, UiPanelContribution, UiOverlayContribution, UiCommandContribution, ModulePageHost, ModulePanelHost, ModuleOverlayHost, ModuleCommandHost, UiBackendRegistry, UiBackendSelection, NoUiFallback, UiExtensionViewState`。
- `src/test/java/com/gtnhrts/rts/ui/ext/` **3 测试类 10 @Test**：`UiExtensionRegistryTest` 4、`UiExtensionConflictTest` 3、`UiExtensionLifecycleTest` 3。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/ui/UiNoBackendFallbackTest.java` **1 类 3 @Test**。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.ext.lang` **2 文件**，各 **15 同键**（title/page.unavailable/page.conflict/panel.empty/overlay.unsupported/command.unknown/command.denied/backend.unavailable/backend.selected/backend.none/backend.restartRequired/contribution.rejected/module.disabled/data.retained/state.unavailable 的 `rts.ui.ext.` 前缀）；UTF-8 无 BOM；未改其它语言/总表。
- 本交接：`docs/r2/progress/P114-ui-extension.md`。
- **未修改** API/P007/P008/P015/P104/P107/P108/P113/P115/P026/P035/P087/build/CI/旧 UI/旧测试/共享 README/他包；无新 API 类型/PageId/RTS 码/权限枚举/命令 handler/服务端/团队/网络/新依赖；无 MC/Forge/业务/世界/日志/NEI import；无全局静态/单例/ThreadLocal/线程/墙钟。`ui.ext` 只消费真实 API `ExtensionRegistry/Contribution/ExtensionPoint/ModuleId/ModuleState/PageId/Overlay/OverlayKind/OverlayZOrder/UiBackend/UiRuntime/PageDescriptor/PageStateStore/DraftStore`。

## 实现摘要

- **`UiExtensionPoints`**：四个冻结点 PAGE/PANEL/OVERLAY/COMMAND，ID `rts.ui.page/panel/overlay/command`，type 与贡献 record 一致；`ALL` 不可变、`known` 严格 ID+type；不新增点。
- **贡献 record**：`UiPageContribution(page,owner,titleKey,order,priority,PageFactory)` 带本包嵌套 `PageFactory/PageFactory.PageSurface/PageContext`；`UiPanelContribution(UiPanelId id,owner,hostPage,titleKey,order,priority,UiPanelFactory)` 带包内嵌套 `UiPanelId/PanelSurface/PanelContext`；`UiOverlayContribution(id,owner,OverlayKind kind,zOrder,passThrough,OverlayDataFactory)` 工厂返回只读 `Map<String,Object>` 静态数据；`UiCommandContribution(type,owner,labelKey,List<String> argKeys,dangerous,requiresConfirm)` **无 handler/token/参数值字段**。全部不可变拷贝。
- **`ContributionValidator`**：纯函数返回拒绝原因 token，不抛穿；owner 合法且等于 caller（caller 可为协调者 null）且 `ModuleState.ENABLED`；页面 `rts.<module>.<page>` + 实际 `PageRegistry.isValidPageId`（固定 home/tasks/recipe/storage/build/settings 不匹配扩展前缀、不新增 PageId）；面板/覆盖层/命令必须落在 `rts.<module>.` 命名空间，panel/overlay 形状、页面 order≥0、titleKey 非空；overlay kind/zOrder 有限≥0≤2000、`passThrough` 仅 HUD、POPUP≥900/SCREEN_MODAL≥1000；命令 type 匹配 P015 `RtsCommand` 小写点分形状、labelKey 合法；argKeys≤32、唯一、P015 参数白名单小写/下划线形状、明确拒绝 `confirmToken`/`handler`。拒绝统一 `RTS-MOD-010` + messageKey `rts.ui.ext.contribution.rejected`，诊断字段仅 reason/point/owner（无 token/异常文本/坐标/业务参数），先到者不被替换。
- **`ContributionIndex`**：内部 Entry 以 `(pointId, owner, id)` 去重，首者保留；贡献列表不可变；排序 priority 降序→value order 升序（页面/面板）→稳定 id→owner→登记 seq，抵达到达顺序不影响确定性；`pages/panels/overlays/commands` 只读；`removeOwner`/`containsClaim`。
- **`ExtensionRegistryAdapter`**：只读桥接 `ExtensionRegistry`，**从不 contribute/mutate P007**；显式只读嵌套端口 `ModuleStateSource { ModuleState state(ModuleId) }`、`Authorization { boolean permitted(ModuleId) }`（P007 接口无状态/权限/禁用查询；真实 `ModuleRegistry.status(id)` 可由调用方适配；未改 P008/P115）；对 registry 调用/非法项/重复冲突/未授权 `try/catch`→1条 `RTS-MOD-010` 诊断，不中断其他点/贡献；`NO_STATE`/`DENY_ALL` 默认拒绝。
- **`UiExtensionHost`**：实例级 attach(registry,caller,stateSource,authorization,diagnosticSink[,UiBackendRegistry])，只读查询索引；`refresh()` 显式重读（无监听/线程/轮询；P008/P115 状态变化由调用方调 refresh/disable/enable）；`disable(owner)` 加入本示例抑制集合并重建索引（移除该 owner 页面/面板/覆盖层/命令，不删 P007/P008/页面数据）；`enable(owner)` 重新校验状态/授权；可选 `UiBackendRegistry` 构造时若前端选择 `uiAvailable()==false` 则直接空索引，不读取/实例化扩展贡献类，重启可用后重新 attach/refresh。无全局静态缓存。
- **`ModulePageHost`**：显式嵌套 `PageContainerPort { register(PageDescriptor), unregister(PageId), currentPage(), navigateHome() }`；`P104PagePort(UiRuntime)` 是真实 P104 register/current/navigate-home 适配器，但 P104 PageRegistry **无 unregister**，故 `P104PagePort.unregister` 如实返回 false（revocation 不可用 caveat；不能冒称 P104 撤销页签）；测试用完整 neutral port。`refresh()` 增量 register 新贡献，移除被禁模块/撤销贡献：调用 unregister、surface.unmount、若当前页正是被移除页→navigateHome 并 `RTS-UI-002` 诊断（不残留死页签）；register/unmount 异常边界诊断 `RTS-MOD-011` 不崩外壳；`surface(page)` 工厂每挂载期只调用一次、只构造 `PageContext(owner,page)`，异常/空 surface→1诊断 `RTS-MOD-011` + failed 标记，重复请求不无限重试；`activePages` 按页面 order/value；关闭 unmount/unregister。
- **`ModulePanelHost`**：显式 `PanelContainerPort { hasHostPage, attach(id,hostPage,titleKey,order), detach(id) }`；面板挂到已存在页面/扩展页容器，不新增页面；`refresh` 撤销/挂载、工厂只在 `surface(id)` 首次调用一次、异常 `RTS-MOD-011` 隔离不重试、close/detach 关闭 surface；面板 ID 仍是 `UiPanelId` 包内值非 API 类型。
- **`ModuleOverlayHost`**：显式 `OverlayPublisher { publish(Overlay), remove(id), clearOwner(owner) }` + `P104OverlayPublisher(UiRuntime)` 真实 P104 层栈 publish/remove/clear 适配；只构造合法 `Overlay`（`kind` 自贡献、owner 默认已有 `home` PageId，可由调用方传 object existingOwnerPage；`Rect(0,0,0,0)` 静态 bounds 由后续界面布局/宿主提供，无坐标内容；modal 仅 POPUP/SCREEN_MODAL；HUD passThrough true 合法，其它 passThrough 拒绝；z 未对齐 POPUP/SCREEN_MODAL 拒绝）；数据工厂结果严格静态标量白名单（String/Number/Boolean/Character/Enum），拒绝嵌套、换行控制文本、键含 token/secret/password/confirm/chat/exception/playername/position/coords 或坐标 x/y/z；失败的 id 记 failed 不再自动重试（新索引/disable/refresh 清除后重新校验）；publish/remove 异常捕获诊断 `RTS-UI-003`/`RTS-MOD-011`；`clearOwner` 仅清本 ownerPage 的覆盖层；**不自绘、不捕获输入、不执行命令**。
- **`ModuleCommandHost`**：只暴露 `descriptors()`/`find(type)`/`requiresConfirmation(type)`/`hidden(owner)`；无 execute/handle/CommandBus/CommandRegistry handler 调用；`dangerous/requiresConfirm` 仅标记，实际确认弹层归 P108；禁用后 `host.commands` 空、描述隐藏；没有 `confirmToken` 字段/参数白名单拒绝。
- **`UiBackendRegistry`/`UiBackendSelection`/`NoUiFallback`**：`UiBackendRegistry(ClassLoader, BackendConfig{backendId()}, sink)` 用真实 `ServiceLoader<UiBackend>`；另测试注入构造 `(List<UiBackend>, config, sink)`；配置只读一次（默认 `"default"`；`rts.ui.backend` 配置键归 P008/P115，本包仅调用调用方提供的只读 BackendConfig，不声明键/不写配置）。`select()` 仅恰好 1 个匹配 backend 且 `available()==true` 才产出 `UiBackendSelection(configuredId,backend,null,false)`；0 → fallback `none`，目标缺失 `targetMissing`，加载失败 `providerLoadFailed`，多候选冲突/重复 id `conflict`，不可用 `unavailable`；全部返回 `NoUiFallback`（`RTS-UI-001`、messageKey `rts.ui.ext.backend.unavailable`、原因 token、报告诊断）绝不随机选；`attach(UiHost)` 仅对已选可用 backend 调一次 `attach`，空 host/失败→fallback `hostMissing`/`attachFailed` 并 safe detach，之后重试不重复 attach；`detach()` 幂等；`requestRuntimeSwitch(next)` 恒 false/`restartRequired()` true，运行期不改 selection/不重载；`NoUiFallback` 仅报告，不注册入口/屏/钩子/consumer、不拦不吞核心行为。
- **`UiExtensionViewState`**：视图状态薄封装实际 P104 `PageStateStore`（tab/filter/focus/collapsed）与 `DraftStore`（edit/find），不新建存储/不新增 PageId、不存 token/业务对象/坐标；禁用/卸载不删除页态/草稿（本类不提供删除）；实际跨重启持久化由 P104/P014 现有 `ui-state` flush 负责，不新增 slice。

## 实际 API 接缝 / 裁决 caveat（开工已早报；按“真实API收缩/不造伪API/独立实现”完成）

1. **P108 未合**：基线无 `CommanderPage/CommanderPageRegistry/CommanderPageContext/CommanderPageFactory`，不能直接注册其注册表；`ModulePageHost` 用本包嵌套 `PageContainerPort`（真实 P104 `P104PagePort` 仅注册/导航，无 unregister）承接未来 P108 typed container；命令栏/页签视觉/上下文渲染未接，NEED_SHARED_CHANGE(P108/P114/P104)。
2. **P007 `ExtensionRegistry` 无模块状态/权限/授权查询**，只有 contribute/contributions；`ExtensionRegistryImpl.removeOwner` 非接口能力。本包 `ContributionValidator` + `ExtensionRegistryAdapter` 采用只读 `ModuleStateSource`/`Authorization` 端口（调用方从真实 `ModuleRegistry.status` 等适配），无自动模块事件订阅/P008状态变更通知；禁用是显式 `disable/refresh`，不假称模块管理器已自动通知；不调用/不修改 P008 registry 注册删除数据。
3. **P015 无 UI 命令描述/参数白名单接口**，只有 `CommandRegistry.find/names` 与 handler；`ModuleCommandHost` 只登记 P114 自有描述（type/labelKey/argKeys/dangerous/requiresConfirm），不注册/调用 P015 `CommandRegistry/CommandBus`，不验证业务参数/token；P108 确认弹层未合，`requiresConfirm` 只作标记；真实命令 UI 入口联调交 P108/P015/P147；NEED_SHARED_CHANGE(P015/P108/P114)。
4. **P107 无 `UiBackendRegistry`/ServiceLoader 发现/`rts.ui.backend` 配置读取/运行期切换 API**：本包按冻结 `UiBackend` 用真实 ServiceLoader 自建只读启动选择；真实 `McUiBackend` 已有默认实现由调用方装 service（P107未注册 ServiceLoader META-INF，本包不写资源/不改P107）；`rts.ui.backend` 键归 P008/P115，本包只接受 BackendConfig 读值；无 UI 时本包只报告 RTS-UI-001，不实现/覆盖核心 `P`/`Shift+P`/`/rts2 stop`/错误日志；无 UI 不加载扩展已通过 `UiExtensionHost` 可选 backend gate 验证；真实启动/重启/切换实机未做。NEED_SHARED_CHANGE(P107/P008/P115/P114)。
5. **P115 模块管理/重启事件/真实模块禁用** 未合：`disable/enable/refresh` 仅显式 API，无监听/线程/轮询；页面/面板/覆盖层撤销依赖调用方显式调各宿主 `refresh`；数据保留由 P008/既有 P104 存储负责；真实模块启停/重启用须 P147。
6. **P113 覆盖层数据/尺寸**：本包只发布合法 `Overlay`；`screenBounds` 固定零 Rect 静态占位（无真实布局/坐标），数据白名单不包含坐标；真实位置/绘制/命中由 P113/P107（P107 overlay hook仍无）后续；P113 已接受 `passThrough` 仅 HUD 限制，本包同样拒绝其他 passThrough 贡献。
7. **工厂/回调异常**：每贡献捕获一次诊断+failed 短路/占位，不重试、不崩外壳/帧；没有真实 UI 渲染回调可供测，异常仅工厂/端口回调/发布失败模拟。
8. **无 MC/Forge/真实屏幕/输入/IME/NEI/模块/世界/实机**；无独立 reviewer（待豆沙预复核/山楂终审）；未打包；UML/真实 UI 页签内容、业务页/命令 handler/核心快捷键/团队服务均未实现（不在本包）。

## 自验结果（ASCII 镜像 `%TEMP%\gtnhrts-p087-ascii`）

- 生产/测试编译 `compileRtsUiJava compileTestJava compileRtsPureTestJava --offline --console=plain --no-watch-fs` 成功（P114 17生产、3+1测试可编译；真实 P104/P113/P107/UI/P007 类型）。
- 定向 `r2Test --tests "com.gtnhrts.rts.ui.ext.*" --offline`：**BUILD SUCCESSFUL 45s，10/10 PASSED**（Registry4/Conflict3/Lifecycle3）。
- 定向 `rtsPureTest --tests "com.gtnhrts.rts.test.ui.UiNoBackendFallbackTest" --offline`：**BUILD SUCCESSFUL 8s，3/3 PASSED**（unavailable backend永不attach/render/open/capture；无 UI 下真实 core `BuiltinRts2Commands.register` 仍能注册 `rts2.stop/status`且冲突策略正常；P007 ExtensionRegistry 与 `InputOwner` 纯序可用）。
- 合并前基线 `r2Check --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL 1m54s**；纯 **1083/1083**（252套件bad0；既有1080+P114 pure3）+`r2Test` **810/810**（184类；既有800+P114 ext10）=**1893/1893 PASSED**；P016全绿。
- 合并最新 `rewrite-v2@4620721c`（P113 rectification/P042等）后最终 `r2Check --offline --console=plain --no-watch-fs`：**BUILD SUCCESSFUL 4m25s**；XML：纯 **1111/1111 PASSED**（256套件bad0，含P114 pure3）+`r2Test` **824/824 PASSED**（186类，含P114 ext10）=总 **1935/1935 PASSED**；P016 ArchUnit/语言/源规则全绿。相对当前主线本包预期仅 23新增路径；最终 diff/HEAD 见回执。

## 边界表覆盖（§6 10条）

- #1 owner不匹配/越界/撞内置页/非法shape/未授权：`UiExtensionConflictTest.owner...`、`UiExtensionRegistryTest.command...`、`nonEnabled...`（RTS-MOD-010+1诊断/不改先到者）。
- #2 重复 `(point,owner,id)`/到达序/priority：`UiExtensionRegistryTest.valid...`（priority/order/id排序）、`duplicate...`（先到者保留+诊断）、不可变断言。
- #3 模块 DISABLED/UNAVAILABLE/FAILED/非ENABLED：`UiExtensionRegistryTest.nonEnabled...`、`UiExtensionLifecycleTest.unavailableBackend...`（不调用工厂/不进入索引）。
- #4 运行期禁用/卸载/重启用、当前页回 home、撤销/保留数据：`UiExtensionLifecycleTest.disable...`（unmount/close/detach/remove/command空/current→home/ RTS-UI-002/页态草稿保留/re-enable重新校验/不自动重开surface）。
- #5 工厂/回调异常隔离不重试：`UiExtensionConflictTest.factory...`、`overlay...`（1诊断、failed短路、不泄漏异常文本）；`UiExtensionLifecycleTest.unavailable...`。
- #6 输入/IME/NEI 优先级：P114 不注册任何 InputOwner/consumer/IME/NEI/快捷键（静态/结构事实）；P107/P116 既有 `ImeHostBridgeTest/NeiRouting` 仍由全树 r2Test 覆盖；本包 `UiNoBackendFallbackTest` 断言 `InputOwner` 冻结优先级顺序，无 UI 不抢核心。
- #7 命令贡献仅描述/无 handler/token；未知/越权由校验/后续 P108：`UiExtensionRegistryTest.command...`、`ConflictTest.owner...`、`Lifecycle.disable...`（禁用后描述隐藏、无执行）。
- #8 backend 0/不可用/缺失/冲突/多后端/attach失败：`UiExtensionLifecycleTest.backend...`、`unavailableBackend...`、`UiNoBackendFallbackTest`（fallback RTS-UI-001/无 attach/无屏/核心注册仍可用）。
- #9 切换/启用需重启、attach/detach幂等：`UiExtensionLifecycleTest.backend...`（requestRuntimeSwitch false/configured不变/attach一次/detach一次/失败不重试）、`unavailable...`（新 registry 重启才加载）。
- #10 无业务/世界/CommandBus/MC/团队 import，只读出口：源码 import/扫描零命中 + 全树 P016 ArchUnit/源规则全绿；`UiExtensionConflictTest`/RegistryTest反射无 handler/token；`UiNoBackendFallbackTest` 纯模块无 UI 可用。

## 未解决 / 给后继接口

- 需 P108/P104 最终 page container（可 unregister/revoke、CommanderPage/Context/Factory、命令栏消费）并与 `ModulePageHost.PageContainerPort`/四贡献 record 对齐；当前 P104 adapter 只能注册不能撤销。
- 需 P007/P008/P115 提供模块状态/授权只读端口或事件（本包 `ModuleStateSource/Authorization`）并真实触发 `UiExtensionHost.refresh/disable`；P008 `ExtensionRegistry` 贡献删除/重置真实桥接；`rts.ui.backend` 配置键由 P008/P115 声明，P107 注册唯一 UiBackend ServiceLoader；无 UI 核心兜底只由 core 保持。
- 需 P015/P108 从 `UiCommandContribution` 消费 UI 描述并在 P108 弹层确认，本包不注册 handler/不执行；需 P113/P107 overlay hook/布局为 `ModuleOverlayHost` 输出真实 screenBounds/位置（当前静态零 Rect）；需 P014/P147 实机模块/后端/输入/渲染验收；无 MC/GL/屏幕/IME/模块切换实机，未打包。
