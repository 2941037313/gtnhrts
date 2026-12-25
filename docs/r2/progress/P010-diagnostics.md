# P010 · 诊断、日志、脱敏与失败记录 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `31d6521`**（包分支 `1420e6e`/`834f130`/`f37b05c`；2026-12-24 19:37 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 2m4s，**205 PASSED / 0 FAILED** = 纯测试 204（含 P010 新增5 + 既有199）+ r2Test1；54 个纯测试 XML 套件 failures/errors/skipped 全0，与豆沙分支全量204/0一致且无回归；下方 caveat 已披露保留，非阻断）
- 分支 / worktree：`pkg/P010-diagnostics` @ `.agents/worktrees/P010-diagnostics`
- 基线：`rewrite-v2` @ `2cdc6d4`（本地=远端；含 P001–P009、P011、P012、P019、P025–P027、P105 等已合入）
- 执行者：豆沙（dsh-2）
- 提交：`1420e6e feat(r2-diag): add diagnostic sink, redaction, rotating logs and export`（18 生产文件）、`834f130 test(r2-diag): cover redaction, rotation and fail-closed export`（5 测试类 + 1 同目录内存 fake）
- 最后更新：2026-12-24 19:34（Asia/Hong_Kong）
- 实际写集：仅新增 `src/rtsCore/java/com/gtnhrts/rts/core/{diag,log}/**` 18 文件、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/{diag,log}/**` 6 文件；无既有文件/API/构建/配置/语言/资源修改。
  - `core.diag` 9：`package-info`、`Redactor`、`DiagnosticService`、`DiagnosticExportService`、`DiagnosticExporter`、`ExportEnvironment`、`ModuleExport`、`ExportResult`、`DiagJson`。
  - `core.log` 9：`package-info`、`LogLevel`、`RtsLog`、`LogRecord`、`LogSink`、`LogService`、`LogFileOps`、`NioLogFileOps`、`RotatingLogFile`。
  - 测试：`DiagRedactionTest`、`DiagExportTest`、`ExportRedactionTest`、`LogRotationTest`、`LogServiceTest` + `FakeLogFileOps`（同目录测试 fake）。

## 已完成

- **Redactor**：无状态；事件字段键严格 `[a-z][a-z0-9_]{0,31}` 可点段，最多接收前 32 个合法字段，非法键/超 512 值丢弃；敏感词 token/secret/password/apikey/authorization/cookie/credential/session 值置 `***`；player/chat/seed/坐标/host/server 等语义字段移除；IP、host:port、URL、Windows/Unix 绝对路径、Bearer/stacktrace 片段值置 `***`。`safeException` 仅类名格式、`safeStackRef` 仅安全相对引用（拒 `..`、绝对、盘符、反斜杠）。`redactConfig` 接受 camelCase 配置键（兼容 P008/C08），敏感配置键/URL 值掩码、标量安全保留；`redactModule` 对模块字段脱敏。`redactEvent` 校验 moduleId/reasonCode/severity 并填入 seq/atMs/sessionId。
- **DiagnosticService implements DiagnosticSink**：同步串行；非法/红脱失败事件 `rejectedCount++` 且不占 seq；合法事件先 Redactor 再赋严格递增 seq、Clock 毫秒、sessionId；默认容量1024（可注入），环满淘汰最旧并 `droppedCount++`，`events()` 按 seq 不可变快照；每事件写 `diag-<UTC yyyyMMdd>-<n>.jsonl`；close 幂等，closed 后 emit 计 rejected；提供 writeFailures/close。
- **日志**：`LogLevel.parse` 忽略大小写，非法/空 null；`LogRecord` 不可变；`RtsLog` 无静态 logger，trace/debug/info/warn/error 支持字段/空字段/error(Throwable)；`LogService` 每模块日志按级别过滤，非法级别回 INFO 且每实例仅一次 `RTS-DIAG-004` WARN（不含原始值），字段先脱敏，异常仅安全类名，`LogSink` 镜像异常只增 writeFailures；文件/镜像写失败绝不向调用方抛出。
- **文件/轮转**：`LogFileOps` 纯端口；`NioLogFileOps` 追加+force、size/exists/read/createDirectories/ATOMIC_MOVE 不覆盖/delete/list；`RotatingLogFile` 同流每文件默认 8MiB、最多4个（可注入收紧，不可放宽），文件 `<prefix>-<UTC yyyyMMdd>-<n>.jsonl`，跨日从1起，写前估算超限切新序号，单行 >16KiB 丢弃计数，成功后清理最旧，append/create/size/move/delete/list 故障只增 writeFailures/dropped 计数。
- **导出**：`DiagnosticExporter implements DiagnosticExportService`，构造 `(DiagnosticService,Redactor,Clock,LogFileOps,Path dataRoot,Supplier<ExportEnvironment>)`。目标必须 `.zip`、绝对规范化后不存在且不在 dataRoot 下；每请求重新取环境并二次脱敏 service 事件、config、modules，失败返回 `RTS-DIAG-002` 不产生文件；生成固定 6 条目 zip：`version.json`、`events.jsonl`、`failures.jsonl`（ERROR/FATAL 投影）、`config.json`、`modules.json`、`manifest.json`（formatVersion=1、redactionLevel=STRICT、appVersion、scopes、generatedAt、counts、每文件 name/schema/dataVersion/sha256/bytes）；UTF-8 无 BOM、ZIP entry 固定时间0、确定性 DEFLATE；临时文件 `<target>.tmp-<pid>-<seq>` 经 LogFileOps 写入 force 后同目录 ATOMIC_MOVE 不覆盖，失败清临时且不出现目标；目标已存在/在 dataRoot/非法/写盘失败返回 `RTS-UI-009`，`sha256=null,bytes=0`；成功返回 zip SHA-256、字节数、events/failures/entries；源服务/环境不改。
- 无 MC/Forge/Gson 新 API/旧包/网络/线程/定时器/`System.out`/静态 logger。

## 验证证据（独立 ASCII 镜像）

- 环境：`C:\Users\jiran\AppData\Local\Temp\dsh-AcnzbZ\wt-p010-build`（源码副本 + 物理 ASCII `GRADLE_USER_HOME`；Gradle daemon JDK25，编译/测试 Azul JDK17；未改共享 worktree、未打包安装）。
- `.\gradlew.bat compileRtsCoreJava --console=plain` → **BUILD SUCCESSFUL**（19:28:39）。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.diag.*" --tests "com.gtnhrts.rts.test.core.log.*" --console=plain` → **BUILD SUCCESSFUL in 20s**，**5/5 PASSED / 0 FAILED**。
- 全量 `.\gradlew.bat rtsPureTest --console=plain` → **BUILD SUCCESSFUL in 18s**，**204 PASSED / 0 FAILED**（199 已合入基线 + P010 新增 5）。
- 测试覆盖：红脱字段/键/路径/异常/配置；有界环溢出/非法事件拒/严格 seq；zip 6 条目、manifest 逐文件 SHA-256/字节数、STRICT、固定时钟重复导出字节一致；目标已存在、dataRoot 内、强制 Redactor 失败均 fail-closed 无半成品；敏感 token/chat/IP/URL/路径/secret 配置/MODULE 字段不出现于全部导出条目；轮转阈值/跨日/最旧清理/单行超限/写删失败计数；日志级别大小写/非法回退仅一条 DIAG-004/字段脱敏/异常仅类名/镜像失败/写失败/close 幂等。
- 静态边界：生产 18 文件 import 仅 JDK/java.util.zip 与 `com.gtnhrts.rts.api.*`、本包；无 MC/Forge/LWJGL/Gson/旧包/System.out/线程/静态 logger。
- 实机：**未做**（纯核心日志/诊断/导出，无 MC/Forge 运行面；真实 log4j2 镜像、NEI/UI 展示由 P014/P109 等接线）。

## 偏离与已知限制

1. 内部接缝签名自定（P010 §4 未逐方法冻结）：`LogFileOps.append(Path,byte[])`、`LogService` 构造顺序、`RtsLog` 仅 void 方法、`ExportEnvironment` 类型为 `(String appVersion,List<String> scopes,long configRevision,Map<String,Object> configValues,List<ModuleExport>)`、`ModuleExport.state` 取 `api.module.ModuleState`、`ExportResult` 字段顺序按表。P013 fake 可按 `LogFileOps` 实现；P014 可按构造签名接。
2. `RotatingLogFile` 的 8MiB×4 为默认值且构造可收紧（不超过默认），采用每次追加 + force 的同步 I/O，无后台线程；**IO 写失败只增 `writeFailures`**，`droppedLines` 仅计 null/单行超 16KiB 丢弃（未把 IO 失败也计入 droppedLines；若上游要求两者同时增长需在调用层读取 writeFailures 映射）。清理失败增 writeFailures，不删除未知文件。
3. `Redactor` 为确定性规则/正则启发式（覆盖 P010 边界表所列 token/secret/password/Bearer/IP/host:port/URL/绝对路径/玩家/坐标/种子/聊天），不是完整 DLP；事件字段键按 P010 严格小写蛇形，camelCase 仅配置键接受；任何超长/非法键丢弃而非截断。导出为二次脱敏后内存 zip（诊断环有界），未做流式大文件或加密/签名 zip。
4. `RTS-DIAG-001 EVENT_DROPPED` 作为环满/丢弃计数由 `DiagnosticService.droppedCount()` 暴露；未自动把每次丢弃再 emit 为诊断（避免递归刷屏），导出 manifest counts 含 events/failures/modules，dropped/rejected 通过服务计数 getter 读取；如需在导出 counts 增列需扩展 `ExportResult`/manifest（P010 表 counts 未冻结字段名）。
5. `DiagnosticExporter` 对目标写使用注入 `LogFileOps.append`（创建/追加+force）+ `move`（同目录 ATOMIC_MOVE 不覆盖）；源诊断日志实时写入由 `RotatingLogFile` 负责；未写 `System.out`、无遥测上传、不读密钥存储/旧日志。
6. 未引入 `LogSource`/真实 log4j2 实现（P014 注入 `LogSink`）；未跑 `r2Test`（P010 §9 只要求 compileRtsCoreJava+纯测试）。

## 回执

```text
P010 完成回执（豆沙）
- 结论：DONE_WITH_CAVEAT（实现/编译/5类纯测试/全量纯测试通过；待总控复核合入）
- 写集：新增 18 生产（diag9+log9）+ 5 测试 + 1 测试 fake =24 文件；无既有修改
- 测试：compileRtsCoreJava BUILD SUCCESSFUL；diag/log 定向 5/5 PASSED；全量 rtsPureTest 204 PASSED / 0 FAILED
- 实机：未做（纯核心）
- 偏离：接口内部签名自定；IO失败只计 writeFailures；Redactor规则启发式；dropped/rejected未追加进 manifest counts/事件流；同步无后台线程
- 未解决：无契约阻塞；等待总控复核/合入与远端推送
- 给后继：P013 实现 LogFileOps fake；P014 构造 DiagnosticService/LogService/DiagnosticExporter，启动把 rts.core.log.level 交 LogService.applyLevel、调用 recoverJournal 后注入 sink；P115/P109 仅通过 DiagnosticExportService 导出并映射 RTS-UI-009/RTS-DIAG-002；P011 提供 rts.core.diag.* 与 rts.core.log.level.* 文本键
```

## 安全加固补记（P150 F-150-01 · 2026-12-25 晚班，待独立复审）
- **状态：已复核合入 `rewrite-v2 @ 2f97a082`（同包兼容hotfix，不计新包，仍88/144；2026-12-25 20:40 总控）**：最终clean分支 `pkg/P010-redactor-security-fix @ 73ba43eb`（基bfdee16e，rebase至c0814c02），提交 `969d1ea4` fix/`9af781af`+`73ba43eb` docs；相对主线仅4路径（生产只改Redactor.java+ExportRedactionTest更新+新增RedactorSecurityHardeningTest5+P010交接补记），无API/build/P009/他包/lang/旧测试删除。总控fresh ASCII镜像实际 `compileRtsCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 1m21s，**1740 PASSED/0 FAILED = 纯1048（既有1043+P010新增5：RedactorSecurityHardeningTest5；244纯套件bad0）+ r2Test692（既有；P150 LogRedactionTest4仍全绿）**；diag定向8/8（DiagExport1/DiagRedaction1/ExportRedaction1/新5）；P016全绿。**F-150-01候选修复（待P150 owner独立复审更新disposition，不自动关闭/非安全认证）**：键规范化tokens点/下划线/连字符/camel+canonical去分隔；SENSITIVE_WORDS+身份/内容边界词元player/chat/seed/coords/host/hostname/server/address/message等+前缀折叠；复合player.name/player_name/chat.*/seed.*/api_key/coords_x/server_name/hostname/player_uuid/access_key/client_secret/auth_token等遮罩；message_key仅rts.*/gtnhrts.*严格白名单保留元数据，reason_code/operation/count/duration/model_name/description良性保留；泛型value/detail/prompt/response/result/raw/text/data/payload/content/input/output/body/arguments无法证明安全一律MASK；值域/IP/IPv6/MAC/HOST:PORT/localhost/常见TLD含example/local/internal/invalid、路径/URL/Bearer加强，反斜杠unicode/百分号/HTML实体解码再查，域边界防误遮；redactConfig递归嵌套Map(深度≤16)/Collection/Object[]≤256不改输入，未知对象/null MASK，敏感父键整值MASK；良性INFO/3/dark/label保留；TraceRedactor不动。**Caveat继续有效**：启发式固有边界（非generic良性键承载任意自然语言原文、未列TLD/单标签自定义hostname/IDN/更深编码不保证；generic保守MASK影响可读性；message_key白名单外可能误遮）；无新语言/配置/API，不改日志落盘/导出结构；未实机/未渗透/无独立reviewer；F-150-01仍须独立复审，P150原NO-GO/非认证保持。

