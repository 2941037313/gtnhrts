# P085 · 多方块识别与成型/维护验收

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P085 · 多方块识别与成型/维护验收 |
| 模块 / 源集 | `architect`：`rtsArchitect`（GT/StructureLib 只读适配 + P084 规则消费 + 维护验收）；MC/GT 细节集中本包兼容层 |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-C |
| 前置包 | P029（`WorldQuery`/`WorldSnapshot`/`MachineView`/`BlockView`/`TriState`）、P054（机器目录/机型身份与 structure/maintenance 条件）、P084（模板/位姿/成型规则）；P080（锚点/变换公式，同模块只读）；P010（诊断）；后继 P089/P090/P091/P092/P103/P099/P054 |
| 写集 | `src/rtsArchitect/java/com/gtnhrts/rts/architect/structure/**`；`src/test/java/com/gtnhrts/rts/architect/structure/**` |
| 完成后仓库状态 | `GtFormationVerifier implements FormationVerifier`：P029 快照 + GT 控制器 `mErrorDisplayID` 只读回读 + 可选 StructureLib + P084 三态；GT 错误码→`ControllerErrorKind` 映射；`MaintenanceReport{OK,DUE,UNKNOWN}`；仅带 revision 的否定证据缓存；无头与实机分列 |
| 引用不重定义 | `FormationState`/`FormationResult`/`FormationIssue`/`FormationVerifier`/`BuildSite`/`BuildWorldView`/`BlockIdentity`（C06/P006）；`WorldQuery`/`WorldSnapshot`/`MachineView`/`BlockView`/`Observation`/`TriState`（C03/P003）；`GridPos`（C06）；P084 `StructureTemplate`/`StructurePose`/`FormationEvidence`/`ControllerFacts`/`ControllerErrorKind`；不定义别名、不重定义模板 |

## 1. 目的与四层边界
**做什么**：实现多方块识别与成型/维护验收：经 `api.world.WorldQuery` 只读快照与 `BuildWorldView` 适配读站点、格、区块加载态；读 GT 控制器只读状态（机型、成型标志、`mErrorDisplayID` 服务端错误码、维护欠账/维护问题）与可选 StructureLib 只读回读；绑定 machineId→P084 模板；调用 P084 规则得 `FormationResult`（仅三态）；维护验收 `MaintenanceReport`；带 revision 的否定证据缓存；诊断；供 P089/P090/P091/P092/P103/P054/P099 消费。
**不做什么**：不定义模板/角色/位姿/坐标（P084）；不写世界/方块/NBT/控制器/仓室；不调 GT `checkStructure`/`construct` 等会改状态或生成结构的方法；不点维护仓/不开窗/不模拟右键/不自动修复维护；不做计划/放置/拆除/修复/投影（P089–P092/P087）；不做机器能力/配方/站点（P054）；不改 API/build/CI/旧代码；无团队/服务端。
**以什么形式**：`GtFormationVerifier implements FormationVerifier`；注入 `GtControllerReader`、`StructureWorldAdapter`、`StructureLibReader`、`MachineTemplateResolver`、`ControllerErrorMapper`、`StructureDiagnostics`、`FormationCache`；GT/StructureLib 类名/字段只在兼容层（版本探测 + try/catch + 降级，失败不缓存为成功）；三态/角色/位姿规则在 P084，本包只做读取、错误码映射、维护、缓存、诊断。
**做到什么程度**：`compileRtsArchitectJava` 通过；`GtFormationVerifierTest`（C06 §7 冻结名）覆盖三态/控制器错误码/未知/未加载/错向/维护/缓存；无头用 fake `WorldQuery`/fake 控制器/错误码表；GT/StructureLib/维护实机另列实例、版本、存档、步骤与结果，不用无头冒充实机。

