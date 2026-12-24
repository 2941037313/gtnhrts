# P025 · 权限与能力鉴权 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `c2adc39`**（包分支 `28cedd8`/`d6749a5`/`e0dc5e2`；2026-12-24 19:45 总控复核合入；独立 ASCII 镜像 `r2Check --no-daemon` BUILD SUCCESSFUL 1m39s，**237 PASSED / 0 FAILED** = 纯测试236（含 P025新增32 + 既有P010后204）+ r2Test1；58个纯测试XML套件 failures/errors/skipped 全0，与桃酥分支自验231/0（其基线未含P010的5测试）一致无回归）

> **总控对“装配扩展口径”的裁决（2026-12-24 19:45）**：采纳桃酥实现口径——PLAYER 与 core 基线绝对不可覆盖；其他**已注册/内置模块**允许一条与自身基线做集合扩展（并集）的 `CapabilityGrant` 贡献，用于让 P130 以显式命令白名单（command.submit/control）增强 ai，并在同主体第二条不同内容贡献时记 `008 duplicate` 保留先到；同内容重复幂等。这同时满足“P130 显式白名单贡献”和“同主体不同内容→008”两条要求，不授权扩展他人基线。非法 grant 直接在 `CapabilityGrant` 构造器拒绝属 §4 规定，防御层再校验；`PermissionOutcomes.commandDenied` 仅 4 白名单 data 键，不泄露原始 actor/token/args。其余 caveat 为内部 helper 签名与未覆盖范围披露，非阻断。已随 `rewrite-v2` 推送远端。
- 分支 / worktree：`pkg/P025-permissions` @ `.agents/worktrees/P025-permissions`（独立 worktree）
- 基线：`rewrite-v2` @ `2cdc6d4`（含 P001–P009、P011、P012、P019、P026、P027、P105）
- 执行者：桃酥（dsh-4）
- 最后更新：2026-12-24 19:42（Asia/Hong_Kong）
- 前置：P007（`api.core`/`api.module`/`api.ext`/`api.data`）、P008、P009 均已合入。未改共享源码/构建/API/契约/旧测试。
- 实际写集：19 个 `core.perm` 源文件 + 4 个纯测试类 + 2 个语言片段 + 进度交接文档；无越界文件。

## 交付内容

