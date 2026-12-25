package com.gtnhrts.rts.autocore.plan.batch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Capacity comparison for one batch; fits iff no physical dimension is exceeded. */
public record SlotFit(boolean fits, SlotUsage required, SlotUsage capacity, List<String> exceeded) {

    public SlotFit {
        Objects.requireNonNull(required, "required");
        Objects.requireNonNull(capacity, "capacity");
        List<String> copy = new ArrayList<>();
        for (String field : Objects.requireNonNull(exceeded, "exceeded")) {
            String value = Objects.requireNonNull(field, "exceeded field");
            if (value.isBlank()) {
                throw new IllegalArgumentException("exceeded field must not be blank");
            }
            copy.add(value);
        }
        exceeded = Collections.unmodifiableList(copy);
        if (fits != exceeded.isEmpty()) {
            throw new IllegalArgumentException("fits must equal exceeded.isEmpty()");
        }
    }
}
