# P150 · 发布安全建议与签核（最终基线 b0aee6ab；初始工作基线 439faf6f）

- 状态：**DONE_WITH_CAVEAT**（审计/报告/回归测试已自验；最终**审计基线** b0aee6ab；存在未修风险与未真实测试/未实机后继，**不是安全认证，不是总控的发布批准**）
- 审计执行：面包（dsh-4rxv8）；总控/终审：山楂；副队预复核：豆沙。
- **总控复核/接收（2026-12-25 19:29，山楂）**：已独立合并 P150 至 rewrite-v2 @ d5f8cfd3（与P060/P044同批；最新主线整树 fresh ASCII镜像 `r2Check` **1689 PASSED/0 FAILED** = 纯1019 + r2Test670（含P1506类26用例全绿）；P016全绿）。本审计交付按 **DONE_WITH_CAVEAT** 接收并计入第86包：4份报告（threat-model/checklist/findings/release-signoff）+6测试类26（AiApproval4/AiCancel3/AiHttp6/ImportPath5/LogRedaction4/UpdateUrl4）+证据，§3合规、不改实现/他包/构建。**NO-GO/风险清单继续有效，不因接收即关闭**：High0/Medium5/Low7未修；F-150-01/03条件风险，F-150-02 P143路径逃逸证据、F-150-04同token审批residual hardening非违约、F-150-05 P132审计完整性缺口需后续安全整改；F-150-06..12低危/未接线/不可达遗留需排期或发布接受人书面接受；不得将本审计计作安全认证、P148/P149发布/打包批准或已修复；后续修复由总控另派owner并复审，不轻率打包/启用AI。
- 审计快照：初始工作基线 `rewrite-v2 @ 439faf6f`；**最终对齐基线 `rewrite-v2 @ b0aee6ab`**（本地/远端 `origin/rewrite-v2` 同 tip；其祖先包含总控18:15提示的 `59445942`/`02a84cbd` 及后续 P058/P035/P088/P101 合入）。`439faf6f..b0aee6ab` 对 P150 写集无修改；rebase 2个提交后新增一个小修正（见 §4）。未改实现/他包/构建；未 merge/push/打包/实机。
- 范围：本地 AI/HTTP（新 P132 组件）、P130 审批/取消、P131 provider URL/错误、P010 脱敏/日志/导出、P143/P145 导入/备份/路径、P009 密钥存储、打包脚本静态；仅确认没有团队/服务端协议/通道预埋，**不审计团队/服务端本身**。

> **后续落盘状态（2026-12-28 文档一致性后记；不修改本报告 b0aee6ab 审计快照、原发现统计或任何残余风险 disposition）**：P148 更新流程已合入 `rewrite-v2 @ 48feb6d1`；P149 打包/安装脚本与 operations 文档已合入 `rewrite-v2 @ 27564388`（随后 docs-only `f70d60a6` 仅对齐 P149 checklist 的 P146 合入状态）。两包已合入/落盘但**未真实发布、未真实打包、未真实安装/回退、未实机回测**：P149 仅 PowerShell AST/参数解析/`-DryRun`/mock JAR/静态契约自测，未运行正式 `package.ps1`/`package-r2.ps1`/`install-r2.ps1`/`reobfJar`，`VERSION` 仍 `0.1.15.1`，没有真实候选 JAR/SHA、未打 `v0.2.0.0` tag；P148 也未真实发布/上传/更新。本文前文及文末历史 hardening 记录中“P148/P149 未落盘/未完成/未测试/待 P149 验证”等表述应读作 **b0aee6ab 审计时点快照**；当前状态是“已合入/已落盘但未真实测试/回测、未实机”。F-150-14 仍为 **not verified/不能安全签核**；F-150-12 的旧 AI 源码已由 P146 `468df34e` 清理，但真实 JAR 白名单/旧 AI 残留仍未打包核实。**P150 原 NO-GO / 非安全认证、Medium/Low 残余风险、未实机及未接受结论均不变，不因 P148/P149 落盘而弱化或解除，也不表示安全通过或发布批准。**

## 1. 结论（建议）

