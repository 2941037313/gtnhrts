# P009 · 持久化、作用域、原子写与 WAL

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P009 · 持久化、作用域、原子写与 WAL |
| 模块 / 源集 | `core` + `api`：`rtsApi` 的 `api.data`（共享类型）+ `rtsCore` 的 `core.store`/`core.scope`；纯 Java，零 MC/Forge/GT/LWJGL/Gson（手写规范 JSON）；测试 `rtsPureTest` 无 MC |
| 重要度 / 波次 / 并行组 | P0 / W0 / W0-E |
| 顺序 / 前置 | 见 `03` 顺序 9；前置 P002、P008（`api.data` 另引用 P007 的 `DiagnosticSink`）；后继 P010、P013、P014、P015、P017、P018、P020、P022、P065、P069、P083、P117、P143 |
| 写集 | 新增 `src/rtsApi/java/com/gtnhrts/rts/api/data/**`；`src/rtsCore/java/com/gtnhrts/rts/core/store/**`、`core/scope/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/store/**`；修改：无 |
| 完成后仓库状态 | `ScopeId`/`ScopeKey`/`DataKey`、`DataEnvelope`/`Codec`/`Json`、`DataStore`/`StoreHandle`/`Backup`/`Journal` 可编译；信封/校验/原子写/备份/隔离/过新/超限/单写者/WAL 可纯测；只登记 16 类数据集的 kind/scope/策略，不写业务 codec、不写迁移器（P143）、不写 UI |
| 契约引用 | C09 §1–§7、§9–§10（最高优先）；C07 诊断；`02` §13–§14；`04` §3–§4；`09` ADR-05/16/18；P007 落盘 API。与 `06` 草稿冲突处按 C09 执行并在 §10 报告 |

## 1. 目的与四层边界

**做什么**：冻结数据作用域与容器契约，实现 `DataEnvelope` 编解码、规范 JSON + SHA-256 校验、严格 `Codec` 调用链、数据集 kind 登记与路径构造、原子写/备份/隔离/过新/超限/单写者 CAS、显式恢复、数据 WAL（多 key 提交/启动重放）与意图日志追加基础、`importReadOnly` 校验查询。
**不做什么**：不写旧数据读取/迁移/导入（P143–P145）、不写任何业务 codec（`tasks` 归 P018、`queue` 归 P065、蓝图归 P082/P083 等）、不写配置与 `SecretStore`（P008）、不写诊断总线/脱敏/日志（P010）、不写 UI/导出 zip（P010/P115）、不写 `imports/**` 暂存与回退（P143）、不写世界动作/恢复协调器（P020/P022）；不删旧数据、不自动迁移、不自动重试。
**以什么形式**：`api.data` 的不可变 record/枚举/接口（纯 JDK）；`core.store` 的接口与实现（`DataStoreImpl`/`FileJournal`/`NioStoreFileOps` 等）；`core.scope` 的路径与作用域计算；数据文件为 `.rtsd` JSON 文本（UTF-8 无 BOM，恰 7 个顶层字段），WAL 为 `.wal` JSON 行文件，意图为 `.log` 追加行；不写实现代码进本说明。
**做到什么程度**：`compileRtsApiJava`/`compileRtsCoreJava` 通过；P018/P065/P083/P143 等只写 codec 与调用 `DataStore`/`Journal` 即可获得原子写、备份、隔离、CAS 与 WAL；C09 §5/§6/§7 的顺序与失败策略可由纯测试逐条判定；无 UI、无服务端仍成立。

## 2. 上下文包与接缝（只读）

