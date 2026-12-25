# P035 · 模组容器适配（只读）— 交接

- 状态：**DONE_WITH_CAVEAT · 待总控独立复核/合入**（不自行合入或 push）
- 分支/worktree：`pkg/P035-container-modded` @ `.agents/worktrees/P035-container-modded`。创建时本地主线已前进至 `6ea20468`（非派工文本的旧 `d561ddc5`），最终无冲突 rebase 至交付时最新 `rewrite-v2 @ 02a84cbd`（代码含 P039/P086/P087/P132/P062 等）；生产/测试实现在 rebase 后为提交 **`6b9ab688`**，本同步文档为随后一笔纯文档提交，最终 tip 见 `git log -1`/回执。
- 施工者：豆沙（副队长自做自检，按总控指示无需副队预复核；交山楂终审）。开工约2026-12-25 18:15，计划工作至23:00；本交接记录当前交付。

## 1. 实际文件（全部新增 A）
- 生产 9（`src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/modded/`）：
  `ModdedKind`、`ModdedRef`、`ModdedRefResolver`、`ModdedCapability`、`ModdedProbe`、`ModdedReaders`、`ModdedSlotSpec`、`ModdedStorageProvider`、`ModdedWindowGuard`。
  - **§3 列 8 类，§4 明示 `ModdedSlotSpec(index,kind,capacity,canInsert,canExtract)` 类型但未列文件名**；为保持 §4 公开 API 返回类型而非嵌套私有形状，单列同包 `ModdedSlotSpec.java` 公共 record（生产实际9，按P096 WireRuleCheck/P117 OreVision同族补齐先例请山楂认可或指示；无其它额外文件）。`ModdedReaders`仍含内部/测试 seam record `RawItem/RawFluid/RawSnapshot/ReadFailure`。
- 测试 3（`src/test/java/com/gtnhrts/rts/automation/storage/modded/`，`r2Test`）：`ModdedReadOnlyProviderTest`(7)、`ModdedOptionalDependencyTest`(3)、`ModdedWindowGuardTest`(2)，共 **12 @Test / 12 PASSED**；无需OptionB/语言/资源/新依赖。
- 本交接。无 build/API/旧源码/他人文件改动。

