# P143 · 旧数据格式读取、迁移框架与报告 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `a9da14c`**（包分支 `4d72923`/`d6415e0`/`848017e`；2026-12-24 20:46 总控复核合入；独立 ASCII 镜像 `compileRtsApiJava compileRtsCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 1m42s，**378 PASSED / 0 FAILED** = 纯测试349（既有341+P143新增8：ImportDryRun/Apply/Rollback/Conflict 各2；88纯测试套件bad=0）+ r2Test29（原26+P143新增3：LegacyArchiveReadTest2/LegacyNbtReadTest1；全绿），与豆沙自验定向8/8、MC定向3/3、分支纯349一致无回归；未实机）

> **总控写集裁决（2026-12-24 20:46）**：P143 §3 文件清单省略了 §4 代码直接引用的 `ImportKindPolicy`、`ConflictPolicy`、`ImportContext` 三个公开类型；豆沙在 `api.migrate` 同族补齐（api 13 = 表面10+此3）属 §4 可编译的必要同族类型，**接受该 3 文件偏离**并记录，无其它既有文件/构建/旧源改动。caveat（无域 importer，损坏/过新/记录限额由 P144/P145 importer 报；备份仅旧源不覆盖目标；无跨进程/崩溃恢复、applied登记内存；报告不落盘、不直发P010；mtime夹具0；合成gzip/NBT-like样本只读原样，非真实NBT/世界）保留交接待后继，非阻断，未实机/未打包。
- 分支 / worktree：`pkg/P143-legacy-import-core` @ `.agents/worktrees/P143-legacy-import-core`
- 基线：`rewrite-v2` @ `bafcb07`（最新本地含 P017 合入；派工时远端文档 `0b0aefe` 之后主线前移，按流程取最新本地 `rewrite-v2`）
- 执行者：豆沙（dsh-2）
- 实际写集：仅新增 `src/rtsApi/java/com/gtnhrts/rts/api/migrate/**` 13 文件、`src/rtsCore/java/com/gtnhrts/rts/core/migrate/**` 9 文件、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/migrate/**` 4 测试类、`src/minecraftTest/java/com/gtnhrts/rts/migrate/**` 2 MC 兼容测试；无既有文件/构建/API 其他包/资源/旧源修改。另新增 `docs/r2/progress/P143-legacy-import-core.md` 交接。
- 提交：`feat(r2-migrate): add read-only legacy import framework`、`test(r2-migrate): cover dry-run, conflicts, rollback and legacy reads`、`docs(r2-migrate): record P143 verification and handoff`（以最终 git HEAD 为准）。

## 交付类型

### api.migrate（13，纯值/SPI，只依赖 JDK 与 api.data/api.diag）
- `ImportMode{DRY_RUN,APPLY,ROLLBACK}`、`ImportKind` 16 枚举全项、`ImportKindPolicy{IMPORT,SKIP}`、`ConflictPolicy{SKIP,KEEP_BOTH}`。
- `ImportSource(rootLabel,root,format,bytes,sha256,readable,warnings)`、`ImportDiagnostic(code,severity,messageKey,sourceFile,recordKey,args)`（ERROR/WARN 工厂，args 深拷贝不可变）、`ImportConflict(kind,sourceKey,targetKey,reason,options)`、`ImportSummary(kind,records,accepted,skipped,rejected,conflicts,diagnostics)`（计数非负且 accepted+skipped+rejected≤records）。
- `ImportReport(importId,atMs,sources,files,records,accepted,skipped,conflicts,rejected,conflictList,diagnostics,dryRunDigest,applyAllowed)`：六个计数 Map 紧凑构造全量补齐 16 个 ImportKind 0 项且不可变；`rejectedTotal()`。
- `ImportDecision(importId,mode,kinds,onConflict,targetScope,dryRunDigest,confirm)`：kinds 全量补全默认 SKIP；不校验 targetScope 存在性（由框架拒绝空/未注册）。
- `ImportContext`：importId/kind/mode/atMs/sourceRoot/targetScope/targetScopeId/onConflict/`read(DataKey,Codec)`/`put(DataKey,Codec,T)`/`reportCounts(records,accepted,skipped,conflicts,rejected)`/diagnostics；嵌套 `WriteResult(targetKey,checksum,written,conflict)`。API 不依赖 core.store。
- `Importer`：kind/id/dryRun(ctx)→List<ImportDiagnostic>/apply(ctx,decision)→ImportSummary。
- **契约补全说明**：P143 §4 代码块直接使用 `ImportKindPolicy`、`ConflictPolicy`、`ImportContext`，但 §3 文件清单未列这三个文件；本包在 `api.migrate` 同族补齐为公开顶层类型（共 13 而非清单表面 10），否则 §4 签名无法编译。未新增其他生产类型。

### core.migrate（9）
- `LegacyPaths`：仅旧路径常量与 dataRoots；`isDiagnosticLogOnly` 识别 `logs/gtnhrts`、`logs/rtsbuilding-dev`，日志永不作为数据；不解析业务字段、不猜 targetScope。
- `FileSnapshot(relativePath,bytes,sha256,mtimeMillis)`；`ImportCodec`：独立 SHA-256 hex、P009 CanonicalJson 规范化/哈希、`jsonDataVersion`/`isTooNew`（SUPPORTED_DATA_VERSION=1）、Properties 排序哈希；不引入 Gson 新 API/依赖。
- `SourceScanner(StoreFileOps)` 可注入限额（默认512文件/单文件16MiB）：`scan(root)` 只读、排序、不跟随符号链接（根/子节点跳过并告警）、不可读/超限/缺失根只产 warning 不抛；`read(root,relative)` 拒绝穿越/符号链接/超限；真实适配端用 `NioStoreFileOps`，测试用 P013 `FakeFileOps`。mtime 在 StoreFileOps 端口不可获取，纯夹具快照 mtimeMillis=0（不用于变更判定）。
- `ImportRegistry`：kind 与 id 均唯一，重复/非法注册返回 false 不覆盖；find/all。
- `BackupStore(backupsRoot,StoreFileOps)`：`backupSources(importId,sourceRoot,snapshots)` 读取并校验每个源文件长度+SHA，仍一致后 `writeNew`+`forceFile` 复制到 `backups/imports/<id>/files/<相对路径>` 并写 `manifest.json`（importId/files[path,bytes,sha256]）；非法 id/路径拒绝；manifest 可读；备份保留供用户清理、不自动删。
- `ImportSession implements ImportContext`：每次 importer 运行绑定真实 P009 `DataStore` 和显式 `ScopeId`；`read` 只读目标；`put` 仅 APPLY 允许（DRY_RUN 抛 IllegalStateException 不写）；拒绝跨 scope key；通过 P009 StoreHandle.save 创建新 key；已有目标: 相同内容→冲突记录但跳过，不同内容: SKIP→跳过保留原目标，KEEP_BOTH→保持原名不变，依次探测 `name-2...` 选空 key 追加（名称截断≤64）；从不 save 到已有 key/不覆盖；记录本次新建 key+codec+checksum，`rollback()` 仅按 checksum 删除本次新建 key（倒序），预存目标永不动；失败诊断 fail-closed。
- `ImportFramework`：构造 `(StoreFileOps,DataStore,ImportRegistry,BackupStore,DiagnosticSink,Clock[,SourceScanner])`；`registerScope(ScopeId)` 建立 canonical key→ScopeId 显式注册表（默认仅 global），targetScope 未提供或未注册抛 `RTS-DATA-010`。
  - `discover(root)`：只读扫描存储快照/哈希/warnings（日志根直接忽略并 warning）；返回 ImportSource 列表。
  - `dryRun(importId,decision)`：要求 mode DRY_RUN，逐 kind 按决策 IMPORT 调 importer.dryRun；SKIP/未选 kind 补0；缺少 importer 的选中 kind→ERROR RTS-DATA-006+rejected+applyAllowed=false；importer 抛异常→ERROR RTS-DATA-001+rejected 继续其他 kind；扫描告警转诊断（超限/数量→RTS-DATA-003，其它→RTS-DATA-001）；汇总计数/conflicts/diagnostics/全部 kind 0 项；计算不依赖 atMs 的确定性 `sha256:` 摘要（绑定 importId,targetScope,onConflict,kind策略、源标签/格式/字节/SHA/可读性、计数、conflict、诊断代码/键）；`applyAllowed` 仅无缺 importer/严重扫描问题/rejected。dry-run 不写目标，仅读 P009；不写 report 文件。`lastDryRun(id)` 可取报告。
  - `apply(decision)`：要求 mode APPLY；必须已有同 id dry-run、confirm=true、digest 完全匹配、targetScope/onConflict/kinds 与 dry-run 决策一致、报告 applyAllowed=true，否则 `RTS-DATA-006` 无写入；重新只读扫描并与 dry-run 快照列表（路径/字节/SHA）比较，任何变化 `RTS-DATA-009` 要求重跑；先 `BackupStore.backupSources` 备份旧源（失败 `RTS-DATA-004`）；逐 kind 调 importer.apply；每类 summary 必须非 null 且 kind 匹配；null/不匹配/异常（含写失败）→诊断 RTS-DATA-006/rejected→倒序回滚所有本次会话新建 key（含当前 importer 已写部分），返回 applyAllowed=false 报告，预存目标/旧源不动；成功清除 dry-run 状态、登记 applied 会话、返回 applied 汇总报告。
  - `rollback(importId)`：仅可回滚已成功 applied 且未回滚的 id（否则 `RTS-DATA-006`）；对会话倒序只删本次新建 key（P009 delete expected checksum），不改旧目标、不删备份/源；全部成功返回 applyAllowed=true 报告并移除 applied；删除失败保留状态并汇总 RTS-DATA-004 报告。
- 无具体域 importer、无 LP_ORDER/恢复任务业务实现（归 P144/P145/P146）；生产无 MC/Forge/LWJGL/Gson/旧包/真实磁盘直接访问（仅经 P009 端口），无线程/定时器/静态可变/System.out。

## 测试与验证（独立 ASCII 镜像）

- 环境：`C:\Users\jiran\AppData\Local\Temp\dsh-AcnzbZ\wt-p143-build`（源码副本 + 物理 ASCII `GRADLE_USER_HOME`；JDK25 daemon，Azul JDK17 编译/测试；未改共享、未实机、未打包安装）。
- `.\gradlew.bat compileRtsApiJava compileRtsCoreJava --console=plain` → **BUILD SUCCESSFUL**。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.migrate.*" --console=plain` → **BUILD SUCCESSFUL in 31s，8/8 PASSED / 0 FAILED**：`ImportDryRunTest`(2)、`ImportApplyTest`(2)、`ImportConflictTest`(2)、`ImportRollbackTest`(2)。
- 全量 `.\gradlew.bat rtsPureTest --console=plain` → **BUILD SUCCESSFUL in 36s，349 PASSED / 0 FAILED**（本包新增8；无回归）。
- `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.migrate.*" --console=plain` → **BUILD SUCCESSFUL in 2m28s，3/3 PASSED**：`LegacyArchiveReadTest`(2)（合成 gzip 旧归档、只读字节/哈希/大小/mtime不变、穿越拒绝、诊断日志排除）、`LegacyNbtReadTest`(1)（合成 gzip-NBT-like 二进制保持不透明原样、不解析/不改写/不读真实世界）。仅跑本包定向 r2Test，未跑全量 r2Test。
- 覆盖：dry-run 确定性/全 kind 补零/零目标写/源字节不变；损坏 JSON importer 拒绝仅该类其它继续；tooNew 拒绝；缺失 importer 拒绝不静默；文件超限 RTS-DATA-003 不 OOM；apply 无 confirm/错 digest/缺 targetScope 拒绝且无写；显式Scope真实 P009保存；源变更拒绝 RTS-DATA-009；备份副本+manifest哈希；SKIP保留旧值并报告冲突/fresh写入；KEEP_BOTH保留原值新增 `shared-2` 并报告；第二 importer 写后抛错回滚其已写部分与前一会话新建 key、预存用户数据不变、源/备份完整；成功应用后显式 rollback清新增保留原值/源/备份，二次 rollback拒绝；API 静态无 core 引用，生产无 MC/Gson/磁盘直接 IO/线程。
- **未实机/未接入真实旧数据样例**（P147 提供）；MC 兼容测试仅合成压缩归档/NBT-like 字节，不启动 MC/Forge、不加载世界、不实现 NBT 字段解析（P144 适配器职责）。

## 偏离 / 已知限制 / 给后继

1. **§3/§4 类型缺口**：新增 `ImportKindPolicy`、`ConflictPolicy`、`ImportContext` 三个同族 api 顶层类型以匹配 §4 引用（见上）；若总控要求严格文件数可裁决，但代码无此三类型无法编译。
2. **通用框架不自动理解具体格式**：损坏 JSON/格式过新/记录数上限由域 importer（P144/P145）在 dryRun 中解析并返回 RTS-DATA-001/002/003 诊断和 rejected 计数，框架保证报告/拒绝传播/applyAllowed=false/不写。框架内置 `ImportCodec.isTooNew/jsonDataVersion/canonicalJsonHash` 供 importer 使用，并对扫描文件大小/数量硬限额自动拒绝。未实现统一记录数限额（P143 仅给通用报告计数，域 importer 应设 records 上限）。
3. **备份与原子性 caveat**：`BackupStore` 只复制旧源原件+manifest，不另复制目标旧值；因为 `ImportSession.put` 从不覆盖已存在 key（冲突走 SKIP 或新序号 key），预存目标天然不变。apply 是逐 key 直接 P009 save（无临时 staging key/单一跨 key 事务），失败/异常用补偿式 rollback 删除本次已新建 key；若进程崩溃在 apply 中间则无自动恢复日志，需 P147/后续增强；已成功 applied 的 rollback 依赖同进程内存登记表，不持久化 rollback 状态。
4. **报告与诊断**：ImportDiagnostic 收集在 ImportReport/ImportSession，框架不直接向 P010 DiagnosticSink 发布 ImportDiagnostic 事件（sink 注入并经 ctx.diagnostics 暴露给 importer 诊断使用）；如需写入诊断环由 P144/P147 映射。报告不落盘到 imports/<id>/report.json（规范允许而非强制）；`applyAllowed` 在回滚成功报告表示操作成功而非仍可应用。错误码框架用 RTS-DATA-001/002/003/004/006/009/010 approximations；P143 只硬性冻结 RTS-DATA-009源变化，未逐码冻结建议总控/后继确认。
5. **摘要/变更检测**：digest 绑定源文件路径/字节/SHA/格式及决策/计数/冲突/诊断，不绑定 atMs；源变更检测比较相对路径、bytes、sha256（Fake/StoreFileOps 无 mtime，FileSnapshot.mtimeMillis 夹具为0；真实 Nio 路径可另查 mtime但未纳入快照相等）。同 id 重跑 dryRun 覆盖内存待应用状态；已 applied 的 id 未禁止再次 dryRun/apply（新 apply 会覆盖 applied 登记），后继可加 id 唯一策略。
6. **文件名/路径/Scope**：源相对路径来自 StoreFileOps.list 文件名，未实现完整拒绝异常文件名（BackupStore 跳过 `..`/反斜杠/绝对路径；read 防穿越/符号链接）；目标 key 由 importer 经 ctx 提供且必须属于注册的显式 ScopeId，ScopeId 需调用方 `registerScope`（默认 global）。测试用 P013 `FakeFileOps`/`FakeClock`/`RecordingSink` 仅在 rtsPureTest，不引入生产依赖。真实日志 `logs/gtnhrts` 不纳入数据根，仅 LegacyPaths 判定/测试；文件系统真实读写测试只在 `src/minecraftTest` 用 `@TempDir`，未接触真实存档。
7. **MC 兼容测试范围**：P143 明确“不写 MC import/NBT 解析”，因此两测试只验证压缩归档/gzip-NBT-like 原始字节被只读扫描、哈希快照且原文件不变；没有调用旧 Minecraft NBT 类、没有真实蓝图/玩家/NBT 样例；由 P144/P147 补真实解析/样例验收。未打包、未安装、未实机、未跑全量 r2Test。

## 回执

```text
P143 完成回执（豆沙）
- 结论：DONE_WITH_CAVEAT（API/核心/纯测试8/定向r2Test3/全量纯349通过；待总控复核合入）
- 写集：新增 api.migrate 13（含§4引用但§3未列的3同族类型）+ core.migrate 9 + 纯测试4 + minecraftTest 2 = 28 源码/测试文件；无既有/构建修改
- 测试：compileRtsApiJava compileRtsCoreJava BUILD SUCCESSFUL；rtsPureTest --tests core.migrate.* 8/8 PASSED；全量 rtsPureTest 349 PASSED/0 FAILED；r2Test --tests com.gtnhrts.rts.migrate.* 3/3 PASSED
- 实机：未做（纯核心框架+合成MC兼容读取；无真实旧数据/世界）
- 偏离：三同族API补类型；域格式损坏/tooNew由importer诊断，扫描大小/数量框架硬限额；无跨进程/进程崩溃恢复；BackupStore备份旧源非目标旧值；回退只删本次新建key且applied登记内存；报告不落盘；诊断不直发P010；mtime夹具0；见上handoff详述
- 未解决：无契约阻塞；真实旧数据样例/P144/P145域importer/NBT真实解析/P147验收待后续；等待总控复核/合入/推送
- 给后继：P144/P145 实现 Importer（kind/id/dryRun/apply），使用 ImportContext.read/put 与 ImportCodec 版本/规范哈希，解析损坏/过新自行报 RTS-DATA-001/002/003；P147 注册 domain importer、prepare explicit ScopeId via registerScope、discover→dryRun→玩家确认→apply(digest/confirm)，rollback仅同进程applied；P144 LP订单/恢复只标NEEDS_ATTENTION/参考不提交不重放；不要把api.migrate依赖到core或引入MC到core.migrate
```
