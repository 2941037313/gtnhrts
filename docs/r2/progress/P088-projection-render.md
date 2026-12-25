# P088 · 投影渲染 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_MERGE**（21 个新文件：16 `rtsArchitect` 生产 + 1 `main` Forge 桥 + 4 测试类 14 @Test；无真实客户端/GL 画面验证、无实机）
- 分支 / worktree：`pkg/P088-projection-render` @ `.agents/worktrees/P088-projection-render`
- 基线：从 `rewrite-v2@0e0d7375`（代码 `6ea20468`，含 P087）新建；最终 merge `rewrite-v2@61847e16`（代码 `0b0d3a20`，含 P058/P035/P086 等）；最终 HEAD 见回执
- 执行者：年糕（dsh-3）

## 写集（严格 §3，仅新增 21 文件）

- `src/rtsArchitect/java/com/gtnhrts/rts/architect/projection/**` **16 生产**：`package-info, ProjectionRenderConfig, ProjectionCamera, ProjectionRenderKey, ProjectionFace, ProjectionFrameCursor, ProjectionRenderStats, ProjectionRenderBatch, ProjectionRenderSource, ProjectionRenderSink, ProjectionPalette, ProjectionVisibility, ProjectionRenderCache, ProjectionFramePlanner, ProjectionRenderService, McProjectionRenderSink`。
- `src/main/java/com/gtnhrts/forge/render/ForgeProjectionRenderBridge.java` **1 main 桥**（唯一 `@SubscribeEvent`）。
- `src/test/java/com/gtnhrts/rts/architect/projection/**` **4 测试类 14 @Test**：`ProjectionFramePlannerTest` 5、`ProjectionVisibilityTest` 4、`ProjectionRenderCacheTest` 3、`ProjectionPaletteTest` 2。
- 无新增语言/资源/错误码；未改 `api.*`/C06/P006/P014/P087/P089/P090/build/CI/旧代码/旧测试/其它 docs。`rtsArchitect` 其余 15 生产类纯 JDK+API/P087，仅 `McProjectionRenderSink` 在该 MC-visible 源集使用 Tessellator/GL11/GLContext；main 桥是唯一 Forge 事件类；无静态缓存/单例/线程/随机/墙钟。

## 实现摘要