## 2. 上下文与接缝
- 契约：C06 §3（锚点/变换公式）、§4.3（三态；缺必选 012；错向/错位 013；控制器/机型不可读或不支持 014；GT 镜像默认拒绝；UNKNOWN 不缓存为成功；失败缓存仅带 revision 的否定证据）、§4.10（重试/限制）、§5（001–003/007/012–016）、§7（`GtFormationVerifierTest`、B01–B05、MM 验收）；C04 §4（`structure=NO`/`maintenance=NO` 永不可用；UNKNOWN 仅 `allowUnverifiedStation=true` 且标 `UNVERIFIED_STATION`，执行前必须确认；不得把 UNKNOWN 当 YES）；C03 §2/§3（`WorldQuery`/`MachineView`/`BlockView`/`TriState`/`Observation`）；C07/P010 脱敏；C10 源集边界。
- 上游：P029 实现 `WorldQuery`（经 `RtsContext` 注入，不 import `rtsAutomation` 实现）；P054 机器目录/机型身份与成型/维护条件（不重定义）；P084 模板/`StructurePose`/`FormationRules`/`FormationEvidence`/`ControllerFacts`/`ControllerErrorKind`；P080 锚点/变换公式（只读）；P003 `api.world`；P010 `DiagnosticSink`。
- 下游：P089/P090 在派发/验收前调用；P091/P092 目标格复核；P103 诊断；P099 全息回读对照；P054 站点快照消费结论；P100/P101 MM 验收以世界回读+成型判定（不把 MM 引导/完成当已成型）。
- 不读旧 GT/StructureLib 适配实现或研究长文；不改 P029/P054/P080/P084、`api.*`、build/CI/旧代码；不写 MM NBT、不模拟右键。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/structure/
  package-info.java StructureCodes.java GtCompatProbe.java GtControllerState.java GtControllerReader.java
  ControllerErrorMapper.java StructureWorldAdapter.java StructureLibReader.java MachineTemplateResolver.java
  MaintenanceState.java MaintenanceReport.java MaintenanceChecker.java FormationCacheKey.java FormationCache.java
  StructureDiagnostics.java GtFormationVerifier.java
src/test/java/com/gtnhrts/rts/architect/structure/
  GtFormationVerifierTest.java StructureUnknownTest.java MaintenanceCheckTest.java FormationCacheTest.java
  StructureWorldAdapterTest.java ControllerErrorMapperTest.java
