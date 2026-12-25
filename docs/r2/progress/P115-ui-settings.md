# P115 · 设置、模块管理、配置与导出 — 交付交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS（真实UI/服务运行时）· NEED_SHARED_CHANGE(命令注册/模块描述投影/装配)**。设置页纯视图模型+真实P106/P108接口源码/编译；模型/脱敏/启停提示无头测试绿；整树见下；不冒称真实MC/P014/P008 command handler端到端或所有边界已实现。
- 分支/worktree：`pkg/P115-ui-settings` @ `.agents/worktrees/P115-ui-settings`；基线 **`rewrite-v2@f80bb8aa`**（代码 c12a7b10，102包）。
- 执行：杏仁（dsh-l2nba），2026-12-26 凌晨通宵。

## 1. 文件（§3 写集）

- `src/rtsUi/java/com/gtnhrts/rts/ui/page/settings/` **10 个 Java（9生产类+package-info）**：`SettingsPageState.java`（tabs/sections/dirty/errors/restartRequired/exportPreview + Section/FieldError）、`ConfigRow.java`、`ConfigEditorModel.java`（schema读取/校验/暂存/UiCommand）、`ModuleRow.java`、`ModuleListView.java`、`ModuleDetailView.java`、`DiagnosticsExportView.java`、`ExportRow.java`、`SettingsPage.java`（实现P108 `CommanderPage`，pageId=`settings`、titleKey `rts.ui.settings.title`）、`package-info.java`。
- `src/test/java/com/gtnhrts/rts/ui/page/settings/` **3测试类8用例 + MockSupport helper**：`ConfigEditorModelTest`3、`ModuleSettingsTest`2、`DiagnosticsExportViewTest`3。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/ui/page/settings/SettingsRedactionFoundationTest.java` 1用例（说明：Gradle `rtsPureTest` classpath 仅 rtsApi/rtsCore/rtsAutoCore/rtsArchCore/rtsUiCore/rtsUiKit，**不包含 rtsUi**；故 rtsUi 的 UI模型测试实际在 r2Test，pure 仅验证被消费的 P010 Redactor 边界，未改 build 来硬塞依赖）。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.settings.lang` 各 **28键**（UTF-8无BOM同键，包含 title/tabs/section/restartRequired/secret/error/command/export/confirm/module状态与提示）；未改其它 lang。
- 未改 API/P008/P028/P010/P104/P107/P108/P114/P007/build/旧码/他包；settings 生产零 net.minecraft/cpw.fml/MinecraftForge/org.lwjgl/SecretStore/File/PATH/Files import，无直接 `ConfigService.set/reload`、无直接模块切换、无文件 I/O（rg检查）。

## 2. 已实现模型/视图（可无头验证）

- **ConfigEditorModel**（真实 `ConfigService/ConfigSchema/ConfigOption/ConfigType/ConfigSnapshot`）：
  - 只读 `ConfigService.snapshot()`/`secretConfigured()`；从不调用 `set()` 或 `reload()`（测试 fake 的 set/reload 直接抛 AssertionError，calls=0）。
  - schema动态展平（不硬编码配置 key），按 key 排序/owner 分组 Section；ConfigRow带 key/labelKey/type/value/secretConfigured/min/max/restartRequired/error。
  - SECRET 类型无论 snapshot 是否误含原值，ConfigRow 值恒 `***`（Redactor.MASK）；测试 fake snapshot 塞入 synthetic-raw-secret 验证 rows/toString/页面绘制均不含原值；显示“已配置/未配置”。
  - `edit(key,input)` 类型解析/范围校验（BOOL真/假字符串、INT整数+int范围、DOUBLE有限非NaN、STRING/ENUM长度/非空、min/max Number范围），成功仅暂存 `pending`，dirty=true，选项 restartRequired 或当前已暂存需重启标记；失败返回 `RTS-UI-003` + messageKey、记录字段错误、**保留上一有效暂存/旧值**；修复后清错。非法/未知/secret inline edit 拒绝。
  - `commandFor(key,requestId)` 产出 `UiCommand(CommandOrigin.PLAYER_UI,"rts.settings.set",{key,value=暂存字符串},confirmToken=null,dryRun=false)`；仅UI意图，不直接写文件/服务。`submit(context,key,id)` 经 `CommanderPageContext.submit` → P107 HostCommandBridge，无重试。`secretCommand(key,replacement,id)` 仅构造 `rts.settings.set` args(key,value,secret=true)，不暂存/不更新行/不写日志，行仍恒***；不清旧值显示/不读取SecretStore。密钥真正落 SecretStore 由未在主线找到的 `rts.settings.set` 命令实现者负责（见缺口）。
