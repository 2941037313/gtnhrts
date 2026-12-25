# P084 · 结构模板、多方块角色与成型规则 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_MERGE**（纯模板/角色/位姿/匹配/三态/匠魂规则实现并通过 rtsPureTest；无 MC/GT/StructureLib/世界实机，GT/Railcraft 真实结构布局与匠魂配置核对归 P085/P147）
- 分支 / worktree：`pkg/P084-structure-model` @ `.agents/worktrees/P084-structure-model`
- 基线：从 `rewrite-v2@646300a` 新建；最终 merge 最新 `rewrite-v2@5169485`（含 P036/P099/P055/P093 等）；最终 HEAD 见回执
- 执行者：年糕（dsh-3）

## 写集（严格 §3，仅新增）

- `src/rtsArchCore/java/com/gtnhrts/rts/archcore/structure/**` **17 生产文件**：
  `package-info, StructureCodes, StructureFamily, StructurePose, StructureTemplate, BuiltinTemplates, StructureTemplateRegistry, StructureRuleSet, StructureRules, StructureMatcher, FormationEvidence, CellObservation, ControllerFacts, ControllerErrorKind, FormationRules, StructureValidation, StructureDiagnostics`。
- `src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/structure/**` **6 测试类 14 @Test**：
  `StructureSpecTest` 3、`StructureRoleTest` 2、`StructurePoseTest` 2、`FormationStateTest` 3、`StructureMatcherTest` 2、`StructureRuleSetTest` 2。
- 无新增资源/语言文件（§3 无 lang/资源）；仅本交接 + README。
- 未改 API/P079–P083/P085/P054/P055/P099/build/CI/旧代码/旧测试；生产仅 import API blueprint/build/world/resource + JDK；无 MC/Forge/GT/StructureLib/NBT/文件/网络/线程/墙钟/随机/静态可变状态。

## 实现摘要

- **编码/验证**：`StructureCodes` 冻结本包 `RTS-STR-001 TEMPLATE_INVALID / 002 POSE_INVALID / 003 FAMILY_UNSUPPORTED` 与复用 `RTS-BLD-001/002/003/006/012/013/014/016`；不新增 `RTS-BLD-*`/API 类型。`StructureValidation(valid,codes,details)` 不可变，`StructureDiagnostics(templateId,family,roleCounts,codes)` 仅字段/角色计数无文案/隐私。
- **模板/位姿**：
  - `StructureFamily={GT,RAILCRAFT,TINKERS}`；`StructurePose(controllerCell,pivot,boundsMin,boundsSize,canonicalForward=SOUTH,canonicalUp=UP,allowedYawOnly,mirrorAllowed)`；`validateBounds` 检查正 size/controller/pivot in bounds/pivot==controller；`validateTransform` 仅允许 yaw4（forward∈N/S/E/W，up=UP，mirrorMask=0），俯仰/滚转→`RTS-BLD-002`，任一 mirrorMask≠0→`RTS-BLD-003`（本包内置/姿态均不支持镜像；Tinkers 规则 mirrorAllowed=false）。
  - `StructureTemplate(templateId,family,displayName,spec,pose)`；fixed 模板 anchor 坐标可负；`variable` 仅 Tinker smeltery（spec/pose=null，`toSpec()` 抛 IllegalStateException）。`validate(Set supportedMods)` 检查 templateId/显示名、固定 Tinkers 拒绝、size 正、parts 非空、acceptedBlockIds 非空、OPTIONAL role 不可 required、CONTROLLER 恰1且 required 位于 controllerCell、pose bounds/controller/pivot 与 parts 包围盒/spec size 一致、mirror policy 一致、requiredMods 属支持集合（`gregtech/railcraft/tconstruct`）→ STR-001/002/003。
  - **`toSpec()` 唯一模板→0 基平移**：`b=boundsMin`；`local=p−b`；`controllerLocal=controller−b`；`pivot'=controller'`；`size=boundsSize`；按 GridPos 字典序稳定输出不可变 `StructureSpec`。内置结果：GT EBF anchor controller(0,0,0)/boundsMin(-1,0,0)/size(3,4,3)/34 parts→local controller/pivot `(1,0,0)`；VACUUM_FREEZER controller(0,0,0)/boundsMin(-1,-1,0)/size(3,3,3)/26 parts→`(1,1,0)`；Railcraft coke(3,3,3)/blast(3,4,3)/water tank(3,3,3) controller(0,1,-1)/boundsMin(-1,0,-1)→local `(1,1,0)`；全部 parts local∈[0,size)。
  - `BuiltinTemplates` 冻结 6 条记录：5 fixed + variable Tinkers；模板 id `gt.ebf`/`gt.vacuum_freezer`/`railcraft.coke_oven`/`railcraft.blast_furnace`/`railcraft.water_tank`/`tconstruct.smeltery`；`requiredMods` 分别 gregtech/railcraft/tconstruct；GT/Railcraft/Tinkers mirrorAllowed=false。`StructureTemplateRegistry` 按 templateId/family/machineId 查找，验证失败模板跳过不入表并记录 rejections；内置 aliases 仅 templateId；确定性排序。
