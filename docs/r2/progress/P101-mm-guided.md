# P101 · MM 计划映射与受控引导 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_MERGE**（15生产+4测试，自验/整树全绿；未实机）
- 分支/worktree：`pkg/P101-mm-guided` @ `.agents/worktrees/P101-mm-guided`；基线 `rewrite-v2@485c0ab2`（代码 `ed0532bb`，P086/P087已合入）
- 执行者：杏仁（dsh-l2nba）；更新：2026-12-25 18:54
- 提交：`cd3835b4 feat(r2-mm): add plan mapping and guided acceptance`（15生产含package-info）+ `38097984 test(r2-mm): cover mapping, native guide gate, readback acceptance and interruptions`（4测试类）+ 本交接docs提交。
- 写集：仅 `src/rtsArchitect/java/com/gtnhrts/rts/architect/mm/guided/**`（15文件，精确§3清单）、`src/test/java/com/gtnhrts/rts/architect/mm/guided/**`（4类）、本交接。**未新增lang/资源（§3未列）**；未改API/P089/P100/P080/P081/P086/构建/CI/旧源/其它docs。
- 隔离：零 `net.minecraft`/MM内部类/网络包/NBT写/右键/按键/鼠标注入/旧 `com.gtnhrts.*`；只import API、P100公开 `architect.mm.state.MmStateValidator`、P080 `TransformMath`、P086/P081公开 `OccupancyView/ProtectionPolicy` 类型；纯内存无IO/时钟/线程/静态可变规则缓存。`MmConflictGuard` 仅实例级同步状态（owner锁）。

## 15生产公开接口（`com.gtnhrts.rts.architect.mm.guided`）

