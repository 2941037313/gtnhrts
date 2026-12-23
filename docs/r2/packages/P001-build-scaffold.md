# P001 · 构建与源集骨架

| 字段 | 值 |
|---|---|
| 包 ID | P001 |
| 名称 | 构建与源集骨架 |
| 模块 | `main`（构建） |
| 重要度 | P0 |
| 波次 / 并行组 | W0 / W0-A |
| 实现顺序 | 1 |
| 前置包 | 无 |
| 后继影响 | 所有包（P002–P151 的编译/测试/打包） |
| 写集 | 修改 `build.gradle.kts`；新增 `src/rts*/java/.../package-info.java`、`src/rtsPureTest/java/.../ScaffoldSmokeTest.java`、`src/test/java/.../ScaffoldMcTest.java` |
| 完成后仓库状态 | 9 个 R2 source set 可编译；`rtsPureTest` 无 MC classpath 通过；`r2Test` 可跑；`jar` 合并 R2 输出且含动态 Mixin 配置；旧测试构建不变 |

## 1. 目的与边界

**做什么**：在现有 GTNHGradle/RFG 单工程中建立 R2 的编译期模块边界与测试/打包入口；证明纯模块不含 MC、混合模块可编译、单 JAR 能合并并重映射、旧构建不被破坏。

**不做什么**：不实现任何业务类型（P002 起）；不新建 Gradle 子项目/第二个 JAR/第二个 `@Mod`；不改 Mountain/Forge/Minecraft/GTNHGradle/RFG 版本；不改 `settings.gradle.kts`、`gradle.properties`、`addon.gradle`、旧测试、旧源码；不配置 CI（P016）；不写模块注册/启动（P008/P014）。

**以什么形式**：修改 `build.gradle.kts` 一处（追加 source set/classpath/任务/动态 manifest）；新增 11 个占位/冒烟文件；所有模块目录使用 §4 的精确路径；任何业务包只新增自己的源文件，不改构建文件。

**做到什么程度**：根目录（经 ASCII 映射盘）执行 §10 的命令全部成功；`rtsPureTest` 的 classpath 上**不存在** `net.minecraft.*`；`r2Test` 能加载 MC 类并运行 R2 包测试；`jar tf` 同时看到旧包与 `com/gtnhrts/rts/**`；`javap` 抽查 `reobfJar` 产物方法名已 SRG 化（由 P016/P148 复验）。不要求 R2 有功能。

## 2. 上下文包（只读这些）

- `04-施工规范、工具链与GitHub协作.md` §2、§3、§5（路径、工具链、命令、Git）。
- `02-目标架构与模块边界.md` §2、§3（source set 表、依赖方向、单 JAR）。
- `09-决策记录.md` ADR-02、ADR-03、ADR-04。
- 基线构建：`build.gradle.kts`、`addon.gradle`、`dependencies.gradle`、`gradle.properties`、`gradle/gradle-daemon-jvm.properties`、`settings.gradle.kts`。
- 研究证据：`内部研究备忘录 01` §3（脚手架与风险）。
- 其余源码不用读。

## 3. 技术栈与工具（本包固定）

- Gradle wrapper 9.4.0；GTNHGradle 2.0.26；RFG 2.0.2；编译/测试 Java 17；Gradle daemon Java 25。
- 不新增插件；不升级任何依赖；不改 `dependencies.gradle`。
- 测试：JUnit Jupiter 5.10.2；本包不引入 ArchUnit（P016 引入）。
- **路径**：本地中文目录用 纯 ASCII 工作副本/映射路径 后从 项目根 运行；CI 用 ASCII 路径。`addon.gradle` 现有 staging 只覆盖 `test`，不覆盖新任务。

## 4. 写集（精确）

### 4.1 修改

- `build.gradle.kts`：只追加/替换本文件 §5 的代码块；保留现有 `plugins`、版本解析、`processResources`、`sourceSets.main` 的 `exclude`、`sourcesJar` 等。替换现有 `tasks.named<Jar>("jar")` 块（若存在）为 §5.5 的动态 manifest 版本。

### 4.2 新增（占位/冒烟）

```text
src/rtsApi/java/com/gtnhrts/rts/api/package-info.java
src/rtsCore/java/com/gtnhrts/rts/core/package-info.java
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/package-info.java
src/rtsArchCore/java/com/gtnhrts/rts/archcore/package-info.java
src/rtsUiCore/java/com/gtnhrts/rts/ui/core/package-info.java
src/rtsUiKit/java/com/gtnhrts/rts/ui/kit/package-info.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/package-info.java
src/rtsArchitect/java/com/gtnhrts/rts/architect/package-info.java
src/rtsUi/java/com/gtnhrts/rts/ui/package-info.java
src/rtsAddons/java/com/gtnhrts/rts/addons/package-info.java
src/rtsPureTest/java/com/gtnhrts/rts/test/package-info.java
src/rtsPureTest/java/com/gtnhrts/rts/test/scaffold/ScaffoldSmokeTest.java
src/test/java/com/gtnhrts/rts/scaffold/ScaffoldMcTest.java
```

