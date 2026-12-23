# P063 · 规划诊断：短缺证明、诊断树与解释

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P063 / planner-diagnostics |
| 模块 | `rtsAutoCore`（纯；无 MC/Forge/Gson/旧代码） |
| 重要度 / 波次 / 并行组 | P1 / W3 / W3-E |
| 前置包 | P010（诊断事件/键）、P057（搜索穷尽与失败证据）；P058–P062 只经 C04 值类型消费 |
| 后继影响 | P064（汇入 `Plan.diagnostics/shortages`）、P074（生产诊断引用）、P110/P116（解释键展示） |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/diag/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/{ShortageProofTest.java,diag/**}` |
| 完成后仓库状态 | 穷尽无解时必有可核验 `ShortageProof`；预算/取消/未知不产缺料结论；证明/诊断顺序确定、可重放 |

## 1. 目的与四层边界
**做什么**：把 P057–P062 的搜索失败证据整理为 C04 冻结的 `ShortageProof`、`PlanDiagnostic`、诊断树与解释键：缺什么（resource/required/available）、为何（cause/proofSteps）、哪条路（routesConsidered）、可替代（alternatives），以及“未算完”的预算说明；保证不误报缺料、不把未算完当缺料。

**不做什么**：不重新求解、不分配库存/量子/预算（P057–P062）、不读世界/库存/站点/配方文件、不写 `Plan`（P064 汇总）、不建任务/预留/收据、不生成 UI 文案或图标。

| 层 | 本包职责 | 禁止 |
|---|---|---|
| API 契约 | 只读 C04 `api.plan.{ShortageProof,ShortageCause,PlanDiagnostic,PlanSeverity,PlanStatus}` 与 C02/C04 值类型（`ResourceKey/RecipeId`） | 改/增 `api.*`、C04 字段、枚举或错误码；把实现写进 API |
| 纯实现 | `autocore.plan.diag.*`：根因分类、证明构造、诊断树、解释与收集器；纯 JDK+值类型 | import MC/Forge/Gson/旧 `com.gtnhrts.*`；IO/线程/墙钟/随机/静态可变状态 |
| MC 适配 | 无（纯包）；汇总与展示分别归 P064、P074、P110/P116 | 建 `automation.plan.*`；调 `PlanService`、任务、预留或世界查询 |
| 测试 | `rtsPureTest` 纯测试，固定证据夹具；覆盖缺料/站点/工具/燃料/量子/回收/概率/预算分支 | 用实机、截图或墙钟当证据；依赖 HashMap 迭代序/随机 |
## 2. 上下文
- 契约：`contracts/C04` §2/§4/§5/§7（短缺证明、替代料、整批量子、概率/必得、预算、共享端口、`RTS-PLAN-001..018`）、`contracts/C01`（错误以码/证据表达，不以文案判断）。
- 接缝：P010 诊断事件与 messageKey/args 约定；P057 给出搜索完成状态（穷尽/预算/取消）、失败证据、候选路线与替代尝试；P058–P062 提供量子、概率、成本序、预算事实，P063 只消费其值类型；P064 汇总 `Plan`；P074 引用证明码与步骤；P110/P116 只读解释键。
- 不读旧 `ProductionPlanner`/研究长文；语义以 C04 与 `03 §6.6` P01–P19 的缺料/替代/预算/概率分支为准。

## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/diag/
  package-info.java CauseClassifier.java ShortageProofBuilder.java DiagnosticCollector.java
  DiagnosticNode.java DiagnosticTree.java PlanExplanation.java DiagnosticText.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/ShortageProofTest.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/diag/{DiagnosticTreeTest,PlanExplanationTest}.java
```

**禁止**：改 `C04`/`api.*`/`P057–P062` 包；新增 `RTS-PLAN-*` 码；建 `automation.plan.diag`；写 `Plan`/任务/预留/世界；加 Gson/IO/日志实现。

## 4. 契约与类型（只读冻结，不另造别名）
```java
// 全部来自 C04 §4，本包只在 autocore.plan.diag 内使用
public record ShortageProof(ResourceKey resource, int required, int available, ShortageCause cause,
    List<RecipeId> routesConsidered, List<ResourceKey> alternatives, List<String> proofSteps) {}
public enum ShortageCause { NO_RECIPE, NO_MACHINE, MISSING_CAPABILITY, MISSING_CIRCUIT, MISSING_TOOL,
    MISSING_FUEL, ONLY_RECYCLE, DISABLED_BY_PIN, CYCLE, BATCH_QUANTUM }
public record PlanDiagnostic(String code, PlanSeverity severity, String messageKey,
    Map<String,Object> args, int stageIndex, String nodeKey) {}
public enum PlanSeverity { INFO, WARN, ERROR }
```

本包自有类型（`autocore.plan.diag`，非 API）：`CauseClassifier`（证据→cause/主码/优先级）、`ShortageProofBuilder`（缺口账+路线/替代+完整性校验）、`DiagnosticCollector`（去重/排序/级别）、`DiagnosticNode`/`DiagnosticTree`（诊断树）、`PlanExplanation`（解释键与 args 键常量）、`DiagnosticText`（messageKey 命名规范，不含文案）。

## 5. 实现规格
1. **触发**：仅当 P057/P062 明确给出 `EXHAUSTED`（搜索穷尽、无预算耗尽/取消/截断）时构造 `NO_SOLUTION` 的证明；`BUDGET`/`CANCELLED`/`TRUNCATED`/证据不全一律不产 `ShortageProof`，只产对应诊断（`016`/`017`），不得伪装缺料。
2. **缺口账**：`required`=按分配与整批量子 `Q` 取整后的净需求；`available`=分配后剩余已确认量（仅 `confirmedStock` + 已确认必得 `guaranteedOutputs` − 已分配）；概率/未来产出/未确认供给不计；`required > available` 才立项。
3. **根因优先级**：`CYCLE > ONLY_RECYCLE > DISABLED_BY_PIN > BATCH_QUANTUM > MISSING_FUEL > MISSING_TOOL > MISSING_CIRCUIT > MISSING_CAPABILITY > NO_MACHINE > NO_RECIPE`；同节点多证据取最高优先级，其次按稳定键。
4. **主诊断码**：`003`=无任何候选配方/路线且非原料分配缺口；`007`=有路线但投入在分配后不可得（含上游根因）；`004`=无站；`005`=能力/电路/槽位/功率不足；`008/009/010/011/012` 对应工具/燃料/量子/仅回收/钉选；`015`=共享端口冲突；`016`=未算完；`018`=过期；`001`=库存未知；`002`=不支持工艺。站缺口不得报 `007`。
5. **路线与替代**：`routesConsidered` 按 P061 成本序/tie-break 的尝试顺序去重保序；`alternatives` 为同槽已尝试的全部 `anyOf` 资源按 `canonical()` 排序；受限槽优先证据（先满足 `anyOf` 元素更少者）写入 `proofSteps`，不得把已正确分配给受限槽的资源报成缺口。
6. **proofSteps 规范**：稳定 token，格式 `alloc:<res>:<qty>`、`stock:<res>:<qty>`、`route:<recipeId>:<outcome>`、`alt:<res>:<outcome>`、`slot:<idx>:<chosen>`、`sum:<res>:<required>/<available>`；`<outcome>` ∈ `OK|MISSING|DISABLED|QUANTUM|CYCLE`；不含文案/本地化/墙钟/对象哈希。
7. **诊断树与解释**：节点 `nodeKey = <resource.canonical()>@<stageIndex>/<path>`，子节点为导致父失败的投入、替代与站点依据，子序按 `(code, resource.canonical(), recipeId, nodeKey)`；`PlanExplanation` 只含 `code/severity/messageKey/args/stageIndex/nodeKey`；`messageKey` 冻结为 `plan.shortage.<cause>`、`plan.diag.<code>`；`args` 键冻结为 `resource/required/available/cause/routes/alternatives/stepCount/budgetField/nodesVisited`。
8. **收集与排序**：`DiagnosticCollector` 以 `(code, stageIndex, nodeKey)` 去重并保留最高级别；输出按 `(severity DESC, code ASC, stageIndex ASC, nodeKey ASC)`；级别固定 `ERROR={001,002,003,004,005,006,007,008,009,010,011,012,015,016,018}`、`WARN={013,014}`。
9. **未算完说明**：`016` 带 `budgetField`（`maxDepth/maxNodes/maxMillis/maxStages/maxCandidatesPerNode/maxAlternativesPerIngredient` 之一）与 P062 的 `nodesVisited/elapsedMillis` 数值证据；不参与 `planHash`/阶段排序；不生成证明。
10. **确定性与完整性 fail-closed**：同证据输入两次构造的 `shortages` 顺序、`proofSteps`、诊断树与诊断列表必须逐字段相等（无 HashMap 迭代序/identity hash/墙钟/随机）；每条证明必含 `resource`、`required>available`、`cause`、至少 1 条 `proofStep`、路线/替代证据齐全；不完整时 `complete=false`，由 P057/P062 降级为 `BUDGET_EXHAUSTED`（`016`）或 `UNSUPPORTED`（`002`），P063 不输出半截证明。

## 6. 算法预置（短缺证明）
1. 输入：`SearchOutcome`（`EXHAUSTED|BUDGET|CANCELLED|TRUNCATED`）、按资源归并的失败节点（`required/available/stock/allocation/candidateRoutes/alternatives/routeOutcome`）、站点拒绝证据（`004/005/015`）、策略（`pins/allowRecycle/allowUnverifiedStation`）、预算使用量。
2. 对每个缺口资源建节点：先算净缺口（第 5.2 条）；`required <= available` 的节点不产出证明。
3. 逐候选路线按成本序评估：可产 → `route:...:OK` 并继续分配；被 pin 禁 → `DISABLED`；仅回收/循环 → `CYCLE`；整批量子不足 → `QUANTUM`；机器/工具/燃料/能力不足 → 对应根因；全部不可行 → 取最高优先级根因。
4. 替代槽：按 `anyOf` 元素数升序、再按 `canonical()` 遍历；先分配受限槽，再分配灵活槽；每个被尝试资源记入 `alternatives` 与 `alt:` 步骤；上游已分配资源不得写入缺口结论。
5. 当根因为 `NO_RECIPE` 且缺口资源是纯来料（无候选配方）→ 主码 `007`，证明资源保持顶层缺口资源；当目标/必需中间品无任何候选配方 → 主码 `003`。
6. 汇总路线、替代与分配步骤为 `proofSteps`（上限 `≤ 8 + maxAlternativesPerIngredient`，超出按稳定顺序截断并在 args 标 `truncatedSteps=true`，但不丢 `resource/cause/required/available`）；完整性校验通过才交付 `ShortageProof`，否则 `complete=false` 交还 P057/P062 降级，不进入 `shortages`。

## 7. 边界表（12 条，逐条测试）
| # | 场景 | 必须行为（错误码） |
|---:|---|---|
| 1 | 搜索穷尽、目标无任何候选配方 | `NO_SOLUTION` + `ShortageProof(cause=NO_RECIPE)`，主码 `003`；不编造路线/替代 |
| 2 | 有路线但原料在分配后不足 | 证明缺口资源与净需/可用；主码 `007`；路线与替代齐全；不报站点缺口 |
| 3 | 预算耗尽/超时/搜索截断 | 不产 `ShortageProof`；`016` 带预算字段/已用节点；主状态由 P062 报 `BUDGET_EXHAUSTED`，不称缺料 |
| 4 | 取消/代次过期 | 不产证明；`017`/`018`；无阶段、无缺料结论 |
| 5 | 机器缺级/炉温/超净/电路/功率/槽位 | 站缺口 `004/005`；证明/诊断不得写成 `007` 缺料；不选不满足条件的站 |
| 6 | 缺工具/缺燃料/燃料未建模 | 先规划替换/重做阶段，否则 `008/009`；不等到执行期；证明给出 required/available |
| 7 | 整批量子不足（需 4 仅 3） | `010`（`cause=BATCH_QUANTUM`）；零头不计入可用、不拆批、不按分数证明 |
| 8 | CORE 铜/锡、CASE 固定铜，库存铜 1 锡 1 | 先满足受限 CASE；CORE 用锡；WIRE 缺报 `007`、证明资源为 WIRE；不误报缺铜 |
| 9 | 仅回收/拆解/循环可到目标 | `011`（`ONLY_RECYCLE`/`CYCLE`）；不生成回收购物单；显式 pin 后仍不可行则 `NO_SOLUTION`+`012` |
| 10 | 概率主产物/概率 extras/未确认供给 | 概率与未来产出不计入 `available`；适用时 `013/014`；不得把概率产出当必得或把未确认当现货 |
| 11 | 共享端口仅相邻/共墙或冲突 | 仅显式 `PortTopology/SharedPortGroup` 有效；冲突 `015` 带端口证据；不凭相邻推断共享 |
| 12 | 同证据重复构造、缺失证据、证据被截断 | 重复输入 proof/树/诊断逐字段相等；证据不全或截断 → `complete=false`，不输出半截证明，由调用方降级 |
## 8. 施工步骤
1. 建 `autocore.plan.diag` 包与 `package-info`；按 C04 逐字段对齐 `ShortageProof/ShortageCause/PlanDiagnostic/PlanSeverity`（只读引用，不复制改形）。
2. 实现 `DiagnosticText`、`PlanExplanation`；再实现 `CauseClassifier`（优先级表+主码映射+证据校验）。
3. 实现 `ShortageProofBuilder`（缺口账、路线/替代、步骤、完整性校验）、`DiagnosticCollector`（去重/排序/级别）、`DiagnosticNode/DiagnosticTree`（稳定 `nodeKey` 与子序）。
4. 写 3 个纯测试类：`ShortageProofTest`（12 条边界 + 确定性）、`DiagnosticTreeTest`、`PlanExplanationTest`；固定证据夹具，断言码/顺序/字段/失败路径，不改既有测试。
5. 跑第 9 节命令；若 P057 证据字段不足，停工回执 `BLOCKED`（`NEED_CONTRACT_CHANGE`），不得自造替代字段或改 C04。

## 9. 验证命令
```powershell
.\gradlew.bat r2PureTest --tests "com.gtnhrts.rts.test.autocore.plan.ShortageProofTest" --tests "com.gtnhrts.rts.test.autocore.plan.diag.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 纯测试必须秒级、无 MC/Forge classpath；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。
- 完成后附命令、通过数/失败 0、缺口向量与边界序号对照；不写“实机通过”（本包无窗口/世界动作）。

## 10. GitHub 交付
- 分支 `pkg/P063-planner-diagnostics`；PR 标题 `[P063] 规划诊断：短缺证明、诊断树与解释`；标签 `r2` `wave-3` `priority-p1` `module-pure`；里程碑 `R2 W3`；Conventional Commits（如 `feat(r2-plan-diag): build verifiable shortage proofs`）；PR 列写集文件、契约对齐、边界 1–12、测试证据、未解决项；不自行合并、不改 CI/分支保护。

## 11. 红线与回执
- 只写第 3 节写集；不改 `api.*`/C04/C05/C01/构建/CI/旧代码/既有测试；不新增服务端/网络/团队/UI 文案；不读世界/任务/预留；不写未决项/备选方案/排期。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；契约偏差数（目标 0）；API 缺口写 `BLOCKED` + `NEED_CONTRACT_CHANGE` 并停手。
