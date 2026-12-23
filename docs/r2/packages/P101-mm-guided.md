# P101 · MM 计划映射与受控引导

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P101 · MM 计划映射与受控引导 |
| 模块 / 源集 | `rtsArchitect`（MC 兼容层；`architect.mm.guided`；只读/引导/验收；零旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 | P2 / W4 / W4-J |
| 前置包 | P080（变换/阵列/锚点）、P086（保护/占用）、P100（MmState/能力）；`BuildPlan` 取 P089 |
| 后继包 | P102（原生计划/降级）、P103（诊断/报告）、P112（UI 引导） |
| 精确写集 | 见 §3 |
| 完成后仓库状态 | `BuildPlan`→`MmGuide` 映射、会话、回读验收、冲突/中断处理可断言；不写 NBT、不调内部包、不模拟右键；不承诺暂停/续跑/撤销 |

## 1. 目的与四层边界
- **做什么**：把 `BuildPlan`（源 A/目标 C/变换/阵列/材料/步骤）只读映射为 `MmGuide`；校验源/目标同维、范围、计划修订；引导玩家用 MM 原生菜单执行并逐格回读世界；以世界回读+成型/diff 产出 `MmAcceptance`；断能/松手/中断/超距报告已完成与剩余、不自动重放。
- **不做什么**：不写 MM NBT、不调 MM 内部类/网络包、不在 RTS 相机下模拟右键/驱动输入；不替代 P100 读取、不替代 P102 原生计划/降级、不执行 RTS 放置/拆除；不把“MM 原生完成”当 RTS 收据；不承诺 MM 批量可暂停/续跑/撤销；不与 RTS 原生计划同时扣料/执行；无团队/服务端。
- **以什么形式**：`architect.mm.guided` 映射/引导/会话/回读/验收包；消费 P080 `ArrayLayout`/`AnchorFormula`、P086 保护/占用、P089 `BuildPlan`、P100 `MmState`/`ToolCapability`、API `MmGuide`/`MmAcceptance`/`FormationVerifier`；`CancelToken`（P006/P012 冻结 FQCN）只在长映射/回读检查点使用。
- **做到什么程度**：`compileRtsArchitectJava` 与 4 个 `r2Test` 测试类通过；`MmGuide` 字段/步骤/二次确认、`arraySpan=count−1`、回读验收、`out_of_eu`/中断/冲突可断言；实机另列。

