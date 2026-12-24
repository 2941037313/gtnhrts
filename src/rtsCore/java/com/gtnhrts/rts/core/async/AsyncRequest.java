package com.gtnhrts.rts.core.async;

import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Generation;
import java.util.Objects;

/** Immutable background computation request bound to a generation, world revision and revision. */
public record AsyncRequest<T>(
        String operationKey,
        Generation generation,
        long worldRevision,
        long revision,
        Budget budget,
        String label,
        Compute<T> compute,
        Apply<T> apply) {

    private static final String KEY_PATTERN = "[A-Za-z0-9._:-]{1,96}";
    private static final String LABEL_PATTERN = "[a-z0-9][a-z0-9._-]{0,31}";

    public AsyncRequest {
        Objects.requireNonNull(operationKey, "operationKey");
        if (!operationKey.matches(KEY_PATTERN)) {
            throw new IllegalArgumentException("operationKey must match " + KEY_PATTERN);
        }
        Objects.requireNonNull(generation, "generation");
        if (worldRevision < 0L) {
            throw new IllegalArgumentException("worldRevision must be >= 0");
        }
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        Objects.requireNonNull(budget, "budget");
        Objects.requireNonNull(label, "label");
        if (!label.matches(LABEL_PATTERN)) {
            throw new IllegalArgumentException("label must match " + LABEL_PATTERN);
        }
        Objects.requireNonNull(compute, "compute");
        Objects.requireNonNull(apply, "apply");
    }
}