- **配置/值类型**：`ProjectionRenderConfig(maxCellsPerFrame,maxFacesPerFrame,maxRangeBlocks,cacheEntries,maxCachedCells,renderMatched,renderOutOfRange)`，`defaults()`=(2048,8192,-1,4,65536,false,false)；非正 cell/face/cache 限制经 `effective*()` 回退默认；`configHash()` 稳定覆盖全 7 字段。`ProjectionCamera(eye,yaw,pitch,fovDegrees,viewportW,viewportH)` 纯值。`ProjectionRenderKey(planId,planHash,worldRevision,modelHash,configHash,dimension)` 六字段全参与 equals/cache identity。`ProjectionFace(target,face,argb,status,alpha)`、`ProjectionFrameCursor(nextIndex,emittedCells,emittedFaces,complete)`、`ProjectionRenderBatch(faces,next,stats)`、`ProjectionRenderStats(frames,lastCells,lastFaces,skippedCulled,skippedHiddenFace,cacheHits,cacheMisses,budgetExhausted,stale,hidden)` 均不可变/非负校验。`ProjectionRenderSource { Optional<ProjectionModel> currentModel(); }`、`ProjectionRenderSink { void draw(batch,camera); }` 均为只读/绘制端口。
- **色表 `ProjectionPalette`**：唯一冻结 ARGB：PLACEABLE `0x8022CC55`、ALREADY_MATCHED `0x60A0A0A0`、MISSING_MATERIAL `0x80FFCC33`、BLOCKED `0x80FF4444`、CONFIG_MISMATCH `0x80FF8800`、OUT_OF_RANGE `0x40FFFFFF`、STALE `0x80AA5555`；`argb(status,stale=true)` 对所有状态返回 STALE；`staleArgb()`。`ProjectionFace.alpha` 由 argb alpha 归一化（未分散硬编码色；McSink 仅读 face.argb/alpha）。状态色不复用 P105 主题。
- **可见性 `ProjectionVisibility`（纯函数）**：
  - 先过滤 `reason==CHUNK_UNLOADED`（永不绘，优先于一切开关）；`OUT_OF_RANGE && !renderOutOfRange`、`ALREADY_MATCHED && !renderMatched` 不绘；其余 status（PLACEABLE/MISSING_MATERIAL/BLOCKED/CONFIG_MISMATCH）按后续几何判定；畸形相机（fov≤0/≥180、NaN/Inf、viewport≤0）不绘。
  - 距离：`squaredDistance(eye GridPos整数, target格中心)` 欧氏平方，`> maxRangeBlocks` 不绘；`maxRangeBlocks<0` 不限（逐字 §5 口径，未开方）；`range=0` 仅 eye 与格中心重合才可能通过（实际整数 eye 对格中心通常全隐藏）。
  - 视锥：yaw0→+Z、yaw90→-X、pitch正→向下；竖直 FOV+aspect 构建左右/上下/近/远六平面；AABB=[x,x+1]×...保守测试（**所有角都在某平面外才裁剪**，ε容忍边界部分可见，绝不误裁仅中心出界的格子）；近平面过 eye、远平面1e9；`WORLD_UP`仅常量。`isCameraValid/isInDistance/isInFrustum/cellVisible/isVisible/isFrontFacing/selectFaces/visibleFaces/neighbor/normal/faceCenter` 为可测 public 纯函数。
  - 面级：`visibleOpaqueTargets` 为本帧通过 `cellVisible` 的全部模型格（不论状态/alpha，一律视作不透明体积）；邻格 `neighbor(target,face)` 在集合中先隐藏内部面；否则 `normal·(eye−faceCenter) ≤ 0` 裁剪背面；每格最多六面 `Face.values()` 顺序。返回 `FaceSelection(visibleFaces,hiddenInternal,backfaceCulled)`；`visibleFaces` 包装。
- **有界几何缓存 `ProjectionRenderCache`**（实例态，无静态）：`LinkedHashMap(accessOrder=true)`；`get(key)->Optional<Map<GridPos,CachedCell>>`、`put`、`invalidate(planId)`、`clear`、`size`、`cachedCells`、`configure(entries,cells)`；`CachedCell(target,List<ProjectionFace>)` 只存六面渲染几何（面/色/目标/状态标签），不存模型/计划/世界/库存/判定对象。默认 4 entries/65536 cells；LRU 访问序逐出最旧键；每键 cells 按 target x,y,z 截断到 maxCachedCells；`invalidate` 仅删 `key.planId` 匹配项；`clear` 清全部；返回 Map/List 不可变。
- **分帧规划 `ProjectionFramePlanner`**（无状态、无墙钟/随机/线程）：
  - 模型 cells 按 `ProjectionRules.TARGET_ORDER`（x,y,z）稳定排序，不依赖 Map/HashMap 顺序/相机。先算全模型每帧可见集合；缓存 miss 时生成全模型六面几何并放入（cache 为 null 用局部）；cache entries/cells 每次按 config 有效值 configure。命中需 key 命中且 cached map 覆盖全部模型 target，否则算 miss 重算局部全量（截断缓存不丢格）。
  - cursor.nextIndex 指向稳定排序后的首个未处理模型格；**每帧最多处理 maxCellsPerFrame 格**（含被过滤格，保证推进），每格产生 ≤6 个候选面；每帧最多发 maxFacesPerFrame 面；若当前面数超过剩余预算且本帧尚未发出任何可见格，允许整格溢出（首格不饿死），否则停在当前未处理格不消费；处理一格后若面数已达上限且还有后续格立即停。`next.complete` 仅在所有格处理完；complete 时 next.nextIndex=0 且下次 plan 从 index0/cumulative 0 重新开始；否则 nextIndex=首个未处理格。`ProjectionRenderStats.frames` 直接 plan 固定1（本调用）；`lastCells`=本帧处理格数（含 culled）、`lastFaces`=本帧发射面数、`budgetExhausted=!complete`、`stale=model.stale()`、`hidden=false`；cacheHits/Misses 本调用 1/0。
  - 空/无效：model/key null、key.dimension != model.dimension、无效 camera → 空 batch，cursor 保持；不访问 cache/source。
  - `buildGeometry(model)` public static 按 target 顺序构建六面；非模型状态/材料/保护重算；只读模型，不改 model/build plan/世界。
