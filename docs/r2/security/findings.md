# P150 · 审计发现与修复状态（终验基线 b0aee6ab；初始工作基线 439faf6f）

- 审计日期：2026-12-25；执行者：面包（dsh-4rxv8）；设计/契约依据：C08/C09/C10、P150 包说明、P010/P009/P130/P131/P132/P143/P145 交接。

> **后续落盘状态（2026-12-28 文档一致性后记；审计基线仍为 b0aee6ab，不修改原发现/统计/NO-GO 结论）**：P148 更新已合入 `rewrite-v2 @ 48feb6d1`；P149 打包/安装已合入 `rewrite-v2 @ 27564388`（docs-only `f70d60a6` 仅对齐 P149 checklist）。两包已落盘但**未真实发布/打包/安装/回退/实机回测**：P149 只完成脚本/文档与静态、AST/参数、mock 自测，未运行正式 `package.ps1`/`package-r2.ps1`/`install-r2.ps1`/`reobfJar`，`VERSION` 仍 `0.1.15.1`、未打 `v0.2.0.0` tag、无真实候选 JAR/SHA；P148 也未真实发布/上传。本文中关于 P148/P149“未落盘/未完成/无 update/待 P149 验证”的表述（摘要表、F-150-14 等）保留为 **b0aee6ab 审计时点快照**；当前为“已合入/已落盘但未真实测试/回测、未实机”。`package.ps1` 在 b0aee6ab 审计时仅构建+检查 `mcmod.info`+写 VERSION；P149 `27564388` 已重写（参数化 VERSION/notes/tag、`reobfJar`、verify-jar、SHA-256、显式安装/回退文档），但**未真实运行**。F-150-12 旧 AI 源码已由 P146 `468df34e` 清理，真实 JAR 白名单/旧 AI 残留仍未打包核实；F-150-14 仍为 **not verified/不能安全签核**。**P150 原 NO-GO/非安全认证、Medium/Low 残余、未实机与未接受结论全部不变，落盘不等于安全通过、发布批准或风险关闭。**

- **重要边界**：本包只读审计，不修改实现/他包/构建。以下“未修”是审计发现，不是已修复；本包提交的 6 个测试类只编码已验证的安全不变量，**不提交红灯测试**，缺口以本报告+可复跑探针/代码行为证据留档，修复交总控另派 owner。
- 未发现确认的、可由本机网页/未鉴权远程直接利用的活跃**高危/严重**问题；仍有中危未关闭、发布前需修复或由有权人书面接受。
- 分类口径（按总控终审要求）：**confirmed evidence**（已用源码/测试/探针确认的实现或边界缺口）、**conditional risk**（仅特定输入/部署条件触发，未证当前生产被利用）、**contract conflict**（合同/清单冲突，待裁决，不擅改实现）、**unreachable legacy**（不可达遗留源，待 P149 清理核实）、**not verified**（对象未落盘/未接线/未实机，不能认证）；另 `residual hardening` 为非违约残余风险/加固建议，不计为“已证实漏洞”。本包自验失败的缺陷不提交红灯测试；用报告、合成输入/输出、外部临时探针最小复现与代码行号留档。
- 统计（不含 INFO/合同说明）：**按严重度 High 0；Medium 5；Low 7；已修 0；未修 12**。Medium 5 中包含 F-150-04 **residual risk/hardening（非违约漏洞）** 与 F-150-01/F-150-03 **conditional risk**；不是“5 个已证实活跃可利用中危”。按性质：confirmed evidence F-150-02、F-150-05、F-150-06、F-150-07、F-150-08、F-150-09、F-150-10、F-150-11；conditional risk F-150-01、F-150-03；residual hardening F-150-04；unreachable legacy F-150-12；contract conflict F-150-13；not verified F-150-14。另有 INFO/合同/范围项单列（不计入 H/M/L）。

## 1. 摘要

