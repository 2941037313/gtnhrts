# P054 · 机器/站点能力模型与扫描 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `5690a39`**（最终clean分支 `pkg/P054-machine-catalog @ fdbe89f`，已rebase/merge最新2d8500b，提交 `e37de5c` feat / `fea0405` test / `cdf6150` fix / `fdbe89f` docs；2026-12-25 12:21 总控复核合入；最新含P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 2m34s，**1129 PASSED/0 FAILED** = 纯测试745（既有723+P05422；175纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test384（既有360+P05424：MachineCatalogCoverage5/MachineClassifier5/MachineScanBoundary9/MachineScan2/StationCache3；全部bad0）；与党参旧基线745+363=1108一致无回归（相对882基线，最新主线已含P08221项）。diff41路径相对2d8500b=autocore.machine14生产+automation.machine15生产+en/zh automation.machine.lang各22键+纯测4+r2Test5+交接，仅本包无build/API/P029/P030/P051/P052/P053/旧源修改。**总控裁决确认①**：P053实际已合入机器组用`cauldron`，P054已把expectedGroups/coverage对齐`cauldron`并保留`gt.cauldron`兼容别名；actual39为expected38超集、coverage complete接受，后续消费方以实际P054表/别名表为准。实现/证据详见原交接：机器能力/电压炉温洁净电路/成型三态/站点快照与StationCache、evidence/未知不冒CONFIRMED。Caveats接受并披露：真实MC/GT/IC2/Tinkers/Railcraft/NASA未实机；McMachineProbe保守部分反射多数UNVERIFIED，真实机器识别/字段待P147；TE逻辑签名+probe hint、目录参数为冻结计划值非实测；P053实际机器组已对齐、P055/P057/P058/P078/P085后继接缝未接线，ports恒空/controllerAnyOf站点侧无载体为NEED_SHARED_CHANGE；未实机/未打包/无独立reviewer仅总控复核)
- 执行者：党参（dsh-rxy3v，`session-0c5c359b-75d1-4e3c-8faf-034ac7980cf9`）
- 分支 / worktree：`pkg/P054-machine-catalog` @ `.agents/worktrees/P054-machine-catalog`
- 基线：`rewrite-v2 @ 882b288`（已在终验前 rebase 到当前最新已验证主线；含 P051/P052/P053、P077 等已合入包；无冲突，仅保留本包 41 路径）
- 提交：
  - `830a952` feat：29 个生产 Java 文件 + 2 个双语语言片段
  - `25c59e9` test：4 个纯测试类 + 5 个无头测试类
  - `30ab2cb` fix：按已合入 P053 实际 `cauldron` 组名对齐 coverage（保留 `gt.cauldron` 兼容别名）
  - 本交接文档随后提交（docs）
- 写集：仅新增本包路径（31 个生产/语言路径 + 9 个测试路径 + 本交接）；`git diff --name-only 882b288..HEAD` 全部属于 P054。未改 API、build、CI、旧代码、P029/P030/P051/P052/P053 或其它包。

## 1. 已实现

### 1.1 纯模型 `autocore.machine`（14 文件，零 MC/Forge/Gson/旧代码）

