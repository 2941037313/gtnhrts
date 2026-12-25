# P077 · 收藏、常用方案、手选与导入导出 — 实时交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `8627e34`**（最终clean分支 `pkg/P077-recipe-favorites @ 01ee44f`，基269ef33，提交 `d623269` feat / `2f34a70` test / `01ee44f` docs；2026-12-25 12:08 总控复核合入；最新含P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsAutoCoreJava compileRtsAutomationJava r2Check --no-daemon` BUILD SUCCESSFUL 2m26s，**1062 PASSED/0 FAILED** = 纯测试723（既有696+P07727：Model4/Matcher5/Export3/Import9/Policy6；171纯套件bad0，P016 ArchUnit/纯模块/语言/源码守卫全绿）+ r2Test339（既有332+P0777：RepositoryPersistence5/FileExchange2；全部bad0）；与交付时旧基线703+232=935一致无回归。diff44路径=autocore.recipe.favorite26生产+automation.recipe.favorite6生产+en/zh automation.favorite.lang各46键+纯测6+r2Test3+交接，仅本包无API/build/Kinds/CI/VERSION/旧码修改。实现/证据见原交接：不可变FavoriteEntry/List+规范化配方快照/自校验checksum/P009 strict codec；特征键匹配EXACT/唯一样本等价需确认/逐字段diff/多候选/缺配方不猜；版本化checksum导出仅选中收藏值、owner脱敏export、预览→显式文件；导入逐条报告+确认rebind/field-change、同名不同内容自动(2)/同id冲突-2保留双方、相同去重、外层或逐条坏/过新/超限拒绝且零写；FavoritePolicy仅显式PINNED加pins/base pin优先/冲突不选边/回收受allowRecycle，PREFERRED/MANUAL仅只读建议；FavoriteStore/Repository真实P009 DataStoreImpl+Nio持久化/作用域隔离/CAS/备份回滚/quarantine只读原字节保留+真实文件交换（exports/files等）。Caveats接受并保留：P009内置Kinds无GLOBAL+PLAYER收藏kind，FavoriteStore.kindSpec()/registerKind(KindRegistry)按P117先例供组合根显式注册，未改P009/C09，未注册不得冒称可用；P014/P028/P064/P110/P015/P144未接线（无真实游戏命令/UI/自动planner消费，仅纯API+facade）；旧格式仅拒绝由P144负责；交互式多候选修复未实现；P009备份时间戳仅秒级，同秒多次保存确定性(createdAt,file)取备份；未实机/未真实MC/未打包/无独立reviewer仅总控复核)
- 分支 / worktree：`pkg/P077-recipe-favorites` / `.agents/worktrees/P077-recipe-favorites`。
- 合法基线：`rewrite-v2@269ef33`（代码 `a6f48bb`；2026-12-25 11:15 Asia/Hong_Kong）。
- 提交：`d623269` feat（生产实现 + 双语语言）、`2f34a70` test（纯测试 + r2Test）、本交接提交。
- 最后更新：2026-12-25 12:10（Asia/Hong_Kong）。

## 1. 实际写集（严格 P077 授权范围）

- 纯生产：`src/rtsAutoCore/java/com/gtnhrts/rts/autocore/recipe/favorite/**` **26** 文件
  （含 `package-info.java`；仅 JDK / `rtsApi` / `rtsCore`，无 MC/Forge/Gson/IO/线程/随机/静态可变）。
- 适配层：`src/rtsAutomation/java/com/gtnhrts/rts/automation/recipe/favorite/**` **6** 文件
  （`FavoriteStore`、`FavoriteRepository`、`FavoriteFileExchange`、`FavoriteService`、`FavoriteDiagnostics`、`package-info`）。
- 语言：`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/automation.favorite.lang` **2** 文件，各 **46** 键，UTF-8 无 BOM，键集完全一致，前缀 `rts.automation.favorite.`。
- 测试：`src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/recipe/favorite/**` **6** 文件（1 夹具 + 5 测试类 27 `@Test`）；
  `src/test/java/com/gtnhrts/rts/automation/recipe/favorite/**` **3** 文件（1 夹具 + 2 测试类 7 `@Test`）。
- 文档：仅本文件。**没有**修改 API、`build.gradle.kts`、P009/P009 `Kinds`、P016 门禁、CI、VERSION、旧源码/旧资源、其他包人或 worktree。无正式打包/安装。

## 2. 纯侧 `autocore.recipe.favorite`