| ID | 严重度 | 类别/状态 | 面积 | 标题 | 建议 owner |
|---|---|---|---|---|---|
| F-150-01 | Medium | **conditional risk** / 未修 | 日志/隐私（P010） | `Redactor` 允许的复合键/下划线敏感键可漏出玩家、聊天、种子、api_key 等字段值；纯主机名值也常原样返回。当前生产者扫描未实际用这些键，不夸大 | P010 修复包 |
| F-150-02 | Medium | **confirmed evidence** / 未修 | 导入/备份（P143） | `BackupStore.directory()/manifest()` 未校验 `importId`，`../` 可读备份根外 `manifest.json`；`backupSources()` 对源相对路径未先校验根包含 | P143 修复包 |
| F-150-03 | Medium | **conditional risk** / 未修 | 密钥静态保护（P009/P145） | Windows 上 `writeSecret` 仅靠继承目录 ACL，无显式 owner-only DACL/DPAPI；POSIX 600 在 Windows 不生效。条件于实际数据目录 ACL | P009/P145 修复包 |
| F-150-04 | Medium | **residual hardening / 非违约漏洞** / 未修（接受待定） | 审批/AI（P130/P132） | 同一 bearer token 可请求并批准写工具；`playerId/sessionId` 为调用方自报、`decidedBy` 未保存；“人工审批”不是独立人类证明。C08 明确允许同 token 显式 approval；建议分离凭据/角色/不可否认审计或由接受人明确接受 | P130/P132 加固 + 发布接受人 |
| F-150-05 | Medium | **confirmed evidence（审计完整性缺口）** / 未修 | HTTP 审计（P132） | 业务审计条目的 `tool=null, risk=CONTROL, argsHash=null`，route 为抽象名；`HttpAudit` 仅 1024 内存 ring 且 tool 正则拒绝 `ai.write` 等注册工具名 | P132 修复包 |
| F-150-06 | Low | 未修 | 鉴权/限流（P132） | token 强度仅“长度≥20 且≥8 种字符”启发式，低熵可预测示例会通过；先鉴权后限流使失败 401 尝试不计限流 | P132 修复包 |
| F-150-07 | Low | 未修 | HTTP Host 校验（P132） | Host 端口只匹配 1–5 位数字，`127.0.0.1:99999` 等被接受（仍限定 loopback 主机，不造成跨主机 SSRF） | P132 修复包 |
| F-150-08 | Low | 未修 | 生命周期资源（P132） | `AiHttpServer.start()` 在创建线程池后若 `onServerStarted()`/后续步骤抛异常，catch 未 `shutdownNow` 该池；daemon 线程不阻止退出但泄漏到进程结束 | P132 修复包 |
| F-150-09 | Low | 未修 | 导入确定性/可用性（P143） | `SourceScanner.scan` 在 `maxFiles` 截断时按文件系统枚举顺序保留文件，之后才排序；重复扫描可能选到不同文件集 | P143 修复包 |
| F-150-10 | Low | 未修（未接线） | 导出用户控制（P010/P133 后续） | `DiagnosticExportService` 只有 `export(Path)`，无用户可见预览/删除接口或消费 UI；无法验证“可预览、可删除” | P010/P133 接线 |
| F-150-11 | Low | 未修 | 配置提示一致性（P130/P132） | `AiCoreConfig` 的 `localTokenConfigured` 查 `rts.ai.token`，HTTP 服务器用 `rts.ai.httpToken`；设置/UI 可能误报，服务器本身 fail-closed | P130/P132 修复包 |
| F-150-12 | Low | **unreachable legacy** / 待 P149 清理核实 | 旧 AI 残留（P149/旧源 owner） | 旧 `ClientProxy/AiAgentController/AiLocalApiServer` 仍有默认 on、空 token、CORS `*`、GET 可执行工具的源；活跃 `@Mod` 不初始化旧 proxy，因此不是活跃入口，但可能在发布 JAR/反射/误调用中复活 | P149 打包排除 + 旧源清理 |
| F-150-13 | INFO（合同） | **contract conflict** / 待总控裁决 | 合同/清单 | C08 §4 明示 `CONTROL` 不审批但审计；P150 §4 摘要写“写/破坏性/控制类必须审批”；P132 按 C08+总控 caveat 已合入，不擅改、不当作已证实提权 | 总控/C08/C09 文档 owner |
| F-150-14 | INFO（范围） | **not verified** / 不适用 | 更新/打包/集成 | P148/P149 未在落盘基线；新 AI 组件未在 `R2Boot/R2Runtime` 实例化；不能对真实更新、安装、JAR、实机 AI 或完整 UI 作安全签核 | 后继 P148/P149/P133/集成 owner |

**High/Medium/Low 计数**：Medium = F-01..F-05（5，其中 F-04 为 residual hardening 非违约漏洞，F-01/F-03 为条件风险）；Low = F-06..F-12（7；F-10/F-12 属未接线/低影响）；合计 **High 0 / Medium 5 / Low 7 / 已修 0 / 未修 12**；F-13/F-14 不计。上表“已修 0”指本包未实施任何实现修复。**Medium 未修含残余/条件项，不等同于 5 个已证实可利用活跃漏洞**；已发现未修复风险详见下，发布建议见 `release-signoff.md`。

