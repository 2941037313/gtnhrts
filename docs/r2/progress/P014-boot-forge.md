# P014 · R2 启动、Forge 桥与旧入口切换 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `01424c8`**（包分支 `eb3c217`/`03c6dce`/`eb3936e`/`277579e`；2026-12-24 20:51 总控复核合入；独立 ASCII 镜像合入到含 P143/P028整改等最新主线后 `compileJava r2Check --no-daemon` BUILD SUCCESSFUL 1m24s，**382 PASSED / 0 FAILED** = 纯测试353 + r2Test29；`compileJava`通过、`rtsPureTest`/`compileTestJava`/核心/automation UP-TO-DATE，与桃酥自验314+3一致无回归。写集裁决执行确认：`forge/command/Rts2Command.java`/`Rts2CommandBridge.java` P015两文件相对基线零变化；实际写集=新增forge12文件+修改旧入口 `GtnhRtsMod.java`/`BuildingModule.java`+交接。**未实机/未runClient**；真实启动/ASM发现/聊天/scope/快捷键冒烟待实机；`R2Boot.start`非幂等由模组实例字段防重；权限懒注册后不跨角色/世界重绑；P028 ModuleManagement适配器/P020 InstructionExecutor/P019状态机注册未接线（仅空InstructionHandlerRegistry）；仅编译/无头门禁与开发JAR条目验证，未正式打包/安装/改版本）
- 分支 / worktree：`pkg/P014-boot-forge` @ `.agents/worktrees/P014-boot-forge`（独立 worktree）
- 基线：`rewrite-v2` @ `f760af5`（含 P001–P013、P015、P019/P020、P025–P028、P105 等）
- 执行者：桃酥（dsh-4）
- 提交：`eb3c217 feat(r2-boot): boot R2 from Forge entry and wire runtime services`、`03c6dce refactor(r2-boot): stop old topdown boot`、`eb3936e fix(r2-boot): route rts2 command bus to local player scope`；本交接/README 另文档提交。
- 最后更新：2026-12-24 20:46（Asia/Hong_Kong）
- 实际写集（经总控 20:28 裁决缩减）：新增 `src/main/java/com/gtnhrts/forge/` 下 **12** 个文件 + 修改 `GtnhRtsMod.java`、`BuildingModule.java`；**未改/未建** P015 所有的 `forge/command/Rts2Command.java`、`Rts2CommandBridge.java`。无构建/API/资源/版本/mcmod.info/旧类删除。

## 交付内容

