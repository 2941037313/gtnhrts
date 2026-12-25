# P150 · 安全审计检查表（最终基线 b0aee6ab；初始 439faf6f）

状态说明：**PASS(测试)** = 本包或既有测试实际通过；**PASS(静态)** = 静态读码/扫描覆盖，未做运行面证明；**PARTIAL** = 有保护但有缺口/未接线；**GAP** = 已发现缺口/条件风险/残余（类别见 `findings.md`：confirmed evidence / conditional risk / contract conflict / unreachable legacy / not verified）；**N/A(未落盘)** = 对象/包不在基线，不能签核；**INFO** = 观察/合同说明，不是已修缺陷。没有“绝对安全/已渗透”结论。最终基线 b0aee6ab（初始 439faf6f；相对 b0aee6ab 的基线不含本包 P150 26 用例时为 1607/0；本包提交后 1633/0）。

## 1. C08/P150 §4 范围逐项

| 面 | 检查项 | 结果 | 证据 |
|---|---|---|---|
| AI 默认 | 新 HTTP 默认关闭；未启用/弱 token/SecretStore 异常不 bind/不暴露端口；guard 成功前不进入 `HttpServer.create`/线程池创建 | PASS(测试+静态) | `AiHttpServer.start` L46–50 guard 在 `HttpServer.create`/L51 池之前；`AiHttpSecurityTest.defaultOffWeakOrUnavailableTokenNeverBindOrExposePort` 断言 false/running=false/port=-1（不再用易受其他测试影响的全局线程计数） |
| AI 默认 | 新 AI 组件是否实际接入游戏启动 | INFO/未接线 | `GtnhRtsMod`只调 `R2Boot`；`R2Runtime/R2Boot`无 `new AiHttpServer/AiHttpBackend`；P132 交接明示未接真实模块/ServiceRegistry |
| 绑定 | 仅 `127.0.0.1`；无 0.0.0.0/LAN/UPnP | PASS(静态) | `AiHttpServer` `InetAddress.getByName("127.0.0.1")`；R2 无 UPnP/绑定配置；旧 `AiLocalApiServer` 也仅 127.0.0.1但为不可达遗留 |
| 鉴权 | token 必填；缺/错 401 统一；Bearer/X-API-Key；轮换失效；不回显 | PASS(测试) | `AuthGuard`；`AiHttpSecurityTest.onlyStrongBearerOrXApiKeyGetsPast401...` |
| 鉴权 | token 强度≥128-bit 随机、失败尝试限流 | GAP (Low 残余/加固) | `AuthGuard.isStrongToken` 仅长度/字符种类；`AiHttpServer.handle` 先 auth 后 `limiter.tryAcquire`；F-150-06；不是活跃未鉴权绕过 |
| CORS/CSRF | 无 `*`/无 CORS/Origin 一律拒、OPTIONS 拒、不信任浏览器 | PASS(测试) | `AiHttpServer.handle`；`AiHttpSecurityTest.browserOriginOptions...` |
| Host | 只 127.0.0.1/localhost/[::1]；非 loopback 403 | PASS(测试)+低缺口 | `validHost`；端口范围未校 F-150-07 |
| GET 不写 | 新读路由 GET only；POST-only 写路由 GET 405；旧写/控制 GET 405；只读旧 GET 可达 | PASS(测试) | `RouteTable`、`LegacyToolRoutes.getAllowed`；`AiHttpSecurityTest.getWriteRoutes...` |
| 工具审批 | MUTATING/DESTRUCTIVE 写/破坏需新审批；不执行 pending | PASS(测试) | `AiHttpBackend.dispatchTool`；`AiApprovalSecurityTest` 4/4 |
| 工具审批 | 参数变更新审批/旧审批不匹配；target/quantity/scope/planHash/argsHash/tool/player/session 全字段 | PASS(测试) | `ApprovalService.bind/consume`；`AiApprovalSecurityTest.everyBoundFieldMutation...`（9 类变异） |
| 工具审批 | 审批过期/重放/错审批 ID/拒绝；批准不等于执行 | PASS(测试) | `AiApprovalSecurityTest.writeAndDestroy...`、`expiredOrUnissued...` |
| 工具审批 | CONTROL 是否审批 | INFO/合同冲突/待契约裁决 | C08 §4 行42 明示 CONTROL 不审批但审计；P150 §4 摘要写“控制类必须审批”；P132 按 C08+总控caveat；不当作已证实提权/漏洞；F-150-13 |
| 工具审批 | 人类审批证明与身份/decidedBy | Residual hardening（非违约；Medium 风险） | C08 允许同 token 显式 approval；HTTP approval 只依赖同一 token、`playerId/sessionId` 请求方自报、`decidedBy` 未存储；F-150-04（加固/接受，不是破坏冻结合同缺陷） |
| 取消 | 只停未提交；已发送 EXECUTING 只核对；不新发命令、不伪报取消 | PASS(测试) | `CancelService`/`ToolRequestMachine`；`AiCancelSecurityTest` 3/3；`Gateway` fake 只记录命令数 |
| 取消 | 真实后台任务/HTTP 断连取消传播 | INFO/未覆盖 | P132 交接明示同步 chat 断连无取消传播；真实 TaskDriver 未接 |
| 旧 30 工具兼容 | 12 READ_ONLY + 17 写/破坏 + 1 CONTROL；schema/枚举/上限；旧 tool POST/GET 规则 | PASS(既有测试+静态) | P132 `AiHttpBackendTest`/`AiHttpPolicyTest`；`LegacyToolRoutes` 静态表；本包 `AiHttpSecurityTest` GET/405 复核 |
| 密钥 | 只 SecretStore；不进 cfg/日志/导出/语言/错误；不打印 token | PASS(测试/静态) | `FileSecretStore`；`AiHttpSecurityTest` 无 token echo；`LogRedactionTest`；`AiCoreConfig` 只读 secretConfigured |
| 密钥 | Windows 显式 600/DPAPI 或用户 ACL | conditional risk（中） | `NioConfigFileOps.writeSecret` 只尝试 POSIX，Windows catch 忽略；本机 Windows 11 探针 @TempDir 无 POSIX view、仅继承目录 ACE；条件于真实数据目录 ACL；F-150-03 |
| 密钥 | 配置读取 key 与实际 HTTP key 一致 | GAP (低) | `AiCoreConfig` 读 `rts.ai.token`，`AiHttpServer.TOKEN_KEY=rts.ai.httpToken`；F-150-11；实际服务器 fail-closed 不受影响 |
| 日志/导出 | 精确 token/地址/token 值/password/玩家/聊天/种子/坐标脱敏；导出重脱敏；大小上限 | PASS(测试) | `Redactor`、`DiagnosticExporter`；`LogRedactionTest.exact...`、`redactConfig...`；P010 既有测试 |
| 日志/导出 | 复合键/下划线敏感键不泄露 | conditional risk（中，潜在；非当前确认泄露） | `Redactor` 对 `player.name/player_name/chat.content/chat_message/seed.words/seed_words/api_key` 等未遮；本机探针合成输出；当前生产者扫描未发现实际用这些键；F-150-01 |
| 日志/导出 | 用户可见预览、导出可删除 | GAP (Low/未接线) | `DiagnosticExportService` 只有 `export(Path)`；无 preview/delete API/消费 UI；F-150-10 |
| AI 存储 | 只哈希/opaque target/状态，不保存原始 args/plan/prompt/result/token | PASS(测试/静态) | `AiStore.project`；`LogRedactionTest.aiStoreProjection...` |
| HTTP 审计 | 记录 request/tool/risk/argsHash/真实 route；可持久追溯 | audit completeness GAP (中) | `AiHttpBackend.audit` 恒 `tool=null, risk=CONTROL, argsHash=null`，route 抽象名；`HttpAudit` 内存 1024 ring、tool 正则拒 `ai.write`；F-150-05 |
| 网络 | AI/更新仅 HTTPS/loopback；重定向拒；超时/响应大小上限；不把返回当命令 | PASS(测试/静态，限已落盘 provider) | `ProviderConfig.validateUrl`、`JdkProviderTransport` `Redirect.NEVER`、`OpenAiCompatibleClient` 重试限制；`UpdateUrlSecurityTest` 3/3 |
| 网络 | 真实 socket/TLS/HTTP 断连取消/真实 LLM 实机 | INFO/未覆盖 | 未联网；`OpenAiCompatibleClient` 为 fake transport；P132/P131 caveat |
| 更新 | 更新清单 URL HTTPS、SHA256、版本匹配、不自动下载/执行 | N/A(未落盘) | 基线无 P148 updater；`UpdateUrlSecurityTest` 只证静态无 updater/进程执行/重定向，不证明未来更新安全 |
| 导入/备份 | SourceScanner 路径不逃逸源根；符号链接跳过；文件数/大小上限 | PASS(测试)+Low缺口 | `SourceScanner.read/scan`；`ImportPathSecurityTest.sourceScanner...`；截断选择顺序 F-150-09 |
| 导入/备份 | 备份 importId 合法、源/目标不越界、不覆盖源、源哈希校验 | PASS(测试)+GAP | `BackupStore.backupSources` 正测试；但 `directory()/manifest()` 未限根，`backupSources` 对源相对路径未先检查根前缀；F-150-02 |
| zip/gzip | traversal/绝对路径/控制字符/多 payload/嵌套 zip/条目数/大小/压缩炸弹 | PASS(测试) | `ZipSafety`；`ImportPathSecurityTest.zipSafety...` |
| 配置路径 | `NioConfigFileOps.writeAtomic/read` 根外拒绝 | PASS(测试) | `ImportPathSecurityTest.configFileOps...` |
| 打包/安装 | JAR 白名单无密钥/测试/旧类；安装显式不杀进程；SHA 核对 | N/A(未落盘/未打包) | 基线无 P149；未运行 `package.ps1`/未打正式包；`package.ps1` 静态仅构建+检查版本+写 VERSION，无安装/下载/杀进程；不能认证未来 JAR/安装 |
| 旧 AI | 外部 relay 已删除且无调用 | unreachable legacy（Low，待P149清理核实） | 活跃 `GtnhRtsMod` L32/L35–52 仅 R2Boot、无 `ClientProxy`；旧 `ClientProxy/AiAgentController/AiLocalApiServer` 源仍存且 `RtsConfig` 默认 on/空 token/CORS*/GET 写；不可达但可能随 JAR；F-150-12 |
| 团队/服务端 | 无团队服务端模块/协议/网络预埋；旧 relay 无调用 | PASS(静态，限基线) | R2 源仅 `JdkProviderTransport` 出站 + 本地 `HttpServer`；无 team/server 协议/出站；旧 AI 死代码不在活跃入口；静态非形式证明 |
| 依赖 | 无新增运行期库；Gson 2.2.4；禁 Netty/OkHttp/BouncyCastle | PASS(静态) | `dependencies.gradle`/`build.gradle.kts`/`gradle.properties` grep；无禁用库；Gson 2.2.4 兼容 |
| 构建/测试 | 本包不改实现/他包；最终主线对齐后全树测试/ArchUnit/语言/源守卫 | PASS(本次实际，最终b0aee6ab) | 见 `release-signoff.md`：最终 `r2Check --offline` BUILD SUCCESSFUL 2m1s，pure 231类/985 + r2Test 147类/648 = **1633 PASSED/0 FAILED**（P150 26/0 全包含）；基线1607/0 |

