# P006 · API 建筑、蓝图与布线

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P006 · API 建筑、蓝图与布线 |
| 模块 / 源集 | `rtsApi`（纯契约：零 MC/Forge/GT/LWJGL/Gson，零旧 `com.gtnhrts.*`；record 可用） |
| 重要度 / 波次 / 并行组 | P0 / W0 / W0-D |
| 前置包 | P001（源集）、P002（`api.core`）、P004（`api.resource` 的 `ItemKey`）、P005（材料/成型语义）；`CancelToken` 取 P002/P012（见 §10） |
| 后继包 | P079–P103（蓝图/结构/施工/拆除/布线/MM/诊断）；P110/P112（UI 只读视图）；P130+ 只经 API 引用 |
| 写集 | 新增 `src/rtsApi/java/com/gtnhrts/rts/api/{blueprint,build,wire}/**`（61 文件，逐文件见 §3） |
| 完成后仓库状态 | 三个 API 包可编译；C06 冻结类型/公式/常量/错误码可被 P079–P103 直接实现；无实现/适配/测试文件 |
| 引用不重定义 | `ItemKey`=`com.gtnhrts.rts.api.resource.ItemKey`（C02）；`CancelToken` 取 C01/P012（FQCN 待冻结，见 §10）；本包不定义物品键、任务/指令/预留、世界快照、配方或 UI 类型 |

## 1. 目的与四层边界

**做什么**：按 C06 冻结蓝图模型（方块状态 + 必要 BE/配置 + 锚点/结构角色）、第一角/锚点/变换/阵列与控制器落点、格式/限制/校验、结构模板与成型三态、施工站点/计划/步骤/投影、保护/占用/拆除/修复、工具能力与 MM 只读引导验收、布线族/端点/约束/路由与结果；让 P079–P103 在同一组不可变类型与唯一公式上实现。**不做什么**：不实现捕获/导入导出/变换/差异/材料表/结构扫描/成型验收/保护裁决/占用/计划/驱动/放置/拆除/布线路由/MM 读取/渲染/相机/选择/全息；不写 MC 适配、反射、NBT 读写、GT/AE/StructureLib/MM 内部调用；不写团队/服务端/网络/权限；不改 `api.core`/`api.world`/`api.resource`/`api.plan`/`api.ui` 已有类型。

**以什么形式**：`api.blueprint`（17 类型）、`api.build`（33）、`api.wire`（8），全部为不可变 record/枚举/接口；record 的 compact constructor 只校验非空/范围/跨字段一致性，不含算法；集合字段 `List.copyOf`/`Map.copyOf`/`Set.copyOf`；公式、常量与错误码以 C06 为唯一来源。**做到什么程度**：`compileRtsApiJava` 通过；P079–P103 不改字段名/签名/枚举常量即可实现；C06 的锚点/阵列/控制器落点、MM 只读、交叉不互连、保护优先、拆除不可撤回→修复单、未知不当空气可由签名与不变量直接判定。

## 2. 上下文包与接缝

只读：`04` §2–§5、`02` §9/§14/§15、`09` ADR-09/10/17/19、`05` §4/§5/§7、`C06` 全文（类型/FQCN/公式/常量/错误码以 C06 为准）、`C01` §2（`CancelToken` 引用）、`C02`（`ItemKey`）、`C04`/`C05`（材料与生产子任务衔接）、`C07`（UI 只读视图/命令）、`C09`（数据与作用域）。

