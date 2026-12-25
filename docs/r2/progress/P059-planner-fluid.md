# P059 · planner-fluid（流体/单元启动、整桶与副产）交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `4e90c8ef`**（最终clean分支 `pkg/P059-planner-fluid @ 8f70ef1a`，基b0aee6ab；提交 `354eba78` feat/`b711f140` test/`8f70ef1a` docs；2026-12-25 21:24 总控复核合入（与P045同批）；最新含P045/P150复审/P010/P132/P062等88包主线 fresh ASCII镜像实际 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 2m1s，**1781 PASSED/0 FAILED** = 纯测试1068（既有1048+P05920：FluidPlanning5/FluidUnitStart5/FluidByproductDrain5/FluidDualViewPlan5；248纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test713（既有692+P04521）；与党参旧基一致无回归。diff相对b0aee6ab 16路径=autocore.plan.fluid11生产+4纯测试20+交接，无API/build/共享类型/lang/资源/旧码。实现：FluidCarrier仅已确认形态注解不入库存合计（UNKNOWN kind计划002不静默空）；FluidDemand/Output/StageSpec校验不可变；requiredMb=mbPerBatch*batches long防溢→010 quantity_overflow；whole startMb=ceil(required/cap)*cap、residue=start-required、wholeUnits、returnedShells仅BUCKET/CELL、非whole residue0整商；每流体逐行扣startMb不超卖，available<required→007 missing_fluid；required≤available<start且available<capacityMb→010 whole_unit_shortage；可凑多满单元仍不够start→007；失败清空不扣/不报消耗余量；residueMb只入drainResidue不计consumed/output；produced=mbPerBatch*batches，整单元收集BUCKET/CELL/ITEM_CONTAINER floor*cap、TANK/SUPER_TANK全收不造壳，wholeUnits仅整数商；guaranteed仅信任P060 trusted flag入guaranteedOutputsMb，非guaranteed入chanced永不当保证；drainResidueMb只归集不计消费/产出；outputLoad=全部输出produced(必得+概率含residue)+输入allocation residue，fluidOutCapMb为唯一输出存储预算，超→015 output_capacity；失败清空所有结果；不暴露新API，保留二参plan+注解重载；纯逻辑未接真实流体容器/仓/执行/收据/预留未见实机/未打包；未独立reviewer仅总控复核；其余边界见交接§4/§5)
- 执行者：党参（dsh-rxy3v）
- 分支 / worktree：`pkg/P059-planner-fluid` @ `.agents/worktrees/P059-planner-fluid`；开工基线 `rewrite-v2@61847e16`（P058 合并后的最新，含 P038/P057/P058），已 rebase 并在终验基线 `rewrite-v2@b0aee6ab`（含 P038/P057/P058/P101）完成整树复跑（见 §3）
- 写集：**11 生产**（`autocore/plan/fluid`：`package-info`、`FluidPlanCodes`、`FluidCarrier`、`FluidDemand`、`FluidOutput`、`FluidStageSpec`、`FluidAllocation`、`FluidByproduct`、`FluidPlanResult`、`FluidStartRules`、`FluidPlanPass`）+ **4 纯测试类**（`test.autocore.plan`：`FluidPlanningTest`/`FluidUnitStartTest`/`FluidByproductDrainTest`/`FluidDualViewPlanTest`，各 `@Test 5`，共 **20**）+ 本 `docs/r2/progress/P059-planner-fluid.md`。**无修改/删除**；未改 API/P005/P038/P050/P057/P058/P060–P064/build/CI/旧源/他包；P059 §3 无语言文件，故未新增/修改 lang（P016 全绿）。
- 提交：`feat(r2-plan-fluid): add whole-unit fluid start, byproduct and drain constraints`（11 生产）；`test(r2-plan-fluid): cover fluid start, dual view and byproduct drain`（4 测试类）；`docs(r2-plan-fluid): record P059 verification and fluid handoff`（本交接）。

## 1. 入口与类型