- **ModuleListView/ModuleDetailView**（真实 `ModuleDescriptor/ModuleState/ModuleStatus`，只读投影）：
  - 输入 descriptors + P028 statuses + `ActivityPort.hasInFlight(id)` + retainedData集合；输出不可变 `ModuleRow(id,nameKey,version,state,defaultEnabled,enabled,required,reasonCode,messageKey,hasInFlight,requires,optionalMods,missing,dataRetained)`；core排首、required优先、再id稳定。无module实例引用。
  - required=`descriptor.required() || id in {core,automation,architect,ui}`；标准模块/descriptor required不可禁用（`RTS-MOD-010`, `rts.ui.settings.module.required`/core unyielding语义）。UNAVAILABLE/FAILED不能被强行 enable；UNAVAILABLE 状态带 reason/missing/缺可选模组信息；无status的descriptor投影为`UNAVAILABLE/MODULE_MISSING`显式原因。可选模块 default off 来自descriptor.defaultEnabled。
  - `requestEnable(confirmed)`：已启用拒绝；不可用/失败拒绝；未确认→`confirmationRequired=true` `rts.ui.settings.confirm.enable`不发命令；确认→允许 `rts.module.enable` args module；有保留数据/禁用重启用→notice `rts.ui.settings.module.reenableReview`。
  - `requestDisable(confirmed,hasUnconfirmedOps)`：required→`RTS-MOD-010`拒；UNAVAILABLE拒；非ENABLED已禁用拒；hasInFlight→`RTS-UI-003 rts.ui.settings.module.inFlight`拒（即使confirmed）；hasUnconfirmedOps→`...module.unconfirmed`拒；未确认→`confirmationRequired` `confirm.disable`不发；确认→允许 `rts.module.disable` args module、notice `module.dataRetained`（数据保留提示）。决策仅返回命令模型，`command(requestId,decision)` 产 `UiCommand(PLAYER_UI, type, args)`；不直接调用 ModuleRegistry.disable/ConfigService.set、不热切/不自动重启。
- **DiagnosticsExportView**（真实 P010 `Redactor`）：
  - 五个section `events/failures/config/modules/manifest` 可选、每行 `ExportRow(kind,selected,size,redactedFields)`；redactedFields仅类别名 tokens/keys/serverAddresses/playerData/chat/seeds/coordinates，不含值/地址/密钥；默认上限 `DEFAULT_MAX_BYTES=8MiB`（P115未给固定值，本实现可配置构造参数；集成方可调）。
  - `preview()`计算selectedBytes/overLimit/previewReady；`requestExport(confirmed)`：无section→RTS-UI-003 none；overLimit→RTS-UI-009 tooLarge；未生成previewReady→RTS-UI-003 previewRequired；未confirmed→confirmationRequired message `export.confirm`不发命令；确认→allowed `UiCommand type="rts.diag.export", args mode="redacted", sections="comma list", preview="true", confirm="true"`, PLAYER_UI；无文件/上传/导出实现；真正导出由 P010 DiagnosticExportService 命令实现方写脱敏zip。
  - `safeFieldPreview(Map<String,String>)` 调真实 `Redactor.redactFields`；`safeConfigPreview(Map<String,Object>)`调真实 `Redactor.redactConfig`；测试原始 synthetic api_key/server_address/player_name/chat_message/seed_words/coords_x 的预览输出无任何值，敏感键***；rts.ai.token/rts.ai.httpToken/rts.server.address配置均***；保留 rts.ui.font.scale数值及reason_code合法key。**只证明P010既有Redactor边界在该预览API被调用，不证明实际zip导出/上传/四边界全安全**；P010 F-01残余heuristic（compound generic等）仍适用，故不称预检100%全面脱敏。
