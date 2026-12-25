# P150 独立复审 · P132 安全加固 + P010 Redactor 安全加固

- 复审者：杏仁（dsh-l2nba）；日期：2026-12-25 晚班
- 分支/worktree：`pkg/P150-reaudit-p132-p010` @ `.agents/worktrees/P150-reaudit-p132-p010`；基线 **`rewrite-v2@fea5d3b4`**（代码树含 P132 hotfix `9637246d`/合入 `fdf87268`、P010 hotfix `969d1ea4`/合入 `2f97a082`；最新文档 `045abb3e` 仅状态记录，无代码差）
- 复审范围：**仅** P132 的 F-150-05/06/07/08/11 与 P010 的 F-150-01 候选加固。**不复审 P143**（F-150-02/F-150-09；本人为此前候选修复作者，避免自审）；不复审 F-150-03（此前已独立评估 BLOCKED，未修）、F-150-04、F-150-10/12/13/14。原 P150 `NO-GO`/非安全认证**未因本文解除**。
- 复审方式：原始 P150 发现与修复方交接对读；检查 `fea5d3b4` 实际源码/diff（不只看交接/测试名）；在 **fresh ASCII 镜像** 独立跑定向与整树测试；用独立合成探针调用已编译 `AuthGuard/HttpAudit/Redactor`（仅合成串，无真实密钥/玩家数据/真实路径）。本复审只新增本文档，不改生产/测试/API/构建/旧源/他包。

## 1. 独立验证计数

| 验证 | 命令/范围 | 实际结果（XML） |
|---|---|---|
| 定向 r2Test | `r2Test --tests "com.gtnhrts.rts.addons.ai.http.*" --tests "com.gtnhrts.rts.security.LogRedactionTest" --offline`（fresh镜像） | **BUILD SUCCESSFUL in 2m54s**；P132 六套件 **29/29**：AiHttpBackendTest7、Chat3、CommandTaskAdapter4、Policy6、SecurityHardening5、Server4；P150 LogRedactionTest4/4。全部 0 fail/err/skip。 |
| 定向 rtsPureTest | `rtsPureTest --tests "com.gtnhrts.rts.test.core.diag.*" --offline` | **BUILD SUCCESSFUL in 18s，8/8**：DiagExport1、DiagRedaction1、ExportRedaction1、RedactorSecurityHardening5；0 fail/err/skip。 |
| 整树复核 | `r2Check --offline --console=plain`（fresh ASCII镜像，基线 fea5d3b4） | **BUILD SUCCESSFUL in 1m1s**；`rtsPureTest` **244 classes/1048 tests/0fail/0err/0skip**；`r2Test` **158 classes/692 tests/0fail/0err/0skip**；合计 **1740 PASSED/0 FAILED**；P016 ArchUnit/语言/源规则全绿。 |
| 独立合成探针 | 临时 Java 源调用已编译类；仅合成字符串 | 见 §2–§4 的实测输出；未写入仓库、未使用真实密钥/玩家名/地址。 |

> 现有测试/整树全绿只证明回归、所覆盖行为；以下 disposition 以源码+独立探针的残余事实为准，不把测试全绿等同于安全认证。

## 2. P132 · F-150-05（原 Medium，确认证据）— **PARTIALLY_REMEDIATED；元数据已修，审计留存/展示残余未关闭**

**已独立确认修复的部分**（`AiHttpBackend.java`/`HttpAudit.java` 实际源码 + 探针）：

- `handle` 在进入业务前记录 `startedNanos` 并计算 `AuditMeta`，成功/`HttpApiError` 均 `audit(requestId, routePath(match), meta, result.code, result.status, startedNanos)`；`routePath` 映射真实 `/api/v1/health|status|tools|requests/{id}|chat|tools/call|approvals/{id}|cancel` 与 `/tool/{name}`，不再用枚举 lower name。
- `auditMeta` 从已解析请求/注册表/legacy映射/机器/审批绑定取真实 tool 与 `ToolRisk`（CALL、LEGACY_TOOL、REQUEST、APPROVAL、CANCEL）；`HttpAudit.Entry.tool` 正则放宽为 `[a-z][A-Za-z0-9_.-]{1,63}`，注册名 `ai.write` 可入库。探针：写入 `Entry("req-1","/api/v1/tools/call","ai.write",ToolRisk.MUTATING,202,"RTS-AI-002",3, argsHash)` 后 `records()` 读出 **tool=ai.write、risk=MUTATING、真实route、argsHash存在**。`argsHash` 为请求 body 的 SHA-256 hex；无 body 为 null（hash而不是明文）。duration 为 backend 处理耗时（非整网络RTT，交接已披露）。
- `AiHttpBackendTest` 已扩到 7、`AiHttpSecurityHardeningTest` 5 个测试独立跑绿，覆盖真实 route/tool/risk/hash 主线。

