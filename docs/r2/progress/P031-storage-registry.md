# P031 · 容器发现、分类、仓储目录与权限 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `5faad54`**（最终 clean 分支 `pkg/P031-storage-registry @ 6761aed`，已同步至合法最新代码基线 `42d82b7` 含 P050/P104/P130/P141；最终提交 `f0f1b5a` feat / `d360fa1` test / `6761aed` docs，取代较早fcba431上本地短链2f51178/3b2faee/bf75fed；2026-12-25 09:48 总控复核合入；`git diff 42d82b7..HEAD` 37路径=35 §3源码/测试+fakes+2docs(P031交接/README)，无P104/46ef历史/无lang；独立ASCII镜像在最新主线实际 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 2m15s，**643 PASSED/0 FAILED** = 纯测试577（既有P141后554 + P03123：CatalogPolicy5/CatalogAssembler6/StorageIdCodec5/StorageAccessEvaluator7；140纯套件bad0，P016 ArchUnit/语言/源码守卫全绿）+ r2Test66（既有50 + P03116：DiscoveryContract6/RegistryService4/AccessPolicy6；全部套件bad0）；与桃酥定向23/16一致无回归）。并发事故已审计收敛：年糕误写已叫停无commit，P031最终实现由桃酥唯一owner承担；P029 scope/UUID缺口等caveat保留交接待后继，非阻断。
- 分支 / worktree：`pkg/P031-storage-registry` @ `.agents/worktrees/P031-storage-registry`
- **合法基线（最终同步）：`rewrite-v2@42d82b7`（已含 P050/P104/P130/P141 合入；最终diff只P031写集；无 P104/46ef2b6 试合历史）**。
- 执行者：桃酥（dsh-4）；本包唯一 owner。
- 提交：`2f51178 feat(r2-storage): add storage discovery, catalog, ids and access policy`（26 生产文件）、`3b2faee test(r2-storage): cover unknown read-only, stale catalog and snapshot validation`（7 测试类 + 2 fakes）、docs 本交接/README。
- 最后更新：2026-12-25 09:42（Asia/Hong_Kong）
- **实际写集（严格 §3，35新增文件）**：`src/rtsAutoCore/java/com/gtnhrts/rts/autocore/storage/registry/**` **17**；`src/rtsAutomation/java/com/gtnhrts/rts/automation/storage/registry/**` **9**；`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/storage/registry/**` **4**；`src/test/java/com/gtnhrts/rts/automation/storage/registry/**` **3 测试 + fakes/FakeStorageProvider.java、FakeWorldQuery.java 2**。**§3 无资源/语言文件**（此前进度误写 `automation.storage.registry.lang` 已删除；不新增/不改任何资源/构建/API/main/旧源码/旧测试）。

## 交付内容

### pure `autocore.storage.registry`（17，零 MC/Forge/Gson/旧代码/IO/线程）

