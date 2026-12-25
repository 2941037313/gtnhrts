# P083 · 蓝图库、版本、重命名、删除恢复、编辑撤销重做与配额 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `1cc0857`**（最终clean分支 `pkg/P083-blueprint-library @ b97f3c3`，基于/merge最新8367c85与docs b39725e；提交 `9f7d43d` feat / `159f66c` test / `9d65585` fix串行公开入口 / `394f5e2` docs / merges；2026-12-25 13:04 总控复核合入；最新含P076/P080/P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsArchitectJava r2Check --no-daemon` BUILD SUCCESSFUL 1m58s，**1246 PASSED/0 FAILED** = 纯测试803（既有，189套件bad0）+ r2Test443（既有422+P08321：Index4/Rename3/DeleteRestore4/UndoRedo4/Quota2/Recovery4；全部bad0；P016 ArchUnit/语言/源规则全绿）；与年糕自验1246一致无回归。diff相对b39725e 28路径=architect.blueprint.library17生产+en/zh architect.blueprint.library.lang各13键+src/test6类21+fixture+交接/README（合并保留总控总览），仅本包无P009/P079-P082/API/build/旧源修改；生产无直接文件IO/随机/墙钟/MC/Forge/Gson/旧包，synchronized公开入口；真实P009 DataStoreImpl+Nio/WAL/备份/QUARANTINE/故障注入测试。实现：immutable模型+BlueprintLibraryService统一入口(list/get/view/readCurrent/add/replaceContent/rename/setTags/setDescription/delete/restore/purge/switchVersion/undo/redo/recoverFromBackup/openEditSession/commitEdit/issuePurgeToken/backupIndex/backupAsset)，失败Result不抛；Codec dataVersion1严格未知/缺失拒绝；持久化root `BlueprintLibrary(index+histories)`→`blueprint-index/index`，内容经P082 canonical bytes+P079校验、P009 base64信封→`blueprints/<assetId>`/`.v<n>`；add同sourceHash幂等/活跃重名大小写002/assetId bp-sha12；replaceContent归档旧current+新版本≤16；switchVersion批归档旧current/切current/删target归档不丢旧版本；undo/redo提交式双栈≤32含SWITCH_VERSION完整内容/元数据冲突002原子拒/新编辑清redo/删除清栈；delete软删清历史保留内容释放活跃配额/名称；restore查重名/可读/配额；purge仅软删+一次性token成功消费/索引先移再删内容失败留orphan；损坏索引QUARANTINE只读空库保原字节，损坏/缺失内容UNREADABLE不删不转空，孤儿不自动清；显式recoverFromBackup校验恢复；配额资产512/总1GiB/版本16/索引4MiB/标签16×24/说明512/单资产16MiB；P010脱敏诊断。**总控接受披露/偏离**：C09未定义库根/历史codec，库根blueprint-index/index及内容外层严格{format,formatVersion,payload(base64)}包装、配额按P009 envelope字节计；P009无公开checksum getter，如P077用EnvelopeCodec固定时间戳重算CAS；StoreBatch无delete，purge删除失败仅留orphan报告不自动清、不会索引→缺失；CAS DATA-005映射LIB-006其它透传；索引envelope>4MiB只读隔离LIB-003/purge无效tokenLIB-004/recovery失败LIB-005；服务嵌套Result<T>(ok,value,code,messageKey,revision,detail)，recoverFromBackup index/current备份，session为只读投影+commitEdit委托直接编辑未单独测；512文件/1GiB重型配额未压测；无世界/客户端/旧库导入（P143/P147）/P110/P112/P093未接；无独立reviewer仅总控/未实机/未打包/未递增版本)
- 分支 / worktree：`pkg/P083-blueprint-library` @ `.agents/worktrees/P083-blueprint-library`
- 执行者：年糕（dsh-3）
- 从 `rewrite-v2@cfb8b35` 新建；最终合并基线 `rewrite-v2@8367c85`（含 P076/P080/P100/P038/P096/P054/P077/P082/P079/P009 等），最终 HEAD 见回执。