**独立探针仍确认的残余**：

1. **审计仍在内存 bounded ring，无持久化/导出/诊断事件落盘**：`HttpAudit` 仍 `ArrayDeque`，默认1024、可 `clear()`；除 `HttpAudit`/`AiHttpBackend` 自身外，仓库未找到把 `HttpAudit`/`report()`/记录带到 P010 诊断、日志、导出或持久文件的消费者（`rg` 检查仅定义/构造/记录处）。探针：capacity4 写入1条再写5条，`records().size()==4`，原 `req-1` 已被淘汰。进程崩溃/重启/环覆盖后无法还原审计；原发现“仅内存 ring 无导出/持久化”的核心可用性缺口仍在。P132 交接亦自认“审计仍内存元数据无可追溯落盘/导出”，故不应以“元数据已补齐”把整项标为完全关闭。
2. **`HttpAudit.report()` 文本丢弃 `argsHash`**：`Entry` 记录有 `argsHash`，但 `report()` 仅输出 requestId route tool risk status code duration（探针 `reportContainsArgsHash=false`，`containsTool=true`、`containsRisk=true`）。若运维/诊断只消费 `report()`，参数哈希仍不可见；`records()`可取但不能替代已展示/导出的证据。
3. 认证失败、Host/Origin/Content-Type 拒绝等发生在 `AiHttpServer` 层，不进入 backend `audit`；这些是独立 auth/rate 统计面，不应称为已完整工具审计。`audit` 还吞掉 `record` RuntimeException，ring/格式异常时静默无条（继承旧设计，用于不中断请求；可观测性需另处理）。后端若抛非 `HttpApiError` 的未预期异常，当前 `handle` 也不记录失败审计。未证明已发生绕过；属审计完整性残余。

**结论/建议**：F-150-05 **保留为 PARTIALLY_REMEDIATED 的 Medium 审计残余（至少拆 F-150-05-R：持久/导出/消费链与report哈希）**，不把整项关闭；后续由 P132/日志/导出 owner 决定是补可配置 P010 诊断/持久 sink、还是由授权人正式风险接受。不要改本复审写集。

## 3. P132 · 其余项

### F-150-06（Low）— **NOT_FIXED for token-strength subclaim；PARTIALLY_FIXED for failed-auth limit.** 保留 Low 未关闭

- **失败鉴权限流已实测修复**：`AiHttpServer` 新增 `AuthFailureLimiter`（`AUTH_FAILURE_LIMIT=32`/60s，`System.nanoTime` 单调窗）；`auth.authorize` 失败后 `allowAttempt`，第33次在窗口内抛 `HttpApiError.rate`（429 RTS-AI-010），health 仍匿名200，**有效凭据不受失败桶影响**。`AiHttpSecurityHardeningTest.failedAuthentication...` 独立跑绿。仅单进程内存窗、重启清零、未按来源分桶（仅loopback）；作为 Low 限流缓解可接受，但不是持久防暴力系统。
- **Token 强度核心未修复（重新实测原始反例）**：`AuthGuard.isStrongToken` 现要求长度24..4096、非首尾空白、无 ≤0x20/0x7f 控制、distinct≥10、非短周期重复、`estimatedEntropyBits>=128`。但 `estimatedEntropyBits` 只是单字符频率的 Shannon 估计，**不是随机性或不可猜测性证明**。
  - 独立合成探针（无真实token）：原 P150 的 `"abcdefghijklmnopqrstuvwxyz123456"` 仍 **isStrongToken=true**；更长的键盘顺序 `"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"` 也 **true**；原短反例 `"12345678abcdefghijkl"` 与 `"password1234567890abcd"` 已 false（长度/频率改进真实有效）。
  - 根因：32个互异可预测字符的分布熵可达160 bits，启发式无法识别顺序/字典/人为可猜来源；`AiHttpServer`/`AuthGuard` 未新增 CSPRNG 生成器或强制“生成来源/格式”校验，仅校验用户配置字面的频率。因此“真实随机 token 才能启动/低熵拒启动”的修复目标未达成；配置一串可预测的字母表序列仍能启动服务。
  - **建议**：不关闭 F-06；后续由 P130/P132 owner 增加可信 CSPRNG 生成（并提示/迁移），或把接受值限定为可解码的随机字节编码格式/长度+来源证据并补原反例回归。不要把 `estimatedEntropyBits` 称为128-bit随机性保证；当前文档“≥128 estimated bits”只说估计，不足以证明修复。

