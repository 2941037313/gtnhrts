# P032 · 转移规划器 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `efd587b`**（最终clean分支 `pkg/P032-transfer-planner @ 51f8180`，基于79e1be9，提交 `a8850a2` feat / `1d90f33` test / `51f8180` docs；2026-12-25 10:09 总控复核合入；在最新含P131/P051/P141/P050/P031/P104/P130/P016 ArchUnit主线实际运行 `compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 1m7s，**688 PASSED / 0 FAILED** = 纯测试589（既有P131后577 + P032新增12：TransferPlanTest12；141纯套件bad0，P016 ArchUnit/语言/守卫全绿）+ r2Test99（既有含P131/P051）；与桃酥定向12/12、合法基线79e1be9档案589+66=655一致无回归。diff 79e1be9..51f8180为12路径=7生产autocore.transfer.plan + en/zh automation.transferplan.lang各8键 +1纯测试+2docs；写集严格无他包/无构建修改。caveats接受：纯提案不执行/不点击/不预留/无收据；真实SlotLayout/玩家槽/GT/AE2/LP语义待P034-P037装配；P038双视图不折算，P042负责timeoutTicks/新鲜度/每步核账；非冻结detail tokens(capacity/wholeUnitCapacity/playerKeep/wholeStack/wholeContainer/maxSteps)及归并规则见交接；未实机/未打包/未联网)
- 分支 / worktree：`pkg/P032-transfer-planner` @ `.agents/worktrees/P032-transfer-planner`
- 合法基线：**`rewrite-v2@79e1be9`**（含 P031 合入 5faad54，以及最新 P104 整改/P050/P141/P130 等）
- 提交：`a8850a2 feat(r2-transfer): add deterministic transfer planner`（7 生产 Java + 2 lang = 9 文件）；`1d90f33 test(r2-transfer): cover batch, stack, capacity, fluid and retention boundaries`（1 测试类）；docs 本交接/README。最终 HEAD 以分支 `git rev-parse --short HEAD` 为交回哈希。
- 实际写集 **10 新增文件（严格 §3）**：
  - `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/transfer/plan/{TransferDemand,SlotRule,SlotLayout,TransferPlanRequest,TransferPlanIssue,TransferPlanResult,TransferPlanner}.java` **7**
  - `src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/transfer/TransferPlanTest.java` **1**
  - `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.transferplan.lang` **2**
- 无改动 C02/rtsApi/P004/P030/P031/P034/P035/P042/P043/构建/CI/旧码/其它语言/其它 docs（README认领例行）。

## 实现契约

- **零 MC/world/IO/时钟/随机/线程/静态可变状态**；仅 import `rts.api.resource`、`rts.api.storage` 与 JDK；不重定义冻结类型；不新增错误码/API。
- `TransferDemand(key,amount)`：key非空、amount>0；单位/类别取 `key.unit()/kind()`。`SlotRule(index,kind,capacity,canInsert,canExtract)`：index≥0、kind非空、capacity>0。`SlotLayout(storageId,observedAt,revision,confidence,slots)`：字段非空、时间/修订非负、集合不可变；重复槽保留给规划器诊断015，不在构造期静默去重。
- `TransferPlanRequest`：全字段/集合/条目非空校验失败抛 `IllegalArgumentException`（统一显式IAE）；`planId`非空白、`from.id != to.id`、两端不可同时玩家、createdAt≥0、四个 observedAt 不得晚于createdAt、demand key不可重复、item需求必须提供正 `maxStackByKey`、keepInPlayer值≥0；demands/maxStack/keep均复制不可变，demand序保留。`match!=EXACT`不在构造期抛错，由规划器004拒签，符合边界表。冻结 `TransferPolicy` 自身的maxSteps/timeoutTicks>0/max非空由API ctor保证。
- `TransferPlanIssue`：code仅 `RTS-RES-{001,002,003,004,005,008,015,016}`；`messageKey="rts.automation.transferplan.issue."+NNN` 严格对应；detail是 `[A-Za-z][A-Za-z0-9_.-]{0,63}` 稳定短标记，禁止自由文本/坐标/异常消息；key可空。
- `TransferPlanResult`：plan可空；issues/plannedByKey/shortfallByKey复制不可变，数量非负；createdAt取请求值。`plan=null` 表示拒签，不携带半成品步骤；此时 `plannedByKey` 全0，`shortfallByKey` 保留真实未满足量（非0伪装完整）。`complete=true` 惟所有需求满足；允许 `complete=true + steps空`（玩家目的已满足）。
- `TransferPlanner.plan(request)`：唯一入口，null→IAE；无状态、确定性，同输入逐字段/相等结果一致。