- 枚举：`StorageCategory` 7 值；`StorageAccessMode` 只降 `min`（DENIED<READ_ONLY<READ_WRITE，实际枚举名完整）；`StorageCapability` 7；`StorageIntent` READ/WITHDRAW/DEPOSIT（`requiredCapability/isWrite/writes`）；`UnknownStorageAccess` READ_ONLY/EXCLUDE。
- `StorageProviderDescriptor`：providerId `[a-z0-9_.-]+` 且 `unknown` 保留；category 非 UNKNOWN；maxAccess 非空；不可变 caps/规则；blockIds 规范为小写 `modid:name`；**tileTypeIds 保留大小写**（P029 `TileEntityIdentity.typeId` 是 Forge `Class.getName()`，不可 lower；空/空白拒绝）。`ProviderDescriptorRegistry`：first-wins，重复 providerId/跨 provider 的 block 或 tile 规则冲突/空 owner 拒绝后者并 RTS-MOD-010（字段 provider_id/owner_module/reason/message_key，无原始数据）；`find/all/ownerOf/matching(blockId,tileTypeId)` 返回不可变，`matching` 先高 priority 再 providerId 升序，未命中/空输入空列表；unregister 幂等清规则。
- `CatalogPolicy`：标准 `8/512/256/includePlayerInventory=true/all categories/READ_ONLY/空deny`；scanRadius∈[0,16]、正上限且 entries≤candidates、非空 allowed；denyProviderIds 规范小写并验证 providerId。`StorageCandidate`：anchor 必须属于 blocks，blocks 防御复制排序去重，providerId 模式、caps 不可变、networkKey/reasonCode null或非空白、observedAtTick≥0。`StorageCatalogEntry`/`StorageCatalog`：全不可变；entry.ref.id==id、anchor∈blocks、blocks 排序去重；catalog entries 按 `(anchor.x,y,z, providerId, id)` 稳定排序、诊断码去重排序；`find(id)`、`at(BlockPos/WorldPos)`（双箱/多格 blocks 命中同 id）、`withProviderRegistered`。`withDiagnosticCode` 便利。
- `StorageIdCodec`：SHA-256 域分离长度前缀（`gtnhrts-r2/storage-id/v1`+类型标签+字段），仅输出 `st1:`+前32小写hex；`forBlock(scope,dimension,candidate)`、`forNetwork(scope,dimension,anchor,providerId,networkKey)`（key 必须非空白）、`forPlayerInventory(scope,dimension,UUID)`；同输入稳定，scope/dim/anchor/provider/networkKey 任一不同则不同（UUID/玩家隔离），输出不含明文坐标/地址/scope；非法空白/空 key IAE。
- `CatalogAssembler.assemble(scope,dimension,worldRevision,observedAt,catalogRevision,candidates,policy,descriptors,partialCoverage)`：纯装配不改入参；按稳定候选序过滤 allowedCategories、denyProviderIds、UNKNOWN+EXCLUDE；unregistered→READ_ONLY、caps只留READ、providerRegistered=false、reason003；UNKNOWN恒READ_ONLY；descriptor maxAccess 与候选 access取 min、caps交集；networkScoped/requiresNetworkIdentity 且无 networkKey→UNKNOWN confidence/READ_ONLY/reason013；未知类别/不一致 reason003。ID：player.inventory+UUID networkKey→forPlayerInventory；networkScoped/AE2/LP且有key→forNetwork；其余 forBlock。按 StorageId 去重：同 provider/category 且 blocks 重叠或六邻接（曼哈顿1）→合并 union blocks/锚最小坐标/caps交集/access只降/confidence取低/observed取新；否则/冲突保留先到并加 RTS-MOD-010。排序后超 maxEntries 取前缀、truncated=true、加 RTS-INT-007；partialCoverage=true 加 RTS-INT-007；不读世界。
- `StorageAccessDecision(allowed,effectiveMode,reasonCode,messageKey)` 不可变（规范 null→空串；`allow/deny` 工厂）；`StorageAccessVeto.veto(entry,intent,tick)` Optional；`StorageAccessEvaluator(diagnostics)`：
  - 先判 `!entry.providerRegistered || descriptor==null` → 任意意图拒绝 DENIED003；descriptor category 与 entry 非UNKNOWN不一致→003；entry.access.min(desc.maxAccess)==DENIED→003。
  - READ 需 entry+descriptor 都含 READ 能力，否则拒绝；允许时 effective=entry/descriptor min（可能 READ_ONLY/READ_WRITE）。
  - 写：未注册/未知/descriptor非READ_WRITE→003；networkScoped或requiresNetworkIdentity 且 !entry.networkKnown→**013**（优先于 READ_ONLY access）；所需 WITHDRAW/DEPOSIT 能力须两侧均含，否则003；entry.access非READ_WRITE→003；否则允许 READ_WRITE。
  - 仅基础允许后依次询 veto：空 Optional继续；首个非空生效；effective=min(base,decision)，仅当 decision.allowed且意图足够（READ需非DENIED；写需READ_WRITE）才允许，否则拒绝并保留 decision.code/message（空则003/denied）；veto 抛 Throwable（ThreadDeath 重抛）/返回 null/不提供 sink→fail-closed DENIED003 + 脱敏诊断 reason=vetoFailed/vetoReturnedNull；后续 veto 不再询；不能升级/绕过 deny/cap/只读。

### automation `automation.storage.registry`（9，主线程只读路由/发现）

