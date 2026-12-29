package com.gtnhrts.rts.test.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * P016 §4 source gate ① / C10 §1 and the bounded W1a receipt-observer exception: only the main
 * Forge shell may carry Forge annotations or event infrastructure, and {@code @Mixin} is allowed
 * only under {@code src/main/java/com/gtnhrts/forge/mixin/<area>/} where it backs a declared
 * {@code mixins.gtnhrts.rts.<area>.json} config (C10:44 permits {@code forge/mixin/<area>}; the
 * read-only click receipt observer is the only sanctioned use). Source comments are stripped by
 * {@link ArchTestSupport}; regex literals here use escapes so this test never matches itself.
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
    private static final Pattern MIXIN_ANNOTATION = Pattern.compile("@\\s*Mixin\\b");
    private static final Pattern SIDED_PROXY = Pattern.compile("@\\s*SidedProxy\\b");
    private static final Pattern PACKAGE_DECLARATION = Pattern.compile(
            "(?m)^\\s*package\\s+([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)\\s*;");
    private static final Pattern MIXIN_AREA_PATH = Pattern.compile(
            "^src/main/java/com/gtnhrts/forge/mixin/([a-z0-9_]+)/.+\\.java$");
    private static final Pattern MIXIN_CONFIG_NAME = Pattern.compile(
            "^mixins\\.gtnhrts\\.rts\\.([a-z0-9_]+)\\.json$");
    private static final Pattern CLASS_ENTRY = Pattern.compile(
            "[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*");
    private static final String MIXIN_ROOT = "src/main/java/com/gtnhrts/forge/mixin/";
    private static final String REFMAP = "mixins.gtnhrts.refmap.json";

    private static final List<String> BASELINE_MOD_FILES = List.of(
            "src/main/java/com/gtnhrts/GtnhRtsMod.java");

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
                "P016-ARCH-FORGE-07 forge/** may not add SidedProxy shells", SIDED_PROXY, forgeSources, root);
        // C10:44 permits forge/mixin/<area> only; every other source file in the Forge shell (and the
        // rest of src/main/java) must stay free of @Mixin.
        List<Path> outsideAllowedArea = new ArrayList<>();
        for (Path source : ArchTestSupport.javaFiles(root.resolve("src/main/java"))) {
            if (!isAllowedMixinPath(root, source)) outsideAllowedArea.add(source);
        }
        assertTrue(!outsideAllowedArea.isEmpty(), "src/main/java must contain baseline non-mixin sources");
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-FORGE-07 Mixin annotation is allowed only under forge/mixin/<area>/",
                MIXIN_ANNOTATION, outsideAllowedArea, root);
    }

    /**
     * The bounded C10:44 exception is only credible when config and classes agree: every
     * {@code mixins.gtnhrts.rts.<area>.json} must declare the fixed RFG refmap/compatibility settings,
     * list real {@code @Mixin} classes of its own package under {@code forge/mixin/<area>/}, and every
     * such class must be listed exactly once. Orphans, duplicates, path escapes or drifted packages
     * fail the gate instead of silently disabling the observer at runtime.
     */
    @Test
    void mixinConfigsAndAllowedMixinClassesStayConsistent() {
        Path root = ArchTestSupport.projectRoot();
        List<Path> configs = mixinConfigs(root);
        List<Path> mixinSources = new ArrayList<>();
        for (Path source : ArchTestSupport.javaFiles(root.resolve("src/main/java"))) {
            if (!isAllowedMixinPath(root, source)) continue;
            if (MIXIN_ANNOTATION.matcher(ArchTestSupport.stripComments(ArchTestSupport.readUtf8(source))).find()) {
                mixinSources.add(source);
            }
        }
        assertFalse(configs.isEmpty(),
                "P016-ARCH-MIXIN-01 expected at least one mixins.gtnhrts.rts.<area>.json for the W1a receipt observer");
        assertFalse(mixinSources.isEmpty(),
                "P016-ARCH-MIXIN-01 expected at least one Mixin-annotated class under forge/mixin/<area>/");

        List<String> violations = new ArrayList<>();
        Set<String> listed = new LinkedHashSet<>();
        Map<String, String> areaByConfig = new TreeMap<>();
        for (Path config : configs) {
            String relative = ArchTestSupport.relative(root, config);
            Matcher nameMatcher = MIXIN_CONFIG_NAME.matcher(config.getFileName().toString());
            if (!nameMatcher.matches()) {
                violations.add(relative + ": config name must match mixins.gtnhrts.rts.<area>.json");
                continue;
            }
            String area = nameMatcher.group(1);
            areaByConfig.put(area, relative);
            JsonObject json;
            try (Reader reader = Files.newBufferedReader(config)) {
                JsonElement parsed = new JsonParser().parse(reader);
                if (!parsed.isJsonObject()) {
                    violations.add(relative + ": root must be a JSON object");
                    continue;
                }
                json = parsed.getAsJsonObject();
            } catch (IOException | RuntimeException invalid) {
                violations.add(relative + ": unreadable mixin config (" + invalid.getClass().getSimpleName() + ")");
                continue;
            }
            String packageName = stringField(json, "package", relative, violations);
            String expectedPackagePrefix = "com.gtnhrts.forge.mixin." + area;
            if (packageName != null && !packageName.equals(expectedPackagePrefix)
                    && !packageName.startsWith(expectedPackagePrefix + ".")) {
                violations.add(relative + ": package " + packageName + " must be " + expectedPackagePrefix
                        + " (or a subpackage) for area " + area);
            }
            String refmap = stringField(json, "refmap", relative, violations);
            if (refmap != null && !REFMAP.equals(refmap)) {
                violations.add(relative + ": refmap must be " + REFMAP + " (RFG mixin refmap), found " + refmap);
            }
            String compatibility = stringField(json, "compatibilityLevel", relative, violations);
            if (compatibility != null && !"JAVA_8".equals(compatibility)) {
                violations.add(relative + ": compatibilityLevel must be JAVA_8, found " + compatibility);
            }
            String minVersion = stringField(json, "minVersion", relative, violations);
            if (minVersion != null && !"0.8.5-GTNH".equals(minVersion)) {
                violations.add(relative + ": minVersion must be 0.8.5-GTNH, found " + minVersion);
            }
            JsonElement required = json.get("required");
            if (required == null || !required.isJsonPrimitive() || !required.getAsJsonPrimitive().isBoolean()) {
                violations.add(relative + ": required must be a JSON boolean");
            }
            int entries = 0;
            for (String side : List.of("mixins", "client", "server")) {
                JsonElement list = json.get(side);
                if (list == null) continue;
                if (!list.isJsonArray()) {
                    violations.add(relative + ": " + side + " must be a JSON array");
                    continue;
                }
                JsonArray array = list.getAsJsonArray();
                for (JsonElement element : array) {
                    entries++;
                    if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                        violations.add(relative + ": " + side + " entries must be class-name strings");
                        continue;
                    }
                    String entry = element.getAsString();
                    if (!CLASS_ENTRY.matcher(entry).matches()) {
                        violations.add(relative + ": invalid class entry '" + entry + "' in " + side);
                        continue;
                    }
                    if (packageName == null || !packageName.startsWith(expectedPackagePrefix)) continue;
                    String fullName = packageName + "." + entry;
                    Path classFile = root.resolve("src/main/java").resolve(packageName.replace('.', '/'))
                            .resolve(entry.replace('.', '/') + ".java");
                    String classRelative = ArchTestSupport.relative(root, classFile);
                    if (!classRelative.startsWith(MIXIN_ROOT + area + "/")) {
                        violations.add(relative + ": " + side + " entry " + entry + " resolves outside forge/mixin/"
                                + area + "/ -> " + classRelative);
                        continue;
                    }
                    if (!Files.isRegularFile(classFile)) {
                        violations.add(relative + ": " + side + " entry " + fullName + " has no source file at "
                                + classRelative);
                        continue;
                    }
                    String code = ArchTestSupport.stripComments(ArchTestSupport.readUtf8(classFile));
                    Matcher declared = PACKAGE_DECLARATION.matcher(code);
                    if (!declared.find() || !declared.group(1).equals(packageName)) {
                        violations.add(classRelative + ": declared package must match config package " + packageName);
                    }
                    if (!MIXIN_ANNOTATION.matcher(code).find()) {
                        violations.add(classRelative + ": listed in " + relative + " but carries no Mixin annotation");
                    }
                    if (!listed.add(fullName)) {
                        violations.add(relative + ": " + fullName + " is listed more than once across mixin configs");
                    }
                }
            }
            if (entries == 0) {
                violations.add(relative + ": mixin config lists no classes (dead config)");
            }
        }
        for (Path source : mixinSources) {
            String relative = ArchTestSupport.relative(root, source);
            Matcher areaMatcher = MIXIN_AREA_PATH.matcher(relative);
            if (!areaMatcher.matches()) {
                violations.add(relative + ": Mixin class must live under forge/mixin/<area>/");
                continue;
            }
            String area = areaMatcher.group(1);
            String code = ArchTestSupport.stripComments(ArchTestSupport.readUtf8(source));
            Matcher declared = PACKAGE_DECLARATION.matcher(code);
            if (!declared.find()) {
                violations.add(relative + ": missing package declaration");
                continue;
            }
            String fileName = source.getFileName().toString();
            String fullName = declared.group(1) + "." + fileName.substring(0, fileName.length() - ".java".length());
            if (!listed.contains(fullName)) {
                violations.add(relative + ": Mixin class " + fullName + " is not listed in "
                        + "mixins.gtnhrts.rts." + area + ".json");
            }
            if (!areaByConfig.containsKey(area)) {
                violations.add(relative + ": no mixins.gtnhrts.rts." + area + ".json config exists for this area");
            }
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-MIXIN-01 mixin configs and forge/mixin/<area>/ classes must agree",
                        violations));
    }

    private static List<Path> mixinConfigs(Path root) {
        Path resources = root.resolve("src/main/resources");
        if (!Files.isDirectory(resources)) return List.of();
        try (Stream<Path> stream = Files.walk(resources)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> MIXIN_CONFIG_NAME.matcher(path.getFileName().toString()).matches())
                    .sorted()
                    .toList();
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to enumerate mixin configs", failure);
        }
    }

    private static String stringField(JsonObject json, String field, String relative, List<String> violations) {
        JsonElement element = json.get(field);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()
                || element.getAsString().isBlank()) {
            violations.add(relative + ": " + field + " must be a non-empty string");
            return null;
        }
        return element.getAsString();
    }

    private static boolean isAllowedMixinPath(Path root, Path source) {
        return MIXIN_AREA_PATH.matcher(ArchTestSupport.relative(root, source)).matches();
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