- C04 诊断码仅用 `RTS-PLAN-002/005/007/010/015`（`FluidPlanCodes` 常量；未新增码/单位/流体键/StockKey）。诊断 `PlanDiagnostic`：`code` C04、`severity=WARN`、`messageKey="rts.automation.plan.fluid.diag."+reason`、`args` 仅 String/Integer/Boolean、稳定 `nodeKey="stage:"+stageIndex`、均带 `stageIndex`。**无 lang 片段属于精确写集限制**；消息键稳定但当前无本地化文本，P016 语言配对/源码规则全绿。
- `FluidCarrier`：只作已确认形态注解；`count>=1`、`capacityMb>0`、`0<=containedMb<=count*capacityMb`（long 防溢）、wholeUnitOnly 必须总空 0 或总满 `count*capacityMb`；非空必须 fluid；空容器可不带 fluid；**不加入库存合计**。UNKNOWN kind 允许构造，计划阶段 002（不静默当空）。
- `FluidDemand` / `FluidOutput`：非空 fluid/kind、`mbPerBatch>0`、`containerCapacityMb>0`；`guaranteed` 完全信任 P060 输入（本包不推概率）；UNKNOWN 容器计划阶段 `unknown_container`/002。
- `FluidStageSpec`：校验 `stageIndex>=0, batches>0, batchQuantum>0, caps>=0`；列表/端口集合不可变、null 拒绝；保留原始 demands/outputs 顺序，端口按 `PortId.value()` 稳定排序。
- `FluidPlanResult`：`feasible=false` 时除 `diagnostics/statusCode` 外**全部清空**（allocations、byproducts、consumed、guaranteed、chanced、drainResidue、requiredPorts、flags 均空，绝不报已得/半结果）；`statusCode` 空或 C04 五码；可行必须空 status。列表按 stageIndex/fluid.canonical()/数量稳定排序，Map 按 canonical() 排序且丢弃 0 值键；端口按 value、flags EnumSet 顺序；不可变复制。
- `FluidAllocation`：且 `requiredMb==consumedMb`、`startMb==consumedMb+residueMb`、`wholeUnits==startMb/containerCapacityMb`（整除，即 `wholeUnits=startMb/unitMb` 的整数商；TANK 实际取液也可为 floor 商），`returnedShells=wholeUnits` 仅 BUCKET/CELL，否则 0。
- `FluidByproduct`：`collectedMb+residueMb==producedMb`；wholeUnits 由 `FluidStartRules.collect` 给；UNKNOWN 不可进入成功结果。
- `FluidStartRules` 纯静态（无状态）：`Start(startMb,consumedMb,residueMb,wholeUnits,returnedShells)`、`Collect(producedMb,collectedMb,residueMb,wholeUnits)`、`start/collect/returnsShell/wholeUnitOnly/outputWholeUnitOnly`；全整数 mB，容量 long 检查溢出带 `RTS-PLAN-010/015` 抛 IAE。

## 2. 算法与公式

### 2.1 整单元启动（mB）

- 整单元规则：`declared wholeUnitOnly || kind∈{BUCKET,CELL,ITEM_CONTAINER}`；TANK/SUPER_TANK 且未声明 wholeUnitOnly 按实际 mB。
- `requiredMb=mbPerBatch*batches`（long 检查，溢出不半结果，`quantity_overflow`/010）。
- whole：`startMb=ceil(requiredMb/capacityMb)*capacityMb`，`residueMb=startMb-requiredMb`，`wholeUnits=startMb/capacityMb`，`returnedShells=wholeUnits` 仅 BUCKET/CELL；否则 `start=required`、`residue=0`、`wholeUnits=start/capacity`（整数商）、shell=0。`consumedMb=requiredMb`。`wholeUnits` 不表示非整单元罐可制造整容器，只按协议取商。
- 每流体 `remaining=confirmedStock` 逐行扣 `startMb`（同流体多行 sum 实际需求/实际 start，不重复、不超卖）；库存不足规则：
  - `available < required` → **`RTS-PLAN-007`** `missing_fluid`（即使 available 在单位容量以上但不够实际需求，也 007）。
  - `required <= available < start`：若 `available < capacityMb`（连一只整单元都凑不出）→ **`010`** `whole_unit_shortage`；否则（可凑出若干满单元但不够所需 whole start）→ **`007`** `missing_fluid`。示例：需求 600、1000 桶、库存 600→010；补至 1000→可用；1200 需求/2000 start、库存 1500（≥1000）→007。
  - 失败结果不扣库存/不记消耗/不报余量（纯函数不写外部）。
