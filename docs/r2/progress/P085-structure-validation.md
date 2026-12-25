# P085 · 多方块识别与成型/维护验收 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `a6237366`**（最终clean分支 `pkg/P085-structure-validation @ 2da5f18c`，基 e5b83fc 并merge最新代码，提交 `9ad650e9` feat / `5d14d526` test / `e8278611` docs / merges；2026-12-25 14:14 总控复核合入；最新含P081/P097/P057/P037/P036/P099/P084/P055/P093/P083/P076/P080/P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsArchitectJava r2Check --no-daemon` BUILD SUCCESSFUL 1m36s，**1409 PASSED/0 FAILED** = 纯测试877（既有，208套件bad0）+ r2Test532（既有517+P08515：GtFormationVerifier4/StructureUnknown3/MaintenanceCheck2/FormationCache2/StructureWorldAdapter2/ControllerErrorMapper2；全部bad0；P016 ArchUnit/语言/源规则全绿）；与年糕旧基线829+532=1361一致无回归。diff相对合并基线6e911bba共24路径=architect.structure16生产+src/test6类15+交接/README（合并保留总控总览），仅本包无API/P079–P084/build/旧源/语言。实现：ControllerErrorMapper只读 raw NONE0→NONE；SUPPORTED_GT_VERSIONS 5.09.45.2/5.09.46.0 下raw1/2/3→STRUCTURE_MISSING/MISMATCH/MAINTENANCE，其它/负/未登记版本→UNKNOWN不读本地化；MachineTemplateResolver resolve(machineId)→Binding(machineId,templateId,template,requiresStructure,maintenanceMode)，P054 Catalog可选注入，按byId缺失或requiresStructure=false→empty，template绑定表仅六组；只读世界/StructureLib端口与verify/formTriState/cache/maintenance/world adapter等。**总控接受并明确不冒称实机**：16生产/6测试15全为注入只读端口+fake无头验证，无真实MC/GT/StructureLib反射适配/实机；raw error ID与GT版本为合成fixture/契约冻结表，真实GT5u mErrorDisplayID/版本未核对，生产默认对未验证ID一律UNKNOWN；真实方块/方向/可选位/控制器错误码/维护/StructureLib/世界扫描待P147；verifier接P084时orientationValid由P084规则提供，无真实阵列每份偏移/同型多机集成测试（P089/P091构造每份BuildSite，C06 gap）；其余CONTRACT-GAP详见原交接；未实机/未打包/无独立reviewer仅总控复核)
- 分支 / worktree：`pkg/P085-structure-validation` @ `.agents/worktrees/P085-structure-validation`
- 基线：从 `rewrite-v2@e5b83fc`（代码 `269b5c0`）新建；最终 merge `rewrite-v2@10ae8081`（含 P037/P036/P099/P084/P055/P093 等）；最终 HEAD 见回执
- 执行者：年糕（dsh-3）

## 写集（严格 §3，仅新增）

- `src/rtsArchitect/java/com/gtnhrts/rts/architect/structure/**` **16 生产文件**：
  `package-info, StructureCodes, GtCompatProbe, GtControllerState, GtControllerReader, ControllerErrorMapper, StructureWorldAdapter, StructureLibReader, MachineTemplateResolver, MaintenanceState, MaintenanceReport, MaintenanceChecker, FormationCacheKey, FormationCache, StructureDiagnostics, GtFormationVerifier`。
- `src/test/java/com/gtnhrts/rts/architect/structure/**` **6 测试类 15 @Test**：
  `GtFormationVerifierTest` 4、`StructureUnknownTest` 3、`MaintenanceCheckTest` 2、`FormationCacheTest` 2、`StructureWorldAdapterTest` 2、`ControllerErrorMapperTest` 2。
- 无新增 lang/资源；仅本交接 + README。未改 API/P084/P054/P029/P080/P089–P092/build/CI/旧源码；生产只 import `api.blueprint/build/world/diag`、P084 `archcore.structure`、P054 MachineCatalog、JDK；无 MC/GT/StructureLib/NBT/文件/网络/线程/随机/墙钟/静态可变。

## 实现摘要