- **新增 12 文件**：`package-info`、`R2Boot`、`R2Runtime`、`CoreModule`、`ForgeTickBridge`、`ForgeWorldBridge`、`discover/RtsModuleDiscovery`、`discover/ForgeOptionalModProbe`、`platform/ForgeMainThread`、`platform/ForgeExecutor`、`platform/ForgeLogSink`、`platform/ForgeRtsServices`。
- **旧入口**：`GtnhRtsMod` 仍是唯一主 `@Mod`、保留 `LOG`/`INSTANCE`/modid/版本；移除 `@SidedProxy` 字段及注入，移除 `FailureLog.configure`/旧 proxy/旧事件/旧命令/旧键位初始化调用，仅 `preInit/init/postInit` 转发 `R2Boot`，实例字段 `private R2Runtime runtime`（无静态可变单例），重复 preInit 由该字段幂等；`BuildingModule` 保留 `@Mod`/常量/`onMissingMappings`，`preInit` 改为空返回并移除反射 `RtsClientBootstrap` 调用，不删类、不改 `@Mod`。
- **R2Boot**：`start(FMLPreInitializationEvent)` 服务端（`getSide().isServer()`）返回 null 且不建目录/日志/事件；客户端由 `event.getModConfigurationDirectory()` 父目录解析 gameDir，`appVersion` 取 Forge `Loader` 中 `gtnhrts` ModContainer 的 `getVersion()`（缺失/异常→`"unknown"`，不硬编码 VERSION）；构造 `R2Runtime(gameDir,version,event.getAsmData())` 后向 `FMLCommonHandler.bus()` 注册 `ForgeTickBridge`、向 `MinecraftForge.EVENT_BUS` 注册 `ForgeWorldBridge`。`init` 重新加载文本并按 `Minecraft.getLanguageManager().getCurrentLanguage().getLanguageCode()` 映射 `TextLocale.fromGameLocale`；`postInit` 仅记录完成日志，不重装模块。
- **R2Runtime 装配**：持有并构造 `DiagnosticService`（logDir=`<gameDir>/logs/gtnhrts-r2`，java.time.Clock UTC，Redactor，NioLogFileOps）、`LogService`+`ForgeLogSink`、`DataStoreImpl`（DataRoot/ KindRegistry/NioStoreFileOps/SystemClock，启动即 `recoverJournal()`）、`ModuleRegistry`（NioConfigFileOps(gameDir)+FileSecretStore+ForgeOptionalModProbe，config=`registry.config()`）、`TextService(ClasspathTextSource)`、`DiagnosticExporter`、`ForgeRtsServices`、`TickCounter/TickPipeline/GenerationSource/ForgeMainThread/ForgeExecutor`、`InMemoryEventBus/InMemoryViewStore`、`DefaultAsyncTaskService`（executor/mainThread/ticker/SystemClock/gens/worldRevision supplier/0L revision/eventBus/maxPending64）、`InstructionHandlerRegistry`、P015 `CommandRegistryImpl/CommandBusImpl/JournalCommandLog/BuiltinRts2Commands`。`CoreModule.onLoad→registerCoreServices(ctx)` 以 owner=`core` 注册：DiagnosticSink/Service、DiagnosticExportService/Exporter、TextService/TextResolver、DataStore/Impl、Journal、Clock/Ticker/TickCounter/TickPipeline/GenerationSource/MainThread/Executor（含 Forge 具体类）、DomainEventBus/InMemoryEventBus、ViewStore/InMemoryViewStore、AsyncTaskService/DefaultAsyncTaskService、CommandRegistry、CommandBus、InstructionHandlerRegistry、RtsServices、LogService。`RtsModuleDiscovery` 只经 `ASMDataTable.getAll(RtsModuleType)` 按类名排序、解析 id/version/required/defaultEnabled/requires/optionalMods，core 绑定 `new CoreModule(runtime)`，其余已加载类反射构造，缺失类仅 `factory=null` 交 P008 记 UNAVAILABLE，构造/类型错交 P008 隔离；无中心模块清单。
- **P015 `/rts2` 接线（总控裁决）**：`Rts2CommandBridge.register(CommandBus,CommandRegistry,CommandFeedback,Supplier<CommandId>,DiagnosticSink)` 使用 P015 既有类，不复制命令；注册内置 `rts2.status`/`rts2.stop`，status source 每次实时 `moduleRegistry.statuses()`；`Rts2CommandBridge.CommandFeedback` 用 lambda 实现：以 P011 `TextResolver` 解析 messageKey（status.ok 用 data.modules 填 `{0}`，failed 用 data.code）经 `Minecraft.thePlayer.addChatMessage(new ChatComponentText(...))` 本地聊天输出，异常只记 RTS-CMD-001 不含原文。桥持有稳定 `ScopedCommandBus`：启动/未进世界用 GLOBAL scope；首个客户端世界 tick 且 `thePlayer!=null` 时切换为 `ScopeId.player(activeBaseScope,uuid)` 的新 `CommandBusImpl`（重放该玩家 scope 的 P015 命令日志）；卸载/切换回 GLOBAL；Core 服务中 `CommandBus.class` 指向该 router。P015 `/rts2 stop` 在 `PlayerControl` 注册于 ServiceRegistry 时会调用真实急停；当前 P014 不自行实现/注册 P019 业务，缺失时由 P015 返回 `stop.unavailable`。
- **文本/导出/范围**：`exportService()` 返回 DiagnosticExporter，environment supplier 每次读取 live config snapshot/module statuses/appVersion/`exportScopes()`；导出不自动落盘。`activateScope(ScopeId base,String key)` 由世界桥调用：`config.activateScope(key)`、设置 `activeScopeKey`、worldRevision++、重置 player-scope bus；异常回退 `global` 并记 `RTS-DATA-010`（仅 phase，无 raw 地址）。`onWorldUnload()` 回 global、升级 worldRevision、重置 bus。`ForgeWorldBridge` 仅 `event.world.isRemote`：单机 `IntegratedServer.getFolderName()`→`ScopeId.solo`，多人 `func_147104_D()` 的 `serverIP` + SRG 映射端口 `field_82821_f`（1..65535）→`ScopeId.multiplayer`，再 `ScopeKey.of(...).value()`；解析失败/异常回退 global并记 RTS-DATA-010，日志/字段不含原始地址/玩家名。`ForgeTickBridge` 仅 `TickEvent.ClientTickEvent.phase==END` 调 `runtime.tick()`。
- **Tick/平台/停机**：`tick()` 推进唯一 TickCounter 后先确保玩家作用域命令总线与权限服务，再 `TickPipeline.dispatch(tick)`；listener 失败由 failure handler 记 `RTS-RUN-004` 不中断。`ForgeMainThread` 用 `Minecraft.func_152345_ab()` 判主线程、主线程内联、否则 `func_152344_a` 投递；捕获任务 Throwable（ThreadDeath 除外）→RTS-RUN-004 诊断。`ForgeExecutor` 单 daemon 线程 `gtnhrts-r2-bg`（Executors.newSingleThreadExecutor），label 空/null IAE、task null NPE，shutdown 幂等且之后 execute IllegalStateException；任务异常边界隔离→RTS-RUN-004。`ForgeLogSink` 写 log4j2 `gtnhrts.r2`，只输出已脱敏 `LogRecord` 字段（排序）、异常类/栈引用，不抛异常。`ForgeOptionalModProbe` 查 Loader indexed containers，present/detail=version，缺失/异常 absent(null)。
- **P025/P026/P027 接线**：`ensurePermissionService()` 在首个世界 tick 且玩家可用时，收集 `extensions().contributions(PermissionPoints.GRANT)`，以实际 player UUID/`ScopeId.player(base,uuid)`、live known modules 调 `PermissionPolicyAssembler.assemble(...,testOrigin=false)`，把 `DefaultPermissionService(policy)` 以 `PermissionService.class` 注册到 core；P026 eventBus/viewStore 已创建注册并 close；P027 async service 已创建注册，close 时先 `asyncService.close()` 再 `executor.shutdown()`。`ensurePermissionService` 失败按 `RTS-PERM-008` WARN（仅 phase）且下一 tick 可重试，不中断 tick。
- **P028/其它**：P028 `ModuleManagementService` 所需的 HealthControl/PendingWork/Quiescer/DataInventory 适配器与 P009 inventory 查询未在本包实现，P028 服务未注册；`InstructionHandlerRegistry` 仅注册空表，P020 `InstructionExecutor` 需 P021 按作用域装配；无 UI/任务/账本/存储业务实现。

