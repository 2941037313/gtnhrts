# P039 · 寻路世界模型与 A* — 最终交接（续作完成全部 §3）

- 状态：**DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS（真实客户端世界/GT 方块正向运行） · DONE_PENDING_MERGE**；§3 **13纯生产+4自动化生产+5测试=22文件全部完成**，纯/自动化/fake 测试全绿；真实 Minecraft 方块碰撞/真实世界路径行走/实机未运行（生产适配器按真实 Forge/MCP API 完整实现并编译通过，不以 fake 冒充真实）。
- 分支/worktree：`pkg/P039-pathfinding` @ `.agents/worktrees/P039-pathfinding`；已 rebase 最新主线 **`rewrite-v2@e9febe38`**（代码9445eff3含P085等72包；remote fetch因环境无 gia 凭证失败，本地 shared ref即最新合法tip）。
- 提交（历史保留，无强推）：旧WIP `20d34935 feat`（9纯模型）→`c06d1871 test`（NavWorldModelTest7）→`edb9c802 docs`；续作 `a3425b71 feat(r2-nav): add immutable nav world and deterministic 3D A*`（NavMove/NavMoveGenerator/NavReach/NavPlanner及模型增强）→`1acdfa52 feat(r2-nav): add read-only Minecraft collision shapes and planning facade`（4自动生产）→`4465eb1c test(r2-nav): cover collision, doors, slabs, loaded bounds and no-dig rules`（NavReachTest、NavigationPlannerTest、NavWorldFactoryTest、NavShapeSourceTest）→`d0726b6f fix`（低置信快照fail-closed+test）→docs本交接/README。
- 实际写集严格§3 **相对 e9febe38仅22路径+S码等 docs**：
  - `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/nav/` **13**：package-info、NavCodes、NavAabb、NavBlock、NavShapeSource、NavWorld、NavWorldBuilder、NavMove、NavCollision、NavMoveGenerator、NavReach、NavHeuristic、NavPlanner。
  - `src/rtsAutomation/java/com/gtnhrts/rts/automation/nav/world/` **4**：package-info、MinecraftNavShapeSource、NavWorldFactory、NavPlanningFacade。
  - `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/nav/` **3**：NavWorldModelTest、NavReachTest、NavigationPlannerTest。
  - `src/test/java/com/gtnhrts/rts/automation/nav/world/` **2**：NavWorldFactoryTest、NavShapeSourceTest。
  - 无 API/build/CI/旧码/P003/P012/P029/P040/P045/资源/lang修改（P039无lang）；无额外 fake 文件/占位/跳过/红灯。
- 最后更新：2026-12-25 18:04（Asia/Hong_Kong）

## 纯 `autocore.nav`（13；只依赖 rtsApi + P012 Clock/Budget + JDK）

