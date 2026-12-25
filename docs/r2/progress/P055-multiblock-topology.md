# P055 · 多方块结构、共享端口与能源/流体端口拓扑 — 交接

- 状态：**DONE_WITH_CAVEAT · PARTIAL_WORLD_SCAN · 已合入本地 `rewrite-v2` @ `9a25dc7`**（最终clean分支 `pkg/P055-multiblock-topology @ 466f9b3`，基1cc0857，提交 `dc1226d` feat / `68d3ece` test / `da80229` docs/`466f9b3` docs；2026-12-25 13:19 总控复核合入；最新含P093/P083/P076/P080/P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 2m31s，**1285 PASSED/0 FAILED** = 纯测试815（既有803+P05512：TopologyRulesTest12；190纯套件bad0，P016 ArchUnit/语言14键/源规则全绿）+ r2Test470（既有462+P0558：TopologyScannerTest8；全部bad0）；与桃酥旧基线803+443+20=1266一致无回归。diff相对1cc0857 15路径=autocore.machine.topology6生产+automation.machine.topology3生产+en/zh automation.machine.topology.lang各14键+纯测1+r2Test1+docs2，无API/build/旧源/P054/P038修改无额外fake。实现：复用C04 api.machine PortRef/SharedPortGroup/PortTopology不重定义；TopologyRules显式共享/重复port/group/invalidCapacity/unknownOwners/kindConflict/ownershipMismatch/missingGroupPort/duplicateSharedPort整组端口quarantine；totalPhysicalCapacity每物理端口一次不乘机器数；capacityForOwner各一次；sharedGroupCapacity显式组一次，energy/maint不进material；explicitSharedPorts无组为空不按邻接共墙猜；TopologySnapshot complete/planSafe/revision旧对象不变；TopologyScanner通用只读Source seam预算maxPorts→留前缀partial不空、取消/不完整/UNKNOWN保留ports、抛异常转UNKNOWN sourceUnavailable不泄raw；revision仅worldRev/内容/complete变化+1；诊断稳定token无坐标。**总控接受DONE_WITH_CAVEAT/PARTIAL_WORLD_SCAN但不冒称真实世界扫描已完成**：纯规则/容量/共享一次/冲突未知/修订+通用Source scanner预算取消/双语诊断与fake tests已完成（契约明确fake端口/预算/实机未标注）；**未新增P054/世界/GT具体Source适配**，仅显式只读Source注入seam，真实共墙共舱/玩家产线绑定读取/P054桥接/P147实机未做/未实机；无加载/点击/预留/收据/调度；共享输出数量归属P067/P068后继，拓扑只显式标与一次物理容量；未打包/无独立reviewer仅总控复核)
- 分支/worktree：`pkg/P055-multiblock-topology` @ `.agents/worktrees/P055-multiblock-topology`
- 合法基线：**`rewrite-v2@1cc0857`**（含P038合入4110e68、P034/P054/P038/P047/P121/P120等最新主线）
- 提交：`dc1226d feat(r2-topology): add explicit port topology rules, capacity accounting and scanner`（6纯+3automation=9生产 +2lang =11文件）；`68d3ece test(r2-topology): cover shared-once capacity, conflicts, budgets and revision invalidation`（1纯测类12 +1 r2Test类8 =2文件）；docs本交接/README。
- 写集严格§3新增：`src/rtsAutoCore/java/com/gtnhrts/rts/autocore/machine/topology/` **6**（package-info/TopologyCodes/TopologyIssue/TopologyValidation/TopologyRules/TopologySnapshot）；`src/rtsAutomation/java/com/gtnhrts/rts/automation/machine/topology/` **3**（package-info/TopologyScanner/TopologyDiagnostics）；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/machine/topology/TopologyRulesTest.java` **1**；`src/test/java/com/gtnhrts/rts/automation/machine/topology/TopologyScannerTest.java` **1**；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.machine.topology.lang` **2**。**未修改/重定义C04 api.machine**（PortId/PortKind/PortRef/SharedPortGroup/PortTopology已存在，本包复用）；无build/API/P054/P038/P031/旧码/其它包资源修改，无额外fake文件。
- 最后更新：2026-12-25 13:04（Asia/Hong_Kong）

