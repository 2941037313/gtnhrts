# P125 · 养蜂数据、物种路线与蜂箱模型

| 字段 | 值 |
|---|---|
| 包 ID | P125 |
| 名称 | 养蜂数据、物种路线与蜂箱模型 |
| 模块 | 可选 `bees`（默认关；`addons/bees/model`） |
| 重要度 | P2 |
| 波次 / 并行组 | W6 / W6-D |
| 顺序 | 见 `03` |
| 前置包 | P004、P029、P030、P050 |
| 后继影响 | P126、P147 |
| 写集 | `src/rtsAddons/java/com/gtnhrts/rts/addons/bees/model/**`；`src/rtsPureTest/java/com/gtnhrts/rts/test/addons/bees/model/**`；`src/test/java/com/gtnhrts/rts/addons/bees/model/source/**`；lang `rtslang/{en_US,zh_CN}/bees.model.lang` |
| 完成后仓库状态 | 蜂种/突变/公主雄蜂/蜂箱/产物/路线/最后种源可读可推；Forestry/Gendustry/CropsNH 缺失或字段变更降级为 UNAVAILABLE/PARTIAL/UNKNOWN；不写世界；目录带版本 |

## 1. 目的与四层边界

- **做什么**：定义养蜂只读模型与纯算法：蜂种/已观测特征、突变与配对规则、公主/雄蜂/蜂后、蜂箱槽位与状态、产物与条件、物种路线与可达性、最后种源保护；经可选模组反射与 C03/C02 快照填充，为 P126 提供检查/路线/保护输入。
- **不做什么**：不放置/取放/点击/开窗/破坏（P126 经 P043/P046/C03 执行）、不驱动任务（P126）、不预测突变/产物/周期/概率、不猜物种或蜂箱内容、不写库存/预留账本、不强制加载区块、不写 UI/命令/团队/服务端、不改 API/build/CI/旧代码。
- **以什么形式**：纯模型+纯算法在 `addons/bees/model`；反射/可选模组探测隔离在 `bees/model/source`（`OptionalModProbe`/`ForestryBeeSource`/`GendustryBeeSource`/`CropsNhKeySource`），懒加载、白名单、只读、主线程；无编译期第三方依赖、无可变全局静态、无持久化（运行数据归 P126）。
- **做到什么程度**：蜂种/公主/雄蜂/蜂后/蜂箱/产物/路线/保护可纯测；Forestry/Gendustry/CropsNH 缺失、版本不符、字段缺失均显式降级（`UNAVAILABLE`/`PARTIAL`/`UNKNOWN` + `RTS-BEES-1xx`）；未知≠空≠默认；结果带来源/置信度/版本；不承诺概率。

## 2. 上下文与接口

- 契约/依赖：`C02`（`ItemKey`/`ResourceAmount`/`StorageSnapshot`/`SlotRef`）、`C03`（`WorldSnapshot`/`BlockView`/`WorldPos`/`Observation`/`Confidence`）、`C07`（模块/诊断/语言）；`P004` 资源键、`P029` 快照、`P030` 物品身份、`P050` 配方/产物目录、`P121`（仅跨模块产物/物种键对齐）、`P126` 消费者、`P147` 实机验收。
- 可选模组与读取：`Forestry` 为蜂种/蜂箱/产物主源；`Gendustry` 提供工业蜂箱/突变扩展；`CropsNH` 不属于蜂种来源，仅在其存在时经 P050/P030 对齐共享产物/物种键，缺失不影响养蜂；`OptionalModProbe` 按模组 ID/类名白名单懒探测，缺失/版本不符→该源 `UNAVAILABLE`、字段缺失→`PARTIAL`；蜂箱先以 `WorldSnapshot` 确认已加载/方块身份，再读只读反射或 C02 容器快照，未加载不读、不强制加载；结果带 `observedAtTick`/来源/置信度/数据版本，`UNKNOWN` 不填默认，不改 NBT/库存/世界，主线程有界读取；不猜、不加载缺模组类、不崩溃、不删数据。