## 2. 发现详情（可复跑证据）

### F-150-01 · Medium · conditional risk · Redactor 复合键与下划线键漏脱敏

- **位置**：`src/rtsCore/java/com/gtnhrts/rts/core/diag/Redactor.java`（`SENSITIVE_WORDS` L27、`REMOVED_FIELDS` L29、`redactFields` L32–60；关键行：L47 `normalized = key.toLowerCase().replace("-", "")`，L49 仅对 `last`/整 key 做精确集合匹配，L53 对 `normalized.split("[._]")` 逐段匹配 `SENSITIVE_WORDS`，L60 对非敏感值只按 URL/IP/路径等模式遮）。
- **触发**：`LogService`/`DiagnosticService`/`DiagnosticExporter` 都调用 `redactor.redactFields`。`Redactor.KEY` 接受点分/小写/下划线键名；键名如 `player.name`、`player_name`、`chat.content`、`chat_message`、`seed.words`、`seed_words`、`api_key`、`coords_x`、`server_name` 不满足 `REMOVED_FIELDS` 的精确匹配；`api_key` 在按 `[._]` 分段后没有单段等于 `apikey`，也不触发后续 `normalized.contains("apikey")`。值若是普通文本，`redactValue` 不命中 URL/IP/路径规则，原样返回。`hostname`/`server_name` 的纯主机名值同理。
- **探针实测（本机临时 test，非本包提交）**：输入合成值（非真实玩家数据）`player.name=PrivatePlayerValue`、`player_name=PrivatePlayerValue2`、`chat.content=PrivateChatContent`、`chat_message=PrivateChatMessage`、`seed.words=PrivateSeedWords`、`seed_words=PrivateSeedWords2`、`api_key=PrivateApiKeyValue`、`coords_x=PrivateCoordX2`、`server_name=mc.private.example`、`hostname=mc.private.example`、`apikey=***`；输出保留所有合成敏感值（`apikey` 才变 `***`，`coords.x`/精确 `player` 等因 last 段/精确匹配被移除）。证据输出模式：`PROBE_REDACTOR={player.name=PrivatePlayerValue, ..., api_key=PrivateApiKeyValue, ...}`。
- **最小合成输入/实际输出/契约期望**：
  - 输入（仅合成，无真实密钥/地址/玩家）：`{"player.name":"PrivatePlayerValue","player_name":"PrivatePlayerValue2","chat.content":"PrivateChatContent","chat_message":"PrivateChatMessage","seed.words":"PrivateSeedWords","seed_words":"PrivateSeedWords2","api_key":"PrivateApiKeyValue","coords_x":"PrivateCoordX2","server_name":"mc.private.example","hostname":"mc.private.example"}`。
  - 实际输出：上述键值均原样保留（仅 `apikey` 及精确 `player/chat/seed/coords/x/y/z/...` 被遮/删）；`Redactor.KEY` 还直接丢弃大驼峰/非法字符键。
  - 契约期望（C08 §4“日志/导出只出哈希/代词，绝不记 API key/token/prompt/聊天原文/原始参数”；P150 §4/§7 #9“无 token/地址/种子/聊天/精确坐标；可预览”）：这些语义上属于聊天/种子/玩家/密钥/主机名的键值应被移除或遮罩；当前仅对精确键和少数字面值模式生效，未达语义保证。
- **影响**：若未来/任意诊断生产者在 diagnostics/log/export 使用这些常见复合/下划线键名，玩家名、聊天片段、种子、服务器/纯主机名、API key 会进入本地日志或用户导出 zip，违反 C08/C07 的日志/导出脱敏。**当前仓库生产者扫描**未找到实际把这些复合键写入 `DiagnosticEvent.fields` 的路径（多为 `message_key`/`messageKey` 等；大驼峰键反而不满足 `Redactor.KEY` 会被丢弃），故定性为潜伏 Medium，而不是已证实玩家数据泄漏。
- **修复建议**：在 P010 修复包中统一 key 规范化（下划线/连字符/点分边界）；对 last 段和每段做包含/词元敏感判断（如 `api_key`→`apikey`、`player_*`/`seed_*`/`chat_*`/`coord*`）；对纯 hostname/IP/域名值做更严格模式；把本报告合成探针改为回归测试；避免只依赖 keys 名字而遗漏泛型 `value/detail` 的敏感值——若不能证明字段安全，应保守遮罩。保留 `TraceRedactor` 的更严格实现作参照。

