# P127 · 神秘时代研究求解与任务 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_API_INTEGRATION/BLOCKED_MC_TEST_HARNESS · NEED_SHARED_CHANGE(P114/P033/P046/P127/P147, P009/P127, P016/build) · 已合入本地 `rewrite-v2` @ `20e1ea44`**（最终clean分支 `pkg/P127-thaum @ 92179346`，起始afc19c6a/代码e777afea；提交 `ec818111` feat/`b27271d0` test/`f708333f`+docs/ merges含b15456bf等；2026-12-26 08:27 总控复核合入；与P057同批 fresh ASCII镜像实际 `compileRtsAutoCoreJava compileRtsAddonsJava r2Check --no-daemon` BUILD SUCCESSFUL1m52s，**2207 PASSED/0 FAILED** = 纯1156（既有1148+P057 typed8；267套件bad0）+ r2Test1051（既有1020+P12731：ResearchDraftTest3/ResearchDriverTest7/ResearchModelTest4/ResearchPlanVerifierTest4/ResearchSolverTest9/ThaumResearchModuleTest4；全部bad0；P016 ArchUnit/双语24键/源规则全绿）；与年糕旧基2194一致无回归（差为已合P133等主线增量）。相对b15456bf/合并基线39路径=addons.research.thaum生产28（neutral只读ResearchPaper/ResearchDraft/ResearchRules/ResearchModel/ResearchSolver/ResearchPlanVerifier/ResearchDriver/ResearchUiModel/ThaumResearchModule等）+src/test含fixtures8文件31用例+en/zh research.thaum.lang各24键+交接；无API/P009/P029/P033/P046/P114/P107/P108/P026/P104/P113/build/CI/旧码/他包修改。实现：真实neutral模型（Paper/Nodes/Aspects/Compatible显式规则）纯值演算观察/应用move；确定性Steiner/连通/要素平衡规划，无凭空未拥有要素/不猜未确定节点；不证明则明确NO_PROOF/UNSOLVED/REPLAN；驱动逐tick/读取/确认/执行步后只读回读、换纸/节点变化/要素不足/未知界面停并重报告，不绕过界面/不写NBT/不改解锁表；UI仅neutral只读ResearchUiModel无页面注册；无MC/Forge/TC4导入/线程/墙钟/文件IO。**接受caveat**：①真实Thaumcraft/研究台界面/可见盘面读取/点击回执/要素/解锁表/实机全部未接，rtsAddons不可见rtsUi/P114/P046真实实现；ResearchBoardReader/InteractionPort/Confirmation等仅neutral注入fake，ResearchDriver/Module真实host装配未接，真实UI贡献/页面/输入/渲染与P114/P107/P147后继；②rtsPureTest classpath不含rtsAddons，生产真实测试全在r2Test31，无pure生产测试；如需pure需P016/build调整记NEED_SHARED_CHANGE；③仅neutral规则profile/可见状态，无真实TC4规则版本全覆盖；无实机/未打包/无独立reviewer仅总控复核；完整细则以原交接为准。
- 分支/worktree：`pkg/P127-thaum @ .agents/worktrees/P127-thaum`；执行者年糕（dsh-3）；2026-12-26 00:55 开工，01:15 交付候选；不自行 merge/push。
- 起始 `rewrite-v2@afc19c6a`（代码 `e777afea`，107包2089/0）；代码 `ec818111 feat(r2-research): add neutral thaum research model, solver and fail-closed driver` → 测试 `b27271d0 test(r2-research): cover thaum solver proof, readback, replay lock and drafts` → `f708333f` 初版交接 → merge 最新 `rewrite-v2@b15456bf`（含 P098/P092/P078/P128 等）于 `f8d16c29` → 本交接定稿 docs 提交；最终 HEAD 见回执。

## 精确写集（本次新增）

