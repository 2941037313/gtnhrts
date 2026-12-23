# P014 · R2 启动、Forge 桥与旧入口切换

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P014 · R2 启动、Forge 桥与旧入口切换 |
| 模块 / 源集 | `main`（`src/main/java/com/gtnhrts/forge/**` + 修改旧入口；唯一 Forge 壳；客户端 only；无服务端/网络/团队） |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W0 / W0-H / `03` 顺序 14 |
| 前置 / 后继 | P008、P009、P010、P012；同波次先序 P011（文本）、P003 `PlayerControl` API（仅 `/rts2 stop` 委托）；后继 P015、P016、P028、P107、P115、P146 |
| 写集 | 新增 `src/main/java/com/gtnhrts/forge/**`；修改 `src/main/java/com/gtnhrts/GtnhRtsMod.java`、`src/main/java/com/gtnhrts/building/topdown/BuildingModule.java`；修改：仅此 |
| 完成后状态 | 客户端经 `GtnhRtsMod` 唯一入口启动 R2；服务端直接返回；旧 proxy/旧俯视不初始化；`@RtsModuleType` 发现、`RtsModule` 装配、`/rts2 status`（含 `/rts2 stop` 委托）可用；不写模块业务/UI/网络/服务端 |

## 1. 四层边界
- **做什么 / 不做什么**：实现 `R2Boot`、`R2Runtime`、`CoreModule`、模块发现/装配、Forge 主线程/执行器/日志/可选模组探测、tick 与世界 scope 桥、`/rts2 status`（及 `/rts2 stop` 委托）；修改 `GtnhRtsMod` 只做 R2 启动/转发，修改 `BuildingModule` 为启动空实现；不写任务/指令/预留/模块健康/配置 schema/UI/业务模块；不写网络、服务端事件/命令/权限、团队、P2P；不新增 `@Mod`、不改 `mcmod.info`/modid/`VERSION`。
- **以什么形式**：`com.gtnhrts.forge.*` 的 Forge 适配类（`@Mod`/`@SubscribeEvent`/`ICommand`/`ASMDataTable`/`Minecraft` 只允许在此）；R2 业务只经 `rtsApi`/`rtsCore` 类型与 `RtsContext`/`RtsServices`；`GtnhRtsMod` 实例字段保存 `R2Runtime`（无静态可变单例）；不写实现代码进本说明。
- **做到什么程度**：`compileJava` 通过；`r2Test`/`r2Check` 回归通过；客户端启动后 `/rts2 status` 显示模块与版本、旧 proxy/旧俯视不运行；世界加载/卸载切 scope 并调用 `ConfigService.activateScope`；诊断 sink/日志/导出/文本/存储服务完成注册；无 UI、无服务端仍可启动并响应 `/rts2 stop`（服务可用时）。

## 2. 上下文与接缝（只读）
- 只读：`02` §4/§5/§11/§12/§14、`04` §3–§5、`09` ADR-04/11/12/14、`C07` §3–§6（M1/M2/U7、`RTS-UI-005`）、`C10` §1/§3/§5、`C01` `RtsServices`/`PlayerControl`、`C09` §2/§3/§9、P008/P009/P010/P011/P012 包说明、`index/packages.csv` P014 行；不读旧代码与研究。
- **P008**：以 `ModuleCandidate`（`ModuleDescriptor`+`ModuleFactory`+来源）为输入；`ModuleRegistry.registerDiscovered`→`installAll`；`ModuleStatus` 供 `/rts2 status`；`CoreConfigSchema`/`ConfigServiceImpl` 读 `rts.core.log.level` 与模块开关、`activateScope(String)`；`OptionalModProbe` 由本包实现；`ModuleApi.CURRENT` 填 `minApi=maxApi`。
- **P009/P010/P011/P012**：`DataRoot`/`DataStoreImpl`/`KindRegistry`/`NioStoreFileOps`，模块加载前 `recoverJournal()` 并注册 `DataStore`；`DiagnosticService`（sink）、`LogService`（`ForgeLogSink`、config level）、`DiagnosticExporter`（`ExportEnvironment` supplier）并注册 `DiagnosticExportService`；`TextService(new ClasspathTextSource(), diag)` 注册 `TextResolver`；`SystemClock.INSTANCE`/`TickCounter`/`TickPipeline`（失败隔离）/`GenerationSource`/`ForgeMainThread`/`ForgeExecutor` 并注册 `TickPipeline`。
- **P003/P015/P019/P028/P107/P115**：`/rts2 stop` 经 `ServiceRegistry.find(PlayerControl.class)` 调 `requestEmergencyStop(tick)`，无实现时回 `rts.core.command.rts2.stop.unavailable`，不 import P019 实现；P015 的 `CommandBus` 可后续注册进 `ServiceRegistry`，本包不依赖 P015；P028/P107/P115 消费 `ModuleStatus`/`DiagnosticExportService`/`TextResolver`；`Rts2Command` 只读 live `statuses()`。
- **旧入口**：`GtnhRtsMod` 仍是唯一主 `@Mod`；旧 `ClientProxy`/`CommonProxy`/旧事件/旧命令/旧键位/旧引导不再初始化也不删除；`BuildingModule` 保留 `@Mod` 与类、生命周期入口直接返回；`mcmod.info` 与旧类由 W7/P146 清理；R2 不 import 旧 `com.gtnhrts.*`。