- 只读：`02` §13–§14、`04` §2–§4、`06` §1–§3/§7（仅作冲突对照，**不按**其旧草稿的 `scopes/sp-*`、6 字段信封、二进制 `RTSD` 容器）、`09` ADR-05/16/18、`C09` 全文、`C07` M6/`RTS-DATA-*`、`C05`（`ScopeId` 的 API 使用）、`P001`/`P008` 落盘说明；不读旧代码、旧数据格式实现或研究备忘录。
- **与 P008**：`config/gtnhrts-r2.cfg`、`SecretStore`、`secrets/` 与配置 schema 归 P008；P009 不读写 cfg/secrets；`config/gtnhrts/r2/` 下的数据文件归 P009（`global/`、`solo/`、`multi/`、`modules/`、`backups/`、`quarantine/`、`journal/`）；`imports/` 归 P143。两者写集不重叠。
- **与 P010/P013/P014**：诊断经 `api.diag.DiagnosticSink` 注入（P009 不依赖 `core.diag`），事件 `seq=0` 由 P010 sink 统一分配、`atMs` 用注入的 `java.time.Clock`；P013 的 fake 文件系统实现本包 `StoreFileOps` 端口；P014 以 `DataRoot.of(gameDir)`、`NioStoreFileOps`、`Clock`、`DiagnosticSink`、`sessionId` 构造 `DataStoreImpl`，并在模块加载前调用 `recoverJournal()`。
- **与业务包**：P018/P065/P069/P083/P117 等用 `DataStore.handle(DataKey, Codec)`/`batch(scope)`/`importReadOnly`；P020 用 `Journal.appendIntent/replayIntents/truncateIntents` 写意图/收据（P020 定记录字段与语义）；P022/P028/P115 用 `recover(...)` 做显式恢复/确认；P143 用 `batch` 提交导入、`StoreHandle`/`importReadOnly` 做回读校验与回退。

## 3. 写集（精确）

```text
src/rtsApi/java/com/gtnhrts/rts/api/data/
  ScopeKind.java  ScopeId.java  ScopeKey.java  DataKey.java  Json.java  DataEnvelope.java
  Codec.java  EncodeContext.java  DecodeContext.java  DataCodecException.java  DataStoreException.java
src/rtsCore/java/com/gtnhrts/rts/core/scope/
  DataRoot.java  ScopePaths.java  ScopeKeys.java
src/rtsCore/java/com/gtnhrts/rts/core/store/
  FailurePolicy.java  KindSpec.java  Kinds.java  KindRegistry.java  StoreFileOps.java  NioStoreFileOps.java
  Backup.java  StoreHandle.java  ReadOnlyHandle.java  DataStore.java  DataStoreImpl.java
  RecoveryAction.java  RecoveryResult.java  Journal.java  FileJournal.java  StoreBatch.java  StoreBatchImpl.java
  CanonicalJson.java  EnvelopeCodec.java
src/rtsPureTest/java/com/gtnhrts/rts/test/store/
  DataEnvelopeChecksumTest.java  DataStoreCorruptTest.java  DataTooNewTest.java  DataVersionTest.java
  CodecStrictTest.java  AtomicWriteFaultTest.java  BackupFailureTest.java  SingleWriterConflictTest.java
  QuarantinePolicyTest.java  FailClosedStoreTest.java  RebuildableCacheTest.java  JournalReplayTest.java  ScopeKeyTest.java
  testkit/{FakeStoreFileOps.java,TestCodec.java,RecordingSink.java}
```
- 同目录只允许新增同族小类型；不写 `core.migrate/**`、`core.module/**`、`core.diag/**`、`api.core`/`api.diag` 类型、`src/main/**`。
- 禁止修改：`build.gradle.kts`、P001–P008 文件、P010–P011 写集、旧源码/旧测试、其它 docs、`VERSION`、`package.ps1`、`.github/**`。

## 4. 契约与类型清单