## 3. 精确写集

```text
src/rtsAddons/java/com/gtnhrts/rts/addons/bees/model/{BeeSpeciesId,BeeUnitKind,BeeUnit,BeeGenome,BeeMutationRule,BeeProductRule,BeeHiveKind,BeeHiveSlot,BeeHiveState,BeeHiveModel,BeeStock,BeeEvidence,BeeSourcePolicy,BeeSourceGuard,BeeCatalog,BeeRouteStep,BeeRoute,BeeRoutePlanner,BeeDiagnostics}.java
src/rtsAddons/java/com/gtnhrts/rts/addons/bees/model/source/{OptionalModProbe,ForestryBeeSource,GendustryBeeSource,CropsNhKeySource,BeeReflectionAccess}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/bees/model/{BeeRoutePlannerTest,BeeSourceGuardTest,BeeHiveModelTest,BeeMutationRulesTest,BeeCatalogVersionTest}.java
src/test/java/com/gtnhrts/rts/addons/bees/model/source/{OptionalModProbeTest,ForestryAbsentDegradeTest,ReflectionFailureDegradeTest}.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/bees.model.lang
```

- **禁止**：不改 `rtsApi`、P004/P029/P030/P050/P121/P126、构建/CI/旧代码；不写 P126 driver、UI/命令、世界/库存/预留；不写团队/服务端；第三方类名/字段只允许出现在 `bees/model/source` 的白名单表。

## 4. 契约与类型

- 身份/规则：`BeeSpeciesId(modId,path)` 规范串 `modId:path`（稳定、非显示名）；`BeeUnitKind{QUEEN,PRINCESS,DRONE}`；`BeeUnit(itemKey,species,kind,traits,evidence)`（`ItemKey` 复用 P030）；`BeeGenome` 只含已观测特征；未知身份保持 `UNKNOWN`，不按名称猜；`BeeMutationRule(parentA,parentB,child,conditions,chance?,source,version)`、`BeeProductRule(species,outputs,conditions,chance?,source,version)`；`chance` 可空/未知，仅来源数据、不是保证；条件未观测即标不确定。
- 蜂箱/库存：`BeeHiveKind{APIARY,INDUSTRIAL_APIARY,BEE_HOUSE,UNKNOWN}`；`BeeHiveSlot(role,index,itemKey?,amount?)`（`PRINCESS,QUEEN,DRONE,FRAME,PRODUCT,OUTPUT`）；`BeeHiveModel(pos,dim,kind,loaded,state,slots,queen,princesses,drones,products,conditions,observedAtTick,confidence,sourceStatus,diagnostics)`；`BeeHiveState{EMPTY,BREEDING,PRODUCING,IDLE,BLOCKED,UNKNOWN}`；`BeeStock` 为 C02+箱内观测到的蜂单位/产物，仅 CONFIRMED/OBSERVED 可作依据。
- 路线/保护：`BeeCatalog(species,rules,products,sourceVersions)`；`BeeRouteStep(parentA,parentB,child,conditions,uncertain,evidence)`；`BeeRoute(target,steps,missing,uncertainties,sourceVersions)`；`BeeRoutePlanner.plan(catalog,stock,target,policy)`；`BeeSourcePolicy(keepLastPrincess,keepLastDrone,keepLastQueen,protectLastOfSpecies)`；`BeeSourceGuard.check(route,stock,policy)`→`ALLOW/CONFIRM/BLOCK` 与理由。
- 诊断码（仅追加）：`101` 可选模组缺失/版本不符；`102` 反射入口/字段缺失或类型不符（降级）；`103` 蜂箱未加载/不可读/身份不明；`104` 蜂种或蜂单位身份不明（不猜）；`105` 突变/产物规则或条件不完整（仅标不确定）；`106` 无可行路线（缺亲本/规则/条件）；`107` 最后种源保护；`108` 蜂箱/库存快照过期或不一致；`109` 数据版本不一致/目录需重建；`110` 反射越权/白名单外（拒绝）。