### F-150-02 · Medium · BackupStore 目录/manifest 可逃逸备份根

- **位置**：`src/rtsCore/java/com/gtnhrts/rts/core/migrate/BackupStore.java`：`directory(String importId)` L51 直接 `backupsRoot.resolve(importId).normalize()`，无 `... || !startsWith(backupsRoot)` 检查、无 id 正则；`manifest(String importId)` L52–53 直接 `ops.readAllBytes(directory(importId).resolve("manifest.json"))`。作为对照，`backupSources` L19 对 importId 有正则、L23 对 base 有根检查，但 L29 对 source 路径仅 `sourceRoot.resolve(rel).normalize()`，未在 `readAllBytes` 前确认 `source.startsWith(sourceRoot)`；且 L28 只按 `startsWith("/")`/`contains("..")`/`contains("\\")` 过滤 rel，Windows 驱动器形如 `C:/...` 的相对字符串可绕过词法过滤（随后 L35 target 根检查会拒绝写入，但源文件可能已被读取用于哈希比较）。
- **探针实测**：临时目录建 `backups/` 与 `outside/manifest.json`，调用 `store.directory("../outside")` 返回 `<temp>/outside`，`store.manifest("../outside")` 返回 `{"outside":"read-outside-root"}`；`directory(...).startsWith(backupsRoot)` 为 `false`。该测试全部在 @TempDir，无真实私有数据。
- **影响**：如果未来 UI/导入恢复/诊断调用把用户/外部受影响的 `importId` 传给 `directory/manifest`，可读备份根外任意 `manifest.json`；`backupSources` 的 `C:/...` 相对快照可让进程读取源根外文件（至少作为存在性/哈希存在 oracle），实际写入仍被目标检查拦住。当前 `ImportFramework` 的 `backupSources` 使用 `dryRuns` 中已接受 decision 的 id；未发现直接把不可信字符串传给 `directory/manifest` 的现有调用，故 Medium（潜在路径边界缺陷）。
- **修复建议**：P143 修复包让 `directory`/`manifest` 共用 `importId` 白名单（`[A-Za-z0-9._-]{1,64}` 且禁止 `.`/`..`/分隔符）并验证 `normalized.startsWith(backupsRoot)`；`backupSources` 在读取任何源字节前验证 `source.startsWith(sourceRoot)`，拒绝 Windows 盘符/UNC/符号链接；补 @TempDir 回归（`../`、`C:/`、UNC、绝对路径）。

### F-150-03 · Medium · conditional risk（条件于主机/目录 ACL）· Windows 密钥文件无显式 600/DPAPI

- **位置**：`src/rtsCore/java/com/gtnhrts/rts/core/module/config/NioConfigFileOps.java` L103–116 `writeSecret`：try `Files.setPosixFilePermissions(parent,"rwx------")`/`setPosixFilePermissions(target,"rw-------")`，catch `UnsupportedOperationException` 后注释“Windows: rely on the current-user ACL inherited from the private data root.”然后直接 `writeAtomic`（无 `AclFileAttributeView` 设显式 DACL、无 DPAPI/Cipher 加密）。`FileSecretStore.DEFAULT_ROOT` 下密钥为 `.../secrets/<owner>/<key>.secret` 明文文件。C09/C08 要求 SecretStore 文件权限 600/DPAPI 可用；P150 §4 要“0600/DPAPI 可用”。
- **探针实测（Windows 本机）**：在 @TempDir 用真实 `FileSecretStore(new NioConfigFileOps(temp))` 写合成密钥后，`PosixFileAttributeView == null`；`AclFileAttributeView` 的继承 ACE 只有 owner 完全控制、SYSTEM、Administrators 及一个 capability SID（owner 名/机器名不写入本报告）。无 RTS 主动设置的 owner-only DACL，也无 DPAPI 密文（文件内容即明文合成值）。
- **实测环境与限制**：Windows 11 10.0 amd64；文件路径为 `<@TempDir>/config/config/gtnhrts/r2/secrets/ai/rts.ai.httpToken.secret`（临时目录，不是实际游戏目录）；未测真实游戏配置目录是否允许其他本地用户读取；Linux/POSIX 上 600 的代码路径未在 Linux 实跑；不把 Windows 继承 ACL 与 POSIX 600 等同。因此是存储保护缺口/条件风险，不是已证实跨用户泄露。
- **影响**：在常见用户目录/继承 ACL 受限时风险低；但若游戏目录/instance 位于共享目录且其 ACL 允许其他本地用户读取，`rts.ai.apiKey`/HTTP token 是可读明文。POSIX 上现有 600 设置可生效（未在 Linux 实跑，静态/探针仅 Windows）；Windows 目标平台无等价显式保障。**同用户恶意进程属 OS 边界不在此项**。
- **修复建议**：P009/P145 修复包在 Windows 使用 DPAPI（当前用户范围）加密 secret 或至少显式设置 file DACL 仅 owner/SYSTEM（拒绝 Users/Authenticated Users 继承，并测量/记录）；密钥文件目录同样限制；不要只依赖“文件系统会提供”；补 Windows ACL/DPAPI 回归及备份恢复流程。