- **内置角色/可接受块（本包冻结模型）**：
  - GT EBF 34 parts：CONTROLLER1、COIL2（内腔中心 y1/y2）、HATCH4（前方两侧 required2 + 后方两侧 optional2）、CASING27；EBF 3×4×3=36 格省略 `(0,0,1)`、`(0,3,1)` 两格后34。CASING/HATCH accepted 并集 `{gregtech:machine_casing,gregtech:hatch}`；COIL `{gregtech:heating_coil}`；EBF controller `{gregtech:ebf_controller}`。
  - GT Freezer 26 parts：CONTROLLER1、HATCH4（required2+optional2）、CASING21；3×3×3=27 格省略 `(0,0,1)` 1格；union casing/hatch；controller `{gregtech:vacuum_freezer_controller}`。
  - Railcraft 三族：填满 3×height×3（coke/water 27、blast36）；CONTROLLER1、HATCH4（required2前后侧+optional2后侧）、CASING其余；brick/hatch accepted 并集 `{railcraft:railcraft_brick,railcraft:hatch}`；各控制器 `{railcraft:coke_oven_controller}`/`blast_furnace_controller`/`water_tank_controller`。全部 `mirrorAllowed=false`。
  - Tinkers 变量规则 `BuiltinTemplates.tinkersRuleSet()`：`tconstruct.smeltery.variable`，`minInnerSide=3,maxInnerSide=7,minWallLayers=2,minTotalHeight=3,mirrorAllowed=false`；声明 controller/fuel/drain/casing/hatch accepted id 集（`tconstruct:smeltery_controller`/`seared_tank`/`seared_drain`/`seared_brick`/`seared_glass`）；不建固定 StructureSpec。
  - **block ids 为本包模板逻辑契约 id**（`gregtech:*`/`railcraft:*`/`tconstruct:*`），未在真实 MC/GT 注册表核对；P085/P147 绑定真实 blockId/meta/machineId（同一 GT 方块不同 meta 需由 P085 侧匹配，本包 StructurePart 只持有 Set<String> blockId 按 P006 API）。
- **匹配/证据**：`CellObservation={MATCH,MISSING,MISMATCH,UNKNOWN}`；`ControllerErrorKind={NONE,STRUCTURE_MISSING,STRUCTURE_MISMATCH,MAINTENANCE,UNSUPPORTED,UNKNOWN}`；`ControllerFacts(machineId,readable,supported,formedFlag TriState,errorKind,rawErrorCode,maintenanceDue TriState,observedAtTick,worldRevision)`；`FormationEvidence(templateId,chunksLoaded,Map<GridPos,ObservedCell>,controller,orientationValid,scanIssues,controllerWorld,worldRevision,observedAtTick)`，`ObservedCell(observation,worldPos)`，key 是 0 基 local 坐标；`FormationEvidence` 保留每个观测世界坐标和修订/时刻。
  - `StructureMatcher.match(spec,evidence)`：`!chunksLoaded`→unknown=parts总数+全局 `016`；遍历全部 spec parts（GridPos 字典序），未观测 map 缺项→UNKNOWN `016`（不当缺失/空气）；required MISSING→missing `012`；required/optional MISMATCH→mismatched `013`；optional MISSING→optionalMissing（OK）；UNKNOWN→unknown `016`；orientationValid=false→mismatched+controllerWorld `013 orientation_mismatch`；模板未声明格不判；issues 按 code/worldPos/detail 稳定排序。
  - `FormationRules.evaluate(template,evidence)`：variable template→UNKNOWN `014`；优先级：①未加载/任一格未知→UNKNOWN `016`；②scanIssues `016`→UNKNOWN，`014`→UNKNOWN `014`；③required missing→INCOMPLETE `012`；④mismatch/optional wrong/orientation→INCOMPLETE `013`；⑤scanIssues `012/013`→对应 INCOMPLETE；⑥controller 不可读/不支持/errorKind UNSUPPORTED/UNKNOWN→UNKNOWN `014`（补014 issue）；⑦STRUCTURE_MISSING→INCOMPLETE `012`，STRUCTURE_MISMATCH→INCOMPLETE `013`，MAINTENANCE 仅报告不阻断结构；⑧formedFlag UNKNOWN→UNKNOWN `014`；NO→INCOMPLETE `012`；仅全部 cell MATCH、orientation valid、controller readable+supported、errorKind NONE/MAINTENANCE、formedFlag YES（且无未知/缺失/错位/高优先 scan）→`FORMED`。evidence 文本含 templateId/revision/observedAtTick/controller 状态/错误码/maintenance 与结果；FormationResult 仅三态不缓存（每次纯求值）。
