package com.gtnhrts.forge.migrate;

import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.migrate.config.LegacyConfigValue;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** MC/main-side read-only reader for old Forge cfg text. Never writes or logs cfg values. */
public final class ForgeLegacyConfigReader {
    private static final long MAX_BYTES = 4L * 1024L * 1024L;
    private final Path gameDir;
    public ForgeLegacyConfigReader(Path gameDir) { this.gameDir = gameDir.toAbsolutePath().normalize(); }
    public record Result(List<LegacyConfigValue> values, List<String> warnings, Map<String, String> sha256) {
        public Result {
            values = List.copyOf(values);
            warnings = List.copyOf(warnings);
            sha256 = Collections.unmodifiableMap(new LinkedHashMap<>(sha256));
        }
        public boolean readable() { return warnings.stream().noneMatch(w -> w.startsWith("RTS-DATA-001")); }
    }
    public Result readRtsConfig() { return readFile(gameDir.resolve("config").resolve("gtnhrts.cfg")); }
    public List<LegacyConfigValue> readBuildingConfigs() {
        List<LegacyConfigValue> values = new ArrayList<>();
        Path dir = gameDir.resolve("config").resolve("rts_building");
        if (!Files.isDirectory(dir)) return values;
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.cfg")) {
            for (Path file : stream) files.add(file);
        } catch (IOException | RuntimeException failure) { return values; }
        files.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
        for (Path file : files) values.addAll(readFile(file).values());
        return values;
    }
    Result readFile(Path file) {
        List<LegacyConfigValue> values = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        String name = file.getFileName() == null ? "legacy.cfg" : file.getFileName().toString();
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            warnings.add("missing-or-skipped:" + name);
            return new Result(values, warnings, hashes);
        }
        byte[] bytes;
        try {
            if (Files.size(file) > MAX_BYTES) { warnings.add("RTS-DATA-003:too-large:" + name); return new Result(values, warnings, hashes); }
            bytes = Files.readAllBytes(file);
        } catch (IOException | RuntimeException failure) {
            warnings.add("RTS-DATA-001:unreadable:" + name);
            return new Result(values, warnings, hashes);
        }
        hashes.put(name, ImportCodec.sha256(bytes));
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (IOException | RuntimeException failure) {
            warnings.add("RTS-DATA-001:non-utf8:" + name);
            return new Result(values, warnings, hashes);
        }
        boolean closed = parse(text, name, values, warnings);
        if (!closed || text.trim().endsWith("{")) warnings.add("RTS-DATA-001:truncated:" + name);
        return new Result(values, warnings, hashes);
    }
    private static boolean parse(String text, String name, List<LegacyConfigValue> values, List<String> warnings) {
        Deque<String> categories = new ArrayDeque<>();
        boolean anyBrace = false;
        for (String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue;
            if (line.endsWith("{")) {
                String category = line.substring(0, line.length() - 1).trim();
                if (!category.matches("[A-Za-z0-9_.-]{1,64}")) { warnings.add("RTS-DATA-001:invalid-category:" + name); return false; }
                categories.push(category);
                anyBrace = true;
                continue;
            }
            if (line.equals("}")) { if (!categories.isEmpty()) categories.pop(); continue; }
            if (line.startsWith("}")) { if (!categories.isEmpty()) categories.pop(); line = line.substring(1).trim(); if (line.isEmpty()) continue; }
            int eq = line.indexOf('=');
            if (eq <= 0) { warnings.add("RTS-DATA-001:malformed-line:" + name); continue; }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            if (key.length() > 2 && key.charAt(1) == ':' && "BIFDS".indexOf(key.charAt(0)) >= 0) key = key.substring(2).trim();
            if (!key.matches("[A-Za-z0-9_.-]{1,96}")) { warnings.add("RTS-DATA-001:invalid-key:" + name); continue; }
            if (value.length() > 16384) { warnings.add("RTS-DATA-003:value-too-large:" + name); continue; }
            String canonical = categories.isEmpty() ? key : categories.peek() + "." + key;
            values.add(new LegacyConfigValue(canonical, value, name));
        }
        if (anyBrace && categories.size() > 1) { warnings.add("RTS-DATA-001:unbalanced-sections:" + name); return false; }
        return categories.isEmpty();
    }
}
