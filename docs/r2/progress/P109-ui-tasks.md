# P109 · tasks 单页四页签（任务/队列/总览/诊断中心）— 交接

- 状态：**DONE_WITH_CAVEAT · NEED_SHARED_CHANGE(P026/P109, P015/P109) · 未实机 · 待山楂复核/终审**。
- 分支/worktree：`pkg/P109-ui-tasks` @ `.agents/worktrees/P109-ui-tasks`；执行者年糕（dsh-3）；2026-12-26 00:10 开工，00:50 交付候选。
- 基线：总控指定最新 `rewrite-v2@1ea8eba9`（代码 `33937629`，计入 P048 第103包）；代码提交 `857c0e42 feat(r2-ui): add tasks, queue, overview and diagnostics center page` + `68c6e20a test(r2-ui): cover tasks page layout, queue, actions and diagnostics`；先 merge `rewrite-v2@8b401803`（P115/P066 等）于 `3195d0cf`，再 merge 最新 `rewrite-v2@685ddc07`（P091 等）于 `e87432eb`；本交接 docs 提交后的最终 HEAD 见回执。未自行 merge/push。

## 实际写集（相对主线仅以下新增，无修改/删除）

| 类别 | 新增路径 | 内容 |
|---|---|---|
| 生产（12） | `src/rtsUi/java/com/gtnhrts/rts/ui/page/tasks/` | `TasksPage TasksTabs TasksViewState TasksLayout TasksInputConsumer TasksListView TasksDetailView TasksQueueView TasksOverviewView TasksActions DiagnosticsCenterView DiagnosticsDetailView`（§3 明列 12 个文件名；§9 文字“11 源”与 §3 不一致，以 §3 为准，请总控确认） |
| 测试（4 类 18 @Test） | `src/test/java/com/gtnhrts/rts/ui/page/tasks/` | `TasksPageTest` **5**、`TasksQueueTest` **4**、`TasksActionsTest` **6**、`DiagnosticsCenterTest` **3** |
| 双语（2×15 键） | `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.tasks.lang` | `rts.ui.tasks.` 前缀：`title`、`tab.tasks/queue/overview/diagnostics`、`action.pause/resume/cancel/locate/export`、`state.pending/outcomeUnknown`、`empty.noTasks`、`diag.exportFailed`、`confirm.cancel`；中英同键 15/15，UTF-8 无 BOM |
| 交接（1） | `docs/r2/progress/P109-ui-tasks.md` | 本文件 |

**未修改**：`rtsApi`/C07 冻结接口、P007/P010/P011/P015、P023/P024/P026/P104/P105/P106/P107/P108/P113、`build.gradle.kts`/CI/旧 UI/旧测试/共享 README/语言总表/他包。**新增依赖/PageId/命令 type/RTS-* 码/语言键/配置键均零**；只用现有 `PageId("tasks")` 与 C03 已有 `RTS-UI-003/004/008/009` 语义（未在代码注册任何新错误码或事件）。

## 关键契约缺口与采用的最小只读接缝（需总控裁/后继接）

1. **P026 没有任务/队列/诊断的 typed sections 装配**。实际 `UiSnapshot.sections()` 是通用 `Map<String,Object>`；P026 只有通用 `ViewStore/ViewSnapshot/ViewKey`；主线没有把 P023/P024/P010 汇成 tasks 页 sections 的实现。为避免直连 `TaskService`/世界/存储/日志，同时不重定义/复制业务类型，`TasksPage` 构造注入显式只读端口：
   `public interface TasksReadOnlySource { TasksData read(); }`，`TasksData(List<TaskView> tasks, List<QueueSnapshot> queues, List<TaskDiagnosticReport> reports, List<DiagnosticView> diagnostics)` **只持真实冻结只读记录列表**（组件不可变 copy，测试断言不可修改）。生产真实 P023/P024/P026/P010 装配器未接 → `NEED_SHARED_CHANGE(P026/P109)`；页面真实宿主也尚未 `new TasksPage(source)` 注册（需 P147/P026/P014 装配时传只读快照函数）。
