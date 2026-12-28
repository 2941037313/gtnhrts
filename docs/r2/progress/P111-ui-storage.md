# P111 · storage 仓储、工作区、名单与产线页 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P031/P047/P065/P070只读视图装配,P015命令表,P108真实宿主/P104跟踪,P113/P114) · 已合入本地 `rewrite-v2` @ `815d7e87`**（最终clean `pkg/P111-ui-storage @ 3ed71850`，基3b2d16cb；提交3fa7c8d6 feat/23ff4a08 test/3ed71850 docs；2026-12-28 总控复核合入；fresh ASCII镜像 `compileRtsUiJava r2Check --offline --no-daemon` BUILD SUCCESSFUL2m6s，**2717 PASSED/0 FAILED = 纯1380 + r2Test1337**（324纯/285 r2套件bad0；P111四类17全绿：StorageCatalog4/StoragePolicy4/StorageLine4/StoragePage5；P016 ArchUnit/语言/源规则全绿）；19路径=12生产（StoragePage/Tabs/ViewState/Layout/InputConsumer/CatalogView/WorkspaceView/PermissionView/PolicyView/RegionView/LineView/Actions）+4测试17+en/zh ui.storage.lang各?键（按实际）+交接；无API/P031/P047/P065/P070/P108/P104/P010/P007/build/CI/旧码/他包修改。**接受caveat**：真实P031/P047/P065/P070只读视图为主机/neutral注入，P015命令handler/真实P108宿主/P104跟踪/P113/P114/P107渲染未接；本包只读视图/白名单UiCommand不直连服务不写store不读NBT精确坐标不推断权限；r2Test 17全绿未实机/未打包/无独立reviewer仅总控复核。
- 分支/worktree：`pkg/P111-ui-storage` @ `.agents/worktrees/P111-ui-storage`，HEAD `23ff4a08`（feat `3fa7c8d6` + test `23ff4a08` + docs 提交见回执）；基线 `rewrite-v2@3b2d16cb`（代码 `e6cb5be8`，131包2700/0）。未自行 merge/push；只改 §3 写集 + 本 handoff。
- **最终写集 19 路径 = 12 生产 + 4 测试 + 2 语言 + handoff**：
  - `src/rtsUi/java/com/gtnhrts/rts/ui/page/storage/`：`StoragePage`、`StorageTabs`、`StorageViewState`、`StorageLayout`、`StorageInputConsumer`、`StorageCatalogView`、`StorageWorkspaceView`、`StoragePermissionView`、`StoragePolicyView`、`StorageRegionView`、`StorageLineView`、`StorageActions`（12）。
  - `src/test/java/com/gtnhrts/rts/ui/page/storage/`：`StorageCatalogTest`(4)、`StoragePolicyTest`(4)、`StorageLineTest`(4)、`StoragePageTest`(5)，共 **4 类17 @Test**（r2Test）。
  - `rtslang/{en_US,zh_CN}/ui.storage.lang` 各 **27** 同键 UTF-8 无 BOM（P111 §3 列出的 27 个 `rts.ui.storage.*` 键，不含额外键）。
  - 无 API/P007/P104/P105/P106/P107/P108/P110/P112/P113/P114/P015/P031/P047/P065/P070/build/CI/旧 UI/旧码/他包修改；未打包/安装/实机。

## 实现