## 3. 精确写集
```text
src/main/java/com/gtnhrts/forge/
  package-info.java R2Boot.java R2Runtime.java CoreModule.java ForgeTickBridge.java ForgeWorldBridge.java
  command/Rts2Command.java discover/RtsModuleDiscovery.java discover/ForgeOptionalModProbe.java
  platform/ForgeMainThread.java platform/ForgeExecutor.java platform/ForgeLogSink.java platform/ForgeRtsServices.java
```
- 修改：`GtnhRtsMod.java`（仅 `preInit/init/postInit`、`R2Runtime` 实例字段；移除 `@SidedProxy` 注入与旧 proxy/旧事件/旧命令/旧键位调用）；`BuildingModule.java`（仅 `preInit/init/postInit` 及其它客户端引导入口改为直接返回；不删类、不改 `@Mod`）。
- 禁止修改：`mcmod.info`、`ClientProxy`/`CommonProxy`/旧类源码、`build.gradle.kts`、`rtsApi/**`、P008–P013 写集、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它；不新增 `@Mod`、Mixin、网络通道、服务端命令/事件、团队类型。

## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.forge`）
| 类型 | 关键方法/语义 |
|---|---|
| `R2Boot` | `static R2Runtime start(FMLPreInitializationEvent)`；`static void init(FMLInitializationEvent,R2Runtime)`、`postInit(FMLPostInitializationEvent,R2Runtime)`；仅客户端有效，服务端直接返回 `null`；不写静态可变状态；重复调用幂等 |
| `R2Runtime` | 持有 `TickCounter`/`TickPipeline`/`GenerationSource`/`ForgeMainThread`/`ForgeExecutor`/`DiagnosticService`/`LogService`/`DataStoreImpl`/`ConfigServiceImpl`/`ModuleRegistry`/`TextService`/`DiagnosticExporter`/`ForgeRtsServices`；`tick()`、`currentTick()`、`services()`、`modules()`、`exportService()`、`appVersion()`、`activateScope(String)`、`onWorldUnload()`、`exportScopes()`、`requestEmergencyStop(String)`、`close()`；`appVersion` 取 `Loader` 的 `gtnhrts` 容器版本，不硬编码 `VERSION` |
| `CoreModule` | `@RtsModuleType(id="core", version="0.2.0.0", required=true, defaultEnabled=true)`；`implements RtsModule`；`descriptor()` 用 `ModuleApi.CURRENT`（`minApi=maxApi`、`CLIENT`）；`onLoad(ctx)` 调 `runtime.registerCoreServices(ctx)`，`onEnable/onDisable/onUnload` 不建线程 |
| `discover.RtsModuleDiscovery` | `List<ModuleCandidate> discover(ASMDataTable,R2Runtime)`；`asmData.getAll(RtsModuleType.class.getName())`；按类名排序；读 `id/version/required/defaultEnabled/requires/optionalMods`，`minApi=maxApi=ModuleApi.CURRENT`；`core` 的 factory 为 `new CoreModule(runtime)`，其余 `Class.forName(...).getDeclaredConstructor().newInstance()`；类缺失给 `factory=null`（P008 `UNAVAILABLE`），构造/类型错误抛给 P008 记 `FAILED`；`origin=className`；不写中心模块清单 |
| `discover.ForgeOptionalModProbe` | `implements OptionalModProbe`；`probe(String modId)` 查 `Loader` 已加载容器：`present`、`versionDetail=容器版本`（缺失为 null）；不解析版本范围、不抛异常 |
| `platform.ForgeMainThread` | `implements MainThread`；`isMainThread()` 用 `Minecraft.getMinecraft().isCallingFromMinecraftThread()`；非主线程 `execute` 经 `addScheduledTask` 投递、不阻塞，主线程可内联；任务异常→`RTS-RUN-004` 诊断 |
| `platform.ForgeExecutor` | `implements Executor`；单 daemon worker（`gtnhrts-r2-bg`）；`execute(label,task)` 任务边界捕获异常→`RTS-RUN-004`；`shutdown` 幂等，之后 `execute` 抛 `IllegalStateException`；不阻塞调用方、不接触世界 |
| `platform.ForgeLogSink` / `ForgeRtsServices` | `ForgeLogSink implements LogSink`，写 log4j2 `gtnhrts.r2` logger，只输出已脱敏 `LogRecord`、不抛异常；`ForgeRtsServices implements RtsServices` 包装 `ServiceRegistry` 的 `find/require/has` |
| `ForgeTickBridge` / `ForgeWorldBridge` | 均 `@SubscribeEvent`：`TickEvent.ClientTickEvent` 仅 `END` 调 `runtime.tick()`；`WorldEvent.Load/Unload` 仅客户端世界算 `ScopeId`→`ScopeKey`（单机存档目录、多人 host+port）→`runtime.activateScope`，卸载回 `"global"`；异常回退 `"global"` 并记 `RTS-DATA-010`；日志/字段不含原始地址/玩家名 |
| `command.Rts2Command` | `implements ICommand`，经 `ClientCommandHandler` 注册（不注册服务端命令）；`status` 读 `registry.statuses()`+版本+tick，用 `TextResolver` 输出 `rts.core.command.rts2.*`；`stop` 找 `PlayerControl` 调 `requestEmergencyStop(currentTick())`；缺失/异常分别回 `stop.unavailable`/`error` 并记诊断；不直接改任务/世界 |

