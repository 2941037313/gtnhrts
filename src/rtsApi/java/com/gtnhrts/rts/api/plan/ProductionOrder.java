package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.data.ScopeId;
import java.util.Objects;

/** C05 durable production-order projection. */
public record ProductionOrder(String orderId, String taskId, String entryId, ScopeId scope, String targetKey,
        int targetCount, int confirmedProduced, OrderState state, int planGeneration, String baselineRef,
        long openedTick) {
    public ProductionOrder {
        requireText(orderId, "orderId");
        requireText(taskId, "taskId");
        requireText(entryId, "entryId");
        Objects.requireNonNull(scope, "scope");
        requireText(targetKey, "targetKey");
        if (targetCount < 0 || confirmedProduced < 0 || planGeneration < 0 || openedTick < 0) {
            throw new IllegalArgumentException("counts, planGeneration and openedTick must be >= 0");
        }
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(baselineRef, "baselineRef");
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
