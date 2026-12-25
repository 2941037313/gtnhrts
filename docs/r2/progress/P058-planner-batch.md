# P058 · 计划批处理：量子/批数/槽位/工具耐久/分片与共享端口 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `0b0d3a20`**（最终稳定clean分支 `pkg/P058-planner-batch @ 4ba135c9`，基02a84cbd，提交 `947fa264` feat / `8e053176` test / `2d828299` fix typed015 / `4ba135c9` docs；2026-12-25 18:46 总控按稳定HEAD独立复核合入；最新含P035/P039/P086/P087/P062/P132等79包主线 fresh ASCII镜像实际 `compileRtsAutoCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 3m34s，**1567 PASSED/0 FAILED** = 纯测试985（既有964+P05821：BatchQuantum5/BatchSlotShard6/BatchToolRemainder3/SharedPortPlanning7；231纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test582（既有，P058无r2新增）；与党参旧基线964+570+21=1555一致无回归（r2差12为P035新增后合并）。diff相对02a84cbd 20路径全新增仅本包=autocore.plan.batch13生产（含package-info）+en/zh automation.plan.batch.lang各13键（同键集）+4纯测试21+交接，无修改/删除/API/build/P057/P055/旧源/他包。测试路径按P058§3精确为 `.../test/autocore/plan/{BatchQuantumTest,BatchSlotShardTest,BatchToolRemainderTest,SharedPortPlanningTest}.java` 合规非另行包目录。实现：BatchMath量子/进位、SlotLayout按每Ingredient物品/流体槽与mB、TOOL/CATALYST/CIRCUIT不进库存、ShardPlanner分片余数/站点偏好稳定、ToolDurabilityPlan工具耐久/副本缺失保守串行、BatchDiagnostics稳定排序去重中文双语，SharedPortPlanner显式共享/容量去重/同物料输入并行异种串行/owner/type/unknown filter/unknown port failclosed，SlotBatchPlanner实现P057 BatchPlanner并注入hooks实测。**总控a36/P005裁决已落实并复核**：① `NEED_SHARED_CHANGE(P058,P057)`：`SharedPortPlanner`/`SharedPortConstraint`/`constrainDetailed` 完整返回feasible=false/稳定reason/capacity/demand/typed diagnosticArgs；`SlotBatchPlanner`对共享冲突只走 `BatchDecision.rejected(shared.reason(), null, List.of(diagnostic))`（源码已核L188-189：code=null仅受P057 BATCH_CODES 002/005/010/016白名单限制，feasible=false/空shards/chains/requiredPorts/明确rejected不可提交）；`BatchDiagnostics.diagnostic(SHARED_PORT,... reason ...)` 保持 PlanDiagnostic code=`RTS-PLAN-015` 与typed参数resource/stageIndex/reason/groupId/portId/section/owner/members/capacity/demand；不造共享码/不借002等伪码/不静默成功，capacity/owner_mismatch/type_mismatch/unknown_filter测试精确断言typed上下文/015诊断/reject空结果；P057后继纳入015时一处分支可切真实code重验；② `NEED_SHARED_CHANGE(P058,P005/P054)`：MachineCapability无fluidOutCapMb；输入容量按min(spec.fluidInCapMb,capability.fluidInCapMb)，输出容量仅用目录MachineSpec.fluidOutCapMb()，不冒称live已核、有疑义failclosed、不改P005/P054，后继补capability字段重验；③其余接受披露：QuantumKind嵌套因写集无独立文件；概率-only no_yield需后继P057/P060契约；工具副本字段缺失保守BATCH_SEQUENCE/串行；能源按minTier档；perBatchConsumed列全部CONSUME候选键×count为需求超集非实际扣库存、实际消费由P057选键；maxSlotUnits物理槽数；未实机/未打包/无独立reviewer仅总控复核)
- 执行者：党参（dsh-rxy3v）
- 分支 / worktree：`pkg/P058-planner-batch` @ `.agents/worktrees/P058-planner-batch`，终验前已 rebase 到最新 `rewrite-v2@02a84cbd`（含 P039/P122/P062/P087、P057/P054/P055）
- 写集：仅新增本包 §3：`autocore.plan.batch` **13 生产文件**（含 package-info）+ `BatchQuantumTest/BatchSlotShardTest/BatchToolRemainderTest/SharedPortPlanningTest` 4 类 + `automation.plan.batch.lang` en/zh 各 13 键 + 本交接。未改 API/P057/P055/构建/旧源/他包。
- 提交：`feat(r2-plan-batch)` 生产+语言；`test(r2-plan-batch)` 4 类；docs 本交接（见分支 log）。