- `MachineCatalogLimits`：`standard()=512/128/128`，三项必须 >0。
- `MachinePowerKind`：`NONE/ELECTRIC`。
- `MachineSignature`：`(blockId,stateKey,typeId)`，每字段 null 为通配，非 null 空串/全 null 拒绝。
- `MachineCatalogEntry`：spec + powerKind + controllerItemKeys + signatures + requiresStructure + maintenanceMode(`NONE/REQUIRED`) + circuitRange；`circuitCapable=false` 不得带 range（true 必须带，1..24），无结构不得 REQUIRED；集合防御复制。
- `MachineCatalog`：不可变、按 `machineId` 稳定排序；`byId` 二分、`byGroup`、`bySignature`、`matching(block,state,type)`、`groups()` 稳定；直接构造也拒绝重复 machineId。
- `MachineCatalogBuilder`：单线程；校验字符串长度、`maxTier∈[0,9]`、非负容量、spec 容量与 circuit/maintenance 关系；重复 machineId 整组拒绝；同签名多 machineId **两端都不发布**并各出 ERROR `signature_conflict`；超条目/机器组上限按稳定顺序拒绝超额并出 ERROR；`diagnostics()` 稳定排序。`RTS-PLAN-002`。
- `MachineTierTable`：tier 0 `NONE/0`，1..9 名称 `LV/MV/HV/EV/IV/LuV/ZPM/UV/UHV` 与 `32/128/512/2048/8192/32768/131072/524288/2097152` EU/t；不提供 EU/t→tier 换算（留给 P052）。
- `MachineReading`：14 字段纯值，数字/live 集合为 null 表示不可读，三态为 `UNKNOWN`；`controllerItems` 防御复制；不存在把缺读变成 0/false；builder 全部字段可控。
- `MachineCapabilityResolver` / `MachineCapabilityResult`：
  - 目录命中但无任何 live 证据 → `UNKNOWN`（仍给保守默认值：tier/heat 0、cleanroom false、circuits 空、slots/caps 回落 spec、powered false）。
  - 有 live 证据但缺必需字段、spec 冲突、非 `CONFIRMED/OBSERVED` 观测或电力未确认 → `UNVERIFIED`；只出 `RTS-PLAN-005` WARN 及稳定原因。
  - 全部必需 live 字段可读且相容、structure/maintenance 非 UNKNOWN、观测置信度够、电力站 `powered=true` → `CONFIRMED`。
  - `tier>maxTier` → 保留观察 tier + `tier_out_of_spec`；`heat>maxHeat`、slot/cap 与 spec 不符 → 保留 live 值 + `spec_mismatch`，不静默取一。
  - `circuits` 仅 `circuitCapable` 时取 1..24 表范围与 live 可接受配置交集（稳定排序）；无槽/空集→空集。
  - `cleanroom` 仅 `cleanroomCapable && live==YES` 为 true；读不到 → false + 降级；非洁净机忽略该读数字段。`powered`：NONE→true；ELECTRIC 仅 live YES→true，NO→false+降级，UNKNOWN→false+降级；不使用瞬时缓冲电量。`active` 仅 live YES→true，不参与 Evidence。
  - `structure`: 不要求结构→YES；否则读 live 三态。`maintenance`: 模式 NONE→YES；否则把 live maintenanceDue 取反（NO→YES/YES→NO/UNKNOWN→UNKNOWN）。`machineStationAssembler` 以 `id="<machineId>@<dim>:<x>,<y>,<z>"` 组装不可变 `Station`，`ports=empty`，同输入同结果。
- `MachineDiagnostics`：只复用 `RTS-PLAN-002/004/005`；消息键 `rts.automation.machine.diag.<reason>`，stageIndex=-1，nodeKey 用 machineId 或 StationId；args 仅 String/Integer/Boolean 且稳定排序；提供 `coverageMissing`、`missingStation`、`missingCapability`。
- `MachineCatalogCoverage`：expected/actual/missing 排序不可变；missing = expected−actual；缺失出 ERROR `uncovered_machine_group`。

### 1.2 无头/适配层 `automation.machine`（15 文件）

- `MachineCatalogTable`：39 条冻结目录项：
  - P051 9 组：`crafting.table`、`vanilla.furnace`、`ic2.{macerator,compressor,extractor,ore_washer,centrifuge,metal_former,block_cutter}`；
  - P052 21 组：逐项读取 `GtMachineGroupTable.all()` 的 `machineIds/machineGroup/kind/multiblock/cleanroom/requireMaintenance/specialValueRule/fuelMode`，登记同值 `machineId/machineGroup`；GT 机器组 `maxTier=9`、1..24 circuit range、`maxHeatK` 仅 HEAT_K 组（`gt.blastfurnace`=10800）；
  - P053 已合并实现 8 组：`tinkers.smeltery`、`railcraft.coke_oven`、`gt.cokeoven`、`gt.industrialcokeoven`、`gt.industrialchisel`、`cauldron`（块级站 + P053 实际 machineGroup）、`nasa.workbench`、`water.source`；另保留 P054 §2 文内曾写的 `gt.cauldron` 兼容别名项（见 §4）。
  - `expectedGroups()` 是 38 个 P051+P052+P053 实际组；`MachineCatalogTable.isBlockStation` 仅 5 个块级站（含 `cauldron`）；`MachineCatalogTable.catalog(revision)` 从 builder 校验构建，表不合法会抛错不静默。
