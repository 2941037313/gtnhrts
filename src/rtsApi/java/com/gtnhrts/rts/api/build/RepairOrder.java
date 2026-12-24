package com.gtnhrts.rts.api.build;

import java.util.List;
import java.util.Objects;

/**
 * Explicit new-task repair order derived from a world diff. {@code sourceOrderId} identifies the
 * demolition or build order whose delivered effects are being repaired; cells are an immutable copy
 * and reason is non-null diagnostic text.
 */
public record RepairOrder(
        String repairId,
        int dimension,
        String sourceOrderId,
        List<RepairCell> cells,
        String reason) {

    public RepairOrder {
        Objects.requireNonNull(repairId, "repairId");
        Objects.requireNonNull(sourceOrderId, "sourceOrderId");
        cells = List.copyOf(Objects.requireNonNull(cells, "cells"));
        Objects.requireNonNull(reason, "reason");
    }
}