| 接缝 | 本包提供/约束 | 对方职责（不得另造同名类型/字段） |
|---|---|---|
| P079–P083、P093 蓝图 | `Blueprint`/`BlueprintCell`/`BlueprintMeta`/`BlueprintIssue`/`BlueprintAnchor`/`FirstCorner`/`Transform`/`ArraySpec`/`BlueprintCodec`/`BlueprintLimits` | 模型/锚点/变换/差异/格式/库/捕获；BE 白名单、未知方块保留 `missing`、不信任材料表；错误码 `RTS-BLD-001..011` |
| P084–P085 结构/成型 | `StructureSpec`/`StructurePart`/`FormationState`/`FormationResult`/`FormationIssue`/`FormationVerifier` | 结构模板、角色、GT/Railcraft 多方块、成型/维护只读验收；`FORMED` 只由 verifier 回读确认（`RTS-BLD-012/013/014`） |
| P086–P092、P103 施工/拆除 | `BuildSite`/`BuildStep`/`PlacementCell`/`BuildPlan`/`ProjectionState`/`ProtectionPolicy`/`Occupancy`/`DemolitionOrder`/`RepairOrder`/`BuildWorldView`/`BuildPlanner`/`BuildDriver` | 保护/占用/计划/驱动/放置/验收/拆除/修复/诊断；计划唯一权威、保护每次重查、拆除不可撤回（`RTS-BLD-015..021/032..035`） |
| P096–P098 布线 | `WiringFamily`/`WireEndpoint`/`WireConstraints`/`WiringSpec`/`WireRoute`/`WireResult`/`LoadState`/`WiringRouter` | 连接规则、A* 路由、复用/避让、逐段放置与回读；端点显式、交叉不连、负载未知标 `UNVERIFIED`（`RTS-BLD-022..026`） |
| P099–P102 工具/MM | `ToolKind`/`ToolCapability`/`MmState`/`MmGuide`/`MmAcceptance` | 全息/StructureLib 只读适配与降级；MM 只读状态、计划映射引导、世界回读验收；**不写 NBT、不调内部包、不模拟右键**（`RTS-BLD-027..031`） |
| P110/P112、P089/P090 | `BuildPlan`/`ProjectionState`/`BuildStep`/`ToolCapability` 只读；`BuildDriver` 由任务驱动调用 | UI 只读视图 + `UiCommand`，不直接改计划/世界；驱动只经任务/指令/预留推进 |

## 3. 写集（精确，逐文件）

```text
src/rtsApi/java/com/gtnhrts/rts/api/blueprint/{package-info,GridPos,Bounds,Face,FirstCorner,Pivot,BlueprintAnchor,Transform,ArraySpec,StructureRole,BlueprintFormat,Severity,BlueprintIssue,BlueprintMeta,BlueprintCell,Blueprint,BlueprintCodec,BlueprintLimits}.java
src/rtsApi/java/com/gtnhrts/rts/api/build/{package-info,StructureSpec,StructurePart,FormationState,FormationResult,FormationIssue,BuildSite,BuildStep,BuildStepKind,PlacementCell,CellAction,BuildPlan,ProjectionState,ProjectionStatus,ProtectionDecision,ProtectionSource,ProtectionVerdict,Occupancy,OccupancyKind,BlockIdentity,DemolitionTarget,DemolitionOrder,RepairCell,RepairOrder,ToolKind,ToolCapability,MmState,MmGuide,MmAcceptance,BuildWorldView,BuildPlanner,BuildDriver,FormationVerifier,ProtectionPolicy}.java
src/rtsApi/java/com/gtnhrts/rts/api/wire/{package-info,WiringFamily,LoadState,WireEndpoint,WiringSpec,WireConstraints,WireRoute,WireResult,WiringRouter}.java
```

- 共 61 个文件（3 个 `package-info` + 58 个类型）；本包不新增测试文件（写集只含 API），测试由 §8 的实现包落盘；禁止修改：`build.gradle.kts`、P001–P005 任何文件、其它 API 包已有类型、旧源码/旧测试、`VERSION`、`package.ps1`、`.github/**`、其它 docs。

## 4. 类型签名与语义

