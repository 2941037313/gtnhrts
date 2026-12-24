package com.gtnhrts.rts.test.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * P016 §4 source gate ⑥: paired UTF-8 language fragments under assets/gtnhrts/rtslang.
 * These tests only read files under src/main/resources and report path + line on failure.
 */
public final class LanguageFragmentTest {

    private static final String RTSLANG = "src/main/resources/assets/gtnhrts/rtslang";
    private static final Set<String> LOCALES = new TreeSet<>(Set.of("en_US", "zh_CN"));
    private static final Pattern FILE_NAME = Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+)*\\.lang");

    @Test
    void localeDirectoriesAndFragmentFileNamesArePaired() {
        Path root = ArchTestSupport.projectRoot();
        Map<String, List<Path>> byLocale = fragments(root);
        assertEquals(LOCALES, new TreeSet<>(byLocale.keySet()),
                "P016-ARCH-LANG-01 rtslang must contain exactly paired en_US and zh_CN locales");
        Set<String> en = fileNames(byLocale.get("en_US"));
        Set<String> zh = fileNames(byLocale.get("zh_CN"));
        assertFalse(en.isEmpty(), "No English language fragments found");
        assertEquals(en, zh, "P016-ARCH-LANG-02 en_US/zh_CN fragments are not paired; onlyEn="
                + difference(en, zh) + " onlyZh=" + difference(zh, en));
        for (String locale : LOCALES) {
            for (String name : fileNames(byLocale.get(locale))) {
                assertTrue(FILE_NAME.matcher(name).matches(),
                        "P016-ARCH-LANG-03 invalid fragment file name " + locale + "/" + name);
            }
        }
    }

    @Test
    void fragmentsAreStrictUtf8WithoutBomAndHaveNonEmptyKeysAndValues() {
        Path root = ArchTestSupport.projectRoot();
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, List<Path>> locale : fragments(root).entrySet()) {
            for (Path file : locale.getValue()) {
                String rel = ArchTestSupport.relative(root, file);
                byte[] bytes = bytes(file);
                if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                        && (bytes[2] & 0xFF) == 0xBF) {
                    violations.add(rel + ":1 UTF-8 BOM is forbidden");
                    continue;
                }
                String text;
                try {
                    text = decodeStrict(bytes);
                } catch (CharacterCodingException invalid) {
                    violations.add(rel + ":1 invalid UTF-8 byte sequence");
                    continue;
                }
                if (text.indexOf('\0') >= 0) {
                    violations.add(rel + ":" + lineOf(text, text.indexOf('\0')) + " NUL character is forbidden");
                }
                String[] lines = text.split("\\r?\\n", -1);
                for (int index = 0; index < lines.length; index++) {
                    String line = lines[index];
                    int lineNumber = index + 1;
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        continue;
                    }
                    int equals = line.indexOf('=');
                    if (equals < 0) {
                        violations.add(rel + ":" + lineNumber + " expected key=value");
                        continue;
                    }
                    String key = line.substring(0, equals);
                    String value = line.substring(equals + 1);
                    if (key.trim().isEmpty()) {
                        violations.add(rel + ":" + lineNumber + " empty key");
                    }
                    if (value.trim().isEmpty()) {
                        violations.add(rel + ":" + lineNumber + " empty value for key " + key);
                    }
                    if (!key.isEmpty() && !keyMatchesFragment(key, file.getFileName().toString())) {
                        violations.add(rel + ":" + lineNumber + " key '" + key
                                + "' is not owned by rts." + moduleOf(file) + ".*");
                    }
                }
            }
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-LANG-04 encoding/format/key ownership violations", violations));
    }

    @Test
    void keysAreUniqueInsideEachFragmentAndAcrossFragmentsPerLocale() {
        Path root = ArchTestSupport.projectRoot();
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, List<Path>> locale : fragments(root).entrySet()) {
            Map<String, String> firstOwner = new LinkedHashMap<>();
            for (Path file : locale.getValue()) {
                String rel = ArchTestSupport.relative(root, file);
                Map<String, Integer> local = new LinkedHashMap<>();
                for (LangEntry entry : parse(file)) {
                    Integer earlier = local.putIfAbsent(entry.key(), entry.line());
                    if (earlier != null) {
                        violations.add(rel + ":" + entry.line() + " duplicate key '" + entry.key()
                                + "' first declared at line " + earlier);
                    }
                    String owner = firstOwner.putIfAbsent(entry.key(), rel + ":" + entry.line());
                    if (owner != null && !owner.equals(rel + ":" + entry.line())) {
                        violations.add(rel + ":" + entry.line() + " key '" + entry.key()
                                + "' is also declared by " + owner);
                    }
                }
            }
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-LANG-05 duplicate language keys", violations));
    }

    @Test
    void englishAndChineseFragmentsHaveIdenticalKeySets() {
        Path root = ArchTestSupport.projectRoot();
        Map<String, List<Path>> byLocale = fragments(root);
        List<String> violations = new ArrayList<>();
        Set<String> names = new TreeSet<>(fileNames(byLocale.getOrDefault("en_US", List.of())));
        names.addAll(fileNames(byLocale.getOrDefault("zh_CN", List.of())));
        for (String name : names) {
            Path enFile = root.resolve(RTSLANG).resolve("en_US").resolve(name);
            Path zhFile = root.resolve(RTSLANG).resolve("zh_CN").resolve(name);
            if (!Files.isRegularFile(enFile) || !Files.isRegularFile(zhFile)) {
                violations.add(name + " missing paired file (en_US=" + Files.exists(enFile)
                        + ", zh_CN=" + Files.exists(zhFile) + ")");
                continue;
            }
            Map<String, Integer> en = keysByLine(parse(enFile));
            Map<String, Integer> zh = keysByLine(parse(zhFile));
            for (Map.Entry<String, Integer> entry : en.entrySet()) {
                if (!zh.containsKey(entry.getKey())) {
                    violations.add(ArchTestSupport.relative(root, enFile) + ":" + entry.getValue()
                            + " key '" + entry.getKey() + "' is missing from zh_CN/" + name);
                }
            }
            for (Map.Entry<String, Integer> entry : zh.entrySet()) {
                if (!en.containsKey(entry.getKey())) {
                    violations.add(ArchTestSupport.relative(root, zhFile) + ":" + entry.getValue()
                            + " key '" + entry.getKey() + "' is missing from en_US/" + name);
                }
            }
        }
        assertEquals(List.of(), violations,
                ArchTestSupport.forRule("P016-ARCH-LANG-06 en_US/zh_CN key set divergence", violations));
    }

    private static Map<String, List<Path>> fragments(Path root) {
        Path base = root.resolve(RTSLANG);
        assertTrue(Files.isDirectory(base), "Language fragment root is missing: " + RTSLANG);
        Map<String, List<Path>> byLocale = new LinkedHashMap<>();
        try (Stream<Path> stream = Files.walk(base)) {
            for (Path file : stream.filter(Files::isRegularFile).sorted().toList()) {
                String relative = ArchTestSupport.relative(base, file);
                String[] parts = relative.split("/");
                if (parts.length != 2) {
                    throw new AssertionError("P016-ARCH-LANG-01 fragment must be directly under a locale directory: "
                            + RTSLANG + "/" + relative);
                }
                if (!LOCALES.contains(parts[0])) {
                    throw new AssertionError("P016-ARCH-LANG-01 unexpected locale directory: " + parts[0]
                            + " for " + RTSLANG + "/" + relative);
                }
                byLocale.computeIfAbsent(parts[0], key -> new ArrayList<>()).add(file);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to enumerate rtslang", failure);
        }
        return byLocale;
    }

    private static List<LangEntry> parse(Path file) {
        byte[] bytes = bytes(file);
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            throw new AssertionError("P016-ARCH-LANG-04 UTF-8 BOM in " + file);
        }
        String text;
        try {
            text = decodeStrict(bytes);
        } catch (CharacterCodingException invalid) {
            throw new AssertionError("P016-ARCH-LANG-04 invalid UTF-8 in " + file, invalid);
        }
        List<LangEntry> entries = new ArrayList<>();
        String[] lines = text.split("\\r?\\n", -1);
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int equals = line.indexOf('=');
            if (equals <= 0) {
                throw new AssertionError("P016-ARCH-LANG-04 invalid line " + file + ":" + (index + 1));
            }
            entries.add(new LangEntry(line.substring(0, equals), line.substring(equals + 1), index + 1));
        }
        return entries;
    }

    private static boolean keyMatchesFragment(String key, String fileName) {
        String module = fileName.substring(0, fileName.length() - ".lang".length());
        String prefix = "rts." + module + ".";
        if (!key.startsWith(prefix)) {
            return false;
        }
        String suffix = key.substring(prefix.length());
        return !suffix.isEmpty() && suffix.matches("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*");
    }

    private static String moduleOf(Path file) {
        String name = file.getFileName().toString();
        return name.substring(0, name.length() - ".lang".length());
    }

    private static Map<String, Integer> keysByLine(List<LangEntry> entries) {
        Map<String, Integer> keys = new LinkedHashMap<>();
        for (LangEntry entry : entries) {
            keys.putIfAbsent(entry.key(), entry.line());
        }
        return keys;
    }

    private static Set<String> fileNames(List<Path> files) {
        Set<String> names = new TreeSet<>();
        if (files != null) {
            for (Path file : files) {
                names.add(file.getFileName().toString());
            }
        }
        return names;
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        Set<String> diff = new TreeSet<>(left);
        diff.removeAll(right);
        return diff;
    }

    private static byte[] bytes(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException failure) {
            throw new UncheckedIOException("Unable to read " + file, failure);
        }
    }

    private static String decodeStrict(byte[] bytes) throws CharacterCodingException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static int lineOf(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private record LangEntry(String key, String value, int line) {
    }
}