- **只读端口/版本**：`GtCompatProbe` 返回 `VersionProbe(gtAvailable,gtVersion,structureLibAvailable,structureLibVersion)`（只探测）；`GtControllerReader.read(WorldSnapshot,WorldPos,VersionProbe)->GtControllerState`；`StructureLibReader.read(WorldSnapshot,BuildSite,StructureSpec,VersionProbe)->Optional<FormationState>`。均不写 NBT/世界/不调 GT `checkStructure`/`construct`/`getInfoData`/内部构造/右键/网络包。`GtControllerState(machineId,readable,supported,formedFlag,errorKind,rawErrorCode,maintenanceDue,maintenanceProblems,gtVersion,structureLibAvailable)` 不可变只读快照，不含库存/能量/NBT。
- **`ControllerErrorMapper`**：只读 `RAW_NONE=0→NONE`；`SUPPORTED_GT_VERSIONS={"5.09.45.2","5.09.46.0"}` 下 1→STRUCTURE_MISSING、2→STRUCTURE_MISMATCH、3→MAINTENANCE；其它/负值/未登记版本→UNKNOWN，不读本地化文案。**这些 raw id 与版本为合成 fixture/契约冻结表，真实 GT5u mErrorDisplayID/版本未实机核对，故生产默认对未验证 ID 一律 UNKNOWN。**
- **`StructureWorldAdapter`**：纯函数从 `WorldSnapshot`+`BuildSite`+0基 `StructureSpec` 构造只读 `BuildWorldView`（blockAt→`BlockIdentity(blockId,parseMeta(stateKey),machineId)`, chunkLoaded 需 block.loaded 且 snapshot observation confidence∈{CONFIRMED,OBSERVED}, revision=snapshot.revision）与 `FormationEvidence`。逐 spec parts local（world=site.targetMin+local）生成 ObservedCell(observation,worldPos)：未加载/空观察/UNKNOWN confidence→UNKNOWN；acceptedBlockIds 含 blockId→MATCH；air/空 id→MISSING；其它→MISMATCH；未声明格不观测。保留 dimensionMismatch(snapshot.dim!=site.dim)、revisionMismatch(snapshot.rev!=site.rev)；不写世界/不强制加载/不猜 meta 语义（stateKey 仅非负整数解析，其它按 0）。
- **`MachineTemplateResolver`**：`resolve(machineId)`→`Binding(machineId,templateId,template,requiresStructure,maintenanceMode)`；P054 `MachineCatalog` 可选注入：若提供 catalog 则先按 `byId` 找条目，缺失或 `requiresStructure=false` 返回 empty；templateId 绑定表仅六组 `gt.ebf/gt.vacuum_freezer/railcraft.coke_oven/railcraft.blast_furnace/railcraft.water_tank/tconstruct.smeltery`（另 `tinkers.smeltery`→`tconstruct.smeltery`）。未知/LCR/装配线/真实 P054 machineId 不匹配→empty（UNKNOWN014），不按外形猜；真实 P054 machineId↔P084 模板映射未实机核对。
- **`GtFormationVerifier implements FormationVerifier`**：
  1. 输入 null/copyIndex<0→UNKNOWN014；probe 不可用/GT 版本不在 `SUPPORTED_GT_VERSIONS`→UNKNOWN014（证据含 RTS-STR-012）。
  2. 以站点 anchor 为中心、按站点包围盒最大轴距计算有界 radius 调一次 `WorldQuery.snapshot(ViewScope)`（每 verify 单次）；异常/null→UNKNOWN014；snapshot.dimension!=site.dimension→UNKNOWN015；snapshot.revision!=site.worldRevision 或传入 view.revision()!=site.worldRevision→UNKNOWN035（不缓存）。
  3. `GtControllerReader.read(snapshot, controllerWorld, probe)`（异常/null降级 unavailable）；不可读/不支持→UNKNOWN014；版本不符→UNKNOWN014/RTS-STR-012；`ControllerErrorMapper.map(rawErrorCode,effectiveGtVersion)`=UNKNOWN→UNKNOWN014（证据 `unknown_controller_error:<raw>`）。
  4. `resolver.resolve(state.machineId)` empty→UNKNOWN014（RTS-STR-013）；variable 模板（Tinkers 无固定 spec）→UNKNOWN014；`template.toSpec()` 必须 equals 传入 spec，否则 UNKNOWN014；站点包围盒尺寸与模板 size 不符→UNKNOWN006（不静默裁剪/偏移，不猜阵列副本；每份 copyIndex 由调用方以独立 BuildSite 传入）。
  5. 构造 `FormationCacheKey(templateId,dimension,controllerWorld,worldRevision,gtVersion,structureLibVersion,machineId)`；若有 cache 则查精确键（**仅FORMED/INCOMPLETE 会入缓存；UNKNOWN 永不入**；256 LRU；版本/修订/机器/维度变化即 miss）。当前实现缓存查找发生在 snapshot/controller读取之后（缓存命中可避免适配/规则求值，但不省 WorldQuery/控制器探测；每次仍校验 revision）。缓存结果直接返回不重复规则；UNKNOWN 不入。
  6. 构造 `ControllerFacts(machineId,true,true,formedFlag,mappedErrorKind,rawErrorCode string,maintenanceDue,snapshot.tick,snapshot.revision)`；`StructureWorldAdapter.adapt` 后调 **P084 `FormationRules.evaluate(template,evidence)`** 得三态（未加载/UNKNOWN→UNKNOWN016；required missing→INCOMPLETE012；错块/方向/可选错→INCOMPLETE013；控制器不可读/不支持/errorKind UNKNOWN→UNKNOWN014；STRUCTURE_MISSING→INCOMPLETE012；STRUCTURE_MISMATCH→INCOMPLETE013；STRUCTURE_MAINTENANCE仅维护；formedFlag NO→INCOMPLETE012、UNKNOWN→UNKNOWN014；仅全 match+controller确认→FORMED）。世界缺格即使控制器自报 formed YES 仍 INCOMPLETE012；controller stale报 formed NO 且世界匹配→INCOMPLETE012。
  7. 可选 `StructureLibReader`：抛异常/返回 null/empty 视为不可用不阻断；present 状态与 P084结果不同→强制 UNKNOWN014（证据 `structurelib_conflict:<state>`），不选边；一致保留 P084结果。StructureLib 自报 FORMED 不能绕过世界回读/控制器。
  8. 缓存 put 仅对 FORM/INCOMPLETE（由 FormationCache 保证）。返回 `FormationResult(state,controllerWorld,issues,evidence)`；证据含模板/机器/revision/tick/missing/mismatch/unknown/code/controller状态。