## 1. 已实现

### 1.1 量子、批数、进位与限额

- `BatchLimits`：`maxBatchesPerStage/maxShards/maxSlotUnits` 均 >0；`standard()=4096/32/1024`。
- `QuantumResolution`：`(valid,quantum,kind,reason)`；`QuantumKind` 按§3精确文件清单无独立文件，**嵌套为 `QuantumResolution.QuantumKind`**（EXPLICIT/DERIVED_FLUID/DERIVED_FIXED_SLOT/DERIVED_UNIT；非 CONSUME 为 valid q=0 reason not_consumed；invalid 给 `quantum_invalid`）。
- `BatchMath`：`batchesFor(need,yield,limits)`（正整数、long ceil 防溢、超限抛嵌套 `BatchLimitExceededException extends IAE`）、`carry(need,yield)` 返回最小批产生的余量 surplus、`resolveQuantum(...)`/`effectiveQuantum(Recipe,Ingredient)`、`shardDistribution(batches,shardCount)`（前余数片+1）、`toolUses(usesPerBatch,batches)`（long 检查/负数与溢出不半结果）。
- 量子规则：仅 CONSUME；显式 Q>0 须 Q<=count 且整除（P050 Ingredient ctor 已提前拒绝非法显式 Q，BatchMath 仍防御）；Q=0 时流体非空→1，MACHINE/SMELTERY 物品→count，其余→1。
- 批数：`yield` 只取 chanceBp==10000 的目标产出合计；`ceilDiv`、surplus；`yield<=0` 返回 `no_yield`/`RTS-PLAN-002`（概率目标不由本包伪造批次，交 P057/P060，见 caveat）；超 maxBatches→`limit_exceeded`/`RTS-PLAN-016`、零数值/空集合；`maxSlotUnits`（物理槽数合计）超限→`slot_limit_exceeded`/`RTS-PLAN-002`。

### 1.2 槽位、工具、分片

- `SlotUsage`（每批 item/fluid slots + fluid mB）与 `SlotFit`（fits ⇔ exceeded 空）。
- `SlotLayout.perBatch`：每个含物品备选的 Ingredient 计 1 物品输入槽（任意 use）；每个含流体备选的 Ingredient 计 1 流体输入槽且 mB+=count；每个 OutputSpec（必得/概率）分别计物品或流体输出槽、流体 mB+=count。`fit(recipe,station,batches)` 只校验 batches>0，不乘批数；容量取 `min(spec, capability)` 五维；**`fluidOutCap` 因 MachineCapability 无该字段，仅用 `spec.fluidOutCapMb()`（NEED_SHARED_CHANGE 见 §4）**；超限稳定键 `itemInSlots/itemOutSlots/fluidInSlots/fluidOutSlots/fluidInCapMb/fluidOutCapMb`；`SlotBatchPlanner` 只保留 fits 的站点并保持/优先 P057 preferred，无 fits→`slots_insufficient`/`RTS-PLAN-005`，不报缺料。
- `ToolDurabilityPlan`：嵌套 `ToolShardUses(shardIndex,toolUses)`；TOOL 键去重 canonical 排序；usesPerBatch=Σ TOOL.toolUsesPerBatch；totalUses=usesPerBatch*batches；perShard_i=shardBatches_i*usesPerBatch；`usageKnown=false` 当存在 TOOL 但 toolUsesPerBatch==0 或无物品备选；TOOL/CATALYST/CIRCUIT 不入 perBatchConsumed；不读库存/不判耐久/不生成替换阶段。
- `ShardPlan`：`shardCount=min(batches, distinct fitting stations, maxShards, max(1, remainingStageBudget))`；`distribution` 用 `BatchMath.shardDistribution`；`ShardPlan.of(shards,chains)` 校验连续索引、每片>0、和=batch、余数=sum%count、每片数量严格 q+(i<r?1:0)、同一对片只一条链；chains 稳定排序。站点按 preferred（若 fit）优先，然后 P057 eligibleStations 去重保序；不改请求输入。
- `SlotBatchPlanner implements P057 BatchPlanner`：无状态、可重入；输出 P057 `BatchDecision`/`BatchShard`/`BatchChain`；`tools/toolUsesPerBatch/totalToolUses`、flags（FLUID/RECYCLE/SHARED_PORT）、requiredPorts、shards、chains、diagnostics；`perBatchConsumed` 列出每个 CONSUME 的所有候选键×count（供 P059/P060 最坏口径，P057 选择后不把它当实际消耗）；`guaranteedPerBatch/chancedPerBatch` 分别汇总。可行时 `slotFit=true` 且 `yieldPerBatch>0`；不可行时全数值0/空集。

