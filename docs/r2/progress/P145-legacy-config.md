# P145 · 旧配置、密钥与 UI 状态导入 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_MERGE**（分支已提交自验，待总控复核合入；不自行合并）
- 分支 / worktree：`pkg/P145-legacy-config` @ `.agents/worktrees/P145-legacy-config`
- 基线：`rewrite-v2` @ `a7f064d`（含 P143、P028整改、P011/P008/P009/P010 等已合入）
- 执行者：豆沙（dsh-2）
- 实际交付：`src/rtsCore/java/com/gtnhrts/rts/core/migrate/config/**` 6 文件、`src/main/java/com/gtnhrts/forge/migrate/**` 3 文件、`src/rtsPureTest/java/com/gtnhrts/rts/test/core/migrate/config/**` 4 测试类、`src/test/resources/fixtures/legacy-v015/config/**` 3 fixture、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.migrate.lang` 2 语言文件，共18文件；无既有/其他包/构建修改。
- 提交：`feat(r2-config): add legacy config, secret and UI-state migration`、`test(r2-config): cover dry-run, secret isolation, unknown keys and apply rollback`、`docs(r2-config): record P145 verification and handoff`（以最终 git HEAD 为准）。

## 交付内容

### core.migrate.config（6）
- `LegacyConfigValue(key,value,source)`：一条临时旧键值；原始值仅在内存，报告从不整体回显。
- `LegacyKeyMap`：只读源码 `RtsConfig` 与 `building/topdown/Config` 实际声明整理出的权威表，**107旧键 = RtsConfig 68字段 + rts_building 39字段**；`normalizeKey` 处理 Forge `B:/I:/S:/D:/F:` 前缀、字段别名（如 `B:aiToken`→`ai.aiLocalServerToken`）及 `rtsbuilding.<domain>.` 前缀；`Mapping` 记录旧键、目标、Dest、类型、旧/新默认、范围/枚举、重启标记、脱敏标记/原因。统计：**33 个 CONFIG 映射 + 2 SECRET + 72 UNSUPPORTED/保留报告**（RtsConfig：23 CONFIG +2 SECRET+43保留；rts_building：10 CONFIG视觉/确认 +29服务端/模块策略保留），无任意值选择；所有 CONFIG 目标为 P008 `ConfigSchemaRegistry` 接受的 `rts.<owner>.<group>.<name>` 四段键。
- `LegacyConfigMapper`：纯决策/应用/回退，构造 `(ConfigService,SecretStore)`。
  - `plan(importId,atMs,inputs)` 只读：未知键→UNKNOWN；已知无可迁目标→UNSUPPORTED；secret→非空且 SecretStore 未配置为 `SECRET_MIGRATE`，已配置 `SECRET_EXISTS` 不覆盖，空值 `SECRET_MISSING`；CONFIG 类型转换（BOOL 仅 true/false；INT 范围/枚举；DOUBLE 有限与范围；STRING 白名单/长度/控制字符）非法→REJECTED 不中止其他键；旧值=旧默认→`SKIPPED_DEFAULT old-default`；值等于新默认或旧AI开启保持默认关闭→`SKIPPED_DEFAULT new-default-or-disabled`；目标已有且与提议相同→skipped already-equal；目标已有用户值（snapshot存在且≠映射newDefault）且不同→`CONFLICT target-user-value-preserved`；其余→MIGRATE。**旧 AI 启用默认 true 绝不迁移成开启**：目标 `rts.ai.core.enabled` 新默认 false，旧true跳过、旧false等于新默认跳过，从未写true。
  - `apply(plan,confirm)`：confirm=false 抛 IllegalArgumentException 无写入；不可重复应用；只处理 MIGRATE（经 ConfigService.set，检查 ConfigUpdate.accepted；拒绝映射为 REJECTED reason update.code）与 SECRET_MIGRATE（经 SecretStore.write）；其他条目原样保留。成功写→`APPLIED`/`SECRET_APPLIED`；secret 报告条目 `secret=true,value=null`。无明文 secret 写 cfg/报告。
  - `rollback(applied)`：仅已成功 applied 且未回滚 id；APPLIED 经 ConfigService.set 恢复本次映射前的有效值（通常为新默认；CONFLICT/用户值从未覆盖故不在回滚集）；SECRET_APPLIED 仅删除本次新建的 secret；返回 `ROLLED_BACK` 或 REJECTED rollback-failed；成功后二次回滚抛 IllegalStateException。不改旧源/不直接磁盘。
- `LegacyConfigReport`：`Entry(oldKey,newKey,destination,status,reason,value,secret,restartRequired)`、`unknownKeys`（保序不可变）、`applyAllowed/applied/rolledBack`；12状态计数；`summaryJson()`仅含键/目标/状态/原因/计数，不含任何旧值或secret；`unknownKeysJson()`输出脱敏后的旧键表供写入 `imports/<id>/unknown-keys.json`。未知/不支持值原样保留（控制字符清理/≤256），但 key 命中 token/secret/password/apiKey/authorization/cookie/credential/prompt、team.*/server.*、含 `://` 或IPv4样式时一律 `***`；unsupported URL/prompt强制 `***`。CSV/JSON转义纯手写确定性。
- `LegacyUiStateMapper`：`PreferenceStore` 端口（`get/set/delete`）及 `MemoryPreferences` 内存适配；`plan(importId,atMs,state)`/apply/rollback 仅迁移 RTS 自身偏好：`ui.lastPage`/`lastPage`→`rts.ui.page.lastPage`，安全页名 `ui.page.<page>`→`rts.ui.page.<page>`，`ui.columnWidth.<page>` 整数20–2000→`rts.ui.page.<page>.width`，`keybind.<action>`/`keybinds.<action>`→`rts.keybinds.<action>`（camelCase action 接受，键值字符白名单）。其他模组 `keybindings.*` 不迁；foreignKeyOccupied 判定冲突→`CONFLICT keybind-conflict-other-mod`；已有偏好值不同→`CONFLICT target-user-value-preserved`；非法页/宽/键→REJECTED；`theme`/`ui.theme` 归配置映射（不由偏好吞）；任务/队列/存储缓存/农田/蓝图/生产/LP/恢复等业务键→`UNSUPPORTED business-state-not-migrated`，值不进报告；未知键→UNKNOWN，值只记`***`。apply 只写 MIGRATE，rollback 删除本次新增/恢复旧值。

