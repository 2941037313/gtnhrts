# P103 · 施工诊断、进度与验收报告

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P103 · 施工诊断、进度与验收报告 |
| 模块 / 源集 | `rtsArchitect`（MC 兼容层；`architect.build.diag`；只读诊断/报告；零旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-K |
| 前置包 | P010（诊断）、P048（交互诊断）、P085（成型验收）、P090（施工驱动/回执） |
| 后继包 | P110/P112（只读展示）、P147（验收） |
| 精确写集 | 见 §3 |
| 完成后仓库状态 | 缺项/朝向/受阻/未完成/过期可定位；进度只按确认回执；验收不把放完当成型；修复只建议不自动回滚 |

## 1. 目的与四层边界
- **做什么**：只读汇总 `BuildPlan`/`ProjectionState`/世界回读/施工回执/交互失败/`FormationResult`，定位错误格、朝向、缺项、受阻、未完成与过期；计算进度；输出可复核的 `BuildAcceptanceReport` 与 `BuildRepairSuggestion`（修复单由 P092 流程显式新建，本包只建议）；复用既有稳定码与 P010/P048 证据，不改计划/世界。
- **不做什么**：不放置/拆除/修复执行、不自动回滚、不重放未确认动作、不把“已发出/已放完/投影 DONE”当成功；不判 `FORMED`（P085 唯一）；不生成新 `RTS-BLD-*` 码；不写 UI/i18n 文案（P110/P112/P011）；`027–031` 不由本包产生；无团队/服务端。
- **以什么形式**：`architect.build.diag` 只读探测/进度跟踪/定位/报告/修复建议包；输入 API `BuildPlan`/`BuildStep`/`PlacementCell`/`BuildSite`/`BuildWorldView`/`BlockIdentity`/`ProjectionState`/`FormationResult`/`RepairCell` 与注入 `FormationVerifier`；经 P010 记录证据、P048 取交互失败、P090 取施工回执。
- **做到什么程度**：`compileRtsArchitectJava` 与 4 个 `r2Test` 测试类通过；缺项/朝向/受阻/未完成/过期/材料/重试/修复建议可断言；与 `07` 施工验收场景及 P147 对齐；不声称实机通过。

