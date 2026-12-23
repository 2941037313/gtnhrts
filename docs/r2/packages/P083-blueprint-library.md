# P083 · 蓝图库、版本、重命名、删除恢复、编辑撤销重做与配额

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P083 · 蓝图库、版本、重命名、删除恢复、编辑撤销重做与配额 |
| 模块 / 源集 | `architect`：`rtsArchitect`（库服务/持久化/配额）；内容格式复用 P082；零旧代码、零直接文件写 |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-B |
| 前置包 | P009（`DataStore`/`StoreHandle`/`Backup`/批与 WAL）、P010（诊断/脱敏）、P082（`BlueprintCodec`/R2 JSON 与格式校验）；蓝图模型 P079–P081；后继 P110/P112/P143/P093（P089/P091 只读 `Blueprint`） |
| 写集 | `src/rtsArchitect/java/com/gtnhrts/rts/architect/blueprint/library/**`；`src/test/java/com/gtnhrts/rts/architect/blueprint/library/**`；`architect.blueprint.library.lang` |
| 完成后仓库状态 | GLOBAL 蓝图库可索引、版本切换、重命名、软删除/恢复、显式清除+备份恢复、编辑撤销/重做、配额校验；架构经 P009 信封/原子写/QUARANTINE/WAL；不覆盖原件、不自动删、不碰世界 |

## 1. 目的与四层边界
**做什么**：实现 GLOBAL 蓝图库：索引（assetId、名称、说明、标签、版本、删除态、配额占用）、资产保存/替换、重命名、标题/标签/说明、版本链（当前/历史/恢复旧版本）、软删除与恢复、显式清除与备份恢复、编辑撤销/重做（提交式 op 栈）、命名与配额校验；经 P009 `DataStore` 存 `blueprint-index` 与 `blueprints`，多 key 变更走 P009 批/WAL（C09 §7）；对 P110/P112/P143/P093/P082 提供库服务与只读视图。
**不做什么**：不做蓝图格式解析/编码/捕获/旋转镜像阵列/差异/材料表（P079–P082）；不编辑方块、不写世界/库存/能量/隐私，不做施工/拆除/任务/预留撤销；不做团队/服务端/跨机同步；不自动删/自动回滚/覆盖原件；不写 UI 页面/渲染（P110/P112）；不改 API/build/CI/旧代码。
**以什么形式**：`architect.blueprint.library.*` 不可变 record/枚举 + 无状态规则 + `BlueprintLibraryService` 唯一入口；内容编解码/校验复用 P082 `BlueprintCodec`（R2 JSON），`sourceHash`/`contentHash` 取 P082/P079，库存储 codec 由本包包 P009 信封；时间走 `Clock`、诊断走 `DiagnosticSink`；集合 `copyOf`；无静态可变状态；不直接 `Files.write` 数据目录。
**做到什么程度**：`compileRtsArchitectJava` 通过；`r2Test` 以 tmp 数据根 + `FakeClock` + 故障注入覆盖索引/重命名/删除恢复/清除/版本/撤销重做/配额/损坏隔离/多 key 失败；C09 信封、checksum、QUARANTINE、备份、单写者语义不绕过；C06 蓝图校验码（007/008/009/010）经 P082 透传，库级操作只用本包 `RTS-LIB-*`。

