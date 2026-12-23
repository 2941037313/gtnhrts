# P132 · 本地 HTTP API、鉴权、限流与 30 工具兼容

| 字段 | 值 |
|---|---|
| 包 ID | P132 |
| 名称 | 本地 HTTP API、鉴权、限流与 30 工具兼容 |
| 模块 | 可选 `ai` |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-G |
| 顺序 | 见 `03` |
| 前置包 | P010、P025、P130 |
| 后继影响 | P133、P150 |
| 写集 | `src/rtsApi/java/com/gtnhrts/rts/api/ext/sec/**`；`src/rtsAddons/java/com/gtnhrts/rts/addons/ai/http/**`；`src/test/java/com/gtnhrts/rts/addons/ai/http/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/ai/http/**`；lang `ai.http.lang` |
| 完成后仓库状态 | `ai` 默认关；HTTP 默认关/仅 127.0.0.1/必须 token/无 CORS；GET 只读；写工具需审批；30 旧工具全部映射；限流/大小/路径校验；不直接执行世界 |

## 1. 目的与四层边界

**做什么**：在 `ai` 模块启用且 `rts.ai.httpEnabled=true` 时启动本机 HTTP 服务：health/status/tools/requests/chat/tools-call/approvals/cancel；Bearer token 鉴权；无 CORS；GET 只读；写工具经 P130 审批/CommandBus/TaskService；限流/body/path/JSON 限制；30 旧工具兼容映射到新命令；错误/审计脱敏；默认关闭。

**不做什么**：不默认监听/不监听 `0.0.0.0`/不开放局域网/公网；不做 CORS/静态文件/任意 URL/文件读取/SSRF/代理；不 GET 写；不绕过审批/任务/预留/收据；不直调 `AiToolExecutor`/旧类/Minecraft；不自动重试写工具；不落盘 prompt/参数/结果/密钥；不实现团队/服务端/网络协议。

**以什么形式**：`AiHttpServer`（JDK `com.sun.net.httpserver.HttpServer`，绑定 `InetAddress.getLoopbackAddress()`）；`AuthGuard`（Bearer/X-API-Key，常量时间，token 由 P130 SecretStore 读）；`RateLimiter`（4 rps/突发 8/并发 2/排队 16）；`BodyReader`（≤64KiB/硬顶 1MiB、JSON 深度≤8、字符串≤8KiB）；`RouteTable`（白名单）；`LegacyToolRoutes`（30/30 映射到 P130 工具/命令）；`HttpAudit`（只记 ID/工具/风险/状态/耗时/哈希）。纯 HTTP 逻辑尽量不依赖 MC；`start/stop` 由 `ai` 模块生命周期调用；**不**在 main 新增 `@Mod`/Forge 网络通道。

**做到什么程度**：C08 §4/§5 全项；未配置 token/空 token/弱 token 拒绝启动；缺 `httpEnabled` 不监听；所有写路由 POST + token + 审批；GET 写 405；错误仅 `{code,messageKey,requestId}`；限流/超限/路径穿越拒绝；30 工具名/风险/映射全表测试；无旧执行器调用；HTTP 关闭/模块禁用释放端口/线程。

## 2. 接口与规则