## 5. 实现规格

- **反射边界/降级**：仅 `source` 包接触第三方类名；懒加载 `Class.forName(...,false,loader)`/白名单类-字段-方法；不调用 setter、不写 NBT、不动库存；`Throwable` 在边界捕获转 `BeeSourceStatus`；主线程、每箱/每目录有界；无静态缓存；`Forestry` 缺失→源 `UNAVAILABLE`、目录/蜂箱不可用并报 `101`；`Gendustry` 缺失→仅基础源；字段缺失→该字段 `UNKNOWN`、整体 `PARTIAL`；`CropsNH` 缺失→无影响（只读键对齐）；不因缺模组删数据/阻塞其他模块；数据版本不一致→`109` 重建目录，不沿用旧规则。
- **蜂种/规则**：物种/规则只来自 `BeeCatalog`（源数据+版本）；无规则=无边；不从名称/相似度造边；`chance` 缺省为未知，不填 0/1；条件分 `OBSERVED/UNOBSERVED/UNKNOWN`；未知物种保留原 id + `104`，不参与路线/不计库存。
- **蜂箱模型**：先验 `loaded`/方块 kind，再读槽位、占位、产物、条件；按角色与 `ItemKey` 判定；`UNKNOWN` 不伪造 `EMPTY`；`state` 由观测推导（空/繁殖/产出/空闲/阻塞/未知）；进度/剩余时间不可读记 `UNKNOWN`，不猜；产物按实际槽位与容量。
- **路线**：`plan` 输入目录+实测库存+目标+policy；有界搜索（`maxDepth`/`maxNodes`/`maxRoutes`），按步数/已知条件/稳定 id 排序；返回步骤/缺失/不确定；无路→`106`；不按概率高低承诺；结果绑定目录版本，版本变即失效重建。
- **最后种源**：按 `(species,kind)` 统计实际库存+箱内；保护集合含路线必需的最后一只公主/雄蜂/蜂后与目标种源；放置/消耗会使某 `(species,kind)` 归零→`BLOCK`（`107`）；`CONFIRM` 仅在调用方给出显式玩家确认且不依赖未发生结果时返回；`BeeSourceGuard` 只读。

## 6. 算法预置

- **物种路线/突变规则**：从已观测蜂种/蜂单位出发，经规则边（父母→子）搜索目标；优先步数少、条件已知、键序稳定；每步标父母/子/条件/不确定；缺规则、缺亲本、条件不可观测入 `missing/uncertainties`；成环裁剪；无路→`106`；规则只读源声明，父母组合为公主种+雄蜂种→子代种；概率仅为来源数据，不参与“必成”判定；同种自交/无规则不臆造；规则版本随目录，不缓存跨版本。
- **公主/雄蜂/蜂后**：`PRINCESS`+`DRONE` 配对→后代与产物；`QUEEN` 按源数据视为已配对/生产中的蜂后；保留至少 `keepLastPrincess/keepLastDrone`；只剩一只公主或雄蜂时不得作为唯一可消耗亲本；同种最后一只不自交耗尽。
- **蜂箱状态/产物**：`EMPTY`（已确认空箱）≠`UNKNOWN`；`BREEDING`（观测到已配对/繁殖进行）、`PRODUCING`（产物槽有物/已产出）、`IDLE`（合法但无进展）、`BLOCKED`（满槽/条件不满足/可见错误）；不可读→`UNKNOWN`；条件（昼夜/雨/花/维度/暴露）只按快照、不假设；`BeeProductRule` 输出 `ResourceAmount`（P030/P050 规范键）；产物到位只按实际槽位/库存观测，未确认掉落/未出现不算，数量以实际，概率不承诺；未知产物键保留原 id + `104`，不映射猜测。
- **保留种源**：保护集合 = 路线/目标必需的最后一份公主/雄蜂/蜂后 + 策略 `protectLastOfSpecies`；检查顺序固定（身份→数量→箱内/库存→路线需求）；`BLOCK` 优先于一切；不因“可能成功”放行；`CONFIRM` 仅显式确认。