## 2. 上下文与接缝
- 契约：C09 §1–§6（GLOBAL、`blueprint-index`/`blueprints`、QUARANTINE、信封/checksum/备份/单写者/`RTS-DATA-*`）、§7（多 key WAL）、§8（旧库由 P143 只读导入）、§10；C06 §4.1/§4.2/§4.10（蓝图只含方块+必要 BE/配置+锚点/角色+Meta，不含库存/能量/隐私；4 读 2 写；`MAX_BLUEPRINT_BYTES=16MiB`、`MAX_CELLS=262144`、`MAX_DIM=512`）；P009 已登记 `blueprint-index`（GLOBAL、QUARANTINE、16MiB）与 `blueprints`（GLOBAL、QUARANTINE、32MiB、仅 P082/P083）。
- 上游：P009 `DataStore`/`StoreHandle`/`Backup`/`batch`/WAL/QUARANTINE；P010 诊断与脱敏；P082 `BlueprintCodec`/`R2JsonFormat`/`FormatRegistry`、`sourceHash` 与格式校验；P079 `BlueprintDigest`/`contentHash` 与模型；P080/P081 变换/差异（只读）；P013 `FakeClock`/tmp 夹具。
- 下游：P110/P112 列表/详情/操作与只读视图；P143 旧蓝图库只读导入（冲突 SKIP/KEEP_BOTH，不覆盖）；P093 捕获/P082 导入结果经本包入库；P089/P091 只读 `Blueprint`；P103 诊断。
- 不读旧库/旧 `rtsbuilding-blueprints/**`（仅 P143 只读导入）；不改 P009/P010/P079–P082、`api.*`、build/CI/旧代码。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/blueprint/library/
  package-info.java LibraryCodes.java BlueprintLibraryLimits.java BlueprintAssetMeta.java BlueprintVersion.java
  BlueprintAsset.java BlueprintLibraryIndex.java BlueprintLibrary.java BlueprintEditOp.java EditHistory.java
  BlueprintEditSession.java BlueprintLibraryQuota.java BlueprintLibraryCodec.java BlueprintLibraryStore.java
  BlueprintLibraryService.java BlueprintLibraryView.java BlueprintLibraryDiagnostics.java
src/test/java/com/gtnhrts/rts/architect/blueprint/library/
  BlueprintLibraryIndexTest.java BlueprintLibraryRenameTest.java BlueprintLibraryDeleteRestoreTest.java
  BlueprintLibraryUndoRedoTest.java BlueprintLibraryQuotaTest.java BlueprintLibraryRecoveryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/architect.blueprint.library.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/architect.blueprint.library.lang
