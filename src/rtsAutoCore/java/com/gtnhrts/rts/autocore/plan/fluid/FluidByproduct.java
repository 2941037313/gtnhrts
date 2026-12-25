package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import java.util.Objects;

/** Immutable produced/collected/residue line for one resolved fluid output. */
public record FluidByproduct(
        int stageIndex,
        ResourceKey fluid,
        int producedMb,
        int collectedMb,
        int residueMb,
        boolean guaranteed,
        int wholeUnits,
        FluidContainerKind carrierKind) {

    public FluidByproduct {
        Objects.requireNonNull(fluid, "fluid");
        Objects.requireNonNull(carrierKind, "carrierKind");
        if (stageIndex < 0 || producedMb < 0 || collectedMb < 0 || residueMb < 0
                || wholeUnits < 0) {
            throw new IllegalArgumentException("RTS-PLAN-015 invalid byproduct dimensions");
        }
        if (carrierKind == FluidContainerKind.UNKNOWN) {
            throw new IllegalArgumentException("RTS-PLAN-002 unknown carrier kind in byproduct");
        }
        if ((long) collectedMb + residueMb != producedMb) {
            throw new IllegalArgumentException("RTS-PLAN-015 byproduct conservation violated");
        }
    }
}
