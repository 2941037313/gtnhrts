package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

public record FuelCandidate(ItemKey fuel, int burnTicks) {
    public FuelCandidate {
        Objects.requireNonNull(fuel, "fuel");
        if (burnTicks <= 0) throw new IllegalArgumentException("burnTicks must be > 0");
    }
}