- `MmMappingIssue(code,messageKey,detail,pos)`：稳定既有码（只用027/028/029/030/031/015/016/017/018/032/035/012等既有RTS-BLD码），`of`、`key(code)`=`rts.architect.mm.guided.code.<三位>`；无语言资源（P101§3未给lang），messageKey交后续UI任务。
- `MmConfirmation{APPLY_GUIDE,MODIFY_SOURCE,BULK_DEMOLISH,CANCEL_EXISTING,REPLACE_OWNER}`；`MmGuideState{PREPARED,AWAITING_NATIVE,READBACK,ACCEPTED,PARTIAL,INTERRUPTED,UNVERIFIED,BLOCKED,CANCELLED}`；`MmAcceptanceOutcome{NOT_APPLIED,PARTIAL,COMPLETE,INTERRUPTED,UNVERIFIED}`。
- `MmMapping(plan,mmState,placeMode,coordA,coordB,coordC,arraySpan,transform,sourceDimension,targetDimension,worldRevision,confirmations,guide,issues,valid)`不可变；`planId()/planHash()/executable()`；valid必须guide非null且issues空，invalid必须guide null；`withIssue(code,detail)`返回issues追加、guide null、valid false的副本（owner冲突绝不保留可执行MmGuide）。`MmGuidedEvidence(planId,planHash,modVersion,source,worldRevision,observedAtTick,detail)`只读证据；`from(MmReadback,detail)`，toString含spec五字段（modVersion/source/planHash/worldRevision/observedAtTick）。
- **`MmPlanMapper`**：`Request(BuildPlan,MmState,ToolCapability,GridPos sourceA,GridPos sourceB,int sourceDimension,long worldRevision,BuildWorldView world,ProtectionPolicy protection,GridPos playerEye,OccupancyView occupancy)`；另10参重载默认`OccupancyView.none()`。`map(Request[,CancelToken])`→`MmMapping`；`expectedArraySpan(ArraySpec)`公开静态。**只读 BuildPlan/MmState/cap/World/Protection/Occupancy，不改plan/MM设置/不扣料**。
- **`MmGuideBuilder.build(BuildPlan,placeMode,coordA,coordB,coordC,arraySpan,transform,List<MmConfirmation>)`→API `MmGuide`**；`defaultConfirmations()`返回五个enum（guide.confirmations为字符串enum名，默认全五；二次确认非空）。guide.steps非空确定性文本：仅玩家原生MM操作声明、模式/源区A-B/维度/目标C/span/T(forward/up/mirrorMask)/MOVING忽略语义说明、材料明细（ItemKey.canonical xcount，只展示plan.materialCost）、每BuildStep index/kind/dependsOn/atomic/逐PlacementCell目标/sourceLocal/copy/action/expectedBlock@meta/config/role、回读验收与成型非自动收据提示；不改materials/inventory。
- **`MmReadback(planId,planHash,worldRevision,observedAtTick,MmState mmState,List<CellReading> cells,boolean interrupted,String interruptionDetail,String evidence)`**；嵌套 `Status{MATCHED,MISMATCHED,UNREADABLE,UNLOADED}`、`CellReading(pos,status,blockId,meta,config){readable(),matched()}`、`@FunctionalInterface ConfigReader{Optional<Map<String,String>> configAt(GridPos)}`；`capture(plan,world,mmState,tick,configReader[,CancelToken])`逐unique目标sorted(x,y,z)读；`withInterrupted(detail)`。**UNLOADED/UNREADABLE显式未知，绝不当空气**。不读NBT：config由注入ConfigReader适配；无reader/empty/throw/null块→UNREADABLE。比较actual blockId/meta/Config与plan最后PlacementCell expectedBlockId/expectedMeta/expectedConfig；不另比BlockIdentity.machineId除非expectedConfig体现（gap，见下）。记录world.revision()/tick/modVersion/source。
- **`MmAcceptanceVerifier.verify(BuildPlan,MmReadback,FormationVerifier,StructureSpec,BuildSite,BuildWorldView)`→`Result(MmAcceptance,MmAcceptanceOutcome outcome,code,messageKey,MmGuidedEvidence evidence){complete()}`**。matched/remaining只来自读回（matched=status MATCHED ids，remaining=其余全部，sorted(x,y,z)）；`MmAcceptance.state`只来自注入FormationVerifier（按plan出现的distinct copyIndex逐一verify(spec,site,copy,view)，全FORMED才FORMED；任一UNKNOWN→UNKNOWN；否则INCOMPLETE）；不将MM原生“完成”当收据。
- **`MmGuideSession(mapping,ownerId)`**：仅valid mapping；内存状态机；`confirm(confirmation)`仅PREPARED记录；`beginNative(Set<MmConfirmation> required,long currentRevision)`需APPLY_GUIDE+required全确认且rev==plan，否则PREPARED不变（缺确认032）；stale→BLOCKED035。成功→AWAITING_NATIVE；`observeRevision(rev)`不匹配/过期→BLOCKED035；`beginReadback(rev)`仅AWAITING_NATIVE或INTERRUPTED且rev匹配→READBACK（中断后仍可回读取证，绝不重放）；`completeReadback(rb,Result)`按结果OUTCOME→ACCEPTED/PARTIAL/INTERRUPTED/UNVERIFIED/PREPARED（NOT_APPLIED回PREPARED，需再次显式beginNative，不自动重放）；`interrupt(detail)`→INTERRUPTED030；`cancel()`→CANCELLED停止未来、不撤销已发生、无回滚；`block(code,detail)`→BLOCKED；`lastCode/lastMessageKey/lastDetail/lastReadback/lastResult/confirmations/isConfirmed/terminal/state/guide`。终态除NOT_APPLIED→PREPARED外不得重开；不持久化、不pause/resume/undo。
- **`MmInterruptPolicy`**：嵌套`Trigger{ENERGY_LOST,RELEASED,DISCONNECTED,OUT_OF_RANGE,CANCELLED,UNKNOWN}`、`Decision(state,code,messageKey,detail,replayAllowed=false,requiresNewPlanConfirmation)`；`decide(trigger)`：四中断→INTERRUPTED/RTS-BLD-030+completed/remaining提示；CANCELLED→CANCELLED/code空；null/UNKNOWN→BLOCKED032；replayAllowed恒false，新计划/新确认true。纯函数。
- **`MmConflictGuard`**：嵌套`Owner{RTS_NATIVE,MM_GUIDE,MANUAL}`、`Key(planId,planHash)`、`Holder(planId,planHash,owner,ownerRef,revision)`、`Decision(allowed,code,messageKey,detail,holder){yes/no}`。同实例同步按(planId,planHash)单owner；`acquire(...,owner,ownerRef,revision,replaceOwnerConfirmed)`首次/同owner同ref幂等；不同owner或ref必须`replaceOwnerConfirmed==true`且`revision>旧revision`，否则DENY `RTS-BLD-032`旧holder保留。`check`只读；`release`仅匹配owner/ref；`holder`、`hasActiveNative`。不自动释放/不跨guard持久化。
- **`MmGuidedCoordinator(MmConflictGuard)`**：嵌套`Preparation(mapping,session,ownership,recordedConfirmations){executable()}`；`prepare(Request,ownerRef,Set<MmConfirmation> confirmed,boolean replaceOwnerConfirmed,CancelToken)`先map，invalid→无session；用owner=MM_GUIDE按planId/hash+worldRevision获取单owner（confirmed含REPLACE_OWNER或bool true），冲突时**追加032令返回mapping.invalid且guide null、session null、executable false**；成功创建session并记录调用方显式confirmed（含APPLY_GUIDE可预记）。`beginNative(prep,required,rev)`先guard.check防owner变更再session.beginNative；`beginReadback`；`interrupt(prep,Trigger)`转Decision到session；`release(prep)`仅释放guard owner。只胶水，无执行/IO/NBT/输入。

