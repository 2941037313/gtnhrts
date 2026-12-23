# P120 · 种子输入、反推、矿脉/油田预测与校验

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P120 · 种子输入、反推、矿脉/油田预测与校验 |
| 模块 / 源集 | 可选 `seed`（默认关）；预测/反推/校验核心与适配在 `rtsAddons` 的 `addons/seed`；测试 `rtsPureTest` + `r2Test` |
| 重要度 / 波次 / 并行组 | P2 / W6 / W6-B |
| 顺序 / 前置 | 顺序 120；前置 P009（作用域/存储）、P010（诊断/脱敏）、P029（维度/加载态）、P117（调查数据与 `PREDICTED` 写入）；契约 C09/C07/C03 |
| 后继影响 | 预测只经 P117 供 P119 只读展示；P118 不得将其当目标；P144 导入不得升为实测；本包不写这些包 |
| 写集 | 仅 §3；预测实体落于 P117 调查库（`PREDICTED`）；种子仅存内存；无自有数据文件、无日志/协作包 |
| 完成后仓库状态 | 默认关；显式本地输入种子才有会话；预测只写 `PREDICTED`、只经 P117 原子批次；反推有界且不自动采用；校验只读且不提升等级；原始种子不落盘/不进日志/不导出 |
| 契约引用 | C09 §1/§4/§5/§9（数据根、作用域、失败保留、脱敏导出）；C07 §4 M6/M7（诊断脱敏、模块语言）；C03 §9（边界与 fail-closed）；P117（证据等级/预测专属写入）。 |
## 1. 四层边界
- **做什么**：解析种子输入并仅保存在内存会话；用版本化模型对当前世界/维度/范围派生矿脉与油田预测；在给定范围内有界反推候选种子；把预测作为 `PREDICTED` 经 P117 原子写入；把预测与实测/推断对照产出只读校验报告；确保种子与预测细节不泄漏。
- **不做什么**：不挖矿/寻路/建任务（P118）、不做地图/页面/输入框或命令入口（P119/P107/P114）、不读世界执行扫描或强制加载（P117/P029）、不写 `MEASURED`/`INFERRED`、不提升证据等级、不写日志/协作包/导出/网络/团队/服务端、不持久化原始种子、不穷举 64 位种子、不自动启用/自动采用/自动预测。
- **以什么形式**：`SeedInput`/`SeedSession` 管输入与会话；`SeedModel`/`SeedModelRegistry`/`SeedPredictor` 做确定性预测；`SeedInference` 做有界反推；`PredictionValidator` 做只读校验；`PredictionWritePort` 只封装 P117 预测批次写入；`SeedDiagnostics` 只发脱敏诊断；无 MC 类型进入纯模型。
- **做到什么程度**：同一种子+模型版本+范围结果确定；预测仅 `PREDICTED` 且不覆盖既有证据；校验对未扫描/未加载不判错；反推唯一/歧义/无命中/超预算显式；种子与候选不落盘/不进日志/不导出；模型或 P117 接缝缺失按 `BLOCKED`；真实矿表/油田模型与实机预测按“未实机+步骤”交付。
## 2. 上下文与接口（只读）
- **P117**：唯一调查事实库。P120 只调用 P117 暴露的预测批次写入/查询入口；每条记录 `grade=PREDICTED`、带 `modelId/modelVersion/modelDigest` 与来源，不携带种子；不覆盖/合并 `MEASURED`/`INFERRED`/`DEPLETED`；不直接写 P117 数据文件或 `DataStore`。缺原子预测写入入口 → `BLOCKED`，不建第二套调查库。
- **P009/P010**：作用域/维度/范围遵循 C09；原件与既有预测不被失败写入破坏；不新开 kind、不写 `modules/seed` 数据目录。诊断经 P010 `DiagnosticSink`，字段白名单只含 `reason,modelId,modelVersion,dimension,count,limit`；不写自有日志/日志文件，种子/坐标/候选/输入原文不进任何日志或诊断。
- **P029/P117 观测事实**：预测本身不读世界；校验只读 P117 的实测证据与已扫描覆盖，经端口获得 `(loaded/scanned/observed)` 事实；未加载、未扫描、部分扫描不判 `MISS`；扫描/加载归 P117/P029，本包不触发。
- **模型与装配**：`SeedModel` 由注册表按 `(id,version)` 提供；模型必须声明适用 MC/GTNH 版本、随机数/矿表/油田表版本与固定向量；缺模型、版本不符、固定向量失败 → `UNAVAILABLE`，不得用未验证模型出预测。`SeedToolService` 被本地装配/受信 UI 调用；无 HTTP/聊天/命令参数入口，种子在非安全通道出现即拒绝。
- **自动启用/恢复**：模块默认关；启用不自动打开会话、不自动预测/反推/校验、不自动采用候选；世界/维度切换、退出、禁用/卸载即清空内存会话与候选；P117 中的预测保留但仍是 `PREDICTED`，重启用后仍须显式输入种子。
## 3. 精确写集
```text
src/rtsAddons/java/com/gtnhrts/rts/addons/seed/
  package-info.java  SeedModule.java  SeedToolService.java  SeedInput.java  SeedParser.java  SeedSession.java  SeedSessionId.java
  SeedPredictionRequest.java  SeedPredictionBatch.java  SeedModel.java  SeedModelRegistry.java  SeedPredictor.java
  SeedInferenceRequest.java  SeedInferenceResult.java  SeedCandidate.java  SeedInference.java
  PredictionValidator.java  PredictionValidationReport.java  PredictionWritePort.java  SeedPrivacy.java  SeedDiagnostics.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/seed/
  SeedParserTest.java  SeedPredictionTest.java  SeedInferenceTest.java  PredictionValidationTest.java  SeedPrivacyTest.java  fakes/
src/test/java/com/gtnhrts/rts/addons/seed/SeedSurveyAdapterTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/seed.lang
```
- 只新增上列文件；同目录只允许同族小类型/端口。禁止修改：`build.gradle.kts`、`src/rtsApi/**`、P009/P010/P029/P117/P119/P144 文件、`main`/旧代码、其它源集、共享语言/配置/存储、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.rts.addons.seed`）
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `SeedInput` / `SeedParser` | `long canonicalSeed`（私有）；`toString()` 固定 `SeedInput[REDACTED]`；`Optional<SeedInput> parse(String raw)` | 只保留规范化 long；原始文本解析后即丢弃；空/仅空白/超 64 位十进制拒绝；失败信息不回显输入；不提供可打印/可序列化种子访问器 |
| `SeedSession` / `SeedSessionId` / `SeedToolService` | `open(raw,scope,dim)`、`close()`、`predict(request)`、`infer(request)`、`adopt(candidateId)`、`validate(request)`；同一 `(scope,dim)` 仅一个活动会话 | 会话只在内存持有种子；绑定世界/维度/模块实例；新种子或关闭使旧会话/候选失效；`adopt` 仅显式选择；无自动采用；不实现/不注册 UI、命令、网络 |
| `SeedPredictionRequest` / `SeedPredictionBatch` | `sessionId, scopeKey, dimension, box, kinds, modelId, maxChunks, maxDeposits`；批次含 `batchId, provenance, records, digest` | 范围/区块/记录数有硬上限；只预测请求维度与框内；批次全有或全无；`records` 只含 `Deposit`+`PREDICTED`/来源，不含种子 |
| `SeedModel` / `SeedModelRegistry` / `SeedPredictor` | `id, version, supportedGameVersions, digest, selfTest(vector)`；`predict(input)`；注册/查找 | 模型负责随机数派生、矿脉/油田表与边界形状；确定性且带固定向量；重复/未验证/版本不符拒绝注册；预测器不二次猜测模型 |
| `SeedInferenceRequest` / `SeedInferenceResult` / `SeedCandidate` / `SeedInference` | `rangeStart, span, dimension, box, modelId, maxCandidates, maxObserved`；结果状态 `UNIQUE|AMBIGUOUS|NO_MATCH|BUDGET_EXCEEDED|MODEL_UNAVAILABLE`；候选仅 `candidateId, hits, misses, pending, rank` | 仅在受控范围内反推；不返回原始种子；候选 id 为临时不透明标识；歧义/超预算不采用；不持久化、不记录候选 |
| `PredictionValidator` / `PredictionValidationReport` | 输入范围/模型/维度；输出逐预测 `HIT|MISS|PENDING`、`measuredOnly`、计数、覆盖率、时间 tick | 只读 P117 实测/扫描覆盖；只在完整扫描覆盖且实测无匹配时判 `MISS`；不写任何证据/日志；不改变 `PREDICTED` 等级 |
| `PredictionWritePort` / `SeedPrivacy` / `SeedDiagnostics` | `writeBatch(scope, batch)` 原子；隐私过滤/清理；原因码 `SEED.INPUT.INVALID`、`SEED.MODEL.UNAVAILABLE`、`SEED.BUDGET_EXCEEDED` 等 | 写口只委托 P117 预测批次；无原子写口→失败零写入；隐私过滤统一清空种子/输入/候选；诊断不带种子/坐标/矿表细节/异常文本 |
## 5. 实现规格
- **输入/会话**：去首尾 ASCII 空白；匹配 `[+-]?\d+` 且可解析为有符号 64 位则取该值，否则按 Java `String#hashCode()` 有符号 32 位值转 long；空/空白/超长数字拒绝，不把非法当 0；原始字符串不进入日志/异常/记录。`SeedSession` 关闭、切换 scope/dim/world、禁用/卸载即清空种子与候选；会话 id 用随机 UUID，不含种子信息。
- **预测流程**：`predict` 先核会话/范围/维度/模型/预算，超限或模型不可用零调用零写入；预测器只接受当前会话；模型输出裁剪到请求框、按 `(dimension,kind,key,bounds)` 去重，稳定排序，转换 `Deposit` 且只标 `PREDICTED`；写前复核不与实测同实体合并；`writeBatch` 原子成功后才返回批次；失败保留原预测/实测原样，不部分写、不覆盖、不重试旧批次。
- **证据隔离**：预测与实测/推断可同位并存但永不合并；不修改、不删除、不降级既有记录；不把预测标为已确认/可挖；`DEPLETED` 不因预测恢复；P117 若拒绝写入（版本/冲突/只读）即失败并诊断，不绕过 store。
- **校验**：只读加载 P117 预测、实测与扫描覆盖；`HIT` 需同维、同 kind、匹配的矿种/流体与空间重叠（矿脉按矿种+边界/样本容差，油田按流体+边界）；`MISS` 需目标区域被完整扫描且无实测匹配；部分/未加载/未知→`PENDING`；未扫描的预测不计对错；`measuredOnly` 单列；不修改预测；报告不落盘、不写日志、不自动重跑。
- **反推**：候选空间仅 `[rangeStart, rangeStart+span)` 且 `span≤maxSpan`、数量≤`maxCandidates`；用活动会话的模型逐个评估与已观察样本的匹配，优先命中数、其次未命中数、再按候选值稳定排序；`minHits=1`，最高分并列→`AMBIGUOUS`，无命中→`NO_MATCH`，越界/超预算→`BUDGET_EXCEEDED`；结果只带不透明候选 id 与计数，显式 `adopt` 才建立新会话；不自动采用、不自动预测、不输出种子。
- **线程/失败/禁用**：核心纯函数可并发只读调用；`SeedToolService` 非线程安全、由单一线程串行调用；不建线程/定时器/后台搜索；写 P117 受其存储串行；不依赖墙钟；UUID kind 不参与预测结果；异常仅转稳定诊断原因，不回显种子/输入；禁用保留 P117 预测与实测，清空内存会话，重启用不自动执行。
## 6. 算法预置
- **种子规范化**：十进制有符号 64 位（`-2^63..2^63-1`）为值种子；其余非空文本以 `String#hashCode()` 32 位有符号扩展为 long；`-0`→0；纯数字超范围不得回退为文本哈希；解析失败一律拒绝。
- **模型契约**：模型固定 `(PRNG 算法/调用次序、矿表、油田表、边界与高度规则、适用版本)`，`digest` 覆盖这些常量与固定向量；预测器只做参数裁剪/去重/排序/落库；同 `(seed,model,dim,box)` 必须同结果；模型变更只能新 `(id,version)`，不复用旧版本名。
- **预测批次**：`maxChunks=1024`、`maxDeposits=256`、`maxBoxChunks≤1024`；先量算成本再调用模型；超限拒绝、零写入；只输出框内/当前维度；同批重复记录取首个并计诊断；批次按 `(kind,key,bounds,id)` 稳定排序；不预测未请求的矿种/油田。
- **校验判定**：以实测 `MEASURED` 为唯一“已证实”对照；`HIT` = 同维同 kind 匹配矿种/流体且边界/样本在容差内重叠；`MISS` = 完整成功扫描覆盖内无任何实测匹配；`PENDING` = 未扫描、未加载、部分或未知；容差按模型/矿种固定，不按最近点强行配对；预测不因一次未命中被删改。
- **反推排序**：`hits` 降序 → `misses` 升序 → 规范化种子值升序；悬空/未观察样本不计；至少 1 个命中才有候选；最高分唯一才 `UNIQUE`，否则 `AMBIGUOUS`；预算 `maxSpan=65536`、`maxCandidates=4096`、`maxObserved=256`，先校验空间与成本，绝不全域穷举/联网。
- **隐私/开关**：原始种子只允许出现在 `SeedInput` 私有字段与 `SeedSession` 私有字段；`toString`、异常、诊断、返回批次、候选、语言文案、文件、命令参数、日志、协作包均不得含种子/输入原文；预测/候选/坐标也不进诊断与导出；模块默认关，启用/重启用不触发任何自动输入、预测、反推、采用或校验。
## 7. 边界表（10 条）
| # | 输入/触发 | 期望行为 |
|---:|---|---|
| 1 | 空/仅空白/超范围数字/非数字长文本输入 | 拒绝并给 `SEED.INPUT.INVALID`；不回显输入；不建会话、不写预测、不产生日志/文件 |
| 2 | 合法种子提交后关闭/重开/换 seed/换世界/切维度 | 旧会话与候选立即失效；不自动预测或采用；原始种子不落盘；诊断/toString 无种子 |
| 3 | 重复提交/同请求重试/双击预测 | 同会话同请求结果确定；不重复写预测；显式新批次才写；不隐式重试旧失败批次 |
| 4 | 模型缺失、版本不符、固定向量失败或 digest 不一致 | `MODEL_UNAVAILABLE`；零预测、零写入、实测/旧预测保留；不换未验证模型、不硬编码矿表兜底 |
| 5 | 范围/区块/预测数超限或预算不足 | 先拒绝并给 `SEED.BUDGET_EXCEEDED`；零部分写入；不后台续跑、不缩小范围暗自预测 |
| 6 | 预测与实测/推断/耗尽同位或同矿种 | 预测独立标 `PREDICTED`；实测/推断/耗尽保持原样；不合并/去重掉实测、不升级；冲突只计诊断 |
| 7 | P117 预测批次写入被拒/非原子/存储过新或只读 | 失败零写入，原数据保留；不直接写 `DataStore`/文件、不拆成逐条写；缺原子入口按 `BLOCKED` |
| 8 | 校验区域内扫描未完成、区块未加载或无覆盖 | 对应预测 `PENDING`，不是 `MISS`；`MISS` 仅在完整扫描覆盖且无实测证据；校验不写任何数据 |
| 9 | 反推并列最高分、无命中、候选超限或仅未观察样本 | 分别 `AMBIGUOUS`/`NO_MATCH`/`BUDGET_EXCEEDED`/`NO_MATCH`；不采用、不预测；候选不落盘/不进日志 |
| 10 | 模块禁用/卸载、重新启用、世界或维度切换 | 清空内存会话与候选；P117 预测原样保留且仍为 `PREDICTED`；重启用不自动输入/预测/反推/校验；不删数据 |
## 8. 施工步骤
1. 核对 P009/P010/P029 与 P117 的预测批次写入、范围/维度/覆盖查询、脱敏诊断签名；缺原子预测写入或覆盖事实查询时写 `BLOCKED`，不私建调查库/日志/网络入口。
2. 写 `SeedInput`/`SeedParser`/`SeedSessionId`/`SeedSession`/`SeedPrivacy`，先锁定解析规则、内存生命周期、脱敏 `toString` 与销毁路径。
3. 写 `SeedModel`/`SeedModelRegistry`/`SeedPredictionRequest`/`SeedPredictionBatch`/`SeedPredictor`/`PredictionWritePort`；实现预算、裁剪、去重、原子批次与模型自检，接 P117 写入。
4. 写 `SeedInferenceRequest`/`SeedCandidate`/`SeedInferenceResult`/`SeedInference`、`PredictionValidator`/`PredictionValidationReport`、`SeedDiagnostics`/`SeedToolService`/`SeedModule`；确认模块默认关、无自动动作。
5. 写 §7 十行与隐私泄漏测试（扫描字符串/诊断/返回对象/文件不含种子与输入），跑 §9；实机使用真实世界种子与真实 GTNH 模型验证预测/校验的步骤写入 PR；不以 fake 模型冒充实机。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAddonsJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.seed.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.seed.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望 `BUILD SUCCESSFUL`、测试 0 failed；fake 模型覆盖输入、批次、反推、校验与隐私；静态检查纯模型不 import `net.minecraft`/Forge/Gson/旧代码，无 `Logger`/文件写/网络/`seed` 进入日志或语言文案，模块默认关且无自动生命周期动作。**实机：未做**；在 GTNH 实例用已知种子/存档验证模型预测与实测对照、跨维/换世界会话销毁、禁用重启用无自动预测、日志/导出中无种子；记录实例/版本/存档/模型 digest/结果到 PR。
## 10. GitHub 交付
- 分支 `pkg/P120-seed-tools`（从含 P009/P010/P029/P117 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-seed): add memory-only seed sessions, bounded prediction and inference`、`test(r2-seed): cover validation coverage, atomic prediction writes and seed privacy`；不合并、不 force push。
- PR 标题 `[P120] 种子输入、反推、矿脉/油田预测与校验`；标签 `r2` `wave-6` `priority-p2` `module-addons`；里程碑 `R2 W6`。
- 正文按 `04` §5.2：写集；输入规范化/模型契约/预测批次/反推/校验/隐私规则；与 P117/P119/P010 接缝；§7 测试与命令输出；实机未做+步骤；偏离/`BLOCKED`。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；测试通过数；实机未做及步骤；偏离/未解决；`BLOCKED`：P117 无预测批次原子写入/覆盖事实入口、模型未验证、P009/P010 无合规作用域/脱敏接缝；`NEED_SHARED_CHANGE` 只上报。
## 11. 红线与回执
- 红线：只写 §3；不改 `rtsApi`/P117/P009/P010/P029/P119/P144/`main`/build/CI/旧代码；不写日志/日志文件/协作包/导出/网络/团队/服务端；不持久化或回显种子/输入原文；预测不标实测/推断、不覆盖/删除/提升既有证据；不自动启用/预测/反推/采用/校验；不写悬置项、并列备选或时限承诺。
- 回执：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；命令/通过数；实机未做+步骤；偏离；`BLOCKED` 条件：P117 无原子预测写入或覆盖查询、无已验证 GTNH 模型、P010 脱敏/诊断接缝缺失、P009 作用域不可用；`NEED_SHARED_CHANGE` 只报告，不自行扩 API。
