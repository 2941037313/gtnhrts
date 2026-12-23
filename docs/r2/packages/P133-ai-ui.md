# P133 · AI 页面、工具回执与脱敏展示

| 字段 | 值 |
|---|---|
| 包 ID | P133 |
| 名称 | AI 页面、工具回执与审批/取消/脱敏展示 |
| 模块 | 可选 `ai` + UI 贡献 |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-G |
| 顺序 | 见 `03` |
| 前置包 | P108、P114、P130 |
| 后继影响 | P150、P147 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/ai/ui/**`；`src/test/java/com/gtnhrts/rts/addons/ai/ui/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/ai/ui/**`；lang `ai.ui.lang` |
| 完成后仓库状态 | `ai` 默认关；AI 页经 P114 注册；显示对话/流式/工具状态/审批/取消/回执；不直接执行世界/任务；不显示密钥/敏感原文；长回复分页/取消 |

## 1. 目的与四层边界

**做什么**：通过 UI 扩展点提供 AI 页/面板：对话输入/流式显示/长回复分页、工具调用卡（工具名/风险/参数摘要/状态/结果摘要/错误码）、审批弹层（目标/数量/范围/计划哈希/参数哈希/到期/批准/拒绝）、取消/停止、回执/不确定状态、诊断/导出入口；只读 P130 状态/发 UiCommand；显示脱敏后的内容；不直接操作世界/任务。

**不做什么**：不实现状态机/HTTP/provider（P130–P132）；不直接执行工具/建任务/开窗/点击；不显示/记录 token/API key/prompt 原文（可显示用户输入会话内容，但不落日志/导出未脱敏）；不自动批准；不把 HTTP 202 当完成；不实现团队/服务端；不绕过 UI 输入所有权。

**以什么形式**：`AiPage`/`AiViewModel`/`AiToolCardView`/`AiApprovalView`/`AiConversationView` 纯视图模型 + `AiPageRenderer`（UI 宿主）；通过 `UiContribution` 注册页面/面板/命令；事件订阅只读；对话/工具状态来自 P130 快照；长回复虚拟滚动/分页；审批只发 `UiCommand`（批准/拒绝绑定参数）；取消/停止只发命令；不直接调 P130 写接口。

**做到什么程度**：AI 页在 UI 启用时可用、无 UI 时 HTTP/核心仍可用；默认关闭显示“去设置启用”；流式/长回复不卡；工具卡状态与 C08 8 态一致；审批显示绑定字段且参数变化后提示重新审批；取消显示“已停未发/已发只核对”真实结果；不回显令牌/密钥；输入法/焦点/滚动不误触；实机/未实机标注。

## 2. 上下文与接口

- `contracts/C08`（AI 状态/审批/取消/脱敏/30 工具）、`C07`（UI/页/输入/命令）、`P108/P114` 页面宿主、`P130` 核心状态、`P131` 流式、`P132` HTTP、`P150` 安全。
- 类型（本包视图模型；API 类型用 C08）：`AiPageState(enabled, configured, conversation, approvals, activeRequests, lastError)`, `AiMessageView(id, role, state, content, partial, toolCards)`, `AiToolCardView(requestId, tool, risk, state, targetSummary, argsHashShort, planHashShort, resultSummary, errorCode)`, `AiApprovalView(approvalId, requestId, tool, target, quantity, scope, planHashShort, argsHashShort, expiresAt, state)`, `AiCancelView(requestId, cancelled, executing, reconciled)`.
- 只读：P130 快照/查询；命令：`ai.chat.send`, `ai.approval.decide`, `ai.cancel`, `ai.stop`, `ai.clear`?（按 P130/P132 命令表；不新增未定义命令）；`UiResult.ok` 只表示受理。
- 敏感：prompt 属于用户对话内容；显示在会话区但不写日志/诊断/导出默认；工具参数/结果按 `Redactor` 摘要；token/API key 永不显示（只“已配置/未配置”）；错误码/消息键不带上游 body。
- 流式：分块追加、背压、滚动位置保持、可取消；部分回复标 `PARTIAL`；cancelled 后保留已收内容但不显示“完成”；新会话不覆盖旧流。
- 审批：显示全部绑定字段（目标/数量/范围/计划哈希/参数哈希/到期）；批准/拒绝按钮仅人工；参数变化后旧审批失效提示；到期/已用禁用；模型输出/工具结果无批准按钮（防自批）。
- 取消/停止：按钮发对应命令；显示真实回执（已停未发/已发只核对/已确认/不确定）；停止后不自动触发新命令；迟到结果不覆盖。
- 长内容：消息虚拟滚动/分页；工具卡折叠；长文本截断+展开；不阻塞主线程；输入法组合期间 Enter 不下单。
- 无 UI：页面不注册；AI HTTP/核心仍可工作；默认关提示；错误显示在诊断。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | AI/UI 关 | 无页面/无监听；核心正常 |
| 2 | 未配置 token/key | 显示“未配置”；不显示值 |
| 3 | 流式/长回复 | 分页/虚拟滚动/可取消；不卡主线程 |
| 4 | IME 组词 Enter | 不发送；只上屏 |
| 5 | 工具卡状态 | 与 8 态一致；不把 PENDING/202 显示为完成 |
| 6 | 审批参数变化 | 旧审批失效/提示；需重新审批 |
| 7 | 模型/工具结果伪造批准 | 不显示可批准控件/无权限 |
| 8 | 取消/停止 | 显示真实回执；不冒“没发生”；不自动新命令 |
| 9 | 不确定/超时 | 显示 UNCERTAIN/需核对；不重试写 |
| 10 | 错误/上游失败 | 仅稳定错误码/消息键；无 body/密钥 |
| 11 | token/key 显示 | 永远 `***`/未配置；日志/导出无 |
| 12 | 关闭/切页/重登 | 不丢已保存对话；不自动续发；不覆盖新状态 |
| 13 | 无 UI/模块禁用 | 页面移除；HTTP 状态按模块；数据保留 |
| 14 | 团队/服务端面板 | 无；延期不显示为可用 |

## 4. 验证与交付

- 纯测试：视图模型/状态映射/审批显示/取消回执/长文本/脱敏摘要/IME 优先级（用 UiState 固定）；不依赖 MC。UI 宿主测试（fake host）检查页面注册/命令出口。
- 实机：AI 页输入/流式/审批/取消/长回复/滚动/IME；记录 provider 配置（脱敏）；不把未实机写成通过。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.ai.ui.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.ai.ui.*" --console=plain
```
- GitHub 交付：分支 `pkg/P133-ai-ui`；PR `[P133] AI 页面/审批/回执`；标签 `r2` `wave-6` `priority-p2` `module-addons`；不改 API 基础/build/CI/旧代码；不写 HTTP/provider/状态机/团队/服务端；缺 P108/P114/P130 写 BLOCKED。回执：视图/命令清单、默认关、无敏感/无自批证据、未实机项。