### 规划流程（纯局部 long，全部累计 `Math.addExact`）

1. **整体前置**：`policy.match()!=EXACT`→`004/matchMode`拒签；任一快照/布局 confidence非CONFIRMED/OBSERVED→`001/observationUnavailable`拒签；`snapshot.id/layout.storageId/ref.id`、observedAt、revision任一不一致→`005/identityMismatch`拒签。
2. **输入侧索引**：布局重复 index→`015/duplicateLayoutSlot` 拒签；条目负amount/slotCapacity→`015/negativeAmount` 拒签；同快照重复有效槽 index→`015/duplicateSlot` 拒签；foreign storageId、index<0虚拟、布局无此槽→`003` 跳过不猜；规则kind与条目key.kind不符→`003/slotKindMismatch` 仍占位但不可用于该key。所有不可用条目绝不当空/0。
3. **每个 demand 按请求顺序**：
   - 只按 key 精确相等匹配（ItemKey与FluidKey/其它key不互抵），流体只读FluidKey条目，无换算、无满单元/桶抵扣。
   - 源槽：仅 `canExtract=true`、同key、confidence CONFIRMED/OBSERVED、amount>0（及kind一致），按槽index升序。普通item/fluid `step=min(needRemaining,sourceAvail,destFree)`；item可拆栈，源栈余量不写回；fluid普通任意mB。
   - 目的槽：只取规则kind匹配key且index升序。**item普通模式优先填已有同key槽的余量（升序），再进空槽（升序）**；其余模式目的槽整体升序。占用同key且可用：item `cap=slotCapacity>0?min(slotCapacity,stackLimit):0`、free=max(0,cap-amount)；fluid n/a cap为slotCapacity>0?slotCapacity:0，不套item stackLimit/规则上限；异key占用/不可用confidence/slotCapacity0/canInsert=false→free0。空槽 item `free=min(rule.capacity,stackLimit)`、fluid `free=rule.capacity`。已占用同key槽不搬已占数量，仅填余量；异key/不可信占用绝不当空。
   - 跨demand共享目的槽容量以 `destUsed` 累计扣减，后一demand绝不再使用前一demand已承诺的空间；不同key不会承诺超过同一空槽容量。每步同时受 `maxSteps` 约束；达到上限即停，后续有缺口demand记 `016/maxSteps`，绝不超发步骤。
   - **整栈**：item且 `wholeStackOnly || wholeContainerOnly`（item容器）时，每源槽当前整栈 `a=amount` 必须一步完整进入某一目的槽且 `a<=needRemaining && a<=destFree`；不拆源栈/不跨槽/不部分搬；不合跳过，余缺口 `008/wholeStack`，不伪装可拆。wholeContainer标记对item仍为false（仅fluid整单元为true）。
   - **流体整单元**：fluid且 `wholeContainerOnly`：需求非1000整数倍立即拒签 `008/wholeContainer`（即使allowPartial，整单无计划）；源每槽向下取整1000、目的free向下取整1000，每步为1000倍数且 `wholeContainer=true`；源零头/目的零头不可用。源不足 `002`（`sourceUnavailable`），目的取整后不足 `016/wholeUnitCapacity`；`wholeContainerOnly=false`允许任意mB且wholeContainer=false。`wholeStackOnly`仅作用于item，不把fluid当整栈。
   - **玩家为源** `fromIsPlayer`：`ownedFrom`=可用玩家槽同key有效条目合计（含布局/kind/置信度条件；fluid整单元按源槽规则向下取整后的可搬量合计）；`movable=max(0,ownedFrom-keep)`；total可用上限 `min(sourceTotal,movable)`；步进消耗movableRemaining；不足demand的差额 `002/detail=playerKeep`（即使allowPartial=false仍报告缺口，plan=null）。
   - **玩家为目的** `toIsPlayer`：`existing`=玩家槽同key有效条目合计（ESTIMATED/UNKNOWN不计数、不猜），`target=max(demand,keep)`，`requiredMove=max(0,target-existing)`；现有量不产生steps；完成以 `existing+planned>=target`（即need耗尽）判定，planned可大于demand但不超过keep目标的缺口，已有量足够时0步且complete=true。两端皆玩家在Request构造期IAE。`keepInPlayer`仅相关玩家端使用。
   - **余数/容量诊断**：普通模式最终 `sourceLimit<requiredMove`→`002`（玩家保留优先playerKeep；整单元源零头导致但总量看似足→wholeUnitRemainder其他sourceUnavailable）；`destinationTotal<requiredMove`→`016`（item/普通fluid `capacity`；fluid整单元 `wholeUnitCapacity`）；步数上限→`016/maxSteps`。整栈模式余缺口归`008/wholeStack`或步数上限`016/maxSteps`，不混拆。若总源/总目的表面充足但仍余缺口，fail-closed记`016/capacity`，不伪造完成。
