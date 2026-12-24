package com.gtnhrts.rts.core.async;

import com.gtnhrts.rts.core.runtime.Generation;
import java.util.Objects;

/** Immutable result passed to the main-thread apply callback. */
public record AsyncResult<T>(
        String operationId,
        String operationKey,
        T value,
        Generation generation,
        long worldRevision,
        long revision,
        long submittedTick,
        long completedTick) {

    public AsyncResult {
        Objects.requireNonNull(operationId, "operationId");
        if (operationId.isEmpty()) {
            throw new IllegalArgumentException("operationId must not be empty");
        }
        Objects.requireNonNull(operationKey, "operationKey");
        if (operationKey.isEmpty()) {
            throw new IllegalArgumentException("operationKey must not be empty");
        }
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(generation, "generation");
        requireNonNegative(worldRevision, "worldRevision");
        requireNonNegative(revision, "revision");
        requireNonNegative(submittedTick, "submittedTick");
        requireNonNegative(completedTick, "completedTick");
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0L) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }
}