**A. `api.data`（纯 JDK；跨模块共享，不依赖 Gson/MC/旧代码）**
- `ScopeKind { GLOBAL, SOLO, MULTIPLAYER, PLAYER }`；`ScopeId`：`static global()`、`static solo(String saveFolder)`、`static multiplayer(String host, int port)`（`port` 1..65535；空 host/非法端口抛 `IllegalArgumentException`）、`ScopeId player(UUID uuid)`（仅 SOLO/MULTI 可调用；GLOBAL 抛 `IllegalArgumentException`）；`ScopeKind kind()`、`UUID playerId()`（非 PLAYER 为 null）、`String worldKey()`（SOLO/MULTI 的 `ScopeKey.value()`；PLAYER 取 base；GLOBAL 为 `global`）。`ScopeKey`：仅 `static ScopeKey of(ScopeId)` 生成，`String value()` 为 C09 §3 规范串，`ScopeKey` 不暴露可变构造；`solo` 键 `solo/s_<slug>-<h8>`（`h8=sha256("gtnhrts-r2/scope/v1\0solo\0"+saveFolder)[0:8]`；slug 仅 `[a-z0-9-]`，其余转写，空则 `save`）；`multi` 键 `multi/m_<h16>`（`h16=sha256("gtnhrts-r2/scope/v1\0multi\0"+lower(host)+":"+port)[0:16]`）；PLAYER 键 `<base-key>/players/<uuid>`（小写规范 UUID）。`core.scope.ScopeKeys` 提供路径段校验/解析，不另造第二套键。
- `DataKey(ScopeId scope, int dimension, String kind, String name)`：`NO_DIMENSION = Integer.MIN_VALUE`；`dimension` 是数据集 key 的路径段（`d<dim>`，可为负），不是第五种 scope；`name` 必须匹配 `[a-z0-9][a-z0-9._-]{0,63}`、`kind` 匹配 `[a-z][a-z0-9-]{0,31}`，否则 `DataStore` 抛 `RTS-DATA-010`（`DataStoreException`），不读不写。
- `Json`（纯 JDK JSON 值树，替代 Gson 进入 API）：`interface Json` 内嵌 `record Obj(Map<String,Json> fields)`、`record Arr(List<Json> items)`、`record Str(String value)`、`record Num(BigDecimal value)`、`record Bool(boolean value)`、`record Nil()`；集合不可变；`Json.Num` 仅有限值（`BigDecimal` 构造即拒绝 NaN/Infinity；`-0` 规范为 `0`）。`Codec<T>`：`int dataVersion()`、`Json encode(EncodeContext ctx, T value)`、`T decode(DecodeContext ctx, Json json)`；`EncodeContext(String kind, String scope)`、`DecodeContext(String kind, String scope)`；`decode` 严格模式：未知字段、类型不符、重复键、非法值抛 `DataCodecException`（含 `fieldPath`，如 `payload.rows[3].count`），只产出不可变候选；P009 仅在 checksum 通过后调用 `decode`。`DataCodecException`/`DataStoreException` 为 unchecked：`DataStoreException(code, messageKey, fields)`，`code ∈ RTS-DATA-*`；异常文本不进玩家文案/诊断（诊断只用 `code`/`fields`/`messageKey`）。