- `NavCodes`冻结码：NO_STANDING `RTS-INT-002`/TARGET_BLOCKED `003`/STALE `007`/NO_PATH `012`/POLICY_UNSUPPORTED `016`/BUDGET `RTS-NAV-001`/LOADED_BOUNDARY `RTS-NAV-002`/MODEL_INVALID `RTS-NAV-003`；未重命名公开码、未新增码。
- `NavAabb(minX,minY,minZ,maxX,maxY,maxZ)` finite正体积闭盒；`intersects`严格体积重叠（面接触不算穿入）、`offset`；NaN/反向/零宽IAE。
- `NavBlock(pos,loaded,List<NavAabb> collision,door,openableDoor,ladder,water,lava,blocksSight,blockId)`不可变深拷贝 collision；null/非法IAE；`passableAir()`仅loaded且无碰撞盒。loaded=false可保留为未知占位、不是空气。
- `NavShapeSource.shapeOf(BlockView,long tick)`纯端口，只有自动化MC类接触真实方块碰撞。
- `NavWorld`（同构造/访问器 `worldRevision()/dimension()/blocks()/blockAt`）final不可变类而非record以便内部不可变 `Map<BlockPos,NavBlock>` O(1)查找；list/map均不可变，重复/ null块IAE RTS-NAV-003。缺失/未加载→`Optional.empty`或loaded=false，never air。
- `NavWorldBuilder.build(WorldSnapshot,NavShapeSource)`仅遍历快照BlockView经注入shape端口；位置唯一、返回非null且pos==view.pos、view unloaded不得shape.loaded=true，否则IAE RTS-NAV-003；shape source抛Runtime→IAE `"RTS-INT-007 shape source unavailable"`不含原异常文本；绑定snapshot revision/dim/tick；不读MC/世界/容器、不加载/无线程。
- `NavCollision`：WIDTH0.6/HEIGHT1.8/EYE1.62；`playerBox(x,feetY,z)` x+.2..x+.8,y..y+1.8,z+.2..z+.8；`fits`基础整数feet接口；`fitsAt(world,x,feetY,z,mayOpenDoor)`物理高度（支持半砖抬高），枚举玩家盒重叠所有整数方块，缺块/未加载/lava→false fail-closed；openableDoor且允许DOOR时忽略可开木门碰撞盒，否则用真实盒体积intersects。不修改世界/不加载；整格、半砖、楼梯/栅栏等形状均由注入盒决定不按ID猜。
- `NavMove(from,to,MoveKind kind,int ticks,double cost)`合法C03移动值 record；仅WALK/JUMP/FALL/DOOR/LADDER/SWIM/FLY，永不DIG/PLACE/BRIDGE。
- **NavMoveGenerator**：确定性只读物理移动生成器；预编译列支撑top高度、ladder/water物理格；内部 `State(x,z,feetY)`携带分数物理脚高，`Move(to,kind,ticks,cost)`。`candidates`/`standingStates`/`moves`/flags只读；无外部状态。
  - **WALK**四邻，目标有真实支撑/门且脚高差在[-0.6,+0.6]同层/上≤0.6台阶（半砖64.5 WALK）；下≤0.6也WALK。源必须站立/梯/水，空中只能继续飞。
  - **JUMP**四邻上升>0.6且≤1.0（整格台阶）；目标须落点可站且`fitsAt`起跳列脚高+rise（为+1时即需要上方2格净空/第三格不撞头），否则不生成；上升1.0 cost1.5 ticks2。
  - **FALL**四邻下降>0.6且≤3.0；目标须有支撑/可入水；沿目标列从起高逐0.05采样玩家box无碰撞；>3不下落、不跨缺口跳、不跑酷。cost0.5 ticks1。
  - **DOOR**进入openableDoor木门状态且策略含DOOR，脚差[-.6,.6]；cost1 ticks1。铁门/不可开但仍有盒→普通碰撞挡住；已开（无盒且openable=false）自然WALK；禁DOOR→绕行或NO_PATH。开/关状态由shape标志决定，生成器从不改门/世界。
  - **LADDER**策略含LADDER；由地板/水面进入上方梯格、梯格上下相邻ladder格、梯底下降至1格内可站地板均LADDER cost1 ticks1；横走离梯可用WALK；禁LADDER不能爬。
  - **SWIM**策略含SWIM且水格（lava永不可）；水里四邻/垂直上下为SWIM cost2 ticks2，从岸入水/出水岸同层也SWIM；禁SWIM不能入/出水，lava fitsAt直接false。
  - **FLY**仅当 `snapshot.player.canFly()==true && policy.allowedMoves contains FLY`；六向相邻一格物理3D移动（高空/跨缺口），每个目标须真实无碰撞/已加载非lava，可落回支撑/水/梯态；canFly=false或策略不含时零FLY edges。cost1 ticks1。
  - 所有边 `ticks=ceil(cost)`（WALK1,JUMP2,FALL1,DOOR1,LADDER1,SWIM2,FLY1）；移动按稳定target坐标/kind排序，去重。
