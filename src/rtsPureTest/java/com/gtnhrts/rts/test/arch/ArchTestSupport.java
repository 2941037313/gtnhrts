package com.gtnhrts.rts.test.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Read-only helpers for the P016 architecture tests. These self-tests are part of the ArchUnit
 * gate too: the support class is a real JUnit class and must never be skipped.
 */
public final class ArchTestSupport {

    /** Ten production R2 module roots plus the Forge shell. */
    public static final List<String> R2_PRODUCTION_ROOTS = List.of(
            "src/rtsApi/java",
            "src/rtsCore/java",
            "src/rtsAutoCore/java",
            "src/rtsArchCore/java",
            "src/rtsUiCore/java",
            "src/rtsUiKit/java",
            "src/rtsAutomation/java",
            "src/rtsArchitect/java",
            "src/rtsUi/java",
            "src/rtsAddons/java",
            "src/main/java/com/gtnhrts/forge");

    /** All R2-related Java roots, including pure tests, benchmarks and RTS headless tests. */
    public static final List<String> R2_ALL_JAVA_ROOTS = List.of(
            "src/rtsApi/java",
            "src/rtsCore/java",
            "src/rtsAutoCore/java",
            "src/rtsArchCore/java",
            "src/rtsUiCore/java",
            "src/rtsUiKit/java",
            "src/rtsAutomation/java",
            "src/rtsArchitect/java",
            "src/rtsUi/java",
            "src/rtsAddons/java",
            "src/main/java/com/gtnhrts/forge",
            "src/rtsPureTest/java",
            "src/rtsBench/java",
            "src/test/java/com/gtnhrts/rts",
            "src/minecraftTest/java/com/gtnhrts/rts");

    private ArchTestSupport() {
    }

    /**
     * Resolves the repository root from the Gradle working directory. There is deliberately no
     * fallback: a missing src/ tree is a configuration error rather than a vacuous pass.
     */
    public static Path projectRoot() {
        Path root = Path.of("").toAbsolutePath().normalize();
        if (!Files.isDirectory(root.resolve("src"))) {
            throw new AssertionError("P016 arch tests must run from the repository root; no src/ under " + root);
        }
        return root;
    }

    /** All Java files below a directory in deterministic relative-path order; missing dir means empty. */
    public static List<Path> javaFiles(Path directory) {
        Objects.requireNonNull(directory, "directory");
        if (!Files.exists(directory)) {
            return List.of();
        }
        if (!Files.isDirectory(directory)) {
            throw new AssertionError("Expected a source directory: " + directory);
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted(Comparator.comparing(path -> slash(directory.relativize(path))))
                    .toList();
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to enumerate Java sources under " + directory, failure);
        }
    }