## 验证证据（无头）

> 环境：TEMP ASCII 镜像 `%TEMP%\gtnhrts-r2-p014`（`git archive` f760af5 基线 + 本次 P014 源覆盖；真实 ASCII `GRADLE_USER_HOME`；daemon JDK25、编译/测试 Azul JDK17）。未启动 Minecraft / runClient、未打正式包、未安装、未改版本。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| Forge/旧入口/全模块编译（最终代码） | `gradlew.bat compileJava --console=plain` | `compileRtsApi/Core/ArchCore/AutoCore/Addons/Architect/Automation/UiCore/UiKit/Ui` 通过；`> Task :compileJava`；**BUILD SUCCESSFUL in 1m 23s** |
| 既有 R2 r2Test 回归 | `gradlew.bat r2Test --console=plain` | **BUILD SUCCESSFUL in 26s**；`r2Test` **2 classes / 3 tests / 0 failures / 0 errors / 0 skipped**（既有 ScaffoldMcTest + McTestKit 2；本包按说明不新增 src/test） |
| 整树 r2Check（最终代码） | `gradlew.bat r2Check --console=plain` | **BUILD SUCCESSFUL in 32s**（增量复用已编译最终类）；`rtsPureTest` **79 classes / 314 tests / 0 failures / 0 errors / 0 skipped**；`r2Test` **3/3**；`compileRts*`、`compileJava`、`compileTestJava`、`processResources` 均通过；此前完整重算快照 `r2Check` BUILD SUCCESSFUL in 1m 1s 同计数 |
| JAR 冒烟（dev 构建产物） | `gradlew.bat jar --console=plain` 后读取 ZIP 条目 | `jar` BUILD SUCCESSFUL；`build/libs/gtnhrts-0.1.15.1-dev.jar` **9,929,808 bytes**；含 `com/gtnhrts/forge/` **17 个 class**（新 12 源产生 14 class 含 R2Runtime$ScopedCommandBus、WorldScope、ForgeLogSink$1 + P015 既有3 class）；`mcmod.info` 存在且工作树未改；旧 `ClientProxy/CommonProxy/GtnhRtsMod` class 仍在 JAR（按 W7/P146 才清理，不删除）。未 reobf/未安装。 |
| 静态边界 | `Select-String`/`git diff` 扫描 | `forge/**` 17?（工作树 14 文件，其中12新+2P015）无 `ClientProxy/RtsClientBootstrap/BuildingModule/TaskManager/@Mod`；注解仅 `CoreModule @RtsModuleType`、`ForgeTickBridge/ForgeWorldBridge @SubscribeEvent`；新12文件无旧 `com.gtnhrts.*`（仅 `com.gtnhrts.rts/forge`）import；FORGE/MC/Log4j import 只存在于 `forge/**` 适配层。旧入口两文件扫描 `ClientProxy|RtsClientBootstrap|registerClient|@SidedProxy|CommonProxy|Config.initialize|initializeClientSide` **0 命中**。`git diff --name-only` 仅两旧入口（+进度README）；`mcmod.info`/`VERSION`/`build.gradle.kts` 与 HEAD 一致。生产/编译无错误；javac 仅基线既有 deprecation 提示。 |
| 实机 | — | **未实机 / 未 runClient**。未验证真实游戏启动日志、Forge 事件实际触发、ASM 发现实际类、`/rts2 status|stop` 聊天输出、世界 scope/权限懒注册；按 04 K10 留给有实例环境冒烟。 |

