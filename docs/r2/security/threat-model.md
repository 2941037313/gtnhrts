# P150 · AI、本地接口与数据隐私安全威胁模型

- 审计对象：**初始工作基线 `rewrite-v2 @ 439faf6f`；终验对齐最新 `rewrite-v2 @ b0aee6ab`**（本地/远端 `origin/rewrite-v2` 同 tip；其祖先已包含总控18:15提示的 `59445942`/`02a84cbd` 及后续 P058/P035/P088/P101 合入）。本报告的最终基线、测试计数以 **b0aee6ab** 为准；`439faf6f..b0aee6ab` 未改 P150 写集（`docs/r2/security` 与 `src/test/java/com/gtnhrts/rts/security` 无主线改动），rebase 无冲突。
- 方法：静态读码（C08/C09/C10、P010/P009/P130/P131/P132/P143/P145 实际实现）+ 本机嵌入式回环 HTTP/JUnit 26 用例 + 临时目录/本地探针；**不访问公网、不调用真实 LLM、不启动真实游戏、不执行安装/打包、不做渗透或真实公网攻击**。
- 结论强度：本文件是风险分析，不是“已证明绝对安全”。`docs/r2/security/findings.md` 列未修复问题；`release-signoff.md` 是建议，不是总控的发布批准。

## 1. 资产与安全目标

| 资产 | 目标 | 主要实现/入口 |
|---|---|---|
| 真人世界的存档、方块、背包与机器 | AI 不能绕过审批/权限直接执行；中止不产半成品/缺料 | P130 状态机/审批/Gateway；`AiHttpBackend` |
| 审批决定 | 写/破坏性动作逐字段绑定参数，单次消费，过期/重放/篡改拒绝 | `ApprovalService`、`ToolRequestMachine`、`ToolGateway` |
| 本地 HTTP 控制面 | 默认关、仅 loopback、强 token、无 CORS、GET 只读、有限流/大小/路径校验 | `AiHttpServer`、`AuthGuard`、`RouteTable`、`BodyReader`、`RateLimiter` |
| 取消/提交边界 | 未提交可取消；已提交只核对，不新发命令、不伪报取消 | `CancelService`、`ToolRequestMachine`、`AiHttpCommandTaskAdapter` |
| API key、HTTP token | 只在 SecretStore；不进 cfg/日志/导出/错误；同用户恶意读内存属 OS 边界 | `FileSecretStore`、`NioConfigFileOps`、`AuthGuard`、`AiCoreConfig` |
| 聊天、种子、坐标、玩家/服务器信息 | 日志/诊断/导出/跟踪字段脱敏；用户可见预览；导出可删除 | `Redactor`、`TraceRedactor`、`DiagnosticExporter` |
| 外部 provider 通信 | 只向用户显式配置的 HTTPS/loopback 发送；不自动重定向/打开链接/执行返回文本 | `ProviderConfig`、`OpenAiCompatibleClient`、`JdkProviderTransport` |
| 旧数据/导入/备份 | 路径不逃逸源根/备份根；zip slip/炸弹/符号链接拒绝；备份可验证、不覆盖源 | `SourceScanner`、`BackupStore`、`NioConfigFileOps`、`ZipSafety` |
| 更新/安装/发布包 | URL HTTPS、哈希/版本核对、不自动下载执行、不杀进程、JAR 白名单 | **P148/P149 未在本次基线落盘**，本快照无更新/安装实现可审 |
| 团队/服务端 | 2.0 不实现/不预埋其协议或网络通道 | 静态扫描 R2 源；仅找到 AI provider 出站与本地 HTTP 服务 |

## 2. 信任边界与攻击者