- **`MaintenanceChecker`/`MaintenanceReport`/`MaintenanceState`**：独立于 `FormationState`；`check(controller,template)`：null/不可读/不支持/template null or variable/formedFlag!=YES→UNKNOWN `RTS-STR-011`；maintenanceDue UNKNOWN→UNKNOWN011；maintenanceDue YES 或 maintenanceProblems 非空→DUE `RTS-STR-010`（problems 仅计数，不写内容）；否则 OK。`check(...,maintenanceModeNone=true)` 对可读支持已成型 controller 直接 OK（P054 maintenanceMode=NONE 由调用方/FFallback传入）。不自动修复/不清欠账/不开维护仓。结构 FORM 与维护 DUE 并存由调用方判定整体可用性（`report.usable()` 仅 OK true）。
- **`FormationCache`**：synchronized `LinkedHashMap(accessOrder=true)` 容量 256 LRU；`get`、`put`（UNKNOWN 返回 false 不入）、`invalidate`、`clear`、`size`；键 record 含全部七要素；否定证据 INCOMPLETE 仅与 revision/version/machine 键关联，不跨维/跨修订复用。
- **`StructureDiagnostics`**：不可变字段（templateId,machineId,state,errorKind,rawErrorCode,missing,mismatch,unknown,revision,gtVersion,structureLibVersion,issues）及 `emit(DiagnosticSink,seq,atMs,sessionId)` 经 P010 发 INFO 事件，仅计数/版本/码，无坐标/NBT/库存/玩家；**当前 GtFormationVerifier 未自动调用 emit**（独立工具，调用方可按结果构造）。
- **错误码**：复用 C06 运行时 `RTS-BLD-006/012/013/014/015/016`；修订不一致用既有 `RTS-BLD-035`；`RTS-STR-010/011/012/013` 仅诊断/维护报告细分；不新增 `RTS-BLD-*`；无 lang（§3 无语言文件）。

