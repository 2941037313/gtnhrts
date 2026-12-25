# P117 · 矿脉/油田数据、证据与扫描 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `d3e396a`**（最终clean分支 `pkg/P117-explore-data @ f769e85`，提交 `471060e`/`0fe3ed8`/`f769e85`；2026-12-25 11:08 总控复核合入；最新含P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAddonsJava r2Check --no-daemon` BUILD SUCCESSFUL 1m51s，**850 PASSED/0 FAILED** = 纯测试676（既有667+P1179：EvidenceGrade3/SurveyStore6；160纯套件bad0，P016 ArchUnit/语言/源码守卫全绿）+ r2Test174（既有148+P11726：SurveyStoreImpl9/SurveyCodec5/SurveyMigrator3/ChunkActivityGate+Scanner5/VisibleOreFinder4）；与糖包旧基线611+125=736一致无回归。diff31路径=API api.exploration11+addons.exploration9+双语exploration.lang2+纯测2+src/test6+交接，仅本包。**总控裁决**：①§2引用而§3清单漏列的 `OreVision.java` 由糖包在 `api.exploration` 同族补齐，接受必要写集偏离；②C09 Kinds尚无`survey` kind且P117不改P009/C09：保留真实NEED_SHARED_CHANGE，装配层必须调用 `SurveyStoreImpl.registerKind(kindRegistry)`/注册kindSpec(SOLO/MULTIPLAYER、dimensioned、QUARANTINE、owner exploration、moduleNamespace、16MiB、2backups)，未注册时不得伪称持久化可用；③rtsAddons不在pureOutputs：纯测仅API模型EvidenceGrade/SurveyStore6放rtsPureTest，DataStore-backed Store/Codec/Migrator等按src/test用r2Test，OptionB，未私改构建；④未实机，真实GTNH存档可见矿/未加载/跨维度未验证，扫描仅WorldSnapshot无种子/加载；P120需经recordPredictedBatch保持预测与实测分离，P144旧oresim数据须作为PREDICTED历史导入不升实测；接口SurveyStore/OreVision/WorldOreScanner/ChunkActivityGate供P118/P119/P120/P144；未挂模块类/装配，未实机/未打包/无独立reviewer仅总控复核)
- 分支/worktree：`pkg/P117-explore-data` @ `.agents/worktrees/P117-explore-data`
- 执行者：糖包（dsh-z122b）；任务归属：总控山楂最终确认 P117 为唯一任务
- 基线：`rewrite-v2@3b09bd4`（含 P033 合入的 `b89e1bc`、P130/P131/P032/P031/P050 等；代码树 `efd587b`）
- 提交：`471060e feat(r2-exploration): add survey evidence model, bounded scanner and persisted store`（生产+语言，22 文件）；`0fe3ed8 test(r2-exploration): cover evidence separation, bounded scans and depletion recheck`（测试，8 文件）；本交接 docs 提交
- 最后更新：2026-12-25 11:05（Asia/Hong_Kong）
- 写集（共 30 代码/测试/语言文件 + 本交接）：
  - `src/rtsApi/java/com/gtnhrts/rts/api/exploration/` 11：`EvidenceGrade`、`DepositKind`、`Deposit`、`OreEvidence`、`ScanScope`、`ScanRequest`、`ScanResult`、`SurveySnapshot`、`SurveyStore`、`OreVision`、`package-info`
  - `src/rtsAddons/java/com/gtnhrts/rts/addons/exploration/` 9：根 `package-info`；`data/{SurveyStoreImpl,SurveyCodec,SurveyMigrator,package-info}`；`scan/{WorldOreScanner,VisibleOreFinder,ChunkActivityGate,package-info}`
  - `src/rtsPureTest/java/com/gtnhrts/rts/test/addons/exploration/{EvidenceGradeTest,SurveyStoreTest}.java` 2
  - `src/test/java/com/gtnhrts/rts/addons/exploration/` 6：`data/{ExplorationFixture,SurveyStoreImplTest,SurveyCodecTest,SurveyMigratorTest}`；`scan/{ChunkActivityGateTest,VisibleOreFinderTest}`
  - `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/exploration.lang` 2
- 未改：其它包、API 其它命名空间、构建/Gradle/CI、VERSION/package.ps1、旧源码、main、共享语言/配置、共享 worktree；未改 `docs/r2/progress/README.md`（总控维护）。

