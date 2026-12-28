# P144 · 旧队列/手选/收藏/名单/农田/产线/蓝图导入（legacy-import-games）

- **结论**：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P065/P047正式Store adapter,P077/P144 stable recipe resolution,P069/P070/P144 line mapping,P121/P124/P144 crop mapping,P083/P143/P144 library/filecopy,P073/P074/P144 RecoveryArchive,P117/P144 StorageCache/Oresim adapter) · 已合入本地 `rewrite-v2` @ `5a0ad19d`**。最终clean候选 `pkg/P144-legacy-import-games @ ab7cb917`（合并61720d10；合并当前main含P147后）；总控2026-12-28独立fresh镜像 `compileRtsCoreJava compileRtsAutomationJava compileRtsArchitectJava compileRtsAddonsJava r2Check --offline --no-daemon` BUILD SUCCESSFUL3m36s：**2908 PASSED/0 FAILED = 纯1407 + r2Test1501**（331纯/321 r2套件bad0；P144 migrate 8测试类含Queue2/Archive2/Nbt等全绿+P143既有core.migrate纯测；P016/语言/源规则全绿）；相对61720d10精确36路径=§3冻结35（core legacy8含package-info、automation migrate7、architect migrate2、addons crops.migrate2、src/test migrate8、test fixtures legacy-v015 8）+handoff；无§3外/API/build/CI/P143/旧码/他包/语言/资源改。**接受caveat**：真实类型仅Queue真实ProductionQueue/QueueEntry+Rule真实PolicyRules/PolicyRegion经ImportContext.put写`migrate-legacy/*`归档namespace（未写P065/P047正式Store，缺adapter）；Favorite/Line/Crop/Blueprint保持neutral只读归档/待修复，不伪造稳定RecipeId/selection/坐标/站点/库条目（缺真实解析器/安全copy port）；Recovery仅neutral REFERENCE_ONLY不恢复不重放；StorageCache/OreSim仅neutral STALE/历史证据不实时；真实旧存档/世界/宿主未实机；KEEP_BOTH/其余importer WriteResult冲突/更多边界/旧基线2787已废弃；未打包/无独立reviewer仅总控复核。下文历史读数以本最终状态为准。
- **实际分支/基线**：`pkg/P144-legacy-import-games` / `.agents/worktrees/P144-legacy-import-games`，从 `rewrite-v2@6997358d` 新建（总控派工基线）。
- **实现**：`LegacyQueueCodec`（只读旧平 JSON 解析 + `Manifest`/`ManifestCodec` 供 ctx.put）；`LegacyFavoriteCodec/Rule/Line/Recovery/LpOrder/OreSim` 各只读解析；`LegacyRecoveryCodec` 亦实现 P143 Importer(kind RECOVERY/id legacy.recovery)，因§3无 RecoveryImporter，nested `Archive(schema,sourceHash,referenceFields,mode=REFERENCE_ONLY)`只存参考，不造 RUNNING/in-flight/不恢复。`QueueImporter`映射运行/规划项→`WAITING_MANUAL`、`running=false`、`autoStart=false`、保留 count/confirmedDone/orderIndex/title/pins字段；未知target→rejected诊断但其余继续。`FavoriteImporter` pins/favorites：多候选pin skipped待修复不启用；同名异内容稳定 `-N` 后缀、同内容重复skip、enabled=false。`RuleImporter` 黑白名单分离、local-only scope、坐标/维度规则、未知维度拒绝、黑白冲突skip+conflict+诊断。`LineImporter` 每条 `NEEDS_REVERIFY`、dispatch=false、不启动。`StorageCacheImporter` 仅 nested `StaleMetadata` 清单 `state=STALE|stockAuthority=false|usableAmount=none`，源count不写入、不写 StorageSnapshot/账本/预留。`OreSimImporter` nested `OreHistory` 仅历史证据 grade/time，MEASURED_HISTORY/PREDICTED_HISTORY，authoritative=false|provenBlock=false|runtimeCache=false，无种子重建、无 runtime cache。`LpOrderImporter` 仅 `NEEDS_ATTENTION`参考，敏感字段脱敏、不 submit/resend/删除旧.order。`CropCodec/CropZoneImporter`旧配置/历史仅保留，缺CropsNH仍accepted配置并标 `NEEDS_MOD_CROPSNH`，autoStart=false、seedBankIsStock=false，不启动P121/P124。`BlueprintFileScanner/LibraryImporter`只读扫描大小边界8MiB/NBT gzip或JSON识别，损坏/超大/未知skip不覆盖；无安全可回滚copy port故只记录 archive reference `readOnlyCopy=false|anchorImported=false|buildOrderCreated=false`并报告NEED_HOST_COPY_PORT；内容sha256重复skip/conflict，源字节未写。全部真实导入仅经 P143 `ImportContext.put` 到 neutral `migrate-legacy` scoped key/`ManifestCodec`，不直接DataStore/旧源/任务/世界。
- **测试（r2Test，不增pure）**：8文件各1 @Test，fake ImportContext记录put/计数；定向上述8类 **8/8 PASSED，BUILD SUCCESSFUL56s**；既有 `core.migrate.*` pure 未改，完整强制r2Check本批尚未跑成/未取得最终三读数（待补），不虚报整树绿。
- **文档不一致/缺口披露**：§7提旧名LegacyOreSimImportTest/ImportApply/Rollback非§3；冻结按原文35路径，StorageCache/OreSim验证并入 `LegacyLineImportTest`，无独立文件；§3省略号不扩写。P065/P077/P047/P069/P070/P083/P121/P124/P117真实模型绑定未接：本批写 neutral manifests，不写实际 ProductionQueue/FavoriteStore/Policy/Line/Crop/Blueprint库；预期后继需真实 target Codec/adapter（NEED_SHARED_CHANGE），当前不能宣称已被P065等直接消费。P073/P074 RecoveryArchive仍无公开类型，nested neutral reference待host映射；P143真实ImportFramework端到端dry-run/apply/rollback与既有P143纯测待后续补跑；真实旧存档/MC/UI/打包未实机未做。未自行merge/push。