- 注：本包自动化骨架由误入的年糕在 09:06–09:09 写初稿，桃酥已逐文件审查/修正并承担最终实现责任；仅采用经核验代码。
- `StorageRegistry implements StorageService`：构造 `(WorldQuery,DiagnosticSink)` / `(WorldQuery,ProviderDescriptorRegistry,DiagnosticSink)`；实例级描述符/provider/catalog/最近有效快照，无静态状态/持久化。`registerProvider(provider,descriptor,ownerModule)` 返回 boolean：providerId必须一致、owner非空、不与已有 provider/描述符规则冲突；冲突拒绝后者并诊断 RTS-MOD-010（不抛领域异常），成功后刷新已有目录 providerRegistered。`unregisterProvider` 幂等 boolean，移除 provider+descriptor规则，不删目录条目，对应条目 providerRegistered=false/READ_ONLY/caps空/reason003。
- `apply(DiscoveryResult)`：仅接收 incoming.worldRevision ≥ live `worldQuery.revision()` 且 ≥ 当前 catalog.worldRevision，否则忽略+003诊断返回false；接受后 catalogRevision 严格递增、保留 incoming entries/diag+result.diagnostics 并 refresh providerRegistered；新 worldRevision/scope/dimension 清除旧预览缓存。`catalog()` Optional。
- `knownStorages()` 仅当 catalog.worldRevision==live revision 返回不可变 refs；catalog缺失/陈旧/world revision异常返回空并诊断，不返回旧目录。`providerFor(StorageId)` 仅当前目录条目注册且 provider.supports(ref) 返回 provider，否则抛 `StorageRegistryException(code仅 RTS-RES-003/013,messageKey,args不可变)`。
- `snapshot(StorageRef[,tick])` 每次必调 provider.read（不把缓存当事实）：ref须为当前目录已注册/匹配 provider 且 supports；缺失/不支持/读抛 Throwable→UNKNOWN snapshot（entries空、diag含003）+诊断，不崩。返回逐项整份校验：null/错id/重复槽/foreign slot/amount<0/unit≠key.unit/key未过 P030 ResourceKeyValidator均整份拒绝为UNKNOWN003，不部分采信。合法 CONFIRMED/OBSERVED 才缓存且仅 `observedAt >= prior` 覆盖；UNKNOWN/ESTIMATED不缓存不清；CONFIRMED空 entries是确认空并缓存，UNKNOWN永不伪装确认空。`cached`只返最近有效预览不授权；实际执行/收账仍应新读 snapshot/收据（本包不实现转移）。
- `StorageRegistryException extends IllegalStateException`：仅RTS-RES-003/013、messageKey、args不可变。
- `DiscoveryResult(catalog,diagnostics)` 不可变；`StorageClassification(category,providerId,source,confidence,accessMode,caps,networkKey,reason)` 不可变；`StorageClassificationRegistry(descriptors)` 薄封装共享规则；`DefaultStorageClassifier`：仅 loaded BlockView；按描述符规则匹配→category/Source（CONTAINER→CONTAINER, MACHINE/TANK→MACHINE, AE2_TERMINAL, LP_REQUEST_TABLE, PLAYER_INVENTORY）；普通 OBSERVED+descriptor maxAccess/caps；networkScoped/requiresNetworkIdentity→UNKNOWN/READ_ONLY/reason013（发现无网络身份源，fail-closed）；无描述符但 loaded tile.inventoryLike→UNKNOWN/`unknown`/INFERRED/UNKNOWN/READ_ONLY/{READ}/reason003；其它不列。
- `StorageDiscoveryService` 构造默认 `(WorldQuery,WorldTileEntityQuery,DiagnosticSink)`、显式scope string、以及 `(WorldQuery,WorldTileEntityQuery,Function<ViewScope,String>,DiagnosticSink,ProviderDescriptorRegistry)`（应与 StorageRegistry 共用 descriptors）。`discover(ViewScope,CatalogPolicy,tick)`：有效查询半径=min(view.radius,policy.scanRadius)（不扩大调用方范围）；只经 WorldQuery.snapshot + WorldTileEntityQuery.tilesIn，失败/维度不一致闭锁空目录partial+INT007；只收 loaded blocks，unloaded/observation ESTIMATED/UNKNOWN/tile query异常→partialCoverage+诊断003/INT007；按 (x,y,z) 稳定枚举；相邻（上下左右+XZ）同blockId同provider/category且均loaded的两半合并一候选 blocks(最小anchor)，仅一半不猜不合；不强制加载。`player.inventory` 在 includePlayerInventory 且 snapshot.player 非空时加入 READ_WRITE/{READ,WITHDRAW,DEPOSIT,PLAYER_SLOTS}/OBSERVED/Source.PLAYER_INVENTORY；候选按anchor/provider/blocks排序，超maxCandidates截断标记partial+INT007；调用纯 assembler，诊断去重后返回 DiscoveryResult 并经 Diagnostics 发稳定 code events。`discover` 不自动 apply/不读容器/不开窗。
- `StorageDiscoveryDiagnostics`：仅稳定 code/messageKey/固定 moduleId/session/fields{code}，异常吞不影响发现；`StorageDiscoveryService` 默认view-scope键为 `view:<sha256(dim+center+radius)前32hex>` 不透明，不暴露坐标；生产调用应注入真实 C09 scopeKey。

