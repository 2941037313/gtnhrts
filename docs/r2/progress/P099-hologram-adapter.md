# P099 · 全息投影仪与 StructureLib 只读适配 — 交接

- 结论：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `875511a`**（最终clean提交分支 `pkg/P099-hologram-adapter @ a3db40e`，基1cce44e并merge c5c5818，提交 `4677584` feat / `de8ad01` test / `b412c47` fix P006只读口径 / `a3db40e` docs；2026-12-25 13:32 总控按已提交a3db40e复核合入，未取任何未提交工作区改动；最新含P055/P093/P083/P076/P080/P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsArchitectJava r2Check --no-daemon` BUILD SUCCESSFUL 1m58s，**1298 PASSED/0 FAILED** = 纯测试815（既有，190套件bad0）+ r2Test483（既有470+P09913：HologramProjector4/HologramReadback5/HologramDegrade4；全部bad0；P016 ArchUnit/语言/源规则全绿）；与年糕c5c5818自验1298一致无回归。diff相对c5c5818 22路径=architect.hologram17生产+src/test3类13+交接/README（合并保留总控总览），仅本包无API/P006/build/旧源/语言/资源。**P006 ToolCapability最终口径（总控a167早前误批P100式映射，现按既有README跨包裁决纠正并覆盖a167）**：`readOnly=true ⇒ canExecute=false`是冻结不变量；本包始终产出 `ToolCapability(kind=HOLOGRAM, readOnly=true, canExecute=false, tier/range/charge/energySufficient/modes实读值, deniedReasons)`；就绪仅由 `deniedReasons.isEmpty()`+适配器独立reasons/scope判定，拒绝时deniedReasons非空；所有通过测试断言readOnly=true/canExecute=false/deniedReasons空；不要求P006放宽，不采用P100 readOnly=false做法，工具声明本身只读不代表允许写世界。**expectedConfig裁决**：P006 BuildWorldView仅blockId/meta/machineId无实际配置读取口；expectedConfig为空仅按blockId/meta不宣称配置已核；非空即便block/meta匹配也fail-closed UNKNOWN/014 expected_config_unavailable且永不确认/READBACK_CONFIRMED；expected无machineId无法核型号，记CONTRACT-GAP/NEED_SHARED_CHANGE交P029/P103/P147。实现：HologramProbe/StructureLibProbe注入只读端口；ProjectorDescriptor/State版本/provider白名单+模式+能量+相机/远程控件；HologramPlanMapping.from计划严校身份/hash/唯一连续step/topology/非负成本→只读target盒/逐格/材料/步骤不重算；Scope逐格dim015/stale035/site013/chunk016/protection017或018/range021全保留；Guide仅PROJECT/NATIVE_BUILD+二次确认/injectsInput=false/writesWorld=false，VERIFY/empty READY；cancel仅本地停引导不回滚不重放；readback逐格MATCHED/MISMATCHED013/MISSING air012/UNKNOWN unreadable014/OUT_OF_RANGE，不改world不把未加载当空气；only全match+无stale+formationConfirmed→READBACK_CONFIRMED；多方块FormationVerifier FORMED才确认，StructureLib自报FORMED不绕；policy降级RTS/manual/blocked；畸形plan BLOCKED014不自动降。Caveats接受：§3 17文件纯逻辑无真实Mc*反射/模组版本读取，版本白名单1.0.0/1.1.0/1.2.0为合成fixture契约值非真实全息/StructureLib版本；无NBT/TE/权限/原生控件验证/实机，真实实机交P147；无库存材料可用性端口仅展示plan不扣料；范围=projector origin Chebyshev≤rangeBlocks，保护action固定hologram-readonly-scope；无lang/未接P103/P110/P112/P089/P090/P147；未打包/无独立reviewer仅总控复核
- 分支 / worktree：`pkg/P099-hologram-adapter` @ `.agents/worktrees/P099-hologram-adapter`
- 基线：从 `rewrite-v2@1cce44e`（代码 `1cc0857`，含 P083）新建；最终 merge 最新 `rewrite-v2@c5c5818`（含 P055/P093/P100/P076/P083 等）；最终 HEAD 见回执
- 执行者：年糕（dsh-3）

## 写集（严格 §3，仅新增）

- `src/rtsArchitect/java/com/gtnhrts/rts/architect/hologram/**` **17 生产文件**：
  `package-info, HologramProbe, ProjectorDescriptor, ProjectorState, HologramMode, HologramScopeCheck, HologramScope, HologramPlanMapping, HologramProjection, HologramGuide, HologramReadback, HologramOutcome, HologramResult, HologramDegradePolicy, StructureLibProbe, StructureLibReadback, HologramAdapter`。
- `src/test/java/com/gtnhrts/rts/architect/hologram/**` **3 测试类 13 @Test**：
  `HologramProjectorTest` 4、`HologramReadbackTest` 5、`HologramDegradeTest` 4（共享 fixture 以 `HologramProjectorTest.Fixture` 嵌套实现，未新增第4测试/辅助文件）。
- **无新增资源/语言文件**（§3 精确写集不含 lang；§4 无本包错误码，故无 lang）。仅本交接 + README。
- 未改 `api.*`/`rtsArchCore`/`rtsAutoCore`/P001–P098 他人源码/旧代码/旧测试/build/CI/VERSION；无 MC/Forge/GT/Gson/旧 `com.gtnhrts.*` import；无 NBT/网络包/反射内部类/输入注入/文件IO/线程/墙钟/随机/静态可变（生产仅 API build/blueprint/resource + JDK）。

## 实现摘要

- **只读探针/识别**：`HologramProbe`/`StructureLibProbe` 为注入式只读 functional port（`Optional<ProjectorState>` / `Optional<StructureLibReadback>`），适配器不直接触 MC/模组类/NBT。`ProjectorDescriptor(providerId,blockId,machineId,detected,verified,modVersion,supportedModes,source,observedAtTick)`；`ProjectorState(descriptor,dimension,origin,rangeBlocks,tier,charge,energySufficient,cameraActive,remoteControlEnabled,observedAtTick)`；`StructureLibReadback(available,modVersion,verified,formationState,controllerWorld,issues,evidence,observedAtTick)`。
  - 适配器固定 provider 白名单 `rts-hologram`、版本白名单 `HOLOGRAM_VERSIONS={1.0.0,1.1.0,1.2.0}`；StructureLib 版本白名单 `STRUCTURELIB_VERSIONS={1.0.0,1.1.0,1.2.0}`；模式 `HologramMode={PROJECT,NATIVE_BUILD,VERIFY}`，不在白名单/未 detected/未 verified/不安全（cameraActive、无远程控件、能量不足）→能力拒绝并降级。**白名单为合成 fixture 契约值，不是对真实投影仪/StructureLib 版本的兼容验证**。
- **P006 ToolCapability 口径（重要，遵循 README 跨包裁决）**：`readOnly=true ⇒ canExecute=false` 为冻结不变量；本包**始终**产出 `ToolCapability(kind=HOLOGRAM, readOnly=true, canExecute=false, tier/range/charge/energySufficient/modes 实读值, deniedReasons)`。就绪只用 **`deniedReasons.isEmpty()` + 适配器独立 `reasons/scope/scope.ok` 判定**，不要求 P006 放宽；拒绝时 `deniedReasons` 非空，就绪时为空。未采用 P100 的 readOnly=false 做法；早报曾提 P100 先例，按 README P006 裁决修正为上述实现并以测试锁定（所有通过用例断言 readOnly=true/canExecute=false/deniedReasons 空）。
- **范围/权限/保护**：`HologramScopeCheck(ok,target,kind,code,detail)` + `HologramScope(ok,dimension,worldRevision,targetMin,targetMax,checks,codes)` 逐目标格检查（不只锚点），失败格全部保留：
  - 维度：plan/site/projector 维度不一致→`RTS-BLD-015`。
  - 过期：plan.worldRevision != world.revision 或 site.worldRevision != world.revision 或 world 读取异常→`RTS-BLD-035`（不缓存旧成功；每次重探）。
  - 站点边界：target 不在 site.targetMin..Max 内含→`RTS-BLD-013`。
  - 区块：`BuildWorldView.chunkLoaded(target)` false/抛异常→`RTS-BLD-016`。
  - 保护：`ProtectionPolicy.check(target,"hologram-readonly-scope",revision)`：ALLOW 通过；DENY→`017`；UNKNOWN/null/抛异常/policy null→`018`（未知按拒绝）。
  - 投影仪范围：projector 缺失或 `Chebyshev(origin,target)>rangeBlocks` 或 range<=0→`RTS-BLD-021`；恰等于 range 允许。仅逐格判定，不推算阵列/锚点/偏移/旋转。
- **计划映射/投影/引导**：`HologramPlanMapping.from(BuildPlan)` 只读复制 plan 的 planId/planHash/sourceHash/worldRevision/dimension/anchorCell/pivot/transform/array/steps/materialCost；不重算锚点/旋转/阵列/偏移/材料。
  - 验证 plan 完整性：planId/sourceHash/planHash 非空、材料成本非负、step 索引唯一且连续 0..n-1 按索引排序、dependsOn 均小于当前；任何违例抛 `IllegalArgumentException`，适配器公开入口捕获→`BLOCKED RTS-BLD-014`（malformed plan 不自动降级成新施工，需重算）。
  - `HologramProjection(targetMin,targetMax,cells)`：目标盒=所有 `PlacementCell.target` 逐轴 min/max（空计划→Optional.empty）；`Cell` 保留 stepIndex/target/sourceLocal/copyIndex/action/expectedBlockId/expectedMeta/expectedConfig/role/group。重复 target 不静默丢。
  - `HologramPlanMapping.MaterialLine`/`StepLine`：材料严格取 `plan.materialCost`/step.materialCost 按 ItemKey.canonical 排序；步骤只读展示；不扣料、不访问库存/机器目录。未用 P054 catalog 查真实投影仪；descriptor 的 `machineId` 仅透传可选标识。
  - `HologramGuide`：PROJECT/NATIVE_BUILD 就绪且非空计划时生成步骤摘要、目标盒、材料、模式，`requiresSecondConfirmation=true`、`injectsInput=false`、`writesWorld=false`。`cancel()` 只返回 cancelled=true、steps=空、无二次确认的本地引导副本；不写世界、不声称回滚、不重放输入；不调任何原生控件/按键/右键。RTS 相机激活（cameraActive）→拒绝/降级。VERIFY 模式 prepare→READY 不产 guide；空计划→READY 不投影不产 guide。
- **回读/验收**：`HologramAdapter.readback(...)` 每次重探 projector/StructureLib、逐格读取 `BuildWorldView` 与保护；不复用旧结果。
  - `HologramReadback`：每格 `Status={MATCHED,MISMATCHED,MISSING,UNKNOWN,OUT_OF_RANGE}`，含期望/实际 blockId/meta、stepIndex/target、code/detail；汇总 matched/mismatched/missing/unknown/outOfRange、stale、planRevisionCurrent、formationState（Optional：仅多方块 plan 有值）、formationConfirmed、codes；世界 revision/observedAtTick 记录。
  - 越界/投影范围外（site 外/范围外/投影仪缺失）→OUT_OF_RANGE；未加载/blockAt null/异常→UNKNOWN（绝不当空气或缺失）；实际 `minecraft:air` 期望非空气→MISSING `RTS-BLD-012`；blockId/meta 不同→MISMATCHED `RTS-BLD-013`；期望 `expectedConfig` 非空且 blockId/meta 相符→**UNKNOWN `RTS-BLD-014 expected_config_unavailable`**（见缺口）；否则 MATCHED。逐格定位，不丢格。
  - 多方块：仅在 `structure != null` 且 cells 非空时调用注入 `FormationVerifier.verify(structure,site,copyIndex,world)`。verifier null/返回 null/抛异常或 state UNKNOWN→formationState UNKNOWN、formationConfirmed=false、code `014`；INCOMPLETE→false 并纳入 issues code（无 issue→012）；仅 state FORMED 才 formationConfirmed=true。StructureLibReadback 的 formationState 自报（即使 FORMED）**不能绕过**世界逐格回读或替代注入 verifier。单方块（structure==null）不需要成型确认。
  - `HologramOutcome`：仅 `READBACK_CONFIRMED` 要求原因空、无 stale、所有格 MATCHED（0 mismatch/missing/unknown/outOfRange）且 formationConfirmed；投影完成/自报/发出/GUIDED/READY 永不等于 confirmed。有格不匹配但能力/范围仍通过→GUIDED 不确认；范围/能力拒绝/过期→按 policy 降级；空计划→READY；畸形计划→BLOCKED。
- **降级**：`HologramDegradePolicy(rtsBuildAvailable,manualGuideAvailable)` 纯函数 `chooseFallback()`：RTS 原生可用→`DEGRADED_RTS`，否则手工可用→`MANUAL_GUIDE`，否则→`BLOCKED`。`HologramResult(outcome,primaryCode,diagnostics,descriptor,capability,worldRevision,observedAtTick,scope,mapping,guide,readback,structureLib)` 不可变结果；诊断仅稳定码+kind/坐标/安全细节，无内容隐私。不可用/版本/模式/StructureLib 未装或版本不符/相机激活/能量不足/范围/保护/过期均不产 guide、不确认，保留 plan 原对象不写 NBT/世界，不双扣料。
- **代码使用**：仅既有 `RTS-BLD-012/013/014/015/016/017/018/021/035`（032/033 未发；缺料/库存可用性无 API 端口，材料仅展示 plan 成本；不新增码/语言键）。

## 验证（最终代码基线 `rewrite-v2@c5c5818`）

- 环境：`%TEMP%\gtnhrts-p099-ascii` ASCII 镜像；JDK25.0.1；GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-ascii`。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.hologram.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 26s**；**13/13 PASSED**：ProjectorTest4（valid mapping/guide/flags、no input/no world mutation；missing/unknown version/mode/camera/energy/remote/StructureLib faults/probe AssertionError；empty plan READY；cancel仅停引导）；ReadbackTest5（单块 matched确认；多方块 verifier FORMED/INCOMPLETE/UNKNOWN/null/throw；missing/mismatch/wrong meta/config unknown/unloaded逐格；null/throw block UNKNOWN；stale/投影仪消失/修订变化不确认）；DegradeTest4（015/016/017/018/013/021+边界距；policy RTS/manual/blocked；畸形 plan BLOCKED014；改源/取消/重探不缓存旧成功）。
- 合并 c5c5818 后整树首次：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m50s**；修正 P006 ToolCapability 映射后最终整树（纯模块 up-to-date）：`r2Check` **BUILD SUCCESSFUL in 41s**；最终计数 纯 **815/815 PASSED**（190 纯套件 bad0）+ `r2Test` **483/483 PASSED**（106 类 = 集成基线470 + P099 3类13）=总 **1298/1298 PASSED**。
- 生产 17 文件/测试 3 类 13；无 lang 文件（按契约）；红线扫描生产无 MC/Forge/GT/旧代码/NBT/反射内部/文件IO/网络/线程/随机/墙钟/非 final 静态字段。

## 边界表 §7 1–8 证据

1. 投影仪/StructureLib 未装、版本不符、模式未知：ProjectorTest `missingUnknown...` 覆盖 empty probe、version 9.9.9、mode unsupported、structurelib missing/unverified/future version、probe 抛 AssertionError；能力拒绝 readOnly=true/canExecute=false/deniedReasons 非空，无 guide；DegradeTest policy 下 DEGRADED_RTS/MANUAL_GUIDE/BLOCKED，StructureLib FORMED 自报不能绕过；无伪造回读。
2. 跨维/未加载/超距/保护：DegradeTest `dimensionChunk...` 覆盖 site dim1→015、chunk unloaded→016（定位 target）、protection DENY→017/UNKNOWN/throw/null→018、site外→013、超距→021、边界距允许；能力拒绝、无 guide、目标格未静默丢、block map/protection 未改写、不扣料。
3. 计划过期/世界修订变化：ReadbackTest `staleRevision...` prepare old plan/site vs world→DEGRADED_RTS 035 无 guide/capability拒绝；readback stale=true/planRevisionCurrent=false 不确认；先成功 confirmed 后 worldRevision 变化再 readback→不确认035；projector 消失→不确认021。无缓存。
4. 范围/材料映射：ProjectorTest `validPlan...` 校验 targetMin/Max=(0,0,0)-(1,0,0)、cells2 逐格保留、材料来自 plan cobble amount2、步骤1、planHash/sourceHash/planId 透传、guide无输入/世界写；空计划 READY no projection。
5. 投影完成/自报 vs 世界回读：ReadbackTest 仅世界匹配（及多方块 FORMED）才 READBACK_CONFIRMED；prepare GUIDED≠confirmed；StructureLibReadback self FORMED不能绕过；projector unavailable→not confirmed。
6. 缺项/错向/错位/控制器不可读：ReadbackTest `missingMismatch...` 定位 target1 MISSING 012、target2 wrong meta MISMATCHED 013、target3 config UNKNOWN 014、target4 unloaded UNKNOWN；`multiblockConfirmation...` verifier null/UNKNOWN/INCOMPLETE/throw 不判 FORMED/不确认，验证器 issue code 透传。
7. 玩家改源/改投影/取消：DegradeTest `playerChanges...` prepare→GUIDED，修改 world block/projector tick/调 cancel；cancel仅 cancelled/steps空/flags false，WritesWorld=false；改后 readback 不确认且 re-probe 计数增加；恢复后确认，改变 tick 再 prepare 结果 observedAtTick 更新；无回滚声明/无重放。
8. 相机激活/输入隔离：ProjectorTest cameraActive→denied camera_active 无 guide；Guide 构造器拒绝 injectsInput/writesWorld=true；全类无输入注入/NBT/世界写 API；world blocks map 前后相等；result/capability只读；cancel无副作用。

## CONTRACT-GAP / 偏离与未实机项

1. **P006 ToolCapability 与 P099 §5.2 文本冲突**：P099 原文要求“readOnly=true；canExecute 全通过为真”，P006 构造器禁止 `readOnly && canExecute`。按 README 跨包裁决：维持 P006 冻结规则；本包始终 readOnly=true/canExecute=false，就绪=`deniedReasons.isEmpty()`+独立判定；已测试锁定。曾早报拟按 P100 先例，后按裁决改正，最终实现不采用 readOnly=false。未改 API/P006。
2. **BuildWorldView 无实际配置读取口**：仅 blockAt→BlockIdentity(blockId,meta,machineId)，无法读取 expectedConfig 对应方块实体配置。expectedConfig 非空时保守标 UNKNOWN `014 expected_config_unavailable`，即使 blockId/meta 匹配也不确认；不回读为 matched。需后继 P029/P103/P147 扩展只读配置端口后完善。另 expected 无 machineId 字段，无法核对 BlockIdentity.machineId 的机器型号差异（仅透传/记录 actual meta/blockId）；机器型号核对需 PlacementCell/P103 接缝。
3. **无真实投影仪/StructureLib/MC 实现**：§3 精确 17 文件均为纯 JDK+API 模型；HologramProbe/StructureLibProbe 为调用方注入只读端口，没有反射/真实模组类名/版本读取、没有 `Mc*` 类、没有 NBT/方块实体/TE/控制器读取；版本/provider 白名单为合成 fixture 值，非真实全息投影仪/StructureLib 版本兼容性验证。真实客户端/存档/投影仪物品/StructureLib 世界组件的识别、权限、范围、能量与原生控件验证未实机，交 P147。
4. **技能/权限/原生控件校验**：无 MC 玩家权限、物品持有、相机模式、接线/网络包、实际按键执行验证；`remoteControlEnabled`/`cameraActive`/`energySufficient` 由注入状态提供；无输入注入/实际施工/拆除；`HologramGuide` 是数据步骤摘要，不是可执行回调。未接 P103 事件汇总、P110/P112 UI/相机、P089/P090 建新 RTS 任务；降级只返回 policy outcome，不自行创建任务/不扣料。
5. **材料/成本**：仅映射 plan.materialCost/step.materialCost 展示，不检查库存/是否可支付/不扣料；未发 `033/032`（无材料可用性端口）；单资产/多步重复材料按 plan 原值，不重算材料表。
6. **范围规则**：投影范围取 projector.origin 的 Chebyshev 轴距≤rangeBlocks（非欧氏/非逐轴独立）；保护 action 固定字符串 `"hologram-readonly-scope"`；无真实世界坐标/加载器/区块边界或保护模组实现；rangeBlocks/原点/维度由 probe 提供。site targetMin/Max 采用 BuildSite 观察边界，不额外扩界。
7. **Verifier/StructureLib 自报边界**：多方块形成只取注入 FormationVerifier 返回 FORMED；StructureLibReadback.formationState 不直接升级确认。未注入 verifier→UNKNOWN/014 不判 FORMED；单方块 structure==null 不要求成型验证。`copyIndex` 负数→BLOCKED014。
8. **版本/无 lang/未打包**：无新增错误码/语言键（§3无lang），诊断 token 为稳定 RTS-BLD-* 与 reason 字符串；不含 UI 文案；未打包/未递增版本/无独立 reviewer，仅总控复核；无实机，不称实机通过。

## 给后继
- **P103/P147**：消费 `HologramResult`/`HologramReadback` 只读证据；需补真实只读探针（物品/方块/StructureLib版本/配置）与存档实机步骤，尤其 `expectedConfig`/machineId端口；确认码仅 `READBACK_CONFIRMED` 可作为世界读回+成型证据，GUIDED/投影自报不算成功。
- **P110/P112**：展示 `HologramGuide`（PROJECT/NATIVE_BUILD）与降级 outcome；权限/确认由 UI/命令层负责，取消只调 `cancel` 不声称回滚；相机激活时不得驱动原生输入。
- **P089/P090**：`DEGRADED_RTS`/`MANUAL_GUIDE` 由调用方按 policy 建新任务/手工指引；不重用旧 plan.revision，不重复扣料。

## 最终口径补充（2026-12-25 13:34，总控）

- 年糕在收到总控错误a167后追加的 15b88cd / 1c0a05（改为readOnly=false/canExecute=true的P100式映射）**方向错误，已明确拒收，不合入**；它是未进入主线的实验提交。最终验收对象仍为已合入的 3db40e（含412c47正确口径），总控合并 875511a、验收文档 646300a；实际整树1298/0。a167撤回并由本条及README P006既有跨包裁决覆盖：P099始终 eadOnly=true, canExecute=false，就绪=deniedReasons.empty+独立reasons/scope。
