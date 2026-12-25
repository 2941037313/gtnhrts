# P100 · 物质操纵仪能力、状态、坐标与限权（只读）— 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `833dfa4`**（最终clean分支 `pkg/P100-mm-adapter @ 5efffc2`，基e72638c，提交 `bba2881`/`3c44d12`/`5efffc2`；2026-12-25 12:40 总控复核合入；最新含P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsArchitectJava r2Check --no-daemon` BUILD SUCCESSFUL 2m54s，**1195 PASSED/0 FAILED** = 纯测试778（既有，182纯套件bad0，P100无纯测）+ r2Test417（既有394+P10023：MmCapability7/MmCoordinates4/MmRangePermission6/MmReadOnlyAdapter6；全部bad0；P016 ArchUnit/语言/源规则全绿）；与面包旧基线696+332+23=1051一致无回归。diff21路径=architect.mm.state16生产+src/test4类23+交接，仅本包无语言/资源/build/API/旧源；测试按契约置src/test由r2Test，无OptionB偏离。实现：read-only Matter Manipulator状态/能力/坐标/选区/范围/权限/tranform读取适配；真实MM 0.1.77识别文本/NBT形态/权限本地化/模式升级能量范围值为文档口径保守fail-closed；基线Requirements仅MOVING且无已知升级；真实MC只读Facts适配与实机验证待P147；不写/不改工具状态不执行操作；未实机/未打包/无独立reviewer仅总控复核)
- 执行者：面包（dsh-4rxv8）；副队长豆沙正式派工，总控山楂确认
- 分支 / worktree：`pkg/P100-mm-adapter` @ `.agents/worktrees/P100-mm-adapter`
- 基线：`rewrite-v2 @ e72638c`（代码 `f03882a`，53 包；已含 P006/P029/P079/P100 依赖）
- 提交：
  - `bba2881` feat(r2-mm)：16 个生产文件
  - `3c44d12` test(r2-mm)：4 个测试类（23 个 `@Test`）
  - 本交接文档提交在末尾（docs）
- 写集：仅新增本包文件，共 20 个新增路径（16 生产 + 4 测试）；无语言/资源配置、无 API/build/CI/旧代码/其它包改动；工作树干净。
- 依赖：P006 API（`ToolKind.MATTER_MANIPULATOR`/`ToolCapability`/`MmState`/`GridPos`/`Transform`/`Face`）、P029 `WorldSnapshot`/`PlayerView`/`BlockView`/`WorldPos`/`BlockPos`/`Observation`/`Confidence`、P079 蓝图语义；未改它们。

## 1. 已完成（实现范围）

### 1.1 探测与识别

- `MmHeldItemProbe`（`@FunctionalInterface`）：唯一探测输入端口 `Facts read()`；`Facts(itemPresent, registryName, className, tooltip, chat, modVersion, tier, rangeBlocks, energySufficient?, modes, nbt, source)` 全部为只读观测值：
  - `tier`/`rangeBlocks` 0 表示不可读/未知；`energySufficient` 为 `Boolean`，null 表示未知；`modes` 为已观测广告模式排序不可变集；`nbt` 为仅本次读取的 neutral `Map<String,Object>`（构造时仅做顶层不可投降复制，生产代码从不修改/不保留写入句柄）；`source`/字符串字段校验长度/无 NUL；有 `absent(source)`、`energySufficientObserved()`、`fixed(facts)`、`unavailable()` 辅助。
  - 不 import/加载/调用任何 Matter Manipulator 内部类、包、网络或反射；无持有物品句柄、无写入/右键/输入注入 API。真实 MC 读手持物/NBT 的 Adapter 由 P147/集成层实现并向本端口注入只读 Facts。
- `MmModDescriptor(detected, modVersion, compatible, source)`：基准版本冻结 `0.1.77`；`unavailable(source)`、`detected(version, source)`（`compatible = "0.1.77".equals(version.trim())`，未知版本不兼容）、`usable()=detected&&compatible`；不变量 `compatible => detected`。
- `MmProbe`：`inspect(Facts)` 仅按观测到的注册名/类/工具提示/聊天识别；将文本小写并折叠非字母数字后包含 `mattermanipulator` 标记即识别为 MM；版本不符/未知仍 `detected=true,compatible=false`；非 MM/未持有时 `detected=false`。**不用显示名作身份、不读取 NBT 来猜物种/物品身份**；每次调用重新判断，无缓存。

### 1.2 只读 NBT 白名单投影