```java
// api.blueprint（17 类型；集合 copyOf；Optional 即可空；其余非 null；ItemKey=api.resource.ItemKey，CancelToken 见 §10）
package com.gtnhrts.rts.api.blueprint;
record GridPos(int x, int y, int z) {} record Bounds(GridPos min, GridPos size) {} // A=min(first,second)、B=max、size=B−A+1
enum Face { DOWN, UP, NORTH, SOUTH, WEST, EAST }
record FirstCorner(GridPos first, GridPos second) { Bounds normalize(); } // first 始终保留；正向/反向同 Bounds
record Pivot(GridPos local) {} record BlueprintAnchor(Pivot pivot, Optional<GridPos> controllerCell) {}
record Transform(Face forward, Face up, int mirrorMask) {} // T=R·F；24 朝向 × 8 镜像 = 192 组合
record ArraySpec(int countX, int countY, int countZ, GridPos step, boolean allowOverlap) {} // count 含首份，≥1
enum StructureRole { CONTROLLER, CASING, HATCH, COIL, ANY, OPTIONAL }
enum BlueprintFormat { R2_JSON, VANILLA_NBT, SPONGE_SCHEM, LITEMATIC, BUILDING_GADGETS_JSON } enum Severity { INFO, WARNING, BLOCKER }
record BlueprintIssue(String code, Optional<GridPos> local, Severity severity, String detail) {}
record BlueprintMeta(String sourceName, BlueprintFormat format, int formatVersion, String sourceHash, int cellCount, int missingCount, List<String> warnings) {}
record BlueprintCell(GridPos local, String blockId, int meta, Map<String,String> props, Map<String,String> config, Map<String,String> beFields, List<StructureRole> roles) {}
record Blueprint(String blueprintId, String name, BlueprintMeta meta, GridPos size, Map<GridPos,BlueprintCell> cells, BlueprintAnchor anchor, List<BlueprintIssue> issues) {}
interface BlueprintCodec { Blueprint decode(byte[] bytes, String fileName, BlueprintLimits limits); byte[] encode(Blueprint blueprint, BlueprintFormat target); }
record BlueprintLimits(int maxBytes, int maxCells, int maxDimension, int maxNbtDepth) {}
// api.build（33 类型；建筑/验收 FormationState 用本包三态，勿与 api.machine.FormationState 混用）
package com.gtnhrts.rts.api.build;
record StructureSpec(String structureId, String displayName, GridPos size, Map<GridPos,StructurePart> parts, Optional<GridPos> controllerCell, Pivot pivot, boolean mirrorAllowed, Set<String> requiredMods) {}
record StructurePart(StructureRole role, boolean required, Set<String> acceptedBlockIds) {}
enum FormationState { FORMED, INCOMPLETE, UNKNOWN }
record FormationResult(FormationState state, GridPos controllerWorld, List<FormationIssue> issues, String evidence) {}
record FormationIssue(String code, GridPos worldPos, String detail) {}
record BuildSite(String siteId, int dimension, GridPos anchorCell, GridPos targetMin, GridPos targetMax, long worldRevision, long observedAtTick, boolean chunksLoaded) {}
record BuildStep(int index, BuildStepKind kind, List<PlacementCell> cells, Set<Integer> dependsOn, boolean atomic, Map<ItemKey,Integer> materialCost) {}
enum BuildStepKind { PLACE, REPLACE, REMOVE, CONFIGURE, WIRE, VERIFY }
record PlacementCell(GridPos target, GridPos sourceLocal, int copyIndex, CellAction action, String expectedBlockId, int expectedMeta, Map<String,String> expectedConfig, StructureRole role, String group) {}
enum CellAction { PLACE, REPLACE, CONFIGURE, ALREADY_MATCHED, KEEP, REMOVE }
record BuildPlan(String planId, String sourceHash, int dimension, GridPos anchorCell, Pivot pivot, Transform transform, ArraySpec array, List<BuildStep> steps, Map<ItemKey,Integer> materialCost, List<BlueprintIssue> issues, String planHash, long worldRevision) {}
record ProjectionState(String planId, Map<GridPos,ProjectionStatus> cells, Map<ItemKey,Integer> required, Map<ItemKey,Integer> available, Map<ItemKey,Integer> missing, List<GridPos> blocked, boolean stale) {}
enum ProjectionStatus { PLACEABLE, ALREADY_MATCHED, MISSING_MATERIAL, BLOCKED, CONFIG_MISMATCH, OUT_OF_RANGE } enum ProtectionDecision { ALLOW, DENY, UNKNOWN } enum ProtectionSource { PASSIVE, CLAIM, SERVER_EVENT, SPAWN, IN_PROGRESS, PASSIVE_LINE }
record ProtectionVerdict(ProtectionDecision decision, ProtectionSource source, String reason) {}
record Occupancy(GridPos pos, OccupancyKind kind, String ownerId, long revision) {} enum OccupancyKind { PROJECTION, BUILD_JOB, DEMOLITION, PLAYER_CLAIM, PASSIVE_LINE }
record BlockIdentity(String blockId, int meta, String machineId) {}
record DemolitionTarget(GridPos pos, BlockIdentity expected, String reason) {} record DemolitionOrder(String orderId, int dimension, List<DemolitionTarget> targets, boolean confirmed) {}
record RepairCell(GridPos pos, BlockIdentity expectedNow, BlockIdentity desiredAfter) {} record RepairOrder(String repairId, int dimension, String sourceOrderId, List<RepairCell> cells, String reason) {}
enum ToolKind { PLAYER_CONTROLLER, HOLOGRAM, MATTER_MANIPULATOR }
record ToolCapability(ToolKind kind, boolean readOnly, boolean canExecute, int tier, int rangeBlocks, long charge, boolean energySufficient, Set<String> modes, List<String> deniedReasons) {}
record MmState(boolean detected, String modVersion, ToolKind kind, int tier, String placeMode, Optional<GridPos> coordA, Optional<GridPos> coordB, Optional<GridPos> coordC, GridPos arraySpan, Transform transform, long charge, Set<String> upgrades, List<String> deniedReasons, long observedAtTick, String source) {}
record MmGuide(String placeMode, GridPos coordA, GridPos coordB, GridPos coordC, GridPos arraySpan, Transform transform, List<String> steps, List<String> confirmations) {}
record MmAcceptance(FormationState state, List<GridPos> matched, List<GridPos> remaining, String evidence) {}
interface BuildWorldView { boolean chunkLoaded(GridPos pos); BlockIdentity blockAt(GridPos pos); boolean isReplaceable(GridPos pos); String cableIdAt(GridPos pos); int connectionsAt(GridPos pos); long revision(); }
interface BuildPlanner { BuildPlan plan(Blueprint blueprint, BuildSite site, CancelToken cancel); }
interface BuildDriver { void tick(String planId); void pause(String planId); void cancel(String planId); } interface FormationVerifier { FormationResult verify(StructureSpec spec, BuildSite site, int copyIndex, BuildWorldView view); }
interface ProtectionPolicy { ProtectionVerdict check(GridPos pos, String action, long revision); }
// api.wire（8 类型）
package com.gtnhrts.rts.api.wire;
enum WiringFamily { GT_CABLE, GT_FLUID_PIPE, GT_LASER, AE_CABLE, OC_CABLE } enum LoadState { VERIFIED, UNVERIFIED }
record WireEndpoint(GridPos pos, Face side, WiringFamily family, String cableId) {} // 端点显式；不从方块猜端口
record WireConstraints(int maxLength, int maxBends, Set<GridPos> avoid, boolean canPassThroughMachines, int minSeparation) {}
record WiringSpec(String wiringId, int dimension, WiringFamily family, String cableId, List<WireEndpoint> endpoints, WireConstraints constraints, boolean junctionAllowed, boolean reuseExisting) {}
record WireRoute(List<GridPos> path, Map<GridPos,Integer> connections, Map<GridPos,String> requiredBlocks, Map<GridPos,LoadState> loadStates, Map<ItemKey,Integer> materialCost) {}
record WireResult(Optional<WireRoute> route, String failureCode, GridPos failureAt, String detail) {} // route 与 failure 二选一
interface WiringRouter { WireResult route(WiringSpec spec, BuildWorldView view, CancelToken cancel); }
```