**B. `core.store` 类型与关键方法**
| 类型 | 要点 |
|---|---|
| `DataEnvelope<T>` | `record(formatVersion, dataVersion, kind, scope, writtenAt, checksum, payload)`；`formatVersion=1`；`scope`=ScopeKey 规范串；`writtenAt`=`yyyy-MM-dd'T'HH:mm:ss'Z'`（UTC）；`checksum`=`sha256:`+64 位小写 hex（对 `payload` 规范 JSON 字节）；文件顶层恰 7 字段 |
| `Codec<T>` / `EnvelopeCodec` | 业务只实现 `Codec`；`EnvelopeCodec` 负责文件级字段、规范 JSON、checksum、严格解析与版本判定，不解释业务 payload |
| `CanonicalJson` | 手写规范 JSON：键按 `String#compareTo` 升序、无多余空白、非 ASCII 原样、整数无小数点、非整数 `stripTrailingZeros().toPlainString()`、禁止 NaN/Infinity/`-0`、空值 `{}`/`[]`、UTF-8 无 BOM；解析拒绝重复键/尾随内容/非法 UTF-8/BOM |
| `KindSpec` / `Kinds` / `KindRegistry` | `KindSpec(kind, Set<ScopeKind> scopes, boolean dimensioned, FailurePolicy policy, String ownerModule, boolean moduleNamespace, long maxBytes, int keepBackups)`；`FailurePolicy { FAIL_CLOSED, QUARANTINE, REBUILDABLE }`；`KindRegistry` 校验 kind/scope/dimension 组合并给出约束；未登记 kind → `RTS-DATA-010`，不读不写 |
| kind 登记（C09 §2/§5） | 世界（`SOLO`/`MULTIPLAYER`）无维：`queue`、`routes`、`patterns`、`pins`、`disabled`（QUARANTINE，16 MiB）；世界+维：`storage-rules`、`passive-blacklist`、`lines`（QUARANTINE，16 MiB）、`storage-cache`（REBUILDABLE，16 MiB，0 备份）；PLAYER 无维：`tasks`（FAIL_CLOSED，4 MiB）；PLAYER+维：`recovery`、`lp-orders`（FAIL_CLOSED，16 MiB）；GLOBAL：`ui-state`、`prefs`、`blueprint-index`（QUARANTINE，16 MiB）、`blueprints`（QUARANTINE，32 MiB，仅 P082/P083 使用）；模块命名空间：`crops`（owner `crops`，世界+维，QUARANTINE，16 MiB，路径 `modules/crops/...`）。非 REBUILDABLE 每 key 保留最近 2 份备份；单文件上限可收紧不得放宽 >32 MiB；全局深度 ≤32、节点 ≤200,000、单字符串 ≤64 KiB；新增 kind 必须先修订 C09 并改 `Kinds` |
| `StoreFileOps` / `NioStoreFileOps` | 纯端口：`readAllBytes`、`exists`、`size`、`createDirectories`、`list`、`writeNew`（`CREATE_NEW`+写全+`force(true)`）、`forceFile`、`moveAtomic`（同目录 `ATOMIC_MOVE`，不降级普通 move）、`forceDir`、`delete`、`deleteDir`、`isSymbolicLink`；生产用 `java.nio.file`，测试用 `FakeStoreFileOps` 在 tmp 写/force/move/backup/fsync 点注入故障 |
| `DataStore` / `DataStoreImpl` | `handle(DataKey, Codec<T>) → StoreHandle<T>`；`list(ScopeId, int dimension, String kind) → List<DataKey>`（排序、排除 `.tmp-*`/未登记）；`importReadOnly(DataKey, Codec<T>) → ReadOnlyHandle<T>`（只读校验，不写、不备份、不隔离、不改 block）；`backups(DataKey)`；`recover(DataKey, RecoveryAction, Backup)`；`batch(ScopeId)`；`recoverJournal()`；构造参数 `(DataRoot, KindRegistry, StoreFileOps, Clock, DiagnosticSink, String sessionId)` |
| `StoreHandle<T>` | `Optional<T> load()`（每次读盘，不缓存陈旧值；缺失返回空；失败抛 `DataStoreException`）；`String save(T value, String expectedChecksum)`（返回新 checksum；`expectedChecksum==null` 表示期望不存在）；`Backup backup(String reason)`；`void delete(String expectedChecksum)`；`void close()`；单写者，句柄非线程安全，但同一 `DataStore` 内按 key 串行 |
| `Backup` / `RecoveryAction` / `RecoveryResult` | `Backup(String file, String sha256, int dataVersion, String createdAt, String reason)`，`file` 为相对数据根的路径；`RecoveryAction { KEEP_READONLY, REBUILD_FROM_DEFAULT, RESTORE_BACKUP, ABANDON_AND_UNBLOCK }`；`RecoveryResult(boolean accepted, String code, String messageKey)`（`code` 可空） |
| `StoreBatch` | `put(DataKey, Codec<T>, T value, String expectedChecksum)`；`BatchResult commit()`（`changeSetId`、`appliedCount`）；`cancel()`；用于多 key 单逻辑变更；未 `commit` 不落任何目标 |
| `Journal` / `FileJournal` | 数据 WAL：`begin(ScopeId, changeSetId, List<DataKey>, Map<DataKey,String> expected)`、`put(ScopeId, changeSetId, DataKey, String newChecksum, Path stagedFile)`、`commit(ScopeId, changeSetId, int count, String digest)`、`applied(ScopeId, changeSetId)`、`unapplied(ScopeId)`、`prune(ScopeId, int keep)`；意图流：`appendIntent(ScopeId, String jsonLine)`、`replayIntents(ScopeId)`、`truncateIntents(ScopeId, long keepFromIndex)`；记录追加写 + `force`；P009 不解释意图业务字段 |
| `DataRoot` / `ScopePaths` | `DataRoot.of(Path gameDir)` = `<gameDir>/config/gtnhrts/r2`；`ScopePaths.data(DataRoot, DataKey)` 生成 C09 §2 路径：GLOBAL `global/<kind>/<name>.rtsd`；世界 `solo\|multi/<key>/<kind>/<name>.rtsd`（有维加 `d<dim>/`）；PLAYER `solo\|multi/<key>/players/<uuid>/[d<dim>/]<kind>/<name>.rtsd`；模块命名空间 `modules/<owner>/<scope-dir>/[d<dim>/]<kind>/<name>.rtsd`；备份 `backups/<scope-key>/<kind>/<name>/<dataVersion>-<utc>-<sha8>.bak`；隔离 `quarantine/<scope-key>/<kind>/<name>/<utc>-<sha8>.rtsd`；WAL `journal/data/<scope-key>/<changeSetId>.wal` + `staged/<changeSetId>/`；意图 `journal/intent/<scope-key>/intents.log`；解析后用 `normalize().startsWith(root)` 且父链无符号链接，否则 `RTS-DATA-010` |

