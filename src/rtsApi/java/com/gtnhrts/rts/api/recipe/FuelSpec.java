package com.gtnhrts.rts.api.recipe;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Objects;

/** Explicit fuel alternatives and worst-case per-batch burn requirements. */
public record FuelSpec(
        List<ItemKey> anyOfItems,
        List<FluidKey> anyOfFluids,
        int minUnitsPerBatch,
        int burnTicksPerUnit,
        boolean residualAllowed) {

    public FuelSpec {
        anyOfItems = List.copyOf(Objects.requireNonNull(anyOfItems, "anyOfItems"));
        anyOfFluids = List.copyOf(Objects.requireNonNull(anyOfFluids, "anyOfFluids"));
        if (anyOfItems.isEmpty() && anyOfFluids.isEmpty()) {
            throw new IllegalArgumentException("fuel needs at least one alternative");
        }
        if (minUnitsPerBatch <= 0) {
            throw new IllegalArgumentException("minUnitsPerBatch must be > 0");
        }
        if (burnTicksPerUnit <= 0) {
            throw new IllegalArgumentException("burnTicksPerUnit must be > 0");
        }
    }
}