- 输入容量：全部 allocation 的 `startMb` 合计 `> fluidInCapMb` → **015** `input_capacity`。
- `residueMb` 只入 `drainResidueMb`，不入 `consumedMb`；`consumedMb` 为最坏备料口径 `requiredMb`，执行未耗由收据回账（本包不建收据/预留）。

### 2.2 副产/概率/排液

- `producedMb=mbPerBatch*batches`。整单元收集：BUCKET/CELL/ITEM_CONTAINER → `collected=floor(produced/capacity)*capacity`、`residue=produced-collected`、`wholeUnits=collected/capacity`；TANK/SUPER_TANK → `collected=produced`、residue=0、wholeUnits=produced/capacity 的整数商（不造壳）。`returnedShells` 只在 Allocation（输入开壳）；副产只记录 `wholeUnits`，无壳字段。
- `guaranteed=true` 的 collected 入 `guaranteedOutputsMb`；`guaranteed=false` 的 collected 入 `chancedOutputsMb`，永不进 guaranteed/下游投入；本包不推算概率，trusted flag 来自 P060。byproducts 保留 produced/collected/residue/guaranteed/wholeUnits。
- 任何输入 residue 与输出 residue 并集进 `drainResidueMb`（按 fluid 累加，永不计 consumed/output）；`fluidOutCapMb` 是本包唯一可用输出存储/排液预算：**`outputLoad = 所有输出 producedMb（必得+概率，含其 residue） + 所有输入 allocation residueMb`**，若 `outputLoad > fluidOutCapMb` → **015** `output_capacity`（diagnostic args `requiredMb/capacityMb/producedMb/inputResidueMb`）。不按仅必得算；不溢出/不四舍五入；失败清空所有输出/余量。
- 说明：当前 `FluidStageSpec` 没有独立 drain sink/回源容量字段，因此把 `fluidOutCapMb` 作为可用留存/排液容量；若输入/输出余量总计超过它则视为无合法去处 fail-closed。没有把倒掉/丢弃/余量当产出或下游可用；也没有执行排液/返壳动作（P068）。

### 2.3 双视图、Carrier/Tank 注解

- 两参数主入口 `plan(FluidStageSpec, Map<ResourceKey,Integer> confirmedStockMb)` 只读 confirmedStock；为了验证 carriers/tanks 形态另提供同一 `FluidPlanPass` 的公开重载：
  `plan(spec, stock, List<FluidCarrier>)`、`plan(spec, stock, List<FluidCarrier>, List<SuperTankState>)`（不改变 doc 指定二参入口；未改 P038 类型）。`FluidCarrier`/`SuperTankState` 永远只作注解，不作为第二数量源。
- 非空 carrier 列表：每 fluid 的 `ΣcontainedMb` 必须**精确等于** `confirmedStockMb` 对应量（缺少的 fluid=0，含 stock 里有多余/少给/多给）；不等→**015** `carrier_stock_mismatch`，失败无任何消耗/分配；UNKNOWN kind→**002** `unknown_carrier`；空桶/空单元 contained0 不贡献 mB，若因此库存不足正常 007。双视图重复计（如同一满桶两行）→总量 2000 vs 库存 1000 →015；不凭 count 再加量。
- 非空 tank 列表：`SuperTankState.isUnknown()`/UNKNOWN→**002** `unknown_super_tank`；同一 storageId+slot 两个不同 fluid→**002** `mixed_super_tank`；已知 tank 的 fluid `ΣamountMb > confirmedStockMb(fluid)`→**015** `tank_stock_mismatch`；tank 不额外加入库存，确认库存仍是唯一数量。Carrier/Tank 列表为空时不作形态校验（纯二参与无注解调用）。
- **接口缺口**：`FluidCarrier` 记录没有 slot/view-mode 字段，P059 不能凭它识别“同一 slot 重复”；本项目 P038 `FluidDualView.project(List<FluidEntity>,...)` 已按 slot 唯一校验（重复 slot 抛 `RTS-RES-010`），故 P059 测试同时直接验证 P038 双视图每槽一条/空桶不入 mB/重复同槽被拒；经 P059 的重复计数/数量不符用 aggregate →015。跨视图同槽账本锁仍属 P017/P038/P068，P059 不另造视图/单位/返壳数学；不读取世界/缓存。

### 2.4 显式共享流体与端口/flags