1. **最终 2.0 发布：当前快照 NO-GO（不建议签发最终安全通过）**。原因不是发现了活跃未鉴权高危，而是：**按严重度统计 Medium 5 项（F-150-01..05；其中 F-04 是 C08 允许的 residual hardening，非违约漏洞；F-01/F-03 为条件风险）未修/未接受，且没有书面风险接受人**；P148 更新、P149 打包/安装已落盘但未真实发布/打包/安装/回测，真实 AI 启用/UI/执行器接线未实机；当前不能证明完整发布交付安全。
2. **若总控仅发布当前已审、未启用 AI/导入/备份/更新/打包面的纯客户端核心：可有条件 GO（仅限该范围）**。必须明确写入发布说明：新 AI 仅为独立组件、未接线；不声称 AI/HTTP、更新、打包/安装、团队/服务端安全已验收；本报告 Medium 项作为已知残余由指定发布接受人书面接受或修复后再发布。
3. **AI/HTTP 功能启用（或对外提供本地 HTTP token）前：NO-GO until F-150-01..05 关闭/接受及真实集成补审**。F-150-12 旧 AI 残留应在 JAR 中排除；F-150-06..12 列为低危，发布前完成排期或由接受人明确接受。
4. 本结论只覆盖 **b0aee6ab** 的源码和本地 fake/嵌入式回环测试；未做真实游戏实机、真实外部 provider/TLS、真实安装/JAR、渗透或公网攻击。**“未发现活跃高危”不等于已证明安全**。按性质，发现包括 confirmed evidence / conditional risk / contract conflict / unreachable legacy / not verified（以及非违约 residual hardening，详见 findings）。

## 2. 发现统计与发布条件

| 类别 | 数量 | 状态 | 说明 |
|---|---:|---|---|
| High/Critical 活跃可利用 | 0 | — | 未确认；新 AI 组件未接入 `R2Boot/R2Runtime`，旧 AI 不在活跃 `@Mod` 入口 |
| Medium | 5 | 全部未修/未接受 | F-150-01 Redactor 复合键（conditional risk）；F-150-02 BackupStore 路径越界（confirmed evidence）；F-150-03 Windows 密钥 ACL/DPAPI（conditional risk）；F-150-04 同 token 自批/身份/decidedBy（residual hardening，非违约）；F-150-05 HTTP 审计缺字段（confirmed evidence） |
| Low | 7 | 全部未修 | F-150-06 token 强度/失败限流；F-150-07 Host 端口；F-150-08 start 线程池泄漏；F-150-09 SourceScanner 截断非确定；F-150-10 导出 preview/delete 缺 API；F-150-11 token key 不一致；F-150-12 旧 AI 不可达遗留（P146 `468df34e` 已清源；真实 JAR 尚未打包核实） |
| INFO/合同/范围 | 2 | contract conflict / not verified | F-150-13 C08 CONTROL vs P150 摘要（待契约裁决，不擅改 P132）；F-150-14 P148/P149 已落盘但未真实测试/回测、真实集成未接线（后记；不能认证） |
| 本包已实施修复 | 0 | — | P150 不改实现；修复交总控另派 owner |

**接受人**：截至本报告提交，未收到总控/发布负责人对任何 Medium 的书面风险接受。因此所有 Medium 按“未接受、阻断最终签核”处理；不得把本报告当成默认接受。可接受权限建议为总控（山楂）+ 用户/发布负责人，各自书面记录 ID、接受理由、补偿控制、到期/复审触发。C08 明确接受的“同登录用户恶意进程可读同用户内存/文件（OS 边界）”仅作为范围假设记录，不豁免 F-150-03 的跨用户/共享目录 ACL 问题。

## 3. 发布前条件（建议由发布门禁逐项勾选）