| 类别 | 新增路径 |
|---|---|
| 生产（28 文件） | `src/rtsAddons/java/com/gtnhrts/rts/addons/research/thaum/`：`package-info, ResearchIds, ResearchPos, ResearchNodeType, ResearchNode, ResearchLink, ResearchTarget, AspectCompatibility, AspectRecipe, ResearchRules, ResearchPaper, ResearchInterfaceState, ResearchObservation, ResearchReadResult, ResearchObservationSource, ResearchBudget, ResearchMove, ResearchPlanStatus, ResearchPlan, ResearchModel, ResearchPlanVerifier, ResearchSolver, ResearchInteractionPort, ResearchDriver, ThaumResearchModule, ResearchUiModel, ResearchDraft, ResearchDraftStore` |
| 测试（6 类 31 @Test + 2 夹具 = 8 文件） | `src/test/java/com/gtnhrts/rts/addons/research/thaum/`：`ResearchModelTest(4), ResearchPlanVerifierTest(4), ResearchSolverTest(9), ResearchDriverTest(7), ThaumResearchModuleTest(4), ResearchDraftTest(3)`；`ResearchFixtures, FakeResearchWorld` 无 `@Test` 辅助 |
| 双语（2×24 同键） | `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/research.thaum.lang`，键均 `rts.research.thaum.*`，UTF-8 无 BOM |
| 交接（1） | `docs/r2/progress/P127-thaum.md` |

**未改** API/C01–C09/P009/P023/P024/P026/P029/P033/P041/P042/P046/P104/P107/P108/P113/P114/P015/`build.gradle.kts`/dependencies.gradle/CI/旧 `com.gtnhrts.features.thaumcraft`/旧 UI/他包/共享 README/语言总表。无新依赖、新配置键、新 RTS 码、新命令 type、新 PageId；**没有新增或修改 `api.*`**。

## 依赖核查与缺口（不冒称 TC4 已接）

- `rtsAddons` 的 `compileClasspath` 实测（`gradle dependencies --configuration compileClasspath --offline`）只有 LogisticsPipes、BetterQuesting、GT5-Unofficial、ModularUI/2、GTNHLib、NEI/CCC/StructureLib/AE2/IC2 等，**无 Thaumcraft/TC4 直接依赖**；`rtsAddonsCompileClasspath` 为空配置（真正 classpath 由 `build.gradle.kts` `r2Module("rtsAddons", true, "rtsApi","rtsCore","rtsAutoCore","rtsArchCore")` 注入 MC + local outputs）。仓库唯一 TC4 代码是旧 `src/main/java/com/gtnhrts/features/thaumcraft` 的反射控制器（`Class.forName("thaumcraft...")`），不在 rtsAddons、不可引用为公开实现；本包绝不读/抄/反射/调用旧类。
- `rtsAddons` 不可见 `rtsUi`/`rtsAutomation` 的 P114/P046 生产类；故按总控指示采用**§3 内 neutral 模型 + 显式只读源/交互端口**，无 build/API/他包修改。真实 TC4 研究台读取（`GuiResearchTable`/`ResearchNoteData`/研究纸与可用要素）、真实 combine/place 的窗口点击映射、P033 `InteractionPort` 适配器、P046 指令执行适配器、P114 页面贡献/绘制、P009 持久化适配器**均未实现/未装配**。
- `ResearchObservationSource`：read-only 返回 `ResearchReadResult{Status,Observation,messageKey}`；`Status.READY` 必带持有正 `windowId` 的 `WindowIdentity`、paper、rules；其他状态无伪造 observation。`ResearchInteractionPort.apply(move,before)` 是唯一动作出口；`ActionStatus.APPLIED` 也只算回执，必须再做读回。**没有任何生产源码 import Minecraft/Thaumcraft/旧 features/服务/世界实现/文件/日志/反射/线程/墙钟/随机**（`rg` 扫描 0 命中）；只 import `com.gtnhrts.rts.api.interact.WindowIdentity`（P033 API 数据 record）和 JDK 集合。
- 真实缺失/未接一律 fail-closed：`ThaumResearchModule.DEFAULT_ENABLED=false`；`read(false,any)` 不调用源即返回 `Status.DISABLED`/`module.disabled`；enabled 但 source null/抛异常/返回 null 或非 READY → `Status.UNAVAILABLE`/`module.unavailable`；`driver(false,..)` 返回 `Optional.empty()` 不 new Driver、不触碰动作/存储。现有数据由外部 draft store 保留，本包不删除/不主动改团队、种子、服务端。

