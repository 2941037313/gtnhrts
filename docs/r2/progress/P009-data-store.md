# P009 · 持久化、作用域、原子写与 WAL — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `9b5aa58`**（包分支 `b899066`/`c46382c`/`592cbe7`；2026-12-24 19:22 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 1m，**200 PASSED / 0 FAILED** = 纯测试 199（含 P009 13 类新增 + 既有 P027 等186）+ r2Test1；JUnit XML 49 个纯测试套件 failures=0 errors=0 skipped=0，与豆沙自验175/0一致且无回归。下方 caveat 作为已披露限制保留，非合入阻断）
- 分支 / worktree：`pkg/P009-data-store` @ `.agents/worktrees/P009-data-store`
- 基线：`rewrite-v2` @ `e56ba69`（已含 P008 与 P007 key 修复）
- 执行者：豆沙（dsh-2）
- 最后更新：2026-12-24 19:20（Asia/Hong_Kong）
- 实际写集：新增 33 个生产源文件 + 13 个测试类 + 3 个 testkit = 49 文件；无既有文件/构建/API 改动。
  - `api.data` 11：`ScopeKind`、`ScopeId`、`ScopeKey`、`DataKey`、`Json`（Obj/Arr/Str/Num/Bool/Nil）、`DataEnvelope`、`Codec`、`EncodeContext`、`DecodeContext`、`DataCodecException`、`DataStoreException`。
  - `core.scope` 3：`DataRoot`、`ScopeKeys`、`ScopePaths`。
  - `core.store` 19：`FailurePolicy`、`KindSpec`、`Kinds`、`KindRegistry`、`StoreFileOps`、`NioStoreFileOps`、`Backup`、`StoreHandle`、`ReadOnlyHandle`、`DataStore`、`DataStoreImpl`、`RecoveryAction`、`RecoveryResult`、`Journal`、`FileJournal`、`StoreBatch`、`StoreBatchImpl`、`CanonicalJson`、`EnvelopeCodec`。
  - `test.store` 13 测试 + `testkit/{FakeStoreFileOps,TestCodec,RecordingSink}`。

## 已完成