## 5. 实现规格

**加载顺序（C09 §5，严格按序）**：① key/kind/scope/dim/name/路径合法性（`010`，符号链接/穿越拒绝，不 I/O）→ ② 文件大小 ≤ `KindSpec.maxBytes`（`003`，读前检查）→ ③ 读字节并严格 UTF-8 解码（BOM/非法字节 → `001`）→ ④ JSON 解析：顶层必须是对象、恰 7 个已知字段、无重复/未知、字段类型正确（`001`）→ ⑤ `formatVersion`：`>1` → `002`，`!=1` → `001`；`dataVersion`：`>codec.dataVersion()` → `002`，`<codec.dataVersion()` → `007`（需迁移，不自动改），相等继续 → ⑥ `kind`/`scope`/`writtenAt` 与路径/`ScopeKey` 一致（`001`）→ ⑦ 重算 payload 规范字节并比较 `checksum`（`001`）→ ⑧ 载荷深度/节点/字符串/编码后大小上限（`003`）→ ⑨ `codec.decode` 严格解码（`DataCodecException` → `001`，带字段路径）→ ⑩ 全部通过才返回不可变值。
**失败策略（C09 §5）**：
- `FAIL_CLOSED`（`tasks`/`recovery`/`lp-orders`）：损坏/超限 → 原字节副本入 `quarantine/`（原文件原位保留、不改名）、该 key 置阻塞并记 `001`/`003`；`load` 抛出；`save`/`delete`/`batch` 写该 key 一律 `006`；只能 `recover(RESTORE_BACKUP)`（校验备份信封+checksum+kind/scope → 隔离当前目标 → 原子换回 → 解除阻塞并复读校验）或 `recover(ABANDON_AND_UNBLOCK)`（用户显式放弃：隔离当前目标、解除阻塞，下次 `save(null)` 才写原路径）。`002` → 只读阻塞，不提供恢复（升级 codec 后新进程可读）。
- `QUARANTINE`：损坏/超限 → 同上副本入 `quarantine/`、原字节保留、阻塞并 `001`/`003`；`recover(REBUILD_FROM_DEFAULT)` 或 `RESTORE_BACKUP` 后才可写原路径；`002` → 只读、不改名、不隔离、无恢复，`save` 返回 `006`。
- `REBUILDABLE`（仅 `storage-cache`）：损坏/超限/`002`/`007` → 坏文件移入 `quarantine/` 后不保留（或删除），记 1 条 INFO（`rts.core.data.diag.cache-rebuilt`，`RTS-DATA-001`/`003`/`002` 级别 INFO），`load` 返回 `Optional.empty()`，不阻塞、不告警、不写备份/导出；随后允许 `save(value, null)` 重建。
- `DataStore` 不删 `.bad`/隔离件/备份；`002` 的原件永不被覆盖；所有失败原文件字节保留（除 REBUILDABLE 外），诊断只带相对路径与码，不带地址/玩家名/密钥。
**原子写（C09 §6）**：编码校验（payload 规范字节、大小上限，超限 `003` 且不写）→ 重新校验 key/路径 → 若目标存在：先写备份 `backups/...`（旧完整字节，`force`），备份失败 → `004` 中止、旧目标不动 → 同目录临时文件 `<name>.rtsd.tmp-<pid>-<seq>`（`CREATE_NEW`）→ 写全 + `force(true)` → 同目录 `ATOMIC_MOVE` 替换 → `forceDir` → 成功后才更新 lastGood/检查点、清理超出 `keepBackups` 的旧备份（仅成功写后）；任一步失败：清理临时文件、旧目标与旧 checksum 保留、抛 `004`（可重试），绝不普通 move 回退；启动/打开 key 时忽略并清理 `*.tmp-*`。`delete(expectedChecksum)`：校验当前 checksum 匹配、备份（reason=`delete`）后原子移除，不自动调用。
**并发/单写者（C09 §6）**：同一 `DataStore` 实例内按 `(scope,kind,name)` 串行；`save`/`delete` 在锁内重读当前文件算 checksum，`expectedChecksum` 不匹配（含期望不存在但文件已存在）→ `005`，不写、不覆盖；成功写返回新 checksum；无“后写覆盖”；不假设跨进程/两实例互斥（同一数据根只允许一个游戏进程；不建锁文件），测试用同实例双句柄覆盖冲突与无半文件。`load` 每次读盘；多 key 逻辑变更走 `batch`+WAL，不得连续裸 `save` 假装原子。
**WAL（C09 §7）**：`batch.commit()`：先对全部写入项编码/校验/大小/expected 预检 → 写 staged 文件并 `force` → 追加 WAL `BEGIN`、逐项 `PUT(key,newChecksum,staged)`、`COMMIT(count,digest)`（每行追加+`force`，`digest` 覆盖 BEGIN/PUT 记录）→ 逐 key 备份旧值、原子替换、`forceDir` → 追加 `APPLIED`；预检或 WAL 提交前失败：不写任何目标并抛 `004`/`005`/`003`/`001`；`COMMIT` 后应用失败：WAL 保留已提交状态并抛 `004`，目标可能部分已应用，调用方/启动必须走 `recoverJournal()`，不得当“未发生”。`recoverJournal()`（P014 在模块加载前、且须先于任何 `load`）：扫描 `journal/data/*/*.wal`；无 `COMMIT` → 丢弃该 WAL 与 staged（旧目标保留，WARN `rts.core.data.diag.wal-...`）；有 `COMMIT` 无 `APPLIED` → 先校验全部 staged 文件 sha256 与 `digest`、各 key 当前 checksum（等于 `newChecksum` 视为已应用可跳过；等于 `expected` 则需应用；都不符 → 中止整组）；校验全过才逐 key 备份+原子替换+`forceDir`，再追加 `APPLIED`；校验/坏行不符 → 不重放、不改目标、隔离 WAL 副本、ERROR `RTS-DATA-001`；`APPLIED` 且后续成功写入后按 scope 仅保留最近 2 个已应用 WAL 文件，未结/损坏 WAL 永不删；重放只恢复本地存储一致，**绝不重放世界动作**。意图流：`appendIntent(scope,line)` 追加行+`force`；`replayIntents` 逐行返回，截断的最后一行忽略并 WARN+截断（保留副本），中间坏行停止并告警；P020 在其上实现 Intent/Outcome 语义。
**幂等**：`recoverJournal()`、`recover(...)` 可重复调用（已解除阻塞的 key 再 `KEEP_READONLY` 为 no-op；已应用目标按 checksum 跳过）；`save` 以 checksum 拒绝重放旧期望，不静默覆盖。