### F-150-07（Low）— **VERIFIED_FIXED（原端口范围/Host校验）；仅记无害表示残余**

- `AiHttpServer.validHost(host,boundPort)` 只接受精确 `127.0.0.1`/`localhost`/`[::1]` + 显式 `:`端口，且 `Integer.parseInt(portText)==boundPort`；`port<=0`/无端口/非绑定端口/>5位/非数字/其他主机全403。原 `99999`/`65536`/`0`/无端口/其他端口/evil主机由 `AiHttpSecurityHardeningTest` 实测403且独立跑绿；`127.0.0.1:p`、`localhost:p` 200。绑定仍只 `127.0.0.1`，不接受外部Host改变目标。
- Nit（不是原缺陷重开）：`Integer.parseInt` 接受绑定端口的前导零写法（如绑定8080时`127.0.0.1:08080`也被接受）；只是同端口文本别名，不改变目标/端口范围，原建议“顺手拒前导零”未做；如要严格规范可后续小修，当前不构成安全阻塞。

### F-150-08（Low）— **VERIFIED_FIXED**

- `start()` 将 `pool` 提升为方法局部并由 `catch` 在所有创建后失败路径 `candidate.stop(0)` 后 `pool.shutdownNow()`；若 `onServerStarted` 已调用则 `onServerStopped` 做清理；`stop/close` 也释放 executor。独立 `AiHttpSecurityHardeningTest.failingStartHook...` 通过：注入 `onServerStarted` 抛异常后 `start=false`、`running=false`、`port=-1`，等待不超过1.5s确认无存活 `gtnhrts-ai-http-` 线程。未发现新回归。

### F-150-11（Low）— **PARTIALLY_REMEDIATED；canonical主路径已修，legacy-only 状态仍 LOW 残余**

- `AiHttpServer` 新增 `CANONICAL_TOKEN_KEY="rts.ai.token"`，`readToken()`先读canonical且非blank才用，否则才回退旧`TOKEN_KEY="rts.ai.httpToken"`；weak canonical不会被强legacy救。`AiCoreConfig.localTokenConfigured`仍只`secretConfigured("rts.ai.token")`；两者canonical主路径现一致。`AiHttpSecurityHardeningTest.canonicalTokenKey...`独立绿（canonical启动200/错401、旧仅legacy可fallback、both时canonical优先生效/轮换、weak canonical拒启、blank canonical fallback200）。
- 残余条件：**仅配置 legacy `rts.ai.httpToken` 且canonical缺失/blank**时，server为兼容仍会启动（用legacy强token），但 `AiCoreConfig.localTokenConfigured=false`→设置/状态提示仍可能误报“本地token未配置”。P132交接已登记 `NEED_SHARED_CHANGE(P130)`；本复审不代改P130。建议把该项标为“主失配已修；legacy-only兼容路径为条件 Low残余，交P130统一状态/迁移提示”，不要称完全无残余。

## 4. P010 · F-150-01 Redactor（原 Medium conditional risk）— **REPORTED VECTORS VERIFIED_FIXED；残余 heuristic risk 不关闭为通用保证**

**已独立确认修复的原向量**：Fresh镜像 diag定向8/8、P150 LogRedactionTest4/4；合成探针 `Redactor.redactFields` 输出：

- 原报告字段：`player.name→***`、`player_name→***`、`chat_message→***`、`seed.words→***`、`api_key→***`、`coords_x→***`、`server_name→***`、`hostname→***`；`value/detail/prompt→***`；`message_key` 的合法 `rts.automation.ok` 保持（元数据白名单）；`apiKey/api-key/playerName`等不符合KEY的键直接不输出（fail-closed丢弃）。原报告上述十项泄露探针已不再复现。
- 单次解码：`description="read %2568ttps://..."`（探针里的百分号转义URL）→`***`；`model_name="h%65llo.example"`→`***`；`\U`形式 unicode 路径/URL→`***`。普通良性 `description` 纯文本仍保留（设计如此）。
- `redactConfig` 顶层 `ai.endpoint→***`、`ai.apiKey→***`；嵌套 map/collection/数组递归、深度>16/集合>256/非法键丢弃、未知对象→MASK；无新Sensitive字段原始泄露。

