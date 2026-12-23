# P088 · 投影渲染

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P088 / projection-render |
| 模块 / 源集 | `rtsArchitect`（MC 适配）+ `src/main/java/com/gtnhrts/forge/render/**`（唯一 Forge 渲染桥）；不写 `rtsApi`/`rtsArchCore` |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-D（前置 P029、P087；后继 P090/P103/P112/P147） |
| 写集 | 新增 `architect/projection/**`（16 文件）、`forge/render/ForgeProjectionRenderBridge.java`（1）、`rtsArchitect` 侧测试（4），逐文件见 §3 |
| 完成后仓库状态 | 只读投影按帧预算分帧绘制，缓存/裁剪/可见面/状态色/stale 提示可无头测试；隐藏不改执行；不重算模型、不写世界/计划/库存；实机画面未声称 |
| 引用不重定义 | `ProjectionModel`/`ProjectionCell`/`ProjectionStatus`/`ProjectionReason`/`ProjectionDeriver` 取 P087 `archcore.projection`；`BuildPlan`/`ProjectionState` 取 `api.build`；`GridPos`/`Face` 取 `api.blueprint`；`RtsContext`/`RtsModule` 取 `api.module`；不写模型/计划/工单/驱动/执行器 |

## 1. 四层边界
| 层 | 本包职责 | 禁止 |
|---|---|---|
| 契约（只读） | 消费 P087 `ProjectionModel` 与 C06 `ProjectionState`/`ProjectionStatus`；只读 `BuildPlan` 作身份；不改类型/枚举/错误码 | 改/增 `api.*`、C06、P087 模型；把渲染状态写回模型/计划/世界 |
| 纯逻辑（architect 内可无头） | 帧预算与续点、视锥/距离/遮挡/背面/状态过滤、缓存键与 LRU、状态色表、批次构建 | 重算 `ProjectionStatus`/材料/保护/占用；扫描/修改世界；读写库存/BE/NBT |
| MC 适配 | `ForgeProjectionRenderBridge`（`RenderWorldLastEvent`→服务）与 `McProjectionRenderSink`（GL/Tessellator 绘制、恢复状态、异常边界） | 在非 main 源集写 `@SubscribeEvent`/`@Mod`/`@Mixin`；建新模块/改 P014；直接调 `BuildDriver`/改任务 |
| 测试 | `r2Test` 4 类无头：帧预算、缓存失效、可见面、色表/stale；不启动客户端/GL | 真客户端/真 GPU 冒充实机；墙钟/随机/静态缓存 |