## 验证证据（TEMP ASCII 镜像，合法基线）

> 最终镜像 `%TEMP%\gtnhrts-r2-p031-legal`：`git archive fcba431` + P031 §3源码覆盖；新 ASCII GRADLE_USER_HOME（由已填充缓存复制，前晚旧TEMP home权限只读故用新目录）；JDK25 daemon/Azul17；未改构建/版本、未正式打包/安装。源码hash与最终worktree核对。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 纯核心/自动化编译 | `gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --no-daemon --console=plain` | BUILD SUCCESSFUL；完整r2Check中实际重编全部模块（含AutoCore/Automation）成功 |
| P031 定向纯测 | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.storage.registry.*" --no-daemon --console=plain` | **BUILD SUCCESSFUL；4类23/23 PASSED**：CatalogPolicyTest **5**、CatalogAssemblerTest **6**、StorageIdCodecTest **5**、StorageAccessEvaluatorTest **7**；0 fail/error/skip |
| P031 定向头less | `gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.storage.registry.*" --no-daemon --console=plain` | **BUILD SUCCESSFUL；3类16/16 PASSED**：StorageDiscoveryContractTest **6**、StorageRegistryServiceTest **4**、StorageAccessPolicyTest **6**；0 fail/error/skip（fake WorldQuery/TileQuery/Provider，不启动客户端/容器） |
| 整树 r2Check（合法fcba） | `gradlew.bat r2Check --no-daemon --console=plain` | **BUILD SUCCESSFUL in 2m20s**；rtsPureTest **127 classes / 541 tests**（基线518+P03123）；r2Test **12 classes / 45 tests**（基线29+P03116）；全0 failures/errors/skipped；包含 P016 ArchUnit（P031纯A4闭包/依赖合法）、语言/源码守卫、既有回归全绿。 |
| 尝试失败/非法基线记录 | 之前46ef2b6镜像 `r2Check` | 唯一失败 `UiBoundaryArchTest.ui1...` 8项均为P104 `UiStateRepository→core.store.DataStore/StoreHandle`，与P031无关；合法fcba431（无P104试合）后整树全绿。46ef不是合法主线，本分支已重置无P104历史/文件。 |
| 静态 | `Select-String`/git diff/清单 | 生产17+9+纯测4+test3+fakes2=35文件，全部§3；pure `autocore.storage.registry`无MC/Forge/旧`com.gtnhrts.*`/IO/Gson import；无静态可变状态/线程/定时器/网络；automation只读API/无文件/CI/构建修改。 |
| 实机 | — | **未实机/未启动客户端**；真实 vanilla chest/double chest/TE Inventory/GT tank/AE2/LP 容器、真实存储内容、真实点击/窗口仍由 P034–P037/P041 实机串联；本包仅P029快照+TE元数据分类/fake provider。 |

## 覆盖与边界（包说明 §6）