| 条件 | 内容 | 建议 owner | 关闭证据 |
|---|---|---|---|
| C1 | F-150-01 Redactor：复合/下划线敏感 key 与纯 hostname 脱敏修复；补回归测试并过全树 | P010 修复包 | 修复提交/测试；F 状态改为已修 |
| C2 | F-150-02 BackupStore：`directory/manifest` 白名单+根包含；`backupSources` 源根读取前校验；回归 | P143 修复包 | 同上 |
| C3 | F-150-03 Windows 密钥：DPAPI 或显式 owner-only DACL/权限验证；补 Windows/Linux 测试 | P009/P145 修复包 | 同上 |
| C4 | F-150-04 审批（residual hardening，非违约）：独立人类确认/凭据分离/记录 `decidedBy` 与认证身份；或发布接受人书面接受同 token 残余（不得表述为合约缺陷） | P130/P132 + 接受人 | 修复或接受书（含到期/复审） |
| C5 | F-150-05 审计：记录真实 tool/risk/真实 route/argsHash/耗时/审批身份；可追溯持久化或导出；Entry 支持注册名 | P132 修复包 | 修复+测试/样例 audit |
| C6 | F-150-06..12 低危：修复或书面风险接受；至少 F-150-12 在 P149 JAR 中验证旧 AI 源不在包内 | 各 owner/发布接受人 | 逐项 disposition |
| C7 | P148 更新：落盘后审 URL/SHA256/版本/签名/不自动下载执行；P149 打包安装：JAR 白名单/无密钥测试旧类/不杀进程/显式安装/SHA | P148/P149 + P150 复审 | 新审计/证据，不能沿用本报告的“无 updater/JAR 未打包” |
| C8 | 真实集成/实机验收：UI 人工审批、真实 CommandBus/TaskService/TaskDriver/主线程、HTTP 断连取消传播；不以 fake 测试替代 | 集成 owner/P147/P133等 | 实机/集成报告与可重复证据；本包未实机 |
| C9 | 全树回归（修复后）与发布包核对：`r2Check` 0 失败、P016 ArchUnit/语言/源守卫、JAR SHA/白名单 | 总控/发布门禁 | fresh 命令输出/产物哈希；当前仅内部回归 |
| C10 | 发布说明披露：新 AI 当前未接线/默认关；同用户 OS 边界；外部 provider 数据外发；团队/服务端延期不在范围 | 文档 owner P151/总控 | 文档审查记录 |

## 4. 本次实际验证（可复跑记录）

环境：初始基线用独立 ASCII 镜像 `%TEMP%\r2-p150-security`；终验对齐 b0aee6ab 后用全新 `%TEMP%\r2-p150-final`；共享只读恢复的 ASCII Gradle home/cache（离线 `--offline`），`JAVA_HOME` 为 JDK 25 运行 Gradle；未改项目 build/CI/依赖；未运行安装/打包。旧基线镜像的中间运行（其中一次漏复制 `rtsPureTest` 的无效计数）不计入；下表只列**最终 b0aee6ab 完整源**的有效运行，旧基线 439faf6f 记录仅作历史参考。