### 1.3 共享端口/能源（显式拓扑）

- `BatchDiagnostics`：消息键前缀 `rts.automation.plan.batch.diag.`，只产生 `RTS-PLAN-002/005/010/015/016`；稳定排序/去重，args 仅 String/Integer/Boolean；双语文 13 键全配对。
- `SharedPortConstraint(feasible,requiredPorts,chains,capacity,demand,reason)` 与 `SharedPortPlanner.constrain(request,recipe,batches,shards)`：
  - 只读显式 `PortTopology.groups/ports`；不推断相邻/共墙；同端口多成员只计一次容量；hex/explicit owner 必须等于 members；kind 必须匹配 sharedInputs(ITEM_IN/FLUID_IN)、sharedOutputs(ITEM_OUT/FLUID_OUT)、sharedEnergy(ENERGY)；未知端口 owner 不符重复端口/重复组/同一端口跨分区/跨组→对应 reason `unknown_port/owner_mismatch/type_mismatch/port_conflict`；流体端口 filter null/blank→`unknown_filter`；配方所需流体名不被相关流体端口 filter 覆盖→`filter_conflict`（同组不同流体端口可有各自匹配 filter，供异种流体串行）。
  - `requiredPorts` 仅取组内实际选站（shard preferredStation）成员、并按配方 input/output/fuel/energy 需求选对应端口，去重排序；无选中站点成员的组不参与容量/链。
  - 能量：`energyPerBatch=MachineTierTable.euPerTick(min(9,max(0,recipe.conditions.minTier)))`（minTier 0→0）；每组 `demand=energyPerBatch×该组选中分片数`，`capacity=去重 ENERGY 端口 capacity 和`；共享能源不加链。
  - 输入/输出容量：ITEM_IN 需求=CONSUME 物品 count 合计（含 FuelSpec.minUnitsPerBatch 物品）；FLUID_IN 类似；ITEM_OUT 所有物品 OutputSpec count；FLUID_OUT 所有流体 OutputSpec count；均乘该组选中分片数。共享输出 required→按组内分片升序加 `SHARED_PORT` 相邻链；共享输入资源 distinct canonical 数>1→同样加 `SHARED_PORT` 链；同物料单输入不加链可并行合并；多余无关类别不产生约束。容量不足→`capacity`。
  - `capacity/demand` 返回被检查约束里负载最高的一项（交叉相乘比较，不用浮点）；多个组/类别不同单位不混加；无容量约束时为0。

### 1.4 串并行合并

- 共享输出/异种输入/共享能源策略见上；**工具**：P057 BatchRequest 未提供工具副本数/可用性，P058 对任何含 TOOL 且 shardCount>1 的路线保守为按片序追加 `BatchChain(i-1→i, sharedPort=false)`（BATCH_SEQUENCE）；无 TOOL 且无共享冲突→无链并行。共享链与工具链同对只保留一条，sharedPort=true 优先；chains 稳定排序。
- 不建 PortClaim/OutputOwner/预留/收据；共享输出归属释放归 P068；动态换站归 P078。