- `MmNbtSnapshot`（不可变 record）：白名单字段的只读值副本：`placeMode`, `coordA`, `coordB`, `coordC`, `arraySpan`, `transform`, `cable`, `charge`(OptionalLong), `installedUpgrades`(Optional<Set<String>>)；缺字段保持 `Optional.empty()`，不补默认；`empty()`；校验 token 长度/无控制字符、transform 合法、charge>=0、upgrades 不可变排序集；不保留任何可写 NBT/compound 句柄。
- `MmNbtReader`：`read(Map<String,?> raw)` → `Result(Status{OK,REJECTED}, snapshot, code, notes)`；`REJECTED_CODE="RTS-BLD-028"`；`raw==null` 视为“未提供 NBT”返回 OK 空快照（缺失字段随后由 Adapter 拒绝 028），空 map 亦 OK 空快照；只有 `WHITELIST_KEYS`（恰为 §3 白名单 9 键）被投影；未知/危险键（Items/Inventory/owner/energy/…）从不进入快照。
  - 严格只读校验树（输入 map/list 不被修改/不被保留）：`MAX_DEPTH=32`, `MAX_NODES=8192`, `MAX_STRING_LENGTH=65536`, `MAX_COLLECTION_SIZE=4096`, `MAX_UPGRADES=256`；只接受 String/Boolean/Byte/Short/Integer/Long/String/有限 Float/Double/Map<String,?>/List<?>；null、非有限浮点、非 String 键、不支持类型、超深/超节点/超长字符串/超大集合 → `REJECTED` + `RTS-BLD-028` + 稳定 note。
  - 字段严格形态：`placeMode`/`cable` 非空字符串（≤128 无控制）；坐标/`arraySpan` 恰为 `{x,y,z}` 的整数 compound（各 int 范围）；`transform` 恰为 `{forward,up,mirrorMask}`（forward/up 字符串，mask 整数）；`charge` 非负整型数；`installedUpgrades` 为最多 256 个非空字符串的 List（去重为只读排序 Set）；任何字段形态不符/越 int/损坏整份拒绝，不产生部分快照。

### 1.3 变换、选择与坐标

- `MmTransformReader`：`forward/up/mirrorMask` ↔ `Transform` 严格 24×8 域：
  - `parseFace(text)` 大小写不敏感 trim 匹配 `Face` 枚举名；`problem(forward,up,mask)` 返回空或 `unknownForward`/`unknownUp`/`mirrorMaskOutOfRange`/`notOrthogonal`；`read(...)` → `Optional<Transform>`；`isValid(Transform)`；`placeholder()` = `Transform(Face.NORTH, Face.UP, 0)`（语法合法占位，仅用于 `deniedReasons` 非空的不可用/拒绝快照，绝不当已观测变换）。
  - 24 个旋转 = 6 forward × 4 垂直 up（含上下/四向）；mirrorMask 0..7 共 8 个翻转 → 192 合法；平行/反平行 up、未知面、mask 越界全部非法，不猜。
- `MmSelection(placeMode?,coordA?,coordB?,coordC?,arraySpan?)`：从 `MmNbtSnapshot` 取出的原始选择字段（保持缺失）；`from(snapshot)`。
- `MmCoordinates`：`WORLD_COORDINATE_LIMIT=30_000_000`；`resolve(selection, dimension[, coordinateLimit])` → `Result(valid, dimension, coordA?,coordB?,coordC?,arraySpan?,notes)`；所有现存坐标都属于单一显式 dimension；A/B/C 各分量绝对值不得超过坐标界（超界记 `coordinateOutOfRange:coordA/B/C`，不截断、不钳制）；`arraySpan` 原样保留不校验/不展开；空坐标合法。实际与玩家/快照同维比较在 `MmRangeCheck` 进行（`selectionDimension` 可显式传入 Adapter 重载）。

### 1.4 权限只读

- `MmPermission(owner,security,claim,ae,uplink,source)`，`Access{ALLOWED,DENIED,UNKNOWN}`；`unknown(source)`/`allAllowed(source)`/`allAllowed()`/`deniedReasons()`；只有显式 `ALLOWED` 放行；`DENIED`/`UNKNOWN` 均拒绝，原因 token 形如 `RTS-BLD-028:permissionOwnerDenied|Unknown`、`permissionSecurity…`、`permissionClaim…`、`permissionAe…`、`permissionUplink…`。
- `MmPermissionReader`：仅从观测到的工具提示/聊天文本读取稳定标记：`owner|security|claim|ae|uplink` `=` `ALLOW|ALLOWED|DENY|DENIED|UNKNOWN`（大小写不敏感、可分布于 tooltip/chat）；同一键缺失/未知值/在 tooltip 与 chat 冲突→`UNKNOWN`；重复同值不算冲突；只记录来源 `source`。绝不改权限/不默认允许；NBT 白名单不含权限键，故不读 NBT 权限。**此归一化标记语法非真实 MM 本地化文案结论**，P147 需把真实提示/聊天映射为这些标记或保持 UNKNOWN。

### 1.5 能力评估

