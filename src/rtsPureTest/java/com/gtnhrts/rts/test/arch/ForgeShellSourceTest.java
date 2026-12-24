package com.gtnhrts.rts.test.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * P016 §4 source gate ① / C10 §1: only the main Forge shell may carry Forge annotations or event
 * infrastructure. Source comments are stripped by {@link ArchTestSupport}; regex literals here
 * use escapes so this test never matches itself.
 */
public final class ForgeShellSourceTest {

    private static final Pattern FORGE_ANNOTATIONS = Pattern.compile(
            "@\\s*(?:Mod|SubscribeEvent|Mixin|SidedProxy)\\b");
    private static final Pattern FML_EVENT_TYPES = Pattern.compile("\\bFML\\w*Event\\b");
    private static final Pattern FORGE_EVENT_BUS = Pattern.compile("MinecraftForge\\s*\\.\\s*EVENT_BUS");
    private static final Pattern FORGE_CONFIG_PACKAGE = Pattern.compile(
            "net\\s*\\.\\s*minecraftforge\\s*\\.\\s*common\\s*\\.\\s*config");
    private static final Pattern TOP_LEVEL_MOD_DECLARATION = Pattern.compile(
            "@\\s*(?:[A-Za-z_$][\\w$]*\\s*\\.\\s*)*Mod\\s*\\(");
    private static final Pattern MIXIN_OR_PROXY = Pattern.compile("@\\s*(?:Mixin|SidedProxy)\\b");

    private static final List<String> BASELINE_MOD_FILES = List.of(
            "src/main/java/com/gtnhrts/GtnhRtsMod.java",
            "src/main/java/com/gtnhrts/building/topdown/BuildingModule.java");

    @Test
    void nonMainRtsRootsContainNoForgeAnnotationsEventsOrForgeConfig() {
        Path root = ArchTestSupport.projectRoot();
        List<Path> sources = new ArrayList<>();
        for (Path sourceRoot : nonMainRtsRoots(root)) {
            sources.addAll(ArchTestSupport.javaFiles(sourceRoot));
        }
        assertTrue(sources.size() > 100, "Expected the R2 source sets to be present, only found " + sources.size());
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-FORGE-01 non-main R2 sources must not declare Forge annotations/events",
                FORGE_ANNOTATIONS, sources, root);
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-FORGE-02 non-main R2 sources must not reference FML event types",
                FML_EVENT_TYPES, sources, root);
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-FORGE-03 non-main R2 sources must not touch the Forge event bus",
                FORGE_EVENT_BUS, sources, root);
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-FORGE-04 non-main R2 sources must not use Forge configuration",
                FORGE_CONFIG_PACKAGE, sources, root);
    }

    @Test
    void repositoryHasExactlyTheTwoBaselineTopLevelModDeclarations() {
        Path root = ArchTestSupport.projectRoot();
        List<Path> allJava = ArchTestSupport.javaFiles(root.resolve("src"));
        assertTrue(allJava.size() > 1000, "Expected the complete repository source tree");
        List<ArchTestSupport.Finding> findings = ArchTestSupport.find(TOP_LEVEL_MOD_DECLARATION, allJava, root);
        Map<String, Integer> perFile = new LinkedHashMap<>();
        for (ArchTestSupport.Finding finding : findings) {
            perFile.merge(finding.file(), 1, Integer::sum);
        }
        List<String> evidence = findings.stream()
                .map(finding -> finding.file() + ":" + finding.line() + " " + finding.text())
                .toList();
        assertEquals(BASELINE_MOD_FILES.size(), findings.size(),
                "P016-ARCH-FORGE-05 only baseline GtnhRtsMod and legacy rtsbuilding may declare a mod: " + evidence);
        assertEquals(BASELINE_MOD_FILES, new ArrayList<>(perFile.keySet()),
                "P016-ARCH-FORGE-05 unexpected or missing mod declaration owner: " + evidence);
        for (String baseline : BASELINE_MOD_FILES) {
            assertEquals(1, perFile.get(baseline), "P016-ARCH-FORGE-05 duplicate declaration in " + baseline);
        }
    }

    @Test
    void forgeShellNeverAddsModMixinOrSidedProxyDeclarations() {
        Path root = ArchTestSupport.projectRoot();
        List<Path> forgeSources = ArchTestSupport.javaFiles(root.resolve("src/main/java/com/gtnhrts/forge"));
        assertTrue(!forgeSources.isEmpty(), "Forge shell source directory must exist");
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-FORGE-06 forge/** may not declare a new mod", TOP_LEVEL_MOD_DECLARATION, forgeSources, root);
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-FORGE-07 forge/** may not add Mixin or SidedProxy shells",
                MIXIN_OR_PROXY, forgeSources, root);
    }

    private static List<Path> nonMainRtsRoots(Path root) {
        Path src = root.resolve("src");
        try (Stream<Path> children = Files.list(src)) {
            return children
                    .filter(Files::isDirectory)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith("rts") && Files.isDirectory(path.resolve("java"));
                    })
                    .map(path -> path.resolve("java"))
                    .sorted()
                    .toList();
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to enumerate src/rts* roots", failure);
        }
    }
}