- `package-info.java` 只放包声明和一行说明；不要放 `@Deprecated` 等。
- `rtsBench` 源集由 P001 定义，但 P001 **不创建** `src/rtsBench` 主类（P142 创建 `com.gtnhrts.rts.bench.RtsBenchmarkMain`）；`r2Bench` 任务在 P142 前不可执行是已知状态，不要求本包运行。
- 不创建 `src/rts*/resources`；R2 资源统一放 `src/main/resources/assets/gtnhrts/rts/...` 与 `rtslang/...`（P011 定义格式）。

### 4.3 禁止修改

`settings.gradle.kts`、`gradle.properties`、`addon.gradle`、`dependencies.gradle`、`repositories.gradle`、`package.ps1`、`VERSION`、`.github/**`、旧 `src/main/java/com/gtnhrts/**`、旧 `src/test/**`、旧资源。

## 5. 改动清单（可直接照抄的构建片段）

以下代码块追加到 `build.gradle.kts` 现有内容之后（若已有 `tasks.named<Jar>("jar")` 块，删除旧块，用 §5.5 替代）。**Kotlin DSL，注意缩进与 import 已由 Gradle 自动提供；不要改成 Groovy。**

### 5.1 读取 RFG 的 MC 编译类路径

```kotlin
// RFG 的编译输入：现有 compileClasspath + RFG 自己的生成源集（若存在）。
val rfgMcCompile = configurations["compileClasspath"] +
    listOf("patchedMc", "mcLauncher", "injectedTags", "injectedInterfaces")
        .mapNotNull { sourceSets.findByName(it)?.output }
```

### 5.2 定义 10 个源集

```kotlin
fun r2Module(name: String, mcVisible: Boolean, vararg localDeps: String) {
    val ss = sourceSets.create(name) {
        java.srcDir("src/$name/java")
    }
    val local = localDeps.map { sourceSets[it].output }
    if (mcVisible) {
        ss.compileClasspath = ss.compileClasspath + rfgMcCompile + local
    } else {
        ss.compileClasspath = ss.compileClasspath + local
    }
}

r2Module("rtsApi", false)
r2Module("rtsCore", false, "rtsApi")
r2Module("rtsAutoCore", false, "rtsApi", "rtsCore")
r2Module("rtsArchCore", false, "rtsApi", "rtsCore")
r2Module("rtsUiCore", false, "rtsApi", "rtsCore")
r2Module("rtsUiKit", false, "rtsApi", "rtsCore", "rtsUiCore")
r2Module("rtsAutomation", true, "rtsApi", "rtsCore", "rtsAutoCore")
r2Module("rtsArchitect", true, "rtsApi", "rtsCore", "rtsAutoCore", "rtsArchCore")
r2Module("rtsUi", true, "rtsApi", "rtsCore", "rtsUiCore", "rtsUiKit")
r2Module("rtsAddons", true, "rtsApi", "rtsCore", "rtsAutoCore", "rtsArchCore")

val r2ModuleOutputs = listOf(
    "rtsApi", "rtsCore", "rtsAutoCore", "rtsArchCore", "rtsUiCore", "rtsUiKit",
    "rtsAutomation", "rtsArchitect", "rtsUi", "rtsAddons"
).map { sourceSets[it].output }
```

**为什么**：纯模块只看到 JDK + 自己的依赖配置 + 本地纯模块输出；MC-visible 模块看到 RFG 的 MC/Forge/compileOnly 依赖（含 AE2/GT 等）；`rtsAddons` 能访问全部纯模块，但不能看到 `rtsAutomation`/`rtsArchitect`/`rtsUi` 实现（跨模块走 API）。

### 5.3 纯模块的 Gson 兼容依赖

```kotlin
// 运行期由 MC 提供 Gson；编译/纯测试只允许 2.2.4 兼容 API。rtsApi 不依赖 Gson。
listOf("rtsCore", "rtsAutoCore", "rtsArchCore", "rtsUiCore", "rtsUiKit").forEach { name ->
    add("${name}Implementation", "com.google.code.gson:gson:2.2.4")
}
```

如果某纯模块不需要 Gson，可保留声明（不 import 就不使用）；不能换成 2.10+ API。