### 2.1 值模型、规范化、校验与校验和

- `FavoriteSelectionMode{PINNED,PREFERRED,MANUAL}`；`FavoriteAction{IMPORT,CONFIRM_REBIND,CONFIRM_FIELD_CHANGE,KEEP_BOTH,RENAME,REPAIR,SKIP,DEDUPLICATE}`；
  `FavoriteMatchStatus{...}` 含 EXACT/NAME_ONLY/NEW/SAME_NAME_CONFLICT/SAME_ID_CONFLICT/EQUIVALENT_REBIND/FIELD_CHANGED/MULTIPLE_CANDIDATES/RECIPE_UNAVAILABLE 及格式/损坏/上限拒绝状态。
- `RecipeSelectionSnapshot(recipe, branchId)`：不可变；对配方做**语义规范化**——替代物品/流体按 `canonical()` 排序去重、控制器/允许机器 ID/标志稳定排序、输入/输出槽位顺序与数值原样保留；`branchId` 是可选手选分支标签（默认空，仅作建议/记录，不执行任何工作）。`featureKey()` 为排除 RecipeId 与 sourceId 的完整特征 SHA-256。
- `FavoriteEntry(id,name,targetKey,recipeId,selection,selectionMode,tags,formatVersion,checksum,ownerScope)`：
  - 校验 id `[a-z0-9][a-z0-9._-]*`（≤64 默认）、显示名非空无控制字符（≤64 code point）、标签为排序去重的小写稳定词、目标必须是 ItemKey/FluidKey、RecipeId 与快照一致、目标必须是该配方某个输出（PRIMARY/EXTRA、物品/流体均可）。
  - `checksum = "sha256:" + sha256(规范 JSON of 除 checksum 外全部字段，含 ownerScope/formatVersion)`；规范构造器重算并拒绝任何篡改（`RTS-FAV-004`）。
  - `formatVersion=1`；过新在解码阶段返回 `RTS-FAV-003`，旧/未知返回 `RTS-FAV-002`。
  - `ownerScope` 本地为 C09 `ScopeKey` 规范值（global / solo|multi / players uuid），只用于 P009 同域隔离；导出时一律替换为字面 `"export"` 并重算 checksum，不携带原作用域。
  - 提供 `create/withId/withName/withOwnerScope/withSelectionMode/withTags/withSelection`，每次派生均重算校验和。
- `FavoriteList(formatVersion=1, revision, entries)`：条目按 id 排序、id/显示名唯一、同一 ownerScope；`withEntries` 仅在内容变化时 revision+1，否则返回原对象。`FavoriteLimits` 默认 1024 条 / id 64 / 名 64 / 标签 32×16 / JSON 1 MiB（硬上限 16 MiB 可配置）。
- `FavoriteCodec implements P009 Codec<FavoriteList>`：严格字段/类型/枚举/整数/范围/唯一性解码；未知/缺字段→`DataCodecException` 带稳定 `$.entries[i]...` 路径；payload/list/entry 版本过新→`RTS-DATA-002`；payload 超限→`RTS-DATA-003`；每条 ownerScope 必须等于 P009 信封 scope，否则拒绝；不直接写文件。

### 2.2 特征匹配与逐字段差异（`FavoriteMatcher`）

- `FavoriteMatcher.index(RecipeCatalog)` 一次建立 byId / byFeature(index)，只使用合法可规范化配方，稳定排序；`resolve(snapshot, sourceIndex)` 返回 `Resolution(status,resolvedRecipe,diff,candidateRecipeIds)`。
- 判定顺序：同 RecipeId 且特征键相同→`EXACT`（使用活目录配方对象）；否则按特征键找全目录等价：恰一条→`EQUIVALENT_REBIND`（报新旧 RecipeId，`resolvedRecipe`=候选，必须确认）；多条→`MULTIPLE_CANDIDATES`（不选，列候选 ID）；否则同 ID 存在但特征不同→`FIELD_CHANGED`（唯一等价版本给候选和逐字段 diff；同 ID 多个不同特征仍判多候选）；都没有→`RECIPE_UNAVAILABLE`（缺模组或配方删除共用此证据状态，不凭产物名猜，不宣称能区分具体缺哪个模组）。
- `FavoriteJson.diffSnapshots` 生成 `FavoriteDiff(sourceIndex,field,before,after)`：键覆盖 `selection.branchId`、`recipe.id/kind/machineGroup/durationTicks/flags/inputCount/outputCount`、每个输入的 anyOfItems/anyOfFluids/count/use/consumeChanceBp/batchQuantum/toolUsesPerBatch、每个输出的 item/fluid/count/chanceBp/role、每个条件（minTier/requiredHeatK/cleanroom/requiredCircuit/controllerAnyOf/allowedMachineIds/formed/maintenance）、fuel 各字段；长值仅输出安全摘要（前 ≤128 字符 + SHA-256 前 12 位 + 长度），不输出原始私有负载。显示名变化不属于配方特征 diff，由导入行标 NAME_ONLY。

