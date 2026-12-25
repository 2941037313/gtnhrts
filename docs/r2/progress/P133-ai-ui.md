# P133 · AI 页面、工具回执与脱敏展示 — 交付交接

- 状态：**DONE_WITH_CAVEAT · NEED_CONTRACT_CHANGE（P108/P114/P130/P132真实UI与命令宿主）· BLOCKED_MC_TEST_HARNESS**。按 §3 写集（`rtsAddons/ai/ui/**`、`src/test`、`src/rtsPureTest`、`ai.ui.lang`）实现纯中性视图模型+可注入 `AiPageUiPort`+fake测试；rtsAddons Gradle依赖只有rtsApi/rtsCore/rtsAutoCore/rtsArchCore，不含rtsUi/rtsAutomation，不改build/API/反射，不伪接P108 CommanderPage/P114 UiContribution/P130控制器。
- 分支/worktree：`pkg/P133-ai-ui` @ `.agents/worktrees/P133-ai-ui`；基线 **`rewrite-v2@e71bff44`**（代码daf1386d，108包2096/0）。执行：杏仁，2026-12-26凌晨。
- 新增：`src/rtsAddons/java/com/gtnhrts/rts/addons/ai/ui/` **9生产类**（AiToolCardView、AiApprovalView、AiCancelView、AiMessageView、AiConversationView、AiPageState、AiPageUiPort、AiPage、package-info）；`src/test/.../ai/ui/AiViewModelTest.java`（4）；`src/rtsPureTest/.../test/addons/ai/ui/AiUiStateContractTest.java`（1）；en_US/zh_CN `ai.ui.lang` **各22键同键**；本交接。零MC/Forge/HTTP/provider/状态机/文件/线程/sleep import；P010 `Redactor`只用于脱敏摘要。

## 已实现纯中性视图/行为
- **AiPageState**(enabled,configured,conversation,approvals,activeRequests,lastError)：只读快照；`pageAvailable=enabled&&configured`；默认关→`rts.ai.ui.disabledGoSettings`，启用未配置→`rts.ai.ui.notConfigured`；lastError仅稳定 `RTS-AI-xxx`，其他上游文本丢弃。
- **AiToolCardView**(requestId,tool,risk,state,targetSummary,argsHashShort,planHashShort,resultSummary,errorCode)：从真实 ToolCallRequest + ToolRisk + 8态 ToolRequestState 经真实P010 Redactor生成；raw args含api_key/detail等被mask，view只保留脱敏摘要/哈希前12位，不持有raw args/plan；8种状态映射各一 `rts.ai.ui.tool.state.<name>`（含PENDING/APPROVED/EXECUTING/SUCCEEDED/FAILED/UNCERTAIN/DENIED/CANCELLED）；只有SUCCEEDED `terminalSuccess()`；PENDING/202/UNCERTAIN不显完成；工具卡永不提供批准能力（`mayDisplayApprovalButton=false`），模型/工具结果不产批准按钮。errorCode非 `RTS-AI-xxx`规范化空；resultSummary经Redactor（URL/IP/路径掩码），调用方仍不得传密钥/上游body。
- **AiApprovalView**：从真实 ApprovalBinding 展示approvalId/requestId/tool/target/quantity/scope/planHashShort(12)/argsHashShort(12)/expiresAt/state；`canDecide(humanOrigin,nowMs)` 必须humanOrigin && state WAITING_APPROVAL && now<expiresAt；`bindingMatches(current)`比较全部可见字段+full planHash/argsHash前缀，参数变化（含hash变）→旧审批不匹配；模型/工具/过期/已用均不可决策；无自动批准/无批准令牌透显。
- **AiCancelView**：from(requestId,state,reconciled)；cancelled仅CANCELLED，executing含EXECUTING/UNCERTAIN；状态键 `stoppedUnsent`（已确认停且未发）/`sentReconcile`（已发/不确定只核对）/`stopped`/`notCancelled`；不冒称发送后没发生，不自动重试。
- **AiMessageView/AiConversationView**：消息id/role/state/content/partial/toolCards；partial chunk append保持`partial=true`，finish(cancelled)才清partial并标CANCELLED；ConversationView固定页大小默认40，虚拟分页 visible()，pageCount/setPage clamp，追加流不覆盖旧消息、关闭旧partial后late chunk拒绝，长文本 `longTextPage` 按字符页；同步、无线程/无墙钟、不卡主线程；仅内存view，不持久化/不执行P130会话状态机。
- **AiPageUiPort**（可注入接口）：`AiPageState read(nowMs)`、`Optional<ApprovalBinding> currentBinding(id)`、`boolean submit(UiCommand)`。P133**不提供真实适配器**；由P108/P114/P130 host实现只读快照/事件订阅/命令出口；默认无后端时页面呈现disabled，不存在页面时无监听（host义务）。
- **AiPage**：中性presenter，常量PAGE_ID=`rts.ai.chat`，命令仅白名单 `ai.chat.send`/`ai.approval.decide`/`ai.cancel`/`ai.stop`，全部 `CommandOrigin.PLAYER_UI`、`dryRun=false`、confirmToken=null（不伪确认）；`sendChat(input,composing,now)` composing/空白/不可用拒绝，仅生成UiCommand args message=input（用户会话输入只在command，不写日志/诊断/导出，本包不log）；`decideApproval(view,decision,humanOrigin,now)`要求humanOrigin、可用、view可决策且port.currentBinding存在且bindingMatches（参数变化拒），args只approvalId/requestId/decision/planHashfull/argsHashfull；`cancel(requestId)`→ai.cancel args requestId；`stop(now)`→ai.stop空args；不自动新命令/不直接执行工具/不建任务/不把202或UiResult受理当完成（本类不解释完成态）。`submittedIntents`计数。
- **lang**：en/zh各22键（title/disabled/notConfigured/chat.placeholder/chat.send/8 tool.state/cancel4/approval title approve deny expired changed），UTF-8无BOM同键，未改其它lang。