## 2. 测试（4 类 21）

- `BatchQuantumTest`（5）：显式/机器/匠魂/流体/工作台量子推导、非消费忽略、非法量子返回值/P050 前置拒绝；`need5 yield4→2 批 surplus3`、`need4→1/0`、`need1→1/3`、long 超限与 carry 溢出；yield0→no_yield/002 空决策；maxBatches5000→limit_exceeded/016；maxSlotUnits2/3槽→slot_limit_exceeded/002；重复决定逐字段相等；忽略 TOOL。
- `BatchSlotShardTest`（6）：10 输入>9 槽→slots_insufficient/005；IC2 单槽 count2 一槽通过；3 流体槽/1800mB 对 2槽/1000mB 与3槽/1000mB 的分别超限；spec/capability min（spec9/cap3→cap3）；必得+概率物品/流体输出占槽且 fluidOutCap 超限；2站5批→3+2、4站10批→3,3,2,2、5站2批→1+1、单站全集、单批；maxShards2/阶段预算2限制；坏站被槽过滤跳过、preferred/输入顺序稳定、重复相等、ShardPlan 余数与 q/r 校验；P057 hooks 注入 SlotBatchPlanner 跑完 Goal3→READY/stage batches3。
- `BatchToolRemainderTest`（3）：双工具各3次/批、5批2站→usesPerBatch6/total30/shard uses18,12/tools canonical 去重/RESERVE 不入 consumed/工具串行 BATCH_SEQUENCE；零耐久 tool 标记 usageKnown=false、不溢出不抛；7批3站→3,2,2、rem1、阶段预算2→4,3、maxShards1→单片7、重复相等、非法分片/工具使用溢出拒绝。
- `SharedPortPlanningTest`（7）：仅相邻无组→无共享可并行；共享输出→requiredPorts+SHARED_PORT链+容量8仅计一次（2成员不乘16）与容量1/需求2→capacity/015诊断；同物料共享输入不串行、异种物料串行；共享能源 demand64/cap64通过不串行、cap63失败；共享水输入 filter 匹配通过、水+熔岩异种 filter 端口+异种输入串行 chain、需求水但 filter lava→filter_conflict；owner_mismatch/type_mismatch(输入区放输出/能源)/unknown_port/port_conflict(同端口跨分区、重复组)/unknown_filter 全部 fail-closed；重复调用确定性；**typed conflict 上下文**：capacity/owner_mismatch/type_mismatch/unknown_filter 经 SlotBatchPlanner 都 reject（feasible=false、code=null、空shards/chains/requiredPorts、rejectReason稳定），diagnostic 精确 code=015 + resource/stageIndex/reason/groupId/portId/section/owner/members/capacity/demand 字段保留。

## 3. 实际验证

- ASCII 临时副本（当前会话 temp，Gradle home 同步依赖缓存；非 ASCII 根 worker 限制见 P057 先例）：
  - `compileRtsAutoCoreJava`：BUILD SUCCESSFUL。
  - 4 类定向 `rtsPureTest --tests ...`：**21/21 PASSED，0 failed/error/skipped**。
  - 整树 `r2Check --offline` 首次用于预热 MC/applyJST，然后 `--init-script offline-mirrors` 在线完成；rebase 到 `02a84cbd` 后（含 typed conflict 修复）完整重跑 `r2Check`：**BUILD SUCCESSFUL in 3m31s**；`rtsPureTest` **985 tests / 0 failed / 0 errors / 0 skipped**（231 套件；P058 21），`r2Test` **570/0/0/0**（130 套件），合计 **1555 PASSED / 0 FAILED**；P016 ArchUnit/纯模块/语言/源码规则全绿。
  - rebase 后基线 `02a84cbd` 自带 964+570=1534，P058 新增 21，无回归；早期 `bd13e245` 上曾跑 897+540=1437、`0e0d7375` 上 929+563=1492 全绿，最终数字以 rebase 后 1555 为准。