```text
 [恶意网页/浏览器] --HTTP(127.0.0.1)--> [AiHttpServer] --token/Origin/Host/限流--> [AiHttpBackend]
 [本机其它用户/进程] --读配置文件/日志/备份/本地端口--> [SecretStore/数据根/诊断环/导出 zip]
 [局域网/代理/外部 LLM] <--HTTPS(仅用户配置)--> [OpenAiCompatibleClient] -> 返回文本/工具候选（不可信输入）
 [提示注入/恶意工具参数/审批重放] --> [ToolRequestMachine/ApprovalService/ToolGateway] --> 真实执行器（本包不实现/未接线）
 [恶意导入/蓝图 zip/gzip] --> [SourceScanner/BackupStore/ZipSafety] --> 临时目录/备份根
 [发布/更新供应链] --> P148/P149（尚未实现，未审）
```

- **信任**：持有正确 HTTP bearer token 的调用者是本地控制者；操作系统对当前用户的隔离；用户显式配置外部 provider 并接受把请求内容发给该 provider；总控/未来的真实 UI 负责最终人工确认。**不信任**：模型输出、provider 返回、HTTP 请求体/路径/头、导入者给的相对路径、归档条目名、旧配置/旧 AI 遗留文件、他人可读的文件系统 ACL。
- **不在内**：同一登录用户的恶意进程可读同用户文件/内存（C08 明示 OS 边界）；第三方 GT/AE2/LP/MM 模组自身；真实多人服务端/团队协作（延期，不审计/不设计/不预埋）；浏览器实际运行环境；真实公网渗透结果。

## 3. 威胁场景与现状（摘要）

