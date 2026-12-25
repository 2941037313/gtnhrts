package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;

public record OtherRawOutput(ItemKey item, FluidKey fluid, int count, int chanceCode, OutputRole role) {
}