- 未实机、未打包、不递增版本、不修改主工作区/其他 worktree/P057。

## 4. Caveat / NEED_SHARED_CHANGE / 未解决

1. **NEED_SHARED_CHANGE(P058, P057): 共享端口冲突 `RTS-PLAN-015` 无法进入 P057 `BatchDecision.code`**。P057 `BatchDecision` compact ctor 的 `BATCH_CODES` 仅含 002/005/010/016；构造 code=015 的决策会 IAE。本包不私改 P057/API，按总控裁决采用保守降级：`SharedPortPlanner/SharedPortConstraint`/包级 `constrainDetailed` 完整返回 `feasible=false`、稳定 reason（capacity/owner_mismatch/...）、capacity/demand 及 typed 上下文（resource/stageIndex/reason/groupId/portId/section/owner/members）；`SlotBatchPlanner` 的不可行分支**明确走 `BatchDecision.rejected`（feasible=false，绝不可能作为可提交批）**、`rejectReason=shared.reason()`、`decision.code=null`（P057 ctor 允许），并把全部 typed 上下文写入 `diagnostics` 的 `PlanDiagnostic(code=RTS-PLAN-015,messageKey=rts.automation.plan.batch.diag.<reason>)`；P057 NeedResolver 会透传 diagnostics，但若 P063 直接取 BatchDecision.code 会拿不到015，需后继/总控为 P057 owner 兼容修复白名单加 015 或适配 diagnostics（当前下游必须同时查 rejectReason/diagnostics，不能把空 code 当成功）。不得用 002/005/010/016 冒充。其余 reject code 002/005/010/016 均实际进入 `BatchDecision.code`。
2. **NEED_SHARED_CHANGE(P058, P005/P054): `MachineCapability` 无 `fluidOutCapMb()`**。P058 说明要求 fluidOutCap 取 `min(spec,capability)`，实际 C04/P005 记录仅有 `fluidInCapMb`；本包不改 API：输入容量仍 `min(spec.fluidInCapMb,capability.fluidInCapMb)`，输出容量退化为目录 `MachineSpec.fluidOutCapMb()`（live 输出容量未核；有疑义时 fail-closed 需依赖 spec 的真实值）。测试 disclosure 已注明。
3. **概率目标**：`SlotBatchPlanner` 对任何 `guaranteed target yield==0` 返回 `no_yield`/`RTS-PLAN-002`；P058 拒绝伪造“无产出的批”。P057 默认 `CoreBatchPlanner` 可在 `allowChancedTarget` 下支持概率-only，但 P057 `BatchRequest` 无 `probabilisticOnly` 标志，本包不能区分“P057/P060 概率最坏规划请求”与普通无产出。P060/P064 需要适配（例如在外部以最坏输出请求或在 P057 增加明确模式字段——本包不改契约）；概率 extras/最坏备料不归本包。
4. **`QuantumKind` 嵌套**：§3 精确文件清单无 QuantumKind.java，为不改写集，类型为 `QuantumResolution.QuantumKind`；如总控要求顶层 FQCN，需批准新增文件/改清单。显式非法 Q 在 P050 Ingredient ctor 已先抛 IAE（Q不整除/超 count），本包 `BatchMath.resolveQuantum` 仍对直接输入防御返回 invalid/quantum_invalid，但正常合法 Ingredient 不会到达该分支；`SlotBatchPlanner` 检查所有 CONSUME 的 QuantumResolution。
5. **工具副本**：P057 BatchRequest 无工具副本/可用性字段；本包多片且含 TOOL 一律保守 BATCH_SEQUENCE（不假设并行）；P060 若要放宽并行需扩展 seam；本包不扣库存/不判工具耐久/不生成替换阶段。
6. **P057 顺序接缝**：P058 §6 形态假设 eligibleStations[0]=preferred；实际 P057 `NeedResolver` 将 preferredStation 单独传入且 eligibleStations 保持请求顺序。本包 `SlotBatchPlanner` 将 fits 的 preferred 放首位再按 eligible 去重保序；不重排/修改调用方列表。P057 `CoreBatchPlanner.effectiveQuantum`（LCM 逻辑）与 P058 的每 Ingredient Q 校验是各自默认，P058 不修改 P057；接入 P058 后 P057 SlotAllocator 仍用它自己的 Q 做分配，批量 Q 分配语义最终由 P064 集成复核。
7. **共享容量/能源公式是计划近似**：`energyPerBatch` 以 recipe.conditions.minTier 对应 `MachineTierTable.euPerTick` 推导（C04 无 EU/t 字段、无燃料/超频字段）；共享需求按组内选中分片数乘每批需求（不是总 batches 串行总和）；`capacity/demand` 返回最高负载约束而非所有类别总和；未核实际端口占用/共墙/InventoryOwner；执行侧 P055/P068/P078 实机为准。`fluidFilter` 采用 FluidKey.fluidName 精确匹配（不猜别名/本地化）；不同流体端口可有不同 filter；未实现流体仓排空/合并投料执行。
8. **perBatchConsumed** 列全部 CONSUME 候选键×count（对替代槽是需求超集，不是实际扣库存；实际消费由 P057 选键）。`TOOL/CATALYST/CIRCUIT` 不列入。`SlotLayout.perBatch` 对跨物品/流体备选的同一 Ingredient 两者都计槽/mB（保守），可能比真实择一更严格。`SlotLayout` 的 fluidOutCap 只用 spec（见 #2）；`SlotLayout` 不把 fuel 计入槽位（fuel 端口需求在 SharedPortPlanner 另算）。
9. **maxSlotUnits 语义** 实现为 four physical input/output slot counts 之和（不含 mB）；超限 reason `slot_limit_exceeded` code `RTS-PLAN-002`。如总控要含 mB 或要016，请裁决。
10. **多片阶段语义**：P058 输出 `shards` 与 chains；P057 当前只会把一个路线落一个 PlanStage（并把 chains 当同 stage 自环边，已在 P057 交接披露），真正并行多stage/分片执行需 P064/P068/P078；本包仅做纯算术与约束，不建 claim/预留/收据，不执行/未实机。`remainingStageBudget` 实际用 P057 传入值 `max(1, budget)` 限制分片数；若预算≤0，本包仍至少1片，阶段数由 P057 guard 限制。