## 偏离、裁决与风险披露

1. **写集缩减（总控已裁决）**：P014 原说明将 `forge/command/Rts2Command.java` 列为新增，但基线已有 P015 合入的 `forge/command/{Rts2Command,Rts2CommandBridge}.java`；总控确认 P015 保留唯一所有权，P014 不改/不覆盖/不重复实现，只接线现有桥。实际新增12（而非§3字面13项中含该文件）+修改2旧入口。
2. **P015 接线口径**：`CommandBusImpl` 启动用 GLOBAL scope，首个有玩家世界 tick 切为 `ScopeId.player(base,uuid)` 并重放该 scope 日志；跨维度同世界/换世界后 base 变更会重建玩家总线（`playerScopedBus` 重置），但旧 scoped 内存实例丢弃、日志按各 scope 独立；卸载回 GLOBAL 总线。`Rts2CommandBridge` 静态 `registered` 只注册一次，router 始终指向 runtime 当前 active bus。反馈只做 P011 模板 {0} 的最小替换（status/failed），其余直接 resolve；真实聊天格式化未实机。
3. **`R2Boot.start` 幂等**：无静态可变状态约束下，重复调用保护在 `GtnhRtsMod` 实例 `runtime` 字段；直接重复调用 `R2Boot.start(event)` 每次都构造新 runtime（非正常 Forge 生命周期）。`init`/`postInit` 对 null runtime（服务端）no-op。启动/装配中 I/O 或诊断构造失败未吞，可能使 preInit 抛出（Forge 记 mod load 失败）；模块安装失败由 P008 隔离，core 未 ENABLED 记 RTS-MOD-012 后仍保留 runtime 状态查询。
4. **权限懒注册**：P025 需要实际 player UUID 与 SOLO/MULTI base ScopeId；preInit 无玩家，因此首个世界 tick 才 assemble/注册；`PERM` 失败记008可重试；一旦注册成功不会随世界/玩家更换重绑（服务对象固定首个玩家 scope），后续多角色/换存档热切换需后继改装配或重建 runtime。P028、P020 executor、P019 具体状态机注册、UI 等未接线（见上）。
5. **Forge 1.7.10 映射**：主线程检测/投递使用实际可编译的 `Minecraft.func_152345_ab()`/`func_152344_a(Runnable)`，ServerData 端口为 SRG `field_82821_f`，取当前服务器信息 `func_147104_D()`；`WorldEvent` 字段 `world.isRemote`、`TickEvent.ClientTickEvent.phase==END` 经编译确认但未实机确认事件分发。`WorldEvent.Unload` 处理不校验是否当前已激活 scope，只对客户端世界回 global。
6. **新增提交**：在文档指定 feat/refactor 外追加 `eb3936e` 修复玩家作用域命令总线路由，仍仅改 P014 自己新增的 R2Runtime.java。无正式包/版本变更/安装。