## 纯 `autocore.machine.topology`

- **复用C04冻结值**：`PortRef(id,pos,kind,capacity,owners,linked,occupiedBy,fluidFilter)`、`SharedPortGroup(groupId,members,sharedInputs,sharedOutputs,sharedEnergy)`、`PortTopology(topologyId,revision,ports,attachments,groups,Observation)`。本包只新增规则/验证/派生容量/不可变快照，不新增第二套Port/Shared类型。
- `TopologyCodes`复用既有码：UNKNOWN=RTS-RES-003，CONFLICT=005，DUPLICATE=010，INVALID=015，PARTIAL=RTS-INT-007；message key=`rts.automation.machine.topology.<detail>`。`TopologyIssue(code,portId,groupId,detail)`稳定token；code限RTS-(RES|INT|MOD)-NNN、detail `[A-Za-z][A-Za-z0-9_.-]{0,63}`、portId/groupId可null但非空白，无坐标/内容/异常文本；`messageKey()`映射。
- `TopologyValidation(issues,quarantinedPorts,quarantinedGroups)`全不可变、issues固定code→portId→groupId→detail排序；`valid()`仅无issues；`eligible(PortId)`/`groupEligible(groupId)`默认规划门。**隔离端口/组仍保留在拓扑里可见，作为UNKNOWN不进入默认规划**。
- **TopologyRules.validate(PortTopology)**纯；不读世界/容器、不按邻居/共墙/同block生成共享：
  - 重复port.id→`duplicatePort`(010)，该id全部重复项quarantine；capacity==0→`invalidCapacity`(015) quarantine；owners空→`unknownOwners`(003) quarantine，不推断owner/sharing。linked仅是外部引用，不自动变成shared。
  - 重复group.groupId→`duplicateGroup`(010) quarantine该id；members空→`groupWithoutMembers`(015/003语义用INVALID) quarantine。
  - 每个显式group的输入只允许ITEM_IN/FLUID_IN，输出只允许ITEM_OUT/FLUID_OUT，energy只允许ENERGY；错类→`kindConflict`(005)。missing引用→`missingGroupPort`(003)。共享组的成员须与物理port.owners集合一致，否则`ownershipMismatch`(005)。同一物理端口跨类别/跨组重复声明→`duplicateSharedPort`(010)。**任一冲突group整组隔离，不部分规划；其引用端口一并quarantine**（已测输出类wire的合法端口在坏组内也不得默认规划）。
  - 重复/坏数据返回诊断不崩；非法模型数据不产半对象（TopologyIssue坏token/IAE、null topology IAE）。
- **容量只按物理端口一次**：`Capacity(long itemInSlots,itemOutSlots,fluidInMb,fluidOutMb,energy,maintenance)`仅非负、`zero()/materialTotal()`（materialTotal只加item+fluid，不含energy/maint，防混单位）。
  - `totalPhysicalCapacity(topology[,validation])`：所有eligible非零端口各计一次，无论owners数量/共享组数量/成员数，**永不乘机器数**；共享同一仓128即128不是256。
  - `capacityForOwner(topology,owner)`：只对owners含该station的eligible端口各计一次（每个控制器看到真实自己的可访问物理容量）；跨owner总和求全局必须用totalPhysicalCapacity去重，不能把两台capacityForOwner相加。
  - `sharedGroupCapacity(topology,groupId)`：仅显式且eligible组，inputs∪outputs∪energy distinct端口各计一次；无效/缺失组返回zero；能源只进energy桶，不参与materialTotal/共享输入物料合并；item/fluid/energy/maint独立字段不混单位。
  - `explicitSharedPorts(topology,validation)`只返回eligible显式组成员端口；无显式组或仅有相同owner/相邻坐标永返回空。`planEligible(topology,portId)`仅eligible且存在；**拓扑的planEligible只表示物理容量可被消费一次，不决定共享输出数量归属或共享调度**。共享输出/P068占用的归属与串行由后继明确，不从相邻/数量猜；occupiedBy是P068只读快照，本包不写入。