## 5. 给后继

- 入口：`new SlotBatchPlanner()` / `new SlotBatchPlanner(BatchLimits)` 实现 P057 `BatchPlanner.decide(BatchRequest)`；`BatchMath.batchesFor/carry/effectiveQuantum/resolveQuantum/shardDistribution/toolUses`；`SlotLayout.perBatch/fit`；`ToolDurabilityPlan.plan`；`SharedPortPlanner.constrain`（public）/`constrainDetailed`（包级 typed 上下文，供 SlotBatchPlanner）；`BatchDiagnostics`。
- P064/P059/P060 注入 P058：`BatchDecision.shards/chains/requiredPorts/flags/tools/toolUsesPerBatch/totalToolUses/perBatchConsumed/guaranteedPerBatch/chancedPerBatch` 已稳定；P057 的 `NeedResolver` 只消费其中 batches/yield/surplus/slotFit/chains/ports/flags/perBatchConsumed?（P057实际把 BatchDecision.chains 自环化、perBatchConsumed 不用于分配），后继集成按 P057/P064 适配。
- P068/P078：`SharedPortConstraint.reason` 保留 `owner_mismatch/type_mismatch/unknown_port/unknown_filter/filter_conflict/port_conflict/capacity`；`requiredPorts` 为实际约束端口，`chains` 仅规划建议，无 PortClaim；真实共享输入合并/输出归属/能源容量由 P068/P078 + P055/P068 执行侧实现。
- P063：reject `quantum_invalid`→010、`slots_insufficient`→005、`limit_exceeded`→016、`slot_limit_exceeded`→002、`no_yield`→002、共享 reason→015（注意 P057 code gap，见 #1），诊断 args 只有整数/稳定键；不产生 ShortageProof。