2. **P015 真实命令注册表未含契约五命令**。`BuiltinRts2Commands` 仍只有 `rts2.status/rts2.stop`；`TaskDiagCommands` 提供 `task.start/pause/resume/cancel/acknowledge`，无 `task.locate`/`diag.export`。本包只按 §4 构造 `task.pause/resume/cancel/locate`、`diag.export` 的 `UiCommand`（不注册、不执行、不直连 core），经 `CommanderPageContext.submit → HostCommandBridge → CommandBus`。纯测试 Fake `CommandBus` 验证受理；真实 HostCommandBridge 在当前主线对未注册命令会按 P104/P015 拒（RTS-UI-008/003），不会真正暂停任务、定位或导出 → `NEED_SHARED_CHANGE(P015/P109)`。P023 的 `task.start`/`task.acknowledge` 建议动作不属本包冻结白名单，按“未知动作→RTS-UI-003”本地拒绝。
3. **真实数据/真实屏未验**：无 MC/Forge/旧 com.gtnhrts.ui/服务实现/世界/容器/日志/文件/网络/线程/墙钟/静态可变缓存/单例。生产无游戏 import；只引用 `api.*`、UI kit/runtime/commander、以及 P023/P024 的纯只读记录 `core.task.diag.{TaskDiagnosticReport,TaskProgressSnapshot,TaskBlockReason,TaskBlockKind}`、`core.task.queue.QueueSnapshot`。`rtsUi` 本已依赖 core；P016 ArchUnit/语言/源规则在整树全绿。
4. **纯无头，不是端到端**：测试用真实 `CommanderShell`、`CommanderPageContext`、`CommanderDialogs`、`UiRuntime`、`CommandTracker`、`DraftStore`、`HostCommandBridge`、`Canvas2D/DrawList/HitRegion`、`ThemeStyle`，`CommandBus` 为记录参数/可切受理的 Fake；`TextMeasurer` 为确定性无头替身，无真实字体测量/GL/鼠标键盘/IME/NEI/文件落盘。页面文案在 `DrawList` 仍为语言键占位（沿用 P108/P107 无头绘制约定），真实加载 `ui.tasks.lang` 需宿主语言层。
5. **滚动/输入范围**：只注册 `InputOwner.PAGE` 的页内 consumer（由 P108 调用）；无 IME/TEXT_FIELD/NEI/全局监听。支持页内鼠标按下命中、Up 键/PageUp/PageDown、Enter/Space、Esc 仅页内关闭详情层、WHEEL 的页面滚动；拖拽滚动/真实滚轮转发/NEI 遮挡与 P108/P107/P116 实机未验（P108 先于页面处理自己的输入/MOUSE_MOVE，page 不抢）。键盘键码釆用无头约定的 1/28/33/34/38/40/57；真实 GLFW 键码/输入翻译交 P107/P147。
6. **间距/尺寸细节**：颜色全部 `ThemeStyle.argb(ThemeKeys.*)`，字号/行高/半径/边框取 `ThemeStyle.metric/RADIUS_SM/BORDER_WIDTH/FONT_SCALE`；宽≥1080/中720–1079/窄<720 及虚拟像素为契约断点。部分小间距/行内 2–8 虚拟像素 clamp 仍为字面量（同 P113 overlay 的 clamp 做法），未全部改走 `ThemeKeys.SPACING`；如需严格一律 token 化请裁。无硬编码 ARGB/物理像素读取。
7. **状态损坏降级**：`TasksViewState.restore` 对非空不可解析草稿置 `corrupted`，页面默认态只读（不覆盖原 DraftStore 原件、禁止页态/操作提交），状态区显示 `RTS-UI-004` 码（§3 没有专用“页态损坏”玩家文案键，未擅自加键；message 仍只有既有键），需文案/回调由 P011/P104/P147 决定。`corrupted` 标记不持久化。损坏检测只识别非空非法前缀/截断 `%xxxx` 转义/非法 tab 等结构级问题，不保证任意篡改内容都判损坏。

## 实现契约

