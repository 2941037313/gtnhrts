# P084 · 结构模板、多方块角色与成型规则

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P084 · 结构模板、多方块角色与成型规则 |
| 模块 / 源集 | `architect`：`rtsArchCore`（纯模板/角色/位姿/成型规则）；零 MC/Forge/GT/旧代码 |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-C |
| 前置包 | P006（`StructureSpec`/`StructurePart`/`StructureRole`/`FormationState`/`BuildSite`/`BuildWorldView`）、P055（多方块/端口拓扑语义，只读接缝）、P079（蓝图模型/锚点与 0 基坐标口径）；后继 P085/P089/P091/P092/P103/P099 |
| 写集 | `src/rtsArchCore/java/com/gtnhrts/rts/archcore/structure/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/structure/**` |
| 完成后仓库状态 | 5 类固定模板（GT EBF/冷冻机、Railcraft 焦炉/高炉/水塔）+ 匠魂可变规则的族/角色/必需/可选/位姿冻结；EBF 34 格、冷冻机 26 格与控制器偏移对账；三态成型规则纯可测；GT/Railcraft 禁镜像、匠魂限制可判定 |
| 引用不重定义 | `StructureSpec`/`StructurePart`/`StructureRole`/`FormationState`/`FormationResult`/`FormationIssue`/`BuildSite`/`BuildWorldView`/`GridPos`/`Pivot`/`Transform`/`Face`（C06/P006）；`TriState`（C03/P003）；`ItemKey`（C02）；P055 端口/所有者；P079 蓝图模型；模板/角色规则/位姿/证据/三态判定归本包 |

## 1. 目的与四层边界
**做什么**：在 `archcore.structure.*` 冻结结构模板与成型规则：模板族（GT/Railcraft/匠魂）、模板与可变规则、角色（CONTROLLER/CASING/HATCH/COIL/ANY/OPTIONAL）、必需/可选、锚点/位姿/允许变换（4 yaw、无俯仰/滚转、禁镜像）、模板→0 基 `StructureSpec` 的唯一平移、`FormationEvidence` + `ControllerFacts` → 三态判定（`FormationRules`）；为 P085/P089/P091/P092/P103/P099 提供唯一模板数据与规则。
**不做什么**：不读 MC 世界/GT/StructureLib 控制器、不写 NBT/不放置/不拆除/不修维护/不模拟右键（P085/P091/P092）；不做蓝图格式/捕获/变换/阵列/差异（P079–P082）；不做机器能力/配方/站点（P054）；不做端口容量/所有者（P055）；不写世界/库存/能量/隐私；不改 API/build/CI/旧代码；无团队/服务端。
**以什么形式**：不可变 record/枚举 + 无状态规则 + 内置注册表（`StructureTemplateRegistry`/`BuiltinTemplates`）；模板数据与规则分离；集合 `copyOf`；无 I/O、无静态可变状态、无 MC 类型；坐标与 C06 §3 一致，唯一一次平移由 `StructureTemplate.toSpec()` 完成，他人不得另写偏移。
**做到什么程度**：`compileRtsArchCoreJava` 通过；`StructureSpecTest`/`StructureRoleTest`/`StructurePoseTest`/`StructureMatcherTest`/`StructureRuleSetTest`/`FormationStateTest` 覆盖边界表 10 行；EBF 34 格/冷冻机 26 格、控制器偏移、必需/可选、位姿拒绝、三态与未知不缓存成功有正反例；P085 可零偏移消费。