- **锚点/变换/阵列**（C06 §3 唯一公式）：`A=min(first,second)`、`B=max`、`size=B−A+1`、局部 `p=world−A`；`T=R·F`（先镜像后旋转），同时作用于朝向/连接位/GT facing/覆盖板面/AE 朝向；不认识的属性→`RTS-BLD-002`，多方块 `mirrorAllowed=false` 时镜像→`003`。`P` 为局部 pivot（默认 `A`，多方块默认 `controllerCell`），`W` 为锚格；目标最小角 `C=W−T(P−A)`；阵列 `world(p,k)=C+T(p−A)+T(d(k))`、`d(k)=k·step`、`0≤k<count`；控制器 `controllerWorld(k)=C+T(c−A)+T(d(k))`；`count=1` 时 `d=0`；`count>1` 且某轴 step 分量为 0→`004`；同预期重叠共享一次、不同预期冲突（`005`，仅显式 `allowOverlap` 放行且不双扣料）；坐标用 `long` 中间量，越界→`001`。
- **字段绑定**：`BuildSite.anchorCell`/`BuildPlan.anchorCell` = `W`；`targetMin=C`、`targetMax=C+T(size−1)`（逐轴归一，单份；阵列由 `BuildPlan.array` 与 `world(p,k)` 推导）；`BuildPlan.pivot/transform/array` 保留计划输入，`dimension` 与 `BuildSite.dimension` 一致。`BlueprintCell` 的 `props/config/beFields/roles` 非 null（无项为空）；`Blueprint.meta.cellCount == cells.size()`、`missingCount` 为未知/缺项数；`BlueprintFormat` 与 `formatVersion` 一致（R2 为 `1`）。
- **BuildPlan**：`planId`/`planHash`/`sourceHash` 非空；`steps.index` 从 0 连续，`dependsOn` 只引用更小 index（拓扑序），`steps` 为 DAG；`materialCost` 为各 step 合计（不双扣 `ALREADY_MATCHED`/`KEEP`）；同一蓝图+站点+世界修订+变换/阵列得到同一 `planHash`；进度/收据/失败不写入计划；`worldRevision` 变化使旧计划过期（`035`）。
- **Projection/保护/占用**：`ProjectionState` 只读派生，`required/available/missing` 非负且 `missing=max(0,required−available)`（口径由 P081/P087 给出），`stale=true` 不得当可执行；`ProtectionVerdict` 的 `decision` 按 `DENY > UNKNOWN > ALLOW` 合成，`ProtectionSource` 六类，工作区/白黑名单不是保护；`Occupancy` 仅显式声明、不因相邻推断，`ownerId` 非空、`revision` 为声明时修订；`BuildWorldView` 只读，`chunkLoaded=false` 时不得把缺块当空气/未连接。
- **拆除/修复**：`BlockIdentity` 含 `blockId+meta+machineId`（同型不同 GT 机型必须区分；无机器型号时 `machineId` 可空）；`DemolitionOrder.confirmed=false` 不得执行；身份不符/被替换/保护→`019` 不拆；已送达拆除不可撤回，取消/失败/部分/暂停按 diff 生成 `RepairOrder`（`expectedNow→desiredAfter`，`sourceOrderId` 指向来源拆除单），修复是显式新任务。
- **工具/MM**：`ToolCapability.readOnly=true` ⇒ `canExecute=false`；`deniedReasons` 非空时不得忽略；`MmState` 仅从手持物/只读 NBT/能力/模式/坐标/电荷读取，`detected=false` 时不得推断可用；`MmGuide` 只由 `BuildPlan` 映射（源 A、目标 C、变换、`arraySpan=count−1`、线材、步骤/二次确认），`steps`/`confirmations` 非空；`MmAcceptance` 只以世界回读 + `FormationState`/diff 判定，`OUT_OF_RANGE`/中断/`out_of_eu` 不判成功；MM 与 RTS 原生计划不得同时扣料/执行。
- **布线**：`WireEndpoint` 必须显式给出位置/面/族/型号且 `family` 与 `WiringSpec.family` 一致；`path` 6 邻接、轴对齐、无重复格；不同网络/不同线不得共享同一格（交叉不等于互连），仅 `junctionAllowed=true` 且族支持显式接头才可共格；复用旧线仅限 `reuseExisting=true` 且同族/同型号/同色、安全续接；`loadStates` 不可确认→`UNVERIFIED`（不伪造）；`WireRoute.connections` 为格→连接位数、`requiredBlocks` 为格→所需方块/线材；`WireResult`：`route` 存在时 `failureCode/failureAt/detail` 为 null，`route` 为空时 `failureCode` 非空、`failureAt/detail` 可空；失败不部分放置、不扣料。
- **常量（C06 §4.10 冻结值，`public static final` 挂已有类型，不新增顶层类型）**：`BlueprintLimits`：`R2_BLUEPRINT_FORMAT_VERSION=1`、`MAX_BLUEPRINT_BYTES=16777216`、`MAX_CELLS=262144`、`MAX_DIM=512`、`MAX_NBT_DEPTH=32`；`ArraySpec`：`MAX_ARRAY_AXIS=256`、`MAX_ARRAY_COPIES=4096`、`MAX_ARRAY_PLACEMENTS=1048576`；`WireConstraints`：`WIRE_MAX_NODES=4096`、`WIRE_MAX_LENGTH=1024`、`WIRE_MAX_BENDS=256`；`BuildDriver`：`MAX_STEP_RETRIES=2`、`STEP_RETRY_BACKOFF_TICKS=20`；`DemolitionOrder`：`MAX_CHAIN_REMOVE=512`。