- **匠魂变量规则**：`StructureRules.validate(StructureRuleSet, Observation(innerWidth,innerDepth,innerHeight,wallHeight,wallLayers,controllerPresent,fuelTankPresent,drainPresent,readable))`：null/unreadable→`RTS-BLD-014`；innerWidth/Depth 超出 [3,7]、innerHeight<=0、wallHeight<3、wallLayers<2→`RTS-BLD-014`（不可判/超限，不猜模板）；controller/fuelTank/drain 缺失→`RTS-BLD-012`+details `missing_controller`/`missing_fuel_tank`/`missing_drain`（多缺项均保留）；合规→valid。

## 验证（最终基线 `rewrite-v2@5169485`）

- 环境：`%TEMP%\gtnhrts-p084-ascii` ASCII 镜像；JDK25.0.1；GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-ascii`。
- 编译：`.\gradlew.bat compileRtsArchCoreJava --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 35s**。
- 定向：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.structure.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 20s**；**14/14 PASSED**（StructureSpecTest3、StructureRoleTest2、StructurePoseTest2、FormationStateTest3、StructureMatcherTest2、StructureRuleSetTest2）。
- 合并 `5169485` 后整树：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m51s**；纯测试 **829/829 PASSED**（196 纯套件 bad0；基线815+P08414）+ `r2Test` **501/501 PASSED**（111 类，既有基线不变）=总 **1330/1330 PASSED**。
- 生产 17 / 测试6类14；生产无 MC/GT/NBT/文件/网络/线程/随机/墙钟/静态可变；未新增 API/错误码（仅 STR 001–003 为 P084 包定义、复用既有 BLD 码）。

## 边界表 §7 1–10 证据

1. EBF 34 格/控制器 `(0,0,0)`/前下中/包围盒最小角=控制器下方/西侧：`StructureSpecTest` 验证 size(3,4,3)、boundsMin(-1,0,0)、toSpec parts34、local controller/pivot(1,0,0)、全部 local in bounds、1 controller+2 coil+4 hatch+27 casing、重复求值相等；`StructurePoseTest` 验证 bounds/inBounds/唯一平移。
2. Freezer 26/3×3×3 `(1,1,0)`；Railcraft焦炉/高炉/水塔 boundsMin(-1,0,-1)、controller(0,1,-1)→local(1,1,0)、parts27/36/27、mirrorAllowed false：`StructureSpecTest.freezerAndRailcraft...` 与 `StructurePoseTest`。
3. 缺必选/控制器/线圈/燃料仓/排液口：Matcher required missing→missing012 + worldPos；FormationRules INCOMPLETE012；匠魂 missing controller/fuel/drain→codes012+details；`StructureRoleTest`/`StructureMatcherTest`/`FormationStateTest`/`StructureRuleSetTest`。
4. 错块/错角色/朝向错/可选错/控制器未确认：FormationRules mismatch/optional wrong/orientation→INCOMPLETE013；controller formedFlag NO→INCOMPLETE012；无放完判成功（仅 FORM); `FormationStateTest`。
5. 可选缺省 OK/ANY 集合/可选错/模板未声明格内部空气不判：Matcher optional missing 0 issue；optional mismatch013；未声明格 evidence extra MISMATCH被忽略；accepted 集合/OPTIONAL role valid检查 `StructureRoleTest`/`StructureMatcherTest`/`StructureSpecTest`。
6. 未加载/读失败/未观测：Matcher `!chunksLoaded`→unknown=parts总数+016；map缺项→UNKNOWN016不当optional missing；FormationRules UNKNOWN016优先于missing/mismatch；`StructureMatcherTest`/`FormationStateTest`。
7. 控制器不可读/不支持/机型不支持/未知错误/formedFlag UNKNOWN：FormationRules→UNKNOWN014+014 issue；variable template→UNKNOWN014；不猜 FORMED；`FormationStateTest`。
8. 镜像/俯仰滚转/控制器朝向/GT-Railcraft 禁镜像：`StructurePose.validateTransform` yaw4 valid、mirrorMask1/2/4/7→003、up非UP/forward UP→002/null→002；built-in mirror false；orientationValid false→INCOMPLETE013；`StructurePoseTest`/`FormationStateTest`。
9. 匠魂可变 3×3..7×7/高≥3/控制器+燃料仓+排液口：`StructureRuleSetTest` valid 3x3、7x7、5x4；超宽/深/高不足/层不足/innerHeight<=0/不可读→UNKNOWN014；缺角色→INCOMPLETE012；variable template无固定 spec/toSpec抛 ISE。
10. 非法模板：重复 controller/required empty accepted/OPTIONAL required true→STR-001；pose mirror mismatch→STR-002；unknown required mod→STR-003；registry仅接受 good、rejections=5、bad alias不生效；`StructureSpecTest.invalidTemplateDefinitions...`。

