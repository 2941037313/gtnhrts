package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.Objects;

/** Per-tool reserved durability and replacement requirement (tool itself is never consumed). */
public record ToolProvision(ItemKey tool, int totalUses, int availableUses, int deficitUses,
        boolean replacementRequired, boolean replacementPlanned) {
    public ToolProvision {
        Objects.requireNonNull(tool, "tool");
        if (totalUses < 0 || availableUses < 0 || deficitUses < 0)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": negative tool provision");
        if (deficitUses != Math.max(0, totalUses - availableUses))
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": deficit must equal max(0,total-available)");
        if (replacementPlanned && !replacementRequired)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": planned replacement requires replacement");
    }
}