```
**禁止**：不改 P082/P079–P081/P009/P010、`api.*`、build/CI/旧代码；不直接写数据目录、不读旧库；不写世界/库存/能量；不写团队/服务端；不新增 C06 类型/码，不改 C09 既有码。

## 4. 契约与类型
- **存储布局（C09/P009）**：索引 `GLOBAL/blueprint-index/index`；当前内容 `GLOBAL/blueprints/<assetId>`；归档版本 `GLOBAL/blueprints/<assetId>.v<n>`（名均满足 `[a-z0-9][a-z0-9._-]{0,63}`）；`assetId = "bp-" + sha256("r2-blueprint-asset/v1\0" + sourceHash + "\0" + createdAt + "\0" + seq)[0:12]`，不复用、不含文件名/路径；索引不存方块/库存/世界坐标/隐私。
- **记录**：`BlueprintAssetMeta(assetId, name, description, tags, format, sourceName, sourceHash, cellCount, missingCount, createdAt, updatedAt)`；`BlueprintVersion(version, createdAt, sourceHash, contentDigest, origin, current)`；`BlueprintAsset(meta, currentVersion, versions, deletedAt)`；`BlueprintLibraryIndex(libraryRevision, assets, orphanAssets)`；`BlueprintLibraryView` 只读投影（P110/P112 用）。
- **常量（本包冻结，不改 C06）**：`MAX_ASSETS=512`、`MAX_TOTAL_BYTES=1GiB`、`MAX_VERSIONS_PER_ASSET=16`、`MAX_NAME_CHARS=64`、`MAX_TAGS=16`、`MAX_TAG_CHARS=24`、`MAX_DESCRIPTION_CHARS=512`、`MAX_UNDO_DEPTH=32`、`MAX_INDEX_BYTES=4MiB`；单资产仍受 C06 `MAX_BLUEPRINT_BYTES=16MiB`/`MAX_CELLS=262144`/`MAX_DIM=512` 约束，入库前复核。
- **`BlueprintLibraryService`（唯一入口）**：`list(includeDeleted)`、`get`、`view`、`readCurrent`、`add(blueprint, name, description, tags, sourceName, sourceHash)`、`replaceContent`、`rename`、`setTags`、`setDescription`、`delete`、`restore`、`purge(assetId, confirmToken)`、`switchVersion`、`undo`、`redo`、`recoverFromBackup(assetId, Backup, confirm)`；全部返回结果记录（含 `libraryRevision` 与 `RTS-LIB-*`/`RTS-DATA-*` 码），不抛业务异常；单写者串行。
- **错误码（本包新增 `RTS-LIB-*`；C06/C09 既有码不改义、透传）**：`001 NAME_INVALID`（空/超长/控制字符）；`002 NAME_CONFLICT`（活跃资产重名，或恢复时重名）；`003 QUOTA_EXCEEDED`（资产数/字节/版本/标签/索引/单资产超限）；`004 ASSET_STATE`（不存在/已删/未删/版本不存在）；`005 RECOVERY_FAILED`（备份缺失/校验失败/重名）；`006 REVISION_CONFLICT`（CAS 不符/并发写）；`007 EDIT_NOT_APPLICABLE`（栈空/不可逆/已删除）；`008 CONTENT_INVALID`（透传 P082 的格式/校验拒绝）；存储 `RTS-DATA-001..010` 原样上抛并记诊断。
- **内容边界**：入库只存 P082 `BlueprintCodec` 规范化后的 R2 内容（`formatVersion=1`），只含 C06 §4.1 允许字段；`sourceHash` 取 P082、内容摘要取 P079 `BlueprintDigest`/`contentHash`；不补写/不修补/不重建丢失内容；`missingCount` 与 `issues` 保留，未知方块不当空气；原件及其导入记录归 P082/P143，库不覆盖原件。
- **版本**：当前版本存 `<assetId>`，其余版本存 `<assetId>.v<n>`；`replaceContent` 先归档旧当前为 `.v<oldVersion>` 再写新当前并追加版本（≤16）；`switchVersion(n)` 先把旧当前归档为 `.v<oldVersion>`、再把目标版本写为当前；`currentVersion` 在索引；不自动删旧版本；超版本上限 `003`。
- **删除/恢复/清除**：`delete` 写墓碑（`deletedAt`，活跃配额与重名集合移除，undo/redo 清空，内容保留）；`restore` 要求名称仍空闲且配额允许，成功即恢复原版本与内容、编辑栈为空；`purge` 需 `confirmToken` 与显式确认，删除索引项与内容/版本文件（P009 备份按 C09 保留，不归库管），释放配额；`recoverFromBackup` 仅显式、校验通过才重建，失败 `005`，不自动回滚/不自动恢复。

## 5. 实现规格
- **写入路径**：一律经 P009 `StoreHandle.save(value, expectedChecksum)`/`delete`；索引+内容的多 key 逻辑变更经 P009 批/WAL（阶段 `BEGIN→PUT→COMMIT→APPLIED`），失败按 C09 §7 重放/丢弃；不直接 `Files.write`/`FileOutputStream`；写前校验配额/名称/内容/版本，任一失败零写入。
- **并发/幂等**：单写者（主线程或 I/O 单线程）串行；每次提交 `libraryRevision+1`；`add` 以 `sourceHash` 幂等（已存在活跃资产→返回原资产，不建版本），同名不同 hash → `002`；CAS 不符 → `006`，调用方重读后重试，不静默覆盖；重复 `delete`/`restore` 幂等（返回当前态）；`purge` 校验 token 一次性。
- **损坏/隔离/恢复**：索引损坏/过新/超限 → P009 QUARANTINE：只读空库+横幅，原字节保留，确认前不写；内容文件缺失/校验失败 → 该资产标 `UNREADABLE`（索引保留条目、不删文件、不转为空资产），列诊断并提示从备份恢复；索引未引用的 `blueprints/` 文件 → 记 `orphanAssets`，不自动删；`.tmp-*` 由 P009 清理；启动忽略并清理旧临时文件；不自动回滚。
- **命名**：`trim` + NFC，长度 1..64，拒绝控制字符与首尾空白；活跃资产（含恢复中）按 `toLowerCase(Locale.ROOT)` 唯一；删除后名称释放；重命名/恢复冲突 `002`，不自动加后缀（仅 P143 导入可 `KEEP_BOTH` 加后缀，归 P143）。
- **配额**：活跃资产数、索引字节 + 活跃内容/版本字节、每资产版本数、标签数/长度、说明长度、单资产 C06 上限；软删除项不计活跃配额但仍占磁盘、不自动清；`restore` 先查配额；`purge` 后释放；超限拒绝并给当前用量/上限，绝不自动淘汰/自动删除（C09 “过期不自动删”）。
- **编辑撤销/重做**：只在 `BlueprintEditSession`（打开某资产）内提交 `BlueprintEditOp ∈ {RENAME, TAGS, DESCRIPTION, SWITCH_VERSION}`；提交即持久化到 `EditHistory`（`undoStack`/`redoStack` 各 ≤32）；新编辑清空 redo；`undo` 应用逆操作、`redo` 重应用，目标为旧名/旧版本；冲突（如旧名被占）或栈空 → `002`/`007`，状态不变；撤销/重做不删版本、不改世界、不撤销删除/恢复/清除；删除/清除关闭会话并清栈。
- **诊断/语言/权限**：`BlueprintLibraryDiagnostics` 经 P010；字段 `assetId`（不透明）、操作、`libraryRevision`、code、计数、耗时，不写内容/BE/玩家数据；en/zh 键集一致（`rts.architect.blueprint.library.*`：`nameInvalid`/`nameConflict`/`quotaExceeded`/`assetState`/`recoveryFailed`/`revisionConflict`/`editNotApplicable`/`contentInvalid`/`deleted`/`restored`/`purged`/`unreadable`/`orphan`），UTF-8 无 BOM；本机本地库、无团队/服务端/网络，鉴权/审批由 UI/命令层（P110/P015/P025）调用前完成，P083 不绕过，旧库只读导入归 P143。

## 6. 算法预置
- **资产身份/幂等**：`assetId` 由 `sourceHash + createdAt + seq` 派生（不含显示名/路径）；`add` 先查同 `sourceHash` 活跃资产→返回原资产；否则校验名称/配额→分配 id→写内容→写索引；同名不同内容 `002`。
- **版本**：`versions` 追加式；`currentVersion` 指针；`replaceContent`/`switchVersion` 均保持旧版本可回取；内容摘要 `contentDigest`（P009 checksum）随版本记录；版本数与字节计入配额；`switchVersion` 不新建内容；`switchVersion` 的 undo/redo 即再切回。
- **重命名**：仅元数据；不新建版本、不重写内容；`updatedAt`/revision 更新；undo 逆操作校验旧名空闲；冲突不部分生效。
- **删除/恢复/清除**：`delete`→墓碑（名称释放、配额移出、栈清空、字节保留）；`restore`→检查名称+配额→恢复；`purge`→`confirmToken`+确认→删索引项与内容/版本文件；备份由 P009 保留最近 2 份，恢复仅显式；删除/清除不入 undo 栈。
- **撤销/重做**：提交式 op 双栈；深度 32；满时丢最旧并记 info（不静默改文件）；冲突 op 失败原子回退；撤销/重做本身也推进 `libraryRevision` 并落盘，重启后可继续；世界零副作用。
- **配额**：`用量 = 活跃资产数 + (索引字节 + Σ活跃当前/归档版本字节)`；写入前预检（含 `restore`/`replaceContent`/`add` 的增量）；超限给 `003` + 用量明细；不自动删/不自动淘汰；`purge` 后重算。
- **损坏/失败**：索引 QUARANTINE 只读；内容坏标 `UNREADABLE` 不删；多 key 写失败由 P009 WAL 恢复/回滚本次变更，不出现“索引指向不存在内容”的已提交态；孤儿文件列出不删。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 重命名为空/超长/控制字符、与活跃资产重名、并发改名 | 拒绝且状态不变；不自动加后缀；CAS 不符重读重试 | 001/002/006 |
| 2 | 同名不同内容 `add`；同 `sourceHash` 重复 `add` | 前者拒绝；后者幂等返回原资产、不建版本、不重复计配额 | 002/— |
| 3 | 软删除→恢复（名称空闲、配额足够） | 墓碑清除、原版本/内容恢复、编辑栈为空；世界不变 | — |
| 4 | 删除后同名新资产→恢复旧资产 | 拒绝恢复、不自动重命名/不覆盖新资产 | 002 |
| 5 | 版本切换/旧版本恢复/超 16 版本 | 归档旧当前再切指针，历史不丢；超限拒绝不自动删旧版本 | 003 |
| 6 | 撤销/重做（重命名、标签、说明、切版本；栈空/冲突/被删） | 逆操作/重应用；冲突或不可用原子失败；不删版本、不碰世界 | 002/007 |
| 7 | 配额：资产数/字节/版本/标签/索引/单资产 C06 上限 | 写入前拒绝、零部分写入；不自动淘汰/自动删；软删除不计活跃配额；清除后释放 | 003/007 |
| 8 | 索引损坏/过新/超限，内容缺失/校验失败，孤儿文件 | QUARANTINE 只读、原字节保留、`UNREADABLE` 标注、孤儿只列不删；显式备份恢复 | DATA-001/002/003/006、LIB-005 |
| 9 | 多 key 写失败/崩溃（索引+内容） | 经 P009 WAL/批恢复或回滚本次变更；不出现半提交；启动核对引用 | DATA-004/005、LIB-006 |
| 10 | 非法名称/路径穿越/直接写目录/旧库被当输入 | 拒绝且不落盘；旧库仅 P143 只读导入；不直接写数据目录 | DATA-010、LIB-001 |

## 8. 施工步骤与验证命令
1. 核对 C06/P006 蓝图类型、P009 `DataStore` 面（kind 登记、`handle`/`save(expectedChecksum)`/`delete`/`backups`/`batch`/`recover`、QUARANTINE）、P082 `BlueprintCodec`/R2 JSON 与 `sourceHash`、P079 `BlueprintDigest`、P010 诊断接口；缺则 `BLOCKED`（不写替代 codec/格式，不直接文件写）。
2. 写纯模型：`LibraryCodes`、`BlueprintLibraryLimits`、`BlueprintAssetMeta`、`BlueprintVersion`、`BlueprintAsset`、`BlueprintLibraryIndex`、`BlueprintEditOp`、`EditHistory`、`BlueprintLibraryQuota`；不可变、无 I/O。
3. 写存储与服务：`BlueprintLibraryCodec`（严格 codec，dataVersion=1，未知字段拒绝）、`BlueprintLibraryStore`（GLOBAL handle、多 key 批/WAL、备份恢复）、`BlueprintLibraryService`（操作顺序、CAS、幂等、版本/删除/恢复/清除/撤销重做）、`BlueprintLibraryDiagnostics`；写语言与测试（en/zh 同键；`BlueprintLibrary*Test` 覆盖边界表 10 行，含 tmp 根/`FakeClock`/写失败/坏校验/过新/并发/孤儿/恢复注入）。
4. 运行验证：

```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.blueprint.library.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：`compileRtsArchitectJava` 为 `BUILD SUCCESSFUL`；`r2Test` 全通过；`r2Check` 通过；本包无实机面，旧库导入实机/夹具由 P143/P147 另记，不把无头测试写成实机通过。

