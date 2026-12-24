# P001 · 构建与源集骨架 — 交接

> 后续更新（2026-12-24 16:29）：本包已随 `rewrite-v2` 推送到 `origin`；下文“仅本地/未推送”为合入当时记录，现远端已包含 P001。

- 状态：**DONE · 已合入本地 `rewrite-v2`**（分支提交 `0ba18f0`、`e506352`；合并提交 `7cb04f0`，2026-12-24 16:08）
- 分支：`pkg/P001-build-scaffold`（从 `rewrite-v2` @ `8a99c0e` 拉出）
- 最后更新：2026-12-24 16:05（Asia/Hong_Kong）
- 前置：无；后继 P002 及所有 R2 包依赖本包
- 实际写集：修改 `build.gradle.kts`；新增 §4.2 的 11 个 `package-info.java`、`ScaffoldSmokeTest.java`、`ScaffoldMcTest.java`（另加本交接与总览两份进度文档）

## 完成内容

1. 在现有单 Gradle 工程/单 Forge 模组内建立 10 个 R2 source set：`rtsApi`、`rtsCore`、`rtsAutoCore`、`rtsArchCore`、`rtsUiCore`、`rtsUiKit`（纯，无 MC/Forge classpath）；`rtsAutomation`、`rtsArchitect`、`rtsUi`、`rtsAddons`（可见 RFG MC classpath）。
2. `main`/`test` classpath 追加 R2 模块输出；`rtsPureTest` 仅用纯模块输出 + 自己的 JUnit/Gson 配置；`r2Test` 复用 `test` 源集并过滤 `com.gtnhrts.rts.*`；`r2Check` 聚合门禁；建立 `rtsBench` 源集和 `r2Bench`（主类留给 P142，未运行）。
3. `jar` 合并全部 R2 模块输出并动态收集 `mixins.gtnhrts.rts.*.json`；`reobfJar` 重映射后产物同时含旧入口与 R2 类。

## 构建脚本落地说明（相对包文档 §5 字面片段的等价调整）

均只改 `build.gradle.kts`（本包写集），未改版本/依赖/其它构建文件：

1. **Kotlin DSL 惰性组合**：用 `files(...)` 组合 classpath，替代 `configurations["compileClasspath"] + list`/`FileCollection + List`。后者在 Kotlin DSL 下被解析为 eager 集合相加，提前解析 `compileClasspath`，GTNGradle 的 `afterEvaluate` 随即报 `Cannot mutate the hierarchy of configuration ':compileClasspath' after ... resolved`。
2. **MC-visible 源集的注解处理路径**：`rtsAutomation`/`rtsArchitect`/`rtsUi`/`rtsAddons` 的 `*AnnotationProcessor` 继承根 `annotationProcessor`。否则首次编译报 `ServiceConfigurationError: JabelCompilerPlugin`、根因 `NoClassDefFoundError: net/bytebuddy/agent/ByteBuddyAgent$AttachmentProvider`。
3. **发出 package-info 描述符**：当前占位只有无注解的 `package-info.java`，javac 默认不产出 class；对 `compileRts*Java`（排除尚未有源码的 `compileRtsBenchJava`）加 `-Xpkginfo:always`。否则 JAR 中 R2 类数为 0，与验收“JAR 含 `com/gtnhrts/rts/**`、`package-info.class`”冲突。P002 添加真实类型后该选项仍无害。

## 验证证据（无头；均在纯 ASCII 构建镜像中执行）

> 实际命令为在 ASCII 镜像目录运行 `gradlew.bat ... --console=plain`；`GRADLE_USER_HOME` 使用本地 ASCII 副本，JDK 25 daemon + Gradle 下载的 Azul Zulu 17.0.21.1 编译/测试。产物未安装、未打正式包、未改 `VERSION`。