### 页、布局、状态

- **`TasksPage implements CommanderPage`**：`page()=PageId("tasks")`（唯一）、`titleKey="rts.ui.tasks.title"`、`order=0`；唯一页内状态 `tasks.view` DraftStore 字段（P104 `DraftStore`，由 `UiRuntime.editDraft` 包装，保存于 P104 的每页 UI-state 草稿切片，不写业务 store、不落 token/命令参数/任务数据）。`attach` 还原页态并建 `TasksActions`/`TasksInputConsumer`；`dispose` 清空 listener/临时状态；context 仅在 attach 后可用。`TasksPage.EMPTY_SOURCE` 给无数据默认构造（测试/宿主兜底），真实数据由构造参数给。`TasksReadOnlySource.read()` 每次 render/动作局部读取，null 视作空列表；不保留业务可变引用。
- **`TasksTabs`**：`TASKS`（id tasks，默认）、`QUEUE`、`OVERVIEW`、`DIAGNOSTICS`；只有页内枚举，不新增 PageId/导航页；`parse` 未知回 TASKS。
- **`TasksLayout`**：只吃 P108 `PageFrame.bounds()` 的虚拟边界与 theme.metric(FONT_SCALE)，不读物理像素。宽 ≥1080 双栏（主 42%/详情 58%），中 720–1079 双栏（55%/45%），窄 <720 单栏：默认全宽列表（detail 宽 0），选中打开详情后切全宽详情（primary 宽 0），Esc/页内返回关闭；480×270 验证单栏几何不分栏、内容宽度在虚拟边界内（实际 P108 内容宽 464）。页签条在顶部；内缩的 padding 为虚拟单位。宽/中详情常显；窄关闭不绘制详情。不缓存跨帧物理布局，仅保留本次 `lastLayout` 实例字段，尺寸 change 只重算几何，页态不动。
- **`TasksViewState`**：实例字段 `tab,selectedTaskId,selectedDiagnosticId,selectedGroupId,filters,expandedGroups≤128,taskScroll,diagnosticScroll,queueScroll,detailOpen,diagnosticDetailOpen,corrupted`；`filters` 白名单 `status/reason/severity/module/task`；滚动 clamp≥0；序列化 `v=1;...` 自分隔转义（非字母数字及 `.:_-` 编 `%hhhh`），不存 token/命令参数；空/不存在用默认，损坏降级见 caveat。`PageStateStore` 未直接用，页态只走 P104 `DraftStore` 的页面草稿切片（契约允许 PageStateStore/DraftStore 二选一）。筛选/选中/页签重置只在用户切换时发生，切页签不清选中/筛选；切页签关闭各自详情标记。
- **`TasksInputConsumer`**：只做页内 `InputOwner.PAGE`（非 PAGE 一律 unhandled），`FOCUS_LOST` 释放 pressed，`MOUSE_DOWN` 在 `HitTester` 命中时激活并返回 handled（`MOUSE_UP` 不重复激活，防止 P108 的 shell double dispatch），`WHEEL` 调局部滚动，KEY_DOWN：`1`→优先关页内详情否则 unhandled 交回 P108 路由、`33/34`→滚动一屏、`38/40`→选上一/下一可见/过滤行、`28/57`→打开详情；`CHAR/TEXT/IME` 无处理、无全局注册。点击整行/按钮才会调用 `activate`；`TasksPage.hitRegions` 仅当前可见行/页签/按钮，不把虚拟化外行变命中。
- **持久化/修订**：页态 `persistState` 在本地选择/筛选/滚动/页签后 `editDraft`（P104 bump revision）。**命令提交前**的本地状态已写入，提交成功后/一键按钮的 `activate` **不再** `persistState`，避免刚 submit 的 in-flight command 的 `expectedRevision` 被 UI bump 成 stale（自验中真实发现并修复：先前动作点击后 editDraft 使 P104 完成结果被 DISCARD，现不重发、不误判）。若在途时用户又改变页态/筛选，P104 revision 仍按原语义使旧结果过期；页面保留变化后状态显示待核对，不重放。

