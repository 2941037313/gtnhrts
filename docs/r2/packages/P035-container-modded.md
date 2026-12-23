# P035 · 模组容器适配

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P035 · 模组容器适配（抽屉/GT 罐/机器/背包/其他可验证容器/未知只读） |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；可 import MC/Forge；不 import 可选模组类/`main`/旧代码） |
| 重要度 / 波次 / 并行组 / 顺序 | P1 / W2 / W2-D / 35 |
| 前置包 | P031（目录/StorageRef 定位）、P033（窗口拒绝/身份语义）、P034（布局/只读/`SlotRole` 约定） |
| 后继影响 | P036/P037（语义参照）、P041（窗口拒绝）、P042/P043（只读边界）、P048（诊断）、P111（只读目录） |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/modded/**`、`src/test/java/com/gtnhrts/rts/automation/storage/modded/**`；不新增资源/依赖/语言 |
| 完成后状态 | 抽屉、GT 罐/机器、模组背包、通用 `IInventory`/`IFluidHandler` 容器可只读快照；全部 `canInsert/canExtract=false`；缺模组/版本不符 `UNAVAILABLE` 降级且不崩；模组窗口不可点；未知不猜槽、不执行 |
## 1. 四层边界
- **做什么**：为 `drawer`、`gt.tank`、`gt.machine`、`backpack`、`modded.inventory`、`modded.fluid` 提供只读 `StorageProvider` 快照；探测可选模组可用性并降级；对模组容器窗口给出“不可点击”守卫；对未知容器显式 `UNKNOWN`/`RTS-RES-003`，不猜槽位、不当空。
- **不做什么**：不写/不点/不取放/不开窗/不关窗/不模拟右键或直接改 `IInventory`/NBT/流体；不实现抽屉/GT/背包 GUI 的点击布局；不做 GT 多方块拓扑（P055）、流体双视图/整桶（P038）、AE2/LP（P036/P037）；不新增依赖/编译期引用可选模组类；不建目录/权限（P031/P047）；不把未验证容器写进支持清单。
- **以什么形式**：`com.gtnhrts.rts.automation.storage.modded` 下每 provider 一个 `ModdedStorageProvider implements StorageProvider`；`ModdedRefResolver` 把 P031 的 `StorageRef` 解析为位置/玩家槽；`ModdedProbe` 反射探测可选模组（`Class.forName(name,false,loader)`+`Loader.isModLoaded`，不初始化类）；`ModdedWindowGuard` 对模组窗口返回 `RTS-INT-016`；只返回 C02/C03 值对象与错误码。
- **做到什么程度**：`r2Test` 覆盖 6 类只读快照、只读标志、缺模组/不兼容降级、未知/未加载、模组窗口拒绝；真实抽屉/GT 罐/GT 机器/模组背包的读取、版本兼容、窗口行为**实机未做**，需在真实 GTNH 实例按 `04 K10` 逐容器登记后才可写入支持清单；本包不声称已支持自动取放。
## 2. 上下文与接缝（只读）
- 只读：C02 §2–§6、C03 §3/§7、`02 §7/§11/§14`、`04 §3.3/§4`、`09 ADR-11/17/19`、P031、P033、P034、P004、P003、P030；不读旧 `StationRegistry`/模组适配旧代码或研究。
- **P031**：`StorageId`/`StorageRef` 由 P031 生成；本包不定义 id 编码，消费注入的 `ModdedRefResolver.resolve(StorageRef)` → `ModdedRef`（方块 `dim/x/y/z` 或背包 `playerUuid/itemSlot`）；无 resolver 或无法定位 → `NEED_SHARED_CHANGE`/`BLOCKED`，不猜 id；未登记 provider/不可用条目由 P031 目录标 `available=false`。
- **P033/P041**：P033 只管窗口状态/身份；`ModdedWindowGuard.classify(WindowIdentity)` 对任何模组容器类型返回 `clickable=false`+`RTS-INT-016`（未验证布局不点）；P041 收到后不得发点击/关窗，按 P033 记证据；不把“只读快照”当作可点击窗口。
- **P034/P030/P038**：复用 P034 的 `SlotRole`/窗口槽位约定与只读/诊断风格，但不改 P034；物品/流体身份用 P030 的 `ItemKey`/`FluidKey`；GT 罐 mB 与容器物品双视图、整单元归 P038/P042，本包不换算、不双计。**P042/P043**：modded ref 只进只读目录/展示；不生成转移计划（槽 `canInsert/canExtract=false`）。
## 3. 精确写集（只新增；其余禁止）
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/modded/{ModdedKind,ModdedRef,ModdedRefResolver,ModdedCapability,ModdedProbe,ModdedReaders,ModdedStorageProvider,ModdedWindowGuard}.java
src/test/java/com/gtnhrts/rts/automation/storage/modded/{ModdedReadOnlyProviderTest,ModdedOptionalDependencyTest,ModdedWindowGuardTest}.java
```
- 不新增语言/配置/资源/依赖；玩家可见文案与 `messageKey` 由 P010/P041/P048/P115 映射，本包只出 `diagnosticCodes` 与稳定码。禁止：改 `build.gradle.kts`/`dependencies.gradle`/`rtsApi`/P030/P031/P033/P034/P036/P037/P038/P041/P042/P043/旧源码/旧测试/CI/`VERSION`/`docs/r2` 其它文件；新增 `compileOnly`/`implementation`；`import` StorageDrawers/GT/Backpack/Forestry 等可选模组类；反射 R2 私有字段；写 NBT/世界/背包/容器。
## 4. 契约与类型（FQCN = `com.gtnhrts.rts.automation.storage.modded`）
引用不重定义：C02 `StorageProvider/StorageSnapshot/StorageEntry/StorageRef/SlotRef/StorageId/Source/Confidence`、`ResourceKey/Unit`；C03 `WindowIdentity`（仅 `containerType`）；`ItemKey/FluidKey`（P030）。

| 类型 | 关键字段/签名 | 语义 |
|---|---|---|
| `enum ModdedKind` | `DRAWER("drawer"), GT_TANK("gt.tank"), GT_MACHINE("gt.machine"), BACKPACK("backpack"), GENERIC_INVENTORY("modded.inventory"), GENERIC_FLUID("modded.fluid")`；`providerId()/modId()/readOnly()=true` | 稳定 providerId；`modId` 为可选依赖名（generic 为 `null`，始终可用）；所有 kind 只读 |
| `record ModdedRef(String providerId, int dimension, int x, int y, int z, String playerUuid, int itemSlot)` | 方块位：`dimension/x/y/z`；背包位：`playerUuid` 非空、`itemSlot>=0`；二者互斥 | 由 P031 解析得到的位置；`dimension`/坐标可负；不持久化/不打印 |
| `interface ModdedRefResolver` | `Optional<ModdedRef> resolve(StorageRef ref)` | P031 提供；未知/不可解析返回空；不抛异常；测试注入假解析器 |
| `record ModdedCapability(ModdedKind kind, Availability availability, String reasonCode)`；`enum Availability { AVAILABLE, MISSING_MOD, INCOMPATIBLE }` | `reasonCode` 如 `missingMod:StorageDrawers`/`incompatible:gt`，不放路径/栈/版本自由文本 | 启动/首次探测结果；缓存，不在每 tick 重探；不可用不加载模组类 |
| `ModdedProbe` | `ModdedCapability probe(ModdedKind kind)`；`boolean classPresent(String className)`；注入 `ClassLoader`/`modLoaded` 谓词 | 只做 `Loader.isModLoaded`+`Class.forName(name,false,loader)`；捕获 `Throwable`（含 `LinkageError`/`SecurityException`）→ `INCOMPATIBLE`/`MISSING_MOD`；不触发静态初始化 |
| `ModdedReaders` | `RawSnapshot read(ModdedRef, ModdedKind, long tick)`（内部/测试注入 seam）；drawer/GT/backpack/generic 分支；读取失败抛内部 `ReadFailure(code/detail)` 由 provider 捕获 | 只读反射公开 API、`IInventory`/`ISidedInventory`、`IFluidHandler.getTankInfo`、物品 NBT；不调用 `drain/fill/set`、不写 NBT |
| `ModdedStorageProvider implements StorageProvider` | `providerId()`；`supports(StorageRef)`；`read(StorageRef, long tick)`；构造注入 `ModdedKind`、`ModdedRefResolver`、`ModdedProbe`、`ModdedReaders`；`specs(ModdedRef)` → `List<ModdedSlotSpec(int index, ResourceKind kind, int capacity, boolean canInsert, boolean canExtract)>`（全部 `false/false`） | `read` `@MainThread`、不抛；未加载/不可用/未知 → `UNKNOWN` 快照+码；同实例内 revision 单调；`Source`：drawer/backpack/generic→`CONTAINER`，GT→`MACHINE` |
| `ModdedWindowGuard` | `GuardDecision classify(WindowIdentity identity)`；`record GuardDecision(boolean clickable, String code, String messageKey)` | 模组类型（`drawer/gt.tank/gt.machine/backpack/modded.*`）或未知非原版类型 → `clickable=false`、`code=RTS-INT-016`、`messageKey=null`；不关闭/不修改窗口；P041 负责证据与文案 |

- **只读标志**：所有 `ModdedSlotSpec.canInsert=false`、`canExtract=false`；`capacity` 未知记 0（不猜），观察到的条目 `slotCapacity` 按实测/0；`StorageSnapshot.diagnosticCodes` 只含 `RTS-RES-*`；不返回 `IInventory/FluidStack/ItemStack`。
- **上限**：单快照槽/条目 ≤1024、背包 NBT 槽 ≤256、流体罐 ≤64；超限 → `UNKNOWN(RTS-RES-015)`；不 OOM、不截断成部分事实。
## 5. 实现规格
- **输入输出**：输入 `StorageRef`、tick、`ModdedRef`；输出不可变 `StorageSnapshot`（`entries` 仅已占用槽，空槽由 `specs` 表达）与 `ModdedSlotSpec`、`ModdedCapability`、`GuardDecision`；`Source` 见 §4；`observedAt=tick`、`Confidence.OBSERVED`（可用时）或 `UNKNOWN`。
- **状态**：每 provider 实例持 `Map<StorageId,Long> revision` 与 `ModdedProbe` 缓存；无静态可变全局、无 `StorageCache`、无长期 `TileEntity/ItemStack` 引用；世界切换/重连由上层重建 provider 并 `rebuild`；`supports` 不访问世界。
- **算法**：`read` → 校验 `providerId` 与 resolver 结果 → 查 capability（`MISSING_MOD`/`INCOMPATIBLE` → `UNKNOWN(RTS-RES-003)`）→ 按 kind 分支读取（§6）→ 映射为 `ItemKey/FluidKey`+数量+容量 → 校验上限/重复/负值/溢出 → 组快照；`RuntimeException`/反射异常在边界捕获转 `UNKNOWN(RTS-RES-001)`；不吞 `Error`；不打印栈/坐标/UUID/NBT。
- **错误/诊断**：`001` 未加载/读取失败/玩家物品槽不可见；`003` 模组缺失/不兼容/未知容器/未登记背包或格式/未知 ref；`005` provider/kind/ref 类型不符；`015` 负值/重复/溢出/超限/畸形 NBT；窗口侧 `RTS-INT-016`（仅 `ModdedWindowGuard` 返回，P041 记诊断）；不新增错误码、不产生玩家文案。
- **线程**：`read` 与底层世界/背包读取 `@MainThread`；`ModdedProbe`/`ModdedRef` 解析可 `@AnyThread`（只读、缓存）；`ModdedWindowGuard.classify` 纯函数；无后台线程/定时器/每 tick 重探；反射只在主线程读取时进行，失败即降级。
## 6. 算法/适配预置（抽屉/GT 罐/机器/背包/通用/未知/降级）
- **抽屉 `drawer`**：定位抽屉方块 TE；读取 1–4 个抽屉槽（每槽单物品+大数量 long）；容量取公开容量 API，取不到记 0；`slotCapacity=0` 不挡只读计数；`Source.CONTAINER`；抽屉无窗口/不提供点击布局 → 只读，`canInsert/canExtract=false`；未加载/非抽屉方块 → `UNKNOWN(001/003)`。
- **GT 罐 `gt.tank`**：读取流体名 + mB + 容量（公开 getter 或 Forge `IFluidHandler.getTankInfo`，只读）；映射 `FluidKey`（P030）；`Source.MACHINE`；空罐为确认空（`entries` 空、`OBSERVED`）仅当读取确实成功；读取失败/客户端不同步/API 缺失 → `UNKNOWN(001/003)`；不 `drain`/不换算满单元/桶（P038）。
- **GT 机器 `gt.machine`**：读取可公开访问的物品输入/输出槽（`IInventory`/`ISidedInventory`/公开 getter）与流体罐（公开 getter/`IFluidHandler`）；`Source.MACHINE`；任何应读表面缺失/部分不可读 → 整快照 `UNKNOWN(003)`（不把未知槽当空）；只读；不读多方块结构（P055）、不点击 GT GUI；窗口由 `ModdedWindowGuard` 拒。
- **背包 `backpack`**：按已登记模组/物品白名单识别背包物品（不在名单 → `UNKNOWN(003)`）；从本地玩家背包 `itemSlot` 的 `ItemStack` 只读 NBT 物品栏（已知格式/版本白名单；空/缺 tag 且确认为新背包 → 确认空）；逐槽映射 `ItemKey`+count；格式未知/超限/非本地玩家 → `UNKNOWN(003/015)`；**不写回 NBT、不移动物品**；`Source.CONTAINER`。
- **通用 `modded.inventory`/`modded.fluid`**：任意未归 P034/P036/P037 的 `TileEntity` 若实现 `IInventory`/`ISidedInventory` → 逐槽只读；若实现 Forge `IFluidHandler` → `getTankInfo(UNKNOWN)` 只读流体；`Source.CONTAINER`；两者皆无 → `UNKNOWN(003)`，不猜槽；不调用 `drain/fill`、不调用 `openGui`。
- **未知/不可用**：`MISSING_MOD`（mod 未加载或探测类缺失）→ capability 不可用、不加载/不初始化模组类、不注册 provider 或 `read` 直接 `UNKNOWN(003)`、P031 标 `available=false`；`INCOMPATIBLE`（类在但 API/版本不符）→ 同上并 reasonCode 记 `incompatible:<area>`；不重试/不刷屏；不影响其它 provider/原版容器（P034）/核心。**未知只读**：只读上述可验证接口，能读则只读快照，不能读则 `UNKNOWN(003)`；绝不执行写入/点击/右键模拟/直接容器操作。
- **窗口守卫**：`ModdedWindowGuard` 对 `WindowIdentity.containerType` 命中 `ModdedKind.providerId()` 或不在原版白名单（`vanilla.chest/trapped_chest/double_chest/hopper/furnace`）→ `clickable=false`+`RTS-INT-016`；P041/P033 据此不点击、不关窗；不提供 modded 布局/摘要，不用原版布局套用。
## 7. 边界表（12 条；`ModdedReadOnlyProviderTest`/`ModdedOptionalDependencyTest`/`ModdedWindowGuardTest` 覆盖）
| # | 输入/触发 | 必须结果 |
|---:|---|---|
| 1 | 抽屉方块 1–4 槽，含大数量（>64/长整型） | 每槽一条 `StorageEntry`、`amount` 为该数量、`ItemKey` 走 P030；`Source.CONTAINER`、`OBSERVED`；容量读不到记 0；`specs` 全 `canInsert/canExtract=false` |
| 2 | GT 罐：流体 8000 mB/容量 16000；空罐；读取 API 缺失 | 有液→`FluidKey`+8000 mB+`slotCapacity=16000`、`Source.MACHINE`；确认空→entries 空+`OBSERVED`；API 缺失→`UNKNOWN(003)`；不 drain/不换算单元 |
| 3 | GT 机器：物品槽+流体罐；仅部分可读/客户端未同步 | 全可读→对应物品/流体条目、`Source.MACHINE`；部分或未同步→整快照 `UNKNOWN(003/001)`、entries 空，不把未知槽当空；只读 |
| 4 | 模组背包：空背包/有物/未知格式/非本地玩家/超 256 槽 | 空→确认空；有物→逐槽 `ItemKey`+count；未知格式/非本地→`UNKNOWN(003)`；超限→`UNKNOWN(015)`；全程不改 NBT、不移动物品 |
| 5 | 通用 `IInventory`/`ISidedInventory` 与 `IFluidHandler` 容器；两者皆无的模组 TE | 前者只读物品/流体快照、`Source.CONTAINER`、`modded.inventory`/`modded.fluid`；后者 `UNKNOWN(003)`、不猜槽、不返回空当确认空 |
| 6 | 方块未加载/世界 null/TE 缺失/读取抛 `RuntimeException` | `UNKNOWN`、entries 空、`RTS-RES-001`、revision 仍递增；不保留旧数据冒充事实；无异常外泄/无坐标/UUID/NBT 日志 |
| 7 | 可选模组缺失：`StorageDrawers`/`gregtech`/`Backpack` 未安装或探测类不存在 | `ModdedCapability=MISSING_MOD`、`reasonCode=missingMod:<mod>`；不加载/不初始化模组类、无 `NoClassDefFoundError`；不重探；`read`→`UNKNOWN(003)`；其它 provider/核心正常 |
| 8 | 模组在但 API/版本不符、方法/字段缺失或反射被拒 | `INCOMPATIBLE`、`reasonCode=incompatible:<area>`；不猜布局/字段、不部分读取；`read`→`UNKNOWN(003)`；不重试刷屏；不降级成原版布局 |
| 9 | 对 modded ref 尝试计划/执行/点击 | 所有 spec `canInsert/canExtract=false`；P032 无可执行步（缺口 `002/016`）；P042 以 `RTS-RES-003` 拒绝；P041 不点击；本包不写 NBT/不 `drain/fill`/不 `setInventorySlotContents` |
| 10 | `ModdedWindowGuard` 收到 `drawer/gt.tank/gt.machine/backpack/modded.*` 或未知非原版 `containerType` | `clickable=false`、`RTS-INT-016`；P041 不发点击/不关窗；不提供 modded 布局/摘要；不把只读快照当可点击窗口 |
| 11 | 畸形数据：负数量/重复槽/空流体名/超 1024 条/超 64 罐/溢出 | `UNKNOWN(015)`（或 `003`），不产半成品/不 OOM/不截断成伪事实；不写日志原始 NBT |
| 12 | ref provider 不符/不可解析；`ModdedRef` 方块/背包位混用或非法 | `supports=false` 或 `read`→`UNKNOWN(003/005)`；不查世界、不打开/不点击；resolver 抛异常按 `UNKNOWN(003)` 处理 |
## 8. 施工步骤
1. 读 C02/C03 与 P031/P033/P034 落盘说明；确认 `ModdedRefResolver` 可由 P031 提供；若 P031 不能解析位置或 C03 缺 `WindowIdentity.containerType` → 停报 `NEED_SHARED_CHANGE`/`BLOCKED`，不改契约。
2. 写 `ModdedKind`/`ModdedRef`/`ModdedRefResolver`/`ModdedCapability`/`ModdedProbe`；先测缺失/不兼容/缓存，不触发类初始化。
3. 写 `ModdedReaders` 与 `ModdedStorageProvider`（drawer/GT/backpack/generic；只读；上限/异常；`specs` 全 false）；用注入假 reader/假 resolver 做无头测试，不依赖真实模组。
4. 写 `ModdedWindowGuard` 与 3 个 `r2Test` 测试类（覆盖 §7 全表；不依赖真实世界/屏幕/磁盘/随机/系统时钟），运行 §9 记录输出后提交 PR；真实抽屉/GT/背包读取、版本兼容与窗口行为实机未做，由 P147/后续实机逐项登记。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.modded.*" --console=plain
```
期望：`BUILD SUCCESSFUL`；3 个测试类全部通过、0 failed；无真实模组类初始化/无真实世界加载；`rtsAutoCore`/`rtsApi` 与依赖文件未改。
## 10. GitHub 交付
- 分支 `pkg/P035-container-modded`（从含 P031/P033/P034 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-storage): add read-only modded container adapters`、`test(r2-storage): cover read-only modded snapshots, optional deps and window guard`。
- PR 标题 `[P035] 模组容器适配`；标签 `r2` `wave-2` `priority-p1` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2` 列出写集、只读/降级/窗口守卫表、探测方式、测试输出、未实机清单、给 P031 的 `ModdedRefResolver` 接缝与给 P041/P042 的拒绝规则。
## 11. 红线与回执
- 红线：只写 §3；不改 C02/C03/P030/P031/P033/P034/P036/P037/P038/P041/P042/P043；不改构建/依赖/CI/旧代码/他人语言；不新增依赖/API/错误码；不 import 可选模组类、不初始化模组类、不反射 R2 私有字段；不点击/不右键模拟/不开窗/不关窗/不写 NBT/不 `drain/fill`/不直接改容器；不把未知当空、不把只读快照当可执行、不把未实机能力写进支持清单；不打印坐标/UUID/NBT。
- 回执（`04 §5.4`）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；`r2Test` 命令与通过/失败数；实机未做（列出待验：抽屉/GT 罐/GT 机器/模组背包/通用容器/缺模组/版本不符/模组窗口）；偏离/未解决（含 P031 resolver 缺口、GT/抽屉真实类名与 API 需实机核对）；给后继：P036/P037 沿用只读/降级/窗口守卫模式；P041 对模组窗口只记 `RTS-INT-016` 不点击；P042/P043 只把 modded 快照用于只读目录/展示，不生成执行步骤。
