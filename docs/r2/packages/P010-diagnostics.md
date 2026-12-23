# P010 · 诊断、日志、脱敏与失败记录

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P010 · 诊断、日志、脱敏与失败记录 |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java；无 MC/Forge/GT/LWJGL/Gson 新 API/旧包；`rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W0 / W0-F / `03` 顺序 10 |
| 前置 / 后继 | P002、P007、P009；后继 P013、P014、P016、P020、P022、P023、P028、P109、P115、P132、P141、P143、P149、P150 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/diag/**`、`core/log/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/diag/**`、`.../core/log/**`；修改：无 |
| 完成后状态 | 诊断 sink、脱敏、有界环、8MiB×4 轮转、`RtsLog`、zip+manifest 导出可纯测；P014 接线；P013 提供 `LogFileOps` fake；不写 `rtslang`、配置、模块生命周期、UI |
## 1. 四层边界
- **做什么 / 不做什么**：实现 `core.diag` 的 `Redactor`、事件 sink（顺序号/时钟/有界环/丢弃计数/诊断 JSONL）、zip+manifest 诊断导出（脱敏、失败关闭）与 `core.log` 的 `RtsLog`/`LogLevel`/`LogRecord`/`LogSink`/`LogService`/`RotatingLogFile` 及文件端口；不写 `rtslang`（P011）、配置快照（P008）、模块状态机（P008）、任务诊断视图（P023）、UI/导出按钮（P109/P115）、数据导入/玩法数据导出（P143/P149）、数据 WAL（P009）；不建线程、不联网、不上传遥测、不读旧失败日志、不写服务端/团队。
- **以什么形式**：`com.gtnhrts.rts.core.diag` 与 `...core.log` 的纯 Java 类型；`api.diag.DiagnosticEvent/DiagnosticSink/Severity` 直接引用、不重定义；i18n 只输出 key/码，不拼玩家文案；不写实现代码进本说明。
- **做到什么程度**：`compileRtsCoreJava` 通过；脱敏、环满、轮转、写失败、导出成功/失败关闭由纯测试覆盖；P014 注入 `java.time.Clock`、`LogFileOps`、`DiagnosticSink` 与 `ExportEnvironment` supplier 即可用。

## 2. 上下文与接缝（只读）
- 只读：`02` §5/§14、`04` §3.3/§4、`09` ADR-17、`C07` §3/§4/§6（M6、U11）、`C09` §1/§9/§10、P007 `api.diag`、P008 `rts.core.log.level`/`rts.core.log.level.label`、P009 `DiagnosticSink`/`sessionId`/路径边界、`index/packages.csv` P010 行；不读旧代码。
- **P014**：构造 `DiagnosticService`（`<gameDir>/logs/gtnhrts-r2`、`NioLogFileOps`、`Redactor`、sessionId）、`LogService`（`ForgeLogSink`）与 `DiagnosticExporter`（`Supplier<ExportEnvironment>` 由 `ConfigSnapshot`+`ModuleStatus`+版本构成）；把 `ConfigService.value("rts.core.log.level", String.class)` 交给 `LogService.applyLevel`；`/rts2 status` 不读原始事件。
- **P009/P008/P013**：P009 失败只带 `reasonCode`/字段/相对路径；本包不写 `core.store`、不读密钥；P008 快照已把 secret 置 `"***"`，导出仍二次脱敏；`rts.core.log.level` 由 P014 传入，本包校验，非法回 `INFO`+`RTS-DIAG-004`；P013 `FakeClock` 兼作 `java.time.Clock`，`FakeFileOps` 实现本包 `LogFileOps`；本包测试用内联 fake，不依赖后继 P013。
- **P023/P028/P109/P115/P143/P149**：经 `DiagnosticSink` 发事件、经 `DiagnosticExportService` 导出、经 `Redactor` 复用脱敏；不暴露未脱敏数据；`ExportResult.code` 用 `RTS-UI-009` 或 `RTS-DIAG-002`，UI 映射为 `UiResult.code`；P143/P149 只复用脱敏/导出接口，不调本包 `core.store`。

