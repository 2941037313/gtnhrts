# P099 · 全息投影仪与 StructureLib 只读适配

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P099 · 全息投影仪与 StructureLib 只读适配 |
| 模块 / 源集 | `rtsArchitect`（MC 兼容层；`architect.hologram`；只读适配；零旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-I |
| 前置包 | P006（API）、P029（世界快照）、P054（机器目录）、P079（蓝图模型） |
| 后继包 | P103（验收证据）、P110/P112（只读视图）、P147（实机验收） |
| 精确写集 | 见 §3 |
| 完成后仓库状态 | 投影仪/StructureLib 可只读识别、范围/材料/回读/降级可验证；无世界写入、无 NBT 写入、无输入注入 |

## 1. 目的与四层边界
- **做什么**：只读识别全息投影仪/StructureLib 提供方、版本/模式/作用范围/权限；把 `BuildPlan` 映射为投影/原生建造的源区、目标区、材料与步骤；玩家用原生控件执行后只回读世界并验收；不可用或不可验证时降级为 RTS 原生施工/手工引导。
- **不做什么**：不做蓝图/变换/计划生成（P079–P080/P089）；不放置/拆除/布线；不写投影仪或 StructureLib 的 NBT、不调内部类/网络包、不模拟右键/不注入输入；不把投影完成或投影仪自报完成当作成功；不判多方块成型（P085）；不写 UI/相机/选择；无团队/服务端。
- **以什么形式**：`architect.hologram` 只读适配包；消费 `BuildPlan`/`BuildStep`/`PlacementCell`/`BuildSite`/`BuildWorldView`/`ToolCapability`/`FormationVerifier`（P006）与 P029/P054/P079 只读结果；`ToolKind.HOLOGRAM`；错误以 `RTS-BLD-*` 稳定码+证据表达。
- **做到什么程度**：`compileRtsArchitectJava` 与 3 个 `r2Test` 测试类通过；识别/范围/材料/回读/降级可断言；无头测试不标“实机通过”；实机另列版本、存档、步骤与结果。

