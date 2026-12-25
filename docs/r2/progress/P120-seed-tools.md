# P120 · 种子输入、反推、矿脉/油田预测与校验 — 交接

- 状态：**DONE_WITH_CAVEAT · 待总控复核合入**（自验与整树门禁全绿；未推远端、未自行合并；无真实模型/未实机）
- 分支/worktree：`pkg/P120-seed-tools` @ `.agents/worktrees/P120-seed-tools`
- 执行者：糖包（dsh-z122b）；唯一派工：P120 seed-tools（P117 已复核合入 `d3e396a`/`55bb321`）
- 基线：`rewrite-v2@55bb321`（代码树含 P117 `d3e396a`、P047/P056/P106/P052/P033/P131/P016）
- 提交：`8c7d2b8 feat(r2-seed): add memory-only seed sessions, bounded prediction and inference`（21 生产 + 2 语言 =23 文件）；`af7fe6b test(r2-seed): cover validation coverage, atomic prediction writes and seed privacy`（7 测试/辅助文件）；本交接 docs 提交
- 最后更新：2026-12-25 11:46（Asia/Hong_Kong）
- 写集：严格只新增本包 `src/rtsAddons/java/com/gtnhrts/rts/addons/seed/**` 21、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/seed.lang` 2、`src/test/java/com/gtnhrts/rts/addons/seed/**` 7、本交接；**未写** `src/rtsPureTest`（Option B，见偏离 1）、API/构建/CI/P117/P009/P010/P029/旧码/共享语言/其它 docs。

## 类型与公开接口（FQCN 前缀 `com.gtnhrts.rts.addons.seed`）

- **`SeedInput` / `SeedParser`**：`SeedInput` 仅一个 private final `long canonicalSeed`；无 public 数值/序列化 getter，`toString()` 固定 `SeedInput[REDACTED]`；包内 `seedValueForModel()` 仅给同包受信模型/会话语义使用。
  - `SeedParser.parse(String raw)`：null→empty；去首尾 ASCII `<=0x20` 空白（不 trim Unicode 空白）；空→empty；匹配 `[+-]?\\d+` 时只走 signed 64-bit `Long.parseLong`，溢出/超范围→empty（绝不回退 hash，`-0`→0，允许可解析的前导零）；其它非空文本取 trim 后 `String.hashCode()` int 符号扩展 long。失败 Optional 为空且无异常文本，不回显 raw。
- **`SeedSessionId`**：`random()` 基于 `UUID.randomUUID()`，`value()` 仅随机 UUID；不参与任何派生。**`SeedSession`**：包内构造，public 仅 `id/scope/scopeKey/dimension/isActive` 与脱敏 `toString`；私有 `SeedInput`、私有 `Map<candidateId,SeedInput>`；`invalidate()` 清空 input 引用与全部候选、永不复活；`replaceCandidates` 每次推理替换整组候选；包内 `candidateInput/inputForModel/candidateCount`。
- **`SeedModel`**（接口，纯可信模型契约）：
  - 声明 `id/version/supportedGameVersions/supportedGtnhVersions/randomAlgorithm/oreTableVersion/oilFieldTableVersion/digest`、`selfTestVector()`、`selfTest(vector)`、`predict(SeedInput, PredictionContext)`。
  - 嵌套 `PredictionContext(gameVersion,gtnhVersion,dimension,box,kinds,maxDeposits)`（无原始种子）、`Prediction(kind,bounds,oreKey,fluidKey,pressureKpa,yieldMbPerTick)`（VEIN 仅 oreKey；OIL_FIELD 仅 fluidKey+可空非负压力/产量，全部不可变）、`SelfTestVector(gameVersion,gtnhVersion,modelDigest,input,dimension,box,kinds,expected)`（input 的 toString 脱敏）。
  - 模型必须纯确定：同 seed+context/版本同输出；不读世界/文件/时钟/网络、不落盘/不记录 seed。模型实现须在 `com.gtnhrts.rts.addons.seed` 包内才能使用 package-private seed 能力；`Prediction` 不含 provenance（由 predictor 注入），不含原始种子。
- **`SeedModelRegistry`**：默认环境 `1.7.10` / GTNH `2.9.3`，也可显式 `(gameVersion,gtnhVersion)`；`register(model)` 仅接受：字段 shape 合法、`supportedGameVersions`/`supportedGtnhVersions` 含注册环境、vector 环境与 `modelDigest` 等于模型声明、`selfTest(vector)==true`、**独立重算** `predict(vector.input,context)` 经同一规范化后与 vector.expected 完全相等；重复 `(id,version)` 拒绝；任何失败/异常静默返回 false、不入 registry；`find(id,version)`、`models()`（按 id/version 排序）、`size()`、环境 getter。已注册模型对象不做防御性快照，异常/被篡改后行为由服务失败关闭。
- **`SeedPredictionRequest`**：`sessionId,scopeKey,dimension,box,kinds,modelId,modelVersion,maxChunks,maxDeposits`；kinds 非空；`DEFAULT_MAX_CHUNKS=1024`、`DEFAULT_MAX_DEPOSITS=256`；`chunkCount(box)` 计算 16×16 chunk 列数（floorDiv，饱和 long）。
- **`SeedPredictionBatch`**：`batchId, provenance(模型 id/version/digest + game/GTNH 版本 + PRNG/矿表/油田表版本), records, digest`。每个 record 必为 `Deposit(grade=PREDICTED)`、模型三字段与 provenance 完全一致、id 批内唯一、samples=0、first/lastSeenTick=0；按 `kind ordinal(VEIN<OIL_FIELD), key, bounds(min…max), id` 排序；`digest=sha256(length-prefixed provenance+全部公开记录字段)`（64 小写 hex）；`batchId="pred-"+digest前24hex`；`create(provenance,records)` 计算 digest/id；构造严格校验 digest/batchId；允许 records 为空；`isEmpty()`。batch/records **无 seed**。
- **`SeedPredictor(SeedModelRegistry)`**：`predict(SeedSession,SeedPredictionRequest)` → 新 `SeedPredictionBatch`（不写库）。执行顺序：session active/id/scopeKey/dimension 绑定 → `maxChunks≤1024`、`maxDeposits≤256`、`chunkCount(box)≤request.maxChunks` 硬预算（失败皆 **FAIL BEFORE MODEL**）→ registry 精确 `(id,version)` → `model.predict(session.input)`（异常/null→`MODEL_UNAVAILABLE`）→ raw条数>request.maxDeposits→`BUDGET_EXCEEDED` → 规范化。`Failure`（public RuntimeException）只带稳定 reasonCode/count/limit，无 seed/异常文本。`normalizePredictions`（包内）：只保留请求 kinds、bounds 与请求盒求交（空交丢弃）、按 `(kind,key,bounds)` 去重保留首个、按 `(kind ordinal,key,bounds)` 稳定排序；任何 null prediction/超限或非法→失败。预测记录 id=`"pred-"+sha256(provenance+dimension+kind+key+bounds)前24hex`；source=`"seed-predict:"+id+"@"+version+"#"+digest前12`；pressure/yield 仅 OIL_FIELD 透传；grade 恒 PREDICTED。
- **`PredictionWritePort`**（@FunctionalInterface）：`writeBatch(ScopeId,SeedPredictionBatch)`；`PredictionWritePort.survey(SurveyStore)` 是唯一生产实现：scope 仅 SOLO/MULTIPLAYER；空批直接成功不触库；非空**一次** `SurveyStore.recordPredictedBatch(scope,batch.records())`，所有拒绝/异常原样传播，不拆条、不吞、不重试、不直接触 DataStore/文件。
- **`SeedInferenceRequest`**：`rangeStart,span,dimension,box,kinds,modelId,modelVersion,maxCandidates,maxObserved`（在包文档最小字段上补 `kinds/modelVersion` 以绑定资源种类与 `(id,version)`）；`span>0`、上限 `MAX_SPAN=65536/MAX_CANDIDATES=4096/MAX_OBSERVED=256`。
- **`SeedCandidate`**：仅 `(candidateId(随机 cand-UUID),hits,misses,pending,rank)`，全部非负、rank 从1连续；无 seed 字段。`toString` 默认只含计数/不透明 id。
- **`SeedInferenceResult`**：`status∈{UNIQUE,AMBIGUOUS,NO_MATCH,BUDGET_EXCEEDED,MODEL_UNAVAILABLE}`、`candidates`（按 rank 排序）、`testedCandidates`、`observedSamples`；失败/NO_MATCH 必空 candidates；UNIQUE/AMBIGUOUS 必非空；`failed(...)` 工厂仅用于非成功。
- **`SeedInference`**：`infer(registry,request,List<Deposit> observations)` 只返回无 seed 的 result；包内 `inferDraft` 额外返回**不可变 id→SeedInput 映射**仅供 `SeedToolService` 采纳。
  - 观测仅取 `MEASURED` 且同维/同请求 kinds/与请求盒相交的记录；**PREDICTED/INFERRED/DEPLETED/UNKNOWN/盒外/空项不计**。先验 `observedCount>maxObserved`、`maxCandidates/maxObserved/span` 超硬上限、`span>maxCandidates`、`rangeStart+span-1` long 溢出→`BUDGET_EXCEEDED` 零候选零模型调用；再查 registry（缺失→`MODEL_UNAVAILABLE`）；无观测→`NO_MATCH` 零模型调用。
  - 候选恰好逐个 `rangeStart..rangeStart+span-1`，每个用新 `SeedInput` 调模型 `predict` 并用同一 clip/filter/dedup 规范化；模型异常/null/非法预测→整个`MODEL_UNAVAILABLE` 无候选；输出超 `SeedPredictor.MAX_DEPOSITS`→`BUDGET_EXCEEDED`。无越界扩搜/网络/线程/随机搜索。
  - 匹配：同 kind、同 `primaryKey()`（矿种/流体精确）、inclusive bounds 相交（容差仅边界重叠，不做概率/样本猜测）。每候选：**hits=被候选至少一个预测解释的观测样本数**；**misses=未匹配任何观测的候选预测数**；**pending=尚未被候选解释的观测样本数**（observed-hits）。只有 hits≥1 进候选；排序 `hits desc → misses asc → seed value升序`；top 的 `(hits,misses)` 唯一→`UNIQUE`，并列→`AMBIGUOUS`（pending 不作 tie-break）。同分/无命中/预算/模型失败按上；候选公开对象只有随机 opaque id+计数。
- **`PredictionValidationReport`**：`scopeKey,dimension,box,modelId,modelVersion,observedAtTick,worldRevision,predictions(List<PredictionResult(id,Outcome{HIT,MISS,PENDING})>),measuredOnly(List<depositId>),available,code`；按 id 排序去重；`hitCount/missCount/pendingCount/totalPredictions/measuredOnlyCount/coverage/isFullyDecided`；`coverage=(HIT+MISS)/predictions.size()`（无预测为0；是预测判定覆盖率，不是几何面积）；`unavailable(...)` 只允许空预测/空 measuredOnly。报告不持久化/不进日志/不改证据。
- **`PredictionValidator`**：纯只读 `validate(SurveySnapshot,SeedPredictionRequest)`（快照 scope/dim 必须匹配请求，否则 IAE）。只取请求 kinds∩box、`grade=PREDICTED` 且 `modelId/modelVersion` 匹配请求的预测；`MEASURED` 是唯一命中证据。
  - `HIT`：存在 `MEASURED` 同 kind/primaryKey，且其 bounds 与**被请求盒裁剪后的预测 bounds**相交（推断/耗尽/其它预测都不算）；并记入 measured 匹配集合。否则完整扫描覆盖→`MISS`，否则 `PENDING`。
  - 完整覆盖：只用 `ScanResult.complete=true` 的盒做三维 inclusive 盒并集；`coveredByUnion` 用 x 事件切板→y 切条→z 区间合并的精确扫描线判定，不逐方块枚举；单/多盒、相邻/重叠、缺一列/缺一层都有用例。partial/budgetExhausted/incomplete/hits-only 从不证 MISS。
  - `measuredOnly`：请求 kinds∩box 中所有 `MEASURED` 里未被本次被验证预测集合匹配的 deposit id（同模型/范围视角单列）。`observedAtTick=snapshot.latestObservedAtTick()`，`worldRevision=snapshot.latestWorldRevision()`。不调用 store/不写任何数据、不改变预测等级。
- **`SeedToolService`**（单线程，synchronized；只由本地可信装配/UI 调用，无命令/HTTP/聊天入口）：构造 `(SeedModelRegistry,SurveyStore,SeedDiagnostics)` 真实 P117 写读接缝；或 `(SeedModelRegistry,PredictionWritePort,SeedDiagnostics,ObservationReader)` 注入读写测试。
  - `open(raw,scope,dim)`：**先 invalidate 旧会话/候选/预测缓存**，再 parse；失败 `SEED.INPUT.INVALID` 或非世界 scope `SEED.REQUEST.INVALID`、无会话、零写入；成功新建随机 sessionId，一个服务至多一个 active session（因此同 scope/dim 也至多一个）。`close()` 清 seed/candidates/cache；同 `(scope,dim)` 新开覆盖旧、旧 sessionId/旧候选全部失效。
  - `predict(request)`：缓存仅保存本会话最近一次成功写入的 `(request,batch)`；完全相同 request 重放直接返回同一 batch、不重复写；新 request/新 session 重新计算；失败不缓存/不自动重试/不重写旧失败批。预算/模型/写入失败返回 Optional.empty、`lastReason()`=稳定 code、诊断 emit；成功写后返回 batch（空批也返回，empty 不触库）。P117 写失败保留原预测/实测，由 P117 原子性保证。
  - `infer(request)`：读 P117 snapshot（`ObservationReader.read(active.scope,dim,box)`，真实构造是 `survey::snapshot`）；校验 snapshot scope/dim；每次运行 `session.replaceCandidates(draft映射)`（无论结果清零旧候选）；`BUDGET_EXCEEDED`/`MODEL_UNAVAILABLE` 调 `lastReason` 并 emit 诊断；读失败→`MODEL_UNAVAILABLE`+`SEED.OBSERVATION.UNAVAILABLE`，绝不写。
  - `adopt(candidateId)`：仅当前 active session 中的 id；未知/失效→false+`SEED.CANDIDATE.INVALID` 不改现状；成功用该候选真实值建**新随机 sessionId**、旧 session 失效/旧候选清空、新会话候选空；不预测不写调查库。无活跃会话时 `infer` 返回 status MODEL_UNAVAILABLE 且 `lastReason=SEED.SESSION.INVALID`；`adopt`/`predict` false/empty。
  - `validate(request)`：无 active→`available=false code=SEED.SESSION.INVALID`（diagnostic）；请求 session/scope/dim 不匹配→`available=false code=SEED.REQUEST.INVALID`；读/校验异常→`SEED.VALIDATION.UNAVAILABLE` 空 unavailable report，不伪造事实；否则委托 `PredictionValidator` 返回可用报告，零写入零日志（成功无诊断）。`lastReason()` 是最近一次失败/拒绝 code。
  - `disable()` 包内供模块关闭：等价 close，无自动恢复/重开。
- **`SeedDiagnostics`**（P010 `DiagnosticSink`）：module `seed`；原因码常量 `SEED.INPUT.INVALID / SEED.MODEL.UNAVAILABLE / SEED.BUDGET_EXCEEDED / SEED.SESSION.INVALID / SEED.REQUEST.INVALID / SEED.WRITE.FAILED / SEED.CANDIDATE.INVALID / SEED.VALIDATION.UNAVAILABLE / SEED.OBSERVATION.UNAVAILABLE` 及对应 messageKey 常量；事件 `seq` 递增值、`atMs=0`（不读墙钟）、`operationId`/sessionId shape 白名单、fields **仅** `reason/modelId/modelVersion/dimension/count/limit`，非法值静默剔除；从不带异常文本/异常类/栈；sink 抛异常吞掉；坏 reasonCode 直接 IAE 且不回显。
- **`SeedPrivacy`**：`REDACTED`、`REDACTED_INPUT`、`DIAGNOSTIC_FIELD_NAMES`；`redactText(text,secrets...)`；`safeDiagnosticFields` 六字段白名单与值形状清洗；`describeInput` 固定脱敏；`describeCandidate` 仅 id/计数。所有公开对象 toString 搜索不包含 raw 种子/输入原文（SeedInput/SeedSession 自实现脱敏，其余结构不含 seed）。
- **`SeedModule`**（`@RtsModuleType(id="seed", version="0.2.0.0", defaultEnabled=false, requires={"core"})` 并 `implements RtsModule`）：id/version 常量、`descriptor()`：`ModuleId("seed"), 0.2.0.0, CLIENT, required=false, defaultEnabled=false, requires={core}, optionalMods={}, minApi=maxApi=ModuleApi.CURRENT`。`onLoad` 零动作；`onEnable(ctx)` 只置 enabled 并在有注入 SurveyStore（或 ctx.services().find(SurveyStore)）时建空 `SeedToolService`，**不打开 session、不预测/反推/校验**；无 store 则 enabled 但 `service()` empty；`onDisable/onUnload` 调 service.close/禁用，清 seed/candidates，再启用给新 service，永不恢复旧会话；P117 数据不删不改。构造 `SeedModule(registry,survey)` 本地注入；`models()/isEnabled()/service()`；`bindSurvey` 只影响再次启用。无静态可变状态、无线程/定时器/监听/网络/自有持久化。

## 语言（2 文件，15 键同键）

`seed.lang` en_US/zh_CN 各 15 个不同键、UTF-8 无 BOM、只 `rts.seed.*`：9 个诊断键（inputInvalid/modelUnavailable/budgetExceeded/sessionInvalid/requestInvalid/writeFailed/candidateInvalid/validationUnavailable/observationUnavailable）→ 对应 `SeedDiagnostics.KEY_*`；prediction.notMeasured/unavailable、inference.unique/ambiguous/noMatch、privacy.redacted。无原始种子/坐标/玩家名/异常文本进入文案；未改共享语言总表/旧语言。

## 测试与实跑证据

> 运行环境：P120 worktree 源码/测试真实复制到 ASCII 临时目录（`C:\Users\jiran\AppData\Local\Temp\dsh-JYshmm\r2-p120`），独立 ASCII `GRADLE_USER_HOME=...\gradle-p117`；JDK25 daemon/JDK17 toolchain；未改项目构建/版本/CI，不启动客户端、不打包/安装。项目根部曾因非 ASCII 路径 Gradle worker 失败，改 ASCII mirror 后正常；不存在产物/构建文件提交。

- **定向** `.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.seed.*" --console=plain` → **29 passed / 0 failed / 0 errors / 0 skipped**：
  - `SeedParserTest` **4**：signed64 解析（trim、+/-、-0、极小/极大、leading zeros）、非数字 trimmed hash/sign extend/NBSP、不 trim Unicode、null/blank/越界数字/超长数字拒绝（不回退 hash）、toString 固定/输入不泄露/失败空。
  - `SeedPredictionTest` **6**：registry 环境/digest/vector/selfTest/重复/非法声明拒绝、合格模型入表排序；真实 fake 端口完整预测（clip/filter/dedupe/order/predict-only/no seed/source/digest/batchId/重放缓存/仅 VEIN 请求）；预算前置与 raw 超限；绑定/旧 session/无 session/未知模型；模型异常/null/非法预测；写失败不缓存、显式重试成功、同请求缓存不重写。含直接 `SeedPredictionBatch` digest 篡改拒绝。
  - `SeedInferenceTest` **5**：UNIQUE 计数/opaque result；hits 优先/misses 次序/同分 AMBIGUOUS；NO_MATCH/空预测/仅未观察样本不计/缺失模型/运行异常；硬上限/观察超限/long 溢出零模型调用；service 私有候选映射、失败 adopt 不改会话、重跑替换旧候选、显式 adopt rank2 新会话等于104、旧候选失效、新会话无候选、无会话拒绝。
  - `PredictionValidationTest` **5**：实际 MEASURED 命中/HIT vs inferred+depleted 不命中→MISS、多 complete scan 并集跨盒 MISS、partial/未扫描 PENDING、measuredOnly（含其它模型与未预测实测）、零预测报告、3D 覆盖边界/反例、scope/dim 不匹配拒绝、unavailable 空报告。
  - `SeedPrivacyTest` **4**：SeedInput 仅 toString public、private final long；诊断字段白名单/清洗/不可变；DiagnosticEvent 仅白名单字段、无 input/seed/exception 文本、坏 reason 不回显、sink 异常吞；redactText/describeCandidate 不含 seed。
  - `SeedSurveyAdapterTest` **5**：**真实 `DataStoreImpl`+`NioStoreFileOps`+`@TempDir`+P117 `SurveyStoreImpl`**：prediction 写入仅 PREDICTED、与既有 MEASURED/INFERRED 同位共存/不覆盖、revision+1、实体/文件 reopen 一致、同批直接重写幂等不涨 rev；冲突批次含新记录+冲突 id 整批拒且新记录不落盘、原 measured 保留、empty batch no-op；真实 survey 上 seed42 的 4 条预测（铁/铜/tin/gold）校验 HIT2+MISS1+PENDING1、coverage0.75、无 measuredOnly、非破坏、真实测到的 measured/complete scan 驱动反推 AMBIGUOUS(2, observed2)、磁盘 reopen 仍 PREDICTED；ObservationReader 读失败 → infer MODEL_UNAVAILABLE/OBSERVATION.UNAVAILABLE 与 validate unavailable（零写、无 secret 文本）、无 session validate unavailable；SeedModule defaultEnabled/required/requires、enable不自动建会话/不写 P117、infer 生成候选后 disable/unload 清旧会话与候选、旧 `inputForModel` 抛 ISE、re-open 新 service 无旧会话且 P117 数据不变、no-arg discovery enable 无 store 时 service empty。
- **整树最终门禁**（最终源码/测试同步后的 ASCII mirror）：`.\gradlew.bat r2Check --console=plain` → **BUILD SUCCESSFUL in 1m 33s**；JUnit XML：`rtsPureTest` **160 classes / 676 tests / 0 failures / 0 errors / 0 skipped**；`r2Test` **49 classes / 203 tests / 0 failures / 0 errors / 0 skipped**；合计 **879 PASSED / 0 FAILED**（基线 850 = 676+174，无回归；P120 净增 29 全在 r2Test 新包）。包含 P016 ArchUnit/语言片段 15键配对无 BOM/源码守卫/既有全部 R2 套件全绿。
- 静态：新增生产21（含 package-info/SeedModule）+语言2+测试7（6套件+同包 TestSupport），无其它文件；`git diff --cached --check` 干净；生产 `seed/**` 搜索无 MC/Forge/Gson/GL/旧 `com.gtnhrts.*`/java.io/java.nio.file/System.out|err/Logger/printStackTrace；无 Random/Clock 读取（随机仅 sessionId/candidateId 的 UUID，不参与 prediction/inference 计数）；无网络/线程/定时器/自有持久化/seed 落盘。
- **未实机**：未启动 GTNH 客户端/服务器，未使用真实世界种子/存档、真实 GTNH 矿表/油田表、实际 channel/输入 UI。测试模型为明确 `TestModel` fake（确定性函数/自检向量，仅测试代码），**生产 registry 默认空、无硬编码模型**；真实实机/真实矿表预测未做，不把无头绿写成实机。真实磁盘只由测试临时目录的 P117 DataStore 使用。

## 偏离 / caveat / NEED_SHARED_CHANGE

1. **【NEED_SHARED_CHANGE】纯测试无法编本包**：`build.gradle.kts` 纯 `rtsPureTest` classpath 仅 6 个纯模块，不含 `rtsAddons`。按总控 Option B，P120 的 29 个测试/辅助 **全部放 `src/test/java/com/gtnhrts/rts/addons/seed/**` 用 r2Test**；§3 原列 `src/rtsPureTest/java/com/gtnhrts/rts/test/addons/seed/*` 未创建（引用本包会编译失败，不写空壳/不私改构建）。若必须放纯源集，需总控另立共享 build/sourceSet 改动或认可当前 Option B；生产代码本身无 MC 类型但位于 rtsAddons。
2. **无真实 GTNH 模型/矿表/油田表/固定向量/digest**：本包交付模型接口/验证 registry/predictor/inference/validator/接缝与 fake 自检，真实版本化矿表、油田表、PRNG 布局、digest 与实机拟合不在 §3 文件清单内，未伪造；因此默认 registry 空，任何 predict/infer 都会明确 `MODEL_UNAVAILABLE`。注册校验是“受信模型声明 + digest 与 vector 一致 + selfTest 真 + 独立重算与 expected 相等 + 环境匹配”；不能从外部反推证明 digest 覆盖算法常量的密码学真实性。未来真实 SeedModel 必须同包实现、经 `SeedModelRegistry.register` 验证并使用 `SeedInput` 包内能力；不得在模型实现中打印/落盘 seed。
3. **真实装配未做**：`SeedModule` 可被 `@RtsModuleType` 发现（public 无参构造、默认关闭），但无配置键/命令/UI/HTTP；onEnable 仅当注入 SurveyStore 或 `ctx.services().find(SurveyStore.class)` 成功时创建空 service，不自动注册进 ServiceRegistry，不发现/注册模型。真实装配需总控/P117 wiring 先注册 P117 `survey` kind（`SurveyStoreImpl.registerKind`）、注入 SurveyStore 和已验模型；否则 module enabled 但 `service()` empty/预测 MODEL_UNAVAILABLE。P117 的 `survey` kind 属 P117 已接受的 C09 NEED_SHARED_CHANGE，本包不重复绕过。
4. **语义口径（后继/评审需按此）**：
   - `SeedPredictionRequest` 增加 `modelVersion`、`SeedInferenceRequest` 增加 `kinds/modelVersion`（包表只列了部分字段）；`maxChunks` 是 chunk 列预算（硬1024），`maxDeposits` 是 raw/规范化后记录上限（硬256）；空 batch 由 port no-op 不调 P117（P117 recordPredictedBatch 不接受空列表）；模型 raw 输出条数>request.maxDeposits 即预算拒绝，clip/filter/dedupe 不会“救回”超限输出。
   - 反推 `hits/misses/pending` 定义为：hits=被解释的 MEASURED 观测数；misses=候选预测中无任何 MEASURED 匹配的预测数；pending=未解释的观测数；匹配只同 kind/key+闭区间 bounds 相交（无额外样本容差/统计概率）；排序 hits 降序→misses 升序→规范化 seed 值升序；top `(hits,misses)` 并列才 AMBIGUOUS（pending 不参与）；范围 span 超出 maxCandidates/硬上限即 BUDGET_EXCEEDED（不截断为部分搜索）；候选 id 为随机 opaque UUID、每次推理/重跑重新生成、只在一个 session 的内存候选表有效，显式 adopt 任意在列候选才建新会话；结果本身不含 seed。
   - 校验 `coverage()` 是 `(HIT+MISS)/总预测数` 的判定覆盖率、不是体积/面积覆盖率；`measuredOnly` 相对本次请求的 modelId+modelVersion/dim/kinds/box 视角，只列 MEASURED 且未被本次预测匹配到的 id；HIT 的唯一证据是 MEASURED，INFERRED/DEPLETED/PREDICTED/UNKNOWN 不确认；MISS 需预测被请求盒裁剪后的整个 bounds 被 complete scans 的三维并集覆盖（partial/budget exhausted 不证 MISS）；bounds 只做 inclusive 相交，不做样本数容差/最近邻强行配对。可用报告无预测时 coverage0、isFullyDecided=false（不把“没预测”报成全绿）。
   - 服务失败表达：`predict` 失败→Optional.empty + `lastReason()` + 诊断；`infer` 无活跃 session/请求不合法→status `MODEL_UNAVAILABLE`（无候选）且 `lastReason` 为 SESSION/REQUEST_INVALID；`validate` 无 session/读失败→available=false code 明确，不返回部分预测；`lastReason` 只保留最近失败 code，成功清空。`SeedToolService` 单线程 synchronized、非线程安全并发调用者仍要串行（契约）；不自动 retry。
5. **未修改/未做**：未改 P117/P009/P010/P029/P030/P118/P119/P144/API/构建/CI/旧码/共享语言/总进度表/其它 docs；未打包/未安装/未改 VERSION；无团队/服务端/网络/日志文件/协作导出/原始 seed 持久化；无独立 reviewer 仅总控复核；真实 GTNH 存档可见矿/实际世界种子预测/真实油田模型未验证。

## 给后继 / 最终回执

```text
P120 seed-tools 完成回执（糖包 dsh-z122b）
- 结论：DONE_WITH_CAVEAT · 待总控复核合入（自验/整树全绿；无真实模型/未实机；Option B 测试）
- 分支/worktree：pkg/P120-seed-tools @ .agents/worktrees/P120-seed-tools；基线 rewrite-v2@55bb321（代码树 d3e396a）
- 提交：8c7d2b8 feat（21生产+2语言=23）、af7fe6b test（7测试/辅助）、本交接 docs；未 push/未合并
- 写集：P120 rtsAddons/seed 21 + seed.lang en/zh 2 + src/test/.../seed 7 + 本交接；无 API/构建/P117/P009 等改动
- 测试：定向 r2Test seed.* 29/29（Parser4/Prediction6/Inference5/Validation5/Privacy4/SurveyAdapter5）；整树 r2Check 676 pure + 203 r2 = 879 PASSED/0 FAILED/0 error/0 skip（基线850，净增29）
- 真实集成（无MC）：真实 DataStoreImpl+NioStoreFileOps+@TempDir + P117 SurveyStoreImpl 保存/重开/预测 coexist/冲突整批拒/真实校验与反推读数全通过
- 偏离/NEED：rtsAddons不在rtsPureTest classpath→全部测试Option B放src/test用r2Test，未私改构建；无真实GTNH模型/矿表/油田表/digest/实机；SeedModule默认关且无真实装配 wiring；P117 survey kind 仍需装配注册
- 给装配/UI：new SeedToolService(registry, SurveyStore, SeedDiagnostics)（真实）；or inject PredictionWritePort+ObservationReader；先显式 open(raw, ScopeId, dimension) → predict(SeedPredictionRequest) → validate(request) / infer(SeedInferenceRequest) → adopt(candidateId) 显式；单线程；不自动动作/不落盘 seed
- 给P144/后继：预测只经 P120→P117 recordPredictedBatch(PREDICTED+model provenance)，绝不写 MEASURED/INFERRED；校验只读不改证据；逆推不输出 seed，候选 adopt 才建立新内存会话
```

## 下一步

- 等待总控山楂复核/合入；若要求 API 口径/测试位置/模型实名调整，只在本包写集内追加修正并回报，不自行扩范围/合并/push。
