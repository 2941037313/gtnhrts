package com.gtnhrts.rts.api.build;

import java.util.List;
import java.util.Objects;

/**
 * Immutable demolition order. An unconfirmed order ({@code confirmed=false}) must not execute.
 * Delivered demolition is irreversible: cancellation, failure or partial completion produces a
 * separate {@link RepairOrder} from the world diff instead of rolling anything back. Chain removal
 * is capped by {@link #MAX_CHAIN_REMOVE} with the explicit target list preserved.
 */
public record DemolitionOrder(
        String orderId,
        int dimension,
        List<DemolitionTarget> targets,
        boolean confirmed) {

    /** Frozen upper bound for chain/area demolition expansion. */
    public static final int MAX_CHAIN_REMOVE = 512;

    public DemolitionOrder {
        Objects.requireNonNull(orderId, "orderId");
        targets = List.copyOf(Objects.requireNonNull(targets, "targets"));
    }
}