### 5.4 `main` / `test` 看到全部模块

```kotlin
val mainSs = sourceSets["main"]
mainSs.compileClasspath = mainSs.compileClasspath + r2ModuleOutputs
mainSs.runtimeClasspath = mainSs.runtimeClasspath + r2ModuleOutputs

val testSs = sourceSets["test"]
testSs.compileClasspath = testSs.compileClasspath + r2ModuleOutputs
testSs.runtimeClasspath = testSs.runtimeClasspath + r2ModuleOutputs
```

`main` 的旧代码仍不 import R2；`GtnhRtsMod`/`RtsForge` 在 P014 才引用 R2。`test` 同时跑旧测试与 R2 测试。

### 5.5 单 JAR 合并 + 动态 MixinConfigs

```kotlin
val r2MixinConfigs = fileTree("src/main/resources") {
    include("mixins.gtnhrts.rts.*.json")
}.files.map { it.name }.sorted()

tasks.named<org.gradle.jvm.tasks.Jar>("jar") {
    from(r2ModuleOutputs)
    manifest {
        val existing = listOf("mixins.gtnhrts.json", "mixins.rtsbuilding_gtnh_early.json")
        attributes["MixinConfigs"] = (existing + r2MixinConfigs).distinct().joinToString(",")
    }
}

tasks.register("r2Jar") {
    group = "build"
    description = "Build the single mod JAR containing R2 modules"
    dependsOn("jar")
}
```

- 不把 `mixins.gtnhrts_late.json` 加进 manifest（旧 late 由 `RtsLateMixinConfigLoader` 动态加载；W7 清理）。
- P001 只合并 `main` + 模块输出；**新模块资源仍只放 `main`**，所以不需要 `from(module resources)`。
- 将来包新增 `mixins.gtnhrts.rts.<area>.json` 时，此 manifest 自动收集；不要手改 manifest 列表。

### 5.6 纯测试源集与 `rtsPureTest`

```kotlin
val pureTest = sourceSets.create("rtsPureTest") {
    java.srcDir("src/rtsPureTest/java")
    resources.srcDir("src/rtsPureTest/resources")
}
val pureOutputs = listOf(
    "rtsApi", "rtsCore", "rtsAutoCore", "rtsArchCore", "rtsUiCore", "rtsUiKit"
).map { sourceSets[it].output }

dependencies {
    add("rtsPureTestImplementation", "org.junit.jupiter:junit-jupiter:5.10.2")
    add("rtsPureTestImplementation", "com.google.code.gson:gson:2.2.4")
    add("rtsPureTestRuntimeOnly", "org.junit.platform:junit-platform-launcher:1.10.2")
}
pureTest.compileClasspath = pureOutputs + configurations["rtsPureTestCompileClasspath"]
pureTest.runtimeClasspath = pureTest.output + pureOutputs + configurations["rtsPureTestRuntimeClasspath"]

tasks.register<Test>("rtsPureTest") {
    group = "verification"
    description = "Pure module tests; no Minecraft/Forge on the classpath"
    testClassesDirs = pureTest.output.classesDirs
    classpath = pureTest.runtimeClasspath
    useJUnitPlatform()
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(17)
    }
    systemProperty("java.awt.headless", "true")
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
```

### 5.7 R2 无头测试与聚合门禁

```kotlin
tasks.register<Test>("r2Test") {
    group = "verification"
    description = "Headless R2 tests on the Minecraft classpath; does not launch the game"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    filter { includeTestsMatching("com.gtnhrts.rts.*") }
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(17)
    }
    systemProperty("java.awt.headless", "true")
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.register("r2Check") {
    group = "verification"
    description = "R2 fast gate: pure tests + headless R2 tests"
    dependsOn("rtsPureTest", "r2Test")
}
```

**不要**让 `test` 依赖 `rtsPureTest`（会改变旧构建行为并重复运行）；`r2Check` 是显式门禁。旧 `test` 继续跑旧测试 + R2 测试（`r2Test` 是过滤后的快跑）。

### 5.8 基准源集与 `r2Bench`（P142 提供 main）

```kotlin
val bench = sourceSets.create("rtsBench") {
    java.srcDir("src/rtsBench/java")
}
dependencies {
    add("rtsBenchImplementation", "com.google.code.gson:gson:2.2.4")
}
bench.compileClasspath = pureOutputs + configurations["rtsBenchCompileClasspath"]
bench.runtimeClasspath = bench.output + pureOutputs + configurations["rtsBenchRuntimeClasspath"]

tasks.register<JavaExec>("r2Bench") {
    group = "verification"
    description = "Run R2 fixed-input benchmarks (P142)"
    dependsOn(bench.classesTaskName)
    classpath = bench.runtimeClasspath
    mainClass.set("com.gtnhrts.rts.bench.RtsBenchmarkMain")
    javaLauncher = javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(17)
    }
}
```