## 验证（最终基线 `rewrite-v2@10ae8081`）

- 环境：`%TEMP%\gtnhrts-p085-ascii` ASCII 镜像；JDK25.0.1；GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-ascii`。
- 编译：`.\gradlew.bat compileRtsArchitectJava --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m5s**（首次全依赖编译）。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.structure.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 21s**；**15/15 PASSED**（GtFormationVerifier4、StructureUnknown3、MaintenanceCheck2、FormationCache2、StructureWorldAdapter2、ControllerErrorMapper2）。
- 合并 `10ae8081` 后整树：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m6s**；纯 **829/829 PASSED**（196 纯套件 bad0）；`r2Test` **532/532 PASSED**（122 类 = 集成基线517 + P0856类15）；总 **1361/1361 PASSED**。
- 16生产/6测试15；生产红线扫描无 MC/GT/StructureLib/NBT/文件/网络/线程/随机/墙钟/静态可变。

## 边界表覆盖证据

1. 全匹配+控制器可读 formedFlag YES+无错误+完整加载→FORMED：`GtFormationVerifierTest.formedUses...`（34格 EBF全match、view revision、controller、evidence template/revision）、`StructureWorldAdapterTest`（全26? actually34 ALL MATCH）。
2. 缺必选/缺控制器（世界回读）：`StructureWorldAdapter` air→MISSING；`GtFormationVerifierTest`/`StructureUnknownTest` 控制器自报YES但世界 required air→INCOMPLETE012+缺失issue；控制器 formedFlag NO→INCOMPLETE012。
3. 错块/错向/可选位错：`StructureUnknownTest` wrong block→INCOMPLETE013；optional missing→仍FORMED；`FormationRules` orientation 由P084验证（本包 verifier 当前传 orientationValid=true，见caveat）。
4. 控制器不可读/版本不符/未知 error id/无模板：`StructureUnknownTest` 不可读→UNKNOWN、probe不可用/9.9.9→UNKNOWN/RTS-STR-012、raw99→UNKNOWN、machineId unknown_machine→UNKNOWN/RTS-STR-013；`ControllerErrorMapperTest` 未知值/版本→UNKNOWN。
5. 未加载/读取失败/超预算/包围盒不符：`StructureUnknownTest` snapshot抛异常→UNKNOWN、site chunksLoaded=false→UNKNOWN016、small site→UNKNOWN issueRTS-BLD-006；`StructureWorldAdapterTest` unloaded/unknown confidence→UNKNOWN不空气；`FormationCacheTest` unknown不缓存。超预算由 WorldQuery/调用方边界与 radius 计算；本包 radius=站点最大轴距，不强制加载。
6. 跨维/修订不一致：`StructureUnknownTest` wrongDim→UNKNOWN015、wrongRev→UNKNOWN035；`StructureWorldAdapterTest` flags。
7. 维护欠账/问题/不可读：`MaintenanceCheckTest` OK/DUE(010)/UNKNOWN(011)、mode NONE；`GtFormationVerifierTest` formed+MAINTENANCE→FORMED结构、维护独立DUE不可用。
8. StructureLib 不可用/异常/冲突：`GtFormationVerifierTest`/`StructureUnknownTest` empty/throw不阻断；conflict→UNKNOWN014；匹配不改变FORMED。
9. 缓存同revision/修订版本机型变化/UNKNOWN/256LRU：`FormationCacheTest`、`GtFormationVerifierTest.cacheHit...`（cache命中避免规则重跑但仍调用snapshot计数；revision8重扫；UNKNOWN不入；INCOMPLETE入并命中）。
10. 阵列每份独立BuildSite/copyIndex/同型不同机：`GtFormationVerifierTest` 通过 copyIndex0/每 verify独立站点；代码不计算副本偏移，copyIndex仅输入有效性/透传；`MachineTemplateResolver` 按 machineId 绑定，未知机不按方块猜（`StructureUnknownTest`）；**本包无真实阵列每份偏移/同机型多份集成测试，阵列每份 BuildSite 由 P089/P091 构造（C06 gap）**。

## Caveats / CONTRACT-GAP / 偏差