## 2. 上下文与接缝
- 契约：C06 §1（P084–P085 包边界）、§3（锚点/变换/阵列唯一公式）、§4.3（三态；缺必选 012；错向/错位 013；控制器/机型不可读或不支持 014；GT 镜像默认拒绝；UNKNOWN 不缓存为成功）、§5（001–003/006/012–014/016）、§7（EBF 34 格/冷冻机 26 格、B01–B05、`StructureSpecTest`/`FormationStateTest`）；C04 §4（structure/maintenance 为 NO 永不可用、UNKNOWN 仅策略允许且执行前确认）；C10 §1/§3；P006 §4 字段绑定。
- 上游：P006 API 类型；P055 端口/所有者/共享拓扑语义（模板只标角色与可接受块，不定义端口容量/所有者）；P079 蓝图模型/锚点/`StructureRole` 口径；P054 机型身份（P085 侧绑定，本包只按 family/templateId 建模）；P029 只读世界经 P085 注入，本包不读。
- 下游：P085 消费模板/位姿/规则，回读世界与 GT 控制器并产出 `FormationEvidence`/`ControllerFacts`；P089/P091 由模板生成施工/拆除依赖；P092 拆前风险；P103 诊断；P099 全息只读引导；P081 差异/材料。
- 不读旧代码/研究长文；不改 P079–P083/P085、`api.*`、P055/P054、build/CI/旧代码。

## 3. 精确写集
```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/structure/
  package-info.java StructureCodes.java StructureFamily.java StructurePose.java StructureTemplate.java
  BuiltinTemplates.java StructureTemplateRegistry.java StructureRuleSet.java StructureRules.java
  StructureMatcher.java FormationEvidence.java CellObservation.java ControllerFacts.java ControllerErrorKind.java
  FormationRules.java StructureValidation.java StructureDiagnostics.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/structure/
  StructureSpecTest.java StructureRoleTest.java StructurePoseTest.java FormationStateTest.java
  StructureMatcherTest.java StructureRuleSetTest.java
```
**禁止**：不改 `archcore.blueprint.*`（P079–P081）、`api.*`、P085 写集、P054/P055、build/CI/旧代码；不新增 API 类型/枚举；不写世界/网络/文件/团队/服务端；不把模板坐标/角色语义写进 `api.*`。