## 第二批：真实 P143 集成验证（未改生产逻辑）

- `LegacyQueueImportTest` 新增第二个真实集成用例：真实 `ImportFramework` + `ImportRegistry` + `ImportSession` + `BackupStore` + `NioStoreFileOps` + 固定 UTC `Clock` + 真实 `DataStoreImpl` 临时目录；测试注册真实 `migrate-legacy` `KindSpec`（生产 host 仍未注册该中性 kind，仍属后续 host 接缝）。真实数据文件 `queue.json` 经 `discover → dryRun → apply → rollback → 重新 discover/dryRun/apply`：验证 dry-run 后真实 DataStore key 不存在（零写）；apply 只经 ImportContext.put 写 `migrate-legacy` 新 key，读回真实 `Manifest`含 `WAITING_MANUAL/running=false`；源字节前后不变；rollback 清除新建 key 且源不变；回滚后重复 dry-run/apply 再成功（幂等复建），未覆盖任何旧目标。
- 实跑：`r2Test --tests LegacyQueueImportTest` → **BUILD SUCCESSFUL in29s，2/2 PASSED**（原fake单测1+真实集成1）。
- 定向合集：`rtsPureTest --tests "com.gtnhrts.rts.test.core.migrate.*"` 与 `r2Test --tests "com.gtnhrts.rts.migrate.*"` → **BUILD SUCCESSFUL in1m20s**；P143既有core.migrate纯测 **9类/21 tests全绿**，r2 migrate包（P144 8个ImportTest各1+集成1=9，加既有两个旧读取测试）**10类/12 tests全绿**，0 fail/error/skip。P143框架真实执行已被调用，不再只是fake ImportContext。
- **仍未完成，非最终候选**：①真实目标类型/store绑定尚未完成：Queue仍写neutral manifest而不是ProductionQueue对象到P065实际store，其余Favorite/Rule/Line/Crop/Blueprint亦同；不能宣称真实P065等已消费。②重复apply冲突策略（已有key时SKIP/KEEP_BOTH）未专项真实测试，仅回滚后重放成功。③§3每类仍只1个基础测试（Queue额外集成1），边界覆盖不足。④整树强制fresh `r2Check`本批仍未跑未取得三读数；⑤未新增/改§3外文件，未改P143。工作区保持同一分支，待继续真实目标绑定/更多测试/整树强验。

## 第三批：Queue 真实 ProductionQueue 记录落盘

- `QueueImporter` 对每个已接受旧条目除可读 Manifest 外，构造真实既有 `api.plan.ProductionQueue(queueId,scope,selectedEntryId,List<QueueEntry>,running=false,paused=false,revision)` / `QueueEntry(entryId,targetKey,displayKey,count,tags,manualTree,pins,confirmedDone,state,orderIndex)`，其中旧 RUNNING/EXECUTING/PLANNING→`QueueEntryState.WAITING_MANUAL`、queue `running=false`、保留 confirmedDone/count/orderIndex；用同文件 nested `ProductionQueueCodec` 经真实 `ImportContext.put` 写 `migrate-legacy` scoped `queue-record-*` key。确认真实类型结果/真实store落盘，不再只有neutral manifest。该codec只作写入归档，decode不声称P065正式读回。
- 验证：`r2Test --tests LegacyQueueImportTest` **BUILD SUCCESSFUL1m7s，2/2 PASSED**（fake ctx断言新增真实ProductionQueue put，writes由1升2；真实P143 end-to-end仍通过）。
- 仍缺：未写入P065正式queue store/key（现有`ProductionQueue`无公开持久化codec，P065 store内部key属他包未改；当前真实类型经neutral `migrate-legacy`归档，正式消费需P065 adapter=NEED_SHARED_CHANGE）；FavoriteStore/PolicyRules/Line/Crop/Blueprint真实类型仍neutral manifests；冲突SKIP/KEEP_BOTH专项/更多边界/整树强制r2Check仍未完成。未merge/push。

## 第四批：已有目标冲突 SKIP 实测