## 2. P150 §7 边界表（1–16）映射

| # | 边界 | 判定/证据 |
|---:|---|---|
| 1 | 默认启动无监听/线程/AI 加载 | PASS(测试+静态) 新 server 默认/弱token不 bind/port=-1；start 的 guard 在 create/pool 之前，失败 guard 不建池；R2 启动未实例化 AI（静态）；旧 AI 不在活跃入口；启动中途异常池清理缺口另见 F-150-08 |
| 2 | 无 token 请求 401，不执行工具/读敏感数据 | PASS(测试) `/status,/tools,/requests` 401 RTS-AI-007；backend 0 调用；health 仅 `{ok:true}` 且仍受 Origin/Host |
| 3 | 错 token/大小写/时序不泄长度/内容 | PASS(测试)+低缺口 401 统一、SHA256 常量时间、无回显；失败不计限流桶但 token 强度启发式/无限流(F-150-06) |
| 4 | 浏览器 Origin；无 CORS `*`；跨站写拒 | PASS(测试) Origin/OPTIONS 403、无 `Access-Control-*`、backend 0 |
| 5 | GET 写工具不执行 405/只读 | PASS(测试) 新写路由+旧写/控制 GET 405；read-only legacy GET 是唯一到达 backend |
| 6 | 审批后改参数需重新审批/旧审批不匹配 | PASS(测试) target/tool/quantity/scope/args/plan/playerId/sessionId 变异全部 APPROVAL_MISMATCH，不消耗原审批；重放不执行 |
| 7 | 取消后未开始不执行；已发送只核对；无新命令 | PASS(测试) PENDING/APPROVED→CANCELLED；EXECUTING 保持并 flag/UNCERTAIN；fake commands=0；真实 TaskDriver 未测 |
| 8 | 工具参数注入/超限拒绝不拼命令/不越界 | PASS(测试+已有 P132 schema 测试) JSON 深度/大小/字符串、schema/枚举/quantity 上限；未见 Runtime.exec/命令拼接（R2 静态） |
| 9 | 日志/导出无 token/地址/种子/聊天/精确坐标；可预览 | PARTIAL/GAP 精确键+值安全（测试）；复合键/下划线泄漏 F-150-01；preview/delete 未接线 F-150-10 |
| 10 | provider 错误/超时不得泄 key；可取消/重试上限 | PASS(静态/既有 P131 测试)+残余：重试上限2只读；错误只 messageKey；HTTP chat 断连取消未传播、未实网；密钥/URL 不回显（本包 URL 测试） |
| 11 | 更新 URL/http/哈希拒；不自动下载 | PARTIAL：Provider URL 测试3/3 + 无 updater/进程执行静态；更新包未落盘不可签核 |
| 12 | 导入路径逃逸/zip slip 拒绝/源目标不越界 | PASS(测试) SourceScanner/NioConfigFileOps/ZipSafety/备份正测试；BackupStore.directory/manifest 越界读 F-150-02 |
| 13 | 安装脚本不杀进程/只显式/ SHA 核对 | N/A(未落盘/未打包)：package.ps1 无 kill/install/download（静态）；无 P149 安装器，未验证实际 SHA/安装流程 |
| 14 | 源码/配置无团队/服务端/网络通道/预埋 | PASS(静态，限基线) R2 仅 provider 出站+本地 HTTP；无团队/服务端协议；旧 AI 不在活跃入口；静态非绝对证明 |
| 15 | 旧 AI 外部 relay 已删除/无调用/无未披露上传 | PARTIAL：无活跃调用；源残留旧 relay/危险默认（F-150-12）；P149 应排除或后续删除 |
| 16 | 依赖无新增运行期库/版本锁定 | PASS(静态) 无 Netty/OkHttp/BouncyCastle；Gson 2.2.4 |