## 模型、规则依据与确定性求解器

- **模型（不可变 record，全部防御 copy/排序/校验）**：
  - `ResearchPos(q,r)` 仅可见纸格坐标（不是 BlockPos，不假设六边形邻接）。`ResearchLink(a,b)` 规范化 undirected 边；`AspectCompatibility(first,second)` 规范化对称兼容对；`AspectRecipe(result,first,second)` 规范化交换 ingredient，`result` 不得等于任一 ingredient。
  - `ResearchNode(pos,type,aspectId,used)`：`type∈{REQUIRED,PLACED,BLOCKED}`；REQUIRED/PLACED 必须有合法 aspect id；BLOCKED 必无 aspect 且 used=false、不可被替换/占用。`used` 仅为可见观测保留，不授予动作/不改变目标规则。`ResearchTarget(requiredPositions)` 精确列出目标，与所有 REQUIRED 节点位置必须集合相等，不隐式推目标；空目标=已连通（COMPLETE）。
  - `ResearchRules(profile,evidenceComplete,knownAspects,compatibility,recipes)`：从当前纸的**显式观测规则**而来，无任何内建 TC4 要素/合成表/邻接。仅支持 `SUPPORTED_PROFILE="thaum-neutral-connect-combine-v1"`；`evidenceComplete=false` 只给 `NO_PROOF`，不猜；`knownAspects` 即已观测解锁/可用要素知识集合。所有引用须属 known；无未知默认、无自动推断邻近。
  - `ResearchPaper(id,revision,rulesProfile,cells,links,nodes,aspects,target)`：全字段验证（唯一可见 cells、link 两端可见、node 在 cell 且不重复、REQUIRED 与 target 完全一致、BLOCKED 无 aspect、pool 仅正整数且按 key 有序）；`occupiedAspects()` 只读投影不包括 BLOCKED；集合/列表/Map 全不可修改。observation 的 `aspects` 是当前研究台可见可用要素余额。
  - `ResearchObservation(windowId,WindowIdentity,tick,state,paper,rules)`：READY 强制 windowId 非空、windowId>0、paper/rules 存在；非 READY 可缺 paper（缺失即不可求解）。`ResearchInterfaceState` READY/NO_WINDOW/WRONG_SCREEN/UI_BUSY/UNKNOWN_SCREEN。`ResearchReadResult` READY iff 有 observation；不可用必带 messageKey 且 observation=null。
  - `ResearchMove(kind,aspect,target,firstIngredient,secondIngredient,aspects)`：`COMBINE`（from two owned aspects to result；ingredients 归一化）或 `PLACE`（to visible empty cell）；`aspects` 是该动作的精确有符号余额 delta，COMBINE 为两 ingredient 各 -1、result +1（同名 ingredient 合 -2），PLACE 为 aspect -1；构造验证 delta，不可伪造 grants。
  - `ResearchBudget(maxExpansions,maxDepth,maxClicks,maxPlacedCells)` 全部 ≥0，`standard()=(2000,24,24,16)`；无墙钟，`maxExpansions` 是确定性“时间”上界。
  - `ResearchPlan(status,moves,proof,whyNot,budget,stats)`：仅 `COMPLETE`（空 moves+证明）与 `READY`（非空 moves+证明）可执行；`NO_PROOF/UNSUPPORTED/UNSOLVABLE/BUDGET_EXHAUSTED/CANCELLED` 强制 **moves=[]、proof=[]、非空 whyNot**；`Stats` expansions/exploredStates/maxDepthReached/clicks/placedNodes/combinedNodes 均≥0 且 clicks=placed+combined。预算耗尽/取消/证明失败绝不携带部分可执行步骤。
