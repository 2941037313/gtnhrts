# P007 · API 界面、诊断、模块与扩展点 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `58596be`**（包分支 `38c59be`/`bab11d1`；2026-12-24 17:49 总控合入，17:50 在含 P007 的整树独立 ASCII 镜像复核 `r2Check --no-daemon` → `BUILD SUCCESSFUL in 1m 36s`：**92 PASSED / 0 FAILED**，纯测试91 + r2Test1；编译输出 P007 五包 `ui=18, diag=7, module=9, config=8, ext=4` 共 46 个 `.class`，与豆沙自验一致）
- 分支 / worktree：`pkg/P007-api-ui-diag-module` @ `.agents/worktrees/P007-api-ui`（从 `rewrite-v2` @ `1f90776` 拉出，P006 已合入）
- 执行者：豆沙（dsh-2）
- 源码提交：`38c59be feat(r2-api): freeze UI, diagnostics, module, config and extension contracts`（原私有提交 `4073d16` rebase 到 `1f90776`；内容树不变）
- 最后更新：2026-12-24 17:46（Asia/Hong_Kong）
- 前置：P001–P006、P012、P019 均已合入基线；本包实际只引用 `api.core.CommandOrigin`（P002）、`api.nav.InputOwner`（P003）与本包内类型。未改任何既有文件/构建/契约/旧代码。

## 实际写集（仅新增 46 文件）

| 包 | 文件数 | 类型构成 |
|---|---:|---|
| `src/rtsApi/java/com/gtnhrts/rts/api/ui/` | 18 | 17 类型：11 record（`UiSnapshot`、`SessionView`、`PageId`、`UiCommand`、`UiResult`、`UiInputEvent`、`UiInputReply`、`Overlay`、`Rect`、`ThemeTokens`、`SearchItem`）+ 2 enum（`UiInputKind`、`OverlayKind`）+ 4 interface（`UiState`、`UiBackend`、`UiHost`、`MapProjection`）+ `package-info` |
| `src/rtsApi/java/com/gtnhrts/rts/api/diag/` | 7 | 6 类型：4 record（`DiagnosticView`、`DiagnosticField`、`DiagnosticAction`、`DiagnosticEvent`）+ 1 enum（`Severity`）+ 1 interface（`DiagnosticSink`）+ `package-info` |
| `src/rtsApi/java/com/gtnhrts/rts/api/module/` | 9 | 8 类型：2 record（`ModuleDescriptor`、`ModuleId`）+ 2 enum（`ModuleSide` 仅 `CLIENT`、`ModuleState`）+ 3 interface（`RtsModule`、`RtsContext`、`ServiceRegistry`）+ 1 注解（`RtsModuleType`）+ `package-info` |
| `src/rtsApi/java/com/gtnhrts/rts/api/config/` | 8 | 7 类型：3 record（`ConfigOption`、`ConfigSnapshot`、`ConfigUpdate`）+ 2 enum（`ConfigScope`、`ConfigType`）+ 2 interface（`ConfigSchema`、`ConfigService`）+ `package-info` |
| `src/rtsApi/java/com/gtnhrts/rts/api/ext/` | 4 | 3 类型：1 record（`Contribution<T>`）+ 2 interface（`ExtensionPoint<T>`、`ExtensionRegistry`）+ `package-info` |
| **合计** | **46** | **41 类型（21 record + 7 enum + 12 interface + 1 annotation）+ 5 `package-info`** |

- 未定义 `api.ui.InputOwner`、`api.machine.TriState`、`api.ext.ai.*`/`api.ext.sec.*`、团队/服务端/网络类型；未新增测试、资源、配置键、错误码或构建改动。
- `RtsModuleType` 为 `@Retention(RUNTIME) @Target(TYPE)` 注解，成员 `id/version/required=false/defaultEnabled=false/requires={}/optionalMods={}` 与 C07 一致；`RtsModule` 是接口，`onEnable/onDisable/onUnload` 为默认空钩子，`onLoad` 必实现。
- `UiInputReply.owner` 使用 `com.gtnhrts.rts.api.nav.InputOwner`；`UiCommand.origin` 使用 `api.core.CommandOrigin`。`UiState`/`UiHost`/`UiBackend` 不引用任何业务服务/世界/MC 类型。

