# P129 · 任务书检测、提交、复选框与任务 — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS / EXTERNAL_INTEGRATION_PENDING · NEED_SHARED_CHANGE(BetterQuesting adapter + rtsPureTest classpath)**（neutral 任务书读模型/检测/计划/确认提交/复选框/奖励隔离完整实现；真实生产 14 r2Test + 2 pure 独立 oracle 全绿；真实 BQ/任务/仓储/交互/UI 未接，未实机）
- 分支/worktree：`pkg/P129-quest` @ `.agents/worktrees/P129-quest`；从本地最新可见 `rewrite-v2@97f40b03` 新建；开工 **2026-12-26 14:13:56 +08:00**；终验前 merge 最新主线 `ca75f28b`→**`5b93f664`**；执行者糖包（dsh-z122b）；未 push/未自行合入主线。
- 提交：**`c33d735b feat(r2-quest): add read-only quest views and confirmed submission plans`**（21 Java生产 + 2 lang=23 文件）；**`8e8cae4d test(r2-quest): cover detection, confirmation, readback and reward isolation`**（1 rtsPureTest +1 src/test=2 文件）；**`5b93f664`** merge最新主线；本 docs 后续提交。相对终验代码基线 `ca75f28b` **25交付文件**（21生产+1 pure+1 r2Test+2 lang）+ docs=26路径全新增仅本包；无 API/P004/P015/P018/P021/P029/P043/P046/P009/build/CI/旧码/他包修改。
- 生产 21 文件（`src/rtsAddons/java/com/gtnhrts/rts/addons/quest/**`）：`package-info, QuestAvailability, QuestTaskState, QuestCheck, QuestRequirement, QuestReward, QuestCheckbox, QuestTaskView, QuestChapter, QuestBookView, QuestText, QuestBackend, QuestActionReceipt, QuestActionPort, QuestConfirmation, QuestDetection, QuestSubmissionPlan, QuestSubmissionReceipt, QuestCheckboxReceipt, QuestRewardReceipt, QuestService`。
- 测试：`src/test/java/com/gtnhrts/rts/addons/quest/QuestServiceTest.java` **1类14@** 真实生产行为（纯 JDK 无 MC）；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/quest/QuestPureContractTest.java` **1类2@** 独立算术 oracle（不 import rtsAddons，不冒充生产覆盖）；`en_US/zh_CN quest.lang` 各 **27键/28行**同键集，全部 `rts.quest.*` ownership。
- 读入：P129全文+C01/C02/C03/C07/C09；实际 `rtsApi` storage/interact/core 类型、旧 `src/main/java/com/gtnhrts/ai/BetterQuestingTools.java` 仅作为“BQ公开API不在rtsAddons类路径”的对照，不引用/不复制旧代码；检查 `build.gradle.kts`：rtsAddons只依赖 rtsApi/rtsCore/rtsAutoCore/rtsArchCore，**不依赖rtsUi/rtsAutomation，也无BQ库/compileOnly BQ**；仓库无BQ lib/jar文件；因此不反射BQ内部、不读BQ数据文件、不调用 main 旧包装类。

## 实现

### 只读视图/身份

- `QuestAvailability {AVAILABLE,UNAVAILABLE,UNSUPPORTED}`；`QuestTaskState {LOCKED,IN_PROGRESS,NEEDS_SUBMISSION,READY_TO_CLAIM,COMPLETED,REWARDED,UNKNOWN}`。
- `QuestCheck(type,done,detail)`只读检测明细，不当作提交凭据；`QuestRequirement(kind∈ITEM/FLUID,key,required≥0)`；`QuestReward(rewardId,titleKey,kind,key,amount≥0,available,claimed)`只能来自源，claimed&&!available构造拒绝，仅展示/显式领取，不计入库存直到读回confirmed；`QuestCheckbox(checkboxId,labelKey,checked,editable)`源给出当前状态/是否可编辑。
- `QuestTaskView(id,chapterId,title,state,checks,requirements,rewards,checkboxes)`不可变；按 task **ID唯一**定位，不按标题猜；`detectSatisfied()`仅state READY_TO_CLAIM/COMPLETED/REWARDED。`QuestChapter(id,title,taskIds)`；`QuestBookView(availability,revision,chapters,tasks)`校验chapter/task IDs唯一及chapter引用吻合，`byId()`按ID，`taskCandidates(title)`可返回多个同名候选但服务从不按title取任务；`unavailable(availability,revision)`空占位。
- `QuestBackend` neutral只读端口：`availability()`、`readBook():Optional<QuestBookView>`、`available(taskId,resourceKey,kind):long`、`sources(taskId,resourceKey,kind):List<String>`。真实实现必须把BQ当前玩家**客户端可见/已同步**的章节/任务/检测/复选框/奖励与P043/仓储当前数量/来源标签映射进来；不得读隐藏/服务器私有数据，不写进度/文件/数据库。本包无真实BQ实现，见caveat。
- `QuestDetection(taskId,status{SATISFIED,NEEDS_SUBMISSION,UNDETECTABLE,NOT_FOUND,UNAVAILABLE,UNSUPPORTED},availability,revision,task,checks,detailKey)`只读检测；state控制：READY_TO_CLAIM/COMPLETED/REWARDED→SATISFIED；UNKNOWN→UNDETECTABLE；其余→NEEDS_SUBMISSION；book缺失→UNAVAILABLE/NOT_FOUND；availability不支持/缺→UNSUPPORTED/UNAVAILABLE。不消耗材料、不提交、不领奖；checks.done不作为提交成功证据。

### 提交预览（零副作用、全有或全无）

- `QuestSubmissionPlan(requestId,taskId,availability,taskState,revision,consumption,affordable,alreadySatisfied,canExecute,irreversible,reasonKey)`；`Consumption(kind,key,required,available,consume,remainingAfter,missing,sources)`不可变，sources为源提供的不透明来源标签（如背包/仓储/储罐，服务只展示不自行解析/定位/扣料）；`fullyAvailable=missing==0&&consume==required`。`unavailable(...)`安全占位。
- `QuestService.planSubmission(taskId,requestId)`每次fresh读book与数量/来源：disabled→UNAVAILABLE；book unavailable/unsupported→不可用；requestId空→INVALID_REQUEST；任务不存在→NOT_FOUND；已满足→affordable=true alreadySatisfied=true canExecute=false reason ALREADY_SATISFIED、空consumption不提供提交；无正需求→NO_REQUIREMENTS；任务state须 NEEDS_SUBMISSION/IN_PROGRESS否则NOT_READY。对每个 required>0 的ITEM/FLUID：
  - 取available=max(0, backend.available)与sources（过滤blank）；missing=max(0,required-available)；sources为空记sourcesUnknown。
  - **只有全部行都够、来源都有、state允许**才 canExecute=true；逐行 consume=required、remainingAfter=available-required、missing=0、irreversible=有任何正consume；reason READY。
  - 任一行不足/来源缺/state不允许→**canExecute=false，所有行 consume=0，remainingAfter=available，missing保留**（全有或全无计划，不预览/执行部分扣除）；reason分别INSUFFICIENT/SOURCES_UNKNOWN/NOT_READY；affordable只表示数量是否全部足够，sources未知时affordable可true但canExecute false。
  - 预览不调用 QuestActionPort/QuestConfirmation/不写库存/不写book；服务不提供预留或数量锁，backend/action adapter须在真实执行前再次核对（见caveat）。

### 显式确认/执行/读回/防重放

- `QuestConfirmation` @FunctionalInterface `boolean confirm(Request)`，无默认true；`Request(action∈SUBMIT/SET_CHECKBOX/CLAIM_REWARD,requestId,taskId,plan checkboxId desiredCheckbox rewardId)`静态submit/checkbox/reward；回调抛异常按未确认处理。`executeSubmission(task,request,confirmation)`重新生成fresh plan并要求对该fresh plan确认；`executeSubmission(preview,confirmation)`先fresh重算，若 `!fresh.equals(preview)`→**STALE_PREVIEW**不确认/不执行（UI/AI应先plan展示、用户确认、用preview重载执行以防盘面/库存变化）。disabled/不可用/材料不足/无需求/已满足/只读无action adapter→NOT_EXECUTED、confirm不调用、action不调用。
- `QuestActionPort` neutral执行端口：`submit(requestId,taskId,List<Consumption>)`、`setCheckbox(requestId,taskId,checkboxId,desired)`、`claimReward(requestId,taskId,rewardId)`返回 `QuestActionReceipt(requestId,outcome∈CONFIRMED/PARTIAL/FAILED/REJECTED/UNCONFIRMED,steps,detail)`。真实adapter必须把预览清单映射到统一P043取料/P046交互/P018任务或BQ正常界面流程，按requestId幂等、不自动重试/重放；本包不实现点击/开窗/任务/仓储/扣料。`QuestActionReceipt.Step(stepId,description,confirmed,irreversible)`仅展示回执。
- `QuestSubmissionReceipt(requestId,taskId,outcome∈CONFIRMED/PARTIAL/FAILED/UNCONFIRMED/NOT_EXECUTED/NOT_CONFIRMED/DUPLICATE_REQUEST/STALE_PREVIEW,plan,action,readbackAvailability,readbackTask,reasonKey,evidence)`不可变；`confirmed()`仅outcome CONFIRMED。执行流程：canExecute/action存在/实例请求ID未用→callback明确true→记住requestId→调用一次actions.submit→无论结果**fresh readback**→映射：
  - action缺失/抛异常/UNCONFIRMED→UNCONFIRMED，不记成功；
  - action PARTIAL→PARTIAL；FAILED/REJECTED→FAILED；不重放、不自动重试；
  - action CONFIRMED但fresh book unavailable/task缺失/state仍不满足→**UNCONFIRMED + READBACK_UNCONFIRMED**，不把action ok或检测成功当成功；
  - 仅action CONFIRMED且fresh readback availability AVAILABLE且task.detectSatisfied（READY_TO_CLAIM/COMPLETED/REWARDED）→CONFIRMED；evidence只含action/readback稳定token/plan=changed等，不含坐标/聊天/NBT/玩家名。
  - requestId只在实际调用action前记入本实例有界1024 LRU；重复→DUPLICATE_REQUEST，不调用确认/action；NOT_CONFIRMED/NOT_EXECUTED/STALE不占requestId；新实例/重启失记忆时必须由action adapter持久幂等+先读任务/库存保证不重放（见caveat）。
- `QuestCheckboxReceipt(... outcome∈CONFIRMED/UNCHANGED_AFTER_ACTION/ACTION_PARTIAL/FAILED/UNCONFIRMED/NOT_CONFIRMED/ALREADY_IN_STATE/NOT_EDITABLE/NOT_EXECUTED/DUPLICATE_REQUEST/UNAVAILABLE, action,readbackCheckbox,readbackTask,...)`；`setCheckbox(taskId,checkboxId,desired,requestId,confirmation)`：fresh read→disabled/unavailable UNAVAILABLE；blank requestId NOT_EXECUTED；checkbox缺失 NOT_FOUND；editable=false→NOT_EDITABLE不调用确认/action；当前==desired→ALREADY_IN_STATE不动作；request已用→DUPLICATE；确认false→NOT_CONFIRMED；否则一次actions.setCheckbox后fresh readback；只有action CONFIRMED且读回该checkbox.checked==desired→CONFIRMED；action CONFIRMED但状态未变/checkbox缺失→UNCHANGED_AFTER_ACTION不是成功；PARTIAL→ACTION_PARTIAL；FAILED/REJECTED→FAILED；异常/UNCONFIRMED→UNCONFIRMED；不重试/不把点击当成功/不切换不可编辑框。
- `QuestRewardReceipt(... outcome∈CONFIRMED/FAILED/UNCONFIRMED/NOT_CONFIRMED/ALREADY_CLAIMED/NOT_AVAILABLE/NOT_FOUND/NOT_EXECUTED/DUPLICATE_REQUEST/UNAVAILABLE,...)`；查询/检测/plan从不调用reward action；`claimReward(taskId,rewardId,requestId,confirmation)`仅显式调用：fresh read；缺失 NOT_FOUND；claimed→ALREADY_CLAIMED；!available→NOT_AVAILABLE；确认false→NOT_CONFIRMED；确认true后一次actions.claimReward→fresh read回reward；仅action CONFIRMED且读回该reward.claimed()==true→CONFIRMED；action CONFIRMED但读回未claimed→UNCONFIRMED不记成功/不重试；FAILED/异常→FAILED/UNCONFIRMED。不自动选择奖励、不把奖励计入库存，库存增加只能由真实到账/后续读回证明。
- `QuestService(backend[,actions[,enabled]])`：`DEFAULT_ENABLED=false`；disabled时所有availability/query/detect/plan/动作返回UNAVAILABLE/空且不读backend、不确认、不调用动作；enabled后queryBook/detectTask/plan只读，异常吞为UNAVAILABLE/未找到/不足等保守结果，不让异常拖垮调用方；所有public方法synchronized单实例，无static可变/无缓存旧book/无定时器/线程/IO/网络/文件/种子/玩家私有。`QuestText`提供27个稳定reason/confirm/detect键全在quest.lang双语。

## 测试证据

### 真实生产 r2Test `QuestServiceTest` 14@（纯JDK无MC）

1. `defaultDisabledDoesNotReadOrActAndAllPublicPathsFailClosed`：DEFAULT_ENABLED false/enabled false；disabled availability UNAVAILABLE/query empty/detect UNAVAILABLE/plan不可执行/execute NOT_EXECUTED/checkbox、reward UNAVAILABLE；backend.reads0、actions三计数0、confirm0。
2. `queryDetectAndPlanAreReadOnlyAndAddressTasksOnlyByUniqueId`：4个任务同名但ID唯一：taskA NEEDS_SUBMISSION→NEEDS_SUBMISSION、taskB READY_TO_CLAIM/ taskD COMPLETED→SATISFIED、taskC UNKNOWN→UNDETECTABLE、未知title字符串→NOT_FOUND；同名候选4个但按ID；plan可执行但action/confirm0/数量still15/500；重复task ID的QuestBookView IAE。
3. `previewShowsExactConsumptionSourcesRemainingAndIrreversibleWithoutSideEffects`：item iron required10 avail15 sources2→consume10 remaining5 missing0；fluid steam required200 avail500→consume200 remaining300；canExecute/affordable/irreversible true；预览不扣库存（15/500）、不调用submit、task仍NEEDS_SUBMISSION。
4. `insufficientMaterialsAreAllOrNothingAndNeverInvokeActionOrConfirmation`：iron avail5 req10→canExecute/affordable/irreversible false、INSUFFICIENT；iron行consume0 remaining5 missing5；steam足额也consume0；execute(refused,confirmTrue)→NOT_EXECUTED、confirm0/action0/库存仍5/500/task未变。
5. `missingSourcesLockedNoRequirementsAndAlreadySatisfiedAreDistinctRefusals`：来源空→affordable true但SOURCES_UNKNOWN consume0；LOCKED→NOT_READY；无需求→NO_REQUIREMENTS；READY_TO_CLAIM→ALREADY_SATISFIED already true consumption empty cannot execute；missing→NOT_FOUND；blank requestId→INVALID_REQUEST；action0。
6. `submissionNeedsExplicitConfirmationThenActionAndFreshReadback`：preview→confirm false→NOT_CONFIRMED、request含SUBMIT/req/plan；action0/库存unchanged。confirm true→action一次传request/task/consumption；库存扣为iron5/steam300、task COMPLETED；receipt CONFIRMED actionCONFIRMED readbackTask COMPLETED；随后detect SATISFIED。
7. `changedPreviewIsStaleAndNeverConfirmedExecutedOrReplayed`：plan后iron改2→execute(preview)→STALE_PREVIEW reason INSUFFICIENT，confirm0/action0/iron仍2。
8. `partialFailedUnconfirmedOrUnchangedReadbackNeverCountsAsSubmittedAndIsNeverRetried`：六模式PARTIAL/FAILED/REJECTED/UNCONFIRMED/CONFIRMED但NO_CHANGE/action抛异常THROWS：first均不confirmed，outcome分别PARTIAL/FAILED/FAILED/UNCONFIRMED/UNCONFIRMED/UNCONFIRMED；各action只1次；同requestId第二次→DUPLICATE_REQUEST且action仍1不重放；NO_CHANGE明确READBACK_UNCONFIRMED/task仍NEEDS_SUBMISSION/库存不扣不假成功。
9. `submittingWithUnavailableActionsOrFailedBackendReadbackIsUnconfirmed`：actions null→NOT_EXECUTED action0；动作CONFIRMED但读回时backend unavailable→UNCONFIRMED/readbackAvailability UNAVAILABLE/READBACK_UNCONFIRMED/action1次/不凭动作成功。
10. `checkboxReadsToggleByRuleRequiresConfirmAndReadsBackBeforeSuccess`：box1 false→确认false NOT_CONFIRMED callback SET_CHECKBOX/desired true/action0/state false；确认true→action一次、box1 true、readback checked true、CONFIRMED；重复desired true→ALREADY_IN_STATE不再confirm/action；box2 editable=false→NOT_EDITABLE；不存在→NOT_EXECUTED NOT_FOUND；action calls保持1。
11. `checkboxConfirmedClickWithoutReadbackChangeIsNotSuccessAndFailureIsReported`：action CONFIRMED但更新关闭→UNCHANGED_AFTER_ACTION/readback false/not confirmed/reason CHECKBOX_UNCHANGED；同requestId重试→DUPLICATE_REQUEST不重放；action FAILED→FAILED不成功state未变。
12. `rewardsAreListedOnlyAndExplicitClaimNeedsReceiptAndReadback`：query/detect/plan后reward action0/claimed false；claim confirm false→NOT_CONFIRMED callback CLAIM_REWARD/action0/未claimed；confirm true→action1/readback claimed true/CONFIRMED；同reward再claim→ALREADY_CLAIMED不再action；未知reward→NOT_FOUND action0。
13. `rewardFailureOrConfirmedActionWithoutClaimReadbackNeverCountsReward`：action CONFIRMED但未更新reward→UNCONFIRMED/readback false/claimed false/action1；FAILED→FAILED未claimed/action2。
14. `unavailableUnsupportedOrThrowingBackendFailsClosedAndPreservesData`：AVAILABLE→UNAVAILABLE后query empty/detect UNAVAILABLE/plan UNAVAILABLE/checkbox与reward UNAVAILABLE且action0/库存/task保留；恢复AVAILABLE后book仍1条；UNSUPPORTED→detect UNSUPPORTED/plan reason unsupported；read抛异常→query empty/detect/plan unavailable；availability抛→UNAVAILABLE/query empty；数量读取抛→plan不可执行/not affordable/INSUFFICIENT、action0。
- 定向 `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.quest.*" --console=plain` → **BUILD SUCCESSFUL in 41s → 14/14 PASSED**。

