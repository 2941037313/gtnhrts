# P143 · 旧数据格式读取、迁移框架与报告

| 字段 | 值 |
|---|---|
| 包 ID | P143 |
| 名称 | 旧数据格式读取、迁移框架与报告 |
| 模块 | 迁移/质量 |
| 重要度 | P1 |
| 波次 / 并行组 | W7 / W7-A |
| 顺序 | 见 `03` |
| 前置包 | P009（DataStore/Scope）、P010（诊断） |
| 后继影响 | P144、P145、P146、P147、P149 |
| 写集 | `src/rtsApi/java/com/gtnhrts/rts/api/migrate/**`；`src/rtsCore/java/com/gtnhrts/rts/core/migrate/**`；纯测试 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/migrate/**`；MC 兼容测试 `src/minecraftTest/java/com/gtnhrts/rts/migrate/**` |
| 完成后仓库状态 | 可对旧数据目录做只读发现、dry-run、生成报告与备份；可按确认应用；可回退；源文件字节不变；尚未接入各具体数据（P144/P145） |

## 1. 目的与四层边界

**做什么**：为旧 `config/gtnhrts/**` 与 `rtsbuilding` 数据提供统一的只读导入框架：发现源、快照哈希、解析成 DTO、dry-run 报告、应用/备份/回退、冲突策略、逐类报告；为 P144/P145 提供扩展点与公共类型。

**不做什么**：不实现具体 10 类数据的字段映射（P144/P145）；不改/不删旧源；不自动开工/恢复任务；不写新任务状态；不读运行时 live 世界（导入是离线数据读取）；不处理团队/服务端数据（延期，不存在）。

**以什么形式**：`api.migrate` 值对象/接口；`core.migrate` 的 `ImportFramework`、`SourceScanner`、`BackupStore`、`ImportSession`、`Importer` SPI；纯 Java 框架 + 各 importer 由 P144/P145 注册；Gson 2.2.4 兼容；NBT/蓝图解析在 P144 的 MC 适配器。

**做到什么程度**：dry-run 目标零写入；源文件前后 SHA-256/大小一致；报告含每类文件数/记录数/接受/跳过/冲突/拒绝/诊断/目标；应用带 dry-run digest 与确认；失败只回滚本次新建；源与旧目标完好；LP 旧订单只导入为 `NEEDS_ATTENTION` 不重发；测试覆盖损坏/过新/超限/冲突/中断/回退。

## 2. 上下文包

- `06-数据、迁移与回退.md`（数据根、旧 10 类、导入流程）；`contracts/C09-数据、作用域与迁移契约.md`；`contracts/C10`（纯/混合、测试）；`09` ADR-16；`08` 旧数据面。
- `P009`（DataStore/Scope/信封）、`P010`（诊断/脱敏）、`P144`（域 importer）、`P145`（配置/密钥/UI 状态）、`P147`（验收）。
- 旧数据只读路径：`config/gtnhrts/**`（队列/收藏/名单/仓储缓存/产线/农田/恢复/LP 订单/ore sim）、`rtsbuilding-blueprints/`、`config/rts_building/*.cfg`、`logs/gtnhrts/**`（不作为迁移数据，只诊断）。

## 3. 精确写集

```text
src/rtsApi/java/com/gtnhrts/rts/api/migrate/{package-info,ImportMode,ImportReport,ImportDecision,ImportSource,ImportConflict,ImportDiagnostic,ImportKind,Importer,ImportSummary}.java
src/rtsCore/java/com/gtnhrts/rts/core/migrate/{package-info,ImportFramework,SourceScanner,BackupStore,ImportSession,ImportRegistry,LegacyPaths,FileSnapshot,ImportCodec}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/migrate/{ImportDryRunTest,ImportApplyTest,ImportRollbackTest,ImportConflictTest}.java
src/minecraftTest/java/com/gtnhrts/rts/migrate/{LegacyArchiveReadTest,LegacyNbtReadTest}.java
```

**禁止**：改 P009/P010/C09；不复制具体 importer（P144/P145）；不改旧源；不写 `rtsCore` MC import（NBT 解析放 `src/minecraftTest` 或 P144 的 MC 包）；不写团队/服务端。`LegacyPaths` 只定义旧路径常量/枚举，不解析业务字段。

## 4. 类型与契约（要点）

```java
public enum ImportMode { DRY_RUN, APPLY, ROLLBACK }
public enum ImportKind { QUEUE, PIN, FAVORITE, DISABLED, FILTER, BLACKLIST, STORAGE_CACHE, LINE, CROP, RECOVERY, LP_ORDER, BLUEPRINT, UI_STATE, CONFIG, SECRET, OTHER }
public record ImportSource(String rootLabel, Path root, String format, long bytes, String sha256, boolean readable, List<String> warnings) {}
public record ImportDiagnostic(String code, Severity severity, String messageKey, String sourceFile, String recordKey, Map<String,String> args) {}
public record ImportConflict(ImportKind kind, String sourceKey, String targetKey, String reason, List<String> options) {}
public record ImportReport(String importId, long atMs, List<ImportSource> sources, Map<ImportKind,Integer> files, Map<ImportKind,Integer> records, Map<ImportKind,Integer> accepted, Map<ImportKind,Integer> skipped, Map<ImportKind,Integer> conflicts, Map<ImportKind,Integer> rejected, List<ImportConflict> conflictList, List<ImportDiagnostic> diagnostics, String dryRunDigest, boolean applyAllowed) {}
public record ImportDecision(String importId, ImportMode mode, Map<ImportKind,ImportKindPolicy> kinds, ConflictPolicy onConflict, String targetScope, String dryRunDigest, boolean confirm) {}
public interface Importer { ImportKind kind(); String id(); List<ImportDiagnostic> dryRun(ImportContext ctx); ImportSummary apply(ImportContext ctx, ImportDecision decision); }
```

- `ImportFramework`：`discover(sourceRoot)` 只读枚举 + 文件快照；`dryRun(importId, kinds)` 逐 importer 解析、不写目标；`apply(decision)` 校验 digest/源哈希/确认，先备份目标，再在 staging/临时 key 写，全部成功切换/提交，失败只删本次新建 key；`rollback(importId)` 恢复备份。所有写入经 `DataStore`。
- `SourceScanner`：只读、不跟随符号链接出根、大小上限/文件数上限、编码/损坏/过新格式记录诊断，不抛未捕获异常；`FileSnapshot` 记录路径/大小/sha256/mtime。
- `BackupStore`：`backups/imports/<importId>/` 原文件副本 + manifest；保留到用户清理；回退用副本。
- `LegacyPaths`：旧根 `config/gtnhrts`、`rtsbuilding-blueprints`、`config/rts_building`；目标根由 C09；不猜 `targetScope`，由 decision 显式给出。
- `ImportConflict`：默认 `SKIP`（保留目标），可选 `KEEP_BOTH`（追加序号）；不覆盖；同名不同内容走报告；格式过新/损坏/超限拒绝并保留原件。
- `ImportCodec`：Gson 2.2.4 兼容；旧 JSON/Properties 读取由 importer 提供；NBT/蓝图由 P144 的 MC 适配器；框架不依赖 MC。
- 所有 `ImportKind` 报告即使 0 也列出；`applyAllowed=false` 时 apply 拒绝。
- 旧 LP 订单导入标记 `NEEDS_ATTENTION`，不提交、不重发；旧恢复快照只作为参考，不直接复活任务（P144/P146）。

## 5. 不变量

1. dry-run 不写目标目录（只写 `imports/<id>/report.json` 与临时 staging，若实现报告在 imports 下，属允许的报告区）。
2. 源目录只读；apply 前后源文件哈希与大小不变。
3. 没有 digest/confirm 的 apply 一律拒绝；源变化重新 dry-run（`RTS-DATA-009`）。
4. 失败/异常只回滚本次新建的 key；不删用户已有数据；不覆盖旧源。
5. `targetScope` 显式；不自动把单机数据塞进多人/玩家作用域；不自动合并同名服务器。
6. 数据格式版本高于框架支持 → 拒绝并保留原件，不当作空。
7. 不自动开工/恢复/提交；导入后由玩家在 UI/命令确认。

## 6. 边界条件表

| # | 情况 | 输入 | 期望 | 测试 |
|---:|---|---|---|---|
| 1 | dry-run 零写入 | 有效旧目录 | 目标无新 key；仅报告/staging；源哈希不变 | `ImportDryRunTest` |
| 2 | 损坏 JSON | 截断队列文件 | 该文件 rejected + 诊断；其它可继续；源保留 | `ImportDryRunTest` |
| 3 | 格式过新 | dataVersion 大于支持 | 拒绝该类；不覆盖目标；报告 | `ImportApplyTest` |
| 4 | 超限文件 | >上限大小/记录数 | 拒绝并诊断；不 OOM；不部分写 | `ImportApplyTest` |
| 5 | 冲突默认 SKIP | 目标已有同名 | 跳过并报告；目标不变 | `ImportConflictTest` |
| 6 | KEEP_BOTH | 同名不同内容 | 目标保留 + 新条目追加序号；报告 | `ImportConflictTest` |
| 7 | 中途失败 | 第二个 importer 抛错/写失败 | 回滚本次新建；目标旧值恢复；源不动 | `ImportRollbackTest` |
| 8 | 源变化 | dry-run 后改源 | apply 拒绝 `RTS-DATA-009`；重跑 | `ImportApplyTest` |
| 9 | 无确认 | confirm=false | 拒绝；无写入 | `ImportApplyTest` |
| 10 | 目标作用域缺省 | 未给 targetScope | 拒绝；不猜 | `ImportApplyTest` |
| 11 | LP 旧订单 | 有旧 `.order` | 导入为 NEEDS_ATTENTION；不发包/不重下 | `LegacyLpOrdersImportTest`（P144） |
| 12 | 旧恢复快照 | 有 recovery 文件 | 只存参考；不自动恢复/重放 | `ImportDryRunTest` |
| 13 | 回退 | 应用后 rollback | 恢复备份；新增 key 清除；源不动 | `ImportRollbackTest` |
| 14 | 报告缺项 | importer 少报 kind | 框架校验补 0/失败；不静默 | `ImportDryRunTest` |
| 15 | 不读日志为数据 | `logs/gtnhrts` | 忽略/警告；不作为玩家数据迁移 | `LegacyArchiveReadTest` |

## 7. 施工步骤与验证

1. 写 `api.migrate` 与 `core.migrate` 框架；定义 importer SPI。
2. 写 `SourceScanner`/`BackupStore`/`ImportSession`/`ImportRegistry`；用 `FakeFileOps` 测故障。
3. 写纯测试（dry-run/apply/rollback/conflict）；写 MC 兼容测试（旧 NBT/压缩归档只读，不加载世界）。
4. 验证：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.migrate.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.migrate.*" --console=plain
```
5. 与 P144/P145 的 importer 联调由 P147 验收；本包不承诺具体字段迁移成功。

## 8. GitHub / 红线

- 分支 `pkg/P143-legacy-import-core`；PR `[P143] 旧数据迁移框架`；标签 `r2` `wave-7` `priority-p1` `module-quality`；里程碑 `R2 W7`。
- 不写具体域 importer；不改旧源/旧文件；不改 P009/C09；不读运行时世界；不自动开工；不写团队/服务端。回执写 `DONE/BLOCKED`、测试命令/数量、未实机项（旧数据样例需 P147 提供）。