## 3. 静态扫描命令（可复跑；只读）

```powershell
# R2 生产源网络/进程/危险调用（PowerShell Select-String，排除 test/rtsPureTest）
Get-ChildItem src\rtsCore\java,src\rtsAddons\java,src\rtsAutomation\java,src\rtsArchitect\java,src\rtsArchCore\java -Recurse -Filter *.java |
  Select-String -Pattern 'HttpClient|HttpURLConnection|openConnection|ServerSocket|ProcessBuilder|Runtime\.getRuntime\(\)\.exec'
# 活跃入口/旧 AI 调用
Select-String -Path src\main\java\com\gtnhrts\GtnhRtsMod.java -Pattern 'R2Boot|ClientProxy|proxy'
Get-ChildItem src -Recurse -Filter *.java | Select-String -Pattern 'new AiHttpServer|new AiHttpBackend'
# 依赖
Select-String -Path dependencies.gradle,build.gradle.kts,gradle.properties -Pattern 'netty|okhttp|bouncycastle|gson'
```

实际结果摘要：R2 出站仅 `JdkProviderTransport`（`HttpClient`/`Redirect.NEVER`）、`ClasspathTextSource`（本地 jar URL）；本地服务仅 `AiHttpServer`；无 `ProcessBuilder`/`Runtime.exec`/`taskkill` R2 生产命中；`new AiHttpServer`/`new AiHttpBackend` 无 R2 运行期引用；依赖仅编译/测试用 Gson 2.2.4，无 Netty/OkHttp/BouncyCastle。