## 映射规则/公式与失败顺序（实现事实）

1. **能力/版本**：`mm==null||!detected||modVersion空`→`027`；否则`cap==null||!cap.canExecute`→先按cap/mm deniedReasons前缀保留`027/029/028`（否则028）；否则`MmStateValidator.isValid(mm,cap)`不做或kind非MATTER_MANIPULATOR→028。不读MM NBT/未检测不推断。
2. **计划过期035**：planId/sourceHash/planHash/steps空、plan.worldRevision!=request.worldRevision、world==null、world.revision!=request.worldRevision、plan.issues有`BlueprintIssues.isBlocking`任意→035。**不信任旧plan/旧成功**。未重算P089 planHash（P089权威）。
3. **同维015**：plan.dimension!=sourceDimension→015。
4. **显式A/B与逐块源范围029**：A/B必须非null且各轴A≤B；每个plan BuildStep.cells的sourceLocal以`long A+local`必须在[A,B]各轴内（含负local）否则029；`A+local`溢出/目标C溢出029。A/B是用户显式源区，不由蓝图坐标猜世界位置。
5. **加载016/范围029**：每step每cell的target与sourceWorld都`world.chunkLoaded`，异常=false→016；playerEye/cap.rangeBlocks<=0→029；逐target+sourceWorld欧氏距离平方>rangeBlocks²或单轴差>range→029（比P100仅检查A/B/C更保守）。空world/chunk未读不接受。
6. **保护017/018**：protection null→018；每非VERIFY step的PlacementCell目标调用`protection.check(target, step.kind().name(), worldRevision)`；null/throw/UNKNOWN→018；DENY→017 detail含verdict.reason。仅读，不调用权限/执行；可用P086 SafetyPolicy.check注入，调用方自行按能力/权限顺序装配。**占用032（可选第11参OccupancyView）**：非null时每非VERIFY目标`occupancy.at(target)`，null/throw→032 occupancy facts unavailable；非空→032 target explicitly occupied；空允许。仅互斥显式占用；P086 OccupancyLedger.at已排除PROJECTION/PLAYER_CLAIM/PASSIVE_LINE；10参重载默认OccupancyView.none()不检查（调用方应传真实ledger view；P086 SafetyPolicy.check不包含占用）。P101不新造占用/权限规则。
7. **变换/模式/线材/阵列对齐028**：plan.transform必须P080 `TransformMath.validate`合法；placeMode=mm.placeMode非空且cap.modes包含；**非MOVING**时mm.transform须合法且`TransformMath.canonical(mm.transform)==canonical(plan.transform)`；`mm.arraySpan==expectedArraySpan(plan.array)`（每轴`signum(step)*(max(0,count-1))`；负步长保符号，count1为0）；任何**BuildStepKind.WIRE**→028（MmState无wire材料/手持线材观测字段，无法比对线材，绝不自猜）。**MOVING**忽略transform语义只记录/在guide说明，仍检查其他项。MmState.coords A/B/C只作只读观测/证据，不要求已等于目标；引导步骤提示玩家原生设置；不改MM设置。
8. **C**：`C=(W.x,W.y,W.z) − TransformMath.applyLong(plan.transform,P.local)`（P.local相对A origin0即P−A）；long中间防溢出，超int→029；不clamp、不重算array副本偏移。仅用plan.anchor/pivot/transform权威。
9. **Guide**：校验全过才生成`MmGuideBuilder.build`→`MmMapping.valid=true`；任一失败立即返回invalid、guide null、issues首因稳定、不部分放行。`MmMapping.confirmations`五enum全列，guide.confirmations对应名全列（非空）。映射不改BuildPlan引用内容（测试record相等+steps相等）。`CancelToken`在入口/每格/每阶段checkpoint，取消抛CancellationException不返回部分。

