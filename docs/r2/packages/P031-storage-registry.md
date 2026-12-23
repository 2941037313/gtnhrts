# P031 · 容器发现、分类、仓储目录与权限

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P031 · 容器发现、分类、仓储目录与权限 |
| 模块 / 源集 | `automation`：`rtsAutoCore`（`autocore.storage.registry`，纯 Java）+ `rtsAutomation`（`automation.storage.registry`，MC 适配）；测试 `rtsPureTest` + `r2Test`（不启动客户端） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W2 / W2-B / 顺序 31；前置 P004（`api.storage`）、P029（快照/方块/TE 查询）、P030（key 校验）；契约 C02 §2–§4/§6/§8、C03 §2、C07 §4/§6 |
| 后继影响 | P032/P033/P034–P038/P042/P043/P047/P086/P111；本包不写这些包 |
| 写集 | 新增 `autocore/storage/registry/**`、`automation/storage/registry/**`、`rtsPureTest/.../autocore/storage/registry/**`、`src/test/java/.../automation/storage/registry/**`；修改：无 |
| 完成后仓库状态 | 仓储目录发现/分类/去重/稳定 `StorageId`；`StorageRegistry` 实现 `StorageService`（provider 路由、重读、缓存仅 UI、`knownStorages`）；未知只读、访问判定与 veto 接缝、来源/范围/置信度可纯测；P034–P037 可注册 provider；真实容器/AE2/LP 未实机 |
| 契约引用 | C02 §2（`StorageService`/`StorageProvider`/`StorageRef`/`StorageSnapshot`/`Source`/`Confidence`）、§3–§4（未知/空/网络/缓存）、§6 边界 10/15、§8、`RTS-RES-003/013`；C07 M4/`RTS-MOD-010`；C03 §2/§7（`RTS-INT-007`）；P004/P029/P030/P047/P025 |
## 1. 四层边界
- **做什么**：`autocore.storage.registry` 冻结分类/访问模式/能力/意图、provider 描述符注册、目录策略、候选→目录装配（去重/排序/截断/诊断）、稳定 `StorageId` 编码、访问判定与 veto 接缝；`automation.storage.registry` 实现 `StorageRegistry`（`StorageService`：provider 注册/路由、`snapshot` 重读与校验、仅 UI 的 `cached`、`knownStorages`、`providerFor`）、`StorageDiscoveryService`（用 P029 快照+TE 查询+描述符分类）与访问授权入口。
- **不做什么**：不读容器内容（P034–P037 的 provider 负责）、不点击/开窗/移动物品（P041）、不规划/执行转移（P032/P042/P043）、不做预留/FIFO（P017）、不实现 AE2/LP 协议/同步/订单（P036/P037）、不做工作区/保护/权限数据（P047/P025，仅消费 veto）、不做负载/端口拓扑（P055）；不改 `rtsApi`；不写数据/缓存到磁盘；不建 UI；不写 `main`/旧代码/团队/服务端。
- **以什么形式**：纯 Java 的不可变 record/枚举/无状态装配与判定（`@AnyThread` 纯逻辑）；MC 侧只读发现与路由（`@MainThread`），不读取 GUI、不持 `Container`/`GuiContainer`，目录/快照/决策全为不可变纯记录；无静态可变状态、无后台线程、无文件/网络 IO。
- **做到什么程度**：`compileRtsAutoCoreJava`/`compileRtsAutomationJava` 通过；纯测试覆盖策略/编码/装配/访问；`r2Test` 用 fake `WorldQuery`/provider 覆盖发现/服务/未知只读/陈旧/失败；P034–P037 可注册 provider+描述符，P032/P042/P043 可调 `StorageService`；未知容器永远只读/拒绝；真实容器、AE2/LP 由 P034–P037/P041 实机串联并记“未实机”。
## 2. 上下文与接缝（只读）
- 只读：`02` §7/§12/§14、`04` §3–§4、`09` ADR-07/11/17、`C02` 全文、`C03` §2/§7、`C07` §3/§6、`P004`、`P029`、`P030`、`P025`、`P047`、`index/packages.csv` P031 行；不读旧代码/研究。
- **P004/C02**：`StorageService` 四个方法签名与语义冻结；本包实现它，不改接口；`StorageProvider` 只读、无写方法；`providerId` 命名 `vanilla.chest`/`drawer`/`gt.tank`/`ae2.terminal`/`lp.request_table`/`player.inventory`/`unknown`；`StorageId` 由 P031/P036/P037 生成，本包提供 `StorageIdCodec` 供 P036/P037 复用；`Source`/`Confidence` 逐字引用；`snapshot` 未知/无权限→`UNKNOWN`，不填 0；`cached` 仅 UI/预览；`providerFor` 无适配器→`RTS-RES-003`。
- **P029**：只经 `WorldQuery.snapshot(scope)`/`revision()` 与 `WorldTileEntityQuery.tilesIn` 发现；快照 `UNKNOWN`/未加载→只收已加载候选、`partialCoverage=true`、`RTS-INT-007`，不强制加载、不猜；世界修订变化使旧目录失效。若 P029 未提供 `TileEntityIdentity.inventoryLike`/`tilesIn` 或快照不给 `BlockView.loaded`，报 `NEED_SHARED_CHANGE`，不在本包直读 `World`/`TileEntity`。
- **P030/P034–P037**：provider 返回的 `StorageEntry.key` 用 `ResourceKeyValidator` 校验，分类/`StorageId`/访问判定绝不使用显示名、图标或未校验 key，目录类型标签由 UI 按 category/providerId 用 `MessageKey` 渲染；P034–P037 启动时向 `StorageRegistry.registerProvider(provider, descriptor, ownerModule)` 注册，描述符声明 `category/maxAccess/capabilities/blockIds/tileTypeIds/networkScoped/requiresNetworkIdentity/priority`，P036/P037 网络身份未知时 `networkKnown=false`；provider 的 `read` 是唯一容器读取入口，P031 不代读。
- **P047/P025/P014/P115/P111**：工作区/名单/保护/权限在访问判定时以 `StorageAccessVeto` 注入（P047/P025 实现），只能降级（`DENIED`/`READ_ONLY`），不能把未知/只读升级为可写；最终开窗/点击仍由 P041 核对窗口身份；P047/P025 未落盘时不阻塞目录与默认策略（无 veto 即按本包能力/策略），但写入前必须有其 veto 或默认只读策略。P014/automation 装配创建 `StorageRegistry` 并注册 `StorageService`；P111 只读目录/快照并发刷新/发现命令；provider 卸载随模块禁用（P028）调用 `unregisterProvider`；若无装配点或 P028 无 unregister 钩子，按 `04 §5.4` 报 `NEED_SHARED_CHANGE`，不改 `main`/P028。
## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/storage/registry/
  package-info.java  StorageCategory.java  StorageAccessMode.java  StorageCapability.java  StorageIntent.java
  StorageProviderDescriptor.java  ProviderDescriptorRegistry.java  CatalogPolicy.java  UnknownStorageAccess.java
  StorageCandidate.java  StorageCatalogEntry.java  StorageCatalog.java  StorageIdCodec.java
  CatalogAssembler.java  StorageAccessDecision.java  StorageAccessEvaluator.java  StorageAccessVeto.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/registry/
  package-info.java  StorageRegistry.java  StorageRegistryException.java  DiscoveryResult.java
  StorageDiscoveryService.java  StorageClassification.java  StorageClassificationRegistry.java
  DefaultStorageClassifier.java  StorageDiscoveryDiagnostics.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/storage/registry/
  CatalogPolicyTest.java  StorageIdCodecTest.java  CatalogAssemblerTest.java  StorageAccessEvaluatorTest.java
