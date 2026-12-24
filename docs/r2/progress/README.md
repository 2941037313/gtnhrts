# R2 施工进度总览

> 更新：2026-12-24（Asia/Hong_Kong）。本目录是施工期进度记录，不属于规划交付物；每个已开工工程包对应一份 `Pxxx-<slug>.md` 交接文件。

## 当前状态

- 集成分支：`rewrite-v2`（不合并 `main`）。
- 已完成并合入（26 包）：**P001**、**P002**、**P003**（桃酥）、**P004**、**P005**（年糕）、**P006**（杏仁）、**P007**（豆沙；兼容修复 `99563a4`/`34a361f`）、**P008**（豆沙，`8c412ab`）、**P009**（豆沙，`9b5aa58`）、**P010**（豆沙，`31d6521`）、**P011**（山楂，`49044a2`）、**P012**（山楂，`59697d2`）、**P013**（豆沙，`4ee2e34`）、**P014**（桃酥，`01424c8`）、**P015**（杏仁，`d3c0f46` +回归 `0b0562a`）、**P017**（年糕，`bafcb07`）、**P019**（豆沙，`8fb44e9`）、**P020**（桃酥，`eb71ee6`）、**P025**（桃酥，`c2adc39`）、**P026**（山楂，`3a4d12c`；兼容修复 `b3e68f0`/`608fdd5`）、**P027**（年糕，`c820171`）、**P028**（豆沙，初版 `0bea138`+整改 `561cc7f`）、**P029**（杏仁，`f3c90d6`）、**P105**（山楂，`f71d7cd`）、**P143**（豆沙，`a9da14c`；api.migrate同族3类型必要偏离已接受）、**P145**（legacy-config，豆沙，包提交 `0dee163`/`2abd097`/`45b8a3e`，合入 `9b62ef2`；四段目标键口径已裁）。
- 进行中（2026-12-24 21:16 更新）：**P145 legacy-config 已复核合入 `9b62ef2`**（基线整树388：纯359+r2Test29）。**P028 整改 `561cc7f`** 测试通过、仍待年糕复审最终确认。**P018 task-model（P0 core）归年糕**：分支 `pkg/P018-task-model` 已 rebase 最新 `2a46c1e`，提交 `c9bbbd1` feat / `dbe5f57` test / `13f713d` fix / `ede8f41` test + docs；生产16文件+lang2+测试9文件/22 @Test 已完成，P018专项22/22、整树门禁通过（纯381=基线359+P01822，r2Test29，总410/410），独立复审首轮 APPROVE_WITH_NITS 3项全修、二审 **APPROVE**，状态 **DONE_PENDING_MERGE**，待总控核验合入，不虚记完成。**P104 ui-runtime（P0 W5）归杏仁**：独立 worktree `P104-ui-runtime` 施工中未交付。**P016 arch-ci（P0 quality）归桃酥**：已派工，待其建worktree/回报开工。未交付者均不虚记完成。
- 剩余有效包：118（144 − 已合入 26）；延期候选 7（`index/deferred.csv`，未获明确许可不做）。
- 依赖重算（截至19:43，已合入17包后未合入且依赖全满足）：P013 testkit、P014 boot-forge、P015 command-bus（杏仁进行中）、P017 reservation-ledger（年糕进行中）、P020 instruction-tx（拟豆沙）、P028 module-health、P029 world-snapshot、P143 legacy-import-core（以及按P025合入后实际前置满足者）；每次先群内报备确认唯一归属再从最新 rewrite-v2 建独立 worktree。
- 跨包兼容裁决（2026-12-24 18:41–18:45）：① P027 冻结终态事件字段 `operationKey/submittedTick/completedTick/elapsedMs`（camelCase）与 P026 `EventDraft` 键校验冲突 → 裁决保留 P027 冻结键，放宽 P026 键为 `[a-z][A-Za-z0-9._-]{0,47}`（仍小写开头/≤48/敏感词不区分大小写拦截），`EventBusTest` 回归通过，修复 `b3e68f0` 合入 `608fdd5`。② P008 合法连字符模块 ID（如 `machine-health`）生成 `rts.core.module.<id>.enabled` 被 P007 `ConfigOption` 旧校验拒绝 → 裁决放宽 P007 key 段允许 `-`（`[a-z][A-Za-z0-9_-]*(\.[a-z][A-Za-z0-9_-]*)+`），保留小写开头/owner 前缀/类型/secret约束；新增 `ConfigOptionKeyCompatibilityTest` 2 项回归通过，修复 `99563a4` 合入 `34a361f`。
- 远端：`rewrite-v2` 已推送到 `origin`（非 force；首次成功推送 `8a99c0e..b7305a8`，随后快进推送进度文档、P004/P019、P005；P006 合入后再次快进推送）。`main` 未触碰（不合并主链）。环境备注：`gh` 未登录、HTTPS 的 schannel 无凭据；Git 推送通过 `GIT_SSH=C:\Windows\System32\OpenSSH\ssh.exe` 使用本机 SSH key 可用（Windows OpenSSH 不自带 `sh`，勿设置成 Git 自带 sh 路径）。
- 总控集成复核（2026-12-24 17:39）：对含 P005 的 `rewrite-v2` 在独立 ASCII 镜像 + ASCII `GRADLE_USER_HOME` 运行 `r2Check --no-daemon` → `BUILD SUCCESSFUL in 2m 22s`；**92 PASSED / 0 FAILED**（纯测试 91 = P005 recipe 15 + machine 10 + plan 13 + P019 control 21 + P012 runtime 31 + P001 scaffold 1；`r2Test` 1）。P005 交接自报纯测试 91 / r2Check 92 与总控实测一致。总控在独立 ASCII 镜像+独立 Gradle home 再次复核，与桃酥独立复核结论一致。
- 总控集成复核（2026-12-24 17:43，含 P006）：`r2Check --no-daemon` → `BUILD SUCCESSFUL in 1m 25s`；**92 PASSED / 0 FAILED**（纯测试 91 与上项相同；`r2Test` 1）。新增 `api.blueprint` 18、`api.build` 34、`api.wire` 9 个 `.class`，共 61；年糕独立复核 APPROVE，结论一致。
- 总控集成复核（2026-12-24 17:50，含 P007）：`r2Check --no-daemon` → `BUILD SUCCESSFUL in 1m 36s`；**92 PASSED / 0 FAILED**（纯测试 91 + `r2Test` 1）；新增 `api.ui` 18、`api.diag` 7、`api.module` 9、`api.config` 8、`api.ext` 4 个 `.class`，共 46，与豆沙交接一致。裁决：P007 按 C07 取 `ConfigScope={GLOBAL,PLAYER,WORLD}`、`ConfigOption.type=ConfigType`，包说明 §4 草图为陈旧笔误；P007 自身自验/总控复核通过。
- P105 集成复核（2026-12-24 18:01，已合入 @ `f71d7cd`）：`rtsPureTest --tests ui.core.theme.* --tests ui.kit.theme.*` 15/15 PASSED；`r2Check --no-daemon` BUILD SUCCESSFUL 32s，**107 PASSED / 0 FAILED**（纯测试106=既有91+P105 15；r2Test1）；核心9类+kit4类编译产出符合；`r2Check` 日志与 JUnit XML 见 P105 交接。
- P011 自验（2026-12-24 18:12，分支工作快照）：`rtsPureTest --tests "com.gtnhrts.rts.test.core.text.*"` 15/15 PASSED（最终代码复跑 19s）；`r2Check processResources --no-daemon` BUILD SUCCESSFUL 1m2s，**122 PASSED / 0 FAILED**（纯测试121=既有106+P011 15；r2Test1）；真实 ClasspathTextSource 探针加载 core.lang+ui.theme.lang 两语言、0 诊断。P011 §4 旧键正则与 P105 键冲突已按总控裁决实现 camelCase 接受并测试。
- P011 集成状态：已合入 rewrite-v2 @ `49044a2`；包内自验与整树复核一致，父提交 e1ff056 含 P105。
- P026 自验（2026-12-24 18:23，分支工作快照）：`rtsPureTest --tests core.event.* --tests core.view.*` 22/22 PASSED；`r2Check --no-daemon` BUILD SUCCESSFUL 53s，**144 PASSED / 0 FAILED**（纯测试143=既有121+P026 22；r2Test1）。并发取舍/敏感键按词子串护栏/EventCodes 003 预留已在交接披露。
- P026 集成状态：已合入 rewrite-v2 @ `3a4d12c`；整树 144 PASSED / 0 FAILED 与分支自验一致，已推送到 `origin/rewrite-v2`。
- P008 集成复核（2026-12-24 18:43）：豆沙自验 `core.module.*` 17/17、全量纯测试160、Nio/Secret 临时磁盘探针 OK。总控在独立 ASCII 镜像合入后跑整树 `r2Check --no-daemon`：先于 P007 兼容修复前 BUILD SUCCESSFUL 34s，**161 PASSED / 0 FAILED**（纯测试160=既有143+P00817；r2Test1）。随后 P007 连字符兼容修复新增2测试，最终整树 `r2Check --no-daemon` **BUILD SUCCESSFUL 22s，163 PASSED / 0 FAILED**（32个纯测试XML共162用例 + r2Test1）。P008 caveat（连字符模块ID）已由 `34a361f` 修复关闭。
- P027 自验（2026-12-24 18:47，年糕，待总控复核）：分支基于 `e56ba69`（含 P026 camelCase 键修复）；ASCII 镜像 `rtsPureTest --tests "com.gtnhrts.rts.test.core.async.*"` **24/24 PASSED**（Background 10、Invalidation 4、CancelBudget 6、Idempotency 4）；`compileRtsCoreJava r2Check` **BUILD SUCCESSFUL 50s**，全量纯测试 **186/186 PASSED** + `r2Test` **1/1**，失败/错误/跳过 0。纯核心无 MC 运行面，未实机、未打包。
- P027 集成复核（2026-12-24 19:05，已合入 @ `c820171`）：总控独立 ASCII 镜像合入后跑整树 `r2Check --no-daemon` → BUILD SUCCESSFUL 1m3s，**187 PASSED / 0 FAILED**（36个纯测试XML共186用例：既有162+P02724；r2Test1）；异步四测试类均0失败/0错误/0跳过，与年糕自验一致。年糕交接记录的独立复审 APPROVE，P026 camelCase 修复随基线生效，终态事件字段 camelCase 原样发布；未直接单测的 RUNNING 直接 close/订阅者同步重入组合作为非阻断补强建议保留在交接。
- P009 集成复核（2026-12-24 19:22，已合入 @ `9b5aa58`）：豆沙自验编译成功、`test.store.*` 13/13、分支全量纯测175/0（基线162+13）。与 P027 合流后总控在独立 ASCII 镜像跑整树 `r2Check --no-daemon` → BUILD SUCCESSFUL 1m，**200 PASSED / 0 FAILED**（纯测试199=既有186+P00913；r2Test1）；49个纯测试XML failures=0 errors=0 skipped=0。P009 caveat（WAL 以 temp+force+ATOMIC_MOVE 追加、recoverJournal 应用前不重新备份旧目标、RESTORE_BACKUP 仅校验备份存在+全量sha256、内部端口签名自定）均保留在交接，非阻断；真实文件故障注入用临时目录包装，未实机/未跨进程。
- P010 集成复核（2026-12-24 19:37，已合入 @ `31d6521`）：豆沙自验编译成功、diag/log定向5/5、分支全量纯测204/0（基线199+5）。总控在独立 ASCII 镜像合入后跑整树 `r2Check --no-daemon` → BUILD SUCCESSFUL 2m4s，**205 PASSED / 0 FAILED**（纯测试204 + r2Test1；54套件 failures/errors/skipped全0），无回归。P010 caveat（内部端口签名自定、Redactor规则启发式、IO失败仅writeFailures计数、dropped/rejected不追加manifest counts、同步无后台线程）保留交接，非阻断；真实log4j2/UI展示接线归P014/P109等，未实机。
- P025 集成复核与裁决（2026-12-24 19:45，已合入 @ `c2adc39`）：桃酥自验 `core.perm.*` 32/32、其基线整树231/0（未含 P010 的5测试）。总控合入到含 P010/P027 的最新主线后独立 ASCII 镜像 `r2Check --no-daemon` → BUILD SUCCESSFUL 1m39s，**237 PASSED / 0 FAILED**（纯测试236=既有204+P02532；r2Test1；58套件 bad=0），无回归。总控裁决采纳其装配扩展口径：PLAYER/core 基线不可覆盖；其他已注册模块允许一条与自身基线并集扩展的 grant（用于 P130 为 ai 增加 command.submit/control 白名单），同主体第二条不同内容→008 保留先到，同内容幂等；不授权扩展他人基线。非法 grant 构造器拒绝属契约；输出拒绝结果仅4白名单data键。未实机。
- P013 集成复核（2026-12-24 19:53，已合入 @ `4ee2e34`）：豆沙自验纯自测5/5、MC辅助定向2/2、分支全量纯测209（其基线204）+ r2Test定向2；总控合入到含 P025 的主线后独立 ASCII 镜像 `r2Check --no-daemon` → BUILD SUCCESSFUL 31s，**244 PASSED / 0 FAILED**（纯测试241 = 既有236 + P013 5；r2Test 3 = Scaffold1 + McTestKit2；63个纯测试套件 bad=0），无回归。P013 只在测试源集，不进 JAR；caveat（内部签名自定、FakeFileOps delete故障点优先log、RecordingSink被动接收、MC辅助仅@TempDir布局）已披露保留。未实机。
- P015 集成复核与裁决（2026-12-24 20:08，已合入 @ `d3c0f46`，回归对齐 `0b0562a`）：杏仁自验核心编译/Forge桥编译成功、`core.command.*` 28/28、其分支 r2Check 232纯+1r2=233。总控裁决 CONTRACT-GAP 选A：保留 P015 §5.6 parser 连字符子命令冻结口径（`rts2.my-cmd2` 合法）；P002 `RtsCommand` 与 P015 `CommandBusImpl/CommandRecords/CommandRegistryImpl` 名称校验统一放宽为 `[a-z][a-z0-9_-]*(\.[a-z][a-z0-9_-]*)+`，新增 `RtsCommandNameCompatibilityTest`2项与 `CommandNameHyphenCompatibilityTest`1项；既有 `CommandBusRegistrationTest` 旧非法向量 `a.b-c` 按裁决更新为 `a.-b`（段首/大写/空段/无点仍拒）。总控在独立ASCII镜像合入后整树 `r2Check --no-daemon` → BUILD SUCCESSFUL 28s，**275 PASSED / 0 FAILED**（纯测试272 = 既有241 + P015 28 + 兼容回归3；r2Test3；70纯测试套件bad=0），无回归。CommandFeedback嵌套接口/真实 `/rts2` 注册与 P019 联调待 P014，未实机。
- P028 集成复核（2026-12-24 20:11，已合入 @ `0bea138`）：豆沙自验 `core.module.health.*` 10/10、分支全量纯测251/0（其基线241+P02810）。总控在独立 ASCII 镜像合入到含 P015/P013 的主线后跑整树 `r2Check --no-daemon` → BUILD SUCCESSFUL 1m32s，**285 PASSED / 0 FAILED**（纯测试282 = 既有272 + P028新增10；r2Test3；75个纯测试套件bad=0），无回归。P028 caveat（内部签名自定、policy.quarantineOnThreshold=false不隔离发诊断差异、控制适配器 setEnabledConfig 失败抛异常、P026投影/P009 inventory/P014接线为外部适配）保留交接待后续接线，非阻断；未实机。
- P020 集成复核（2026-12-24 20:16，已合入 @ `eb71ee6`）：桃酥自验 `core.action.*` 32/32、其分支整树268纯/0+r2Test1；总控合入到含P028/P015/P013的主线后独立ASCII镜像 `r2Check --no-daemon` → BUILD SUCCESSFUL 1m46s，**317 PASSED / 0 FAILED**（纯测试314 = 既有282 + P020新增32；r2Test3；79纯套件bad=0），无回归。P020 caveat（内部工厂/签名自定、IntentReplay.unconfirmed返回List<ReplayedInstruction>另有unconfirmedIds、Receipts为List<InstructionResult>、Gson2.2.4旧API不检重复顶层键、部分异常映射合成012/016保持RUN等）保留供P021/P022知悉，非阻断；未实机、未打包。
- P017 集成复核（2026-12-24 20:26，已合入 @ `bafcb07`）：年糕最终 clean 分支 `3d13a3b` 基于 `f760af5`（含P020）；独立复审首轮6项全修并新增7回归后 APPROVE。自验 `core.ledger.*` 27/27（Lifecycle3/Availability7/Supply3/Fluid3/Recovery11）、整树纯341/0+r2Test3=344。总控独立ASCII镜像复核 → BUILD SUCCESSFUL 1m17s，**344 PASSED / 0 FAILED**（纯测试341 = 既有314 + P01727；r2Test3；84纯套件bad=0），与自验一致无回归。P017 caveat（C02 consumeClaim/markLoaded/confirm/release/markLost缺调用方 TaskId 归属由P021/P025边界校验；SUPPLY到账在手按state==LOADED；与P015/P020共享意图流只忽略非ledger有效JSON不截断；内部记录wholeUnitOnly与BATCH字段等）保留交接待后继；未实机/未打包。
- P029 集成复核（2026-12-24 20:29，已合入 @ `f3c90d6`）：杏仁自验 `compileRtsAutomationJava r2Check` BUILD SUCCESSFUL 25s，纯测试241/0（其基线）、r2Test26/0（原3+P02923），总267/0；交付生产27个automation.world文件+5测试类+3 fakes共35文件。总控合入到含P017/P020/P028的主线后独立ASCII镜像 `compileRtsAutomationJava r2Check --no-daemon` → BUILD SUCCESSFUL 1m14s，**367 PASSED / 0 FAILED**（纯测试341无回归；r2Test26：WorldCollision4/WorldEntity5/WorldRevision3/WorldBounds6/WorldSnapshotContract5 + Scaffold1 + McTestKit2；7个r2Test套件全0失败）。裁量接受：WorldReadSource额外default collisionBoxes/selectionBoxes供MC-free碰撞适配；WorldQueryImpl LongSupplier tickSource注入/便利零tick重载（P014装配须传当前世界tick）；部分快照Observation口径、Forge id映射/类名/inventoryLike、maxTiles/maxEntities超限IAE已披露。**未实机**：MC适配只编译与无头测试，真实客户端读取/AABB/flags待P039/P040/P054接线后验证。
- P143 集成复核与写集裁决（2026-12-24 20:46，已合入 @ `a9da14c`）：豆沙自验编译api/core成功、`core.migrate.*` 8/8、分支纯测试349/0、`r2Test --tests com.gtnhrts.rts.migrate.*` 3/3。总控在独立ASCII镜像合入到最新主线后运行 `compileRtsApiJava compileRtsCoreJava r2Check --no-daemon` → BUILD SUCCESSFUL 1m42s，**378 PASSED / 0 FAILED**（纯测试349=既有341+P1438；r2Test29=原26+P143 LegacyArchiveRead2+LegacyNbtRead1；88纯套件bad0，r2Test全绿），无回归。总控裁决：§4直接引用的 `ImportKindPolicy`/`ConflictPolicy`/`ImportContext` 三公开类型由§3漏列，豆沙在api.migrate同族补齐属必要编译依赖，接受写集偏离（api13+core9+tests4+minecraftTest2），不改既有文件。caveat（无域importer、报告不落盘/不直发P010、applied登记内存、备份仅旧源、无跨进程/崩溃恢复、MC样本为合成gzip/NBT-like只读原样非真实NBT/世界）保留交接待P144/P145；**未实机**/未打包。
- P028 整改集成复核（2026-12-24 20:48，已合并 @ `561cc7f`）：豆沙逐项修复并回归年糕报告的4项隔离探针缺口及 rawFields=null NPE：①高阻断 `requestEnable(core)` 现无论 core 状态直接拒 `RTS-MOD-010`，不调 setEnabledConfig、不改状态、只发WARN白名单诊断（遍历FAILED/DISABLED/UNAVAILABLE回归）；②retention inventory scan返回null或refs含null按 unreadable/present/retained+`RTS-MOD-008` fail-closed；③quiesce后仍有非终态任务而attentionTasks为空时拒禁用`RTS-MOD-009`保持ENABLED；④reportRuntimeFailure/重复禁用仅投影内容真实变化才递增viewRevision。总控在独立ASCII镜像合入到含P143的主线后跑整树 `r2Check --no-daemon` → BUILD SUCCESSFUL 33s，**382 PASSED / 0 FAILED**（纯测试353=既有P143后349+P028新增4回归；P028定向类 ModuleDisablePendingTest4/ModuleManagementViewTest3/ModuleRetentionTest3；r2Test29；88纯套件bad=0），无回归。待年糕复审确认。
- P014 集成复核与写集裁决执行（2026-12-24 20:51，已合入 @ `01424c8`）：桃酥最终clean分支277579e基于f760af5，提交eb3c217 feat /03c6dce refactor旧preInit引导 /eb3936e scope路由修复 /277579e docs；实际新增forge12文件（R2Boot/R2Runtime/CoreModule/Tick+World桥/discover2/platform4/package-info）与修改GtnhRtsMod.java、BuildingModule.java；**`forge/command/Rts2Command.java`与`Rts2CommandBridge.java`相对基线diff为空**，执行了总控P015保留所有权裁决。桃酥自验compileJava 1m23s、r2Check 314纯+3r2全绿、dev jar条目含17个forge class/旧入口class仍在、mcmod.info未改；只编译与测试/开发JAR条目检查，未正式打包/安装/改版本。总控在最新ASCII镜像 `compileJava r2Check --no-daemon` → BUILD SUCCESSFUL 1m24s，**382 PASSED/0 FAILED**（纯测试353无回归；r2Test29；r2Check pure/r2Test UP-TO-DATE且compileJava重编成功）。Caveat：真实启动/事件/ASM/聊天/scope未实机冒烟；R2Boot.start非幂等仅实例字段防重；权限懒注册不跨角色/世界重绑；P028 ModuleManagement适配器/P020 InstructionExecutor/P019状态机注册未接线（仅空InstructionHandlerRegistry）；非阻断但须后续实机/接线验收。
- 跨包裁决（2026-12-24 17:57）：P105 冻结键 `rts.ui.theme.contrastLow` 的 camelCase 与 P011 旧键正则冲突，维持 P105 键名，已通知桃酥在 P011 解析器允许后续段 camelCase 并补测试；不改 P105 键名、不改 P105/C07。
- P006 跨包口径裁决（总控 2026-12-24 17:41）：**维持 C06/P006 的 `readOnly=true ⇒ canExecute=false`**。P099 文档 §5 写全息 `readOnly=true` 且 `canExecute=true` 为下游陈旧草案；P099 实现时须改用 `canExecute=false` + `deniedReasons.isEmpty()`/独立验证表达“只读工具允许原生引导”，不得要求 P006 放宽构造校验，除非先正式修订 C06/P006。P006 自身按 C06/P006 实现正确，此冲突不阻断合入。
- 总控集成复核（2026-12-24 16:31）：对含 P004、P019 的 `rewrite-v2` 运行 `r2Check` → `BUILD SUCCESSFUL`；**54 PASSED / 0 FAILED**（纯测试 53：P019 control 21 + P012 runtime 31 + P001 scaffold 1；`r2Test` 1）。P019 交接原写 control“22/22”与 JUnit XML 实测 `6+8+7=21` 不符，以 XML 为准。
- P005 自验（2026-12-24 17:24，年糕）：ASCII 镜像 `compileRtsApiJava r2Check` → `BUILD SUCCESSFUL`；`rtsPureTest` **91 PASSED / 0 FAILED**（既有 53 + P005 新增 38）、`r2Test` **1/1**；只完成 API 值模型/静态契约测试，求解/提交行为测试仍归 P050–P064。已合入 `838a4f4`。
- P006 分支自验（2026-12-24 17:30，杏仁，待总控复核）：基于 `838a4f4` 的 ASCII 镜像 `compileRtsApiJava rtsPureTest` → `BUILD SUCCESSFUL`；`rtsPureTest` **91 PASSED / 0 FAILED**（均为既有 P001/P005/P012/P019 测试，P006 按写集不新增测试）；`r2Check` → `BUILD SUCCESSFUL`，`r2Test` **1/1**；新增 61 个 API 源文件（blueprint 18 / build 34 / wire 9，含 3 个 `package-info`）。