- #1 已加载单箱已注册 descriptor+provider：DiscoveryContract `loadedRegisteredSingleChest...` 断言 stable id/order/CONTAINER/OBSERVED/RW/providerRegistered、重复discover同id/序；RegistryService `registrationRoutes...` 注册/apply/known/providerFor；CatalogAssembler单测映射。
- #2 双箱：DiscoveryContract `doubleChest...` 两半 loaded 相邻不同facing state仍合并1条 anchor min/at两半同id；仅一半loaded不猜、不列未加载半、partial INT007；Assembler同id合并/去重大量断言；服务双半只一条候选。
- #3 未知 inventoryLike：DiscoveryContract `unknownInventoryLike...` 无descriptor→UNKNOWN/unknown/READ_ONLY/INFERRED/UNKNOWN/003，EXCLUDE不列，普通非inventoryLike不列；AccessEvaluator unknown/只读/未注册写全拒003、读需能力；Assembler+caps限制。
- #4 UNKNOWN/未加载/失败/修订：DiscoveryContract `partialSnapshot...`、`doubleChest...` unloaded；RegistryService `staleCatalog...` knownStorages陈旧空/旧apply拒绝/新rev替换/清旧缓存/world revision failure；Assembler truncated/partial标志。
- #6 provider 缺失/抛Throwable/null/错id/重复槽/foreign slot/非法key/UNKNOWN/确认空：RegistryService `snapshotAlways...` 每次重读、CONFIRMED/OBSERVED单调缓存、旧观测不覆盖、UNKNOWN不清、CONFIRMED空合法；`missing...` 全错误场景UNKNOWN003不覆盖baseline、不支持不read；AccessPolicy cached不授权。
- #8 AE2/LP 网络未知：Assembler `networkScoped...` 无key→networkKnown=false/UNKNOWN/READ_ONLY/013，不同networkKey不同ID且同key稳定；AccessEvaluator `networkScoped...` 写013/读READ_ONLY允许；真实AE/LP未实现/未实机。
- #9 访问判定：EvaluatorTest RW all allowed、只读/descriptor只读/未注册/缺cap/写能力/read能力/未知/DENIED；veto降级/不允许升级/首个非空/空继续/异常或null fail-closed诊断；AccessPolicy registry集成 authorize+veto+clear+异常无原文+denyProvider exclusion+cached preview不能授权。
- #10 排除/超entries/陈旧：CatalogPolicy/Assembler/CatalogAssembler truncation；AccessPolicy `cachedPreview...` stale known空/write拒/read只读、旧apply fail；RegistryService stale清cache revision。
- 其它自测：CatalogPolicy标准/非法边界/描述符标准化/重复/优先级/unregister；StorageIdCodec全部字段敏感性/UUID/空白；StorageCandidate非法anchor/空blocks/坏provider/caps null；StorageCatalogEntry/Report准入；AccessMode min/allowsWrite；StorageRegistryException仅003/013参数不可变等由上述测试覆盖。

## 偏离、已知限制 / NEED_SHARED_CHANGE、给后继