- `TopologySnapshot(topology,worldRevision,observedAtTick,issues,complete)`不可变、issues排序去重；`topologyId()/revision()/validation()`；`planSafe()`=complete且issues无UNKNOWN/CONFLICT/INVALID/PARTIAL且TopologyRules.validate(topo).valid；有duplicate问题但validation仍invalid不会safe。拓扑/绑定/世界修订变化由scanner换新snapshot/revision，旧不可变对象不修改；P062/P064可凭revision变化失效旧计划。

## Automation `automation.machine.topology`（通用只读seam，无实际MC/GT世界读取）

- `TopologyScanner(String topologyId, Source source)`；`Source.read(worldRevision,tick)->SourceResult(PortTopology topology,List<TopologyIssue> issues,boolean complete,boolean cancelled)`显式证据由调用方提供（可接P054 StationSnapshot/控制器端口扫描/玩家绑定/产线绑定的既有只读结果）。**本包没有新增P054/Minecraft/GT具体Source实现，也不直接访问世界/容器/强制加载**：不是冒称完成真实世界扫描，见下“范围缺口”。
- `scan(worldRevision,tick,maxPorts)` synchronized只读source（非null输入校验，无IO/线程/时钟）：
  - source抛Runtime/返回null/null topology→不崩，生成同一topologyId空ports/attachments/groups、Observation(world tick,worldRevision,"topology.scanner",UNKNOWN)、issues含`sourceUnavailable`(003)及`observationUnknown`；**表示unknown不是确认无端口/无机器**，complete=false。
  - 正常SourceResult保留原ports/attachments/groups与额外issues；对raw及stamped都调用TopologyRules.validate，问题带port/group稳定token。complete=false且非cancelled→`partialCoverage`(INT-007)；cancelled=true→保留已提供部分ports但complete=false、`cancelled`；Observation UNKNOWN→`observationUnknown`且complete=false。
  - 预算`maxPorts>0`：raw.ports超过预算→只保留前缀（按原顺序去重id）、attachments只保留kept端口、groups仅保留引用全在kept内的组；完整原raw已先诊断；加`truncated`(INT-007) complete=false；部分端口仍可见，**不把超预算当无端口/无机器**。预算内complete true仅当source完整、未取消、未截断、observation非UNKNOWN、validation无问题。
  - **修订**：scanner拥有topologyId与revision，忽略source自报revision。初次成功/失败scan→revision1；仅当世界revision变化、ports/attachments/groups内容变化、或complete状态变化→revision+1；同worldRevision/相同内容仅tick变化→revision不变但observedAt更新。新snapshot替换`latest()`；旧snapshot/revision保持不变（过期计划应比较revision重算）。`latest()` Optional、`revision()`。
- `TopologyDiagnostics(DiagnosticSink)`：`emit(TopologySnapshot)`逐issue发稳定DiagnosticEvent，module=`automation.machine.topology`、code/messageKey=`rts.automation.machine.topology.<detail>`、fields只有detail/port_id/group_id/topology_revision/topology_complete；ids清洗`[A-Za-z0-9_.:-]`≤80截断，无坐标/规则内容/异常原文；sink异常吞不影响scan。
- **语言**：`en_US/automation.machine.topology.lang` 1433 bytes/14键、`zh_CN`1333 bytes/14键，UTF-8无BOM同键：`rts.automation.machine.topology.{duplicatePort,invalidCapacity,unknownOwners,duplicateGroup,groupWithoutMembers,missingGroupPort,kindConflict,ownershipMismatch,duplicateSharedPort,sourceUnavailable,truncated,cancelled,partialCoverage,observationUnknown}`；只此包片段，无其它资源修改。