## 5. 状态与不变量

1. **蓝图内容/隐私**：只含方块身份/状态、必要 BE 白名单 `beFields`、控制器锚点/结构角色/`BlueprintMeta`；不含库存/物品/流体/能量/私人网络/AE 存储/玩家数据/坐标/聊天；危险/未知 BE 字段丢弃并记 `BlueprintIssue`；未知方块保留 `missing`（`011`），不当空气；不信任文件自带材料表。
2. **格式**：4 种只读（Vanilla NBT、Sponge `.schem/.schematic`、Litematic、Building Gadgets JSON）、2 种导出（R2 JSON `formatVersion=1`、Vanilla NBT）；不支持→`008`、损坏→`009`、过新→`010`、超限→`007`；原文件/现有库不覆盖，保留原件。
3. **成型三态**：`FormationState` 仅 `FORMED/INCOMPLETE/UNKNOWN`；`FORMED` 只由 `FormationVerifier` 回读确认；缺必选格→`012`、错向/错位→`013`、控制器/机型不可读或不支持→`014`；放完/投影 DONE 不等于成型；`UNKNOWN` 不缓存为成功；GT 多方块镜像默认拒绝。
4. **计划唯一权威**：`BuildPlan` 不可变、确定性、带 `planHash` 与世界绝对坐标；每格 `expectedBlockId/expectedMeta/expectedConfig` 与 `CellAction` 明确；进度/收据/失败不写回计划；部分完成后按新 `worldRevision` 重算剩余（新 `planId/planHash`，旧计划 `035` 失效）；缺料→`033` 并可开生产子任务（C04/C05）；执行前复核目标/身份/保护/维度/区块/预期状态；失败重试默认 ≤2 次、退避 20 tick，超限 `034`。
5. **保护/占用**：`ProtectionPolicy` 是唯一裁决；`DENY > UNKNOWN > ALLOW`（未知按拒绝）；计划、派发、每次副作用前按当前 revision 重查；保护变化立即 `BLOCKER`/停止；工作区与仓储白黑名单是自动化范围、不是保护；仅显式 `Occupancy` 声明占用。
6. **拆除/修复**：拆前先出影响清单（身份、附属件、容器内容/使用状态、来源产线、保护状态）并确认；同型不同 GT 机必须区分；已送达拆除不可撤回；暂停/取消/失败只停发新动作；任何已发生拆除/部分/取消生成 `RepairOrder`（显式新任务，不自动回滚）；队列撤销只撤销标记/虚影（非世界撤销）；连锁/区域按 identity+上限 512 截断并显示清单；默认禁 AoE，每次挖掘前重判手持/AoE/耐久/槽位，不安全→`021` 停止；不拆脚下/液体/不可破坏/被动保护。
7. **布线**：端点显式、6 邻接、轴对齐；异网异线不得共格；交叉不连；仅显式 junction 可共格并生成连接位；同族/同型号/同色旧线仅在安全续接且 `reuseExisting=true` 时复用并继承既有连接；拐角激光换反射镜、端点仓朝向按族生成；AE 不承诺频道/P2P/逻辑网络；自动选路只承诺“满足规则的一条路径”，不承诺最便宜；失败不部分放置、不扣料；交叉非法共格→`025`。
8. **MM 只读/引导/验收**：`MmState` 只读；不写 NBT、不调内部类/网络包、不模拟右键、不在 RTS 相机激活时驱动原生输入；未装/非 MM/版本不符→`027`，tier/升级/能量/AE/uplink/权限不足→`canExecute=false`+`028`；范围按玩家当前位逐块判定（非锚点），跨维/未加载/超距→`029` 前置拒绝；`MmGuide` 只映射计划，玩家原生执行；验收只以世界回读 + 成型/diff；`out_of_eu`/松手/中断→`030` 且不判成功；无暂停/续跑/撤销承诺。
9. **工具/相机/隔离**：`ToolCapability` 统一只读探测；`readOnly=true` 不得产生世界副作用；全息/StructureLib 只做已验证原生交互/引导并读回，不可用降级为 RTS 原生施工；相机/选择只改工作台状态，不改 `BuildPlan`/不取消任务；API 无 MC/Gson/旧代码、无可变全局静态；错误以 `RTS-BLD-*` 稳定码 + 字段/证据表达，不以异常文本或玩家文案做判断。