- **`ResearchModel.apply(before,move)`**：纯值演算（不触碰游戏/不 grant）；验证 READY、profile 匹配、paper/pool/board 所有 aspect ∈ known；COMBINE 必须在 rules.recipes 精确存在，先各消耗1（不足抛 IAE/无状态变化），再 result+1；PLACE 必须可见空 cell（非 fixed/blocked）且池≥1、aspect known，扣1并加 PLACED node。返回新 observation 同 window/rules/tick+1、paper revision+1、pool 新余额；输入 immutable 不变；revision/tick 溢出显式拒绝。
- **`ResearchPlanVerifier`**：独立重放。检查 observation READY/profile 支持/evidence complete/所有 aspect known；从原 obs 逐 move `ResearchModel.apply`，每步前若目标已达成还有额外 move 则 `goal.reached.before.end`；不合法 move 用索引报告 `move.i.illegal`；最终目标必须 connected；返回 placements/combinations/finalPoolTotal/finalObservation 或 violations（只稳定 token，不泄露异常文本）。COMPLETE 也须真实 connected，不信任声明。
  - **目标规则**：目标 REQUIRED 节点全部位于同一个通过可见 `ResearchLink` 边和显式 `rules.compatible(aspectA,aspectB)` 连接的已占用节点分量；没有隐含兼容（同 aspect 也必须规则显式声明），不把未知/不在 compatible 的节点判连通；BLOCKED/空 cell 不可作路径；修复后的固定节点永不删除/改写。
- **`ResearchSolver.solve(obs,budget[,BooleanSupplier cancelled])`**：确定性 uniform-cost 状态空间搜索：
  - 状态=(可见 paper 节点布局+余额)；初始节点来自 observation。合法 transition 仅候选 `COMBINE`（observed recipes，ingredients 余额足够）与 `PLACE`（visible empty cell × known aspect 且余额>0，按 cell 与 aspect 排序）。两类 transition 都消耗 1 总余额，故可达空间有限、无无限循环/无凭空生成；不假设规则外动作。
  - 最少操作：每步 cost=1，优先队列按 `(clicks, pathKey, stateKey)` 确定性顺序；同 state 只保留更低 cost 或同 cost 更小 pathKey；首个目标弹出即返回最优（未触发预算截断时 proof `minimal-within-allowed-actions`；触发截断后仍找到合法可验证方案则标 `bounded-by-budget`，不冒称全局最优）。`clicks` 等同总余额净消耗，因此优先最少点击/最少总要素消耗；固定节点保留不替换，但不支持按要素稀有度加权选择。多解时按稳定 path key 选一并以独立重放证明其合法，不宣称唯一解；没有证明才 NO_PROOF。
  - 预算 maxDepth/maxClicks/maxPlacedCells 任一截断或 maxExpansions 达界 → `BUDGET_EXHAUSTED`（why `budget.*`），moves=[]，**不等于 UNSOLVABLE**；只有未截断且 frontier 空才 `UNSOLVABLE`（why `search.exhausted`）。`BooleanSupplier` true 或抛异常→`CANCELLED`（无 move/无异常泄漏）。
  - 规则 profile 不支持/paper.rulesProfile 不一致/非 READY/unknown aspect → UNSUPPORTED；完整性不足→NO_PROOF；初始已连通→COMPLETE（无移动、无消耗）。READY 在返回前经 `ResearchPlanVerifier.verify` 自检，若内部校验失败 fail-closed 为 NO_PROOF/internal.verification。Proof 含 `balance.verified`、`goal.connected`、`cost.clicks`、`moves.combine/place`、规则 profile。

## 驱动、确认回读与存储