## 4. 契约与类型
- **API 直接使用**：`StructureSpec(structureId, displayName, size, parts, controllerCell, pivot, mirrorAllowed, requiredMods)`、`StructurePart(role, required, acceptedBlockIds)`、`StructureRole`、`FormationState{FORMED,INCOMPLETE,UNKNOWN}`、`FormationResult(state, controllerWorld, issues, evidence)`、`FormationIssue(code, worldPos, detail)`、`BuildSite`、`BuildWorldView`、`GridPos`/`Pivot`/`Transform`/`Face`（C06/P006）；`TriState`（C03）；不定义别名、不加第四态。
- **模板/位姿**：`StructurePose(controllerCell, pivot, boundsMin, boundsSize, canonicalForward=SOUTH, canonicalUp=UP, allowedYawOnly=true, mirrorAllowed=false)`（恒等朝向与 P080 `OrientationTable` 的 `(SOUTH,UP)` 一致）；模板坐标=**锚点坐标**（允许负值，与 0 基捕获蓝图不同）；`boundsMin/boundsSize` 为全部 parts 的包围盒；`StructureTemplate(templateId, family, displayName, spec, pose)`；`toSpec()` 做唯一平移：`cell' = cell − boundsMin`、`controllerCell' = controllerCell − boundsMin`、`pivot' = controllerCell'`、`size = boundsSize`，产出满足 P079 0 基坐标口径的 `[0,size)` 且 `pivot=controllerCell` 与唯一 CONTROLLER 格一致（P089 组装 `Blueprint` 时须过 `AnchorResolver`）；于是 `C = targetMin`（包围盒最小角）、`world(p) = W + T(p − controllerCell) = C + T(p' − A')`，控制器落 `W`（P080 以 `A=(0,0,0)`、`C=W−T(P)` 计算）；EBF 锚点控制器 `(0,0,0)` → `c'=(1,0,0)`；冷冻机 `(0,0,0)` → `c'=(1,1,0)`；Railcraft 焦炉 `c=(0,1,−1)` → `c'=(1,1,0)`。
- **内置模板（6 条）**：`GT EBF`（3×3×4、34 格、锚点=前下中控制器 `(0,0,0)`、含 CONTROLLER 1/COIL 线圈位/HATCH 仓口位/CASING 外壳）；`GT VACUUM_FREEZER`（3×3×3、26 格、控制器 `(0,0,0)`）；`RAILCRAFT COKE_OVEN`（3×3×3、锚点=底面中心、控制器 `(0,1,−1)`）；`RAILCRAFT BLAST_FURNACE`（3×4×3、同偏移）；`RAILCRAFT WATER_TANK`（3×3×3、同偏移）；`TINKERS SMELTERY`（可变规则，不建固定 `StructureSpec`）。`templateId` 为本包稳定 id（`gt.ebf`/`gt.vacuum_freezer`/`railcraft.coke_oven`/`railcraft.blast_furnace`/`railcraft.water_tank`/`tconstruct.smeltery`），与 P054 `machineId` 的映射归 P085 `MachineTemplateResolver`（本包不定义 machineId）；`requiredMods` 分别 `gregtech`/`railcraft`/`tconstruct`；GT/Railcraft `mirrorAllowed=false`；匠魂 `mirrorAllowed=false`（不生成镜像引导/计划）；`requiresStructure`/`maintenanceMode` 取 P054 目录，P054 `requiresStructure=false` 不调 P085、`maintenanceMode=NONE` 维护 `OK`。
- **角色/必需/可选**：CONTROLLER 恰 1、`required=true`、位于 `controllerCell`、不可 OPTIONAL；CASING 外壳/底座/地板，required；HATCH 仓口/维护仓/排液口/燃料仓，required 或 OPTIONAL；COIL 线圈位（EBF），required；ANY 接受集合内任一方块；OPTIONAL 必 `required=false`、缺省为 OK、存在时须被接受。GT/Railcraft 的仓口位与外壳位 `acceptedBlockIds` 取并集（合法仓口可替外壳；成型只判结构，能量/输入仓等机器可用性归 P054/C04）；维护仓为 HATCH 可选/候选位，缺维护仓不阻断成型，维护欠账由 P085 报。
- **匠魂规则**（`StructureRuleSet`）：矩形底座 3×3..9×9（内腔 1×1..7×7）+ 2 层墙（总高 ≥3），墙角可不计；≥1 CONTROLLER、≥1 燃料仓（Seared Tank）、≥1 排液口（Seared Drain）；焦黑砖/玻璃/窗/储罐/排液口归 CASING/HATCH；内腔 >7×7 或无法判定 → 不内置（P085 报 UNKNOWN）；不写固定模板，`StructureRules.validate(observed)` 生效。
- **成型证据/三态**：`ControllerFacts(machineId, readable, supported, formedFlag: TriState, errorKind, rawErrorCode, maintenanceDue: TriState, observedAtTick, worldRevision)`；`ControllerErrorKind{NONE, STRUCTURE_MISSING, STRUCTURE_MISMATCH, MAINTENANCE, UNSUPPORTED, UNKNOWN}`；`FormationEvidence(chunksLoaded, cells: Map<GridPos, CellObservation+worldPos>, controller, orientationValid, scanIssues)`；`CellObservation{MATCH, MISSING, MISMATCH, UNKNOWN}`；`FormationRules.evaluate(template, evidence)` 只返回 `FormationResult` 三态。
- **错误码**：复用 C06 `001`（锚点越界）、`002`（变换不支持）、`003`（镜像禁止）、`006`（包围盒非法）、`012/013/014/016`；模板定义校验新增 `RTS-STR-001 TEMPLATE_INVALID`（缺/多控制器、required 无 accepted、角色非法、坐标越界/重复、OPTIONAL+required）、`RTS-STR-002 POSE_INVALID`（controller/pivot 不在 parts、pivot≠controller、yaw/up 非法）、`RTS-STR-003 FAMILY_UNSUPPORTED`（未知族/必需模组不在支持清单）；不新增 `RTS-BLD-*`。