- `MachineCatalogProvider`：`current()` 按构造的 catalogRevision 复用同一不可变目录；默认 revision=1；`coverage()` 返回完整覆盖；提供 fixed-catalog 构造重载（测试/嵌入）。
- `MachineProbe` / `ProbeResult` / `McMachineProbe`：
  - 探针接口方法 `probe(BlockPos)`，默认 `probeAll` 保持目标顺序；失败结果仍为全 unknown `MachineReading`，永不伪造 0/false。
  - `McMachineProbe(Object world)` **只通过反射**：先 `getChunkProvider().chunkExists(...)`，未加载不调用 `getTileEntity`；已加载才读 tile；仅对 `gregtech.*` / `ic2.*` 尽力识别，异常/不支持字段全部降级 unknown。
  - GT：`getMetaTileEntity()` → MTE 的 `getRecipeMap()` + `unlocalizedName` 去 `gt.recipe.` 前缀 → `GtMachineGroupTable.find` → machineId；尽力只读 `mTier`/`isActive`/`getCleanroom`/电路槽+物品 meta/输入槽数/输出数组长度/`isAllowedToWork`+电压容量；MTE 多方块结构、维护、炉温、流体槽等未安全得到时保持 unknown。
  - IC2：按已知单方块 tile 简单名映射 `ic2.*`，尽力只读 tier；其它字段 unknown。
  - Tinkers/Railcraft/NASA/其它 tile 返回 `unsupported_tile`，不猜。
- `MachineClassifierImpl`：实现 P029 `MachineClassifier`；先 probe，成功且有 live tier；有 probe 提供的 registered machineId 时用该提示（真实 GT/IC2 路径），否则用 catalog 签名唯一匹配；歧义/未登记/读不到/异常/空一律 `Optional.empty()`。返回 P029 `MachineObservation` 的 tier/formed/maintenanceDue/powered；NONE 电源不受读数字段影响（powered=true）。
- `StationScanContext`（scope,tick,catalog,maxStations，`DEFAULT_MAX_STATIONS=512`，`of(...)`）、`StationCacheKey`（revision,tick,scopeKey,catalogRevision；scopeKey=`dim@x,y,z/r<radius>`）、`StationSnapshot`（不可变、stations 按 `(dim,x,y,z,machineId)` 稳定排序、diagnostics 稳定排序、truncated）、`StationScanResult(snapshot,cacheHit)`。
- `StationSnapshotCache`：容量 4、插入序 FIFO 淘汰、精确 key 命中同一快照实例、replace 不额外淘汰、`invalidate/invalidateScope/clear`；无 TTL/墙钟/持久化/静态状态。
- `StationScanner`：
  - 先 `WorldQuery.snapshot(ctx.scope())`；异常向上传播且不写缓存；校验 snapshot 维度/ tick 与 context 一致，不一致抛 `IllegalStateException`（fail-closed，不产空世界）。
  - 以 `(revision,tick,scope,catalogRevision)` 查缓存；命中直接返回同一快照；未命中扫描后写入。
  - 块级站只从 `snapshot.blocks` 的 loaded 块识别：crafting table/furnace(+lit)/cauldron/NASA workbench；`water.source` 仅取稳定排序的首个已加载水/流动水，不枚举未加载/无水不造站；用目录 spec 合成完整 `MachineReading`（tier/heat0、结构/维护 YES、电源 NONE、槽/容量=spec），受阻观测时 resolver 自动降级。
  - `snapshot.machines` 逐台：按 machineId 查目录；未知→不产站 + `unknown_machine`；匹配者 probe，失败/异常只影响本站并加 `probe_failed`，用 MachineView 的 tier/formed/maintenanceDue/powered 兜底合并；probe machineId 与 view 不一致→弃站 + `probe_mismatch`；成功则组装并收集 capability diagnostics。
  - 已知机器方块（`gregtech:gt.blockmachines` 等）loaded 却无 MachineView→`machine_not_classified` WARN，不猜站点；未加载不读。
  - `Confidence` 非 `CONFIRMED/OBSERVED` 的整体快照→`scope_partial` WARN 且站点 Evidence 被 resolver 降为 UNVERIFIED；仍保留真实可观测站点。
  - 超过 `maxStations`→只保留稳定排序前 N 个、`truncated=true`、ERROR `limit_exceeded(limit,total)`，不静默截断。
  - 不写世界/方块/TE/NBT/文件/日志/背包/库存；不强制加载；主线程 only；无静态可变。