## C07 与 P007 草图的冲突及取舍

本包 §2 明言“类型/FQCN 以 C07 为准”，C07 §9 也冻结字段/枚举名。以下按更高优先级的 C07 §3 落盘并向总控报备：

1. `ConfigScope` 取 C07 的 **`GLOBAL, PLAYER, WORLD`** 三值；P007 §4 草图写 `{GLOBAL, WORLD}` 漏 `PLAYER`。
2. `ConfigOption.type` 取 C07 的 **`ConfigType`**；P007 §4 草图写 `String type`，但同节又冻结 `ConfigType`。
3. P007 §1/§4 的“api.ui 17 类型”为实际值；§4 注释“18 类型”、包说明前文某些计数及 P007 文件名索引为文档笔误，不用来增造类型。

## 结构校验与可承载边界

- 未标可空的引用字段/集合字段全部 `Objects.requireNonNull`；集合用 `List.copyOf`/`Set.copyOf`/`Map.copyOf` 做防御拷贝并拒绝 null 元素；可空字段按契约保留：`UiCommand.confirmToken`、`UiResult.code/messageKey/nextRevision/data`、`DiagnosticAction.target`、`DiagnosticView.taskId/exportRef`、`DiagnosticEvent.operationId/exceptionClass/stackRef`、`ConfigOption.min/max`、`ConfigUpdate.code/messageKey`。
- `SessionView.sessionGeneration>=0`；`PageId.value` 非空；`UiCommand.requestId/type` 非空；`SearchItem` 要求 `kind∈{item,fluid,recipe,machine,page,blueprint}` 且 `names` 非空；`Overlay.id` 非空，`passThrough=true` 只允许 `kind=HUD && modal=false && passThrough=true` 的非交互 HUD；`DiagnosticView/Event.fields、actions` 不可变；`ConfigSnapshot/ConfigUpdate.revision>=0`。
- `ModuleId.value` 非空白；`ModuleDescriptor.version` 非空白；`required=true` 仅允许 `id="core"`；`0<=minApi<=maxApi`；`requires` 不含自身；`optionalMods` 非空项且不含自身 id。
- `ConfigOption.key` 校验点分标识符且每段首字母小写（允许 `apiEnabled` 这类 camelCase，兼容 C08 真实键），必须以 `rts.<owner>.` 开头；`scopes` 非空不可变；`type` 非空且 `secret == (type==SECRET)`；`defaultValue/owner/labelKey` 非空。`Object` 默认值/上下界的深层类型、范围与 ENUM 选项等语义校验留给 P008 配置服务并出 `RTS-MOD-006`（API 不靠构造异常替代配置诊断）。
- 布局非法值（如负宽高）、主题 token 白名单、配置值类型/越界、模块依赖环/重复 id、扩展 owner/冲突、输入优先级等属于实现/注册表行为，由 P104–P116/P008/P010/P015 等落实现并出冻结码；本包只冻结数据结构与不变量。

## 验证证据（无头）

