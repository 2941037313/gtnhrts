# P016 · 架构守卫、纯测试与 CI 基线

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P016 · 架构守卫、纯测试与 CI 基线 |
| 模块 / 源集 | `quality`：`rtsPureTest`（ArchUnit 仅此 classpath）+ `main` CI；不改 source set/任务/工具链版本 |
| 重要度 / 波次 / 并行组 / 顺序 | P0 / W0 / W0-I / 顺序 16；前置 P001（源集/测试任务）、P013（测试夹具）、P014（启动与旧入口切换）；契约依据 C10 §1/§2/§5–§8、C07 §4 U1/U2/U11/U12 |
| 写集 | 新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/arch/**`；修改 `.github/workflows/ci.yml`；修改 `build.gradle.kts` 仅 `rtsPureTestImplementation` 增 `com.tngtech.archunit:archunit-junit5:1.3.0` 一行；无其它 |
| 完成后状态 | PR 上 CI 执行 `rtsPureTest`（ArchUnit + 源码静态守卫）、`r2Test`、`test build`、JAR/manifest/`mcmod.info`/`VERSION` 与文件 diff 检查；任一边界违规或暂停/放宽规则变红；本地可复跑全部 arch 测试与 JAR/静态命令；ArchUnit 传递的 junit/slf4j 仅在纯测试 classpath、不进生产/JAR |
| 契约引用 | C10 §1/§2/§5–§8、C07 §4 U1/U2/U11/U12、`04` §3/§5、`09` ADR-03/17、`02` §2/§14、P001/P007/P011/P012/P013/P014 |

## 1. 四层边界

- **做什么**：在 `rtsPureTest` 建立 ArchUnit 基线（A1–A6、UI 边界）；用纯测试内的源码守卫落地 C10 §5 的静态检查（非 main 的 Forge 注解/事件、R2 旧 `com.gtnhrts.*` import、Gson 新 API、纯模块 MC import、包前缀/路径、`@Mod` 唯一性、`System.out`、中心清单/配置文件、语言片段）；重写 `.github/workflows/ci.yml` 为 R2 门禁（纯测→无头→构建→静态/JAR/diff→工件），并只在 `build.gradle.kts` 增 ArchUnit 1.3.0 依赖。
- **不做什么**：不实现 P002–P015 的业务/模块/启动/测试夹具，不替其它包修越界；不改 source set、包前缀、任务名、依赖版本、Gradle/RFG/GTNHGradle/JDK/Gson/JUnit；不新增脚本/工具/依赖（ArchUnit 是唯一新增）；不改旧测试断言、旧源码、旧语言、旧 Mixin 配置、`mixins.gtnhrts.json`；不做发布/打包/`VERSION`/`package.ps1`（P148）；不把 `r2Bench` 或墙钟性能设为全 PR 门禁（P142）；不做实机验证；不预埋团队/服务端检查对象（D01–D07 不存在、不建类型/协议/清单）。
- **以什么形式 / 做到什么程度**：`test/arch/**` 下 JUnit 5 纯测试：ArchUnit 1.3.0 从 `rtsPureTest` classpath 导入六个纯模块字节码，静态守卫用 JDK `Path`/正则读 `src/`、`build/libs`（仅 CI 用 shell 读 JAR）；CI 为 GitHub Actions `ubuntu-latest`，原有 CJK 字体步骤保留。达到：`rtsPureTest` 与 `r2Check` 全绿且 6 个 arch 测试类被实际执行（非空、非跳过）；对 §6 每类违规给出失败证据（临时注入后还原，不提交）；CI 在 PR 上跑通并产出 JAR/测试报告工件；本地命令可复核。

## 2. 上下文与接缝（只读）

- 只读：C10 全文（最高优先）、`04` §2–§5、`02` §2/§14、`09` ADR-02/03/04/17、C07 §4 U1/U2/U11/U12、`05` §6、P001 的 source set/classpath/`jar`/`rtsPureTest`/`r2Test`/`r2Check` 事实、P013 夹具、P014 启动与旧入口切换、`index/packages.csv` 的 P016 行；不读旧测试/旧源码实现。
- **P001**：`rtsPureTest` 的 classpath 只有六个纯模块输出 + JUnit + Gson，无 MC；`r2Test` 过滤 `com.gtnhrts.rts.*`；`jar` 合并全部模块输出并动态收集 `mixins.gtnhrts.rts.*.json`。本包不改这些配置，只加 ArchUnit 依赖并在 CI 验证其行为。
- **P007/P011/P013/P014**：C07 的 UI/模块/诊断边界与语言片段规则作 ArchUnit/源码守卫依据；P011 定义 `rtslang/<module>.lang` 格式与 `TextResolver`；P013 提供确定性夹具（本包不依赖具体夹具类）；P014 使旧 `ClientProxy`/旧俯视不运行、`GtnhRtsMod` 为唯一 R2 入口。若 P001/P014 实际类名/路径与既落盘说明不符，按 `BLOCKED`/`CONFLICT(P016, Pxxx)` 停报，不猜路径放行。
- **CI 运行面**：工作流本身无法在纯测试内验证；本包用“本地等价命令 + 临时违规负测 + PR 的 Actions 运行记录”取证，不把未跑的 CI 写成已通过。CI 中 JAR 路径由 `build/libs/gtnhrts-*.jar` 解析，不写死版本号。

## 3. 精确写集

```text
src/rtsPureTest/java/com/gtnhrts/rts/test/arch/
  ArchTestSupport.java  PureModuleArchTest.java  UiBoundaryArchTest.java
  ForgeShellSourceTest.java  SourceRulesTest.java  LanguageFragmentTest.java
.github/workflows/ci.yml                          （修改：整体替换为 R2 门禁）
build.gradle.kts                                  （修改：仅 rtsPureTestImplementation 增 ArchUnit 1.3.0 一行）
```

- `ArchTestSupport` 提供 `projectRoot()`（`Path.of("").toAbsolutePath()`，找不到 `src/` 即失败，不静默跳过）、`javaFiles(root)`、`stripComments`、正则断言辅助；测试只读仓库文件，不写文件、不联网、不起线程。
- 禁止修改：`rtsApi/**`、`rtsCore/**`、`rtsAutoCore/**`、`rtsArchCore/**`、`rtsUiCore/**`、`rtsUiKit/**`、`rtsAutomation/**`、`rtsArchitect/**`、`rtsUi/**`、`rtsAddons/**`、`src/rtsBench/**`、`src/main/**`、`src/test/**`、`src/minecraftTest/**`、`src/main/resources/**`、`dependencies.gradle`、`gradle.properties`、`gradle/**`、`settings.gradle.kts`、`addon.gradle`、`repositories.gradle`、`package.ps1`、`VERSION`、`release.yml`、`docs/r2/**` 其它文件。

## 4. 契约与规则（C10 §5 落地）

- **A1 纯模块禁依赖**：六个纯模块（`api`/`core`/`autocore`/`archcore`/`ui.core`/`ui.kit`）不得依赖 `net.minecraft..`、`net.minecraftforge..`、`cpw.mods..`、`org.lwjgl..`、`gregtech..`、`appeng..`、`com.gtnewhorizons..`、`com.falsepattern..`、`com.gtnhrts.forge..`、`com.gtnhrts.rts.test..`、`com.gtnhrts.rts.bench..` 及旧 `com.gtnhrts.<非rts>..`；纯模块源码同时由源码守卫查 MC/Forge/旧代码 import。
- **A2–A4 闭包与 A5/A6**：`rtsApi..` 只依赖 JDK 与自身；`rtsCore..` 只依赖 `rtsApi..`、自身、JDK、Gson；`rtsAutoCore..`/`rtsArchCore..`/`rtsUiCore..` 只依赖 `rtsApi..`、`rtsCore..`、自身、JDK、Gson；`rtsUiKit..` 再加 `rtsUiCore..`；禁止反向/跨链（如 core→uiKit）、未列外部库/日志库及 `com.gtnhrts.rts.test..`/`com.gtnhrts.rts.bench..`。对导入纯模块类执行 `slices().matching("com.gtnhrts.rts.(*)..").should().beFreeOfCycles()`（`ui` 切片含 `ui.core`/`ui.kit`，反向由 A4 单拦）；`allowEmptyShould(true)` 仅用于尚未产生编译类的包（`api`/`core` 必须非空）；`Class.forName("net.minecraft.item.ItemStack")` 须抛 `ClassNotFoundException`。
- **UI 边界（C07 U1/U12）**：`com.gtnhrts.rts.ui..`（含 `ui.core`/`ui.kit`）不得依赖 `core.task..`/`core.action..`/`core.ledger..`/`core.store..`/`core.sched..`/`automation..`/`architect..`/`addons..`/旧代码，且不得依赖 `TaskService`、`StorageService`、`StorageProvider`、`WorldQuery`、`InteractionPort`、`ReservationLedger`、`TaskContext`、`InstructionHandler`；`rtsUi` 宿主可依赖 MC/Forge 渲染类。UI 包未落地时 `allowEmptyShould(true)`，首次出现 `ui..` 类即生效，不设排除清单。
- **源码静态门（`rtsPureTest` 内 JUnit，读 `src/`）**：① 非 `main` 的 `src/rts*/java`（含纯测试/基准）无 `@Mod`/`@SubscribeEvent`/`@Mixin`/`@SidedProxy`/`FML*Event`/`MinecraftForge.EVENT_BUS`/`net.minecraftforge.common.config`（先去注释再匹配；`@RtsModuleType` 豁免）；全仓 `@Mod` 仅基线两处（`GtnhRtsMod` 与 W7 前旧 `rtsbuilding` 入口），`forge/**` 与 R2 新增即失败。② R2 各源根不得 import `com.gtnhrts.*`（`com.gtnhrts.rts.*` 除外）。③ R2 所有源根无 `JsonParser.parseString`/`parseReader`/`JsonObject.asMap`/`toJsonTree(`；R2 生产源无 `System.out`/`System.err`。④ 每文件 `package` 与源根前缀一致（C10 §1 表）。⑤ `src/main/resources` 无 `modules.json`/`commands.json`/`pages.json`/`commands.csv` 等中心清单，仓库无 `gtnhrts-r2.cfg`；`rts.core.module.` 键只由 `core.module.config` 生成；旧 `RtsCommandRegistry` 类不可被 R2 引用（旧 import 规则已拦）。⑥ 语言片段：`rtslang/{en_US,zh_CN}/<module>.lang` 文件成对；键 `rts.<module>.<area>.<name>`（`<module>`=文件名去 `.lang`，可含点）；同文件键唯一、跨文件不重复；en/zh 键集完全相等；UTF-8 无 BOM、无空键/空值；`assets/gtnhrts/lang/**` 不在 `rtslang` 下且不被本包触碰（CI diff 守）。

## 5. 实现规格

1. **`PureModuleArchTest`**：`ClassFileImporter().importPackages("com.gtnhrts.rts.api", "com.gtnhrts.rts.core", "com.gtnhrts.rts.autocore", "com.gtnhrts.rts.archcore", "com.gtnhrts.rts.ui.core", "com.gtnhrts.rts.ui.kit")`；按 §4 A1–A6 逐条断言，失败消息含规则编号与违规类/目标类；A2–A4 用 `onlyDependOnClassesThat().resideInAnyPackage(allowed...)`，A1 用显式禁包列表；`rtsApi`/`rtsCore` 非空断言；`Class.forName` 负断言；另断言 `com.gtnhrts.rts.test..` 未进入导入集合（排除测试自身）。
2. **`UiBoundaryArchTest`**：导入 `com.gtnhrts.rts.ui..`；对 §4 UI 边界用 `noClasses().that().resideInAPackage("com.gtnhrts.rts.ui..").should().dependOnClassesThat()...`；规则分“业务/核心实现包”与“服务/上下文类型简单名”两组；`allowEmptyShould(true)`；用测试自检 `ArchTestSupport` 确认 `com.gtnhrts.rts.ui` 尚未有类时显示 skipped 说明而仍计通过（不静默排除）。
3. **`ForgeShellSourceTest` / `SourceRulesTest` / `LanguageFragmentTest`**：按 §4 源码静态门逐条实现；扫描范围固定为 `src/rtsApi`…`src/rtsAddons`、`src/rtsPureTest`、`src/rtsBench`、`src/main/java/com/gtnhrts/forge`、`src/main/resources/assets/gtnhrts/rtslang`、`src/test/java/com/gtnhrts/rts`、`src/minecraftTest/java/com/gtnhrts/rts`；缺目录视为 0 文件（P001 后均存在）；每条失败消息给文件相对路径+行号；不读取 `build/` 产物（JAR 由 CI 查）。
4. **`ci.yml`**：`on: push branches ['**']`、`pull_request branches [rewrite-v2, main]`；`permissions: contents: read`；单 job `r2-gate`（ubuntu-latest）：checkout（`fetch-depth: 0`）→ JDK 17 temurin → setup-gradle → 安装 `fonts-noto-cjk`（保留原步骤）→ `chmod +x gradlew` → `./gradlew rtsPureTest --console=plain` → `./gradlew r2Test --console=plain` → `./gradlew test build --no-daemon --console=plain` → 静态/JAR/报告检查（bash+python3 内联）→ `if: always()` 上传 `build/reports/tests`、`build/test-results`；成功后上传 `build/libs/gtnhrts-*.jar`。
5. **CI 静态/JAR/diff 检查（内联，不新增脚本）**：① `r2Test` 报告类名全部以 `com.gtnhrts.rts.` 开头；`rtsPureTest` 报告全部以 `com.gtnhrts.rts.test.` 开头且 `arch.*` 至少 6 个类被执行、无 skipped/失败；② `VERSION`：PR 事件下 `git diff --exit-code <base>...HEAD -- VERSION` 必须为空；③ build/deps 文件（`build.gradle.kts`、`dependencies.gradle`、`gradle.properties`、`settings.gradle.kts`、`gradle/**`、`addon.gradle`、`repositories.gradle`）有 diff 时 `github.head_ref` 必须匹配 `^pkg/P(001|016|148|149|151)-`，否则失败；④ 旧 `assets/gtnhrts/lang/**`、`mixins.gtnhrts.json`、`mixins.rtsbuilding_gtnh_early.json`、`mixins.gtnhrts_late.json` 的 PR diff 必须为空；⑤ JAR：存在 `com/gtnhrts/GtnhRtsMod.class`、`com/gtnhrts/rts/api/package-info.class`、`com/gtnhrts/rts/core/package-info.class`、`com/gtnhrts/rts/api/core/TaskId.class`、`com/gtnhrts/rts/core/runtime/TickCounter.class` 及 `com/gtnhrts/forge/` 下至少 1 个类；manifest `MixinConfigs` 含旧两项与 `src/main/resources/mixins.gtnhrts.rts.*.json` 全部基名；不含 `com/gtnhrts/rts/test/`、`com/gtnhrts/rts/bench/`、`org/junit/`、`com/tngtech/`、`org/slf4j/`、`*.rtsd`、`*.tmp-*`、`gtnhrts-r2.cfg`、`secrets/`；`mcmod.info` 的 `modid` 仅含 `gtnhrts`（及 W7 前 `rtsbuilding`）、`version` 与 `VERSION` 一致；⑥ 依赖审计：`./gradlew dependencies --configuration rtsPureTestRuntimeClasspath` 记录 ArchUnit 传递项，确认 Gson 仍为 `2.2.4`、JUnit `5.10.2`、无 `logback`；`runtimeClasspath`/JAR 无 slf4j。
6. **失败与放宽**：CI 红只修代码/测试；不跳过、不删测试、不加 `@Disabled`、不排除包、不放宽断言/`allowEmptyShould` 适用范围；CI 规则/排除清单变更只由 P016/P148 在单独 PR 评审。JAR 检查在构建后用 `find build/libs -name 'gtnhrts-*.jar'` 定位，避免版本写死；多个 JAR 时报错。`dependencies` 发现新增传递依赖只记录并评估是否进生产；进生产即阻断。

## 6. 边界条件表（8 条；每行有 arch 测试或 CI 检查）

| # | 违规/边界输入 | 期望结果 | 兜底检查 |
|---:|---|---|---|
| 1 | 纯模块 import `net.minecraft..`/Forge/LWJGL，或 R2/纯测试 import 旧 `com.gtnhrts.*`（非 `rts`） | MC/Forge 编译失败（无 MC classpath）且 ArchUnit A1 失败、`Class.forName("net.minecraft.item.ItemStack")` 抛 CNFE；旧 import 编译失败且源码守卫给文件/行；不得先合 | P001 classpath + `PureModuleArchTest`、`SourceRulesTest`、`ForgeShellSourceTest` |
| 2 | 非 `main` 出现 `@Mod`/`@SubscribeEvent`/`@Mixin`/`@SidedProxy`/`FML*Event`/Forge 配置/事件总线；新增第二个 `@Mod`/改 modid | 源码守卫失败；`forge/**` 与 R2 新增 `@Mod` 即失败；全仓 `@Mod` 仅基线两处 | `ForgeShellSourceTest`、CI JAR/`mcmod.info` |
| 3 | 新增/更换依赖、插件、版本（Kotlin/Lombok/Mockito/AssertJ/jqwik/JMH/Netty/BC/slf4j）；ArchUnit 的 slf4j 进生产/JAR | build/deps diff 仅允许 P001/P016/P148/P149/P151 分支；JAR/`runtimeClasspath` 无 `org/slf4j/`、`com/tngtech/`、`org/junit/`；Gson 仍 2.2.4；需新依赖走 `BLOCKED` | CI diff、依赖审计、JAR 检查、评审 |
| 4 | 使用 `JsonParser.parseString`/`parseReader`/`asMap`/`toJsonTree(` | `SourceRulesTest` 失败并给文件/行；必须以 2.2.4 兼容 API 编译 | `SourceRulesTest`、CI grep |
| 5 | 功能模块互相 import 实现/`rtsAddons` 依赖 automation/architect/ui、UI 依赖业务实现或服务接口 | 编译期不可见即编译失败；`UiBoundaryArchTest` 对 `ui..` 依赖业务/core 服务类型失败；不得靠反射/全限定名绕过 | P001 classpath + `UiBoundaryArchTest`、评审 |
| 6 | 语言键缺 `rts.<module>.` 前缀、重复、en/zh 不配对、BOM、空值；改旧 `assets/gtnhrts/lang/**`；配置键重复/越权、手改 `gtnhrts-r2.cfg`、新增中心模块/命令/页面清单 | `LanguageFragmentTest` 逐项失败、PR 中旧语言 diff 为空；`ConfigSchemaRegistry`/`ConfigSchemaTest` 运行时拒绝（`RTS-MOD-006`）；源码守卫发现中心清单/cfg/`rts.core.module.` 多处拼接即失败 | `LanguageFragmentTest`、`SourceRulesTest`、P008 测试、CI diff、评审 |
| 7 | 模块输出不进 JAR、缺动态 Mixin 配置、JAR 含测试/夹具/依赖/数据/密钥、`mcmod.info` 版本不符 | JAR 检查失败、不发布；manifest `MixinConfigs` 与 `mixins.gtnhrts.rts.*.json` 一一对应；缺任一产物即红 | CI JAR/manifest 检查、`jar tf` 复核 |
| 8 | PR 改 `VERSION`；`r2Test` 跑到旧测试或纯逻辑错层；旧测试断言被改/删 | diff 检查红；测试报告类名前缀校验失败；错层重写不放宽；`rtsPureTest` 无 MC 且 arch 6 类非空；旧测试构建仍成功 | CI diff/报告检查、`r2Check`、评审 |

## 7. 施工步骤

1. 拉分支 `pkg/P016-arch-ci`；核对 P001 的 `rtsPureTest`/`r2Test`/`jar` 与 P014 的入口类已落盘、`build/libs` 名不写死；`build.gradle.kts` 仅增 ArchUnit 1.3.0 到 `rtsPureTestImplementation`，跑 `rtsPureTest` 确认依赖解析且 JUnit 仍 5.10.2、Gson 仍 2.2.4。
2. 写 `ArchTestSupport` 与 5 个 arch 测试类（§4/§5）；先让 `PureModuleArchTest`/`SourceRulesTest`/`LanguageFragmentTest` 在当前树通过；`UiBoundaryArchTest` 在无 UI 类时以空规则通过并打印“无 ui 类”。
3. 改写 `.github/workflows/ci.yml`（§5.4–§5.5）；本地逐条复跑等价命令（§8），再做临时违规负测并立即还原：旧 import、Forge 注解、Gson 新 API、zh-only 语言键、纯模块 MC import，分别观察源码守卫/ArchUnit 失败并记录输出，不提交违规文件；运行 `rtsPureTest`、`r2Test`、`test build` 与 JAR 检查，推送开 PR 观察 Actions 并贴链接/日志（不可用则写“未在 Actions 实跑”+本地等价结果，不伪造），记录 6 类计数后提交 PR。

## 8. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；不打包、不递增 `VERSION`。

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.arch.*" --console=plain
.\gradlew.bat rtsPureTest r2Test --console=plain
.\gradlew.bat test build --no-daemon --console=plain
$jar = Get-ChildItem build\libs\gtnhrts-*.jar | Select-Object -First 1; jar tf $jar.FullName | Select-String "com/gtnhrts/rts/|com/gtnhrts/forge/|org/slf4j/|com/tngtech/|org/junit/|rts/test/|rts/bench/"
.\gradlew.bat dependencies --configuration rtsPureTestRuntimeClasspath --console=plain | Select-String "archunit|junit|gson|slf4j|logback"
```

- 期望：各条 `BUILD SUCCESSFUL`；arch 6 类全部执行、0 failed、0 skipped；`rtsPureTest`/`r2Test` 全绿；JAR 含 `GtnhRtsMod`、`rts/api`、`rts/core`、`forge` 类，无测试/`com/tngtech`/`org/junit`/`org/slf4j`；依赖列表仅 ArchUnit 传递项，Gson 2.2.4、JUnit 5.10.2、无 logback。负测证据：临时违规时对应测试红，还原后绿。

## 9. GitHub 交付、红线与回执

- 分支 `pkg/P016-arch-ci`（从含 P001–P014 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `build(r2-ci): add ArchUnit gate and CI checks`、`test(r2-arch): guard module boundaries, source rules and language fragments`；不合并、不 force push。PR 标题 `[P016] 架构守卫、纯测试与 CI 基线`；标签 `r2` `wave-0` `priority-p0` `module-quality`；里程碑 `R2 W0`；正文按 `04` §5.2：写集、A1–A6/UI/静态/JAR 规则与 C10 行号映射、ArchUnit 传递依赖记录、负测证据、CI 运行链接/日志、实机“未做（纯构建/测试守卫）”、偏离/未解决。CI 规则/排除清单只由 P016/P148 在单独 PR 评审；本 PR 的 CI 变更是 P016 自身写集。
- 红线与回执：只写 §3；不放宽/删除/跳过任何 C10 规则与既有测试，不加 `@Disabled`、不排除源集或类来变绿；不改旧语言/Mixin/源码/测试断言；不加 ArchUnit 之外的依赖/任务/插件；不在纯测试里 import MC；不把 ArchUnit 传递 slf4j/junit 带入生产/JAR；不伪造 CI/负测/实机；不写占位选择、不写工期；不顺手做 P142/P148/P149/P151。回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增/修改文件；`rtsPureTest`/`r2Test`/`build` 命令与通过/失败数、arch 6 类计数；负测证据；CI 运行结果（链接或“未实跑”+原因）；实机未做；偏离/未解决（Actions 不可用、C10 与现状冲突、依赖解析异常）；给后继：`arch.*` 负向拦截清单、`rtsPureTest` 门禁、JAR/依赖检查命令；后继包提交前先跑 `rtsPureTest --tests "com.gtnhrts.rts.test.arch.*"`。