P001 不创建 `RtsBenchmarkMain`；P142 在其写集内创建。`r2Bench` 在 P142 之前执行会报 main 不存在，属预期，**不要**用 `/rts2` 或 `/tick` 等无关方式绕过。

## 6. 实现规格与验证点

1. `rtsApi` 的编译 classpath 只有 JDK；若 JUnit/Jabel 插件需要，由 Gradle 自己加；不得意外继承 `compileClasspath` 的 MC/Forge。用 `ScaffoldSmokeTest` 断言 `Class.forName("net.minecraft.item.ItemStack")` 抛 `ClassNotFoundException`。
2. `rtsCore`/`rtsAutoCore`/`rtsArchCore`/`rtsUiCore`/`rtsUiKit` 不得出现 `net.minecraft.*`/`cpw.mods.*`/`net.minecraftforge.*`/`org.lwjgl.*`（P016 ArchUnit 最终守；P001 先靠 classpath 无 MC）。
3. `rtsAutomation`/`rtsArchitect`/`rtsUi`/`rtsAddons` 必须有 MC；`ScaffoldMcTest` 在 `r2Test` 里能实例化 `new net.minecraft.util.ResourceLocation("gtnhrts", "scaffold")` 并断言 `toString()`，证明 MC classpath 可用。
4. `main.compileClasspath` 含模块输出；旧 `GtnhRtsMod` 未改也不报错。`test` 能看到 R2 测试。
5. `jar` 同时含 `com/gtnhrts/GtnhRtsMod.class` 与 `com/gtnhrts/rts/api/package-info.class`；manifest 至少有旧两个 Mixin 配置，若新增 `mixins.gtnhrts.rts.*.json` 则自动出现。
6. `reobfJar`：P001 需手工验证 `jar tf build/libs/gtnhrts-<VERSION>.jar | Select-String 'com/gtnhrts/rts/'` 有输出；`javap -classpath build/libs/gtnhrts-<VERSION>.jar -p com.gtnhrts.rts.api...` 观察方法名（若尚无方法，用 `GtnhRtsMod` 对比）。真正 R2 类重映射复验由 P016/P148 做。
7. 不改变 `VERSION`、不打包/安装、不改旧测试。

## 7. 算法与难点预置

无业务算法。构建难点是“顺序/类路径”：

- 源集必须在 `jar` 配置之前创建；`dependencies.gradle` 在插件应用时先执行，不能把 `rts*` 依赖写进去；所以 Gson/JUnit 依赖写在 `build.gradle.kts`（§5.3/§5.6/§5.8）。
- `rtsPureTest` 的 `compileClasspath` 是**替换**为纯输出 + 自己的 configuration，不是 `+=` 默认 classpath；绝不能包含 `configurations["compileClasspath"]` 或 `sourceSets.main.output`。
- `r2Test` 复用 `sourceSets["test"]`，不是新测试源集；过滤 `com.gtnhrts.rts.*`。
- `main`/`test` 的 `compileClasspath`/`runtimeClasspath` 要在源集输出存在后追加；Gradle 的 FileCollection 会自动带 task 依赖。
- 动态 manifest 用 `fileTree(...).files`；在配置期收集，新增文件在下一次 Gradle 配置时生效。
- 如 RFG 源集名变化（`patchedMc` 等 `findByName` 为 null），先报告 `BLOCKED`；不要自己改 RFG 版本或硬编码路径。

## 8. 边界条件表