- 任务：仅原 P010 `Redactor.java` + `rtsPureTest/.../core/diag/**` 的 P150 F-150-01 候选修复；未改 P009/API/build/他包/语言/旧测试语义。
- 分支 `pkg/P010-redactor-security-fix`（创建基线 `bfdee16e`，含 P061/P062-hotfix/P132-hotfix；已无冲突 rebase 至交付时最新 `rewrite-v2@c0814c02`，含 P143 security-fix 合入）；实现提交 rebase 后 `969d1ea4`（原 `46d14a91`），本说明后续文档提交见 git log。生产只修改 `src/rtsCore/java/com/gtnhrts/rts/core/diag/Redactor.java`；测试修改 `ExportRedactionTest`（导出 zip 额外覆盖复合键/主机名/嵌套 config 且良性 `label=kept` 保留）+新增 `RedactorSecurityHardeningTest` 5 `@Test`。
- **键规范化/敏感判断**：camelCase/点/下划线/连字符边界统一 tokens + canonical（去分隔符）双层；SENSITIVE_WORDS(token/secret/password/apikey/authorization/cookie/credential/access_key/private_key/client_secret 等) + 身份/内容边界词元(player/playername/username/chat/seed/coords/host/hostname/server/address/message 等) + 前缀折叠形式；`message_key` 显式作为元数据白名单（仅 `rts.*`/`gtnhrts.*` 严格形状或普通非域名值才保留；不合法回落 redactValue）。精确旧 `REMOVED_FIELDS` 仍删除（player/chat/seed/host/... 兼容既有测试），复合字段（player.name/player_name/chat_message/seed_words/api_key/coords_x/server_name/hostname 等）遮罩 `***`；generickey value/detail/prompt/response/result/raw/text/data/payload/content/input/output/body/arguments 等无法证明安全一律 MASK；良性 metadata message_key/reason_code/operation/status/count/duration_ms/model_name/description 普通文本保留。
- **值扫描**：保留 IP/HOST_PORT/URL/Windows&Unix 绝对路径/stacktrace/Bearer/用户路径规则；新增带边界的常见域名/保留 TLD（com/net/org/io/ai/dev/app/example/invalid/local/internal...），`mc.private.example`、`api.private.example:8443`、`server1.local`、`localhost`、MAC/IPv6、email 域名等；反斜杠 unicode `\u002e`、百分号 `%2e`、HTML 数字实体转义先解码检查（防转义绕过）；不以 `ai` 等 TLD 匹配较长 message key 前缀（用后边界防误删 `rts.ai.http.error.auth`）。此仍是启发式，不是任意自然语言/DLP/真实主机名解析认证。
- **嵌套/集合/配置**：`redactConfig` 键也用 hardened isSensitiveKey（含 `rts.ai.api_key`、`rts.ai.server_name`、`rts.core.player_name` 等），值递归嵌套 Map（key 白名单 loose、max depth16、MASK 敏感键/通用键）和 Collection/Object[]（≤256，否则 MASK），未知对象 MASK；不修改输入 Map；String 值仍经 redactValue，Number/Boolean 保留，null→MASK。`redactModule` 保持原语义（值经强化 redactValue）；`redactEvent` 经 hardened fields；`safeException/safeStackRef` 不改。
- **回归**：合成 P150 探针全部复合/下划线键及大量扩展键输出无任何合成敏感值；良性 message_key=rts.ui.invalid 保留；纯域名/IP/转义值 mask；嵌套/集合配置 mask且良性 label保留；真实 zip 导出（DiagnosticExporter/DiagnosticService）敏感复合/嵌套字段全程不出现，原 DiagRedaction/DiagExport/ExportRedaction 测试仍绿。测试仅合成非真实玩家/密钥/地址。
- **验证（本分支）**：定向 `rtsPureTest --tests "com.gtnhrts.rts.test.core.diag.*"` **8/8 PASSED**（既有3+新增5）；P150 `r2Test --tests "com.gtnhrts.rts.security.LogRedactionTest"` 回归绿（全部 P150 26见整树）；最终 rebase `c0814c02`（含P143加固）后ASCII `r2Check --no-daemon` **BUILD SUCCESSFUL 1m27s exit0**：`rtsPureTest` **244 suites/1048 tests/0 fail/err/skip**、`r2Test` **158 suites/692/0/0/0**，合计 **1740 PASSED/0 FAILED**（基线 c0814c02 为1043+692=1735，本包净增5纯测无回归；P016全绿）。早一基线 bfdee 自验1733/0（1041+692）一致。未实机/未联网/未打包。
- **Caveat/未关闭声明**：仅候选修复不自动关闭P150 F-150-01，需独立复审/更新disposition；启发式键名/域名识别有固有边界（未知自然语言原文若放在非 generic 的良性键仍可能保留；非 ASCII 同形/更复杂编码/未列 TLD/单标签自定义hostname等不保证；generic字段 overly conservative MASK可能影响可读性；`message_key` 严格 rts/gtnhrts白名单外降级可能 mask 合法旧自定义key）。无新增语言/配置/API；未改 TraceRedactor（其原有更严格独立实现保留）；未修改日志落盘/导出结构；未实机、未渗透、无独立reviewer。


## 独立安全复审结论（2026-12-25 21:24，杏仁复审文档已并入5e7ee77d，总控接受）
- F-150-01（原Medium conditional）：**原P150报告确认向量 VERIFIED_FIXED**（player.name/player_name/chat.*/seed.*/api_key/coords_x/server_name/hostname/value/detail/prompt等独立探针均被掩或丢弃；良性message_key保留；单轮百分/Unicode转义URL/domain已掩；diag8/8、LogRedaction4/4、整树绿）。**残留heuristic Low不关闭为通用脱敏保证**：新探针发现复合generic键 `prompt_text/input_text/response_body/raw_detail` 及嵌套 `prompt_text/userPrompt` 值仍原样（GENERIC_UNSAFE_FIELDS仅精确canonical匹配，未做前缀/包含）；未列TLD/单标签hostname/IDN/更深编码/良性键中自然语言未知原文不保证；原审计NO-GO/非认证保持，不宣称全面脱敏。