## 公开 API（FQCN 前缀 `com.gtnhrts.rts.api.exploration`）

- **`EvidenceGrade`**：`MEASURED, INFERRED, PREDICTED, DEPLETED, UNKNOWN`；`mayTarget()` 仅 MEASURED 为 true；`requiresRecheck()` 仅 DEPLETED；`isPrediction()` 仅 PREDICTED。其它等级即使有坐标/样本也不能作为 P118 挖掘目标。
- **`Deposit`**：`id, kind, dimension, bounds(ScanScope), oreKey, fluidKey, grade, samples, firstSeenTick, lastSeenTick, source, pressureKpa, yieldMbPerTick, modelId, modelVersion, modelDigest, depletionReason`。VEIN 仅 oreKey；OIL_FIELD 仅 fluidKey，可带有限非负压力/产量（按 grade 分层）。MEASURED/INFERRED/DEPLETED 要求 samples≥1；PREDICTED 必须同时带非空 modelId/modelVersion/modelDigest 且 samples≥0；非预测不得带模型来源；仅 DEPLETED 可带 depletionReason。`primaryKey()` 返回矿/流体键；`withDepleted/withMeasured` 生成不可变副本。
- **`OreEvidence`**：`id, depositId(可空), dimension, pos, oreKey, grade, confidence, samples, observedAtTick, worldRevision, source, playerId(可空)`。UNKNOWN 不接受；MEASURED 必须 samples≥1 且 CONFIDENCE∈{CONFIRMED,OBSERVED}；INFERRED 必须 samples≥1 且只允许 ESTIMATED（不能冒充实测）；DEPLETED 仅 CONFIRMED 且 samples 可为 0（0 才可作耗尽复查）；未关联矿体的扫描 hit 允许 depositId=null。
- **`ScanScope`**：闭区间轴对齐盒 `[min..max]`（六 int，min≤max）；`between` 归一化、`at` 单格；`volume()` 防溢出饱和 Long.MAX；`contains(BlockPos/ScanScope)`、`intersects`、`intersection`。维度由外层对象携带。
- **`ScanRequest`**：`scope(ScopeId), dimension, box, includeLoadedOnly=true, maxBlocks`；scope 仅 SOLO/MULTIPLAYER；`DEFAULT_MAX_BLOCKS=16384`、`HARD_MAX_BLOCKS=1048576`；`of(scope,dim,box[,maxBlocks])` 默认 loaded-only。R2 扫描器始终只读已加载快照块；`includeLoadedOnly=false` 也不加载/不读取未加载块，只保留显式参数语义。
- **`ScanResult`**：`scope(String canonical), dimension, box, observedAtTick, worldRevision, maxBlocks, consideredBlocks, scannedBlocks, skippedBlocks, unloadedBlocks, budgetExhausted, complete, hits, diagnostics`。不变式：`scanned+skipped+unloaded=considered`；`considered=min(box.volume,maxBlocks)` 由扫描器满足；`budgetExhausted` 必须恰好消费 maxBlocks；`complete` 当且仅当未耗尽、无 skipped/unloaded、considered==box.volume（完整覆盖才为真）；hits 为 MEASURED、在盒内/同维、按 `(x,y,z,id)` 排序；diagnostics 去重排序。`DIAG_BUDGET_EXHAUSTED/ DIAG_UNLOADED_SKIPPED/ DIAG_LOADED_UNREADABLE` 三个稳定码；`isCompleteCoverage()`、`coversFully(requested)`。
- **`SurveySnapshot`**：`scope, dimension, revision, deposits, evidence, scans`，全部不可变、按 id/坐标稳定排序；同维；receipt id 唯一；evidence 若带 depositId 必须指向存在矿体且 pos 在 bounds 内；scan scope/dimension 对齐。`empty(scope,dim)` rev0；`deposit(id)`、`evidenceFor(id)`、`depositsIn/evidenceIn/scansIn(box|null)`、`isFullyScanned(box)`（某条 complete scan 包含查询盒）、`completeScanAreas()`、`needsRecheck(nowTick,intervalTicks)`（仅 DEPLETED 且 `now-lastSeen≥interval`）、`latestObservedAtTick()`、`latestWorldRevision()`。
- **`SurveyStore`**（SOLO/MULTIPLAYER world scope）：`snapshot(scope,dim,box|null)`、`snapshot(scope,dim)`；`recordMeasured(scope,Deposit[,List<OreEvidence>])`；`recordInferred(...)`；`recordPredictedBatch(scope,List<Deposit>)`（P120 专用）；`recordScan(scope,ScanResult)`；`markDepleted(scope,dim,depositId,reason,tick,recheckEvidence)`；`needsRecheck(scope,dim,nowTick,intervalTicks)`。所有写操作返回**已保存的下一 revision 快照**；失败抛异常且旧快照/旧文件保持。
- **`OreVision` / `OreVision.VisibleOre`**：`visibleOres(WorldSnapshot,ScanScope)`；`VisibleOre(pos,oreKey,exposedFaces(Set<BlockFace> 非空不可变),observation)`。实现类 `VisibleOreFinder` 构造时注入 `Predicate<BlockView> oreMatcher`（只读 blockId/tags）；仅已加载、可读、实际命中的矿块，且至少一个邻居存在、已加载、可读且 `blocksSight=false` 才返回；未知/缺失/未加载邻居不得算暴露面。返回按 `(x,y,z,oreKey)` 排序；不用可达性/寻路，由 P118 自己核可达与站位。