## 6. 边界条件表

| # | 情况 | 输入/操作 | 期望 | 测试 |
|---|---|---|---|---|
| 1 | 合法信封 | 规范 payload + 正确 checksum，路径与 scope/kind 一致 | 校验通过、严格解码、返回不可变值；`writtenAt` 由注入时钟生成 | `DataEnvelopeChecksumTest` |
| 2 | 篡改 payload 一字节 | 改文件 payload 或 checksum | `RTS-DATA-001`；不加载、不覆盖、原件保留 | `DataStoreCorruptTest`、`DataEnvelopeChecksumTest` |
| 3 | 版本过新 | `formatVersion=2` 或 `dataVersion>codec` | `RTS-DATA-002`；只读阻塞，`save`→`006`；原件不动、不隔离、不降级 | `DataTooNewTest` |
| 4 | 旧 dataVersion | 文件 `dataVersion<codec.dataVersion()` | `RTS-DATA-007` 需迁移；不自动改不写；原件保留 | `DataVersionTest` |
| 5 | 严格解码/超限 | 未知字段、类型错、重复键、深度>32、节点>上限、单字符串>64 KiB、文件>kind 上限 | `001`/`003`；候选不生效、不写回、原件保留、诊断带字段/上限 | `CodecStrictTest` |
| 6 | 原子写故障 | 注入 tmp 写/force/move/目录 fsync 失败 | `RTS-DATA-004`；旧目标完整、tmp 清理、不更新 handles；重试成功 | `AtomicWriteFaultTest` |
| 7 | 备份失败 | 注入备份写/force 失败 | 中止覆盖、旧文件不动、`004`；不出现半备份 | `BackupFailureTest` |
| 8 | 同 key 并发写 | 两句柄同读一 checksum，先后 `save` | 后者 `RTS-DATA-005` 无副作用；前者值完整；文件可解析；`expected=null` 遇已存在文件同样 `005` | `SingleWriterConflictTest` |
| 9 | 隔离策略 | QUARANTINE 损坏/超限→`save`；`recover(REBUILD_FROM_DEFAULT)`→`save` | 副本入 `quarantine/`、原字节保留、`save`→`006`；确认后写原路径成功；隔离件不自动删 | `QuarantinePolicyTest` |
| 10 | fail-closed | `tasks` 损坏→`save`；`recover(RESTORE_BACKUP)` | 不加载不写、`006`；备份校验通过才原子换回并解除阻塞；坏备份 `004` 不改目标 | `FailClosedStoreTest` |
| 11 | 可重建缓存 | `storage-cache` 损坏/超限/过新 | 丢弃重建、INFO 诊断、`load` 空、不阻塞、无备份/导出；随后 `save(null)` 成功 | `RebuildableCacheTest` |
| 12 | WAL/意图 | 有 COMMIT 无 APPLIED；无 COMMIT；bad digest；意图尾行截断 | 已提交未应用幂等重放；无 COMMIT 丢弃；校验不符不重放、隔离 WAL、旧目标保留；尾行忽略并告警 | `JournalReplayTest` |
| 13 | 非法目标 | 未登记 kind、kind/scope 错配、非维 kind 带维度、`..`/绝对名、符号链接父链 | `RTS-DATA-010`；不读不写、不建目录、诊断不含绝对路径 | `ScopeKeyTest` |