4. **结果**：每步 source/target均具体 `SlotRef(index>=0)`、index连续从0、amount>0、unit=key.unit；`wholeContainer`仅fluid整单元步true；`createdAtTick`取请求值。`complete`全需求真。`allowPartial=false`且任一未完成→`plan=null`；`allowPartial=true`但零步且未完成→`plan=null`；`allowPartial=true`且有可行步但未完成→返回已排步骤、`complete=false`及issues/shortfall（非半成品自动执行，P042仍须每步收据）。issues按code数值升序→demand序（无key优先）→detail稳定排序并去重；不输出自由文本/NBT/坐标日志。
5. **溢出**：源合计、已占合计、目的合计、planned、destUsed等任何 `addExact` `ArithmeticException`→`015/overflow`拒签无计划，不回绕成负数，不保留局部步骤。显式非整除/拒签路径用同一fatal出口清理planned为0。

### 诊断码 / detail / 语言

| code | 语言 key | 触发与detail（稳定短标记） |
|---|---|---|
| 001 | `rts.automation.transferplan.issue.001` | 快照/布局不可用：observationUnavailable |
| 002 | `...issue.002` | 来源不足：playerKeep / sourceUnavailable / wholeUnitRemainder |
| 003 | `...issue.003` | 虚拟或非计划或异属槽/kind不符：virtualSlot / nonPlannedSlot / foreignSourceSlot / foreignTargetSlot / slotKindMismatch |
| 004 | `...issue.004` | match非EXACT：matchMode |
| 005 | `...issue.005` | id/revision/observedAt不符：identityMismatch（槽结构冲突按015，越界/非计划按003/015安全拒签） |
| 008 | `...issue.008` | 整栈/整单元约束缺口：wholeStack / wholeContainer |
| 015 | `...issue.015` | 重复槽/布局重复/负值/数值溢出：duplicateSlot / duplicateLayoutSlot / negativeAmount / overflow |
| 016 | `...issue.016` | 目的容量不足或maxSteps用尽：capacity / wholeUnitCapacity / maxSteps |

- 文件：`src/main/resources/assets/gtnhrts/rtslang/en_US/automation.transferplan.lang`、`zh_CN/automation.transferplan.lang`；各8行/8键完全同键，只含上表8键，无额外键；UTF-8 无 BOM（实测 en 852 bytes、zh 780 bytes，首字节非EF BB BF）；LF/CRLF warnings仅为Git autocrlf提示，工作区原文无BOM。只在本包片段，无语言总表/其它模块资源修改。

## 验证证据