## 实现

### DataStore 持久化（`addons.exploration.data`）

- `SurveyStoreImpl`
  - `KIND="survey"`、`NAME="survey"`、`DATA_VERSION=1`；`key(scope,dim)=DataKey(scope,dim,"survey","survey")`，经 `KindSpec(kind=survey, scopes={SOLO,MULTIPLAYER}, dimensioned=true, policy=QUARANTINE, ownerModule="exploration", moduleNamespace=true, maxBytes=16MiB, keepBackups=2)` 落到 `config/gtnhrts/r2/modules/exploration/<scope>/d<dim>/survey/survey.rtsd`（测试断言真实路径）。
  - 构造仅 `(DataStore)`；`kindSpec()` 与 `registerKind(KindRegistry)` 供装配显式注册（不偷改共享 P009/C09 注册表）。没有静态可变状态；加载/保存都由 `StoreHandle` 做原子/CAS/备份；每次 mutate 重新 load，保存失败不更新内存。
  - 保存 CAS checksum 由公开 `SurveyCodec.encode` → `CanonicalJson.bytes` → `EnvelopeCodec.sha256` 按 P009 同法派生（不调用私有文件/字段）。`recordMeasured/recordInferred` 成功后 revision+1；完全同值/同证据重复调用不写不涨 rev；`recordScan` 相同结果幂等。
  - `recordMeasured/Inferred`：校验 deposit grade 与入口一致、evidence 全部同 grade/同 depositId/同矿键/边界内/在 deposit seen tick 区间内、evidence 条数≤samples；已有同 id 仅同 grade 可更新（firstSeen 取较早、lastSeen 非递减、samples 取最大、保留或更新压力/产量读数），DEPLETED 仅允许由更新 tick 的 MEASURED 观测恢复；其它跨等级（含用实测覆盖预测或推断）直接拒绝。同 id 不同 kind/dim/bounds/key 拒绝；同 id 不同 payload evidence 拒绝，同证据重放幂等。INFERRED 与 MEASURED 同位可并存但必须不同 id。
  - `recordPredictedBatch`：非空、全 PREDICTED、单批同 dimension、批内 id 不重复；任一条与已有 MEASURED/INFERRED/DEPLETED/UNKNOWN 同 id 整批拒绝、零变化；仅允许替换已有 PREDICTED。整批校验后一次 `StoreHandle.save` 原子提交、revision 只+1；相同重放不改。无模型来源/带 seed 的伪造由 P120 管；本层只接受 `Deposit` 的显式 modelId/modelVersion/modelDigest。
  - `recordScan`：scope 必等于目标 scope；partial 也存储为覆盖事实但 `complete=false`；hits 追加到快照 evidence（depositId=null），不自动造 deposit；相同 ScanResult 不重复写。查询覆盖用 `scans`/`completeScanAreas`；P120 `PredictionValidator` 仅可用 complete 扫描覆盖判 `MISS`，未加载/部分/预算不足一律 `PENDING`。
  - `markDepleted`：只允许 DEPLETED 从 MEASURED/INFERRED（或再次 DEPLETED 更新）产生；要求 recheck `grade=DEPLETED, confidence=CONFIRMED, samples=0, dimension/depositId/oreKey 匹配, pos∈bounds, observedAtTick==tick` 且 `tick>lastSeenTick`；更新矿体为 DEPLETED、lastSeenTick=tick、记录 depletionReason（保留 samples/pressure/yield），把 recheck 证据入库；完全相同的重复调用幂等返回原快照。UNKNOWN/PREDICTED 不允许 mark。未加载/不可达不会被本层当成证据；调用方只能为真实 loaded 复查构造 CONFIRMED 证据，不得伪造。
  - 文本原因≤512 非空；scopekey 用 `ScopeKey.value()` 不含原始世界名；异常不写日志/不泄 player 名。