### pure独立 oracle `QuestPureContractTest` 2@（不调用生产）

- `allOrNothingPreviewNeverPlansPartialConsumption`独立算术验证足额consume=required/不足consume0/missing/remainingAfter；`irreversibleOnlyForAllAffordablePositiveConsumption`独立正消耗/足额逻辑。**不import rtsAddons、不测QuestService生产行为**；原因：rtsPureTest classpath `pureOutputs` 仅六个纯模块不含rtsAddons，P129禁止改build，故真实生产行为全在r2Test14。`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.quest.*" --console=plain` → **BUILD SUCCESSFUL → 2/2 PASSED**。

### 整树终验

- fresh ASCII `C:\Users\jiran\AppData\Local\Temp\dsh-i26Bkz\r2-p129-final`；merge `rewrite-v2@ca75f28b`→5b93f664后 `.\gradlew.bat r2Check --console=plain` → **BUILD SUCCESSFUL in 5m39s**；JUnit XML：`rtsPureTest` **288 suites / 1237 tests / 0 failures/errors/skipped**；`r2Test` **247 suites / 1143 tests / 0 failures/errors/skipped**；合计 **2380 PASSED / 0 FAILED**（基线 `ca75f28b`=2364=纯1235+r2Test1129，本包净增16=14 r2+2 pure无回归；P016 ArchUnit/双语27键parity/源规则全绿）。未实机/未打包/无独立reviewer。

