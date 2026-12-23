# P130 · AI 对话状态机、工具注册、审批与取消

| 字段 | 值 |
|---|---|
| 包 ID | P130 |
| 名称 | AI 对话状态机、工具注册、审批与取消 |
| 模块 | 可选 `ai` |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-F |
| 顺序 | 见 `03` |
| 前置包 | P007、P025、P026 |
| 后继影响 | P131、P132、P133、P150 |
| 写集 | `src/rtsApi/java/com/gtnhrts/rts/api/ext/ai/**`；`src/rtsAddons/java/com/gtnhrts/rts/addons/ai/core/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/ai/core/**`；`src/test/java/com/gtnhrts/rts/addons/ai/core/**`；lang `ai.core.lang` |
| 完成后仓库状态 | `ai` 默认关；工具 8 态/审批绑定/取消/回执可测；AI 只经 CommandBus/TaskService；无直接世界动作；无 team/server |

## 1. 目的与四层边界

**做什么**：定义 AI 对话/工具调用的安全状态机：工具注册（name/owner/risk/requiredApproval/args schema）、请求创建、人工审批（绑定参数/目标/数量/范围/计划哈希）、执行/结果/失败/不确定、取消/停止、回执与幂等；把旧 30 工具映射为 `CommandBus`/`TaskService` 调用（映射表由 P132 实现，本包提供注册/校验/状态）。

**不做什么**：不实现 provider/HTTP/UI（P131–P133）；不直接执行世界动作/开窗/点击/放置/发 AE2/LP 包；不绕过任务/预留/收据；不保存明文 prompt/参数/结果；不默认开启；不实现团队/服务端；不做自动批准/模型自批。

**以什么形式**：API `api.ext.ai.*`（纯值对象，C08 冻结）；`addons/ai/core` 纯逻辑状态机/注册表/审批/取消/回执/持久化模型；`ProviderClient` 接口由 P131 实现；`ToolSink`/`CommandGateway` 由 main/P132 注入；测试用 fake 客户端/命令网关。

**做到什么程度**：工具 8 态与合法迁移；审批绑定逐字段校验/单次原子消费/过期/重放拒绝；取消只停未提交；已执行只按收据；`UNCERTAIN` 只核对；`requestId` 幂等；写工具不自动重试；工具注册冲突/越权拒绝；结果/参数持久化脱敏；缺 provider/命令网关时安全失败。

## 2. 上下文与接口

- `contracts/C08`（唯一类型/安全来源）、`C07`（UI/Command）、`C01`（Command/任务）、`C03`（交互）、`C02`（预留）、`C09`（数据/密钥）；`P007` API 基础、`P025` 权限、`P131` provider、`P132` HTTP/30 工具、`P133` UI、`P150` 审计。
- FQCN：`api.ext.ai`：`ToolRisk, ToolRequestState, ConversationState, ToolCallRequest, ApprovalBinding, ApprovalDecision, AiToolSpec, LegacyToolMapping, CancelReceipt`；`api.ext.sec`：`ModulePermission, ModuleGrant`（P132/P150 协作）。
- 实现：`addons.ai.core`：`ToolRegistry, ToolRequestMachine, ApprovalService, CancelService, ConversationController, AiStore, ToolGateway, AiConversation`；纯逻辑，无 MC/HTTP/UI/Gson 新 API。
- 配置键（C08）：`rts.ai.apiEnabled=false`、`rts.ai.httpEnabled=false`、`rts.ai.httpPort=25575`、`rts.ai.httpToken`（secret，无默认，≥128-bit）、`rts.ai.providerUrl`、`rts.ai.model`、`rts.ai.apiKey`（secret）、`rts.ai.maxToolRounds=6`；本包只声明/读取，HTTP/Provider 在 P131/P132。

## 3. 状态机与规则（写死）