## 回读/验收规则（实现事实）

- `MmReadback.capture`读unique最终expected target（plan.steps按序`put(target,cell)`后者覆盖前者，取最终期望）；sorted坐标稳定；chunkLoaded=false→UNLOADED；actual==null→UNREADABLE；configReader null/empty/throw/null→UNREADABLE（保留若已知blockId/meta，只读不假造config）；否则比较actual.blockId==expectedBlockId、actual.meta==expectedMeta、configMap==expectedConfig三者全部；否则MISMATCHED。tick/rev校验负值IAE。CancelToken每格，取消抛CancellationException无部分。`withInterrupted`保留已读cells、标记interrupted/detail。
- `MmAcceptanceVerifier.verify`：plan/readback非null；先用plan.planId/hash/worldRevision==rb；`view!=null&&view.revision()==rb.worldRevision`；`site==null`或site.worldRevision==plan；site.dim!=plan.dim→UNVERIFIED`015`；任何rev/hash不符→UNVERIFIED`035` state UNKNOWN（不调用formation，不缓存）。expected targets来自plan，rb必须恰好覆盖expected各一次：缺失→remaining+unknown，额外/重复→unknown（不成success）。readback produced matched/remaining sorted；UNLOADED/UNREADABLE任何→unknown。formation仅在非stale且verifier/spec/site/view非null时对distinct copyIndex调`verify(spec,site,copy,view)`（缺任一→state UNKNOWN，不调用）。
- 结果优先级：stale035 UNVERIFIED →site dim015 UNVERIFIED →rb.interrupted()为INTERRUPTED030（仍给出matched/remaining与state）→unknown/missing/extra或matched与remaining均空为UNVERIFIED031（不缓存）→matched空→NOT_APPLIED（code空，state来自formation）→remaining非空：state UNKNOWN则UNVERIFIED031否则PARTIAL（code `RTS-BLD-012`）→remaining空但formation!=FORMED→UNVERIFIED031→否则COMPLETE（code空，需matched>0、remaining0、所有copy FORMED）。PARTIAL/INTERRUPTED/UNLOADED/未成型/越界全不成功。`MmAcceptance.evidence`=MmGuidedEvidence.toString（plan/hash/mod/source/rev/tick/detail）+formation每copy evidence；“MM原生完成”消息不进判断。

## 偏离/契约缺口/需后继知悉