```
**禁止**：不改 `archcore.structure.*`（P084）、`architect.blueprint.*`、`api.*`、P029/P054/P080/P089–P092；不反射调用 GT `checkStructure`/`construct`/会改状态的方法；不直接 `Files.write`；不写团队/服务端；不把无头测试写成实机通过。

## 4. 契约与类型
- **直接使用**：`FormationVerifier.verify(StructureSpec spec, BuildSite site, int copyIndex, BuildWorldView view)`、`FormationResult`/`FormationIssue`/`FormationState`、`BuildSite(siteId, dimension, anchorCell, targetMin, targetMax, worldRevision, observedAtTick, chunksLoaded)`、`BuildWorldView(chunkLoaded/blockAt/isReplaceable/cableIdAt/connectionsAt/revision)`、`BlockIdentity(blockId, meta, machineId)`（C06/P006）；`WorldQuery.snapshot(ViewScope)` → `WorldSnapshot`/`MachineView(pos, machineId, tier, formed, maintenanceDue, powered, observation)`/`BlockView`/`TriState`/`Observation`（C03/P003）；`GridPos`（C06）。
- **`GtControllerState`**：`(machineId, readable, supported, formedFlag: TriState, errorKind: ControllerErrorKind, rawErrorCode: int, maintenanceDue: TriState, maintenanceProblems: List<String>, gtVersion, structureLibAvailable)`；只读读取：方块/TE 身份、GT 多块控制器类型、成型标志、`mErrorDisplayID`、维护欠账/维护仓问题、GT 版本；不读库存/能量/NBT 内容、不调用带副作用方法；异常 → `readable=false`/`errorKind=UNKNOWN`；类/字段缺失或版本不符 → `supported=false`；读取失败不缓存为成功。
- **`ControllerErrorMapper`**：`rawErrorCode`（GT `mErrorDisplayID`）→ `ControllerErrorKind`；`0`→`NONE`；结构缺失类→`STRUCTURE_MISSING`；错向/错位/错块类→`STRUCTURE_MISMATCH`；维护类→`MAINTENANCE`；未知/新增/负值/越界→`UNKNOWN`（保留 raw 值）；映射表按 GT 版本冻结在实现与夹具；**不读本地化文案做判断**；未实机确认的 ID 一律 `UNKNOWN`，不猜。
- **`StructureWorldAdapter`**：由 `WorldQuery.snapshot`（站点包围盒+控制器、单次有界）+ `BuildSite` 构造 `BuildWorldView` 与 `FormationEvidence`；`chunkLoaded=false`/未读到/超预算 → 对应格 `UNKNOWN`，不当空气/缺失/匹配；`BlockIdentity` 取快照 `blockId` + meta/stateKey（不猜机器 id；机器 id 由控制器回读）；不强制加载区块、不写世界；跨维检测（快照维度≠站点维度）→ 拒绝。
- **`StructureLibReader`**（可选）：只读结构与成型信息；版本探测；不可用/异常 → `available=false`，不提供证据，不阻断（以控制器+世界为基证据）；可用时只做交叉核对，与控制器/世界冲突 → `UNKNOWN`（证据冲突，不选边）；**不调用 `construct`/自动建造/任何写入**；不在 RTS 相机下驱动原生输入。
- **`MachineTemplateResolver`**：`machineId`→P084 `templateId`；P054 机型目录存在时以其 `machineId`/`requiresStructure`/`maintenanceMode` 为准；内置回退表（GT EBF/vacuum_freezer、Railcraft coke_oven/blast_furnace/water_tank、TConstruct smeltery，键取 P054 目录 `machineId` 原值）；未知/缺失/冲突/未内置（如 LCR/装配线）→ `UNKNOWN`+`014`（不猜模板、不按方块外形猜机型）；`requiresStructure=false` 不由 P085 验证（P054 处理）、`maintenanceMode=NONE` 维护 `OK`。
- **`GtFormationVerifier` 判定组合**：① 校验 `spec` 与站点尺寸/模板一致、模板已登记、机器与模板匹配（否则 `UNKNOWN`+`014`；包围盒不符 → `006` 拒绝）；② 维度一致（跨维 `015` 前置拒绝，返回 `UNKNOWN`+`015` 不缓存）；③ `view.revision()`/快照 revision 与 `site.worldRevision` 一致（不一致 → `UNKNOWN`，不缓存，由调用方重取）；④ 读控制器实际朝向，经 P080 `OrientationTable`/`TransformMath` 得 `Transform`（仅 yaw、`up=UP`；越界→`002`/`003`，方向/错位→`013`）；⑤ 按 0 基 `StructureSpec` + 站点 `targetMin..targetMax` 扫描各格 + 读控制器/维护 + 可选 StructureLib；⑥ 调 P084 `FormationRules`；⑦ 返回 `FormationResult`；`FORMED` 仅当 P084 规则 + 控制器确认 + 世界回读 +（可用时）StructureLib 一致；放完/投影 DONE/MM 引导完成不调用、不判 `FORMED`；`UNKNOWN` 不缓存成功。
- **维护**：`MaintenanceChecker.check(controller, template)` → `MaintenanceReport(MaintenanceState state, List<FormationIssue> issues, String evidence)`；`MaintenanceState{OK, DUE, UNKNOWN}`；`maintenanceDue=FALSE` 且无维护问题 → `OK`；`TRUE`/维护问题/维护仓问题 → `DUE`+`RTS-STR-010`；不可读/不支持/未加载/结构未成型 → `UNKNOWN`+`RTS-STR-011`；维护与结构分离：结构 `FORMED` 但维护 `DUE` 仍不可当可用（C04）；只报告，不自动修复、不代开维护仓、不点击；`UNKNOWN` 按拒绝处理（C04 仅策略允许的 UNKNOWN 可用且执行前确认）。
- **错误码**：运行态只用 C06 `012`/`013`/`014`/`015`/`016`/`006`（判定状态）与 C06 既有码，不新增 `RTS-BLD-*`；维护/诊断细分新增 `RTS-STR-010 MAINTENANCE_DUE`、`011 MAINTENANCE_UNKNOWN`、`012 CONTROLLER_VERSION_UNSUPPORTED`、`013 TEMPLATE_BINDING_MISSING`（`RTS-STR-012/013` 仅作诊断细分，状态仍按 `UNKNOWN`+`014` 报告）。诊断带模板/机器/状态/错误码/修订/计数与证据，不以文案判断。
- **缓存**：`FormationCache` 键 `(templateId, dimension, controllerWorld, worldRevision, gtVersion, structureLibVersion, machineId)`；仅 `FORMED`/`INCOMPLETE` 可缓存；**`UNKNOWN` 永不缓存**；否定证据只允许带 revision（revision/版本/机器变化即失效）；有界 256（LRU）；无跨维/跨世界；命中亦校验 revision；缓存不替代每次动作前重查。

## 5. 实现规格
- **读取顺序/预算**：先取 `WorldQuery.snapshot`（站点包围盒 + 控制器，单次、有界；超界显式失败，不静默截断）→ 校验站点/维度/修订 → 读控制器（只读一次）→ 可选 StructureLib → 逐格证据 → P084 规则；不逐格重复扫描；异常 catch 降级 `UNKNOWN`；不把异常文本当状态。
- **三态判定（按 P084 优先级）**：未加载/读失败 → `UNKNOWN`+`016`；required 缺失 → `INCOMPLETE`+`012`；错块/错向/可选错 → `INCOMPLETE`+`013`；控制器不可读/机型不支持/未知错误码/无模板 → `UNKNOWN`+`014`；映射错误 → `INCOMPLETE`+`012`/`013`；匹配 + `formedFlag=TRUE` + 无结构错误 → `FORMED`；`formedFlag=FALSE` 且无缺格 → `INCOMPLETE`+`012`；`formedFlag=UNKNOWN` → `UNKNOWN`+`014`；仅维护类错误 → 结构可 `FORMED`、维护 `DUE`（维护不使结构变 `INCOMPLETE`，但整体不可用）；任何缺证据不得 `FORMED`。
- **控制器/错误码**：只读字段/标志（`mErrorDisplayID` 等），不调 `checkStructure`/`construct`/`getInfoData` 等可能改变状态或引发同步的路径；字段缺失/版本不符 → `UNKNOWN`；`0` 与“字段读不到”严格区分；错误码映射表随 GT 版本；不读文案/聊天/工具提示；不缓存失败为成功。
- **StructureLib**：探测类/版本/可用性；只读查询；不可用→不阻断；冲突→`UNKNOWN`；不 `construct`、不自动建造、不在 RTS 相机下驱动原生输入；不缓存成功。
- **跨维/未加载/阵列**：维度不一致 → `015` 拒绝；未加载 → `UNKNOWN`+`016`，不等待成阻塞（由 P089/P090 决定等待/失败），不先扣料、不静默跳过；阵列每份一个 `BuildSite`（`targetMin/targetMax`=该份包围盒，`copyIndex` 仅作标识/诊断），P085 不猜副本偏移；`spec` 与站点尺寸不符 → `006` 拒绝；同型不同 GT 机型按 `machineId`/`BlockIdentity` 区分，不按方块类型猜。
- **维护**：见 §4；结构未成型时维护不评（`UNKNOWN`）；`RTS-STR-010/011` 只作诊断/报告；不自动修复、不清维护欠账、不读/改维护仓内容。
- **诊断/线程**：`GtFormationVerifier` 与读取在 `@MainThread`（`WorldQuery.snapshot` 要求）；缓存/诊断可跨线程访问但同步；`StructureDiagnostics` 经 P010：`templateId/machineId/state/errorKind/rawErrorCode/missing/mismatch/unknown/revision/gtVersion/slVersion`，精确坐标默认脱敏（`sensitive=true` 才带），不含 NBT/库存/玩家数据；`messageKey` 交 UI。
- **实机**：GT/StructureLib/维护必须另列：GTNH 实例与 GT5u/StructureLib/TConstruct 版本、存档、场景（EBF 成型/缺块/错向/断电/维护欠账/StructureLib 不可用/版本不符）、步骤、证据（截图/日志/状态）；未做写“未实机”，不由无头替代。

## 6. 算法预置
- **三态真值**：仅 `FORMED/INCOMPLETE/UNKNOWN`；`FORMED` 需“世界格匹配 + 控制器 `formedFlag=TRUE` + 无结构错误 + 加载完整 +（可用时）StructureLib 一致”；`UNKNOWN` 不当成功、不缓存成功；放完/投影 DONE/MM 引导/单击不参与；控制器与世界冲突时以世界缺/错格判 `INCOMPLETE`，证据写明分歧。
- **控制器错误码映射**：`raw=0`→`NONE`；结构缺失类→`STRUCTURE_MISSING`（→`012`）；方向/错位/错块类→`STRUCTURE_MISMATCH`（→`013`）；维护类→`MAINTENANCE`；未登记/新/异常值→`UNKNOWN`（→`014`）；按 GT 版本冻结映射表；不读文案；未实机确认的 ID 不猜。
- **维护**：`maintenanceDue=FALSE` 且无问题 → `OK`；`TRUE`/问题列表非空 → `DUE`；不可读/未知 → `UNKNOWN`；`maintenance` 独立于 `FormationState`；结构 FORMED + 维护 DUE = 整体不可用（C04）；`UNKNOWN` 仅策略允许且执行前确认。
- **缓存/未知**：键含模板/维度/控制器/修订/GT/SL 版本/机型；只缓存 `FORMED`/`INCOMPLETE`；否定证据带 revision；`UNKNOWN` 永不缓存；有界 256 LRU；修订/版本/控制器变化即失效；缓存不跨世界/跨维；每次派发/动作前重查（P089/P090/P091 调）。
- **限制**：GT/Railcraft 镜像默认拒绝（`003`）；未知/不支持机型/版本/StructureLib 冲突 → `UNKNOWN`；未加载不猜；不把同型不同机混为一谈；不把“方块数量够”当成型。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 全部匹配 + 控制器可读且 `formedFlag=TRUE` + 无结构错误 + 加载完整 | 唯一 `FORMED` 路径；放完/投影 DONE/MM 引导不产生 FORMED | — |
| 2 | 缺必选格/缺控制器（世界回读） | `INCOMPLETE`+`012`，列缺失格；即使控制器 stale 报 formed 也以世界为准 | 012 |
| 3 | 错块/错向/可选位错/控制器未确认 | `INCOMPLETE`+`013`（控制器未确认用 `012`）；不因“已放完”放行 | 013/012 |
| 4 | 控制器不可读/GT 版本不符/未知 `mErrorDisplayID`/无模板绑定 | `UNKNOWN`+`014`；不猜 FORMED/INCOMPLETE；不缓存成功 | 014、STR-012/013 |
| 5 | 未加载区块/快照读失败/超预算/站点与模板包围盒不符 | 未加载→`UNKNOWN`+`016`；包围盒不符→`006` 拒绝；不当缺失/不先扣料 | 016/006 |
| 6 | 跨维/快照 revision 与站点不一致 | 跨维→`015` 拒绝；修订不一致→`UNKNOWN` 不缓存、调用方重取；不复用坐标 | 015 |
| 7 | 维护欠账/维护仓问题/维护不可读 | 结构可 `FORMED` 但维护 `DUE`（`STR-010`）不可当可用；不可读→`UNKNOWN`（`STR-011`）；不自动修复 | STR-010/011 |
| 8 | StructureLib 不可用/异常/与控制器或世界冲突 | 不可用→不阻断、不作证据；冲突→`UNKNOWN`；不 `construct`/不写/不模拟右键 | 014 |
| 9 | 缓存：同 revision 命中、修订/版本/机型变化、UNKNOWN、有界 256 | 仅同 revision 命中；变化即失效；`UNKNOWN` 永不缓存；否定证据带 revision；有界 LRU | — |
| 10 | 阵列每份站点/`copyIndex`/同型不同 GT 机型 | 每份独立 `BuildSite`，`copyIndex` 仅标识；不猜副本偏移；`machineId` 不同→模板不匹配/`UNKNOWN`；不按方块猜机型 | 006/014 |

## 8. 施工步骤与验证命令
1. 核对 C03 `WorldQuery`/`MachineView`/`TriState`、C06 `FormationVerifier`、P084 `StructurePose`/`FormationRules`/`ControllerFacts`、P054 机型目录、P080 锚点/变换公式、P010 诊断；缺则 `BLOCKED`（不另造世界/模板/机型接口）。
2. 写只读适配：`GtCompatProbe`（版本探测）、`GtControllerReader`/`GtControllerState`、`ControllerErrorMapper`、`StructureWorldAdapter`、`StructureLibReader`、`MachineTemplateResolver`；全部只读、try/catch、降级、无写操作。
3. 写验收与缓存：`GtFormationVerifier`（三态组合/优先级/跨维/修订/阵列）、`MaintenanceChecker`/`MaintenanceState`/`MaintenanceReport`、`FormationCache`/`FormationCacheKey`、`StructureDiagnostics`。
4. 写无头测试（fake `WorldQuery`/控制器/错误码/StructureLib/缓存/阵列）；覆盖边界表 10 行；C06 冻结名 `GtFormationVerifierTest` 必在。
5. 运行验证：
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.structure.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：`compileRtsArchitectJava` 为 `BUILD SUCCESSFUL`；`r2Test` 全通过；`r2Check` 通过；实机按 §5 另列，未做写“未实机”，不把无头测试当实机通过。

## 9. GitHub 交付
- 分支 `pkg/P085-structure-validation`；提交 `feat(r2-architect): verify GT multiblock formation and maintenance`、`test(r2-architect): cover unknown states, error mapping and revision cache`；PR `[P085] 多方块识别与成型/维护验收`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04` §5.2：写集、三态/错误码/维护/未知/缓存证据、只读与无写/NBT/`construct`/右键证据、实机清单（实例/版本/存档/步骤/结果）、与 P084/P089/P090/P103 接缝；不合并、不 force push；缺口→回执。