## 验证（fresh ASCII `p133-build-ascii`）

| 项 | 命令 | 实际 |
|---|---|---|
| 定向 | `r2Test --tests "com.gtnhrts.rts.addons.ai.ui.*" rtsPureTest --tests "com.gtnhrts.rts.test.addons.ai.ui.*" --offline --console=plain` | **BUILD SUCCESSFUL 2m51s**；`AiViewModelTest` **4/4**（工具卡8态/脱敏/PENDING非成功/UNCERTAIN；审批human/过期/参数hash变化失效/无模型批准按钮；默认关/未配置/composing Enter拒/命令类型origin/args；取消真实状态/partial分页/longTextPage）；pure `AiUiStateContractTest` **1/1**（只验证真实C08枚举8态+ApprovalBinding哈希长度；非UI模型）。 |
| 整树 | `r2Check --offline --console=plain` | **BUILD SUCCESSFUL in 1m20s**；`rtsPureTest` **262 classes/1129 tests/0fail/0err/0skip**（基线1128+foundation1）；`r2Test` **221 classes/972 tests/0fail/0err/0skip**（基线968+AiViewModelTest4）；合计 **2101 PASSED/0 FAILED**；P016 ArchUnit/语言/源规则全绿。 |
| 实机 | — | **未实机/未打包**：无真实MC/AI页面/HTTP/provider/流式网络/审批写回/取消回执/滚动/IME；`BLOCKED_MC_TEST_HARNESS`。 |

## 必须保留的缺口/偏离
1. **无真实P108/P114注册**：rtsAddons依赖不含rtsUi，不能import P108 `CommanderPage/Context/Registry`、P114 `UiContribution`；本包未实际注册AiPage/面板/命令贡献，PAGE_ID仅字符串，无AiPageRenderer真实屏/MC绘制；host须在P014/P108/P114适配把AiPage包成贡献/面板并提供AiPageUiPort；默认admin/pb中AI页不在SSK都会被这个适配控制。当前不存在可运行的AI页/监听。
2. **无真实P130/P132绑定**：未直接调用AiCoreConfig/ConversationController/ApprovalService/CancelService/HTTP/Provider；真实快照/审批binding/取消真实回执/流式增量/取消/停止需host读P130服务映射到AiPageUiPort与AiPageState/AiConversationView；本包命令 `ai.chat.send`/`ai.approval.decide`/`ai.cancel`/`ai.stop` 的参数名（message/approvalId/requestId/decision/planHash/argsHash）未验证存在主线已注册命令handler，实际可能不被P015/P130受理；UiResult.ok不表示完成，本包不消费/不展示完成（宿主须实现）。
3. **纯视图模型非持久化**：conversation messages/partial/page/AiPageState仅内存，不自动保存历史/不自动续发/不登记跨重登恢复；host必须用P130/AiStore或上层保存；关闭切页后重开保留由host；cancel/stop只发intent不等待/不轮询回执；迟到结果不覆盖仅靠host更新AiPageState。无真实流式背压/回调线程/IO调度，无性能实机；长回复仅本地分页/字符切页。
4. **脱敏边界**：AiToolCardView调用真实P010 Redactor.redactFields用于args/target/resultSummary；Redactor对plain text unlisted keys/复合generic等P010残余heuristic仍适用，本包不保证所有自由文本结果彻底脱敏；resultSummary调用方应传已脱敏安全摘要，本包不会读取/记录P130原始tool args/plan；AiPage.sendChat的message是用户会话输入，仅按UiCommand提交（命令传输/下游不得写日志/导出原文，由host/P130保证）；本包未实现审计/导出过滤；未显示token/api key（只有AiPageState.configured布尔），未集成实际SecretStore。
5. **审批安全仅模型门**：当前绑定匹配/expired/humanOrigin校验在AiPage.decideApproval；真实P130 ApprovalService是否再次校验哈希/player/session、审批按钮真实点击是否human来源、模型/工具是否可伪造控件须host/安全层保证；不自动批准/不重试写；本包无真实审批弹层/P113 Overlay渲染/输入消费者（无rtsUi依赖）。
6. **rtsPureTest classpath不含rtsAddons**（依赖仅api/core等），UI模型全在r2Test；pure只放C08真实API foundation1，不伪调生产；若要求纯模型pure需build/sourceSet owner调整记NEED_SHARED_CHANGE。
7. **无HTTP/provider/状态机**：不触网络/不发请求/不切provider/不调工具/不建任务/不打开窗口/不点击；不显示团队/服务端可用；未改API/build/CI/P130–P132/P108/P114/P010/P015/P104/P107/旧码，无团队面板。无实机MC/GL/IME/HTTP/审批/取消，BLOCKED。
8. `AiPage.allowsApprovalControl`恒false（任何模型/工具卡），但真实UI须不渲染按钮；仅测试模型。`AiConversationView` pageSize固定/DEFAULT40为包内默认；paging/testing仅基本；无独立性能/压力验证。

## 回执摘要
- 结论 `DONE_WITH_CAVEAT · NEED_CONTRACT_CHANGE · BLOCKED_MC_TEST_HARNESS`；新增9生产+1r2测试类4+1pure foundation+2lang22键+handoff；定向4/4+1/1；整树 **2101/0**（pure1129+r2Test972）；无真实UI/HTTP/审批接线/未实机/未打包；不自行merge/push。