| ID | 威胁/入口 | 期望控制 | 证据/现状 | 残余/发现 |
|---|---|---|---|---|
| T1 | 默认启动即开放控制端口/线程/provider | 默认关，未启用不 bind/建线程/加载 provider | `AiHttpServer.start` 先查 `apiEnabled/httpEnabled/token`，通过后才 `HttpServer.create`/建线程池；`AiHttpSecurityTest.defaultOffWeakOrUnavailableTokenNeverBindOrExposePort` 断言这些失败返回 false/running=false/port=-1（不依赖脆弱的全局线程计数） | 新 AI 组件也未被 `GtnhRtsMod/R2Runtime` 实例化；整体未接线（覆盖面限制）；启动中途异常线程池见 F-150-08 |
| T2 | 本机网页跨站请求/读响应 | 只 loopback；无 `Access-Control-Allow-*`；Origin 一律拒；OPTIONS 拒绝 | `AiHttpServer.handle` 先 Origin/OPTIONS/Host；`AiHttpSecurityTest.browserOriginOptions...`（403、无 CORS、backend 0 调用） | JSON API 无浏览器同源用途；未发现 CORS `*` 在新服务器 |
| T3 | DNS rebinding/伪造 Host | Host 仅 127.0.0.1/localhost/[::1]（可带端口） | `validHost` 正则；测试普通/畸形 Host 403 | 端口语法 00000–99999 未校范围，仍仅 loopback 主机；F-150-07 |
| T4 | 无/错/弱 token、暴力猜、时序 | 缺/错/短/弱 401/不启动；常量时间；不放日志 | `AuthGuard` SHA-256+`MessageDigest.isEqual`；`AiHttpSecurityTest` 401 统一、轮换、双凭据冲突拒绝 | token 强度仅长度≥20+≥8 distinct；先鉴权后限流，失败请求无限速；F-150-06 |
| T5 | GET/旧路径写副作用 | GET 不触发写；写仅 POST；旧写 GET 405 | `RouteTable` 方法白名单、`isWrite`；`LegacyToolRoutes.getAllowed`；测试 405 且 backend 0 调用 | 新路由表与旧工具映射按静态表；旧 `src/main` 死代码中 GET 写风险仍存（不可达，F-150-12） |
| T6 | 参数篡改、越权写/破坏动作 | MUTATING/DESTRUCTIVE 需新审批；绑定 target/quantity/scope/planHash/argsHash；一次使用 | `ApprovalService.bind/consume`；`AiApprovalSecurityTest` 9 类字段/哈希变异、错误审批 ID、过期、重放全部不执行；`AiCancelSecurityTest` 取消后不执行 | 同一 token 可请求并调用 approval；`decidedBy` 未记录；`playerId/sessionId` 请求方自报（F-150-04）；HTTP 审计缺字段（F-150-05） |
| T7 | 取消竞态/迟到批准/重复执行 | 未提交 CANCELLED；EXECUTING 仅 flag/核对；终态不复活 | `ToolRequestMachine.cancelInternal/setModuleEnabled`；`AiCancelSecurityTest` 3 组场景 | 实际 TaskDriver/CommandBus 执行器未接线；P132 单测为 fake，未真实并发压测 |
| T8 | 提示注入/恶意工具参数/超限 | 工具名/参数 schema、枚举/上限、只经 Gateway；模型只产候选 `CANDIDATE` | `LegacyToolRoutes.Schema`、`AiHttpBackend.stringMap/quantity`、`BodyReader`；`AiHttpSecurityTest` 深 JSON/超长串/超大 body 413；`AiApproval...` 绑参数 | 由 AI UI/会话接线与真实 gateway 的所有权限制继续验证；新 AI chat 只有单轮候选，未接工具自动执行 |
| T9 | provider key 外泄/SSRF/重定向/自动执行 | URL 只 HTTPS 或 loopback；不跟随重定向；错误只 messageKey；响应大小/超时/只读重试上限 | `ProviderConfig.validateUrl`；`UpdateUrlSecurityTest` 3 类 URL/静态扫描；`OpenAiCompatibleClient` 重试最多2、不是所有错误重试 | 自定义 `ProviderTransport`/真实 socket 超时取消非抢占；P132 明示 HTTP 断连取消未传播；未联网实测 |
| T10 | 日志/导出/存储泄露 token、聊天、种子、坐标、玩家 | Redactor/TraceRedactor/导出重脱敏；AiStore 只存哈希/opaque ref；审计仅元数据 | `Redactor` 精确键、`AiStore` 投影、`HttpAudit` 边界测试；`LogRedactionTest` | `Redactor` 对点分/下划线复合键和纯主机名值疑似泄漏；`HttpAudit` 记录缺字段；导出无 preview/delete API（F-150-01/05/10） |
| T11 | 本机其他用户读密钥/日志 | 密钥只在 SecretStore，权限 600/DPAPI 可用 | `FileSecretStore` + `NioConfigFileOps.writeSecret` 尝试 POSIX；Windows 忽略 `UnsupportedOperationException`；探针显示仅继承目录 ACL，无显式 owner-only DACL/DPAPI | F-150-03（条件于数据目录 ACL 的中危）；同用户恶意进程不在防御范围 |
| T12 | 导入路径逃逸/符号链接/zip slip/压缩炸弹/超大 | 规范化+根前缀；符号链接跳过/拒绝；zip 条目白名单、大小/比例/数量/嵌套限制 | `SourceScanner.read/scan`；`NioConfigFileOps.resolve`；`ZipSafety.extractSinglePayload/gunzip`；`ImportPathSecurityTest` 覆盖 | `BackupStore.directory/manifest` 未校验 importId 可读根外 manifest；`backupSources` 源路径未先检查根前缀（F-150-02）；`SourceScanner` 截断选择依赖枚举序（F-150-09） |
| T13 | 更新/安装供应链 | URL HTTPS、SHA/版本、不自动执行、安装仅显式、SHA 核对、不杀进程 | 本快照**无 P148/P149 代码**；`package.ps1` 只构建+检查 mcmod.info 版本+原子写 VERSION，无安装/下载；`UpdateUrlSecurityTest` 静态无 updater/下载/进程执行 + 脚本无 kill/install | 不能签核未来更新/安装/JAR；需 P148/P149 落盘后补审，当前 `release-signoff` 标为未覆盖 |
| T14 | 包内旧 AI 外部 relay/团队服务端预埋 | 旧 AI relay 删除/无调用；无团队/服务端协议 | 活跃 `GtnhRtsMod` 只调 `R2Boot`；`ClientProxy` 等旧 AI 类无活跃引用；R2 源静态只发现 provider 客户端和本地服务器，无团队/服务端出站 | 旧源码/JAR 残留可能被 P149 带入（F-150-12 低危/打包项）；旧默认 on/空 token/CORS*/GET 写仍是真实危险代码，只是非活跃入口 |