- **`StoragePage implements CommanderPage`**：`PageId("storage")`（不新增 PageId）、`titleKey="rts.ui.storage.title"`、order31、默认页签仓储目录；**不自行注册**，宿主将页面贡献给 P108 registry。`attach(CommanderPageContext)` 以 `ContextStatePort` 将页态/草稿存到 P104 `DraftStore`（通过 `context.editDraft/draft/pageState`；页签、filter、collapsed、选择、scroll、draft 键），并 `actions.bind(context::submit, confirm)+poll via context.confirm/takeConfirmed`。`dispose` 只清本地输入/确认/层引用。`refresh()` 只调用中性只读视图 `refresh`、保留/清理失效选择（selected catalog/workspace/region/list/line）、观察最新 revision 并通过 `actions.observeRevision` 释放 pending；不写业务数据。`tick(now)` 仅本地触摸/观察 revision。
- **四页内签**：`StorageTabs{CATALOG,WORKSPACE,POLICY,LINE}`（id `catalog/workspace/policy/line`，titleKey）；全部为 `storage` 页内页签，不新增 PageId。
- **只读中性视图（§3内，不 import 业务实现）**：
  - `StorageCatalogView`：`Entry(key,source,scope,availability,confidence,readOnly,reasonKey)`、`Snapshot(revision,entries,available,reasonKey)`、`Source.read()`。`refresh` 源异常/空→unavailable 并保留旧 snapshot 作 stale 标记，但 `visible()` 返回空并显示 `catalog.unavailable/unknown` 占位，不当空/0；按来源/availability/confidence/query(key/source/scope)筛选。`availabilityKey`：AVAILABLE 无占位；UNKNOWN→`catalog.unknown`；UNAVAILABLE/MISSING_MOD→`catalog.unavailable`；`retainSelection` 对消失/过滤掉的 selected 清空且不向旧 id 发命令。
  - `StorageWorkspaceView`：`Workspace(id,name,readable,readOnly,permissionSummary)`；不可读 workspace 仅显示 `permission.unknown` 占位，不展示内部；selected 只在存在且可读时有效；`placeholderKey`/`retainSelection`。
  - `StoragePermissionView`：`Permission(id,workspaceId,subject,permissionKey,Status{ALLOWED,DENIED,UNKNOWN},source,pending,canGrant,canRevoke)`；缺记录/空 source 一律 `UNKNOWN`；`allows` 仅 `ALLOWED && !pending && source非空`；不推权限，不判权。`statusFor/permissionStatusKey` 只映射显示键 `permission.denied/unknown`。
  - `StoragePolicyView`：只读 `Rule(listId,targetKind,targetKey,Mode{ALLOW,DENY,PASSIVE},priority,enabled)`；保持源顺序，不按 priority 重排/判冲突；`modeKey`→policy.allow/deny/passive，`passiveNoticeKey` 明确不预测/不可用库存；支持 mode filter。
  - `StorageRegionView`：只读 `Region(regionId,RuleMode,priority,listMode,enabled,targetKeys,passiveProtection)`；**无坐标/box 字段**，不显示/不提交几何；保持源顺序；PASSIVE/passiveProtection 标 passive；mode filter。
  - `StorageLineView`：只读 `Line(lineId,name,LineMode{PROXY,BLACK_BOX,PASSIVE},enabled,QueueSummary,List<Binding>,readOnly,unknown)`；`QueueSummary(queueId,entries,confirmedDone,targetCount,running,paused,unknown,outputBlocked)` 与 `Binding(bindingId,lineId,endpointId,containerRef,baselineStatus,bound,unknown)` **无精确坐标/物品列表/NBT**；`modeKey`→line.mode.*，`bindingPlaceholder`→line.unbound；`passiveObservationOnly` 只读；不写队列/产线/收料。mode filter。
  - 以上视图均为**中性只读端口**（`Source` 由宿主适配真实 P031/P047/P065/P070/UiSnapshot sections）；真实业务模型未直接导入本页，也未在 §3 外复制业务实现。