- 源码提交内容（原 `4073d16`，现 `38c59be`，树一致）经 `git archive` 物化到私有 ASCII 快照 `C:\Users\jiran\AppData\Local\Temp\dsh-AcnzbZ\wt-p007-final`；toolchain/JDK：Gradle daemon JDK25，编译 Azul JDK17；`GRADLE_USER_HOME` 为物理 ASCII 副本。未改共享 worktree、未打正式包/安装 JAR、未改 `VERSION`。
- `.\gradlew.bat r2Check --console=plain` → **BUILD SUCCESSFUL in 1m 48s**，31 actionable tasks: 31 executed；**92 PASSED / 0 FAILED**（`rtsPureTest` 91：既有 P005 38 + P012 runtime31 + P019 control21 + Scaffold 1；`r2Test` 1：ScaffoldMcTest）。与合入基线一致，无回归。
- `compileRtsApiJava` 成功；新增 5 包编译输出 `ui=18, diag=7, module=9, config=8, ext=4` 个 `.class`（共 46，含 5 个 `package-info.class`）。
- 独立值对象探针：JDK17 `javac --release 17 -encoding UTF-8 -Xlint`（临时 `P007Probe.java`，不提交）编译通过；运行输出 **`P007_PROBE_OK checks=38`**。覆盖枚举顺序/仅 CLIENT、注解 RUNTIME 与默认值、ModuleDescriptor core/依赖/API 范围拒绝、ConfigScope 含 PLAYER、ConfigOption camelCase key/SECRET/owner prefix/scopes 空拒绝、ConfigSnapshot/Command/Overlay data/DiagnosticEvent/Search names 防御拷贝不可变、Overlay passThrough 约束、可空字段、SearchItem kind、InputOwner 来自 api.nav、Contribution/ConfigOption null 拒绝。
- 静态检查：46 文件均 UTF-8 无 BOM；import 仅 `java.*` 与 `com.gtnhrts.rts.api.{core.CommandOrigin,nav.InputOwner}` 及本包/相互可见的 API 类型；无 MC/Forge/LWJGL/Gson/旧 `com.gtnhrts`/IO/线程/日志。
- 实机：**未做**（纯 API，无运行面；P007 §8/§10 明确本包不新增测试，语义实现测试归 P008/P010/P104–P116）。

## 回执

```text
P007 完成回执
- 结论：DONE_WITH_CAVEAT（实现/编译/自验完成；按 C07 覆盖两处 P007 草图笔误；待总控复核合入）
- 写集：新增 src/rtsApi/java/com/gtnhrts/rts/api/{ui,diag,module,config,ext}/ 共 46 文件（41 类型 + 5 package-info）；无越界源码
- 测试：r2Check BUILD SUCCESSFUL 1m48s，92 PASSED/0 FAILED（rtsPureTest 91 + r2Test 1）；编译输出 46 class；临时值对象探针 38 项通过；本包不写测试
- 实机：未做
- 偏离：① ConfigScope 取 GLOBAL/PLAYER/WORLD（C07，草图为2值）；② ConfigOption.type 取 ConfigType（C07，草图为String）；③ 结构校验见上（key 允许 camelCase，类型/范围语义留 P008）。（①②已报总控，按“C07为准”裁决）
- 未解决：等待总控复核/合入及远端推送；无契约阻塞
- 给后继接口：UiState/UiSnapshot/UiBackend/UiHost/UiCommand/UiResult/UiInputEvent/UiInputReply/Overlay/ThemeTokens/SearchItem/MapProjection；DiagnosticView/Field/Action/Event/Sink/Severity；RtsModule/RtsModuleType/ModuleDescriptor/ModuleId/ModuleState/ModuleSide/RtsContext/ServiceRegistry；ConfigOption/ConfigSchema/ConfigService/ConfigSnapshot/ConfigUpdate/ConfigScope/ConfigType；ExtensionPoint/Contribution/ExtensionRegistry
```

> 总控收尾（2026-12-24 17:50）：P007 按 C07 终稿覆盖 §4 陈旧草图的裁决成立——`ConfigScope={GLOBAL,PLAYER,WORLD}`、`ConfigOption.type=ConfigType`，以 C07 §3 为准（已核对 C07 L44–45）。P007 自验与总控集成复核 92/92 通过、0 失败，新增 46 类输出与手交清单一致；已随 `rewrite-v2` 快进推送 `origin`。