## 5. 实现规格
1. **启动顺序（客户端）**：`GtnhRtsMod.preInit`→`R2Boot.start`：判定客户端（服务端返回，不建目录/日志/事件/命令）→ 解析 `gameDir`/`logDir` → 构造 `DiagnosticService`、`LogService`、`ConfigServiceImpl`（`CoreConfigSchema`、`config/gtnhrts-r2.cfg`、`SecretStore`）、`DataStoreImpl`（`recoverJournal()` 在模块加载前）→ 构造 `ForgeMainThread`/`ForgeExecutor`/`TickPipeline`/`GenerationSource` → 发现候选 → 构造 `ModuleRegistry`、`DiagnosticExporter`、`TextService` → `CoreModule.onLoad` 注册平台服务 → `registerDiscovered`/`installAll` → 注册 `ForgeTickBridge`/`ForgeWorldBridge`/`Rts2Command`。`init`：`TextService.reload()` 并按当前游戏语言 `selectLocale`；`postInit`：记录启动完成，不重装模块。
2. **发现/装配/隔离**：`ASMDataTable` 只发现 `@RtsModuleType` 类；`core` 必需且 factory 绑定 runtime；模块缺失/失败由 P008 隔离，`/rts2 status` 仍读实时 `ModuleStatus`；若 `core` 未 `ENABLED`，记 `RTS-MOD-012`、保留状态查询与急停入口，不抛穿、不自动重试；`onLoad` 不建线程/不开监听（P008 契约）；本包不解释业务状态。
3. **tick/scope/stop**：仅 `ClientTickEvent.END` 推进 `TickCounter` 并 `TickPipeline.dispatch`；listener 失败由失败回调记 `RTS-RUN-004`，主循环继续；`WorldEvent.Load`（`world.isRemote`）设 scope 并调用 `ConfigService.activateScope(ScopeKey.value())`，`Unload` 回 `"global"`；单机用存档目录名，多人用 `ServerData` 的 host/port，失败回退 global，不输出原始地址；`/rts2 stop` 通过 `PlayerControl` API 委托，无实现回明确提示。
4. **导出/状态**：`ExportEnvironment` supplier 每次取 `appVersion`、当前 scope（无世界为 `["global"]`）、`config.snapshot()` 的 revision/values、`ModuleStatus`→`ModuleExport`；`DiagnosticExportService` 注册进 `ServiceRegistry`；`/rts2 status` 不缓存模块状态、不读原始事件、不拼 key；文案全部经 `TextResolver`（`rts.core.command.rts2.*` 由 P011 `core.lang` 提供）。
5. **并发/幂等/边界**：`start`/`close` 幂等；tick 只在客户端主线程；scope 切换只在客户端事件线程；executor 只在后台 worker 执行纯任务（不读世界）；命令在客户端线程处理；无静态可变状态、无 `ThreadLocal`、无服务端注册；`RTS-RUN-004` 仅用于边界异常，P008 的 `RTS-MOD-*`/`RTS-DATA-010` 原样透传；不新增错误码。