- **`ResearchDriver`**（单线程实例，无 static/线程/时钟/IO/日志）：
  - `prepare()` 读只读源；非 READY/异常 → STOPPED `SOURCE_UNAVAILABLE`（messageKey 取来源/通用 unavailable，未泄漏异常）；解算失败 → STOPPED 对应 reason、保留失败 plan 供 UI 但不含 moves；READY/COMPLETE 记录 plannedObservation 与剩余计划。
  - `step()`：先在动作前重新 read；若 paper/rules/window identity 与计划基线不一致 → **不调用 port**，丢弃旧计划、重读状态解算；新计划 READY 返回 `REPLAN_REQUIRED`（where new plan，executedMoves 从0）；新计划失败 STOPPED 对应 UNSUPPORTED/NO_PROOF/UNSOLVABLE/BUDGET；新计划 COMPLETE 返回 REPLAN_REQUIRED(state COMPLETE) 且不再动作。若当前 READY 基线一致：verifier 再验；取剩余第一 move，预测 `ResearchModel.apply(now,move)`，仅调用一次 `port.apply(move,now)`；**无论 port 回执如何都读回**（异常除外，异常直接停止不重读）。
  - 结果回读：port 抛异常→STOPPED `ACTION_EXCEPTION`、无异常文本；port null/APPLIED 之外（PENDING_ACK/REJECTED/UNAVAILABLE/PLAYER_TOOK_OVER/WINDOW_LOST/WRONG_SCREEN）→STOPPED `ACTION_NOT_APPLIED`（不当作成功）；readback 异常/非 READY→`READBACK_UNAVAILABLE`；APPLIED 但实际仍等于动作前→`READBACK_NO_CHANGE`；与预测不符→`READBACK_UNEXPECTED`。所有“已发出动作但未确认/不符”统一设 **replayLocked=true**：后续 `step()`/`prepare()` 只返回 STOPPED `REPLAY_HALTED`，不重读、不重发、不复用旧 plan；仅调用方人工核查后显式 `resetForManualReview()` 清锁并可重新 prepare，之后也重读实际状态重新求解，不自动继续旧步骤。**不在异常/不确定后自动重试**。回读精确等于预测（比较 paper/rules/window identity；忽略 tick）才 `executedMoves++`、去掉已执行 move；剩余空→COMPLETE（不再操作）；否则 STEP_APPLIED 返回剩余 READY 计划。`step()` 在 COMPLETE 后只返回上次 outcome，零额外读/动作。
  - `cancel()` 只在步骤间显式取消，置 STOPPED CANCELLED/plan=null，不发送补偿点击；无并发/线程中断（每步同步，动作中不可抢占，实际异步接入须外部分步/协作）。
  - 证据：每次 outcome 的 evidence 仅稳定 token（`plan.READY`, `step.1.PLACE`, `observation.changed`, `action.APPLIED`, `readback.unexpected`, `draft.save.failed` 等），上限128，无原始异常文本/隐藏节点/玩家/令牌；无真实日志输出。
  - **不自动解决真实 TC4**：没有 `InteractionPort`/P108 context 的实际 adapter，`ResearchInteractionPort` 只是 neutral 注入口；fake 操作仅证明规则/流程，不等于真实 TC4 点击、GUI 映射、联网同步或任务执行。
- **`ResearchDraft` / `ResearchDraftStore`**：仅 informational 的 READY/COMPLETE 计划进度检查点（scope/paperId/paperRevision/status/remainingMoves/executedMoves/messageKey）；构造校验 scope `[A-Za-z0-9_.:@-]{1,160}`、不可变 moves、READY 必须非空 moves、COMPLETE 空 moves；不包含 token/玩家/隐藏数据。`ResearchDriver(source,port,budget,draftStore,scope)` 可选注入；只在 READY/COMPLETE 状态由 `prepare`/确认后的 `step` 写入 store；`load` 从不自动驱动/重放（`resetForManualReview` 也不删旧数据）；store 异常被隔离成 evidence `draft.save.failed`，不抛、不阻断已验证计划、不伪造保存成功。**本包没有真实 P009 文件适配器/保存实现**；接口留给 P009/P014/P147，测试用内存 fake。模块禁用不创建 driver/不读 source/不触碰 store，已有 draft 保留。`ThaumResearchModule` 无状态 gate，`DEFAULT_ENABLED=false`。
- **`ResearchUiModel`**：neutral 只读 View 模型（titleKey/statusKey/reasonKey/available/executable/plannedSteps），将 plan 映射为 `rts.research.thaum.*` 文案键，敏感隐藏数据不出现；`plannedSteps` 仅 read-only 文本清单，无注册页面、无 P114 import/绘制/输入捕获/命令提交；真实 P114 页面贡献/状态呈现/NEI/输入未接（rtsAddons 不可见 rtsUi），记 `NEED_SHARED_CHANGE(P114/P127/P147)`。值得注意 `ResearchUiModel.view` 在 `REPLAN_REQUIRED` 显示新 plan 可执行标记，但实际执行仍需 `ResearchDriver.step()`，模型自身不动作。

