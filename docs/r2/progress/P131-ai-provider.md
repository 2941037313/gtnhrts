# P131 · 供应商设置、流式响应、超时与取消 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `63c60cc`**（最终clean分支 `pkg/P131-ai-provider @ 9c7caec`，基1e71ed5，单提交；2026-12-25 10:05 总控复核合入；独立ASCII镜像在最新含P031/P051/P141/P050/P104/P130/P016 ArchUnit主线实际 `compileRtsAddonsJava r2Check --no-daemon` BUILD SUCCESSFUL 1m24s，**676 PASSED/0 FAILED** = 纯测试577既有（140套件bad0，P016 ArchUnit/语言守卫全绿）+ r2Test99（既有87 + P13112：OpenAiCompatibleClient5/ProviderConfig3/StreamAssembler4；全部套件bad0），与豆沙定向12/12、旧基线554/62一致无回归。写集23：addons.ai.provider16生产+ai.provider.lang en/zh各26键+src/test4（1 helper+3测试）+交接，无既有源码/构建修改；语言前缀经P016守卫全绿。caveats全部接受并保留：P130无ProviderClient挂钩本包按写集独立定义待P132/后续桥接；真实TLS/HTTP/SSE未联网仅编译+fake transport，JDK阻塞body read无法硬抢占/流式deadline仅块间隙取消，需P132工作线程/可中断transport；3xx一律REDIRECT无同源跟随；SSE仅单行data无多行/event/id/usage/reasoning方言；ProviderConfig由调用方构造未新增schema/UI/持久化且原文仅内存；rtsAddons不在pureOutputs测试放src/test用r2Test（OptionB，总控已代跑r2Check）；未实机/未打包/不联网/无独立reviewer仅总控复核)
- 分支 / worktree：`pkg/P131-ai-provider` @ `.agents/worktrees/P131-ai-provider`
- 基线：`rewrite-v2 @ 1e71ed5`（最新，含 P130/P141 合入）
- 执行者：豆沙（dsh-2）
- 实际文件：`src/rtsAddons/java/com/gtnhrts/rts/addons/ai/provider/**` 16 生产；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ai.provider.lang` 2（各26键）；`src/test/java/com/gtnhrts/rts/addons/ai/provider/**` 4（1 helper + 3 测试类）；本交接。无既有/API/build/依赖修改；未向 rtsPureTest 放文件（见 NEED_SHARED_CHANGE）。

## 交付内容

### 值模型/边界
- `ProviderState{COMPLETED,PARTIAL,CANCELLED,FAILED,UNCERTAIN,NOT_CONFIGURED}`；`ProviderError(code,messageKey,retryable)` 仅稳定 `RTS-AI-101..114` + `rts.ai.provider.*` 文本键，无上游 body/header/URL/key 字段；错误常量覆盖未配置/配置非法/缺密钥/Auth/RateLimit/Server/Timeout/Transport/坏响应/流截断/过大/取消/工具调用不完整/重定向。
- `ProviderConfig(enabled,url,model,apiKeyRef,connectTimeoutMs,readTimeoutMs,totalTimeoutMs,maxResponseBytes,maxTokens,temperature)`：`defaults()` enabled=false/url空/model gpt-4o-mini/apiKeyRef `rts.ai.apiKey`/5s连接/30s读/60s总/2MiB/1024 tokens/temp null；`enabled(boolean)` copy。校验时间范围（connect100–60000/read100–300000/total100–600000）、maxBytes256–8MiB、maxTokens1–32768、temperature null或0–2有限。URL 空允许仅表示未配置；非空只允许 HTTPS，`http`仅 localhost/127.0.0.1/::1；拒绝 userinfo/`@`/fragment/缺host/非法端口。`apiKeyRef`是 SecretStore 名，绝非明文 key。**不自动读配置/不默认地址/不自动启用**。
- `ChatMessage(role∈system|user|assistant|tool, content非空≤20000)`、`ProviderTool(name,description,parametersJson≤8192合法JSON对象)`、`ProviderRequest(requestId,messages, tools, readOnly, stream)` 上限64条消息、tools≤64、总字符≤64000；`ToolCall(id,name,argumentsJson)` 仅合法 JSON对象完整参数可构造；`ProviderResult(state,content,toolCalls,error)` 内存值，COMPLETED 不含 error；`StreamSink{onDelta,onToolCall,onEnd,onError}` + `none()`；`ProviderClient.chat(request,cancel,sink)`。
- `CancelToken`：线程安全幂等 cancel，once-only listeners，取消后/迟到注册立即运行，异常隔离。

### `StreamAssembler`（OpenAI SSE delta）
- 接收任意字节分片：按换行缓冲、UTF-8严格解码（含多字节 token跨byte拆分）、忽略空行/注释/非data行；`data: [DONE]`结束；解析 choices[0].delta.content 增量，按 maxBytes 同时约束原始响应和累计 content 上限。
- 工具调用按 index 累积 id/name/arguments；**只有 finish_reason 完成且参数为合法JSON对象、id/name有效时才交给 sink.onToolCall/result.toolCalls**；截断/半截参数丢弃并返回 PARTIAL `TOOL_INCOMPLETE`，不交付。finish_reason=length/content_filter 返回 PARTIAL `STREAM_TRUNCATED`。未见 finish_reason 即 EOF → PARTIAL streamTruncated（不冒COMPLETED）；坏 JSON/坏 UTF-8 → PARTIAL（已有内容）或 FAILED `BAD_RESPONSE`；超限保留已收前缀但状态 PARTIAL/`TOO_LARGE`，不再接受。取消后停止接收/迟到 token丢弃，保留已收 content，状态 CANCELLED/error CANCELLED，无toolcalls。sink 异常隔离；onError/onEnd仅终端一次（在可预见的路径）。`result()`未终端返回 UNCERTAIN 供轮询。

### `OpenAiCompatibleClient implements ProviderClient`
- 依赖注入：`ProviderConfig`、`SecretStore`、`ProviderTransport`、`Sleeper`、`java.time.Clock`；默认 JDK transport 为 `JdkProviderTransport`（`java.net.http.HttpClient`、connect timeout、request timeout、`Redirect.NEVER`、取消 listener `future.cancel(true)`）。同步调用设计为 P132 后台工作线程使用，不应在主线程直接调用。
- 预检：取消 → CANCELLED 无网络；`!enabled`或空URL → NOT_CONFIGURED 无网络/不读secret；非法URL → FAILED INVALID_CONFIG；`SecretStore.read(apiKeyRef)` 缺失/空/异常 → FAILED MISSING_KEY 无网络；每个新请求重新读取 secret（支持轮换，不缓存旧key到字段/日志）。API key只放请求 `Authorization: Bearer ...` header；request body不含key/Authorization；本包**无任何日志/System.out**，不把key、prompt、响应、错误体输出到错误/报告/语言。
- 请求构造：OpenAI兼容 `POST <url(如 /v1或完整/chat/completions)>/chat/completions`，JSON 键 model/stream/max_tokens/(temperature)/messages/可选tools function schema；headers Content-Type、Accept（SSE/json）、Authorization。请求/响应值只保留在内存；错误映射只用稳定码/文本键，不读入错误body内容。
- 非流式：受 maxResponseBytes 限制读取；解析 choices[0].message.content 与完整 tool_calls；坏JSON→FAILED BAD_RESPONSE；工具调用任意一项不完整/不合法 JSON →状态 PARTIAL `TOOL_INCOMPLETE`、不返回任何工具调用（保守丢整组）并保留安全content；有效完成→COMPLETED并回调sink.onDelta(content)/onToolCall/onEnd。超限→FAILED TOO_LARGE无内容。
- 流式：返回 `StreamAssembler` 结果，分片delta经sink实时回调；超时/IO异常/流截断走assembler.finish → PARTIAL/FAILED/CANCELLED，不把半截tool_calls交付；已开始流不自动重试。
- HTTP/网络重试：仅 `ProviderRequest.readOnly=true` 时对429、5xx、传输异常/超时最多总3次尝试（≤2次重试），初始退避100ms→200ms，429支持秒数整数 Retry-After 上限 clamp 10000ms（不解析HTTP-date）；非只读任何失败次数=1不自动重试；401/403→FAILED AUTH不重试；3xx→FAILED REDIRECT不重试/不跟随；400/404等→FAILED BAD_RESPONSE(requestRejected)不重试；重试sleep可取消（取消后不再发请求），有界无重试风暴。错误结果只含稳定 code/messageKey/retryable。
- 取消：请求开始前 token取消不发网络；Sleeper期间取消停止；流读取循环每块检查 token；传输层 listener cancel future/关闭；读取阶段 token取消后丢弃迟到内容，保留已收前缀仅内存；返回 CANCELLED/CANCELLED。超时：传输抛 HttpTimeoutException 映射 TIMEOUT（只读可有限重试，否则FAILED）；同步读取以注入Clock检查总deadline（超时非流式FAILED TIMEOUT，流式由当前状态转 PARTIAL/truncated）。
- `ai.provider.lang` en_US/zh_CN 各26键 `rts.ai.provider.*`（标题/状态/错误/流回调），命名符合 P016 语言所有权；无配置/提示/响应原文。

## 验证

- 独立 ASCII 镜像 `%TEMP%\wt-p131-build`（基线1e71ed5，重建ASCII Gradle home；未联网/未启动MC/未打包）。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.ai.provider.*" --console=plain` → **12/12 PASSED**（最终BUILD SUCCESSFUL in 23s，及随后全量复跑通过）。
  - `ProviderConfigTest` 3：默认关闭/URL策略HTTPS与非loopback HTTP拒绝/userinfo/片段/超时范围；消息/tool/ToolCall上限及合法JSON约束；CancelToken幂等迟到监听/错误码范围。
  - `StreamAssemblerTest` 4：逐字节UTF-8中文/tool参数拼接完整完成；截断/非法tool参数不交sink；超限保留前缀且非完成/坏JSON/长度截断；取消保留partial丢弃迟到token。
  - `OpenAiCompatibleClientTest` 5：默认关闭不读secret不发请求、缺密钥无网络、成功非流式、secret轮换仅新请求header且result/sink不含key；流式vs非流式最终content/toolCalls等价；只读429+IO重试3次/退避/Retry-After上限/可取消，写请求不重试；401/302/400/404/坏JSON映射净化无上游body；流中取消、总超时FAILED TIMEOUT、超限FAILED TOO_LARGE。
- 全量 `.\gradlew.bat rtsPureTest r2Test --console=plain` → **BUILD SUCCESSFUL in 59s**；XML：`rtsPureTest` **136 suites / 554 tests / 0 failures/errors/skipped**；`r2Test` **21 suites / 62 tests / 0 failures/errors/skipped**（基线1e71ed5纯554/r2 50 +本包r2 12，纯测试数无变化，无回归；含P016语言/ArchUnit门禁）。
- `.\gradlew.bat r2Check --no-daemon --console=plain`（紧接全量，ASCII镜像）→ **BUILD SUCCESSFUL in 34s，exit0**，25 tasks up-to-date复用刚跑全量输出，日志 `%TEMP%\p131-r2check.log`。
- 隐私证据：测试把 raw key `sk-private-test-RAW_KEY_131`/轮换key放SecretStore，断言请求Authorization仅header且key不在body/result/error/sink输出；401/302/400/404响应带 `UPSTREAM_SECRET_BODY_131`，结果/error/sink不含；生产源码无System.out/Logger/printStackTrace；无持久化写盘代码。无真实网络/真实密钥。

## 偏离 / NEED_SHARED_CHANGE / 已知限制

1. **P130 已合入版本未留 ProviderClient 挂钩**：P130 实际最终只有 `ConversationController` 纯文本状态机，没有 §2 所说的 `ProviderClient`/`ProviderRequest`/`StreamSink` 接收方（此前 P130 回执已披露未实现Provider接口）。P131 写集只允许 `addons.ai.provider/**`，故 `ProviderClient/ProviderRequest/ProviderResult/StreamSink` 等定义在 `com.gtnhrts.rts.addons.ai.provider`，**尚未接入 P130 ConversationController**；需 P132/P133 或后续授权桥接/扩展 P130，不应声称端到端对话已跑通。
2. **JDK真实传输未联网实测**：仅编译 `JdkProviderTransport`；所有自动测试用注入 `ProviderTransport` fake，从未打开 socket（符合不联网/fake transport指示）。因此真实JDK TLS/HTTP行为、代理/证书、真实SSE服务器未实测，不把fake测试当实机。JDK `HttpRequest.timeout`仅覆盖到响应/返回流（headers）阶段；后续阻塞 `InputStream.read` 不能靠同步轮询抢占，断流依赖上层传输/底层超时/取消关闭future，流式总超时仅在已返回数据块间隙检查（注入Clock）；非流式同步读循环同样在块间隙检查deadline。若需硬墙钟实时抢占需P132异步工作线程/可中断transport，本包不建线程。
3. **重定向策略保守**：`Redirect.NEVER`/3xx一律FAILED REDIRECT，未实现文档可选“同源有限重定向”；拒绝跨域重定向满足安全底线。重试只读标记由调用方ProviderRequest.readOnly决定；非只读连连接前错误也不自动重试（比文档更保守，避免任何潜在副作用重复）；429仅整数秒Retry-After不解析HTTP日期；无自动真实sleep在测试（注入Sleeper记录）；真实默认Sleeper仅调用线程park可中断、不新线程。
4. **配置/密钥接入**：ProviderConfig需调用方/配置适配器构建，本包未改P130/P145/配置schema；`enabled`默认false、url默认空，须用户显式配置。apiKeyRef默认`rts.ai.apiKey`，可通过SecretStore轮换；未实现`rts.ai.token`/本地HTTP token或HTTP服务(P132)。P145已裁不自动迁移旧providerUrl，仍由用户显式填endpoint。无真实UI/权限/审计/持久化落盘；ProviderResult原文仅内存交调用方，P131无日志/存储，但调用方必须遵守不落盘/不导出。
5. **SSE范围**：支持单行`data:` JSON delta、`[DONE]`、content/tool_calls/index累积、finish_reason；未实现多行data拼接、`event:`/`id:`字段、reasoning_content/refusal/usage、并行多choice；常见OpenAI兼容SSE适用，非全部供应商方言。非流式任一tool_call不合法则整组不交付（即使其他完整，保守）。`StreamAssembler.result()`未终结返回UNCERTAIN是供客户端轮询；对真实连接中断/取消的状态由`finish()`确定。
6. **测试路径 Option B**：`build.gradle.kts pureOutputs`仍不含rtsAddons（P130已确认 NEED_SHARED_CHANGE交P016另案）；本包测试全放 `src/test/java/.../addons/ai/provider/**`，`r2Test`定向12/全量62通过。文档第一条 `rtsPureTest --tests com.gtnhrts.rts.test.addons.ai.provider.*` 因类路径不可用且无rtsPureTest文件，**未运行/未伪称通过**；未改构建。
7. **未实机/未联网/未打包/未接MC/UI/服务端/团队**；无真实provider、无真实prompt/密钥/对话。语言文件仅静态/全量守卫验证，未做真实客户端UI展示。

## 回执

```text
P131 ai-provider 完成回执（豆沙）— DONE_WITH_CAVEAT，待总控复核合入
- 分支 pkg/P131-ai-provider @ .agents/worktrees/P131-ai-provider，基线1e71ed5，实现提交见git log，工作树clean
- 文件22：addons.ai.provider 16 + en_US/zh_CN ai.provider.lang各26键2 + src/test4（helper+3类12用例）；无既有/构建修改，rtsPureTest无文件因pureOutputs不含addons(OptionB)
- 实现：ProviderConfig/Request/ToolCall/Result/State/Error/CancelToken/StreamSink/ProviderClient；StreamAssembler有界SSE UTF8分片/完整tool/超限/截断/取消；OpenAI client预检/SecretStore轮换/HTTPS+loopback策略/授权header不落body/只读有限重试/429 Retry-After上限/写不重试/取消/超时/错误净化/JDK transport可注入fake
- 验证：定向 r2Test provider.* 12/12 PASSED；全量 rtsPureTest 554/0(136 suites)、r2Test 62/0(21 suites) BUILD SUCCESSFUL 59s；紧接r2Check --no-daemon BUILD SUCCESSFUL 34s exit0(25 up-to-date)；静态无日志/printStack；fake transport全程无联网
- 未完成/缺口：未接P130 ConversationController（其已合入无ProviderClient挂钩，需P132/后续桥接，NEED_SHARED_CHANGE）；真实JDK传输/TLS/SSE未联网实测且阻塞读硬超时依赖底层/后续异步；未实现同源有限REDIRECT（一律拒绝）；未实现多行SSE/usage等方言/真实配置schema/UI/持久化；未实机/未打包
- 给后继：P132经ProviderClient+ProviderTransport注入（生产JdkProviderTransport或本地测试fake），在后台工作线程调用chat并读StreamSink；将P130审批/状态机桥接P131 ProviderResult，真实工具调用仅完整交付；SecretStore使用rts.ai.apiKey，ProviderConfig.enabled/url须用户显式配置；不得log/export ProviderResult原文/key/Authorization或上游错误body
```
