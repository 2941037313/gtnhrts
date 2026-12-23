# P054 · 机器/站点能力模型与扫描

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P054 · 机器/站点能力模型与扫描（目录/能力/证据/三态/电压档/炉温/洁净/电路/站点快照/缓存） |
| 模块 / 源集 | `automation`：`rtsAutoCore`（`autocore.machine`，纯 Java）+ `rtsAutomation`（`automation.machine`，MC 适配）；测试 `rtsPureTest` + `r2Test` |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W3 / W3-B / 54（与 P053 并行；写集不交） |
| 前置 / 后继 | P005、P029、P050（并依赖 P003/C03、P030、P004）；后继 P055（端口/共享端口，依赖 P054）、P057/P058（规划条件）、P064、P066/P068、P078、P085（结构/维护验收）、P093 |
| 写集 | 新增 `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/machine/**`、`src/rtsAutomation/java/com/gtnhrts/rts/automation/machine/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/machine/**`、`src/test/java/com/gtnhrts/rts/automation/machine/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.machine.lang`；修改：无 |
| 完成后状态 | 纯目录/能力/证据/三态/电压档可纯测；站点扫描只读消费 P029 快照+探针，产出不可变 `StationSnapshot`（`Station`+诊断）；P051/P052/P053 机器组均有 `MachineSpec`（覆盖测试）；`Station.ports` 留空交 P055；按 `(worldRevision,tick,scope,catalogRevision)` 有界缓存、无陈旧；不写世界/不执行/不点击/不读库存 |
| 引用不重定义 | C04/P005 `MachineSpec/MachineCapability/Evidence/Station/StationId/PortRef/PortTopology`；C03 `WorldPos/Observation/Confidence/MachineView/TriState`（**`TriState` 唯一在 `api.world.TriState`**，不定义/不引用 `api.machine.TriState`）；P029 `WorldQuery/MachineClassifier/MachineObservation`；P030 身份；P050 只作诊断/确定性约定；不新增 API/错误码/机器类型 |

## 1. 四层边界
- **做什么**：`autocore.machine`：`MachineCatalog`（`catalogId,revision,entries`）、`MachineCatalogEntry`（`MachineSpec`+`powerKind`+`controllerItemKeys`+识别签名+`requiresStructure`+`maintenanceMode`+`circuitRange`）、`MachineCatalogBuilder`（校验/去重/冲突/限额/稳定排序/诊断）、`MachineTierTable`（tier 0=无电压要求/非电力；1..9=LV..UHV `32/128/512/2048/8192/32768/131072/524288/2097152` EU/t 与名称；只校验/命名，EU/t→tier 换算归 P052）、`MachineCapabilityResolver`（spec+`MachineReading`→`MachineCapability`+`Evidence`）、`MachineStationAssembler`（`MachineView`/块级签名+读数→`Station`，含 `StationId`/三态/Evidence/排序）、`MachineDiagnostics`、`MachineCatalogCoverage`。`automation.machine`：`MachineCatalogTable`（冻结机器目录）、`MachineCatalogProvider`、`MachineProbe`/`McMachineProbe`、`MachineClassifierImpl`（实现并注册 P029 `MachineClassifier`）、`StationScanner`/`McStationScanner`、`StationSnapshot`/`StationScanResult`/`StationSnapshotCache`、诊断/语言。
- **不做什么**：不读未加载区块/不强制加载/不枚举范围外世界/不读玩家背包、物品内容、库存、任务、账本、UI；不改世界/方块/TE/NBT/注册表；不执行/不点击/不开窗/不寻路/不放置；不做端口/共享端口/多方块结构布局（P055/P085）；不做规划/条件匹配/站点选择（P057/P058/P078）；不登记配方（P050–P053）；不猜 machineId/tier/能力/三态；不把 `UNKNOWN` 当 `YES`/`CONFIRMED`；不写团队/服务端；不改 `main`/旧代码/构建/CI/API。
- **以什么形式 / 做到什么程度**：`autocore.machine` 纯 JDK（零 MC/Forge/Gson/旧 `com.gtnhrts.*`）；`automation.machine` 仅适配：消费 `api.world.WorldQuery`/`WorldSnapshot`/`MachineView`、实现 P029 `MachineClassifier`、只有 `McMachineProbe` 触 MC；产物只含 C04 值；`compileRtsAutoCoreJava`/`compileRtsAutomationJava`/`rtsPureTest`/`r2Test`/`r2Check` 通过；4 纯 + 5 MC 测试用 fake 世界/探针 + 无头真实 GT 注册表扫描（不启客户端）；真实客户端站点/成型/维护/供电/特殊机器**未实机**，交 P085/P147。