### 只读列表 / 详情 / 队列 / 总览 / 诊断

- **`TasksListView`**：`filtered` 按 task id/state/filter reason/severity/报告阻塞原因/module（`titleKey` 包含，启发式只读过滤）过滤；不改数据。列表行高 `max(22, 13*fontScale+8)`，只绘制可见窗口 `[scroll,scroll+cap]`，用 `pushClip`；每行画状态色条/标题键+TaskState（+failure code 仅身份信息）、仅在 total>0 时按 done/total 画比例条；无 percent 无向上取整。空显示 `rts.ui.tasks.empty.noTasks`。状态色/文本取 ThemeKeys。所有字符串取字段/语言键，不拼日志原文。
- **`TasksDetailView`**：按 selectedTaskId 找当前只读 `TaskView`；不存在显示 `empty.noTasks` 占位（不崩溃）；展示 spec.titleKey、TaskId、state、progress（total>0 为 done/total+detailKey，否则仅 detailKey）、failure code+messageKey+retryable、匹配 `TaskDiagnosticReport.blockingReason` 的 reason code/messageKey/evidence。evidence 的 `sensitive=true` 值恒 `***`；**`sensitive=false` 的 reason 证据原值只在页面详情，不写事件/日志/持久化**（属只读 DiagnosticField 显示；如需连非敏感原值也隐藏请裁）。底部 `pause` 只在 RUNNING/WAITING 可用、`resume` 只在 PAUSED 可用、`cancel` 非终态可用、`locate` 非终态可用；对应 key 已在 P104 pending 或取消确认中时禁用并不可命中，其余不隐藏。按钮 labelKey 取 §3 的 action.*。
- **`TasksQueueView`**：只按 `QueueSnapshot.group.orderedChildren()/members` 原顺序画（不重排、不筛终态、不改优先级）；每组标题 `root`/parent task id + `(成员数)` + **所有成员 total>0 时**的精确 done/total 求和（任一 total<=0 就不显示比例，不臆造）；成员行前缀按 `spec.parent()!=null` 显示子缩进 `- `，序号来自 `queue.position`（原位置保留终态），状态 `[TaskState]`；如该任务报告有 blockingReason 追加其 `messageKey`；空队列显示 `empty.noTasks`。行容量仅可见窗口裁剪/局部滚轮/翻页。
- **`TasksOverviewView`**：只汇总传入只读列表，不查询/重算业务；`Overview(totalTasks, states EnumMap counts, blocked, failed, pending=WAITING+PAUSED, running, diagnostics, topBlocked≤5)`；`BlockCount(messageKey,count)` 按 messageKey 分组计数、count 降序再字典序，missing 显示 0/不产生条目；绘制总数/运行/暂停等待/阻塞/失败/诊断数、所有非零状态计数与 TopN 阻塞原因 messageKey。不虚构 total/不向上取整。**总览没有跨任务父组/自动化状态的专用 P026 聚合字段**，只有上述可证明只读计数；其余显示为空/不造数。
- **`DiagnosticsCenterView`**：过滤只看 `DiagnosticView` 字段：severity.name 忽略大小写、reasonCode 精确、taskId 精确、module 仅当 fields 的 key 含 `module` 且 value 含过滤串；输出 unmodifiable filtered。只显示 severity 分类色条+`titleKey`（**不把 reasonCode 当玩家文案/不读日志原文/堆栈**），有 exportRef 时显示安全引用标记；敏感/`sensitiveHidden` 详情恒 ***，不提供显示原文/复制原文按钮。空显示 empty.noTasks。查询不改诊断数据、不发事件。
- **`DiagnosticsDetailView`**：显示 severity + titleKey、taskId（若有）、每个 field 的 `labelKey: value`（`sensitive||sensitiveHidden` 时 value 恒 `***`，连非敏感字段在 sensitiveHidden 下也强制 ***）、exportRef（若存在，仅安全展示引用，不拼路径、不落盘）；动作按钮：view.exportRef 非空才显示导出按钮；`DiagnosticAction` 仅当 type 属契约五命令且 target 非空（diag.export 还需 view.exportRef 非空）才显示；`requiresConfirm`/cancel 按键按下只开 P108 确认，不直接提交；pending/有未决确认按钮禁用。