- **SettingsPage implements P108 CommanderPage**：`pageId=settings`（P104固定PageId，不新增PageId）、titleKey `rts.ui.settings.title`、order0、attach(CommanderPageContext)必需；`render(Canvas2D,PageFrame)`用frame.theme token（TEXT/TEXT_MUTED/ACCENT/WARN/DANGER）和frame.bounds，绘制设置/模块/导出摘要、`***`密钥掩码/未配置key、字段error色/重启提示/模块状态reason/导出行，无硬编码ARGB；`state()`产不可变 SettingsPageState(tabs,sections,rows,dirty,errors,restartRequired,exportPreview)，错误含key/code/messageKey；`submitConfig/submitSecret/submitExport/submitModule`仅调用context.submit(command)并记录feedbackKey，不重试/不直接执行；`moduleDetail(id)`读只读model；`lastFeedbackKey`映射UI错误/pending。未实现 `input()`（无真实点击切tab；`activeTab(int)`由上层调用，模型可无头）。
- **lang**：en/zh同28键覆盖页面标题/tabs/section/重启提示/密钥未配置/仅命令提示/类型范围未知错误/命令pending/导出确认/大小上限/预览必需/模块required、failed、unavailable、inFlight、unconfirmed、already、数据保留、重启用核对。

## 3. 验证

| 验证 | 命令 | 实际结果 |
|---|---|---|
| r2Test settings | `gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.settings.*" --offline --console=plain` | **BUILD SUCCESSFUL（含pure定向联合运行1m9s）**；`ConfigEditorModelTest` **3/3**、`DiagnosticsExportViewTest` **3/3**、`ModuleSettingsTest` **2/2** = **8/8**，0fail/0err/0skip。 |
| rtsPureTest settings | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.page.settings.*" --offline --console=plain` | `SettingsRedactionFoundationTest` **1/1**（仅P010 Redactor边界，非rtsUi模型；见§1 classpath缺口）。 |
| 整树 | `gradlew.bat r2Check --offline --console=plain` | **BUILD SUCCESSFUL in 1m47s**；`rtsPureTest` **261 classes/1128 tests/0fail/0err/0skip**（基线1127+foundation1）；`r2Test` **203 classes/893 tests/0fail/0err/0skip**（基线885+P115新增8）；合计 **2021 PASSED/0 FAILED**；P016 ArchUnit/语言/源规则全绿。 |
| 实机 | — | **未实机/未打包**：未打开MC Screen/点击设置页tab/切主题/重启提示/真实模块启停/真实导出zip/上传/真实字体键鼠；BLOCKED_MC_TEST_HARNESS。 |

## 4. 必须保留的缺口/偏离