## 2. 上下文与接缝
只读：C06 §3.6/§4.9/§5/§6(#19–#21)/§7、09 ADR-09、P006 §4、P080、P086、P089、P100；不读旧 MM 源码与研究长文。
- **P080/P086/P089**：`ArrayLayout`（P080；`targetOrigin`=C、`targetMin/Max`、阵列/控制器）与 `BuildPlan`（P089；`planId/planHash/anchorCell/transform/array/steps/materialCost/worldRevision`）是唯一权威；保护/占用（P086）只读；不另算偏移/阵列；源区 `A_mm`/`B_mm` 由用户显式选定或捕获源锚点（蓝图不含世界坐标），`C_mm=C`；源/目标必须同维。
- **P100**：`MmState`/`ToolCapability`/证据只读；`MmState` 命中 `027/028/029` 时不出可执行引导；不重读、不写 MM 设置；`MmState` 的坐标/变换只用于对照，不改写。
- **P085/P092/P103/P112**：多方块成型由注入的 `FormationVerifier` 确认；剩余/修复由 P092/P103 显式处理；UI 只呈现步骤/确认/回读，不直接改计划；本包不写 UI/i18n 文案。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/mm/guided/{package-info,MmMapping,MmMappingIssue,MmPlanMapper,MmGuideBuilder,MmGuideSession,MmGuideState,MmConfirmation,MmReadback,MmAcceptanceVerifier,MmAcceptanceOutcome,MmInterruptPolicy,MmConflictGuard,MmGuidedCoordinator,MmGuidedEvidence}.java
src/test/java/com/gtnhrts/rts/architect/mm/guided/{MmGuidedTest,MmGuideMappingTest,MmAcceptanceTest,MmInterruptTest}.java
```
- 共 15 个生产文件 + 4 个测试文件；不新增资源/语言文件、不改其它文件；禁止修改：`api.*`、`src/rtsArchCore/**`、`build.gradle.kts`、P001–P100 及他人文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约与类型
- API 类型（P006 提供，不重定义）：`BuildPlan`/`BuildStep`/`PlacementCell`/`BuildSite`/`BuildWorldView`、`MmState`/`ToolCapability`、`MmGuide(placeMode,coordA,coordB,coordC,arraySpan,transform,steps,confirmations)`、`MmAcceptance(state,matched,remaining,evidence)`、`FormationState`/`FormationResult`、`FormationVerifier`、`ProtectionPolicy`、`GridPos`/`Transform`/`ArraySpec`、`CancelToken`。
- 本包类型：`MmMapping`（A/B/C、arraySpan、transform、placeMode、源/目标维度、planId/planHash、guide、issues、valid）；`MmMappingIssue`；`MmPlanMapper`；`MmGuideBuilder`；`MmGuideSession`/`MmGuideState{PREPARED,AWAITING_NATIVE,READBACK,ACCEPTED,PARTIAL,INTERRUPTED,UNVERIFIED,BLOCKED,CANCELLED}`；`MmConfirmation{APPLY_GUIDE,MODIFY_SOURCE,BULK_DEMOLISH,CANCEL_EXISTING,REPLACE_OWNER}`；`MmReadback`；`MmAcceptanceVerifier`/`MmAcceptanceOutcome{NOT_APPLIED,PARTIAL,COMPLETE,INTERRUPTED,UNVERIFIED}`；`MmInterruptPolicy`；`MmConflictGuard`；`MmGuidedCoordinator`；`MmGuidedEvidence`。
- 公式与错误码：`A_mm`=源区最小角（用户显式选定/捕获，蓝图不存世界坐标）、`B_mm`=源区最大角、`C_mm=C=W−T(P−A)`、`arraySpan=count−1`（按步长符号）；`T` 与 MM forward/up/flip 逐项对照；MM `dest(p)=C+T(p−A)` 与 C06 §3 等价，不另写偏移；`MOVING` 忽略 Transform 的语义只记录。只用 `027/028/029/030/031`、`015/016/017/018`、`032`、`035`、`012/013/014`，不新增码。

## 5. 实现规格
1. **映射前置**：要求 `MmState.detected` 且能力通过（否则 `027/028`）、计划未过期（`planHash`/`worldRevision`，否则 `035`）、源/目标同维（否则 `015`）；源区 `A/B` 显式且逐块在范围内（否则 `029`）；变换/模式/线材能与 MM 只读状态对齐，否则不出可执行引导。
2. **引导生成**：`MmGuide` 的 `placeMode/coordA/coordB/coordC/arraySpan/transform/steps/confirmations` 非空且来自 `MmMapping`；`arraySpan=count−1` 保符号；步骤写明源区/目标盒/材料/逐格与成型要点；二次确认覆盖应用、改源、批量拆、取消既有计划；不改 `BuildPlan`、不写 MM 设置。
3. **玩家原生执行**：只呈现引导；MM 原生菜单/右键由玩家操作；RTS 不模拟右键/不注入点击/按键/网络包、不写 NBT；不在 RTS 相机激活时驱动输入；玩家取消只停引导，不自动回滚、不自动重放。
4. **会话/修订**：`MmGuideSession` 从 `PREPARED` 开始；每步核对 `worldRevision`、维度、范围、MM 状态；世界变化→`035`/`029` 并停；会话不持久化为 MM 任务、不承诺暂停/续跑/撤销；断能/松手/中断→`INTERRUPTED`+`030`，报告已完成/剩余，需用户确认新计划。
5. **回读**：`MmReadback` 逐格读世界（`BuildWorldView`/P029）+ `MmState`；未加载/不可读→`UNKNOWN` 证据，不当空气；比较 `blockId/meta/expectedConfig` 与计划；记录 revision/tick；不把 MM 原生“完成”当收据。
6. **验收**：`MmAcceptanceVerifier` 输出 `MmAcceptance`：`matched/remaining` 来自回读，`state` 仅由回读+注入的 `FormationVerifier` 给出；`matched=0`→`NOT_APPLIED`；部分→`PARTIAL`/`INCOMPLETE`；完成需 `remaining=0 ∧ 成型确认`；不可读/未成型→`UNVERIFIED`（`031`）；任何中断/越界/未加载不判成功。
7. **冲突闸门**：同一 `planId/planHash` 只允许一个 owner（RTS 原生驱动/MM 引导/手工）；P089/P090 驱动活跃时不出 MM 引导（`032`）；MM 引导活跃时不由 RTS 再扣料/执行；切换 owner 需再次确认+新修订；不双扣料、不同时执行。
8. **隔离/证据**：只读、无 NBT 写/内部调用/输入注入；只经 P100 读取 MM；证据含 `modVersion`/`source`/`planHash`/`worldRevision`/`observedAtTick`；供 P103 消费；无团队/服务端。

## 6. 算法预置
- **映射校验顺序**：能力/版本(`027/028`) → 计划过期(`035`) → 维度(`015`) → 源 A/B/逐块范围(`029`) → 变换/模式对齐(`028`) → 生成 `MmGuide`；任一失败不出可执行引导，给 P102 降级输入。
- **arraySpan/变换**：`arraySpan=count−1`（负步长保符号）；`T` 与 MM forward/up/flip 逐项对照；`MOVING` 忽略变换只记录；对不齐→引导不精确，标 `028`/不执行；`A_mm`/`B_mm` 必须显式，缺失不出引导。
- **会话/回读**：每步核对修订/范围/MM 状态；回读每格→matched/remaining/unknown；`COMPLETE` 要求 `remaining=0 ∧ 成型=FORMED`；无匹配/未应用→`NOT_APPLIED`；部分→`PARTIAL`；不可读/未成型→`UNVERIFIED`；`INTERRUPTED` 记 `030`，不自动重放。
- **中断/冲突**：断能/松手/断开/超距→停发引导、记 `030`、报已完成/剩余；重进需新计划/确认；owner 冲突→`032` 阻塞，不双扣料；取消只停未来动作，已发生动作只回读核对。

## 7. 边界表（8 行）
| # | 边界输入 | 必须结果 | 错误码/证据 | 对应测试 |
|---|---|---|---|---|
| 1 | 正常映射（源 A/B、目标 C、变换、阵列、材料） | `MmGuide` 字段/步骤/确认非空；源/目标同维；`arraySpan=count−1`；不改计划 | 证据：planHash | `MmGuideMappingTest` |
| 2 | 计划过期/世界修订变化 | 不出/停引导，要求按新修订重算；不缓存旧成功 | `035` | `MmGuideMappingTest` |
| 3 | 源/目标跨维、未加载、超距、保护 | 前置拒绝、不静默丢块、不扣料 | `015/016/017/018/029` | `MmGuideMappingTest` |
| 4 | 变换/模式/线材不可对齐 | 不猜、不出可执行引导；交 P102 降级 | `028` | `MmGuidedTest` |
| 5 | 断能/松手/中断/超距 | 报告已完成/剩余、不判成功、不自动重放；需新计划/确认 | `030` | `MmInterruptTest` |
| 6 | 回读不可读/未加载/成型未确认 | `UNKNOWN`/`UNVERIFIED`，不缓存成功 | `031` | `MmAcceptanceTest` |
| 7 | RTS 原生驱动与 MM 引导并存 | 单 owner；冲突阻塞；不双扣料/不同时执行 | `032` | `MmGuidedTest` |
| 8 | 改源机器/批量拆/取消既有计划 | 二次确认；未确认不继续；不写 NBT/不模拟右键/不注入输入 | 确认证据 | `MmGuidedTest` |

## 8. 施工步骤
1. 核对 P080 `ArrayLayout`/`AnchorFormula`、P089 `BuildPlan`、P086 保护/占用、P100 `MmState`、API `MmGuide`/`MmAcceptance`/`FormationVerifier`/`CancelToken`；缺字段/冲突→`BLOCKED`，不改 API/契约。
2. 写 `MmMapping`/`MmMappingIssue`/`MmPlanMapper`/`MmGuideBuilder`，固定 A/B/C/T/arraySpan/同维校验与失败码。
3. 写 `MmGuideSession`/`MmGuideState`/`MmConfirmation`/`MmInterruptPolicy`/`MmConflictGuard`；不自动重放、不双 owner。
4. 写 `MmReadback`/`MmAcceptanceVerifier`/`MmAcceptanceOutcome`/`MmGuidedEvidence`/`MmGuidedCoordinator`；回读优先、成型委托注入 verifier。
5. 落盘 4 个测试覆盖 §7；跑 §9；非 ASCII 路径先 `ASCII 映射路径`；实机另列；自检无 NBT 写/内部调用/右键模拟/旧代码。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.mm.guided.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；4 个测试类全通过（0 failed/0 skipped）；G01–G05 中映射/范围/中断/验收向量可复现。实机另列：MM 0.1.77 版本/存档/步骤（设置 A/B/C/模式、原生执行、回读验收、断能/松手/超距/未加载）；无头测试不标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P101-mm-guided`（从最新 `rewrite-v2` 拉出；依赖未合并时栈式 PR 并注明）；提交 `feat(r2-mm): add plan mapping and guided acceptance`；PR 标题 `[P101] MM 计划映射与受控引导`；标签 `r2` `wave-4` `priority-p2` `module-architect` `mm`；里程碑 `R2 W4`。
- 正文：15+4 文件、A/B/C/T/arraySpan 映射、引导/确认、回读验收、中断/冲突、无 NBT 写/无右键/无内部包证据、与 P100/P102/P103/P112 接缝、实机步骤与未实机项；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写 NBT、不调 MM 内部类/网络包、不模拟右键、不在 RTS 相机下驱动输入；不执行 RTS 放置、不双扣料、不承诺暂停/续跑/撤销；不把 MM 原生完成当收据；无团队/服务端。
- 缺 `MmState`/`BuildPlan`/`ArrayLayout` 字段、`FormationVerifier` 注入点或与 C06 冲突→`BLOCKED`；不自行改契约。
- 回执：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；§9 命令与通过数；边界 1–8 证据；实机步骤与结果或未实机项；偏离/未解决；不声称实机通过。