### 2.3 版本化导出（`FavoriteExporter/FavoriteExport/FavoriteExportPreview`）

- `FavoriteExporter.select(list, ids)` 保留调用者选择顺序，缺 id→`RTS-FAV-009`，重复 id→`RTS-FAV-001`。
- `preview(entries[,limits])` 是写文件前唯一入口：拒绝空选、重复 id/名、超条目/字段/字节上限；所有条目重新绑定到 `"export"` 后算 checksum；生成规范 JSON（无多余空白、UTF-8 无 BOM）与字节。`FavoriteExportPreview` 不可变且 `bytes()` 返回副本，同时暴露 entries/checksum/json/byteLength 供 UI 预览确认。
- 传输 JSON 顶层严格四字段：`formatVersion=1`, `generator="gtnhrts-rts2/favorites"`, `entries`, `checksum`；checksum 覆盖前三字段规范 JSON。条目仅含 id/name/targetKey/recipeId/selection(recipe+branch)/selectionMode/tags/formatVersion/checksum/ownerScope=`export`。
- **无**机器坐标、玩家名/UUID、账号、服务器地址、网络身份、库存、蓝图、任务或原始 ownerScope；仅这是一份用户显式选中的收藏值数据。导出纯函数无 IO/上传/自动保存。

### 2.4 导入计划（`FavoriteImporter/FavoriteImportPlan/Report/Item/Options`）

- `plan(existing,catalog,bytes,options,ownerScope[,limits])` 纯函数，绝不改入参或写盘；`reject(existing,status)` 给文件边界超限/拒绝提供空变更报告。
- 大小先检（默认 1 MiB，`RTS-FAV-005`）；严格 UTF-8（BOM/坏字节拒绝）、`CanonicalJson.parse`、顶层版本先于 shape（>1→`RTS-FAV-003`，<1→`RTS-FAV-002`）、顶层严格字段/生成器、条目数上限、外层 checksum；任一顶层失败→一条 sourceIndex=-1 的 rejected 项、after==before、零写入。顶层不可信损坏整份拒绝；外层 checksum 通过后，每条仍独立校验条目 checksum/版本/shape/ownerScope=`export`/限制，坏条目仅逐条 rejected，不影响同文件其他有效行。
- 每条解析为 exported 值 → 对活 `RecipeCatalog` 做上述特征解析：
  - `EXACT`（目录仍完全一致）或新条目：尝试导入；
  - `EQUIVALENT_REBIND`：**仅当** `FavoriteImportOptions.confirmedRebindIndices` 明确包含该 sourceIndex 才导入；用目录候选的 live RecipeId/配方替换，保留 id/name/target/mode/tags/branch；`rebound` 仅统计此类已接受条目；否则 needsRepair，resolvedRecipe 仍展示候选并给 `CONFIRM_REBIND,SKIP`。
  - `FIELD_CHANGED`：仅当 `confirmedFieldChangeIndices` 包含该行才接受当前目录中该 ID 的 live 配方快照（逐字段 diff 保留在 item/report）；否则 needsRepair，给 `CONFIRM_FIELD_CHANGE,REPAIR,SKIP`。不同行号不会误确认。
  - `MULTIPLE_CANDIDATES`/`RECIPE_UNAVAILABLE`：永远 needsRepair，不自动选、不启用，给候选 id 列表或空及 `REPAIR,SKIP`；即使同 index 被确认也不绕过。