## 2. 上下文（只读）
- `C04 §3/§5/§6/§7`（机器/站点/证据/三态/共享端口接缝、边界 #4/#5/#14、`RTS-PLAN-004/005/015`）、`C03 §2`（`WorldSnapshot`/`MachineView`/`Observation`/`Confidence`/`WorldQuery`/`TriState`）、P005 类型、P029 接缝（`WorldQuery.snapshot`、`MachineClassifier`/`MachineObservation`、`WorldSnapshot.machines/blocks`、revision/partial 语义）、P030（控制器物品键）、P050 只作诊断/确定性约定、`02 §8`、`04 §3/§4`、`09` ADR-07/08、CSV P054、`08`（旧 `GtMachineInspector` 的 `construct`/`getBaseMetaTileEntity` 未实测）；不读旧 `GtMachineInspector`/`WorldStation` 源码。
- 接缝：`StationId="<machineId>@<dimension>:<x>,<y>,<z>"`；`Station.ports=Set.of()`（P055 按 `PortTopology.attachments` 回填；P054 不推断端口/共享/相邻）；`MachineSpec.machineId` 为稳定标识（非 ItemKey），P051–P053 的 `allowedMachineIds` 与其同值；`controllerAnyOf` 不填（C04 站点侧无控制器物品承载；P054 目录记 `controllerItemKeys` 仅供识别/布局，不参与 `RecipeConditions` 核对；P057 需核对时按 `NEED_SHARED_CHANGE` 报总控）；`PortRef`/`SharedPortGroup`/`PortTopology` 归 P005/P055；`Evidence` 与 `Confidence` 独立（能力证据 vs 读取观察）。**机器组覆盖**（`MachineCatalogCoverage` 与 `MachineCatalogTable` 对照）：P051 `crafting.table`/`vanilla.furnace`/`ic2.{macerator,compressor,extractor,ore_washer,centrifuge,metal_former,block_cutter}`；P053 `tinkers.smeltery`/`railcraft.coke_oven`/`gt.cokeoven`/`gt.industrialcokeoven`/`gt.cauldron`/`gt.industrialchisel`/`nasa.workbench`/`water.source`；P052 的受支持 GT 组（与 `GtMachineCatalogTable` 同表：单方块加工机 `gt.macerator`/`gt.compressor`/`gt.extruder`/`gt.assembler` 等；多方块 `gt.blastfurnace`/`gt.largechemicalreactor`/`gt.distillationtower`/`gt.pyro`/`gt.vacuumfreezer`/`gt.implosioncompressor`/`gt.alloyblastsmelter`/`gt.assemblyline` 等，键按 P052 规则由映射名派生）；P052 发布的其它 GT 映射未登记→配方仍在目录，P057 报 `004`（站点缺口，不误报缺料）。

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/machine/
  MachineCatalogLimits.java MachinePowerKind.java MachineSignature.java MachineCatalogEntry.java MachineCatalog.java
  MachineCatalogBuilder.java MachineTierTable.java MachineReading.java MachineCapabilityResult.java MachineCapabilityResolver.java
  MachineStationAssembler.java MachineDiagnostics.java MachineCatalogCoverage.java package-info.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/machine/
  MachineCatalogTable.java MachineCatalogProvider.java MachineProbe.java ProbeResult.java McMachineProbe.java
  MachineClassifierImpl.java StationScanContext.java StationScanner.java McStationScanner.java
  StationSnapshot.java StationScanResult.java StationSnapshotCache.java StationCacheKey.java
  MachineStationDiagnostics.java package-info.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/machine/
  MachineCatalogModelTest.java MachineCapabilityEvidenceTest.java MachineTierTableTest.java StationIdStabilityTest.java