### `TasksActions` 命令/确认/pending 语义

- 唯一出口 `CommanderPageContext`：`submit(UiCommand)`、`confirm(CommanderDialogs.ConfirmRequest)`、`takeConfirmed(dialogId)`、读 `snapshot().sections().get("commands")`；不自建 CommandBus/监听/事件/日志/IO/线程/静态缓存。构造 `requestId="tasks-N"`（每意图新 ID，重试/取消确认也新 ID；失败不能复用旧 ID）、`origin=CommandOrigin.PLAYER_UI`、`dryRun=false`、`confirmToken=null` 除确认后提交用**该次 P108 确认回执 dialogId**。
- 参数白名单只出现 `taskId` / `exportRef` 两种（§4 允许的子集）；never display name、坐标、日志、聊天、token。`pause(taskId)` 仅 RUNNING/WAITING、`resume` 仅 PAUSED、`locate` 仅当前快照存在任务、`requestCancel` 仅非终态；同时本地 key 在途则 `RTS-UI-003` + `state.pending`，不生成第二次 submit/不改数据。对旧/不存在任务不提交（`RTS-UI-003`）。`exportDiagnostics(view)` 只取 `view.exportRef`，缺失本地 `RTS-UI-009` + `diag.exportFailed`；存在只发 `diag.export`，args 仅 `{exportRef}`。**不拼文件/不落盘/不导出**。
- `diagnosticAction(view, action)`：`task.pause/resume/cancel/locate` → 同名命令，args `{taskId: action.target}`；`diag.export` → args `{exportRef: view.exportRef}`（不从 action.target 造路径；无 view.exportRef→009）；其它 type 一律 `RTS-UI-003` 不提交（本包不accept P023 的 task.start/acknowledge）。优先 `action.requiresConfirm()==true` 或 type `task.cancel` → 先 `context.confirm(ConfirmRequest(..., actionId, dangerous=true))` 得 dialogId 存入局部 map，不提交；否则直接 submit。取消/过期/回执不匹配：`takeConfirmed` 取不到→`RTS-UI-003`、无命令；重复 confirm 第二次必取不到→`RTS-UI-003`，不改业务状态。确认回执只调一次 `takeConfirmed`；确认入参/令牌不在界面绘制/日志/state 序列化。
- pending/结果：`pendingByKey` 存该意图 key→requestId；`refresh` 从 P104 `commands.all()`（section `commands` 是 `PendingCommand` 集合）对属于本页已提交的 requestId 做 reconciliation。不等于“fake bus 受理”：`UiResult.pending=true` 或 `ok=true` 也只缓存最后结果，不写 `lastAcceptedRequestId`，`pendingCount` 保持；只有 P104 tracker 已不在 pending 且 `ok()` 才记 accepted。失败（ok=false）/超时 P104 生成的 `RTS-UI-008` 保存 `failureCode` 与 `messageKey`（缺失回退 `state.outcomeUnknown`）；保留当前页签/选中/筛选/页态和源数据不动；不自动重试、不重发、不清空 pending 的其它 request。`seenResults` 保证每终态只向页面反馈一次（防旧失败每帧覆盖），迟到的旧 request 结果不结算新 pending/不重试；重复点同 key 在途按钮 UI 不命中且 Actions 再本地 003。`lastAcceptedRequestId` 仅测试/供观察，不是“业务已执行/成功”。
- 注意：真实 `HostCommandBridge` 会同步把受理 acknowledgement 写成 pending，后续完成需 host `acceptResult`/P104 tick 触发；同步失败会走 P015 的拒；本包不直接调 bridge。

## 覆盖（§6 十条）

