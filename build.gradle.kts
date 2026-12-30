plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

val rtsVersion = providers.gradleProperty("rtsPackageVersion")
    .orElse(providers.fileContents(layout.projectDirectory.file("VERSION")).asText.map { it.trim() })
    .get()
extra["modVersion"] = rtsVersion
version = rtsVersion

tasks.processResources { inputs.property("rtsPackageVersion", rtsVersion) }

// Minecraft 容器模拟会跨用例持有大量方块、配方和点击记录。分批释放测试进程。
tasks.test {
    maxHeapSize = "1g"
    forkEvery = 120
}

tasks.withType<org.gradle.language.jvm.tasks.ProcessResources>().configureEach {
    filteringCharset = "UTF-8"
}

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
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "500"))
}

tasks.named<org.gradle.jvm.tasks.Jar>("jar") {
    // 开发入口随主源码编译，供开发客户端和单测使用。
    exclude("com/gtnhrts/dev/**")
    // 旧版图标只留在源码中。打包时也排除增量构建残留的旧资源。
    exclude("assets/gtnhrts/textures/cozy/icons/**", "assets/gtnhrts/textures/gui/commander/**")
    manifest {
        attributes["MixinConfigs"] = "mixins.gtnhrts.json,mixins.rtsbuilding_gtnh_early.json"
    }
}

tasks.named<org.gradle.jvm.tasks.Jar>("sourcesJar") {
    exclude("com/gtnhrts/dev/**")
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
}