### main Forge 侧（3）与资源
- `ForgeLegacyConfigReader`：构造 `(Path gameDir)`；`readRtsConfig()` 读 `config/gtnhrts.cfg`；`readBuildingConfigs()` 读 `config/rts_building/*.cfg`；`Result(values,warnings,sha256)`。只读 UTF-8 严格解码、单文件≤4MiB、不跟随符号链接、只读Forge风格 section `{...}` 与 `B:/I:/S:/D:/F:`键值；缺失/权限/非UTF8/截断/不平衡/损坏行只产 `RTS-DATA-001/003` 代码警告不抛异常，不记录任何值/异常原文；文件原始字节SHA-256保留供源不变校验。不调用Forge Configuration写接口、不改旧文件。
- `ForgeLegacyUiStateReader`：默认读 `config/gtnhrts/rtsbuilding-client-ui.rtsd`；`Result(preferences,warnings,sha256)`；只解析扁平 JSON string/scalar偏好，嵌套数组/对象（tasks/storageCache等）整段跳过仅告警键名不回显内容；≤1MiB、严格UTF-8、缺失/非UTF8/损坏只告警。不解析业务数据/不启动MC。
- `LegacyConfigImportCommand`：无头 facade，构造 `(gameDir,ConfigService,SecretStore,PreferenceStore,Predicate<String> foreignKeyOccupied)`；`dryRun(importId,atMs)`读旧cfg+旧UI状态，把 UI `theme` 作为旧 `ui.uiThemeId` 交配置映射，返回 `Bundle(configPlan,prefPlan,readWarnings)`；`apply(bundle,confirm)`返回 applied bundle；`rollback(applied)`返回 rolled bundle。纯协调，无实际 Forge dispatcher 注册/UI；报告JSON由调用方从report读取/落盘。
- 语言：`en_US/core.migrate.lang` 16键、`zh_CN/core.migrate.lang` 16键（标题/dry-run/apply/rollback/unknown/unsupported/conflict/rejected/skippedDefault/migrated/secretMigrated/secretExists/secretMissing/corrupt/confirm/rollbackDone）。
- 合成 fixture `legacy-v015/config`：Forge风格 `gtnhrts-cfg.txt`（含默认true AI、fake token/api key、unknown/team/server、显式model/model rounds等）、`rts-building.cfg`、`ui-state.json`（theme/页面/列宽/键位/业务tasks/storageCache/未知键）；token为明显 `TEST_ONLY_NOT_A_REAL_*` 假值，无真实密钥/服务器。

