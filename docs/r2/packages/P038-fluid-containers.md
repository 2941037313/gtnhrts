# P038 · 流体容器、单元、整桶与双视图

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P038 · 流体容器、单元、整桶与双视图 |
| 模块 / 源集 | `automation` / `rtsAutoCore`（纯算法）+ `rtsAutomation`（MC 适配）；不改 `main`/构建/API |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-E |
| 前置 | P004（`FluidKey`/`ItemKey`/`Unit.MB`/`ReservationLedger`）、P030（物品键/流体 NBT 规范化）、P034（容器/槽位/光标适配）；契约 C02、C03（窗口身份，执行归 P041/P042）、C05（整单元/共享流体仓） |
| 后继影响 | P041/P042/P043（开窗/转移/取存）、P049（恢复核对）、P055（流体端口）、P059（流体规划）、P066（机器装液） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/fluid/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/fluid/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/fluid/**`、`src/test/java/com/gtnhrts/rts/automation/storage/fluid/**`、`src/minecraftTest/java/com/gtnhrts/rts/automation/storage/fluid/**`（§3） |
| 完成后状态 | 双视图投影每物理槽只出 1 条；部分装液/整桶/整单元/超级缸/返壳数学与适配有测试；不双计/不丢壳/不越容量；真实 GT 单元/超级缸未实机则明确“未实机” |

## 1. 四层边界

- **做什么**：纯 `autocore.fluid` 定义流体容器实体、视图投影、容量/整桶/整单元约束、部分装液、超级缸多容器换算、返壳与余量；MC `automation.storage.fluid` 读取桶/单元/GT 罐/超级缸及容器槽位，产出不可变 `FluidEntity` 与 `StorageSnapshot`，供 P042/P043/P059 使用。
- **不做什么**：不点击/开窗/搬物（P041/P042）；不创建预留/可用量/收据（P017/P042）；不读配方/不规划（P059）；不实现普通箱/抽屉/GT 机器（P034/P035）；不销毁未知流体、不猜容器类型；不做服务端/网络/团队。
- **以什么形式**：纯不可变 record/enum 与静态数学/投影；MC 侧 `StorageProvider`、观察器与唯一桥 `FluidContainerBridge`（唯一触碰 Forge 流体/可选模组类的类）；进入账本的同一物理槽同一时刻只允许一个视图、一个条目；不新增 `rtsApi` 类型。
- **做到什么程度**：`rtsPureTest`（含 C02 §7 冻结的 `FluidDualViewTest`）、`r2Test` 通过；C02 #8/#9/#13/#18 与“双视图不双计/返壳不丢”有测试；真实 GT 单元/超级缸/机器罐按 §8 实机；无头测试不冒充实机。

## 2. 上下文与接缝（只读）

- `02` §6.4/§7/§14；`04` §1–§4（K4/K6/K8/K10）；`09` ADR-07/08/19；`C02` §3/§4/#8–#9（1 桶/单元=1000 mB、双视图、整单元拒绝拆分、壳体按收据）；`C03` §3（窗口/槽位身份，经 P041/P042）；`index/packages.csv` P038 行；P003/P004/P030/P034/P042/P043/P059 公开面；不读旧代码/研究。

| 接缝 | 本包提供 | 对方职责 |
|---|---|---|
| P030/P034 | `FluidEntity`/双视图投影/返壳与余量 | `ItemKey`/`FluidKey` 规范化、真实槽位/光标快照；P038 不手写 NBT 规范化 |
| P042/P043 | 纯规划结果与观察；`ContainerReturn` 允许目的槽 | 点击、收据、预留、壳实际归位；P038 不点击/不记账 |
| P017 | 每物理槽唯一视图的条目与 `sourceSlotForFluid` | 账本守恒/槽锁/可用量；P038 不重复实现账本（`FluidDualViewLedgerTest` 属 P017） |
| P031/P041 | `fluid.tank`/`fluid.super_tank` provider 与只读观察 | 注册/路由、开窗与窗口身份确认；未确认窗口不产 `CONFIRMED` |
| P035/P055/P059 | 容器/端口适配与整单元数学 | 共享流体仓一次一种液体、端口归属；复用 P038 数学，不另造换算 |

## 3. 精确写集

```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/fluid/
  package-info.java FluidUnit.java FluidContainerKind.java FluidEntity.java FluidViewMode.java
  FluidDualView.java FluidTransferPlan.java FluidTransferMath.java ContainerReturn.java SuperTankState.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/fluid/
  package-info.java FluidContainerBridge.java FluidContainerAdapter.java FluidContainerObserver.java FluidTankProvider.java SuperTankAdapter.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/fluid/FluidDualViewTest.java FluidTransferMathTest.java SuperTankReturnTest.java
src/test/java/com/gtnhrts/rts/automation/storage/fluid/FluidContainerAdapterTest.java FluidTankProviderTest.java
src/minecraftTest/java/com/gtnhrts/rts/automation/storage/fluid/FluidDualViewCompatTest.java
```

- 共 10 纯生产 + 6 MC 生产 + 6 测试，全部新增；`FluidDualViewTest` 用 C02 §7 冻结的类名/路径；`FluidContainerBridge` 是唯一可引用 Forge 流体 API/可选模组类的类，缺失/版本不识别→`UNSUPPORTED`/`UNKNOWN`。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P003/P004/P017/P030/P034/P035/P042/P043/P055/P059 文件、旧源码/旧测试、资源、`VERSION`、CI、其它包说明。
- 若 P034 的快照不提供槽位/光标/实际容器身份，或 `FluidKey`/`Unit` 不符 C02→回执 `BLOCKED(P038, P034/C02)`，不自行扩展 API/直读 `Minecraft` 容器。

## 4. 契约与类型（包内；不新增 API）

- 复用 C02/C03：`ItemKey`、`FluidKey`、`ResourceAmount`、`Unit.MB`、`StorageId`、`SlotRef`、`StorageSnapshot`、`StorageEntry`、`Source`、`Confidence`、`TransferPolicy`、`WindowIdentity`；错误码复用 `RTS-RES-*`（§5.6）；本包不定义第二套流体键/单位/账本。
- `FluidContainerKind { BUCKET, CELL, TANK, SUPER_TANK, ITEM_CONTAINER, UNKNOWN }`；`FluidUnit`：`MB_PER_BUCKET=1000`、`MB_PER_CELL=1000`（C02 §2）。
- `FluidEntity(SlotRef slot, FluidContainerKind kind, ItemKey containerItem/*可空：罐*/, int containerCount, FluidKey fluid/*可空：空容器*/, long fluidMb, long capacityMb, boolean wholeUnitOnly, Confidence confidence, long observedAt)`：`capacityMb>0`、`0<=fluidMb<=capacityMb`、`containerCount>=1`；空容器 `fluid==null && fluidMb==0`；`wholeUnitOnly` 时 `fluidMb==0 || fluidMb==capacityMb`；整栈总容量为 `containerCount*capacityMb`；非法→`IllegalArgumentException`，不产半对象。
- `FluidViewMode { ITEM, FLUID }`；`FluidDualView.project(List<FluidEntity>, FluidViewMode, StorageId, long observedAt) -> List<StorageEntry>`：ITEM 视图把有 `containerItem` 的实体投影为 `ItemKey` 条目（数量=容器数），罐不投影；FLUID 视图把 `fluidMb>0` 投影为 `FluidKey`/`Unit.MB`（总量=各容器 mB 之和），空容器不投影；**每物理槽至多一条**，`SlotRef` 保留真实槽（罐为 `SlotRef(storageId,-1)`）；`sourceSlotForFluid(entity)` 返回该物理槽，供 P042 锁槽；禁止同一快照同时含同槽的 ITEM/FLUID 两条。
- `FluidMove(int index, SlotRef from, SlotRef to, FluidKey fluid, long mb, ItemKey containerItem, int containerCount, boolean wholeUnit)`；`FluidTransferPlan(long requestedMb, long movedMb, long remainderMb, long shortfallMb, List<FluidMove> moves, int shellsReturned, String errorCode)`；`moved+remainder<=requested`、`shortfall==requested-moved-remainder`、`index` 从 0 连续；`FluidTransferMath.planFill(...)`/`planDrain(...)` 只做纯换算，不读世界。
- `ContainerReturn(SlotRef sourceSlot, ItemKey emptyShell, int shellCount, List<SlotRef> allowedDestinations, boolean placeable)`；`SuperTankState(StorageId storageId, SlotRef slot, FluidKey fluid, long amountMb, long capacityMb, long observedAt, Confidence confidence)`（单流体；混合/未知→`UNKNOWN`）。
- `FluidContainerAdapter`（`ItemStack`→`FluidEntity`）、`FluidContainerObserver`（P034 槽位/光标→`FluidEntity` 列表）、`FluidTankProvider implements StorageProvider`（`providerId=fluid.tank`）、`SuperTankAdapter`（`providerId=fluid.super_tank`，只读罐/超级缸 mB）、`FluidContainerBridge`。

## 5. 实现规格（输入输出/状态/算法/错误/线程）

1. **输入/输出**：输入为 P034 的窗口/背包/光标槽位快照、P030 规范键、真实容器/储罐内容（只读）；输出 `FluidEntity`、`StorageSnapshot`（`source=CONTAINER`/`MACHINE`，`confidence` 取观察结果）、`FluidTransferPlan`。未加载/未确认/未知容器→`UNKNOWN`（空 entries 不等于 0）；不得用缓存当事实；执行前重读。
2. **单位与整单元**：1 桶/单元=1000 mB；桶、单元、不可分容器 `wholeUnitOnly=true`，`TransferPolicy.wholeContainerOnly` 同样强制整取整放；请求 600 mB 而只有整单元→拒绝 `RTS-RES-008`，不拆分/不“先装一半”；部分装液只对真实支持部分量的容器/罐生效；mB 与容器实体是同一实物，不得相加。
3. **装液/排液算法**：`planFill`：按源可用 mB、目标容量、可用空容器数、整单元约束逐步分配；整单元容器每只只能 0 或 1000 mB（容量大于 1000 的单元按单只容量整取），部分容器/罐按实际容量；余量留在源，`remainder` 明确；`planDrain`：整单元满容器一次排空 1000 mB 并计 1 个壳；目标容量不足 1000 mB 时不得部分排空整单元容器（`008`）；超级缸可一次接收多个整单元或按容量上限截断；步骤数受 `maxSteps` 限制，超限返回 `RTS-RES-008`/`016` 而不超发。
4. **超级缸**：大容量罐，一次只接受一种流体；输入/输出 mB 可部分；装满/排空按实际 mB 记录；排到空单元/桶时只按 1000 mB 整只生成满容器，余量 `<1000` 留在缸内；不得把余量四舍五入成整只，不产生无依据的空壳；混合流体/未知内容→`UNKNOWN`/`RTS-RES-003`。
5. **返壳**：只有“确实被排空”的容器计壳；`ContainerReturn.shellCount` 与 `moves` 中排空数量一致；壳必须放回 P034 确认的合法目的槽（原槽/背包/快捷栏/允许的容器槽），由 P042/P041 执行；无可用槽→`RTS-RES-016`，已排空部分记 `PARTIAL`、壳保留在受控位置，禁止丢地/`-999`/塞入非法槽；壳未确认归位前不计“已存”；满/部分容器不产生壳。
6. **错误**：`RTS-RES-008` 整单元/部分装液违规；`RTS-RES-016` 容量/槽位/背包/返壳空间不足；`RTS-RES-010` 同一物理槽双计/双占/双预留；`RTS-RES-003` 未知容器/罐/流体；`RTS-RES-005` 槽位/窗口身份不符；`RTS-RES-017` 观察与预留/收据不一致；`RTS-RES-011/012` 未确认点击/丢失收据（P042 记录）；`RTS-RES-004` 用 recipe/ore 等价物顶替流体（执行取料仅 EXACT）。
7. **线程**：纯投影/数学对不可变 `FluidEntity` 可任意线程；`FluidContainerAdapter`/`Observer`/`FluidTankProvider`/`SuperTankAdapter`/`Bridge` 均 `@MainThread`；只读，不点击/不开窗/不改世界/不阻塞；`observedAt` 为 tick；不建线程/定时器/墙钟等待。

## 6. 边界表（10 条，逐条测试）

| # | 场景 | 必须行为（码） | 测试 |
|---:|---|---|---|
| 1 | 满单元 1000 mB 的 ITEM 与 FLUID 视图 | 每视图/每物理槽只 1 条；不同时入账；同槽双占→`010` | `FluidDualViewTest`、`FluidDualViewCompatTest` |
| 2 | 600 mB 需求、只有 1000 mB 桶/单元 | 拒绝拆分 `008`；不移动/不记录半只 | `FluidTransferMathTest` |
| 3 | 罐仅 600 mB，装 1000 mB 整桶 | 不产生半桶；600 留罐；`008`/0 移动 | `FluidTransferMathTest` |
| 4 | 部分容器 400/1000 或可部分罐 | 按实际 400 记，余 600；不四舍五入成 1000 | `FluidTransferMathTest` |
| 5 | 超级缸容量 2500，3 只满单元排入 | 入 2000、留 1 满单元、返 2 壳；不部分排第 3 只 | `SuperTankReturnTest` |
| 6 | 超级缸 2500 向空单元装液 | 出 2000、2 满单元、余 500；不造第 3 只 | `SuperTankReturnTest` |
| 7 | 排空 1 只满单元但背包/槽位无空间放壳 | 不丢地、不删壳；`016`；空单元未归位前不计已存 | `SuperTankReturnTest` |
| 8 | 未知容器/流体/未加载罐/混合流体 | `UNKNOWN`/`003`；不当空/0；不缓存；不猜 | `FluidContainerAdapterTest`、`FluidTankProviderTest` |
| 9 | 同一物理槽同时被物品与流体观察/预留 | 流体预留锁该槽；他任务/物品预留被拒 `010`；只计一次 | `FluidDualViewTest`、`FluidDualViewCompatTest` |
| 10 | 读取中途玩家移物/切窗/光标变化 | 重读；`005`/`017`；不拼跨 tick 快照；P038 不点击 | `FluidContainerAdapterTest` |

## 7. 施工步骤

1. 从最新 `rewrite-v2` 拉 `pkg/P038-fluid-containers`；核对 C02、P004/P030/P034 落盘面；缺槽位/规范化入口→`BLOCKED`。
2. 写纯类型与 `FluidDualView`：`FluidUnit`、`FluidContainerKind`、`FluidEntity`、`FluidViewMode`、投影（每槽一条）与 `sourceSlotForFluid`；先写 `FluidDualViewTest`。
3. 写 `FluidTransferPlan`/`FluidTransferMath`/`ContainerReturn`/`SuperTankState`：整单元/部分/容量/壳/余量；补 `FluidTransferMathTest`、`SuperTankReturnTest`。
4. 写 MC 适配：`FluidContainerBridge`（唯一 Forge/GT 访问，缺失降级）、`Adapter`/`Observer`、`TankProvider`/`SuperTankAdapter`；补 `r2Test`；`FluidDualViewCompatTest` 用真实 `ItemStack`/NBT/流体容器。
5. 跑 §8；真实 GT 单元/超级缸/机器罐未测则 PR 写“未实机”与步骤；提交 PR，不改写集外文件。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。

```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.fluid.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.fluid.*" --console=plain
```

- 验收线：三条 `BUILD SUCCESSFUL`；纯/无头/兼容测试全通过、失败 0；`rtsPureTest` classpath 无 MC；`minecraftTest` 类随 `r2Test` 运行（`src/minecraftTest` 属 `test` 源集）；`autocore.fluid` 无 `net.minecraft`/`com.gtnhrts` 旧包 import。
- 真实实机（未做，PR 必填步骤）：GTNH 实例 + 真实存档；满单元/空单元/桶/部分罐/GT 罐/超级缸；600 mB 对整单元；排空后背包满的返壳；窗口中断/重登；记录快照/计划/收据/日志与截图。无实机证据不得写“实机通过”。

## 9. GitHub 交付

- 分支 `pkg/P038-fluid-containers`；提交 `feat(r2-fluid): add dual-view fluid containers and whole-unit transfer math`、`test(r2-fluid): cover no-double-count, shells and super tank`。
- PR 标题 `[P038] 流体容器、单元、整桶与双视图`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集文件数；双视图单条目/锁槽规则；整单元与部分装液、超级缸、返壳；与 P017/P030/P034/P042/P059 的接缝；测试输出；实机“未实机”及步骤；偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不改 C02/C03/API/构建/CI/旧代码/P017/P030/P034/P035/P042/P043/P059；不点击/不读写世界/不记账/不自建账本；不双计 mB 与容器实体；不拆整桶/整单元/不可分容器；不丢壳/不伪造壳/不越容量；不把未知当空/0；不新增依赖/线程。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件（10+6+6）；三条命令与通过/失败数；实机“未做（真实 GT 单元/超级缸；步骤见 §8）”；偏离；未解决；给后继：P042/P043 用 `FluidTransferPlan`/`ContainerReturn` 执行，P059 复用 `FluidUnit`/`FluidDualView`/`SuperTankState`；双视图账本守恒仍由 P017 补齐。
