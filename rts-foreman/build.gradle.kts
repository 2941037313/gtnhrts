plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

val modVersion = providers.fileContents(layout.projectDirectory.file("VERSION")).asText.map { it.trim() }.get()
version = modVersion
extra["modVersion"] = modVersion

tasks.processResources {
    inputs.property("modVersion", modVersion)
}

// ===== 2026-12-24 merge: gtnhrts kernel build config (copied from .work/gtnhrts-src/build.gradle.kts,
// with its com/gtnhrts paths renamed to com/rtsforeman/legacy) =====
sourceSets {
    named("main") {
        java.srcDirs("src/main/java", "src/uiCore/java", "src/uiKit/java")
        java.exclude(
            "com/rtsforeman/legacy/building/topdown/compat/jei/**",
            "com/rtsforeman/legacy/building/topdown/compat/refinedstorage/**",
            "com/rtsforeman/legacy/building/topdown/mixin/RecipeRegistryOverlayTransferMixin.java",
            "com/rtsforeman/legacy/building/topdown/bootstrap/RtsMixinConfigLoader.java",
            "com/rtsforeman/legacy/building/topdown/bootstrap/RtsLateMixinConfigLoader.java",
        )
    }
}

tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "500"))
}

tasks.named<org.gradle.jvm.tasks.Jar>("jar") {
    manifest {
        // rtsforeman's own config (camera/input mixins) + the legacy kernel's configs (from gtnhrts manifest)
        attributes["MixinConfigs"] = "mixins.rtsforeman.json,mixins.gtnhrts.json,mixins.rtsbuilding_gtnh_early.json"
    }
    // Bundle sqlite-jdbc from libs/ into the mod jar (legacy RowRegistry uses SQLite).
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