- **`StorageViewState`**：实例页态：activeTab、filters(source/availability/confidence/permission/mode/query)、collapsed sections、catalog/workspace/region/list/line selections、每页签 scroll anchor、rename/listTarget/priority/filter编辑草稿、窄屏 layer stack、revision/lastTick/degraded。`StatePort` neutral（`read/write`）；`MemoryPort` 测试用；`attach(port)` 读取持久层并可从损坏读写中回退默认/degraded，不覆盖原件；状态键 `rts.ui.storage.*`（DRAFT_TAB/DRAFT_COLLAPSED/DRAFT_* /SELECT_*/SCROLL_PREFIX/filter.*）。`setTab/filter/select/toggle/collapse/draft/scroll` 仅更新本地并写 port，不业务写入。
- **`StorageLayout`**：宽≥1080 `WIDE_DUAL`（列表 primary+详情 detail），720–1079 `MEDIUM_SINGLE`，<720 `NARROW_PAGED`（含480×270；单栏逐层）；`Geometry(tabs,primary,detail,actions,horizontalOverflow=false)` 由 host Rect 计算，无物理像素/缓存；`tabRect` 等分 tabs；所有区域落在 bounds 内，零矩形回退安全。
- **`StoragePage.render(Canvas2D, PageFrame)`**：只用 `ThemeStyle.argb/metric(ThemeKeys.*)`（BG_PANEL/PANEL_ALT/TEXT/MUTED/ACCENT/BORDER/RADIUS_SM/BORDER_WIDTH/FONT_SCALE），无硬编码色/字号/间距；绘制标题与四页签、当前页签只读行/占位/模式/队列摘要/绑定详情、action 栏（pending/outcomeUnknown 显示），不绘制坐标/NBT/库存/私人数据；长行由 Canvas box 约束，超出可见行自然截断；480×270 render `invalidOps` 空、ops 在 bounds 内。
- **`StorageActions`**：仅白名单构造 `UiCommand`（origin `PLAYER_UI`、dryRun=false、requestId 各意图递增、`ok=true` 只代表受理仍待读回 revision）：
  - `storage.workspace`：select(`workspaceId`)、create(`name`)、rename(`workspaceId,name`)、delete(`workspaceId`，先确认)；`storage.region`：create/update(`regionId,rule,priority,listMode` 白名单校验)、delete(先确认)、enable/disable(`regionId`)；`storage.list`：add/remove(`listId,targetKind,targetKey`)、clear(`listId`，先确认)；`storage.permission`：grant/revoke(`workspaceId,subject,permissionKey`)；`storage.line`：bind(`lineId,endpointId,containerRef`)、unbind(先确认)、mode(`lineId,mode=PROXY|BLACK_BOX|PASSIVE`)。无坐标/NBT/物品列表/玩家名/令牌/权限结论进入 args。
  - `ConfirmSink`（request/takeConfirmed）对 delete workspace/region、clear list、unbind line 生成 `CommanderDialogs.ConfirmRequest`（titleKey `rts.ui.storage.title`、messageKey `confirm.delete`、dangerous true、actionId `storage.delete:<type>:<intent>`）；**确认前绝不构造/提交删除命令**；`pollConfirmation` 一次性 `takeConfirmed`，取消/未确认不提交，重复 poll 不重放；`cancelConfirmation` 清待确认；每次确认使用新 dialogId。`ok=false` 释放 pending 返回 `RTS-UI-003`（或结果给出的码，不新造码）；异常/null 视为 `RTS-UI-008` 仍待核对；同意图 pending 重提不重发；`observeRevision` 仅新 revision 释放 guard；不乐观改视图/不写 store/不执行/不收料。
