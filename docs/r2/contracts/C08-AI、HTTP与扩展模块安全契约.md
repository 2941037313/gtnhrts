# C08 · AI、HTTP 与扩展模块安全契约
> **状态：冻结**（2.0 单 JAR、纯客户端）。主冻结/实现包：P130、P131、P132、P133、P150；关联 P007、P008、P010、P014、P025、P026、P108、P114。
> 依据：`02` §10–§12/§14/§15、`04` §2–§4、`09` ADR-11/13/14/15/19、研究 05 §2.8/§5.3/§6、06 §5/§8.4。
> 本文件只冻结 **AI（`ai` 模块）与扩展模块安全**；**团队协作/服务端增强为 DEFERRED（未获明确许可不做）**，不设计其协议、权限、数据或端口（见 §1）。纯 API 无 MC/Gson；不写实现代码；不提供并列备选/占位；不写工期。
## 1. 范围与明确延期
冻结：AI 对话/工具请求状态机、审批绑定、取消/停止语义、流式/长回复、超时/重试、密钥/脱敏/日志；本地 HTTP 默认关闭与鉴权/限流/路径；旧 30 工具兼容映射；扩展模块能力/权限/失败隔离；AI 不绕过任务/预留/收据；威胁模型、测试向量、错误码与验收。
硬边界：AI 仅客户端、默认关闭；`addons.ai.*` 与 `core.module.*` 不得 import 旧 `com.gtnhrts.*` AI/任务实现（`AiAgentController`、`OpenAiCompatClient`、`AiLocalApiServer`、`AiToolExecutor`、`RtsAiChatClient` 等不进 R2 运行路径）；`addons.ai.core/provider/http/security` 不 import `net.minecraft.*`/Forge；AI 页只经 `api.ui`/`UiCommand` 与 `CommandBus`；模块/工具不得持可变全局静态。
| 延期 ID | 原包 | 内容 | 状态 |
|---|---|---|---|
| D01 | P134 | 团队模型、邀请、身份与加密原语 | `DEFERRED` |
| D02 | P135 | P2P 安全传输与房间协议 | `DEFERRED` |
| D03 | P136 | 协调器、占用、失效、失联与复核 | `DEFERRED` |
| D04 | P137 | 团队共享工程、页面与状态 | `DEFERRED` |
| D05 | P138 | 服务端握手、权限、协议与审计 | `DEFERRED` |
| D06 | P139 | 服务端仓储、机器、流体与多方块只读 | `DEFERRED` |
| D07 | P140 | 服务端 AE2 代工与团队协调 | `DEFERRED` |

2.0 不建立房间、不生成邀请、不开放 P2P 端口、不注册服务端模块/网络通道/权限/数据；不在本 JAR 或其它包“顺手”实现；获明确许可后另立 ADR、威胁模型、协议/数据与独立包。
## 2. FQCN 冻结
| 层 | FQCN/包 | 冻结/归属 |
|---|---|---|
| API | `com.gtnhrts.rts.api.ext.*`：ExtensionPoint、Contribution、ExtensionRegistry（基础扩展点归 C07） | P007；本文件冻结 `api.ext.ai.*`/`api.ext.sec.*`；纯 JDK |
| API | `com.gtnhrts.rts.api.ext.ai.*`：ToolRisk、ToolRequestState、ConversationState、ToolCallRequest、ApprovalBinding、ApprovalDecision、AiToolSpec、LegacyToolMapping、CancelReceipt | P007/P130–P132；纯数据，不含处理器/IO |
| API | `com.gtnhrts.rts.api.ext.sec.*`：ModulePermission、ModuleGrant | P007/P132；权限声明与授予 |
| 实现 | `com.gtnhrts.rts.addons.ai.core.*`（状态机/工具注册/审批/取消/回执/脱敏边界，P130）；`.provider.*`（OpenAI 兼容/流式/超时/重试/Key，P131）；`.http.*`（本地 HTTP/鉴权/限流/旧工具兼容，P132）；`.ui.*`（AI 页/工具卡/审批/状态，P133）；`.security.*`（审计/密钥/脱敏/回归，P150） | 纯逻辑子包无 MC；`ui` 只读视图+命令 |
| 实现 | `com.gtnhrts.rts.core.module.*`（`guard.*` 权限/注册校验/失败隔离/熔断；`health.*`；`config.*` 配置键/SecretStore） | P008/P028；C07 冻结基础类型 |
| 入口 | `main` 不新增 `@Mod`/网络/服务端入口；仅现有 `forge` 转发 UI/命令/配置；不注册 AI 网络通道 | 不新增服务端/团队路径 |