- P145 集成复核与裁量（2026-12-24 21:08，已合入 @ `9b62ef2`）：豆沙自验定向 `core.migrate.config.*` 6/6、分支全量纯359/0（基线353+6）、compileJava/processResources/compileTestJava成功、无头旧配置读者探针OK。总控在含P014/P143/P028整改的最新ASCII镜像合入后 `compileJava processResources compileTestJava r2Check --no-daemon` → BUILD SUCCESSFUL 1m40s，**388 PASSED / 0 FAILED**（纯测试359=既有353+P1456；LegacyConfigApply2/DryRun2/SecretImport1/UnknownKey1；r2Test29无回归；92纯套件bad0）；compileJava/processResources实际重编、compileTestJava UP-TO-DATE。裁决：①接受按§7把4测试类放rtsPureTest（§3/src/test冲突以§7更具体验收命令解决），不虚称r2Test migrate.config通过；②接受P008实际四段键映射口径（`rts.ai.core.enabled/model/maxToolRounds/port`、`rts.ui.theme.mode`、`rts.ui.glass.*`、`rts.ui.island.*`、`rts.ui.animation.enabled`、`rts.architect.visual.*`等33 CONFIG目标，secrets为`rts.ai.token`/`rts.ai.apiKey`），真实P008 Registry+ConfigServiceImpl注册验证；下游须消费实际四段键；③权威107旧键=68+39，33CONFIG+2SECRET+72UNSUPPORTED；安全不迁providerUrl/prompt/customPalette、旧AI默认true不自动启用，接受；④无provenance/reset，rollback为有效值语义恢复非字节级，接受且披露；⑤facade/PreferenceStore/报告落盘/Forge命令未接线待P014/P115/P147，合成fixtures非真实旧样例。未实机/未打包。