- `MmCapabilityEvaluator`：
  - `Requirements(minTier, requiredUpgrades, knownUpgrades, knownModes)`：校验 minTier 1..1,000,000、required⊆knownUpgrades、token 合法；`Requirements.baseline() = (1, {}, {}, {"MOVING"})`。基线仅承认合同明示的 `MOVING`，不猜其它模式/升级名；P147 实机记录真实值后经构造注入更完整政策。
  - `Input(tier, charge, energySufficient, placeMode, upgrades, modes, rangeBlocks, permission)` 全量观测输入校验。
  - `Result(readOnly, canExecute, tier, rangeBlocks, charge, energySufficient, modes, deniedReasons)` + `toToolCapability()`；`canExecute = deniedReasons.isEmpty()`，`readOnly=!canExecute`；不变量：`canExecute => !readOnly` 且 `deniedReasons` 为空，`!canExecute => deniedReasons` 非空。
  - 评估（全部保留，不短路，排序去重）：
    - `tier < minTier`（含 0 未知）→ `RTS-BLD-028:tierInsufficient`；
    - 缺必需升级 → `requiredUpgradeMissing:<name>`；安装未知名升级 → `unknownUpgrade:<name>`；
    - `!energySufficient` → `energyInsufficient`；`charge<=0` → `chargeEmpty`（有电量但 energySufficient 非真仍拒；有 energySufficient 但 charge 0 亦拒；不把有电量当可执行）；
    - `rangeBlocks<=0` → `rangeUnknown`（范围事实未知先拒，不进入执行）；
    - `placeMode` 空 → `placeModeMissing`；不在 `knownModes` → `modeUnknown:<mode>`；已知但未在观测 modes 广告 → `modeNotAdvertised:<mode>`；广告模式含未知名 → `unknownMode:<mode>`；
    - 逐项权限非 ALLOWED → 对应 `permission*Denied/Unknown`；
  - `ToolCapability(kind=MATTER_MANIPULATOR, readOnly, canExecute, tier, rangeBlocks, charge, energySufficient, modes, deniedReasons)` 字段全部实读值；不执行、不扣料、不写权限。

### 1.6 逐块范围/维度/加载

- `MmRangeCheck.check(MmCoordinates.Result coordinates, WorldSnapshot snapshot, int rangeBlocks)` → `Result(allowed, checkedCells, rejectedCells:[RejectedCell(pos,reasons)], evidenceCodes, deniedReasons)`：
  - 坐标集 = 现存 `coordA/coordB/coordC` 的最小/最大闭包盒（含边界，逐块 `(x,y,z)` 全部枚举）；`arraySpan`/`transform` 不展开；无现存坐标→显式 allowed、checkedCells=0；非法坐标或负 range 抛 `IllegalArgumentException`；
  - 若盒体积 > `MAX_CHECKED_CELLS=262144` → 整选拒绝（allowed=false, checkedCells=0, rejected 空, evidence `RTS-BLD-029`, denied `RTS-BLD-029:SELECTION_TOO_LARGE`），**不静默丢块、不部分接收**；
  - 玩家当前位取 `snapshot.player().eye()`（非锚点、非固定源区）；距离为眼睛方块坐标到格坐标的平方欧氏距离 ≤ `rangeBlocks^2`，超距格记 `RTS-BLD-029:OUT_OF_RANGE`；
  - 维度：若选择 `coordinates.dimension()`、玩家 eye 的 dimension 与快照 dimension 任一不一致 → 该格只记 `RTS-BLD-015:DIMENSION_MISMATCH`（不读距离/加载）；
  - 加载：按快照 `blocks()` 位置索引，重复位置首项优先；缺失或 `loaded=false` → `RTS-BLD-016:CHUNK_UNLOADED`；不强制加载、不从空气猜；
  - 每格保留全部适用 reasons（按字典序）；`rejectedCells` 按坐标排序；任一拒绝则 `allowed=false`，所有拒绝格列出；`evidenceCodes` 始终含 029 并含实际出现的 015/016；`deniedReasons` 含 `RTS-BLD-029:CELL_REJECTED` 及各格原因；allowed 时全空；
  - `WorldSnapshot` 的时间/置信度新鲜度由调用方/P029 保证；本包读取其 tick/revision/dimension/player/blocks 不再重读世界。

### 1.7 证据、校验与唯一入口

- `MmEvidence(observedAtTick, worldRevision, dimension, source, modVersion, primaryCode, codes, notes, rejectedCells, checkedCells)`：
  - `primaryCode` 仅 `""`/`RTS-BLD-027`/`RTS-BLD-028`/`RTS-BLD-029`；`codes` 仅 `RTS-BLD-015/016/027/028/029`（primary 非空必须出现在 codes）；`notes` 仅稳定短 token（去重排序、无控制字符/异常原文）；`rejectedCells` 去重坐标排序；`success()` = 无 primary/codes/rejected；`hasCode`；记录 `observedAtTick`/`worldRevision`/`dimension`/`source`/`modVersion`。