## 4. 已确认的边界（本次正向验证）

1. **新 HTTP 服务器**：默认关/弱 token/缺 token/SecretStore 异常不 bind、`running=false/port=-1`；这些 guard 在 `HttpServer.create` 与线程池创建之前（故不进入池创建；合法强 token 才继续）；丢/错/大小写/双凭据冲突 401，rotating token 旧值立即失效；Origin/OPTIONS/Host 伪造被拒且不触 backend；所有响应无 `Access-Control-*`；GET 写路径及旧写/控制 GET 405；POST 必须 JSON，64KiB 硬上限、深度、字符串大小超限 413；health 为匿名最小 `{ok:true}`，外层 Origin/Host 仍拦截；限流 429 不拦 health。
2. **审批/取消**：MUTATING/DESTRUCTIVE 必须先 PENDING，只有显式真 `humanChannel` 决定才能 APPROVED，批准本身不执行；`ToolGateway.execute` 单次消费，任何绑定变化/过期/重放/错 approvalId 均拒绝且不消耗原审批；取消 PENDING/APPROVED 直接 CANCELLED 且迟到批准不执行；EXECUTING 只标 cancelRequested、保持诚实状态，模块停用→UNCERTAIN，终态不复活，未产生新 fake 命令。
3. **脱敏/存储**：精确 `token/password/授权/api key` 值和精确 `player/chat/seed/coords` 键被遮/移除；`AiStore` 不保存原始 args/plan/target，只保存 canonical hash 与 `ref-` opaque；`HttpAudit` 只接受受限元数据且 report 不含 argsHash/body。**注意 F-150-01 的复合键缺口。**
4. **导入/归档**：`SourceScanner.read` 拒绝 `..`/绝对路径/符号链接/根目录/空；扫描跳过符号链接并限制文件数/单文件大小；`BackupStore.backupSources` 拒绝非法 importId、跳过 `..`/绝对/反斜杠相对路径、校验源哈希不覆写；`NioConfigFileOps` 拒绝根外路径；`ZipSafety` 拒绝 traversal/绝对/控制字符/多 payload/嵌套 zip/条目数/未压缩大小/压缩炸弹，正常 `.json` zip 与 gzip 正常返回。
5. **网络/依赖**：R2 源静态只发现 `JdkProviderTransport` 使用 `HttpClient`（`Redirect.NEVER`）；`ProviderConfig` 强制 HTTPS 或精确 loopback，拒 userinfo/fragment/非法端口/明文远程；R2 源无 ProcessBuilder/Runtime.exec/taskkill/下载器；依赖无 Netty/OkHttp/BouncyCastle 新增，Gson 锁定 2.2.4 兼容。`package.ps1` 无联网/下载/杀进程/向 mods 安装路径，但这不是对实际安装产物的认证。

## 5. 残余风险与接受边界

- **同用户/内存**：同用户的恶意进程可读 SecretStore/日志/内存；非本包能防；C08 接受为 OS 边界。
- **外部 provider**：用户显式开启并配置后，聊天/工具候选内容会发给该 provider；错误/重定向/超时/响应上限有代码控制，但不能保证第三方不留存/不滥用；未做真实联网/TLS 验证。
- **AI 尚未接入**：新 `AiHttpServer/AiHttpBackend/AiCoreConfig` 未由 `GtnhRtsMod/R2Boot/R2Runtime` 实例化；审计是源码/嵌入式真实回环 HTTP 安全属性测试，不是实机启用验收。旧 `ClientProxy` 旧 AI 源不在活跃入口，但仍在工作树/JAR 风险面（P149 需白名单排除）。
- **未实现/未审**：P133 UI、P141/P143–P149 的完整端到端接线、真实更新/安装/发布 JAR、真实 CommandBus/TaskService/主线程执行、多人团队/服务端。P148/P149 未在基线，不能给出更新/打包安全认证。
- **安全声明**：未发现活跃的高危可利用问题不等于已证明安全；每个未修复项见 findings，发布条件见 signoff。
