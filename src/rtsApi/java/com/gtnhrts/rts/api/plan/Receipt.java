package com.gtnhrts.rts.api.plan;

import java.util.Objects;

/** C05 receipt: observed evidence, never a fabricated success. */
public record Receipt(String receiptId, ReceiptKind kind, String key, int expected, int observed, ReceiptStatus status,
        String sourceRef, long observedTick, String evidence) {
    public Receipt {
        requireText(receiptId, "receiptId");
        Objects.requireNonNull(kind, "kind");
        requireText(key, "key");
        if (expected < 0 || observed < 0 || observedTick < 0) {
            throw new IllegalArgumentException("expected, observed and observedTick must be >= 0");
        }
        Objects.requireNonNull(status, "status");
        requireText(sourceRef, "sourceRef");
        Objects.requireNonNull(evidence, "evidence");
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
