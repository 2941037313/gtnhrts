package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/** Worst-case fuel requirement after explicitly allowed confirmed residual credit. */
public record FuelProvision(List<ResourceKey> fuelKeys, int unitsPerBatch, int batches, int requiredUnits,
        int availableUnits, int deficitUnits, int requiredBurnTicks, int creditedResidualTicks,
        boolean residualAllowed, int burnTicksPerUnit) {
    public FuelProvision {
        if (fuelKeys == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": fuelKeys required");
        List<ResourceKey> sorted = new ArrayList<>(fuelKeys);
        if (sorted.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": null fuel key");
        sorted.sort(Comparator.comparing(ResourceKey::canonical));
        fuelKeys = List.copyOf(sorted);
        if (unitsPerBatch < 0 || batches < 0 || requiredUnits < 0 || availableUnits < 0 || deficitUnits < 0
                || requiredBurnTicks < 0 || creditedResidualTicks < 0 || burnTicksPerUnit < 0)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": negative fuel provision");
    }
    public static FuelProvision none() {
        return new FuelProvision(List.of(), 0, 0, 0, 0, 0, 0, 0, false, 0);
    }
    public boolean isEmpty() { return fuelKeys.isEmpty() && unitsPerBatch == 0 && requiredUnits == 0; }
}