| 验证 | 命令（任务/过滤） | 结果 |
|---|---|---|
| 10 个模块编译 | `compileRtsApiJava compileRtsCoreJava compileRtsAutoCoreJava compileRtsArchCoreJava compileRtsUiCoreJava compileRtsUiKitJava compileRtsAutomationJava compileRtsArchitectJava compileRtsUiJava compileRtsAddonsJava` | `BUILD SUCCESSFUL`；`build/classes/java/rts*/` 各 1 个 `package-info.class`（共 10） |
| 纯 classpath 无 MC | `rtsPureTest --tests "com.gtnhrts.rts.test.scaffold.*"` | `ScaffoldSmokeTest > pureClasspathHasNoMinecraft() PASSED`；`BUILD SUCCESSFUL` |
| 无头 R2 测试可见 MC | `r2Test --tests "com.gtnhrts.rts.scaffold.*"` | `ScaffoldMcTest > minecraftClasspathAvailable() PASSED`；`BUILD SUCCESSFUL` |
| 单 JAR + reobf | `reobfJar`（依赖 `jar`） | `BUILD SUCCESSFUL`；`build/libs/gtnhrts-0.1.15.1-dev.jar` 9148343 bytes、`gtnhrts-0.1.15.1.jar` 9169908 bytes；两者均含 10 个 `com/gtnhrts/rts/**/package-info.class` 与 `com/gtnhrts/GtnhRtsMod.class` |
| Manifest | 读取两 JAR 的 `META-INF/MANIFEST.MF` | `TweakClass: org.spongepowered.asm.launch.MixinTweaker`；`MixinConfigs: mixins.gtnhrts.json,mixins.rtsbuilding_gtnh_early.json`（未改旧两项） |
| 动态 Mixin 配置 | 仅在 ASCII 镜像临时新增空 `src/main/resources/mixins.gtnhrts.rts.scaffoldprobe.json` 后 `jar` | `MixinConfigs` 出现第三个条目（输出因 manifest 72 列折行显示为 `...,mix` + 续行）；探针已删除并重跑 `reobfJar` 恢复常规产物，探针未进 Git |
| 旧构建回归 | `test --tests "com.gtnhrts.PureClientAndCacheTest"` | 3/3 PASSED：`modEntrypointsDeclarePureClientRemoteCompatibility`、`productionGameplayCodeHasZeroServerWorldPeeks`、`networkStubNeverRequiresServerSupport`；`BUILD SUCCESSFUL` |
| reobf 产物抽查 | `javap -classpath build/libs/gtnhrts-0.1.15.1.jar -p com.gtnhrts.rts.api.package-info` | `interface com.gtnhrts.rts.api.package-info`（可读回；无业务方法，SRG 化由 P016/P148 复验） |

## 实机 / 未验证

- **未实机**：本包不含业务/启动切换，未启动客户端、未安装 JAR（`runClient` smoke 属 P014）。
- 未运行 `r2Bench`（P142 前无主类，属已知预期）；未跑全量旧测试套件（本包只要求旧构建回归抽样）；未做正式 `package.ps1`。

## 回执

- 结论：**DONE_WITH_CAVEAT**（功能/验收全部通过；构建脚本对文档片段的 3 处等价调整见上；仅本地合入，因 GitHub 凭据/网络不可用未推送、未开 PR）。
- 未解决项：远端推送/PR 需有凭据的维护者补推 `rewrite-v2` 与标签；旧 `GtnhRtsMod` 运行路径切换留给 P014。
- 给后继包的接口：`src/rts*/java` 源集已可编译；纯模块只加 JDK/纯 API 依赖，MC 适配源集可使用 RFG MC classpath；R2 资源仍统一放 `src/main/resources/assets/gtnhrts/...`；不要在其它包改 `build.gradle.kts`。
- 环境备注：成功编译时 Gradle 曾自动下载 Azul Zulu 17.0.21.1 到共享缓存 `.gradle-user-home/jdks`（不涉及仓库文件）；如果在原始中文路径运行，worker 可能因 argfile 编码失败，改用 ASCII 镜像并保持真实 ASCII `GRADLE_USER_HOME`。
