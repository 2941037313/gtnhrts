package com.gtnhrts.rts.autocore.production.dispatch;

import com.gtnhrts.rts.api.recipe.RecipeKind;
import java.util.Objects;

/**
 * Explicit capability requirements for a stage. C04 PlanStage carries recipe identity but not
 * the recipe's machine group/tier/heat/cleanroom/circuit constraints; the caller supplies them
 * here from its recipe/catalog view. A null group or kind means "not constrained by caller".
 */
public record StageRequirements(String machineGroup, RecipeKind recipeKind, int minTier, int minHeatK, boolean cleanroom,
        Integer circuit, boolean requirePowered) {
    public StageRequirements {
        if (machineGroup != null && machineGroup.isBlank()) {
            throw new IllegalArgumentException("machineGroup must be null or non-blank");
        }
        if (minTier < 0 || minHeatK < 0 || (circuit != null && circuit < 1)) {
            throw new IllegalArgumentException("tier/heat must be >= 0 and circuit >= 1 when present");
        }
    }

    public static StageRequirements none() {
        return new StageRequirements(null, null, 0, 0, false, null, true);
    }

    public boolean hasCapabilityPredicate() {
        return machineGroup != null || recipeKind != null || minTier > 0 || minHeatK > 0 || cleanroom || circuit != null;
    }
}