## 10. 红线与回执
- 红线：只写 §3；不定义模板/角色/位姿/坐标（P084）；不写世界/方块/NBT/控制器/仓室、不调 `checkStructure`/`construct`/改状态方法、不点维护仓/不自动修复/不模拟右键；不把放完/投影 DONE/MM 引导完成当 FORMED；不把 UNKNOWN 当成功/缓存成功；不把未加载当缺失/空气；不读文案判错；不改 P029/P054/P080/P084/API/build/CI/旧代码；不写团队/服务端；不把无头当实机；无 占位/两方案/工期。
- **CONTRACT-GAP**：① C06 `FormationVerifier.verify` 仅给 `copyIndex`，`BuildSite` 无每份阵列/变换字段；P080 已提供 `ArrayLayout`/`controllerWorlds`，P085 要求 P089/P091 按每份包围盒构造独立 `BuildSite`（`targetMin/targetMax`=该份包围盒，`copyIndex` 仅标识），否则 `BLOCKED`（不猜偏移）；② `ControllerErrorKind`/`mErrorDisplayID` 映射表未在 C06/C04 冻结；P085 在实现+夹具按 GT 版本冻结、未知 ID 一律 `UNKNOWN`，并需实机核对；③ P054 已给 `machineId`/`requiresStructure`/`maintenanceMode`，但未给 templateId；P085 `MachineTemplateResolver` 按 P054 `machineId` 绑定 P084 `templateId` + 内置回退表，未知/冲突→`UNKNOWN` `014`；实际 `machineId` 命名需与 P054 表对齐，对不齐→`BLOCKED`（不改 P054）；④ P084 锚点坐标→0 基 `toSpec()` 平移见 P084 回执，P085 只消费 0 基 `StructureSpec`、以 `targetMin..targetMax` 为包围盒，不另写偏移。
- 回执（`04` §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；变更文件清单；命令与通过数；边界表 10 行证据；实机已做/未做清单；偏离/缺口如上；后继入口：`GtFormationVerifier`/`MaintenanceChecker`/`MaintenanceReport`/`FormationCache`，P089/P090/P091 每次派发/动作前重查，不得把缓存当永久事实。