## 5. 实现规格
- **模板构建**：内置数据不可变；`StructureTemplateRegistry` 按 templateId/family/machineId 查找；构造校验失败 → `RTS-STR-001/002/003`；`toSpec()` 确定性（同模板多次结果相等）、无副作用；`acceptedBlockIds` 非空、规范化 id、不支持别名猜测；`size` 与 parts 包围盒一致。
- **匹配**：输入为 `FormationEvidence`（P085 已按模板 0 基坐标与位姿回读）；required 空格/空气 → MISSING；required 错块/角色不符 → MISMATCH；optional 缺省 OK、存在错块 MISMATCH；模板未声明格不判（不把内部空气/未声明方块当缺失）；`chunkLoaded=false`/读失败/未读到 → UNKNOWN；未加载不当空气、不当已匹配、不当缺格。
- **位姿/变换**：仅允许 4 个绕 Y yaw（`up=UP`、`mirrorMask=0`）；俯仰/滚转 → `002`；镜像 → `003`；GT/Railcraft 一律拒绝镜像；控制器朝向与 `canonicalForward` 不一致 → `013`；锚点/点击/包围盒不得隐式当控制器；世界映射只经 `toSpec()` + C06/P080 公式，本包不另写偏移。
- **三态优先级（冻结）**：① `!chunksLoaded`/任一格 UNKNOWN → `UNKNOWN`+`016`（不猜、不缓存成功）；② required MISSING → `INCOMPLETE`+`012`；③ 任一 MISMATCH/可选错块/朝向错 → `INCOMPLETE`+`013`；④ controller 不可读/机器不支持/模板未登记/`errorKind=UNKNOWN|UNSUPPORTED` → `UNKNOWN`+`014`；⑤ `STRUCTURE_MISSING`/`STRUCTURE_MISMATCH` → `INCOMPLETE`+`012`/`013`；⑥ `MAINTENANCE` 仅影响 P085 维护报告，结构按匹配+formedFlag 判；⑦ 全部匹配且 controller 可读、`formedFlag=TRUE`、无结构错误 → `FORMED`；⑧ `formedFlag=FALSE` 且无世界缺格 → `INCOMPLETE`+`012`（控制器未确认）；`formedFlag=UNKNOWN` → `UNKNOWN`+`014`；⑨ 任何未知/缺证据不得判 `FORMED`；放完/投影 DONE 不参与判定；`evidence` 必含 templateId、revision、observedAtTick、控制器状态/错误码、缺/错/未知计数与对应世界格。
- **角色唯一性**：同格单角色；CONTROLLER 恰 1；ANY 只接受 `acceptedBlockIds` 内 id；未知方块 → MISMATCH（不得当空气）；可选位存在错块 → MISMATCH；`OPTIONAL`+`required=true` 拒绝；同型不同机（`BlockIdentity.machineId`）由 P085 传入，模板按 family/角色校验，不按机器实例猜。
- **错误/诊断/线程**：纯函数、无 I/O、无日志/文件写入；非法输入返回 `StructureValidation` 或编程错 `IllegalArgumentException`；`StructureDiagnostics` 仅产字段（templateId/family/角色计数/码），不产文案、不含玩家/库存数据；不缓存结论（缓存归 P085）。
- **确定性**：模板列表按 templateId 排序；角色/parts 遍历按 `GridPos` 字典序；相同证据得到相同 `FormationResult`（issues 排序固定）；不依赖系统时间/MC 注册顺序。