- `core.perm` 19 文件：`package-info`、`PermissionCodes`、`Capabilities`、`SubjectKind`、`PermissionSubject`、`CapabilityGrant`、`PlayerCheck`、`CommandCheck`、`ModuleCheck`、`PermissionDecision`、`PermissionPolicy`、`PermissionIssue`、`PermissionAssembly`、`PermissionBaseline`、`PermissionPoints`、`PermissionPolicyAssembler`、`PermissionService`、`DefaultPermissionService`、`PermissionOutcomes`。
- **能力目录/基线**：14 个稳定能力名；玩家可授前 6 个，模块目录全部 14 个；`http.route` 仅 `ai` 可持有；管理前缀 `perm./module./config./data.`；命名空间段边界匹配 `<id>`/`addons.<id>`/`modules.<id>`/`modules/<id>`/`rts.<id>`。基线 PLAYER+core+ui+automation+architect+ai+7 个玩法模块，能力/命名空间/命令与前缀完全按 P025 §5。
- **授权值**：`CapabilityGrant` 不可变构造校验（能力非空且已定义、命名空间自身所有且 PLAYER 为空、命令精确/`前缀.*`/`*`、`*` 仅 PLAYER/core、模块白名单禁管理前缀、`http.route` 仅 ai）；`PermissionPolicy` 每主体至多一条 grant、按 `subject.ref()` 升序；`PermissionIssue/Assembly` 保序不可变并按 `(subjectRef, capability)` 排序。
- **组装器**：`PermissionPolicyAssembler` 同步方法、同实例 `revision` 从 1 递增；贡献按 `priority` 降序、`owner.value()`、`subject.ref()` 稳定排序；PLAYER/core 基线不可覆盖；`PermissionPoints.GRANT` id=`rts.perm.grant`、type=`CapabilityGrant.class`。**实现口径**：非 PLAYER/core 的已注册模块可用一条贡献扩展自身基线（取能力/命名空间/命令并集，P130 的 `ai` 显式 `command.submit/control` 白名单由此生效）；同主体第二条不同内容贡献→`008 duplicate` 保留先到；已包含内容重复声明幂等忽略。
- **鉴权**：`DefaultPermissionService` 无状态只读，覆盖玩家来源/绑定/能力/授权，命令来源解析（PLAYER_UI/HOTKEY/CHAT 标准 UUID；MODULE `module:<id>` 已注册；AI_HTTP `ai/http`；RECOVERY `system` 仅 control 且 `task.`/`recovery.`；TEST 仅策略开关）、`AI_HTTP` 仅 `command.submit/control`、管理命令非 PLAYER/core→`009`、grant 能力→`001`、命令白名单→`004`；模块未知→`002`、能力/上下文→`003`、命名空间越界→`005`、未覆盖/未授→`001`。拒绝不抛异常、不读 PlayerControl/存储/世界。
- **输出**：`PermissionDecision` 允许时 code/messageKey/commandCode 皆空串；拒绝仅 `RTS-PERM-00x` + `rts.core.perm.deny.00x` + `RTS-CORE-015` + 脱敏 `subjectRef`；`PermissionOutcomes.commandDenied` 产出 `CommandResult(accepted=false, code=RTS-CORE-015, messageKey=decision.messageKey(), data={deny,capability,subject,policyRevision}, revision=入参)`，仅 4 个键，无 token/args/原始 actor/异常文本。
- **语言**：`en_US/core.perm.lang` 与 `zh_CN/core.perm.lang` 各 9 个同键：`rts.core.perm.deny.001–007`、`deny.009`、`issue.008`；UTF-8 无 BOM、LF，全部通过 P011 的键正则。

## 验证证据（无头）

