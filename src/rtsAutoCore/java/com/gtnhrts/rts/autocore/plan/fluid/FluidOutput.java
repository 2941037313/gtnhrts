package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import java.util.Objects;

/** One resolved per-batch fluid output line with P060-provided guaranteed classification. */
public record FluidOutput(
        FluidKey fluid,
        int mbPerBatch,
        boolean guaranteed,
        FluidContainerKind carrierKind,
        int containerCapacityMb) {

    public FluidOutput {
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