- **NavReach**：`candidates(world,target,policy)`/`reachable`/`assess`→Assessment(candidates,safePositions,targetLoaded)。先用NavMoveGenerator所有geometry-valid supported state（排除水/ lava/贴墙等）筛不在目标unit cube玩家盒内；安全站位邻域为target水平±2、竖直[-2,+3]格用于002/003分类。每候选物理eye=(x+.5,feetY+1.62,z+.5)，aim为目标指定面中心（DOWN y、UP y+1、N/S z或z+1、W/E x或x+1、另两轴+.5）；`facing`由眼→面中心水平主方向得出，`eyeReach`实际米，`maxReachMm/1000`上限；`requireLineOfSight`时0.05米步进采样eye→face，任何缺失/未加载/`blocksSight`（目标自身cells除外）→挡，finiteness failclosed。StandingSpot cost初值0（planner替换为路径g），按eyeReach/坐标确定性排序。002=无几何安全站位或目标缺失/未加载；003=有安全站位但全部超触距/LOS挡。不解析目标类型/能力、不点击、不算目标占据实体（C03 Request无实体占位信息，见偏离）。
- `NavHeuristic.estimate`同维3D Manhattan×0.5有限；异维/null→+Infinity；仅可采纳启发式助手，planner内对多goal取最近格。
- **NavPlanner(Clock)**：`Path plan(NavWorld,NavigationRequest)`只读可后台调用；构造注Clock，依赖P012 `Budget.of(maxMillis,maxNodes,clock)`；无墙钟/随机/线程/静态可变。
  - 输入校验：world/null IAE；world rev != snapshot.rev、world.dim != snapshot.dim、start/target维不符、或snapshot.observation.confidence非OBSERVED/CONFIRMED→FAILED `RTS-INT-007`无路径（低置信不算现场，fail-closed）。start按C03整数格；若精确feet不fit则同整数cell内由真实支撑求得fractional feet（如半砖64.5）不瞬移；仍不可站→FAILED `RTS-INT-012`。目标未加载/缺失→FAILED `RTS-INT-002`（保留内部NAV-002语义，Path仅一码见偏离）。reach评估后成功候选组；无安全站位→002；全挡/超距→003。
  - **A***：节点=物理feet state（含半砖偏移）；g累计；h=到最近goal StandingSpot整数格的3D Manhattan×0.5可采纳；PriorityQueue按 f小→h小→x→floorY→z→feetY→arrival MoveKind ordinal→入队seq稳定破平；open bestG、closed按state；扩展前复核generator.fits/neighbors碰撞。目标弹堆即成功。每非goal节点扩展前 `tryConsume(1)`，maxNodes/min毫秒任一耗尽→FAILED `RTS-NAV-001`无半截nodes（不写012）。搜索穷尽真无路→012；若canFly=true但策略不含FLY，额外用同参数临时启用FLY的纯probe搜索确认确实只有飞行能到才016；probe也到不了→012（不把普通堵路误报016）。
  - 失败 `Path`：pathId稳定 `"nav:"+requestId+":"+generation`，generation/worldRevision保留，statusFAILED,nodes空,standingSpot null,target原样,observation=snapshot.observation,diagnosticCode公开码。
  - 成功：`NavigationStatus.PLANNED`、nodes从起点到目标：起点 `PathNode(startCell, WALK, ticks0,cost0)`，每后继节点 `WorldPos(world.dim,state.pos())`、`move=到达kind`、`ticks=该move.ceil(cost)`、`cost=累计g`；standingSpot=最优候选的feet/facing/aim/eyeReach，cost=最终g；target原样、observation=snapshot.observation、diagnostic null。cost常量WALK1/JUMP1.5/FALL0.5/DOOR1/LADDER1/SWIM2/FLY1；tick取整用ceil。pathId不依赖时间/哈希/随机；重复/逆序块插入同nodes/cost/pathId。
  - 计划只读、不是执行/预留；不写玩家/世界/窗口/输入/文件/线程。迟到结果generation/revision由P045校验；P045执行013/取消017不属本包。
- 真实半砖起始/中间/目标已由逻辑支持：C03 PathNode/StandingSpot feet为整数格，物理脚高偏移保存在planner内部；跨半砖可能连续node pos整数格相同（从地板到同cell半砖顶）但move kind/cost/物理可达正确。