- `MmStateValidator.problems(MmState, ToolCapability)`/`isValid`/`requireValid`：检测 kind 非 MATTER_MANIPULATOR、kind 不一致、deniedReasons 不一致、tier/charge 不一致、undetected 无拒绝、不可执行却无拒绝、可执行却 readOnly/未检测/有拒绝/空 mode/非法 transform/charge<=0/energySufficient=false/tier<=0 等矛盾；Adapter 每次返回前 `requireValid`。
- `MmReadOnlyAdapter`（唯一入口）：
  - 构造 `(MmHeldItemProbe[, Requirements])`，默认 `Requirements.baseline()`；不可变、无静态缓存；`read(WorldSnapshot)` 默认选择维度=快照维度；`read(WorldSnapshot, int selectionDimension)` 支持显式选择维度。
  - 每次 `read`：
    1. 调 `probe.read()`；`Throwable` 非致命异常/`null` → `027:probeFailed`（fatal `VirtualMachineError`/`ThreadDeath` 重抛）；不缓存结果；
    2. `MmProbe.inspect`：未识别/非 MM → `027:notMatterManipulator`；版本未知/不符 → `027:versionUnknown|versionMismatch`；
    3. `MmNbtReader.read(facts.nbt())`；损坏/超限/异常 → `028:nbtRejected` + notes，且仍补齐所有缺失必填项 reason；
    4. 必填字段缺失 → `028:placeModeMissing/arraySpanMissing/transformMissing/chargeMissing/upgradesMissing`（`installedUpgrades` 必须显式存在，即使空列表）；可选 A/B/C/cable 缺失不拒绝；坐标越界 → `028:coordinateOutOfRange`+notes；
    5. `MmCapabilityEvaluator.evaluate` 产生全部 028 能力/权限/模式/升级/能量原因；`MmPermissionReader.read(facts)` 取权限；`Facts.modes` 输出到承载；
    6. 若 `coordinates.valid && rangeBlocks>0` 调用 `MmRangeCheck`，把范围拒绝原因/证据/拒绝格并入（即便已有 028 也运行，以记录全部同时失败原因）；`rangeBlocks<=0` 时已有 028 rangeUnknown，不产生 029；
    7. 主码优先级 **027 > 028 > 029**：存在 028 原因→`RTS-BLD-028`；否则存在范围/015/016 原因→`RTS-BLD-029`；全无→`""`；所有原因收集排序去重到 `state.deniedReasons`、`capability.deniedReasons`、`ReadResult.deniedReasons` 完全一致；
    8. 产出 `MmState`：可用时 `detected=true`、实际 modVersion/tier/placeMode/coords/arraySpan/transform/charge/upgrades，`source="mm-readonly-adapter"`，`observedAtTick=snapshot.tick()`；拒绝/缺失值处用空串/Optional.empty/零 GridPos/占位 Transform/0 charge/空 upgrades 等 **不可用占位**，`deniedReasons` 非空，绝不能当观测值用于引导；
    9. 产出 `ToolCapability`：全满足时 `readOnly=false, canExecute=true, deniedReasons=[]`；任一拒绝时 `readOnly=true, canExecute=false, deniedReasons=全部原因`；kind 始终 `MATTER_MANIPULATOR`；`rangeBlocks/tier/charge/energySufficient/modes` 取自 Facts/NBT 实读值（未知可 0/null）；
    10. 产出 `MmEvidence`（observedAtTick/worldRevision/dimension/source/modVersion/primary/codes/notes/rejectedCells/checkedCells）；返回 `ReadResult(descriptor,state,capability,evidence,primaryCode,deniedReasons)`，`success()` 要求 primary 空、denied 空、state.detected、capability.canExecute。
  - 不写 NBT/世界/库存/权限、不执行/不扣料/不引导/不验收、不调 MM 内部类/网络、不模拟右键、不在 RTS 相机下驱动输入；无团队/服务端/线程/静态可变状态/文件 IO。

## 2. 实际写集（20 个新增路径）

```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/mm/state/         (16)
  package-info.java MmReadOnlyAdapter.java MmStateValidator.java
  MmModDescriptor.java MmProbe.java MmHeldItemProbe.java
  MmNbtSnapshot.java MmNbtReader.java MmSelection.java MmCoordinates.java
  MmTransformReader.java MmPermission.java MmPermissionReader.java
  MmCapabilityEvaluator.java MmRangeCheck.java MmEvidence.java
src/test/java/com/gtnhrts/rts/architect/mm/state/                  (4)
  MmReadOnlyAdapterTest.java MmCapabilityTest.java
  MmCoordinatesTest.java MmRangePermissionTest.java
```

- 只新增以上 20 文件 + 本交接；未改 `rtsApi`/`rtsArchCore`/`rtsAutomation`/旧源/构建/CI/语言/资源/其它 docs/`VERSION`/`package.ps1`；未改 P006/P029/P079/P101/P102/P103/P147 任何文件；无新增配置/持久化/语言文件。
- 生产 Java 只引用 `com.gtnhrts.rts.api.*` 与 JDK；**零 MC/Forge/反射/MM/旧 `com.gtnhrts.*` import**；纯只读模型+适配器逻辑由 P147/MC 适配层注入 Facts/WorldSnapshot/PlayerView。

## 3. 验证证据（命令 + 结果）