## 实际写集（严格 §3）

- `src/rtsArchitect/java/com/gtnhrts/rts/architect/blueprint/library/**` **17 生产文件**：
  `package-info, LibraryCodes, BlueprintLibraryLimits, BlueprintAssetMeta, BlueprintVersion, BlueprintAsset, BlueprintLibraryIndex, BlueprintLibrary, BlueprintEditOp, EditHistory, BlueprintEditSession, BlueprintLibraryQuota, BlueprintLibraryCodec, BlueprintLibraryStore, BlueprintLibraryService, BlueprintLibraryView, BlueprintLibraryDiagnostics`。
- `src/test/java/com/gtnhrts/rts/architect/blueprint/library/**`：**6 测试类 21 @Test + `LibraryFixture`**：
  `BlueprintLibraryIndexTest` 4、`BlueprintLibraryRenameTest` 3、`BlueprintLibraryDeleteRestoreTest` 4、`BlueprintLibraryUndoRedoTest` 4、`BlueprintLibraryQuotaTest` 2、`BlueprintLibraryRecoveryTest` 4。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/architect.blueprint.library.lang`：各 **13 键**（nameInvalid/nameConflict/quotaExceeded/assetState/recoveryFailed/revisionConflict/editNotApplicable/contentInvalid/deleted/restored/purged/unreadable/orphan；UTF-8 无 BOM，键集 diff0）。
- 本交接 + README。未改 P009/P010/P079–P082/API/build/CI/旧代码/旧库；未直接 `Files.write`/FileOutputStream/FileWriter；无 MC/Forge/GT import、无网络、无旧库路径读取、无静态可变状态；服务入口实例同步（单写者串行）。

## 实现摘要

- **不可变模型/规则**：
  - `LibraryCodes` 冻结 `RTS-LIB-001..008` 与 13 个双语 key；不新增/改动 C06/C09 错误码。
  - `BlueprintLibraryLimits`：MAX_ASSETS512、MAX_TOTAL_BYTES1GiB、MAX_VERSIONS_PER_ASSET16、MAX_NAME_CHARS64、MAX_TAGS16、MAX_TAG_CHARS24、MAX_DESCRIPTION_CHARS512、MAX_UNDO_DEPTH32、MAX_INDEX_BYTES4MiB、MAX_BLUEPRINT_BYTES16MiB、MAX_CELLS262144、MAX_DIM512。
  - `BlueprintAssetMeta`（assetId/name/description/tags/format/sourceName/sourceHash/cellCount/missingCount/createdAt/updatedAt；仅元数据无方块/隐私）；`BlueprintVersion`（version/createdAt/sourceHash/contentDigest/origin/current）；`BlueprintAsset`（meta/currentVersion/versions/deletedAt Optional，版本严格递增、恰好一个 current）；`BlueprintLibraryIndex`（revision/assets/orphanAssets）；`BlueprintLibrary`（持久化根=index+histories，空历史省略）；`BlueprintLibraryView` 只读投影含 deleted/unreadable/contentBytes/totalBytes/quarantineCode/messageKey。
  - `BlueprintEditOp` RENAME/TAGS/DESCRIPTION/SWITCH_VERSION + inverse；`EditHistory` 双栈 top=末尾、深度32、溢出丢最旧并报告、undo/redo 返回新 history（不可变）；`BlueprintEditSession` 会话投影；`BlueprintLibraryQuota` Usage(activeAssets,activeContentBytes,indexBytes,totalBytes) + within/summary（软删除不计活跃，仍占盘）。
  - `BlueprintLibraryDiagnostics` 经 P010 DiagnosticSink：仅 assetId/operation/libraryRevision/code/messageKey/detail（截断≤120）等脱敏字段，绝不写名称/说明/内容/BE/库存/玩家。
- **`BlueprintLibraryCodec`**（P009 `Codec<BlueprintLibrary>`，dataVersion=1）：
  - 根严格字段 libraryRevision/assets/orphanAssets/histories；资产严格 meta/currentVersion/versions/deletedAt；未知/缺失字段、错类型、越界、重复 assetId、非法时间戳/版本顺序/标签/名称、history 引用不存在/已删资产、非空 history 超32等均抛 `DataCodecException`（经 P009 成为隔离/损坏）。
  - 嵌套内容 codec `Codec<Blueprint>`：外层严格 `{format:"R2_JSON",formatVersion:1,payload:base64}`；先 `BlueprintModel.isValid`，经 **P082 `R2JsonFormat.write`** 生成 canonical R2 JSON（≤16MiB），解码 base64 后必用 **P082 `R2JsonFormat.read`** 重新解析并要求成功+模型有效；不重写 P082 编码器/格式。`sourceHash` 来自 P082/P079，`contentDigest` 为 P009 envelope payload checksum（经 `EnvelopeCodec` 公开 helper）。
- **`BlueprintLibraryStore`**（仅 P009 API，无文件 IO）：
  - keys：`DataKey(GLOBAL,NO_DIMENSION,"blueprint-index","index")`；内容/归档 `DataKey(GLOBAL,NO_DIMENSION,"blueprints",assetId / assetId+".v<n>")`。`NioStoreFileOps` 仅在测试 fixture 注入真实 tmp DataStoreImpl；生产不碰文件系统。
  - CAS checksum：用 `EnvelopeCodec.encode/decode`（固定 writtenAt）从已解码值重算 canonical payload checksum；`saveIndex`/单 key；`commit` 用 P009 `batch(GLOBAL)` 同批 PUT 索引+内容/归档，expectedIndexChecksum + 每个内容的 expectedExisting checksum（新 key null），失败预检清理/应用失败保留 WAL 由 P009 recoverJournal 重放。
  - `load` 经 `StoreHandle.load`；任何 `DataStoreException`/运行时损坏→隔离态（library empty/quarantined，保留原字节不写）；`blueprint-index` 编码 envelope >4MiB 亦视为隔离只读（不调用 save）；孤儿通过 `DataStore.list(GLOBAL,NO_DIM,"blueprints")` 对照索引当前+非current归档引用集计算，不删除文件；`blueprints` 乱序/孤儿只报不清理。
  - 备份/恢复仅 `StoreHandle.backup`/`DataStore.backups`/`DataStore.recover(RESTORE_BACKUP,Backup)`；`recoverJournal` 委托 P009；无自动恢复。
- **`BlueprintLibraryService`**（唯一入口，`synchronized` 单写者；所有业务失败返回 `Result<T>` 不抛；返回含 revision/code/messageKey/detail）：
  - 名单：`list(includeDeleted)`, `get`, `view`, `readCurrent`, `add`, `replaceContent`, `rename`, `setTags`, `setDescription`, `delete`, `restore`, `purge`, `switchVersion`, `undo`, `redo`, `recoverFromBackup`；另 `openEditSession`/`commitEdit`、`issuePurgeToken`、`backupIndex`/`backupAsset`/`indexBackups`/`assetBackups` 为显式操作辅助。
  - `add`：P082 规范化内容/有效模型先验；同 `sourceHash` 活跃资产幂等返回原资产、不建版本不增 revision（在名称/标签校验前查）；活跃重名（大小写不敏感）002；分配 `assetId="bp-"+sha256("r2-blueprint-asset/v1\0"+sourceHash+"\0"+createdAt+"\0"+seq)[0:12]`，避免索引/内容文件碰撞且不复用；初始版本1；写 index+current 经 batch/WAL；同步更新配额（资产数/总字节/索引/标签/说明/单资产16MiB）。
  - `replaceContent`：归档旧 current 到 `.v<oldVersion>` + 写新 current + 追加版本（版本号 max+1，≤16，超限003 零写）；旧版本保留；contentDigest/sourceHash/format/cellCount/missingCount 更新；batch/WAL。元数据/历史保留（历史引用旧版本仍可 switch/undo/redo）。
  - `rename`/`setTags`/`setDescription`：仅元数据、单 key saveIndex；名称 trim+NFC 1..64 拒绝控制字符；标签 trim+NFC 去重排序≤16/每个≤24；说明 NFC≤512；无变化幂等 no-op；每次变更 revision+1、updatedAt=Clock UTC，记录 op 清空 redo，栈满丢最旧并 info；冲突/无效零写零 revision。
  - `switchVersion`：目标须存在且非当前；batch 写旧 current 到 `.v<old>`、目标版内容写入 current、更新版本 current 指针与 history（push SWITCH_VERSION）、revision+1；提交后删除 `.v<target>` 归档（失败留孤儿只读诊断，不破坏当前）；不新建/不删版本记录。`undo`/`redo` 对 SWITCH_VERSION 反向/正向完整移动内容+归档+history，冲突或空栈/已删原子拒绝且不写。
  - `delete`：软删除写 deletedAt 墓碑，清 history，保留内容/版本，释放活跃配额与名称；重复 delete 幂等；`restore` 校验名称未被新活跃资产占用（002）、当前内容可读、配额（活跃资产/总字节/索引）后清墓碑、history空；重复 restore 幂等；delete/restore 不入 undo 栈。
  - `purge`：仅已软删资产、需 服务 `issuePurgeToken(assetId)` 的一次性 token 且成功才消费；先保存移除索引+history 的 revision+1 索引（失败零进一步删除），随后经 P009 `delete` 删 current+所有 `.v<n>` 内容（单删失败仅留孤儿并诊断，不恢复/不自动清）；P009 备份保留；重复 purge/旧 token 004。
  - `recoverFromBackup(assetId, Backup, confirm)`：`confirm=false` 或 null backup→005；`assetId==null/blank` 显式恢复索引备份（P009 RESTORE_BACKUP 校验 hash/路径，恢复后需非隔离）；非空 assetId 恢复该资产 current 内容备份并验证可读+模型有效，失败005；不自动恢复/不自动回滚。`backupIndex(reason)`/`backupAsset(assetId,version,reason)` 仅辅助显式备份（version<=0=current，>0=归档）。
  - 内容可读性：`view` 逐活跃/已删资产检查 current 及非current归档；缺失/校验失败/损坏→unreadable=true 不删文件不转空；`readCurrent` 已删→004，缺失→RTS-DATA-001 + unreadable key，损坏→存储码；`openEditSession` 已删→007；`undo`/`redo` 空栈/不可逆/已删→007、名称冲突002、CAS→006；`readCurrent`/`view` 均以 P009 QUARANTINE 只读优先级保护损坏索引。

## 验证证据（最终基线 rewrite-v2@8367c85，最终 HEAD 见回执）

- 环境：`%TEMP%\gtnhrts-p083-ascii` ASCII 镜像，JDK25.0.1，GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-ascii`；测试使用 `@TempDir` 真实 tmp root + 自写 `MutableClock`/`RecordingSink`/`InjectableOps`(委托 NioStoreFileOps 故障注入) + 真实 `DataStoreImpl`/`Kinds.all`/`KindRegistry`，非 mock 持久化。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.blueprint.library.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m29s**；**21/21 PASSED**（Index4/Rename3/DeleteRestore4/UndoRedo4/Quota2/Recovery4；0 failed/error/skipped）。
- 合并最新主线（P080+P076）`8367c85` 后整树：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 3m15s**；纯测试 **803/803 PASSED**（189 纯套件 bad0，含 P076 新增6）；`r2Test` **443/443 PASSED**（99 类 = 集成基线422 + P083 6类21）；总 **1246/1246 PASSED**。P080/P076 合并后无回归。
- 语言 en/zh 各 **13** 键 diff0；生产 17 文件仅 import api.blueprint/data/diag、archcore模型、Java标准库、P082 format、P009 core store（No MC/Forge/Gson/旧 com.gtnhrts/文件IO/网络/随机/墙钟/静态可变）；service 23 个公开入口 synchronized。

