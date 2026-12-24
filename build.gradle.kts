plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

val rtsVersion = providers.gradleProperty("rtsPackageVersion")
    .orElse(providers.fileContents(layout.projectDirectory.file("VERSION")).asText.map { it.trim() })
    .get()
extra["modVersion"] = rtsVersion
version = rtsVersion

tasks.processResources { inputs.property("rtsPackageVersion", rtsVersion) }

sourceSets {
    // 物品栈和 NBT 兼容性测试单独存放，仍由同一个 test 任务编译并运行。
    named("test") {
        java.srcDir("src/minecraftTest/java")
    }
    named("main") {
        java.srcDirs("src/main/java", "src/uiCore/java", "src/uiKit/java")
        java.exclude(
            "com/gtnhrts/building/topdown/compat/jei/**",
            "com/gtnhrts/building/topdown/compat/refinedstorage/**",
            "com/gtnhrts/building/topdown/mixin/RecipeRegistryOverlayTransferMixin.java",
            "com/gtnhrts/building/topdown/bootstrap/RtsMixinConfigLoader.java",
            "com/gtnhrts/building/topdown/bootstrap/RtsLateMixinConfigLoader.java",
        )
    }
}

tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "500"))
}

tasks.named<org.gradle.jvm.tasks.Jar>("sourcesJar") {
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
}

// RFG 的编译输入：现有 compileClasspath + RFG 自己的生成源集（若存在）。
val rfgMcOwnOutputs = listOf("patchedMc", "mcLauncher", "injectedTags", "injectedInterfaces")
    .mapNotNull { sourceSets.findByName(it)?.output }
val rfgMcCompile = files(configurations["compileClasspath"], rfgMcOwnOutputs)

fun r2Module(name: String, mcVisible: Boolean, vararg localDeps: String) {
    val ss = sourceSets.create(name) {
        java.srcDir("src/$name/java")
    }
    val local = localDeps.map { sourceSets[it].output }
    if (mcVisible) {
        // Jabel's javac plugin and its runtime dependencies live on main's annotationProcessor path.
        configurations.named("${name}AnnotationProcessor").configure {
            extendsFrom(configurations["annotationProcessor"])
        }
        ss.compileClasspath = files(ss.compileClasspath, rfgMcCompile, local)
    } else {
        ss.compileClasspath = files(ss.compileClasspath, local)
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

// P001 modules contain package-info.java placeholders; keep their package-info.class in the JAR.
listOf("rtsApi", "rtsCore", "rtsAutoCore", "rtsArchCore", "rtsUiCore", "rtsUiKit",
    "rtsAutomation", "rtsArchitect", "rtsUi", "rtsAddons").forEach { name ->
    tasks.named<org.gradle.api.tasks.compile.JavaCompile>(
        "compile${name.replaceFirstChar { it.uppercase() }}Java"
    ) {
        options.compilerArgs.add("-Xpkginfo:always")
    }
}

// 运行期由 MC 提供 Gson；编译/纯测试只允许 2.2.4 兼容 API。rtsApi 不依赖 Gson。
listOf("rtsCore", "rtsAutoCore", "rtsArchCore", "rtsUiCore", "rtsUiKit").forEach { name ->
    dependencies.add("${name}Implementation", "com.google.code.gson:gson:2.2.4")
}

val mainSs = sourceSets["main"]
mainSs.compileClasspath = files(mainSs.compileClasspath, r2ModuleOutputs)
mainSs.runtimeClasspath = files(mainSs.runtimeClasspath, r2ModuleOutputs)

val testSs = sourceSets["test"]
testSs.compileClasspath = files(testSs.compileClasspath, r2ModuleOutputs)
testSs.runtimeClasspath = files(testSs.runtimeClasspath, r2ModuleOutputs)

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
    add("rtsPureTestImplementation", "com.tngtech.archunit:archunit-junit5:1.3.0")
    add("rtsPureTestRuntimeOnly", "org.junit.platform:junit-platform-launcher:1.10.2")
}
pureTest.compileClasspath = files(pureOutputs, configurations["rtsPureTestCompileClasspath"])
pureTest.runtimeClasspath = files(pureTest.output, pureOutputs, configurations["rtsPureTestRuntimeClasspath"])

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

val bench = sourceSets.create("rtsBench") {
    java.srcDir("src/rtsBench/java")
}
dependencies {
    add("rtsBenchImplementation", "com.google.code.gson:gson:2.2.4")
}
bench.compileClasspath = files(pureOutputs, configurations["rtsBenchCompileClasspath"])
bench.runtimeClasspath = files(bench.output, pureOutputs, configurations["rtsBenchRuntimeClasspath"])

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

// The P001 modules currently contain only package-info.java placeholders. javac omits
// package-info.class for unannotated packages unless explicitly requested, so ask it to
// emit those descriptors; this keeps the single-JAR merge verifiable before P002 adds types.
tasks.withType<JavaCompile>().configureEach {
    if (name.startsWith("compileRts") && name != "compileRtsBenchJava") {
        options.compilerArgs.add("-Xpkginfo:always")
    }
}
