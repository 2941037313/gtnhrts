# P025 · 权限与能力鉴权

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P025 · 权限与能力鉴权（玩家/命令/模块能力边界与拒绝原因） |
| 模块 / 源集 | `core`（`rtsCore`，纯 Java；零 MC/Forge/GT/LWJGL/Gson/旧代码；测试 `rtsPureTest` 无 MC） |
| 重要度 / 波次 / 并行组 | P1 / W1 / W1-H |
| 顺序 / 前置 | 顺序 25；前置 P007（`api.module`/`api.ext` 值对象）、P008（模块注册/扩展点/`ServiceRegistry`）、P009（`ScopeId`）；引用 C01 `CommandId`/`CommandOrigin`/`RtsCommand`/`CommandResult`/`RtsServices` |
| 后继影响 | P015（`CommandBus` 执行前鉴权）、P047（存储/工作区）、P086（拆除/保护边界）、P109/P115（拒绝原因展示）、P130/P132（AI 工具/HTTP 能力与命令白名单） |
| 写集 | 新增 `src/rtsCore/java/com/gtnhrts/rts/core/perm/**`；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/core/perm/**`；新增 `rtslang/{en_US,zh_CN}/core.perm.lang`；修改：无 |
| 完成后状态 | 主体/能力目录/不可变授权/基线+贡献组装/玩家-命令-模块三类鉴权/拒绝原因与 `RTS-CORE-015` 映射可纯测；默认拒绝、无持久化、无静态可变状态；审批/幂等/输入所有权/区域规则仍归 P015/P130/P019/P047/P086 |
| 契约引用 | C01 §3/§4/§5（`RTS-CORE-015`）、C07 §4 M4/M6、C08 §6（仅能力语义，不 import 未落盘 API）、`04` §4、P002、P007、P008、P009、`index/packages.csv` P025 行 |

## 1. 四层边界

- **做什么**：在 `core.perm` 定义主体（本地玩家、模块）、稳定能力目录、不可变 `CapabilityGrant`/`PermissionPolicy`、基线+模块贡献的确定性组装，以及 `checkPlayer`/`checkCommand`/`checkModule` 三类鉴权；拒绝给出稳定 `RTS-PERM-*` 原因与 `messageKey`，命令路径映射 `CommandResult(accepted=false, code="RTS-CORE-015")`。
- **不做什么**：不实现 `CommandBus` 幂等/参数校验/`confirmToken`/审批（P015/P130）；不做 `PlayerControl` 输入所有权与暂停（P019）；不读世界/任务/账本/存储、不写数据（不新增 C09 kind、不落盘权限）；不实现区域/名单/保护/危险规则（P047/P055/P086）；不发现/注册模块、不校验 owner 注册（P008）；不定义/导入 `api.ext.sec.*`（C08 归 P007/P132，当前未落盘）；不含团队/服务端角色、网络或服务端权限。
- **以什么形式**：`com.gtnhrts.rts.core.perm` 下不可变 record/枚举、接口、无状态实现与纯组装器；`PermissionService` 由 P014 在 `ServiceRegistry` 以 `PermissionService.class` 注册，调用方经 `RtsServices.require(PermissionService.class)` 取用；无静态可变状态、无时钟/随机/磁盘/线程。**做到什么程度**：默认拒绝、失败关闭；任一判定可由不可变策略快照与请求值确定性复算；拒绝不含 token/密钥/参数原文/异常文本；`RTS-CORE-015` 与 `RTS-PERM-*` 不混用、不新增 `api.core` 错误码。

## 2. 上下文与接缝（只读）

- 只读：`02` §6/§12/§14、`04` §3–§5、`05` §4/§5/§7、`09` ADR-15/17/19、C01 §3–§5、C07 §4 M4/M6、C08 §6、`06` §1/§2、P002、P007、P008、P009、`index/packages.csv` P025 行；不读旧代码/研究。
- **P015**：`CommandBus` 执行前以 `CommandCheck` 调 `checkCommand`（能力由 P015 命令注册表解析后传入）；拒绝时用 `PermissionOutcomes.commandDenied` 返回首个 `CommandResult`（`RTS-CORE-015`），不执行、不写任务/预留；P015 仍负责 `CommandId` 幂等、参数 `013`、审批/确认、超时与未确认。**P008/P014**：模块在 `onLoad` 经 `ctx.extensions().contribute(new Contribution<>(PermissionPoints.GRANT, moduleId, grant, priority))` 追加自身授权；`knownModules` 来自 P008 已发现/注册的 `ModuleId`；P014 在模块 `onLoad` 后、`onEnable` 前调 `PermissionPolicyAssembler.assemble(...)` 并以 `DefaultPermissionService` 注册。**若 P015 无执行前鉴权钩子或 P008/P014 无“onLoad 后、onEnable 前”收集时机，按 `04` §5.4 停工报 `NEED_SHARED_CHANGE`/`BLOCKED`，不改它们。**
- **P047/P086**：编辑/拆除授权调 `checkPlayer`/`checkModule`（或由命令路径走 `checkCommand`）；区域/名单/保护/危险排序归它们，本包只给判定与拒绝码，不读现场。**P130/P132**：`http.route`（仅 `ai`）、`ai.tool`、`secret.read`（仅自身命名空间）、`data.namespace`、`command.submit/control` 显式命令白名单由本包执行；审批绑定、密钥、限流、CORS 归 P130/P132；P132 落盘 `api.ext.sec.*` 后只做名称映射（**若要求本包直接消费该 API，落盘前 `BLOCKED`（缺 API），不自行定义同名类型**）。**P109/P115** 只读 `PermissionDecision`/`PermissionIssue` 的 `reasonCode`/`messageKey` 与固定字段，不读策略内部、不显示原始 actor/args。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/perm/{package-info,PermissionCodes,Capabilities,SubjectKind,PermissionSubject,CapabilityGrant,PlayerCheck,CommandCheck,ModuleCheck,PermissionDecision,PermissionPolicy,PermissionIssue,PermissionAssembly,PermissionBaseline,PermissionPoints,PermissionPolicyAssembler,PermissionService,DefaultPermissionService,PermissionOutcomes}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/core/perm/{PermissionMatrixTest,PermissionCommandAuthorizationTest,PermissionPolicyAssemblyTest,PermissionDenialResultTest}.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.perm.lang
```
- 只新增上列文件；语言片段仅 `rts.core.perm.*` 键，双语言同键、UTF-8 无 BOM。禁止修改：`build.gradle.kts`、`rtsApi/**`、`core/module/**`、`core/command/**`、`core/control/**`、`core/task/**`、`core/ledger/**`、`core/store/**`、旧源码/旧测试、`docs/r2` 其它文件、`VERSION`、CI。

## 4. 契约与类型（FQCN = `com.gtnhrts.rts.core.perm`）

引用不重定义：`api.core.{CommandId,CommandOrigin,CommandResult,RtsCommand}`、`api.module.{ModuleId,ExtensionPoint,Contribution,ExtensionRegistry}`、`api.data.ScopeId`。

| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `PermissionCodes` / `Capabilities` | `RTS-PERM-001`…`009`、`COMMAND_DENIED="RTS-CORE-015"`；能力 14 个：`command.submit`、`command.control`、`task.create`、`storage.read`、`storage.write`、`build.modify`、`module.service`、`module.command`、`task.kind`、`ui.page`、`ai.tool`、`http.route`、`secret.read`、`data.namespace`；`known`、`allowedForPlayer`、`allowedForModule`、`isAdminCommand`、`ownsNamespace`、`namespaceCovered` | 玩家能力=前 6 个；模块能力=全部 14 个；`http.route` 仅 `ai`；管理命令前缀=`perm.`/`module.`/`config.`/`data.`；命名空间所有前缀=`<id>`/`addons.<id>`/`modules.<id>`/`modules/<id>`/`rts.<id>`（按 `.`/`/` 段匹配） |
| `SubjectKind` / `PermissionSubject` | `PLAYER, MODULE`；`record(SubjectKind kind, UUID playerId, ModuleId moduleId, ScopeId scope)`；`player(UUID, ScopeId)`、`module(ModuleId)`、`ref()` | `PLAYER` 必有 `playerId+scope`、`moduleId=null`；`MODULE` 必有 `moduleId`、其余 null；`ref()`=`player:<uuid>`/`module:<id>`；无团队/服务端主体 |
| `CapabilityGrant` | `record(PermissionSubject subject, Set<String> capabilities, Set<String> namespaces, Set<String> commands)` | 不可变；能力非空且已定义；命名空间须模块自身所有（PLAYER 为空）；命令为精确名/`.*` 前缀/`*`（`*` 仅 PLAYER/`core`）；管理前缀不得入模块白名单；非法构造抛 `IllegalArgumentException`，组装器转 `008` |
| `PlayerCheck` / `CommandCheck` / `ModuleCheck` | `PlayerCheck(UUID playerId, ScopeId scope, String capability, CommandOrigin origin)`；`CommandCheck(CommandId id, CommandOrigin origin, String actor, String commandName, String capability)`；`ModuleCheck(ModuleId owner, String capability, String namespace/*空=无*/)` | 只读请求值；null/空非法抛 `IllegalArgumentException`；`CommandCheck` 不携带 token/args |
| `PermissionDecision` | `record(boolean allowed, String reasonCode, String messageKey, String capability, String subjectRef, long policyRevision)`；`denied()`、`commandCode()` | 允许：`reasonCode/messageKey/commandCode` 均 `""`；拒绝：`reasonCode=RTS-PERM-00x`、`messageKey=rts.core.perm.deny.<末三位>`、`commandCode()="RTS-CORE-015"`；`subjectRef` 仅 `player:<uuid>`/`module:<id>`/`origin:<origin>`（无法解析 actor 时不回显） |
| `PermissionPolicy` | `record(long revision, UUID localPlayerId, ScopeId scope, Set<ModuleId> knownModules, List<CapabilityGrant> grants, boolean testOriginAllowed)`；`grantOf(PermissionSubject)`、`isKnownModule(ModuleId)` | 不可变；每主体至多一条 grant，按 `subject.ref()` 升序；无运行时修改 |
| `PermissionIssue` / `PermissionAssembly` | `PermissionIssue(String code, String subjectRef, String capability, String messageKey, String detail)`；`PermissionAssembly(PermissionPolicy policy, List<PermissionIssue> issues)` | 组装期问题（`008`）；`detail` 为稳定短标记（`owner-mismatch`/`capability`/`namespace`/`duplicate`/`baseline`/`command`）；issues 按 `subjectRef`、`capability` 排序 |
| `PermissionPoints` / `PermissionPolicyAssembler` | `PermissionPoints.GRANT`（`ExtensionPoint<CapabilityGrant>`，id=`rts.perm.grant`）；`assemble(UUID localPlayerId, ScopeId scope, Set<ModuleId> knownModules, List<Contribution<CapabilityGrant>> declarations, boolean testOriginAllowed)` | 同步、单线程启动期；基线+贡献合并/校验/去重；同实例多次调用 `revision` 从 1 递增；`PLAYER`/`core` 基线不可覆盖；基线不合法抛 `IllegalStateException`（不产出空策略） |
| `PermissionService` / `DefaultPermissionService` / `PermissionOutcomes` | `checkPlayer`、`checkCommand`、`checkModule`、`snapshot()`；`PermissionOutcomes.commandDenied(CommandId, PermissionDecision, long revision)` | 无状态、线程安全（只读策略）；`snapshot()` 返回当前策略；`commandDenied` 产出 `CommandResult(accepted=false, code="RTS-CORE-015", messageKey=decision.messageKey(), data={deny,capability,subject,policyRevision}, revision)` |

## 5. 实现规格（状态/输入输出/错误/并发/幂等）

- **基线与组装**：`PermissionBaseline` 对 `knownModules` 生成：`PLAYER(localPlayerId,scope)` 授玩家能力集、`commands={"*"}`；`core` 授 `module.service/module.command/task.kind/command.submit/command.control/task.create`、`commands={"*"}`、命名空间 `core`；`ui` 授 `ui.page`；`automation` 授 `module.service/module.command/task.kind/storage.read/storage.write/build.modify`；`architect` 授 `module.service/module.command/task.kind/storage.read/build.modify/ui.page`；`exploration/seed/crops/bees/research/quest/devtools` 各授 `module.service/module.command/task.kind/storage.read/ui.page/data.namespace`、命名空间 `modules/<id>`/`rts.<id>`/`addons.<id>`；`ai` 授 `module.service/module.command/task.kind/ui.page/ai.tool/http.route/secret.read/data.namespace`、命名空间 `modules/ai`/`addons.ai`/`rts.ai`（`command.submit/control` 由 P130 以显式命令白名单贡献，未贡献则 AI 不能提交命令）。贡献按 `priority` 降序、`owner.value()`、`subject.ref()` 排序；`Contribution.owner` 须等于 `grant.subject().moduleId()` 且模块已注册；与基线或先到 grant 同主体不同内容→`008` 并保留先到者（同内容幂等忽略）；`http.route` 非 `ai`、`secret.read` 无命名空间、命名空间非自身、非核心用 `*`、管理前缀入模块白名单→`008`；非法声明只丢弃该条，不影响其它授权；`testOriginAllowed` 生产由 P014 传 `false`、纯测试传 `true`。
- **玩家检查**：① `origin` 非 `PLAYER_UI/HOTKEY/CHAT`（`TEST` 仅 `testOriginAllowed` 可作玩家来源）→`006`；② `playerId`/`scope` 不等于策略绑定→`007`；③ 能力不在玩家能力集→`003`；④ grant 缺失或不含能力→`001`；否则允许；不读 `PlayerControl`（输入所有权归 P019/P021）。**命令检查**：解析主体：`PLAYER_UI/HOTKEY/CHAT`→`actor` 须为标准 UUID 且等于绑定玩家（格式错 `002`、不等 `007`），subject=PLAYER；`MODULE`→`actor=module:<id>` 且 id 已注册（否则 `002`），subject=MODULE(id)；`AI_HTTP`→`actor∈{ai,http}`（否则 `002`），subject=MODULE(ai)，未注册→`002`；`RECOVERY`→`actor=="system"`（否则 `002`），subject=MODULE(core)；`TEST`→`testOriginAllowed=false` 则 `006`，否则 subject=MODULE(core)。再判：来源能力限制（`AI_HTTP` 仅 `command.submit/control`；`RECOVERY` 仅 `command.control` 且命令名以 `task.`/`recovery.` 开头；玩家仅玩家能力集；模块按能力目录）→`003`/`006`；管理命令且主体既非 PLAYER 又非 `core`→`009`（即使白名单含 `*`）；grant 缺失或能力不在 grant→`001`；命令名不在允许名单（`*`/精确/`前缀.*`）→`004`；否则允许；审批/`confirmToken` 不从本包请求读取、不代验；拒绝不执行任何动作。**模块检查**：① 未在 `knownModules`→`002`；② 能力未定义/不属模块能力集、非 `ai` 请求 `http.route`、`secret.read`/`data.namespace` 的 `namespace` 为空→`003`；③ `namespace` 非空且不属该模块所有→`005`；④ 无 grant、能力不在 grant、`namespace` 非空但未被 grant 命名空间覆盖→`001`；否则允许；`http.route` 的 `namespace` 仅审计归属；`secret.read` 仅作用于已覆盖的自身命名空间，不能读其它模块/核心密钥。
- **错误/输出**：`001` 无授权/能力未授予/命名空间未覆盖；`002` 未知主体（未注册模块、无法解析 actor/owner）；`003` 能力未声明（未定义、不属主体/来源能力集、非 ai 的 `http.route`、需命名空间而未给）；`004` 命令不在白名单；`005` 命名空间/资源不属该模块（越权触碰他人命名空间/密钥）；`006` 来源不允许该能力/命令（`TEST` 关闭、`RECOVERY` 建任务、非玩家来源冒充玩家等）；`007` 玩家/作用域不匹配；`008` 组装期非法声明（仅 `issues`，鉴权不返回）；`009` 管理/玩家专属命令被非玩家、非 `core` 主体调用。项目级错误（null、基线不合法）抛 `NPE`/`IllegalArgumentException`/`IllegalStateException`；鉴权不以异常代替拒绝。
- **并发/幂等**：策略不可变、组装后只读；`PermissionService` 可被任意线程并发调用（主线程命令、P027 后台校验、P047/P086 查询），无共享可变状态；`PermissionPolicyAssembler` 仅启动期单线程调用、`assemble` 同步，不等待/不建线程；同一请求+同一策略重复检查逐字段相等且无副作用；`snapshot()` 恒返回同一策略；无持久化，重启按基线+模块贡献确定性重建；contributions 顺序变化不改变同语义组装结果（排序后处理）。

## 6. 边界条件表（8 条）

| # | 输入/触发 | 期望结果 | 测试 |
|---:|---|---|---|
| 1 | 本地玩家 `PLAYER_UI` 执行 `task.create` 且 `checkPlayer` 同玩家/scope；actor 为别的 UUID；`checkPlayer` 传别的玩家/scope；模块来源冒充玩家 | 允许（`commandCode()=""`、`policyRevision=快照修订`）；其余分别 `007`/`007`/`002`/`006`，拒绝无副作用 | `PermissionMatrixTest` |
| 2 | 已注册 `exploration` 请求未授的 `build.modify`；未知模块请求任意能力 | `001`；`002`；未知模块不默认允许 | `PermissionMatrixTest` |
| 3 | `exploration` 请求 `http.route`；`ai` 请求 `http.route` | `003`（仅 ai 可持有）；`ai` 已授则允许 | `PermissionMatrixTest` |
| 4 | `exploration` 请求 `modules/ai`；请求自身 `modules/exploration/page` | `005` 拒绝；自身命名空间已覆盖→允许 | `PermissionMatrixTest` |
| 5 | `AI_HTTP` 执行不在白名单的命令、白名单 `task.*` 执行 `task.create`；`AI_HTTP`/非 core 模块调 `config.set`、`perm.revoke`、`module.disable`、`data.prune` | 前者 `004`、白名单内按 grant 允许；管理命令即使白名单含 `*` 也 `009`；`PLAYER_UI` 与 `core` 可执行管理命令 | `PermissionCommandAuthorizationTest` |
| 6 | `RECOVERY` 执行 `task.create`、`task.pause`；`TEST` 在 `testOriginAllowed=false/true` | 依次 `006`、允许（core `command.control`）、`006`/允许 | `PermissionCommandAuthorizationTest` |
| 7 | 非法贡献：非 ai 声明 `http.route`、声明他模块命名空间、非 core 用 `*`、含管理前缀、owner 与 subject 不符、重复主体；基线非法 | 逐条 `008` issue 并丢弃，其余生效；同内容幂等忽略；`PLAYER`/`core` 覆盖被拒；基线非法抛 `IllegalStateException` 不产策略 | `PermissionPolicyAssemblyTest` |
| 8 | 拒绝映射与脱敏：`commandDenied`；语言键 | `accepted=false`、`code="RTS-CORE-015"`；`data` 仅 `deny/capability/subject/policyRevision`，无 token/args/异常文本；`en_US`/`zh_CN` 同键 `deny.001–007/009`、`issue.008` | `PermissionDenialResultTest` |

## 7. 施工步骤

1. 读 C01/C07/C08、P002/P007/P008/P009 与 P047/P086/P130/P132 行；确认 `CommandResult`/`CommandOrigin`/`ModuleId`/`ExtensionPoint`/`Contribution`/`ScopeId` 落盘签名，不改 API/契约。
2. 写 `core.perm`：`PermissionCodes`→`Capabilities`（白名单/命名空间/管理前缀）→`SubjectKind`/`PermissionSubject`/`CapabilityGrant`→`PlayerCheck`/`CommandCheck`/`ModuleCheck`/`PermissionDecision`→`PermissionPolicy`/`PermissionBaseline`/`PermissionPoints`/`PermissionIssue`/`PermissionAssembly`/`PermissionPolicyAssembler`→`PermissionService`/`DefaultPermissionService`/`PermissionOutcomes`；写 `core.perm.lang` 双语言键 `deny.001–007/009`、`issue.008`。
3. 写 4 个测试类覆盖 §6（固定 UUID/`ModuleId`/`ScopeId` 与手写 `Contribution` 列表，不依赖时钟/随机/磁盘；断言拒绝无副作用、重复检查相等、入参未改）；跑 §8 命令与静态检查；记录输出提交 PR；发现 P008/P014/P015 接缝缺失按 §2 报 `NEED_SHARED_CHANGE`/`BLOCKED`，`api.ext.sec.*` 缺口报 `CONTRACT-GAP`，不自行补 API。

## 8. 验证命令（可复制）
```powershell
.\gradlew.bat compileRtsCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.perm.*" --console=plain
Select-String -Path (Get-ChildItem src\rtsCore\java\com\gtnhrts\rts\core\perm -Filter *.java -Recurse) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|com\.gtnhrts\.forge|core\.command|core\.module|core\.store"
```
期望：前两条 `BUILD SUCCESSFUL`；4 个测试类全通过、0 failed；最后一条无匹配（不 import 旧代码/命令/模块/存储实现）。若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。本包不跑 `r2Test`/实机（纯核心，无 MC 运行面）。

## 9. GitHub 交付

- 分支 `pkg/P025-permissions`（从含 P007/P008/P009 的最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-perm): add capability catalog, grants and policy assembly`、`test(r2-perm): cover player, command and module authorization`；不合并、不 force push。PR 标题 `[P025] 权限与能力鉴权`；标签 `r2` `wave-1` `priority-p1` `module-core`；里程碑 `R2 W1`；正文按 `04` §5.2：写集、能力目录与基线授权表、三类检查与拒绝码、与 P015/P008/P014/P047/P086/P130/P132 的接缝、`api.ext.sec.*` 缺口与 BLOCKED 条件、语言键、测试输出、未实机、偏离/未解决项。
## 10. 红线与回执

- 红线：只写 §3；不改 `api.core`/`api.ext`/`api.module`/错误码表；不定义 `ModulePermission`/`ModuleGrant` 或 `api.ext.sec.*`；不持久化权限、不新增 DataStore kind、不写文件/日志/诊断事件；不验 `confirmToken`/审批、不做输入所有权或区域/名单规则、不做团队/服务端/网络鉴权；不加默认允许、管理员绕过或“记住拒绝”缓存；拒绝不带 token/args/异常文本/原始 actor；语言只写自己的片段。回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`（P015 无钩子、P008/P014 无收集时机、或被要求直接消费未落盘 `api.ext.sec.*` 时 `BLOCKED` + `NEED_SHARED_CHANGE`/`CONTRACT-GAP`）；实际新增文件；命令与通过数；实机未做（纯核心）；偏离/未解决；给后继：P015 调 `checkCommand`+`PermissionOutcomes.commandDenied`，P008/P014 收集 `rts.perm.grant` 并按 `PermissionPolicyAssembler` 组装注册 `PermissionService.class`，P047/P086 调 `checkPlayer`/`checkModule`，P130 以显式命令白名单贡献 `ai` 的 `command.submit/control`，P132 仅映射 `api.ext.sec.*`。
