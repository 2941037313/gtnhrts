# P131 · 供应商设置、流式响应、超时与取消

| 字段 | 值 |
|---|---|
| 包 ID | P131 |
| 名称 | 供应商设置、流式响应、超时与取消 |
| 模块 | 可选 `ai` |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-F |
| 顺序 | 见 `03` |
| 前置包 | P130 |
| 后继影响 | P132、P133、P150 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/ai/provider/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/ai/provider/**`；`src/test/java/com/gtnhrts/rts/addons/ai/provider/**`；lang `ai.provider.lang` |
| 完成后仓库状态 | `ai` 默认关；OpenAI 兼容 provider 可配置/流式/超时/有限重试/取消；密钥仅 SecretStore；日志/导出无 prompt/key/token；网络仅用户配置的 HTTPS/loopback |

## 1. 目的与四层边界

**做什么**：实现 AI provider 客户端：OpenAI 兼容 `/v1/chat/completions` 请求（流式/非流式）、连接/读取超时、取消、有限重试（仅提交前/幂等）、错误映射、token/API key 读取（SecretStore）、消息构造（受 C08 上限）、流式分片可靠拼接/背压；给 P130 对话控制器提供 `ProviderClient` 实现。

**不做什么**：不实现 HTTP API 服务端（P132）、不实现 UI（P133）、不实现审批/取消状态机（P130）、不保存明文 prompt/响应/密钥到日志/导出/数据；不自动上传遥测/外部 relay；不绕过 C08 限制；不支持非用户显式配置的端点；不测团队/服务端。

**以什么形式**：`OpenAiCompatibleClient`（JDK `HttpClient`，HTTPS；loopback 可用 HTTP 仅显式配置）；`ProviderConfig`（url/model/key ref/timeout/max tokens）；`StreamAssembler`（SSE 分片/部分/取消/上限）；`ProviderError` 映射 `RTS-AI-*`；纯/HTTP 逻辑与 MC 解耦；密钥只经 `SecretStore` 读，使用后不缓存明文到日志/字符串池之外。

**做到什么程度**：默认关/未配置不发起网络；URL 校验（HTTPS；非 loopback 禁止 HTTP；拒绝凭据在 URL；超时/重定向策略）；流式/非流式等价结果；取消在连接/读取/解析阶段生效；超时/429/5xx/坏 JSON/流截断映射；有限重试仅幂等安全场景；错误不泄密钥/上游 body/地址；长回复/上限；测试用本地 fake HTTP server（不联网）。

## 2. 接口与规则

- `ProviderClient.chat(ProviderRequest, CancelToken, StreamSink) -> ProviderResult`；`ProviderResult(state=COMPLETED|PARTIAL|CANCELLED|FAILED|UNCERTAIN, content, toolCalls, error)`；`StreamSink.onDelta(token)`/`onToolCall`/`onEnd`/`onError`；**仅 provider 返回的完整 tool call 才交给 P130**；流断/超时不得把半截参数当有效工具调用。
- `ProviderConfig`：`url`（默认空；非 loopback 必须 https；禁止 userinfo/片段；允许端口；不跟随跨域重定向/仅同源有限重定向）、`model`、`apiKeyRef`（SecretStore key，不存明文）、`connectTimeoutMs`/`readTimeoutMs`/`totalTimeoutMs`（有界）、`maxResponseBytes`、`maxTokens`、`temperature`（可选）；默认值来自 C08/配置 schema；空 URL/无 key → 不调用。
- 重试：仅对**幂等只读**请求/任何副作用提交前的连接失败按 ≤2 次、退避、可取消；写工具调用不自动重试；429 尊重 `Retry-After` 上限；不重试 4xx 认证/参数错误；流式已开始后不自动重试。
- 取消：`CancelToken` → 关闭流/取消请求；上层 `CANCELLED`/`PARTIAL`（已收内容保留但不冒完成）；迟到分片丢弃。
- 隐私：不记录 prompt/响应原文/API key/token/Authorization；日志只记 requestId/模型/状态/耗时/字节数/错误码；错误体不带上游 body/headers/地址；`ProviderResult` 仅内存传给 P130/P133；落盘只按 P130 脱敏元数据。
- 密钥：`SecretStore` 读取，缺失即“未配置”；不写配置/语言/UI/日志；密钥轮换后新请求用新值；比较/存储按 C09。
- 外部 relay：不实现、不默认地址、不自动回退第三方；仅用户配置的 provider；非 loopback 必须 HTTPS。
- 流式：SSE/JSON lines 解析容错；分片/总字节/超时上限；背压（有界队列，不阻塞主线程）；部分/错误/结束状态；工具调用参数完整才交付，否则诊断/丢弃。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 默认/未配置 | 不发起网络；状态未配置；不报密钥 |
| 2 | 非 loopback HTTP | 拒绝；需 HTTPS |
| 3 | URL 含 userinfo/片段/重定向跨域 | 拒绝；不跟随 |
| 4 | 缺/错 API key | 401 映射；不打印 key/Authorization |
| 5 | 连接/读取/总超时 | FAILED/UNCERTAIN；不阻塞；可取消 |
| 6 | 流式截断/坏 JSON | PARTIAL/FAILED；不交付半截工具调用 |
| 7 | 取消中 | 连接/读取/解析停止；迟到分片丢弃 |
| 8 | 429/5xx | 有界退避/重试（≤2）；写不重试；可取消 |
| 9 | 响应超限/超长 | 截断+诊断/FAILED；不 OOM；不冒完成 |
| 10 | 模型/上游返回错误体 | 仅稳定错误码/消息键；不泄上游内容/密钥 |
| 11 | 外部 relay/默认第三方 | 无；仅用户配置 |
| 12 | 密钥轮换 | 新请求用新值；旧值不缓存日志 |
| 13 | provider 不可用 | 错误隔离；不拖垮 AI/核心；无重试风暴 |
| 14 | 工具调用参数不完整 | 不交 P130 执行；诊断/丢弃 |

## 4. 验证与交付

- 纯/HTTP 测试：本地 fake server（回环端口）覆盖成功/流式/超时/429/5xx/坏 JSON/截断/取消/上限/密钥不落日志；非 loopback HTTP 拒绝；默认不发起；不访问公网。
- 实机：配置真实 provider 属用户自愿；不纳入 CI；不记录真实密钥/对话。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.ai.provider.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.ai.provider.*" --console=plain
```
- GitHub 交付：分支 `pkg/P131-ai-provider`；PR `[P131] AI 供应商/流式/超时`；标签 `r2` `wave-6` `priority-p2` `module-addons`；不改 API/build/CI/旧代码；不写 HTTP 服务/UI/团队/服务端；缺 API 写 BLOCKED。回执：测试清单、密钥/日志零明文证据、未实机项。
