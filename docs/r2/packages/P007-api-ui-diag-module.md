# P007 · API 界面、诊断、模块与扩展点

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P007 · API 界面、诊断、模块与扩展点 |
| 模块 / 源集 | `rtsApi`（纯契约：零 MC/Forge/GT/LWJGL/Gson，零旧 `com.gtnhrts.*`；record 可用） |
| 重要度 / 波次 / 并行组 | P0 / W0 / W0-D |
| 前置包 | P001（源集）、P002（`api.core.CommandOrigin`）、P003/P004/P005（UI 视图/扩展引用的值类型）、P006（顺序前置；本包类型不直接引用其类型） |
| 后继包 | P008、P010、P011、P015、P023、P025、P026、P104–P116；P130+（AI）只引用 C08 与 `api.ext` 基础类型 |
| 写集 | 新增 `src/rtsApi/java/com/gtnhrts/rts/api/{ui,diag,module,config,ext}/**`（46 文件，逐文件见 §3） |
| 完成后仓库状态 | 五个 API 包可编译；C07 冻结类型/字段/枚举/错误码可直接实现；无实现/适配/测试文件 |
| 引用不重定义 | `api.core.CommandOrigin`；`DataEnvelope`/作用域按 C09 在 `core.store`/`core.scope`（本包不定义）；AI 专属 `api.ext.ai.*`/`api.ext.sec.*` 归 C08（P130+ 落盘）；团队/服务端类型不建 |

## 1. 目的与四层边界

**做什么**：按 C07 冻结 UI 视图/命令/后端/宿主、输入事件与输入所有权、覆盖层/主题/搜索/几何映射；诊断视图与事件；模块描述/上下文/服务注册；配置 schema/服务/快照；`api.ext` 基础扩展点。**不做什么**：不实现 UI 状态机/reducer/渲染/命中/布局/输入路由、诊断脱敏/轮转/导出、模块发现/生命周期/健康、配置落盘、扩展注册表；不写页面/覆盖层/主题值/文案；不定义 `api.ext.ai.*`/`api.ext.sec.*`（AI 对话/工具/审批/HTTP/密钥类型，C08 冻结、P130+ 落盘）；不定义团队/房间/邀请/服务端模块/网络/权限；不定义 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/`CommandBus`；不改其它 API 包。

**以什么形式**：`api.ui`（17 类型，`InputOwner` 在 `api.nav` 不重复）、`api.diag`（6）、`api.module`（8，含发现注解 `RtsModuleType`）、`api.config`（7）、`api.ext`（3），全部为不可变 record/枚举/接口；record 的 compact constructor 只校验非空/范围/跨字段一致性，不含算法；集合字段 `List.copyOf`/`Map.copyOf`/`Set.copyOf`；`RtsModule` 的四个空默认钩子按 C07 冻结。**做到什么程度**：`compileRtsApiJava` 通过；P008/P010/P104–P116 能在不改字段名/签名/枚举常量的前提下实现；C07 的 U1–U12、M1–M7 与 `RTS-UI-*`/`RTS-MOD-*` 错误码可由签名与不变量直接判定；2.0 只有 `ModuleSide.CLIENT`。

## 2. 上下文包与接缝

只读：`04` §2–§5、`02` §2/§4/§5/§10–§14、`09` ADR-11/12/13/14/17/19、`05` §1/§4/§5/§7、`C07` 全文（类型/FQCN 以 C07 为准）、`C01` §2（`CommandOrigin`）、`C08` §2/§6（`api.ext.ai.*`/`api.ext.sec.*` 归属与安全边界）、`C09`（`worldKey`/数据作用域）。