## 6. 错误码（`RTS-BLD-xxx`，C06 §5 冻结；只追加，不改义）

`001` ANCHOR_OUT_OF_BOUNDS；`002` TRANSFORM_UNSUPPORTED；`003` MIRROR_FORBIDDEN；`004` ARRAY_ZERO_AXIS；`005` CONFLICT_OVERLAP；`006` BOUNDS_INVALID；`007` LIMIT_EXCEEDED；`008` FORMAT_UNSUPPORTED；`009` FORMAT_CORRUPT；`010` FORMAT_TOO_NEW；`011` BLOCK_MISSING；`012` STRUCTURE_INCOMPLETE；`013` STRUCTURE_ORIENTATION_MISMATCH；`014` STRUCTURE_UNKNOWN；`015` DIMENSION_MISMATCH；`016` CHUNK_UNLOADED；`017` PROTECTION_DENIED；`018` PROTECTION_UNKNOWN；`019` TARGET_STALE；`020` DEMOLITION_IRREVERSIBLE；`021` TOOL_UNSAFE；`022` WIRE_NO_ROUTE；`023` WIRE_UNSUPPORTED；`024` WIRE_ENDPOINT_INVALID；`025` WIRE_CROSS_NOT_CONNECTED；`026` WIRE_LOAD_UNVERIFIED；`027` MM_UNAVAILABLE；`028` MM_CAPABILITY_DENIED；`029` MM_OUT_OF_RANGE；`030` MM_INTERRUPTED；`031` MM_ACCEPTANCE_UNVERIFIED；`032` BUILD_BLOCKED；`033` MATERIAL_SHORTAGE；`034` STEP_RETRY_EXHAUSTED；`035` PLAN_STALE。