环境：独立 ASCII 镜像（把本分支 `src/` 与构建脚本复制到纯 ASCII TEMP 目录；真实 ASCII `GRADLE_USER_HOME` 为共享 Gradle 缓存的 ASCII 副本；JDK25 运行 Gradle、工具链 JDK17 编译/测试）。未在中文路径直接跑 Gradle，未改项目构建脚本。

1) 生产编译
```powershell
.\gradlew.bat compileRtsArchitectJava --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 2m 38s`（本包 0 error）。

2) P100 定向测试
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.mm.state.*" --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL`；4 个测试类，**23 tests / 0 failures / 0 errors / 0 skipped**：

| 测试类 | 用例数 | 覆盖 |
|---|---:|---|
| `MmReadOnlyAdapterTest` | 6 | 未装/非 MM/版本未知或不符→027、不生成可用状态；成功读取全字段/证据/能力/不可用占位/输入 NBT 未改且快照值副本；每次 read 重新探测无缓存（换手/不同快照 tick）；probe 抛 runtime/Linkage/AssertionError/null→027 probeFailed 不泄异常文本；空/缺失/损坏/非法 transform/越界坐标/未知模式/未知升级→028 完整原因；状态校验器捕获篡改矛盾（undetected/readOnly/canExecute/transform/denied 不一致） |
| `MmCapabilityTest` | 7 | 全满足才 canExecute=true/readOnly=false；tier 不足、必需升级缺、未知升级；energySufficient/charge 各自必须真实充分（仅电量不放行）；模式空/未知/未广告/广告未知；rangeBlocks 未知→028 rangeUnknown；权限 ALLOWED/DENIED/UNKNOWN 全五类令牌；多因完整保留排序不可变；Requirements/Input/Result 不变量与非法输入拒绝 |
| `MmCoordinatesTest` | 4 | 变换 24×8=192 合法 vs 96 平行非法全枚举、未知面/mask/大小写/占位；NBT 白名单完整/稀疏/null/空投影、未知危险键不进入快照、输入未改、不可变副本；每字段畸形/负数/非有限/超长/超大/超深/超节点/坏键全部 REJECTED+028+稳定 note；MmSelection/坐标维度/上下界 ±30,000,000/越界不钳制/arraySpan 原样/空坐标合法/值对象校验 |
| `MmRangePermissionTest` | 6 | 按眼睛逐格距离边界（=range 允许，>range 列出拒绝格）、负坐标、包围盒、无坐标零格；loaded=false/缺失/混合超距+未加载全列出且排序、无静默丢/部分接受；跨维 015、玩家维度错位/selectionDimension、超大选择整体 029；权限标记大小写/跨 tooltip+chat/缺失/拒绝/冲突/非法值/重复同值；Adapter 未知/拒绝/冲突权限→028 不执行、显式全允许→成功；逐格范围失败→029+拒绝格+证据、028 与 029 同时失败主码 028 且全部原因/证据保留 |

3) 整树复核（最终提交前）
```powershell
.\gradlew.bat r2Check --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 2m 6s`；JUnit XML 计数：

- `rtsPureTest`：**166 classes / 696 tests / 0 failures / 0 errors / 0 skipped**（基线全绿；P016 ArchUnit/语言/源码守卫通过）。
- `r2Test`：**77 classes / 355 tests / 0 failures / 0 errors / 0 skipped**（基线 `e72638c` 的 332 + P100 23；既有包无回归）。
- 合计 **1051 PASSED / 0 FAILED**（基线总控实测 1028 + 本包 23）。无红灯/占位测试被提交。

未执行/未声称：
- 未实机：没有 Minecraft/GTNH 实例、没有真实 MM 0.1.77 模组/存档/手持物/NBT/工具提示/聊天/权限文本；无真实 `MmHeldItemProbe` MC 实现（由 P147/集成层提供）。
- 未联网/未打包/未安装 JAR/未递增版本/未 push/未合并；未由总控独立复核前不计合入。

## 4. 偏离、口径与待披露