| 接缝 | 本包提供/约束 | 对方职责（不得另造同名类型/字段） |
|---|---|---|
| P008 模块注册 | `RtsModule`/`RtsModuleType`/`ModuleDescriptor`/`ModuleId`/`ModuleState`/`ModuleSide`/`RtsContext`/`ServiceRegistry` | `@RtsModuleType` 发现、拓扑排序、`UNAVAILABLE`/`FAILED` 隔离、生命周期、服务注册校验（`RTS-MOD-001..012`） |
| P010 诊断 | `DiagnosticEvent`/`DiagnosticSink`/`DiagnosticView`/`Field`/`Action`/`Severity` | `seq` 分配、`Redactor`、有界队列、轮转、脱敏导出；UI 只读 `DiagnosticView` |
| P011 语言 | 所有 `labelKey`/`titleKey`/`messageKey` 只是键 | 键加载、双语言同键、缺键回退英文 + 诊断（`RTS-UI-005`/`RTS-MOD-011`） |
| P015 命令总线 | `UiCommand.requestId`/`type`/`args`/`confirmToken`/`dryRun`；`UiResult` 仅表示受理/结果 | 幂等、参数校验、权限、确认令牌、`pending` 结算（`RTS-UI-003/008`） |
| P104–P116 UI | `UiState`/`UiSnapshot`/`UiBackend`/`UiHost`/`Overlay`/`UiInputEvent`/`UiInputReply`（`InputOwner` 用 `api.nav`）/`ThemeTokens`/`SearchItem`/`Rect`/`MapProjection` | 纯状态/布局/控件、默认宿主、NEI 适配、覆盖层与搜索；页面只读视图、只发命令 |
| P025 / P130+ | `ModuleId` owner、`ExtensionPoint`/`Contribution`/`ExtensionRegistry`、`UiResult.code`（`RTS-MOD-010`） | 权限鉴权与拒绝原因；AI 类型在 C08 `api.ext.ai.*`/`api.ext.sec.*`；AI 写操作仍走 `UiCommand`/`TaskService` |

## 3. 写集（精确，逐文件）

```text
src/rtsApi/java/com/gtnhrts/rts/api/ui/{package-info,UiState,UiSnapshot,SessionView,UiCommand,UiResult,UiBackend,UiHost,PageId,Overlay,OverlayKind,UiInputEvent,UiInputKind,UiInputReply,ThemeTokens,SearchItem,Rect,MapProjection}.java
src/rtsApi/java/com/gtnhrts/rts/api/diag/{package-info,DiagnosticView,DiagnosticField,DiagnosticAction,Severity,DiagnosticEvent,DiagnosticSink}.java
src/rtsApi/java/com/gtnhrts/rts/api/module/{package-info,RtsModule,RtsModuleType,ModuleDescriptor,ModuleId,ModuleState,ModuleSide,RtsContext,ServiceRegistry}.java
src/rtsApi/java/com/gtnhrts/rts/api/config/{package-info,ConfigSchema,ConfigOption,ConfigService,ConfigSnapshot,ConfigUpdate,ConfigScope,ConfigType}.java
src/rtsApi/java/com/gtnhrts/rts/api/ext/{package-info,ExtensionPoint,Contribution,ExtensionRegistry}.java
```

- 共 46 个文件（5 个 `package-info` + 41 个类型）；本包不新增测试文件（写集只含 API），测试由 §8 的实现包落盘；禁止修改：`build.gradle.kts`、P001–P006 任何文件、其它 API 包已有类型、旧源码/旧测试、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 类型签名与语义