## 测试与实跑证据（最终ASCII `%TEMP%\gtnhrts-r2-p055-final`，git archive HEAD = 1cc0857+本包commits）

- **纯 `TopologyRulesTest` 12 @Test全绿**：相邻/共墙独立不共享各自容量；同物理仓两controller显式组只128一次（组/owner/total都一次不乘2）；相同owners无组仍不共享/缺组zero；共享输入/输出/fluid/energy单位独立且energy不进materialTotal；共享输出/energy只grouped不猜数量；maint/energy独立桶；错共享类别kindConflict整组/端口隔离默认规划zero；ownershipMismatch/missingGroupPort/groupWithoutMembers均诊断隔离；重复port/invalidCapacity/unknownOwners整id quarantine总容量0；重复group与重复shared port quarantine不双计；TopologySnapshot complete/planSafe/revision旧对象；注入坏issue token/null输入/不可变失败无半对象。
- **r2Test `TopologyScannerTest` 8 @Test全绿（纯fake Source，不启动MC/GT）**：完整scan stamp scanner id/rev1忽略source99/内容稳定/纯tick变化不涨rev；世界revision或显式绑定变化→rev递增旧snapshot不变；预算maxPorts1→保留前缀端口/完整组可见/completefalse truncated、重扫同内容rev稳定、扩预算完整rev增；取消/不完整→保留部分端口+PARTIAL取消/partialCoverage不空；source抛Runtime含raw秘密/返回null→UNKNOWN空未知+sourceUnavailable，重复同失败不churn，字符串不泄raw；UNKNOWN observation保留ports但unsafe，之后OBSERVED同内容complete变化→rev+1；validation+source conflict issues排序去重/诊断字段只有detail/id/rev/complete无坐标或raw；非法scan参数/blank topology/null source/null diagnostic sink拒绝不修改latest。
- **实跑**：
  - `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.machine.topology.*" --no-daemon --console=plain` → BUILD SUCCESSFUL；TopologyRulesTest **12/0/0/0**。
  - `gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.machine.topology.*" --no-daemon --console=plain` → BUILD SUCCESSFUL；TopologyScannerTest **8/0/0/0**。
  - 最新1cc0857+本包commits归档镜像 **`r2Check --rerun-tasks --no-daemon --console=plain` → BUILD SUCCESSFUL in 5m12s**；全部compileRts*/compileJava/compileTestJava/rtsPureTest实际重跑；`rtsPureTest` **190 classes/815 tests/0fail,error,skip**（基线803+P05512）；`r2Test` **100 classes/451 tests/0fail,error,skip**（基线443+P0558）；合计 **1266 PASSED/0 FAILED**；P016 ArchUnit/语言/Source及P038/P034/P047等既有回归全绿。
- 静态：6纯仅api.machine/api.world/java零MC/Forge/旧码/IO/clock/random/static mutable；automation3仅api.machine/api.world/diag/autocore+JDK，无MC/Forge/GT依赖；无资源/lang额外；无点击/开窗/加载/写机器/容器读取/线程/磁盘。语言en/zh各14键同键无BOM。

## 偏离 / 范围缺口 / 未实机、给后继

