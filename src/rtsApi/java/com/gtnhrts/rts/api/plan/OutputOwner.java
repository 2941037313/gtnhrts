package com.gtnhrts.rts.api.plan;

import java.util.Objects;

/** C05 shared-output ownership: one output has one owner. */
public record OutputOwner(String orderId, int stageIndex, String claimId) {
    public OutputOwner {
        requireText(orderId, "orderId");
        requireText(claimId, "claimId");
        if (stageIndex < 0) {
            throw new IllegalArgumentException("stageIndex must be >= 0");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
