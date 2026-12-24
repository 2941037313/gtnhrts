# P008 · 模块注册、生命周期与配置 schema — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `8c412ab`**（包分支 `311332d`/`fac6377`/`fe319a1`；2026-12-24 18:43 总控合入，整树 `r2Check --no-daemon` BUILD SUCCESSFUL 34s：**161 PASSED / 0 FAILED** = 纯测试 160（既有 143 + P008 17）+ r2Test 1；P026 camelCase 兼容修复 `608fdd5` 已在其前合入）

> 总控收尾（2026-12-24 18:45）：P008 连字符模块 ID caveat 已裁决修复并落地——P007 `ConfigOption` key 校验放宽为 `[a-z][A-Za-z0-9_-]*(\.[a-z][A-Za-z0-9_-]*)+`，保留小写开头/owner 前缀/类型/secret 校验；新增回归测试 `com.gtnhrts.rts.test.api.config.ConfigOptionKeyCompatibilityTest` 证明 `rts.core.module.machine-health.enabled` 带连字符可构造、普通 camelCase/PLAYER scope 仍可、非法大写开头/错 owner/连字符开头仍拒。修复提交 `99563a4` 合入 `34a361f`，不改本包源码；修复后 P008 `core.module.*` 17/17 + 新回归2/2 通过；最终整树 `r2Check --no-daemon` **BUILD SUCCESSFUL 22s，163 PASSED / 0 FAILED**（纯测试162 + r2Test1）。P008 无剩余未解决项，仅保留内部接缝/值域语义留后级消费方校验的披露。
- 分支 / worktree：`pkg/P008-module-registry` @ `.agents/worktrees/P008-module-registry`
- 基线：`rewrite-v2` @ `20e25ab`（本地=远端；已含 P001–P007、P011、P012、P019、P026、P105）
- 执行者：豆沙（dsh-2）
- 提交：`311332d feat(r2-module): add module registry, lifecycle and config schema`（22 生产源文件）、`fac6377 test(r2-module): cover ordering, isolation and config secrets`（6 测试类 + 3 testkit）
- 最后更新：2026-12-24 18:40（Asia/Hong_Kong）
- 写集：仅新增 `src/rtsCore/java/com/gtnhrts/rts/core/module/{registry,lifecycle,config}/**` 22 文件与 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/module/**` 9 文件；无既有文件/构建/API/资源修改。

## 交付内容

### registry（9 文件：8 个冻结职责文件 + 同族 `ModuleFactory`）
- `ModuleCandidate(descriptor,factory,origin)`、`ModuleFactory.create() throws Throwable`、`OptionalModProbe.ProbeResult(present,versionDetail)`、`ModuleStatus` 不可变只读模型、`ModuleApi.CURRENT = 1`。
- `ModuleRegistry`：`registerDiscovered` 校验/去重/生成 core enabled 键；`installAll` 按 API 兼容→可选模组探针→依赖固定点裁剪（缺前置/环/依赖失败均 `UNAVAILABLE RTS-MOD-002`）→`core` 最先、其余 Kahn 拓扑同层 id 升序；factory=null `UNAVAILABLE RTS-MOD-004`；实例/onLoad/onEnable 异常隔离为 `FAILED RTS-MOD-004`（core 用 `RTS-MOD-012`）且仅一条诊断；每模块独立 `try/catch Throwable`。运行时 `reportRuntimeFailure` → `FAILED RTS-MOD-007`（core 缺省 `RTS-MOD-012`），不自动重试。
- `disable` 幂等；运行期禁 `core` 拒绝并记 `RTS-MOD-010`；正常停用先 `STOPPING`，调用 `onDisable` 与 `onUnload`（任一抛异常仍继续、记 `RTS-MOD-007`），清除服务/贡献与实例引用后 `DISABLED`；`stopAll` 逆序含 `SHUTDOWN` 释放 core；数据/配置/密钥不删。`onLoad` 后经 `RtsContext.extensions()` 的 `rts.config.schema` 收集 `ConfigSchema`。
- `ServiceRegistryImpl`：单实现/类型，owner 绑定视图校验、冲突/越权不覆盖旧值并记 `RTS-MOD-010`；`ownersOf` 不可变；`unregisterOwner` 供停用清理。
- `ExtensionRegistryImpl`：owner 绑定、同点同 owner 同 value 冲突/越权拒绝 `RTS-MOD-010`；`contributions` priority 降序、稳定插入序、不可变列表；`removeOwner`。`RtsContextImpl` 只暴露能力接口。

### lifecycle（4 文件）
- `DisableReason{USER,HEALTH,SHUTDOWN,CONFIG}`、`ModuleFailure(moduleId,code,messageKey,cause)`、`ModuleEntry`、`ModuleLifecycle`（显式合法迁移守卫、terminal/runnable 判定；每次真实状态变化 revision+1）。

### config（9 文件）
- `CoreConfigSchema`：`rts.core.log.level`（STRING/INFO/GLOBAL/非重启/core）及每个模块 `rts.core.module.<id>.enabled`（BOOL/默认 descriptor.defaultEnabled/GLOBAL/restartRequired=true/core）。
- `ConfigSchemaRegistry`：`POINT`（`rts.config.schema`）、`register/schemas/find`；逐键校验 owner、`rts.<owner>.<area>.<name>`、类型/默认值/上下界、secret与SECRET一致；非法/重复键拒绝该键并记 `RTS-MOD-006`，已有键/快照不变。
- `ConfigServiceImpl`：实现 `ConfigService`；`snapshot/value/secretConfigured/set/reload/activateScope/forModule`。UTF-8 cfg `config/gtnhrts-r2.cfg`，`[global]`/`[scope:<key>]`/`[preserved]`；全局/世界作用域隔离，世界值不串 scope；非法/越界/类型错读回默认并记 `RTS-MOD-006`；未知键保留到 `[preserved]`、INFO 诊断每键每会话一次；`set` 校验失败不改快照/文件，写前备份、成功才替换快照并 revision+1；失败返回 `accepted=false,RTS-MOD-006` 旧值旧快照不变；`restartRequired` 仅标记不热重载。`ENUM` 仅结构校验，允许值集合由 owner 消费方负责。
- `ModuleConfigView`：按 owner 过滤 `snapshot/value/secretConfigured/set`；越权写返回 `RTS-MOD-010` 不改状态。
- `ConfigFileFormat`：无 BOM 文本解析/输出，段与键排序，`\\`/`\n` 转义往返。
- `ConfigFileOps`/`NioConfigFileOps`：read/writeAtomic/backup/delete/list，Nio 同目录 `.tmp-<pid>-<seq>` + `force(true)` + `ATOMIC_MOVE`，失败清理临时保留旧文件；路径越界拒绝。
- `SecretStore`/`FileSecretStore`：独立 `config/gtnhrts/r2/secrets/<owner>/<safeKey>.secret`；只写 SecretStore，快照值恒 `***`，缺失/读失败=未配置不崩；`writeSecret` 在 POSIX 尝试 600/目录700，Windows 依赖当前用户 ACL。密钥不进 cfg/日志/快照明文/命令/导出。

## 验证证据（无头，独立 ASCII 构建镜像）

- 镜像：`C:\Users\jiran\AppData\Local\Temp\dsh-AcnzbZ\wt-p008-build`（源码副本 + 真实 ASCII `GRADLE_USER_HOME`；Gradle daemon JDK25，编译/测试 Azul JDK17；未改共享 worktree/未打包安装）。
- `.\gradlew.bat compileRtsCoreJava --console=plain` → **BUILD SUCCESSFUL**。
- `.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.module.*" --console=plain` → **BUILD SUCCESSFUL in 32s**；**17 PASSED / 0 FAILED**（ModuleLifecycleTest 3、ModuleIsolationTest 3、ModuleFailureTest 4、ModuleDataRetentionTest 1、ConfigSchemaTest 4、ConfigSecretTest 2）。
- 全量 `.\gradlew.bat rtsPureTest --console=plain`（含既有 P005/P011/P012/P019/P026/P105 等）→ **BUILD SUCCESSFUL in 24s**；**160 PASSED / 0 FAILED**（143 基线 + 17 新增）。
- 临时磁盘探针（JDK17 编译运行，未入库）对 `NioConfigFileOps`/`FileSecretStore` 实际临时目录测试：atomic write、bak 保留、read/list、secret write/read/configured/delete、目录穿越拒绝 → **`P008_NIO_PROBE_OK`**。
- 静态边界：生产文件 22，仅 import JDK 与 `com.gtnhrts.rts.api.*`；无 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts.*`/`core.store`/`core.diag`/网络/线程/静态可变/日志输出。
- 实机：**未实做**（纯核心，无 MC/UI/Forge 运行面；真实注解扫描/平台 optional mod 探针归 main/P014）。

## 偏离、契约同步与已知 caveat

1. **按已落盘 P007/C07 终稿实现**：实际 API 为 `ConfigOption.type = ConfigType`、`ConfigScope{GLOBAL,PLAYER,WORLD}`、`secret==true` 仅 `ConfigType.SECRET`；包说明 §4 旧草图（String type/GLOBAL+WORLD）已弃用，按总控指示以 C07/P007 实际签名为准，不改 API。`PLAYER` scope 是合法枚举，但 P008 生效解析按分派只实现 GLOBAL/WORLD（玩家个人作用域由上层/配置视图扩展），不新增常量。
2. **ConfigOption 构造校验与模块 ID 字符集缝隙**：已落盘 P007 的 `ConfigOption` key 校验仅允许每段 `[a-z][A-Za-z0-9_]*`（不含 `-`），而 P008 模块 ID 正则允许 `[a-z][a-z0-9-]{1,31}`。因此带 `-` 的合法模块 ID 自动生成 `rts.core.module.<id>.enabled` 时会被 P007 构造器拒绝；`CoreConfigSchema.addModule` 捕获并返回 false，`ModuleRegistry` 记 `RTS-MOD-006`，该模块仍可按 descriptor 自身默认值安装但缺持久化 enabled 键。**需后续协调者裁决是否由 P007 放宽 key 正则（允许连字符）**；本包未改 API/未越界。普通字母数字 ID（core/alpha/...）不受影响。
3. `api.module.RtsModuleType` 只是冻结注解，本包未扫描/类加载发现，候选由 P014/main 注入；`OptionalModProbe` 版本“不符”约定以 `versionDetail` 含 `mismatch/incompatible/unsupported` 或 present=false 判定，具体版本协商由平台探针实现。
4. `ExtensionRegistry` 冻结 `Contribution` 无独立 id 字段，冲突按同 point.id + 同 owner + `value.equals` 判重；不同值可在同点/同 owner 共存，priority 降序+稳定插入序。若后续需要显式 contribution id，需另立 API 变更。
5. `ConfigFileFormat`/`ConfigFileOps`/`NioConfigFileOps`/`SecretStore`/`FileSecretStore` 为 P008 内部实现接缝，文档未冻结精确方法签名；本包按 §4 语义设计公开方法，P014/P115 可直接使用。写失败时 `backup` 可能已生成 .bak，但旧 cfg/旧快照不变，符合“保留旧文件”。SECRET/ENUM 的深层值域由消费方校验，schema 层已校验类型/secret/非空字符串。
6. 中文路径 worker 问题按既有环境方案绕行（真实 ASCII 副本 + 物理 ASCII Gradle home），未把个人路径写入脚本或产品代码。

## 给后继包的接口

- **P014**：注入 `DiagnosticSink`、`OptionalModProbe`、`ConfigFileOps`（可用 `NioConfigFileOps`）、`SecretStore`（`FileSecretStore`）构造 `ModuleRegistry`；发现候选转 `ModuleCandidate` → `registerDiscovered` → `installAll()`；切世界调 `config().activateScope(scopeKey)`；停机 `stopAll()`；读 `statuses()/status(id)`、`services()/extensions()/config()`。
- **P028**：只读 `ModuleStatus`（不暴露实例）；运行期失败 `reportRuntimeFailure`；在调用 `disable` 前自行判断未确认动作并映射 `RTS-MOD-009`。
- **P115**：`ConfigServiceImpl`/`ModuleConfigView` 提供 `snapshot/value/set/reload/secretConfigured` 与 `restartRequired` 标记；`ConfigSchemaRegistry.POINT` 为 `rts.config.schema`。
- **P010**：消费 `rts.core.log.level` 默认 INFO（STRING/GLOBAL）；P009/P145 按 `[global]/[scope:*]/[preserved]` cfg 文本做后续迁移。

## 回执

```text
P008 完成回执（豆沙）
- 结论：DONE_WITH_CAVEAT（实现/自验完成，待总控复核合入；有 2 处 API/内部设计 caveat 见上）
- 写集：新增 22 生产文件（registry9含ModuleFactory + lifecycle4 + config9）+ 9 测试文件（6 测试类+3 testkit）；无既有修改
- 验证：compileRtsCoreJava BUILD SUCCESSFUL；core.module.* 17/17 PASSED；全量 rtsPureTest 160/160 PASSED（143+17）；Nio/Secret 临时磁盘探针 PASSED
- 实机：未做（纯核心）
- 偏离：P007 旧草图过时按实际 ConfigType/ConfigScope 实现；ConfigOption key 不允许连字符与模块 ID 允许连字符的跨包缝隙待裁；Extension conflict 用 value 等价近似 id；其余内部接缝方法签名为本包自定
- 未解决：P007 key 正则与 P008 连字符模块 ID 的兼容性；GitHub 远端由总控推送
- 给后继：见上 P014/P028/P115/P010 段落
```