- `SurveyCodec implements Codec<SurveySnapshot>`
  - `dataVersion()=1`，payload JSON 树强类型自含 `formatVersion=1,scope,dimension,revision,deposits,evidence,scans`；枚举/可空字段用严格类型；列表上限 deposits 20,000 / evidence 65,536 / scans 20,000 / hits 65,536 / diagnostics 64。
  - decode 先 `ctx.kind/ctx.scope` 对齐，再严格检查字段齐全（未知/缺失拒绝）、数值整数精确/范围、枚举闭集、模型不变量；错误用 `DataCodecException(fieldPath)`，不截断/不静默修；域构造失败归 `$`。encode 校验 ctx kind/scope。
  - 版本过新/旧由 P009 EnvelopeCodec 的 `RTS-DATA-002/007` 拒绝，本包不覆盖原件；P009 QUARANTINE 下坏文件副本隔离、原字节保留、后续写阻断（已用真实 DataStore 测）。
- `SurveyMigrator`
  - 仅显式、单次把**本包 survey format v0** 载荷转成当前 v1；不读源、不自动调用 P009，也不解析旧 oresim 文件（P144 负责）。v0 假设：`formatVersion=0`、根字段仅 `scope,dimension,revision,deposits`；deposit 只有单 `key`，无 evidence/scans/model/耗尽原因。
  - 迁移保留 scope/dim/revision 与 MEASURED/INFERRED/DEPLETED 等级；v0 PREDICTED 标 `modelId=legacy-survey-v0, modelVersion=0, modelDigest=legacy-v0-migrated`，**绝不升级为实测/推断**；v0 DEPLETED 补 `legacy-depleted-needs-recheck` 原因；未知字段/错误版本/错类型拒绝。
- **P144 接缝**：旧 oresim 缓存导入必须由 P144 解析后调用 `recordPredictedBatch`，`grade=PREDICTED`、来源/模型 legacy 标记可由调用者传入（本包不伪造 P120 模型、不把预测变实测）；`SurveyMigrator` 仅处理 survey v0，不是 oresim 解析器。

### 只读扫描（`addons.exploration.scan`）

- `ChunkActivityGate(WorldSnapshot)`：仅从 `BlockView.loaded()==true` 的观测证明活动区块，预计算 long key `((long)cx<<32)|(cz&0xffffffffL)`；`isLoaded(cx,cz)`、`isLoadedAt(pos)`、`activeChunkCount()`、`activeChunks()`（不可变）。空快照/仅 unloaded placeholder 的区块不活动；不访问 live World、不申请 ticket、不加载/生成。
- `WorldOreScanner(Predicate<BlockView> oreMatcher)`：`scan(WorldSnapshot,ScanRequest)`。维度不一致抛 IAE；在请求盒按 x→y→z 确定性逐格最多 `maxBlocks` 次（预算按每次考虑计入，含 unloaded/skipped）；越界不再读；不调用任何实时世界/文件/网络/随机/线程。先查 gate + snapshot 块 loaded，再读 blockId/tags；缺失块/未加载/读失败不计命中；`loaded=true` 但空 blockId 或 `rts:unloaded`/`rts:read-failed` 计 skipped；匹配 predicate 抛 RuntimeException 视该格 skipped 不中断整个扫描。命中构造 `OreEvidence`：`id=scan:d<dim>:x:y:z:r<rev>:t<tick>`、depositId null、MEASURED、OBSERVED、samples=1、observedAtTick=snapshot.tick、worldRevision=snapshot.revision、source=原 block observation source。**扫描命中不判断可见性/可达性**（只是实测已加载块）；P118 行动目标必须用 `VisibleOreFinder.visibleOres` 的暴露面再核。`ScanResult.complete` 只会在盒内每格 loaded/readable/无预算截断时为 true；partial 带对应诊断码和计数；不存在 OOB/OOM 超大盒路径因循环在 maxBlocks 处硬停（默认 16,384；硬上限 1,048,576）。
- `VisibleOreFinder implements OreVision`：只看 snapshot，不调 scanner、不写。对每个已加载/可读/匹配矿体块检查六邻（DOWN/UP/NORTH/SOUTH/WEST/EAST 的坐标偏移按 -y/+y/-z/+z/-x/+x）；邻居须同一 snapshot 中存在、loaded/readable 且 `!blocksSight` 才算暴露面；墙/遮挡/未加载/缺失邻居都不算。OR 语义（至少一面暴露）即返回，暴露面集合不可变 EnumSet；`VisibleOre.observation` 保留 block 的 P029 Observation。结果稳定排序；不属于请求盒或非矿块不返回。仅暴露/可见，不保证可挖/可达/安全（P118）。