## 2. 实现口径
- **ModdedKind**：DRAWER(drawer,StorageDrawers)、GT_TANK(gt.tank,gregtech)、GT_MACHINE(gt.machine,gregtech)、BACKPACK(backpack,Backpack)、GENERIC_INVENTORY(modded.inventory,null)、GENERIC_FLUID(modded.fluid,null)；全部`readOnly()=true`，稳定providerId。
- **ModdedRef**：`(providerId,dimension,x,y,z,playerUuid,itemSlot)`；方块位要求`playerUuid=null,itemSlot=-1`；背包位要求非空`playerUuid`（≤128）且`0≤itemSlot≤1024`，互斥；负维/负坐标允许；`block(...)`/`bag(...)`工厂。由注入P031 resolver定位，不从StorageId猜位置/不打印。
- **ModdedRefResolver**：函数式`Optional<ModdedRef> resolve(StorageRef)`；空/抛异常→provider按UNKNOWN003；测试fake resolver。
- **ModdedCapability**：`(kind,Availability{AVAILABLE,MISSING_MOD,INCOMPATIBLE},reasonCode)`，原因白名单形状`available`/`missingMod:<mod>`/`incompatible:<area>`，不让路径/异常/自由版本文本进入。
- **ModdedProbe**：默认探针类名表（抽屉/GT罐/GT机器/背包计划字符串，待真实jar/P147校准）；`probe(kind)` **按kind只探测一次并缓存**：generic无modId→AVAILABLE不调用外部门；可选mod `modLoaded.test`为false→MISSING_MOD missingMod:<mod>；加载`Class.forName(name,false,loader)`类不存在→MISSING_MOD；LinkageError/SecurityException/其它Throwable→INCOMPATIBLE incompatible:<providerId>；`classPresent(String)`仅格式合法类名尝试`initialize=false`并catch Throwable→boolean。构造注入`(ClassLoader,Predicate<String>[,Map<ModdedKind,String> probeClasses])`；测试注入现有`java.lang.String`/未初始化测试类Lazy验证不触发`<clinit>`、不加载错误/拒绝、缓存不重探。不import可选模组类。
- **ModdedReaders（只读 seam）**：默认`read` fail-closed抛内部`ReadFailure(RTS-RES-003,"reader-unavailable")`；由P147/集成提供子类实现真实公开API/neutral只读源，读取失败抛`ReadFailure`，provider捕获。`RawSnapshot(List<RawItem>,List<RawFluid>,List<ModdedSlotSpec>)`归一化只读事实，不含任何可写对象/ItemStack/FluidStack；`ReadFailure`只暴露稳定code，抑制栈/detail显示。**本包不含真实MC/GT/StorageDrawers/Backpack/Forge反射读取实现**（见Caveat）。
- **ModdedStorageProvider implements StorageProvider**：
  - providerId=kind.providerId；supports仅providerId匹配不访问世界；每实例`Map<StorageId,Long>`单调revision（每次read含所有失败都+1，饱和不溢出；成功OBSERVED observedAt=max(0,tick)；失败UNKNOWN observedAt同；不保留旧entries冒充当前，不偷用旧数据）。
  - read顺序：ref.providerId不符→UNKNOWN005；probe缺/不兼容/异常→UNKNOWN003（不调用resolver/readers）；resolver空/抛→UNKNOWN003；resolved.providerId不符→UNKNOWN005；readers ReadFailure仅透传稳定码001/003/005/015，RuntimeException/null→UNKNOWN001/003；不catch Error；异常原文/坐标/UUID/栈不进snapshot或输出。不把UNKNOWN当空。
  - Raw严格校验（失败整快照UNKNOWN015、无部分）：单快照items≤1024、entries合计≤1024、fluids≤64、specs≤1024；背包items≤256且slot<256；item slot0..1023唯一、非空合法itemId/meta0..32767/nber非null/count>0/slotCap≥0；fluid tank0..63唯一/非空name/amount>0/cap≥0；spec index唯一/容量≥0/三项boolean强制false；inventory-only kinds不接受fluid，fluid-only kinds不接受item，GT_MACHINE可混合；mixed generic→015。负值/重复/超限/畸形null/超大均整拒；不OOM不截断成伪事实。
  - 成功映射：ItemKey.of(itemId,meta,normalizedNbt) + amount count(long，覆盖>64大数量)+Unit.COUNT+slotCapacity（未知0）+OBSERVED+observedAt tick；FluidKey.of(name,normalizedNbt)+amount mB(long)+Unit.MB+capacity+OBSERVED；entries按slot/tank升序稳定；不换算桶/整单元不双计不drain。`Source` GT_TANK/GT_MACHINE→MACHINE，其余→CONTAINER；未知同source保持。`diagnosticCodes`只RTS-RES-*，空成功非空错误。不调用任何写API/不开窗/不点击。
  - `specs(ModdedRef)`：对cap AVAILABLE且kind匹配调用只读readers取raw，严格validate后返回不可变按index排序的`List<ModdedSlotSpec>`，所有`canInsert/canExtract=false`；不可用/失败/畸形→空列表不猜槽；不改变revision。它是只读目录/展示输入，不是P032可执行步骤。
- **ModdedWindowGuard**：纯函数 `classify(WindowIdentity|null)`；仅明确 vanilla 白名单 `vanilla.chest/trapped_chest/double_chest/hopper/furnace` 返回clickable=true/code=null/messageKey=null；六modded providerId、任意未知/未来/空/null identity返回`GuardDecision(false,"RTS-INT-016",null)`；不关闭/不修改/不提供布局摘要。

