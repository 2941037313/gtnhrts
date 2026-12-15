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
}

tasks.named<org.gradle.jvm.tasks.Jar>("sourcesJar") {
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
}