### 语言（2 文件）

`exploration.lang` en_US/zh_CN 各 14 键、同键、UTF-8 无 BOM、`rts.exploration.*`：五 grade、两 kind、扫描 complete/partial/budget/unloaded/loadedUnreadable、矿体 recheck 与 predictionNotMeasured 文案。无种子/坐标/玩家名进文案；不共享总表。

## 测试与实跑证据

> 环境：项目根的非 ASCII 路径导致 Gradle worker `GradleWorkerMain` 找不到；将**当前 worktree 源码+测试真实复制**到 ASCII 临时目录 `C:\Users\jiran\AppData\Local\Temp\dsh-JYshmm\r2-p117`，独立 ASCII `GRADLE_USER_HOME=...\gradle-p117`；JDK25 daemon / Java17 toolchain。未改项目构建/版本/CI，未正式打包/安装。

- 定向纯：`.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.exploration.*" --console=plain` → **9 passed / 0 failed**：`EvidenceGradeTest` 3（仅 MEASURED target、预测/复查独占、五档冻结）；`SurveyStoreTest` 6（ScanScope 归一化/体积饱和/交并、snapshot 排序不可变/重复与证据边界拒绝、DEPLETED 到期 recheck、complete/partial 覆盖、实测与预测同位分层、Deposit/OreEvidence 等级/字段不变量）。
- 定向 R2：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.exploration.*" --console=plain` → **26 passed / 0 failed / 0 skipped**：
  - `SurveyStoreImplTest` 9：真实 `DataStoreImpl`+`NioStoreFileOps`+`@TempDir` 的 module 路径/重开/版本/备份；INFERRED 不可被 MEASURED 覆盖或伪造；预测批次原子性/不覆盖其它等级/幂等；复查前拒绝/跨 tick/边界/样本/恢复 MEASURED/recheck 到期；扫描覆盖+实测 hits+partial 不冒完成；scope/dim/box 隔离与非法 GLOBAL/PLAYER 拒绝；真实文件篡改后隔离且不覆盖/后续写阻断；更新 reject stale/mismatch/id conflict 零写；油田实测 pressure/yield 及耗尽保留。
  - `SurveyCodecTest` 5：rich snapshot 全字段与可空模型/压力往返、empty 往返、ctx/版本 0/2 拒绝、未知/缺失/类型/枚举错误带 path 拒绝、破坏域不变量拒；`SurveyMigratorTest` 3：v0 各等级保留、PREDICTED legacy 来源不升级、DEPLETED legacy reason、payload 转 v1 后 codec 往返、未知字段/错版本/错类型拒绝。
  - `ChunkActivityGateTest` 5：loaded-only 活动块/负坐标 chunk key/空快照；扫描 hit=MEASURED/计数/消息；预算恰好耗尽/精确用完完整；`includeLoadedOnly=false` 不使 unloaded 成 hit（matcher 调用 0）；loaded 不可读 skipped、维度不符拒绝。该类同时容纳 `WorldOreScanner` 的定向用例（未新增额外文件）。
  - `VisibleOreFinderTest` 4：三暴露面（UP/EAST/WEST）与石头/未加载邻居、全墙/缺失邻居/未加载矿体不可见、稳定排序/盒过滤/matcher 隔离、空暴露面构造拒绝。