## 3. 测试覆盖（§7 12条）
- `ModdedReadOnlyProviderTest` 7：抽屉1–4槽/大long数量(5,000,000,000)、ItemKey/容量0/全false specs/read-only immutable、revision单调（同id+1/异id独立）、specs不增revision；GT罐8000mB/16000+空罐OBSERVED+getTankInfo缺失ReadFailure003→UNKNOWN不drain；GT机器物品+流体双表面成功、部分/未同步003、005、runtime001整snapshot未知无部分无secret；背包local resolved itemSlot逐槽、空确认、未知格式003、>256槽015、不可解析003；generic inventory/fluid只读CONTAINER、混入他类/默认无adapter→003/015；畸形raw（零/负count、重复slot、空id、非法meta、nullNBT、负cap、mixed、duplicate spec、错误spec kind、>1024items、>64tanks）+失败revision递增/recover非空；坏ref/不同provider005、resolver抛003、resolved错provider005、缺mod/unsupported不调用readers、specs异常返空。
- `ModdedOptionalDependencyTest` 3：缺mod仅探测缓存1次、classloader/readers/resolver全不调用、read UNKNOWN003/specs空；已加载不触发`<clinit>`（initialize=false）+缓存、classPresent异常/非法安全、LinkageError/SecurityException/ClassNotFound/谓词抛→MISSING/INCOMPATIBLE且reason净化；generic不需可选mod、capability/ref非法参数拒绝、6 kind只读。
- `ModdedWindowGuardTest` 2：六modded+未知/空/null全不可点击INT016/messageKey null；vanilla五白名单仅code null、原identity字段不变、GuardDecision非法形状拒绝。
- 注入fixture只读/resolver/probe类名表/内存RawSnapshot；没有真实世界、真实模组类、客户端Bootstrap、屏幕、磁盘、随机或系统时钟。

## 4. 验证记录
- 定向 `r2Test --tests "com.gtnhrts.rts.automation.storage.modded.*"`：最终源码（含ModdedSlotSpec提升公共类型）**BUILD SUCCESSFUL 58s，12/12 PASSED**；此前初轮12/12通过。
- 整树 ASCII副本最终 rebase 后 `r2Check --no-daemon --console=plain`（含 `ModdedSlotSpec`顶层提升）：**BUILD SUCCESSFUL 3m31s exit0**；XML `rtsPureTest` **227 suites / 964 tests / 0 fail/0 error/0 skip**；`r2Test` **582 tests / 0 fail/0 error/0 skip**（133 suites，其中P035三套件12/12），总计 **1546 PASSED / 0 FAILED**；与最新 README `02a84cbd` 实测基线 **1534 PASSED/0 FAILED**（纯964+r2Test570）相比净增12 r2Test用例，无回归；P016 ArchUnit/语言/源规则全绿。此前在早期 `6ea20468` 基线上同一实现曾自验1483/0（216纯套件908+r2Test575），后仅rebase+顶层类型提升并定向12/12，再最终整树1546/0，结果一致。
- 生产静态：无 MC/Forge/MC类/可选模组import/旧com.gtnhrts/新Gson/文件IO/System.out/Logger/线程/随机/时钟；`ModdedProbe`中只有计划类名字符串用于`Class.forName(...,false,..)`，非编译依赖。`compileRtsAutomationJava`随定向/全量成功。
- 未实机、未联网、未打包、未独立reviewer（除本自检）；没有改构建/CI。