- 配置：`rts.ai.apiEnabled=false`、`rts.ai.httpEnabled=false`、`rts.ai.httpPort=25575`（1024–65535）、`rts.ai.httpToken`（secret，无默认，≥128-bit）、`rts.ai.maxToolRounds=6`；启用需两个 enabled + 非空 token；否则拒绝监听 + 诊断（`RTS-AI-002/007`），保持关闭。
- 监听：仅 `127.0.0.1:<port>`；不 `0.0.0.0`/`::`；无 mDNS/UPnP/代理/端口映射；不默认生成/打印 token（由用户配置 SecretStore）；token 轮换后旧 token 与相关会话失效。
- 鉴权：除 `GET /api/v1/health` 最小 `{ok:true}` 外全部要求 `Authorization: Bearer <token>` 或 `X-API-Key`（仅请求头；不放 query/cookie/URL）；缺失/错误/过期统一 401；错误体不含期望值/长度/来源；日志不含 token。
- 无 CORS：不输出 `Access-Control-Allow-*`；不成功响应 `OPTIONS`；POST 必须 `Content-Type: application/json`；`Origin` 默认空，出现非允许源→403；`Host` 必须 loopback；带 token 跨源仍不得成功；不设 cookie/session。
- 路由：`GET /api/v1/health`/`status`/`tools`/`requests/{id}`（只读）；`POST /api/v1/chat`（可返回 pending）、`/tools/call`、`/approvals/{approvalId}`、`/cancel`。GET 命中写路由→405；旧 `GET /tool/<name>` 仅 READ_ONLY；写工具 GET→405；`POST /tool/<name>` 走审批。未知路由 404；非法 path→400/404；不提供静态/任意 URL/文件。
- 写工具：`POST /tools/call` 对 MUTATING/DESTRUCTIVE 返回 `202 {requestId, approvalId, state:PENDING}`，**不**建任务/预留/点击；`POST /approvals/{id}` 仅接受与 `ApprovalBinding` 完全一致的 `{decision,target,quantity,scope,planHash,argsHash}`，单次原子；未审批不得执行；模型/结果不能自批。
- 30 工具：C08 §5 的 12 READ_ONLY + 17 MUTATING/DESTRUCTIVE + 1 CONTROL；`LegacyToolMapping` 完整；未知名 `TOOL_UNKNOWN`；参数白名单/schema/大小；`plan_craft` 只预览；`resume_interrupted_job` 先 RecoveryReport；`stop_all` 只停不产生新命令；映射到 `CommandBus`/`TaskService`，不直调旧执行器/Minecraft。
- 限流/大小：每 token 4 req/s 突发 8、并发 2、队列 16；body >64KiB 413（硬顶 1MiB 直接断）；URL path ≤256；JSON depth ≤8、string ≤8KiB；chat ≤8k 字符；结果/流式总字节上限；超限 413/429；限流在鉴权后（避免探测）；路径规范化拒绝 `..`/`%2e`/`//`/控制字符。
- 错误：`{code,messageKey,requestId}`；不返回堆栈/异常/上游 body/token/key/路径/坐标；401 不区分缺/错/过期；错误映射 `RTS-AI-*`。
- 取消：`POST /cancel` 只停未开始/未提交；已执行只核对；不触发新命令；幂等；迟到结果丢弃；停止/急停不产生新命令。
- 生命周期：模块禁用/HTTP 关闭 → 停止监听、关闭连接/线程/队列；未提交请求 CANCELLED；已提交只核对；端口释放；不泄漏。
- 审计：请求 ID/路由/工具/风险/状态/耗时/结果码；不记 body/prompt/参数/结果/token/key；`Redactor` 失败 fail-closed。
- 权限：`api.ext.sec.ModulePermission`/`ModuleGrant`：`AI_TOOL`、`HTTP_ROUTE`（仅 ai）、`SECRET_READ`、`COMMAND_SUBMIT`、`TASK_CREATE`、`DATA_NAMESPACE`；无声明=无权限；越权拒绝；只有 `addons.ai` 可注册 AI 路由；其他模块不能读 AI 密钥/覆盖路由。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 默认/仅 apiEnabled | 不监听；无端口/线程；不加载 provider |
| 2 | 无/空/弱 token | 拒绝启动；不监听；不打印 token |
| 3 | 无 token/错 token | 401；不执行/不泄期望值 |
| 4 | 浏览器跨源/Origin | 无 CORS；403；带 token 也拒绝 |
| 5 | GET 写路由/旧 GET 写工具 | 405；不执行 |
| 6 | 写工具未审批/改参数 | 不执行；聚合 202/PENDING 或拒绝；绑定校验 |
| 7 | 重复 approval/过期/重放 | 拒绝；不重复执行 |
| 8 | 限流/大 body/深 JSON/长 path | 429/413/400；不断服务；无 OOM |
| 9 | 路径穿越/静态文件/任意 URL | 404/400；不读文件/不 SSRF |
| 10 | 取消/停止 | 只停未提交；已提交只核对；无新命令；迟到丢弃 |
| 11 | 旧 30 工具 | 全映射；未知名拒绝；不调用旧执行器 |
| 12 | 模块禁用/端口释放 | 停止监听/连接/线程；数据保留；已提交只核对 |
| 13 | 日志/审计/错误 | 无 token/key/prompt/args/result 原文；只 ID/哈希/状态 |
| 14 | 扩展越权 | 无权限拒绝；不能读 AI 密钥/覆盖路由 |
| 15 | 团队/服务端 | 未实现；无网络通道/服务端模块 |

## 4. 验证与交付

- 纯/HTTP 测试：本地 fake client + 回环端口；默认不监听/无 token 拒绝/401/Origin/GET 写 405/审批/重复/限流/body/path/取消/旧 30 表/错误体/无敏感日志；不联网；不启动 MC 世界。
- 实机：手动开启、本机 `curl`/脚本验证；记录 token 不写日志；P150 审计。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.ai.http.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.ai.http.*" --console=plain
```
- GitHub 交付：分支 `pkg/P132-ai-http`；PR `[P132] 本地 HTTP/鉴权/限流/30 工具兼容`；标签 `r2` `wave-6` `priority-p2` `module-addons`；不改 API 基础/build/CI/旧代码；不写 UI/provider/团队/服务端；缺 API（P130 未落盘）写 BLOCKED。回执：安全测试清单、默认关/无敏感日志证据、30 映射表、未实机项。