- P018 自验与独立复审（2026-12-24 21:18，年糕，待总控复核）：分支 `pkg/P018-task-model` 已 rebase 最新 `rewrite-v2@2a46c1e`（含 P145），提交 `c9bbbd1` feat / `dbe5f57` test / `13f713d` fix / `ede8f41` test + docs；新增 model 8 + store 8 + 语言 en/zh 各11键 + 4 测试类/5 testkit，共 **22 @Test**（Lifecycle5/GroupOrder4/Persistence7/Recovery6）。最终整树 `compileRtsCoreJava r2Check` **BUILD SUCCESSFUL 1m43s**，纯测试 **381/381 PASSED**（集成基线359+P01822；96套件全0失败/错误/跳过）+ `r2Test` **29/29**（9套件），总 **410/410**。真实 P009 InMemoryStore/FakeFileOps 完成 Codec/Adapter roundtrip、坏文件 fail-closed、重启派生 RECOVERING 不写盘及派生 checksum 后真实 CAS 保存；生产红线扫描0命中。独立 review-p018 首轮 APPROVE_WITH_NITS（脱离根父子环/内部 seam null/可变 registry getter），3项全修并加回归；review-p018b 二审 **APPROVE**。纯核心未实机/未打包；P009 checksum workaround、P014接线、P020 active归属 caveat 见交接。