- `requiredPorts = spec.fluidPorts`（按 value 排序，全量返回调用方已给的流体端口）；只有 `fluidPorts ∩ sharedPorts` 非空才算 active shared（**不凭相邻/共墙/名称推断**；P058/P064 必须只把显式 `PortTopology.shared groups` 中端口写入 sharedPorts；本包输入只有集合，不读取 PortTopology/SharedPortGroup）。
- 共享 active 时收集本阶段 demands+outputs 的 distinct canonical fluid 键：>1 → **015** `shared_fluid_conflict`（先于分配；一次一仓一种 fluid；异种排队/排空为执行侧）；只一种（或0）→成功 flags 加 `StageFlag.SHARED_PORT`；有任意 fluid 行/端口则加 `StageFlag.FLUID`（否则不虚报）。
- 共享输入合并只计一次：本阶段同一共享端口只发一份物理投入，demands 同 fluid 两行各记实际 required（总量=真实合计，不因端口共享复制/翻倍）；`consumedMb` 每 fluid 只一条、按 canonical 合并。**跨订单/多 stage 的全局共享合并账本**（两单不同 stage 共享一输入）不在 P059 单 `FluidStageSpec` 签名可表达范围，归 P068/后续全局 planner；本包只提供 stage-local evidence，不建 claim/预留/收据、不串行共享能源或共享输出归属。
- 输出共享只在本阶段返回 `SHARED_PORT`/requiredPorts/容量证据；共享输出全员收齐、各口确认清空、`RELEASING` 等执行态归 P068；`drainResidueMb` 只是待排液计划量，未执行。

### 2.5 量子/错误码

- 正常流体 `batchQuantum=1`；显式 Q>1：对每个 demand/output 检查 `mbPerBatch % Q ==0`，且 demand `mbPerBatch <= fluidInCapMb`（槽容不相容）；不满足→**010** `quantum_incompatible`（args quantum/fluid/mbPerBatch，outputs 带 direction=output；input cap 带 fluidInCapMb），不返回任何部分结果。Q<=0/非整数在 `FluidStageSpec` 构造抛 IAE。Q=1 永不触发额外限制；Q>1 且全部整除/相容时本包允许继续（对 C04“流体 Q 固定1”的兼容性防御，P058/调用方应实际传1；如需一律拒绝 Q>1 请总控裁示）。
- UNKNOWN demand/output container→**002** `unknown_container`；输入不够/整单元不足→**010** `whole_unit_shortage` 或 **007** `missing_fluid`；`quantity_overflow`→**010**；`input_capacity`/`output_capacity`/`carrier_stock_mismatch`/`tank_stock_mismatch`/`shared_fluid_conflict`/`mixed_unit_stock`→**015**；`unknown_carrier`/`unknown_super_tank`/`mixed_super_tank`→**002**。C04 的 **005** 常量为合法码但当前纯输入无能力缺失面，不伪报005；未新增其他码。
- 构造校验（record/StageSpec）失败抛 IAE 且带稳定 `RTS-PLAN-*` 片段；方法非法 null 也 IAE 带002，不返回半初始化对象；无静态可变/时钟/随机/线程/IO/日志/Gson/MC/Forge/旧 `com.gtnhrts.*`（只引 C04/C02/P038 公开类型）。

## 3. 测试与验证

- 4 类各 5 `@Test`，共 **20**：
  - `FluidUnitStartTest`（5）：600×2 批/1000 整桶→start2000/consumed1200/residue800/wholeUnits2/shells2 且不记下游；TANK/SUPER_TANK 实际 mB、CELL/ITEM_CONTAINER 规则及 wholeUnits 商；需求600库存600→010 whole_unit_shortage 且补足1000可行 start1000/residue400/1壳；Q=1/2 相容与 Q2 不整除/容量不相容→010；乘溢出→010 quantity_overflow 与 Start 参数非法 IAE。覆盖 §7 #1/#4 与整单元公式。
  - `FluidDualViewPlanTest`（5）：P038 `FluidDualView` 对满 CELL 的 ITEM/FLUID 每物理槽各一条，空 BUCKET 只入 ITEM 视图不入 FLUID；同 slot 双 FluidEntity 被 P038 `RTS-RES-010` 拒；匹配 carrier 只计一次、重复满桶/短报→015 且空结果；空 carrier 不成流体（007）、UNKNOWN carrier→002；已知 SUPER_TANK 注解不加量、未知/混合/超库存→002/015，tank 注解不等于第二库存。覆盖 #2/#11 与 C02 #8/#9 规划侧。
  - `FluidByproductDrainTest`（5）：1200 整单元必得副产→collected1000+residue200/wholeUnits1，容量1199→015 全清空；TANK实际1200 collected1200 wholeUnits1 vs BUCKET chanced collected1000 residue200；概率5000bp（guaranteed=false）只入 chanced，不进 guaranteed；最坏容量 `必得300+概率200+输入余量400=900`，899→015、900可行；输入余量无存储→015 且不记 consumed/drain/输出。覆盖 #5/#6/#7/#10。
  - `FluidPlanningTest`（5）：库存1500对start2000→007 missing_fluid、不提前回账余量800、不报已得；显式 shared 端口一 fluid 可行/两 fluid→015 shared_fluid_conflict/不传 sharedPorts 不推断共享；同共享端口同流体两 draw 各计300总600一次物理合计（同端口不翻倍）；inputCap不足→015、ItemKey+FluidKey混库→015 不跨单位；UNKNOWN demand/output→002、构造非法 IAE；重复调用与 canonical Map/Allocation 顺序确定。覆盖 #3/#8/#9/#12。