## 偏离 / Caveat / 未解决

1. **BetterQuesting/任务/仓储/交互完全未接（BLOCKED_MC_TEST_HARNESS / EXTERNAL_INTEGRATION_PENDING）**：rtsAddons编译仅依赖rtsApi/rtsCore/rtsAutoCore/rtsArchCore，不依赖rtsUi/rtsAutomation，build未提供BQ库/compileOnly；仓库仅旧main `BetterQuestingTools`引用BQ（禁止读/复用旧代码），未添加任何BQ反射/内部/数据文件访问。没有真实BQ版本/章节/任务/检测/奖励/复选框读取或公开API验证，无真实模组缺库UNAVAILABLE探测（neutral backend由宿主提供availability）；未能验证BQ版本不符。所有测试用FakeBackend/FakeActions；真实BQ适配由后继P147/集成owner实现并实机记录版本。`QuestBackend`/`QuestActionPort`/`QuestConfirmation`均为包内neutral端口，无实际ActionPort实现/真实点击/开窗/任务或仓储写入；未使用P043取料/P046交互/P018任务API，未改任何他包。
2. **真实提交/仓储/任务未实现**：`QuestActionPort.submit/setCheckbox/claimReward`仅接口；不取料、不预留、不扣库存、不创建任务、不点击BQ界面、不调用公开写接口。真实adapter必须把 `QuestSubmissionPlan.Consumption` 转为统一任务/仓储/交互；preview中available/sources只是backend快照字符串，无预留/锁；confirm与action之间数量可能变化，服务执行前fresh重算并与preview equality检查，但无跨系统事务。action返回CONFIRMED后仍以独立readback任务/复选框/奖励是否变化为准；真实BQ可能需要多步/异步，adapter需返回honest PARTIAL/UNCONFIRMED且不自动重试。本包无自动提交/领奖/确认默认通过。
3. **请求幂等/重登崩溃**：服务实例只保留有界1024 requestId防本实例重复，NOT_CONFIRMED/NOT_EXECUTED/STALE不占ID；重启/新实例失记忆，防重放必须靠真实action adapter按requestId持久幂等与先读任务/库存；本包不写持久数据，不证明服务端幂等。`evidence`只稳定token/action status/readback state，无原始detail/玩家名/坐标/NBT/聊天；backend提供的sources展示标签由backend负责脱敏，若其含敏感信息本包不额外清洗（真实adapter需提供安全标签）。无自动重试/重放/回滚。
4. **检测语义简化**：`detectTask`以源 `QuestTaskView.state`为准，`checks`仅展示/透传不独立求值；checks.done=true但state非满足仍NEEDS_SUBMISSION；backend必须提供BQ检测状态。`SATISFIED`只读状态不表示提交/领奖成功，也不能作为奖励到账；plan submission仅NEEDS_SUBMISSION/IN_PROGRESS且required>0可使用；无需求/已READY_TO_CLAIM拒绝提交。未读取隐藏任务/未同步数据/服务器私有；readBook需professionally限定当前玩家可见书。`QuestReward.claimed&&!available`拒绝，reward claimed只从源读回，不推测库存增加。
5. **UI/命令/语言**：没有新增真实 `QuestUi`/`QuestCommands` P114贡献、键位、NEI、聊天/命令入口或AI桥；`QuestService`只供AI/UI宿主调用，AI与玩家走同一确认回调且无绕过；disabled默认仅服务构造常量，未接P014/P008配置/模块生命周期。双语27键只提供文案供未来UI/诊断，本包无实际渲染/命令注册；没有实际P114页/覆盖层，不伪真实UI。
6. **纯测试缺口**：rtsPureTest classpath不含rtsAddons，`QuestPureContractTest`2@仅独立算术oracle不调用生产；真实生产14全在r2Test纯JDK无MC。记 `NEED_SHARED_CHANGE(build: add rtsAddons output to rtsPureTest classpath)`；未改build/未复制生产。
7. **范围/未做**：不自动选奖/领奖、不改BQ数据文件/QuestDatabase/NBT、不读隐藏/服务器私有、不直接写进度、不测团队/服务端、不团队协作导出、不打包、不实机、不读种子/不需要AI、不后台线程/静态缓存/持久化；无真实大数据/客户端性能或BQ版本测试。无独立reviewer仅自验待山楂终审。