| 命令 | 实际结果 |
|---|---|
| 历史初始基线（439faf6f，旧提交 `2cc26ea2`/`19941eef`；已被终验取代） | `compileTestJava --offline` BUILD SUCCESSFUL 4m39s；定向 `r2Test --tests com.gtnhrts.rts.security.*` 26/26；`r2Check --offline` BUILD SUCCESSFUL 1m43s，pure 212类/896 + r2Test 134类/589 = 1485/0。豆沙在 `d01b78ce` 独立复跑 26/26。**终验以 b0aee6ab 行为准** |
| `.\\gradlew.bat r2Check --no-daemon --offline --console=plain`（终验 b0aee6ab 完整源，`%TEMP%\\r2-p150-final`） | **BUILD SUCCESSFUL in 2m1s**，exit0；`rtsPureTest` **231 类/985 tests/0 fail/0 err/0 skip**；`r2Test` **147 类/648 tests/0 fail/0 err/0 skip**；合计 **1633 PASSED / 0 FAILED**。基线 b0aee6ab 不含 P150 26用例时 = 1607/0（pure 985 + r2Test 622），本包 26（纯未变，r2Test 622→648）= 1633；P016 ArchUnit/语言/源规则随 r2Check 全绿 |
| 终验 b0aee6ab 上 6 个安全测试类的 XML 实际计数（同一 r2Check run） | `AiHttpSecurityTest` **6**、`AiApprovalSecurityTest` **4**、`AiCancelSecurityTest` **3**、`LogRedactionTest` **4**、`UpdateUrlSecurityTest` **4**、`ImportPathSecurityTest` **5** = **26 tests / 0 failures / 0 errors / 0 skipped** |
| 终验对齐过程（透明记录） | rebase 到 b0aee6ab 后首次全树运行发现 **1 个测试自身不稳定**（旧 `AiHttpSecurityTest` 用全局 `gtnhrts-ai-http-*` 线程计数，被其他测试的后台关闭竞态影响：预期11实际0）；不是产品红灯。已删去全局线程计数断言（改用默认关/弱 token 返回 false/running=false/port=-1 的稳定断言），重跑完整 r2Check 全绿 1633/0。产品缺陷 F-150-08（start 中途异常线程池）仍保留报告，不靠测试漂白。 |
| 本机临时探针 `AuditProbeTest`（仅镜像，不提交/不计数；最终全树前已删除） | 红复合键/下划线键漏遮、`isStrongToken` 低熵样例、`HttpAudit.Entry` 拒绝 `ai.write`、`BackupStore.manifest("../outside")` 读根外、Windows secret 无 POSIX view 且继承 ACL：详见 `findings.md`；输出仅用合成值/临时目录，无真实密钥/地址/玩家数据 |
| 静态只读扫描 | R2 生产源无 ProcessBuilder/Runtime.exec/taskkill/自动更新下载；唯一 `HttpClient.newBuilder` 在 `JdkProviderTransport`（`Redirect.NEVER`）；无 `new AiHttpServer/AiHttpBackend` 在 R2 Boot/Runtime；依赖无 Netty/OkHttp/BouncyCastle，Gson 2.2.4；旧 AI 仅在旧 `src/main` 源且无活跃 proxy 引用（详见 checklist/findings） |

**未运行/不能声称**：没有打包/启动游戏/实机 UI/真实 command runner/真实 TLS HTTP/外部 LLM/网络渗透；没有测试 P148/P149（审计时未落盘；后续已合入/落盘，仍未真实打包/安装/回退/回测）；没有运行 `package.ps1` 以免改变版本/生成正式包；没有对真实 JAR 做 SHA/白名单检查；没有验证跨 Linux 的 POSIX 实际权限（仅 Windows 实测 + 源码静态）；没有做长期运行/并发压力/模糊测试。历史初始基线曾运行定向安全 26/26；终验以 b0aee6ab 的全树 XML 中 26/0 为准。

## 5. 残余风险（即使关闭 C1–C10 仍存在）

- **同一 OS 用户恶意进程/内存读取**：同用户进程可读 SecretStore/日志或内存，C08 明确为 OS 边界；本包不防，不声称防。
- **显式外部 AI**：一旦用户开启并配置 provider，请求/聊天/工具候选会发送给该 provider；若 provider 不可信/被攻破，内容外泄与提示注入风险由用户配置/第三方服务决定；本包只验证客户端 URL/重定向/错误/大小/重试边界，未实网验证。
- **本机 loopback 控制面**：强 token 是 bearer 能力；token 泄露即可在有效期内调用（并可能按 C08 自批，见 F-150-04）；本机恶意进程不在 token 防线下。
- **旧 AI 残留/未来打包**：未打包验证前不能确认 JAR 不含旧 AI 源；旧默认即使不可达，若被反射/误改恢复会重新引入默认 on、空 token、CORS `*`、GET 写风险。
- **合同/文档歧义**：CONTROL 审批冲突（F-150-13）可能被误读；需要总控修订文档并确认是否改变 C08。
- **未覆盖包**：P148/P149/P133/真实 UI/真实任务执行/团队/服务端/第三方模组（P148/P149 后续已落盘，但仍未真实打包/安装/回退/回测，不能作为已验收；见文首后记）；发布门禁不可把本报告当这些对象的验收。

## 6. 审计声明

本文件是 P150 审计交付的安全建议，由面包（执行审计）生成并提交豆沙预复核/山楂终审；不是发布负责人签发的发布许可证。未实施任何修复、未自行合入或推送；最终状态以豆沙复核/山楂终审及后续修复包复测为准。所有报告仅使用合成探针数据/相对路径，不包含真实密钥、真实外部地址或玩家数据。

