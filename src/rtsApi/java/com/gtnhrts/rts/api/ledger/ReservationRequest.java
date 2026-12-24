package com.gtnhrts.rts.api.ledger;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.SlotRef;
import java.util.Objects;

/** amount must be positive; STOCK/TOOL must lock a concrete slot; ttlTicks 0 never expires. */
public record ReservationRequest(
        TaskId taskId,
        ReservationKind kind,
        MatchMode match,
        ResourceAmount amount,
        SlotRef sourceSlot,
        boolean wholeUnitOnly,
        long ttlTicks) {

    public ReservationRequest {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(match, "match");
        Objects.requireNonNull(amount, "amount");
        if (amount.amount() <= 0) {
            throw new IllegalArgumentException("amount.amount() must be > 0");
        }
        if ((kind == ReservationKind.STOCK || kind == ReservationKind.TOOL)
                && (sourceSlot == null || sourceSlot.index() < 0)) {
            throw new IllegalArgumentException("STOCK/TOOL reservations require a concrete sourceSlot");
        }
        if (ttlTicks < 0) {
            throw new IllegalArgumentException("ttlTicks must be >= 0");
        }
    }
}