## 2. 上下文与接缝
只读：C06 §4.3–§4.8/§5/§6(#7–#15)/§7、09 ADR-09/10/17、P006 §4、P010、P048、P085、P086、P089、P090；不读旧投影/拆除源码与研究长文。
- **P089/P090**：施工计划/驱动/阶段/放置回执是进度唯一来源；只采确认回执，“已发送/已点击”不计完成；`worldRevision`/`planHash` 变化→过期重算；不修改驱动/计划；保护/占用语义取 P086。
- **P085/P048/P010**：成型/维护只由 `FormationVerifier` 确认；交互失败/保护/工具不安全证据取 P048；诊断经 P010 通道记录，不另建日志/错误码；本包不重复实现成型或保护判定。
- **P110/P112/P147**：本包只给结构化结果（码/格/步骤/期望实际/证据/修订）；UI 只读展示、导出与 i18n 映射由 P110/P112/P011 负责；多块机/拆除/修复场景按 `07` 与 P147 验收。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/build/diag/{package-info,BuildFindingKind,BuildFinding,BuildEvidence,BuildProgress,BuildDiagLocation,BuildWorldProbe,BuildProgressTracker,BuildDiagnostics,BuildDiagnosticSnapshot,BuildAcceptanceReport,BuildRepairSuggestion,BuildAcceptanceVerifier,BuildDiagCodeMap,BuildReportEvidence}.java
src/test/java/com/gtnhrts/rts/architect/build/diag/{BuildDiagnosticsTest,BuildProgressTest,BuildAcceptanceReportTest,BuildRepairSuggestionTest}.java
```
- 共 15 个生产文件 + 4 个测试文件；不新增资源/语言文件、不改其它文件；禁止修改：`api.*`、`src/rtsArchCore/**`、`build.gradle.kts`、P001–P102 及他人文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约与类型
- API 类型（P006 提供，不重定义）：`BuildPlan`/`BuildStep`/`PlacementCell`/`CellAction`/`BuildSite`/`BuildWorldView`、`BlockIdentity`、`ProjectionState`/`ProjectionStatus`、`FormationState`/`FormationResult`/`FormationIssue`/`StructureSpec`、`FormationVerifier`、`ProtectionPolicy`/`ProtectionVerdict`、`GridPos`、`BlueprintIssue`/`Severity`、`RepairCell`（`expectedNow→desiredAfter`）。
- 本包类型：`BuildFindingKind{MISSING,MISMATCH,ORIENTATION,BLOCKED,PROTECTION,UNLOADED,DIMENSION_MISMATCH,MATERIAL_SHORTAGE,RETRY_EXHAUSTED,TARGET_STALE,UNVERIFIED,INTERRUPTED,PLAN_STALE}`；`BuildFinding`（code/kind/severity/stepIndex/worldPos/expected/actual/detail/evidence）；`BuildEvidence`（只含身份/状态/修订/tick，不含库存/能量/隐私）；`BuildProgress`（planId/planHash/total/completed/matched/remaining/blocked/failed/stale/revision/tick）；`BuildDiagLocation`（step/格/期望-实际/缺项/朝向/受阻/未加载列表）；`BuildWorldProbe`；`BuildProgressTracker`；`BuildDiagnostics`；`BuildDiagnosticSnapshot`；`BuildAcceptanceReport`；`BuildRepairSuggestion`（`RepairCell` 列表+reason+关联码；修复单由 P092 流程显式新建，本包只建议）；`BuildAcceptanceVerifier`；`BuildDiagCodeMap`（既有码→kind/严重度/可修复性）；`BuildReportEvidence`。
- 错误码只用 C06 §5：`012` 缺项、`013` 朝向/错位、`014` 不可读/不支持、`015` 跨维、`016` 未加载、`017/018` 保护、`019` 目标失效、`020` 拆除不可撤回、`021` 工具不安全、`032` 阻塞、`033` 材料不足、`034` 重试耗尽、`035` 计划过期；不新增码；`027–031` 仅原样附带 P101/P102 来源，成功路径不伪造码。

## 5. 实现规格
1. **只读探测**：`BuildWorldProbe` 经 `BuildWorldView`/P029 读取区块、方块身份、可替换、线缆/连接（按需）；`chunkLoaded=false`/不可读→`UNKNOWN`+`016` 证据，不当空气/缺失；比较 `blockId/meta/machineId/expectedConfig`；不写世界。
2. **进度**：`BuildProgressTracker` 只接受 P090/放置/指令确认回执；总步数/总格取计划；已匹配取回读+确认回执；`remaining=total−matched`；`sent/clicked/乐观`不计；同修订内单调；`worldRevision` 变化→`035`、重算剩余、旧报告标 stale。
3. **定位**：按 step/cell 生成 `BuildDiagLocation`：缺项（`012`）、朝向/错位（`013`）、阻塞/保护（`032/017/018`）、未加载（`016`）、跨维（`015`）、目标失效（`019`）；期望/实际身份与配置并列；不猜未加载格；按 step/坐标确定性排序。
4. **验收**：`BuildAcceptanceVerifier` 组合逐格回读 diff+注入 `FormationVerifier`；`FORMED` 只来自 verifier；放完/投影 DONE/匹配≠成型；`accepted` 仅在 `planHash/当前修订` 一致、`remaining=0`、无 blocker、成型确认（若适用）时为真；`UNKNOWN` 不当成功；报告带证据/时间/修订。
5. **修复建议**：按当前世界 diff 生成 `RepairCell(expectedNow→desiredAfter)` 与 `BuildRepairSuggestion`；只建议，不自动回滚/不自动拆/不重放；拆除已发生→修复单（`020` 不可撤回），由 P092 流程显式新建任务（本包不调用）；修复后重新诊断，不合并历史。
6. **材料/重试/过期**：`033` 列缺口；`034` 标重试耗尽不无限重试；`035` 要求按新修订重算剩余（新 planId/planHash）；`016` 等待/显式拒绝、不跳过不先扣料；`032`/`017/018`/`021` 标阻塞/保护/工具不安全；不把等待当失败或成功。
7. **证据/隐私**：报告只含计划/世界身份、端口/线缆/连接、码、格、步骤、修订、tick、成型证据；不含库存/能量/私人网络/AE 存储/玩家数据；不写 UI 文案/i18n；诊断经 P010；不新增码。
8. **集成/隔离**：只读 P010/P048/P085/P090（计划/保护语义取 P089/P086）；不重复实现保护/成型/回执；无静态可变缓存；报告确定性（同一输入同序同码）；无旧包 import、无团队/服务端。

## 6. 算法预置
- **诊断分类**：`MISSING→012`（缺项）、`ORIENTATION→013`（朝向）、`MISMATCH/TARGET_STALE→019`（目标失效）、`BLOCKED/PROTECTION→032/017/018`、`UNLOADED→016`、`DIMENSION_MISMATCH→015`、`MATERIAL_SHORTAGE→033`、`RETRY_EXHAUSTED→034`、`PLAN_STALE→035`、`UNVERIFIED→014`；同类多格按 step/坐标排序；severity 取 `BLOCKER>WARNING>INFO`。
- **进度**：`totalSteps=plan.steps.size`、`totalCells=Σcells`；`completed=确认回执且回读匹配`；`remaining=totalCells−matched`；`blocked/failed` 单列；`sent≠completed`；revision 不一致→stale；同一格不重复计；取消/暂停只停新动作，已完成保留。
- **验收组合**：`accepted = 计划当前 ∧ remaining=0 ∧ blocked=0 ∧ 成型=FORMED（多方块）∧ 控制器可读`；否则报告 `INCOMPLETE`/`UNKNOWN`/`STALE` 并给缺项/朝向/受阻；`UNKNOWN` 不缓存成功；成型委托 verifier；放完不判 `FORMED`。
- **修复推导**：`expectedNow=世界实际身份/配置`、`desiredAfter=计划预期`；仅对已发生/已部分/被替换格生成 `RepairCell`；不可回滚项只建议新任务；`sourceOrderId` 关联来源；不自动执行；修复建议幂等、排序确定、带关联 finding 码。

## 7. 边界表（8 行）
| # | 边界输入 | 必须结果 | 错误码/证据 | 对应测试 |
|---|---|---|---|---|
| 1 | 缺项/未放完 | 列缺格/步骤/期望；不判 `FORMED`/成功；进度按回读与回执 | `012` | `BuildDiagnosticsTest` |
| 2 | 朝向/错位 | 定位期望/实际朝向与格；不自动拆改、不自动重放 | `013` | `BuildDiagnosticsTest` |
| 3 | 受阻/保护/未加载/跨维 | 不跳过、不先扣料；阻塞/等待证据；未加载不当空气 | `032/017/018/016/015` | `BuildDiagnosticsTest` |
| 4 | 目标身份变化/同型不同机 | 不拆；标目标失效；按当前世界重算剩余；不自动回滚 | `019` | `BuildDiagnosticsTest` |
| 5 | 材料不足/重试耗尽/计划过期 | 进度不伪造；列缺口/重试上限/新修订重算；不无限重试 | `033/034/035` | `BuildProgressTest` |
| 6 | 控制器/机型不可读/成型不支持 | `UNKNOWN` 不当成功、不缓存；放完不等于成型 | `014` | `BuildAcceptanceReportTest` |
| 7 | 部分完成/取消/失败/已拆除 | 报已完成/剩余；修复只建议、显式新任务；不自动回滚/重放 | `020` | `BuildRepairSuggestionTest` |
| 8 | 报告/证据/隐私/确定性 | 只含身份/码/格/步骤/修订/tick；无库存/隐私；同输入同序；不写 UI 文案 | 证据 | `BuildAcceptanceReportTest` |

## 8. 施工步骤
1. 核对 P010/P048/P085/P090 只读接口、API `BuildPlan`/`FormationVerifier`/`RepairCell`/`BlockIdentity`；缺字段/冲突→`BLOCKED`，不改 API/契约。
2. 写 `BuildFindingKind`/`BuildFinding`/`BuildEvidence`/`BuildDiagLocation`/`BuildWorldProbe`；固定码→kind/severity 映射与未加载规则。
3. 写 `BuildProgress`/`BuildProgressTracker`/`BuildDiagnostics`/`BuildDiagnosticSnapshot`；进度只采确认回执。
4. 写 `BuildAcceptanceVerifier`/`BuildAcceptanceReport`/`BuildRepairSuggestion`/`BuildDiagCodeMap`/`BuildReportEvidence`；成型委托注入 verifier；修复只建议。
5. 落盘 4 个测试覆盖 §7；跑 §9；对齐 `07` 施工验收场景与 P147；非 ASCII 路径先 `ASCII 映射路径`；记录输出；不声称实机通过。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.build.diag.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；4 个测试类全通过（0 failed/0 skipped）；缺项/朝向/受阻/未完成/修复建议断言可复现。实机另列：多方块缺格/错向/未加载/保护/拆改/修复场景按 `07` 与 P147 记录版本/存档/步骤/结果；无头测试不标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P103-build-diagnostics`（从最新 `rewrite-v2` 拉出；依赖未合并时栈式 PR 并注明）；提交 `feat(r2-build): add build diagnostics, progress and acceptance reports`；PR 标题 `[P103] 施工诊断、进度与验收报告`；标签 `r2` `wave-4` `priority-p1` `module-architect` `build`；里程碑 `R2 W4`。
- 正文：15+4 文件、诊断码→kind/严重度映射、进度只采确认回执、缺口/朝向/受阻/未完成定位、验收组合、修复建议不自动回滚、与 P085/P090/P110/P112 接缝及修复建议交接、实机步骤与未实机项；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不放置/拆除/修复执行、不自动回滚/重放；不把放完/投影 DONE/MM 原生完成当成功；`FORMED` 只认 P085；不新增 `RTS-BLD-*`；不写 UI/i18n 文案；不输出库存/能量/隐私；无团队/服务端。
- 缺 `BuildPlan`/`FormationVerifier`/`BlockIdentity`/`RepairCell` 字段、P090 回执或与 C06 冲突→`BLOCKED`；不自行改契约。
- 回执：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；§9 命令与通过数；边界 1–8 证据；与 `07`/P147 对齐情况；实机步骤与结果或未实机项；偏离/未解决；不声称实机通过。