- **写集/测试路径**：严格 §3 的 16 生产 + 4 `src/test` 测试；无 Option B 偏离、无测试 helper 文件、无语言/资源文件。全部测试在 `r2Test`（MC/API 类路径）运行，生产本体仅依赖 API/JDK、无 MC/Forge 引用；因此其他纯/无头环境也可直接构造 Facts/WorldSnapshot 复算（但只在上述 Gradle 任务实际运行过）。
- **文档未冻结细节的显式口径**（均已实现并由测试锁定；若 P147/总控要不同口径需新提交/裁决，不在本包私改契约）：
  1. 识别标记=观测文本归一化后含 `mattermanipulator`；版本必须 trim 后精确 `"0.1.77"`；不猜靴名/物料 ID 白名单；真实 MM 注册名/类/工具提示需 P147 核对（可能是保守 false-negative）。
  2. 权限/模式/升级采用“观测归一化 token + Requirements/权限标记”注入；基线仅 `MOVING`、无已知升级；真实值需 P147 记录后扩展；未知一律 028。
  3. NBT 字段/类型/上限为本包严格口径（见 §1.2）；真实 MM NBT 形状/额外键需 P147 映射为 neutral Map 只读副本；上限（深度32/节点8192/字符串65536/集合4096/升级256）是保守选择并全部可测。
  4. 坐标范围界 `±30_000_000`（整数安全世界界）；`arraySpan` 原样保留不校验；Range 范围盒取 A/B/C 的闭包 min..max，不展开 `arraySpan`/`transform`，使用 `PlayerView.eye()` 欧氏平方距离 ≤ rangeBlocks²；选区跨维证据 015、未加载/缺失 016；大于 262144 格整选拒绝 `RTS-BLD-029:SELECTION_TOO_LARGE`（不静默丢块/不部分接受）。世界快照过旧/置信度由 P029/调用方保证，本包不重算。
  5. `MmReadOnlyAdapter` 明确不写 NBT/世界/库存、无右键/输入注入/网络/内部类调用；所谓 `ToolCapability.readOnly`：全部满足时 `readOnly=false,canExecute=true`（MM 原生能力就绪，但 Adapter 自身仍只读、不执行），任一拒绝时 `readOnly=true,canExecute=false`；符合 P006“readOnly=>!canExecute”不变量。`MmStateValidator` 以本包输出形状为契约，外部任意 MmState/ToolCapability 对不保证同结论。
  6. 失败时可读到的实际字段仍如实留在 MmState（例如未知模式 `placeMode="TELEPORT"`、越界原始坐标、未知升级名），同时 `deniedReasons` 非空、`canExecute=false`、`primaryCode` 对应 027/028/029；`detected=false` 仅用于 027；028/029 时 `detected=true` 但绝不可执行。缺失必填字段使用空串/Optional.empty/零点/占位 Transform；调用方必须以 `deniedReasons`/`canExecute`/`success()` 判定，不得使用被拒快照里的占位值。
  7. `MmProbe` 对 `tooltip/chat` 也作为识别来源；这可能把任意带有该词组的非 MM 物品保守识别为 MM，再由版本/能力/权限/范围拒绝（不会误放行）；P147 可 tighten 真实 registry/class 白名单但需裁决。
  8. `MmEvidence.notes`/`deniedReasons` 是稳定 token，不是 P006 冻结的 `RTS-BLD-*` 数字码；冻结码只出现在 primary/codes/reason 前缀（027/028/029/015/016），无新增码。

## 5. 未完成 / caveat / 实机待验

1. **未实机**：没有 GTNH 游戏/真实 MM 0.1.77 安装；未实际读取真实 MM 物品 NBT/模式名/升级名/权限 UI 文案/AE 网络/uplink/电荷/射程/tier；未执行原生引导/右键/输入注入/放置/拆除；所有行为断言均为无头纯模型/适配器测试（消费者只有本包测试，无 P101/P102 端到端）。
2. **真实 MM 0.1.77 事实未冻结**：`0.1.77` 版本字符串、字段 `forward/up/mirrorMask`/坐标 compound/`installedUpgrades` 列表等来自规划文档而非实机抓包；真实 MM 可能用不同键名/嵌套类型/数值口径（例如 charge/energy 的实际字段、升级/模式命名、聊天/工具提示本地化文本）。这些在 P147 实机记录并裁决前，本包采用保守 fail-closed；**未实机的识别/能力/权限/范围不能当作实机通过**。
3. **P147 接入步骤（未做）**：为 `MmHeldItemProbe` 提供真实只读适配器：仅当玩家手持物注册名/类/提示/聊天识别为 MM 时读取工具提示/聊天与白名单 NBT 的**副本**（不暴露写句柄/不改 NBT）；记录真实 MM 版本/mode/upgrade/tier/range/energy/AE/uplink/权限文本并更新 `Requirements`/权限标记映射；用真实 `WorldSnapshot`/PlayerView 调 `MmReadOnlyAdapter.read(snapshot[,selectionDimension])`；对比实测 `MmState`/`ToolCapability`/`MmEvidence`；验证超距/未加载/跨维与拒绝格列表、权限不足/未知拒绝、换手/换维度/重登/版本变化重新探测不缓存；再交总控复核后才可把对应项标实机通过。
4. **P101/P102 接缝**：只提供 `MmState`、`ToolCapability`、`MmEvidence`、`ReadResult.success()`/`primaryCode`/`deniedReasons`；不产出 `MmGuide`/`MmAcceptance`，不做映射/引导/验收/原生计划/降级/权限写入/世界动作。P101/P102 必须检查 `deniedReasons` 与 `canExecute`；`MOVING` 目前仅作为已知模式记录（Transform 仍按 24×8 校验，未额外忽略），P101 若要忽略 Transform 语义由 P101 处理；本包不把 MM 朝向当 RTS 计划朝向。
5. **无状态/持久化**：本包不写任何文件/存档/配置/日志/语言，不持有静态缓存；每次 `read` 重新探测，调用方保存证据时自行负责范围/版本归属。无团队/服务端/线程/UI/命令。
6. **验证声明**：23 个 P100 测试定向通过；整树 `r2Check` 1051/0（纯 696+r2Test355）通过；仅本地提交，未 push/未合并、未打包/未安装、未实机；等待副队长豆沙预复核并转总控山楂终审。