```java
// api.ui（18 类型；未标“可空”的字段非 null）
package com.gtnhrts.rts.api.ui;
interface UiState { String revision(); UiSnapshot snapshot(); } // 只读、单调修订；不暴露 live 对象
record SessionView(String worldKey, int dimension, boolean inWorld, UUID playerId, String playerName, boolean automationActive, long sessionGeneration) {} // worldKey 见 C09；playerName 非身份
record UiSnapshot(String revision, SessionView session, Map<String, Object> sections) {}
record PageId(String value) {} // home/tasks/recipe/storage/build/settings；扩展 rts.<module>.<page>
record UiCommand(String requestId, CommandOrigin origin, String type, Map<String, Object> args, String confirmToken, boolean dryRun) {} // confirmToken 可空
record UiResult(String requestId, boolean ok, String code, String messageKey, boolean pending, String nextRevision, Object data) {} // code/messageKey/nextRevision/data 可空
enum UiInputKind { KEY_DOWN, KEY_UP, CHAR, MOUSE_DOWN, MOUSE_UP, MOUSE_MOVE, WHEEL, FOCUS_LOST, TEXT }
record UiInputEvent(UiInputKind kind, int keyCode, char ch, int mouseX, int mouseY, int button, int wheel, int modifiers, boolean composing, String text) {} // keyCode==0 仅字符通道
// InputOwner 在 com.gtnhrts.rts.api.nav（C03/P003），不在此包定义；UiInputReply 引用它。
record UiInputReply(boolean handled, com.gtnhrts.rts.api.nav.InputOwner owner, boolean stopPropagation, boolean blockWorld, boolean capturePointer, boolean releasePointer, boolean requestTextFocus) {}
interface UiBackend { String id(); boolean available(); UiState state(); void attach(UiHost host); void detach(); UiInputReply onInput(UiInputEvent e); void tick(long tick); } // 同一时刻仅 1 个后端
interface UiHost { void requestRender(); void openScreen(PageId p); void closeScreen(); boolean isScreenOpen(); void capturePointer(boolean on); void setTextInput(boolean on, int x, int y, int w, int h); void publish(Overlay o); void clearOverlays(PageId owner); }
enum OverlayKind { SCREEN_MODAL, POPUP, HUD, ISLAND, NOTIFICATION, MAP_REGION, MAP_MARKER, MAP_LABEL, MAP_PATH }
record Overlay(String id, OverlayKind kind, PageId owner, boolean modal, boolean passThrough, Rect screenBounds, double zOrder, Map<String, Object> data) {}
record Rect(double x, double y, double w, double h) {}
interface MapProjection { double[] worldToScreen(double x, double y, double z); double[] screenToWorld(double sx, double sy, double anchorY); }
record ThemeTokens(String id, boolean dark, Map<String, Integer> colors, Map<String, Double> metrics, boolean glass, boolean animation) {}
record SearchItem(String key, String kind, List<String> names, String modId, String iconKey, String badgeKey, double score) {}
// api.diag（6 类型）
package com.gtnhrts.rts.api.diag;
enum Severity { INFO, WARN, ERROR, FATAL }
record DiagnosticField(String key, String labelKey, String value, boolean sensitive) {}
record DiagnosticAction(String id, String labelKey, String commandType, String target, boolean requiresConfirm) {} // target 可空；commandType=UiCommand.type
record DiagnosticView(String id, String reasonCode, String taskId, Severity severity, String titleKey, List<DiagnosticField> fields, List<DiagnosticAction> actions, boolean sensitiveHidden, String exportRef) {} // taskId/exportRef 可空
record DiagnosticEvent(long seq, long atMs, String moduleId, String reasonCode, Severity severity, String operationId, String sessionId, Map<String, String> fields, String exceptionClass, String stackRef) {} // operationId/exceptionClass/stackRef 可空
interface DiagnosticSink { void emit(DiagnosticEvent event); } // 仅 core/模块调用；UI 不直接写
// api.module（8 类型；2.0 仅 CLIENT）
package com.gtnhrts.rts.api.module;
@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE)
@interface RtsModuleType { String id(); String version(); boolean required() default false; boolean defaultEnabled() default false; String[] requires() default {}; String[] optionalMods() default {}; }
record ModuleId(String value) {}
enum ModuleSide { CLIENT }
enum ModuleState { DISCOVERED, LOADING, ENABLED, DISABLED, UNAVAILABLE, FAILED, STOPPING }
record ModuleDescriptor(ModuleId id, String version, ModuleSide side, boolean required, boolean defaultEnabled, Set<ModuleId> requires, Set<String> optionalMods, int minApi, int maxApi) {}
interface RtsModule { ModuleDescriptor descriptor(); void onLoad(RtsContext ctx); default void onEnable(RtsContext ctx) {} default void onDisable(RtsContext ctx) {} default void onUnload(RtsContext ctx) {} }
interface RtsContext { ModuleId moduleId(); ServiceRegistry services(); ConfigService config(); DiagnosticSink diagnostics(); ExtensionRegistry extensions(); }
interface ServiceRegistry { <T> void register(Class<T> type, T impl, ModuleId owner); <T> Optional<T> find(Class<T> type); <T> T require(Class<T> type); Set<ModuleId> ownersOf(Class<?> type); }
// api.config（7 类型）
package com.gtnhrts.rts.api.config;
enum ConfigScope { GLOBAL, WORLD }
enum ConfigType { BOOL, INT, DOUBLE, STRING, ENUM, SECRET }
record ConfigOption(String key, String type, Object defaultValue, Object min, Object max, Set<ConfigScope> scopes, boolean secret, boolean restartRequired, ModuleId owner, String labelKey) {} // min/max 可空
record ConfigSnapshot(long revision, Map<String, Object> values) {} // secret 值恒为 "***"
record ConfigUpdate(boolean accepted, String code, String messageKey, boolean restartRequired, long revision) {} // code/messageKey 可空
interface ConfigSchema { ModuleId owner(); int version(); List<ConfigOption> options(); }
interface ConfigService { ConfigSnapshot snapshot(); <T> T value(String key, Class<T> type); boolean secretConfigured(String key); ConfigUpdate set(String key, Object value); void reload(); }
// api.ext（3 基础类型；AI 专属见 C08）
package com.gtnhrts.rts.api.ext;
interface ExtensionPoint<T> { String id(); Class<T> type(); }
record Contribution<T>(ExtensionPoint<T> point, ModuleId owner, T value, int priority) {}
interface ExtensionRegistry { <T> void contribute(Contribution<T> c); <T> List<Contribution<T>> contributions(ExtensionPoint<T> point); }
```

