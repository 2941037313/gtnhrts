package com.gtnhrts.rts.autocore.storage.flow;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable per-instruction flow progress; receipt ids make ledger application idempotent. */
public record FlowState(int batchIndex, Map<String, Long> confirmed, Map<String, Long> residual,
        List<StashRecord> stashes, List<String> appliedReceiptIds, boolean anyWorldChange, boolean unknown,
        String lastErrorCode) {
    public FlowState {
        if (batchIndex < 0) {
            throw new IllegalArgumentException("batchIndex must be >= 0");
        }
        confirmed = amounts(confirmed, "confirmed");
        residual = amounts(residual, "residual");
        stashes = List.copyOf(Objects.requireNonNull(stashes, "stashes"));
        appliedReceiptIds = List.copyOf(Objects.requireNonNull(appliedReceiptIds, "appliedReceiptIds"));
        Objects.requireNonNull(lastErrorCode, "lastErrorCode");
    }

    private static Map<String, Long> amounts(Map<String, Long> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<String, Long> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : source.entrySet()) {
            Objects.requireNonNull(entry.getKey(), name + " key");
            if (entry.getKey().isBlank()) {
                throw new IllegalArgumentException(name + " key must not be blank");
            }
            if (entry.getValue() == null || entry.getValue() < 0) {
                throw new IllegalArgumentException(name + " values must be >= 0");
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }

    public static FlowState initial() {
        return new FlowState(0, Map.of(), Map.of(), List.of(), List.of(), false, false, "");
    }
}