## 工程包交接索引

| 包 | 标题 | 状态 | 分支/合并 | 交接文件 |
|---|---|---|---|---|
| P001 | 构建与源集骨架 | DONE · 已合入 rewrite-v2 @ `7cb04f0` | `pkg/P001-build-scaffold` | [P001-build-scaffold.md](P001-build-scaffold.md) |
| P002 | API 核心：任务、指令、控制与命令 | DONE · 已合入 rewrite-v2 @ `e74fd6a` | `pkg/P002-api-core` | [P002-api-core.md](P002-api-core.md) |
| P003 | API 世界、交互与寻路 | DONE · 已合入 rewrite-v2 @ `bf16505`（桃酥） | `pkg/P003-api-world-interaction` | [P003-api-world-interaction.md](P003-api-world-interaction.md) |
| P012 | 时钟、执行器、预算与取消 | DONE · 已合入 rewrite-v2 @ `59697d2` | `pkg/P012-runtime-clock` | [P012-runtime-clock.md](P012-runtime-clock.md) |
| P004 | API 资源、仓储与预留 | DONE · 已合入 rewrite-v2 @ `4cbb21a` | `pkg/P004-api-resource-storage` | [P004-api-resource-storage.md](P004-api-resource-storage.md) |
| P019 | 玩家控制状态机 | DONE · 已合入 rewrite-v2 @ `8fb44e9` | `pkg/P019-player-control` | [P019-player-control.md](P019-player-control.md) |
| P005 | API 配方、机器与规划 | DONE · 已合入 rewrite-v2 @ `838a4f4`（年糕） | `pkg/P005-api-recipe-plan` | [P005-api-recipe-plan.md](P005-api-recipe-plan.md) |
| P006 | API 建筑、蓝图与布线 | DONE · 已合入 rewrite-v2 @ `c02c104`（杏仁） | `pkg/P006-api-build` | [P006-api-build.md](P006-api-build.md) |
| P007 | API 界面、诊断、模块与扩展点 | DONE · 已合入 rewrite-v2 @ `58596be`（豆沙） | `pkg/P007-api-ui-diag-module` | [P007-api-ui-diag-module.md](P007-api-ui-diag-module.md) |
| P105 | 主题 token 与视觉系统 | DONE · 已合入 rewrite-v2 @ `f71d7cd`（山楂） | `pkg/P105-ui-theme` | [P105-ui-theme.md](P105-ui-theme.md) |
| P011 | 国际化与文本片段 | DONE · 已合入 rewrite-v2 @ `49044a2`（山楂） | `pkg/P011-i18n` | [P011-i18n.md](P011-i18n.md) |
| P026 | 事件总线、只读状态视图与订阅 | DONE · 已合入 rewrite-v2 @ `3a4d12c`（山楂） | `pkg/P026-events-views` | [P026-events-views.md](P026-events-views.md) |
| P008 | 模块注册、生命周期与配置 schema | DONE · 已合入 rewrite-v2 @ `8c412ab`（豆沙） | `pkg/P008-module-registry` | [P008-module-registry.md](P008-module-registry.md) |
| P009 | 持久化、作用域、原子写与 WAL | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `9b5aa58`（豆沙） | `pkg/P009-data-store` | [P009-data-store.md](P009-data-store.md) |
| P010 | 诊断、日志、脱敏与失败记录 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `31d6521`（豆沙） | `pkg/P010-diagnostics` | [P010-diagnostics.md](P010-diagnostics.md) |
| P015 | 命令总线、请求幂等与审计 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `d3c0f46`（杏仁） | `pkg/P015-command-bus` | [P015-command-bus.md](P015-command-bus.md) |
| P027 | 后台计算、代次失效与结果应用 | DONE · 已合入 rewrite-v2 @ `c820171`（年糕） | `pkg/P027-background-planner` | [P027-background-planner.md](P027-background-planner.md) |
| P013 | 测试夹具与确定性运行时 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `4ee2e34`（豆沙） | `pkg/P013-testkit` | [P013-testkit.md](P013-testkit.md) |
| P028 | 模块管理、降级与数据保留 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `0bea138`（豆沙） | `pkg/P028-module-health` | [P028-module-health.md](P028-module-health.md) |
| P020 | 指令执行、意图日志、收据与核对 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `eb71ee6`（桃酥） | `pkg/P020-instruction-tx` | [P020-instruction-tx.md](P020-instruction-tx.md) |
| P017 | 预留账本、供应认领与恢复 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `bafcb07`（年糕） | `pkg/P017-reservation-ledger` | [P017-reservation-ledger.md](P017-reservation-ledger.md) |
| P029 | 世界快照与只读查询适配 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `f3c90d6`（杏仁） | `pkg/P029-world-snapshot` | [P029-world-snapshot.md](P029-world-snapshot.md) |
| P018 | 任务模型、任务存储与生命周期 | DONE_WITH_CAVEAT · DONE_PENDING_MERGE（年糕） | `pkg/P018-task-model` | [P018-task-model.md](P018-task-model.md) |
| P143 | 旧数据读取、迁移框架与报告 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `a9da14c`（豆沙） | `pkg/P143-legacy-import-core` | [P143-legacy-import-core.md](P143-legacy-import-core.md) |
| P014 | Forge 启动、运行时装配与旧入口切换 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `01424c8`（桃酥） | `pkg/P014-boot-forge` | [P014-boot-forge.md](P014-boot-forge.md) |
| P145 | 旧配置、密钥与 UI 状态导入 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `9b62ef2`（豆沙） | `pkg/P145-legacy-config` | [P145-legacy-config.md](P145-legacy-config.md) |
| P025 | 权限与能力鉴权 | DONE_WITH_CAVEAT · 已合入 rewrite-v2 @ `c2adc39`（桃酥） | `pkg/P025-permissions` | [P025-permissions.md](P025-permissions.md) |