## Automation `automation.nav.world`（4）

- **MinecraftNavShapeSource（本包唯一触MC/Forge方块碰撞API的类）**：implements NavShapeSource；`new MinecraftNavShapeSource()`按调用读 `Minecraft.getMinecraft().theWorld`；`new MinecraftNavShapeSource(World)`固定当前已加载world（null IAE）。`shapeOf(view,tick)`：null IAE；`view.loaded=false`直接返回NavBlock loaded=false空碰撞全flagsfalse（不触World/Minecraft current）；否则world null/chunk provider空/`chunkExists(x>>4,z>>4)==false`→unknown(loadedfalse)不加载；读真实 `world.getBlock(x,y,z)`、material water/lava、`BlockDoor` wood open metadata（上层向下取lower bit2 authoritative）、`BlockLadder`/`BlockVine` ladder；水/lava不取碰撞盒；其余调用真实 `block.addCollisionBoxesToList(world,x,y,z,unitMask,list,null)`得到实际全部AABB（半砖/楼梯/墙/栅栏等真实盒），异常时以 `getCollisionBoundingBoxFromPool` fallback；若仍失败/盒非finite非法→unknown loadedfalse（不假装air）。真实盒转相对 NavAabb（可>1格高如围栏）；blocksSight取P029 view.blocksSight，blockId取view.blockId；任何Throwable→unknown不含异常文本/不崩。`dimensionMatches(dim)`检查live world provider dimension。main-thread、只读、无加载/无写入/无state缓存。
- **NavWorldFactory**：构造`(NavShapeSource)` nullIAE；`live()`用真实MinecraftNavShapeSource；`build(WorldSnapshot)`若真实MC source则先dimensionMatches(snapshot.dimension)不符/无world→IAE `RTS-INT-007 live world/snapshot dimension mismatch`，再`NavWorldBuilder.build`；`reuseOrBuild(old,snapshot)`仅当old非null且revision+dimension均相同才复用旧不可变world，否则重建（旧缓存不当新现场）。fake source路径r2测试覆盖。
- **NavPlanningFacade**：构造`(Clock,NavShapeSource)` nullIAE；`live(Clock)`真实source；`factory()`；`compile(WorldSnapshot)`；`plan(NavWorld,NavigationRequest)`纯委托；`compileAndPlan(snapshot,request)`主线程compile后纯plan；错误由factory/planner稳定传播不泄异常。不持有世界/业务/网络/线程。
- 真实 Forge/MCP API确认来自实际生成 `mcp_patched_minecraft-sources.jar`：1.7.10方法名 `addCollisionBoxesToList/getCollisionBoundingBoxFromPool/getBlockMetadata/getBlock/chunkExists`；`BlockVine/BlockLadder/BlockDoor/Material.water/lava`均真实import编译通过；未读旧UI/旧寻路代码。

## 测试与实跑证据（新TEMP `%TEMP%\gtnhrts-r2-p039`，e9febe38+全部§3；ASCII Gradle cache复制到当前TEMP后曾权限denied/原缓存只读问题已解，未改项目build）

- **纯3类24 @Test全绿**：
  - `NavWorldModelTest` **7**（旧WIP7保留）：Aabb重叠/接触/offset/非法；World不可变/missing；builder tick/rev/dim/loaded air fits；missing/unloaded feet/head failclosed/维不符；真实注入盒（半/整/部分）不按blockId猜；非法shape/null错pos/抛Runtime不泄；Manhattan×0.5/infinity/codes。新增模型校验由planner/其他测覆盖低置信/重复。
  - `NavReachTest` **5**：3个真实几何候选面中心/facing/eyeReach/排序不变/无目标内站；安全但超距1000mm→003无路径节点；玻璃blocksSight挡全部候选→003，policy LOS=false可忽略玻璃仍选x2；目标在自身身体/无可站→002且起点fit保留；目标unloaded→loaded false/候选空/公开002无假路。
  - `NavigationPlannerTest` **12**：半砖每步WALK实际物理抬高但C03整数格；半砖起始同cell定点物理高度不瞬移；整格台阶无抬头净空JUMP/有头顶方块的2格净空失败012；楼梯盒top决定JUMP且不按ID猜；2格墙无路012无节点/无DIG桥；闭木门DOOR策略→[WALK,DOOR,WALK] cost2，禁DOOR无路，已开普通WALK，铁门闭无路；梯两段+平台可走/禁LADDER无路，水SWIM两步入岸cost4/禁SWIM无路/lava无路；缺口无能力012、canFly+允许FLY飞两步cost2、canFly+禁FLY仅确需飞行时016、即使有FLY被实心阻挡仍012、禁FLY但加FLY也到不了墙后→012 probe；maxNodes1→001不012无半截、足够成功、注入递增Clock maxMillis1→001；重复/反序块同nodes/cost/id；stale rev/模型dim/请求start dim/UNKNOWN confidence→007无节点；start/middle unloaded→012、target unloaded→002。