- 已接受候选按 `semanticSignature = SHA-256(targetKey,selection(recipeId+完整特征+branch),selectionMode,tags)` 与当前列表（含本批先前已接受项）比对；这是有意的**全内容匹配，id/显示名不是身份**：
  - 完全相同（同显示名，不管 id 是否同）→`EXACT`，skipped+去重，不新增不改旧；
  - 仅显示名不同、其他语义相同→`NAME_ONLY`，skipped+不新增、**保留旧显示名与旧配方不变**（display diff 记录 name 前后值），不重复也不静默重命名；
  - 无语义重复但 id 已被不同内容占用→`SAME_ID_CONFLICT`，自动分配确定性 `<id>-2/-3...`（截断到 id 上限）；
  - 无 id 冲突但显示名已用于不同内容→`SAME_NAME_CONFLICT`，自动追加 ` (2)/(3)...`（按 Unicode code point 截断到 64）；两者同时冲突时分配新 id 且名加序号；双方保留，旧条目逐字节不变；
  - 其他匹配成功→`NEW`，追加；全部只追加新条目，旧条目和运行中状态绝不覆盖/不重排/不自动开工。
- 计数口径：`accepted`（实际/计划新增条数，含已确认 rebind/field-change 新收藏）、`needsRepair`（未确认 rebind/field-change、缺配方、多候选）、`skipped`（EXACT/NAME_ONLY 已有）、`rejected`（损坏/非法/格式/超限）；四者互斥且和=items.size()；`rebound` 是 accepted 子集，只统计以唯一等价重绑并成功新增的条目；`diffs` 按行汇总全部 item.diff。每项还带 applied、assignedId/assignedName、resolvedRecipe、candidateRecipeIds、actions，供 UI 逐行显示。`after` 仅在确有新增时经 `withEntries` 增 1 revision；`needsWrite()` 判定是否需 P009 CAS 保存，预检/拒绝/全部重复均零写。

### 2.5 规划策略桥（`FavoritePolicy`）

- `apply(base,favorites,catalog)` 纯函数：只把 mode=`PINNED` 且经 live 目录解析为 `EXACT` 的收藏加入 `PlanPolicy.pins`；`PREFERRED/MANUAL` **永不**自动写入 pins，只经 `advisoryPreferences()` 暴露 `PREFERRED` 优先、再 `MANUAL`、按稳定 id 排序的只读建议映射（供 P064/UI 显式消费，当前未接线）。
- base 已有 pin：同配方等效无冲突不改；不同配方→保留 base，冲突 `base_pin_conflict`；两个收藏为同一 targetKey 固定不同配方→都不写入，冲突 `favorite_pin_conflict`；配方不存在/多候选/ID 变更/特征变更→分别 `recipe_unavailable/recipe_ambiguous/recipe_id_changed/recipe_changed`；RECYCLE/DISASSEMBLY 配方仅在 base.allowRecycle=true 时允许 pin，否则 `recycle_disabled`。
- 冲突列表按 targetKey.canonical + reason 稳定排序并去重；不改 mode/allowRecycle/allowChancedTarget/allowUnverifiedStation/costOrder/tieBreakVersion；不改库存/权限/安全/世界/任务/运行中订单；不自动重算任何计划。返回值 `Result(policy,conflicts,changed)`，无变化时 `policy==base`。

## 3. Automation `automation.recipe.favorite`