src/test/java/com/gtnhrts/rts/automation/storage/registry/
  StorageDiscoveryContractTest.java  StorageRegistryServiceTest.java  StorageAccessPolicyTest.java
  fakes/{FakeStorageProvider.java,FakeWorldQuery.java}
```
- 只新增上列文件；`autocore.storage.registry` 零 MC/Forge/旧代码/文件 IO；`automation.storage.registry` 只读发现/路由，不写容器/世界/数据；不写 `automation/storage/{vanilla,modded,ae2,lp,fluid,transfer,flow,recovery}/**`（P034–P038/P042/P043/P049）。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P004/P029/P030/P047/P025 文件、`core/**`、`main/**`、旧源码/旧测试、资源、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（纯类型前缀 `com.gtnhrts.rts.autocore.storage.registry`；MC 类型在 `...automation.storage.registry`）
引用不重定义：`api.storage.StorageService/StorageProvider/StorageRef/StorageSnapshot/StorageEntry/SlotRef/StorageId/Source/Confidence`、`api.resource.ResourceKey/ItemKey/FluidKey/Unit`（P004）；`api.world.ViewScope/BlockPos/WorldPos/BlockView/Observation`（P003）；`api.diag.DiagnosticSink`（P007/P010）。
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `StorageCategory` / `StorageAccessMode` / `StorageIntent` / `StorageCapability` | 分类 `PLAYER_INVENTORY, CONTAINER, MACHINE, TANK, AE2_TERMINAL, LP_REQUEST_TABLE, UNKNOWN`；访问 `READ_ONLY, READ_WRITE, DENIED`；意图 `READ, WITHDRAW, DEPOSIT`；能力 `READ, WITHDRAW, DEPOSIT, FLUID, NETWORK, REQUEST_QUEUE, PLAYER_SLOTS` | `AccessMode` 只降不升（`min`）；未知类别/未注册 provider 的 `maxAccess` 恒 `READ_ONLY`；写入意图（`WITHDRAW/DEPOSIT`）需 `READ_WRITE`+对应能力 |
| `StorageProviderDescriptor` / `ProviderDescriptorRegistry` | 描述符：`providerId, category, maxAccess, capabilities, blockIds, tileTypeIds, networkScoped, requiresNetworkIdentity, priority`；注册表 `register(d, ownerModule)`/`unregister(providerId)`/`find`/`all`/`matching(blockId,tileTypeId)` | `providerId` 匹配 `[a-z0-9_.-]+`；`category!=UNKNOWN`（`unknown` 为内建保留）；`blockIds` 规范化 `modid:name`；重复 providerId 或 block/tile 规则冲突→拒绝后者+`RTS-MOD-010`，先到者保留；`matching` 取高 `priority`、同优先按 `providerId`；结果不可变 |
| `CatalogPolicy` / `UnknownStorageAccess` | `scanRadius=8, maxCandidates=512, maxEntries=256, includePlayerInventory=true, allowedCategories=全部, unknownAccess=READ_ONLY, denyProviderIds=空`；`standard()`；`EXCLUDE` 或 `READ_ONLY` | `scanRadius∈[0,16]`、`maxEntries<=maxCandidates`、非正/越界抛 `IllegalArgumentException`；`denyProviderIds` 命中的条目不列入且写入被拒；未知只读为默认，`EXCLUDE` 仅不列入不改变“永不可写” |
| `StorageCandidate` / `StorageCatalogEntry` / `StorageCatalog` | 候选：`anchor, blocks, category, providerId, source, confidence, accessMode, capabilities, networkKey?, reasonCode?, observedAtTick`；条目：`ref, id, category, anchor, blocks, source, confidence, accessMode, capabilities, providerRegistered, networkKnown, reasonCode, messageKey, observedAtTick, worldRevision`；目录：`scopeKey, dimension, worldRevision, observedAtTick, revision, entries, diagnosticCodes, truncated, partialCoverage`；`find(id)`/`at(pos)` | 全部不可变；条目按 `(anchor.x,y,z, providerId, id)` 稳定排序；`at(pos)` 对双箱两半/多格块均命中同一 `id`；`truncated` 只在超 `maxEntries` 时真并带诊断；`partialCoverage` 标记发现基于不完整快照 |
| `StorageIdCodec` / `CatalogAssembler` | 编码 `forBlock(scopeKey, dimension, candidate)`、`forNetwork(scopeKey, dimension, anchor, providerId, networkKey)`、`forPlayerInventory(scopeKey, dimension, UUID)`；装配 `assemble(scopeKey, dimension, worldRevision, observedAtTick, catalogRevision, candidates, policy, descriptors, partialCoverage)` | 编码输出 `StorageId("st1:"+SHA-256 前 32 hex)`，输入含 `gtnhrts-r2/storage-id/v1`、scopeKey（C09 不透明串，不含明文地址）、dimension、anchor、providerId、（网络）networkKey；同输入同 id、不同 scope/dim/provider/anchor/network 不同；跨世界不复用；不暴露坐标/地址明文；双箱 anchor 取最小坐标；P036/P037 必须复用。装配过滤 `allowedCategories`/`denyProviderIds`/`unknownAccess=EXCLUDE`；按 `StorageId` 去重（双箱两半合并 blocks/取最小 anchor；同 id 冲突 provider 或 blocks 不相交→保留确定先到者+诊断，不静默合并）；未注册 provider→`READ_ONLY`，`UNKNOWN` 恒 `READ_ONLY`；排序后超 `maxEntries`→截断前缀+`truncated=true`+诊断；不读世界/不改入参 |
| `StorageAccessDecision` / `StorageAccessVeto` / `StorageAccessEvaluator` | 决策 `(allowed, effectiveMode, reasonCode, messageKey)`；`veto(entry, intent, tick)` 返回 `Optional<StorageAccessDecision>`；`evaluate(entry, intent, descriptors, vetoes, tick)` | 先按描述符/能力/访问模式判：未注册 provider→任意意图拒绝 `RTS-RES-003`；`UNKNOWN` 或 `READ_ONLY` 上写→拒绝 `RTS-RES-003`；`networkScoped && !networkKnown` 的写→拒绝 `RTS-RES-013`；再依次询 veto，首个非空决策生效（只能降级）；veto 抛异常→fail-closed 拒绝+诊断；`allowed` 仅表示本层放行，不代表窗口身份/收据通过 |
| `StorageRegistry`（MC）/ `StorageRegistryException` | `implements StorageService`；`registerProvider(provider, descriptor, ownerModule)`、`unregisterProvider(providerId)`、`apply(DiscoveryResult)`、`catalog()`、`authorize(StorageRef, StorageIntent, tick)`、`cached(StorageId)`、`snapshot(StorageRef)`、`providerFor(StorageId)`、`knownStorages()`；异常 `extends IllegalStateException` 带 `code()`（仅 `RTS-RES-003/013`）/`messageKey()`/`args()` | 会话级状态（描述符、provider、目录、最近有效快照）；全 `@MainThread`；`knownStorages` 仅在目录 `worldRevision==当前修订` 时返回，否则空+诊断（陈旧不返回旧目录）；`authorize` 目录陈旧时按 providerId 描述符 fail-closed 判定（未知 provider→只读/拒绝），绝不因陈旧升级为可写；`cached` 不授权；异常仅用于 `providerFor` 等无返回值失败，`snapshot` 不抛领域异常（返回 `UNKNOWN` 快照+诊断），异常文本不上 UI |
| `StorageDiscoveryService` / `DiscoveryResult` / `StorageClassificationRegistry` / `DefaultStorageClassifier` | `discover(ViewScope, CatalogPolicy, tick)`→`DiscoveryResult(catalog, diagnostics)`；分类器 `classify(BlockView, TileEntityIdentity, descriptors, tick)`→`Optional<StorageClassification>`（候选草案） | 只读 P029 快照/TE；玩家背包候选（`providerId=player.inventory`，`PLAYER_INVENTORY`，`READ_WRITE`，`OBSERVED`）；描述符命中的方块/TE→对应类别/来源/置信度；无描述符的 `inventoryLike` TE→`UNKNOWN/unknown/READ_ONLY/INFERRED/UNKNOWN`；其他 TE 不列；双箱仅在相邻两半均加载且同块时合并；未加载不读/不猜；`discover` 不自动 apply，`apply` 只接受 `worldRevision>=当前` 且不覆盖新修订 |
## 5. 实现规格
- **状态**：`StorageRegistry` 会话级持有：描述符注册表、`providerId→StorageProvider`、当前目录（`scopeKey/dimension/worldRevision/revision`）、最近有效快照（`StorageId→StorageSnapshot`，仅 `CONFIRMED/OBSERVED`，`observedAt` 单调不覆盖新）；无持久化、无跨会话静态/单例；目录不落盘，由显式刷新/变更事件发现；`apply` 只收不旧于当前的 `worldRevision`，否则忽略+诊断；`unregisterProvider` 后对应条目 `providerRegistered=false`、访问按未注册降级（只读/拒绝），不删数据、不改目录结构；目录陈旧判定=对比 `WorldQuery.revision()`。
- **输入/输出**：`discover` 输入 scope/policy/tick；输出不可变 `DiscoveryResult`/`StorageCatalog`；`snapshot` 输入 `StorageRef`，输出 `StorageSnapshot`；`provider.read` 是唯一容器访问；本包不写世界/容器/文件/缓存盘；不调用 `open`/`click`；`knownStorages` 输出不可变 `StorageRef` 列表（由当前新目录派生）；`authorize` 输出纯决策；`cached` 输出 `Optional<StorageSnapshot>`（仅 UI/预览）。
- **错误**：不新增错误码。`RTS-RES-003`：未知 provider/storage、未注册/不支持、非法 provider 快照、未知/只读上的写；`RTS-RES-013`：AE2/LP 网络身份未知/未同步时的写与网络合并禁止；`RTS-MOD-010`：provider 重复/规则冲突/越权注册（拒绝后者、先到者保留）；`RTS-INT-007`：发现基于不完整快照（`partialCoverage`）；`RTS-RES-015` 仅当 key 校验需区分编码问题时可由 P030 报告（本包统一按非法快照 `RTS-RES-003` 处理并带 `field=key`）。非法参数/策略越界抛 `IllegalArgumentException`；`snapshot` 对未知/拒绝/异常不抛领域异常，返回 `UNKNOWN` 快照（`entries=[]`、`diagnosticCodes` 含码），绝不返回“确认空”。
- **快照校验与缓存**：`snapshot` 每次调 `provider.read`（不拿缓存当事实）；provider 缺失/`supports=false`→`UNKNOWN`+`RTS-RES-003`；provider 抛 `Throwable`→`UNKNOWN`+诊断（不崩、不清缓存）；返回值须 `id==ref.id`、`entries` 不可变复制、每项 `amount>=0`、`unit` 与 key 匹配、`slot.storageId==ref.id`、同槽不重复、`key` 经 `ResourceKeyValidator` 通过；不合规则整份拒绝为 `UNKNOWN`+`RTS-RES-003`，不部分采信；合法快照按 `confidence`：`CONFIRMED/OBSERVED` 才可写入缓存（`observedAt` 新者胜），`UNKNOWN` 不清/不覆盖旧缓存；`cached` 只返回最近有效快照，供 UI/预览，不得作执行/到账依据。
- **线程/幂等/权限**：`StorageRegistry` 全部方法、`StorageDiscoveryService.discover`、分类器、`StorageAccessEvaluator` 的 MC 入口均 `@MainThread`；provider `read` 在主线程调用（P036/P037 若需等待同步只返回 `UNKNOWN`，不阻塞/不 sleep、不自建后台线程）；纯 `autocore` 类型/装配/判定为 `@AnyThread` 且只处理不可变值；无后台线程/定时器/磁盘/网络；目录与快照可被 UI 同线程只读，不跨线程共享可变对象。同世界/描述符/policy 重复 `discover` 产生相同候选/顺序/目录内容（`revision` 仅在 `apply` 接受时递增）；`apply` 旧修订 no-op；重复 `registerProvider` 同 id 拒绝无副作用；`unregister` 幂等；重复 `snapshot` 必触发 provider 重读（读次数递增）；`cached` 无副作用；`authorize` 无副作用、每次重询 veto（不缓存决策）；未知类别/未注册 provider 在任何时刻（含目录陈旧/无目录）都不可写；veto 只能降级；`denyProviderIds`/`allowedCategories` 不可被 veto 或缓存绕过；最终世界动作仍由 P041 窗口身份与 C02 收据确认。
## 6. 边界条件表（8 条）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 已加载单箱（已注册描述符/provider） | 目录 1 条：`CONTAINER`、`vanilla.chest`、`CONTAINER` 来源、`OBSERVED`、`READ_WRITE`；重复 `discover` `StorageId` 稳定、顺序稳定；`knownStorages` 含该 ref | `StorageDiscoveryContractTest` |
| 2 | 双箱两半均加载/仅一半加载 | 双加载→1 条、`anchor=最小坐标`、`blocks` 含两半、`at(min)`/`at(max)` 同 id、无重复计数；仅一半→不猜双箱、不合并、不列未加载半；不强制加载 | `StorageDiscoveryContractTest`、`CatalogAssemblerTest` |
| 3 | 未知 `inventoryLike` TE（无描述符） | `UNKNOWN`/`unknown`/`READ_ONLY`/`INFERRED`/`UNKNOWN`；`READ_ONLY` 策略下列出并仅可经已注册只读 provider 读取，写→`RTS-RES-003`；`EXCLUDE` 不列；不猜槽位/内容 | `StorageAccessEvaluatorTest`、`StorageDiscoveryContractTest` |
| 4 | 快照 `UNKNOWN`/未加载区块/发现部分覆盖 | 只收已加载候选；`partialCoverage=true`+`RTS-INT-007`；不强制加载；目录 `worldRevision` 取快照修订；世界修订变化后旧目录失效，不合并旧条目 | `StorageDiscoveryContractTest`、`StorageRegistryServiceTest` |
| 6 | provider 缺失/抛异常/返回 `UNKNOWN`/确认空 | 缺失/异常→`UNKNOWN` 快照+`RTS-RES-003`，不返回确认空；`UNKNOWN` 不清/不覆盖旧缓存；合法 `CONFIRMED` 空→确认空并入缓存；`cached` 仅 UI；`snapshot` 每次重读 | `StorageRegistryServiceTest` |
| 8 | AE2/LP 网络未知/未同步/多终端 | 条目 `networkKnown=false`、`UNKNOWN` 置信度、`READ_ONLY`；写→`RTS-RES-013`；不跨终端合并网络；仅 provider 确认快照可 `CONFIRMED`；未知≠空、不清旧缓存 | `StorageAccessEvaluatorTest`、`StorageRegistryServiceTest` |
| 9 | 访问判定：只读/未注册/只读 provider 上写；veto 降级/抛异常；未知企图升级 | 只读/未注册写→拒绝 `RTS-RES-003`；描述符 `READ_WRITE`+能力+策略允许→放行；veto→`DENIED/READ_ONLY` 覆盖（可降不可升）；veto 异常→fail-closed 拒绝+诊断；`UNKNOWN` 永不 `READ_WRITE` | `StorageAccessEvaluatorTest`、`StorageAccessPolicyTest` |
| 10 | 策略排除/超 `maxEntries`/目录陈旧 | 排除类别或 `denyProviderIds` 不列且写拒绝；超限→稳定排序前缀+`truncated=true`+诊断，不静默丢；世界修订变化→`knownStorages` 空、`apply` 旧修订忽略；重新发现前不返旧目录 | `CatalogPolicyTest`、`StorageRegistryServiceTest` |
## 7. 施工步骤
1. 核对 P004 `api.storage`/P029 查询接口/P030 校验器与 P025/P047 veto 接缝；确认 `StorageService` 签名、`StorageProvider` 只读语义与 `StorageId` 生成归属；不改 API。
2. 写 `autocore.storage.registry`：枚举→`StorageIdCodec`→描述符/注册表→`CatalogPolicy`→`StorageCandidate`/`CatalogEntry`/`Catalog`→`CatalogAssembler`→`StorageAccessEvaluator`/`StorageAccessVeto`/`Decision`；先写纯测试。
3. 写 `automation.storage.registry`：`StorageRegistry`（注册/路由/`snapshot` 校验/缓存/`knownStorages`/`authorize`）→`StorageDiscoveryService`/分类器/诊断；只读 P029，不直读世界。写 fake `WorldQuery`/`StorageProvider` 与 3 个 `r2Test` 类，覆盖 §6 与 C02 边界 10/15、`RTS-RES-003/013`、`RTS-MOD-010`、`RTS-INT-007`；断言未知不快照、缓存不授权、快照不缓存当读、目录陈旧不返旧值。
4. 跑 §8 命令与静态检查；记录输出并提交 PR；缺口/冲突写回执，不改契约/他人写集。
## 8. 验证命令（可复制）
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.storage.registry.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.registry.*" --console=plain
.\gradlew.bat r2Check --console=plain
Select-String -Path (Get-ChildItem src\rtsAutoCore\java\com\gtnhrts\rts\autocore\storage\registry -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|java\.io\.|java\.nio\.file"
```
期望：均 `BUILD SUCCESSFUL`；纯测试 4 类 + `r2Test` 3 类全通过、0 failed；最后一条无匹配（纯模块无 MC/旧代码/文件 IO）。**实机：未做**；`r2Test` 用 fake `WorldQuery`/provider，不启动客户端、不打开容器；真实箱子/抽屉/GT 罐/AE2 终端/LP 请求桌的发现、只读/权限与未知拒绝由 P034–P037/P041 在 GTNH 实例串联验证并记录（放置各容器→P111 仓储页/`discover`→核对分类、来源、置信度、未知只读、写拒绝；记录实例/版本/存档/日志到 PR），不得把无头结果写成实机通过。
## 9. GitHub 交付
- 分支 `pkg/P031-storage-registry`（从含 P004/P029/P030 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-storage): add storage discovery, catalog, ids and access policy`、`test(r2-storage): cover unknown read-only, stale catalog and snapshot validation`；不合并、不 force push。
- PR 标题 `[P031] 容器发现、分类、仓储目录与权限`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`。正文按 `04` §5.2：写集；分类/来源/置信度/访问规则表；`StorageId` 编码与双箱/网络/玩家背包规则；与 P004/P029/P030/P034–P037/P041/P047/P025/P111 接缝；`StorageRegistry` 对 `StorageService` 的实现；命令输出；实机未做+步骤；偏离/未解决。
## 10. 红线与回执
- 红线：只写 §3；不改 `rtsApi`/C02、不另造 `StorageService`/`StorageProvider`/`StorageSnapshot` 别名；不读容器内容、不点击/开窗、不猜槽位；不把未知/未注册/陈旧目录升级为可写；不合并未知网络、不把缓存/预览当事实或可用量；不把 `UNKNOWN` 当确认空；不写世界/容器/文件/缓存到磁盘/日志；纯模块不 import MC/旧代码/文件 IO；不建线程/静态可变状态；不写 UI/团队/服务端；不写占位选择、不写工期。回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令/通过数；实机未做+步骤；偏离/未解决；`NEED_SHARED_CHANGE`：① P029 无 `TileEntityQuery`/`inventoryLike` 或加载态；② P030 无 `ResourceKeyValidator`；③ P014/P028 无 `StorageRegistry` 装配与 provider 卸载钩子；④ P047/P025 未提供 veto 接口（目录与默认只读可先行，写入前必须接入或维持只读）。给后继：P032/P042/P043 只经 `StorageService.snapshot` 与 `authorize`（写前必查），按 `StorageRef`/`SlotRef` 操作；P034–P037 用 `StorageIdCodec` 与描述符注册；P111 只读 `StorageCatalog`/`cached`（标观察时间/置信度）并发刷新命令，不用缓存当库存事实；P041 仍以窗口身份/收据为最终确认。