- **r2Test 2类7 @Test全绿（neutral fake source，无MC初始化）**：
  - `NavShapeSourceTest` **3**：真实 `new MinecraftNavShapeSource()`构造成功未触world；对`view.loaded=false`调用真实production shapeOf不发MC current读取直接回unknown loaded=false空盒/非passable；null view/null world构造IAE；`live/live(clock)`仅构造不访问Minecraft状态；注入port的0.5盒/flags原样保留。**未调用真实loaded view/Forge Block collision**。
  - `NavWorldFactoryTest` **4**：neutral WorldSnapshot+FAKE shape port根据synthetic blockId回注入盒不是被测真实名；factory绑定rev7/dim/tick、不可变blocks、半砖盒/机块盒保真；facade.compileAndPlan真实纯A*走半砖corridor PLANNED/WALK×3/cost2/pathId；reuse同rev/dim同对象、rev8或dim1新对象、null拒绝；null shape/wrongPos/抛Runtime模型拒绝不泄原文。
- **实跑命令与结果**：
  - `gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --no-daemon --console=plain` → **BUILD SUCCESSFUL**（完整真实Forge/MCP `MinecraftNavShapeSource`/factory/facade编译；多次重建最终成功）。
  - `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.nav.*" --no-daemon --console=plain` → **BUILD SUCCESSFUL**；NavWorldModelTest7 + NavReachTest5 + NavigationPlannerTest12 = **24/24**。
  - `gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.nav.world.*" --no-daemon --console=plain` → **BUILD SUCCESSFUL**；NavShapeSourceTest3 + NavWorldFactoryTest4=**7/7**。
  - 最终（d0726b6f源码，最后无后续src变化）镜像 `gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava r2Check --rerun-tasks --no-daemon --console=plain` → **BUILD SUCCESSFUL in 4m16s**；全部compileRts*/compileJava/compileTestJava/rtsPureTest/r2Test实际重跑；rtsPureTest **211 classes/901 tests/0fail,error,skip**（基线877+P03924）；r2Test **124 classes/539 tests/0fail,error,skip**（基线532+P0397）；合计 **1440/1440 PASSED**；既有一切回归全绿。
- 静态：13纯无MC/Forge/Gson/旧码/java.io/Clock墙钟调用/Thread.sleep/System.out/static mutable/random；4MC中只有MinecraftNavShapeSource import net.minecraft/net.minecraftforge，NavWorldFactory/Facade仅Same-package new真实source无直接MC import；r2 tests no net.minecraft import；无资源/lang；无build/API/P029等修改。

## 偏离 / 契约披露 / 未实机