1. **PARTIAL_WORLD_SCAN（本包实际完成边界）**：完成的是P055纯领域规则/容量/共享/冲突/未知/修订快照 + 通用只读Source seam scanner/预算/取消/诊断/双语。**没有实现真实Minecraft/GT多方块控制器扫描、共舱结构遍历、P054 StationSnapshot→PortTopology适配、P070玩家手绑/P069产线绑定的具体Source reader或加载/刷新调度**；这些需真实世界/GT API/绑定存储，本包未改其写集也未伪造。后继接线只把显式只读证据放入SourceResult；未接到Source前scanner只能用调用方提供fake/已观察PortTopology。真实GT共墙独立、共舱共享总线、共享能源/输出实机均未做；无BLOCKED红测试（无真实MC测试尝试），只fake Source编译/运行。
2. **复用C04而非重定义**：任务表提 pure PortRef/SharedPortGroup/PortTopology，但代码库已有冻结`api.machine`同名类型且P062 PlanRequest直接消费。本包遵守“不新增/重定义API”改在autocore.machine.topology加规则/验证/快照，故生产C04 PortTopology原revision字段由scanner重建stamped版本使用；没有第二套PortRef导致类型不兼容。
3. **共享输出/能源归属不由拓扑猜**：SharedPortGroup.sharedOutputs明确成员但“每个输出多少/先后”由P067/P068/P078等收据/claim/调度决定；P055只标显式shared、一次物理容量、sharedEnergy不进material合并/不强制串行。occupiedBy仅读取，本包不写P068 claim。`planEligible`只做物理可消费候选门，不等于预留/授权/分配。
4. **诊断码/细节自定**：沿用RTS-RES-003/005/010/015/RTS-INT-007；detail tokens14个与lang键一一对应详上；未新增RTS错误段、未改语言总表。验证规则细化自定：capacity0 invalid、owners空unknown隔离、group成员须==port owners、题述共享输出/输出/energy类别不符整组隔离；若后继有合法特殊能源仓capacity等需契约裁决而非放宽默认规划门。
5. **未实机/未接生产/无独立reviewer**：未启动MC、未读真实多方块结构/GT控制器/P054 StationSnapshot实例/未生成实际拓扑、未点击/搬物/预留/收据/调度；只总控复核。未改P054/P038/P051/P052/P053/P057/P068/P070/P078/P085等；无build/API变更；未打包/安装。

## 回执

```text
P055 multiblock-topology 回执（桃酥）
- 结论：DONE_WITH_CAVEAT · PARTIAL_WORLD_SCAN · DONE_PENDING_MERGE（纯规则/容量/共享一次/冲突未知/修订+source-scanner预算取消诊断双语全落盘测试绿；无P054/世界/GT具体扫描适配未实机，不虚称完成真实共墙共舱扫描）
- 分支/提交：pkg/P055-multiblock-topology @ .agents/worktrees/P055-multiblock-topology；base rewrite-v2@1cc0857；dc1226d feat（6pure+3automation=9生产+2lang）+68d3ece test（纯1类12+r2Test1类8）+docs；diff 1cc0857..HEAD仅13新增§3+2docs，无API/build/旧码修改
- 验证：定向纯TopologyRulesTest12/12；r2Test TopologyScannerTest8/8（fake Source无MC）；最新8aa镜像 r2Check --rerun-tasks --no-daemon BUILD SUCCESSFUL 5m12s；rtsPureTest190套件/815 tests/0fail,error,skip（基线803+P05512）；r2Test100套件/451 tests/0fail,error,skip（基线443+P0558）；合计1266/1266；P016 ArchUnit/语言14键无BOM/Source及旧回归全绿
- 给后继：复用api.machine.PortRef/SharedPortGroup/PortTopology；TopologyRules.validate隔离重复/冲突/未知端口组，totalPhysicalCapacity一次物理容量不乘机器数，capacityForOwner各自一次不可跨owner相加，sharedGroupCapacity显式组一次且energy不进materialTotal，explicitSharedPorts无组为空；TopologySnapshot.complete/planSafe/revision供P062/P064失效旧计划；TopologyScanner.Source显式只读证据seam+预算maxPorts/取消/partial/unknown不空、revision content/worldRev/complete变才增；TopologyDiagnostics稳定token无坐标
- 缺口/未实机：无真实P054/GT多方块/玩家绑定Source实现、无真实世界读取/加载/实机；真实共享输出数量归属/P068占用仍归后继，拓扑只显式标记与一次容量；规则细化/detail tokens见交接；未改任何其它包。
```