## 5. Caveats / 真实环境未做（必须保留）
1. **没有真实容器读取器**：`ModdedReaders`默认fail-closed，只定义neutral RawSnapshot seam+测试子类fake；未实现真实StorageDrawers/GT5u/Backpack NBT/任意IWorld/TileEntity/IInventory/IFluidHandler反射/Forge访问（虽然本包位于rtsAutomation允许MC import，本次保守只JDK API+neutral端口）。真实模组类、字段、方法、版本兼容、客户端不同步、本地玩家背包/NBT格式/ZIP白名单等需P147/适配器实现并按04 K10实机逐项校准→目前不能声称任何真实容器“已支持”。生产`ModdedReaders`在无适配器注入时永远UNKNOWN003。
2. **ModdedProbe真实可选类名与modId为计划字符串未校准**（`net.mcbackpack.Backpack`等尤其仅契约名/猜测）；`modLoaded`谓词/ClassLoader由集成注入，未真正调用Forge Loader.isModLoaded（避免compile-time Forge依赖）；真实版本/API形状兼容未检测，只有加载Throwable可判INCOMPATIBLE；默认探针表可通过重载构造注入覆盖，但生产默认未实机验证。
3. **背包/格式/本地玩家校验边界**：resolver负责只解析本地玩家且已知白名单背包ITEM；provider只校验resolved.ref形状/providerId，不能凭空验证UUID是否本地或NBT格式（读取适配器必须返回已验证格式，未知格式/非本地抛003）；不写NBT/不移动物品。NBT普通化字符串由适配器/ P030 `ItemKey`规范化输入，本包只保留已给`normalizedNbt`原样；未调用P030反射规范化工具，真实NBT格式资产未实机。
4. **GT机器应读表面完整性由reader保证**：reader返回RawSnapshot即声明全可读；provider无法独立知道真实机器是否有未读槽/流体/客户端同步；reader必须对任一部分缺失抛003/001（测试fake验证provider遇到failure整拒），否则可能把缺面当空。空GT罐/背包confirmed empty只有在reader成功返回空时OBSERVED；真实区分客户端未同步需适配器。
5. **无真实P031注册/StorageRegistry装配/P147/GUI/P041/P042/P043集成**：本包只提供`StorageProvider`实现+specs+GuardDecision；未调用StorageRegistry.registerProvider、未修改P032 planner/P042/P043/P041，这些后继需把modded refs视只读展示/拒绝执行（specs全false）；P033/P041不点击规则通过guard纯函数测试，未实际拦截输入。未见P031真实API缺失：实际StorageProvider等存在，但真实Resolver/目录适配未落盘属NEED_SHARED_CHANGE/integration。
6. **类型位置偏离**：`ModdedSlotSpec`提升为同包顶层record以满足§4命名，较§3文件清单多1生产；`RawItem/RawFluid/RawSnapshot/ReadFailure`作为ModdedReaders内部类型；`ModdedProbe`新增重载注入类名表以便适配器/测试，`ModdedStorageProvider`新增`specs`返回List<ModdedSlotSpec>（§4要求）；请总控裁决是否接受这些同包公开形状，无其他包/契约改动。
7. 实机待验：抽屉1–4槽大数量/容量API、GT罐非空/空/mB、GT机器物品+流体/不同步、模组背包空/有物/未知格式/非本地/>256、通用IInventory/ISidedInventory/IFluidHandler/未知TE、缺mod/版本不符、真实窗口类型串/模组GUI点击拒绝；未实机/未打包/未写语言文件（§3明确无语言，诊断码仅RTS-RES-003/001/005/015与RTS-INT-016）。

## 6. 给后继
- P036/P037可沿用只读RawSnapshot/探针缓存/fail-closed/权限/窗口guard模式（本包未改它们）。
- P031/上层：实现并注入`ModdedRefResolver`，在真实适配器就绪并按K10登记前provider保持不可用/不可加支持清单。
- P147：实现`ModdedReaders.read`读公开GT/抽屉/背包/Forge能力，只读不调drain/fill/setInventorySlotContents/写NBT；返回RawSnapshot前确保覆盖全表面与格式验证。
- P041：modded窗口按`ModdedWindowGuard` RTS-INT-016 记录且不点击/不关窗；P042/P043仅用只读展示，不生成转移/执行步骤；P048/P115可据稳定码映射文案。