- 实跑（ASCII 临时副本 + 同步 Gradle home；当前会话 temp，非字符串命令）：
  - 定向四类 `rtsPureTest --tests ...`：**20/20 PASSED，0 failed/error/skipped**（每类 5）。
  - 整树 `r2Check --init-script offline-mirrors` on `b0aee6ab`（已 rebase 并包含最终 Q/wholeUnits 修正）：**BUILD SUCCESSFUL in 2m16s**；`rtsPureTest` **1005 tests / 0 failed / 0 errors / 0 skipped**（235 套件；P059 20），`r2Test` **622/0/0/0**（141 套件），合计 **1627 PASSED / 0 FAILED**；P016 ArchUnit、语言配对、纯模块与源码规则全绿。`b0aee6ab` 基线为 985+622=1607；P059 新增20，无回归。开工基线 `61847e16` 上曾实测 1005+582=1587/0（早于最终Q/wholeUnits小修），最终以 rebase 后 **1627/0** 为准。
  - 编译 `compileRtsAutoCoreJava`：BUILD SUCCESSFUL。验证用过的 ASCII 路径/日志只属当前会话 temp，不提交。未实机/未打包/未递增版本；真实桶/单元/罐/超级缸/共享仓读取由 P038/P041/P042/P066/P067/P068 实机验证，本包不冒称实机。

## 4. Caveat / 未解决 / 给后继