---

## Post-audit hardening status（2026-12-25 20:13，总控记录；不修改原审计基线结论）

- P132 原owner豆沙已在同包兼容hotfix `pkg/P132-security-hardening @ 9637246d`（基86fb8d93，生产4+测试3）实施 F-150-05/06/07/08 与 F-150-11部分修复；总控独立复核合入 `rewrite-v2 @ fdf87268`（未新增包数）。fresh镜像整树 `r2Check` **1725 PASSED/0 FAILED**（纯1033 + r2Test692；P1326套件29/29含AiHttpSecurityHardeningTest5；P150 security26/26仍绿；P016全绿）。
- **此条不是安全复审签核**：原 P150 报告基线 b0aee6ab 的 findings/NO-GO 快照保持；F-150-05/06/07/08/11 的修复状态待独立审计owner（面包）按新代码复核证据后更新 disposition；F-150-04 residual hardening（同token自批/decidedBy）未改且未接受、F-150-12遗留交P149、F01/02/03/09其他包待整改；F-150-11仅canonical `rts.ai.token`与legacy fallback，别名仅配置时P130 localTokenConfigured可能仍false→NEED_SHARED_CHANGE(P130)。失败限流单进程/不跨重启、审计仍内存环/不落盘、token强度仅估算非随机证明。P148/P149发布/打包/启用AI仍NO-GO，直到风险关闭/书面接受并复审。

## P143 post-audit hardening status（2026-12-25 20:21，总控记录；不修改原审计基线结论）

- P143原写集owner杏仁已在同包兼容hotfix `pkg/P143-security-fix @ 0253a255`（基86fb8d93；生产2改BackupStore/SourceScanner+新增ImportSecurityTest7+交接补记，共4路径）实施 F-150-02与F-150-09候选修复；总控独立复核合入 `rewrite-v2 @ 759eb663`（未新增包数）。fresh镜像整树 `r2Check` **1735 PASSED/0 FAILED**（纯1043=既有1036+ImportSecurityTest7；r2Test692既有；P150 ImportPathSecurityTest5仍全绿；P016全绿）。
- **此条不是安全复审签核**：原P150报告基线b0aee6ab的findings/NO-GO快照保持；F-150-02/F-150-09状态待独立审计owner（面包）按新代码复核证据后更新disposition。修复摘要：importId统一严格安全段（拒./..等，合法dotted兼容），BackupStore directory/manifest根包含+拒绝symlink/路径逃逸，backupSources非法源相对路径在任何读写前兼容skip且不读根外，错误文案不泄真实路径；SourceScanner按全局canonical相对路径优先队列惰性截断，正逆序list同结果；既有P150 ImportPathSecurityTest语义保持。残余：StoreFileOps无原子nofollow打开/realpath，存在校验后写前TOCTOU/硬链接/junction/挂载适配限制，不声称抗并发FS攻击或完整FS竞态安全；备份内容仍逐文件非全事务；未实机/未真实OS symlink攻击，仅ProbeOps+既有NIO测试绿。P148/P149发布/打包仍NO-GO直到风险关闭/书面接受并复审。

## P010 post-audit hardening status（2026-12-25 20:40，总控记录；不修改原审计基线结论）