> 其余包尚未开工，不预填进度；开工时先建本包交接文件，随后在每次有意义的状态变化（开始、测试、阻塞、提交、合入）时更新。

## 每包交接文件模板

```markdown
# Pxxx · 标题 — 交接

- 状态：IN_PROGRESS / BLOCKED / DONE_PENDING_MERGE / MERGED
- 分支 / worktree：
- 最后更新：
- 前置与当前依赖是否已合入：

## 已完成
## 验证证据（命令 + 结果）
## 偏离与回执
## 未完成 / 下一步
```

## 环境要点（后续包直接复用）

- 源码、提交只在 `F:\ai项目\deepseekharness\gtnhrts工程\.agents\worktrees\rewrite-v2`；主工作区与 `main` 不动。
- Gradle 工具链：daemon JDK 25；编译/测试工具链 JDK 17。GTNHGradle 2.0.26 的 JavaCompile 任务要求 Azul Zulu 17，已由 Gradle 缓存到 `.gradle-user-home/jdks`（17.0.21.1）。
- Windows 中文路径问题：在纯 ASCII 构建镜像（TEMP 下）运行 Gradle；只同步 `src/`、`build.gradle.kts` 等源文件，提交仍回到 worktree。不要用带 `build` 目录名的 robocopy `/XD`，会误排 `com/gtnhrts/building/topdown/common/build` 源码包。
- Git 远端不可达原因与绕行见 P001 交接；不要因此改远端配置或推主链。