## 6. 算法预置
- **锚点→0 基平移**：`b=(min p.x, min p.y, min p.z)`，`size=(max−min+1)`；`p'=p−b`；`controller'=controller−b`；`pivot'=controller'`；`C=W−T(pivot')`；`world(p)=W+T(p−controller)`；验证：`C+T(p'−A')=W+T(p−controller)`；EBF：b=(−1,0,0)，34 格；冷冻机：b=(−1,−1,0)，26 格；Railcraft：b=(−1,0,−1)，controller=(0,1,−1) → c'=(1,1,0)。
- **角色/必需/可选真值**：required+MATCH=OK；required+MISSING→`012`；required+MISMATCH→`013`；optional+MISSING=OK；optional+MISMATCH→`013`；CONTROLLER 缺 → `012`（空格）或 `013`（错块）；控制器在但不可读 → `014`；ANY 按 accepted 集合判，不在集合 → MATCH 失败。
- **位姿**：允许 yaw 4、up=UP、mirrorMask=0；越界→`002`；镜像→`003`；方向不符/错位→`013`；GT/Railcraft/匠魂镜像均拒绝（匠魂不生成镜像模板/计划）。
- **三态**：仅 `FORMED/INCOMPLETE/UNKNOWN`；`FORMED` 需“匹配+控制器确认+无结构错误+加载完整”；`UNKNOWN` 不缓存成功；控制器错误码分类由 P085 给出 `ControllerErrorKind`，本包只按分类判，不读文案。
- **限制**：GT/Railcraft 固定模板 + 镜像禁止；匠魂可变规则（内腔 3×3..7×7 之外按 UNKNOWN，不猜合格）；LCR/装配线等未内置 GT 多方块不硬编码模板，P085 报 UNKNOWN（`014`），不猜结构；模板未声明格/内部空气不算缺失；未知方块不当空气。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | EBF 模板：34 格、控制器 `(0,0,0)`、前下中 | `toSpec` 34 格、`c'=(1,0,0)`、pivot=c'；目标包围盒最小角=控制器下方/西侧；不偏移 | 001/006 |
| 2 | 冷冻机 26 格、Railcraft 焦炉 `(0,1,−1)`、高炉/水塔 | 26 格/3×3×3/3×4×3；焦炉 `c'=(1,1,0)`；控制器落 W、包围盒由 b 推出 | 001 |
| 3 | 缺必选格/缺控制器/缺线圈/缺燃料仓或排液口（匠魂） | `INCOMPLETE`+`012`；列缺失世界格；不判 FORMING/DONE | 012 |
| 4 | 错块/错角色/朝向错/可选位错/控制器未确认 | `INCOMPLETE`+`013`（控制器未确认用 `012`）；不因放完判成功 | 013/012 |
| 5 | 可选位缺省、ANY 接受集内/集外侧、模板未声明格 | 缺省 OK；集合内 OK；集合外 `013`；未声明格不判；内部空气不算缺失 | 013 |
| 6 | 未加载区块/读失败/未读到 | `UNKNOWN`+`016`；不当缺失/空气/匹配；不缓存成功 | 016 |
| 7 | 控制器不可读/机型不支持/模板未登记/未知错误分类/`formedFlag=UNKNOWN` | `UNKNOWN`+`014`；不猜 FORMED；`UNKNOWN` 不缓存为成功 | 014 |
| 8 | 镜像、俯仰/滚转、GT/Railcraft 镜像 | 镜像 `003`；俯仰/滚转 `002`；控制器朝向不符 `013`；不生成镜计划/引导 | 003/002/013 |
| 9 | 匠魂可变规则：3×3..7×7 内腔、高≥3、控制器/燃料仓/排液口 | 合规按规则判定；内腔超限/缺角色/规则不可判 → `UNKNOWN` 或 `INCOMPLETE`；不建固定模板 | 012/014 |
| 10 | 非法模板定义：缺/多控制器、OPTIONAL+required、required 无 accepted、pivot≠controller | 构造拒绝，不入注册表；不产生半模板/静默修正 | STR-001/002/003 |

