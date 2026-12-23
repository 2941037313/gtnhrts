# P032 · 转移规划器

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P032 · 转移规划器（批量/整栈/容量/余数/流体整单元/背包保留） |
| 模块 / 源集 | `automation` / `rtsAutoCore`（纯 Java；零 MC/Forge/Gson/旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W2 / W2-B / 32 |
| 前置包 | P004（C02 类型）、P030（canonical 键）、P031（StorageRef/目录） |
| 后继影响 | P042（执行/收据）、P043（取存编排）、P049（恢复核对） |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/transfer/plan/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/TransferPlanTest.java`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.transferplan.lang` |
| 完成后状态 | 给定两端快照+槽位布局+策略，纯函数产出确定性 `TransferPlan`（各步）与缺口诊断；不读世界/不执行/不预留 |
## 1. 四层边界
- **做什么**：把“从哪几个槽搬到哪几个槽、每步多少”算成 C02 `TransferPlan`：批量跨槽、整栈/整容器、目标槽容量、余数、流体整 1000 mB、玩家背包已有量/保留量；输出缺口与稳定诊断码。
- **不做什么**：不读 MC/世界/背包/窗口/时钟；不打开容器、不点击、不预留、不写收据、不执行；不决定来源合法性/权限/工作区（P031/P047）；不做流体↔容器换算与双视图去重（P038/P030）；不解析 NBT/显示名。
- **以什么形式**：`com.gtnhrts.rts.autocore.transfer.plan` 下无状态纯类与不可变 record；输入 C02 快照+本包槽位布局/请求，输出 C02 `TransferPlan`+本包诊断；不新增 `rtsApi` 类型。
- **做到什么程度**：`rtsPureTest` 下 `TransferPlanTest` 覆盖 §7 的 10 条边界；同输入逐字段相同；计划不是事实，P042 执行前必须重读两端并核账；**未实机**。
## 2. 上下文与接缝（只读）
- 只读：`02 §6.4/§7/§14`、`04 §3–§4`、`09 ADR-07/08`、C02 §2–§6、P004、P030、P031；契约引用 C02 `TransferPlan/Step/Policy`、`StorageSnapshot/Entry`、`ResourceKey`、`RTS-RES-*`；不读旧 `ProductionPlanner`/`StorageFetchAction` 或研究。
- **P031/P034/P035**：C02 快照只表达已占用槽；空槽与槽容量由本包 `SlotLayout` 补充（全套槽位枚举：index、kind、capacity、canInsert、canExtract）。P034/P035 从同一容器读回，P042/P043 装配请求时填入；缺布局或布局 confidence 非 CONFIRMED/OBSERVED → 空槽不可用、只可进已有同类槽，不得猜。
- **P042/P049**：按 `TransferStep` 顺序执行，每步以两端收据为准；`PARTIAL/UNKNOWN/LOST` 不重放；本包不产生收据。**P030**：`ResourceKey.canonical()` 作稳定分组键，相等按 record 值，`ItemKey`/`FluidKey` 互不相等。
## 3. 精确写集（只新增；其余禁止）
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/transfer/plan/{TransferDemand,SlotRule,SlotLayout,TransferPlanRequest,TransferPlanIssue,TransferPlanResult,TransferPlanner}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/TransferPlanTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.transferplan.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.transferplan.lang
```
- 语言片段只放 `rts.automation.transferplan.issue.<NNN>`（001/002/003/004/005/008/015/016），双语言同键、UTF-8 无 BOM；不改其它 `automation.*.lang`、配置/语言总表。
- 禁止：改 `build.gradle.kts`/`rtsApi`/P004/P030/P031/P034/P035/P042/P043/旧源码/旧测试/CI/`VERSION`/`docs/r2` 其它文件；新增依赖或跨模块类型；在纯模块 import MC/Forge/Gson。
## 4. 契约与类型（FQCN = `com.gtnhrts.rts.autocore.transfer.plan`）
引用不重定义：C02 `TransferPlan/TransferStep/TransferPolicy/StorageSnapshot/StorageEntry/StorageRef/SlotRef/ResourceKey/ResourceKind/Unit/MatchMode/Confidence`；不 import `api.world/interact/nav`。

| 类型 | 字段/签名 | 语义 |
|---|---|---|
| `TransferDemand` | `(ResourceKey key, long amount)` | 期望移动量；`amount>0`；单位取 `key.unit()`（item=COUNT，fluid=MB） |
| `SlotRule` | `(int index, ResourceKind kind, int capacity, boolean canInsert, boolean canExtract)` | 槽位元数据；`index>=0`、`capacity>0`；item 为数量上界（实际再取 `min(cap,maxStack)`），fluid 为 mB |
| `SlotLayout` | `(StorageId storageId, long observedAt, long revision, Confidence confidence, List<SlotRule> slots)` | 容器全套槽位（含空槽/输出槽/玩家 36 槽）；仅 CONFIRMED/OBSERVED 可用；须与快照同 id/revision/observedAt |
| `TransferPlanRequest` | `(String planId, StorageRef from, StorageRef to, StorageSnapshot fromSnapshot, StorageSnapshot toSnapshot, SlotLayout fromLayout, SlotLayout toLayout, List<TransferDemand> demands, TransferPolicy policy, Map<ResourceKey,Integer> maxStackByKey, Map<ResourceKey,Long> keepInPlayer, boolean fromIsPlayer, boolean toIsPlayer, long createdAtTick)` | 一次规划的全部只读事实；`from.id!=to.id`；`keepInPlayer` 仅玩家端生效；`policy.match()` 必须 EXACT |
| `TransferPlanIssue` | `(String code, String messageKey, ResourceKey key, String detail)` | `code` 仅 C02 `RTS-RES-*`；`key` 可空；`detail` 为稳定短标记（`maxSteps`/`wholeStack`/`playerKeep` 等），不放自由文本/坐标 |
| `TransferPlanResult` | `(TransferPlan plan, boolean complete, List<TransferPlanIssue> issues, Map<ResourceKey,Long> plannedByKey, Map<ResourceKey,Long> shortfallByKey, long createdAtTick)` | `plan` 可空；`complete`=全部需求满足；集合不可变；`issues` 顺序稳定 |
| `TransferPlanner` | `TransferPlanResult plan(TransferPlanRequest request)` | 无状态、无副作用、确定性；同输入结果相等 |

- `TransferPlan.steps` 下标从 0 连续；`from`/`to` 均为具体 `SlotRef(index>=0)`；`wholeContainer` 仅 fluid 整单元步为 true；`createdAtTick` 取请求值；规划不写预留/意图/缓存。
## 5. 实现规格
- **输入校验**：null、负 `amount`/`capacity`、空 `planId`、重复 demand 键、`from.id==to.id`、`policy.maxSteps<=0`/`timeoutTicks<=0`、`observedAt>createdAtTick`、item 需求缺 `maxStackByKey` → `IllegalArgumentException`（调用方错误，无半成品）；所有集合复制为不可变。
- **状态**：无持久状态、无静态可变字段、无缓存；一次调用只做局部 `long`/`int` 累计；`Math.addExact` 溢出 → `RTS-RES-015` 无计划。
- **算法**：需求按请求顺序；每个 key 内源槽升序、目的槽升序贪心配对：`step=min(needRemaining, sourceAvail, destFree)`，受整栈/整单元量化与 `maxSteps` 限制；每步生成 `TransferStep`；剩余写 `shortfallByKey`；无可行步骤且未完成 → `plan=null`，否则 `plan` 含已排步骤（`steps` 可为空且 `complete=true`，表示玩家端已满足）。
- **错误/诊断**：`001` 快照/布局/条目 UNKNOWN/ESTIMATED 不可用；`002` 来源可用不足（含背包保留造成的可取不足）；`003` 槽 index<0/虚拟/非计划槽或 provider 不支持；`004` `policy.match()!=EXACT`；`005` 快照与布局 id/revision/observedAt 不一致、槽冲突/越界；`008` 整栈/整单元/不可分约束被拆分；`015` 条目负数/重复槽/溢出；`016` 目的容量不足或 `maxSteps` 用尽；不新增错误码；`messageKey=rts.automation.transferplan.issue.<code>`。
- **线程**：`plan` 为 `@AnyThread`（纯、无共享状态）；不读时钟/随机/IO；调用方在主线程取快照、执行前重读并核对 `planId`/代次；计划过期或现场变化必须重算，不得把计划当收据。
## 6. 算法预置（批/整栈/容量/余数/流体/背包保留）
- **批**：按 `(需求序, 源槽 index↑, 目的槽 index↑)` 跨槽贪心；每步只动一个 `(from,to,key)`；同 key 需求 `D` 拆到满足或源/目的耗尽；`maxSteps` 为步数上限，达到即停并记 `016/detail=maxSteps`。
- **整栈**：`wholeStackOnly`（item）或 `wholeContainerOnly`（item 容器）时，每源槽当前整栈 `a=entry.amount` 必须整步进入**单一**目的槽且 `a<=needRemaining`、`a<=destFree`；不得拆源栈/跨目的槽；不合者跳过，缺口记 `008`；`allowPartial=false` 时任一 `002/008/016` 缺口使整单无计划（`plan=null`）。
- **容量**：目的槽可用量：已占用同 key 槽 `cap=entry.slotCapacity>0?min(entry.slotCapacity,stackLimit):0`，`free=cap-entry.amount`；占用异 key 槽 `free=0`；空槽（布局有、快照无）item `free=min(rule.capacity,stackLimit)`、fluid `free=rule.capacity`；`rule.canInsert=false` 或条目非 CONFIRMED/OBSERVED → `free=0`。源只取 `canExtract=true`、`amount>0` 的同 key 条目。
- **余数**：item 普通模式可拆栈：先填目的同 key 余量，再进空槽；源栈剩余（如 64 搬 50 后余 14）留在源、不回写；`wholeStackOnly` 下不足一栈/余数按 `008`，不搬部分栈。fluid 普通模式允许任意 mB；目的不足一步时按可用 mB 拆步，余量留下一目的槽。
- **流体整单元**：`wholeContainerOnly=true` 时只按 1000 mB/步、`wholeContainer=true`；需求非 1000 整数倍 → 无计划+`008`；源槽 mB 向下取整为整单元，零头不可用（计入 `002` 短少）；目的槽可用 mB 向下取整到 1000；不得把 mB 与满单元/桶/单元物品互换或相加（`wholeContainerOnly=false` 允许部分 mB，`wholeContainer=false`）。
- **背包保留**：玩家为**源**（`fromIsPlayer`）：`movable=max(0, ownedFrom-keepInPlayer.getOrDefault(k,0))`、`need=min(demand,movable)`；`ownedFrom` 为玩家槽该 key 合计；不足 `demand` 的差额记 `002/detail=playerKeep`。玩家为**目的**（`toIsPlayer`）：`existing`=玩家槽该 key 现有量，`target=max(demand,keep)`，`need=max(0,target-existing)`；现有量不搬动、不计 steps，`complete` 以 `existing+planned>=target` 判定。两端皆玩家 → `IllegalArgumentException`。
- **双视图**：只按请求 key 精确匹配；流体步只读 FluidKey 条目，容器物品步只读 ItemKey 条目；不得用满单元/桶条目抵 mB 或把 mB 当物品；同一实体双视图的归属与换算由 P038/P042 在装配快照前解决，本包不猜。
## 7. 边界表（10 条；`TransferPlanTest` 逐条覆盖）
| # | 输入/触发 | 必须结果 |
|---:|---|---|
| 1 | 需求 100、源 64+64、目的两空槽各 64 容量 | 步 64→槽0、36→槽1；源余 28；`complete=true`；步序与 index 0/1 稳定 |
| 2 | `wholeStackOnly`：需求 50、源 64；或需求 100、源 64+64 | 前者无整栈可搬 → 无计划+`008`+shortfall 50；后者 `allowPartial=true` 仅步 64、shortfall 36、`008`、`complete=false`；`false` 时无计划 |
| 3 | 目的仅同 key 余量 24（40/64），源 100、需求 100 | 步 24，shortfall 76、`016`；`allowPartial=true` 保留 24 步；`false` 时 `plan=null` |
| 4 | 目的同 key 槽 `slotCapacity=0` 或布局 confidence=UNKNOWN | 不猜容量：该槽 `free=0`；无其他容量 → 缺口 `016`/`001`，无计划 |
| 5 | 流体 `wholeContainerOnly`：需求 2000 mB、源 1500、目的 4000；或需求 600 | 前者整单元可用 1000 → 步 1000、`wholeContainer=true`、shortfall 1000、`002`；后者无计划+`008`（即使 `allowPartial`） |
| 6 | 流体普通模式：需求 600 mB、源 1500、目的 5000 | 步 600、`wholeContainer=false`、`complete=true` |
| 7 | 双视图：需求 fluid 500 mB，源只有满单元 ItemKey 条目 | 只读 FluidKey 条目 → 无步、shortfall 500、`002`；满单元条目不被换算或扣减 |
| 8 | 玩家为源：现有 100、keep 16、demand 100、目的容量 128；玩家为目的：现有 20、demand 64、keep 16、源 100 | 前者步 84、shortfall 16、`002`、`complete=false`（`allowPartial=false` 无计划）；后者步 44、完整；已有 80 时无步且完整；现有 4、demand 8、keep 16 时步 12（终值 16，完整） |
| 9 | 快照/布局 UNKNOWN 或 ESTIMATED；条目 ESTIMATED；布局/快照 id、revision、observedAt 不一致 | 整体 UNKNOWN → 无计划 `001`；ESTIMATED 条目忽略、不足 → `002`；身份/版本不符 → `005`；不按 0 或默认值凑数 |
| 10 | 槽 index<0；重复槽/负数/溢出；`match!=EXACT`；需求 100 但 `maxSteps=1`；重复需求/`from.id==to.id` | 分别跳过并 `003`、`015`、`004` 无计划、步 64+shortfall 36+`016/detail=maxSteps`、`IllegalArgumentException`；均无半成品计划 |
## 8. 施工步骤
1. 读 C02 §2–§6 与 P004/P030/P031/P034/P035 落盘说明，确认 `StorageSnapshot/SlotRef` 与 `SlotLayout` 装配方式；API 字段不符 → 停报 `NEED_SHARED_CHANGE`，不改契约。
2. 落 `TransferDemand`/`SlotRule`/`SlotLayout`/`TransferPlanRequest`/`TransferPlanIssue`/`TransferPlanResult` 与 `TransferPlanner` 骨架；先写输入校验与诊断顺序（固定 §5 顺序）。
3. 按 §6 实现整栈/整单元/容量/余数/玩家保留/双视图分支；所有累计用 `long` 并防溢出。
4. 写 `TransferPlanTest`：先正常批/余数，再整栈/容量/流体/玩家保留失败路径，最后校验/身份/步数上限；固定输入、无时钟/随机/磁盘；落双语 lang 并运行 §9。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.transfer.TransferPlanTest" --console=plain
```
期望：`BUILD SUCCESSFUL`；`TransferPlanTest` 全部通过、0 failed；`rtsPureTest` classpath 无 MC/Forge；`rtsAutoCore` 无 Gson/旧代码 import、无 `net.minecraft.*`。
## 10. GitHub 交付
- 分支 `pkg/P032-transfer-planner`（从含 P004/P030/P031 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-transfer): add deterministic transfer planner`、`test(r2-transfer): cover batch, stack, capacity, fluid and retention boundaries`。
- PR 标题 `[P032] 转移规划器`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`；正文按 `04 §5.2` 列出写集、计划字段/缺口码表、测试输出、未实机、给 P042/P043 的 `TransferPlanRequest`/`SlotLayout` 接口与遗留接缝（P038 双视图、P034/P035 布局）。
## 11. 红线与回执
- 红线：只写 §3；不改 C02/P004/P030/P031/P034/P035/P042/P043；不改构建/CI/旧代码/他人语言片段；不新增 API 类型/错误码、不改公式；不读世界/时钟/随机/磁盘，不点击/不预留/不写收据；不把计划当事实、不输出超出需求的数量、不猜空槽容量、不双计流体与容器。
- 回执（`04 §5.4`）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过/失败数；实机未做（纯算法）；偏离/未解决（含 P031 快照布局字段缺口时的 `NEED_SHARED_CHANGE`）；给后继：`TransferPlanner.plan` 返回 `TransferPlanResult`，P042 只按 `steps` 顺序执行并重读核账，P043 用 `shortfallByKey`/`issues` 决定补料或停放，不得改 `planId`/步序。