- `QueueImporter`现检查`ImportContext.put`的`WriteResult.written()`：manifest或真实`ProductionQueue`任一因已有key冲突未写时不记accepted，而记skipped，不伪覆盖。真实集成`LegacyQueueImportTest`新增已有key后同源再次discover/dry-run/apply并`ConflictPolicy.SKIP`：报告accepted=0、冲突/跳过≥1，原真实store Manifest保持等价、不被覆盖；随后rollback首个导入仍清新key保留源，回滚后再导入成功。真实旧`source`仍只读。
- `r2Test --tests LegacyQueueImportTest` → **BUILD SUCCESSFUL in44s，2/2 PASSED**（fake+真实P143冲突/回滚集成）。KEEP_BOTH尚未专项；其它importer返回计数仍未消费WriteResult冲突，尚非最终候选。整树强制fresh r2Check仍未跑，仍需继续真实目标映射/更多测试/整树。

## 第五批：Rule 真实 PolicyRules 记录

- `RuleImporter` 对已接受规则除Manifest外，构造真实P047 `autocore.policy.PolicyRules`（含真实`PolicyRegion(AREA_LIST, dimension, 单格PolicyBox, TargetMask.BOTH, BLACKLIST/WHITELIST, enabled=true)`）经真实 `ImportContext.put` + nested `PolicyRulesCodec` 写入 `migrate-legacy/rule-record-*`；未知维度仍先拒绝、不构造真实记录。该codec写入归档namespace，尚未写正式P047 PolicyStore/未声明回读。
- 验证：`r2Test --tests LegacyRuleImportTest` → **BUILD SUCCESSFUL in46s，1/1 PASSED**；fake断言context.put值中存在真实`PolicyRules`实例，writes=2（Manifest+真实记录），原规则内容断言仍绿。
- 仍缺：P047正式store写入/adapter未接；其余Favorite/Line/Crop/Blueprint真实类型仍neutral；整树fresh r2Check未跑；未merge/push。

## 旧基线记录已废弃，非最终（按7567359d旧基线，数字2787仅历史记录，不能作最新主线验收）
- ASCII镜像上 `r2Check --rerun-tasks --no-daemon --console=plain`：BUILD SUCCESSFUL in4m18s；rtsPureTest 324类/1380 tests/0fail,error,skip；r2Test 308类/1407 tests/0fail,error,skip；合计2787/2787 PASSED，含P143既有core.migrate纯测21与P144定向。真实目标映射余缺仍见上文：Queue/PolicyRules真实类型已写archive namespace但未接正式Store；Favorite受稳定RecipeId/RecipeSelectionSnapshot解析缺口阻塞未造真实记录；Line/Crop/Blueprint尚未真实绑定；KEEP_BOTH等边界未完成；非最终完整候选。

## 交付状态（候选）
- DONE_WITH_CAVEAT 候选（非完整真实迁移）：36路径保持；真实P143 dry-run/apply/rollback与SKIP冲突已实测；Queue真实ProductionQueue/QueueEntry与Rule真实PolicyRules/PolicyRegion经ImportContext.put写归档namespace；新增/已修WriteResult.written计数仅Queue；KEEP_BOTH及其他importer written计数、更多边界专项尚未完成，不伪称。
- NEED_SHARED_CHANGE: P065/P144 queue formal store adapter；P047/P144 policy formal store adapter；P077/P144 stable recipe resolution（FavoriteEntry RecipeId/RecipeSelectionSnapshot无唯一公开解析，保留neutral不猜）；P069/P070/P144 line mapping；P121/P124/P144 crop mapping；P083/P143/P144 library/filecopy（无安全可回滚copy port，只读report不复制）；P073/P074/P144 RecoveryArchive；P117/P144 StorageCache/OreSim真实adapter（只STALE/history不实时）。
- 验证：强制 fresh r2Check --rerun-tasks --no-daemon（非offline）BUILD SUCCESSFUL4m18s，pure324类1380、r2Test308类1407，合计2787/0；offline复跑未再执行，不伪称。未实机/未打包/未merge/push；非最终完整完成，待总控裁决候选或继续补测。

## 最终对齐后强制 fresh 整树验证（当前读数，替代旧2787）
- 分支已无冲突合并 rewrite-v2@61720d10，合并HEAD 0ba7b580；之后仅handoff追加。
- 干净git archive镜像（main+P144全部36路径）执行 
2Check --rerun-tasks --offline --no-daemon --console=plain：**BUILD SUCCESSFUL in9m43s**。
- rtsPureTest **331 classes /1407 tests /0fail,0error,0skip**；r2Test **317 classes /1481 tests /0fail,0error,0skip**；合计 **2888/2888 PASSED**（对齐基线2879+ P144新增9个定向用例；P144 8类定向与P143 core.migrate既有纯测包含在内）。
- 该新读数为最新基线最终验证；旧2787废弃仅历史。仍为DONE_WITH_CAVEAT候选：真实类型仅Queue/PolicyRules入归档namespace非正式Store，Favorite/Line/Crop/Blueprint neutral不伪造稳定ID，KEEP_BOTH/更多边界专项未做；NEED_SHARED_CHANGE清单见上。未实机/未打包/未merge/push。