本包保证 `BlueprintIssue.code`、`FormationIssue.code`、`WireResult.failureCode`、`BlueprintIssue/Meta`、`DemolitionOrder/RepairOrder`、`MmState.deniedReasons` 能携带这些码；本包不新增 `RTS-BLD-*` 码，成功路径不伪造错误码，诊断带世界格/变换/证据。

## 7. 边界表（12 条）

| # | 边界输入 | 必须结果 | 对应测试（实现包） |
|---|---|---|---|
| 1 | 旋转/镜像（24 朝向 × 8 镜像） | `T=R·F` 作用于锚点/朝向/连接位/覆盖板面；`W` 固定；`world=C+T(p−A)`；未知属性拒绝；GT 多方块默认拒绝镜像 | `TransformExhaustiveTest`、`AnchorFormulaTest` |
| 2 | 阵列（含首份、正/负步长、零轴、重叠） | `count=3` 得 3 份、材料×3、坐标精确；`count=1` 仅首份；`count>1` 且 step 分量为 0→拒绝不折叠；同预期共享/不同预期冲突，不双扣料 | `ArraySpecTest` |
| 3 | 反向框选（第一角>第二角） | `first` 保留；`A/B` 归一；正向/反向同 `Bounds`/`Blueprint`/锚点/`Transform`/`Array`/`planHash`；不隐式丢最低层 | `AnchorFormulaTest`、`BuildPlanDeterminismTest` |
| 4 | 控制器落点（EBF/Railcraft/错向） | `C+T(c−A)+T(d)`；`pivot=c` 首份落 `W`；EBF `c=(0,0,0)`、Railcraft 焦炉 `c=(0,1,−1)`；不得有“点击格=控制器格”隐式假设 | `AnchorFormulaTest` |
| 5 | 捕获/BE/隐私/未知方块 | BE 白名单；库存/能量/网络/玩家数据排除；未知方块保留 `missing` 不当空气；不信任材料表；原文件不动 | `BlueprintPrivacyTest`、`BlueprintDiffTest` |
| 6 | 格式：不支持/损坏/过新/超限 | 4 读 2 写；分别 `008/009/010/007`；保留原件不覆盖；Sponge/BG 无 BE 显式告警；旧 RTS 迁移 | `BlueprintCodecTest`、`R2JsonCodecTest` |
| 7 | 多方块成型/错向/未加载/跨维 | 放完≠`FORMED`；缺格/错向→`INCOMPLETE`；不可读/不支持→`UNKNOWN` 且不缓存成功；跨维→`015`；未加载→等待或 `016`，不静默跳过/不先扣料 | `FormationStateTest`、`GtFormationVerifierTest` |
| 8 | 保护/保护变更/占用 | `DENY>UNKNOWN>ALLOW`；计划、派发、每次动作前按当前 revision 重查；变更即停；工作区/白黑名单不是保护；仅显式 `Occupancy` 生效 | `ProtectionPolicyTest` |
| 9 | 拆错（身份/同型不同机）与拆除不撤回 | `block+meta+machineId` 全比；不符/被替换/保护→`019` 不拆；已送达不可回滚；取消/失败/部分→`RepairOrder`（显式新任务）；连锁/AoE 上限 512 并每次重判手持，不安全→`021` | `DemolitionRepairTest` |
| 10 | 布线交叉/复用/端点/失败 | 端点显式不猜；异网异线不得共格；交叉不连；仅显式 junction 可共格；仅同族同型号同色安全续接才复用；失败不部分放置、不扣料 | `WiringRulesTest`、`WiringRouterTest` |
| 11 | 布线负载/频道 | 负载/电压/频道/AE 频道无法确认→`UNVERIFIED`（`026`）；显示“已连线，负载待核实”；不伪造容量/可用性；无路/不支持族→`022/023/024` | `WiringRulesTest`、`WireExecTest` |
| 12 | MM 只读/能力/范围/中断/验收 | 未装/非 MM/版本不符→`027`；tier/升级/能量/AE/权限不足→`canExecute=false`+`028`；超距/未加载/跨维→`029`；断能/松手/中断→`030` 不判成功、报已完成/剩余、不自动重放；验收只以世界回读；不写 NBT/不调内部包/不模拟右键；不与原生计划双扣料 | `MmReadOnlyAdapterTest`、`MmGuidedTest` |