**独立探针仍确认的残余（不应当作原确认向量未修的回归，但不能把F-01描述为全面安全）**：

1. **复合 generic 键未盖住**：`prompt_text=PRIVATE_TEXT_12`、`input_text=...`、`response_body=...`、`raw_detail=...` 均 **原样保留**（因 `GENERIC_UNSAFE_FIELDS` 只做 canonical 精确匹配，不是前缀/包含；这些键不匹配 SENSITIVE tokens）。嵌套 `redactConfig` 的 `prompt_text`/`userPrompt` 同样保留（`description` 普通文本也保留）。这些是原“泛型 value/detail/raw/text/input/prompt 保守MASK”同一类的组合变体，仍可能在诊断/导出泄露自由文本；**建议保留为 Low residual hardening**，由P010 owner评估是否把 generic 词元/前缀纳入保守MASK（注意避免误伤 `description`/`reason_code` 等说明元数据），或由风险接受人明确接受。
2. 其他已披露启发式边界仍成立：不保证未列 TLD/单标签自定义hostname（`DOMAIN` 仅固定TLD表）、`description` 等良性键中的未知自然语言（普通文本不敏感模式保留）、非 ASCII 同形、双重/多重编码（`inspectable`单轮解码）等。仅作残余说明，不另计新确认漏洞；原F-150-01是 conditional risk，当前真实生产者扫描是否用 `prompt_text` 等复合generic键未证明，不能升级为“已发生泄露”。

**结论/建议**：对**原报告的确认向量**，候选修复独立复核通过；对通用 Redactor 不作“已完全脱敏/可关闭全部风险”的保证，建议 disposition 写 **原报告具体向量 FIXED；残余 heuristic Low（复合 generic 键等）留待 P010 后续加固/风险接受**，原 P150 NO-GO/非安全认证仍保持。

## 5. Disposition 汇总与发布建议

| Finding | 原级别 | 独立复审 disposition | 关键依据 |
|---|---:|---|---|
| F-150-05 P132审计 | Medium confirmed | **PARTIALLY_REMEDIATED / Medium residual (retention,export,report argsHash)** | 真实route/tool/risk/argsHash在Entry已修并实测；ring淘汰/无导出、report不含hash、失败不完整审计残余 |
| F-150-06 限流/token | Low | **NOT_FIXED (token) / PARTIAL (auth failure limit fixed)**，保留Low | 原alphabet32反例仍true；限流32/60s修复实测 |
| F-150-07 Host | Low | **VERIFIED_FIXED**（前导零同端口别名仅nit） | 端口范围/绑定端口精确校验+403测试 |
| F-150-08 启动线程池泄漏 | Low | **VERIFIED_FIXED** | catch shutdownNow+独立失败启动线程探针 |
| F-150-11 token别名 | Low | **PARTIALLY_REMEDIATED / legacy-only Low residual** | canonical主路径一致；仅legacy时AiCoreConfig状态仍false |
| F-150-01 Redactor | Medium conditional | **Reported vectors VERIFIED_FIXED；heuristic residual Low (compound generic keys etc.)** | 原十项字段/URL/编码probe已掩；prompt_text/input_text/response_body/raw_detail及嵌套generic仍保留 |

- **不建议据此复审解除原 P150 NO-GO 或作安全认证/发布签核。** 本次未发现 P132/P010 修复引入新的可确认提权/远程无鉴权路径；P132 基础回环鉴权/Origin/只读/审批/Gateway边界未由本次独立渗透重做（非本次范围），现测试全绿只证明回归。F-150-06 Low 仍有明确原始反例、F-150-05 Medium 审计留存仍不完整，加上本复审范围外 F-150-03 BLOCKED 未关闭、F-04残余等，原 NO-GO 条件仍可维持。
- 建议总控更新 P150 disposition：F07/F08关闭；F06重开/保持Low；F05保留Medium残余（拆分或追加留存/展示子项）；F11主路径修、legacy残余记条件Low/ NEED_SHARED_CHANGE(P130)；F01原确认向量标修复通过但保留heuristic Low残余说明；P143 F02/F09由独立复审者处理，P143 F03仍BLOCKED（非本复审对象）。
- 复审者未改P132/P010/P130/P143或旧测试；仅新增本文件。未合并/推送；不构成独立渗透/实机/发布认证。
