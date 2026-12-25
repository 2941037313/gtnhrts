# P039/P045 · NavigationService 集成兼容 hotfix — 交接

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS（真实 Minecraft/Forge/世界/输入未实机） · DONE_PENDING_MERGE**。只桥接已合入 P039 planning 与 P045 execution 的冻结 C03 `NavigationService` 委托缺口；不改 API/接口、不新增第二套规划器/执行器、不改 P045 语义、不接真实主线程启动。
- 分支/worktree：`pkg/P039-navigation-service-fix` @ `.agents/worktrees/P039-navigation-service-fix`；旧 P039/P045 分支不动。
- 合法基线：**`rewrite-v2@10a6bdc0`**（docs overnight/blocker assignment；代码 `59e2e3b1`，含已合入 P045 `338775be`、P059 等）。
- 提交：`79e5eb24 fix(r2-nav): wire DefaultNavigationService to P039 planner and P045 execution`（新增 **1** 生产类）；`2408357a test(r2-nav): cover NavigationService plan, start, execution, cancel, yield and failure mapping`（新增 **1** r2Test 类）；整改 `98acc68b fix(r2-nav): cancel only owned active handles and evict terminal navigation handles` + `de4f55ce test(r2-nav): protect external execution handles and cover concurrent cancel lifecycle`（7用例）；docs本交接/P039/P045交接/README。
- 实际新增写集 hotfix **17? 否：2源文件**：`src/rtsAutomation/java/com/gtnhrts/rts/automation/nav/world/DefaultNavigationService.java` **1**；`src/test/java/com/gtnhrts/rts/automation/nav/NavigationServiceIntegrationTest.java` **1**。只docs追加更新 P039/P045交接/README；无 API/interface/build/CI/P003/P039既有11类/P045 exec/旧码/语言资源修改；无额外fake文件/占位/跳过。
- 最后更新：2026-12-25 22:20（Asia/Hong_Kong）

## 实际冻结接口与偏差核对

- 已读实际 `api.nav.NavigationService`：`Path plan(NavigationRequest request); NavigationHandle start(NavigationRequest request, Path path); void cancel(String requestId);` **接口是两参 `start(request,path)`，不是单参 `start(NavigationRequest)`**。未改接口；完整实现三方法，另提供 public 便利重载 `start(NavigationRequest)` 做 plan→delegate/terminal failure。
- `NavigationHandle`：`requestId()/status()/tick()/cancel()/currentPath()`；P045 `PathHandle implements NavigationHandle`，由 `PathExecutionService.start(request,path)` 返回并内部按 requestId 保存；同 requestId 同原 path→同一 handle，不同 path→固定 FAILED `RTS-INT-018` rejected handle；null/失效 path→P045 `PathHandle` FAILED existing 012/007/016。
- P045 `PathExecutionService` 构造入参为 `(PathExecutionConfig,PlayerControl,WorldQuery,InputOwnerSource,SyntheticInputPort,NavigationService planner,PathExecutionDiagnostics)`；`planner` 只供 PathExecutor→RerouteController 卡住/偏离时调 `NavigationService.plan`。P045 `PathExecutor` 处理 tick/status/currentPath/cancel/yield/AT_STANDING/失败。
- P039 既有唯一 plan 端：`NavPlanningFacade(Clock,NavShapeSource)` / `NavPlanner`；`compileAndPlan(snapshot,request)` 编译快照形状再纯 plan。`DefaultNavigationService` 持有真实 P039 facade 并委托 P045 service.start，没有第二个 A* 或第二个 PathExecutor。

## `DefaultNavigationService`（P039拥有的唯一热修 `NavigationService` 生产适配）

- `public final class DefaultNavigationService implements NavigationService`（唯一非测试实现）；零MC/Forge/Gson/IO/墙钟/随机/线程/static mutable；实例字段 final 除实例级 started map 由私有 lock 保护（无全局状态）。
- 嵌套 `@FunctionalInterface ExecutionFactory { PathExecutionService create(NavigationService planner); }`。
- 构造：
  1. `DefaultNavigationService(NavPlanningFacade planning, PathExecutionService execution)` 直接注入已构建 delegates（均非null）；调用方须保证 execution 的 planner 已回指本 adapter（注入时用工厂更安全）。
  2. `DefaultNavigationService(NavPlanningFacade planning, ExecutionFactory factory)` 先保存 planning，`factory.create(this)` 构建 P045 时把**同一个 adapter**作为 planner，再保存 final execution；避免双向构造循环和setter/wire阶段可变字段。factory只构造勿回调start；factory null/返回null→IAE。
  3. `wire(Clock,NavShapeSource,ExecutionFactory)` = `new NavPlanningFacade(clock,shapes)`+factory；`live(Clock,ExecutionFactory)` = `NavPlanningFacade.live(clock)`（真实MinecraftNavShapeSource入口，仅构造，真实MC运行未验）。
  4. `planning()`/`execution()`只读访问器；`handle(requestId)` Optional只查询经本adapter启动且仍active的handle；terminal handle被机会式移出跟踪表（实现自审/整改后）。
