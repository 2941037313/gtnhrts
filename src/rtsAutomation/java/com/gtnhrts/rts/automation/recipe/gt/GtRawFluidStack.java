package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.resource.FluidKey;
import java.util.Objects;

public record GtRawFluidStack(FluidKey fluid, int amountMb) {
    public GtRawFluidStack { Objects.requireNonNull(fluid, "fluid"); }
}