> 全部在 TEMP 纯 ASCII 镜像 `gtnhrts-r2-p025`（项目源码快照 + 真实 ASCII `GRADLE_USER_HOME`；daemon JDK25，编译/测试工具链 Azul JDK17）执行，提交回到独立 worktree。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 核心编译 | `gradlew.bat compileRtsCoreJava --console=plain` | `> Task :compileRtsCoreJava`；`BUILD SUCCESSFUL in 34s` |
| P025 合约测试 | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.perm.*" --console=plain` | `BUILD SUCCESSFUL in 21s`；**32/32 PASSED，0 failed/error/skipped**：`PermissionMatrixTest` 8、`PermissionCommandAuthorizationTest` 7、`PermissionPolicyAssemblyTest` 11、`PermissionDenialResultTest` 6 |
| 整树门禁 | `gradlew.bat r2Check --console=plain` | `BUILD SUCCESSFUL in 2m 7s`；`rtsPureTest` **53 classes / 231 tests / 0 failures / 0 errors / 0 skipped**（基线 199 + P025 32）；`r2Test` **1/1**；`compileJava`/`compileTestJava` 通过 |
| 静态边界 | 扫描 19 个生产文件 import 与源码 | 仅 `java.util.*` + 允许的 `com.gtnhrts.rts.api.{core,data,ext,module}.*` 值类型/接口；无 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts.*`、无 `core.command/core.module/core.store` 实现 import、无线程/磁盘/日志/静态可变状态 |
| 语言片段 | 逐行解析校验 2 个 `.lang` | en/zh 各 9 键、键集合一致、全部符合 `^rts\.[a-z][a-z0-9-]*\.[a-z][a-z0-9_]*(\.[A-Za-z0-9_]+)+$`、无重复/空值、源码与语言无 BOM |
| 实机 | — | **未实机**（纯核心权限值/判定，无 MC 运行面；不打包/安装/改版本） |

## 偏离、取舍与已知限制

1. **装配扩展口径（须总控确认）**：P025 §5 同时要求“ai 的 command.submit/control 由 P130 以显式命令白名单贡献”与“同主体不同内容→008”。若所有已存在基线主体都禁止扩展，则 P130 无法为 ai 增加命令白名单。本实现采用：PLAYER/core 绝对不可覆盖；其他已注册内置模块允许**一条**贡献与自身基线做集合并集扩展（同内容幂等），该主体第二条不同内容贡献判 `duplicate` 丢弃；未注册/owner 与 subject 不符判 `owner-mismatch`；含 `secret.read` 但贡献自身 namespaces 为空判 `namespace`。若总控认为非 core 基线也不得扩展，需改契约并重新指派 P130 接缝。
2. **非法 grant 的落点**：按 §4 “非法构造抛 IllegalArgumentException”，`CapabilityGrant` 直接拒绝空/未知/越权能力、非自身命名空间、非 core 的 `*`、模块管理前缀、非 ai 的 `http.route`；因此这些输入在进入 `assemble` 前即被构造器拒绝，组装器 `semanticIssue` 的对应再校验为防御层；装配期产生 `008` 的是可构造的语义冲突（owner/unknown、基线保护、重复主体、secret.read 无命名空间等）。未放宽构造器以制造 issues。
3. **assemble 返回 `PermissionAssembly`**（含不可变 policy + issues），非裸 `PermissionPolicy`；`DefaultPermissionService` 构造入参为 `PermissionPolicy`。`PermissionBaseline.grants(UUID,ScopeId,Set<ModuleId>)`、`PermissionPolicyAssembler.assemble(UUID,ScopeId,Set<ModuleId>,List<Contribution<CapabilityGrant>>,boolean)` 为公开签名；下游 P014 取 `assembly.policy()` 注册 `DefaultPermissionService`，P015 取 `checkCommand`+`PermissionOutcomes.commandDenied`。
4. **拒绝来源能力码**：AI_HTTP 请求非 `command.submit/control` 能力时按“来源不允许该能力/命令”返回 `006`（RECOVERY 仅 control 且名字前缀亦 `006`；玩家/模块请求目录外能力`003`）；`PermissionDecision` 仅允许服务产生的拒绝码 `001–007/009`，`008` 只作为 `PermissionIssue` 表达。
5. 未实现审批/confirmToken/幂等命令日志/输入所有权/区域规则/持久化/团队服务端；`api.ext.sec.*` 未引用由 P132/P150 后续映射。

## 回执

```text
P025 完成回执（桃酥）
- 结论：DONE_WITH_CAVEAT（实现/测试/自验全绿；扩展口径与非法构造落点见上，待总控确认合入）
- 写集：19 个 core/perm 生产源 + 4 个 rtsPureTest 测试类 + en_US/zh_CN core.perm.lang + 进度交接文档
- 测试：compileRtsCoreJava BUILD SUCCESSFUL；rtsPureTest --tests core.perm.* 32/32；整树 r2Check BUILD SUCCESSFUL（纯测试 231/231 + r2Test 1/1），0 failed/error/skipped
- 实机：未做（纯核心，无运行面）
- 偏离：见上 1–4（核心是允许非保护模块的一次基线扩展以承接 P130；其余为 helper 签名/防御层说明）
- 未解决：总控对扩展口径确认；未实机；远端推送由总控完成
- 给后继：P015 调 PermissionService.checkCommand + PermissionOutcomes.commandDenied；P014 在模块 onLoad 后收集 PermissionPoints.GRANT 贡献并用 PermissionPolicyAssembler 产 policy 注册 DefaultPermissionService；P047/P086 调 checkPlayer/checkModule；P130 以显式命令白名单贡献 ai（单条、仅自命名空间）；P132 仅做 api.ext.sec.* 名称映射
```