- **作用域/路径**：`ScopeId.global/solo/multiplayer/player`、`ScopeKey.of`；C09 域分隔 SHA-256 派生 `solo/s_<slug>-<h8>`、`multi/m_<h16>`、PLAYER `<base>/players/<uuid>`；`ScopePaths` 生成 GLOBAL/世界/PLAYER/module namespace、backups、quarantine、WAL、staged、intent 路径；根外/穿越/符号链接/未登记 kind/错误 scope/维度错配 → `RTS-DATA-010` 不读写。16 个 kind（含 `crops` modules/crops、GLOBAL `blueprints` 保留）及策略/限额/备份数按 C09。
- **规范 JSON/信封**：手写 `CanonicalJson` 严格解析（非法/重复键/尾随/BOM 拒绝；字符串转义、整数/小数 canonical），无 Gson；`EnvelopeCodec` 恰 7 字段、规范化 payload 校验 `sha256:`，严格类型/UTF-8/version/dataVersion/identity/checksum、深度≤32、节点≤200000、单字符串≤64KiB；`TestCodec` 与独立 SHA-256 测试向量验证 checksum。
- **读取/失败策略**：`DataStoreImpl.handle` 每次读盘无陈旧缓存；先 key/path/大小→解析/版本/identity/checksum/解码。`FAIL_CLOSED`/`QUARANTINE` 损坏/超限复制原件到 `quarantine/`、原件原位保留、key 阻塞、写/删返回 `RTS-DATA-006`；过新 `002` 与旧 `007` 只读阻塞、不隔离不覆盖；`REBUILDABLE storage-cache` 损坏/超限/版本错隔离副本+删除坏目标、INFO `cache-rebuilt`、无备份、load 空并可重建。
- **原子写/CAS/备份**：编码/大小校验→CAS 比对当前 checksum（缺失/过期 `005`）→有旧值且 keepBackups>0 先备份（临时文件+force+atomic，失败 `004` 中止）→同目录 `*.tmp-<pid>-<seq>` CREATE_NEW+force→`ATOMIC_MOVE`→`forceDir`；失败清临时、旧目标与旧快照保留可重试；成功后 prune 最近 `keepBackups`。`delete` 校验 checksum、先备份再删；`backup(reason)` 返回 `Backup(file,sha256,dataVersion,createdAt)`；无普通 move 回退。
- **显式恢复**：`recover(KEEP_READONLY/REBUILD_FROM_DEFAULT/RESTORE_BACKUP/ABANDON_AND_UNBLOCK,Backup)`；OOM/未授权重建拒绝；恢复备份先按 Backup.sha256 校验原始字节，失败 `004` 不改目标；成功隔离当前损坏件后原子恢复并解除阻塞；不自动删备份/隔离件。
- **WAL/意图/批处理**：`FileJournal` UTF-8 行记录 BEGIN/PUT/COMMIT/APPLIED，`begin/put/commit/applied/unapplied/prune`及 `appendIntent/replayIntents/truncateIntents`；`StoreBatchImpl` 预检全部 key→staged 文件 force→BEGIN/PUT/COMMIT digest→逐 key 备份+原子替换→APPLIED→prune；预检/COMMIT 前失败不落目标；COMMIT 后失败保留 WAL 抛004。`recoverJournal` 扫描 `journal/data/**/*.wal`：未提交丢弃 WAL+staged；已提交未 APPLIED 校验 digest/count、staged 信封 checksum、目标当前 checksum 与 expected 后幂等应用（已等于新值跳过）并写 APPLIED；坏 digest/坏 staged/目标冲突隔离 WAL 副本、不改目标；未提交/已应用/已应用成功写后按 scope 保留最近 2 个已应用 WAL。意图流尾行残缺忽略+WARN+截断保留完整行，中间坏行停止告警。绝不重放世界动作。
- **测试**：13 个纯测试类 + 3 个 testkit（真实临时目录注入 move/force/backup/read 故障、固定时钟、内存记录 sink、严格小 codec）。

## 验证证据（独立 ASCII 镜像）

- 环境：`C:\Users\jiran\AppData\Local\Temp\dsh-AcnzbZ\wt-p009-build`（源码副本 + 物理 ASCII `GRADLE_USER_HOME`；Gradle daemon JDK25，编译/测试 Azul JDK17；未改共享 worktree、未打正式包/安装）。
- `.\gradlew.bat compileRtsApiJava compileRtsCoreJava --console=plain` → **BUILD SUCCESSFUL**（19:11 首次编译通过、后续测试随改重编通过）。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.store.*" --console=plain` → **BUILD SUCCESSFUL in 20s**，**13 tests completed / 0 failed**：
  AtomicWriteFaultTest、BackupFailureTest、CodecStrictTest、DataEnvelopeChecksumTest、DataStoreCorruptTest、DataTooNewTest、DataVersionTest、FailClosedStoreTest、JournalReplayTest、QuarantinePolicyTest、RebuildableCacheTest、ScopeKeyTest、SingleWriterConflictTest。