- 测试类 `TransferPlanTest` **12 @Test**，直接覆盖§7全部10边界并增补多-demand共享目的槽、partial优先、maxSteps优先级、ESTIMATED/UNKNOWN条目等：
  1. `boundary01BatchCrossSlots...`：需求100、源64+64、目的两空64 →步64(slot0→0)+36(slot1→1)、源余量不读回、planned100/shortfall0、index/序/unit、同输入结果相等且集合不可变。
  2. `boundary02WholeStack...`：需求50源64→plan=null/008 wholeStack/shortfall50；需求100源64+64 allowPartial=true→仅步64/shortfall36/008、无016；allowPartial=false→plan=null/planned0/shortfall36。
  3. `boundary03DestinationCapacity...`：目的占用40/64同key余量24，源100需求100 →步24到已有槽0/shortfall76/016 capacity/无002；另目的槽1已有余量24+槽0空64，先填槽1余量再空槽（首步24→TO slot1）。
  4. `boundary04OccupiedDestination...`：同key已占20、stackLimit32→余量12，需求50源64→步12/shortfall38/016；同key slotCapacity0→free0/无步拒签016，不猜空槽容量。
  5. `boundary05WholeContainerFluid...`：需求2000源1500 dest4000→步1000 wholeContainer=true unitMB/shortfall1000/002；需求600→plan=null/008 wholeContainer（即使allowPartial）。
  6. `boundary06FluidNormal...`：需求600源1500 dest4000→步600 wholeContainer=false/complete true。
  7. `boundary07FluidDemand...`：FluidKey需求500但源仅ItemKey条目→无步/plan=null/shortfall500/002，不折算不扣减物品。
  8. `boundary08PlayerKeep...`：玩家源owned100 keep16 demand100 dest128→步64+20=84/shortfall16/002 playerKeep、allowPartial=false无计划；玩家目的existing4 demand8 keep16→步12完成于16；existing20 demand64→步44补足；existing80→0步plan非空complete true；另测玩家保留不足等。
  9. `boundary09Unusable...`：UNKNOWN/ESTIMATED快照/布局→001拒签；ESTIMATED源条目忽略不足→002无计划；ESTIMATED目的占用→016/free0；layout revision不符→005 identityMismatch无计划。
  10. `boundary10Invalid...`：Demand/SlotRule/SlotLayout/Issue/Request非法字段/负值/null/重复需求/缺item maxStack/时间倒置/from.id==to等IAE；match=RECIPE_EQUIVALENT→004拒签非异常；虚拟slot -1→003 virtualSlot、非计划槽9→003 nonPlannedSlot；重复snapshot槽→015 duplicateSlot；重复layout槽→015 duplicateLayoutSlot；两`Long.MAX_VALUE`源累计溢出→015 overflow拒签；均无半成品计划。
  - 增补 `maxSteps...`：需求100、源够、maxSteps=1→步64/shortfall36/016 detail=maxSteps（allowPartial=true plan含1步；false plan=null）；`multipleDemandsShare...`：两不同key需求共享唯一空槽64→仅首key得64，次key shortfall64/016，不超卖共享容量。
- **命令与结果（合法基线79e1be9归档+§3工作树源码覆盖，ASCII TEMP镜像 `%TEMP%\gtnhrts-r2-p032`，独立 ASCII GRADLE_USER_HOME，JDK25 daemon/Azul17，未改构建/版本、未正式打包/安装）**：
  - `gradlew.bat compileRtsAutoCoreJava --no-daemon --console=plain` → BUILD SUCCESSFUL in 43s。
  - `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.transfer.TransferPlanTest" --no-daemon --console=plain` → BUILD SUCCESSFUL；**TransferPlanTest 12 tests / 0 failures / 0 errors / 0 skipped**。
  - `gradlew.bat r2Check --no-daemon --console=plain` → **BUILD SUCCESSFUL in 2m30s**；`rtsPureTest` **141 classes / 589 tests / 0 failures / 0 errors / 0 skipped**（合法基线既有577+P03212）；`r2Test` **21 classes / 66 tests / 0 fail/error/skip**；全部 `compileRtsAutoCoreJava/compileRtsAutomationJava/compileRtsArchCoreJava/compileRtsAddonsJava/compileRtsArchitectJava/compileRtsUi*/compileJava/compileTestJava/compileRtsPureTestJava` 等实际成功。P016 ArchUnit（P032 pure仅api/JDK）、语言/源码守卫全绿；合计 **655 PASSED / 0 FAILED**（589+66）。
- 静态：7生产Java合计约600行（TransferPlanner约468行，其余Record紧凑校验）；纯包搜索无 `net.minecraft.*`/Forge/Gson/旧`com.gtnhrts.*`/java.io/文件/currentTimeMillis/nanoTime/Random；无static mutable/cache/IO；只有不可变record与无状态planner。10文件全部§3，Git diff仅这10+2docs，无构建/API/旧源码修改。
- **未实机**：未启动MC客户端/服务器，未打开真实容器/背包/点击/预留/写收据；全部为纯算法+fake内存快照/布局。真实槽位布局、真实库存读数、执行核账需P034/P035/P036/P037/P041–P043/P049等接入。

## 偏离 / 限制 / NEED_SHARED_CHANGE、给后继

