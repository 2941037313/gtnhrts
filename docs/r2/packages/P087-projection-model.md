# P087 · 投影状态模型与材料汇总

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P087 / projection-model |
| 模块 / 源集 | `rtsArchCore`（纯 JDK：零 MC/Forge/GT/LWJGL/Gson/旧 `com.gtnhrts.*`；不写渲染） |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-D（前置 P006、P081；后继 P088/P089/P090/P103/P110/P112） |
| 写集 | 新增 `src/rtsArchCore/java/com/gtnhrts/rts/archcore/projection/**`（14 文件）与 `src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/projection/**`（4 文件），逐文件见 §3 |
| 完成后仓库状态 | `ProjectionDeriver` 由 `BuildPlan` + 只读世界/保护/占用/库存派生不可变 `ProjectionModel`/`ProjectionState`；六种状态、材料口径、stale/范围/受阻唯一确定；可纯测；无渲染、无世界写、无计划改动 |
| 引用不重定义 | `BuildPlan`/`BuildSite`/`BuildStep`/`PlacementCell`/`CellAction`/`ProjectionState`/`ProjectionStatus`/`BlockIdentity`/`ProtectionPolicy`/`Occupancy` 取 `api.build`；`GridPos`/`StructureRole`/`Severity` 取 `api.blueprint`；`ItemKey` 取 `api.resource`；不定义计划/保护/占用/生产/渲染类型 |

## 1. 四层边界
| 层 | 本包职责 | 禁止 |
|---|---|---|
| 契约（只读） | 消费 C06 `ProjectionState`/`ProjectionStatus`/`BuildPlan`/`ProtectionPolicy`/`Occupancy`；派生后原样产出 `ProjectionState` | 改/增 `api.*`、状态枚举、错误码、计划字段；把派生逻辑写进 API |
| 纯实现 | `archcore.projection.*`：逐格分类优先级、材料整步分配与汇总、stale/范围/占用/保护判定、确定性摘要 | MC/Forge/GT/Gson/旧代码；渲染/相机/GL；读写世界/库存/BE；调 P088/P089/P090 |
| MC 适配 | 无（纯）；`ProjectionWorld` 由适配层包装真实只读世界与 BE 配置读取 | 在本包开窗/读 NBT/点击/放置/扣料 |
| 测试 | 纯测试 4 类：状态优先级、材料口径、stale/范围/跨维、确定性 | 真世界/真机器/GUI 冒充实机；依赖墙钟/随机/HashMap 迭代序 |

## 2. 上下文
- 契约：C06 §3（锚点/阵列公式为唯一坐标来源，本包不重算世界坐标）、§4.4（投影只读派生、隐藏投影不暂停执行、缺料→`033`、未加载/跨维/保护）、§5（`RTS-BLD-*`）；P006 §4 的 `ProjectionState`/`ProjectionStatus`；P081 `BuildPlan` 的 `CellAction`/`expectedConfig`/`materialCost`；P086 保护/占用；P029 世界快照。
- 接缝：P081 供 `BuildPlan`；P086 供 `ProtectionPolicy` 与显式 `Occupancy`；P029/P093 供只读世界与 BE 配置；P088 只渲染不重算；P089 只按 `materialKnown&&missing>0` 开生产；P090 派发前重新 `derive` 并以世界回读/成型验收；P103 只消费 `ProjectionIssue`；不读旧投影/旧 `ProjectionManager`/研究长文，不重算 C06 锚点/阵列，不写回计划/世界。

## 3. 精确写集
```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/projection/{package-info,ProjectionRequest,ProjectionConfig,ProjectionStock,ProjectionWorld,ProjectionOccupancy,ProjectionCell,ProjectionReason,ProjectionIssue,ProjectionSummary,ProjectionModel,ProjectionDeriver,ProjectionMaterialAllocator,ProjectionRules}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/projection/{ProjectionStateTest,ProjectionMaterialTest,ProjectionStaleRangeTest,ProjectionDeterminismTest}.java
```
- 共 18 个新文件（14 生产 + 4 测试）；**禁止**：改 C06/P006/P081/P086/P088–P090、`api.*`、`build.gradle.kts`、CI、旧代码/旧测试、其它 docs；不写渲染/缓存/分帧、工单/生产/驱动/执行器；不建 `ProjectionManager`/可变单例/静态缓存/线程。