    /** Reads a UTF-8 source file (the repository sources contain no BOM). */
    public static String readUtf8(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to read " + file, failure);
        }
    }

    /**
     * Removes Java line and block comments while preserving every line break, string literal,
     * char literal and text block. Replacing comment characters with spaces keeps offsets and
     * line numbers directly comparable with the original source.
     */
    public static String stripComments(String source) {
        Objects.requireNonNull(source, "source");
        char[] out = source.toCharArray();
        int length = out.length;
        int i = 0;
        State state = State.NORMAL;
        while (i < length) {
            char c = out[i];
            char next = i + 1 < length ? out[i + 1] : '\0';
            switch (state) {
                case NORMAL -> {
                    if (c == '/' && next == '/') {
                        out[i] = ' ';
                        out[i + 1] = ' ';
                        i += 2;
                        state = State.LINE_COMMENT;
                    } else if (c == '/' && next == '*') {
                        out[i] = ' ';
                        out[i + 1] = ' ';
                        i += 2;
                        state = State.BLOCK_COMMENT;
                    } else if (c == '"' && i + 2 < length && out[i + 1] == '"' && out[i + 2] == '"') {
                        i += 3;
                        state = State.TEXT_BLOCK;
                    } else if (c == '"') {
                        i++;
                        state = State.STRING;
                    } else if (c == '\'') {
                        i++;
                        state = State.CHAR;
                    } else {
                        i++;
                    }
                }
                case LINE_COMMENT -> {
                    if (c == '\n' || c == '\r') {
                        state = State.NORMAL;
                        i++;
                    } else {
                        out[i] = ' ';
                        i++;
                    }
                }
                case BLOCK_COMMENT -> {
                    if (c == '*' && next == '/') {
                        out[i] = ' ';
                        out[i + 1] = ' ';
                        i += 2;
                        state = State.NORMAL;
                    } else {
                        if (c != '\n' && c != '\r') {
                            out[i] = ' ';
                        }
                        i++;
                    }
                }
                case STRING, CHAR -> {
                    char delimiter = state == State.STRING ? '"' : '\'';
                    if (c == '\\' && next != '\0') {
                        i += 2;
                    } else {
                        i++;
                        if (c == delimiter) {
                            state = State.NORMAL;
                        }
                    }
                }
                case TEXT_BLOCK -> {
                    if (c == '\\' && next != '\0') {
                        i += 2;
                    } else if (c == '"' && i + 2 < length && out[i + 1] == '"' && out[i + 2] == '"') {
                        i += 3;
                        state = State.NORMAL;
                    } else {
                        i++;
                    }
                }
                default -> throw new IllegalStateException("unexpected lexer state " + state);
            }
        }
        return new String(out);
    }

    /** Repo-relative path with forward slashes, suitable for diagnostics. */
    public static String relative(Path root, Path file) {
        return slash(root.toAbsolutePath().normalize().relativize(file.toAbsolutePath().normalize()));
    }

    public static String forRule(String rule, List<String> files) {
        return rule + System.lineSeparator() + String.join(System.lineSeparator(), files);
    }

    /** Finds every regex match in a file after comment removal, reporting real source line numbers. */
    public static List<Finding> find(Pattern pattern, List<Path> files, Path root) {
        Objects.requireNonNull(pattern, "pattern");
        Objects.requireNonNull(files, "files");
        Objects.requireNonNull(root, "root");
        List<Finding> findings = new ArrayList<>();
        for (Path file : files) {
            String original = readUtf8(file);
            String code = stripComments(original);
            Matcher matcher = pattern.matcher(code);
            while (matcher.find()) {
                int line = 1;
                for (int i = 0; i < matcher.start(); i++) {
                    if (code.charAt(i) == '\n') {
                        line++;
                    }
                }
                String text = lineAt(code, matcher.start()).trim();
                findings.add(new Finding(relative(root, file), line, matcher.group(), text));
            }
        }
        return List.copyOf(findings);
    }

    /**
     * Asserts that a forbidden pattern is absent from all files. A failure names the rule, every
     * offending repository-relative file, its 1-based line and the matched source line.
     */
    public static void assertNoPattern(String rule, Pattern pattern, List<Path> files, Path root) {
        List<Finding> findings = find(pattern, files, root);
        if (!findings.isEmpty()) {
            List<String> evidence = findings.stream()
                    .map(finding -> relative(root, Path.of(finding.file())) + ":" + finding.line()
                            + " [" + finding.match() + "] " + finding.text())
                    .toList();
            throw new AssertionError(forRule(rule, evidence));
        }
    }

    /** Diagnostic used by UI boundary tests; an empty bytecode scope is reported, not hidden. */
    public static String scopeNotice(String scope, int importedClasses) {
        Objects.requireNonNull(scope, "scope");
        if (importedClasses < 0) {
            throw new IllegalArgumentException("importedClasses must be >= 0");
        }
        if (importedClasses == 0) {
            return "no " + scope + " classes imported; boundary rules stay enabled and pass only vacuously";
        }
        return scope + " bytecode scope: " + importedClasses + " classes imported";
    }

    public record Finding(String file, int line, String match, String text) {
        public Finding {
            Objects.requireNonNull(file, "file");
            Objects.requireNonNull(match, "match");
            Objects.requireNonNull(text, "text");
            if (line < 1) {
                throw new IllegalArgumentException("line must be >= 1");
            }
        }
    }

    private enum State {
        NORMAL,
        LINE_COMMENT,
        BLOCK_COMMENT,
        STRING,
        CHAR,
        TEXT_BLOCK
    }

    private static String lineAt(String text, int offset) {
        int start = offset;
        while (start > 0 && text.charAt(start - 1) != '\n' && text.charAt(start - 1) != '\r') {
            start--;
        }
        int end = offset;
        while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
            end++;
        }
        return text.substring(start, end);
    }

    private static String slash(Path path) {
        return path.toString().replace('\\', '/');
    }

    // ---- self-tests: this class is one of the six executed arch test classes ----

    @Test
    void projectRootIsRealAndMissingWindowDirectoriesAreEmptyNotSkipped() {
        Path root = projectRoot();
        assertTrue(Files.isDirectory(root.resolve("src")));
        assertFalse(javaFiles(root.resolve("src/rtsCore/java")).isEmpty());
        assertEquals(List.of(), javaFiles(root.resolve("no-such-p016-window")));
        Path notDirectory = root.resolve("VERSION");
        if (Files.exists(notDirectory)) {
            assertThrows(AssertionError.class, () -> javaFiles(notDirectory));
        }
    }

    @Test
    void stripCommentsKeepsLineNumbersAndLiteralContents() {
        String sample = "a // tail\nb /* block\nstill comment */ c\nString s = \"// keep /* x */\";\n"
                + "char q = '\"'; String t = \"escaped quote: \\\" // still string\";\n";
        String stripped = stripComments(sample);
        assertEquals(sample.length(), stripped.length());
        assertEquals(sample.lines().count(), stripped.lines().count());
        assertFalse(stripped.contains("tail"));
        assertFalse(stripped.contains("block"));
        assertFalse(stripped.contains("still comment"));
        assertTrue(stripped.contains("\"// keep /* x */\""));
        assertTrue(stripped.contains("'\"'"));
        assertTrue(stripped.contains("// still string"));
    }

    @Test
    void regexHelperReportsRelativeFileAndOneBasedLine() {
        Path root = projectRoot();
        Path file = root.resolve("src/rtsCore/java/com/gtnhrts/rts/core/runtime/SystemClock.java");
        assertTrue(Files.isRegularFile(file), "baseline SystemClock.java must exist");
        List<Finding> findings = find(Pattern.compile("\\binterface\\b|\\benum\\b"), List.of(file), root);
        assertFalse(findings.isEmpty());
        for (Finding finding : findings) {
            assertEquals("src/rtsCore/java/com/gtnhrts/rts/core/runtime/SystemClock.java", finding.file());
            assertTrue(finding.line() >= 1);
            assertFalse(finding.text().isBlank());
        }
        assertNotNull(forRule("rule", List.of("file:1")));
        assertTrue(scopeNotice("com.example", 0).contains("no com.example classes"));
        assertTrue(scopeNotice("com.example", 3).contains("3 classes"));
    }
}