## 7. 施工步骤

1. 核对 C09 与 P007 落盘 API；先写 `api.data`（`ScopeId`/`ScopeKey`/`DataKey`/`Json`/`DataEnvelope`/`Codec`/异常），`compileRtsApiJava` 通过。
2. 写 `core.scope`：`DataRoot`、`ScopeKeys`（哈希/slug/解析校验）、`ScopePaths`（C09 §2 全部路径与穿越/符号链接检查）。
3. 写 `core.store` 基础：`CanonicalJson`、`EnvelopeCodec`、`KindSpec`/`Kinds`/`KindRegistry`、`StoreFileOps`/`NioStoreFileOps`、`Backup`；以固定 JSON 向量测 checksum。
4. 写 `DataStoreImpl`/`StoreHandle`：加载顺序、失败策略、原子写/备份/CAS/隔离/显式恢复/`list`/`importReadOnly`；补齐写入/读取/隔离类测试。
5. 写 `FileJournal`/`StoreBatchImpl`/`recoverJournal`；补齐 `JournalReplayTest`；检查无 MC/Forge/Gson/旧代码 import。
6. 以 `FakeStoreFileOps`+固定 `Clock`+记录 sink 跑纯测试，记录输出并提交 PR；冲突写回执，不改契约。

## 8. 验证命令（可复制）

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。