## 4. 契约与类型（`com.gtnhrts.rts.archcore.projection`）
```java
record ProjectionConfig(GridPos observerPos, int rangeBlocks, String ownOwnerId) {} // <0 不限；空=无自身占用
record ProjectionStock(Map<ItemKey,Integer> confirmedAvailable, boolean known, long observedAtTick) {} // 只读已确认库存
interface ProjectionWorld { int dimension(); long worldRevision(); boolean chunkLoaded(GridPos pos); BlockIdentity blockAt(GridPos pos); boolean isReplaceable(GridPos pos); boolean configObservable(GridPos pos); Map<String,String> configAt(GridPos pos); } // BuildWorldView 的投影只读扩展
interface ProjectionOccupancy { Optional<Occupancy> at(GridPos pos); } // 仅显式占用；适配 P086
record ProjectionRequest(BuildPlan plan, BuildSite site, ProjectionWorld world, ProtectionPolicy protection, ProjectionOccupancy occupancy, ProjectionStock stock, ProjectionConfig config) {}
enum ProjectionReason { NONE, ACTIONABLE, ALREADY_MATCHED, KEEP, MISSING_MATERIAL, STOCK_UNKNOWN, CONFIG_MISMATCH, CONFIG_UNREADABLE, CHUNK_UNLOADED, PROTECTION_DENIED, PROTECTION_UNKNOWN, OCCUPIED, CONFLICT, TARGET_STALE, TARGET_OCCUPIED, VERIFY_MISMATCH, OUT_OF_RANGE, DIMENSION_MISMATCH, STALE_PLAN }
record ProjectionCell(GridPos target, GridPos sourceLocal, int copyIndex, int stepIndex, BuildStepKind stepKind, CellAction action, String expectedBlockId, int expectedMeta, Map<String,String> expectedConfig, StructureRole role, String group, ProjectionStatus status, ProjectionReason reason, String code, String detail) {}
record ProjectionIssue(String code, Severity severity, Optional<GridPos> target, String detail) {} // Summary(total,placeable,alreadyMatched,missingMaterial,blocked,configMismatch,outOfRange,stale,materialKnown)
record ProjectionModel(String planId, String planHash, long worldRevision, int dimension, Map<GridPos,ProjectionCell> cells, Map<ItemKey,Integer> required, Map<ItemKey,Integer> available, Map<ItemKey,Integer> missing, List<GridPos> blocked, boolean stale, boolean materialKnown, List<ProjectionIssue> issues, ProjectionSummary summary, String modelHash) { ProjectionState state(); }
final class ProjectionDeriver { ProjectionModel derive(ProjectionRequest request); } // 无状态；无静态缓存
final class ProjectionMaterialAllocator { /* 包内唯一材料分配算法 */ } // ProjectionRules：TARGET_ORDER/ITEM_ORDER/Chebyshev/原因→码，不新增数值常量
```
- **材料口径**：`missing=max(0,required−available)`；`required` 为含待料格的 step `materialCost` 整步合计（不做无依据按格摊分）；`available`=`stock.confirmedAvailable`（`known=false` 时忽略数值按 0）；不读预留/未确认 `SupplyClaim`/计划内未来产出。
- **只读/确定性**：不改 `BuildPlan`/`BuildSite`/世界/库存；不创建预留/claim；`cells` 用 `LinkedHashMap` 按计划格序，`blocked` 同序；`modelHash` 覆盖 `planHash`、`worldRevision`、逐格状态/码与材料表（不含墙钟/随机/`observerPos`）；同输入同哈希。

