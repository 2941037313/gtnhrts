# P016 · 架构守卫、纯测试与 CI 基线 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `ba83a14`**（包分支 `f652f0b`/`6c1f267`/`5f88e68`；2026-12-24 21:40 总控复核合入；独立 ASCII 镜像同步 `build.gradle.kts` 一行 ArchUnit 依赖后，在含 P018/P143/P145/P028整改等最新主线运行 `r2Check --no-daemon` BUILD SUCCESSFUL 1m51s，**440 PASSED / 0 FAILED** = 纯测试411（既有P018后381 + P016新增30；102个纯测试套件bad=0）+ r2Test29；ArchUnit依赖解析成功、6个arch类30用例全绿、既有测试无回归。桃酥另自验 `test build` 第二次重试 BUILD SUCCESSFUL 1m44s，旧 test 192套件/1210全过并产出 reobf 主JAR（10,101,561 bytes）+dev/sources、JAR条目/依赖审计/嵌入CI Python gate与PR diff负测见其报告；总控本轮未重跑旧全量test/build或GitHub Actions，沿用桃酥证据并注明其首次旧规划测试偶发随机失败、第二次全绿。GitHub Actions未实跑无链接；P130 的 rtsAddons pure classpath 缺口经桃酥核查不属P016冻结写集，P016不修改（维持无MC纯闭包），采Option B P130测试放src/test用r2Test并记NEED_SHARED_CHANGE）
- 分支 / worktree：`pkg/P016-arch-ci` @ `.agents/worktrees/P016-arch-ci`（独立 worktree）
- 基线：`rewrite-v2` @ `a468abc`（已含 P001–P020、P025–P029、P105、P143 等合入；P018/P104/P145 仍他人进行中）
- 执行者：桃酥（dsh-4）
- 提交：`f652f0b build(r2-ci): add ArchUnit gate and CI checks`、`6c1f267 test(r2-arch): guard module boundaries, source rules and language fragments`；本交接/README 另文档提交。
- 最后更新：2026-12-24 21:36（Asia/Hong_Kong）
- 实际写集：新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/arch/` **6** 文件；修改 `.github/workflows/ci.yml`（整替为 R2 门禁）；`build.gradle.kts` 仅 `rtsPureTestImplementation` 增 `com.tngtech.archunit:archunit-junit5:1.3.0` **一行**；无生产/旧测试/资源/API/任务/工具链/版本修改。`docs/r2/progress/` 交接与 README 属例行进度记录。

## 交付内容

### 1. ArchUnit 与源码守卫（6 个实际执行的 JUnit 类，30 用例）

| 类 | 用例 | 守卫 |
|---|---:|---|
| `ArchTestSupport` | 3 | 只读夹具本身也是 JUnit 类：`projectRoot()` 从 `Path.of("")` 定位且缺 `src/` 硬失败；`javaFiles` 缺失目录为空/非目录失败/确定性排序；`stripComments` 保留换行、字符串/字符/文本块，去 // 与 /* */；正则 `find/assertNoPattern` 输出仓库相对路径+真实 1-based 行号+源码行；`scopeNotice` 空 bytecode 作用域提示。无写文件/线程/网络。 |
| `PureModuleArchTest` | 9 | A1 六纯模块禁依赖 MC/Forge/LWJGL/GT/外模组/forge/test/bench/旧 `com.gtnhrts.*`（显式禁包 + 自定义旧代码谓词），违规消息含 A1+源/目标类；A2 rtsApi 仅 JDK(`java..`,`javax..`)+自身；A3 rtsCore 仅 api/core/JDK/Gson；A4 AutoCore/ArchCore/UICore/UIKit 各自闭包（UIKit 可加 ui.core），全部 `onlyDependOnClassesThat`；A5 显式 test/bench 禁依；A6 `slices().matching("com.gtnhrts.rts.(*)..").should().beFreeOfCycles()`；导入集合断言 api/core 非空、六模块均有编译类、无 test/bench/functional 泄漏；`Class.forName("net.minecraft.item.ItemStack")` 与 `FMLCommonHandler` 均 CNFE。 |
| `UiBoundaryArchTest` | 3 | 导入 `com.gtnhrts.rts.ui`（含子包；当前18个纯 UI 类）；UI1 禁业务/core 实现包（core.task/action/ledger/store/sched、automation/architect/addons、forge 与旧 com.gtnhrts 非 rts）；UI2 按简单名禁 `TaskService/StorageService/StorageProvider/WorldQuery/InteractionPort/ReservationLedger/TaskContext/InstructionHandler`（不依赖 import 名称）；两规则 `allowEmptyShould(true)` 但无包排除；第三测试打印 scope 说明（空时明确“scope 无类、规则仍 enable，仅 vacuous pass”并重验规则，非 JUnit skipped），始终执行计数为 pass。 |
| `ForgeShellSourceTest` | 3 | 扫所有 `src/rts*/java`（含 pureTest/bench），注释剥离后禁 `@Mod/@SubscribeEvent/@Mixin/@SidedProxy`、`FML*Event`、`MinecraftForge.EVENT_BUS`、`net.minecraftforge.common.config`；`@RtsModuleType` 不命中故豁免。全仓 src 扫描顶层 `@Mod(` 声明只允许 `GtnhRtsMod.java` 与 `building/topdown/BuildingModule.java` 各1处；`forge/**` 不得新增 `@Mod` 声明、`@Mixin`、`@SidedProxy`（`@SubscribeEvent` 仅允许既有 Tick/World 桥）。 |
| `SourceRulesTest` | 8 | R2 全源根（生产10+rtsPureTest+rtsBench+main/forge+test/mcTest 的 com/gtnhrts/rts）不得 import 旧 `com.gtnhrts.*`；仅 main/forge 自身根允许 `com.gtnhrts.forge.*` 内部引用，纯模块 ArchUnit A1 仍禁 forge。全 R2 源根禁 Gson2.2.4 不兼容 `JsonParser(.parseString/.parseReader)`（静态或 `new JsonParser().` 形式）、`.asMap(`、`toJsonTree(`；R2 生产源（十模块+main/forge）禁 `System.out/err`。每文件声明 package 必等于目录推导包名且符合 C10 §1源根前缀（覆盖 main/test/mcTest 全部 Java）。main/resources 无 modules/commands/pages 的 json/yml/yaml/toml/csv/txt 中心清单；仓库（排除 .git/.gradle/build/.agents）无 `gtnhrts-r2.cfg`；`rts.core.module.<id>.enabled` 只能由 `core/module/config/CoreConfigSchema.java` 构造/硬编码（见 caveat 的 P008 基线两处只读镜像）；R2 源不引用旧 `RtsCommandRegistry`（名称/旧 import 双保险）。 |
| `LanguageFragmentTest` | 4 | 只读 `src/main/resources/assets/gtnhrts/rtslang`：仅 en_US/zh_CN，文件名 `<module>.lang` 合法、两 locale 文件集合相等且非空；严格 UTF-8 decoder REPORT，无 BOM/NUL，非注释非空行须 key=value，键/值非空，键必须精确归属 `rts.<文件名去.lang>.` 且后缀为点分段 `[A-Za-z0-9_-]+`（覆盖 core.command、ui.theme、deny.001、hyphen 键）；同文件重复键与同 locale 跨文件重复键失败（报告两处路径/行）；en/zh 每个配对文件键集完全相等（缺失来源路径/行）。 |

### 2. CI 门禁 `.github/workflows/ci.yml`

- 触发：`push branches ['**']`、`pull_request branches [rewrite-v2,main]`；顶层 `permissions: contents: read`；单 job `r2-gate` @ `ubuntu-latest`。步骤顺序：checkout v4 `fetch-depth: 0` → setup-java v5 Temurin17 → setup-gradle v4 → 保留原 CJK `fonts-noto-cjk` 安装 → chmod gradlew → `./gradlew rtsPureTest --console=plain` → `./gradlew r2Test --console=plain` → `./gradlew test build --no-daemon --console=plain` → 依赖审计（`dependencies --configuration rtsPureTestRuntimeClasspath` 与 `runtimeClasspath`，输出保留并 tee 到 `build/ci-audit/`）→ 内联 bash+python3 静态/JAR/报告/diff 检查 → `if: always()` 上传 reports/tests、test-results、ci-audit 为 `r2-test-reports` → 成功默认条件上传 `build/libs/gtnhrts-*.jar` 为 `gtnhrts-r2-jar`。
- Python 原生 XML 报告核对：`rtsPureTest` 全部 class 以 `com.gtnhrts.rts.test.` 起、tests≥1、failures/errors/skipped=0、`arch.*` **6 类**均执行；`r2Test` 全部以 `com.gtnhrts.rts.` 起、tests≥1、三者0。
- 依赖审计：纯测试实际解析 16 artifact coords，仅 JUnit/Gson/ArchUnit 及允许 slf4j-api；断言 ArchUnit1.3.0 全家（junit5/api/engine/engine-api/core）与 slf4j-api2.0.12 存在、Gson 仅2.2.4、JUnit Jupiter5.10.2存在、无 logback/非白名单 artifact。`runtimeClasspath` 实际75 coords（MC/GTNH基线），断言无 org.slf4j/logback/com.tngtech.archunit/org.junit/org.opentest4j。
- PR 上下文 env `BASE_SHA=head.pr.base.sha`、`HEAD_REF=github.head_ref`：`git diff BASE...HEAD -- VERSION` 必空；构建/依赖路径（build.gradle.kts、dependencies.gradle、gradle.properties、settings.gradle.kts、gradle、addon.gradle、repositories.gradle）有 diff 时 head_ref 必须匹配 `^pkg/P(001|016|148|149|151)-`；旧 `src/main/resources/assets/gtnhrts/lang`、三个旧 mixin JSON diff 必空。非 PR push 仅跳过这些 PR-only diff 规则，仍跑报告/依赖/JAR。
- JAR：`build/libs` 实证同一次成功构建同时产生 reobf 可安装主 JAR、`-dev.jar`、`-sources.jar`（Gradle `sourcesJar`/GTNH 约定）；门禁将只读/开发辅助分类 `-sources.jar/-javadoc.jar/-dev.jar` 排除，**要求恰一个未分类可安装主 JAR**、两个或零个失败。对主 JAR 检查必需 `GtnhRtsMod.class`、rts api/core package-info、TaskId、TickCounter、≥1 forge class；禁 `rts/test/`、`rts/bench/`、`org/junit/`、`com/tngtech/`、`org/slf4j/`、`.rtsd`、`.tmp-`、cfg/secrets；manifest 展开续行取 `MixinConfigs`，应恰好包含旧 `mixins.gtnhrts.json`、`mixins.rtsbuilding_gtnh_early.json` + 当前 `src/main/resources/mixins.gtnhrts.rts.*.json` 基名集合（当前无动态 rts mixin，缺失/多余都失败）；解析 processed `mcmod.info`，modid 仅 gtnhrts/rtsbuilding，恰一条 gtnhrts 且 version=VERSION。

## 验证证据（无头，TEMP ASCII 镜像）

> 镜像 `%TEMP%\gtnhrts-r2-p016`：`a468abc` `git archive` + 本包写集；真实 ASCII `GRADLE_USER_HOME`；JDK25 daemon、Azul17 toolchain。未改远端/未打正式包/未安装/未改版本。实际工作树只含本包文件。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| ArchUnit 定向 | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.arch.*" --no-daemon --console=plain` | **BUILD SUCCESSFUL**；6 classes / **30 tests** / failures=0 errors=0 skipped=0：ArchTestSupport3、ForgeShellSourceTest3、UiBoundaryArchTest3、LanguageFragmentTest4、SourceRulesTest8、PureModuleArchTest9。首编需 ArchUnit 下载（本机 PowerShell TLS凭证异常，Gradle `--no-daemon` 正常解析）；最终代码重跑全绿。 |
| 全纯测（最终代码） | `gradlew.bat rtsPureTest r2Test --no-daemon --console=plain` | **BUILD SUCCESSFUL in 44s**（增量，已编译最终源）；`rtsPureTest` **94 XML suites / 383 tests / 0 failures / 0 errors / 0 skipped**（基线353+P01630）；六个 arch 套件计数同上。 |
| MC classpath 无头既有 R2 | 同上 `r2Test` | **9 suites / 29 tests / 0 failures / 0 errors / 0 skipped**（既有 Scaffold/McTestKit/World*/Migrate等，无新增 src/test）。 |
| 旧测试+完整构建 | `gradlew.bat test build --no-daemon --console=plain` | **第二次重试 BUILD SUCCESSFUL in 1m44s**；`test` 192 suites / **1210 tests / 0 failures / 0 errors / 0 skipped**；jar/sourcesJar/reobfJar/assemble/check/build 成功。第一次该命令在未改的旧生产规划测试出现1个随机失败（见 caveat），仅重跑该旧类又换成另一用例失败，第二次全量绿；属本包外既有不稳定，未改其测试/源码。 |
| 依赖审计 | `dependencies --configuration rtsPureTestRuntimeClasspath` / `runtimeClasspath`（no-daemon） | 均 exit0；纯16 coords，ArchUnit1.3.0+junit5/api/engine/engine-api与slf4j-api:2.0.12仅纯测试；Gson2.2.4、JUnit Jupiter5.10.2不变、无 logback。生产 runtime75 coords无 ArchUnit/JUnit/SLF4J/logback。JAR 同样无这些条目。 |
| JAR 实测（reobf 主包） | `test build` 后门禁解析 `build/libs/gtnhrts-0.1.15.1.jar` | 主 JAR **10,101,561 bytes**；另有 `gtnhrts-0.1.15.1-dev.jar` 10,073,874 bytes、`gtnhrts-0.1.15.1-sources.jar` 5,478,143 bytes 辅助产物。主 JAR forge classes17（P014新增14含内部类+P0153），`MixinConfigs=mixins.gtnhrts.json,mixins.rtsbuilding_gtnh_early.json`（manifest展开续行核对），`mcmod.info` modids=[gtnhrts,rtsbuilding]、gtnhrts version=0.1.15.1=VERSION；无禁条目。 |
| 嵌入 CI gate 本地等价 | 从最终 YAML `yaml.safe_load` 取 `r2-gate` Python step，本地 `EVENT_NAME=push` 在镜像实际报告/依赖文件/JAR 上执行 | **exit0 全绿**：94纯 suites/383、arch6、r2Test9/29、pure deps16、runtime75、主JAR10,101,561、forge17、MixinConfigs/mcmod通过。所有断言为实际命令结果。 |
| PR diff gate 本地模拟 | 在镜像临时 `git init`（仅临时，不改仓库历史）以当前 VERSION/build/resources 为 base，`pkg/P016-arch-ci` 增一行 build.gradle 注释后提交；`EVENT_NAME=pull_request` 执行最终 gate | 允许分支 `pkg/P016-arch-ci`：**exit0**，仅 diff build.gradle.kts→authorized；同一报告/JAR下改环境 `HEAD_REF=pkg/P999-other`：**exit1**，唯一错误 `PR diff gate: build/dependency files changed on disallowed head_ref ... only ^pkg/P(001|016|148|149|151)-`。确认 VERSION不在diff、冻结旧语言/mixin不在diff。未提交临时git。 |
| YAML/内嵌脚本自检 | PyYAML6.0.3 `safe_load` | 解析成功：single job r2-gate、12 steps、permissions contents read、push/pull_request分支和上传步骤/默认条件符合；内嵌Python `compile()` 通过（约250行）。GitHub YAML1.2 `on`正常；未运行 actionlint（未新增工具）。 |
| Actions 实跑 | — | **未在 GitHub Actions 实跑/无PR运行链接**：本班只在本地独立 worktree，无推送/开PR权限，由总控推送后观察；本地等价命令+嵌入gate模拟已通过，不冒充Actions绿。 |
| 实机 | — | 未做/不适用纯构造守卫；不启动客户端、不打包安装。 |

## 负测证据（全部仅在 TEMP 镜像临时注入，测试后立即恢复，未提交/未留工作树）

| 注入 | 期望触发 | 实际观察（exit=1） |
|---|---|---|
| `src/rtsBench/java/com/gtnhrts/rts/bench/InjectedGuardProbe.java` 临时增加 `import com.gtnhrts.GtnhRtsMod;` | SourceRulesTest 旧 import | `r2RootsNeverImportLegacyCodeOrMain()` FAILED；`P016-ARCH-IMPORT-01 src/rtsBench/java ...`；8 tests completed,1 failed；还原后删除临时 bench 源（基线无该目录）。 |
| 同临时探针改 `@SubscribeEvent public final class ...` | ForgeShellSourceTest Forge 注解 | `nonMainRtsRootsContainNoForgeAnnotationsEventsOrForgeConfig()` FAILED；`P016-ARCH-FORGE-01 non-main R2 sources must not declare Forge annotations/events`；3 tests completed,1 failed；Probe删除。 |
| 临时探针调用 Gson 新 API | SourceRulesTest Gson 新 API | 静态 `JsonParser.parseString(...)` → `P016-ARCH-GSON-01 ... requires a newer Gson`，8 completed,1 failed；另一版 `new JsonParser().parseString` + `.asMap()` → `P016-ARCH-GSON-02 JsonObject.asMap ...`；两版均exit1、Probe删除。 |
| 临时在 zh_CN/core.lang 末尾加 `rts.core.p016Only=仅测试`（en不存在） | LanguageFragmentTest 键集不配对 | `englishAndChineseFragmentsHaveIdenticalKeySets()` FAILED；`P016-ARCH-LANG-06 en_US/zh_CN key set divergence`；4 completed,1 failed；按原始 bytes 恢复 zh 文件（2137 bytes）。 |
| 临时在 rtsCore `SystemClock.java` 加 `import net.minecraft.item.ItemStack;` | P001纯classpath/编译先失败 | `compileRtsCoreJava FAILED`：`SystemClock.java:2: 错误: 程序包net.minecraft.item不存在`；exit1；按原 bytes 恢复（357 bytes），最终全测重绿。 |
| 临时把仅编译的探针 class `P016BadProbe`（package core.runtime，返回 `com.gtnhrts.rts.test.arch.ArchTestSupport.class`）放进 `build/classes/java/rtsCore`，不改源；后删除 | ArchUnit A1/A5（及A3闭包）真实字节码拦截 | `PureModuleArchTest` exit1：`a5…` FAILED `A5 violated … Method <...P016BadProbe.leak()> references class object <com.gtnhrts.rts.test.arch.ArchTestSupport>`；`a1…` FAILED `A1 violated …`；另有 a3 未列外部依赖违规；探针class已删、源码无污染、最终383全绿。 |

## 偏离、已知限制与给后继

1. **P008 基线键构造的两处冻结镜像**：C10/P016 字面“rts.core.module. 键只由 core.module.config 生成”，但已合入 P008 的 `core/module/registry/ModuleRegistry.java` 现有两处 enabled-key 形态拼接（约L84诊断字段、L253查找）与 `CoreConfigSchema` 的声明/构造并存；P008 不在本包写集不得修改。守卫对 `CoreConfigSchema.java` 全部允许，对 `ModuleRegistry.java` 只容忍既有 **2** 个 concat（第三处新增即红，且其任何直接完整 key 字面量仍红），其它任何生产文件构造/硬编码即红；故实测基线全绿且新增违规可拦。已披露供总控/P008后继知悉。
2. **JAR 多产物分类**：`test build` 实际同时输出 reobf 主 JAR、dev、sources（非“多主包”）。门禁只将 `-dev.jar/-sources.jar/-javadoc.jar` 视为辅助归档，必须恰一未分类可安装主 JAR且全面检查；若出现两版主 JAR仍失败。上传步骤按包说明 glob `build/libs/gtnhrts-*.jar`（可能同时归档辅助源包），未安装/发布。
3. **旧测试偶发不稳定（非本包改动）**：TEMP 对完全未改 legacy `ShortagePlanningTest` 首次全量有一次失败（`smallShared...` expected4→8），单独重跑该旧类该用例 PASS 但另一用例 `doesNotPretend...` FAIL，第二次完整 `test build` 1210/1210全绿。变动仅为纯测试依赖/新增纯测试与CI，不参与旧 test runtime；未改旧断言或源码（红线）。CI仍要求旧测试全绿；若未来偶发红属既有规划器/测试不确定性，需其 owner/后续处理，不能以豁免绕过。
4. **CI JAR路径规则**：主 JAR由 `build/libs/gtnhrts-*.jar` 过滤辅助后缀选择，不写死版本号；解析 manifest续行；动态 mixin来自实际 resources glob，当前0个动态项只允许旧两项。未来新增 `mixins.gtnhrts.rts.*.json` 时必在 manifest检查。
5. **静态守卫是源码正则+已编译 ArchUnit 两道**：注释剥离，字符串/文本块保留（纯文本模式可捕获反射/字符串内 API 名但可能误报；当前基线0）；A1-A6仅导入六纯模块，不扫描旧 main/功能模块字节码；功能模块编译隔离由 P001 classpath处理。UI当前18类非空，空scope提示逻辑分支存在但当前未实际进入，规则均无排除清单/无 @Disabled/无 Assumption skip。ArchTestSupport是辅助同时含3自测才达到“arch.* 6类实际执行”的 CI计数；后继请不要将支持类移出扫描而少类。
6. **依赖固定值**：CI断言 ArchUnit1.3.0/slf4j-api2.0.12/JUnit5.10.2/Gson2.2.4来自本树实际解析；只有build.gradle一行新依赖，纯测试 runtime/compile不关闭隔离，不改版本/任务/toolchain。ArchUnit1.3.0需要网络/Gradle缓存首次解析，后续增量缓存。无新增其它依赖/脚本。
7. **Actions未跑**：由总控推送分支/开PR后观察`R2 Gate / r2-gate`，注意实际 `setup-gradle`/Ubuntu字体/网络与上传；本地gate模拟不能替代真实Actions链接。无实机要求。

## 回执

```text
P016 完成回执（桃酥）
- 结论：DONE_WITH_CAVEAT（6 arch类30用例、纯383/0、r2Test29/0、旧测+test build第二次1210/0并产reobf主JAR、依赖审计与嵌入CI gate本地全绿；待总控复核）
- 写集：新增 rtsPureTest/.../test/arch 6文件（f652f0b的build/CI与6c1f267的tests）+修改ci.yml+仅build.gradle.kts一行——无其它
- 测试：arch.* 6类/30通过0skip；rtsPureTest 94套件/383全过；r2Test9/29全过；test192/1210全过（第二次重跑，旧ShortagePlanning类首次random失败已披露）；依赖纯16/生产runtime75均审计；reobf主JAR 10,101,561bytes、17 forge class、旧两项MixinConfigs、mcmod2条目版本一致
- 负测：旧import→IMPORT-01红；Forge注解→FORGE-01红；Gson新API→GSON-01/02红；zh-only键→LANG-06红；纯模块MC import→compileRtsCoreJava先红；注入纯模块字节码依赖test→ArchUnit A1/A5/A3红；全部镜像临时注入已还原，未提交
- CI：YAML+嵌入Python本地执行全绿(push与模拟PR允许分支)；模拟非允许head_ref改build失败；GitHub Actions未实跑/无链接（未推送开PR，由总控）
- 实机：未做（纯构建/静态/测试守卫），未正式打包安装/未改版本
- 偏离：上述1–7（P008基线两处mirror允许、JAR辅助产物分类、legacy偶发flake、Actions未跑等）
- 给后继：提交前先跑 `./gradlew rtsPureTest --tests "com.gtnhrts.rts.test.arch.*" --console=plain`；不要改arch守卫/CI来变绿，规则/排除变更仅P016/P148独立评审；C10 P016 §5/§6逐条映射见上
```