| 情况 | 输入/操作 | 期望 | 测试/验证 |
|---|---|---|---|
| 纯测试 classpath 无 MC | `rtsPureTest` 运行 `Class.forName("net.minecraft.item.ItemStack")` | `ClassNotFoundException` | `ScaffoldSmokeTest.pureClasspathHasNoMinecraft` |
| MC 测试 classpath 有 MC | `r2Test` 运行 `new ResourceLocation(...)` | 成功，字符串 `gtnhrts:scaffold` | `ScaffoldMcTest.minecraftClasspathAvailable` |
| 纯源集误引 MC | 在 `src/rtsCore` 写 `import net.minecraft...` 后编译 | 编译失败（不应靠运行时才发现） | P016 ArchUnit + 手工试编译 |
| 模块输出不进 JAR | 构建后 `jar tf` | 缺 `com/gtnhrts/rts/**` 即失败 | §10 命令 |
| 模块输出不进 dev run | `runClient`/运行测试 | 看不到 R2 类；P001 断言 main/test classpath 含输出 | P014 启动 smoke |
| 旧构建被破坏 | `.\gradlew.bat test` | 旧测试仍运行；不因 R2 源集缺包失败 | 本包/P016 |
| 纯测试被 MC 污染 | 把 `configurations["compileClasspath"]` 误加到 pureTest | `ScaffoldSmokeTest` 失败 | 同上 |
| `r2Test` 跑到旧测试 | 过滤器外旧类 | 不运行旧 `com.gtnhrts.*` | 测试日志类名 |
| 动态 Mixin manifest | 新增 `mixins.gtnhrts.rts.test.json` 后构建 | manifest 含该文件名 | `jar tf` + `unzip -p ... META-INF/MANIFEST.MF` |
| 非 ASCII 路径 | 在含非 ASCII 字符的工作目录直接跑 `r2Test` | 可能 worker/argfile 失败；改用纯 ASCII 工作副本/映射路径后通过 | 记录实际环境，不写死个人路径 |
| 空源集 | 仅 package-info 的源集 | 正常编译/合并 | 构建 |
| P142 前跑 r2Bench | 任务执行 | 报 main 类不存在（预期）；不纳入 CI | 不运行 |

## 9. 施工步骤

1. 在 `build.gradle.kts` 追加 §5.1–§5.8；替换旧 `jar` 块；确认 Kotlin 编译通过（`.\gradlew.bat tasks`）。
2. 创建 §4.2 的 package-info 与两个冒烟测试。
3. 在项目根（必要时改用纯 ASCII 工作副本/映射路径）运行 `rtsPureTest`；确认 `ScaffoldSmokeTest` 通过、无 MC。
4. 运行 `r2Test --tests "com.gtnhrts.rts.scaffold.*"`；确认 MC 类可用。
5. 运行 `jar`；检查 JAR 内容与 manifest。
6. 运行旧 `test --tests "*PureClientAndCacheTest"`（或最小旧测试）确认旧构建未破坏；不要求跑全量。
7. 记录实际命令/输出，提交 PR。

## 10. 验证（可复制）

> 在项目根执行；若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本/映射路径重跑并记录。

```powershell
.\gradlew.bat compileRtsApiJava compileRtsCoreJava compileRtsAutoCoreJava compileRtsArchCoreJava compileRtsUiCoreJava compileRtsUiKitJava --console=plain
.\gradlew.bat compileRtsAutomationJava compileRtsArchitectJava compileRtsUiJava compileRtsAddonsJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.scaffold.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.scaffold.*" --console=plain
.\gradlew.bat jar --console=plain
jar tf build/libs/gtnhrts-0.1.15.1.jar | Select-String "com/gtnhrts/rts/"
```
（JAR 名按当前 `VERSION`；P001 不改版本。）

期望：前两条 `BUILD SUCCESSFUL`；`rtsPureTest` 1 个测试通过；`r2Test` 1 个测试通过；`jar` 成功且输出含 `com/gtnhrts/rts/api/package-info.class` 等。若 `reobf` 产物名不同，以 `build/libs` 实际为准并在 PR 记录。

**本包不做实机验证**；`runClient` smoke 属于 P014。

## 11. GitHub 交付

- 分支：`pkg/P001-build-scaffold`。
- 提交：`build(r2): add isolated source sets and headless R2 test tasks`。
- PR 标题：`[P001] 构建与源集骨架`。
- 标签：`r2` `wave-0` `priority-p0` `module-main`；里程碑 `R2 W0`。
- 正文：写集、两条关键 classpath 决策、`jar tf` 输出、已知风险（RFG 源集名、非 ASCII 路径）。

## 12. 红线与回执

- 不得改 `settings.gradle.kts`/`gradle.properties`/`dependencies.gradle`/`addon.gradle`；不得改旧源码/旧测试；不得新增依赖或换 Gson/JUnit 版本。
- 不得把 `rtsPureTest` 放在 MC classpath 上“让它过”；发现纯模块意外引用 MC → 停工报告。
- 若 RFG source set 名或 `patchedMc` 等不匹配，`BLOCKED`，附 `.\gradlew.bat tasks`/错误输出；不要自行升级 GTNHGradle/RFG。
- 若 `rtsPureTest` 在中文路径失败：改用纯 ASCII 工作副本/映射路径复跑并记录；不要把环境问题写成测试通过。
- 回执：`DONE/DONE_WITH_CAVEAT/BLOCKED`、实际修改文件、命令与输出、JAR 内容检查、未解决项。不要修改本包之外的 CI/发布文件。