- `MachineStationDiagnostics`：扫描层诊断便捷方法（provider_unavailable/unknown_machine/machine_not_classified/scope_partial/probe_failed/probe_mismatch/limit_exceeded），统一委托纯 `MachineDiagnostics`。
- `McStationScanner extends StationScanner`：用 `McMachineProbe(world)` 装配。
- 语言：`automation.machine.lang` en_US/zh_CN 各 22 个同键 `rts.automation.machine.diag.*`，UTF-8 无 BOM，P016 语言守卫通过。

### 1.3 测试覆盖（4 纯 + 5 无头）

- `MachineCatalogModelTest`（7）：排序、签名冲突两端撤下、重复 id、条目/组上限、无效 tier/catalogId、coverage 缺组 ERROR、entry 不变量/查找/通配。
- `MachineCapabilityEvidenceTest`（9）：CONFIRMED 全字段/电路交集、缺字段 UNVERIFIED、全无证据 UNKNOWN、tier/heat/slot 冲突、cleanroom 三态/非洁净忽略、NONE/ELECTRIC/NO/UNKNOWN 电源、低置信观测、结构/维护/active 三态不强制、空电路集。
- `MachineTierTableTest`（3）：0/1..9 名称电压、越界拒绝、tier0。
- `StationIdStabilityTest`（3）：ID 格式/确定性/不同维度坐标 id、Reading 防御复制/默认三态/非法负数、组装器空参与无要求结构语义。
- `MachineScanTest`（2）：块级站/首个水/未加载不造站/缓存；GT 单方块/多方块/IC2 完整读数组装/三态/active/证据。
- `MachineClassifierTest`（5）：签名唯一匹配、probe machineId 提示、NONE 机器三态、探针失败/未知/空/抛异常 fail-closed、重叠签名不猜。
- `StationCacheTest`（3）：精确 key（revision/tick/scope/catalogRevision 任一变化 miss）、容量 4/FIFO/替换/失效/clear、key equality/非法值。
- `MachineCatalogCoverageTest`（5）：38 期望组全覆盖、P051/P052/P053 逐组 MachineSpec、代表 capabilities、移除组报错、Provider 按 revision 复用。
- `MachineScanBoundaryTest`（9）：partial 降级、WorldQuery 抛异常不入缓存后可恢复、已知机器方块无 view 不猜、未知 machine view 不 probe、单站 probe 异常隔离、截断报错、probe id 不一致弃站、McMachineProbe 未加载不读 tile/无 tile 失败、probeAll 顺序。

## 2. 验证（实际执行）

- 非 ASCII 工程根直接跑 Gradle 时 worker 失败，未归因于代码；所有验证改用 ASCII 临时工作副本 + ASCII Gradle home，以下命令按仓库根书写，实际在 ASCII 副本执行。
- 定向：
  - `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.machine.*" --console=plain --no-daemon` → BUILD SUCCESSFUL；4 类 **22/22 PASSED**（`MachineCapabilityEvidenceTest 9`、`MachineCatalogModelTest 7`、`MachineTierTableTest 3`、`StationIdStabilityTest 3`）。
  - `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.machine.*" --console=plain --no-daemon` → BUILD SUCCESSFUL；5 类 **24/24 PASSED**（`MachineCatalogCoverageTest 5`、`MachineClassifierTest 5`、`MachineScanBoundaryTest 9`、`MachineScanTest 2`、`StationCacheTest 3`）。
- 整树最终（rebase 到 `rewrite-v2@882b288` 后完整重跑，含修复提交工作树内容）：
  - `.\gradlew.bat r2Check --console=plain --no-daemon`（ASCII 副本）→ **BUILD SUCCESSFUL**，2m21s；`rtsPureTest` **745 tests / 0 failed / 0 errors / 0 skipped**（175 套件；P054 22），`r2Test` **363 tests / 0 failed / 0 errors / 0 skipped**（80 套件；P054 24），合计 **1108 PASSED / 0 FAILED**；P054 46 测试全部通过；P016 ArchUnit/语言/源码守卫全绿。
  - 说明：当前 rebase 后主线自身为 723+339=1062，P054 新增 22+24=46；与先前 269ef33/旧基线相比的差异来自期间合入的 P053/P077 等主线包，不是本包改动。
- 构建/测试日志在 ASCII 副本的 `build/reports/tests/...` 与 `build/test-results/`（临时目录，不进提交）。未实机、未打包、未改版本、未推送、未合入。