## 边界表覆盖

1. 换纸/研究纸变化：DriverTest `changedObservationDiscardsOldPlan...`（旧计划不动作，fresh solve 后 REPLAN_REQUIRED；下一步仅用新计划）。
2. 要素不足/被消耗：`SolverTest.multiple...`/unavailable? `DriverTest.exhaustedBalanceOrUnknownScreen...`（外部耗尽余额→replan UNSOLVABLE、0 动作）；`ModelTest.applyRejects...`（不足不扣）；`SolverTest.unsolvable...`（不造要素）。
3. 规则未知/版本不符：`SolverTest.unknownVersion...`（unknown profile→UNSUPPORTED；unknown aspect→UNSUPPORTED；incomplete→NO_PROOF；paper profile mismatch）。`Model.apply` 也拒绝未知 recipe/aspect。
4. 多解/无证明：`solver` 独立 verifier 验证后返回证明，不猜；多解按 pathKey 稳定选一，非唯一时不自称唯一。`incomplete evidence`→NO_PROOF 无 moves；预算截断→BUDGET_EXHAUSTED 无 moves。
5. 点击后纸未变/读回不符：DriverTest `appliedButNoChangeOrUnexpectedReadback...`（两种均 STOPPED、replayLocked、0 次重发）；`bridgeExceptionAndLostReadback...`（APPLIED 后读失败也不当作成功、不重放，人工 reset 后按实际重读）。
6. 玩家接管/Esc：DriverTest `playerTakeoverStopsUnconfirmedActionLocksReplay...`（PLAYER_TOOK_OVER 不应用，锁住重放；manual reset 才重试）。真实键盘 Esc/焦点接入未实机，由 P114/P107/P147。
7. 窗口错/关闭：`cancelUnavailable...`（WRONG_SCREEN read => STOPPED，无动作）；`exhaustedBalanceOrUnknownScreen...`（计划准备好后 pre-step source WRONG_SCREEN→STOPPED，0 动作，无锁只有未发动作才不锁）；port WINDOW_LOST 属非 APPLIED 同样 ACTION_NOT_APPLIED；未做真实窗。
8. 预算耗尽：`SolverTest.budgetExhaustion...`（四类 budget 原因、moves=[]、非 UNSOLVABLE）；`DriverTest.cancelUnavailable...`（预算失败 STOPPED 且 0 动作）。
9. 缺 TC4/版本不符：`ThaumResearchModuleTest.moduleDefaultsOff...`（disabled/UNAVAILABLE、null/抛异常不冒泡、driver 空）；无任何 TC4 运行时/import；真实缺 TC4 的宿主检测未做。
10. 研究完成：`DriverTest.confirmsEachStep...`（2 次后 COMPLETE、零后续动作/读）；`SolverTest.alreadyConnected`（无移动无消耗）；verifier COMPLETE 必须真实 connected。
11. 重登/崩溃：`ResearchDraftTest.checkpoints...`（stale store draft 不自动 load/execute，只重读新状态）；`DriverTest` manual reset 后重读；无真实磁盘/P009 崩溃恢复，留 adapter。
12. 自动化/UI 冲突：neutral `ResearchPort` 由 fake 模拟 PLAYER_TOOK_OVER 时立即停/让出、不抢第二次；无真实输入所有权/P114 UI 仲裁/NEI 未接；不新增自动并发/键盘监听。

## 验证（实际命令/读数）