- P010原写集owner豆沙已在同包兼容hotfix `pkg/P010-redactor-security-fix @ 73ba43eb`（基bfdee16e，rebase c0814c02；生产只改core.diag.Redactor+ExportRedactionTest更新+新增RedactorSecurityHardeningTest5+交接补记，共4路径）实施 F-150-01候选修复；总控独立复核合入 `rewrite-v2 @ 2f97a082`（未新增包数）。fresh镜像整树 `r2Check` **1740 PASSED/0 FAILED**（纯1048=既有1043+RedactorSecurityHardeningTest5；r2Test692既有；diag定向8/8；P150 LogRedactionTest4仍全绿；P016全绿）。
- **此条不是安全复审签核**：原P150报告基线b0aee6ab的findings/NO-GO快照保持；F-150-01状态待独立审计owner（面包）按新代码复核证据后更新disposition。候选修复：tokens+canonical键规范化/身份内容边界词元+前缀折叠，复合player.name/player_name/chat.*/seed.*/api_key/coords_x/server_name/hostname等遮罩，message_key仅rts/gtnhrts白名单保留，泛型value/detail/prompt等保守MASK，纯hostname/域/IPv6/MAC/端口/路径/URL/Bearer与编码转义更严，redactConfig嵌套Map/Collection递归+未知对象MASK；TraceRedactor不动；无新语言/配置/API，未改日志落盘/导出结构。残余启发式边界：非generic良性键承载自然语言原文、未列TLD/单标签自定义hostname/IDN/更深编码不保证；generic保守MASK影响可读性；message_key白名单外可能误遮；未实机/未渗透。P148/P149发布/打包仍NO-GO直到风险关闭/书面接受并复审。

## F-150-03 blocked assessment（2026-12-25 20:42，总控记录；原审计发现仍未修/未接受）

- 杏仁受派P008/P009密钥ACL安全加固（worktree pkg/P008-secret-acl-fix，从c0814c02创建，无生产/测试/文档改动，无commit）后对当前受限低完整性Windows sandbox实测：JDK AclFileAttributeView存在但临时目录owner非当前用户/无WRITE_DAC，setAcl(原ACL或owner-only)均AccessDenied；F盘worktree目录setAcl成功但替换DACL移除当前受限进程依赖的restricted-token能力SID后，owner自己也无法create/delete/restore ACL（AccessDenied）；JDK AclFileAttributeView只能设DACL，不能设置/恢复SACL integrity label，硬编码环境专属SID不当；DPAPI需JNI/外部依赖被禁止。
- **总控裁决：F-150-03 当前执行环境 BLOCKED，立即止损；不采用未验证的“生产代码仅静态验证”方案，不硬编码sandbox SID，不弱化ACL/权限，不伪称修复。** 原继承目录ACL条件风险继续未关闭；P150原NO-GO/非安全认证保持。后继需在真实medium-IL普通Windows用户进程/宿主权限下由合格owner设计显式owner-only DACL或DPAPI/凭据保护并独立验证，或由有权发布接受人书面接受风险；本记录不是接受。
- 残留：仅worktree `pkg/P008-secret-acl-fix` 内sandbox探针生成的空目录`acl-probe-dir`被owner-only DACL锁出，git不跟踪/交付树clean、无真实密钥/外部路径；已停止权限操作，由宿主清理或接受，不影响主线。

## Independent re-audit dispositions (P132/P010)（2026-12-25 21:24，总控接受；原NO-GO快照保持，非安全认证）

- 复审者杏仁（未参与P132/P010修复），文档 `re-audit-p132-p010.md`（分支pkg/P150-reaudit-p132-p010@6b1d8977）已并入rewrite-v2@5e7ee77d；不改实现/原报告；独立fresh镜像整树1740/0，定向P132+LogRedaction33/33、diag8/8；另独立合成探针。
- **Disposition**：F-150-07 VERIFIED_FIXED；F-150-08 VERIFIED_FIXED；F-150-05 PARTIALLY_REMEDIATED（元数据route/tool/risk/argsHash/duration已修并确认；保留Medium审计留存/导出/展示/非HttpApiError/前置拒绝残余）；F-150-06 NOT_FIXED(token强度；原字母表32字符反例仍被接受，Shannon估计非随机保证)/PARTIAL(failed-auth limit32/60s→429已修，单进程内存)；F-150-11 PARTIALLY_REMEDIATED（canonical P132主路径已修；legacy-only时P130状态另派P130-token-alias-fix，以最终验证为准）；F-150-01原报告确认向量VERIFIED_FIXED（复合键/主机名/泛型/编码探针已掩），残余heuristic Low（复合generic键prompt_text/input_text/response_body/raw_detail与嵌套userPrompt仍保留；未列TLD/单标签/IDN/多轮编码等不保证）；未发现此次修复引入新可用提权/未鉴权远程路径；未重新渗透/实机。
- **发布建议继续维持NO-GO**（完整2.0/启用AI/对外HTTP/更新打包）；F-150-03仍BLOCKED未关闭，F-150-04残余未接受，F-150-02/09候选修复待面包复审P143后更新，F-150-10/12/13/14仍按原报告；不得将本复审或测试全绿当安全认证。