1. **MM wire material不可观测**：API `MmState`只有placeMode/transform/coords/arraySpan/charge/upgrades/deniedReasons，无wire材料/手持线材/容量字段；P101明确要“变换/模式/线材对齐”。本包对含`BuildStepKind.WIRE`步骤一律028不出guide，其他计划不校验线材（不猜、不读MM内部）。若后继需线材引导，需P102/后续新只读能力字段/明确降级；本包未改API。
2. **模式/严格对齐口径**：只对当前已观测MM设置与计划一致时出可执行guide：mode须非空且cap.modes含；非MOVING观测transform canonical==plan；arraySpan观测==signed expected。坐标A/B/C观测不要求已等（guide由玩家原生设定）。MOVING不比较观测transform（语义忽略只记录）。若实际模式名为别名/无cap.modes列表会028保守，不猜测。
3. **ConfigReader是P101补充只读端口**：`BuildWorldView`无config/方向/机器配置读取；`MmReadback.capture`需注入`ConfigReader`返回每目标当前可比较config摘要（可含adapter导出的expectedConfig同口径）。无reader/empty一律UNREADABLE031，绝不假比或写NBT。真实MC/TE config adapter、方向/机器ID映射未在P101实现（由P100/P102/后续装配）；`BlockIdentity.machineId`未单独比较，若计划config含machineId键则随config比较。真实MM0.1.77快照/存档/真实世界回读未实机。
4. **FormationVerifier注入**：验收需外部注入P085实际verifier+StructureSpec+BuildSite+BuildWorldView；本包无真实StructureLib/GT调用。按plan distinct copyIndex逐一调用同一site/spec/view（真实多copy站点需要装配方包装verifier按copy选择site或提供合适site）；全部copy formed才COMPLETE。无verifier→UNVERIFIED/UNKNOWN。BuildSite无planId/hash，只比dim/rev；plan identity由readback planId/hash比。
5. **回读source ConfigReader与world snapshot一致性**：capture按world.revision()一次记录并对每cell读取；若adapter world在遍历中变化不保证snapshot；调用方应传只读稳定快照。`MmState`仅作为证据记录，不要求验收时仍detected/有电（能量中断由readback.withInterrupted/Trigger标，而不是仅MmState判断）。
6. **会话/协调器仅内存胶水**：无持久化、无自动重放/回滚/pause/resume/undo；`NOT_APPLIED`回到PREPARED但须再次调用beginNative（不自动）。`observeRevision`/beginNative只比plan.worldRevision常量，不重新映射MM设置/不重读保护/占用；实际P091/后续每副作用前须重新调用map/check或新session，P101不代替执行器。`completeReadback`只接受READBACK状态的结果；INTERRUPTED后允许beginReadback仅为取证，结果仍INTERRUPTED不成功。终端ACCEPTED/PARTIAL/INTERRUPTED/UNVERIFIED/BLOCKED/CANCELLED不可复用（NOT_APPLIED→PREPARED例外）。
7. **Owner gate范围**：只在`MmGuidedCoordinator`/`MmConflictGuard`内存实例保证(planId,planHash)单owner；不与P089/P090外部系统自动共享，需同一guard实例注入两侧。切换owner需`replaceOwnerConfirmed`（coordinator可由confirmed含REPLACE_OWNER或bool）且revision严格>旧holder revision。coordinator guard冲突将返回的mapping invalid+issue032+guide null+session null；调用方不得绕过`Preparation.executable()`使用prep.mapping.guide。`release`只释放owner锁不自动取消session/不承诺世界回滚。P101不扣料/不扣电/不写计划/不改MM状态；plan.materialCost只显示，不消耗任何物品。
8. **保护/占用接缝**：P101只调`ProtectionPolicy.check(target, step.kind().name(), rev)`不用权限（接口无actor）；真实预检应注入已组装的P086 `SafetyPolicy`（P086 evaluate包含permission/protection/ledger mutex；check仅保护合成）。OccupancyView单独可选（10参默认none）供显式mutex占用；P086 `OccupancyLedger.at`已排除PROJECTION/PLAYER_CLAIM/PASSIVE_LINE；真实ledger装配由P089/P091提供。本包不判断工作区/名单/权限/工具，不声称已装配真实P086。
9. **§3无语言/资源**：`MmMappingIssue.messageKey`与SafetyCodes一样仅稳定键无lang资源；guide steps/confirmations是API要求String的显示文本（英文ASCII内部展示语，非localized UI）；不改i18n；UI P112后续可本地化/替换展示。不进入判断（判断用code/enum）。
10. **无实机/无MC**：纯r2Test/neutral fake `BuildWorldView`/`MmState`/`ToolCapability`/`ProtectionPolicy`/`OccupancyView`/`FormationVerifier`；未真实打开MM菜单/按键/右键/网络/读NBT/写NBT/调MM内部/读真实存档/执行放置拆除/材料扣费/回滚/实机验收。真实MatterManipulator 0.1.77步骤(设置A/B/C/模式/原生执行/回读/断能/松手/超距/未加载)未执行，不标实机通过。无独立reviewer，仅自验待总控终审。
11. **P101 API命名**：包说明只给类型名+语义未冻结精确构造签名；本包按§4类型定义上述records/nested Request/Preparation/Result/Decision/Trigger/capture等，全部在guided/写集内；后继P102/P103/P112按本交接接入，若需命名适配在P101写集内处理。`MmMappingIssue` imports clean；无新增码。