- 镜像 `%TEMP%\gtnhrts-p087-ascii`（全量复制本 worktree `src`）；`JAVA_HOME=C:\Program Files\Java\jdk-25.0.1`; `GRADLE_USER_HOME=%TEMP%\gtnhrts-gradle-home-clean`。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.research.thaum.*" --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL**；最终新增 depletion/unknown-screen 断言后 targeted BUILD SUCCESSFUL in 21s，31/31（6类：Model4、PlanVerifier4、Solver9、Driver7、Module4、Draft3）。
- 合起始主线的首次整树（31个 test 前的30测试）：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → BUILD SUCCESSFUL in 55s；`rtsPureTest` 纯 **1128/0（261套件）**，`r2Test` **991/0（223类）**=**2119/0**；P127 六类当时30全绿；P016 ArchUnit/语言/源规则全绿（新增研究包/双语24键被包含）。
- **最终合并最新主线 `rewrite-v2@b15456bf` 后（clean 代码 HEAD `f8d16c29`，本交接更新 docs 提交前）整树**：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m 48s**；`rtsPureTest` **1147/0**（265 套件），`r2Test` **1047/0**（234 类）= **合计 2194/0 PASSED**；P127 XML 实际六类 **31/31** 全绿（Draft3/Driver7/Model4/PlanVerifier4/Solver9/Module4），P016 ArchUnit/双语所有权/源规则全绿；相对 `b15456bf` 本包当时 39 新增路径全 A +2692/-0（28生产+8测试+2 lang+1交接；本交接定稿 docs 提交后最终见回执）。与自验合并前 2119/0（纯1128+r2Test991）相比新增主线 P128 等测试与 P127 最后1回归，无本包回归。
- **无 `src/rtsPureTest/.../thaum` 新增**：当前 `rtsPureTest.classpath` 只含 `rtsApi/rtsCore/rtsAutoCore/rtsArchCore/rtsUiCore/rtsUiKit`，不含 rtsAddons；不伪调生产类写“假纯测”，真实行为全在 `src/test` 的 r2Test（headless、无 Minecraft 类型）。若要求纯JVM单独classpath需 P016/build 调整，记 `NEED_SHARED_CHANGE(P016/P127)`。

## 未解决/后继（诚实 caveat，不冒称）

- **真实 TC4 完全未接**：无真实研究台观察器/窗口绑定、无 combine/place 的 `InteractionPort` 点击映射/无 `ResearchInteractionPort` 实现、无 `GuiResearchTable/ResearchNoteData/ResearchManager` 读取（禁止反射/旧控制器），无 TC4 版本检测/实机/打包；真实 TC4 的六边形坐标、aspect 合成/连接表的观测适配器必须由后续 P147/专用 TC4 模块提供。当前 solver 仅证明 neutral 规则 (`thaum-neutral-connect-combine-v1`) 下的计划，不声称可直接求解真实 TC4 或任何未观测版本。
- **P114/P046/P033 真实宿主**：无页面注册/绘制/语言加载/输入/NEI；`ResearchUiModel` 仅数据；无真实统一窗口动作，port adapter 待接；无异常 UI 自动让出/焦点仲裁。
- **P009**：`ResearchDraftStore` 仅端口+driver 写入语义，无真实 DATA store/文件/scope映射；测试内存 fake；重登/崩溃恢复未实机；`load` 不自动执行旧草稿。
- **算法范围**：我们只支持观察到的规则 profile/完整 evidence；规则不全→NO_PROOF，版本不支持→UNSUPPORTED；最小化按总操作/总余额单位（无 rare aspect 权重，保留固定节点但非多目标权重优化）；无“绝对唯一解”证书，多解用稳定 tie-break + 重放证明；预算 expansion 是确定性上界，不是墙钟；超预算不返回部分步骤；未验证真实 TC4 规则一致性。
- **依赖检查结论**：无 `build.gradle/dependencies.gradle` 修改；rtsAddons无TC4类；不绕过/不借 GT5 反射；这也意味着 P127 的最小完整可验范围是 neutral 模型+求解+driver+view+gates（可验收§3内代码/测试），真实游戏任务交后继装配。