- **服务 `ProjectionRenderService`**：可注入 `(source,sink,config,diagnostics)`（另有默认无源无操作构造/source+sink 构造）；`setDimension(int)`（默认0）/`dimension()/config()/cache()/isHidden()` 辅助装配；`setHidden` 仅更新 hidden 标志与原 stats.hidden，不重置 cursor/不清缓存；`invalidate(planId)` 仅清 cache；`clear()` 清 cache+cursor（服务 detach）；`stats()` 返回最近累计 stats。`renderFrame(camera,tick)`：
    1. hidden→不调用 source/不读模型/不碰 cursor；向 sink 发空 batch，stats.last0、hidden=true、frames+1、cache累计保留。
    2. 否则调用 source.currentModel（catch Runtime/Linkage/Assertion→诊断并空批）；模型缺失/空→空批 stats hiddenfalse frames+1；不报错。
    3. 用模型 planId/planHash/worldRevision/modelHash、`config.configHash()`、服务 dimension 构造 key，调 planner；cursor=next；将 planner delta last* 与该帧累计 cacheHits/Misses 合并到累计 stats（frames 服务累计；`lastCells/lastFaces/skips/budget/stale` 取本帧；cacheHits/Misses 累计）；向 sink 发带累计 stats 的 batch；跨维由 key.dimension vs model.dimension 得空批、不写缓存。
    4. source/sink 异常在服务边界捕获，`DiagnosticSink.emit` 一次 WARN（复用既有 `RTS-BLD-032`，不新增码；fields 仅 phase/exceptionClass；atMs 用注入 tick/0，不读墙钟）；sink 异常仍在 stats 更新后吞掉不外抛。
  - 无 TaskService/BuildDriver/世界/库存/NBT/网络/线程依赖。
- **GL sink `McProjectionRenderSink`**：实现 sink；无参/带 DiagnosticSink 构造均不触 GL（无头构造安全）。`draw` 空/无 batch/camera 直接 return；`GLContext.getCapabilities()` 无上下文异常/空→静默 no-op；有上下文才渲染：save/restore `glPushAttrib(ENABLE|COLOR_BUFFER|DEPTH_BUFFER|CURRENT)`+`glPushMatrix`，translate `-camera.eye` 整数，关 texture/lighting/cull/alpha-test，开 blend/depth、depthMask false，`GL_SRC_ALPHA/GL_ONE_MINUS_SRC_ALPHA`；逐面 Tessellator.startDrawingQuads/setColorRGBA_F/六面顶点/draw；finally popMatrix/popAttrib；Runtime/Linkage/Assertion 捕获并发一次 WARN diag（不抛帧）；不写世界/方块/库存/NBT/日志刷屏。
- **main 桥 `ForgeProjectionRenderBridge`**：`public static ForgeProjectionRenderBridge install(RtsContext)` 返回实例（重复调用返回同一实例，幂等）；首次在 `ctx.services()` 查/建 `ProjectionRenderService`（若未注册则以动态 `ProjectionRenderSource` 查找 `ctx.services().find(ProjectionRenderSource.class).flatMap(...)` 为源、`new McProjectionRenderSink(ctx.diagnostics())` 为 sink、defaults config、ctx diagnostics 创建并注册到 ctx.moduleId），再注册桥本身并 `MinecraftForge.EVENT_BUS.register(this)`；已注册异常被捕获并 WARN 诊断（headless 无 LaunchClassLoader 时不会抛出）。实例 `uninstall()` 幂等：已注册时 `EVENT_BUS.unregister(this)`（异常诊断），`service.clear()`；另提供 static `uninstall(RtsContext)` 找桥调用。唯一 `@SubscribeEvent onRenderWorldLast(RenderWorldLastEvent)`：从 `Minecraft.getMinecraft().renderViewEntity` 取插值 pos + eyeHeight、yaw/pitch、gameSettings.fovSetting、displayWidth/Height、world.provider.dimensionId、world.getTotalWorldTime，构造 camera 调 service；全过程 try/catch 诊断不抛进帧；不读旧 ProjectionManager/Renderer、不写计划/世界/任务。