## 覆盖边界表（§7 #1~#10）

1. 空/超长/控制字符/活跃重名/并发 CAS：测试覆盖 001/002/006；无效/冲突零写零 revision；CAS 另用 stale checksum 直接 store 验证 006 且不覆盖；重复 rename 同值幂等。
2. 同 sourceHash 重复 add 幂等（不增版本/配额/revision）；同名不同内容 002；sourceName/sourceHash 显式覆盖测试。
3. 软删后内容/索引保留、恢复清 history、配额活跃计数回到原值；重复 delete/restore 幂等。
4. 删除释放名称→新资产占用同名→恢复旧资产 002，不自动改名；新资产删除后旧资产恢复成功。
5. replaceContent 追加版本、旧当前归档、switchVersion 归档并切 current、旧版本不丢；16 版本上限第17次003零写；switch undo/redo 正向/反向归档/当前/版本指针验证。
6. rename/tags/description/switch undo/redo、新编辑清 redo、深度32丢最旧、空栈/已删007、旧名冲突002原子不变、重启后 history 仍持久。
7. 配额：tags计数/长度、description长度、版本数 service 003 零写；资产数/总字节1GiB/索引4MiB边界纯 quota 测试；deleted不计活跃；purge释放；索引bytes由 store 保存/加载强制（4MiB过限隔离/拒写）。
8. 损坏索引 QUARANTINE 只读空库、损坏字节原样保留、add 拒绝；显式索引备份恢复通过；内容损坏标 UNREADABLE、readCurrent 拒绝、内容备份恢复；孤儿文件列出、不自动删、编辑不吸收。
9. 多 key add 在 batch 应用阶段注入 moveAtomic IOException→RTS-DATA-004；随后 `recoverJournal()` 重放 WAL，重启核对：无“索引指向缺失内容”（资产为1或2且全部可读）。
10. 所有写经 P009 DataStore（handle save/delete/batch/backup/recover），生产无直接文件写；无旧库路径/文件读取；名称 sanitize/NFC/控制字符拒绝，无路径拼接；测试根均在 `@TempDir`。