1. **无阻塞性接口缺口**：实际 C02 `TransferPlan/TransferStep/TransferPolicy/StorageSnapshot/StorageEntry/StorageRef/SlotRef/ResourceKey/ResourceKind/Unit/MatchMode/Confidence` 与 P031合入后的类型可用；P032只新增本包纯类型/2 lang，未改冻结API。P032不读真实容器，SlotLayout完全由调用方提供；P034/P035/P036/P037后续必须从同一容器快照提供完整槽位元数据（含空槽、玩家36槽、输出/不可插入/不可提取/容量），缺布局不可借本包猜。
2. **无持久化/收据**：plan只是只读提案，非事实/非预留/非点击/非到账；P042执行前必须重新读取两端并核对 `planId`、快照identity/revision/observedAt/槽位能力/数量，再按steps顺序执行，每步以新收据为准；`PARTIAL/UNKNOWN/LOST`不重放；`planId`/步序不可执行层擅改。P043用 `shortfallByKey`/`issues`决定补料或停放，用`plannedByKey`仅作计划意图；不得把planned当已转移。P049恢复不得把旧plan/旧cached预览当新事实。P031/其他模块无持久化，本包也无。
3. **player 身份/布局边界**：本包只接受 `fromIsPlayer/toIsPlayer` 与调用方传入的玩家槽Layout/keep；不解析玩家UUID/背包，不造玩家身份；真实玩家槽映射需P034/P035/适配层；P031候选稳定scope键与真实玩家UUID披露见P031交接，本包未伪称身份已验。两端玩家直接IAE（容器→容器或玩家→玩家非本包）。keep仅作用于玩家端，非玩家端不扣保留；本实现源玩家取“可用槽可搬合计”，玩家目标existing只计有效条目（ESTIMATED不算），由适配层保证真实快照权威性。
4. **超时策略**：无时钟/不消耗tick，`TransferPolicy.timeoutTicks`仅是C02声明，本纯规划器不模拟过期/不sleep/不读取时间；调用方/执行层负责超时与新鲜度，`maxSteps`是唯一规划步骤限制。
5. **诊断细节自定（非冻结detail枚举）**：契约只给稳定短标记例`maxSteps/wholeStack/playerKeep`等，未逐一冻结其它detail字符串；本包采用上表稳定token并固定排序code→demand→detail。语义归并：整栈约束不足统一008；普通模式目的+步数/容量归016；流体整单元源零头/不足002、目的/整单元容量016；同key slotCapacity0不猜容量；虚拟/非计划/异属/kind不符003；重复槽/布局重复015。对同时存在多个缺口的请求可能同时报告如002+003/016容量+016 maxSteps，均真实且按固定序；调用方不应把issues数量当步骤数。若后继需要更细detail枚举/语言扩充需单独评审（本包只8码8键）。
6. **未覆盖/未假装**：不做P038双视图换算/去重，不把mB当满单元/桶/物品，不解析NBT/显示名，不做矿辞/配方替代（match非EXACT拒签004），不做容量升级/自动堆叠合并/目标多key排序重排（demand按请求序）、不做概率/随机/重试/并行/线程调度；不承诺真实GT机器槽语义（仅通用SlotRule）。无真实GT/AE2/LP/GT罐/抽屉适配；P034–P037未接布局前本包仅可脱离MC纯测试。

## 回执

```text
P032 transfer-planner 完成回执（桃酥）
- 结论：DONE_WITH_CAVEAT · DONE_PENDING_MERGE（§3完整实现+双语+12纯测+合法基线整树全绿；未实机）
- 分支：pkg/P032-transfer-planner @ .agents/worktrees/P032-transfer-planner；基线 rewrite-v2@79e1be9；提交 a8850a2(feat 7Java+2lang=9) + 1d90f33(test 1类) + docs
- 写集：10新增文件=autocore.transfer.plan 7 + TransferPlanTest 1 + en_US/zh_CN automation.transferplan.lang 2；无其它修改
- 验证：compileRtsAutoCoreJava SUCCESS；TransferPlanTest 12/12；合法基线 TEMP镜像 r2Check --no-daemon BUILD SUCCESSFUL 2m30s；rtsPureTest 141类/589 tests/0fail/error/skip（基线577+12）；r2Test 21类/66 tests/0fail/error/skip；合计655/655；P016 ArchUnit/语言/源码守卫绿
- 实机：未做（纯算法+fake内存快照；无MC/真实容器/点击/预留/收据）
- 偏离：无阻塞 NEED_SHARED_CHANGE；真实SlotLayout/玩家槽/网络/GT语义待P034–P037装配；P038双视图由后继；timeoutTicks由执行层；detail tokens按本交接；无半成品plan
- 后继接口：TransferPlanner.plan(TransferPlanRequest)->TransferPlanResult；plan可空；P042只顺序执行非空plan.steps且每步重读/收据，不得重放PARTIAL/UNKNOWN/LOST；P043读shortfallByKey/issues/plannedByKey；P034/P035提供完整SlotLayout及真实聚合snapshot
```