## 验证证据（独立 ASCII 镜像 `wt-p145-build`）

- `.\gradlew.bat compileRtsCoreJava --console=plain` → 成功（首轮修正switch后）。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.migrate.config.*" --console=plain` → **BUILD SUCCESSFUL in 28s，6/6 PASSED / 0 FAILED**：`LegacyConfigDryRunTest`(2)，`LegacySecretImportTest`(1)，`LegacyUnknownKeyTest`(1)，`LegacyConfigApplyTest`(2)。
- 全量 `.\gradlew.bat rtsPureTest --console=plain` → **BUILD SUCCESSFUL in 13s，359 PASSED / 0 FAILED**（基线353+本包6；无回归）。
- `.\gradlew.bat compileJava processResources compileTestJava --console=plain` → **BUILD SUCCESSFUL in 2m12s**（主源集 Forge readers/command、资源lang、MC test源集编译通过）。
- 额外无头手动探针（临时编译运行，不入库）：用三份fixture复制到临时游戏目录调 `ForgeLegacyConfigReader`/`ForgeLegacyUiStateReader`：rtsValues=22/readable=true/hash1；buildingValues=11/hasGhost=true；uiValues=9/warnings仅 complex-state-value-skipped:tasks/storageCache/hash64/tasksKey=false；非UTF-8字节→readable=false warnings `[RTS-DATA-001:non-utf8:gtnhrts.cfg]`；截断section→readable=false warnings `[RTS-DATA-001:truncated:gtnhrts.cfg]`；补全后恢复readable=true，PROBE_OK。
- 覆盖：107键表全覆盖/唯一/四段目标；dry-run零写入 ops.files为空、config revision0；旧AI开启默认 skipped-default；旧默认/默认UI玻璃 skipped；端口70000→REJECTED value-above-max、颜色red→REJECTED invalid-double且其他显式model/width继续MIGRATE；secret只写FileSecretStore并在dry/applied报告、未知报告、cfg与所有非secret输出文件中0明文（扫描ops.files）；已配置secret不覆盖报告SECRET_EXISTS；空secret SECRET_MISSING；回滚删除新建secret并恢复config默认；未知/团队/服务端/URL/prompt/未知token未知值全`***`，非敏感 `foo=bar`保留，未知值不写cfg；R2已有主题light保留且CONFLICT报告cfg哈希不变；显式model/port/glass/animation/architect应用后值正确、旧AI enabled仍false；rollback恢复默认且重复rollback拒绝；UI偏好页面/列宽/键位迁移、业务tasks/storageCache不迁、与外部占用B冲突报告不覆盖、已有lastPage保留、rollback恢复/清理。
- 静态：core新包无MC/Forge/LWJIT/Gson/旧包/直接磁盘IO/线程/System.out；仅main forge.migrate读者使用java.nio只读旧文件；无新增依赖/构建修改。

## 偏离 / 已知限制 / 给后继（NEED_SHARED_CHANGE）