- `FavoriteStore`：原生 P009 适配（`DataStore.handle(key,new FavoriteCodec())`），kind=`recipe-favorite`、name=`favorites`；`kindSpec()`/`registerKind(KindRegistry)` 提供 GLOBAL+PLAYER、非维度、QUARANTINE、owner `automation`、非 module namespace、最大 4 MiB、保留 2 备份。`ScopeId.global()` 与 `ScopeId.solo/multi.player(uuid)` 生成相互隔离的 DataKey；solo/multi world scope 直接拒绝。`load()`：缺失→READY 空列表 checksum=null；存在→经公开 `EnvelopeCodec.encode/decode` 从同 canonical payload 派生实际 expectedChecksum 以便新实例继续 CAS；P009 `DataStoreException`（损坏/过新/超限/IO）→READ_ONLY + 空默认 + `lastCode=RTS-FAV-007` + `underlyingCode` 仅稳定 P009 code + 脱敏诊断（永不含 names/ids/bytes/异常文本），绝不覆盖/删除原文件。`save()` 仅 READY 用当前 checksum 调 `handle.save`，失败保留旧 list/checksum；`reload()` 供恢复后重读。
- `FavoriteRepository`：串行同步仓储；`load/list/state/lastCode/underlyingCode`。`add(draft)` 强制 rebind 到本 repo 的 ownerScope 并重算 checksum；完全相同名称+语义→返回已有对象、不写不涨 revision；同名/同 id 不同内容→用 `FavoriteNaming` 确定性 `<id>-2`、`Name (2)` 双方保留；超 maxEntries→LIMIT。`remove(id)` 缺省 false，存在则 CAS 保存新 revision；不物理删除整个数据集。`planImport` 只算不写；`importFavorites` 需要时才一次 `store.save(plan.after)`；CAS/write 失败映射 `RTS-FAV-006`（底层 RTS-DATA-005）或 `RTS-FAV-008`/`RTS-FAV-007`。`backups()` 透出 P009 Backup 列表；`rollbackLastBackup()` 仅显式调用：按 createdAt 再 file 确定性选择最近 P009 备份并 `DataStore.recover(RESTORE_BACKUP)`，成功后 reload；当前被替换版本由 P009 移入 quarantine，不自动回退、不改源。
- `FavoriteFileExchange`：纯显式用户路径（规范化绝对路径，不自动建父目录、不默认指向数据根）；读用 NOFOLLOW_LINKS 校验常规文件、先 size 后 `readNBytes(max+1)` 双重限额，不 OOM；写只接受已经预览的 `FavoriteExportPreview.bytes()`，写同目录 `CREATE_NEW` 临时文件→全写→`force(true)`→`ATOMIC_MOVE+REPLACE_EXISTING`（仅文件系统不支持原子移动时对该用户导出文件退回普通 replace）；失败清理临时文件并抛脱敏 `RTS-FAV-010`，不留半成品。无网络/上传/下载。
- `FavoriteService`：薄显式 facade 把 repository+exporter+exchange 串联：`previewExport(ids)` 不写；`exportToFile(ids,path)` 先预览再写；`previewImport(path,catalog,options)` 读取并只计划；`importFromFile` 读取+计划+CAS 提交（读文件超限在 service 边界变为 `FavoriteImporter.reject(...,LIMIT_EXCEEDED)` 报告，不触碰现有收藏）；`rollbackLastBackup/backups`；`effectivePolicy(base,catalog)` / `advisoryPreferences()` 仅显式调用。未注册任何 P015 命令/P110 页面/P014 启动钩子/P107 UI 宿主，未启动任何线程/调度器。
- `FavoriteDiagnostics`：module `automation.recipe.favorite`，只发 code/messageKey/kind/detail 白名单净化 token，吞 sink 异常，不影响存储。

## 4. 验证证据（实际跑过）

- 构建环境：工作目录/工程路径含非 ASCII 导致 Gradle Worker 失败，按团队既有做法复制干净源码树到 ASCII 临时镜像 + ASCII `GRADLE_USER_HOME`（既有缓存副本）实际编译/运行；未改仓库构建或脚本，镜像/测试临时文件未提交。未打包、未改版本、未安装。
- **定向**（最终代码）：
  - `rtsPureTest --tests "com.gtnhrts.rts.test.autocore.recipe.favorite.*"`：5 测试类 **27/27 PASSED**（Fixture 不算测试）：
    `FavoriteModelTest` 4、`FavoriteMatcherTest` 5、`FavoriteExportTest` 3、`FavoriteImportTest` 9、`FavoritePolicyTest` 6。
  - `r2Test --tests "com.gtnhrts.rts.automation.recipe.favorite.*"`：2 测试类 **7/7 PASSED**：
    `FavoriteRepositoryPersistenceTest` 5、`FavoriteFileExchangeTest` 2。
- **整树 `r2Check --no-daemon --console=plain`**：**BUILD SUCCESSFUL in 2m 5s**；JUnit XML 汇总 **935 PASSED / 0 FAILED / 0 ERRORS / 0 SKIPPED** =
  `rtsPureTest` 165 suites / 703 tests（基线 676 + P077 27） + `r2Test` 53 suites / 232 tests（基线 225 + P077 7）；基线 `269ef33` 为 901/0（676+225），新增 34 用例全绿且无回归。P016 ArchUnit/语言键/源规则、P009/P047 等既有套件全部 0 失败。
