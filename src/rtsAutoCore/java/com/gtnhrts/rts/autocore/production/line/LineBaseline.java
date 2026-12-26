package com.gtnhrts.rts.autocore.production.line;

import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Frozen per-(bindingId,key) baseline snapshot; immutable and never decremented by collection. */
public record LineBaseline(String bindingId, Map<String, Integer> counts, long observedAt) {
    public LineBaseline {
        Objects.requireNonNull(bindingId, "bindingId");
        if (bindingId.isBlank()) throw new IllegalArgumentException("bindingId must not be blank");
        counts = copyCounts(counts, "counts");
        if (observedAt < 0) throw new IllegalArgumentException("observedAt must be >= 0");
    }

    public static LineBaseline from(ExternalIoBinding binding) {
        Objects.requireNonNull(binding, "binding");
        return new LineBaseline(binding.bindingId(), binding.baseline(), binding.observedAt());
    }

    public boolean matches(ExternalIoBinding binding) {
        return binding != null && bindingId.equals(binding.bindingId()) && observedAt == binding.observedAt();
    }

    public int baselineFor(String key) {
        return counts.getOrDefault(key, 0);
    }

    public LineBaseline withBinding(String newBindingId, long newObservedAt, Map<String, Integer> newCounts) {
        return new LineBaseline(newBindingId, newCounts, newObservedAt);
    }

    static Map<String, Integer> copyCounts(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        TreeMap<String, Integer> sorted = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " key/amount");
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
