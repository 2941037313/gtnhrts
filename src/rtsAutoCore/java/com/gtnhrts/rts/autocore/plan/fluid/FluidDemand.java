package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import java.util.Objects;

/** One resolved per-batch fluid input line before whole-unit rounding. */
public record FluidDemand(
        FluidKey fluid,
        int mbPerBatch,
        FluidContainerKind carrierKind,
        int containerCapacityMb,
        boolean wholeUnitOnly) {

    public FluidDemand {
        Objects.requireNonNull(fluid, "fluid");
        if (mbPerBatch <= 0) {
            throw new IllegalArgumentException("RTS-PLAN-010 mbPerBatch must be > 0");
        }
        Objects.requireNonNull(carrierKind, "carrierKind");
        if (containerCapacityMb <= 0) {
            throw new IllegalArgumentException("RTS-PLAN-015 capacity must be > 0");
        }
    }
}