### F-150-04 · Medium · residual risk / hardening建议（非违约漏洞；需接受或加固）· 同一 HTTP token 可自批写工具；审批身份/决定人未固化

- **位置**：`AiHttpServer.AuthGuard` 单一 token 保护所有路由（`AiHttpServer.handle` L90、`AiHttpBackend` approval 路由）；`AiHttpBackend.approve` L144–151 用同一 HTTP token 进入后调用 `machine.decide(requestId, decision, true, now)`（固定 `humanChannel=true`）并 `gateway.execute(...)`；`ToolRequestMachine.decide` L55–67 仅 boolean `humanChannel`；`ApprovalService.decide` L50–58 仅 boolean 授权，不保存 `decidedBy`；`AiHttpBackend.callRegistered` L87 / `callLegacy` L125–128 从 JSON `optionalString(obj,"playerId","local-player")`、`"sessionId","http-session"` 取身份写入 `ToolCallRequest/ApprovalBinding`，没有与认证玩家/会话校验。`ApprovalDecision` 仅有 APPROVED/DENIED，无 decider 字段。
- **分类/影响**：**C08 §4 行42–43 确实允许“同一 token 的显式 approval 入口”**；此项标为 residual risk/hardening建议，**不当作违约漏洞或已证实提权**，不建议擅改 P132 合同。但同一 bearer token 的持有者（外部自动化/拿到 token 的本机进程/若模型被赋予调用 HTTP 的能力）可先 `/tools/call` 创建 PENDING，再自己 POST `/approvals/{id}` 并执行，不需要第二个独立因素/独立界面；`playerId`/`sessionId` 也可自报，审计无法证明谁批准。它不是未鉴权绕过（仍需强 token），但“human-only 审批”在当前 HTTP-only 部署不能作为独立人类证明。
- **修复建议/接受**：P130/P132 修复包记录 `decidedBy`/认证来源和不可伪造 session/player 绑定；将 approval 路由与 tool-call 凭据分离（或要求本地 UI 确认/一次性挑战），并增审计展示。若 2.0 由可信唯一本地用户持有 token 且发布文档明确“同一 token 是控制者、可自批”，需总控/发布接受人书面接受为残余风险（当前无人接受，故未关闭）。

### F-150-05 · Medium · confirmed evidence（audit completeness gap）· HTTP 审计缺 tool/risk/参数哈希，route 非真实路径，且工具名格式不兼容

- **位置**：`AiHttpBackend.audit` L167–170：`new HttpAudit.Entry(requestId, "/api/v1/" + route.toLowerCase(), null, ToolRisk.CONTROL, status, code, 0, null)`；所有 route 的 tool/argsHash 恒 null、risk 恒 CONTROL、duration 恒 0、route 是枚举名（如 CALL→`/api/v1/call`、APPROVAL→`/api/v1/approval`、LEGACY_TOOL→`/api/v1/legacy_tool`，与真实 `/api/v1/tools/call`、`/api/v1/approvals/{id}`、`/tool/{name}` 不一致）；`HttpAudit` 是 `ArrayDeque` 内存 ring（默认容量1024，无可配置持久化/导出），`HttpAudit.Entry.tool` 正则 L12 `[a-z][a-z0-9_]{1,47}` 不接受注册工具名 `ai.write`（点号），只接受下划线旧名。C08 §4 行47要求每回合/工具/审批有 IDs/tool/risk/结果码/哈希；P132 交接也承认“仅元数据 ring 且无参数哈希/展示”。
- **影响**：事故调查/审计不能从审计记录还原具体工具、风险、参数哈希或真实路由；审批/写动作与普通请求无法从 metadata 区分；审计易被错误解读（所有条目 risk=CONTROL）。不直接提升权限，但削弱追责和入侵检测。
- **修复建议**：P132 修复包从已解析 `AiToolSpec`/legacy mapping 记录真实 tool、risk、argsHash/planHash（只是哈希）、真实 route、duration、approvalId/requestId；Entry.tool 允许注册名点号（或存规范化 id）并校验；把审计带出为可配置诊断事件/持久化（至少不只内存 ring）；补本报告的探针测试。