## 6. 边界条件表（9 条）
| # | 输入/触发 | 期望行为 | 验证 |
|---:|---|---|---|
| 1 | 服务端启动/`preInit` 在服务端 | `R2Boot.start` 返回 `null`；不建目录/日志/事件/命令；`BuildingModule` 空实现；旧 proxy 不初始化 | 实机启动日志（未实机）+ 静态扫描 |
| 2 | 客户端启动 | 唯一入口 `GtnhRtsMod`→`R2Boot`；`@RtsModuleType` 发现 `core` 并装配；`/rts2 status` 显示模块/版本/状态；日志无旧 `ClientProxy`/`RtsClientBootstrap` | 实机 `/rts2 status`（未实机）+ `r2Test` 回归 |
| 3 | 模块类缺失/构造抛异常/非 `RtsModule` | 该模块 `UNAVAILABLE` 或 `FAILED`（P008 `RTS-MOD-004`）；其余模块与核心继续；`/rts2 status` 显示原因，不崩溃 | 实机/日志 + P008 测试 |
| 4 | 可选模组缺失/版本不符 | 对应模块 `UNAVAILABLE`（`RTS-MOD-003`）；数据保留；核心与 UI 仍启动 | 实机 + P008 测试 |
| 5 | `core` 未发现或安装失败 | 记 `RTS-MOD-012`；保留只读诊断与 `/rts2 stop` 入口；不迁移/不删数据；不重试 | 实机/日志（未实机） |
| 6 | `/rts2 status`；`/rts2 stop`（有/无 `PlayerControl`） | `status` 实时列出 `ModuleStatus`；`stop` 有实现→`requestEmergencyStop(tick)`，无实现→`rts.core.command.rts2.stop.unavailable`；命令异常回 `error`+诊断，不直接改任务/世界 | 实机命令（未实机）+ P019/P015 测试 |
| 7 | 世界加载/卸载（单机/多人/换服） | scope 键为哈希/规范串；`ConfigService.activateScope` 生效；导出 scope 跟随；日志/诊断/导出不含原始地址/玩家名；卸载回 `"global"` | 实机 `/rts2 status`/导出（未实机）+ P009/P010 测试 |
| 8 | tick listener 抛异常；`/rts2 status` 期间某模块 `FAILED` | 记 `RTS-RUN-004`，本 tick 后续 listener 与下 tick 继续；状态查询正常；不拖垮客户端 | P012 测试 + 实机（未实机） |
| 9 | 重复 `start`/`close`；`GtnhRtsMod` `init/postInit`；旧 `BuildingModule` 被 FML 加载 | 不重复注册事件/命令/线程；`init` 只 reload 文本；`postInit` 不重装；旧 `BuildingModule` 无 Config/反射/旧引导；`mcmod.info` 未改 | 静态扫描 + 实机（未实机） |