| # | 结果/测试 |
|---:|---|
| 1 | 无服务/世界/日志 import（生产 grep 0）；只用真实只读记录+只读源；`TasksPageTest`/`TasksQueueTest` 断言源列表 unmodifiable、无 mutation（边界 `clear` 抛 UnsupportedOperationException）；P108 shell 的 `command` 出口由 FakeBus 捕获。 |
| 2 | `pendingDisablesOnlyThatActionAndPendingAcknowledgementIsNotSuccess`：暂停后 key pending、按钮不命中、再点不二发；P104 ack pending 不提前 accepted；完成后才 accepted；`rejectionUnknownOutcomeAndTimeoutRemainFailuresNotSuccess`：拒/超时 RTS-UI-008 显示 outcomeUnknown、无 resend、状态保留；`cancelledOrExpiredConfirmationNeverSubmitsAndLateOldResultNeverAffectsNewPending`：旧结果晚到不结新 pending、不自动重试。 |
| 3 | `cancelNeedsFreshConfirmationConsumesReceiptOnceAndUsesItOnlyAsToken`：request 不提交；confirm 后带 dialogId 作为 confirmToken 提交一次；重复 confirm null/003/no second command；`cancelledOrExpired...`：取消确认不取到回执→无命令/003；`DiagnosticsCenterTest` requiresConfirm 诊断动作确认前不提交。 |
| 4 | `pauseResumeLocateOnlySubmitWhitelistedCommandsAndNeverMutateTaskData`、`diagnosticActionsPreserveType...`：只发 `task.locate`/`exportRef` 白名单 args、无坐标、无玩家/相机/世界 import；数据 state 不变；`vanishedSelected...` 旧任务不存在→不提交。 |
| 5 | `sensitiveFieldsAreMaskedInRenderedListAndDetailAndNeverReachOps`：secret-value 不在 DrawList 文本（***）、隐藏 view 也掩码；`diagnosticActions...`：无 exportRef 显示失败键+009（不发命令）；导出只 `diag.export` args exportRef；无文件/日志 import；真实导出/落盘/P010 由下游。 |
| 6 | `diagnostics...`：requiresConfirm 动作确认前无提交，confirm 后发一次；未知 type 本地 003；不产生拷贝/查看原文动作；无日志/异常堆栈。sensitive/sensitiveHidden→***；titleKey 不显示 raw reasonCode。 |
| 7 | `vanishedSelectedTaskKeepsPageStateButNeverSendsAnActionForTheOldTask`：选中任务从新数据消失后详情空态、无 action 命中、发旧任务被本地 003 拒、页签/选中保留不崩；queue测试顺序/终态成员保持；`narrowSelection...` 状态保留；`corruptedPageState...` 损坏降级；无 stale-revision 专用字段/守卫（见 caveat）。 |
| 8 | `narrowSelection...`：选择→详情→关闭→切诊断→筛选→P104 DraftStore 序列化往返选中/筛选保留；`corruptedPageState...`：坏草稿不覆盖原值、只读；`TasksActionsTest` late old result/pending 不重发；跨世界/真实重启写盘未实机（P104 flush 未实机）。 |
| 9 | `pageIdentityFour...`：1280×720 宽双栏、900×720 中双栏、640×480 窄单栏、480×270 compact 断言宽度/空态/非异常；`narrowSelection...` 640×480 进详情仍窄；`TasksViewState` roundtrip 保留；导出状态/标题键固定；真实主题 token 切换/真实缩放/字体读取未实测；颜色/字号/半径 token 源码审计。 |
| 10 | 无 NEI/IME/TEXT_FIELD/全局 import 或注册；`pageOwnedInput...`：非 PAGE owner 键不处理、Esc 页内层处理/无层交回 shell、Space/Wheel 页面处理；`pageIdentity...`：只 `PageId("tasks")` 且重复注册同 tasks 被 P108 拒；无 UI fallback 由 P107/P114，现有无 UI 兜底是否自动发现本页取决于装配（未改）。 |

## 验证（命令行/Gradle 输出，当前工作基于最新合并后的 `3195d0cf`）