- **不可变/null**：字段一律不可变；集合字段非 null（无项用空集合）；仅上表 `可空` 项可为 null，其余非 null。`ThemeTokens.colors` 为 ARGB 语义键→颜色值、`metrics` 为语义键→数值，只允许 C07 §3 已定义键；自定义主题只覆盖已有键。`Overlay.passThrough=true` 仅用于非交互 HUD 标记且不得 `modal=true`；`owner` 决定 `clearOverlays`。`MapProjection` 两方法返回长度 3 数组，且与绘制/命中/滚动/NEI 共用同一 `Viewport` 变换。
- **SearchItem**：`kind` ∈ `item|fluid|recipe|machine|page|blueprint`；`key` 是稳定身份（非显示名）；`names` 含中英/拼音/首字母/注册名/模组名；同一对象只 1 条；按 `score` 降序、`key` 升序稳定排序，不重复计数、不向上取整。
- **输入**：`composing=true` 为 IME 组合态；`UiInputReply.owner` 必须等于实际消费 owner；`blockWorld=true` 后世界与自动化收不到该事件；`AUTOMATION_GUARD` 不参与优先级链；优先级冻结为 `IME_COMPOSING > TEXT_FIELD > MODAL > POPUP > OVERLAY > NEI > PAGE > WORLD`。
- **诊断**：`DiagnosticEvent.seq` 同 sink 内严格递增；`reasonCode` 为稳定码而非玩家文案；`fields` 白名单、有界、写前过 `Redactor`；`exceptionClass`/`stackRef` 只放类名/引用，不放未脱敏消息；`DiagnosticAction` 只产生 `UiCommand`，`requiresConfirm=true` 必须二次确认；`exportRef` 由 core 脱敏导出产生，UI 不拼文件。
- **模块**：`id` 非空且等于数据目录/配置键/语言/页面前缀 `rts.<id>.*`；`version` 非空；`side` 2.0 恒 `CLIENT`；`required=true` 仅允许 `core`；`minApi <= maxApi` 且非负；`requires`/`optionalMods` 不含自身；`ModuleId` 唯一。`onLoad` 必实现、其余默认空；`onLoad` 不建线程/不注册监听。`ServiceRegistry.register` 参数非 null，`ownersOf` 返回不可变集合，冲突/越权拒绝（`RTS-MOD-010`）；`RtsContext` 不暴露实现类。
- **配置**：`key` 全局唯一、点分小写、带 owner 前缀；`type` 为 `ConfigType` 名；`defaultValue` 与类型一致且在 `[min,max]` 内（有界时）；`scopes` 非空；`secret=true` 只写 `SecretStore`，快照恒 `"***"`，不进 cfg/日志/导出/命令参数；`revision` 单调；`set` 串行 CAS，越界/类型非法不落盘；调用方不得改返回集合。
- **扩展**：`ExtensionPoint.id` 全局唯一；`Contribution.owner` 必须等于调用方 `RtsContext.moduleId()`；`priority` 大者先；同点同 owner 同 id 冲突拒绝（`RTS-MOD-010`）；`contributions` 返回按 `priority` 降序、再按稳定贡献序的不可变列表；`value` 不得是可变 live 对象。`api.ext` 不含 AI 协议/HTTP/审批/密钥类型。