1. **命令处理器未在主线找到**：rg主线无 `rts.settings.set` / `rts.module.enable/disable` / `rts.diag.export` 的注册handler；本包只构建正确 `UiCommand` 模型（`ConfigEditorModel.commandFor/secretCommand`、`ModuleDetailView.command`、`DiagnosticsExportView.command`），未实际通过真实P015/P008/P028/P010命令端到端受理/执行；测试fake schema/snapshot/statuses/activity，不依赖主线缺失handler。SettingsPage context.submit路径与真实P107 HostCommandBridge未做集成测试（仅代码路径编译），集成需P008/P028/P010/P014注册对应命令；不存在则UiResult应返回code/messageKey，UI不伪成功/不重试（模型设计如此，未实机）。
2. **密钥更换/清除仅UiCommand意图**：`secretCommand` args携带调用方暂存replacement（不落state/log/snapshot/overlay），实际仅SecretStore可写；P008 `ConfigService.set` 是否把SECRET路由SecretStore/命令handler如何避免参数日志未验证；UI不直接接触SecretStore。ConfigRow恒***，测试验证UI snapshot/绘制不含raw secret；不能宣称密钥全链路安全审计。`clearSecret`等价传空串意图，未实现专门UI按钮/删除确认。
3. **Export**：P010真实`DiagnosticExporter`无公开预览/大小估算API，本包只做选项/大小/确认模型 + 调用真实Redactor做字段/配置预览；未调用DiagnosticExporter、未写/读zip、未验证导出内容实际zip、无上传；sizes由集成方通过setSize注入（默认0），8MiB上限为本包默认；`sections`以comma string适配HostCommandBridge args；实际handler不在主线。预览脱敏残余源于P010 F-01 heuristic，不保证未知自然键/复合generic/多编码全面；不得据此关闭P010残余或作安全认证。
4. **模块**：P028 ModuleRegistry不暴露descriptors/required/defaultEnabled等read-only投影，本包需集成方提供descriptors+statuses+retainedData+ActivityPort；`hasInFlight`/unconfirmed是外部注入读取（测试fake，无真实TaskService/任务跟踪接入）；模块真正启停/禁用后数据保留/重启用核对/重启仅命令意图与提示notice，不直接调用ModuleRegistry.disable/ConfigService.set、不热切不自动重启；未验证P028命令handler或模块实际状态变化。可选缺模组原因由 ModuleStatus missing/reason/messageKey投影；无真实模组探测。`ModuleRow.dataRetained`对disabled默认true是提示语义，没有查询P028 retention store；集成方需用真实retention替换/扩展。
5. **UI页面未装配**：SettingsPage实现P108`CommanderPage`但未向CommanderShell自动注册/未ServiceLoader；需要装配层 `shell.register(new SettingsPage(...))` 并注入真实ConfigService/schemas/descriptors/status/diagnostic preview source等；P108目前仅home，未注册页面不自动出现；无真实P113绘制/P107 Host/GL/MC。`input()`未实现（无点击切tab/滚动/键位/动画偏好控件交互）；activeTab/导出selected/size/确认/模块决策需由真正控件或上层调用模型API；`SettingsPage.render`只输出摘要文本/色token，无完整控件/滚动/焦点/无障碍；未实机/未走P105/P011翻译（只key+lang文件）。
6. **覆盖范围**：设置页展示/编辑schema驱动非密钥配置模型与校验；未实现真实键位绑定编辑器/动画偏好具体控件/UI主题下拉控件/重启执行按钮，仅通用schema rows+activeTab模型；CoreConfigSchema真实配置可能含枚举值范围但ConfigOption无允许值列表，ENUM模型仅非空字符串校验（无枚举字典校验）；STRING长度仅1024上限非schema化；min/max对非数值忽略；ConfigService.snapshot读取异常catch后空rows但无显式RTS-UI-004诊断/重试（仅避免崩溃）；实际ConfigService snapshot是否含secret原始值未知，UI强制***防泄漏。`ConfigEditorModel.submit`结果处理由SettingsPage lastFeedbackKey做pending/error，但成功后不自动清draft/不自动reload/不确认restartRequired已生效，集成后续。
7. **Pure test classpath**：按§3放了pure path测试，但Gradle pure sourceSet不含rtsUi，且禁改build，故模型纯测放r2Test；pure仅跑真实P010 Redactor foundation。若验收要求模型在 `rtsPureTest` 编译，需build owner调整sourceSet/拆纯模块，本包不越权改build。
8. 无实机/无打包/无独立安全认证；仅无头模型测试+整树回归。

## 5. 最终回执摘要

- 结论：`DONE_WITH_CAVEAT`（9生产模型/页面+lang+3r2测试类8用例+1pure foundation；模型可无头验收；命令handler/真实服务执行/UI控件交互/装配/实机未达，详见§4）。
- 给P108/P014集成：注册SettingsPage `shell.register(new SettingsPage(editor,moduleList,export))`；用真实P008 `ConfigService` + config schemas、P028 descriptors/statuses/retention/activity适配、P010 Redactor；为 `rts.settings.set`/`rts.module.enable`/`rts.module.disable`/`rts.diag.export` 注册handler并处理pending/错误/确认/重启提示；不自动重启/重试。
- 给P010/安全owner：实际导出请继续用P010 DiagnosticExporter最终脱敏/失败码/大小上限；预览用真实Redactor但残余heuristic未消除。
- 命令：`gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.settings.*" --offline --console=plain`；`gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.page.settings.*" --offline --console=plain`；`gradlew.bat r2Check --offline --console=plain`。