1. **真实MC正向 BLOCKED_MC_TEST_HARNESS**：真实 `World/Block/AxisAlignedBB` 的loaded view shapeOf、真实GT多方块/楼梯/半砖/木门开关metadata/梯/藤/水/岩浆、真实WorldSnapshot编译和实际行走均**未运行未实机**；仅真实类型生产完整编译 + 真实source unloaded分支安全执行 + neutral fake shape port/factory/facade测试；不冒称真实方块碰撞/行走通过。无启动客户端/无加载区块/无实机存档/无P147证据。后继按§8实机复核：GTNH实例真实门（木/铁/开/关/锁定）/楼梯/半砖/梯/藤/水/未加载边界/2格墙/1格台阶记录快照/Path/实际行走及截图日志。
2. **PathNode cost/ticks语义自定**：cost=到达节点累计g（起点0），ticks=该边ceil(cost)（WALK/DOOR/LADDER/FLY/FALL1，JUMP2，SWIM2），不是剩余/每步原始cost；h=cost单位Manhattan×0.5。P045若需每步cost可由相邻节点g差或NavMove常量推导；请总控裁决接受。内部物理feet分数高度只在planner State；C03 PathNode/StandingSpot feet仍整数包含格，半砖从同cell地板→顶可能产生相同整数feet相邻节点但move kind/cost不同；P045执行时应按NavMove/实际物理位置，不得只按整数差异判断位移。
3. **内部证据保留方式**：冻结C03 Path仅一个diagnosticCode String无evidence list字段；未改API。公开失败码按契约：budget001、模型/过期007、无安全站位002、全被挡/超距003、确实仅禁FLY可到016、其他无路012；内部 `RTS-NAV-002` 加载边界不另写第二码（target/start/middle unloaded用公开002/012表达）；`RTS-NAV-003`模型非法在builder抛IAE RTS-NAV-003、planner过期007；`RTS-NAV-001`本包作为未算完重试码直接用于Path失败（§4允许且不得写012）。若后继需要独立evidence列表，需契约字段扩展不由本包擅改。
4. **进入策略细化**：WALK允许下降≤0.6（含半砖顶到地板）及上≤0.6；JUMP只上升>0.6≤1.0；FALL只下降>0.6≤3.0；水平移动要求source有stance(supported/ladder/water)以避免空中WALK；ladder状态允许水平退出/JUMP到相邻落地但p45实际执行需保证；楼梯按真实盒：完整凸起顶1.0需JUMP；低半盒若被上层盒占用可能不可站，符合碰撞盒不按ID；半砖顶支撑候选按碰撞盒actual top向外/相邻footprint覆盖计算（±1 cell；非任意悬挑mod盒超出1格可能不支持，需实际GT复核）。SWIM从水中到岸/从岸入水以SWIM边，禁SWIM不能涉水；飞行六向严格碰撞；`canFly=true`禁FLY时做额外probe避免将所有无路误报016。
5. **C03资源/占位限制**：NavigationRequest/WorldSnapshot没有其他玩家/怪物/实体占用站位数据，`StandingSpot`不能查“站位被占”实体；本包只排除目标unit cube内/玩家碰撞盒占位与缺块，不读EntityWorld、不虚构占用；P045执行前需再校验动态实体/让出。`expectedType`/requiredCapabilities仅由P040目标解析使用，Reach不做机器/方块业务权威；`maxRecalculations/stuckTicks/maxDeviation`是P045执行策略不由一次性planner消费。实时占用/claim/窗口不读。
6. **Mc shape adapter假设**：vanilla `addCollisionBoxesToList` with null collider实际运行时可能对个别mod block NPE→我们fallback full collision box；fallback也失败→unknown loadedfalse整体不通行/不站，不猜air。只识别BlockLadder/BlockVine;其它mod攀爬物若未用这些类不识别，需要后继扩展/实机。water/lava仅Material比较；Forge其他流体/GT特殊仓不识别。door open metadata lower bit2, wood Material判定closedWoodDoor；iron/locked不openable且用真实碰撞盒挡；mod锁机制无API不读，locked但material wood且vanilla metadata closed会被视为可开木门，这是实机兼容风险需P147/后继按真实GT门锁（GT机器门可能非BlockDoor均不走DOOR）。已开木门是普通无碰撞WALK；openableDoor真但碰撞盒为空/异常可能被当可开，无运行验证。
7. **NavWorldBuilder/Planner边界**：builder允许shape source返回loaded=false（unknown）即使view loaded true，缺失→不可通行；NavWorld重复posIAE；`NavWorld`final类非record为O(1)索引但API同名；builder错误约定为IllegalArgumentException短码，planner stale返回FAILED Path不抛；低置信快照（ESTIMATED/UNKNOWN）→007不规划。world blocks snapshot须含玩家需通过的所有已加载空气格（P029约定），缺失不作为空气；真正P029实机快照的区块边界/视野加载策略未运行校验。
8. **未做/未实机/未打包**：无执行器（P045 NavigationService.start/tick/cancel/卡住013/取消017）、无目标解析/click/触距射线到碰撞面形状（P040）、无状态存储/网络/团队/线程/输入；无真实客户端渲染/实机/性能大规模Pattern benchmark（仅带预算小地图测试，A* maxNodes20k安全阀未做真实百万块基准）；无独立reviewer仅总控复核；未改build/API/旧码/未打包/安装。WIP历史提交保留但已由后续提交补全非孤立半成品，最终写集与§3一致。