## 3. 边界/接缝

- 不给 `Station.ports` 回填（恒 empty）；P055 按 `PortTopology.attachments` 回填/P057/P058/P078 消费。
- 不消费 `MachineSpec.controllerAnyOf`（C04 无站点侧控制器物品承载）；`controllerItemKeys` 仅供识别/布局元数据，当前只为 `crafting.table/vanilla.furnace/cauldron/nasa.workbench` 填可确定键，GT/IC2 等留空，**不参与 RecipeConditions 核对**；P057 需要 controllerAnyOf 时按 `NEED_SHARED_CHANGE` 报总控。
- 只复用错误码 `RTS-PLAN-002/004/005`；未新增 API/错误码/机器类型/机器表副本；`autocore.machine` 零 MC/Forge/Gson/旧代码。
- P057/P058：只消费 `Evidence.CONFIRMED` 站点/能力；`structure=NO` 或 `maintenance=NO` 永不入选；`UNKNOWN` 只在 `PlanPolicy.allowUnverifiedStation` 时标 `UNVERIFIED_STATION`；`UNVERIFIED/UNKNOWN` 不当作已确认供电/洁净/能力。站点 `nodeKey` 诊断使用 machineId 或 StationId，可直接由 P057 归并到同一 PlanDiagnostic。
- P057 对 `RTS-PLAN-004/005` 的能力缺口：本包提供 resolver issues 与 `MachineStationDiagnostics` 便捷方法，不替 P057 做选站/替代/缺料判断。
- `StationScanner` diagnostics 含 resolver 的 capability issues（unreadable_fields/spec_mismatch/tier_out_of_spec/not_powered/observation_unverified），`snapshot.truncated=true` 时调用方必须视为不完整，禁止以缺失站点误报 `RTS-PLAN-004` 或 `NO_RECIPE`。
- `StationScanner` 只认 `snapshot.machines` 的 `machineId` 由 `MachineClassifierImpl`/P029 提供；本包 `MachineClassifierImpl` 已可直接作为 P029 classifier 注入 `WorldQueryImpl`。

## 4. Caveat / 未实机 / 偏离（必须如实转达总控）

1. **未实机**：没有启动 GTNH 客户端/服务器，没有读取真实存档/真实 GT/IC2/Tinkers/Railcraft/NASA tile；`McStationScanner`/`McMachineProbe` 真实客户端路径未跑。已做的只是反射代码编译、无头 fake world/probe 逻辑测试、`McMachineProbe` 对 fake world 的未加载/无 tile fail-closed 测试；不得把这写成实机通过。
2. **真实 GT/IC2 识别仅适配器 hint**：`MachineCatalogTable` 对 TE 机器的 `MachineSignature.typeId` 是逻辑适配 id `rts.machine.type.<machineId>`（块级站用真实 blockId），不是 P029 `RawTile.typeId` 的实际类名；真实 GT 由 `McMachineProbe` 读 recipeMap unlocalizedName→`GtMachineGroupTable` 给出 machineId hint，IC2 由 tile 简单类名→`ic2.*` hint。Tinkers/Railcraft/NASA 及其它 P053 机器暂未实现真实反射识别，真实世界不会被扫描出来（P147 需绑定真实 blockId/typeId/fields）。不猜、不冒充。
3. **真实机器能力字段多数未确认**：`McMachineProbe` 对 GT 的 tier/active/cleanroom/电路槽/部分槽位/电源容量为保守 best-effort；结构、维护、炉温、多数流体槽/容量、能量接入等保持 null/UNKNOWN，导致真实 GT/IC2 站通常为 `UNVERIFIED`，不满足 `CONFIRMED` 规划门槛；待 P147 实机补全/核对。目录中 GT/P053 机器的 `maxTier`（GT 默认 9）、`maxHeatK=10800`（仅 blastfurnace）、槽位/容量、cleanroom/maintenance/circuit flags 是 **冻结的计划值**（由 P052 表/公开机器族推理），不是实机测量值；真实硬件不符时 resolver 会降级/报 spec_mismatch，不可据此宣称真实产能/全机型覆盖。高炉炉温上限 10800 为计划上限，实际线圈温度/版本待 P147 核定。
4. **cauldron 命名分歧（已按已合入 P053 对齐）**：P053 已合入实现实际输出 `machineGroup=cauldron`（`OtherSourceTable`/`McOtherRecipeScanner`），P054 包说明 §2 曾写 `gt.cauldron`。本包以实际 P053 为准：`expectedGroups()`/coverage 期望列 `cauldron`，catalog 注册块级 `cauldron`（真实 `minecraft:cauldron` 块站，匹配 P053 allowedMachineIds）；同时保留一条 `gt.cauldron` 的 P054 §2 文档兼容别名项，因此 `catalog.entries/groups` 为 39（实际组是 38 期望组的超集，`coverage.complete()` 仍为 true）。P057 按 P053 实际 `allowedMachineIds=cauldron` 消费；`gt.cauldron` 别名当前无 P053 配方指向，后续可由总控决定移除或保留，不在本包改 P052/P053。
5. **`MachineSignature` TE id 为契约外逻辑适配约定**（非 API 冻结值）；评审若要求真实 raw typeId，需要 P029/P147 提供机器类型映射或允许 P054 改表，本包不擅改 P029。
6. **未做**：真实服务端/团队功能；未改 P029/P030/P051/P052/P053/P055/P057/P085；未创建第二个 `api.machine.TriState`；未加 AnyThread 注解框架（以注释/Javadoc 表明 @MainThread/@AnyThread 约束）；未新增 TTL/后台线程/静态可变缓存；未向真实世界发任何动作。
7. **测试尺度的限制**：全部断言由 fixture/fake 驱动；只证明纯逻辑、state machine、排序、缓存、fail-closed 降级；不能证明 GTNH 真实 blockId/meta/field/version 行为。P016 guard 在整树 r2Check 已过。
8. **扫描 tick 语义**：`StationScanner` 要求 `snapshot.tick()==context.tick()` 且 `snapshot.dimension()==scope.dimension()`，不一致 fail-closed 抛 `IllegalStateException`、不写缓存；若 P029/P064 的真实集成传入不同 tick，需对齐或由总控裁决，本包不静默使用旧 tick。

