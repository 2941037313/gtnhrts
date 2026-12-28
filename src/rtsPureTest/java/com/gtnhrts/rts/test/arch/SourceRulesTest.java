package com.gtnhrts.rts.test.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * P016 §4 source gate ②–⑤ / C10 §5. All checks read repository text only; comments are stripped
 * before regex matching while string literals are intentionally still inspected.
 */
public final class SourceRulesTest {

    private static final Pattern OLD_IMPORT_RTS_ONLY = Pattern.compile(
            "(?m)^[ \\t]*import\\s+(?:static\\s+)?com\\.gtnhrts\\.(?!rts\\.(?:[A-Za-z_$]|$))");
    private static final Pattern OLD_IMPORT_RTS_OR_OWN_FORGE = Pattern.compile(
            "(?m)^[ \\t]*import\\s+(?:static\\s+)?com\\.gtnhrts\\."
                    + "(?!rts\\.(?:[A-Za-z_$]|$))(?!forge\\.(?:[A-Za-z_$]|$))");
    private static final Pattern GSON_JSON_PARSER_NEW_API = Pattern.compile(
            "\\bJsonParser\\s*(?:\\(\\s*\\))?\\s*\\.\\s*(?:parseString|parseReader)\\s*\\(");
    private static final Pattern GSON_AS_MAP_API = Pattern.compile("\\.\\s*asMap\\s*\\(");
    private static final Pattern GSON_TO_JSON_TREE_API = Pattern.compile("\\btoJsonTree\\s*\\(");
    private static final Pattern CONSOLE_WRITE = Pattern.compile("\\bSystem\\s*\\.\\s*(?:out|err)\\b");
    private static final Pattern PACKAGE_DECLARATION = Pattern.compile(
            "(?m)^\\s*package\\s+([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*)\\s*;");
    private static final Pattern CENTRAL_MANIFEST_NAME = Pattern.compile(
            "^(?:modules|commands|pages)\\.(?:json|ya?ml|toml|csv|txt)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern MODULE_CONFIG_KEY_CONCAT = Pattern.compile(
            "\"rts\\.core\\.module\\.\"\\s*\\+");
    private static final Pattern MODULE_CONFIG_KEY_LITERAL = Pattern.compile(
            "\"rts\\.core\\.module\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*\\.enabled\"");

    private static final Map<String, String> PACKAGE_PREFIXES = new LinkedHashMap<>();

    static {
        PACKAGE_PREFIXES.put("src/rtsApi/java", "com.gtnhrts.rts.api");
        PACKAGE_PREFIXES.put("src/rtsCore/java", "com.gtnhrts.rts.core");
        PACKAGE_PREFIXES.put("src/rtsAutoCore/java", "com.gtnhrts.rts.autocore");
        PACKAGE_PREFIXES.put("src/rtsArchCore/java", "com.gtnhrts.rts.archcore");
        PACKAGE_PREFIXES.put("src/rtsUiCore/java", "com.gtnhrts.rts.ui.core");
        PACKAGE_PREFIXES.put("src/rtsUiKit/java", "com.gtnhrts.rts.ui.kit");
        PACKAGE_PREFIXES.put("src/rtsAutomation/java", "com.gtnhrts.rts.automation");
        PACKAGE_PREFIXES.put("src/rtsArchitect/java", "com.gtnhrts.rts.architect");
        PACKAGE_PREFIXES.put("src/rtsUi/java", "com.gtnhrts.rts.ui");
        PACKAGE_PREFIXES.put("src/rtsAddons/java", "com.gtnhrts.rts.addons");
        PACKAGE_PREFIXES.put("src/rtsPureTest/java", "com.gtnhrts.rts.test");
        PACKAGE_PREFIXES.put("src/rtsBench/java", "com.gtnhrts.rts.bench");
        PACKAGE_PREFIXES.put("src/main/java", "com.gtnhrts");
        PACKAGE_PREFIXES.put("src/test/java", "com.gtnhrts");
        PACKAGE_PREFIXES.put("src/minecraftTest/java", "com.gtnhrts");
    }

