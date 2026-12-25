# P039 · 寻路世界模型与 A* — WIP 评估交接（PARTIAL / BLOCKED_FULL_PLANNER）

- 状态：**PARTIAL WIP · 不按完整 P039 DONE、不合入/不计完成**。40分钟时间盒内只安全交付可独立验证的纯不可变几何/世界/碰撞模型子集9生产+1纯测试7；**完整3D A*、移动生成、门/梯/水/飞行/站位射线/预算、MC世界层均未实现**，不提交半成品/红灯/占位。
- 分支/worktree：`pkg/P039-pathfinding` @ `.agents/worktrees/P039-pathfinding`；合法基线实际 `rewrite-v2@563d418`（总控迟到通知写5169485，但创建时shared最新已推进563d418=代码5169485+P069 blocked/P039 reassignment docs；从最新拉出合法）。HEAD含源码 `4d3df2e feat(r2-nav): add immutable nav world, collision boxes and snapshot shape subset`（9纯生产）；`df95652 test(r2-nav): cover immutable nav model, loaded bounds and conservative collision subset`（1纯测）；docs本交接/README。
- 实际新增仅§3子集 **10文件**：`src/rtsAutoCore/java/com/gtnhrts/rts/autocore/nav/{package-info,NavCodes,NavAabb,NavBlock,NavShapeSource,NavWorld,NavWorldBuilder,NavCollision,NavHeuristic}.java` **9**；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/nav/NavWorldModelTest.java` **1**。无API/C03/P029/P012修改、无build/CI/旧码/资源/lang（P039写集无lang）；无额外fake。
- 最后更新：2026-12-25 14:00（Asia/Hong_Kong）

## 已交付的可验证纯子集

- `NavCodes`：C03公开码NO_STANDING RTS-INT-002/TARGET_BLOCKED003/STALE007/NO_PATH012/POLICY_UNSUPPORTED016 + 内部BUDGET RTS-NAV-001/LOADED_BOUNDARY RTS-NAV-002/MODEL_INVALID RTS-NAV-003；不重命名/不新增码。
- `NavAabb(minX,minY,minZ,maxX,maxY,maxZ)` finite闭盒max>min IAE；`intersects`体积重叠（面接触不重）、`offset`；非法NaN/反向/零宽IAE。 
- `NavBlock(pos,loaded,List<NavAabb> collision,door,openableDoor,ladder,water,lava,blocksSight,blockId)`不可变复制；null/非法IAE；`passableAir()`仅loaded且collision空。未加载块可保留loaded=false，不伪装空空气。 
- `NavShapeSource { NavBlock shapeOf(BlockView view,long tick); }`纯端口；只有MC实现可接触真实碰撞箱（本包未写该实现）。
- `NavWorld(long worldRevision,int dimension,List<NavBlock> blocks)`不可变复制、负revision/null拒绝；`Optional<NavBlock> blockAt(BlockPos)`线性只读，缺失/未加载不是空气不是可通行推断。 
- `NavWorldBuilder.build(WorldSnapshot,NavShapeSource)`只遍历快照BlockView调用注入shape端口；校验block非null/位置唯一、shape非null且pos==view.pos、捕获Runtime→IAE `RTS-INT-007 shape source unavailable`不含原始异常文本；其余模型问题IAE带RTS-NAV-003；绑定snapshot.revision/dimension/tick传给shape；不读Minecraft/世界/容器、不加载/不建线程。 
- `NavCollision`：PLAYER_WIDTH0.6/HEIGHT1.8/EYE1.62；`playerBox(BlockPos feet)`=(x+0.2,y,z+0.2)到(x+0.8,y+1.8,z+0.8)；`fits(NavWorld,WorldPos)`维不匹配/null false；枚举玩家体积重叠的所有整数方块格，任何缺失或loaded=false→false保守fail-closed，任何loaded collision盒与玩家盒体积相交→false；否则true。**仅整数格feet，是基础碰撞查询，不包含半砖抬高feet0.5/楼梯auto-step/支撑着地/头顶语义生成；不可当完整站姿判定**。 
- `NavHeuristic.estimate(WorldPos,WorldPos)`仅同维有限曼哈顿距离×0.5（3D），不同维/ null→+Infinity；**未接入任何搜索**。

## 实跑证据

- 合法563d418源码归档+§3覆盖ASCII `%TEMP%\gtnhrts-r2-p039`，ASCII GRADLE_USER_HOME/JDK25/Azul17；未改build/版本/CI、未打包安装、未启MC。
- 定向 `rtsPureTest --tests "com.gtnhrts.rts.test.autocore.nav.*" --no-daemon --console=plain` → **BUILD SUCCESSFUL**；`NavWorldModelTest` **7/7**（Aabb体积/接触/非法；World不可变+missing/unloaded vs loaded air；builder只经shape端口/保留revision/dimension/tick/空loaded air fits；missing/unloaded feet或head不可站/维不匹配；注入碰撞盒而非按blockId猜测/满方块阻挡/常量；null/错pos/返回null/抛Runtime错误不泄密；Manhattan×0.5/维不匹配Infinity/码常量）。说明半砖测试断言整数feet格被其下半盒阻挡（不虚构抬高站位），因此**没有完成C03半砖WALK/楼梯JUMP规则**。
- 最新镜像 **`r2Check --rerun-tasks --no-daemon --console=plain` → BUILD SUCCESSFUL in 4m26s**；全部compileRts*/compileJava/compileTestJava/rtsPureTest实际重跑；`rtsPureTest` **191 classes/822 tests/0fail,error,skip**（基线815+P0397）；`r2Test` **111 classes/501 tests/0fail,error,skip**（P039无r2新增，基线501）；合计 **1323 PASSED/0 FAILED**；既有P016/UI/源/语言回归全绿。P039本包只跑纯子集，`r2Test --tests com.gtnhrts.rts.automation.nav.world.*` 无本包类（未写MC层，没有红灯）。
- 静态：autocore.nav仅api.world/BlockView/WorldPos+JDK，零MC/Forge/旧码/IO/clock/random/线程/static mutable；无资源/lang。 

## 未完成/为什么仅PARTIAL

1. **缺少 §3 4个纯生产**：`NavMove`、`NavMoveGenerator`、`NavReach`、`NavPlanner`。因此没有任何可返回的 C03 `Path`/`PathNode`/`StandingSpot`、没有3D A*、没有WALK/JUMP/FALL/DOOR/LADDER/SWIM/FLY move生成、没有支撑/头部净空/门梯水飞行/确定性tie-break/节点与毫秒预算/取消/路径cost/最佳候选成本/射线/触距/站位候选。**本包当前没有 NavigationPlannerTest/NavReachTest**；不得把它当寻路可用。
2. **缺少 §3 全部4个MC生产**：`package-info/MinecraftNavShapeSource/NavWorldFactory/NavPlanningFacade`；无真实Forge方块碰撞箱/真实门梯半砖楼梯/WorldSnapshot读取/加载态；无`NavWorldFactoryTest`/`NavShapeSourceTest`。真实碰撞几何/实机路径未做未测，不冒称BLOCKED是已运行失败：是时间盒未实现且未尝试无头MC。 
3. **未完成移动/边界规则**：不能走/跳/下落/开门/爬梯/游泳/飞；不挖不放不搭不垫脚不桥接是设计红线但无生成器可验证；无加载边界诊断RTS-NAV-002/未加载目标002/012分类；无预算RTS-NAV-001；无过期revision007检查/维度请求检查（NavWorld本身带rev/dim但planner缺）；无canFly/policy FLY权限；无无路012/策略016；无Path确定性与半截路径禁用测试。这些均未实现，不得据本交接声称边界逐条测试完成。 
4. **当前碰撞模型能力有限**：loaded collision boxes直接按坐标查询整数feet玩家盒，未实现支撑扫描/半砖顶面offset/楼梯step-up/头部逻辑/门状态策略/水梯特殊通行；缺失方块即false保守。仅适合后继作为世界编译/基础碰撞host-agnostic起点。NavWorldBuilder对重复position IAE RTS-NAV-003；source抛Runtime归为RTS-INT-007建模失败；这些细分属WIP自定，后继完整P039可复核。
5. **给后继路线**：可保留本9文件作为模型层，不重造API；需补NavMove/NavCollision扩展/NavMoveGenerator/NavReach/NavHeuristic接线/NavPlanner（Path组装、C03 NavigationRequest生成、预算/稳定tie-break、无DIG/PLACE/BRIDGE）再写MC层；NavCollision需可表示半砖/楼梯支撑与feet抬高，不能仅整数格。P040目标站位/射线、P045 NavigationService/执行卡住013仍归对方。 
6. **未做**：不改C03/P003/P012/P029/P040/P045/API/build/CI/旧源码/旧测试/资源；无点击/移动/输入/开服/团队；无独立reviewer仅总控复核；未实机未打包。与P107同样按WIP归档即可，不合并/不计完成；不占完整P039交付名额。

## 回执

```text
P039 pathfinding 回执（桃酥）：PARTIAL WIP / 不可按完整P039 DONE，不合并/不计完成
- 分支：pkg/P039-pathfinding @ .agents/worktrees/P039-pathfinding；实际base rewrite-v2@563d418（最新docs，代码5169485）；dirty0；4d3df2e feat（9纯生产）+df95652 test（NavWorldModelTest7）+docs交接。
- 实际新增：autocore.nav package-info/NavCodes/NavAabb/NavBlock/NavShapeSource/NavWorld/NavWorldBuilder/NavCollision/NavHeuristic9；rtsPureTest NavWorldModelTest1。只§3子集10文件；无API/build/旧码/资源/lang修改（本包无lang）。
- 验证：rtsPureTest --tests autocore.nav.* BUILD SUCCESSFUL，NavWorldModelTest7/7；最新镜像 r2Check --rerun-tasks --no-daemon BUILD SUCCESSFUL4m26s；pure191套件/822 tests=基线815+7，r2Test111套件/501 tests=P039无r2新增；全0fail/error/skip合计1323/1323，旧回归全绿；源/测试hash=镜像。
- 已交付仅：pure不可变Aabb/Block/ShapeSource/NavWorld/NavWorldBuilder/基础NavCollision/NavHeuristic+码常量；加载缺失/未加载保守阻挡；只经注入Shape端口不读MC；7个纯模型测试。
- 未完成/不冒称：NavMove/NavMoveGenerator/NavReach/NavPlanner4纯生产+全部4 MC生产+NavReachTest/NavigationPlannerTest/NavWorldFactoryTest/NavShapeSourceTest4测试未写；无3D A*、无Path/StandingSpot输出、无门梯水飞行/半砖楼梯移动/支撑抬头/射线触距/站位候选/预算001/无路012/策略016/过期007，无真实MC碰撞/实机。半砖在整数feet仅按下半碰撞盒阻挡，不仿真抬脚。仅作为可验证WIP模型起点，不完整寻路不可用，请总控按PARTIAL归档/安排后继补全；不提交占位/红灯/半成品。
```