## 6. 边界表覆盖（§7 八行逐条）

| # | 边界输入 | 实现结果 | 证据/测试 |
|---:|---|---|---|
| 1 | 未装/非 MM/版本不符 | `MmProbe.inspect` 返回 detected=false 或 compatible=false；Adapter 027、`MmState.detected=false`、均无可用执行；不写 NBT | `MmReadOnlyAdapterTest.absentNonMmUnknownVersionAndMalformedProbeAllYield027WithoutUsableState`（未装/非 MM/0.1.76/空版本）；`probeException...` 027 probeFailed；`MmStateValidator` 拒不可信组合 |
| 2 | 只读 NBT/坐标/模式/电荷 | `MmNbtReader` 仅白名单投影为不可变值副本；缺字段 Optional.empty/后续 denied；输入未改/无写回；证据含 observedAtTick/revision/source/modVersion | `MmCoordinatesTest.nbtReaderProjectsOnlyWhitelistedFieldsAsImmutableCopies`、`malformedOversizeOrOverdeepNbtIsRejected...`；`MmReadOnlyAdapterTest.successfulRead...`（raw 未变、快照副本、不可变 upgrades） |
| 3 | tier/升级/能量/AE/uplink/权限不足 | 逐项 denied token、全保留排序；`canExecute=false`、`readOnly=true`、`deniedReasons` 非空；不执行/不扣料；仅电量不够仍拒 | `MmCapabilityTest.tierAndUpgradeShortfalls...`、`energyAndCharge...`、`onlyKnownModes...`、`missingOrUnknownRange...`、`everyPermission...`、`multipleDenials...`；`MmReadOnlyAdapterTest.missingOrMalformed...`；`MmRangePermissionTest.adapterReports...` 同时失败 |
| 4 | 权限未知/不可读 | `MmPermissionReader` 缺失/冲突/未知值→UNKNOWN；`MmPermission.deniedReasons` 028 *Unknown/*Denied；Adapter 记录权限 source/未默认允许；无权限写 | `MmRangePermissionTest.permissionMarkers...`（缺/deny/conflict/badValue/repeated/case）；`adapterRefusesUnknownOrDenied...`（未知/拒绝/冲突→028 全部五权限 token，显式全允许→成功）；`MmCapabilityTest.everyPermission...` |
| 5 | 逐块范围（非锚点）/跨维/未加载/超距 | `MmRangeCheck` 按 PlayerView.eye 逐块枚举闭包盒；015 跨维、016 缺失/未加载、029 超距；列出全部 rejectedCells，无静默丢/部分接受；超大整选拒；Adapter 029 并保留全部原因/证据 | `MmRangePermissionTest.rangeIsCheckedPerCell...`（边界/负坐标/包围盒/空）；`unloadedMissingAndMixed...`（未加载/缺失/混合/全列出排序）；`crossDimensionAndOversized...`（015/整体 029/上限）；`adapterReportsPerCellRangeFailures...`（029 拒绝格+016 证据、028+029 同时失败） |
| 6 | 变换/模式/升级未知或不可解析 | `MmTransformReader` 24×8 严格域，未知/不垂直/mask 越界→空/原因；NBT Reader 损坏整份 028；未知 mode/upgrade→028，不猜、不生成可执行状态；占位 transform 仅在 denied 快照且 canExecute=false | `MmCoordinatesTest.transformDomainIsExactlyTwentyFour...`（192/96 全枚举/未知面/mask）；`malformed...` invalidTransform/unknown/非法类型；`MmReadOnlyAdapterTest.missingOrMalformed...`（bad transform/未知模式/未知升级） |
| 7 | 换手/换维/重登/版本变化 | 每次 `read` 调 `probe.read()`，无缓存成功；新快照换观测 tick/revision；版本变/缺失立即 027；跨维由 `selectionDimension` 与 snapshot/player eye 即时比较得 015/029；重登只需新调用无状态 | `MmReadOnlyAdapterTest.everyReadReprobesAgain...`（good→absent→new good，计数 3、tick 40→41→42，新 adapter 也重新探测）；`absentNonMm...` 版本变化；`MmRangePermissionTest...` 跨维/玩家维度；交接披露真实“重登”机制未实机 |
| 8 | 相机/输入隔离 | 生产零 MC/Forge/反射/MM 内部/网络/右键/输入/文件/线程/静态可变状态；只读 Facts/Snapshot，不改变 raw NBT；Adapter 不调用任何执行；`MmEvidence` 只含稳定码/原因/计数/拒绝格，无 NBT 值/聊天原文/异常文本 | `MmReadOnlyAdapterTest.successfulRead...`（输入未变、快照副本）；`probeException...`（异常文本不泄）；静态搜索/整树 P016 ArchUnit/源规则通过（无旧包/无 stdout/无 Forge 注解）；未实机输入注入验证列 §5 |

## 7. 错误码/原因 token

- 主码（冻结 C06）：`RTS-BLD-027`（未装/非 MM/版本不符/探针异常）、`RTS-BLD-028`（NBT 损坏或缺失、transform/坐标/模式/升级/tier/能量/charge/rangeUnknown/permission）、`RTS-BLD-029`（范围/跨维/未加载/选择过大）；辅助证据码：`RTS-BLD-015`（跨维）、`RTS-BLD-016`（未加载/缺失）；未新增码。
- `RTS-BLD-027:*`：`notMatterManipulator`、`versionUnknown`、`versionMismatch`、`probeFailed`。
- `RTS-BLD-028:*`：`nbtRejected`、`placeModeMissing`、`arraySpanMissing`、`transformMissing`、`chargeMissing`、`upgradesMissing`、`coordinateOutOfRange`、`tierInsufficient`、`requiredUpgradeMissing:<name>`、`unknownUpgrade:<name>`、`energyInsufficient`、`chargeEmpty`、`rangeUnknown`、`placeModeMissing`、`modeUnknown:<mode>`、`modeNotAdvertised:<mode>`、`unknownMode:<mode>`、`permissionOwner|Security|Claim|Ae|Uplink` + `Denied|Unknown`。
- `RTS-BLD-029:*`：`CELL_REJECTED`、`OUT_OF_RANGE`、`SELECTION_TOO_LARGE`；`RTS-BLD-015:DIMENSION_MISMATCH`；`RTS-BLD-016:CHUNK_UNLOADED`。
- 证据 `notes`（稳定 token）：`probeFailed`、`notMatterManipulator`、`versionUnknown`、`versionMismatch`、`nbtRejected` 的 reader notes（`invalidPlaceMode`、`invalidCoordinate:<field>`、`invalidTransform:<reason>`、`invalidCharge`、`invalidCable`、`invalidInstalledUpgrades`、`tooManyInstalledUpgrades`、`nbtDepthExceeded`、`nbtNodeLimitExceeded`、`nbtStringTooLong`、`nbtCollectionTooLarge`、`nbtNonFiniteNumber`、`nbtUnsupportedValueType`、`nbtNullValue`、`nbtInvalidKey`、`invalidTree` 等）、`coordinateOutOfRange:<field>`；不含 NBT 值/异常原文/聊天全文。
- `MmStateValidator.problems` 内部 token：`kindMismatch`、`capabilityKindNotMatterManipulator`、`kindNotMatterManipulator`、`deniedReasonsMismatch`、`tierMismatch`、`chargeMismatch`、`undetectedWithoutDenial`、`nonExecutableWithoutDenial`、`executableReadOnlyContradiction`、`executableUndetectedContradiction`、`executableWithDenial`、`executableWithoutPlaceMode`、`executableWithInvalidTransform`、`executableWithoutCharge`、`executableWithoutEnergy`、`executableWithoutTier`、`invalidTransformWithoutDenial`；非冻结 RTS 码。

## 8. 给后继（P101/P102/P103/P147）的接口与下一步

- 直接调用：`new MmReadOnlyAdapter(heldItemProbe[, requirements]).read(worldSnapshot[, selectionDimension])` → `ReadResult`；先看 `success()`/`primaryCode`/`deniedReasons`，主码 027 不出可执行引导；`state()`（`MmState`）用于只读回显/映射前校验；`capability()`（`ToolCapability`）中 `canExecute`/`deniedReasons` 是能力信号；`evidence()` 提供版本/source/tick/revision/dim/码/拒绝格供 P101/P102/P103 披露与回读诊断。绝不从 `MmState` 占位字段猜测坐标/变换/权限；`MmStateValidator.isValid` 可复核 Adapter 返回自洽。
- Held item adapter（P147）：`MmHeldItemProbe` 每次返回新 `Facts`；真实手持物读取只读且仅取白名单 NBT **副本**；不要向本包传 MC `NBTTagCompound` 写句柄/可写 map 引用；`modes/tier/rangeBlocks/energySufficient` 必须实读，不可猜；`source` 用稳定标识；换手/换维/重登/升级变化自然产生新 Facts（本包无缓存）。
- Policy/标记（P147）：验证真实 MM 0.1.77 的 registry/class/tooltip/chat 标记、模式/升级名称、权限/AE/uplink 文案并更新 `requirements` 构造参数与（如需要）权限适配映射；不满足则保持 UNKNOWN/028；未确认前 baseline 只有 `MOVING` 且不允许任何升级。
- P101/P102：只消费本包产出；`MOVING` 语义记录与 Transform 已按 24×8 验证；`arraySpan` 原样记录；范围/权限/能力失败不执行；成功也不等于 RTS 收据/验收。P103 诊断只从 `MmEvidence`/reason token 派生，不含 NBT/库存/能量内部/隐私。
- 回滚：revert 本分支 3 个提交即可；无持久化/迁移/构建变更；未 push、未建 PR、未合并，待豆沙预复核并转山楂终审。