src/test/java/com/gtnhrts/rts/automation/machine/
  MachineScanTest.java MachineClassifierTest.java StationCacheTest.java MachineCatalogCoverageTest.java MachineScanBoundaryTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.machine.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.machine.lang
```
- 语言片段只含 `rts.automation.machine.*` 键，双语言同键、UTF-8 无 BOM；不改其它 `rtslang/*.lang`/旧语言/配置/文档；禁止改 `build.gradle.kts`/P005/P029/P030/P050/P051–P053/`api.*`/旧源码/CI，禁止非只读世界访问、旧 `com.gtnhrts.*`/`StockKey`、新增错误码/API/机器类型/机器表副本。

## 4. 契约与类型（纯模型 FQCN=`com.gtnhrts.rts.autocore.machine`；适配 FQCN=`com.gtnhrts.rts.automation.machine`）
引用不重定义：`api.machine.MachineSpec/MachineCapability/Evidence/Station/StationId/PortRef/PortTopology`（C04/P005）、`api.world.WorldPos/Observation/Confidence/MachineView/TriState`（C03）、`api.plan.PlanDiagnostic/PlanSeverity`、`api.resource.ItemKey`；P029 `MachineClassifier`/`MachineObservation`、P030 键工厂。
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `MachineCatalogLimits` / `MachinePowerKind` / `MachineSignature` | 限制 `maxMachines,maxGroups,maxStringChars`（`standard()=512/128/128`）；`NONE`/`ELECTRIC`；签名 `(blockId,stateKey,typeId)` 可空通配 | 限制全 `>0`；`NONE` 的 `powered=true`；同签名多 machineId→冲突诊断、两组不发布；非 API 类型 |
| `MachineCatalogEntry` / `MachineCatalog` / `MachineCatalogBuilder` / `MachineCatalogCoverage` | Entry：`spec,powerKind,controllerItemKeys,signatures,requiresStructure,maintenanceMode,circuitRange`；Catalog：`catalogId,revision,entries`、`byId/byGroup/bySignature`；Builder：`add/build`；Coverage：`expected/actual/missing` | 全不可变；Builder 单线程，校验 `maxTier∈[0,9]`、`maxHeatK>=0`、槽位/容量非负、`recipeKinds` 非空、`circuitCapable=false→circuitRange` 空、`requiresStructure=false→maintenanceMode=NONE`，按 `machineId` 排序；超限/冲突 ERROR；覆盖缺失→`uncovered_machine_group` |
| `MachineTierTable` / `MachineReading` | `tier 0..9`；`euPerTick/name/isValid`；Reading 每字段可缺省/`UNKNOWN`：`tier,heatK,cleanroom,circuits,itemInSlots,itemOutSlots,fluidInSlots,fluidOutSlots,fluidInCapMb,powered,structure,maintenance,active,controllerItems` | 电压档值与 P052 同一冻结表；Reading 纯值无 MC 对象，缺省≠0/false，`powered/structure/maintenance` 三态，`active` 仅信息 |
| `MachineCapabilityResult` / `MachineCapabilityResolver` / `MachineStationAssembler` | `resolve(entry,reading,observation)`→`(capability,evidence,issues)`；`assemble(entry,anchor,reading,observation)`→`Station`；`@AnyThread` | 无状态；只由 spec+reading 推导；缺字段→保守默认+`Evidence` 降级，冲突→`UNVERIFIED`+诊断；`StationId`/三态/Evidence/`ports=∅`/排序；不读世界、不猜 |
| `MachineDiagnostics` | 码 `RTS-PLAN-002`（不可用/不兼容/覆盖缺失）、`RTS-PLAN-004/005`（站点/能力缺口，供 P057 引用）；消息键 `rts.automation.machine.diag.<reason>`；`nodeKey=StationId|machineId`、`stageIndex=-1` | 只复用 C04 码；不新增码 |
| `MachineCatalogTable` / `MachineCatalogProvider` | 冻结 `List<MachineCatalogEntry>`（§2 覆盖组 + GT 表）；Provider `current()` 按 `catalogRevision` 构建不可变目录并复用 | 表是唯一机器证据来源（不从显示名/内部常量猜）；目录不在每次扫描重建；缺类/缺版本→该组不入目录并记诊断 |
| `MachineProbe` / `ProbeResult` / `McMachineProbe` | `probe(pos)`/`probeAll(targets)`；结果逐字段带“可读/不可读” | `@MainThread`；仅已加载位置；不枚举世界/不强制加载/不读物品内容；逐字段 `try/catch`；不调用改状态方法 |
| `MachineClassifierImpl` | 实现 P029 `MachineClassifier`：`classify(block,tile,tick)`→`Optional<MachineObservation>` | `@MainThread`；目录+probe→`(machineId,tier,formed,maintenanceDue,powered)`；未登记/读不到→empty（不猜）；异常内部 `catch` 返回 empty |
| `StationScanContext` / `StationScanner` / `McStationScanner` / `StationSnapshot` / `StationScanResult` | 上下文 `(scope,tick,catalog)`；`scan(ctx)`→快照 `(worldRevision,tick,observation,stations,diagnostics,truncated)`；结果 `(snapshot,cacheHit)` | `@MainThread`；先经 `WorldQuery.snapshot` 得当前快照再查缓存/探针/组装；不额外枚举世界；`stations` 按 `(dimension,x,y,z,machineId)` 排序；全不可变 |
| `StationSnapshotCache` / `StationCacheKey` | 容量 4；key=`(worldRevision,tick,scopeKey,catalogRevision)`；`get/put/invalidate/clear` | `@MainThread`；精确命中才复用；无 TTL/墙钟/跨会话/持久化/静态可变 |

- **识别/来源**：块级站点（`crafting.table`=`minecraft:crafting_table`；`vanilla.furnace`=`minecraft:furnace`/`lit_furnace`；`cauldron`=`minecraft:cauldron`；`water.source`=快照内已加载水方块 `minecraft:water`/`flowing_water`，取排序首个；`nasa.workbench`=`galacticraftcore:nasa_workbench`）从 `snapshot.blocks` 识别（不依赖分类器、不读 TE）；TE 机器（GT/IC2/匠魂冶炼炉/Railcraft 焦炉/工业凿子）由 `MachineClassifierImpl` 经 P029 `WorldQuery` 产出 `MachineView`，`StationScanner` 只消费 `snapshot.machines`；快照含已知机器方块却无 `MachineView`→`machine_not_classified` WARN（不猜/不产站点）；未登记机器→不产站点+`unknown_machine`（不伪造 `MachineSpec`）。
- **探针/能力**：`McMachineProbe` 仅对 `snapshot.machines`/块级站点位置读取只读字段：GT MTE 的 tier/线圈炉温/洁净状态/电路槽/物品槽数/流体槽数/流体容量/使能与能源接入/运行态/控制器槽物品；IC2 TE 的 tier/能量容量/槽位；匠魂/铁路/NASA 的成型、运行、槽容（可读时）。每字段 `try/catch`，读不到→缺省/`UNKNOWN`（不填 0 冒充）。`powered`：`NONE`→true；`ELECTRIC`→仅当只读探针确认未禁用且能源接入/容量可验证（GT `isAllowedToWork()`+能源仓/能量容量>0；IC2 能量容量>0 且未禁用）；**瞬时缓冲电量不作为 `powered=false` 依据**；读不到→`false`+`Evidence` 降级；欠压只由 `tier` 核对（P057）。
- **三态/证据**：`structure`：`requiresStructure=false`→`YES`；多方块→`MachineView.formed`；读不到→`UNKNOWN`。`maintenance`：`maintenanceMode=NONE`→`YES`；多方块→`maintenanceDue` 取反（`NO→YES`、`YES→NO`、`UNKNOWN→UNKNOWN`）。`NO` 永不入选（P057）；`UNKNOWN` 不升 `YES`，仅 `PlanPolicy.allowUnverifiedStation` 时由 P057 标 `UNVERIFIED_STATION` 且执行前确认。`Evidence`：`CONFIRMED`=目录命中+站点已加载+全部必需 live 字段可读且与 spec 相容+`structure`/`maintenance` 非 `UNKNOWN`+`observation.confidence∈{CONFIRMED,OBSERVED}`+电力站 `powered=true`；`UNVERIFIED`=目录命中但部分字段缺失/`UNKNOWN`/与 spec 冲突（tier>maxTier、heat>maxHeatK、槽容不符→`spec_mismatch`/`tier_out_of_spec`，不静默取一）；`UNKNOWN`=目录命中但无任何 live 证据/关键字段全不可读（仍产 `Station` 带 spec 事实与保守默认，不参与规划）；只有 `CONFIRMED` 可规划（C04），`allowUnverifiedStation` 不放宽 `Evidence`。
- **能力字段**：`tier` live 且 `0..spec.maxTier`；`heatK` live 且 `0..spec.maxHeatK`（非热/单块 0）；`cleanroom`=`spec.cleanroomCapable && live 洁净状态==YES`（读不到→`false`+`Evidence` 降级；不把未知当洁净）；`circuits`=`spec.circuitCapable` 时表内 `circuitRange`（GT 1..24）与 live 可接受配置交集，无电路槽→空集；`slots/caps` live 读不到→`spec` 值（目录证据）；`recipeGroups={spec.machineGroup}`；`active`=当前在制（运行态可读为真才 true；读不到/未知→false，不猜空闲；不参与规划可用性，仅供 P078/诊断）。
- **缓存/确定性/限额**：`scan` 先经 `WorldQuery.snapshot` 得 revision/tick，再查 `StationSnapshotCache`：命中返回同一不可变快照（`cacheHit=true`）；未中→探针+组装+入库；`revision`/`tick`/`scopeKey`/`catalogRevision` 任一变化→重扫；`invalidate`/换世界/目录升级清空；无 TTL/墙钟/跨会话/静态可变/后台线程；`MachineCatalogProvider` 按 `catalogRevision` 复用目录；`stations`/`diagnostics` 稳定排序；同状态同快照（No HashMap 迭代序/随机/墙钟）。超 `StationScanContext.maxStations`（默认 512）→不静默截断，快照 `truncated=true`+ERROR `limit_exceeded`（避免漏站误报 `004`/缺料）；单站点 probe 异常→该站 `UNVERIFIED`/`UNKNOWN`+诊断，其它继续；`MachineClassifierImpl` 异常→内部 `catch` 返回 empty（P029 另有隔离）；`WorldSnapshot` 为 `partial`/`UNKNOWN`→该 scope 站点 `Evidence` 降级为 `UNVERIFIED`/不产+`scope_partial` 诊断，不把未加载当无机器；`WorldQuery.snapshot` 抛 `IllegalStateException`（不在世界/玩家缺失）→不产快照、不写缓存、调用方禁止动作；不返回零站点当正常；GT/IC2/模组类缺失→该组站点不产+`provider_unavailable`（不是“无机器”）。
- **线程/幂等/只读/依赖缺口**：`MachineClassifierImpl`/`McMachineProbe`/`StationScanner`/`StationSnapshotCache`/`MachineCatalogProvider` `@MainThread`；纯模型/解析/组装 `@AnyThread`；无后台线程/定时器/IO/网络/阻塞/墙钟；不写文件/日志/`System.out`；不修改世界/方块/TE/NBT/注册表/背包；不点击/不开窗/不寻路/不放置；控制器槽仅只读识别、不读其余物品内容；重复扫描同状态同快照；无陈旧（key 含 tick/revision）。`WorldQuery`/`WorldSnapshot`/`MachineView`/`WorldPos`/`Observation` 字段不符、`MachineSpec/MachineCapability/Station` 与 C04 不符、落盘见第二个 `TriState`（`CONTRACT-GAP`）、P029 `MachineClassifier`/`MachineObservation` 非公开或签名不符、P029 快照缺 `blocks`/`machines`、P030 无控制器 `ItemKey` 构造入口→按 `04 §5.4` 报 `BLOCKED/NEED_SHARED_CHANGE`；不改 P029/P005/C04/P051–P053。

## 5. 边界条件表（10 条；fixture/无头覆盖）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 块级站点：工作台/熔炉/炼药锅/水；未加载/无水 | 按 `snapshot.blocks` 识别；`structure/maintenance=YES`、`powered=true`（NONE）、`Evidence=CONFIRMED`；水仅 loaded 且 blockId 为水；未加载不读不强制加载；无水→无站点（不猜） | `MachineScanTest` |
| 2 | GT 单方块/IC2：tier、使能、能源接入、槽位、电路 1..24 | `MachineView` 识别→`gt.<mapKey>`/`ic2.<id>`；`tier∈0..maxTier`；`powered` 按使能+能源接入（非瞬时缓冲）；电路集/槽位/容量；tier>maxTier→`UNVERIFIED`+`tier_out_of_spec` | `MachineScanTest`、`MachineCapabilityEvidenceTest` |
| 3 | 多方块（EBF/LCR/焦炉/匠魂/铁路/装配线）三态 | `structure=formed`、`maintenance=取反 maintenanceDue`、`heatK`/`cleanroom` 按 live；`NO` 永不入选；`UNKNOWN` 不升 `YES`；P054 不替 P057 做策略放行 | `MachineScanTest`、`MachineCapabilityEvidenceTest` |
| 4 | 洁净/电路：cleanroomCapable 机器、无电路槽、requiresCircuit 核对边界 | 洁净仅 live 确认才 true，读不到→false+`UNVERIFIED`；电路无槽→空集、有槽→1..24；`requiredCircuit` 核对在 P057（P054 不预筛站点） | `MachineCapabilityEvidenceTest` |
| 5 | 供电/欠压：NONE、ELECTRIC 使能、缓冲为 0、读不到 | NONE→powered=true；ELECTRIC 使能+接入→true，缓冲 0 不影响；读不到→false+`UNVERIFIED`；欠压由 tier 反映；不把无电当有电/有电当无电 | `MachineCapabilityEvidenceTest`、`MachineClassifierTest` |
| 6 | 证据三态：全可读/部分缺失/全不可读/未登记机器 | 分别 `CONFIRMED`/`UNVERIFIED`/`UNKNOWN`；未登记→不产站点+`unknown_machine`；`Evidence` 不因 `OBSERVED` 自动升级；仅 `CONFIRMED` 可规划；不把 `UNKNOWN` 当 `YES` | `MachineCapabilityEvidenceTest`、`MachineScanTest` |
| 7 | partial 快照/读取失败/`WorldQuery` 异常/分类器缺失 | partial→`UNVERIFIED`+`scope_partial`；未加载不读；单字段异常只降该字段；`WorldQuery` 异常不产快照不写缓存；已知机器块无 `MachineView`→`machine_not_classified`；不返回零站点当正常 | `MachineScanBoundaryTest` |
| 8 | 缓存：同 key、改 tick/revision/scope/目录、invalidate、容量 | 同 `(revision,tick,scope,catalogRevision)` 命中同快照；任一变化→重扫；`powered/active/maintenance` 不跨 tick 复用；invalidate/换世界/目录升级清空；容量 4；无静态/TTL/持久化 | `StationCacheTest` |
| 9 | 机器组覆盖：P051/P052/P053 组缺 `MachineSpec`、未登记 GT 映射、目录冲突/超限 | 覆盖缺失→ERROR `uncovered_machine_group` + 覆盖测试失败；未登记 GT 映射→站点缺口 `004`（配方不丢、不误报缺料）；同签名多 id/超限→诊断；不静默覆盖 | `MachineCatalogCoverageTest`、`MachineCatalogModelTest` |
| 10 | 只读/线程/幂等/旧实现/接缝 | 不写世界/方块/TE/NBT/注册表/文件；不点击/开窗/寻路/放置；不读背包/库存；无旧 `GtMachineInspector`/`WorldStation`/`StockKey` import；无静态可变/后台线程；`ports=∅`（P055 回填）；同状态同快照；扫描/探针/缓存主线程 | `MachineScanBoundaryTest`、`StationIdStabilityTest` |

## 6. 施工步骤
1. 读 C04 §3/§5/§6/§7、C03 §2、P029 接缝、P030 键、P005 类型、P051–P053 机器组与 `08` 基线；冻结 `MachineCatalogTable`/`MachineTierTable`/签名/证据/三态/缓存规则与诊断键；`TriState` 只用 `api.world.TriState`；缺接口按 §4 末条报 `BLOCKED`，不改契约。
2. 写 `MachineCatalog*`/`MachinePowerKind`/`MachineSignature`/`MachineTierTable`/`MachineReading`/`MachineCapabilityResolver`/`MachineStationAssembler`/`MachineDiagnostics`/`MachineCatalogCoverage` + 4 个纯测试（#2–#6 的纯逻辑、#9 目录、缓存 key/StationId 稳定性）。
3. 写 `MachineCatalogTable`/`MachineCatalogProvider`/`MachineProbe`/`McMachineProbe`/`MachineClassifierImpl`/`StationScanner`/`McStationScanner`/`StationSnapshot*`/`StationSnapshotCache` + 5 个 MC 测试（fake 世界/探针 + 无头真实 GT 注册表扫描）；写双语言键；跑 §7 与 `r2Check`；真实客户端/P085/P147 实机项列 PR。

## 7. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat compileRtsAutoCoreJava --console=plain
.\gradlew.bat compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.machine.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.machine.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：`BUILD SUCCESSFUL`；4 纯 + 5 MC 测试类全绿、0 failed；无头真实 GT 注册表扫描不启动客户端/不读存档/不写注册表/不强制加载；`autocore.machine` 零 MC/Forge/Gson/旧 `com.gtnhrts.*` import，`automation.machine` 零旧 `com.gtnhrts.*`/`StockKey`/`ClickOp`/`System.out`；语言键双语言配对。**实机：未做**（真实客户端站点扫描/成型/维护/供电/洁净/炉温与 P085/P147；旧 `GtMachineInspector` 的 `construct`/`getBaseMetaTileEntity` 未实测，本包不依赖该路径）。

## 8. GitHub 交付
- 分支 `pkg/P054-machine-catalog`（从含 P005/P029/P030/P050 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-machine): add machine catalog, capability evidence and station snapshot`、`test(r2-machine): cover evidence, tri-state, cache and coverage`；不 force push、不自行合并。
- PR 标题 `[P054] 机器/站点能力模型与扫描`；标签 `r2` `wave-3` `priority-p0` `module-automation`；里程碑 `R2 W3`；正文按 `04 §5.2`：目录表/组覆盖、证据/三态/电压档/炉温/洁净/电路规则、探针只读边界、缓存 key/失效、限额与失败隔离、测试输出、未实机、与 P029/P051–P053/P055/P057/P085 接缝。

## 9. 红线与回执
- 红线：只写 §3；不改 C04/P005/P029/P030/P050/P051–P053/`api.*`/旧源码/构建/CI；不新增 API/错误码/机器类型/端口类型；不读未加载/不强制加载/不扫描范围外世界；不读玩家背包/库存/物品内容/任务/账本；不写世界/方块/TE/NBT/注册表/文件/日志；不执行/不点击/不开窗/不寻路/不放置；不做端口/共享/结构布局/规划/站点选择/配方登记；不猜 machineId/tier/热/洁净/电路/三态；不把 `UNKNOWN` 当 `YES`/`CONFIRMED`；不把 `OBSERVED` 当 `CONFIRMED`；无静态可变/无跨 tick 缓存/无 TTL 墙钟/无后台线程；不写团队/服务端。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令/通过数；实机未做（附待验证的 GT 单/多方块、匠魂、铁路、NASA、洁净、炉温、供电项）；偏离（无/列表）；未解决（`controllerAnyOf` 无站点侧载体、P051–P053 机器组与 `MachineCatalogTable` 的键对齐、P055 对 `Station.ports`/`attachments` 的回填、P057 对 `RTS-PLAN-004/005` 与 `allowUnverifiedStation` 的消费）；给后继：`MachineCatalogProvider.current()`、`MachineCatalogCoverage.missing`、`MachineClassifierImpl`、`StationScanner.scan`、`StationSnapshotCache`、`Evidence`/三态/`StationId` 规则、诊断键。