## 3. 精确写集
```text
src/rtsCore/java/com/gtnhrts/rts/core/diag/
  package-info.java Redactor.java DiagnosticService.java DiagnosticExportService.java DiagnosticExporter.java ExportEnvironment.java ModuleExport.java ExportResult.java DiagJson.java
src/rtsCore/java/com/gtnhrts/rts/core/log/
  package-info.java LogLevel.java RtsLog.java LogRecord.java LogSink.java LogService.java LogFileOps.java NioLogFileOps.java RotatingLogFile.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/diag/
  DiagRedactionTest.java DiagExportTest.java ExportRedactionTest.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/log/
  LogRotationTest.java LogServiceTest.java
```
- 上列为新增；同目录只允许新增同族小类型。不新增 `core.store/**`、`rtsApi/**`、`src/main/**`、语言/配置/测试资源；禁止修改 `build.gradle.kts`、P001–P009/P011–P014 写集、旧源码/旧测试、其它 docs、`VERSION`、`package.ps1`、`.github/**`。

## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.rts.core.`）
**API 引用**：`api.diag` 的 `DiagnosticEvent(seq,atMs,moduleId,reasonCode,severity,operationId,sessionId,fields,exceptionClass,stackRef)`、`DiagnosticSink.emit`、`Severity{INFO,WARN,ERROR,FATAL}`；`seq`/`atMs`/`sessionId` 由本包统一填充（调用方传 0/空），`operationId`/`exceptionClass`/`stackRef` 可空；不重定义、不新增 API。

| 本包类型 | 关键方法/语义 |
|---|---|
| `log.LogLevel` / `LogRecord` / `LogSink` | `TRACE/DEBUG/INFO/WARN/ERROR`，`parse` 忽略大小写、非法为空；不可变 `(atMs,moduleId,level,eventKey,fields,exceptionClass,stackRef)`；`LogSink.write(LogRecord)` 供 P014 的 log4j2 镜像，失败只计数 |
| `log.RtsLog` | 接口；`moduleId()`、`isEnabled`、`trace/debug/info/warn/error(String eventKey, Map<String,String> fields)`、`error(..., Throwable)`、空字段重载；不抛异常；每模块一个实例，无静态 logger |
| `log.LogFileOps` / `NioLogFileOps` | `append`（创建/追加并 `force(true)`）、`size`、`exists`、`readAllBytes`、`createDirectories`、`move`（同目录原子、不覆盖）、`delete`、`list`（排序）；NIO 生产实现 |
| `log.RotatingLogFile` | `(dir,prefix,Clock,LogFileOps,maxBytes,maxFiles)`；`append`、`files()`、`writeFailures()`、`droppedLines()`；默认 8 MiB、4；文件 `<prefix>-<UTC yyyyMMdd>-<n>.log`；单行 >16 KiB 丢弃；写/清理失败不抛 |
| `log.LogService` | `(logDir,Clock,LogFileOps,Redactor,DiagnosticSink,LogSink)`；`forModule`、`applyLevel(String)`、`level`、`writeFailures`、`close`；非法级别回 `INFO` 并经 sink 记 `RTS-DIAG-004`；不读 `ConfigService` |
| `diag.Redactor` | 无状态线程安全；`MASK="***"`；`redactFields`、`redactEvent`、`redactConfig`、`redactModule`；字段 ≤32、键 `[a-z][a-z0-9_]{0,31}`（可带 `.` 段）、值 ≤512；敏感键 `***`；地址/玩家/坐标/种子/聊天字段移除；值扫描 IP/host:port/URL/绝对路径；`exceptionClass` 只留安全类名，`stackRef` 只留安全相对引用 |
| `diag.DiagnosticService` | `implements DiagnosticSink`；`(logDir,Clock,Redactor,LogFileOps,sessionId,queueCapacity)`；`emit`、`events()`、`droppedCount()`、`rejectedCount()`、`writeFailures()`、`close()`；默认容量 1024；线程安全 |
| `diag.ExportEnvironment` / `ModuleExport` / `ExportResult` | 环境 `(appVersion,scopes,configRevision,configValues,modules)`；`ModuleExport(moduleId,version,state,reasonCode,missing)`；结果 `(accepted,code,messageKey,sha256,bytes,events,failures,entries)`，失败时 `sha256=null`、`bytes=0` |
| `diag.DiagnosticExportService` / `DiagnosticExporter` / `DiagJson` | 接口 `ExportResult export(Path targetZip)`；实现构造 `(DiagnosticService,Redactor,Clock,LogFileOps,Path dataRoot,Supplier<ExportEnvironment>)`；`DiagJson` 固定键序、UTF-8 无 BOM JSON 转义，不引 Gson 新 API |