## 5. 状态与不变量

1. **页面只读**：`UiState`/`UiSnapshot`/`UiBackend`/`UiHost` 不携带 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/MC/Forge 类型；页面只读快照、只 `UiCommand`；`UiResult.ok=true` 只代表受理。
2. **输入单一 owner/IME**：每事件恰一个 owner 消费并返回 `UiInputReply`；`handled=true` 停止向下；`stopPropagation` 阻止后续 UI 层，`blockWorld` 阻止世界/自动化；未消费事件落 `WORLD` 或由宿主丢弃并记录；关闭/失焦/急停必须释放 `capturePointer` 与 `requestTextFocus`；组合态 `Enter` 只上屏/确认候选，下一次非组合态 `Enter` 才可触发；`keyCode==0` 字符只走字符通道，不重复/不漏；失焦、关页、Esc 逐层先清组合与残留缓冲。
3. **命令幂等/过期**：`requestId` 非空且幂等；`pending=true` 时不得重复提交同一请求；旧 `revision`/旧后台结果被拒绝或丢弃，不回写新状态；`confirmToken` 过期/不匹配→`RTS-UI-003`；超时/未确认→`RTS-UI-008`，不重放、不显示成功。
4. **无 UI 兜底**：`ui` 禁用、`available()==false` 或无后端时，核心的 `P`/`Shift+P`/`/rts2 stop`/错误提示/日志仍由 core 提供；同一时刻仅 1 个 `UiBackend`；切换后端需重启。
5. **模块状态机**（C07 §5）：`DISCOVERED→DISABLED`（默认关/用户禁用）；缺前置/模组/API/描述符非法→`UNAVAILABLE`；启用且依赖满足→`LOADING→ENABLED`；`onLoad`/`onEnable`/运行期异常→`FAILED`；运行期禁用→`STOPPING→DISABLED`；`FAILED`/`UNAVAILABLE` 不自动无限重试；启用需重启；`onDisable` 可失败但必须清理并保留数据；`core` 为 `required` 不可禁用；`UNAVAILABLE` 必带 reasonCode 与缺项。
6. **失败隔离/静态**：模块/UI 不得持可变全局静态或跨会话缓存；事件/渲染/命令/贡献回调异常在边界转 1 条诊断，不拖垮帧/事件链/主线程；禁用模块不删数据、不写其配置/页面贡献。
7. **配置/密钥与错误码**：每键单 owner 声明；未知键保留 + 诊断；越界回默认 + 诊断；非法值不落盘；旧快照保留；`secret` 不落明文、不进日志/导出/命令参数；缺失按“未配置”处理，不崩溃；C07 冻结码不得改义或复用，本包不新增 `RTS-*` 码，成功路径不伪造错误码。

## 6. 错误码（引用 C07 冻结表，不重定义）

