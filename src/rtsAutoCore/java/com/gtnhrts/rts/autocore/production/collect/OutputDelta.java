package com.gtnhrts.rts.autocore.production.collect;

import com.gtnhrts.rts.api.plan.OutputDisposition;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Baseline-delta calculation for one fresh observation. Old goods at/below baseline are never
 * requested; only this run's positive delta may be collected, capped to expected remaining for
 * counted outputs. Chanced extras are observed-only and have no completion threshold.
 */
public record OutputDelta(Map<String, Integer> deltaByKey, Map<String, Integer> collectable,
        Map<String, Integer> baselinePreserved, Map<String, Integer> excessNotCollected,
        List<String> explicitLeaveKeys, String blockerCode) {
    public static final String STALE = "RTS-EXEC-010";

    public OutputDelta {
        deltaByKey = copySigned(deltaByKey, "deltaByKey");
        collectable = copyNonNegative(collectable, "collectable");
        baselinePreserved = copyNonNegative(baselinePreserved, "baselinePreserved");
        excessNotCollected = copyNonNegative(excessNotCollected, "excessNotCollected");
        explicitLeaveKeys = List.copyOf(Objects.requireNonNull(explicitLeaveKeys, "explicitLeaveKeys"));
        Objects.requireNonNull(blockerCode, "blockerCode");
    }

    public int requested(String key) {
        return collectable.getOrDefault(key, 0);
    }

    public static OutputDelta compute(CollectionPlan plan, OutputPolicy policy, Map<String, Integer> observed,
            Map<String, Integer> baseline) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(policy, "policy");
        Map<String, Integer> obs = nonNegative(observed, "observed");
        Map<String, Integer> base = nonNegative(baseline, "baseline");
        LinkedHashMap<String, Integer> deltas = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> collectable = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> preserved = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> excess = new LinkedHashMap<>();
        List<String> leave = new ArrayList<>();
        boolean stale = false;
        for (OutputSpec spec : plan.outputs()) {
            String key = OutputClassifier.key(spec);
            int b = base.getOrDefault(key, 0);
            int o = obs.getOrDefault(key, 0);
            int delta = o - b;
            deltas.put(key, delta);
            preserved.put(key, b);
            if (delta < 0) {
                stale = true;
                continue;
            }
            OutputDisposition disposition = OutputClassifier.disposition(policy, spec);
            if (disposition == OutputDisposition.LEAVE_EXPLICIT) {
                leave.add(key);
                if (delta > 0) excess.put(key, delta);
                continue;
            }
            if (OutputClassifier.requiresCountedTarget(spec)) {
                int expected = plan.expectedFor(key);
                int received = plan.receivedFor(key);
                int remaining = Math.max(0, expected - received);
                int want = Math.min(remaining, delta);
                if (want > 0) collectable.put(key, want);
                if (delta > want) excess.put(key, delta - want);
            } else {
                // Chanced extras: collect observed delta only, with no target or top-up threshold.
                if (delta > 0) collectable.put(key, delta);
            }
        }
        if (stale) {
            // A negative observed-vs-baseline delta invalidates the whole fresh read: collect nothing.
            return new OutputDelta(deltas, Map.of(), preserved, Map.of(), List.of(), STALE);
        }
        return new OutputDelta(deltas, collectable, preserved, excess, leave, "");
    }

    private static Map<String, Integer> copyNonNegative(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " values must be >= 0");
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Integer> copySigned(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank()) throw new IllegalArgumentException(name + " key must not be blank");
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Integer> nonNegative(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " values must be >= 0");
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }
}