- **`plan(NavigationRequest)`**：null→IAE；委托 `planning.compileAndPlan(request.snapshot(),request)`，返回真实 P039 Path（PLANNED路径/已有C03失败诊断/稳定pathId `nav:<requestId>:<generation>`，无伪成功）；若 shape编译等 RuntimeException（不向UI/调用方泄异常文本）或返回null，返回 FAILED Path：同 pathId/generation、`worldRevision=request.snapshot.revision`、nodes空、standingSpot null、target原样、observation=snapshot.observation、diagnostic `RTS-INT-007`（已有 C03 STALE）。不改输入、不移动/预留/执行；可由 P045 RerouteController 工作线程/主线程调用，纯规划无共享可变map访问。
- **`start(NavigationRequest request, Path path)`（接口两参实现）**：null request→IAE；path原样交 `execution.start(request,path)`（委托不重造PathHandle），成功返回 P045 创建的同一 `PathHandle` 对象；按requestId用putIfAbsent只记住首个仍active的handle；terminal返回/rejected不登记，同键幂等/不同path被P045拒018时不会覆盖原active handle，取消仍找原handle。执行委托若抛 RuntimeException，边界转 terminal `FailedHandle` FAILED diag `RTS-INT-013`（既有 P045 STUCK code），不泄异常/不伪成功。无效path/null由真实P045返回它的FAILED PathHandle（保持P045语义，不预判伪造）。
- **便利重载 `start(NavigationRequest request)`**：先`plan(request)`；仅当 `status==PLANNED` 时调用 `start(request,planned)` 委托真实 P045并返回其同一 PathHandle（可触发执行）.planning返回FAILED/非PLANNED时**不启动P045执行**，返回 terminal `FailedHandle`，statusFAILED、currentPath保留真实 planning失败Path（如001/002/003/007/016及nodes空/standing null），tick/cancel no-op、不会伪成功/发旧输入；null request IAE。
- `FailedHandle`为private static终态 handle holder（不是服务/A*实现）：requestId冻结、status固定FAILED、currentPath冻结失败Path、tick/cancel no-op（保留FAILED，与P045 terminal cancel no-op一致）。
- **`cancel(String requestId)`**：null/空 no-op；仅取消本adapter `started` map记录且仍active的由本service启动handle；**严格不查/不调用 `execution.handle(requestId)`**，未知id/外部直接经P045 `execution.start` 创建的handle一律no-op，绝不干扰。已知active调用真实 `cancel()`（P045释放输入/status CANCELLED/diag017）；terminal handle不重写状态并移出跟踪表。并发/重复cancel同一handle由P045同步保证只一次终态/诊断。
- **取消/让出/到达/失败边界均归P045**：adapter不自动resume、不改control/owner、不挑战P045 guard；yield011/ownership014/emergency017/P045 failure013/unsupported016等均经真实PathHandle传播。

## 集成验证（neutral fake WorldQuery/input + 真实P039 `NavPlanningFacade/NavPlanner` + 真实P045 `PathExecutionService/PathHandle/PathExecutor/RerouteController`）