## 7. 施工步骤
1. 核对 P008–P012 落盘签名（`ModuleCandidate`/`ModuleRegistry`/`ConfigServiceImpl`/`DataStoreImpl`/`DiagnosticExporter`/`TextService`/`TickPipeline`）；只按 §3 建文件与改两个旧入口；不读旧实现细节，必要时读旧文件定位调用点。
2. 写 `ForgeMainThread`/`ForgeExecutor`/`ForgeLogSink`/`ForgeRtsServices`/`ForgeOptionalModProbe` 与 `RtsModuleDiscovery`；再写 `R2Runtime` 的启动/服务注册/导出环境/scope/tick 接线。
3. 写 `R2Boot`/`CoreModule`/`ForgeTickBridge`/`ForgeWorldBridge`/`Rts2Command`；改 `GtnhRtsMod`（只启动/转发、移旧调用与 `@SidedProxy`）与 `BuildingModule`（入口空返回）；保持旧类可编译、`mcmod.info` 不变。
4. 跑 §8 命令与静态扫描，做客户端启动冒烟（未做写“未实机”）；提交 PR；若 P008/P009/P010/P011/P012 缺构造器/服务注册口，按 `BLOCKED`/`NEED_SHARED_CHANGE` 回执，不反射注入、不改契约。

## 8. 验证命令
```powershell
.\gradlew.bat compileJava --console=plain
.\gradlew.bat r2Test --console=plain
Select-String -Path (Get-ChildItem src\main\java\com\gtnhrts\forge -Recurse -Filter *.java) -Pattern "ClientProxy|RtsClientBootstrap|BuildingModule|TaskManager|net\.minecraft|cpw\.mods"
Select-String -Path src\main\java\com\gtnhrts\GtnhRtsMod.java,src\main\java\com\gtnhrts\building\topdown\BuildingModule.java -Pattern "ClientProxy|RtsClientBootstrap|registerClient"
```
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。期望前两条 `BUILD SUCCESSFUL`、`r2Test` 0 failed；forge 扫描仅允许 `net.minecraft`/`cpw.mods` 的 Forge 适配（旧 `ClientProxy`/`RtsClientBootstrap`/`BuildingModule`/`TaskManager` 为 0）；两个旧入口扫描除注释外 0 匹配（`BuildingModule` 自身文件名不计）。实机冒烟：客户端启动 → 日志无旧 proxy/旧俯视 → `/rts2 status` 列出模块与版本；本说明不预填通过结果，未做写“未实机”。
> 本包写集仅 `main`，不新增 `src/test` 测试文件；引导/旧入口/命令冒烟属实机项（P016/P147 复核）；`r2Test` 回归既有 R2 测试。JAR 冒烟：`jar tf build\libs\gtnhrts-*.jar | Select-String "com/gtnhrts/forge/"` 可见上述类，`mcmod.info` 未变。

## 9. GitHub 交付
- 分支 `pkg/P014-boot-forge`（从含 P008/P009/P010/P011/P012 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-boot): boot R2 from Forge entry, discover modules and add /rts2` 与 `refactor(r2-boot): stop old proxy and topdown boot`；不合并、不 force push。
- PR 标题 `[P014] R2 启动、Forge 桥与旧入口切换`；标签 `r2`、`wave-0`、`priority-p0`、`module-core`；里程碑 `R2 W0`；正文按 `04` §5.2 写写集、启动顺序、发现/装配、scope/命令/导出接缝、旧入口切换证据、命令输出、未实机、偏离/未解决。

## 10. 红线与回执
- 红线：只写 §3；不写业务/UI/任务/预留/模块健康/配置 schema；不新增 `@Mod`/Mixin/网络/服务端事件/命令/团队；不改 `mcmod.info`/旧类/`VERSION`/构建/CI/契约；不硬编码中心模块清单或玩家文案；不在 `R2` 源集写 `@SubscribeEvent`/`@Mod`；不 import 旧 `com.gtnhrts.*` 到 `forge/**`；不删除旧类、不 force push；不写占位选择、不写工期。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增/修改文件；命令与通过数；实机“未做/已做+证据”；偏离（含 P011 文本/P003 `PlayerControl` 未列于 CSV deps 的接线说明）；未解决（P008/P009/P010/P011/P012 构造器或服务注册口缺失时的 `NEED_SHARED_CHANGE`）；给后继：P015 可向 `ServiceRegistry` 注册 `CommandBus`；P028/P107/P115 读 `ModuleRegistry.statuses()`/`DiagnosticExportService`/`TextResolver`；P146 删除旧入口与 `mcmod.info` 旧条目。
