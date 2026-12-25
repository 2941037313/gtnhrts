package com.gtnhrts.rts.automation.production.actions;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Immutable ordered key=value tokens for internal evidence; no locale, NBT dump or wall clock. */
public record ActionEvidence(Map<String, String> values) {
    public ActionEvidence {
        Objects.requireNonNull(values, "values");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "key");
            String value = Objects.requireNonNull(entry.getValue(), "value");
            if (key.isEmpty() || value.length() > 160) throw new IllegalArgumentException("evidence token");
            copy.put(key, value);
        }
        values = Collections.unmodifiableMap(copy);
    }

    public static ActionEvidence empty() { return new ActionEvidence(Map.of()); }

    public static ActionEvidence of(Object... pairs) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("evidence pairs");
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(Objects.requireNonNull(pairs[i], "key").toString(),
                    Objects.requireNonNull(pairs[i + 1], "value").toString());
        }
        return new ActionEvidence(map);
    }

    public ActionEvidence with(Object... pairs) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>(values);
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("evidence pairs");
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(Objects.requireNonNull(pairs[i], "key").toString(),
                    Objects.requireNonNull(pairs[i + 1], "value").toString());
        }
        return new ActionEvidence(map);
    }

    public ActionEvidence withAll(ActionEvidence other) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>(values);
        map.putAll(other.values);
        return new ActionEvidence(map);
    }

    public ActionEvidence withAll(Map<String, String> other) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>(values);
        map.putAll(other);
        return new ActionEvidence(map);
    }

    /** Stable machine-readable single field used by frozen C05 Receipt.evidence. */
    public String encode() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (out.length() > 0) out.append(';');
            out.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return out.toString();
    }
}