## P130 token-alias post-audit status（2026-12-25 21:33，总控记录；不修改原审计基线结论）

- 原P130写集owner豆沙已在同包兼容hotfix `pkg/P130-token-alias-fix @ 7219e01f`（基045abb3e，rebase 2334d82a；只改addons.ai.core.AiCoreConfig+新增TokenAliasConfigTest3+P130交接补记）实施F-150-11残余候选修复；总控独立复核合入 `rewrite-v2 @ 59e2e3b1`（未新增包数）。fresh镜像整树 `r2Check` **1784 PASSED/0 FAILED**（纯1068既有 + r2Test716=既有713+TokenAliasConfigTest3；P130 ai.core8套件19测全绿含RedactionTest3；P132安全套件29全绿；P016全绿）。
- **此条不是安全复审签核**：F-150-11状态待独立复审更新。候选修复：canonical `rts.ai.token`/legacy `rts.ai.httpToken`常量；单参ConfigService canonical优先回退legacy；双参注入实际SecretStore精确按canonical非blank优先/缺失或blank回退legacy/读取异常回退；与真实P132 AiHttpServer.start/port逐例测试一致（canonical/legacy/both/blank回退/weak canonical不被legacy救/absent等）。残余：ConfigService只boolean且SecretStore.isConfigured将空白按非空，单参路径对whitespace-only canonical可能误报configured true；精确语义仅双参注SecretStore成立；未改ConfigService/SecretStore接口/P145；token仅存在性不是强度证明（F-150-06残余继续）、F04/F12/发布NO-GO保持。

## P143 security-fix 独立复审 + 当前 disposition 汇总（2026-12-25 22:06，P150 owner面包；最终基线2f6750bb；原快照/原始统计保留）