## Caveats / CONTRACT-GAP / 偏离

1. **布局精确坐标/角色分配为本包冻结模型**：合同只冻结 EBF34/冷冻机26/尺寸/控制器偏移/角色组成；具体每格角色、省略的两格/一格及 Railcraft 满格、可接受 blockId 字符串是本人按 3×3×4/3×3×3 与前后维护仓语义选定并冻结的模型值（blockId 为逻辑 contract id，不是真实 1.7.10 注册名/meta 表）。真实 GTNH/Railcraft 多方块布局、版本/配置/注册名/meta 绑定与匠魂内腔上限 7×7 依赖 P085/P147 实机核对；若真实布局不同，P085 必须只用模板 id/本包 toSpec 或按裁定修正模板，不在下游私自偏移。
2. **模板锚点 vs P079 0 基**：C06 的 EBF controller(0,0,0)、Railcraft(0,1,-1) 为模板锚点坐标；本包 `toSpec()` 唯一平移为 0 基（EBF pivot(1,0,0)、Freezer/Railcraft pivot(1,1,0)）；P085/P089 不得直接使用 spec 锚点坐标，必须消费 `toSpec()`/`toSpec().pivot()`。符合§4/§10 CONTRACT-GAP ①，未改 P079/P080。
3. **镜像**：所有内置 GT/Railcraft/Tinkers mirrorAllowed=false；`StructurePose.validateTransform` 对任意 mirrorMask!=0 都返回 `RTS-BLD-003`，不提供镜像变换/引导；GT/Railcraft 真实布局镜像安全性未实机（合同禁镜像）。`StructurePose.mirrorAllowed=true` 仅作为字段保留，本包不生成镜像计划。
4. **P054/P055/P085 接缝**：P084 不实现 machineId→template 的真实映射（BuiltinTemplates aliases 仅 templateId）；P085 需按 family/template 绑定 P054 machineId；`StructurePart` 只按 blockId 集合（P006 API 无 meta/machineId 过滤），GT 同 blockId 不同 meta/机型区分由 P085 提供并且本包不猜。P055 端口容量/所有者/共享不归本包；HATCH 仅角色/候选位。
5. **匠魂规则输入**：`StructureRules.Observation` 使用角色存在布尔值/尺寸，不直接消费观测 blockId 集合；`StructureRuleSet` 中 accepted id 集为合同数据，需 P085 按真实注册表/配置把已观测方块映射为 controller/fuel/drain 标志后调用；内腔范围采用边界表/§6 的 **3×3..7×7**（§4 “1×1..7×7”与本表不一致，按更严格/重复出现的3..7执行，超限 fail-closed 014）；真实 TConstruct 版本/配置/顶层墙体/角落规则实机核对归 P085/P147。
6. **证据/外部读取**：FormationEvidence 的 CellObservation 只表达已由 P085 比较后的事实；本包不读取真实 BlockIdentity/WorldView/控制器 NBT/TE；machineId、formedFlag、maintenance、rawErrorCode 均来自只读注入 facts；未接 P085/P089/P091/P092/P103/P099/P147，无实机/无 NBT/无世界写；所有测试纯 fake evidence。
7. **未实现/范围**：未实现扫描/端口/维护修理/控制器朝向真实探测/放置拆除/材料/施工/网络/团队；未新增语言（§3 无 lang），无独立 reviewer/未打包（仅总控复核）。

## 给后继
- **P085**：使用 `StructureTemplateRegistry.builtin()` + `StructureTemplate.toSpec()`（唯一0基）；由只读世界/GT 控制器读取构造 `ControllerFacts`、按 `toSpec().parts()` 与 P054 machineId 绑定生成 `FormationEvidence` 后调用 `FormationRules.evaluate(template,evidence)`；UNKNOWN/FORMED/INCOMPLETE 不缓存到旧 revision；维护欠账单列；遇到真实布局与冻结模型差异按 `04 §5.4` 报总控而非私自改偏移。
- **P089/P091/P092**：只读 `toSpec()` parts/controller/pivot 生成施工/拆除/风险；不得另写锚点/平移/镜像；镜像禁用、材料/维护语义归后继。
- **P103/P099/P147**：消费 `FormationResult`/`StructureValidation`/诊断 codes 字段；真实 GT/Railcraft/Tinkers 多方块版本、注册名/meta、控制器读取与实机步骤由 P147 另记。
