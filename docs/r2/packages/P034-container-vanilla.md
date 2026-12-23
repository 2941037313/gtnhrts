# P034 · 原版容器与玩家背包/光标适配

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P034 · 原版容器与玩家背包/光标适配（箱/陷阱箱/双箱/漏斗/熔炉/背包/光标） |
| 模块 / 源集 | `automation` / `rtsAutomation`（MC 适配；可 import MC/Forge；不 import `main`/旧代码） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W2 / W2-C / 34 |
| 前置包 | P029（世界/加载态）、P030（ItemStack→ItemKey/token）、P031（StorageRef/目录）、P033（布局/身份契约） |
| 后继影响 | P035（共用布局/只读规则）、P041（窗口执行/收据）、P042（执行核账）、P043（取存）、P048（诊断） |
| 写集 | 新增 `src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/vanilla/**`、`src/test/java/com/gtnhrts/rts/automation/storage/vanilla/**`；不新增资源/语言（本包只出错误码） |
| 完成后状态 | 6 类原版容器与玩家背包可经 C02 `StorageProvider` 只读快照；窗口槽位/角色/容量/`layoutDigest`/存储↔窗口映射/游标读数可无头验证；不点击、不开窗、不写 NBT |
| 契约引用 | C02 §2–§6（`StorageProvider/StorageSnapshot/StorageEntry/StorageId/StorageRef/SlotRef/Confidence/Source`）、C03 §3/§5（`WindowIdentity/WindowSnapshot/WindowSlot/SlotRole/WindowSlot.maxStack`、`CursorView`、`RTS-INT-*` 由 P041/P033 判）、`02 §7`、`04 §3.3/§4`、`09 ADR-07` |
## 1. 四层边界
- **做什么**：把原版箱子、陷阱箱、双箱、漏斗、熔炉与玩家背包（36 槽）读成不可变 C02 快照；提供窗口槽位角色/容量、`layoutDigest`、存储槽↔窗口槽映射、游标只读值与稳定错误码；供 P031 目录、P041 点击、P042/P043 计划/核账使用。
- **不做什么**：不点击/不开窗/不关窗/不移动物品/不写 NBT；不改背包/光标/容器；不发送 `ClickOp`；不做双箱合并打开、陷阱箱红石触发；不实现模组容器（P035）、AE2/LP（P036/P037）、流体容器双视图（P038）；不建目录/权限（P031/P047）；不执行转移计划（P032/P042）。
- **以什么形式**：`com.gtnhrts.rts.automation.storage.vanilla` 下 `VanillaStorageProvider implements api.storage.StorageProvider`（每种容器一个实例）、`VanillaSlotLayouts`/`VanillaWindowReader`/`VanillaStorageIds`/`VanillaContainerLookup`/`VanillaSnapshotBuilder`；只返回 C02/C03 值对象与 `SlotRole`/`CursorView`，不暴露 `IInventory/TileEntity/ItemStack`。
- **做到什么程度**：`r2Test` 下原版槽位/双箱/漏斗/熔炉/玩家/游标/布局/故障注入测试全绿（`InventoryBasic`、`InventoryLargeChest`、`Container`+`Slot`、真实 `ItemStack`，不启动游戏）；**真实世界 TileEntity/开窗/点击/光标/陷阱箱/双箱实机未做**，由 P041/P147 按 `04 K10` 验证，不把无头结果写成实机通过。
## 2. 上下文与接缝（只读）
- 只读：C02 §2–§6、C03 §3/§5/§6–§7、`02 §7/§14`、`04 §3.2–§3.3/§4`、`09 ADR-07/17`、P029、P030、P031、P033、P004、P003；不读旧 `GuiClickDriver`/`HeadlessContainerHelper`/`StationRegistry` 或研究。
- **P031 目录**：`StorageRef`/`StorageId` 由 P031 生成并传入；本包提供 `VanillaStorageIds` 编解码（格式见 §4）供 P031 调用；若 P031 已用不同编码 → 记 `NEED_SHARED_CHANGE`，**不得**在本包猜 id 或另一套格式；`supports` 只凭 `providerId`+id 编解码判断，不访问世界。
- **P041/P033**：P034 提供 `containerType`（`vanilla.chest` 等）、`expectedLayoutDigest`、窗口角色/`maxStack`/槽数；P041 组成 `WindowIdentity` 并交 P033 校验；身份不符/错窗/同步/点击/关闭一律由 P033 判 `RTS-INT-*`，P034 从不发点击或关窗。
- **P042/P043/P032**：P034 提供每槽 `VanillaSlotSpec(index, role, kind, capacity, canInsert, canExtract)` 与空槽容量上界；P042/P043 转为 P032 `SlotRule`/`SlotLayout`；`read` 返回的条目只含已占用槽（空槽由 spec 表达）。**P030**：物品键与 token 全走 P030，P034 不解析 NBT、不用显示名。
## 3. 精确写集（只新增；其余禁止）
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/vanilla/{VanillaKind,VanillaStorageIds,VanillaStorageProvider,VanillaSlotLayouts,VanillaContainerLookup,VanillaSnapshotBuilder,VanillaWindowReader}.java
src/test/java/com/gtnhrts/rts/automation/storage/vanilla/{VanillaContainerSnapshotTest,VanillaWindowLayoutTest,VanillaPlayerCursorTest}.java
```
- 不新增语言/配置/资源文件；玩家可见文案与 `messageKey` 由 P010/P041/P042/P048/P115 统一映射，本包只返回稳定码（`diagnosticCodes`/决策码）与 `SlotRole`。
- 禁止：改 `build.gradle.kts`/`rtsApi`/P029/P030/P031/P033/P035/P041/P042/P043/旧源码/旧测试/CI/`VERSION`/`docs/r2` 其它文件；新增依赖；`rtsAutomation` 反向 import `main`/旧 `com.gtnhrts.*`；在 `rtsAutoCore` 写 MC 代码；直接改 `IInventory`/`ItemStack`/NBT。
## 4. 契约与类型（FQCN = `com.gtnhrts.rts.automation.storage.vanilla`）
引用不重定义：C02 `StorageProvider/StorageSnapshot/StorageEntry/StorageRef/SlotRef/StorageId/Source/Confidence`、`ResourceKey/Unit`；C03 `WindowSlot/SlotRole/CursorView/WindowIdentity`；`ResourceKind`。

| 类型 | 关键字段/签名 | 语义 |
|---|---|---|
| `enum VanillaKind` | `CHEST("vanilla.chest",27,63), TRAPPED_CHEST("vanilla.trapped_chest",27,63), DOUBLE_CHEST("vanilla.double_chest",54,90), HOPPER("vanilla.hopper",5,41), FURNACE("vanilla.furnace",3,39), PLAYER("vanilla.player",36,36)`；`providerId()/containerType()/storageSlots()/windowSlots()` | 稳定 ID；`windowSlots`=容器槽+玩家 36（玩家自身窗口不可点，`windowId==0`） |
| `VanillaStorageIds` | `encodeBlock(scopeKey, kind, dim, x, y, z)`、`encodePlayer(scopeKey, uuid)`、`decode(StorageId)`；格式 `v1/<scopeKey>/<kind>/<dim>/<x>/<y>/<z>` 与 `v1/<scopeKey>/player/<uuid>` | `scopeKey` 为 P031 的 ASCII 作用域令牌（`[A-Za-z0-9._-]+`）；非法/未知 → 空/`RTS-RES-003`；跨世界不复用 |
| `VanillaSlotLayouts` | `layout(VanillaKind)` → `VanillaLayout(containerType, windowSlotCount, List<WindowSlotSpec>, Map<Integer,Integer> storageToWindow, String layoutDigest)`；`specs(VanillaKind)` → `List<VanillaSlotSpec(int storageIndex, SlotRole role, ResourceKind kind, int capacity, boolean canInsert, boolean canExtract)>`；`expectedLayoutDigest(VanillaKind)` | 角色/容量/映射唯一来源；`slotCapacity` 上限：item 64（占用时取 `stack.getMaxStackSize()`），fluid 不适用；`canInsert` 熔炉输出 false；`layoutDigest`=SHA-256 前 16 位小写 hex（覆盖 `containerType/windowSlotCount/roles/storageToWindow`），同 kind 稳定、不随坐标/内容变 |
| `VanillaStorageProvider` | `providerId()`、`supports(StorageRef)`、`read(StorageRef, long tick)`；构造注入 `VanillaContainerLookup`、`VanillaPlayerSource`、`VanillaSnapshotBuilder` 与 `VanillaKind` | 每 kind 一个 provider；`read` `@MainThread`、只读、不抛异常；未知 → `UNKNOWN` 快照+码；`revision` 同实例内每 `StorageId` 单调 `+1` |
| `VanillaContainerLookup` | `LookupResult resolve(VanillaStorageIds.BlockKey, long tick)` → `FOUND(IInventory,kind)` / `DOUBLE(IInventory first, IInventory second)` / `UNKNOWN(code)`；生产读客户端 `TileEntity`/世界，测试注入假表 | 不加载区块、不打开容器；未加载/缺块/异常 → `UNKNOWN(RTS-RES-001)`；双箱仅两半同 kind 且都加载才 `DOUBLE` |
| `VanillaSnapshotBuilder` | `build(StorageId, Source, IInventory, VanillaKind, long tick, long revision)` → `StorageSnapshot` | 逐槽 `ItemStack`→P030 key/token；占用槽成 `StorageEntry`（`amount=stackSize`、`slotCapacity=maxStack`、`OBSERVED`、`observedAt=tick`）；空槽不入 entries；越界/负/重复/溢出 → `UNKNOWN(RTS-RES-015)` |
| `VanillaWindowReader` | `readContainer(Container, VanillaKind, long tick)` → `WindowRead(List<WindowSlot>, Map<Integer,Integer> windowToStorage)`；`readCursor(ItemStack)` → `CursorView`；`readPlayerSlots(IInventory, ItemStack cursor, long tick)` 供测试/关窗用 | 窗口槽 `itemToken` 用 P030 token、空槽 `("",0)`、`maxStack` 按实际 stack/上限；`readCursor` 空 → `("",0)`；游标独立于背包快照 |

- **角色/槽位**：箱/陷阱箱/双箱/漏斗容器槽 `NORMAL`；玩家主背包 `PLAYER`（存储 9..35）、快捷栏 `HOTBAR`（存储 0..8）；熔炉存储 0=输入 `NORMAL`、1=燃料 `NORMAL`、2=产物 `OUTPUT`（`canInsert=false`、`canExtract=true`）。窗口槽顺序：容器槽在前，随后玩家主背包 27 槽，再快捷栏 9 槽；映射 `存储 i → 窗口槽` 固定：箱/陷阱箱 `0..26→0..26`、主背包 `9..35→27..53`、快捷栏 `0..8→54..62`；双箱容器 `0..53→0..53`、主背包 `54..80`、快捷栏 `81..89`；漏斗容器 `0..4→0..4`、主背包 `5..31`、快捷栏 `32..40`；熔炉容器 `0..2→0..2`、主背包 `3..29`、快捷栏 `30..38`。玩家自身：存储 0..8=`HOTBAR`、9..35=`PLAYER`，不提供可点击窗口。
## 5. 实现规格
- **输入输出**：输入 `StorageRef`/`StorageId`、tick、只读 `IInventory`/`Container`/玩家背包视图/光标 `ItemStack`；输出不可变 `StorageSnapshot`、`WindowSlot` 列表、`CursorView`、`VanillaLayout`/`VanillaSlotSpec`、错误码。所有 `ItemStack` 在边界内转为 key/token/count；不把 MC 对象放进返回值或长期字段。
- **状态**：provider 实例持有 `Map<StorageId,Long> revision` 与 `VanillaContainerLookup`/`VanillaPlayerSource` 引用；无静态可变字段、无全局单例、无 `StorageCache`；同一实例内每仓储 `revision` 单调递增，UNKNOWN 读数也递增（不让旧值继续冒充事实）；世界切换/重连由上层重建 provider 实例并 `rebuild` 账本，不跨世界复用 id/实例。
- **算法**：`read` → 校验 ref/provider/id/kind（不符 → `UNKNOWN(RTS-RES-003)`）→ lookup/玩家读取 → 校验加载/一致性 → 逐槽映射（跳过空槽、越界/非法栈 → `UNKNOWN(RTS-RES-015)`）→ 组装 `StorageSnapshot`（`Source.CONTAINER` 或 `PLAYER_INVENTORY`、`Confidence.OBSERVED`、`observedAt=tick`、`diagnosticCodes`）→ 返回；任何 `RuntimeException` 在 `read` 边界捕获转 `UNKNOWN(RTS-RES-001)`（不吞 `Error`、不打印栈/坐标/玩家名）。
- **错误/诊断**：`RTS-RES-001` 未加载/世界或方块实体缺失/读取失败/双箱另一半不可读；`003` provider/kind/id 不支持或未识别；`005` kind 与 id 不符、双箱两半类型/方向不一致、窗口槽数与角色表不符；`015` 负数量/重复槽/溢出/非法栈/快照不一致；不新增错误码、不发 `RTS-INT-*`（窗口身份/点击/关闭由 P033/P041 判）；诊断只含码/槽 index/kind，不含坐标、玩家名、NBT 原文。
- **线程**：`StorageProvider.read`、`VanillaWindowReader`、光标/玩家读取、`VanillaContainerLookup.resolve` 全部 `@MainThread`（只读客户端世界/背包/窗口）；无后台线程/异步缓存；不写世界/背包/窗口/NBT；测试用假 `IInventory`/`Container` 同线程调用；`StorageId` 编解码/`VanillaSlotLayouts`/`layoutDigest` 为纯函数可 `@AnyThread`。
## 6. 算法/适配预置（容器/双箱/熔炉/背包/光标/布局）
- **单箱/陷阱箱**：存储 0..26；读 27 槽；空槽不入 entries 但入 spec（capacity 64、`canInsert=true`、`canExtract=true`）；陷阱箱与箱布局同、`containerType` 不同（`vanilla.trapped_chest`），读取不触发红石；错类型由 P033 `005` 拒绝。
- **双箱**：仅当目标为箱/陷阱箱且相邻同 kind 两格都加载时：按 MC 合并库存（`InventoryLargeChest` 顺序或两半槽序）读 54 槽；`storageToWindow` 按 54+36；`layoutDigest` 仍按 kind 固定（不随两半坐标/顺序变）；另一半未加载/缺失/类型不同 → `UNKNOWN(RTS-RES-001)`，**不**返回 27 槽假单箱或 54 槽假合并；实际窗口为 54 而读为 27（或反之）由 P033 槽数/身份判 `005`。
- **漏斗/熔炉**：漏斗 5 槽全 `NORMAL`；熔炉 3 槽，`0` 输入、`1` 燃料、`2` 产物（`OUTPUT`、`canInsert=false`、`canExtract=true`）；输出槽可读可列/可收，不得规划存入；`canInsert` 仅作 P032 目标规划约束，P041 点击前仍以当前读数和 P033 身份为准。
- **玩家背包/光标**：36 槽（0..8 快捷栏、9..35 主背包）全部 `canInsert/canExtract=true`、空槽 capacity 64；快照 `Source.PLAYER_INVENTORY`、`Confidence.OBSERVED`；光标经 `ItemStack` 读 `CursorView(token,count)`，空 `("",0)`；游标**从不**进入玩家背包快照或预留可用量（防“光标还拿着当已存”）；关窗归还只由 P033 出计划、P041 点击。
- **窗口布局/摘要**：`VanillaSlotLayouts` 给出 `WindowSlotSpec(index, role, maxStack)`；`layoutDigest=lowerHex(SHA-256("v1|"+containerType+"|"+windowSlotCount+"|"+roles+"|"+sortedStorageToWindow)[0..16])`，测试用固定向量；同 kind 重复调用相等；P041 以 `containerType/windowSlotCount/layoutDigest` 组 `WindowIdentity`，P033 与 `expectedLayoutDigest` 全等比较。
- **读取边界**：只读客户端已加载的 `TileEntity`/已打开的 `Container` 槽与 `InventoryPlayer`；不触发 `openGui`/`closeScreen`/`slotClick`/`drain`/`fill`；不强制加载区块；`world==null`/维度不符/方块实体类型不符 → `UNKNOWN(001/003)`；不持有 `Container/GuiContainer` 跨 tick。
## 7. 边界表（12 条；`r2Test` 中 `VanillaContainerSnapshotTest`/`VanillaWindowLayoutTest`/`VanillaPlayerCursorTest` 覆盖）
| # | 输入/触发 | 必须结果 |
|---:|---|---|
| 1 | 单箱 27 槽，含满栈/部分栈/空槽 | 仅占用槽入 entries；`amount=count`、`slotCapacity=maxStack`（如 64/16/1）、`OBSERVED`、`observedAt=tick`；空槽只在 spec（cap 64）；快照 `Source.CONTAINER`/`revision` 递增 |
| 2 | 双箱两半同 kind 且已加载 | 54 槽合并读；`containerType=vanilla.double_chest`；`windowSlotCount=90`；布局/映射/摘要与单箱不同且重复读取稳定；读哪一半目标不改 `layoutDigest` |
| 3 | 双箱另一半未加载/缺失/与箱混搭 | 返回 `UNKNOWN`、entries 空、`RTS-RES-001`；不返回 27 槽假单箱或 54 槽假合并；与真实窗口槽数不符由 P033 `005` |
| 4 | 陷阱箱 | 27 槽/布局同箱；`containerType=vanilla.trapped_chest`；读取不触发红石、不改方块；错把箱当陷阱箱由身份 `005` 拒绝 |
| 5 | 漏斗 5 槽；熔炉 3 槽 | 漏斗 `NORMAL`×5；熔炉 `0/1`=`NORMAL`、`2`=`OUTPUT`、`canInsert=false`；产物槽可读可收、不可作为 P032 存入目标；窗口槽数分别 41/39 |
| 6 | 玩家背包 36 槽与光标 | 快照只含 36 槽、`Source.PLAYER_INVENTORY`；0..8 `HOTBAR`、9..35 `PLAYER`；光标有物时只体现在 `CursorView`，不进背包 entries/可用量；快照/光标读失败 → `UNKNOWN(001)` |
| 7 | 光标为 `null`/空栈/`stackSize==0`；有物 16 | 空统一 `CursorView("",0)`；有物 token 来自 P030、count=16；游标读取不修改 stack、不设置 `-999`、不丢地；关窗归还不属本包 |
| 8 | 窗口布局与摘要：固定向量/重复调用/改变角色或槽数 | 映射符合 §4（箱 63、双箱 90、漏斗 41、熔炉 39 槽）；`layoutDigest` 固定 16 位 hex、同 kind 稳定；角色/槽数/映射变化摘要变；玩家自身不产出可点窗口 |
| 9 | 世界 null/未加载/方块实体缺失/读取抛 `RuntimeException` | `read` 不抛；返回 `UNKNOWN` 快照、entries 空、`diagnosticCodes` 含 `RTS-RES-001`、`revision` 仍递增；旧数据不继续当事实；无坐标/玩家名/NBT 日志 |
| 10 | `StorageRef` provider/kind/id 不符或非法 id | `supports=false`；`read` 返回 `UNKNOWN(RTS-RES-003)`；不查世界、不猜位置、不打开/不点击 |
| 11 | 库存异常：负数量/重复槽/超栈/非法 `IInventory` 尺寸 | 返回 `UNKNOWN(RTS-RES-015)`，不产半成品/部分条目；不把异常文本交给上层；不读/写 NBT |
| 12 | 打开的容器类型/槽数与目标不符（如目标箱但打开熔炉/双箱槽数 54 对单箱 27） | P034 只按其 kind 给布局/摘要；P041/P033 比较 `containerType/slotCount/layoutDigest` 判 `005`、停点解绑；P034 不自行关窗/点击/改容器 |
## 8. 施工步骤
1. 读 C02/C03 与 P029/P030/P031/P033 落盘说明，确认 `StorageRef/StorageId` 与 `SlotRole`/`WindowSlot` 字段；`VanillaStorageIds` 与 P031 编码不一致或 C03 缺槽位/游标字段 → 停报 `NEED_SHARED_CHANGE`/`BLOCKED`，不改契约。
2. 写 `VanillaKind`、`VanillaStorageIds`、`VanillaSlotLayouts`（角色/映射/摘要/固定向量）与 `VanillaSlotSpec`；先测纯映射与摘要稳定性。
3. 写 `VanillaSnapshotBuilder`/`VanillaContainerLookup`/`VanillaWindowReader` 与 `VanillaStorageProvider`；在 `read`/窗口读取边界捕获异常转 `UNKNOWN`；全程只读。
4. 写 3 个 `r2Test` 测试类（真实 `ItemStack`/`InventoryBasic`/`InventoryLargeChest`/`Container`+`Slot`；假 lookup/玩家源；故障注入异常）；不依赖真实世界/屏幕/磁盘/随机/系统时钟。
5. 运行 §9 命令并记录输出；提交 PR；真实 TileEntity/双箱/陷阱箱/熔炉/漏斗/开窗/光标实机未做，由 P041/P147 补证据。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.vanilla.*" --console=plain
```
期望：`BUILD SUCCESSFUL`；3 个测试类全部通过、0 failed；`r2Test` 无真实开窗/世界加载；`rtsAutoCore`/`rtsApi` 未被本包改动。
## 10. GitHub 交付
- 分支 `pkg/P034-container-vanilla`（从含 P029/P030/P031/P033 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-storage): add vanilla container and player inventory adapter`、`test(r2-storage): cover vanilla containers, window layout and cursor reads`。
- PR 标题 `[P034] 原版容器与玩家背包/光标适配`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2` 列出写集、容器/槽位/布局表、`VanillaStorageIds` 约定、测试输出、未实机清单、给 P035/P041/P042 的接口与遗留接缝。
## 11. 红线与回执
- 红线：只写 §3；不改 C02/C03/P029/P030/P031/P033/P035/P041/P042/P043；不改构建/CI/旧代码/他人语言/配置；不新增依赖/API/错误码；不点击/不开窗/不关窗/不移动物品/不写 NBT/不强制加载区块/不丢地/不写 `-999`；不把光标/缓存当已存；不把未加载当空/把旧同步当事实；不暴露 MC 对象/坐标/玩家名/NBT 到诊断或返回值；不把无头测试写成实机通过。
- 回执（`04 §5.4`）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；`r2Test` 命令与通过/失败数；实机未做（列出待验：真实箱子/陷阱箱/双箱/漏斗/熔炉/玩家背包/光标/错窗）；偏离/未解决（含 P031 `StorageId` 编码冲突、P033 布局字段缺口）；给后继：P035 复用 `VanillaKind`/`VanillaSlotLayouts` 思路但独立实现；P041 用 `VanillaWindowReader` 组 `WindowSnapshot` 并交 P033 校验；P042/P043 用 `VanillaSlotSpec` 转 P032 `SlotLayout`，执行前重读、以收据为准。