## 后继接口 / 回执

```text
P129 quest 回执（糖包 dsh-z122b）
- 结论：DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS/EXTERNAL_INTEGRATION_PENDING · NEED_SHARED_CHANGE(BQ adapter/rtsPureTest classpath)；neutral任务书检测/预览/显式确认执行/读回/复选框/奖励隔离实现；真实生产14 r2Test +2 pure独立oracle全绿；真实BQ/任务/仓储/交互/UI未接未实机
- worktree .agents/worktrees/P129-quest / branch pkg/P129-quest；base97f40b03；开工2026-12-26 14:13:56；提交c33d735b feat（21 Java生产+2lang=23文件）/8e8cae4d test（1 pure+1 r2Test=2文件）/5b93f664 merge ca75f28b/本docs；最终tip见回执；clean未push未自合；相对终验代码基线25交付文件+docs=26路径全新增仅本包；无API/P004/P015/P018/P021/P029/P043/P046/P009/build/CI/旧码/他包修改
- 生产：rtsAddons addons/quest 21文件（QuestAvailability/TaskState/Check/Requirement/Reward/Checkbox/TaskView/Chapter/BookView/Text/Backend/ActionReceipt/ActionPort/Confirmation/Detection/SubmissionPlan/SubmissionReceipt/CheckboxReceipt/RewardReceipt/Service/package-info）；en_US/zh_CN quest.lang各27键；测试QuestServiceTest14真实生产+rtsPureTest QuestPureContractTest2独立oracle
- 能力：query/detect/plan只读不扣料不调action；任务ID唯一不按title；状态区分SATISFIED/NEEDS_SUBMISSION/UNDETECTABLE/NOT_FOUND/UNAVAILABLE/UNSUPPORTED；plan all-or-nothing显示required/available/consume/remainingAfter/missing/sources；不足/来源未知/非ready/无需求/已满足canExecute=false全行consume0，confirm/action0；executeSubmission(preview) fresh equality else STALE_PREVIEW，重新confirm；确认true才一次action.submit，再fresh readback；仅actionCONFIRMED且readback satisfied→CONFIRMED，PARTIAL/FAILED/UNCONFIRMED/READBACK未完成均not success不重放；实例requestId防重复（1024）；checkbox按source checked/editable显式确认→action→读回同值才CONFIRMED；ALREADY_IN_STATE/NOT_EDITABLE/NOT_FOUND/UNCHANGED_AFTER_ACTION/FAILED区分；reward只列出不自动领，显式claim+confirm+action+读回claimed才CONFIRMED，失败/未变化不计奖励；disabled默认不读/不确认/不动作；backend unavailable/unsupported/throw安全失败保留数据
- 验证：r2Test定向14/14 PASSED（41s，QuestServiceTest14真实生产）；rtsPureTest定向2/2 PASSED（独立算术不调用生产）；终验fresh ASCII merge ca75f28b后r2Check BUILD SUCCESSFUL5m39s → rtsPureTest288套件/1237/0fail；r2Test247套件/1143/0fail；总2380/0（基线ca75f28b=2364=纯1235+r2Test1129，净增16无回归；P016/27键双语parity/源规则全绿）。
- Caveat：真实BQ公开API/缺库UNAVAILABLE探测/版本不符/章节任务检测奖励复选框/真实adapter全未接；rtsAddons不依赖rtsUi/rtsAutomation、无BQ库/compileOnly、旧main BQ工具禁用不复用；QuestBackend/QuestActionPort/QuestConfirmation neutral fake，无P043/P046/P018真实取料/任务/交互/写库存/BQ界面操作；preview available/sources只是backend快照无预留，真实adapter必须fresh/idempotent不自动重试；requestId仅本实例1024不持久，重启防重放靠真实adapter；detect以source state为准checks仅透传；无QuestUi/QuestCommands真实UI/命令/P114注册，27键未消费；服务默认禁仅常量未接P014/config；rtsPureTest classpath不含rtsAddons，pure2仅独立oracle不测生产、真实生产14全r2Test，记NEED_SHARED_CHANGE(build)；无持久化/文件/网络/种子/线程/后台/自动领奖选奖/团队/服务端；未实机未打包无独立reviewer。详见docs/r2/progress/P129-quest.md
```

## 下一步

- 后继P147/integration owner实现真实BetterQuesting公开API/同步可见视图只读adapter与P043/P046/P018统一提交/复选框/奖励动作adapter，确认BQ版本能力；缺BQ/版本不符返回UNAVAILABLE/UNSUPPORTED，不改BQ内部/进度文件；实机记录BQ版本、章节/任务/检测/提交/复选框/奖励失败/重登不重放步骤；P016/build owner可把rtsAddons output加入rtsPureTest classpath后增加生产pure测试；本包仅§3内整改，不改API/P004/P015/P018/P021/P029/P043/P046/P009/build/旧码/他包，不自行merge/push。