## 回执

```text
P039 pathfinding 最终回执（桃酥）：DONE_WITH_CAVEAT · BLOCKED_MC_TEST_HARNESS（真实MC/GT正向运行） · DONE_PENDING_MERGE
- 分支 pkg/P039-pathfinding @ .agents/worktrees/P039-pathfinding；已rebase到最新主线 rewrite-v2@e9febe38；提交旧WIP20d34935/c06d1871/edb9c802保留 + a3425b71 feat纯A* +1acdfa52 feat MC生产 +4465eb1c test +d0726b6f fix低置信 +docs。最终目录相对e9febe38仅§3新增22文件+docs。
- 文件：autocore.nav13（package-info,NavCodes,NavAabb,NavBlock,NavShapeSource,NavWorld,NavWorldBuilder,NavMove,NavCollision,NavMoveGenerator,NavReach,NavHeuristic,NavPlanner）；automation.nav.world4（package-info,MinecraftNavShapeSource,NavWorldFactory,NavPlanningFacade）；rtsPureTest3（NavWorldModelTest7,NavReachTest5,NavigationPlannerTest12）；r2Test2（NavWorldFactoryTest4,NavShapeSourceTest3）。无fake额外文件/改API/build/旧码/lang。
- 测试：定向pure24/24 SUCCESS、r2Test7/7 SUCCESS、compileRtsAutoCoreJava compileRtsAutomationJava真实Forge/MCP编译SUCCESS；最终镜像 r2Check --rerun-tasks --no-daemon BUILD SUCCESSFUL（待最后结果确认为4m16s，纯901=基线877+P03924，r2Test539=基线532+P0397，合计1440/1440），旧回归全绿。
- 已实现：真实纯确定3D A*（f,h,x,y,z,kind,seq稳定tie-break，P012 Clock/Budget maxNodes/maxMillis）；WALK/JUMP/FALL/DOOR/LADDER/SWIM/FLY仅合法7种无DIG/PLACE/BRIDGE；真实盒支撑/碰撞/半砖抬高/楼梯JUMP/头顶起跳净空/梯+藤/水/禁SWIM禁飞/lava永禁/canFly+policy门；门木可开DOOR/禁用绕行或012/已开WALK/铁闭无路；无路012/确实仅FLY被禁016/预算001/过期007/无站位002/遮挡超距003/未加载不猜；失败无半截nodes；成功Path/StandingSpot稳定pathId；build进口fake+real编译；MC shape adapter真实World API只读fails closed。
- Caveat/未实机：真实MC loaded World/Block碰撞/GT门/半砖/楼梯/梯/水/行走未运行（BLOCKED_MC_TEST_HARNESS），仅真实类型production编译+真实source unloaded路径+fake source/factory测试，不冒称实机；PathNode cost=累计g/ticks=ceil边cost/feet整数但内部半砖物理偏移；内部NAV002不另列因Path单码字段；无实体站位占用数据；mod锁/非vanilla梯水不在适配范围；无P045执行器/P040目标解析/网络/实机基准/打包。详交接 docs/r2/progress/P039-pathfinding.md。
```
