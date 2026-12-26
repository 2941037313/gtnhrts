package com.gtnhrts.rts.autocore.production.line;

import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Positive baseline-delta only. A negative delta anywhere, unknown observation, or incompatible
 * stale baseline yields no collectable delta and an explicit RTS-EXEC-014/015 blocker.
 */
public record ExternalIoDelta(String bindingId, Map<String, Long> delta, Map<String, Integer> baseline,
        Map<String, Integer> observed, String blockerCode) {
    public static final String BINDING_INVALID = "RTS-EXEC-014";
    public static final String UNSTABLE = "RTS-EXEC-015";

    public record ReceiptsCheck(boolean consistent, Map<String, Integer> authoritative, String blockerCode,
            Map<String, Integer> differingKeys) {
        public ReceiptsCheck {
            Objects.requireNonNull(authoritative, "authoritative");
            Objects.requireNonNull(blockerCode, "blockerCode");
            differingKeys = Collections.unmodifiableMap(new LinkedHashMap<>(new TreeMap<>(
                    Objects.requireNonNull(differingKeys, "differingKeys"))));
        }
    }

    public ExternalIoDelta {
        Objects.requireNonNull(bindingId, "bindingId");
        if (bindingId.isBlank()) throw new IllegalArgumentException("bindingId must not be blank");
        delta = signedCopy(delta, "delta");
        baseline = LineBaseline.copyCounts(baseline, "baseline");
        observed = LineBaseline.copyCounts(observed, "observed");
        Objects.requireNonNull(blockerCode, "blockerCode");
    }

    public static ExternalIoDelta compute(LineBaseline baseline, ExternalIoBinding binding,
            Map<String, Integer> currentObservation, boolean observationUsable) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(currentObservation, "currentObservation");
        Map<String, Integer> observed = LineBaseline.copyCounts(currentObservation, "currentObservation");
        if (!baseline.matches(binding)) {
            return new ExternalIoDelta(binding.bindingId(), Map.of(), baseline.counts(), observed,
                    BINDING_INVALID);
        }
        if (!observationUsable) {
            return new ExternalIoDelta(binding.bindingId(), Map.of(), baseline.counts(), observed, UNSTABLE);
        }
        TreeSet<String> keys = new TreeSet<>();
        keys.addAll(baseline.counts().keySet());
        keys.addAll(observed.keySet());
        TreeMap<String, Long> delta = new TreeMap<>();
        boolean unstable = false;
        for (String key : keys) {
            long base = baseline.baselineFor(key);
            long now = observed.getOrDefault(key, 0);
            if (now < base) unstable = true;
            delta.put(key, Math.max(0L, now - base));
        }
        if (unstable) {
            return new ExternalIoDelta(binding.bindingId(), Map.of(), baseline.counts(), observed, UNSTABLE);
        }
        return new ExternalIoDelta(binding.bindingId(), delta, baseline.counts(), observed, "");
    }

    public boolean stable() {
        return blockerCode.isEmpty();
    }

    public long deltaFor(String key) {
        return delta.getOrDefault(key, 0L);
    }

    /**
     * Compares observed delta with the sum of already confirmed receipts. Receipts always win;
     * any disagreement is reported as 015 and is never converted to an observed-only count.
     */
    public ReceiptsCheck checkReceipts(Map<String, Integer> confirmedReceiptSums) {
        Map<String, Integer> receipts = LineBaseline.copyCounts(confirmedReceiptSums, "confirmedReceiptSums");
        TreeSet<String> keys = new TreeSet<>();
        keys.addAll(delta.keySet());
        keys.addAll(receipts.keySet());
        TreeMap<String, Integer> diff = new TreeMap<>();
        for (String key : keys) {
            long observedDelta = delta.getOrDefault(key, 0L);
            int receiptSum = receipts.getOrDefault(key, 0);
            if (observedDelta != receiptSum) diff.put(key, receiptSum);
        }
        if (diff.isEmpty()) return new ReceiptsCheck(true, receipts, "", Map.of());
        return new ReceiptsCheck(false, receipts, UNSTABLE, diff);
    }

    private static Map<String, Long> signedCopy(Map<String, Long> source, String name) {
        Objects.requireNonNull(source, name);
        TreeMap<String, Long> sorted = new TreeMap<>();
        for (Map.Entry<String, Long> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Long value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException(name + " key/amount");
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
