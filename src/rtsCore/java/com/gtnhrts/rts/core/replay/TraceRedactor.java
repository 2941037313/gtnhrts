package com.gtnhrts.rts.core.replay;

import com.gtnhrts.rts.core.migrate.ImportCodec;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Deterministic denylist redaction aligned with P010/C09: never records secrets, addresses, chat, seeds or coords. */
public final class TraceRedactor {
    private static final String SENSITIVE = "(?i).*(token|secret|password|passwd|api[_-]?key|authorization|cookie|credential|"
            + "chat|message|seed|player|username|address|server|host|ip|latitude|longitude).*";
    private static final String COORD_KEY = "(?i)(x|y|z|pos|position|coord|coords|blockx|blocky|blockz)";
    private TraceRedactor() {}
    public static String fieldValue(String key, String value) {
        if (value == null) return "***";
        if (key == null) return "***";
        String lower = key.toLowerCase(java.util.Locale.ROOT);
        if (!lower.equals("messagekey") && (lower.matches(SENSITIVE) || lower.matches(COORD_KEY))) return "***";
        if (value.contains("://") || value.contains("@") || value.matches("(?s).*\\b\\d{1,3}(\\.\\d{1,3}){3}\\b.*")
                || value.matches("(?s).*(Bearer\\s+|-----BEGIN|(?<![A-Za-z0-9])[A-Za-z]:\\\\|/home/|/Users/).*")) return "***";
        if (value.length() > 512) return value.substring(0, 509) + "...";
        return value;
    }
    public static Map<String, String> redactFields(Map<String, String> fields) {
        Map<String, String> out = new LinkedHashMap<>();
        if (fields == null) return out;
        for (Map.Entry<String, String> e : new TreeMap<>(fields).entrySet()) {
            String key = e.getKey() == null ? "unknown" : e.getKey();
            if (!key.matches("[a-z][A-Za-z0-9_.-]{0,47}")) { out.put("redactedKey", "***"); continue; }
            if (key.toLowerCase(java.util.Locale.ROOT).matches(COORD_KEY)) continue;
            out.put(key, fieldValue(key, e.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }
    public static String digest(Map<String, String> redactedFields) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(redactedFields == null ? Map.<String,String>of() : redactedFields).entrySet()) {
            b.append(e.getKey()).append('\u0000').append(e.getValue()).append('\n');
        }
        return ImportCodec.sha256(b.toString().getBytes(StandardCharsets.UTF_8));
    }
    public static ReplayEvent event(long seq, long tick, String kind, String source, String target, Map<String, String> fields) {
        Map<String, String> clean = redactFields(fields);
        return new ReplayEvent(seq, tick, kind, safeLabel(source), safeLabel(target), digest(clean), clean);
    }
    private static String safeLabel(String value) {
        if (value == null || value.isBlank()) return "unknown";
        if (value.contains("://") || value.matches("(?s).*(\\b\\d{1,3}(\\.\\d{1,3}){3}\\b|@|\\\\).*")) return "redacted";
        return value.length() <= 128 ? value : value.substring(0, 128);
    }
}