### F-150-06 · Low · token 强度启发式与失败鉴权无限流

- **位置/证据**：`AuthGuard.isStrongToken` L13–16 仅 `length>=20` + `trim` 相等 + `distinct chars>=8`。本机探针：`isStrongToken("12345678abcdefghijkl")==true`、`isStrongToken("password1234567890abcd")==true`、`isStrongToken("abcdefghijklmnopqrstuvwxyz123456")==true`；没有熵/字典/生成来源校验。`AiHttpServer.handle` L90 auth 在 L91 `limiter.tryAcquire` 之前，失败 401 直接抛出，绕过限流；`AiHttpSecurityTest.rateLimit...` 记录该行为（仅验证 401 不成为 200）。C08要求 token ≥128-bit 随机、失败/错误统一；256-bit 随机可满足但用户可配置/迁移低熵值。
- **影响**：在线猜测 loopback token 成功概率取决于实际用户 token；失败尝试无速率限制，便于本机恶意进程高速猜（仍需网络/loopback端口可达）。无活跃泄露路径；定 Low。修复建议：生成器强制 CSPRNG 高熵、按不可猜测格式/长度校验（或对已配置弱值拒启动/提示轮换）；认证失败也在宽松独立 bucket 限额；保留常量时间比较与 401 统一。

### F-150-07 · Low · Host 端口范围未校验

- **位置/证据**：`AiHttpServer.validHost` L137–140 正则 `(127\.0\.0\.1|localhost)(:[0-9]{1,5})?` / `\[::1\](:[0-9]{1,5})?` 只限主机名和数字位数，不检查端口 1–65535；本包探针提交前测试观察 `Host: 127.0.0.1:99999` 对 `/api/v1/health` 返回 200（后把该断言从提交测试移除）。实际 bind 由 `HttpServer.create` 指定端口，Host 头不改变目标；`127.0.0.1.evil...`/`0.0.0.0` 等仍 403。影响仅输入校验/日志噪声；修复建议解析端口范围并拒绝非法，顺手拒绝前导零。

### F-150-08 · Low · start 失败路径线程池泄漏

- **位置**：`AiHttpServer.start` L50–61：`pool` 在 L51 创建、L54 setExecutor、L56 `backend.onServerStarted()` 等；catch L59–61 仅 `candidate.stop(0)`、诊断、返回 false，**未调用 `pool.shutdownNow()`**。如果自定义 backend 的 `onServerStarted` 抛 RuntimeException（或 setExecutor/start 之后抛），线程池未被引用/关闭；线程是 daemon，不阻止进程退出但会成为泄漏。默认 `new AiHttpServer(...)` backend 为 null 不走此路径；生产 backend 若 `machine.setModuleEnabled(true)` 正常不抛。修复建议：catch 中 `if (pool != null) pool.shutdownNow()` 并测试失败启动后无 AI 线程泄漏。

### F-150-09 · Low · SourceScanner 截断选择依赖文件系统枚举顺序

- **位置**：`SourceScanner.scan` L38–56 先 `walk`，L56 才 `files.sort(relativePath)`；`walk` L64 循环 `ops.list(directory)` 未排序，L80–83 一旦 `files.size()>=maxFiles` 添加 warning 后 return。探针/本包测试以 `maxFiles=1` 扫描含 `a.txt`,`b.txt` 的临时目录，实际保留 `b.txt`（不是按名最小的 a）；同一目录在不同 OS/文件系统可能保留不同子集。影响导入清单/诊断可重复性，不是路径逃逸；修复建议每层 `list` 排序后遍历并在 cap 处确定性选取。

### F-150-10 · Low · 导出缺少用户预览/删除 API