1. **并发施工事故（已处置）**：年糕因总控误确认于09:06–09:09/至09:19:16误写本worktree；总控09:17纠偏正式确认P031唯一归桃酥、年糕停手转P050，豆沙/杏仁确认未参与。桃酥保留现场审计混合文件，按P031契约重写/修正纯核心与automation，保留合适骨架但全部对最终代码负责；不存在第二owner/未提交他人独立设计。中途曾基于非法试合P104的46ef2b6（UI1失败）验证，随后按总控要求保留untracked源并 `git reset --hard fcba431`，再在合法基线独立洁净镜像完成最终r2Check全绿。最终diff仅fcba431后P031，无46ef/P104内容。
2. **P029 PlayerView 无 UUID（NEED_SHARED_CHANGE，安全替代）**：契约玩家背包候选需 stable scope-bound player ID；`StorageDiscoveryService` 当前以 `UUID.nameUUIDFromBytes("gtnhrts-r2/player-inventory/v1:"+scopeKey)` 作为 `networkKey`，`CatalogAssembler` 调 `StorageIdCodec.forPlayerInventory(scope,dim,UUID)`。结果稳定、按scope/dimension隔离、不泄露玩家名，但不是实际 MC 玩家UUID；若P014/P029后续注入真实本地player UUID应扩展适配端口（不改API canonical编码）。默认 scopeKey 为 view-scope哈希，生产应用需用现有构造注入真实C09 scopeKey。
3. **网络身份发现缺口**：P029快照/TE Identity只给pos/blockId/typeId/inventoryLike，不含 AE2/LP 网络ID/同步态；默认发现对所有 networkScoped/requiresNetworkIdentity 候选 fail-closed READ_ONLY+UNKNOWN+013。P036/P037 必须以真实网络适配器提供身份/只读provider并重发现/确认快照；本包不解析网络/不猜。
4. **未知 inventoryLike 只列不可读**：无descriptor的 `inventoryLike` TE分类 `UNKNOWN/unknown/READ_ONLY/INFERRED/UNKNOWN` 可列于目录；但 `unknown` providerId保留不可注册描述符，`StorageRegistry.snapshot` 对它返回 UNKNOWN003，实际读取需未来只读通用provider/P036/P037适配器（`Facade`/seam）；绝不将其当空/0或写可读。纯 `StorageAccessEvaluator` 若给合法注册只读描述符可放行读；服务默认fail-closed。
5. **P047/P025 veto接缝**：`StorageAccessVeto`与`StorageRegistry.registerVeto/clearVetoes/vetoes`已提供，默认未挂任何工作区/权限实现；无veto时仅按描述符能力/只读策略判，写的最终窗口身份/玩家权限/收据确认仍必须由P047/P025/P041执行层接入 veto并核对。`cached`仅UI预览、不授权/不作到账依据；执行取料只允许EXACT由P032/P017承接。
6. **内部签名自定**：`StorageAccessDecision` allow/deny重载、`StorageCatalog` lookup/at WorldPos便利、`ProviderDescriptorRegistry` String/ModuleId owner overload、`StorageRegistry.registerProvider/unregisterProvider`返回boolean、`catalog()`Optional、`snapshot(ref,tick)`额外公开；`StorageClassification`字段形态与`StorageClassificationRegistry`薄封装、`DefaultStorageClassifier`静态classify返回Optional；`StorageRegistryException`拒绝MOD010（注册冲突只诊断/boolean，不抛该异常）。这些非rtsApi冻结类型，后继按本分支最终签名消费。
7. **规则细化**：`StorageAccessMode`实际枚举声明顺序 DENIED,READ_ONLY,READ_WRITE（数值rank语义与冻结名一致，只降不升）；blockIds小写规范化、tileTypeIds保留精确大小写；`CatalogAssembler`相邻合并接受曼哈顿1（水平/垂直），服务只水平四邻；caps合并交集、access只降、confidence取低；diagnosticCodes去重排序；truncated复用了RTS-INT-007而非新码；注册/授权/快照诊断只稳定code/provider_id/storage_id/reason/message_key，无NBT/异常消息/地址。
8. **未集成/未实机**：不改P014/P028工厂；StorageRegistry实例由后续装配层创建并注册StorageService，模块禁用调用unregisterProvider；无持久化/跨会话/跨重启缓存；无真实容器读取、无GUI/点击、无AE2/LP/GT罐/抽屉专用实现、无网络/线程/磁盘。真实容器/显示/矿辞等由后继包/实机按§8步骤验证；本轮无正式打包/安装/改版本。

## 回执

```text
P031 完成回执（桃酥）
- 结论：DONE_WITH_CAVEAT（完整§3实现+定向23纯+16 r2Test+合法基线整树r2Check全绿；待总控复核）
- 写集：35新增文件=autocore.storage.registry17 + automation.storage.registry9 + rtsPureTest4 + src/test3 + fakes2（§3无资源/语言）；提交2f51178（26生产）、3b2faee（9测试/fake）、docs；分支基于合法fcba431，无P104/46ef历史或文件
- 验证：合法fcba归档+§3覆盖TEMP镜像 r2Check --no-daemon BUILD SUCCESSFUL 2m20s；rtsPureTest 127套件/541 tests/0 fail/error/skip（基线518+23）；r2Test12套件/45 tests/0 fail/error/skip（基线29+16）；compile全部模块成功；P016 ArchUnit/language/source全绿
- 实机：未做；无客户端启动、无真实vanilla/AE2/LP/GT容器访问；r2Test仅fake WorldQuery/TileQuery/Provider；真实类型/实机由P034–P037/P041等追测
- 偏离/NEED_SHARED_CHANGE：①并发误写已由总控纠偏归桃酥，合法fcba重建；②P029 PlayerView无UUID→scope派生稳定player键；③网络身份无源→network provider fail-closed；④unknown inventory-like仅列/读003，需通用只读provider；⑤veto/persistence/真实容器未接；⑥内部签名/规则细化见交接§偏离
- 给后继：P032/P042/P043只经 StorageService.snapshot + StorageRegistry.authorize（执行仅EXACT/收据确认）；P034–P037用 StorageRegistry.registerProvider+descriptor（tileTypeIds精确类名）与StorageIdCodec；P111只读catalog/cached预览+显式discover刷新；P047/P025实现StorageAccessVeto仅降级；P014/P028装配创建registry并注册StorageService/卸载调用unregisterProvider
```