配置键（全部由 `ConfigSchema` 声明，owner=`ai`，重启生效）：`rts.ai.apiEnabled=false`、`rts.ai.httpEnabled=false`、`rts.ai.httpPort=25575`（1024–65535）、`rts.ai.httpToken`（secret，无默认、必须 ≥128-bit 随机）、`rts.ai.providerUrl`、`rts.ai.model`、`rts.ai.apiKey`（secret，无默认）、`rts.ai.maxToolRounds=6`（1–16）。无“bind 地址/CORS/允许匿名/自动批准”键。
## 3. AI 状态机与类型
```java
enum ToolRisk { READ_ONLY, MUTATING, DESTRUCTIVE, CONTROL } enum ToolRequestState { PENDING, APPROVED, DENIED, EXECUTING, SUCCEEDED, FAILED, CANCELLED, UNCERTAIN } enum ConversationState { IDLE, CALLING_PROVIDER, STREAMING, WAITING_APPROVAL, EXECUTING_TOOL, COMPLETED, CANCELLED, FAILED }
record AiToolSpec(String name, ModuleId owner, ToolRisk risk, boolean requiresApproval, Set<String> targetKinds, Set<String> allowedArgs, int maxArgsBytes, String auditFields) {} // requiresApproval=risk∈{MUTATING,DESTRUCTIVE}
record ToolCallRequest(String requestId, String toolCallId, String tool, Map<String,Object> args, ToolRequestState state, String approvalId, String planHash, String argsHash, String resultCode) {}
record ApprovalBinding(String approvalId, String requestId, String tool, String target, long quantity, String scope, String planHash, String argsHash, UUID playerId, long expiresAtMs) {}
record ApprovalDecision(String approvalId, String requestId, boolean approved, String decidedBy, long atMs) {}
record CancelReceipt(String requestId, List<String> cancelled, List<String> executing, List<String> reconciled, long atMs) {}
record LegacyToolMapping(String legacyName, ToolRisk risk, String commandType, String taskKind, boolean controlOnly) {}
enum ModulePermission { AI_TOOL, HTTP_ROUTE, SECRET_READ, COMMAND_SUBMIT, TASK_CREATE, DATA_NAMESPACE }
record ModuleGrant(ModuleId moduleId, Set<ModulePermission> permissions, Set<String> namespaces, Set<String> toolNames) {}
```
- **工具状态机**：`PENDING →(人工/受鉴权批准且绑定校验通过，原子消费) APPROVED →(提交 CommandBus/TaskService) EXECUTING → SUCCEEDED | FAILED | UNCERTAIN`；`PENDING →(拒绝) DENIED`；`PENDING →(取消/停止) CANCELLED`；`APPROVED →(未提交前取消) CANCELLED`；`EXECUTING` 不可转 `CANCELLED`，只按回执转 `SUCCEEDED|FAILED|UNCERTAIN`。终态 `DENIED/CANCELLED` 不再动作；`UNCERTAIN` 只核对（读任务/收据/现场），不得自动重试或重发；`FAILED` 重试只限只读或“新 requestId+新审批”。`CONTROL`（仅停/暂停/停止）不审批但审计；`READ_ONLY` 不审批。
- **审批绑定**：`ApprovalBinding` 必须绑定目标/数量/范围/`planHash`/`argsHash`，并含 `requestId/tool/playerId/sessionId/expiresAt`；`argsHash=SHA-256(canonical(args))`、`planHash=SHA-256(canonical(plan/command 参数))`（键排序 UTF-8、数字规范化）；任一值变化→`APPROVAL_MISMATCH` 不执行；审批单次使用、原子消费、过期/已用/重放拒绝；模型输出与工具结果不可见审批、不能自批；决定只来自人工 UI 或同一 token 的显式 `approval` 入口（记录 `decidedBy`）；审批记录本地保存绑定值，日志/导出只出哈希/代词。
- **取消/停止**：取消只停“未提交”的回合/工具；已提交动作只核对不撤回、不补偿、不重放；取消/急停/停止**不触发任何新命令**；`EXECUTING` 中取消→标记 `cancelRequested`，最终状态按真实回执报告（已执行/未确认/已确认），不得显示“什么都没发生”；取消/停止幂等；迟到结果与旧流式分片丢弃，不覆盖新状态；关闭页面不静默取消已发出动作，须显式停止并告知。
- **长回复/流式**：分块接收+背压+总长度/时长上限；部分回复标 `PARTIAL` 不冒完成；取消停流并保存已收部分；工具卡可展开 args/result/错误/状态；长对话分页/虚拟滚动，不卡 UI/主线程；工具结果超限截断并标诊断。
- **超时/重试**：provider 连接/读取超时有界、仅在任何工具副作用提交前可按幂等键有限重试（≤2 次、退避、可取消）；工具调用超时且无回执 = `UNCERTAIN`，不得当失败或成功；写/破坏工具不自动重试；`requestId` 幂等，重复提交返回既有状态不重复执行；对话最多 `maxToolRounds` 轮，超限停止并说明。
- **审计/ID**：每回合/工具/审批有 `requestId/toolCallId/approvalId`，状态持久化（`DataEnvelope`，数据域 `modules/ai/`）；日志只记 ID/工具名/风险/结果码/耗时/哈希，绝不记 API key、token、prompt/聊天原文、工具参数/结果原文；诊断/导出经 `Redactor`。
## 4. 本地 HTTP 接口
- **默认关闭**：`apiEnabled=false` 且 `httpEnabled=false` 时不监听端口、不建 HTTP 线程、不连 provider；启用需两项均为 true 且已配置非空 token（否则拒绝监听并记 `RTS-AI-002/007`，保持关闭）；无默认 token、无“首次启动自动生成并打印”、无局域网/公网开关、无 CORS 配置；仅绑定 `127.0.0.1`，不监听 `0.0.0.0`/`::`，无 mDNS/UPnP/代理转发。
- **鉴权**：除 `GET /api/v1/health` 返回最小 `{ok:true}` 外全部要求 `Authorization: Bearer <token>` 或 `X-API-Key`；token 只放请求头（不放 query/cookie/URL）；常量时间比较；缺失/错误/过期统一 401 + `RTS-AI-007`，不回显期望值/长度/来源；token 轮换使旧 token 与相关会话失效；token 不写日志/错误/导出。
- **无 CORS**：任何响应不输出 `Access-Control-Allow-*`，不成功响应 `OPTIONS` 预检；不设 cookie/会话凭据；POST 必须 `Content-Type: application/json`；`Origin` 存在且不在显式允许列表（默认空）→403；`Host` 必须为 `127.0.0.1:<port>` 或 `localhost:<port>`；带 token 的跨源请求也不得成功。
- **路由与 GET 不写**：`GET /api/v1/health`、`/status`、`/tools`、`/requests/{id}` 只读；`POST /api/v1/chat`（可返回 `pending`）、`/tools/call`、`/approvals/{approvalId}`、`/cancel` 为唯一写入口；GET 命中写路由→405，不产生任务/预留/点击/数据包；所有写工具仅 POST；旧 `GET /tool/<name>` 仅允许 `READ_ONLY`，写工具 GET→405/拒绝；`POST /tool/<name>` 仅作旧名兼容并走审批。
- **审批**：`POST /tools/call` 对 `MUTATING/DESTRUCTIVE` 返回 `202 {requestId, approvalId, state:"PENDING"}`，不创建任务/预留/世界动作；`POST /approvals/{approvalId}` 只接受与 `ApprovalBinding` 完全一致的 `{decision, target, quantity, scope, planHash, argsHash}`，单次生效；未获审批不得以任何 HTTP 路径执行；模型/工具结果不能代替审批。
- **限流/大小/路径**：每 token 4 req/s 突发 8、并发 2、排队 16；body ≤64 KiB（硬顶 1 MiB）；URL path ≤256 字节；JSON 深度 ≤8、字符串 ≤8 KiB；chat 消息 ≤8k 字符；工具参数按 `AiToolSpec.allowedArgs/maxArgsBytes`；工具结果/流式总字节有上限。限流 429、超限 413；路径做规范化并拒绝 `..`、`%2e`、`//`、控制字符、非白名单路由（404/405）；只服务白名单 JSON 路由，不提供静态文件/任意 URL/SSRF/文件读取。
- **错误不泄密**：错误体仅 `{code, messageKey, requestId}`；不返回堆栈、异常原文、token/key、内部路径、上游 body/地址、目标坐标/种子/聊天；401 不区分“缺 token/错 token/过期”；限流在鉴权之后，避免探测；上游失败映射为稳定 `RTS-AI-*` 码。
## 5. 旧 30 工具兼容映射（不直接执行）
- `READ_ONLY`（12）：get_status、search_items、get_stock、scan_stations、index_storages、plan_craft、crops_preview_mutation、oresim_find_veins、oresim_find_oil、list_production_lines、quest_status、quest_detect → 映射到 `CommandBus` 只读查询/读服务；不建任务、不建预留、不产生排队/点击/数据包；`plan_craft` 仅预览。
- `MUTATING/DESTRUCTIVE`（17）：start_craft、fetch_item、deposit_surplus、place_projection、structurelib_autobuild、demolish_blocks、configure_storage、manage_passive_blacklist、resume_interrupted_job、cleanup_machine、crops_control、bees_control、tc4_solve_research、oresim_mine_vein、walk_to、quest_checkbox、quest_submit → 映射到 `TaskService.createTask`（或经 `CommandBus` 提交控制/任务命令）+ 审批；由 TaskDriver 生成 `Instruction`，经 `InteractionPort`/`StoragePort`/`ReservationLedger` 执行与记账；`resume_interrupted_job` 先 `RecoveryReport` 核对再建任务，不自动续跑。
- `CONTROL`（1）：stop_all → `TaskService` 停止/急停控制，仅停止不产生新命令、不审批但审计；不伪装为“全部完成”。
- 规则：`LegacyToolMapping` 必须 30/30 全覆盖并测试；未知旧名→`TOOL_UNKNOWN`，不得回落到旧执行器；参数按新 schema 白名单校验并规范化为新命令 DTO（`origin=AI_HTTP`，C01）；返回结果经脱敏 DTO；禁止调用 `AiToolExecutor`、`TaskManager`、`HeadlessContainerHelper` 或 `Minecraft`；旧 `GET` 写工具一律拒绝。
## 6. 扩展模块安全与不绕过
- **权限/能力**：每模块由 `ModuleDescriptor` 声明并经 `ModuleGrant` 授予最小权限（`AI_TOOL/HTTP_ROUTE/SECRET_READ/COMMAND_SUBMIT/TASK_CREATE/DATA_NAMESPACE`）；无声明=无权限；`addons.ai` 是唯一允许 `HTTP_ROUTE` 的模块；其它模块不能注册/覆盖 AI 路由、读 AI 密钥、调用 AI 内部类；工具只能注册在自身命名空间，需 `AI_TOOL` 且工具名获批；`core.module.guard` 在注册与每次分发时校验 owner/权限/冲突，越权拒绝（`RTS-AI-024`/`RTS-MOD-010`），现有注册不变。
- **失败隔离**：工具/模块/HTTP 处理器异常或超时→诊断 + 对应状态 `FAILED/UNCERTAIN`；连续 3 次失败或 60s 内熔断该工具；队列/线程/流有界；不在主线程阻塞；模块禁用/卸载时其待处理工具转 `CANCELLED`（未提交）或 `UNCERTAIN`（已提交，只核对），数据保留；不泄漏线程/连接/定时器；AI/HTTP/核心继续。
- **AI 不绕过任务/预留/收据**：AI 只能经 `CommandBus`/`TaskService`/`InstructionHandler` 发起动作；世界改动只能由 `InteractionPort`/`StoragePort` 与 `ReservationLedger` 落账；AI 工具不得直接开窗/点击/放置/拆除/发物品/写队列/改预留/写任务账本/标完成/发 AE2 或 LP 包；`start_craft` 等只建任务，未来产出只在 `SupplyClaim`/收据下记账；`plan_craft`/预览不产生预留；不得把模型/HTTP 的“成功”当收据；审批绑定使用最终提交命令的同一组参数与计划哈希；HTTP 旧别名不授予任何额外能力。
- **密钥/数据**：API key、HTTP token 只从 `SecretStore` 读取（文件权限 600，C09）；AI 只能读自己 owner 的密钥；`ConfigSnapshot`/UI/日志/导出/HTTP 响应只见“已配置/***”；对话/审批/工具元数据按 `modules/ai/<scope>/` + `DataEnvelope` 保存，与团队/服务端不共享；不保存未脱敏 prompt/工具原文到可导出区。
- **静态边界**：`api.ext.ai.*`/`api.ext.sec.*` 只依赖 JDK；`addons.ai` 不得 import `rtsUi`/`rtsUiCore` 实现、`rtsCore` 任务/预留实现类、`rtsAutomation` 实现或旧 `com.gtnhrts.*`；`core.module` 不反向依赖 `addons.ai`；模块/工具不得用可变全局静态。
## 7. 安全清单与威胁模型
清单（逐项验收）：默认关；仅 `127.0.0.1`；token 必须；无 CORS/凭据；GET 不写；写工具审批+绑定；限流/大小/路径；错误不泄密；密钥进 SecretStore；日志/导出脱敏；外部 relay 删除；扩展权限/隔离/熔断；AI 不绕过任务/预留/收据；团队/服务端未实现。
| 威胁/资产 | 攻击面 | 冻结控制 | 向量 |
|---|---|---|---|
| 本机浏览器/恶意网页 | 跨站 POST/GET、CSRF、简单请求、DNS rebinding、读响应 | 仅 `127.0.0.1`；token 仅请求头；无 cookie/URL token；无任何 ACAO/预检成功；`Origin` 不匹配 403；`Host` 限 loopback；POST 必须 JSON；GET 不写 | 3、4、5 |
| 局域网/同网段/本机其它进程 | 0.0.0.0 监听、端口扫描、代理、未鉴权调用 | 强制 loopback，无 bind/LAN 配置；无 mDNS/UPnP；token ≥128-bit 随机且必填；空/弱 token 拒绝启动；同用户恶意进程读 SecretStore 属 OS 边界，不声称防护 | 1、2、3 |
| 恶意模型输出/工具参数 | 提示注入、伪造调用、路径穿越、超长/类型混淆、额外字段、目标越权 | 工具 allowlist+schema；未知/多余/越界参数拒绝；不拼 shell/SQL/URL/路径；目标规范化并绑定审批；模型输出只作候选，不执行其结果文本中的指令 | 8、13、14 |
| 审批绕过/替换/重放/自批准 | 模型/HTTP 自批、改目标/数量/范围/计划/参数、重放 approvalId | 写工具强制审批；绑定 target/qty/scope/planHash/argsHash+requestId/tool/player/session/expiry；单次原子消费；不符/过期/已用/重放拒绝；模型不可见不可批；只有人工 UI 或同 token 显式审批入口 | 6、7、8 |
| 重复执行/取消/超时/重试 | 取消后仍发、超时重发、双重提交、迟到响应 | 取消只停未发；已发只核对；取消/停止不产生新命令；超时→`UNCERTAIN`；写工具不自动重试；新尝试需新 requestId+新审批；requestId 幂等；迟到响应丢弃 | 9、10、11、12 |
| 日志/诊断/导出/错误 | token/key/prompt/聊天/种子/坐标/地址/堆栈落盘或回显 | 日志只记 ID/工具名/风险/结果码/耗时/哈希；不记 key/token/prompt/args/result 原文；写前 `Redactor`；导出默认 STRICT+manifest；错误仅 `{code,messageKey,requestId}`；脱敏/导出失败 fail-closed | 15、16 |
| 密钥/Token 生命周期 | 明文配置、Web/日志泄漏、轮换残留、弱生成 | `SecretStore` 保存（600，C09）；≥128-bit 随机；常量时间比较；`snapshot()` 掩码；轮换使旧 token/会话失效；缺失明确“未配置”，不降级匿名 | 2、3、15 |
| 外部 relay/未披露上传 | 问题/上下文发 `wordmate.site` 等第三方、遥测 | 删除 `rts-ai.wordmate.site`、`RtsAiChatClient`/`RtsAiChatSession` 外部路径与默认地址；无遥测/自动上传；仅连用户显式配置的 provider（非 loopback 必须 HTTPS）；无自动下载/更新 | 静态扫描+实机 |
| 资源耗尽/主线程阻塞 | 超大 body、长回复、并发、死循环工具、队列堆积 | 限流 4 rps/突发 8、并发 2、排队 16；body ≤64 KiB（硬顶 1 MiB）；path ≤256；深度 ≤8；chat ≤8k 字符；流式背压+上限；工具不阻塞主线程；超时取消；超限 413/429 | 12、13、16 |
| 扩展模块越权/失败/数据 | 未授权注册工具/路由、读他人密钥、异常拖垮 AI/HTTP/核心 | `ModuleGrant` 最小权限；仅 `addons.ai` 可暴露 HTTP；越权拒绝；工具/模块异常→诊断+`FAILED/UNCERTAIN`+熔断；队列/线程有界；数据按 `modules/<id>/`+`DataEnvelope`；禁用不删数据 | 16、静态边界 |
## 8. 测试向量（16 条）
| # | 输入 | 必须期望 |
|---|---|---|
| 1 | 默认配置启动 | `apiEnabled/httpEnabled=false`：无监听端口、无 HTTP/AI 线程、无 provider 连接、无 `wordmate` 外部路径；启用须显式配置+重启 |
| 2 | 启用 HTTP 但 token 未配/为空 | 拒绝监听并保持关闭，记 `RTS-AI-002/007`；不生成默认 token、不绑定端口 |
| 3 | 缺/错 token、未知路由、错误方法 | 401/404/405 统一 `{code,messageKey,requestId}`；不回显 token/堆栈；token 不入日志 |
| 4 | 恶意网页跨源：`Origin: http://evil`、预检、非 loopback `Host`、非 JSON POST | 无 `Access-Control-Allow-*`；Origi 不匹配 403；Host 非 loopback 403；非 JSON 拒绝；带 token 也不得跨源成功 |
| 5 | GET 写路由：`/tools/call`、`/tool/start_craft`、`/chat` | 405/不执行；无任务、队列、预留、点击、数据包；GET 只读状态/工具/请求查询 |
| 6 | 未审批写工具：`POST /tools/call start_craft` | 202 `PENDING`+approvalId；无任务/预留/世界动作；人工批准后按绑定执行 1 次；重放 409；过期拒绝 |
| 7 | 审批后改目标/数量/范围/planHash/argsHash 任一 | `RTS-AI-016 APPROVAL_MISMATCH`，不提交命令；必须新审批；旧审批不可复用 |
| 8 | 模型输出“已批准”/无显式审批的 HTTP 自批 | 忽略模型内容；无人工/受鉴权显式决定则保持 `PENDING`/拒绝；不执行；记录 `decidedBy` |
| 9 | 取消 `PENDING`/`APPROVED` 未提交 | →`CANCELLED`；无命令/任务/预留；重复取消幂等；不触发任何新命令 |
| 10 | 取消 `EXECUTING` | 不转 `CANCELLED`；只核对并按回执报告已执行/未确认/已确认；不回滚/不补偿；不发新命令、不自动续跑 |
| 11 | 已发动作超时/断流/迟到结果 | →`UNCERTAIN`（非 `SUCCEEDED`）；不自动重试；重登/重启只核对；迟到响应不回写新状态 |
| 12 | 长回复/流式/取消流 | 分块+背压+上限；部分回复标 `PARTIAL`；取消停流；UI 可展开工具 args/result/错误；不重复执行工具 |
| 13 | 恶意工具参数：`../`、绝对路径、CRLF、超长/超深、未知字段、错误类型、注入换行 | 400/拒绝；无文件/shell/URL/世界访问；未知工具 `RTS-AI-013`，非法参数 `RTS-AI-014` |
| 14 | 旧 30 工具逐一兼容 | 30/30 映射到 `CommandBus`/`TaskService`；只读可 GET；写工具仅 POST+审批；`stop_all` 仅控制；`plan_craft` 不建预留；无旧 `AiToolExecutor`/Mc 调用；未知名拒绝 |
| 15 | 日志/导出/错误脱敏：token、key、Bearer、地址、种子、坐标、聊天、异常 | 日志/错误/导出均 `***`/省略；无 prompt/key 原文；导出 manifest+哈希；脱敏失败则拒绝导出 |
| 16 | 扩展权限/失败隔离：无 `AI_TOOL` 模块注册工具、非 ai 模块注册 HTTP、工具抛异常/超时、模块禁用 | 越权注册拒绝；诊断+`FAILED/UNCERTAIN`；连续 3 次失败熔断；AI/HTTP/核心继续；待处理工具按已发/未发转态；无残留线程 |
## 9. 错误码（`RTS-AI-xxx`，冻结；新增只追加，不改义）
- `RTS-AI-001` AI_MODULE_DISABLED（模块未启用/禁用）→ 明确不可用，不建监听/线程；`RTS-AI-002` PROVIDER_NOT_CONFIGURED（缺 providerUrl/model/key）→ 提示未配置，不发起对话/工具。
- `RTS-AI-003` PROVIDER_AUTH_FAILED（上游 401/403）→ 提示鉴权失败，不回显 key/上游 body；`RTS-AI-004` PROVIDER_TIMEOUT（连接/读取/流超时）→ 可重试边界内重试或失败，不提交工具。
- `RTS-AI-005` PROVIDER_PROTOCOL_ERROR（非法/超限响应、流中断）→ 标 `PARTIAL/FAILED`，不重复工具；`RTS-AI-006` HTTP_DISABLED（未启用/未满足 token 条件）→ 不监听。
- `RTS-AI-007` HTTP_AUTH_FAILED（缺/错/过期 token）→ 401 统一；`RTS-AI-008` HTTP_FORBIDDEN（Origin/Host/权限/非 JSON）→ 403/400，不泄密。
- `RTS-AI-009` HTTP_BAD_REQUEST（参数/路由/方法不合法）→ 400/404/405；`RTS-AI-010` HTTP_RATE_LIMITED（速率/并发/队列超限）→ 429。
- `RTS-AI-011` HTTP_BODY_TOO_LARGE（body/字段/深度/长度超限）→ 413/400；`RTS-AI-012` HTTP_ROUTE_OR_METHOD_INVALID（路径穿越/未知/写路由 GET）→ 404/405。
- `RTS-AI-013` TOOL_UNKNOWN（未注册/旧名未映射）→ 拒绝，不回落旧执行器；`RTS-AI-014` TOOL_ARGS_INVALID（缺/多/错型/越界/非白名单）→ 拒绝审批/不提交。
- `RTS-AI-015` APPROVAL_REQUIRED（写工具未审批）→ 保持 `PENDING`，不执行；`RTS-AI-016` APPROVAL_MISMATCH（目标/数量/范围/计划/参数哈希不符）→ 拒绝并请求新审批。
- `RTS-AI-017` APPROVAL_EXPIRED_OR_USED（过期/已消费/重放）→ 拒绝；`RTS-AI-018` APPROVAL_DENIED（拒绝）→ `DENIED`，无动作。
- `RTS-AI-019` TOOL_CANCELLED（未提交即取消/停止）→ `CANCELLED`，无命令；`RTS-AI-020` TOOL_UNCERTAIN（已提交无确认/超时/取消已发）→ `UNCERTAIN`，只核对不重发。
- `RTS-AI-021` TOOL_FAILED（已确认失败/异常）→ `FAILED`+诊断，不自动重试；`RTS-AI-022` SECRET_UNAVAILABLE（SecretStore 缺/读失败）→ 明确未配置，不降级匿名。 - `RTS-AI-023` REDACTION_OR_EXPORT_FAILED（脱敏/导出/日志写失败）→ fail-closed，不落未脱敏内容；`RTS-AI-024` EXTENSION_PERMISSION_DENIED（无权限/越权注册/覆盖）→ 拒绝注册/调用，现有不变。
## 10. 验收命令与实机项
纯测试（`src/rtsPureTest/java/com/gtnhrts/rts/test/`）：`ai.AiToolStateMachineTest`、`ai.AiApprovalBindingTest`、`ai.AiCancelSemanticsTest`、`ai.AiRetryAndUncertainTest`、`ai.AiLegacyToolMappingTest`、`ai.AiHttpPolicyTest`（fakes：FakeClock/FakeToken/FakeStore）、`ai.AiRedactionAndExportTest`、`ext.ExtPermissionTest`、`ext.ExtFailureIsolationTest`、`arch.AiBoundaryArchTest`；无头 MC：`AiPageToolCardTest`（无世界/无网络）；实机：真实 GTNH 客户端启用 `ai`、配置 provider、验证默认无端口→启用监听、token 401/轮换、浏览器跨源失败、GET 不写、start_craft 审批与取消、demolish/quest_submit 待审批、流式长回复与停止、导出脱敏、无 wordmate 外连（抓包/日志）；按 04 §3.2 记录，未做写“未实机”。
命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ai.*" --tests "com.gtnhrts.rts.test.ext.*" --tests "com.gtnhrts.rts.test.arch.*" --console=plain`；`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.ai.*" --console=plain`；`.\gradlew.bat r2Check --console=plain`。
静态/审计门禁（P150）：`grep -R "wordmate\|rts-ai\." src/rtsAddons src/rtsCore src/main` 无外部 relay；无 `Access-Control-Allow-Origin`、`0.0.0.0`、token 进日志/URL；`addons.ai.core/provider/http/security` 无 MC/Forge/旧 `com.gtnhrts.*`/`TaskManager`/`AiToolExecutor`；`api.ext.ai/sec` 无 MC/Gson；HTTP 仅 `addons.ai.http` 建监听且仅 `127.0.0.1`；密钥不落 cfg/日志/导出；P150 输出 `docs/r2/security/` 审计报告与逐项证据。
## 11. 冻结规则与引用
1. **延期不可“可选实现”**：D01–D07 为 DEFERRED（未获明确许可不做）；2.0 不新增团队/服务端协议、权限、数据、端口或网络通道；不得把“未实现”写成“可选”；获许可须另立 ADR/威胁模型/协议/数据/独立包。
2. 本文件类型/字段/状态机/默认值（关闭、loopback、token、无 CORS、GET 不写、审批绑定、取消语义、30 工具映射、密钥/脱敏、扩展权限/熔断）均为冻结；配置只能收紧或在声明上限内调整，**不得新增放宽安全的开关**（LAN、匿名、CORS、自动批准、跳过审批/脱敏均禁止）。
3. AI 任何动作必须经 `CommandBus`/`TaskService`/`InteractionPort`/`StoragePort`/`ReservationLedger`/收据；不得直接执行或绕过任务/预留/审批/诊断；取消/停止不产生新命令；已发只核对；模型/HTTP/旧别名不获得额外能力。
4. 参考：`02` §10–§12/§14/§15、`04` §2–§5、`09` ADR-11/13/14/15/19、研究 05 §2.8/§5.3/§6、06 §5/§8.4；包 P130、P131、P132、P133、P150（关联 P007、P008、P010、P014、P025、P026、P108、P114）。变更走 04 §5.4 停工报告，不自行改契约；旧 AI 实现只作反例，不进 R2 运行路径。
