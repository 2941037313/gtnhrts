package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/**
 * P057 candidate route summary with confirmed total work/duration and worst-case material base.
 * P061 never re-solves batches, alternatives, tools, fuel or probabilities.
 */
public record RouteCandidate(RecipeId recipeId, int stageIndex, String stageId, int depth, boolean pinned,
        boolean recycle, int tinkersUses, Map<ResourceKey, Long> materialBase, long durationTicks,
        int machineTier, boolean feasible, String statusCode) {
    public RouteCandidate {
        Objects.requireNonNull(recipeId, "recipeId");
        if (stageIndex < 0 || depth < 0 || tinkersUses < 0 || durationTicks < 0 || machineTier < 0)
            throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": negative route candidate field");
        stageId = stageId == null ? "" : stageId;
        materialBase = CostVector.normalizeMaterial(materialBase);
        statusCode = statusCode == null ? "" : statusCode;
        if (!statusCode.isEmpty() && !CostCodes.isKnownPlanCode(statusCode))
            throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": unknown plan status code");
    }
    public CostVector costVector() { return CostVector.from(this); }
}
