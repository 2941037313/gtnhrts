package com.gtnhrts.rts.autocore.plan.batch;

import java.util.Objects;

/**
 * Effective per-batch quantum decision for one ingredient.
 *
 * <p>P058's exact file write set has no separate QuantumKind.java, so the frozen kind names
 * are nested here as {@link QuantumKind}.</p>
 */
public record QuantumResolution(boolean valid, int quantum, QuantumKind kind, String reason) {

    public enum QuantumKind {
        EXPLICIT,
        DERIVED_FLUID,
        DERIVED_FIXED_SLOT,
        DERIVED_UNIT
    }

    public QuantumResolution {
        Objects.requireNonNull(kind, "kind");
        if (quantum < 0) {
            throw new IllegalArgumentException("quantum must be >= 0");
        }
        if (reason != null && reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank when present");
        }
        if (!valid && reason == null) {
            throw new IllegalArgumentException("invalid quantum needs a reason");
        }
    }

    public static QuantumResolution valid(int quantum, QuantumKind kind) {
        if (quantum <= 0) {
            throw new IllegalArgumentException("valid quantum must be > 0");
        }
        return new QuantumResolution(true, quantum, kind, null);
    }

    public static QuantumResolution invalid(String reason, QuantumKind kind) {
        Objects.requireNonNull(kind, "kind");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason required");
        }
        return new QuantumResolution(false, 0, kind, reason);
    }

    public static QuantumResolution ignored() {
        return new QuantumResolution(true, 0, QuantumKind.DERIVED_UNIT, "not_consumed");
    }
}