## 5. 实现规格
1. **事件**：`emit` 校验 `moduleId`/`reasonCode`/`severity`（非法则 `rejectedCount++` 丢弃）→ `Redactor.redactEvent` → 赋 `seq`（同 sink 从 1 严格递增）、`atMs=clock.millis()`、`sessionId` → 写内存环与 `diag-<UTC yyyyMMdd>-<n>.jsonl`。写前必过 `Redactor`，失败即拒（`RTS-DIAG-002`），绝不落未脱敏字节；环满覆盖最旧并 `droppedCount++`；`events()` 返回按 `seq` 升序的不可变快照；`emit` 永不向调用方抛出。
2. **日志与轮转**：`RtsLog` 按级别过滤、`eventKey` 非空安全、字段脱敏后生成 `LogRecord`，追加 `rts-<UTC yyyyMMdd>-<n>.jsonl` 并镜像 `LogSink`；IO/镜像异常只增计数，不写 `System.out`、不建线程/定时器。两路（`diag`、`rts`）各自 8 MiB、最多 4 个文件，按 UTC 日期+序号淘汰最旧；跨日从 `-1` 起；写前估算超限即切新文件。
3. **导出**：目标必须不存在、不在 `dataRoot` 下、以 `.zip` 结尾；父目录缺失则创建；快照环境后重新脱敏全部事件、ERROR/FATAL 失败投影、配置、模块与版本，生成 `version.json`、`events.jsonl`、`failures.jsonl`、`config.json`、`modules.json`、`manifest.json`（`formatVersion=1`、`redactionLevel="STRICT"`、`appVersion`、`scopes`、`generatedAt`、`counts`、`files[{name,schema,dataVersion,sha256,bytes}]`）；写临时文件 `<target>.tmp-<pid>-<seq>` → `force` → 同目录原子 move；任一步失败清临时文件、目标不出现、保留源；脱敏失败返回 `RTS-DIAG-002`，打包/写盘/目标非法返回 `RTS-UI-009`；成功返回 zip 的 `sha256` 与计数。导出不改源数据、不启用功能。
4. **并发/幂等**：`DiagnosticService.emit`/`events` 同步串行，`seq` 不重复不回退；`applyLevel`、`close` 幂等；`DiagnosticExporter.export` 同实例串行，重复导出到已存在目标返回失败不覆盖；`RotatingLogFile.append` 非幂等；不建后台线程、不异步落盘。
## 6. 错误码（本包新增 `RTS-DIAG-001..004`；导出失败复用 C07 冻结码）
| 码 | 名称 | 触发/语义 |
|---|---|---|
| `RTS-DIAG-001` | `EVENT_DROPPED` | 环满覆盖最旧/溢出丢弃；计数并进入导出 `counts`；不递归刷屏 |
| `RTS-DIAG-002` | `REDACTION_FAILED` | 事件/配置/模块脱敏校验失败；拒写拒导出、清临时文件，不落未脱敏内容 |
| `RTS-DIAG-003` | `LOG_WRITE_FAILED` | 轮转/日志文件/镜像写失败；计数，业务继续 |
| `RTS-DIAG-004` | `LOG_LEVEL_INVALID` | `rts.core.log.level` 非法；回退 `INFO` 并经 sink 记 WARN（不含原始敏感值） |
| `RTS-UI-009` | `DIAG_EXPORT_FAILED` | 复用 C07 §6：打包/写盘/目标非法/脱敏失败导致导出拒绝；UI 映射为导出失败结果 |
## 7. 边界条件表（8 条，每行至少 1 个纯测试）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 字段含 token/secret/password/Bearer、IP、host:port、绝对路径、玩家名/坐标/种子/聊天 | 敏感键值 `***`；地址/路径/敏感语义字段移除或掩码；原文不出现在事件、JSONL、zip、manifest | `DiagRedactionTest`、`ExportRedactionTest` |
| 2 | 字段超过 32 个、非法键、超长值；异常文本/绝对路径堆栈 | 非法键/超长值丢弃，保留前 32 个合法字段；异常只留安全类名/安全相对引用；不抛异常 | `DiagRedactionTest` |
| 3 | `rts.core.log.level` 为 `INFO`/`debug`/`verbose`/空 | 合法值生效并过滤；非法值回退 `INFO` 且仅一条 `RTS-DIAG-004` 诊断；无原始值泄露 | `LogServiceTest` |
| 4 | 连续写入超过 8 MiB、跨 UTC 日、文件数超过 4 | 满 8 MiB 切新序号；跨日从 `-1` 起；同流最多 4 个文件，最旧被清理 | `LogRotationTest` |
| 5 | 注入 `log.append`/`move`/`delete`/镜像失败 | 不向调用方抛出；`writeFailures`/`droppedLines` 增加；事件仍在内存环可读 | `LogRotationTest`、`LogServiceTest` |
| 6 | 环形队列满后持续 `emit`；非法事件（空 reasonCode/非法 severity） | 环仅保留最新 N 条，`droppedCount` 增加；非法事件被拒且不占 seq；seq 不回退 | `DiagExportTest` |
| 7 | 正常导出；目标已存在/在数据根内/写失败/脱敏失败 | 正常：zip 含 6 个固定条目，manifest 逐文件 sha256/字节数一致，`redactionLevel=STRICT`，源不变；失败：返回 `RTS-UI-009`/`RTS-DIAG-002`，无目标/半成品、清临时文件、无未脱敏字节 | `DiagExportTest`、`ExportRedactionTest` |
| 8 | 多线程并发 `emit`/`events()`；重复 `close()`；导出到新目标 | seq 严格唯一递增；无并发异常；`close` 幂等；可重复导出且每次哈希一致（固定时钟） | `DiagExportTest`、`LogServiceTest` |
## 8. 施工步骤
1. 核对 P007 `api.diag` 与 P008/P009 接缝；按 §3 建文件，先写 `LogLevel`/`RtsLog`/`LogRecord`/`LogSink`/`LogFileOps`/`Redactor`。
2. 写 `RotatingLogFile`/`LogService` 与 `DiagnosticService`（环、seq、脱敏、JSONL），用固定 `Clock`+内存 `LogFileOps` 测轮转、跨日、写失败、级别回退、丢弃与并发。
3. 写 `ExportEnvironment`/`ModuleExport`/`ExportResult`/`DiagnosticExporter`/`DiagJson`，测 manifest 哈希、fail-closed、C09 导出脱敏向量；跑 §9 命令并记录输出，提交 PR。
4. 若 P008/P014 接缝缺 API，按 `BLOCKED`/`NEED_SHARED_CHANGE` 回执，不自行改契约。
## 9. 验证命令
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.diag.*" --tests "com.gtnhrts.rts.test.core.log.*" --console=plain
```
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。期望两条 `BUILD SUCCESSFUL`、5 个测试类全通过、0 failed；`rtsCore` 无 MC/Forge/Gson 新 API/旧包 import。本包不跑 `r2Test`/实机（纯核心，无运行面）。
## 10. GitHub 交付
- 分支 `pkg/P010-diagnostics`（从含 P001/P002/P007/P008/P009 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-diag): add diagnostic sink, redaction, rotating logs and export` 与 `test(r2-diag): cover redaction, rotation and fail-closed export`；不合并、不 force push。
- PR 标题 `[P010] 诊断、日志、脱敏与失败记录`；标签 `r2`、`wave-0`、`priority-p0`、`module-core`；里程碑 `R2 W0`；正文按 `04` §5.2 写写集、`RTS-DIAG-001..004`+`RTS-UI-009`、导出条目/哈希、P013/P014 接缝、测试输出、未实机、偏离/未解决。
## 11. 红线与回执
- 红线：只写 §3；不写 `rtslang`/配置/模块/任务/UI/服务端/网络；不建线程/定时器/静态 logger；无 `System.out`；不写未脱敏事件/日志/配置/导出；不导出 `.tmp`/隔离件/密钥；不把 `RTS-DIAG-*` 改义或复用 C07 冻结码；不写占位选择、不写工期。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；命令与通过数；实机未做（纯核心）；偏离/未解决；给后继：P013 实现 `LogFileOps` fake 与 `FakeClock`；P014 接 `DiagnosticService`/`LogService`/`DiagnosticExporter` 并注册 `DiagnosticExportService`；P115/P109 导出只走 `DiagnosticExportService`；P011 提供 `rts.core.diag.*` 与 `rts.core.log.level.*` 键。
