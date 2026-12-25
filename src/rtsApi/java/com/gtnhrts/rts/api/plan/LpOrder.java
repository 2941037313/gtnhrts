package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** C05 Logistic Pipes order; there is no cancellation state or automatic order deletion. */
public record LpOrder(String orderId, String worldKey, String playerKey, String itemKey, int remaining, GridPos tablePos,
        LpOrderState state, long createdAtTick, long lastConfirmedTick, String orderFileRef) {
    public LpOrder {
        requireText(orderId, "orderId");
        requireText(worldKey, "worldKey");
        requireText(playerKey, "playerKey");
        requireText(itemKey, "itemKey");
        if (remaining < 0 || createdAtTick < 0 || lastConfirmedTick < 0) {
            throw new IllegalArgumentException("remaining and ticks must be >= 0");
        }
        Objects.requireNonNull(tablePos, "tablePos");
        Objects.requireNonNull(state, "state");
        requireText(orderFileRef, "orderFileRef");
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