- **位置**：`DiagnosticExportService` 接口仅 `ExportResult export(Path targetZip)`；`DiagnosticExporter` 校验 `.zip`/不覆盖已有/不在 dataRoot 内后直接写 zip；无 preview 文案/预览生成/删除导出文件方法；UI/消费端未在该基线找到。P150 §4/§7 期望“用户可见预览；导出可删除”。已有测试证明导出内容重脱敏但不证明 UI 预览/删除。修复建议：P010/P133 接线层提供只读预览（脱敏摘要/清单）与显式删除已导出文件操作，并补用户可见性测试/文档；不要把本包静态 exporter 当完整交互验收。

### F-150-11 · Low · AiCoreConfig token 配置键与 HTTP server 不一致

- **位置**：`AiCoreConfig.java` L26 `config.secretConfigured("rts.ai.token")`（P130 settings `localTokenConfigured`）；`AiHttpServer.java` L19 `TOKEN_KEY="rts.ai.httpToken"`；`AiHttpServer.start` L47 用 `readToken()` 读 `rts.ai.httpToken`。实际启动时弱/缺 token 仍被 `isStrongToken` 拒（fail-closed），但设置/状态 UI 可能显示 `localTokenConfigured=true` 而 HTTP token 未配置（或反之）。修复建议：P130/P132 明确两键（若兼容旧键则迁移/汇总并只读掩码），状态提示以 HTTP 实际 key 为准。

### F-150-12 · Low · unreachable legacy（待 P149 清理核实）· 旧 AI 源仍残留在工作树，未从活跃入口调用

- **活跃入口/引用链证据**：`GtnhRtsMod.java` L18–24 `@Mod` 入口；L32 注释“old proxies are intentionally never initialized”；L35–52 的 preInit/init/postInit 仅调用 `R2Boot.start/init/postInit`（L39/L45/L51），imports 仅 `R2Boot/R2Runtime` 等 R2，不引用 `ClientProxy/AiAgentController/AiLocalApiServer`。全仓 `new ClientProxy`/`extends ClientProxy`/`ClientProxy.get` 仅旧 `ClientProxy` 自声明（`ClientProxy.java` L25），无活跃 R2 引用；旧 `ClientProxy.postInit` L74–80 的 `AiAgentController` 调用链不在 `GtnhRtsMod` 可达路径。`R2Runtime`/`R2Boot` 无 `new AiHttpServer/new AiHttpBackend`，新 AI 也未接线（not verified）。以上为静态引用检查，不是运行时插桩证明；P149 需证实最终 JAR 不含这些旧类。
- **残留危险代码**：`ClientProxy.java` L74–80 `postInit` 调 `AiAgentController.get().startLocalServerIfEnabled()`；`RtsConfig.java` L61/67/69 默认 `aiApiEnabled=true`、`aiLocalServerEnabled=true`、`aiLocalServerToken=""`；`AiLocalApiServer.java` L47–50 绑定 127.0.0.1 但若被调用可空 token 匿名；L203–205 CORS `*`；L145–165 `GET /api/v1/tool/<name>` 与其他路径把工具名直接交旧 backend 执行（未经过 P130 审批/取消/限流）；另有旧 `AiAgentController` 日志含 auth boolean/旧 provider key 逻辑。它们有真实旧风险，但当前 `@Mod` 不加载旧 proxy/AI，所以**不是当前活跃可利用高危**；但是源仍在、可能编译进旧主源 JAR；未来任何恢复旧入口/反射/测试误用都会复活。
- **建议**：P149 打包白名单显式排除旧 `com.gtnhrts.ai.*`/旧 proxy/旧 AI 资源；由旧源 owner 在后续清理或改为明确禁用；发布验证检查 JAR 无旧 `AiLocalApiServer`/`AiAgentController`/`AiHttp` 冲突类（本包未打包/未读取 JAR 内容，无法签核实际包）。不要通过 P150 直接删旧源（越写集）。

## 3. INFO / 合同冲突与未覆盖项

### F-150-13（INFO/合同）CONTROL 是否必须审批：C08 与 P150 摘要不一致