## §7边界表—测试证据（最终源码）

| # | 场景 | 结果/证据 | 测试 |
|---:|---|---|---|
| 1 | 正常映射（源A/B、目标C、变换、阵列、材料） | `MmGuide` 字段/步骤/五确认非空；A/B显式、C=W−T(P)、同维0、arraySpan=count−1 signed2、负步长−2/−3保符号0；plan/steps/materialCost record不变，guide含目标block/材料/回读提示 | MmGuideMappingTest.normalMapping…, arraySpan…; MmGuidedTest.movingMode… |
| 2 | 计划过期/世界修订变化 | invalid 035 no guide；world.rev/request/plan.rev不一、空hash、blocking issue均035；native前rev变化会话BLOCKED035且不可复用；accept stale视/错hash035 UNVERIFIED不调用formation、不缓存旧成功 | MmGuideMappingTest.staleRevision…; MmGuidedTest.staleRevisionBeforeNative…; MmAcceptanceTest.stalePlanRevision… |
| 3 | 跨维、未加载、超距、保护/占用 | 维≠015；缺A/B/A>B/逐cell源越界029；target或source chunk unloaded016；playerEye远/range≤0/coords溢出029；protection DENY017、UNKNOWN/null/throw018，null policy018；显式occupancy target032；均无guide/material消耗，charge仍100、plan材料仍3 | MmGuideMappingTest.dimensionMismatch…, outOfRangeAndProtection…, explicitOccupancy…; MmGuideMappingTest.undetected…027/028 |
| 4 | 变换/模式/线材不可对齐 | 非MOVING观测transform不同028；arraySpan不同028；mode不可执行/cap.modes不含028；WIRE步骤无观测材料→028不猜；MOVING忽略transform只记录且guide说明；cap absent/not executable/undetected/version空027/028 | MmGuidedTest.transformArraySpanMode…; movingMode…; MmGuideMappingTest.undetected… |
| 5 | 断能/松手/中断/超距 | Trigger ENERGY_LOST/RELEASED/DISCONNECTED/OUT_OF_RANGE→INTERRUPTED030/no replay/new confirm true；实际interrupted readback matched2 remaining[P2] state INCOMPLETE但outcome INTERRUPTED不成功；coordinator interrupt030仍可只读回读取证，不可beginNative重放；cancel只停未来；未知trigger032 | MmInterruptTest 4 methods; MmAcceptanceTest.interrupted… |
| 6 | 回读不可读/未加载/成型未确认 | chunkLoaded false→UNLOADED，null block/config reader空/throw→UNREADABLE，不当air/MATCHED；任何unknown→UNVERIFIED031 remaining含之；全targets匹配但formation INCOMPLETE/UNKNOWN/throw/null/任一copy UNKNOWN→UNVERIFIED031；readback完整→COMPLETE仅formed+remaining0；再次回读恢复COMPLETE无缓存 | MmAcceptanceTest.complete…, partialAndNotApplied…, readbackCompares…, unloadedUnreadable…, allCellsMatched…, cancelledReadback… |
| 7 | RTS原生与MM引导并存 | guard RTS_NATIVE active时MM_GUIDE acquire denied032/owner native保持；同rev即使confirm REPLACE_OWNER拒；新rev但未confirm拒；新rev+confirm才replace；release仅匹配owner/ref；coordinator owner冲突返回mapping invalid032+guide null+session null executable false；自动替换后prep.executable/AwaitingNative可走 | MmGuidedTest.singleOwnerGate…; coordinatorDoesNot… |
| 8 | 改源/批量拆/取消既有计划二次确认 | 对APPLY_GUIDE/MODIFY_SOURCE/BULK_DEMOLISH/CANCEL_EXISTING逐个缺一required→false仍PREPARED last032；补确认才AWAITING_NATIVE；native开始后不能再confirm；confirm只记录不执行；无任何MM NBT/输入调用（静态import/搜索+设计） | MmGuidedTest.applySourceModify…; staleRevisionBeforeNative…; MmInterruptTest.coordinatorInterrupt… |