- 新 `NavigationServiceIntegrationTest` **7 @Test全绿**，包`com.gtnhrts.rts.automation.nav`，复用既有P045测试的public neutral `PathExecutionContractTest.Fixture`（真实P019 ControlStateMachine/真实P045 fake ports），不启动MC/Forge/GL/线程/墙钟。neutral `NavShapeSource`只把 loaded nonpassable快照格给满立方（ground/machine），passable air空盒；P039真实A*规划出 `START(0,64,0)→(1,64,0)→FINAL(2,64,0)` WALK三节点。测试target maxReachMm=1500：4500默认下真实planner正确判断START已可达而只返起点；1500令相邻FINAL为唯一可达目标，强制多步路径并验证P045 StandingVerifier最终AT_STANDING。
- `planThenStartDelegatesRealPlannerAndP045AndReturnsTheSamePathHandle`：真实plan PLANNED/pathId nav:walk:1/gen1/rev7/三WALK节点/FINAL stand/diag null/确定性相等；one-arg start返回 `PathHandle` 且 `assertSame` 与factory创建的 PathExecutionService.handle("walk")、adapter.handle；两参 start同plan/one-arg重试均同一对象；tick→MOVING currentPath状态/pathId/nodes保持、真实P045合成forward事件经fake port只合成；移NODE1 tick→MOVING/release node-reached；移FINAL tick→AT_STANDING/diag null/release at-standing/不声称开窗；terminal tick no new；AT_STANDING后`navigation.handle("walk")`为空已移出跟踪。
- `realStuckRerouteCallsAdapterPlanThroughTheInjectedExecutionCyclesWithoutRecursion`：真实 `PathExecutor` stuckTicks2第二次tick触发 `RerouteController→adapter.plan`，内部真实P039从当前feet/snapshot重算成功，不递归/不死循环/无STUCK诊断/旧P045 stub planCalls0；release reroute、当前pathId/nodes/worldRevision7不变且MOVING；移NODE1/FINAL后到达AT_STANDING。直接证明构造工厂循环引用实际运行可用。
- `cancelByIdCancelsTheDelegatedHandleReleasesInputAndStopsFutureTicks`：one-arg启动tick MOVING后`cancel("cancel")`→handle/currentPath CANCELLED017、真实P045释放原因cancelled、不再发事件/重复cancel/unknown/null/empty安全，诊断只1；不同path复用同request id→P045 FAILED018且adapter保留原active handle，cancel仍取消原handle到CANCELLED；外部直接经`PathExecutionService.start`创建的MOVING handle，adapter `cancel(sameId)`严格no-op不取消/无CANCELLED诊断/无输入释放，外部handle可自行cancel。
- `manualOwnershipYieldAndEmergencyStopRemainP045SemanticsWithoutAutoResume`：MOVING后`PlayerControl.requestPlayerOwnership(MANUAL_INPUT)` tick→YIELDED011/无新事件/release guard/ControlOwner.PLAYER；再tick仍YIELDED不自动恢复；cancel yielded不重写terminal。emergency stop场景→YIELDED017（diag CANCELLED）停发事件/release guard/不改STOPPED。
- `planningAndExecutionFailuresMapToExistingStatusesAndNeverFabricateSuccess`：target缺失→真实P039 plan FAILED002 nodes空 standing null pathId稳定；one-arg FAILED handle保留002且tick不启动P045无输入/无执行handle；两参接口start(missing,failed)仍委托P045返回PathHandle FAILED（P045验证path-not-planned既有码）无输入。broken shape source抛`secret raw geometry`→adapter plan FAILED007无异常文本/nodes空；one-arg失败不创建P045 handle无输入。真实P045对含FLY路径接口start(req,fly)→返回PathHandle FAILED016 `RTS-INT-016`无输入；null path→PathHandle FAILED012 `RTS-INT-012`无输入；null构造/plan/start参数IAE。
- **实跑**：
  - `gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --no-daemon --console=plain` → **BUILD SUCCESSFUL**（真实全部已合入模块编译）。
  - `gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.nav.NavigationServiceIntegrationTest" --no-daemon --console=plain` → **BUILD SUCCESSFUL**；整改后 **7/7**，0 fail/error/skip；另总控/副队复核nav.*套件及最终整树回归全绿。
  - 最终源码归档镜像 `gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava r2Check --rerun-tasks --no-daemon --console=plain` → **BUILD SUCCESSFUL in 5m18s**（整改后最终源码归档镜像）；全部compileRts*/compileJava/compileTestJava/rtsPureTest/r2Test实际重跑；`rtsPureTest` **248 classes/1068 tests/0fail,error,skip**（基线1068，本hotfix纯无新增）；`r2Test` **166 classes/723 tests/0fail,error,skip**（基线716+hotfix7）；合计 **1791/1791 PASSED**；既有P039/P040/P045等全部回归绿（含原PathExecution*测试）。
- 静态：生产仅一个非测试 `DefaultNavigationService implements NavigationService`（P045测试里的既有PlannerStub不计生产）；automation新增类只依赖JDK/C03/P039/P045既有公开类，无MC/Forge/IO/static mutable；无语言资源新增；未改build/API/旧代码；未实机/未打包。

## Caveats / 未实机 / 给后继