- **整树最终门禁**（最终源码与测试同步后的 ASCII mirror）：`.\gradlew.bat r2Check --console=plain` → `BUILD SUCCESSFUL in 1m 2s`；JUnit XML：`rtsPureTest` **144 suites / 611 tests / 0 failures / 0 errors / 0 skipped**（既有 602 + P117 9）；`r2Test` **35 suites / 125 tests / 0 failures / 0 errors / 0 skipped**（既有 99 + P117 26）；合计 **736 PASSED / 0 FAILED**。包含 P016 ArchUnit/语言无 BOM 配对/源码边界等门禁套件，无回归。
- 静态：新增 30 文件（生产 API 11 + 实现 9 + 语言 2 + 纯测试 2 + R2 测试 6）+ 本交接；`git diff --cached --check` 无 whitespace 错误；未修改既有测试断言；无 MC/Forge import 进入 `rtsApi`；实现仅使用 P009 API `DataStore/StoreHandle/KindSpec` 与公开 Envelope/Canonical 工具；无直接文件写入生产代码（测试仅用 @TempDir 造坏文件输入）；无随机/无墙钟在扫描路径；无种子读取/输出；无网络/线程/服务端增强。
- **未实机**：未启动 GTNH 客户端/服务器、未在真实世界/存档采样；`WorldSnapshot` 是 P029 的只读快照语义（测试用 fake/P029 等价的不可变 BlockView），真实区块卸载中断、可见矿观感、油田压力/产量采集、实机坐标/维度数据由后续 P029/P118/P120/P144 接线验证。步骤建议：GTNH 测试存档中在已加载/未加载边界、石墙后矿、跨维同坐标、预算截断逐项核对 ScanResult 计数/暴露面/不透视；油田取真实读数后核对 pressure/yield 留存。未打包。

## 偏离 / caveat / NEED_SHARED_CHANGE