```powershell
.\gradlew.bat compileRtsApiJava compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.store.*" --console=plain
```
期望：`BUILD SUCCESSFUL`；13 个测试类全通过、0 failed；`rtsPureTest` classpath 无 MC。本包不跑 `r2Test`/实机（纯核心，无运行面）；旧数据导入与实机回退由 P143–P149 覆盖。

## 9. GitHub 交付

- 分支 `pkg/P009-data-store`（从含 P001/P002/P007/P008 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-data): add envelope, scope, atomic store and WAL` 与 `test(r2-data): cover corruption, quarantine and replay`；不合并、不 force push。
- PR 标题 `[P009] 持久化、作用域、原子写与 WAL`；标签 `r2` `wave-0` `priority-p0` `module-core`；里程碑 `R2 W0`。
- 正文按 `04` §5.2：写集、C09 校验顺序/失败策略/写序/WAL 对应、kind 登记表、与 P008/P010/P013/P014/P018/P020/P143 接缝、`rtsPureTest` 输出、未实机、冲突/未解决。

## 10. 红线与回执

- 红线：只写 §3；不写业务 codec、旧数据读取/迁移（P143）、配置/密钥（P008）、诊断/日志（P010）、UI/导出（P010/P115）；不把损坏/过新/超限当空后覆盖；不普通 move 回退、不自动重放世界动作、不自动删隔离件/备份/旧文件；不假设多进程；不引入 Gson（手写 JSON）、新依赖、MC/Forge/旧代码、可变全局静态；不写占位选择、不写工期。
- 冲突/缺口报告（按 C09 写，见回执）：① `06` 草稿的 `scopes/sp-<8>/mp-<12>` 目录、6 字段 scope 对象、二进制 `RTSD` 容器与 C09 §2–§4 的 `solo/`/`multi/`、`s_`/`m_` 键、7 字段信封、JSON 文本冲突，本包按 C09；② C09 §10 把 `ScopeId`/`ScopeKey` 放在 `core.scope`，但 C05 的 `api.plan.ProductionQueue/ProductionOrder` 公开字段引用 `ScopeId`，`rtsApi` 不能依赖 `rtsCore`，故按 05 §4 放 `api.data`，`core.scope` 只留路径/校验；③ C09 §2 布局含 `global/blueprints/<assetId>.rtsd` 而 kind 白名单未列 `blueprints`，本包登记为 GLOBAL 保留 kind（仅 P082/P083）；④ C09 只列 `DataStore` 的 `handle/list/importReadOnly`，为落实 §5–§7 的显式恢复/多 key WAL，本包追加 `backups/recover/batch/recoverJournal` 与 `StoreHandle` 的返回 checksum/`backup`，不改已列语义；⑤ 测试目录按 C09 §11 用 `test/store/**`（C07 §8 的 `test.diag.*` 归 P010）。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决；给后继：P018/P065/P083 只写 `Codec` 并 `DataStore.handle(DataKey, codec)`；P020 用 `Journal` 意图流；P143 用 `batch`+`importReadOnly`；P014 启动先 `recoverJournal()`；P115/P028 恢复必须用户确认后调 `recover(...)`。
