package com.gtnhrts.rts.autocore.production.line;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Pure destination-box admission: never consumes old goods or grants more than free capacity. */
public record OutputBoxGate(boolean confirmed, long revision, Map<String, Integer> counts,
        Map<String, Integer> remainingCapacity) {
    public static final String BOX_FULL = "RTS-EXEC-011";
    public static final String UNSTABLE = "RTS-EXEC-015";

    public record Admission(boolean acceptedAll, Map<String, Integer> accepted, Map<String, Integer> unplaced,
            String blockerCode, boolean retryable) {
        public Admission {
            accepted = copyNonNegative(accepted, "accepted");
            unplaced = copyNonNegative(unplaced, "unplaced");
            Objects.requireNonNull(blockerCode, "blockerCode");
            if (acceptedAll && (!blockerCode.isEmpty() || !unplaced.isEmpty())) {
                throw new IllegalArgumentException("accepted admission cannot carry unplaced/code");
            }
            if (!acceptedAll && blockerCode.isEmpty()) {
                throw new IllegalArgumentException("blocked admission needs a code");
            }
        }
    }

    public OutputBoxGate {
        counts = copyNonNegative(counts, "counts");
        remainingCapacity = copyNonNegative(remainingCapacity, "remainingCapacity");
        if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
    }

    public static OutputBoxGate unknown() {
        return new OutputBoxGate(false, 0L, Map.of(), Map.of());
    }

    public Admission admit(Map<String, Integer> requested) {
        Map<String, Integer> request = copyNonNegative(requested, "requested");
        if (!confirmed) {
            return new Admission(false, Map.of(), request, UNSTABLE, true);
        }
        LinkedHashMap<String, Integer> accepted = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> unplaced = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : request.entrySet()) {
            int want = entry.getValue();
            if (want <= 0) continue;
            int free = remainingCapacity.getOrDefault(entry.getKey(), 0);
            int take = Math.min(want, free);
            if (take > 0) accepted.put(entry.getKey(), take);
            if (want > take) unplaced.put(entry.getKey(), want - take);
        }
        if (!unplaced.isEmpty()) {
            return new Admission(false, accepted, unplaced, BOX_FULL, true);
        }
        return new Admission(true, accepted, Map.of(), "", false);
    }

    private static Map<String, Integer> copyNonNegative(Map<String, Integer> source, String name) {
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