## 9. GitHub 交付
- 分支 `pkg/P083-blueprint-library`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-blueprint): add GLOBAL blueprint library, versions, trash and quota`、`test(r2-blueprint): cover rename, undo/redo, recovery and quota bounds`；PR `[P083] 蓝图库、版本、重命名、删除恢复、撤销重做与配额`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04` §5.2：写集、库/版本/删除恢复/撤销重做/配额与 C09 §2/§4/§6/§7 对应、无世界副作用/无直接文件写/无旧库读取证据、与 P009/P010/P082/P093/P110/P143 接缝；不合并、不 force push；缺口→回执 `CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不做格式解析/编码/捕获/变换/差异/材料；不写世界/库存/能量/隐私、不做施工/拆除撤销；不自动删/自动回滚/覆盖原件；不绕过 `DataStore`/QUARANTINE/WAL；不写团队/服务端/同步；不改 P009/P010/P082/P079–P081、`api.*`、build/CI/旧代码；不把无头测试写成实机；无 占位/两方案/工期。
- **CONTRACT-GAP**：① C09 说 `blueprints` 内容 codec 由 P082 定义，但 P082 只冻结 `BlueprintCodec`/`R2JsonFormat`/`FormatRegistry` 与内容 sha，未定义库资产/版本/索引 codec；P083 `BlueprintLibraryCodec` 以 P082 `BlueprintCodec`（R2 JSON）为内容层、P079 `BlueprintDigest`/`sourceHash` 为摘要、外层 P009 信封；若 P082 未暴露可复用 R2 编解码/校验与稳定 hash 入口则 `BLOCKED`（不另写格式）；② C06/C09 未冻结库级配额与 `RTS-LIB-*`；本包在 §4 冻结并只追加，不改既有码；③ P009 将 `blueprints` 设为 32MiB，本包仍按 C06 单资产 ≤16MiB 严校验，不借 32MiB 放宽。
- 回执（`04` §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；变更文件清单；命令与通过数；边界表 10 行证据；未实机项（本包无世界面，旧库导入实机归 P143/P147）；偏离列表（上述缺口）；未解决项与给后继包：`BlueprintLibraryService`/`BlueprintLibraryView` 为 P110/P112/P143 直接入口，`Blueprint` 只读消费、不复制库类型。