## 验证（最终合并基线 `rewrite-v2@61847e16`，代码 `0b0d3a20`）

- 环境：`%TEMP%\gtnhrts-p087-ascii` ASCII 镜像；JDK25.0.1；GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-clean`；离线 Gradle。
- 编译：`.\gradlew.bat compileRtsArchCoreJava compileRtsArchitectJava compileJava --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m25s**（main+architect+core 生产首次全编译；合并最新主线后 `r2Check` 的 compile tasks 亦成功）。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.projection.*" --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 17s**；**14/14 PASSED**（FramePlanner5、Visibility4、RenderCache3、Palette2）。
- 合并 `61847e16`（代码 `0b0d3a20`）后整树：`.\gradlew.bat r2Check --offline --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 1m16s**（最终通过；此前1m+ pure源规则发现并修掉测试导入 main forge 类）；纯测试 **985/985 PASSED**（231 纯套件 bad0，含 P058/P035/P086 等最新基线）；`r2Test` **596/596 PASSED**（137 类，含 P088 4类14）；总 **1581/1581 PASSED**。
- 生产红线：16 rtsArchitect +1 main +4 tests；仅 McSink 有 MC/LWJGL import，仅 main 桥有 `@SubscribeEvent`；无其它 `@Mod/@Mixin`/旧 `com.gtnhrts.*`/Gson/文件/网络/线程/随机/墙钟/静态可变状态。

## 边界表 §7 1–7 证据

1. 格数超预算/单格面超预算/多帧续点：`ProjectionFramePlannerTest.perFrameCellBudget...` 5格 maxCells=2 三帧 nextIndex 2/4/complete、每格目标只在一帧出现、faces/cells 预算；`faceBudget...` maxFaces=1 两格停首未发格、第二帧完成、emitted累计；3可见面格 maxFaces=1 首格整格溢出3>1 complete、budget false、非正预算回退2048/8192。
2. 缓存命中/key变化/invalidate/LRU：`ProjectionRenderCacheTest.everyKeyField...` 六字段任一不同 miss、invalidate只清 plan、null/absent无副作用、返回不可变；`lruEvicts...` maxEntries2/maxCells3截断、访问刷新、逐出最旧、configure缩小、size/cachedCells；`plannerReusesOnlyExactKey...` 同key hit miss计数与faces相等、modelHash变新色BLOCKED非旧PLACEABLE、config变key miss、crossdim不污染缓存、小于模型cell上限仍完整发射。
3. 内部面/背面/视锥/超距/未加载/开关：`ProjectionVisibilityTest.cameraRange...` 前/后/侧/上/超距 squared 6.75 vs range6/7/-1/0、yaw180/90、pitch90、边界保守AABB(3,0,2 visible 4,0,2 out)、invalid camera；`statusSwitches...` CHUNK_UNLOADED always hidden/OUT_OF_RANGE+matched flags/edit; `internalFaces...` 相邻双格各隐藏1内部面、每格NORTH1、无邻隐藏0/背面4、六邻全隐藏6、南侧仅SOUTH/背面5、planner统计 hidden2/culled8/faces2；`visibleFaceCount...` culled格仍消费预算/推进，faces≤6。
4. stale/无源/跨维/相机移动：`ProjectionFramePlannerTest.serviceStale...` stale模型全部面 STALE、stats.stale、CHUNK_UNLOADED不绘；dimension mismatch空批不写缓存；Optional::empty空批非错误；source throw/sink throw不抛且各1条诊断；`ProjectionPaletteTest` stale所有状态覆盖+六状态色表；相机移动仅换可见集合（visibility纯函数/缓存不因相机key变）见结构。
5. 隐藏/恢复/隐藏期间模型变化/执行：`ProjectionFramePlannerTest.serviceHidden...` hidden不调source、空批、frames/累计cache保持、nextIndex保持；恢复继续index1、key相同缓存命中、完成重启命中累计；`hiddenModelRefresh...` 隐藏改modelHash恢复先按旧cursor处理新模型、新key cache miss、新BLOCKED色、之后complete重启命中新key。无驱动/任务引用（服务不依赖 TaskService/BuildDriver）；隐藏仅服务标志/不写模型。
6. 六状态色/开关/唯一ARGB：`ProjectionPaletteTest.frozenArgb...` 六常量与alpha/stale覆盖/独立；`geometryFaces...` buildGeometry每格6面Face.values顺序/argb/alpha/status、stale几何全STALE、config开关过滤matched/out-of-range，showAll绘齐六状态；McSink只读face色。
7. 异常/无GL/无头/桥重复安装：`faceBudget...` 无头构造 McSink + draw 空/非空不抛；`serviceStale...` source/sink异常诊断不抛；`ProjectionRenderCacheTest` 最终只测纯逻辑（桥的自动测试因 P016 源规则禁止 r2 测试 import main forge 命名空间已移除，见下）；`ForgeProjectionRenderBridge.install/uninstall` 代码路径在开发期无头 fake ctx 验证过幂等/清 cache/注册异常捕获，但最终自动测试不包含它，仅保证编译与主桥 catch 边界。

## Caveats / CONTRACT-GAP / 偏离

1. **未实机/无真实 GL 画面**：14 测试全无头纯 Java；McSink 的真实 Tessellator/GL 绘制只编译通过，未在客户端执行，无 OpenGL 上下文/hardware/字体/纹理/画面/帧率证据；`McProjectionRenderSink.draw` 在无 GL 上下文是 no-op，真实绘制代码由 P147 客户端验证。无打包/无独立 reviewer。
2. **P014/C07 装配口 CONTRACT-GAP**：没有修改 P014/架构模块，桥不会自动生效（无模块 onEnable 调用）；本包提供 `install(RtsContext)` 返回桥实例 + 实例 `uninstall()`（另 static `uninstall(RtsContext)`）需总控在 architect 模块 onEnable/onDisable 接上。非 main 不写 `@SubscribeEvent`；main 唯一桥。`install` 会登记 `ProjectionRenderService` 和桥到 `ctx.services()`，重复幂等；若装配已注册 service 则复用；`uninstall` 清监听与 service cache/cursor，但 ServiceRegistry 无 unregister 接口，服务对象仍留在注册表（隐藏/空源安全）；重复 install 可重注册。桥注册异常捕获并发 WARN 诊断；headless 直调曾遇 Forge `LaunchClassLoader` ClassCastException，已 catch，最终自动测试不含桥调用（因 P016 `SourceRulesTest` 禁止 `src/test/java/com/gtnhrts/rts` import `com.gtnhrts.forge.*`；保留桥测试会破纯门禁，故移除并如实披露）。
3. **维度/相机 GAP**：`ProjectionCamera` §4 无 dimension 字段；服务额外提供 `setDimension`（default0），桥每帧以 `mc.theWorld.provider.dimensionId` 设置；key dimension=服务 dimension；`model.dimension()!=dimension` 时空批不污染缓存。未通过 `ProjectionCamera` 直接传维；P089/P090 若直接调服务需先 setDimension；真实维度映射/换维由 P147 核对。
4. **距离口径**：按 §5 原文将 eye 到格中心的**欧氏平方直接与 `maxRangeBlocks` 比较**（不是先开方或平方 range）；`maxRangeBlocks<0` unlimited。`range=0` 仅有中心距离0的格（通常无）。默认 maxRangeBlocks=-1；默认 renderMatched/renderOutOfRange 均 false（§4/§7 未显式给默认布尔，采用只显示 VOID/放置/缺料/受阻/配置异；如总控要求默认绘 matched/out-of-range 可改 defaults）。
5. **视锥/距离/面判定为包内几何约定**：yaw0=+Z/yaw90=-X/pitch正向下；fov按竖直、aspect=viewportW/H；视锥6平面保守AABB；内部面将任何本帧通过 `cellVisible` 的模型格视作不透明体积（包括 OUT_OF_RANGE/透明色/ALREADY_MATCHED 若开启绘制），没有额外透明/非实体状态分类；`stats.skippedCulled` 计（整格被过滤×6 + 背面数），`skippedHiddenFace` 计内部面数（内部优先于背面）；`lastCells` 为本帧处理格数（含 culled），`lastFaces` 为本帧发射面数；`ProjectionFrameCursor.emittedCells` 为累计处理格数，complete 后 nextIndex0、下一次重扫重置累计；`budgetExhausted=!complete`；单格溢出只准本帧尚无任何发射格（允许前面全是 culled 后首个可见格溢出）；若期望其它语义/统计口径请复核裁定。
6. **缓存统计/降级**：planner 直接返回 `frames=1`、`cacheHits/cacheMisses` 本调用0/1；service 才累计 frames/hits/misses（last*/skips/stale/budget 最新帧），`stats()` 是服务累计记录；`ProjectionRenderCache.configure` 每次按 config 有效 entries/cells 重置上限并裁剪；缓存小于模型 cell 数时 planner 每帧视为 miss 重算局部全量，仍完整发射（不丢格），不保证命中；cache 只存 `CachedCell(target, six ProjectionFace)`，不存模型；不能防调用方传入与模型不一致的 key（调用方必须由当前模型构造 key；service 已正确构造）。
7. **诊断码/事件**：不新增错误码；source/sink/McSink/bridge 异常统一复用既有 `RTS-BLD-032` + WARN，fields 仅 phase/exceptionClass，不写坐标/库存/NBT/异常文本/堆栈；atMs 用 renderFrame tick（或0）非墙钟；每次异常一条诊断，无速率限制。不写日志刷屏/不网络/不服务端注册。
8. **真实渲染限制**：McSink translate 使用整数 camera.eye（桥由插值视点 floor），不是浮点部分 tick 插值平移；颜色/混合/深度状态恢复依赖 GL 真上下文；无纹理/字体/真实投影仪模型渲染/分帧观测量；真实 GL 错误只捕获一次诊断不外抛；未测试 `install/uninstall` Forge 事件实际回调（仅代码/编译与先前开发期 fake 试运行）。无 UI 主题联动（P088 固定色）。
9. **未接 P089/P090/P112/P103/P147**：`ProjectionRenderSource` 由 P089 BuildWorkOrderService 实现并注册，P090 经 P089 reevaluate 刷新；未绑定/无 source 一律安全空绘，不自行派生/调用 P087 Deriver；P112 调 `setHidden`、P103 读 `stats()`；P088 不暂停/取消任务、不驱动/写世界/不改计划/不改模型。无 P014 修改、无 lang/资源。
10. **测试导入边界修复**：开发中桥测试曾 import main `ForgeProjectionRenderBridge` 导致 P016 SourceRulesTest 红；最终移除该测试（测试数15→14），保留纯 14 全绿；桥仅生产编译验证+早先 fake 调用证据，不声称最终自动测试覆盖桥。

## 给后继
- **P014/装配**：在 architect 模块 onEnable 调 `ForgeProjectionRenderBridge.install(ctx)` 并保存返回桥实例，在 onDisable 调 `bridge.uninstall()`（或 `ForgeProjectionRenderBridge.uninstall(ctx)`）；P089 将 `ProjectionRenderSource`（当前 order 模型，含 stale）注册进 `ctx.services()`；P112 通过注册的 `ProjectionRenderService.setHidden(...)`；P103 读 `stats()`/诊断。
- **P147**：客户端验证 GL 上下文下 Tessellator 输出/颜色/透明/深度恢复、视角/部分 tick 插值、FOV/分辨率和换维、分帧实际观感/隐藏/恢复/缓存逐出/帧率，记录版本/ artefacts；无实机不得标通过。
- **P089/P090**：提供当前模型 source；派发前仍由自己/上游重新 derive/verification，不把投影缓存/渲染状态当验收或执行依据；隐藏仅影响绘制不暂停任务。P088 读取 `ProjectionModel` 只读。
