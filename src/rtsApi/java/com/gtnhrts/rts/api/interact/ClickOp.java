package com.gtnhrts.rts.api.interact;

import java.util.Objects;

/** One uniquely identified click intent bound to an observed window identity. */
public record ClickOp(
        String opId,
        WindowIdentity expectedWindow,
        int slot,
        ClickKind kind,
        int button,
        String expectedItemToken,
        int expectedCount) {

    public ClickOp {
        Objects.requireNonNull(opId, "opId");
        if (opId.isEmpty()) {
            throw new IllegalArgumentException("opId must not be empty");
        }
        Objects.requireNonNull(expectedWindow, "expectedWindow");
        if (slot < 0) {
            throw new IllegalArgumentException("slot must be >= 0");
        }
        Objects.requireNonNull(kind, "kind");
        if (expectedCount < 0) {
            throw new IllegalArgumentException("expectedCount must be >= 0");
        }
        if (expectedCount > 0 && (expectedItemToken == null || expectedItemToken.isEmpty())) {
            throw new IllegalArgumentException("expected item needs an expectedItemToken");
        }
    }
}