    @Test
    void r2RootsNeverImportLegacyCodeOrMain() {
        Path root = ArchTestSupport.projectRoot();
        for (String sourceRoot : ArchTestSupport.R2_ALL_JAVA_ROOTS) {
            List<Path> files = ArchTestSupport.javaFiles(root.resolve(sourceRoot));
            Pattern pattern = sourceRoot.equals("src/main/java/com/gtnhrts/forge")
                    ? OLD_IMPORT_RTS_OR_OWN_FORGE : OLD_IMPORT_RTS_ONLY;
            ArchTestSupport.assertNoPattern(
                    "P016-ARCH-IMPORT-01 " + sourceRoot
                            + " may import only R2 namespaces (com.gtnhrts.rts.*); forge own-namespace allowed only in main forge",
                    pattern, files, root);
        }
    }

    @Test
    void allR2RootsAvoidGsonApisNewerThan224() {
        Path root = ArchTestSupport.projectRoot();
        List<Path> all = filesIn(root, ArchTestSupport.R2_ALL_JAVA_ROOTS);
        assertFalse(all.isEmpty());
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-GSON-01 JsonParser.parseString/parseReader requires a newer Gson than 2.2.4",
                GSON_JSON_PARSER_NEW_API, all, root);
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-GSON-02 JsonObject.asMap is not available in Gson 2.2.4",
                GSON_AS_MAP_API, all, root);
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-GSON-03 toJsonTree is not part of the frozen 2.2.4-compatible usage",
                GSON_TO_JSON_TREE_API, all, root);
    }

    @Test
    void r2ProductionSourcesDoNotWriteToStandardOutOrError() {
        Path root = ArchTestSupport.projectRoot();
        List<Path> production = filesIn(root, ArchTestSupport.R2_PRODUCTION_ROOTS);
        assertTrue(production.size() > 500, "Expected production R2 sources, found " + production.size());
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-CONSOLE-01 R2 production sources must use the injected logger/diagnostic sink, not System out/err",
                CONSOLE_WRITE, production, root);
    }

    @Test
    void everySourceFileMatchesItsDirectoryDerivedPackageAndC10RootPrefix() {
        Path root = ArchTestSupport.projectRoot();
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, String> entry : PACKAGE_PREFIXES.entrySet()) {
            String sourceRoot = entry.getKey();
            String requiredPrefix = entry.getValue();
            Path rootDirectory = root.resolve(sourceRoot);
            for (Path file : ArchTestSupport.javaFiles(rootDirectory)) {
                String relative = ArchTestSupport.relative(root, file);
                String code = ArchTestSupport.stripComments(ArchTestSupport.readUtf8(file));
                Matcher matcher = PACKAGE_DECLARATION.matcher(code);
                if (!matcher.find()) {
                    violations.add(relative + ":1 missing package declaration");
                    continue;
                }
                String declared = matcher.group(1);
                String relativeDirectory = ArchTestSupport.relative(rootDirectory, file.getParent());
                String directoryPackage = relativeDirectory.replace('/', '.');
                int line = 1 + count(code, '\n', matcher.start());
                boolean prefixOk = declared.equals(requiredPrefix) || declared.startsWith(requiredPrefix + ".");
                if (!declared.equals(directoryPackage) || !prefixOk) {
                    violations.add(relative + ":" + line + " declared=" + declared + " expectedDir="
                            + directoryPackage + " requiredRootPrefix=" + requiredPrefix);
                }
            }
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-PACKAGE-01 package/source-root mismatch", violations));
        assertTrue(Files.isRegularFile(root.resolve("src/main/java/com/gtnhrts/GtnhRtsMod.java")));
        assertFalse(ArchTestSupport.javaFiles(root.resolve("src/main/java/com/gtnhrts/forge")).isEmpty(),
                "retained forge host sources must exist");
        assertFalse(Files.exists(root.resolve("src/main/java/com/gtnhrts/building")));
        assertFalse(Files.exists(root.resolve("src/main/java/com/gtnhrts/features")));
        assertFalse(Files.exists(root.resolve("src/main/java/com/gtnhrts/api")));
        assertFalse(ArchTestSupport.javaFiles(root.resolve("src/rtsApi/java")).isEmpty());
    }

    @Test
    void mainResourcesContainNoCentralModuleCommandOrPageRegistry() {
        Path root = ArchTestSupport.projectRoot();
        Path resources = root.resolve("src/main/resources");
        assertTrue(Files.isDirectory(resources));
        List<String> violations = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(resources)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                String name = file.getFileName().toString();
                if (CENTRAL_MANIFEST_NAME.matcher(name).matches()) {
                    violations.add(ArchTestSupport.relative(root, file));
                }
            });
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to enumerate src/main/resources", failure);
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-MANIFEST-01 central module/command/page manifests are forbidden", violations));
    }

    @Test
    void repositoryContainsNoGeneratedRuntimeConfigOrSecretMaterial() {
        Path root = ArchTestSupport.projectRoot();
        List<String> violations = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                String relative = ArchTestSupport.relative(root, file);
                if (relative.startsWith(".git/") || relative.startsWith(".gradle/")
                        || relative.startsWith("build/") || relative.startsWith(".agents/")) {
                    return;
                }
                String name = file.getFileName().toString();
                if (name.equals("gtnhrts-r2.cfg")) {
                    violations.add(relative);
                }
            });
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to scan repository for generated runtime config", failure);
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-CONFIG-01 generated gtnhrts-r2.cfg must not be committed", violations));
    }

    @Test
    void moduleEnabledConfigKeysAreDeclaredOnlyByCoreConfigSchema() {
        Path root = ArchTestSupport.projectRoot();
        List<String> violations = new ArrayList<>();
        for (String sourceRoot : ArchTestSupport.R2_PRODUCTION_ROOTS) {
            for (Path file : ArchTestSupport.javaFiles(root.resolve(sourceRoot))) {
                String relative = ArchTestSupport.relative(root, file);
                boolean schemaOwner = relative.endsWith("/core/module/config/CoreConfigSchema.java");
                // Baseline P008 ModuleRegistry holds two pre-existing lookup/diagnostic mirrors of
                // the enabled-key shape (:84 diagnostic field, :253 lookup). They are frozen by
                // P008, so only those two occurrences are tolerated; any third or any new owner fails.
                boolean frozenRegistryMirror = relative.endsWith("/core/module/registry/ModuleRegistry.java");
                String code = ArchTestSupport.stripComments(ArchTestSupport.readUtf8(file));
                Matcher concat = MODULE_CONFIG_KEY_CONCAT.matcher(code);
                int concatCount = 0;
                while (concat.find()) {
                    concatCount++;
                    if (!schemaOwner && !frozenRegistryMirror) {
                        violations.add(relative + ":" + lineOf(code, concat.start())
                                + " constructs rts.core.module.<id>.enabled outside core.module.config");
                    } else if (frozenRegistryMirror && concatCount > 2) {
                        violations.add(relative + ":" + lineOf(code, concat.start())
                                + " new enabled-key construction added beyond the two frozen P008 mirrors");
                    }
                }
                Matcher literal = MODULE_CONFIG_KEY_LITERAL.matcher(code);
                while (literal.find()) {
                    if (!schemaOwner) {
                        violations.add(relative + ":" + lineOf(code, literal.start())
                                + " hard-codes module enabled key " + literal.group());
                    }
                }
            }
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-CONFIG-02 module enabled keys are generated only by CoreConfigSchema",
                        violations));
    }

    @Test
    void r2NeverReferencesTheLegacyRtsCommandRegistry() {
        Path root = ArchTestSupport.projectRoot();
        Pattern legacyRegistry = Pattern.compile("\\bRtsCommand" + "Registry\\b");
        List<Path> all = filesIn(root, ArchTestSupport.R2_ALL_JAVA_ROOTS);
        ArchTestSupport.assertNoPattern(
                "P016-ARCH-LEGACY-01 old RtsCommand" + "Registry must not be referenced by R2",
                legacyRegistry, all, root);
    }

    private static List<Path> filesIn(Path root, List<String> roots) {
        List<Path> files = new ArrayList<>();
        for (String sourceRoot : roots) {
            files.addAll(ArchTestSupport.javaFiles(root.resolve(sourceRoot)));
        }
        return files;
    }

    private static int count(String text, char target, int endExclusive) {
        int count = 0;
        for (int i = 0; i < endExclusive && i < text.length(); i++) {
            if (text.charAt(i) == target) {
                count++;
            }
        }
        return count;
    }

    private static int lineOf(String text, int offset) {
        return 1 + count(text, '\n', offset);
    }
}