## 5. 给后继包的接口 / 提醒

- 目录/能力：`MachineCatalogProvider.current()`（默认按 `catalogRevision=1` 缓存；`new MachineCatalogProvider(MachineCatalog)` 可嵌入固定目录）、`MachineCatalog.byId/byGroup/matching`、`MachineCatalogCoverage.compare(expected,catalog)` / `.missing` / `.diagnostics()`；覆盖表 `MachineCatalogTable.expectedGroups()`。
- 机器分类：`new MachineClassifierImpl(provider, probe)` 实现 `automation.world.MachineClassifier`；`McMachineProbe(Object world)` 可直接构造；`MachineProbe.probeAll` 默认保序。P029 `WorldQueryImpl` 注入即可。
- 扫描：`StationScanner(query, probe[, cache]).scan(StationScanContext)` → `StationScanResult(snapshot, cacheHit)`；`StationScanContext.of(scope,tick,catalog[,maxStations])`；`snapshot.stations()`/`diagnostics()`/`truncated()`。`McStationScanner(query, world)` 为 Convenience。
- 纯能力解析：`MachineCapabilityResolver.resolve(entry,reading,Observation)` → `MachineCapabilityResult(capability,evidence,issues)`；`MachineStationAssembler.assemble(entry,anchor,reading,obs)` / `assembleChecked` → `Station`/`(Station,issues)`；纯模块 `@AnyThread`。
- 诊断键：消息键前缀 `rts.automation.machine.diag.`；原因常量在 `MachineDiagnostics`（`uncovered_machine_group`、`signature_conflict`、`unreadable_fields`、`tier_out_of_spec`、`spec_mismatch`、`not_powered`、`observation_unverified`、`scope_partial`、`limit_exceeded`、`unknown_machine`、`machine_not_classified`、`probe_failed`、`probe_mismatch`、`provider_unavailable`、`missing_station`、`missing_capability` 等）；新语言键已双 locale 配齐。
- 缓存：容量 4；精确 `(worldRevision,tick,scopeKey,catalogRevision)`；任一变化必 miss；P064/P078 换世界/目录升级请用新 revision 或 `invalidate/clear`；不要跨 tick 复用（旧快照不会命中）。
- 后继待补：P055 回填 ports；P057/P058/P078/P085 按 `Evidence`/三态/能力字段消费并补实机；P147 完成真正 GT/IC2/Tinkers/Railcraft/NASA 反射字段、blockId/typeId/meta 与机器参数核对。
