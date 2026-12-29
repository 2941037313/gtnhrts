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

tasks.named<org.gradle.jvm.tasks.Jar>("jar") {
    manifest {
        attributes["MixinConfigs"] = "mixins.gtnhrts.json,mixins.rtsbuilding_gtnh_early.json"
    }
    // 把 sqlite-jdbc（本地 libs/ 里的 jar）嵌进模组 jar：工作排注册表 RowRegistry 用（简单 SQLite 存储）。
    from(configurations.runtimeClasspath.get().filter { it.name.startsWith("sqlite-jdbc") }.map { zipTree(it) }) {
        exclude("META-INF/MANIFEST.MF")
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
        exclude("module-info.class")
    }
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
}

tasks.named<org.gradle.jvm.tasks.Jar>("sourcesJar") {
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
}