1. **测试源集路径 docs §3 vs §7 矛盾**：§3 把四个测试列在 `src/test/java/com/gtnhrts/rts/migrate/config/`，但 §7 第一条验证命令是 `rtsPureTest --tests com.gtnhrts.rts.test.core.migrate.config.*`。本包把四个纯测试放 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/migrate/config/`，使纯核心测试在无MC classpath下运行并通过（6用例）；`src/test/java/com/gtnhrts/rts/migrate/config/` 未新增文件，故第二条 `r2Test --tests com.gtnhrts.rts.migrate.config.*` 无匹配用例（未伪称通过）；仅执行 `compileJava/processResources/compileTestJava` + 手动探针验证main读者。若总控要求MC侧JUnit，可将探针转为src/test测试（需接受额外文件或移动）。
2. **目标键四段适配（需总控裁决）**：P008实际 `ConfigOption/ConfigSchemaRegistry` 要求 `rts.<owner>.<group>.<name>` 至少四段且 owner匹配，而P145文档冻结的 `rts.ai.enabled/port/provider/model`、`rts.ui.theme`、`rts.architect.*` 等多为三段/概念键，直接注册会被P008以invalid-key拒绝。本包保留实际四段可注册名：`rts.ai.core.enabled/model/maxToolRounds/port`；`rts.ui.theme.mode`、`rts.ui.glass.{blurSigma,tintStrength,edgeGlow,bloomStrength,iosBlurLevel,transparency,frostOnly}`、`rts.ui.island.{style,rotate,showFps,showPing,showClock}`、`rts.ui.hud.{neiSidebars,builderNeiSidebars}`、`rts.ui.terminal.{filter,sort}`、`rts.ui.scale.commanderWidthPercent`、`rts.ui.animation.enabled`；`rts.architect.visual.{blockGhostPreview,placeBlockGhostAnimation,destroyBlockGhostAnimation,wireframePreview,placeWireframeAnimation,destroyWireframeAnimation,rangeDestroySkeleton,inventoryRtsButton}`、`rts.architect.confirm.keyboardBatchConfirm`。Secret 名按要求保持 `rts.ai.token`/`rts.ai.apiKey`（直接FileSecretStore，不经ConfigSchema）。这些配置的具体schema/默认归属由P130/P014/后续模块定义；测试用真实 ConfigSchemaRegistry/ConfigServiceImpl 注册全部33目标证实可写入。若必须发布文档字面三段键，需要P008/契约正式变更，本包不改P008。
3. **旧 provider URL 不自动迁移**：`ai.aiApiBaseUrl`（可能含凭据/自定义endpoint）归UNSUPPORTED并强制`***`；`aiSystemPromptExtra`（自由文本可能含敏感）UNSUPPORTED强制`***`；旧 `uiCustomPaletteJson` 自定义色不在2.0支持范围→UNSUPPORTED保留原值(非secret)在报告不写cfg。旧 `aiLocalServerEnabled/aiApiEnabled=true`（旧默认）不迁移启用；没有自动启用任何可选模块；旧 `enableBlueprints/enableSurvivalProgression`等模块/服务端策略不自动迁移，归保留报告（实际RtsConfig 68字段中无每模块Enabled字段；MODULE_ENABLED目的枚举预留未被表使用）。33 CONFIG+2 SECRET=35旧键显式可迁，其余72已知但无R2 v1用户配置目标，均逐键报告不丢失。
4. **默认/用户值检测**：P008 `ConfigService.snapshot()` 只暴露有效值，不含“该键是否被用户显式设置”的provenance。本映射把 snapshot 值等于映射 `newDefault` 视为未改默认、允许旧显式非默认值写入；若用户曾显式设置成恰等于新默认且不同旧值，会被当默认覆盖（极窄）。已有用户非默认值→CONFLICT保留。需要严格provenance时建议P008增加explicit/touched查询或P115写入前记录。`rollback` ConfigService没有delete-reset API，因此恢复默认通过`set(default)`写回；快照语义恢复但cfg文本可能保留显式默认条目/备份文件，不是字节级cfg恢复；secret回滚仅删除本次新建（已有从不覆盖/不删）。
5. **UI偏好写端口自定**：P008/现有代码未提供通用preference store；本包`LegacyUiStateMapper.PreferenceStore`（get/set/delete）及MemoryPreferences为纯端口，实际 `rts.ui.page.*`/`rts.keybinds.*` 存储需P014/P115/后续偏好服务适配；`LegacyConfigImportCommand`为无头facade，**未注册Forge `/rts2`命令、未挂UI按钮、未写imports/<id>/report.json或unknown-keys.json到磁盘**，仅提供report/summaryJson/unknownKeysJson由集成层落盘。P147/后续需接命令与实际ConfigService/SecretStore/PreferenceStore。UI旧状态文件默认路径为按文档的 `config/gtnhrts/rtsbuilding-client-ui.rtsd`，真实路径若不同由Forge reader调用方传read(file)；未接真实旧世界/客户端。
6. **读取器/安全边界**：旧cfg主读取器为自有只读解析器（非Forge Configuration），只支持常见section/键值；不解析 Forge数组续行/转义；非UTF8/截断/坏行告警但不崩溃；fixture为合成样例不是生产真实配置。`ForgeLegacyConfigReader.readBuildingConfigs()`只返回values不返回每文件警告/哈希（每文件readFile内部处理）；需要逐文件哈希的集成可调用readRtsConfig或扩展API。`ForgeLegacyUiStateReader`仅flat JSON，嵌套复杂值跳过仅告警键名，未做JSON库依赖；真实旧状态可能更多格式由P147样例验收。原始secret在内存pending map短暂存在至apply/rollback，不写日志/报告；异常不回显值/异常文本。未知键不自动写入cfg，仅报告表；报告脱敏是规则/键名启发式，非完整DLP。
7. 未实机、未打包、未安装、未跑全量 r2Test；未用真实旧配置/密钥/服务器地址样例（fixture全合成假值）；真实旧 cfg 人工核对/S11/S15留P147。

## 回执

```text
P145 完成回执（豆沙）
- 结论：DONE_WITH_CAVEAT（core纯测6/6、全量纯359/0、main编译+资源成功、手动读者探针OK；待总控复核合入）
- 写集：core.migrate.config 6 + main forge.migrate 3 + rtsPureTest 4测试 + fixtures3 + lang2 =18；无既有/构建修改
- 旧键覆盖：LegacyKeyMap 107（RtsConfig68 + rts_building39）；33 CONFIG显式映射 +2 SECRET；72 UNSUPPORTED逐键保留报告；旧AI默认开启从不迁移true
- 验证：rtsPureTest --tests core.migrate.config.* 6/6 PASSED；全量rtsPureTest 359 PASSED/0 FAILED；compileJava/processResources/compileTestJava BUILD SUCCESSFUL 2m12s；无头手动探针rts22值/building11值/UI9值+复杂业务跳过/非UTF8+截断告警OK；未跑r2Test过滤（见偏离1）
- 实机：未做（纯核心+headless读者+合成fixture）
- 偏离：测试按§7放rtsPureTest不按§3 src/test；目标键为兼容P008实际四段校验改为rts.ai.core.*/rts.ui.*/rts.architect.*；providerUrl/prompt/customPalette不迁；ConfigService无explicit provenance/ reset，rollback为写回默认非字节级；UI偏好store与命令注册/报告落盘待集成；未实机
- 未解决：需总控确认四段目标键适配与测试路径；真实旧配置样例/P147/命令UI接线待后续；等待复核/合入/推送
- 给后继：P014/P115/P147注入 ConfigService/SecretStore/PreferenceStore，注册相应schema；调用 LegacyConfigImportCommand.dryRun→玩家确认→apply→需要时rollback；取 report.unknownKeysJson 写 imports/<id>/unknown-keys.json，report.summaryJson仅摘要可展示；永不打印pending secret、LegacyConfigValue原始密钥；旧源只读不写；P146/P149引用本包报告与回执
```