补充覆盖：显式REPLACE_OWNER由coordinator确认或bool；`MmGuidedCoordinator.Preparation`冲突不暴露guide；cancel无回滚；`observeRevision` stale；mapping/readback CancelToken抛CancellationException；证据含modVersion/source/planHash/worldRevision/observedAtTick；Acceptance outcome NOT_APPLIED/PARTIAL/COMPLETE/INTERRUPTED/UNVERIFIED全正反例。

## 验证记录

> 当前会话TEMP ASCII镜像 `p101-build-ascii` + 当前会话 `GRADLE_USER_HOME=…\gradle-home-current` 离线缓存；JDK25 daemon/JDK17工具链。

| 验证 | 命令 | 结果 |
|---|---|---|
| 生产编译 | `gradlew.bat compileRtsArchitectJava --offline --console=plain` | 首轮 **BUILD SUCCESSFUL in 3m32s**（15生产全部编译）；后续 `r2Check` 内部亦全绿。 |
| P101定向（最终源码） | `gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.mm.guided.*" --offline --console=plain` | **BUILD SUCCESSFUL in 30s，4类26 tests/0fail/0err/0skip**：MmGuideMappingTest8、MmGuidedTest6、MmAcceptanceTest8、MmInterruptTest4。 |
| 最终整树（最终源码） | `gradlew.bat compileRtsArchitectJava r2Check --offline --console=plain` | **BUILD SUCCESSFUL in 52s**；JUnit XML `rtsPureTest` **224 classes /940 tests /0fail/0err/0skip**（旧基线940未变）；`r2Test` **132 classes /589 tests /0fail/0err/0skip**（旧基线563+P10126）；合计 **1529 PASSED / 0 FAILED**。P016 ArchUnit/语言/源规则含在全树r2Check全绿。 |
| 静态写集/隔离 | 文件计数/import扫描/git diff --check | prod=15（含package-info）、tests=4；仅P101§3目录；import只api blueprint/build/core/resource、archcore blueprint diff/model/transform（公开类型）、architect.mm.state.MmStateValidator、JDK；零MC/MM内部/网络/NBT/输入/旧com.gtnhrts/IO/时钟/线程/静态可变规则。 |
| 实机 | — | **未实机/未打包**；真实MatterManipulator 0.1.77版本/存档/设置A/B/C/模式/原生执行/回读/成型/断能/松手/超距/未加载/权限/物品扣费均未验；真实adapter/formation verifier由后继装配。 |

## 回执 / 后继入口

```text
P101 回执
- 结论：DONE_WITH_CAVEAT（15生产+4测试；自验/全树r2Check全绿，待总控终审；未实机）
- 测试：P101 4类26/26；整树 rtsPureTest940/0（224类）、r2Test589/0（132类），合计1529/0
- 边界：§7八行全有正反例（见上表）
- 后继：P102降级消费MmMapping.issues/valid（028不猜/线材不可观测/模式严格对齐）；P103消费MmGuidedEvidence+MmAcceptanceVerifier.Result.code/messageKey；P112仅显示MmGuide.steps/confirmations；执行器P091/装配P089每次动作前新map/新rev重查保护/占用/MM状态，不缓存旧verdict；owner guard同一实例两侧共享，切换需REPLACE_OWNER+更新rev；native执行玩家自行操作，RTS不写NBT/不模拟右键/不扣料。
- 未实机：真实MM/MC/GT/StructureLib/NBT/config/world reader/实际执行/回滚/修复均未做。
```

## 下一步

- 交总控终审；若需接口命名/严格对齐口径/证据适配修正，只在本包写集内追加，不改P100/API/P086/旧源；未自行merge/push。
