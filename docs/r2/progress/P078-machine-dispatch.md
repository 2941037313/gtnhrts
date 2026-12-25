# P078 · 动态站点选择与多机分派 — 交接

- 状态：**DONE_WITH_CAVEAT（待总控终审；纯逻辑，未实机/未打包）**。
- 分支/worktree：`pkg/P078-machine-dispatch` @ `.agents/worktrees/P078-machine-dispatch`；最终验证基线为本地/远端 `rewrite-v2@1eaa42c0`（含 P069/P068/P057/P054/P055/P142/P107 等；初始 worktree 建于 `b7189625`，交付前已 rebase 最新，无冲突，仍保留原 P078 写集）。
- 写集：`src/rtsAutoCore/java/com/gtnhrts/rts/autocore/production/dispatch/**` 9 生产；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/production/dispatch/**` 4 Java（1 fixture + 3 测试类，16 @Test）；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.dispatch.lang` 各 13 键；本交接。无 API/C04/C05/P068/P057/P054/P055/build/CI/旧码/他包修改。

## 1. 新增生产（9）

- `package-info.java` — pure dispatch boundary。
- `DispatchBudget.java` — `(maxCandidates,maxPortCombinations,maxAssignments)` 均 >0；`standard()=64/64/32`。
- `DispatchPolicy.java` — `(allowSubstituteStations,preferDistance,preferSpeed,maxParallel,protectSharedOutputs,budgets,allowUnverifiedStations,maxBatchesPerStation)`；1≤maxParallel≤32；默认 allowSub=true/preferDistance=true/preferSpeed=true/maxParallel=1/protectSharedOutputs=true/allowUnverified=false/maxBatchesPerStation=Integer.MAX_VALUE；allowUnverified仅允许 UNVERIFIED，UNKNOWN永不选。
- `StageRequirements.java` — 显式 `(machineGroup,recipeKind,minTier,minHeatK,cleanroom,circuit,requirePowered)`；`none()` 不约束 group/kind/tier/heat/cleanroom/circuit 但要求 powered（默认 fail-closed 不选无供电）；`hasCapabilityPredicate`。
- `DispatchRequest.java` — `(stage,stations:List<Station>,topology:PortTopology,claims:List<PortClaim>,policy,cancel,requirements,referencePos,tick,sharedGroups)` 不可变防御copy；另便捷构造 (stage,stations,topology,claims,policy,cancel) 与 (…,requirements,referencePos,tick)；cancel null→CancelToken.none；不读StationSnapshot（rtsAutoCore不得依赖rtsAutomation，调用方传snapshot.stations()）。
- `Assignment.java` — `(Station station,Set<PortId> ports,int batchCount,Optional<PlanDeviation> deviation,String reason)`；batch>0、非null、集合copy；reason `BOUND_STATION/PREFERRED/SUBSTITUTE/PARALLEL/ALTERNATE`。
- `NoAssignment.java` — `(waitingReason,diagnostics)`；允许 `WAIT_OCCUPIED|WAIT_PORT|NEED_REPLAN|BLOCKED|BUDGET|CANCELLED`；`replan()`=NEED_REPLAN/BLOCKED/BUDGET。
- `DispatchResult.java` — `(List<Assignment> assignments,String waitingReason,List<PlanDeviation> deviations,List<PlanDiagnostic> diagnostics)`；assigned时waitingReason空，否则必须合法NoAssignment原因；`noAssignment()`返回Optional<NoAssignment>。
- `SiteDispatcher.java` — `DispatchResult dispatch(DispatchRequest)`（唯一公共入口、无静态可变/无世界读写/无线程/无随机/无墙钟/无IO）。

## 2. 算法/行为

- 候选过滤：维度（referencePos存在时）→ 站点非active → structure/maintenance 必须YES（UNKNOWN fail-closed不选）→ powered → capability.evidence（UNKNOWN永不选；UNVERIFIED仅显式policy）→ StageRequirements（machineGroup匹配spec group或capability recipeGroups、recipeKind、minTier、minHeatK、cleanroom、circuit、powered）→ requiredPorts（PortRef必须存在且owners含候选station；非能源口不得已有claim/occupiedBy）。未知/未确认默认不选，不把未知当空气/空闲。
- 优先级：绑定/偏好 >（已过滤能力/空闲端口）> preferDistance时同维 Manhattan 距离 near-first > preferSpeed时 capability.tier 高-first（P054无独立速度字段，tier是确定性代理，非实测速度）> stationId升序稳定。preferred仅偏好；StageFlag.BOUND_STATION 或 allowSubstituteStations=false 仅允许偏好站；无可选时不硬选。
- 并行：最多 min(maxParallel,budget.maxAssignments,候选数,stage.batches)；逐候选按稳定顺序贪心，检查端口/shared group冲突后才选中；批次按选中机器数均匀整分（前 remainder 台多1批），每台≤maxBatchesPerStation；总批次必须全部分配；不修改PlanStage/材料/配方/批数，不改共享约束，不创建预约。
- 共享约束：`sharedGroups=SharedGroupRegistry` 可选；ENERGY 组按 capacity−active claims−selected uses 允许同端口并行（不占物料usedPorts）；OUTPUT_* 在protectSharedOutputs=true 时同组只允许一个owner/无active group claim；INPUT_* /SHARED_TANK 组容量减active/selected；所有非energy requiredPorts均做物理互斥 usedPorts（同一端口不被两个assignment占用）。未提供registry时仅从拓扑显式 SharedPortGroup.sharedOutputs/sharedEnergy 读取：输出组有active claim或已被选时阻塞，energy不按物理串行；绝不按相邻/共墙推断。
- 改派证据：preferredStation存在但被过滤/被替代时，Assignment.deviation=PlanDeviation(from=preferredId,to=chosenId,reasonCode=首选被拒原因 `UNAVAILABLE/OCCUPIED/CAPABILITY/PORT/UNKNOWN` 或 `OTHER`,tick=request.tick)，DispatchResult.deviations按选择顺序列出；多机时只有未选首选的首台为SUBSTITUTE，额外并行台reason=PARALLEL且deviation code OTHER（若首选未中，则各替代台沿用首选拒绝码）。无preferred不生成deviation；无assignment不生成deviation。
- 无候选：无stations→BLOCKED；有OCCUPIED→WAIT_OCCUPIED；仅PORT→WAIT_PORT；capability/structure/power/unknown等→NEED_REPLAN；有限bound/allowSub=false首选失败→根据拒绝码等待或NEED_REPLAN；多机/整批容量不足→NEED_REPLAN（预算不足归BUDGET）；共享组冲突后无选中→WAIT_PORT。所有最终无分配均有稳定 `PlanDiagnostic`：code=`RTS-PLAN-002`（既有C04形态），messageKey=`rts.automation.dispatch.diag.<reason小写>`，args仅stageIndex/reason，stageIndex=stage.index，nodeKey=stationId或stageId。
- 预算/取消：maxCandidates限制检查的候选数（按stationId排序保证确定性）；requiredPorts非空时每候选计一次port组合；超预算直接 `NoAssignment(BUDGET)`，不当作无候选/不返回部分assignment；cancelToken在入口、候选循环及选择循环/返回前检查，一旦取消返回 `CANCELLED`，无assignment/deviation/无状态写入。均不变更任何请求/快照/claims。
- 语言：en_US/zh_CN `automation.dispatch.lang` 各13键（`rts.automation.dispatch.diag.{unavailable,occupied,capability,port,bound,unknown,other,budget,cancelled,wait_occupied,wait_port,need_replan,blocked}`），UTF-8无BOM成对；P016语言守卫在整树验证。

## 3. 测试：4 个测试源文件，其中 3 测试类 / 16 @Test

- `Shared fixtures`：`DispatchFixtures.java`（合成 Station/MachineSpec/Capability/PortTopology/PlanStage/请求/策略；不访问世界/文件/真实MC）。
- `SiteDispatcherTest`（6）：preferred优先/距离/速度tier/同分stationId稳定与输入乱序不变；首选active→替换deviation OCCUPIED/tick；BOUND_STATION不替换、缺失/不可用NEED_REPLAN、合法BOUND_STATION reason、allowSubstitute=false；UNKNOWN永不选/UNVERIFIED默认拒除非显式允许；capability group/tier/heat/cleanroom/circuit/powered/structure/maintenance过滤；requiredPorts存在/owner/occupiedBy/active/released claim与station active（WAIT_OCCUPIED）。
- `DispatchParallelSharedTest`（5）：多机整批 5→(3,2)/(2,2,1)/单机5、maxBatchesPerStation不足NEED_REPLAN、原stage.batches不变；独立端口两台可并行、同物理端口重复候选不双占；显式INPUT_ITEM组容量扣active claims与满时WAIT_PORT；显式OUTPUT_ITEM组active group claim/拓扑显式共享输出组阻塞；ENERGY组容量并行/满容量WAIT_PORT、拓扑sharedEnergy不串行。
- `DispatchBudgetRecoveryTest`（5）：候选预算/端口组合预算均BUDGET无部分assignment/deviations；取消CANCELLED无副作用/列表不被改；空站BLOCKED/占用WAIT_OCCUPIED/capability NEED_REPLAN/端口WAIT_PORT且NoAssignment.replan标记正确；快照变化（首选站active、新端口claim）重新选择不缓存旧分配、旧结果immutable；防御copy与budget/policy/requirements/no-assignment校验。

## 4. 验证（最终运行结果）

- 独立 ASCII 镜像 `%TEMP%\r2-p078-dispatch`（同步完整 `src`/资源、离线共享 Gradle cache）：`compileRtsAutoCoreJava --offline --no-daemon` 初次 **BUILD SUCCESSFUL in 1m34s**；定向 `rtsPureTest --offline --tests "com.gtnhrts.rts.test.autocore.production.dispatch.*"` **BUILD SUCCESSFUL in 46s，3 测试类 / 16 tests / 0 fail / 0 err / 0 skip**（SiteDispatcherTest6、DispatchParallelSharedTest5、DispatchBudgetRecoveryTest5；DispatchFixtures为辅助不计测试类）。
- 最终 rebase 到本地/远端 `rewrite-v2@1eaa42c0` 后同步完整源运行 `r2Check --offline --no-daemon --console=plain` → **BUILD SUCCESSFUL in 4m12s，1987 PASSED / 0 FAILED**：`rtsPureTest` **263 类/1143**（本包 3类16；基线 1127）+ `r2Test` **190 类/844**（基线不变）；即基线1971/0 + 本包16 =1987/0；P016 ArchUnit/SourceRules/语言全绿（含 en_US/zh_CN automation.dispatch.lang 13键成对）。
- 只读静态：生产 9 文件仅 import JDK/API/C05/P068公开类型；无 MC/Forge/Gson/旧 `com.gtnhrts.*`实现/线程/IO/文件/网络/随机/墙钟/静态可变；测试纯 fixture、无世界/磁盘访问。未实机/未真实P054/P055/P057/P068/P073接线/未打包。

## 5. 契约缺口/偏离/未实机（披露）

1. **PlanStage无recipe的machineGroup/kind/tier/heat/cleanroom/circuit/power要求字段**：C04 PlanStage只有RecipeId/flags/requiredPorts/batches等；P078需要能力过滤，因此新增显式 `StageRequirements` 输入，由P057/P073/配方目录调用方填充；未提供时仅执行默认availability/powered/evidence过滤、不猜测能力约束（`StageRequirements.none()`）。这是C04/P057-P078消费侧契约缺口，建议后继/接线层传真实recipe要求；不是重定义C04类型。
2. **输入类型**：P078 §2文字写StationSnapshot，但实际 `StationSnapshot` 位于rtsAutomation，rtsAutoCore纯模块不得反向依赖；`DispatchRequest.stations`用 `List<Station>`（即snapshot.stations()的只读值）。`sharedGroups`为可选P068 registry字段用于真实容量/kind；不提供时仅消费拓扑显式shared groups，energy容量未知不强制串行。`referencePos`仅作距离/维度；tick仅写PlanDeviation。新增字段/构造均为P078内部纯API（非冻结C05），下游以实际签名为准。
3. **速度代理**：P054 Station/Capability无速度指标；preferSpeed用capability.tier降序作确定性代理，不代表实测tick速度。无referencePos时距离视为0/不做维度过滤；有referencePos时不同维站点按UNAVAILABLE过滤。
4. **Ports语义**：candidate必须由PortRef.owners显式拥有每次stage.requiredPorts全部端口（Station.ports不替代owner）；因此要求同一Stage的多台并行通常在requiredPorts为空（能量端口/独立端口配置）时发生，带同一非energy requiredPort的候选不重复并行占用；energy ports可并行至组容量。此保守口径符合不重复占物理端口，但不是完整P068+真实机器联调。
5. **无真实claim写入/世界/机器**：本包只返回建议，不调用P068 tryAcquire/不修改PortClaim/不创建reservation/不执行动作；P073/P068必须在执行前复核并claim。未实现C05 `MachineRunPort`适配（只读其实际类型确保兼容，P078公开入口DispatchResult非该接口）；真实P057装配/世界站点快照/多台/共墙/共享输入输出实体联调未实机，不伪称已测真实MC。
6. **protectSharedOutputs=false** 仅放开显式输出组的组级串行（物理同端口仍互斥）；默认true。`allowUnverifiedStations`需P073执行前复核，P078不代为复核。
7. 未改任何API/C04/C05/P068/P057/P054/P055/build/CI/旧码/他包/持久化；未实机/未网络/未打包；无独立reviewer，仅总控/豆沙流程。P016 ArchUnit/SourceRules/语言以整树验证为准。