1. **需要装配注册新 kind**：C09 `Kinds`/P009 注册表尚无 `survey`（写集禁改 P009/C09）。`SurveyStoreImpl.kindSpec()`/`registerKind(KindRegistry)` 随本包交付，但真实模块/启动装配必须在开始使用前注册；否则 DataStore 以 `RTS-DATA-010` 拒绝。请总控确认 C09 kind 登记与后续模块 owner。`SurveyStoreImpl` 自身不偷写全局 registry，避免多实例/禁用模块旁路。
2. **OreVision 与 package-info 文档口径**：P117 §2 指定 P118 消费 `OreVision`，但 §3 文件清单未列 `OreVision.java`；为给 P118 稳定公共接口，按 §2 新增该 API 文件（以及 data/scan/根 package-info）；未新增其它非必要生产类型。若总控要求严格只列 §3，可裁决后由本包修正，不自行扩范围。
3. **纯测试 classpath 缺口（同 P130，按总控 Option B）**：`build.gradle.kts` 的 `pureOutputs` 不含 `rtsAddons`，`src/rtsPureTest` 不能引用 Store/Codec 实现，未改构建；`SurveyStoreTest/EvidenceGradeTest` 在指定纯路径验 API 模型，真实 DataStore-backed Store/Codec/Migrator 的 17 个测试放 `src/test/java/.../exploration/data/**`（包说明表头写集允许的 data/** 测试路径），扫描测试在指定 `.../scan/{VisibleOreFinderTest,ChunkActivityGateTest}.java` 中（scanner 用例并入 ChunkActivityGateTest）。若后续要求这些实现直接进纯单测，需总控另开共享 build/sourceSet 改动（`NEED_SHARED_CHANGE` 已早报）。
4. **无模块类/配置开关**：P117 §3 没给 `ExplorationModule`/ConfigSchema 路径；本包仅提供默认使用的数据/扫描件，未注册 `RtsModule`、无配置键、无页/命令/监听。`exploration` 默认关由装配层决定；禁用时数据保留/不自动加载由 P009 与后续模块装配保证。需要 P119/P120/P144/P118 与总控接线。
5. **扫描语义**：`WorldOreScanner` hits 是“已加载且可读的实测块”，**不筛暴露面**；只有 `VisibleOreFinder` 才执行不透视墙/不把未知当可见。P118 必须只把 `VisibleOreFinder.visibleOres` 的 `VisibleOre` 当潜在矿面并自行核可达/危险/工具；不得把 `ScanResult.hits` 直接当可挖目标。`includeLoadedOnly=false` 保留参数但不改变只读不加载原则。`ScanResult.complete` 仅表示盒内完整覆盖（完整扫描可作 P120 MISS 覆盖证据）；`isFullyScanned(box)` 查单条 complete scan 包含查询盒，union 覆盖由消费者用 `completeScanAreas()` 自行求并/切块，本包未实现任意 union 算法。
6. **验证与恢复边界**：`markDepleted` 的证据由调用方提供；本层可校验来源/置信度/时间/边界/样本，但不可能凭纯模型证明真实 world loaded/reachable，实际 P118/P120 必须只从已加载快照生成正证据。`pending` 未被加载/不可达不是证据，不得 mark。账本中旧 grade evidence 历史保留（矿体变 DEPLETED 后原 MEASURED 证据仍可审计），行动只看矿体 grade `mayTarget()`。恢复 MEASURED 必须更新 tick，旧证据不删。
7. **真实 MC/实机未做**：不启动客户端/不读取真实存档；所有 scan/visible tests 用 P029 形状的 fake `WorldSnapshot`/`BlockView`；不把无头绿当实机。不正式打包/安装/改 VERSION。
8. **旧数据边界**：SurveyMigrator 只是本包 v0→v1 schema helper，不是旧 `oresim` 文件导入；P144 需另行解析旧文件并调用 `recordPredictedBatch`（历史/预测），不得直接写数据文件或冒充实测。P120 的模型/预测算法/推断算法亦不属本包；本包提供写入/覆盖查询接缝。

## 给后继 / 最终回执

```text
P117 explore-data 完成回执（糖包 dsh-z122b）
- 结论：DONE_WITH_CAVEAT（待总控复核合入；未实机；装配需注册 survey kind）
- 分支：pkg/P117-explore-data @ .agents/worktrees/P117-explore-data（clean 提交树，未 push/未合并）
- 基线：rewrite-v2@3b09bd4；提交：471060e（22 生产+语言）、0fe3ed8（8 测试）、本交接 docs
- 写集：P117 严格 30 文件（API 11/实现 9/lang 2/纯测 2/R2测 6）+ docs；无其它包/构建/版本/旧码/共享文件修改
- 测试：定向纯 9/9；定向 r2Test 26/26；整树 r2Check 611 pure + 125 r2 = 736 PASSED/0 FAILED（全部 144+35 suites，0 skipped）
- 偏离：OreVision 按§2补§3漏列；data/scan package-info；R2 data 测试按表头允许路径；纯 classpath 缺口按总控Option B，未改构建
- 未解决：C09/注册表 survey kind 需总控确认并由装配注册；无模块类/真实实机；union覆盖由消费者处理；P144 oresim 解析不属本包
- 给 P118：SurveyStore.recordMeasured/recordInferred/markDepleted/needsRecheck + OreVision.visibleOres(WorldSnapshot,box)（VisibleOre 暴露面）；只信 MEASURED 目标且只在已加载/可达时动作；扫描 hits 非可见面
- 给 P119：SurveySnapshot(snapshot(scope,dim,box|null), revision/latestObservedAtTick/latestWorldRevision, deposits/evidence/scans) + completeScanAreas/diagnostics；保留 MEASURED/INFERRED/PREDICTED/DEPLETED/UNKNOWN 分层，PREDICTED 独立不可作实测；partial/预算/未加载显式
- 给 P120：唯一预测写口 recordPredictedBatch(scope,List<Deposit PREDICTED+modelId/version/digest>) 原子且不覆盖既有非预测；读 SurveySnapshot 比 predicted/measured；仅 complete scan box 可证覆盖（PENDING 未扫/未加载），不读种子入数据；无 model 的预测不能进
- 给 P144：只经 recordPredictedBatch 导入 historical PREDICTED；默认 source/legacy 标记由导入调用者维护，绝不升实测；SurveyMigrator 仅 v0 schema
```

## 下一步

- 等待总控山楂独立复核/合入；若指出 API/写集/测试位置裁决，按裁决在 P117 写集内追加修正提交，不碰其它包。