`RTS-UI-001` `UI_BACKEND_UNAVAILABLE`；`RTS-UI-002` `PAGE_NOT_FOUND`；`RTS-UI-003` `COMMAND_REJECTED`；`RTS-UI-004` `UI_STATE_UNREADABLE`；`RTS-UI-005` `THEME_OR_TEXT_MISSING`；`RTS-UI-006` `NEI_UNAVAILABLE`；`RTS-UI-007` `LAYOUT_BOUNDS_INVALID`；`RTS-UI-008` `COMMAND_OUTCOME_UNKNOWN`；`RTS-UI-009` `DIAG_EXPORT_FAILED`；`RTS-UI-010` `SEARCH_INDEX_UNAVAILABLE`；`RTS-MOD-001` `DESCRIPTOR_INVALID`；`RTS-MOD-002` `DEPENDENCY_UNSATISFIED`；`RTS-MOD-003` `OPTIONAL_MOD_MISSING`；`RTS-MOD-004` `MODULE_INSTALL_FAILED`；`RTS-MOD-005` `API_VERSION_INCOMPATIBLE`；`RTS-MOD-006` `CONFIG_SCHEMA_INVALID`；`RTS-MOD-007` `MODULE_RUNTIME_FAILURE`；`RTS-MOD-008` `MODULE_DATA_UNREADABLE`；`RTS-MOD-009` `DISABLE_WITH_PENDING`；`RTS-MOD-010` `SERVICE_REGISTRATION_DENIED`；`RTS-MOD-011` `RESOURCE_MISSING`；`RTS-MOD-012` `CORE_REQUIRED_FAILED`。

触发/处置按 C07 §6：本包只保证 `UiResult.code`、`ConfigUpdate.code`、`DiagnosticView.reasonCode`、`DiagnosticEvent.reasonCode` 能携带这些码。

## 7. 边界表（12 条）

| # | 边界输入 | 必须结果 | 对应测试（实现包） |
|---|---|---|---|
| 1 | 页面/渲染回调试图改世界、任务、仓储或开窗 | 无访问权；只读快照 + `UiCommand`；ArchUnit 阻止实现 import | `UiBoundaryArchTest` |
| 2 | 同一输入命中多层/多 owner | 仅最高优先级 owner 消费；`UiInputReply.owner` 可核对；其余收不到 | `UiInputRoutingTest` |
| 3 | IME 组合态按 `Enter` | 只上屏/确认候选，不触发按钮/下单/发送 | `UiImeCompositionTest` |
| 4 | 组合结束后的下一次 `Enter` | 才可触发当前焦点按钮/发送；不重复上屏 | `UiImeCompositionTest` |
| 5 | 拖拽中失焦/切屏/急停 | `capturePointer`/`requestTextFocus` 释放、悬停与“按住”清空，恢复后不续拖 | `UiInputRoutingTest` |
| 6 | 过期 `revision`/旧后台结果/重复提交 | 拒绝或丢弃，不回写新状态；`pending` 不重复发命令 | `UiCommandResultTest` |
| 7 | `ui` 禁用/`UiBackend.available()==false`/无后端 | `P`、`Shift+P`、`/rts2 stop`、错误提示与日志仍可用；`RTS-UI-001` 有诊断 | `UiNoBackendFallbackTest` |
| 8 | 缺前置/版本/API、描述符非法 | 无实例/线程/监听，置 `UNAVAILABLE`；核心与其它模块正常 | `ModuleLifecycleTest`、`ModuleIsolationTest` |
| 9 | `onLoad`/`onEnable`/运行期异常 | 仅该模块 `FAILED` 并记 1 条诊断；事件链、tick、主线程继续 | `ModuleFailureTest` |
| 10 | 配置未知键/越界/密钥/写失败 | 未知保留 + 诊断；越界默认 + 诊断；密钥快照恒 `***`、不落明文；旧快照保留 | `ConfigSchemaTest`、`ConfigSecretTest` |
| 11 | 诊断含 token/地址/坐标/聊天/种子/异常文本；导出失败 | 显示与导出均脱敏；`sensitive` 隐藏；导出 fail-closed 不落未脱敏文件 | `DiagRedactionTest`、`DiagExportTest` |
| 12 | 模块/贡献冲突或越权；团队/服务端类型尝试加入 | 注册被拒（`RTS-MOD-010`），已有实现不变；不建团队/服务端类型或协议 | `ModuleFailureTest`、`UiBoundaryArchTest` |

## 8. 测试类与命令