## 7. 边界表（10 条）

| # | 情况 | 期望 |
|---:|---|---|
| 1 | Forestry 未安装/版本不符 | 源 `UNAVAILABLE` + `101`；不加载缺模组类、不崩溃、数据保留；不连带 Gendustry/CropsNH |
| 2 | 反射字段缺失/改名 | 该字段 `UNKNOWN`/`PARTIAL` + `102`；不填默认、不猜；其余可读字段仍可用 |
| 3 | 区块未加载/蜂箱不可见 | 不读、不强制加载、不当空箱；`103`/`UNKNOWN`；模型不返回 `EMPTY` |
| 4 | 蜂种身份不明/名称像某物种 | 不猜；保留原 key + `104`；不入路线、不计库存 |
| 5 | 突变/产物规则缺或条件不全 | 路线标不确定/无路 `106`；不造规则、不承诺概率 |
| 6 | 路线需亲本但只剩最后一只公主/雄蜂/蜂后 | `107` `BLOCK`；不消耗最后种源；交 P126/玩家确认或补种 |
| 7 | 蜂箱产物槽满/未成熟/无产物 | 如实报满/未成熟；不预测产物；由 P126 收或等；不擅自清槽 |
| 8 | Gendustry 工业蜂箱字段不同/缺失 | 源 `PARTIAL`；只读可读槽位；未知保持 `UNKNOWN`；不套用普通蜂箱猜 |
| 9 | CropsNH 缺失或存在 | 不影响养蜂判定；仅共享产物/物种键经 P050/P030；不读 CropsNH 类判蜂种 |
| 10 | 模组升级/目录版本变/模块禁用重启用 | 重建目录+`109`，旧路线失效；禁用不探测不读取、数据保留；不沿用旧规则 |

## 8. 施工步骤

1. 核对 C02/C03/P029/P030/P050 冻结面与可选模组清单；缺 API→`BLOCKED`；列降级矩阵（缺 Forestry/Gendustry/CropsNH/字段）。
2. 写纯模型与目录（`BeeSpeciesId`/`BeeUnit`/`BeeMutationRule`/`BeeProductRule`/`BeeHiveModel`/`BeeStock`/`BeeCatalog`/`BeeRoute`/`BeeSourcePolicy`/`BeeSourceGuard`）及 `BeeRoutePlanner`（有界/稳定/缺项/不确定）、蜂箱状态推导，先纯测。
3. 写 `source`：`OptionalModProbe` 白名单懒探测、Forestry/Gendustry 只读反射、CropsNH 键对齐；主线程/只读/异常降级；缺模组 headless 测试。
4. 测试降级/最后种源/路线/蜂箱/产物；实机（P147）装与缺 Forestry、Gendustry 变体、真实蜂箱读取并记录版本，未做标“未实机”。

## 9. 验证命令

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.bees.model.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.bees.model.source.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 10. GitHub 交付

- 分支 `pkg/P125-bees-model`；PR `[P125] 养蜂数据、物种路线与蜂箱模型`；标签 `r2` `wave-6` `priority-p2` `module-addons`；提交仅含写集，不改 API/build/CI/旧代码/其它包，PR 列降级矩阵、反射白名单、诊断码、测试结果、实机项、概率不承诺声明；回滚 revert 分支/提交即可，本包不持久化、无数据迁移；第三方类名/字段须实机记录版本后冻结。

## 11. 红线与回执

- 红线：不 eager 加载第三方类；不写世界/库存/NBT；不猜物种/规则/概率/蜂箱内容；不强制加载区块；不消耗最后种源；不写团队/服务端；不写占位、不二选一、不写工期。
- 缺 API/回执：C02/C03/P029/P030/P050 任一未落盘或签名不符→不猜，回执 `BLOCKED`（缺项/期望签名/影响）并停；回执列写集、降级矩阵、白名单、诊断码、测试命令与结果、边界覆盖、实机状态、未决项及概率不承诺声明。
