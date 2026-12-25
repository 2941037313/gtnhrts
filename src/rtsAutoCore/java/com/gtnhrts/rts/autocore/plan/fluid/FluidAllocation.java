package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import java.util.Objects;

/** Immutable start/consumption/residue line for one resolved input fluid. */
public record FluidAllocation(
        int stageIndex,
        ResourceKey fluid,
        int requiredMb,
        int startMb,
        int consumedMb,
        int residueMb,
        int wholeUnits,
        int returnedShells,
        FluidContainerKind carrierKind,
        int containerCapacityMb) {

    public FluidAllocation {
        Objects.requireNonNull(fluid, "fluid");
        Objects.requireNonNull(carrierKind, "carrierKind");
        if (stageIndex < 0 || requiredMb < 0 || startMb < 0 || consumedMb < 0 || residueMb < 0
                || wholeUnits < 0 || returnedShells < 0 || containerCapacityMb <= 0) {
            throw new IllegalArgumentException("RTS-PLAN-010 invalid allocation dimensions");
        }
        if (carrierKind == FluidContainerKind.UNKNOWN) {
            throw new IllegalArgumentException("RTS-PLAN-002 unknown carrier kind in allocation");
        }
        if (requiredMb != consumedMb || (long) consumedMb + residueMb != startMb) {
            throw new IllegalArgumentException("RTS-PLAN-010 allocation conservation violated");
        }
        if (wholeUnits != startMb / containerCapacityMb) {
            throw new IllegalArgumentException("RTS-PLAN-010 wholeUnits must equal startMb/unitMb");
        }
        int expectedShells = FluidStartRules.returnsShell(carrierKind) ? wholeUnits : 0;
        if (returnedShells != expectedShells) {
            throw new IllegalArgumentException("RTS-PLAN-010 returnedShells do not match carrier kind");
        }
    }
}