- 本包只冻结 API，不新增测试文件；以下测试类由实现包按 C07 §8 落盘，用来验证本包类型语义：纯测试 `ui.UiInputRoutingTest`、`ui.UiImeCompositionTest`、`ui.UiLayoutHitTest`、`ui.UiThemeTokensTest`、`ui.UiOverlayStackTest`、`ui.UiStatePersistenceTest`、`ui.UiCommandResultTest`、`ui.UiNoBackendFallbackTest`、`ui.NeiFallbackTest`、`ui.SearchItemMergeTest`、`module.ModuleLifecycleTest`、`module.ModuleIsolationTest`、`module.ModuleDataRetentionTest`、`module.ModuleFailureTest`、`config.ConfigSchemaTest`、`config.ConfigSecretTest`、`diag.DiagRedactionTest`、`diag.DiagExportTest`、`arch.UiBoundaryArchTest`；无头 MC 适配 `UiHostInputTest`、`ImeHostBridgeTest`、`NeiHostRoutingTest`。
- 命令（在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径）：

```powershell
.\gradlew.bat compileRtsApiJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.*" --tests "com.gtnhrts.rts.test.module.*" --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.config.*" --tests "com.gtnhrts.rts.test.diag.*" --tests "com.gtnhrts.rts.test.arch.*" --console=plain
```

期望：`compileRtsApiJava` 为 `BUILD SUCCESSFUL`（本包验收线）；测试命令供下游包落盘测试后执行，本包不声称其已通过；本包不跑 `r2Test`/实机（纯 API，无运行面）。

## 9. GitHub 交付

- 分支 `pkg/P007-api-ui`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-api): freeze UI, diagnostics, module, config and extension contracts`。
- PR 标题 `[P007] API 界面、诊断、模块与扩展点`；标签 `r2` `wave-0` `priority-p0` `module-api`；里程碑 `R2 W0`。
- 正文按 `04` §5.2：46 个新文件、C07 逐类型对应、`2.0 仅 ModuleSide.CLIENT`、无 AI/团队/服务端类型、零 MC/Gson/旧代码证据、与 P008/P010/P015/P104–P116 接缝表；不合并、不 force push；发现缺口→回执写 `CONTRACT-GAP`/`BLOCKED`，不自行改契约或包外文件。

## 10. 红线与回执

- 红线：只写 §3 的 46 个文件；不写 UI/诊断/模块/配置/扩展实现、页面、主题值、文案、测试；不定义 `api.ext.ai.*`/`api.ext.sec.*` 或 AI 对话/工具/审批/HTTP 类型；不写团队/服务端/房间/邀请/网络/权限字段；`ModuleSide` 不加 `CLIENT` 以外常量；不改 C07 冻结字段/枚举顺序/签名，不新增 `RTS-*` 码；不引入 MC/Forge/GT/LWJGL/Gson/旧 `com.gtnhrts.*`；不改构建、旧代码、旧测试或其它 docs。
- **已解决的契约缺口（2026-12-23）**：发现注解统一为 `com.gtnhrts.rts.api.module.RtsModuleType`（C07 §2/§3、02 §5、04 §2.2、09 ADR-11 已同步）；`RtsModule` 仍是接口。两者不同名，均落盘，无冲突。`InputOwner` 统一在 `api.nav`（C03/P003），`api.ui` 不定义。`03`/CSV 的 P007 链接与文件名已改为 `P007-api-ui-diag-module.md`；P003/P004/P005 链接同步修正。
- **范围说明（AI 专属类型）**：C08 §2 将 `api.ext.ai.*`/`api.ext.sec.*` 记为“P007/P130–P132”；按本次分派与 C07 §2，本包只落 `api.ext` 基础三类型，AI 专属类型由 C08/P130+ 落盘；若总控要求 P007 落这些类型，需先对齐 C07/C08 归属再补。
- 回执（`04` §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 46 个 API 文件；命令与通过数（`compileRtsApiJava`）；实机“未做（纯 API，无运行面）”；偏离“无/列表（含上述 CONTRACT-GAP 与索引笔误）”；未解决“无/列表”；给后继包：`UiCommand`/`UiResult`/`UiInputReply`/`DiagnosticView`/`ModuleDescriptor`/`RtsContext`/`ConfigService`/`ExtensionRegistry` 为直接实现入口，字段/枚举/错误码不得放宽。