## 5. 实现规格
1. **校验/stale**：非空构造；`steps.index` 连续、目标不重复（重复→`005`，该目标 `BLOCKED`）；`plan/site/world` 的维度或修订不一致、或 `planId/planHash` 空 → `stale=true`+`035`；跨维另记 `015` 且全部格 `BLOCKED(DIMENSION_MISMATCH)`；`stale=true` 时 `ProjectionState.stale=true`，不得当可执行；本包不自动重算/改计划。
2. **逐格优先级（固定）**：重复目标→跨维/`stale`→范围（Chebyshev `max(|dx|,|dy|,|dz|)>rangeBlocks`→`OUT_OF_RANGE`）→`KEEP`（直接 `ALREADY_MATCHED`，不读世界不计料）→`!chunkLoaded`（`BLOCKED` `016`）→保护（`DENY`→`017`；`UNKNOWN`→`018`；均 `BLOCKED`）→显式占用（`occupancy.at` 存在且 `ownerId!=ownOwnerId`→`BLOCKED` `032`；自身不阻塞）→动作分类→材料分配降级。
3. **动作分类**：`ALREADY_MATCHED` 复核身份+配置，符→`ALREADY_MATCHED`，否则 `BLOCKED(TARGET_STALE,019)`；`REMOVE` 空气→`ALREADY_MATCHED`、身份符→`PLACEABLE`（无料）、不符→`BLOCKED(019)`；`CONFIGURE` 身份不符→`BLOCKED(019)`、配置不可读→`BLOCKED(CONFIG_UNREADABLE,032)`、同→`ALREADY_MATCHED`、异→`CONFIG_MISMATCH`；`PLACE/REPLACE` 身份+meta 符：配置空/同→`ALREADY_MATCHED`，异→`CONFIG_MISMATCH`；身份不符：可替换/空气→待材料判定，否则 `BLOCKED(TARGET_OCCUPIED,032)`；`VERIFY` 符→`ALREADY_MATCHED`，不符→`BLOCKED(VERIFY_MISMATCH,032)`（`VERIFY` 不派发动作）。身份=`blockId+meta`；`expectedConfig` 含 `machineId` 时与 `BlockIdentity.machineId` 全比；配置按期望键全等，不猜缺省。
4. **保护/占用**：每格按 `ProtectionPolicy.check(pos, action, revision)` 实时查（`PLACE/REPLACE/CONFIGURE/REMOVE/verify`）；`DENY>UNKNOWN>ALLOW`；工作区/白黑名单不是保护；仅显式 `Occupancy`，不因相邻推断；不跨修订缓存裁决。
5. **材料分配**：仅 `PLACE/REPLACE/CONFIGURE` 待执行格参与；按 step `index` 升序从运行池扣整步 `materialCost`；任一项不足则该步待料格降 `MISSING_MATERIAL`（`known=false` 用 `STOCK_UNKNOWN`，否则 `033`）且该步不扣池；后续步继续用剩余池；`ALREADY_MATCHED/KEEP/REMOVE/VERIFY` 不计料；`state()` 逐格映射并校验 `ProjectionSummary` 计数守恒。

## 6. 算法预置
- **可放/匹配/配置不符/受阻**：§5.2 固定优先级单遍分类，结果与输入遍历顺序无关；材料不足时待料格最终为 `MISSING_MATERIAL`（不保留“材料不足的配置不符”误导态），材料充足才保留 `CONFIG_MISMATCH`。
- **缺料/材料**：§5.5 整步池式分配；`known=false` 时 `materialKnown=false`、`available=0`、`missing=required`、全部待料格 `MISSING_MATERIAL(STOCK_UNKNOWN)`，`issues` 记 `033`+`stock-unknown`，P089 不得据此开生产。
- **受阻/保护/占用/范围/确定性**：`DENY>UNKNOWN>ALLOW`；占用仅显式并排除自身；未加载不当空气；跨维/`stale` 前置；Chebyshev 不浮点，`rangeBlocks=0` 仅观察者格、`<0` 不限；隐藏/相机不改状态；无随机/墙钟/静态可变；`modelHash` 用长度前缀稳定串+SHA-256 hex，同请求同哈希、同 `blocked` 顺序与材料表。

## 7. 边界表（9 条）
| # | 边界输入 | 必须结果 | 错误码 | 对应测试 |
|---|---|---|---|---|
| 1 | `PLACE/REPLACE/CONFIGURE`：空气/同块/配置同/配置异/身份不符 | 分别 `PLACEABLE`/`ALREADY_MATCHED`/`CONFIG_MISMATCH`/`BLOCKED`；`CONFIGURE` 不可读→`BLOCKED` | 019/032 | `ProjectionStateTest` |
| 2 | 同型不同 GT 机（`machineId` 异）、`expectedConfig` 缺键 | 不得判 `ALREADY_MATCHED`；`machineId` 全比；缺键按期望全等→不符/不可读 | 019/032 | `ProjectionStateTest` |
| 3 | 多 step、多物品、部分格已匹配、步骤内部分完成 | 按未满足 step 整步计料；全匹配 step 不计；`required/available/missing` 满足公式；缺料只降级该步待料格 | 033 | `ProjectionMaterialTest` |
| 4 | 库存 `known=false` | `materialKnown=false`、`available=0`、待料格 `MISSING_MATERIAL(STOCK_UNKNOWN)`；不产出可开生产的缺料结论 | 033 | `ProjectionMaterialTest` |
| 5 | 保护 `DENY`/`UNKNOWN`/变更、工作区/名单 | `DENY`/`UNKNOWN`→`BLOCKED`；`ALLOW` 不受工作区/名单影响；每格实时查 | 017/018 | `ProjectionStateTest` |
| 6 | 显式占用（他单/自身）、重复目标、不可替换目标 | 他单→`BLOCKED(OCCUPIED)`；自身 `ownOwnerId` 不阻塞；重复→`BLOCKED(CONFLICT)`；不可替换→`BLOCKED(TARGET_OCCUPIED)` | 032/005 | `ProjectionStateTest` |
| 7 | 距离边界、`rangeBlocks` 负/0、跨维、未加载区块 | Chebyshev 判定；跨维→`stale`+全部 `BLOCKED(015)`；未加载→`BLOCKED(016)` 不当空气；`<0` 不限 | 015/016 | `ProjectionStaleRangeTest` |
| 8 | 修订/`site` 变化、`planHash` 空、计划后世界变化 | `stale=true`+`035`；`state()` 可执行性=false；不修改/重写计划；不重算锚点/阵列 | 035 | `ProjectionStaleRangeTest` |
| 9 | `KEEP`/`ALREADY_MATCHED`/`REMOVE`/`VERIFY` | `KEEP` 不计料不读世界；`REMOVE` 空气→`ALREADY_MATCHED`、匹配→`PLACEABLE` 无料；`VERIFY` 不符→`BLOCKED(032)`；乱序遍历同结果 | 019/032 | `ProjectionDeterminismTest` |