## 2. 上下文与接缝
只读：C06 §3.6/§4.3/§4.8–§4.10/§5/§6(#9–#12/#21)/§7、09 ADR-09/17、P006 §4–§5、P029、P054、P079、P085；不读旧全息/投影仪源码与研究长文。
- **P029/P054**：世界方块身份/区块加载/方块实体只读快照与机器型号；投影仪按注册名/方块身份（可选 `machineId`）识别，未知不猜。
- **P079/P089**：`BuildPlan`（P089 产出）的 `anchorCell/transform/array/steps/materialCost/planHash/worldRevision` 是唯一权威；投影范围取全部 `PlacementCell.target` 逐轴 min/max，材料取 `plan.materialCost`，不另算锚点/阵列/偏移。
- **P085/P103/P110**：多方块成型由注入的 `FormationVerifier` 回读判定，未注入/不可读→`UNKNOWN`；P103 汇总结果与证据；UI 只读，不直接改计划；本包不写 UI/i18n 文案。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/hologram/{package-info,HologramProbe,ProjectorDescriptor,ProjectorState,HologramMode,HologramScopeCheck,HologramScope,HologramPlanMapping,HologramProjection,HologramGuide,HologramReadback,HologramOutcome,HologramResult,HologramDegradePolicy,StructureLibProbe,StructureLibReadback,HologramAdapter}.java
src/test/java/com/gtnhrts/rts/architect/hologram/{HologramProjectorTest,HologramReadbackTest,HologramDegradeTest}.java
```
- 共 17 个生产文件 + 3 个测试文件；不新增资源/语言文件、不改其它文件；禁止修改：`api.*`、`src/rtsArchCore/**`、`build.gradle.kts`、P001–P098 及他人文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约与类型
- API 类型（P006 提供，不重定义）：`ToolKind.HOLOGRAM`、`ToolCapability(kind,readOnly,canExecute,tier,rangeBlocks,charge,energySufficient,modes,deniedReasons)`、`BuildPlan`/`BuildStep`/`PlacementCell`/`BuildSite`/`BuildWorldView`、`StructureSpec`/`FormationState`/`FormationResult`/`FormationIssue`/`FormationVerifier`、`ProtectionPolicy`/`ProtectionVerdict`、`GridPos`/`Transform`/`ArraySpec`/`Pivot`/`BlueprintIssue`/`Severity`。
- 本包类型：`HologramProbe`/`ProjectorDescriptor`/`ProjectorState`（识别/版本/模式/范围，只读）；`HologramMode{PROJECT,NATIVE_BUILD,VERIFY}`；`HologramScopeCheck`/`HologramScope`（逐块范围/维度/区块/权限/保护）；`HologramPlanMapping`/`HologramProjection`（目标盒/逐格/材料/步骤）；`HologramGuide`（原生操作步骤+二次确认）；`HologramReadback`（逐格回读+成型）；`HologramOutcome{READY,GUIDED,READBACK_CONFIRMED,DEGRADED_RTS,MANUAL_GUIDE,BLOCKED}`；`HologramResult`；`HologramDegradePolicy`；`StructureLibProbe`/`StructureLibReadback`；`HologramAdapter`。
- 错误码只用 C06 §5：`015` 跨维、`016` 未加载、`017/018` 保护、`021` 工具不安全/能力不支持、`032` 阻塞、`033` 材料不足、`035` 计划过期、`012/013/014` 缺项/错向/不可读；`029/030/031` 仅属 MM，不借用；不新增码；不可用/版本不符以 `ToolCapability.canExecute=false`+降级表达。

## 5. 实现规格
1. **只读探测**：按注册名/方块身份/版本识别投影仪与 StructureLib 提供方；版本/模式白名单在适配器内，未知→`verified=false`、`canExecute=false`、`deniedReasons` 记明；不写 NBT、不调内部类/网络包、不改物品/方块。
2. **能力**：产出 `ToolCapability`：`readOnly=true`；`canExecute` 仅在探测、范围、维度、区块、权限、保护与原生控件验证全部通过时为真；`deniedReasons` 非空→不得引导原生建造。
3. **范围**：按玩家当前位/投影仪作用范围逐块判定，不只锚点；跨维 `015`、未加载 `016`、保护 `017/018`、超距/不可用 `021` 或降级；不静默丢格。
4. **计划映射**：范围/逐格取 `plan.steps[].cells[].target`，材料取 `plan.materialCost`；`plan.worldRevision` 与当前世界/`BuildSite.worldRevision` 不一致→`035`；源/目标同维；`pivot/transform/array` 只读展示；不重算偏移。
5. **引导**：`HologramGuide` 只给原生投影/原生建造的步骤、目标盒、材料、模式与二次确认；不注入点击/按键/右键，不在 RTS 相机激活时驱动原生输入；玩家取消只停引导，不声称回滚世界。
6. **回读**：用 `BuildWorldView`/P029 只读快照逐格比较 `blockId/meta/expectedConfig`；未加载/不可读→`UNKNOWN` 证据，不当空气或缺失；记录 `worldRevision`/`observedAtTick`；不缓存旧成功。
7. **验收**：`READBACK_CONFIRMED` 仅当逐格匹配且多方块注入的 `FormationVerifier` 返回 `FORMED`；仅投影完成/已发出/自报完成→`GUIDED` 或 `UNVERIFIED`，不判成功；缺项 `012`、错向 `013`、不可读/不支持 `014`。
8. **降级/隔离**：不可用/版本不符/不可验证/权限/范围/保护/过期→`DEGRADED_RTS`（交 P089/P090 新建 RTS 原生任务，不双扣料）或 `MANUAL_GUIDE`（逐步手工指引）；保留 `BuildPlan` 不改；反射/版本探测 try/catch，失败不缓存成功；无旧包 import。

## 6. 算法预置
- **识别/版本**：输入手持物/方块/StructureLib API 探测；输出 `ProjectorDescriptor(detected,verified,modVersion,supportedModes,source)`；版本不在白名单/API 缺失→`verified=false`；未知模式不引导；记录探测时刻与来源。
- **投影范围/材料**：逐格 `sameDimension ∧ chunkLoaded ∧ withinRange ∧ protection=ALLOW`；投影盒=计划目标格逐轴 min/max（空计划→不投影、`READY`）；材料=计划材料，不按投影仪自报改数；不双扣。
- **回读判定**：每预期格→matched/mismatched/unknown/outOfRange；`READBACK_CONFIRMED` 要求 `mismatched=0 ∧ missing=0 ∧ unknown=0 ∧ 计划未过期 ∧ （多方块）成型=FORMED`；任一未知不判成功。
- **降级决策**：不可用/版本→`DEGRADED_RTS`（RTS 施工不可用则 `MANUAL_GUIDE`）；范围/保护/未加载→不引导原生建造并降级；过期→`035` 要求重算；保护未知按拒绝；投影与原生建造分离，玩家原生建造不受 RTS 驱动。

## 7. 边界表（8 行）
| # | 边界输入 | 必须结果 | 错误码/证据 | 对应测试 |
|---|---|---|---|---|
| 1 | 投影仪/StructureLib 未装、版本不符或模式未知 | 不启用、`canExecute=false`、不伪造回读；降级 RTS/手工并留证据 | 能力拒绝（降级） | `HologramProjectorTest` |
| 2 | 跨维/未加载/超距/保护 | 前置拒绝原生建造引导；不静默丢格、不扣料 | `015/016/017/018/021` | `HologramDegradeTest` |
| 3 | 计划过期或世界修订变化 | 不投影旧计划、不引导、不缓存旧成功；要求重算 | `035` | `HologramReadbackTest` |
| 4 | 投影范围/材料映射 | 范围=计划目标格 min/max；材料=plan；不重算偏移、不双扣 | 证据：planHash/revision | `HologramProjectorTest` |
| 5 | 投影完成/原生建造声明 vs 世界回读 | 仅回读匹配+成型确认才 `READBACK_CONFIRMED`；否则 `UNVERIFIED/GUIDED` | `012/013/014` | `HologramReadbackTest` |
| 6 | 缺项/错向/错位/控制器不可读 | 定位格/步骤/期望与实际；未注入成型验证→`UNKNOWN` 不判 `FORMED` | `012/013/014` | `HologramReadbackTest` |
| 7 | 玩家改源/改投影/取消引导 | 只读重探；取消只停引导、不声称回滚；不重放 | 证据：tick/revision | `HologramDegradeTest` |
| 8 | 相机激活/输入隔离 | 不写 NBT、不调内部包、不模拟右键/不注入输入；只读+引导 | 无副作用证据 | `HologramProjectorTest` |

## 8. 施工步骤
1. 核对 API 字段与 P029/P054/P079 只读接口、`FormationVerifier`/`ProtectionPolicy` 签名；缺字段/冲突→`BLOCKED`，不改 API/契约。
2. 先写 `HologramProbe`/`ProjectorDescriptor`/`ProjectorState`/`HologramMode` 与 `StructureLibProbe`，固定识别/版本/未知降级。
3. 写 `HologramScopeCheck`/`HologramScope`、`HologramPlanMapping`/`HologramProjection`、`HologramGuide`；投影范围/材料只取自 plan。
4. 写 `HologramReadback`、`StructureLibReadback`、`HologramResult`/`HologramOutcome`、`HologramDegradePolicy`、`HologramAdapter`；回读不把未加载当空气。
5. 落盘 3 个测试覆盖 §7 与 `HologramResult` 聚合；运行 §9；非 ASCII 路径先 `ASCII 映射路径`；记录输出。
6. 自检无 NBT 写/内部调用/输入注入/旧代码 import；提交 PR。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.hologram.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；3 个测试类全通过（0 failed/0 skipped）；降级/回读/范围断言可复现。实机另列：StructureLib/全息投影仪版本、存档、真实投影与原生建造回读、不可用降级步骤与结果；无头测试不标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P099-hologram-adapter`（从最新 `rewrite-v2` 拉出；依赖未合并时栈式 PR 并注明）；提交 `feat(r2-hologram): add hologram and StructureLib read-only adapter`；PR 标题 `[P099] 全息投影仪与 StructureLib 适配`；标签 `r2` `wave-4` `priority-p1` `module-architect` `hologram`；里程碑 `R2 W4`。
- 正文：17+3 文件、只读探测/范围/材料/回读/降级矩阵、与 P089/P085/P103/P112 接缝、无 NBT 写/无输入注入证据、实机步骤与未实机项；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写 NBT、不调投影仪/StructureLib 内部类/网络包、不模拟右键、不在 RTS 相机下驱动输入；不实际放置/拆除；不把投影/发出/自报完成当成功；不判多方块成型（交 P085）；无团队/服务端。
- 缺 API/只读接口/版本验证或与 C06 冲突→`BLOCKED`，附差异；不自行改契约。
- 回执：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；§9 命令与通过数；边界 1–8 证据；实机步骤与结果或未实机项；偏离/未解决；不声称实机通过。
