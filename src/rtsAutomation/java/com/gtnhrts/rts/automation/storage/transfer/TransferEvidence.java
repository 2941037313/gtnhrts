package com.gtnhrts.rts.automation.storage.transfer;

import java.util.*;

/** Immutable stable-key diagnostic evidence. Values are bounded codes/counts/flags, never raw stacks. */
public final class TransferEvidence {
    private TransferEvidence() { }
    public static Map<String, String> clean(Map<String, String> source) {
        Objects.requireNonNull(source, "source");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String key = entry.getKey(), value = entry.getValue();
            if (key == null || !key.matches("[a-z][a-z0-9_]{0,47}") || value == null || value.length() > 128
                    || value.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("unsafe evidence");
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }
    public static Map<String, String> merge(Map<String, String> first, Map<String, String> second) {
        LinkedHashMap<String, String> joined = new LinkedHashMap<>(clean(first));
        joined.putAll(clean(second));
        return clean(joined);
    }
    public static Map<String, String> of(String key, String value) { return clean(Map.of(key, value)); }
}