## 8. 施工步骤与验证命令
1. 核对 P006/C06 类型、P055 端口角色边界、P079 锚点/0 基口径、`BuildWorldView`/`FormationEvidence`；缺则 `BLOCKED`（不另造 API/坐标约定）。
2. 写模型：`StructureCodes`、`StructureFamily`、`StructurePose`、`StructureTemplate`、`StructureRuleSet`、`StructureValidation`、`StructureDiagnostics`。
3. 写内置模板与注册表：`BuiltinTemplates`、`StructureTemplateRegistry`、`toSpec()` 平移；对账 EBF 34/冷冻机 26/焦炉偏移/角色/必需/可选。
4. 写规则：`FormationEvidence`、`CellObservation`、`ControllerFacts`、`ControllerErrorKind`、`StructureMatcher`、`FormationRules`；冻结三态优先级与未知不缓存；匠魂 `StructureRules.validate`。
5. 写测试（6 类）覆盖边界表 10 行；`StructureSpecTest`、`FormationStateTest` 为 C06 §7 冻结名；纯 `rtsPureTest`。
6. 运行验证：
```powershell
.\gradlew.bat compileRtsArchCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.structure.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：`compileRtsArchCoreJava` 为 `BUILD SUCCESSFUL`；纯测试全通过；本包无实机面（GT/StructureLib 实机由 P085 另记），不把纯测试写成实机。

## 9. GitHub 交付
- 分支 `pkg/P084-structure-model`；提交 `feat(r2-archcore): add multiblock templates, roles and pose rules`、`test(r2-archcore): cover formation tri-state and template bounds`；PR `[P084] 结构模板、多方块角色与成型规则`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04` §5.2：写集、模板/角色/位姿/三态证据、EBF 34/冷冻机 26/焦炉偏移对账、与 P085/P089/P092/P103/P099 接缝、无 MC/旧代码证据；不合并、不 force push；缺口→回执。

## 10. 红线与回执
- 红线：只写 §3；不读世界/GT/StructureLib/控制器、不写 NBT/不放置/不拆除/不修维护/不模拟右键；不新增 API/枚举；不把放完/投影 DONE 当 FORMED；不把 UNKNOWN 当成功/缓存成功；不把未知方块当空气；不镜像 GT/Railcraft；不改 P079–P083/P085/API/build/CI/旧代码；不写团队/服务端；无 占位/两方案/工期。
- **CONTRACT-GAP**：① C06 §3.5 的 `EBF c=(0,0,0)`、`Railcraft (0,1,−1)` 是**模板锚点坐标**（允许负值，否则与 EBF 34/冷冻机 26 包围盒不符），而 P079 `Blueprint`/`AnchorResolver` 要求 0 基且 `pivot/controllerCell∈[0,size)`、P080 以 `A=(0,0,0)`、`C=W−T(P)` 计算；P084 `toSpec()` 是模板→0 基的唯一转换点：`c'=c−boundsMin`（EBF `(1,0,0)`、冷冻机/焦炉/高炉/水塔 `(1,1,0)`）、`pivot'=controller'`，控制器落 W、`targetMin`=包围盒最小角；请 P085/P089/P091 只消费 0 基 `StructureSpec`，不得把 C06 的 c 原样当 0 基坐标（会触发 P079 `001`/`006`）；若 P079/P080 要求 c 原值直接入蓝图，则 `BLOCKED`（不双写偏移）。② P055 端口容量/所有者/共享与 P084 HATCH 角色边界：P084 只标角色与可接受块，端口语义归 P055；③ 匠魂内腔上限 7×7 依赖 TConstruct 版本/配置，实机核对归 P085，超限/不符按 UNKNOWN 不猜。
- 回执（`04` §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；变更文件清单；命令与通过数；边界表 10 行证据；未实机项（GT/StructureLib 归 P085）；偏离/缺口如上；后继入口：`StructureTemplateRegistry`/`StructurePose`/`FormationRules`/`ControllerFacts`，P085 不得在模板/坐标/三态上另立规则。