## 8. 施工步骤
1. 建 `archcore.projection` 包与 `package-info`；落 `ProjectionConfig/Stock/World/Occupancy/Reason/Issue/Cell` 与 `ProjectionRules`。
2. 落 `ProjectionMaterialAllocator`，先写 `ProjectionMaterialTest` 锁材料口径；落 `ProjectionDeriver` 单遍分类、stale/范围/保护/占用、`ProjectionModel`/`ProjectionSummary`/`modelHash`。
3. 写 `ProjectionStateTest`、`ProjectionStaleRangeTest`、`ProjectionDeterminismTest`；核对 `grep` 无 MC/Forge/旧代码 import；跑 §9；确认每格状态/材料/受阻可由签名+测试判定；不接 MC、不写 P088+。

## 9. 验证命令
```powershell
.\gradlew.bat compileRtsArchCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.projection.*" --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；4 个纯测试类 0 failed/0 skipped；本包不跑 `r2Test`、不声称实机（纯模型）。非 ASCII 路径按 `04 §3.1` 先 纯 ASCII 工作副本/映射路径 后于 项目根 执行。

## 10. GitHub 交付
分支 `pkg/P087-projection-model`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-projection): derive projection states, materials and blocked cells`；PR 标题 `[P087] 投影状态模型与材料汇总`；标签 `r2` `wave-4` `priority-p1` `module-architect`；里程碑 `R2 W4`；正文按 `04 §5.2` 写 18 文件、六状态/材料口径/stale/跨维/未加载/保护/占用、零 MC/Gson/旧代码证据、P088–P090 接缝；不合并、不 force push。

## 11. 红线与回执
- 红线：只写 §3 的 18 文件；不写渲染/缓存/分帧/工单/生产/驱动/执行器/保护裁决/占用存储；不改 `api.*`、C06、P006/P081/P086–P090、build/CI/旧代码/旧测试/其它 docs；不新增 `RTS-BLD-*` 码；不依赖 MC/Forge/GT/Gson/旧 `com.gtnhrts.*`；不建可变全局静态/缓存/线程；不把隐藏投影当暂停执行；不把未知库存当缺料证明。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 18 文件；§9 命令与通过数；未实机（纯模型）；偏离/未解决：① C06 §7 将 `ProjectionStateTest` 按域列在 `archcore.build` 下，C06 §1/P006 将 P087 归 `archcore.projection`，本包落在 `test.archcore.projection` 且不重复落盘，需总控确认；② `ProjectionWorld` 在 `BuildWorldView` 外补 `dimension()/configObservable()/configAt()`（C06 `BuildWorldView` 无 BE 配置读取），为纯端口，需 P029/P093 适配；③ `ownOwnerId` 约定由 P089/P090 传 `orderId`（或 planId）以免自身占用误判，需与 P086 占用 owner 对齐。
- 给后继：P088 只按 `ProjectionCell.status/reason` 上色/裁剪、按 `modelHash`/`worldRevision` 失效缓存；P089 仅 `materialKnown=true&&missing>0` 开生产；P090 派发前重新 `derive` 并以世界回读/成型验收；`stale=true` 一律不得执行。
