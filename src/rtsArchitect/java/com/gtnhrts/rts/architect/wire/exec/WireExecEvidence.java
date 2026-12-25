package com.gtnhrts.rts.architect.wire.exec;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Stable short evidence tokens; never carries player coordinates, chat, NBT or secrets. */
public record WireExecEvidence(Map<String, String> values) {
    public WireExecEvidence {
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
    public static WireExecEvidence empty() { return new WireExecEvidence(Map.of()); }
    public static WireExecEvidence of(Object... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("evidence pairs");
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(Objects.requireNonNull(pairs[i], "key").toString(),
                    Objects.requireNonNull(pairs[i + 1], "value").toString());
        }
        return new WireExecEvidence(map);
    }
    public WireExecEvidence with(Object... pairs) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>(values);
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("evidence pairs");
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(Objects.requireNonNull(pairs[i], "key").toString(),
                    Objects.requireNonNull(pairs[i + 1], "value").toString());
        }
        return new WireExecEvidence(map);
    }
    public WireExecEvidence withAll(WireExecEvidence other) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>(values);
        map.putAll(other.values);
        return new WireExecEvidence(map);
    }
    public String get(String key) { return values.get(key); }
    public String encode() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (out.length() > 0) out.append(';');
            out.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return out.toString();
    }
}
