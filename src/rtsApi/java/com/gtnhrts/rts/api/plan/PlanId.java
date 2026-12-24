package com.gtnhrts.rts.api.plan;

import java.util.Objects;

/** Opaque plan identity; never reused and never part of plan hashes. */
public record PlanId(String value) {

    public PlanId {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("plan id must not be empty");
        }
    }
}