## CONTRACT-GAP / 偏离披露

1. **持久化根**：C09 指定 `blueprint-index/index`/`blueprints/<assetId>`；本包将 `BlueprintLibrary`（index+histories）存于 `blueprint-index/index`，`BlueprintLibraryIndex` 保持三字段投影；`histories` 必须随索引持久化以支持重启后 undo/redo，但字段未在 C09 登记。内容 `blueprints/<assetId>` 的 P009 payload 逻辑为 P082 R2 JSON，外层为严格 `{format,formatVersion,payload(base64)}` 包装（为满足 P009 codec 只能返回 Json 树），不是裸 R2 字节文件；单资产真实 R2 payload 仍≤16MiB，base64+envelope 后<P009 blueprints 32MiB。配额 `activeContentBytes/indexBytes` 以 P009 envelope 字节计（含 codec 包装/信封开销），不是纯 R2 载荷字节；`MAX_TOTAL_BYTES=1GiB` 总用量为这些磁盘口径字节和。
2. **P009 无公开 checksum 读取面**：`StoreHandle.load` 仅返回值，无 envelope checksum getter；本包仿既有 P077 模式用 `EnvelopeCodec.encode/decode` 固定时间戳重算 canonical payload checksum 做 CAS/expectedChecksum；未改 P009。
3. **批量无删除操作**：`StoreBatch` 只有 put/commit/cancel 无 delete；`purge` 先单 key 保存移除索引再逐个 P009 delete 内容/归档；`switchVersion` 先 batch 原子写索引+归档旧 current+当前内容，提交后删除目标归档 `.v<target>`。若 post-commit delete 失败，留下的是**孤儿内容**（view orphanAssets 报告，不自动清、不算索引引用），不会出现索引指向缺失内容；删除按文件名逐个尽力，若中途失败返回仍成功的索引结果+诊断，孤儿保留。删除/清除/切换均不自动回滚/不自动清理 P009 备份。
4. **错误码映射**：写路径 P009 `RTS-DATA-005`（CAS 冲突）映射为 `RTS-LIB-006 REVISION_CONFLICT` 以符合 §7 并发/CAS 006；其它 P009 `RTS-DATA-00x` 原码透传（load QUARANTINE 保留原 code/messageKey；多 key apply 失败 RTS-DATA-004 等）。`blueprint-index` envelope >4MiB 加载隔离报 `RTS-LIB-003`（未回写，不带 P009 block），保存前拒写 `RTS-LIB-003`。`purge` 错误/重复 token 返回 `RTS-LIB-004 ASSET_STATE`；`recoverFromBackup` 所有失败（未确认/null/校验/隔离/资产不存在之外恢复失败）返回 `RTS-LIB-005 RECOVERY_FAILED`；无效名称/超限 tags/description 分别 001/003。
5. **Result/辅助 API**：服务结果用嵌套 `Result<T>(ok,value,code,messageKey,libraryRevision,detail)`（成功 code/messageKey 为空；详细 human 文案用既有 list/messageKey），不是额外独立文件/API 全局类型；`list` 返回 `Result<List<AssetView>>`，`get/readCurrent/...` 返回对应泛型；`recoverFromBackup` 返回 `Result<Boolean>`，`assetId==null/blank` 表索引恢复，非空资产表 current 内容恢复（归档版本恢复可由调用方自行用 store/backup；本包备份 helper 支持 version>0 但 recovery 方法仅 current）。`issuePurgeToken`/`backupIndex`/`backupAsset`/`indexBackups`/`assetBackups`/`openEditSession`/`commitEdit` 为契约入口之外的操作辅助；`commitEdit` 未单独测试但有委托测试路径覆盖。
6. **会话模型**：`BlueprintEditSession` 是不可变历史投影，不持有写锁；`commitEdit(session, operation)` 为会话提交入口并委托直接编辑方法；服务直接 `rename/setTags/setDescription/switchVersion` 也记录相同 op/history。`Synchronized` 单服务实例串行；多实例共享 DataStore 的跨进程/跨实例 CAS 依赖 P009 CAS checksum（写路径 006），无分布式锁/团队同步；不声称性能/并发压测。
7. **恢复/备份**：仅提供显式 `backupIndex/backupAsset` + `recoverFromBackup(confirm=true)`；backupAsset version=0 当前内容，>0 归档；索引备份恢复后如有内容缺失仍由 view UNREADABLE 报告，不隐式重建/修补；P009 旧库只读导入/迁移不在本包；旧库实机/P143/P147未验证。
8. **配额实测范围**：512资产、1GiB、4MiB 索引、16版本等服务/纯 quota 边界：资产/总字节/索引精确上限主要通过 `BlueprintLibraryQuota.within` 纯测试和 store 4MiB 检查；未构造 512 个真实 DataStore 文件或1GiB内容做重型集成测试；真实 I/O 测试覆盖21路径/16版本/tag/description/软删释放/purge释放。`add` 活跃资产计数用 service 过滤软删；`BlueprintLibraryIndex` 允许 tombstone 数量超过512（受4MiB索引上限约束），仅活跃≤512。
9. **实机/持久化覆盖**：无世界/客户端/网络/团队服务端执行；仅无头 JUnit + tmp P009 真实文件 I/O/WAL/journal/backup/recover/故障注入；旧 `rtsbuilding-blueprints/**` 不读取；未接 P110/P112/P143/P093 UI/捕获；未打包/未递增版本/无独立 reviewer。

## 给后继
- **P110/P112**：只读 `BlueprintLibraryService.view()/list/get/readCurrent/Result<AssetView>`；UI 操作经权限层后调用服务，展示 `unreadable/orphanAssets/quarantined`，不直接访问 DataStore/文件。
- **P143 旧库导入**：只读旧库，映射为有效 `Blueprint` 后走 `add`/命名冲突 SKIP/KEEP_BOTH 策略（不自动覆盖/不加后缀由 P143 决定）；同 sourceHash 幂等；不调用 purge 自动清旧数据；迁移/实机另记。
- **P093/P147**：P082 导入/捕获产物先 `BlueprintModel.isValid`，再经 `add`；真实客户端/World 集成与旧库文件实机由 P147 验证；本包不解析格式。
