package com.gtnhrts.rts.api.plan;

import java.util.Objects;

/** C05 evidence for a dynamically reassigned station. */
public record PlanDeviation(String fromStation, String toStation, String reasonCode, long tick) {
    public PlanDeviation {
        requireText(fromStation, "fromStation");
        requireText(toStation, "toStation");
        requireText(reasonCode, "reasonCode");
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