## 回执

```text
P014 完成回执（桃酥）
- 结论：DONE_WITH_CAVEAT（编译、r2Check、r2Test、JAR 条目与静态边界全部通过；未实机；写集按总控裁决缩减并记录）
- 写集：新增 forge 12 生产文件（eb3c217 + eb3936e 更新 R2Runtime） + 修改 GtnhRtsMod.java（feat） + BuildingModule.java（03c6dce）+ 进度交接；未改P015 command桥
- 测试：compileJava BUILD SUCCESSFUL 1m23s；r2Check BUILD SUCCESSFUL 32s（rtsPureTest 314/314 + r2Test 3/3，0 failed/error/skipped）；jar成功产物17个forge class；旧入口/注解/import静态扫描通过
- 实机：未做（无 runClient/真实客户端启动证据；冒烟步骤见下）
- 偏离：见上 1–6（P015所有权裁决、懒权限、P028等未接线、R2Boot直接重入非幂等）
- 未解决：无编译/契约阻塞；真实客户端启动与聊天/scope/快捷键验证待实机；P028/P020业务/P019注册为后续装配缺口
- 给后继：P015既有 Rts2CommandBridge 由 R2Runtime.register 接线；P016/JAR 静态守卫可查 forge 新类与旧入口调用0；P021 从 services 取 InstructionHandlerRegistry/TickPipeline/GenerationSource/EventBus；P107/P115 用 DiagnosticExportService/TextResolver/ModuleManagement(待接)；P146 再清理旧入口/mcmod旧条目/旧类
```

## 实机冒烟步骤（未执行）

1. 在 GTNH 2.9.3 实机客户端副本构建/启动，记录整合包、Forge、Java17、存档、JAR SHA-256；不要先安装到正式用户实例除非用户明确要求打包安装。
2. 启动观察 `logs/gtnhrts-r2/diag-*.jsonl`/`rts-*.jsonl`/log4j `gtnhrts.r2` 出现 boot.completed，确认无旧 ClientProxy/RTSBuilding 俯视事件注册日志。
3. 进入单人世界：观察 `<gameDir>/config/gtnhrts/r2` 数据根恢复/初始化、config active scope 变为 `solo/s_...` hash 而非原始目录名；聊天输入 `/rts2 status` 应列出 `core@0.2.0.0=ENABLED` 等实时状态与版本；`/rts2 stop` 无 PlayerControl 实现时回 unavailable（不声称已停）。
4. 退出世界确认 scope 回 global；确认 `OnTick` 无异常、日志不泄露地址/玩家名/密钥；重复 preInit不应双 runtime。
