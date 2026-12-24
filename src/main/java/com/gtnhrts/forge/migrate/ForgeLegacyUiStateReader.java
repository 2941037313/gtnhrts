package com.gtnhrts.forge.migrate;

import com.gtnhrts.rts.core.migrate.ImportCodec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only flat old UI-state JSON reader. Complex business caches are skipped, never decoded into reports. */
public final class ForgeLegacyUiStateReader {
    private static final long MAX_BYTES = 1024L * 1024L;
    private final Path gameDir;
    public ForgeLegacyUiStateReader(Path gameDir) { this.gameDir = gameDir.toAbsolutePath().normalize(); }
    public record Result(Map<String, String> preferences, List<String> warnings, String sha256) {
        public Result {
            preferences = Collections.unmodifiableMap(new LinkedHashMap<>(preferences));
            warnings = List.copyOf(warnings);
            sha256 = sha256 == null ? "" : sha256;
        }
    }
    public Result readDefault() { return read(gameDir.resolve("config/gtnhrts/rtsbuilding-client-ui.rtsd")); }
    public Result read(Path file) {
        List<String> warnings = new ArrayList<>();
        Map<String, String> values = new LinkedHashMap<>();
        if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
            warnings.add("missing-or-skipped:ui-state");
            return new Result(values, warnings, "");
        }
        byte[] bytes;
        try {
            if (Files.size(file) > MAX_BYTES) return new Result(values, List.of("RTS-DATA-003:ui-state-too-large"), "");
            bytes = Files.readAllBytes(file);
        } catch (IOException | RuntimeException failure) {
            return new Result(values, List.of("RTS-DATA-001:ui-state-unreadable"), "");
        }
        String hash = ImportCodec.sha256(bytes);
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (IOException | RuntimeException failure) {
            return new Result(values, List.of("RTS-DATA-001:ui-state-non-utf8"), hash);
        }
        try {
            Parser p = new Parser(text);
            p.object(values, warnings);
            if (!p.atEnd()) warnings.add("RTS-DATA-001:ui-state-trailing-data");
        } catch (IllegalArgumentException invalid) {
            warnings.add("RTS-DATA-001:ui-state-malformed");
        }
        return new Result(values, warnings, hash);
    }
    private static final class Parser {
        private final String text;
        private int i;
        Parser(String text) { this.text = text; }
        boolean atEnd() { skip(); return i >= text.length(); }
        void skip() { while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++; }
        void expect(char c) { skip(); if (i >= text.length() || text.charAt(i) != c) throw new IllegalArgumentException(); i++; }
        void object(Map<String, String> out, List<String> warnings) {
            skip(); if (i >= text.length() || text.charAt(i) != '{') throw new IllegalArgumentException(); i++;
            skip();
            if (i < text.length() && text.charAt(i) == '}') { i++; return; }
            while (true) {
                skip(); String key = string();
                expect(':');
                skip(); if (i >= text.length()) throw new IllegalArgumentException();
                char next = text.charAt(i);
                if (next == '"') {
                    out.put(key, string());
                } else if (next == '{' || next == '[') {
                    skipComposite();
                    warnings.add("complex-state-value-skipped:" + safeKey(key));
                } else {
                    int start = i;
                    while (i < text.length() && ",}".indexOf(text.charAt(i)) < 0) i++;
                    String scalar = text.substring(start, i).trim();
                    if (!scalar.equals("null")) out.put(key, scalar);
                }
                skip(); if (i >= text.length()) throw new IllegalArgumentException();
                char sep = text.charAt(i++);
                if (sep == '}') return;
                if (sep != ',') throw new IllegalArgumentException();
            }
        }
        String string() {
            if (i >= text.length() || text.charAt(i) != '"') throw new IllegalArgumentException(); i++;
            StringBuilder out = new StringBuilder();
            while (i < text.length()) {
                char c = text.charAt(i++);
                if (c == '"') return out.toString();
                if (c == '\\') {
                    if (i >= text.length()) throw new IllegalArgumentException();
                    char esc = text.charAt(i++);
                    switch (esc) {
                        case '"' -> out.append('"'); case '\\' -> out.append('\\'); case '/' -> out.append('/');
                        case 'n' -> out.append('\n'); case 'r' -> out.append('\r'); case 't' -> out.append('\t');
                        case 'b' -> out.append('\b'); case 'f' -> out.append('\f');
                        case 'u' -> {
                            if (i + 4 > text.length()) throw new IllegalArgumentException();
                            try { out.append((char) Integer.parseInt(text.substring(i, i + 4), 16)); } catch (NumberFormatException bad) { throw new IllegalArgumentException(); }
                            i += 4;
                        }
                        default -> throw new IllegalArgumentException();
                    }
                } else out.append(c);
            }
            throw new IllegalArgumentException();
        }
        void skipComposite() {
            int depth = 0;
            boolean inString = false;
            while (i < text.length()) {
                char c = text.charAt(i++);
                if (inString) {
                    if (c == '\\') { if (i < text.length()) i++; } else if (c == '"') inString = false;
                } else if (c == '"') inString = true;
                else if (c == '{' || c == '[') depth++;
                else if (c == '}' || c == ']') { depth--; if (depth == 0) return; }
            }
            throw new IllegalArgumentException();
        }
        private static String safeKey(String key) { return key.replaceAll("[^A-Za-z0-9_.-]", "_"); }
    }
}