- 镜像：`%TEMP%\gtnhrts-p087-ascii`（robocopy 本 worktree `src` 全量，保留镜像 build 配置）；`JAVA_HOME=C:\Program Files\Java\jdk-25.0.1`；`GRADLE_USER_HOME=%TEMP%\gtnhrts-gradle-home-clean`。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.page.tasks.*" --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 20s**（4 类 18/18 PASSED；最终仅新增 480×270 断言后重跑整树通过并读 XML 18/18）。XML 类读数：`TasksPageTest tests=5 failures=0 errors=0`、`TasksQueueTest 4/0/0`、`TasksActionsTest 6/0/0`、`DiagnosticsCenterTest 3/0/0`。
- 合并主线 `rewrite-v2@8b401803` 后的整树：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → BUILD SUCCESSFUL in 2m 9s；纯 1128/0（261 套件）+ r2Test 953/0（214 类）= 2081/0。
- **最终合并最新主线 `rewrite-v2@685ddc07`（P091 等）后的整树（clean HEAD `e87432eb`，本交接更新 docs 提交前）**：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m 13s**；`build/test-results/rtsPureTest/*.xml` 261 套件 `tests=1128 failures=0 errors=0 skipped=0`；`build/test-results/r2Test/*.xml` 217 套件 `tests=961 failures=0 errors=0`；**合计 2089 PASSED / 0 FAILED**，P109 4类18测全绿（TasksPageTest5/Queue4/Actions6/Diagnostics3）。与指定起点 2030 相比新增本包 18 与主线后续他包测试（不逐包归因）；P016 ArchUnit/语言/源码规则全绿含本包（无 UI arch 例外修改）。相对 `rewrite-v2@685ddc07` 本分支当时仅本交接等 19 路径全新增；docs 更新后最终 HEAD/diff 以正式回执为准。
- 首次合并前基线 `rewrite-v2@1ea8eba9` 自验：整树 `r2Check --offline` SUCCESSFUL in 50s，纯 1127/0（260 套件）+ r2Test 921/0（208 类） = 2048/0；`P109` 18。后合并新增主线再跑如上。
- 最终交接提交后（若）再 merge 文档 tip / 他包仅 docs 不改代码，最终 HEAD 及最后一次 XML 以正式回执为准。

## 未解决/后继（不冒称）

- **真实数据装配**：需 P026 或协作方提供只读聚合/task/queue/diag sections，或在 P014/P147/McUiHost 组装时 `new TasksPage(() -> TasksData(...))` 并 `CommanderShell.register(page)`；当前生产入口未调用，真实 world/session 刷新/跨世界 P104 state restore/flush 未实机。不要从 UI 直读服务补 data。
- **命令真实执行**：P015/对应 core 模块需注册/授权 `task.pause/resume/cancel/locate` 与 `diag.export` 的 handler，并返回可信 UiResult（尤其导出失败 RTS-UI-009）；P023 的 `task.start/acknowledge` 是否应被本页接受而非本地 003 需总控裁；定位只发命令不移动；导出只发命令不拼文件/不落盘/不读日志。
- **真实 UI**：无 MC/Forge/OpenGL/真实 FontRenderer/屏幕/IME/NEI/控制器输入/语言资源加载；无实机、未打包、未安装、无独立 reviewer（待山楂复核）。FR-TASKS真实暂停/继续/取消/定位/导出验证交 P147。
- **布局细节**：微间距字面量 clamp、无横向溢出的完整像素断言仅结构性；未做截断省略/完整换行的高级文本布局，目前用 DrawText+clip 行裁剪，标题/原因过长会裁切而非省略号/多行（详情只按行绘制单行每项），未达 §5 完整多行省略/换行要求 → 后继 UI 文本布局/P106 TextLayout 接入。可读原文/显示引用范围按上文 caveat。
- 其它：P109 §9 的 PR 元数据/标签/标题并非本会话 GitHub 发布（不自行 push/PR/merge）；本交接只提交分支。P108 shell 对 page render 异常统一 `RTS-UI-002`/或外层 `RTS-UI-001`；本页不额外发诊断事件。P104 state corrupt 专用提示键缺，未新增 key。
