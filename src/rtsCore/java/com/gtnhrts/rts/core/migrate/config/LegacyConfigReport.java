package com.gtnhrts.rts.core.migrate.config;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Redacted, human-readable migration report and unknown-key preservation table. */
public record LegacyConfigReport(String importId, long atMs, List<Entry> entries, Map<String, String> unknownKeys,
        boolean applyAllowed, boolean applied, boolean rolledBack) {
    public enum Status {
        MIGRATE, SECRET_MIGRATE, APPLIED, SECRET_APPLIED, SKIPPED_DEFAULT, CONFLICT, REJECTED,
        UNKNOWN, UNSUPPORTED, SECRET_EXISTS, SECRET_MISSING, ROLLED_BACK
    }
    public record Entry(String oldKey, String newKey, LegacyKeyMap.Destination destination, Status status,
            String reason, Object value, boolean secret, boolean restartRequired) {
        public Entry {
            Objects.requireNonNull(oldKey, "oldKey");
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(status, "status");
            reason = reason == null ? "" : reason;
            if (secret) value = null;
        }
    }
    public LegacyConfigReport {
        Objects.requireNonNull(importId, "importId");
        if (atMs < 0) throw new IllegalArgumentException("negative atMs");
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
        unknownKeys = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(unknownKeys, "unknownKeys")));
    }
    public long count(Status status) { return entries.stream().filter(e -> e.status() == status).count(); }
    public List<Entry> withStatus(Status status) { return entries.stream().filter(e -> e.status() == status).toList(); }
    /** Summary never contains legacy values; secret entries never carry a value at all. */
    public String summaryJson() {
        StringBuilder out = new StringBuilder();
        out.append("{\"importId\":\"").append(escape(importId)).append("\",\"atMs\":").append(atMs)
                .append(",\"applyAllowed\":").append(applyAllowed).append(",\"applied\":").append(applied)
                .append(",\"rolledBack\":").append(rolledBack).append(",\"counts\":{");
        Status[] values = Status.values();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) out.append(',');
            out.append('"').append(values[i]).append("\":").append(count(values[i]));
        }
        out.append("},\"entries\":[");
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (i > 0) out.append(',');
            out.append("{\"oldKey\":\"").append(escape(e.oldKey())).append("\",\"newKey\":")
                    .append(e.newKey() == null ? "null" : "\"" + escape(e.newKey()) + "\"")
                    .append(",\"destination\":\"").append(e.destination()).append("\",\"status\":\"")
                    .append(e.status()).append("\",\"reason\":\"").append(escape(e.reason()))
                    .append("\",\"restartRequired\":").append(e.restartRequired()).append('}');
        }
        return out.append("]}").toString();
    }
    public String unknownKeysJson() {
        StringBuilder out = new StringBuilder("{\"importId\":\"").append(escape(importId)).append("\",\"unknownKeys\":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : unknownKeys.entrySet()) {
            if (!first) out.append(',');
            first = false;
            out.append('"').append(escape(entry.getKey())).append("\":\"").append(escape(entry.getValue())).append('"');
        }
        return out.append("}}").toString();
    }
    private static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if (c < 0x20 || c > 0x7e) out.append(String.format("\\u%04x", (int) c)); else out.append(c); }
            }
        }
        return out.toString();
    }
}
