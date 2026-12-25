package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import java.util.Objects;

/**
 * Physical container annotation over confirmedStockMb. It never contributes a second quantity;
 * containedMb is the total across count physical containers.
 */
public record FluidCarrier(
        FluidKey fluid,
        FluidContainerKind kind,
        int capacityMb,
        int count,
        int containedMb,
        boolean wholeUnitOnly) {

    public FluidCarrier {
        Objects.requireNonNull(kind, "kind");
        if (capacityMb <= 0 || count < 1 || containedMb < 0) {
            throw new IllegalArgumentException("RTS-PLAN-015 invalid carrier shape");
        }
        long full = (long) capacityMb * count;
        if (full > Integer.MAX_VALUE || containedMb > full) {
            throw new IllegalArgumentException("RTS-PLAN-015 carrier containedMb out of range");
        }
        if (containedMb > 0 && fluid == null) {
            throw new IllegalArgumentException("RTS-PLAN-015 non-empty carrier needs a fluid");
        }
        if (wholeUnitOnly && containedMb != 0 && containedMb != full) {
            throw new IllegalArgumentException("RTS-PLAN-015 whole-unit carrier must be empty or full");
        }
    }

    public long totalCapacityMb() {
        return (long) capacityMb * count;
    }
}
