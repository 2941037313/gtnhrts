package com.gtnhrts.rts.api.storage;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Per-step receipt bounded by requested = confirmed + lost + still unknown/unmoved. */
public record TransferReceipt(
        String receiptId,
        int stepIndex,
        ResourceKey key,
        long requestedAmount,
        long confirmedAmount,
        long lostAmount,
        ReceiptState state,
        Map<String, String> evidence,
        long observedAtTick) {

    public TransferReceipt {
        Objects.requireNonNull(receiptId, "receiptId");
        if (receiptId.isEmpty()) {
            throw new IllegalArgumentException("receiptId must not be empty");
        }
        if (stepIndex < 0) {
            throw new IllegalArgumentException("stepIndex must be >= 0");
        }
        Objects.requireNonNull(key, "key");
        if (requestedAmount < 0) {
            throw new IllegalArgumentException("requestedAmount must be >= 0");
        }
        if (confirmedAmount < 0) {
            throw new IllegalArgumentException("confirmedAmount must be >= 0");
        }
        if (lostAmount < 0) {
            throw new IllegalArgumentException("lostAmount must be >= 0");
        }
        if (lostAmount > requestedAmount || confirmedAmount > requestedAmount - lostAmount) {
            throw new IllegalArgumentException("confirmedAmount + lostAmount must be <= requestedAmount");
        }
        Objects.requireNonNull(state, "state");
        evidence = copyEvidence(evidence);
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
    }

    private static Map<String, String> copyEvidence(Map<String, String> source) {
        Objects.requireNonNull(source, "evidence");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "evidence key"),
                    Objects.requireNonNull(entry.getValue(), "evidence value"));
        }
        return Collections.unmodifiableMap(copy);
    }
}
