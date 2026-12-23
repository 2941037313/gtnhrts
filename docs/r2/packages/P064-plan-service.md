# P064 · 计划服务：预览、提交复算与手选状态

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P064 / plan-service |
| 模块 | `rtsAutoCore`（纯会话/复算/校验）+ `rtsAutomation`（快照装配与服务适配）；不新增 `rtsApi` 类型 |
| 重要度 / 波次 / 并行组 | P0 / W3 / W3-F |
| 前置包 | P026（事件/视图）、P057（求解）、P062（预算/取消/提交前重放）、P063（诊断） |
| 后继影响 | P065（入口触发）、P073/P078（消费 READY 计划）、P110/P116（预览/手选/提交 UI） |
| 写集 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/service/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/plan/**`；测试见 §3 |
| 完成后仓库状态 | `PlanService` 四方法可用；预览只读、提交必复算、过期/取消/手选状态正确；迟到结果不落地、不泄漏预留 |
## 1. 目的与四层边界
**做什么**：实现 C04 `PlanService` 的会话编排：`preview` 只读求解、`submit` 以最新 `PlanRequest` 必复算并产出新 `PlanId`（`previewOf=previewId`）、`status` 查询/过期判定、`cancel` 协作取消；维护 `REQUESTED→PLANNING→READY|NO_SOLUTION|BUDGET_EXHAUSTED|CANCELLED|UNSUPPORTED|WAITING_FOR_SELECTION` 与 `READY→STALE`；承载手选（`MANUAL_TREE`+`pins`）与策略/计划版本（`inputHash/policyHash/planHash`）。
**不做什么**：不实现求解/成本/预算/证明（P057–P063）；不建预留、收据、订单或任务；不写世界/库存/队列；不持久化 `Plan`/阶段/站点；不读 GUI/任务/预留；不做 UI 文案/图标。
| 层 | 本包职责 | 禁止 |
|---|---|---|
| API 契约 | 实现 C04 `api.plan.PlanService`；只读 `PlanRequest/Plan/PlanStatus/PlanPolicy/PlanBudget/PlanId/PlanDiagnostic` 与 C02/C03 `ResourceKey/Observation/Station/PortTopology` | 改/增 `api.*`、`PlanService` 签名、C04 字段/枚举/错误码；把会话实现写进 API |
| 纯实现 | `autocore.plan.service.*`：会话状态机、提交复算与差异、过期/取消/手选、哈希规范化、迟到丢弃、并发安全；纯 JDK | MC/Forge/Gson/旧代码；IO/网络/墙钟选路；建预留/写世界；静默吞异常 |
| MC 适配 | `automation.plan.*`：从最新快照只读装配 `PlanRequest`（`confirmedStock`、`catalog`、`stations`、`topology`、策略/预算）、暴露 `PlanService`、转发 P026 事件与 P010 诊断 | 从 GUI/任务/预留读数据；猜库存/站点/能力；开窗/点击/写世界；另写一套状态机 |
| 测试 | 纯：会话/复算/过期/取消/手选/哈希；R2：`PlanServiceContractTest`（C04 §8 冻结名），假快照/假时钟/假求解器 | 真 GUI/真机器冒充实机；依赖墙钟/随机/HashMap 序；改既有断言 |
## 2. 上下文
- 契约：`contracts/C04` §4（`PlanService`、状态机、预览/提交/过期/取消、预算、确定性）、§5（P064 接缝）、§6（`RTS-PLAN-xxx`）、§7 第 13–18 条、§8；`contracts/C05`（只消费 READY 且代次匹配的 `Plan`；预留由提交复算后建立、失败不重放）；`contracts/C01`（迟到结果按 id/代次丢弃，不自动重放）。
- 接缝：P026 状态事件/视图；P057 提供求解与 `Plan` 值；P062 提供预算/取消/提交前重放语义；P063 提供 `ShortageProof/PlanDiagnostic`；P065/P073/P078 只消费 READY；P110/P116 只读 `Plan` 与状态，不写服务。
- 不读旧计划器/研究长文；语义以 C04 与 `03 §6.6` P16–P19（预算/取消/确定性）、P17（预览后变化再提交）为准。
## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/plan/service/
  package-info.java PlanServiceEngine.java PlanSession.java PlanSessionStore.java
  PlanValidation.java PlanDiff.java PlanHashCanonicalizer.java PlanRevisionGuard.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/plan/
  package-info.java PlanServiceAdapter.java PlanRequestFactory.java PlanSnapshotSource.java
  PlanEventPublisher.java PlanServiceRegistration.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/plan/service/
  PlanSessionStateTest.java PlanSubmitRecomputeTest.java PlanHashDeterminismTest.java
src/test/java/com/gtnhrts/rts/automation/plan/PlanServiceContractTest.java
```
**禁止**：改 C04/C05/C01/`api.*`/P057–P063 包；建 `automation.plan` 之外的适配；新增持久化/预留/任务/网络码；写 Gson 到纯包；加 UI 文案；建 `PlanPreview/PlanCommit/PlanInvalidation` 等旧草稿类型。
## 4. 契约与类型（只读冻结，不另造别名）
```java
// C04 §4 冻结签名；P064 实现，不新增 API
public interface PlanService {
    Plan preview(PlanRequest request);
    Plan submit(PlanRequest latestRequest, PlanId previewId);
    PlanStatus status(PlanId id);
    void cancel(PlanId id);
}
// Plan 字段：id, generation, worldRevision, status, goal, inputHash, policyHash, planHash,
// previewOf(预览为 null；提交=previewId), stages, edges, baseResourcesUsed, shortages,
// diagnostics, nodesVisited, elapsedMillis
```
- 本包自有类型（非 API）：`PlanServiceEngine`（四方法编排）、`PlanSession`（`planId/requestId/generation/worldRevision/inputHash/policyHash/status/previewOf/consumed/plan`）、`PlanSessionStore`（内存索引+CAS/互斥）、`PlanValidation`（输入/结果与状态合法性）、`PlanDiff`（路线/数量签名差异→`006`）、`PlanHashCanonicalizer`（`inputHash/policyHash/planHash`）、`PlanRevisionGuard`（当前 revision 提供者）；适配层：`PlanRequestFactory`、`PlanSnapshotSource`、`PlanEventPublisher`、`PlanServiceRegistration`。
- 错误码只用 C04：`001 STOCK_UNKNOWN`、`002 UNSUPPORTED_RECIPE`、`006 STALE_PREVIEW`、`013/014`（透传）、`016 BUDGET_EXHAUSTED`、`017 CANCELLED`、`018 STALE_PLAN`；不新增码、不改语义。
## 5. 实现规格
1. **输入唯一**：只读 `PlanRequest`；适配层每次从最新快照装配：`Observation` 整体 `UNKNOWN` 或 `confirmedStock` 快照未知 → `UNSUPPORTED`（`001`），缺失键按已确认 0 仅在快照 `Confidence` 已知时成立；不读世界/GUI/任务/预留，不把未确认 `SupplyClaim`、计划内未来产出、概率产出当现货。
2. **预览只读**：`preview` 不写世界/库存/队列/预留、不持久化 `Plan`/站点；返回 `Plan(previewOf=null)` 并登记内存会话；同请求两次预览 `planHash` 相同、`PlanId` 不同；`PlanId` 永不复用且不参与哈希。
3. **会话与迟到结果**：会话仅内存；结果写回前校验 `requestId/generation` 匹配、会话未取消/未过期，否则丢弃并记诊断（`018`），不覆盖新会话；`Plan` 不落盘，重载后旧 `PlanId` 一律未知。
4. **提交必复算**：`submit(latestRequest, previewId)` 顺序：校验 `previewId` 存在、未消费、未取消 → 校验 `latestRequest` 快照不旧于预览（`generation/worldRevision` 回退 → `STALE` `018`）→ 校验 observation/库存（未知 → `UNSUPPORTED` `001`）→ 以 `latestRequest` 全量重跑 P057–P063（新 `PlanId`、`previewOf=previewId`，绝不复用预览阶段/数量）→ 差异比较（`006`）→ 状态判定（§6.2）→ CAS 消费预览并登记新会话；失败/STALE 同样消费预览，不重放、不二次 READY。
5. **差异与 `006`**：路线签名=`(recipeId,batches)` 序列 + 每阶段 `consumed/guaranteedOutputs/chancedOutputs/requiredPorts/tools`；数量签名=阶段批数与各资源量；预览为 READY 且复算 READY 时任一不同 → `006`（args 标 `changed=route|quantity`）；预览非 READY 而复算 READY → `006`（`changed=routes`）；`006` 不改变复算得到的阶段/数量。
6. **过期与状态**：`READY` 后 `PlanRevisionGuard.current()` 的 `generation/worldRevision` 与计划不一致 → `status(id)=STALE` 并标会话 `STALE`（`018`），旧阶段/旧数量不得执行、不得返回旧 `stages`；`status` 对未知 `PlanId` 返回 `STALE`；无墙钟 TTL，过期只看 `generation/worldRevision`/取消/提交复算；`elapsedMillis/nodesVisited` 仅证据，不参与选路/哈希。
7. **取消**：`cancel` 对 `REQUESTED/PLANNING/READY/WAITING_FOR_SELECTION` 置 `CANCELLED`（`017`）；对终态幂等；在途求解经协作取消或迟到结果被丢弃；`cancel` 不写世界、不释放 C05 已建预留/收据、不重复取消；取消后不可再提交该预览。
8. **手选**：`PlanMode.MANUAL_TREE` 且无 pin 或 P057 报“仍需选择” → `WAITING_FOR_SELECTION`（`stages` 空、`shortages` 空、不产缺料、不偷选默认配方）；玩家经 `PlanPolicy.pins` 钉选后以新请求重新 `preview`；pin 不可行 → `NO_SOLUTION`+`012`+证明（P057–P063）；P064 不新增候选 API、不替 P057 枚举配方。
9. **哈希与版本**：`inputHash` 覆盖 goal、`generation/worldRevision`、`confirmedStock`、catalog id/revision、stations、topology revision/ports、budget；`policyHash` 覆盖 mode、pins、`allowRecycle/allowChancedTarget/allowUnverifiedStation`、costOrder、tieBreakVersion；`planHash` 覆盖 status、goal、stages、edges、baseResourcesUsed、shortages；规范化按 C04 冻结字段序、map 按 `ResourceKey.canonical()` 排序、set 排序、数字十进制、字符串长度前缀、版本前缀 `r2plan-v1` + SHA-256 hex；`PlanId/requestId/elapsedMillis/nodesVisited` 不入哈希；策略变化必改 `policyHash` 并按最新策略复算，同输入/策略/预算必同 `planHash` 与阶段顺序。
10. **状态与诊断合法组合**：仅 `READY` 有 `stages`；`shortages` 仅 `NO_SOLUTION` 可有；`BUDGET_EXHAUSTED`/`CANCELLED`/`STALE`/`UNSUPPORTED`/`WAITING_FOR_SELECTION` 一律空 `stages`（STALE 亦空 `shortages`）；`PlanDiagnostic` 只带冻结 `code/severity/messageKey/args/stageIndex/nodeKey`；`submit` 的 STALE 保留根因诊断但不产 `shortages`。
11. **预留与执行交接**：`submit` 只返回 READY 计划；不建预留/收据/订单；执行方（C05/P073/P078）须在交执行前确认 `status(id)==READY` 且 `generation/worldRevision` 仍匹配、预算未超时；不满足一律不得执行、不得回放旧预览；C05 预留建立失败不回滚已发生的世界动作，也不重放提交。
12. **并发与失败关闭**：会话表按 `PlanId` 互斥 + CAS 更新；`preview/submit` 可在后台线程调用；无共享可变计划状态；求解异常/结果自相矛盾（如非 READY 带 stages、READY 缺 stages、revision 不匹配、`elapsedMillis>maxMillis`）→ 不返回 READY，按 `BUDGET_EXHAUSTED`/`STALE`（`016/018`）fail closed，不半写会话、不泄漏预留。
## 6. 算法预置（预览 / 提交 / 过期）
1. **预览**：校验请求（observation/库存/预算/策略/defaults）→ 分配新 `PlanId` 并建会话（`REQUESTED→PLANNING`）→ 调 P057–P063（预算/取消透传）→ 校验结果（status 与 stages/shortages 合法、generation/worldRevision 回显一致、`planHash` 可复算）→ 写会话（`READY|NO_SOLUTION|BUDGET_EXHAUSTED|UNSUPPORTED|WAITING_FOR_SELECTION|CANCELLED`）→ 返回 `Plan`（`previewOf=null`）。
2. **提交判定表**：`previewId` 不存在/已消费/已取消 → `STALE(018)`；`latestRequest` 旧于预览 → `STALE(018)`；observation/库存未知 → `UNSUPPORTED(001)`；复算结果为 READY 且 revision 与 `latestRequest` 一致且预算未超时 → `READY`（新 `PlanId`、`previewOf=previewId`，差异记 `006`）；复算 READY 但 guard 已前进 → `STALE(018)`；复算为 `NO_SOLUTION/BUDGET_EXHAUSTED/UNSUPPORTED/WAITING_FOR_SELECTION` → 提交路径一律 `STALE(018)`（stages/shortages 空，保留根因诊断）。
3. **过期判定**：`status(id)`：未知 id → `STALE`；会话 `READY` 且 `guard.current() != (generation,worldRevision)` → 置 `STALE` 并记 `018`；`CANCELLED/STALE` 保持；其余返回原状态；不自动重算（重算只能走新 `preview/submit`）。
4. **差异判定**：对预览与复算的路线签名、数量签名做规范化比较；仅两者均 READY 或预览非 READY→复算 READY 时记 `006`；`006` 仅在诊断/args 出现，不改阶段/数量/`planHash`（`planHash` 只由复算结果决定）。
5. **哈希规范**：按 §5.9 字段序与排序构造 canonical 字符串；空集合/空 map 用固定哨兵；同一 canonical 输入必得同一 64 位小写 hex；`inputHash/policyHash` 在求解前后一致校验，漂移则 `STALE`。
6. **取消/迟到**：REQUESTED/PLANNING 取消后，求解返回时 CAS 失败 → 丢弃；`READY` 取消后 `status=CANCELLED`，任何后续使用按不可执行；`submit` 与 `cancel` 竞争以 CAS 先后为准，败者不产生第二次状态迁移。
## 7. 边界表（12 条，逐条测试）
| # | 场景 | 必须行为（错误码） |
|---:|---|---|
| 1 | 两次 `preview` 同请求 | 只读、不建预留/不写世界；`PlanId` 不同、`planHash` 相同；同阶段顺序 |
| 2 | 预览后库存/站点/端口/策略变化再 `submit` | 以 `latestRequest` 必复算、新 `PlanId`、`previewOf=previewId`；路线/数量变记 `006`；不复用预览阶段/旧数量 |
| 3 | 预览后复算不可执行（无解/预算/不支持/需选择） | 返回 `STALE`（`018`），`stages/shortages` 空；不返回旧 READY、不建预留 |
| 4 | 同预览二次 `submit`/未知 `previewId`/已消费 | `STALE`（`018`）；不产生第二个 READY、不重复建立预留；失败不重放 |
| 5 | 求解中/READY 时 `cancel` | 求解中 → `CANCELLED`（`017`），迟到结果丢弃；READY 取消 → `CANCELLED` 不可执行；幂等；不写世界/不动 C05 预留 |
| 6 | READY 后 `generation/worldRevision` 变化 | `status` 返回 `STALE`（`018`）；旧 stages 不可执行；不自动改阶段/数量，只能重新预览/提交 |
| 7 | observation `UNKNOWN`/库存快照不完整 | `UNSUPPORTED`（`001`）；不填 0、不产 `shortages`、不执行 |
| 8 | 预算耗尽/超时/搜索截断 | `BUDGET_EXHAUSTED`（`016`）；`stages/shortages` 空、显示“未算完”；不当缺料、不执行 |
| 9 | `MANUAL_TREE` 无 pin | `WAITING_FOR_SELECTION`：`stages` 空、`shortages` 空、不偷选默认；玩家钉选后重新 `preview` 可 READY；pin 不可行 → `NO_SOLUTION`+`012`+证明 |
| 10 | 策略变化（mode/pins/allow*/costOrder/tieBreakVersion） | `policyHash` 变化、按最新策略复算；不复用旧策略结论；同请求同策略仍同 `planHash`/tie-break；无市场价/随机 |
| 11 | 未知 `PlanId` 的 `status/cancel`、迟到旧代次结果 | `status=STALE`、`cancel` 无副作用；迟到结果按 `requestId/generation` 丢弃（`018`），不覆盖新会话 |
| 12 | 求解结果自相矛盾或超出预算 | 不返回 READY：按 `BUDGET_EXHAUSTED`/`STALE`（`016/018`）fail closed；会话不半写、不泄漏预留 |
## 8. 施工步骤
1. 建 `autocore.plan.service` 包与 `package-info`；按 C04 对齐 `PlanService` 签名与 `Plan/PlanStatus` 字段（只读引用）。
2. 实现 `PlanValidation`、`PlanHashCanonicalizer`、`PlanDiff`、`PlanRevisionGuard`；再实现 `PlanSession/PlanSessionStore`（CAS/互斥）与 `PlanServiceEngine` 四方法。
3. 在 `automation.plan` 建 `PlanSnapshotSource`/`PlanRequestFactory`（只读最新快照；未知即 `001`）、`PlanServiceAdapter`、`PlanEventPublisher`、`PlanServiceRegistration`；不直接读 GUI/任务/预留。
4. 写纯测试（会话状态、提交复算、哈希确定性、过期/取消/手选/迟到）与 R2 `PlanServiceContractTest`（假快照/假时钟/注入假求解器）；逐条映射 §7。
5. 跑 §9 命令；若 P057/P062 未按 C04 提供提交前重放/取消语义，停工回执 `BLOCKED`（`NEED_CONTRACT_CHANGE`），不另造 API 或改 C04。
## 9. 验证命令
```powershell
.\gradlew.bat r2PureTest --tests "com.gtnhrts.rts.test.autocore.plan.service.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.plan.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 纯测试秒级、无 MC/Forge classpath；R2 用假快照/假时钟，不启客户端、不打开真实窗口/容器；若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。
- 证据：命令、通过数/失败 0、§7 逐条与 C04 §7 第 13–18 条对照；真实配方/机器读取/Observation 源归 P051–P055、P029，不由本包冒充实机。
## 10. GitHub 交付
- 分支 `pkg/P064-plan-service`；PR 标题 `[P064] 计划服务：预览、提交复算与手选状态`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；Conventional Commits（如 `feat(r2-plan-service): add submit recompute and staleness`）；PR 列写集、契约对齐、边界 1–12、测试证据、未解决项；不自行合并、不改 CI/分支保护。
## 11. 红线与回执
- 只写 §3 写集；不改 `api.*`/C04/C05/C01/构建/CI/旧代码/既有测试；不新增服务端/网络/团队/持久化；`submit` 不建预留、不写世界；不写未决项/备选方案/排期；未覆盖行为 fail closed 并出 `RTS-PLAN-xxx`。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；契约偏差数（目标 0）；API 缺口写 `BLOCKED` + `NEED_CONTRACT_CHANGE` 并停手。
