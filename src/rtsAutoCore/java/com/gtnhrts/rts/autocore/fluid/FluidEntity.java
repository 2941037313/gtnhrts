package com.gtnhrts.rts.autocore.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import java.util.Objects;

/** One physical slot observed as either a container stack or a tank; never both in one entity. */
public record FluidEntity(
        SlotRef slot,
        FluidContainerKind kind,
        ItemKey containerItem,
        int containerCount,
        FluidKey fluid,
        long fluidMb,
        long capacityMb,
        boolean wholeUnitOnly,
        Confidence confidence,
        long observedAt) {
    public FluidEntity {
        if (slot == null || kind == null || confidence == null) throw new IllegalArgumentException("required field");
        if (kind == FluidContainerKind.UNKNOWN) throw new IllegalArgumentException("UNKNOWN container is not an entity");
        if (containerCount < 1) throw new IllegalArgumentException("containerCount must be >= 1");
        if (capacityMb <= 0L || fluidMb < 0L || fluidMb > capacityMb) {
            throw new IllegalArgumentException("fluid/capacity out of range");
        }
        if (observedAt < 0L) throw new IllegalArgumentException("observedAt");
        if (fluid == null ? fluidMb != 0L : fluidMb == 0L) {
            throw new IllegalArgumentException("empty entity needs null fluid and zero mB; non-empty needs a fluid key");
        }
        if (wholeUnitOnly && fluidMb != 0L && fluidMb != capacityMb) {
            throw new IllegalArgumentException("wholeUnitOnly entity must be empty or full");
        }
        if ((kind == FluidContainerKind.TANK || kind == FluidContainerKind.SUPER_TANK) && containerItem != null) {
            throw new IllegalArgumentException("tanks are not item containers");
        }
    }

    public long totalFluidMb() {
        return Math.multiplyExact(fluidMb, (long) containerCount);
    }

    public long totalCapacityMb() {
        return Math.multiplyExact(capacityMb, (long) containerCount);
    }
}