- 覆盖点：快照规范化+稳定特征键/checksum 篡改拒绝/列表唯一性与 revision；EXACT、仅显示名变化、唯一等价重绑、机器/时长/炉温/洁净/输出概率逐字段 diff、多候选、缺配方/缺模组不猜、同 ID 变化且另有等价候选；导出隐私（player scope 原文与 UUID 不进 JSON）、多选顺序、空选/超量/超字节限额、预览无写与 bytes 防篡改副本；新增/重复/NAME_ONLY/同名不同内容自动 `(2)`/同 id 不同内容 `-2`/确认重绑/逐行确认字段变化/错行确认无效/多候选与不可用保持待修复/整份过新、旧格式、坏 JSON、BOM、超限、外层篡改、混合批计数和 revision；Pinned 写 pin 不改其他策略字段、PREFERRED/MANUAL 仅建议、base pin 优先、冲突收藏不选边、回收只在 allowRecycle、live 配方缺失/变更不 pin；真实 P009 的 global/player 两库隔离、重开载入、CAS 两写者冲突重试、删条目、局部备份/显式回退恢复上一保存版本且新版本留 quarantine、损坏与 dataVersion 过新只读保留原字节；真实文件 preview→write→read→import 到新 player scope、二次导入全去重零写、超大/坏/BOM/不存在/目录/missing parent/失败导出无临时文件残留。

### 最终 `--rerun-tasks` 复核

- 在 ASCII 镜像对最终提交代码执行 `gradlew.bat r2Check --rerun-tasks --no-daemon --console=plain`（强制重跑全部 72 个任务，含 `compileRtsAutoCoreJava`、`compileRtsAutomationJava`、`compileRtsPureTestJava`、`compileTestJava`、`rtsPureTest`、`r2Test`）：
  **BUILD SUCCESSFUL in 4m 41s**，退出码 0。
- 重跑后 JUnit XML 再汇总与上表一致：`rtsPureTest` 165 suites / **703 tests** / 0 failures / 0 errors / 0 skipped；`r2Test` 53 suites / **232 tests** / 0 failures / 0 errors / 0 skipped；合计 **935 PASSED / 0 FAILED**。P016 的 ArchUnit、纯模块边界、语言片段配对/键集/前缀、源规则全部绿；P077 新增 27+7 用例全绿，既有 901 用例无回归。

## 5. 已知边界、caveats 与未实机项（如实披露）

1. **P009 kind 增量**：C09 16 个内置 kind 没有同时允许 GLOBAL+PLAYER 的收藏数据集。按 P117 `SurveyStoreImpl` 先例，仅在 P077 提供 `FavoriteStore.kindSpec()/registerKind(KindRegistry)` 供组合根显式注册；未修改 P009 `Kinds`/C09。实际产品装配（P014/P028/其他 composition root）必须先注册 kind；本包不自行改共享注册表。建议后续总控裁决是否把 `recipe-favorite` 纳入 P009 内置 kind/C09 修订；当前不影响已测的自建 `KindRegistry`。
2. **未接真实调用方**：P064 计划服务不读取 `advisoryPreferences` 或 `FavoritePolicy.Result`；P110/P107 UI 未展示收藏/预览/导入报告；P015 命令未注册；P014/P028 未调用 `registerKind`/构造 repository/service；P144 旧收藏迁移未接。因此无真实 `/rts favorites` 命令或游戏界面，所有能力为可直接调用的纯 API/自动化 facade，不宣称端到端运行时已接线。
3. **导入修复仅到纯计划层**：多候选/缺配方的交互式手选候选重跑、修复后重新校验 UI 流程未实现（报告已给 candidateRecipeIds/actions/REPAIR）；字段变化仅支持对当前目录中同 ID 的唯一 live 配方按行确认，若该 live 配方的输出已不再包含收藏 target，该行会按不可接受拒绝而不静默改写目标。旧版 P144 收藏格式仅 `LEGACY_JSON` 枚举/旧 formatVersion→`RTS-FAV-002/003` 拒绝并保留报告，不解析旧源。
4. **回退备份时间粒度**：P009 Backup.createdAt 由文件名秒级 UTC 生成；同一秒内多次不同内容保存可能出现同时间戳，本包按 `(createdAt,file)` 确定性择一，不保证严格“上一修订”（正常跨秒保存已验证恢复上一版）。恢复当前被替换版本由 P009 quarantine 保留，不自动清理/自动回滚。
5. **未实机/未真实 MC**：所有验证为纯 JVM/无头 r2Test，未启动 GTNH/Minecraft，未扫描真实 GT/vanilla 配方目录、未验证真实存档/键鼠/UI/字体/提示/导入导出对话框/剪贴板/拖放；无独立 reviewer（仅本人自验 + 待山楂总控独立复核）。无网络/TLS/服务器/团队/服务端功能（按 C09 DEFERRED）。未生成正式 JAR/安装包。