## 8. 测试类与命令

- 本包只冻结 API，不新增测试文件；C06 §7 的测试向量与测试类由实现包落盘验证本包类型/公式：纯测试 `archcore.blueprint`：`TransformExhaustiveTest`、`AnchorFormulaTest`、`ArraySpecTest`、`BlueprintCodecTest`、`BlueprintPrivacyTest`、`BlueprintDiffTest`；`archcore.structure`：`StructureSpecTest`、`FormationStateTest`；`archcore.build`：`BuildPlanDeterminismTest`、`ProtectionPolicyTest`、`DemolitionRepairTest`、`ProjectionStateTest`；`archcore.wire`：`WiringRulesTest`、`WiringRouterTest`。R2 无头/MC 兼容：`VanillaNbtCodecTest`、`SpongeSchemCodecTest`、`LitematicCodecTest`、`BuildingGadgetsCodecTest`、`R2JsonCodecTest`、`CaptureTest`、`GtFormationVerifierTest`、`MmReadOnlyAdapterTest`、`MmGuidedTest`、`WireExecTest`、`PlacementTest`。
- 命令（在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径）：

```powershell
.\gradlew.bat compileRtsApiJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.*" --console=plain
```

期望：`compileRtsApiJava` 为 `BUILD SUCCESSFUL`（本包验收线）；测试命令供 P079–P103 落盘后执行，本包不声称其已通过；本包不跑 `r2Test`/实机（纯 API，无运行面）；MM/GT/StructureLib/全息实机由 P099–P102 另行记录。

## 9. GitHub 交付

- 分支 `pkg/P006-api-build`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-api): freeze blueprint, build and wiring contracts`；PR 标题 `[P006] API 建筑、蓝图与布线`；标签 `r2` `wave-0` `priority-p0` `module-api`；里程碑 `R2 W0`。
- 正文按 `04` §5.2：61 个新文件、C06 逐类型/公式/常量/错误码对应、锚点/阵列/MM 只读/布线/保护签名落点、零 MC/Gson/旧代码证据、与 P079–P103 接缝表；不合并、不 force push；发现缺口→回执写 `CONTRACT-GAP`/`BLOCKED`，不自行改契约或包外文件。

## 10. 红线与回执

- 红线：只写 §3 的 61 个文件；不写实现/算法/编码器/路由/适配/渲染/相机/选择；不定义 `ItemKey`/`CancelToken`/`Task`/`Instruction`/`Reservation`/`WindowSnapshot`/`Recipe`/`Ui*`；不写团队/服务端/网络/权限字段；不改 C06 冻结字段/枚举顺序/签名/公式/常量值，不新增 `RTS-BLD-*` 码；不引入 MC/Forge/GT/LWJGL/Gson/旧 `com.gtnhrts.*`；不改构建、旧代码、旧测试或其它 docs。
- **CONTRACT-GAP（不自行造类型）**：① C06 `BuildPlanner.plan`/`WiringRouter.route` 使用 `CancelToken`，但当前 C01/C02 未冻结其 FQCN（`03` 的 P012 把取消抽象列在 `core/runtime`）；本包只引用简单名、不定义，需总控在 C01/C02 或 API 中冻结 FQCN（API 不能依赖 `rtsCore`）。② `ItemKey` 已由 C02 冻结为 `com.gtnhrts.rts.api.resource.ItemKey`（C06 只写简单名），本包按该 FQCN 引用。③ C06 §4.10 的 14 个冻结常量未给 FQCN；本包按 §4 挂到已有类型（不新增顶层类型），若总控/C06 改为独立常量类型，以 C06 修订为准。④ C06 未显式把 `W/C` 绑定到 `BuildSite/BuildPlan.anchorCell` 与 `targetMin/targetMax`；本包按 §3.3 绑定 `anchorCell=W`、`targetMin=C`（不改公式）。
- 回执（`04` §5.4）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际新增 61 个 API 文件；命令与通过数（`compileRtsApiJava`）；实机“未做（纯 API，无运行面）”；偏离“无/列表（含上述 CONTRACT-GAP）”；未解决“无/列表”，给后继包：`Blueprint`/`Transform`/`ArraySpec`/`BuildPlan`/`ProtectionPolicy`/`MmState`/`MmGuide`/`WiringRouter` 为直接实现入口，锚点/阵列/MM/保护/布线语义不得放宽。