## 2. 上下文
- 契约：C06 §3（投影坐标/外观取 `ProjectionModel`，不另写偏移）、§4.4（投影只读派生、隐藏投影不暂停执行、六状态）、§4.10（相机/选择不改计划）；P087 §4–§6（`cells` 计划格序、`status/reason/code`、`modelHash`、`stale`、`materialKnown`）；P029 世界快照（仅可见性所需只读；不重读方块做状态）。
- 接缝：P087 供 `ProjectionModel`；P089 `BuildWorkOrderService` 实现 `ProjectionRenderSource.currentModel()`（最近一次 `create/reevaluate/replan` 的模型；无单返回空），P090 经 P089 `reevaluate` 刷新；P103/P010 消费 `ProjectionRenderStats`/诊断；P112 隐藏/显示开关；`main` 只转发渲染帧；不读旧 `ProjectionManager`/旧 `Renderer`/研究长文；不写世界/方块/库存/计划/任务；不因隐藏/相机/选择取消任务或暂停驱动（C06 §4.4）。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/projection/{package-info,ProjectionRenderService,ProjectionRenderConfig,ProjectionRenderKey,ProjectionRenderCache,ProjectionCamera,ProjectionVisibility,ProjectionFace,ProjectionRenderBatch,ProjectionFrameCursor,ProjectionFramePlanner,ProjectionPalette,ProjectionRenderStats,ProjectionRenderSource,ProjectionRenderSink,McProjectionRenderSink}.java
src/main/java/com/gtnhrts/forge/render/ForgeProjectionRenderBridge.java
src/test/java/com/gtnhrts/rts/architect/projection/{ProjectionFramePlannerTest,ProjectionRenderCacheTest,ProjectionVisibilityTest,ProjectionPaletteTest}.java
```
- 共 21 个新文件（16 生产 + 1 main 桥 + 4 测试）；**禁止**：改 C06/P006/P014/P087/P089/P090、`api.*`、`build.gradle.kts`、CI、旧代码/旧测试、其它 docs；不写模型/工单/驱动/执行器/全息/MM；不建静态缓存/单例/线程。

## 4. 契约与类型（`com.gtnhrts.rts.architect.projection`）
```java
record ProjectionRenderConfig(int maxCellsPerFrame, int maxFacesPerFrame, int maxRangeBlocks, int cacheEntries, int maxCachedCells, boolean renderMatched, boolean renderOutOfRange) { static ProjectionRenderConfig defaults(); }
record ProjectionCamera(GridPos eye, float yaw, float pitch, float fovDegrees, int viewportW, int viewportH) {} // 纯值；bridge 从玩家/视角提取
record ProjectionRenderKey(String planId, String planHash, long worldRevision, String modelHash, int configHash, int dimension) {}
record ProjectionFace(GridPos target, Face face, int argb, ProjectionStatus status, float alpha) {}
record ProjectionFrameCursor(int nextIndex, int emittedCells, int emittedFaces, boolean complete) {} // 下一帧续点
record ProjectionRenderBatch(List<ProjectionFace> faces, ProjectionFrameCursor next, ProjectionRenderStats stats) {}
record ProjectionRenderStats(long frames, int lastCells, int lastFaces, int skippedCulled, int skippedHiddenFace, int cacheHits, int cacheMisses, boolean budgetExhausted, boolean stale, boolean hidden) {}
interface ProjectionRenderSource { Optional<ProjectionModel> currentModel(); } // P089/P090 绑定；P088 不自造模型
interface ProjectionRenderSink { void draw(ProjectionRenderBatch batch, ProjectionCamera camera); } // main 桥只调服务；sink 只画
final class ProjectionRenderCache { /* LRU：key→Map<GridPos,CachedCell>；get/put/invalidate(planId)/clear；实例态，无静态 */ } // ProjectionVisibility：距离/视锥/内部面/背面/状态过滤，纯函数
final class ProjectionFramePlanner { ProjectionRenderBatch plan(ProjectionModel model, ProjectionCamera camera, ProjectionRenderConfig cfg, ProjectionRenderKey key, ProjectionFrameCursor cursor, ProjectionRenderCache cache); }
final class ProjectionPalette { static int argb(ProjectionStatus status, boolean stale); static int staleArgb(); } // 固定 ARGB，不取 P105 主题
final class ProjectionRenderService { void renderFrame(ProjectionCamera camera, long tick); void invalidate(String planId); void setHidden(boolean hidden); ProjectionRenderStats stats(); }
final class McProjectionRenderSink implements ProjectionRenderSink { /* Tessellator/GL，保存/恢复 GL 状态，try/catch 不外抛；无头构造不绘制 */ }
```
- **状态色（P088 冻结，不散落）**：`PLACEABLE=0x8022CC55`、`ALREADY_MATCHED=0x60A0A0A0`、`MISSING_MATERIAL=0x80FFCC33`、`BLOCKED=0x80FF4444`、`CONFIG_MISMATCH=0x80FF8800`、`OUT_OF_RANGE=0x40FFFFFF`；`stale=true` 时全部格用 `STALE=0x80AA5555` 覆盖状态色；`ALREADY_MATCHED`/`OUT_OF_RANGE` 是否绘制由 config 两项开关决定；`hidden` 不绘制；**缓存键/失效**：`ProjectionRenderKey` 覆盖 `planId/planHash/worldRevision/modelHash/configHash/dimension`，任一变化即换键，`invalidate(planId)` 立即清该计划；缓存只存渲染几何（面/色/目标），不存状态判定/世界/计划；LRU 按 `cacheEntries`（默认 4）、`maxCachedCells`（默认 65536）淘汰；实例态、随服务 `detach` 清空。

## 5. 实现规格
1. **入口**：`ForgeProjectionRenderBridge.install(RtsContext)` 取得 `ProjectionRenderService`（由 P088 注册/装配），向 `MinecraftForge.EVENT_BUS` 注册桥（`@SubscribeEvent onRenderWorldLast(RenderWorldLastEvent)` 仅 main）；`uninstall()` 注销并清监听；桥从玩家/视角构造 `ProjectionCamera` 并调 `renderFrame`；全程 try/catch 计 1 条诊断，不抛进帧；不写静态可变状态。
2. **读取与来源**：`renderFrame` 先查 `hidden`（隐藏直接返回空批+stats，不调用 source/驱动）；再取 `ProjectionRenderSource.currentModel()`；无模型→空批（不报错）；模型 `stale`→用 `STALE` 色并置 `stats.stale`，仍按当前模型绘制但不改执行；不重算状态/材料，不调用 `ProjectionDeriver`（除非未来由 source 外部刷新）；维度与相机不匹配→空批。
3. **分帧**：`ProjectionFramePlanner` 按 `target (x,y,z)` 升序稳定遍历 `model.cells`（不依赖 HashMap 序/相机）；从 `cursor.nextIndex` 起，每帧至多发 `maxCellsPerFrame` 格且 `maxFacesPerFrame` 面；先到上限即停并置 `budgetExhausted`；单格可见面超过剩余面预算且本帧未发任何格时，整格发出（保证推进，不饿死）；`nextIndex` 指向首个未发格；发完 `complete=true`；`maxCellsPerFrame<=0` 或 `maxFacesPerFrame<=0` → 取 defaults（2048/8192）；无墙钟、无线程；隐藏不重置续点，恢复后继续。
4. **可见面/裁剪**：`ProjectionVisibility` 先过滤：`CHUNK_UNLOADED`→不绘；`OUT_OF_RANGE` 且 `!renderOutOfRange`→不绘；`ALREADY_MATCHED` 且 `!renderMatched`→不绘；距离（相机 eye 到目标格中心，欧氏平方）> `maxRangeBlocks`（<0 不限）→不绘；视锥（由 yaw/pitch/fov/aspect 建 6 平面，保守 AABB 测试，宁可多绘不误裁）→不绘；再逐面：邻格目标也在本帧可见集合且为不透明格→隐藏内部面；背面（面法线·(eye−面心) ≤ 0）→不绘；每格仅发可见面；`stats` 分别计裁剪/隐藏面数；**绘制/运行边界**：`McProjectionRenderSink` 仅读批次并绘制半透明方块面（不写世界/方块/库存/NBT/日志刷屏），绘制后恢复 GL 状态；不注册网络/服务端；不触发任务/指令/预留；`ProjectionRenderService` 不依赖 `TaskService`/`BuildDriver`；P103/P010 可读 `stats()`。

## 6. 算法预置
- **渲染/状态色**：色表由 `ProjectionPalette` 唯一给出（含 `stale` 覆盖与 alpha）；sink/renderer 无硬编码颜色；`ALREADY_MATCHED`/`OUT_OF_RANGE`/`hidden` 跳过逻辑在 planner；六状态与 `stale` 各有唯一 ARGB。
- **分帧**：固定 `target` 顺序 + 游标；每帧计数预算（非时间）；单格溢出仅在“本帧首格”允许；隐藏/恢复不丢续点；相机移动只改可见集，不改游标基准；发完即 `complete`，下帧从 0 重扫（可复用缓存）。
- **缓存/可见性**：`key` 全字段比较（含 `modelHash` 与 `configHash`）；命中直接取几何；miss 时按当前模型算并放入；状态色变化必因 `modelHash`/`configHash` 变化而失效；世界/计划/配置变即换键；LRU 逐出最旧键/超 `maxCachedCells` 截断；`invalidate(planId)`/`clear`；无跨会话静态；内部面（邻格渲染集合）/背面/视锥（保守）/距离/未加载/配置开关；不把被遮挡格当“已验收”，不读取模型状态重算。

## 7. 边界表（7 条）
| # | 边界输入 | 必须结果 | 对应测试 |
|---|---|---|---|
| 1 | 格子数超每帧预算、单格面数超预算、连续多帧 | 每帧 ≤ 预算（首格单格溢出例外）；`nextIndex` 精确续点；多帧后全部格恰好发一次；不饿死/不丢格 | `ProjectionFramePlannerTest` |
| 2 | 缓存命中；`modelHash`/`worldRevision`/`planHash`/config/维度变化；`invalidate` | 命中不重算；任一键变化必 miss；不沿用旧状态色/旧几何；`invalidate(planId)` 立即清；LRU 上限 | `ProjectionRenderCacheTest` |
| 3 | 内部面/背面/视锥外/超距/未加载格/开关关闭 | 不可见面不发射；每格面数 ≤ 6；未加载不绘；开关生效；视锥保守不误裁可见格 | `ProjectionVisibilityTest` |
| 4 | 模型 `stale`、无 source、跨维、相机移动 | 全部格用 `STALE` 色且 `stats.stale`；无源/跨维空批；相机只改可见集不改模型/缓存键（除维度）；不改执行/任务 | `ProjectionPaletteTest`、`ProjectionFramePlannerTest` |
| 5 | 隐藏/恢复、隐藏期间模型变化、执行继续 | 隐藏返回空批、不调 source/driver、不暂停任务；恢复按当前 `currentModel`/当前键绘制、续点不丢；渲染不阻塞 P090 执行；模型刷新后按新 `modelHash` 换缓存键 | `ProjectionFramePlannerTest`、`ProjectionRenderCacheTest` |
| 6 | 六状态与 `ALREADY_MATCHED`/`OUT_OF_RANGE` 开关 | 每状态唯一 ARGB；`stale` 覆盖全部；关闭项跳过；sink 无硬编码色 | `ProjectionPaletteTest` |
| 7 | 渲染异常、无 GL 上下文、无头构造 sink、bridge 重复 install/uninstall | 异常在桥/sink 边界捕获计诊断，不拖垮帧；无头不绘制；重复 install 幂等、uninstall 清监听；无静态残留 | `ProjectionFramePlannerTest`、`ProjectionRenderCacheTest` |

## 8. 施工步骤
1. 建 `architect.projection` 包与 `package-info`；落 `ProjectionRenderConfig/Key/Camera/Face/Batch/Cursor/Stats/Palette` 与纯函数 `ProjectionVisibility`、`ProjectionFramePlanner`、`ProjectionRenderCache`；先写 4 个无头测试。
2. 落 `ProjectionRenderService`（source/hidden/stats/invalidate）与 `McProjectionRenderSink`；在 `src/main/java/com/gtnhrts/forge/render/` 落 `ForgeProjectionRenderBridge`（唯一 `@SubscribeEvent`，`install/uninstall`）。
3. 与 P089/P090 约定 `ProjectionRenderSource` 绑定（`currentModel` 返回当前 order 模型）；`BuildWorkOrderRegistrar`/`BuildDriverRegistrar` 或架构装配把 source 注入 P088；装配口未就绪时服务无模型安全空绘；跑 §9，检查无状态重算/静态缓存/旧代码 import，补 P103 stats 消费说明；不声称实机。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchCoreJava compileRtsArchitectJava compileJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.projection.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；4 个无头测试 0 failed/0 skipped；`r2Check` 静态门通过（`@SubscribeEvent` 只在 main 桥、无旧 import/静态缓存）；本包不声称实机；客户端真实画面/分帧/隐藏由 P147 记录。非 ASCII 路径按 `04 §3.1` `ASCII 映射路径` 后从 项目根 执行。

## 10. GitHub 交付
分支 `pkg/P088-projection-render`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-projection): render projection overlays in budgeted cached frames`；PR 标题 `[P088] 投影渲染`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04 §5.2` 写 21 文件、分帧/缓存/可见面/状态色/stale、main 桥与装配接缝、零状态重算/零世界写证据、P147 实机项；不合并、不 force push。

## 11. 红线与回执
- 红线：只写 §3 的 21 文件；不写模型/状态重算/材料/保护/工单/驱动/执行器/全息/MM；不改 `api.*`、C06、P014/P087/P089/P090、build/CI/旧代码/旧测试/其它 docs；不在非 main 写 `@SubscribeEvent`/`@Mod`/`@Mixin`；不建模块/网络/服务端/线程/静态缓存；不向世界/库存/NBT 写入；不因隐藏投影影响执行；不伪造实机。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 21 文件；§9 命令与通过数；未实机（仅无头逻辑+编译；客户端画面由 P147）；偏离/未解决：① **CONTRACT-GAP**：渲染帧转发口（`RenderSink`）未在 P014/C07 冻结；本包依 `04 §49` 在 `main` 自持唯一 `ForgeProjectionRenderBridge` 并暴露 `install(RtsContext)/uninstall()`，须由 `architect` 模块 `onEnable/onDisable` 调用（P014 未列该装配），需总控在架构装配（P103/模块入口）补调用，否则渲染不启动；不自造模块/不静态注册；② `ProjectionRenderSource` 由 P089 `BuildWorkOrderService` 实现并注册，P090 经 P089 刷新；未绑定时安全空绘（不自行派生模型）；③ 真实 GL/分帧观测未实机，P147 记录客户端版本/世界/帧率证据；④ 状态色为 P088 固定 ARGB，不复用 P105 UI 主题（3D overlay 与 UI 主题分离），如总控要求主题联动需另修订。
- 给后继：P089 实现 `ProjectionRenderSource`（当前 order 模型，含 `stale`）；P112 只调 `setHidden`；P103 读 `stats()` 与 §9 无头结果；P147 记录实机画面；任何隐藏/相机操作不得暂停/取消 P090 任务。
