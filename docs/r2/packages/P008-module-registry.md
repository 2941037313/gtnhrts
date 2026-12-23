# P008 · 模块注册、生命周期与配置 schema

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P008 · 模块注册、生命周期与配置 schema |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java：零 MC/Forge/GT/LWJGL/Gson，只依赖 `rtsApi` + JDK；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P0 / W0 / W0-E |
| 顺序 / 前置 | 见 `03` 顺序 8；前置 P001（源集）、P007（`api.module`/`api.config`/`api.ext`/`api.diag`）；后继 P009、P014、P015、P025、P028、P115、P145 |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/module/registry/**`、`core/module/lifecycle/**`、`core/module/config/**`（配置实现按 C07 §2 位于 `core.module.config`）；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/module/**`；修改：无 |
| 完成后仓库状态 | 候选校验、依赖拓扑、状态机、失败隔离、启停与配置 schema/校验/密钥标记/重启标记可纯测；`@RtsModuleType`（`api.module.RtsModuleType`）发现与 ASM 扫描仍归 `main`/P014；不写 `health/**`、不写 API、不写 `rtsCore` 外任何文件 |
| 契约引用 | C07 §2–§7（M1–M5、`RTS-MOD-001..012`）、C09 §1/§9（scope 隔离与数据保留）、P007 落盘类型；不重定义 API 类型或错误码 |

## 1. 目的与四层边界

**做什么**：实现 `core.module.registry`（候选接收、校验、依赖/API/可选模组判定、拓扑排序、`ServiceRegistry`/`ExtensionRegistry`/`RtsContext`）、`core.module.lifecycle`（C07 状态机、安装/启停/卸载、异常熔断与卸载逆序）、`core.module.config`（`ConfigSchema` 汇总与校验、`ConfigService` 不可变快照与 CAS 写、密钥只标记与 `SecretStore`、重启标记、`config/gtnhrts-r2.cfg` 编解码与原子写）。
**不做什么**：不扫描 `@RtsModuleType` 注解、不做 ASM/`ASMDataTable`/类加载发现（P014/`main` 提供候选）；不写 `core/module/health/**`（P028）、权限/鉴权（P025）、命令总线（P015）；不写 `api.module`/`api.config`/`api.ext` 类型（P007）；不写 `core.store`（P009）、诊断总线/日志（P010）、`rtslang` 资源（P011）；不写 UI/页面（P104–P116）；不建线程、不注册 Forge 事件/Mixin/网络或服务端模块。
**以什么形式**：纯 Java 类与 record，包 `com.gtnhrts.rts.core.module.{registry,lifecycle,config}`；配置为 `key=value` 文本快照（UTF-8 无 BOM）；密钥为 `SecretStore` 独立文件；不写实现代码进本说明。
**做到什么程度**：`compileRtsCoreJava` 通过；P014 可把发现到的候选交给本包完成安装/启停；P028 可基于状态读模型做健康与数据保留；P115 可读取状态并写配置；P145 可按 schema 迁移旧配置；全部边界由纯测试覆盖，无 UI/无团队/无服务端仍成立。

## 2. 上下文包与接缝（只读）

- 只读：`02` §2/§4/§5/§11/§12、`04` §2–§4、`07`（验收中对模块/配置项）、`09` ADR-05/11/12/16、`C07` §2–§7、`C09` §1/§2/§9、`P007-api-ui-diag-module.md`、`P001-build-scaffold.md` 的 `rtsCore`/`rtsPureTest` 配置、`index/packages.csv` 的 P008 行。不读旧代码与旧配置实现。
- **发现接缝**：冻结注解为 `com.gtnhrts.rts.api.module.RtsModuleType`（`@RtsModuleType(id=..., version=...)`），接口仍为 `RtsModule`，`ModuleSide` 仅 `CLIENT`。P014 用 `ASMDataTable`/类加载读取 `@RtsModuleType` 并得到候选后调用 `ModuleRegistry.registerDiscovered(List<ModuleCandidate>)`；`ModuleCandidate` 是 P008 定义的纯输入（`ModuleDescriptor` + `ModuleFactory` + 来源说明）。P008 不定义、不扫描注解，也不负责实例化；`factory.create()` 的类加载/构造异常由 P008 捕获为 `FAILED`。
- **配置接缝**：P008 的 `ConfigSchemaRegistry` 接收模块在 `onLoad` 经 `RtsContext.extensions()` 在扩展点 `rts.config.schema` 贡献的 `ConfigSchema`，并接收核心服务在启动早期注册的 `ConfigSchema`；`ConfigServiceImpl` 是唯一配置写入口，`RtsContext.config()` 返回按 owner 过滤的 `ModuleConfigView`。P010 读取 `rts.core.log.level`；P115 通过 `ConfigService` 展示/修改并读取状态；P014 调用 `activateScope(ScopeKey.value())` 切换世界段（P008 只接收 C09 规范串，不 import `core.scope`）。
- **状态接缝**：`ModuleStatus`（P008 只读读模型）供 P014 `/rts2 status`、P028 健康/管理、P115 模块管理页消费；P028 在调用 `disable` 前自行判断在途/未确认并映射 `RTS-MOD-009`，P008 的 `disable` 不触碰数据、不判断业务在途。
- **诊断接缝**：只经 `api.diag.DiagnosticSink` 注入（P014 接 P010 的 sink）；P008 不依赖 `core.diag`。纯测试用记录型 fake sink。

## 3. 写集（精确）

```text
src/rtsCore/java/com/gtnhrts/rts/core/module/registry/
  ModuleCandidate.java  ModuleStatus.java  OptionalModProbe.java  ModuleRegistry.java
  ServiceRegistryImpl.java  ExtensionRegistryImpl.java  RtsContextImpl.java  ModuleApi.java
src/rtsCore/java/com/gtnhrts/rts/core/module/lifecycle/
  ModuleLifecycle.java  ModuleEntry.java  DisableReason.java  ModuleFailure.java
src/rtsCore/java/com/gtnhrts/rts/core/module/config/
  CoreConfigSchema.java  ConfigSchemaRegistry.java  ConfigServiceImpl.java  ModuleConfigView.java
  ConfigFileFormat.java  ConfigFileOps.java  NioConfigFileOps.java  SecretStore.java  FileSecretStore.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/module/
  ModuleLifecycleTest.java  ModuleIsolationTest.java  ModuleFailureTest.java  ModuleDataRetentionTest.java
  ConfigSchemaTest.java  ConfigSecretTest.java  testkit/{RecordingSink.java,MemoryConfigFileOps.java,FakeOptionalModProbe.java}
```
- 上列关键文件按职责落盘，同目录只允许新增同族小类型（如 `ModuleEntry.State`、`ConfigValue`）；不新增 `core/module/health/**`、`core/config/**`、`core/store/**`。
- 禁止修改：`build.gradle.kts`、`rtsApi/**`、P001–P007 文件、P009–P011 写集、`src/main/**`、旧源码/旧测试、`docs/r2` 其它文件、`VERSION`、`package.ps1`、`.github/**`。

## 4. 契约与类型清单

**API（P007 落盘，直接引用，不重定义）**：`api.module` 的 `RtsModule`（`descriptor`/`onLoad`/`onEnable`/`onDisable`/`onUnload`）、`ModuleDescriptor(id,version,side,required,defaultEnabled,requires,optionalMods,minApi,maxApi)`、`ModuleId`、`ModuleState`、`ModuleSide`（仅 `CLIENT`）、`RtsContext`、`ServiceRegistry`；`api.config` 的 `ConfigSchema`、`ConfigOption(key,type,defaultValue,min,max,scopes,secret,restartRequired,owner,labelKey)`、`ConfigService`、`ConfigSnapshot`、`ConfigUpdate`、`ConfigScope`、`ConfigType`；`api.ext` 的 `ExtensionPoint`、`Contribution`、`ExtensionRegistry`；`api.diag` 的 `DiagnosticSink`、`DiagnosticEvent`、`Severity`。以 P007 实际落盘为准：`ConfigOption.type` 为 `String`、`ConfigScope` 仅 `{GLOBAL, WORLD}`；C07 另列的 `PLAYER` 与 `ConfigType type` 未落盘，本包不新增枚举常量（见 §10 冲突报告）。

| 本包类型（FQCN = `com.gtnhrts.rts.core.module.*`） | 关键方法与语义 |
|---|---|
| `registry.ModuleCandidate` | `ModuleDescriptor descriptor; ModuleFactory factory`；`ModuleFactory.create()` 可在类加载/构造失败时抛 `Throwable`（由 P008 捕获为 `FAILED`）；`factory=null` 表示发现阶段未解析出类，按 `UNAVAILABLE` 隔离（`RTS-MOD-004` 记录）；`origin` 仅诊断用 |
| `registry.ModuleRegistry` | `registerDiscovered(List<ModuleCandidate>)`（校验+去重+登记启用键）；`installAll()`（读 cfg→判定→排拓扑→安装，模块级失败不抛出）；`status(ModuleId)`/`statuses()`；`disable(ModuleId, DisableReason)`；`reportRuntimeFailure(ModuleId, String code, Throwable)`；`stopAll()`（逆序）；`services()`/`extensions()`/`config()`；`ModuleApi.CURRENT`（当前 API 版本，`minApi/maxApi` 按它判定） |
| `registry.ModuleStatus` | 不可变读模型：`ModuleId id`、`String version`、`ModuleState state`、`String reasonCode`（可空）、`String messageKey`（可空）、`List<String> missing`（缺前置/模组/API 项）、`boolean restartRequired`、`long revision`；只读，不暴露实例/线程 |
| `registry.OptionalModProbe` | `ProbeResult probe(String modId)`；`ProbeResult(present, versionDetail)`；由 P014 探测真实模组后注入；纯测试用 fake |
| `registry.ServiceRegistryImpl` / `ExtensionRegistryImpl` / `RtsContextImpl` | 注册校验 `(type, impl, owner)`；`ownersOf` 不可变；同一 `ExtensionPoint` 同 owner 同 id 冲突、owner 与调用上下文不符、越权注册 → 拒绝并记 `RTS-MOD-010`，已有实现不变；贡献按 `priority` 降序、再按稳定序；`RtsContext` 只暴露能力，不暴露实现类 |
| `lifecycle.ModuleLifecycle` / `ModuleEntry` / `ModuleFailure` / `DisableReason` | 状态机与守卫；`DisableReason ∈ {USER, HEALTH, SHUTDOWN, CONFIG}`；`ModuleFailure(ModuleId, String code, String messageKey, Throwable cause)`；迁移规则见 §5 |
| `config.ConfigSchemaRegistry` | `register(ConfigSchema)`/`schemas()`/`find(String key)`；校验键唯一、键形如 `rts.<owner>.<area>.<name>`、owner/类型/范围/scope 合法；非法 schema 拒绝该键（不整体崩）并记 `RTS-MOD-006` |
| `config.ConfigServiceImpl` | `scan` 后提供 `snapshot()`、`value(key,type)`、`secretConfigured(key)`、`set(key,value)`、`reload()`、`activateScope(String scopeKey)`；串行 CAS、不可变快照、原子落盘；`ConfigUpdate` 的 `accepted/code/messageKey/restartRequired/revision` 如实返回 |
| `config.ModuleConfigView` | 实现 `ConfigService`，按 `moduleId` 过滤：`value/set/secretConfigured` 仅本 owner 键；越权 `set` 返回 `RTS-MOD-010` 且不改状态；`snapshot()` 只含本 owner 有效值并掩码 secret |
| `config.ConfigFileFormat` / `ConfigFileOps` / `NioConfigFileOps` | cfg 解析/序列化与文件原语（read/writeAtomic/backup/delete/list）；`NioConfigFileOps` 用临时文件 + `force(true)` + 同目录 `ATOMIC_MOVE`（失败回旧文件）；测试用内存 fake |
| `config.SecretStore` / `FileSecretStore` | `isConfigured/read/write/delete(key)`；路径 `config/gtnhrts/r2/secrets/<owner>/<safeKey>.secret`（密钥值，非 DataStore 数据集；不参与备份/导入/导出/诊断）；原子写、POSIX 600 等价权限（Windows 限制当前用户 ACL）；读失败=未配置 |
| `config.CoreConfigSchema` | 内置 `core` schema：`rts.core.module.<id>.enabled`（BOOL，默认 `descriptor.defaultEnabled`，`GLOBAL`，`restartRequired=true`，owner `core`，labelKey `rts.core.module.enabled.label`）；`rts.core.log.level`（STRING，默认 `INFO`，`GLOBAL`，`restartRequired=false`，owner `core`，labelKey `rts.core.log.level.label`；P010 消费并校验取值，非法回 `INFO` + 诊断） |

## 5. 实现规格

**状态机与安装顺序**：`DISCOVERED`（已登记候选）→ 默认关/用户关 `DISABLED`；缺前置模块、成环、可选模组缺失/版本不符、`minApi/maxApi` 不满足、描述符非法 → `UNAVAILABLE`（无实例、无注册、不加载类）；启用且依赖满足 → `LOADING` → `onLoad` 成功 → `onEnable` 成功 → `ENABLED`；实例化/`onLoad`/`onEnable` 异常或类加载失败 → `FAILED`（`RTS-MOD-004`）；`ENABLED` 运行期异常/健康熔断 → `FAILED`（`RTS-MOD-007`）；`ENABLED` 运行期禁用 → `STOPPING` → `onDisable` 完成 → `DISABLED`；`FAILED/UNAVAILABLE` 不自动重试；启用/重新启用仅在重启后按配置进入 `LOADING`。安装顺序：`core` 最先，其余按 `requires` 拓扑序、同层按 `ModuleId.value()` 升序；卸载/停机逆序。处理每个候选时故障域仅限该模块：捕获 `Throwable`，记录 1 条诊断，继续后续模块；核心模块失败记 `RTS-MOD-012`，核心保留急停/只读诊断（P014 路径）。
**依赖判定**：`requires` 必须均存在于候选集合且将被 `ENABLED`；自依赖、成环、指向默认关/禁用/`UNAVAILABLE` 模块的依赖不足 → `RTS-MOD-002`，成环成员及其传递依赖者全部 `UNAVAILABLE`，其余模块继续安装；`optionalMods` 任一 `probe` 缺失/版本不符 → `RTS-MOD-003`；`minApi<=CURRENT<=maxApi` 不满足 → `RTS-MOD-005`；描述符非法（空 id/version、`side!=CLIENT`、非 `core` 的 `required=true`、`minApi>maxApi`、id 不符 `[a-z][a-z0-9-]{1,31}`、重复 id）→ `RTS-MOD-001`；重复 id 保留先到者，后者 `UNAVAILABLE`。
**禁用/停机**：`disable` 幂等；`core` 拒绝并记 `RTS-MOD-010`（或忽略，保持 `ENABLED`）；`onDisable(ctx)` 先停本模块任务/释放游标/停自身事件回调（由模块负责），再 `onUnload(ctx)` 释放引用；任一钩子抛异常仍继续并最终 `DISABLED`（若 `onDisable` 失败记 `RTS-MOD-007`）；实例引用置空，不删除数据目录/配置键/密钥，不写该模块任何数据；禁用期间不 tick、不收事件、不贡献页面/命令；不自动开工。`stopAll()` 逆序调用同一路径（`SHUTDOWN`），异常只记诊断。
**配置 schema 汇总与校验**：启动时 `ConfigSchemaRegistry` 先登记 `CoreConfigSchema`（枚举候选生成 `rts.core.module.<id>.enabled`），再在模块 `onLoad` 后收集 `rts.config.schema` 的 `ConfigSchema` 贡献；校验项：`owner==moduleId`、键全局唯一且符合 `rts.<owner>.<area>.<name>`、`ConfigType` 合法、`defaultValue` 类型匹配（BOOL=Boolean、INT=Integer/Long、DOUBLE=Number、STRING/ENUM=String、SECRET=String）、数值 `min/max` 同类型且 `default` 在范围内、`scopes` 非空、`secret` 与 `SECRET` 一致；不合法的键/整份 schema 拒绝登记（`RTS-MOD-006`），保留旧快照，不写 cfg。`ENUM` 的允许值集合未在 `ConfigOption` 冻结，本包只校验其为非空字符串，候选值由 owner 消费方校验（见 §10 CONTRACT-GAP）。
**生效值解析**：对每个键，先按当前上下文作用域取覆盖值：`GLOBAL` 取 `[global]`；`WORLD` 取 `[scope:<activeScopeKey>]`，无则该键回默认（若 `scopes` 同时含 `GLOBAL`，可回退 `[global]`）；文件值类型不符/越界 → 用默认值并记 `RTS-MOD-006`（`bad-value`），非法值不落盘；未知键（当前无 owner schema，含已禁用模块的保留键）原样保留、不参与解析、记 INFO `RTS-MOD-006`（`unknown-key`，每键每会话一次），写回时放入 `[preserved]` 段，不丢值。`set(key,value)`：owner 校验→类型/范围校验（失败 `accepted=false`、`RTS-MOD-006`，内存/磁盘不变）→ 更新内存候选→备份旧 cfg→临时文件→`force`→`ATOMIC_MOVE`→成功才替换快照；写失败/只读/磁盘满 → `accepted=false` + `RTS-MOD-006`（`write-failed`），旧 cfg 与旧快照保留；`restartRequired` 键成功后 `ConfigUpdate.restartRequired=true`，但不热更新模块，模块管理页标记“需重启”。`secret=true`：值不进 cfg、不进 `ConfigSnapshot.values`（恒 `"***"`）、不进日志/导出/命令参数；`set` 只写 `SecretStore`（失败 `RTS-MOD-006` 且快照不变）；`secretConfigured` 读 `SecretStore`，缺失/读失败按“未配置”处理，不崩。
**cfg 格式与原子写**：`config/gtnhrts-r2.cfg`，UTF-8 无 BOM，文本行；首行 `# gtnhrts-r2.cfg v1`；段 `[global]`、`[scope:<C09 ScopeKey 规范串>]`、`[preserved]`；行 `key=value`，`#` 只在行首为注释，`=` 两侧空白去除，值支持 `\\`、`\n` 转义，其余原样；已知键按段内键名 `String#compareTo` 升序、`[global]` 在前、`[scope:*]` 与 `[preserved]` 按规范串排序；每次覆盖前旧文件保留为 `gtnhrts-r2.cfg.bak`；写序：临时文件 `gtnhrts-r2.cfg.tmp-<pid>-<seq>` → 写全 → `force(true)` → 同目录 `ATOMIC_MOVE`；失败清理临时文件并保留旧文件。`reload()` 重读磁盘并重建快照，丢弃未落盘候选，不丢已确认写。
**并发/幂等**：`ConfigServiceImpl` 全部写操作同一实例锁串行，按 `ConfigSnapshot.revision` 递增；`set` 与 `reload` 不得交错产生半更新；`installAll`/`disable` 与配置读写可重入安全；不建后台线程、不异步落盘。

## 6. 边界条件表

| # | 情况 | 输入/操作 | 期望 | 测试 |
|---|---|---|---|---|
| 1 | 默认关/用户关模块 | `defaultEnabled=false` 或 cfg `enabled=false` | `DISABLED`；不加载实例、不 `onLoad`、不注册服务/贡献/线程；数据与配置键保留；重启改 true 才 `LOADING` | `ModuleLifecycleTest`、`ModuleDataRetentionTest` |
| 2 | 缺前置/成环 | `requires` 缺模块或 `a→b→a` | 该模块与依赖者 `UNAVAILABLE`（`RTS-MOD-002`），无实例；核心与无关模块 `ENABLED` | `ModuleIsolationTest` |
| 3 | 可选模组缺失/不符 | `optionalMods` 中 `probe` 返回缺失/版本不符 | `UNAVAILABLE`（`RTS-MOD-003`）；数据保留；不影响其它模块 | `ModuleIsolationTest` |
| 4 | API 不兼容/描述符非法/重复 id | `minApi` 过高或 `minApi>maxApi`；空 id；重复候选 | `UNAVAILABLE`（`RTS-MOD-005`/`RTS-MOD-001`）；先到者保留；核心继续 | `ModuleLifecycleTest` |
| 5 | 安装期异常 | `factory.create()`/`onLoad`/`onEnable` 抛异常 | 该模块 `FAILED`（`RTS-MOD-004`）、仅 1 条诊断；其余模块与核心继续 | `ModuleFailureTest` |
| 6 | 运行期异常/禁用 | `reportRuntimeFailure`；`disable` 时 `onDisable` 抛异常 | `FAILED`（`RTS-MOD-007`）不自动重试；`disable` 仍到 `DISABLED` 并记 1 条；不删数据、不自动重新启用 | `ModuleFailureTest`、`ModuleDataRetentionTest` |
| 7 | 拓扑与逆序 | 三模块链/菱形依赖 | 安装 `core`→依赖先于被依赖者、同层按 id；`stopAll` 严格逆序；失败模块不阻断已排好的无关分支 | `ModuleLifecycleTest` |
| 8 | 注册越权/冲突 | 模块 A 注册 owner=B 的服务或重复贡献 id | 拒绝并 `RTS-MOD-010`；已有实现与贡献不变；不抛穿 | `ModuleFailureTest` |
| 9 | 配置未知键/越界/类型错 | cfg 含未知键、`INT` 越界、`BOOL` 写成字符串 | 未知键保留并 INFO 诊断；越界/类型错回默认 + `RTS-MOD-006`；非法值不写回、旧快照保留 | `ConfigSchemaTest` |
| 10 | schema 冲突/越权写 | 重复键/owner 冲突/非法默认值；模块写他人键 | 拒绝该键（`RTS-MOD-006`），旧快照与 cfg 不变；越权 `set` 返回 `RTS-MOD-010` | `ConfigSchemaTest` |
| 11 | 密钥 | `secret=true` 读写；`SecretStore` 缺失/写失败 | cfg 与快照不含明文（`***`）；`secretConfigured` 如实；缺失=未配置不崩；写失败快照不变 + `RTS-MOD-006` | `ConfigSecretTest` |
| 12 | cfg 写失败/作用域隔离 | 注入 tmp/move 失败；世界段写入后切其它 scope | 旧 cfg 完整、快照不变、返回 `write-failed`；`[scope:A]` 值在 B 下不生效、不串；`restartRequired` 只标记不热载 | `ConfigSchemaTest` |

## 7. 施工步骤

1. 核对 P007 落盘签名与 C07 §3/§5；确认 `ModuleCandidate`/`OptionalModProbe`/`ConfigFileOps` 边界，不改 API。
2. 写 `registry`：`ModuleCandidate`、`ModuleStatus`、`OptionalModProbe`、`ServiceRegistryImpl`、`ExtensionRegistryImpl`、`RtsContextImpl`、`ModuleApi`；先测注册校验。
3. 写 `lifecycle`：状态机、拓扑排序、依赖/模组/API 判定、异常熔断、`disable`/`stopAll`、失败隔离；补齐 `ModuleLifecycleTest`/`ModuleIsolationTest`/`ModuleFailureTest`。
4. 写 `config`：`CoreConfigSchema`、`ConfigSchemaRegistry`、`ConfigFileFormat`、`ConfigServiceImpl`、`ModuleConfigView`、`ConfigFileOps`/`NioConfigFileOps`、`SecretStore`/`FileSecretStore`；补齐 `ConfigSchemaTest`/`ConfigSecretTest`、`ModuleDataRetentionTest`。
5. 以内存 `ConfigFileOps` + 固定 `Clock` + 记录型 sink 跑纯测试；检查无 MC/Forge/Gson/`core.store` import。
6. 记录实际命令与输出，提交 PR；冲突/缺口写回执，不自行改契约。

## 8. 验证命令（可复制）

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。

```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.module.*" --console=plain
```
期望：均 `BUILD SUCCESSFUL`；6 个测试类全通过、0 failed；`rtsPureTest` classpath 无 MC。本包不跑 `r2Test`/实机（纯核心，无运行面）。

## 9. GitHub 交付

- 分支 `pkg/P008-module-registry`（从含 P001/P007 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-module): add module registry, lifecycle and config schema` 与 `test(r2-module): cover ordering, isolation and config secrets`；不合并、不 force push。
- PR 标题 `[P008] 模块注册、生命周期与配置 schema`；标签 `r2` `wave-0` `priority-p0` `module-core`；里程碑 `R2 W0`。
- 正文按 `04` §5.2：写集、状态机与错误码映射、cfg 格式与键清单、`@RtsModuleType` 发现由 P014 提供的接缝、无 UI 仍成立、纯测试输出、未实机、偏离/未解决。

## 10. 红线与回执

- 红线：只写 §3；不定义/扫描 `@RtsModuleType` 或任何 API 类型；不写 `health/**`/`core.store`/`core.diag`/`rtslang`；不写 `@SubscribeEvent`/`@Mixin`/Forge/网络/团队/服务端；不引入 Gson/新依赖；不建线程、不写可变全局静态；密钥不进 cfg/日志/快照明文/导出；不把原始 key 当玩家文案；不写占位选择、不写工期。
- 契约同步与冲突报告（按更具体者写，见回执）：① 已按冻结同步：发现注解为 `api.module.RtsModuleType`、接口仍为 `RtsModule`、`ModuleSide` 仅 `CLIENT`；P008 不扫描，P014 发现后传 `ModuleCandidate`；② C07 `ConfigScope` 含 `PLAYER`、`ConfigOption.type` 为 `ConfigType`，P007 落盘为 `{GLOBAL,WORLD}` 与 `String`，本包按已落盘 API 引用并报告；③ `02` §5 把“缺类”列入 `UNAVAILABLE`，C07 `RTS-MOD-004` 把类加载失败归 `FAILED`，本包按 C07 执行（发现阶段无法解析的候选 `factory=null` 记 `UNAVAILABLE` 并带 `RTS-MOD-004` 字段）；④ C07 §8 测试目录为 `test.module.*`/`test.config.*`，本次分派固定 `test/core/module/**`，按分派落盘并报告。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决；给后继：P014 调 `registerDiscovered`→`installAll`，P028 读 `ModuleStatus` 并在 `disable` 前判在途，P115 用 `ConfigService`/`ModuleStatus`，P010 读 `rts.core.log.level`。