- **`StorageInputConsumer`**：只处理 `InputOwner.PAGE`，不注册 IME/NEI/全局键/指针捕获；焦点字段由页面 `focusFilter/focusRenameWorkspace/focusListTarget/focusPriority` 设置，使用 P106 `TextInputModel`（preedit/composing）；组合态 TEXT/CHAR 只写 preedit，`Enter` 仅提交 preedit 到文本不提交命令，下一次普通`Enter` 调 `page.submitFocusedField()` 一次；组合态`Esc`只清 preedit，第二次 Esc 清字段焦点/保存草稿，再 Esc pop 页内层（`popLayer` 返回 false 时交宿主/页关闭）；输入框聚焦时 B/P/K 及任意可见键消费为文本/不触快捷动作；Tab 无焦点循环页签、上下/PageUp/PageDown/Home/End 移动页内选择、wheel 选择；`FOCUS_LOST` blur 保存草稿；不抢真实指针/全局焦点。
- **`StoragePage` 本地辅助**：`submitFocusedField` 将 rename/listTarget(`targetKind:targetKey`)/priority 草稿转为 `StorageActions` 命令（无效本地拒绝 `RTS-UI-003` 不发）；`canInvoke(workspaceId,permissionKey)` 只在 workspace readable 且非 readOnly 且 `StoragePermissionView.allows` 时 true（UNKNOWN/pending/空来源/不可读 false），供宿主/按钮禁用；`moveSelection/activateCurrentSelection/popLayer` 只本地选择/层；`lastOutcome/input/views` 供宿主和测试只读。

## 验证

- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.storage.*" --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**；**4类17 tests / 0 fail / 0 err / 0 skip**（Catalog4/Policy4/Line4/Page5）。
- 最新基线 `3b2d16cb` 上整树 fresh ASCII 镜像 `.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 59s**；`rtsPureTest` **324 XML / 1380 tests / 0 fail/0 err/0 skip**；`r2Test` **285 XML / 1337 tests / 0 fail/0 err/0 skip**；合计 **2717/0/0/0**（基线2700 + P111 17）。P016 ArchUnit/语言配对（27键）/源规则全绿；P111 四套件全绿。
- 静态：P111 生产只 import java + P007/P104/P106/P108（api/rtsUiCore/rtsUiKit）与自身；无 MC/Forge/LWJAR/仓储/P031/P047/P065/P070 实现/autoCore/Gson/旧 `com.gtnhrts.*`；无文件/网络/线程/墙钟/随机/日志/static mutable；无坐标/NBT/物品/玩家口令字段；无 PageId/命令 type/RTS 码新注册（命令 type 字符串仅白名单数组常量）。

## 边界与测试证据（P111 §6）

| # | 证据 |
|---:|---|
| 1 直读实现/NBT/世界权限 | 生产零实现 import；`StoragePageTest.render...`仅视图/Canvas；`StorageLineTest`断言文本无 `pos=/GridPos/NBT`；`StorageRegionView`无几何字段；`StorageActions`只发白名单命令 |
| 2 catalog UNKNOWN/UNAVAILABLE/MISSING_MOD/无权限不猜 | `StorageCatalogTest.catalogDisplays...`、`unavailableUnknownAndMissingMod...`（占位/原因键、visible空、不显示0、不标成功）、`workspaceSelectionAndPermission...`（unknown/denied/pending/空来源均不允许） |
| 3 workspace pending/旧结果/失败/删除取消 | `StoragePolicyTest.workspaceActions...`（pending重复不重发、ok仅受理、待核对008、确认取消不提交、确认一次confirmToken、失败保留draft且不乐观改）；`StoragePageTest.missingSelection...`（读取新revision释放pending、旧selected清除不发旧id） |
| 4 region/list 冲突/PASSIVE/无效目标/保存失败/取消 | `StoragePolicyTest.rulesRegions...`保持源顺序不重排、PASSIVE标记；`regionAndListEditing...`白名单校验/非法拒绝/删除与clear一次性确认/取消不发/失败draft保留无乐观改；`StorageCatalogTest`状态草稿持久 |
| 5 permissions | `StorageCatalogTest.workspaceSelectionAndPermission...`、`StoragePolicyTest.permissionGrantRevoke...`（ALLOWED需非空source、DENIED/UNKNOWN/pending不授权、page.canInvoke、pending不重发、拒绝码003不改视图/draft） |
| 6 lines modes/bind/unbind/queue read-only | `StorageLineTest.linesShow...`（PROXY/BLACK_BOX/PASSIVE、queue摘要、binding endpoint/containerRef、unbound、unknown/outputBlocked）、`lineBindingChanges...`（只允许storage.line白名单/无队列编辑）、`unbindRequires...`（确认取消/一次性、失败不乐观改保持原binding） |
| 7 coords/NBT/player/隐私 | `StorageRegionView.Region`无坐标字段；`StorageLineView.Binding`仅ids/ref/status；render文本断言无pos/GridPos/NBT；`StorageActions`args白名单无坐标/NBT/玩家名/令牌（确认token只作confirmToken）；handoff披露 |
| 8 关页重开/重进/选消失/revision | `StorageCatalogTest.pageStateAndDraftStoreMirror...`（tab/filter/selection/collapsed/scroll/draft经StatePort恢复、损坏port回默认+degraded）；`StoragePageTest.missingSelection...`（remove selected清空、旧id不提交、pending由新revision释放） |
| 9 480×270/宽中窄/主题/缺文本/状态保留 | `StoragePageTest.pageIdentityAndThreeBreakpoints...`、`renderAllTabs...`（四页签×480/1200 canvas invalidOps空、ops bounds内、仅ThemeStyle色、passive提示）；`StorageLayout`三断点；`StorageViewState`布局切换不改状态（无物理px/缓存） |
| 10 输入焦点/B-P-K/组合Enter/Esc/NEI/无UI | `StoragePageTest.focusedTextFields...`、`escapeOrder...`；`StorageInputConsumer`仅PAGE owner（NEI不抢），composition只上屏、下一plain Enter一次、pending不重发；无UI/页面注册/IME真实由P114/P107/P108负责未在本包实现 |

## Caveats / 未解决（必须披露）

1. **真实只读视图契约缺口**：实际 `UiSnapshot.sections` 是 `Map<String,Object>`，仓库中 P031/P047/P065/P070 未提供冻结的 UI 专用 DTO/section 键；P111 §3内采用 neutral 只读 `Source/Snapshot/Record` 端口（fakes 在 r2Test），未直接 import P031/P047/P065/P070 业务实现，也未从真实 `UiSnapshot.sections` 反序列化。真实宿主必须实现 adapter 将 P031 Catalog/Registry、P047 PolicySnapshot/PolicyRegion/StorageRule、P065 ProductionQueue/QueueEntry、P070 LineBinding/ExternalIoBinding/PassiveLine 映射到视图（不含坐标/NBT/物品列表）；映射与真实权限结论/字段来源待 P147/共享协调。记 `NEED_SHARED_CHANGE(P031/P047/P065/P070/P026/P111)`。
2. **P015 命令表未落盘实际注册**：本包按 P111 §4 白名单构造 `storage.workspace/storage.region/storage.list/storage.permission/storage.line` 及 action/参数，但仓库实际 P015 command registry/领域 handler 未见这些 type/参数校验（尤其 `rule/listMode/priority` 格式、permissionKey/subject 语义、line endpoint/containerRef 身份）；未改 P015/API/命令表。真实命令受理/拒绝/确认令牌/幂等由宿主 adapter/P015 实现，本包 neutral `CommandSink`/`ConfirmSink` 注入测试；`UiResult.ok` 仅受理，待新 revision 后视图核对。记 `NEED_SHARED_CHANGE(P015/P111/P147)`，若宿主不提供类型将得 RTS-UI-003/未接。
3. **真实 P108/P104 宿主未端到端**：`attach(CommanderPageContext)` 代码调用 context.draft/editDraft/pageState/submit/confirm/takeConfirmed，但测试全部注入 fake `StorageActions.CommandSink/ConfirmSink` + `StorageViewState.StatePort`，没有构造真实 `CommanderPageContext/HostServices` 的测试（其构造器在 commander 包私有），也无页面注册（`CommanderPageRegistry` 需宿主调用 `register(storagePage)`）。`StorageActions` pending 为自己的 submittedRevision map，不是 P104 真实 CommandTracker（`UiResult.pending` 仅参考保留 guard）；`observeRevision` 由页面 refresh/宿主 tick 推动，若宿主从不更新 revision pending 会保持等待直到新读回。真实 IME/FocusManager/NEI/文本焦点由 P104/P107/P114/P116 路由，本包只处理 `InputOwner.PAGE` 防御性组合态；未接 P113 提示/定位覆盖层，未注册页面命令/按键/图像，未改 P108 壳。
4. **UI 能力边界**：实现了四页签只读展示、过滤/选择/层/键盘输入/待确认与 pending/占位渲染；`Canvas2D` 绘制为按行/代码 key 的**无头基础呈现**（未实现复杂控件几何/真实鼠标命中/树形/列表虚拟滚动的完整显示层、滚动条绘制、点击按钮的完整交互、工整的换行布局；`moveSelection` 键盘/滚轮支持 but 鼠标 MOUSE_DOWN/UP 未在本包处理，需 P108/P106 控件或后续页面完善），渲染只是将关键字段/原因/占位/动作键写入 DrawList，不是实机 UI 打磨完成。真实宽/窄重排、主题/语言/字体缩放切换已有纯几何/颜色 token 保障但未在 MC 屏幕/GL 实机验证；未打包/未安装/未启动客户端；`BLOCKED_MC_TEST_HARNESS`。
5. **权限/命令本地校验语义**：按规范和“绝不本地判权限”，`StorageActions` 本身不拒绝无权限调用；权限仅由视图展示，`StoragePage.canInvoke` 提供 readable+!readOnly+permissionView.allows 的本地禁用判定，真实 UI 按钮/宿主必须使用它且 P015 仍须末次授权判定。权限 key 常量 `PERM_*` 是本页 UI 语义 key，未视为 P047 已冻结权限字典；实际 subject/permissionKey 映射由 adapter/P047 给出。`PASSIVE` 只显示不预测/不作为库存；不本地判优先级冲突。
6. **保存 > 64KB/命令参数类型**：`UiCommand.args` 用 Integer priority + String 其它；真实 P015 codec 可能要求 String/threshold 验证，未改/未验证；本包无真实业务 store/文件/数据库。
7. **测试路径**：P111 §3 在 `rtsUi` + `src/test/java/...ui.page.storage` 4 类；按山楂派工放 r2Test（因 rtsUi 依赖/render）执行，未新增额外测试文件/语言键，handoff 另计；无独立 reviewer/未实机。基线与总控回执以提交后的 exact diff 为准。

## 给后继/宿主接口

- 宿主必须实现六个 `Source.read()`（Catalog/Workspace/Permission/Policy/Region/Line）读取 P031/P047/P065/P070 只读 snapshot（无坐标/NBT/库存），注入 `StoragePage`；`PageId` 只用 `storage`，由宿主/模块入口向 P108 registry 注册本 page；不新增 PageId/命令 type 注册。
- 真实命令出口适配 `StorageActions.CommandSink`=>P108 `context.submit`（或 `CommanderPageContext` 绑定），`ConfirmSink`=>context.confirm/takeConfirmed；`StoragePage.refresh()` 读新快照/revision 后核对；`ok=true` 仅受理，业务成功由新视图字段（workspace/rule/line 等）确认。删除/清空/解绑一律确认一次且不重放。
- 后继 P113 读 `StorageActions.Outcome`/`lastOutcome()` 和视图占位；P114/外壳负责实际页面/命令贡献与提示；P147 实机验收记录。无 API/P015/P104/P108/P031/P047/P065/P070 改动。

## 复现命令

```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.storage.*" --offline --console=plain --no-watch-fs
.\gradlew.bat r2Check --offline --console=plain --no-watch-fs
```
- 定向：4类17/17；整树：BUILD SUCCESSFUL in 59s；纯1380/0/0/0（324 XML）+ r2Test1337/0/0/0（285 XML）=**2717/0/0/0**；P016全绿。