1. **无真实 MC/GT/StructureLib 反射或世界适配实现**：16生产均为纯 Java 只读逻辑/端口；`GtCompatProbe`/`GtControllerReader`/`StructureLibReader` 必须由真实适配层注入；本包未读取实际 GT5u/StructureLib 类/字段/NBT/TE/WorldQuery，无真实 mErrorDisplayID 表或版本表（5.09.45.2/5.09.46.0 与 raw 1..3 为合成 fixture/契约值，真实 GT 未验证，任何其他版本/错误 ID fail-closed UNKNOWN）。无真实客户端/存档/实机；无头 fake 不称实机通过。
2. **GtControllerState 无实际朝向/未读控制器 mErrorDisplayID**：由注入 reader 提供 formedFlag/rawErrorCode/maintenanceDue/problems/版本；`GtFormationVerifier` 当前传 `orientationValid=true` 给适配器，未校验控制器实际朝向/错向 013 的现场读取（P084 规则/API 支持，但本包缺朝向读取端口）；世界回读只识别 air/blockId accepted/mismatch，不读 meta/property 真实配置（BlockView 只有 stateKey，解析整数作 meta 非状态属性解析）；同 blockId 不同 meta/机型需要 P054/P085 真实适配扩展。
3. **Maintenance 未集成进 verifier 返回值**：`GtFormationVerifier` 仅返回 `FormationResult`三态；维护由调用方另行 `MaintenanceChecker.check`；结构FORMED + 维护DUE 的“整体不可用”需调用方组合判断（本包不替 P054/P089 判定站点可用性）。maintenanceMode NONE 通过重载显式传 true，不自动从 P054 catalog 透传到 checker。FormationResult evidence未 embed MaintenanceReport。
4. **缓存查找位置**：为保证 key 含 controller machineId/gtVersion，当前先 WorldQuery.snapshot + GtControllerReader/Resolver 再查缓存；命中可跳过 StructureWorldAdapter/FormationRules/StructureLib交叉，但不跳过 snapshot 与控制器读取；每 verify 仍做 revision/dimension/spec/bounds/绑定校验。UNKNOWN 永不入；仅 FORM/INCOMPLETE；否定证据绑定 revision/version/machine key（revision/version/machine变更即miss）。无跨世界/跨维/持久化/TTL。
5. **MachineTemplateResolver**：仅六模板 fallback/P054 catalog `machineId` 精确匹配；真实 P054 machineId（含 GT5u 机器实际 id）未核对；未支持 LCR/装配线等→empty/UNKNOWN014（不猜）；P054 catalog requiresStructure=false 返回 empty（P085不验）；maintenanceMode 仅存 Binding 未自动驱动 checker；Tinkers variable 模板→verifier UNKNOWN014（无固定 spec）。
6. **StructureLibReader 仅可选交叉核对**：无真实 StructureLib 类/版本/API探测；empty/异常当不可用；present 状态与P084不同即冲突 UNKNOWN014，不做更细的证据合并/重试。
7. **修订不一致使用既有 RTS-BLD-035**（P085运行时列表未单列该码，取C06现成 stale 码），snapshot 异常/控制器不可用统一 UNKNOWN014；无新增 BLD 码；`StructureDiagnostics.emit` 未自动调用；无 lang/资源；未打包/未递增版本/无独立 reviewer。
8. **未接 P089/P090/P091/P092/P103/P099/P147**；未实现阵列副本偏移/控制器真实朝向/真实维护仓读取/修复；不写 NBT/世界/库存/团队/服务端。

## 给后继
- **P089/P090**：每次派发/动作前调用 `GtFormationVerifier.verify`，不要只信缓存/旧结果；调用后另行 `MaintenanceChecker.check`；UNKNOWN/INCOMPLETE/DUE 均不得当可用，C04 的 `allowUnverifiedStation` 仅策略层显式允许且执行前确认；阵列每份独立 `BuildSite`（C06 gap）。
- **P147/P103**：补真实只读 GT5u 控制器/mErrorDisplayID 表/版本、StructureLib、WorldQuery 适配和存档实机矩阵（成型/缺块/错向/断电/维护欠账/StructureLib不可用/版本不符/阵列/同型不同机），核对 machineId↔P084 模板映射与 meta/朝向读取；无实机不得标通过。
- **P089/P091/P092**：只读消费 FormationResult/MaintenanceReport；不直接调 verifier 内假端口或绕过检查。
