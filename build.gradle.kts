plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

extra["modVersion"] = "0.1.0"
version = "0.1.0"

sourceSets {
    named("main") {
        java.srcDirs("src/main/java", "src/uiCore/java", "src/uiKit/java")
        java.exclude(
            "com/rtsbuilding/rtsbuilding/compat/jei/**",
            "com/rtsbuilding/rtsbuilding/compat/refinedstorage/**",
            "com/rtsbuilding/rtsbuilding/mixin/RecipeRegistryOverlayTransferMixin.java",
            "com/rtsbuilding/rtsbuilding/bootstrap/RtsMixinConfigLoader.java",
            "com/rtsbuilding/rtsbuilding/bootstrap/RtsLateMixinConfigLoader.java",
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