- 复审文档：`re-audit-p143.md`（分支 `pkg/P150-security-reaudit` @ `.agents/worktrees/P150-security-reaudit`；基线 `rewrite-v2@2f6750bb`，含P143修复 `6944db7e`/合入`759eb663`、P132加固`fdf87268`、P010加固`2f97a082`、P130 token-alias hotfix`59e2e3b1`）。本任务只改 `docs/r2/security/**`；不修改任何实现/原审计快照/原统计/测试/共享API/build/他包，不新增包数，不自行merge/push，不实机/不打包/不渗透。
- **独立验证（fresh ASCII镜像 `%TEMP%\r2-p150-reaudit`，离线共享cache）**：`rtsPureTest --tests com.gtnhrts.rts.test.core.migrate.*` **9类21/21**（含 `ImportSecurityTest`7/7）；`r2Test --tests ImportPathSecurityTest --tests LogRedactionTest` **5/5 + 4/4**；最终完整源 `r2Check --offline --no-daemon` **BUILD SUCCESSFUL 2m19s，1784 PASSED/0 FAILED**（`rtsPureTest` 248类/1068 + `r2Test` 165类/716；P016全绿）。独立 NIO合成探针（仅镜像临时、未提交）证实 `directory("../outside")`→IAE invalid importId、`manifest("../outside")`→IOException invalid importId、含 `../outside` 与drive-absolute snapshot 的备份只写有效文件且manifest无outside、外部合成文件不变；同时证实当前 `StoreFileOps` 对源根内 hardlink 的 `isSymbolicLink=false`、可备份外部同inode合成内容（残余Low，见下）。
- **F-150-02 · 原始 Medium确认向量：CLOSED / VERIFIED_FIXED；残余 Low conditional 未关闭（F-150-02-R）**。`BackupStore` 三入口共用 `checkedDirectory`（单安全段/直接子目录/根包含），`safeRelative`+根包含+逐组件symlink+写入前复查封住原 `../`/绝对/drive/UNC/反斜杠/控制字符越界读、symlink-at-check、manifest越界与路径泄漏；P143 `ImportSecurityTest`7/7、P150 `ImportPathSecurityTest`5/5、独立NIO探针/代码L21–137支持。**残余（另行披露，不混同原向量）**：`StoreFileOps` 无no-follow/realpath原子句柄，校验-读取/写入间TOCTOU仍理论可能；硬链接/Windows junction/挂载不被isSymbolicLink保证（探针实测hardlink可备份外部合成内容）；备份内容阶段非全事务；未做真实OS并发攻击/真实symlink-junction-跨挂载测试。因此不声称对任意恶意并发文件系统安全，交P143/StoreFileOps owner后续或风险接受。
- **F-150-09 · 原始 Low：CLOSED / VERIFIED_FIXED**。`SourceScanner.scan` 全局 canonical `/`相对路径 `PriorityQueue` best-first，cap只在即将接纳文件时应用；正/逆序枚举（`ProbeOps`）max1..4 files/warnings完全相同并等于canonical前N，oversize/symlink/missing-root/root-symlink warnings保持，`read()`根包含/symlink/大小保护未改；P143 `ImportSecurityTest`7/7、P150 ImportPath5/5、整树1784/0全绿。未发现新的路径边界回归；残余仅为并发FS/名称规范化下快照一致性边界，不是原发现重开。
- **其他 disposition（以杏仁独立复审 `re-audit-p132-p010.md` + 当前主线代码/测试为准）**：F-150-07 **CLOSED/VERIFIED_FIXED**；F-150-08 **CLOSED/VERIFIED_FIXED**；F-150-01 **原报告确认向量 VERIFIED_FIXED，残余 heuristic Low（复合generic键等）未关闭为通用保证**；F-150-05 **PARTIALLY_REMEDIATED，保留Medium审计留存/导出/report argsHash/失败审计残余**；F-150-06 **token强度 NOT_FIXED（原低熵/顺序反例仍接受；Shannon估算非随机保证）；failed-auth 32/60s→429 限流 PARTIAL/FIXED，单进程内存**；F-150-03 **BLOCKED/未关闭 Medium 条件风险（总控20:42评估；非本复审对象）**；F-150-04 **residual hardening 非违约 Medium，未改/未接受**；F-150-10 **Low未修/未接线**；F-150-12 **unreachable legacy Low，待P149清理/JAR核实**；F-150-13 **contract conflict 待合同裁决**；F-150-14 **not verified/P148/P149/实机不能签核**。**F-150-11 原token别名失配：VERIFIED_FIXED（当前2f6750bb）**——P132加固canonical `rts.ai.token`优先/legacy `rts.ai.httpToken`回退与P130 hotfix59e2e3b1 `localTokenConfigured=canonical||legacy`对齐（当前 `AiCoreConfig` L47–54；总控P130验证3/3、整树1784/0）；仅记非阻塞条件：ConfigService-only布尔对whitespace-only canonical可能误报存在，精确SecretStore双参路径已处理，服务器仍拒弱/空白token，token强度归F-06。
- **当前 open/conditional 快照（不等于原始统计改写；原始 b0aee6ab 快照 High0/Medium5/Low7/未修12保留）**：**High 0；Medium 3 open/residual：F-150-03（阻塞条件风险）、F-150-04（非违约残余/未接受）、F-150-05（审计PARTIAL）；Low 5 open/conditional：F-150-01-R、F-150-02-R、F-150-06、F-150-10、F-150-12；INFO 2（F-13/F-14）**。已关闭/原向量修复：F-150-01原向量、F-150-02原向量、F-150-07、F-150-08、F-150-09、F-150-11原失配。
- **发布建议不变：完整2.0当前快照仍 NO-GO；仅未启用AI/导入/备份/更新/打包的纯核心范围只能条件GO且无书面风险接受人；AI/HTTP启用前仍NO-GO直到残余关闭/书面接受并真实集成复审。** P143修复已独立复核通过不等于解除全部 NO-GO，不构成安全认证/P148/P149批准/修复验收；F-150-03/F-05/F-06/F-04/F-01R/F-02R等及未验证项仍须按原条件/所有者处理。风险接受人未具名，不默认接受；最终交豆沙预复核/山楂终审。