- C08 §4 行42 冻结：“`CONTROL`（仅停/暂停/停止）不审批但审计；`READ_ONLY` 不审批。”；但 P150 §4 表首行写“写/破坏性/控制类必须审批”。实现 `ToolRisk.requiresApproval()` 仅 `MUTATING || DESTRUCTIVE`；`AiHttpBackend.dispatchTool` L93 对 MUTATING/DESTRUCTIVE 要审批，CONTROL（如 legacy `stop_all`）走无审批 gateway。`LegacyToolRoutes` 有 1 个 CONTROL+controlOnly，GET 禁止但 POST 经 registry ai.control 执行。**判定**：实现符合冻结 C08，不按“违规代码”处罚；P150 的检查表摘要与 C08 冲突，给发布审计造成歧义。建议总控裁决：保留 C08（明确 CONTROL 是停机/只降能力动作，不审批但必须审计）并修订 P150/总控检查表措辞；若要求 CONTROL 也审批，需改 C08/ToolRisk/审批状态机并新开修复包，不得 P150 直接改。另当前 HTTP audit 的 CONTROL 条目又缺 tool/argsHash（F-150-05），使“审计”也不充分。残留操作风险：持有 token 的调用方可无额外确认 stop_all（按 C08 允许）；发布文档应披露。
- **分类**：contract conflict / 设计风险，待总控/契约 owner 裁决；P132 已按 C08+总控 caveat 合入，本审计不擅改、不将其当作已证实可利用提权或高危。

### F-150-14（INFO/范围）不可签核/未审计对象

- **P148 更新（b0aee6ab 审计快照；后续落盘状态见文首后记）**：基线无 update 实现/包说明仅未来；`UpdateUrlSecurityTest` 只证明当前无 updater/自动下载/进程执行、provider URL 规则和 package.ps1 无联网/杀进程/安装；不能证明未来更新清单、签名、SHA、版本匹配或自动更新安全。后续 P148 已合入 `48feb6d1`，但未真实发布/上传/回测，原“不能安全签核”结论保持。
- **P149 打包/安装（b0aee6ab 审计快照；后续落盘状态见文首后记）**：审计时未落盘；本包未打正式 JAR/未安装（按 AGENTS 仅用户明确打包才执行）。当时无法检查 JAR 白名单、密钥/测试/旧类、实际 SHA 核对/安装脚本；`package.ps1` 当时只构建+检查 `mcmod.info`+原子写 VERSION，无下载/kill/mods 安装。后续 P149 已合入 `27564388`（脚本/文档/静态+AST/参数/mock 自测已落盘；未真实打包/安装/回退），F-150-12 旧源已由 P146 `468df34e` 清理但真实 JAR 尚未打包核实。
- **真实集成**：新 AI 组件未由 R2 启动实例化、P133 UI/真实 P015 CommandBus/P018 TaskService/TaskDriver/Forge主线程/ServiceRegistry 未接（P132 交接已披露）；`AiHttpCommandTaskAdapter` 仅 fake 命令/任务接口测试；CHAT 同步桥无客户端断开取消传播；无实机/真实 LLM/真实网络/TLS/代理测试。本报告只对这些组件的代码和嵌入式回环服务器负责，不声称“实机已安全”。
- **第三方/团队/服务端**：不审计 GT/AE2/LP/MM 自身；不审计团队/服务端/D01–D07（已延期）；只确认 R2 源无团队/服务端协议/网络预埋（静态，不是形式证明）。

## 4. 最终基线、复跑与修复验证要求

- 最终对齐基线：本地/远端 `rewrite-v2 @ b0aee6ab`（含初始 `439faf6f` 之后至 `59445942`/`02a84cbd` 及后续 P058/P035/P088/P101 合并；`439faf6f..b0aee6ab` 对 P150 写集无改）。最终完整源 `r2Check --no-daemon --offline`：BUILD SUCCESSFUL **2m1s**，`rtsPureTest` **231 类/985** + `r2Test` **147 类/648** = **1633 PASSED / 0 FAILED**；其中 P150 6 类 26/0（基文本体 b0aee6ab 不含 P150 为 1607/0）。旧基线 439faf6f 的 1485/0 与旧提交 19941eef 已被最终基线/新提交取代；最终提交见回执/git log。

1. 每个修复包只改自己的实现/构建归属，P150/其他包不代改；修复提交须给本报告 ID、变更文件、补/改测试命令与 UTC/本地时间。
2. 每个修复包自验后由 P150/总控复审：替换本报告对应状态为“已修/已验证”，保留原证据；不接受仅改报告/测试跳过。
3. 发布前必须把 F-01..F-05 全部关闭或有权限的发布接受人书面接受（写明 ID、理由、到期条件、接受人），并完成 F-14 未覆盖项；详见 `release-signoff.md`。
4. 本包绿灯 26 个用例仅证明“已验证安全不变量”，不是“已无漏洞”；任何修复后应重跑 `com.gtnhrts.rts.security.*` 与全树 `r2Check`。