- **工具状态**：`PENDING → APPROVED → EXECUTING → SUCCEEDED | FAILED | UNCERTAIN`；`PENDING → DENIED | CANCELLED`；`APPROVED → CANCELLED`（仅提交前）；`EXECUTING` 只能按真实回执转终态；`DENIED/CANCELLED` 终态不再动作；`UNCERTAIN` 只核对不重发/不自动重试；`FAILED` 仅只读可重试（新 requestId），写工具需新审批。
- **审批**：`AiToolSpec.requiresApproval` 由 risk 决定（MUTATING/DESTRUCTIVE 必须；CONTROL 不审批但审计；READ_ONLY 不审批）；`ApprovalBinding` 必含 `approvalId, requestId, tool, target, quantity, scope, planHash, argsHash, playerId, sessionId, expiresAtMs`；`argsHash=SHA-256(canonical(args))`，`planHash=SHA-256(canonical(plan/command params))`（键排序/UTF-8/数字规范化）；批准与提交必须同一组绑定；任一变化 `APPROVAL_MISMATCH`；审批单次、原子、过期/已用/重放拒绝；决定只来自人工 UI 或同 token 显式审批入口；模型/工具结果无权审批；审批记录保存绑定，日志只出哈希/代词。
- **提交**：`APPROVED` 才可 `submit`；调用 `CommandBus`/`TaskService`，带 `CommandOrigin.AI_HTTP` 与 `requestId`；`EXECUTING` 只由提交回执驱动；`SUCCEEDED` 以任务/命令回执为准，不把 HTTP 202 当完成；`UNCERTAIN` 保留请求，可读任务/收据核对；不直接写任务/预留/世界。
- **取消**：`cancel(requestId)` 只取消 `PENDING/APPROVED` 未提交；`EXECUTING` 标记 `cancelRequested`，不撤回已发动作；不产生新命令；迟到结果/流式分片丢弃；取消/停止幂等；取消/急停不得自动触发另一命令。
- **对话**：`IDLE → CALLING_PROVIDER → STREAMING → WAITING_APPROVAL → EXECUTING_TOOL → COMPLETED | CANCELLED | FAILED`；每次最多 `maxToolRounds`；工具请求按顺序；模型输出仅候选，不执行结果文本中的指令；部分回复 `PARTIAL` 不冒完成；停止/取消保存已收部分。
- **幂等**：同 `requestId` 重复提交/取消返回已有状态，不重复执行；工具调用 `toolCallId` 去重；`approvalId` 单次；新尝试用新 `requestId`+新审批（只读可无审批）。
- **持久化**：对话/请求/审批/回执经 `DataStore` `modules/ai/<scope>/` 数据信封；不存明文 prompt/结果/参数/密钥（仅哈希/代词/状态/必要元数据）；删除/禁用模块保留数据；不自动上传。
- **失败隔离**：provider/网关异常 → 诊断+`FAILED/UNCERTAIN`；连续 3 次或 60s 熔断该工具；队列/线程有界；主线程不阻塞；模块禁用时未提交 → `CANCELLED`，已提交 → `UNCERTAIN` 只核对。
- **扩展权限**：工具注册需 `AI_TOOL` 权限/owner 命名空间/无冲突；`ModuleGrant` 由 P025/P132 校验；越权拒绝；其他模块不能注册/覆盖 AI 路由或读 AI 密钥。

## 4. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 未开启 AI | 不加载/不监听/不连 provider；无工具执行 |
| 2 | 写工具无审批 | 拒绝；不建任务/不预留/不点击 |
| 3 | 审批后改目标/数量/范围/计划/参数 | 绑定不符；拒绝；不执行 |
| 4 | 重放/过期/已用 approval | 拒绝；不重复执行 |
| 5 | 模型自批/工具结果要求批准 | 无效；只有人工/显式审批入口 |
| 6 | 提交后取消 | 不撤回已发；只核对；报告真实状态；不显示“没发生” |
| 7 | 超时无回执 | `UNCERTAIN`；不重发；不记成功/失败 |
| 8 | 写工具失败重试 | 不自动重试；新 requestId+新审批 |
| 9 | 重复 requestId | 幂等返回；不重复执行 |
| 10 | 越权/冲突工具注册 | 拒绝；诊断；不覆盖 |
| 11 | 工具异常/连续失败 | 诊断+熔断；AI 核心继续；不拖垮 |
| 12 | 模块禁用/卸载 | 未提交 CANCELLED；已提交 UNCERTAIN 只核对；数据保留 |
| 13 | 旧 30 工具映射 | 全部映射到 CommandBus/TaskService；未知名拒绝；GET 写拒绝（P132） |
| 14 | 聊天/参数/结果含敏感 | 不入日志/导出；仅哈希/代词/状态；脱敏失败 fail-closed |
| 15 | provider 部分回复/流断 | PARTIAL；不冒完成；可取消；不执行半截工具参数 |
| 16 | 团队/服务端路径 | 未实现/无预埋；源码/配置无 |

## 5. 验证与交付

- 纯测试：`ToolRequestMachineTest`（8 态/非法迁移）、`ApprovalBindingTest`（改字段/过期/重放/自批/单次）、`CancelServiceTest`（未提交/已提交/幂等/迟到结果）、`IdempotencyTest`、`RedactionTest`、`ToolRegistryTest`（权限/冲突/缺省）；用 fake provider/CommandGateway，不联网。
- MC 测试：模块默认关/启用、配置缺 token 拒绝、Cmdbus 接缝；不启动真实 MC 世界；实机由 P147。
- 命令：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.ai.core.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.ai.core.*" --console=plain
```
- GitHub 交付：分支 `pkg/P130-ai-core`；PR `[P130] AI 状态机/审批/取消`；标签 `r2` `wave-6` `priority-p2` `module-addons`；不改 API/base、build/CI/旧代码；不写 HTTP/provider/UI；不写团队/服务端；缺 API 写 BLOCKED。回执：状态迁移/绑定/取消/幂等测试、默认关/无直接世界证据、未实机项。