- **BLOCKED_MC_TEST_HARNESS**：本hotfix及P045全部执行测试仍是neutral fake WorldQuery/control/input；真实Minecraft世界/Forge输入/键盘鼠标/玩家移动/主线程启动/实际开窗均未运行未实机。真实运行时仍按P039/P045先前披露。`live(clock,factory)`只构造组合；真实默认主线程装配仍由后继P046/P041/P014/服务owner接线，不能把纯合同测试当实机。
- **一参便利重载失败handle口径**：真正冻结接口仅两参start(request,path)；one-arg `start(req)`成功PLANNED返回实际P045 PathHandle（同一对象）；planning FAILED返回private FailedHandle保留原C03失败码而非送进P045被重映射；两参 interface始终直接委托P045（含失败/无效path由P045返回PathHandle及它自己的既有失败诊断）。若后继要求所有失败也产生P045 PathHandle，可只调两参接口start(req,failedPath)，代价是P045把FAILED path视为non-planned/empty并映射为既有012/007。未改P045语义/接口。
- **plan异常降级**：compile/规划RuntimeException→FAILED Path diagnostic RTS-INT-007；正常规划不可达/触距等由纯planner自身返回既有001/002/003/007/012/016/001预算等，不改码；不泄异常原文/坐标。委托start抛Runtime→FailedHandle RTS-INT-013；P045正常返回的失败PathHandle不拦截不改diag。
- **接入范围**：只P039拥有的NavigationService适配/委托与集成测试；未新增真实MC主线程loop/dispatcher，未把adapter注册到Forge/Dedicated/服务端/真实应用；P046/P041必须通过注入此service实例（工厂接线，P045 service需以adapter为planner）并自行live核对窗口/收据，start/AT_STANDING不证明开窗或动作成功。P045既有简化StandingVerifier/真实P040未注入等旧限制保留未改；退出P045的NEED_SHARED_CHANGE仅针对委托缺口，原P045其他caveats仍需总控裁决/后继。
- **未做**：不改P045 code/tests/语言；无API新类型/无第二服务/无静态单例；无网络/持久化/线程/实机/打包；无独立reviewer仅总控终审。

## 回执

```text
P039/P045 NavigationService hotfix 回执（桃酥）：DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS · DONE_PENDING_MERGE
- worktree .agents/worktrees/P039-navigation-service-fix / pkg/P039-navigation-service-fix；base rewrite-v2@10a6bdc0（代码59e2e3b1）；79e5eb24 fix（新增唯一DefaultNavigationService1生产）+2408357a test+98acc68b fix整改（strict owned cancel+terminal eviction）+de4f55ce test（NavigationServiceIntegrationTest最终7）+docs交接/P039/P045/README；旧分支未动，无API/build/CI/P045语义/P039既有生产修改。
- 实际接口三方法 plan/start(req,path)/cancel 全实现；另public start(req)便利重载；ExecutionFactory/wire/live消除双向构造循环；注入真实P039 NavPlanningFacade与真实P045 PathExecutionService/返回同一PathHandle；one-arg PLANNED委托实际PathHandle，失败不启动执行保留原失败码；cancel仅找本service记录的active handle并委托，不查外部P045 handle；terminal移出跟踪表；P045自动reroute实际调adapter.plan。
- 验证：compileRtsAutoCoreJava compileRtsAutomationJava SUCCESS；定向r2Test NavigationServiceIntegrationTest7/7；最终强制镜像 r2Check --rerun-tasks --no-daemon BUILD SUCCESSFUL 5m18s；pure248套件/1068 tests、r2Test166套件/723 tests全0fail/error/skip合计1791/1791旧回归绿；源/测试hash=镜像。
- 已测：real P039 plan多步WALK/one+tow start同PathHandle/PLANNED→tick MOVING事件→NODE1→movement移动最终AT_STANDING/diagnull/不开窗；stuck真实reroute经adapter plan无递归/无stuck；cancel017释放停发/重复/unknown/018复用保留原active handle；外部直接P045 handle不被本service cancel干扰；两个线程同时cancel+8次重复cancel只一次CANCELLED017/一条诊断；终态handle移出跟踪表；yield011 ownership/emergency017不自动resume；target缺失002plan/nonexec、broken facade007不泄原文、接口FLY016/path null012P045拒绝。
- Caveat：真实MC世界/Forge输入/移动/GL/主线程loop未实机仅neutral fake；一参失败FailedHandle保留码vs两参P045重映射已披露；live只组合未注册；P045其他原caveats未改；不改API/build/CI/P045；不自行merge/push，请总控/豆沙终审。复核整改：取消仅本service `started` active handles，不查询/不取消外部P045 handles；终态机会式移出；当前最终HEAD见仓库回执。详 docs/r2/progress/P039-navigation-service-fix.md、P039/P045交接hotfix节、README。
```
