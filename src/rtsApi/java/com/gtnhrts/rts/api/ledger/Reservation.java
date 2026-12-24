package com.gtnhrts.rts.api.ledger;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import java.util.Objects;

/**
 * Immutable ledger snapshot. remaining() = reserved - confirmed - released - lost
 * (loaded is contained in remaining). sourceSlot is nullable; expiresAtTick 0 never expires.
 */
public record Reservation(
        ReservationId id,
        TaskId taskId,
        ReservationKind kind,
        ResourceKey key,
        long reservedAmount,
        long loadedAmount,
        long confirmedAmount,
        long releasedAmount,
        long lostAmount,
        ReservationState state,
        SlotRef sourceSlot,
        long updatedAtTick,
        long expiresAtTick) {

    public Reservation {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(key, "key");
        requireNonNegative(reservedAmount, "reservedAmount");
        requireNonNegative(loadedAmount, "loadedAmount");
        requireNonNegative(confirmedAmount, "confirmedAmount");
        requireNonNegative(releasedAmount, "releasedAmount");
        requireNonNegative(lostAmount, "lostAmount");
        if (confirmedAmount > reservedAmount
                || releasedAmount > reservedAmount - confirmedAmount
                || lostAmount > reservedAmount - confirmedAmount - releasedAmount) {
            throw new IllegalArgumentException("confirmed/released/lost must not exceed reservedAmount");
        }
        Objects.requireNonNull(state, "state");
        requireNonNegative(updatedAtTick, "updatedAtTick");
        requireNonNegative(expiresAtTick, "expiresAtTick");
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }

    /** reserved - confirmed - released - lost; loaded is part of this remaining balance. */
    public long remaining() {
        return reservedAmount - confirmedAmount - releasedAmount - lostAmount;
    }
}