- 全量 `.\gradlew.bat rtsPureTest --console=plain` → **BUILD SUCCESSFUL in 22s**，**175 PASSED / 0 FAILED**（162 基线 + P009 13）。
- 静态边界：生产 33 文件仅 import JDK 与 `com.gtnhrts.rts.api.*`、本包/`core.scope`；无 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts.*`/`core.diag`/`core.migrate`/UI/线程/日志/静态可变状态。
- 未跑 `r2Test`（按 P009 §8 不要求）；**实机未做**（纯核心存储，无 MC/UI 运行面；旧数据只读导入/回退由 P143–P149 覆盖）。

## 偏离与已知限制（须后续实现/总控知悉）

1. 按 C09 权威落地，未采用 `06` 旧稿 `scopes/sp-*`、6 字段信封或二进制容器；类型新增位置/扩展方法按 P009 §10 报告（`ScopeId/ScopeKey` 在 `api.data`，`DataStore` 追加 backups/recover/batch/recoverJournal，测试用 `test.store`）。kind 登记含 GLOBAL `blueprints` 保留、模块 `crops`。
2. `ConfigOption`/P008 等不属于本包；P009 不读写 `gtnhrts-r2.cfg`/SecretStore/配置 schema；`imports/` 也未实现。
3. **WAL 实现选择**：`FileJournal` 追加通过读取现有内容→同目录临时文件写入完整内容→force→ATOMIC_MOVE（而非 OS O_APPEND），保证旧 WAL 完整不出现半行；staged 文件名携带目标相对路径 Base64，作为恢复期定位目标的元数据；COMMIT digest 覆盖 BEGIN/PUT 行。`recoverJournal` 的应用路径已验证幂等，但恢复应用前未重新生成旧目标备份（正常 `save/batch` 路径有备份）；如需“恢复前备份旧目标”应补在 P014/P022 调用层或后续增强。
4. **恢复校验粒度**：`RESTORE_BACKUP` 校验备份文件存在 + `Backup.sha256` 与字节全量 SHA-256 相等；未重新用业务 Codec 解码备份（`recover` 签名不含 codec）。因此备份截断/内容不一致会被拒，但备份自身若是合法哈希的旧格式数据仍由下一次 `load` 按版本码处理。`ABANDON_AND_UNBLOCK`/`REBUILD_FROM_DEFAULT` 删除原目标前复制原件到隔离（若复制失败则忽略隔离错误仍继续——极端情况下可能无隔离副本，属保守失败点）。
5. **内部接缝签名自定**：`StoreFileOps`、`Journal`、`FileJournal`、`StoreBatch`、`DataEnvelope<T>`/`DataCodecException`/`DataStoreException` 访问器为满足 §4 语义设计；P013 fake 可按该端口实现，P018/P065/P083/P143/P020 只需 `Codec`/`DataStore`/`Journal` 与异常 code。`EnvelopeCodec.encode/decode` 为 `public static` 工具，非冻结 API。
6. `Json.Num` 禁止 NaN/Infinity（BigDecimal 本身不表示）；`-0` 归一为 `0`；规范排序/编码覆盖整数、小数、Unicode。`KindRegistry` 为静态白名单+可注册同族 spec（新增 kind 需修 C09）；`crops` 目录形如 `modules/crops/solo/s_.../d0/crops/<name>.rtsd`，GLOBAL 路径 `global/<kind>/<name>.rtsd`。
7. 未实机、未验证跨进程/多实例互斥（C09 规定同一数据根仅一个游戏进程）；文件故障注入使用真实临时目录包装，非虚拟挂载。

## 回执

```text
P009 完成回执（豆沙）
- 结论：DONE_WITH_CAVEAT（编译、13 类纯测试、全量 175 绿；待总控复核合入；有限制见上）
- 写集：新增 33 生产 + 13 测试 + 3 testkit = 49 文件；无既有源码/构建/API 改动
- 测试：compileRtsApiJava+compileRtsCoreJava BUILD SUCCESSFUL；rtsPureTest --tests test.store.* 13/13 PASSED；全量 rtsPureTest 175 PASSED / 0 FAILED
- 实机：未做（纯核心）
- 偏离：C09 路径/JSON/WAL 实现；recover 前不备份旧目标；RESTORE_BACKUP 仅全量 sha256 校验；内部方法签名自定
- 未解决：上述 WAL 恢复备份增强非契约阻塞；等待总控复核/合入与远端推送
- 给后继：P018/P065/P083 实现 Codec 调 handle；P014 启动先 DataStoreImpl.recoverJournal；P020 用 Journal 意图流；P143 用 batch + importReadOnly；P115/P028 用户确认后 recover。
```