1. **P059 二参入口与注解验证**：doc 唯一列出的 `plan(spec,stock)` 没有 carriers/tanks 参数；本包保留该二参入口并新增同类的 3/4 参数重载供 P064/测试传 `FluidCarrier`/`SuperTankState` 做形态校验。二参调用不做形态校验，不读世界；P057/P062 对 Observation=UNKNOWN 先报001/UNSUPPORTED，本包只处理已确认输入，不能把 UNKNOWN 当空。后继须把实际 carriers/tanks 走重载或在外部先按 P038 投影并仅传 confirmedStock。
2. **FluidCarrier 无 slot/view 身份**：P059 只能按 fluid 总量校验 double-count（重复/不符→015），不能独立验证“同物理槽”；同 slot 单条视图与重复槽拒绝由 P038 `FluidDualView.project` 提供（duplicate slot 抛 `RTS-RES-010`，测试直接覆盖）。如需 P059 返回 015 覆盖同槽，需 P038/P034 的 slot-bearing carrier 输入/共享契约变更（不私改 P038）；当前未改 API。对应 `NEED_SHARED_CHANGE(P059, P038/P034 slot-bearing carrier)`（仅若要求 P059 亲判同槽；现方案已用 P038 合同+015 aggregate）。
3. **跨订单/共享全局合并**：P059 只接收单个 `FluidStageSpec`，不能看到多 stage/多订单共享仓全局流；本包只保证 stage-local required/start 不因 shared 翻倍、给 flags/ports/capacity证据。#9 的两单合并跨阶段物理只记一次/同份不记给两台主要由 P068 全局共享账本/输出归属执行；本包不做 PortClaim/OutputOwner/预留/收据/RELEASING。后继 P064 需把各 FluidStageSpec 结果汇入计划并交给 P068 去重；若要求 P059 亲做跨 stage 合并，需扩展输入（不改本包现有类型为原则）。
4. **排液/回源去处模型**：`FluidStageSpec` 只有 `fluidOutCapMb`，无显式 drain sink/回源容量/容器空位列表。本包把 `fluidOutCapMb` 作为唯一可用输出/排液留存预算：worst load=`Σ全部输出 producedMb + Σ输入 residueMb`，超出→015 `output_capacity`；输入/输出 residue 均记 `drainResidueMb` 未计 consumed/产出/下游；不证明源端/接收箱真实有空位（P068 执行检查）。若 caller 有独立 drain 容量，应由其把可用预算传给 `fluidOutCapMb` 或后续增加契约字段；当前保守 fail-closed。另 TANK/SUPER_TANK 实际 mB 的 wholeUnits 按 doc 不变量取 floor(start/cap 或 collected/cap) 商，**不表示返壳**，shell 只在 BUCKET/CELL 且满只排空计。
5. **共享端口仅集合**：`FluidStageSpec.sharedPorts` 必须由 P058/P064 从显式 `PortTopology`/`SharedPortGroup` 生成；P059 不读取 topology/group、不推断相邻/共墙。`requiredPorts` 全量复制 `spec.fluidPorts`（调用方须只传本阶段实际 FLUID_IN/OUT 端口，否则 P059 无法按 direction 过滤）。共享流体仓异种在 stage-local 直接015；真实排队/排空/每口清空归 P068。共享能源不参与本包，不串行（P058/P068）。
6. **Q>1 兼容接受**：正常传1；Q>1 仅在 demand/output 全部 `mbPerBatch%Q==0` 且 demand `mbPerBatch<=fluidInCapMb` 时继续，否则010；这是防御性兼容而非实数模型，C04固定 Q=1 的调用者应传1。若总控要 Q>1 一律010，可单点收紧（测试已锁不合规拒绝）。
7. **错误码/诊断语言**：C04 005保持未产生（纯面没有能力/来源缺失输入）；未新增码；无 lang 文件因 §3 精确写集无语言路径，messageKey 为稳定前缀 `rts.automation.plan.fluid.diag.*` 但暂无 en/zh 文本（P016全绿；若需本地化需总控批准新增/复用语言片段）。
8. **不做的范围**：P059 不求解/替代分配、不算批数/槽位/工具/燃料（P057/P058/P060）、不排序/成本/哈希（P061）、不预算取消（P062）、不生成 ShortageProof（P063）、不建预留/收据/PortClaim（P068）、不读世界/UI/NBT/注册表/文件、无服务端/团队/执行/实机。概率副产 `guaranteed` 只消费 P060 已算好的 flag；5000bp 当现货信用归 P060；下游只可消费 guaranteedOutputsMb，chancedOutputsMb 不保证到账/不入下游投入（P057/P063/P064）。
9. **返回值/数量定义提示**：`guaranteedOutputsMb`/`chancedOutputsMb` 记 `collectedMb`（真正可交付量；未收集 residue 只进 `drainResidueMb`/`FluidByproduct.residueMb`），不是 `producedMb`；`drainResidueMb` 包含输入多余的整单元余量及输出未满单元余量，不是消耗/产出/下游可用。`FluidByproduct.wholeUnits` 仅表示 collected/unitMb 的商（TANK 可能非零），没有壳字段；返壳仅 `FluidAllocation.returnedShells` 对 BUCKET/CELL。后继勿把 drainResidue 当可用产出；容量按 worst produced+inputResidue 保守。
10. **P057/P058/P064接缝**：P057/P058 需把已解析每批流体需求/产出、batchQuantum、batches、fluidInCapMb/fluidOutCapMb、显式 fluidPorts/sharedPorts 装入 `FluidStageSpec` 调 `FluidPlanPass.plan`；P059 返回的 `allocations/byproducts` 可填 `PlanStage` 的 fluid 明细/consumed/guaranteed/chanced、requiredPorts/flags、drainResidue 证据；本包不直接修改 `PlanStage`，不创建/改写 `PlanEdge`/API；P064 负责结合 P057 计划与 P060/P062/P063/P068。`FluidStageSpec` 不读 P058 `BatchDecision` 直接对象，需要 P064/调用方投影（只消费公开结果，不重造批量/槽位/工具/端口/共享数学）。
