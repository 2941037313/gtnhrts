package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/** Strategy filter and stable candidate ranking; never changes route feasibility or pins. */
public final class RouteRanker {
    private RouteRanker() { }
    public static RouteRanking rank(List<RouteCandidate> candidates, PlanPolicy policy) {
        CostOrderValidator.validate(policy);
        if (candidates == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": candidates required");
        List<RouteCandidate> allowed = new ArrayList<>();
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        for (RouteCandidate candidate : candidates) {
            if (candidate == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": null candidate");
            if (!candidate.feasible()) {
                String code = candidate.statusCode();
                if (CostCodes.RECYCLE_ONLY.equals(code) || CostCodes.PIN_UNSATISFIED.equals(code)) {
                    diagnostics.add(CostCodes.error(code, "candidate_infeasible", candidate.stageIndex(),
                            candidate.recipeId().canonical(), Map.of("stageId", candidate.stageId())));
                }
                continue;
            }
            if (candidate.recycle() && !policy.allowRecycle()) {
                diagnostics.add(CostCodes.error(CostCodes.RECYCLE_ONLY, "recycle_not_allowed", candidate.stageIndex(),
                        candidate.recipeId().canonical(), Map.of("stageId", candidate.stageId())));
                continue;
            }
            allowed.add(candidate);
        }
        // Explicit pins: a pin is satisfied only by a feasible allowed candidate that P057 marked
        // pinned for the pinned recipe. P061 never silently marks an unpinned route as pinned.
        if (!policy.pins().isEmpty()) {
            Set<RecipeId> pinnedRecipes = new HashSet<>();
            for (RouteCandidate candidate : allowed) if (candidate.pinned()) pinnedRecipes.add(candidate.recipeId());
            TreeMap<String, Map.Entry<ResourceKey, RecipeId>> pins = new TreeMap<>();
            for (Map.Entry<ResourceKey, RecipeId> pin : policy.pins().entrySet())
                pins.put(pin.getKey().canonical(), pin);
            for (Map.Entry<String, Map.Entry<ResourceKey, RecipeId>> entry : pins.entrySet()) {
                RecipeId pinnedRecipe = entry.getValue().getValue();
                if (!pinnedRecipes.contains(pinnedRecipe)) {
                    diagnostics.add(CostCodes.error(CostCodes.PIN_UNSATISFIED, "pin_unsatisfied", -1, entry.getKey(),
                            Map.of("recipeId", pinnedRecipe.canonical())));
                }
            }
        }
        allowed.sort(CostModel.comparator(policy));
        return new RouteRanking(allowed, diagnostics);
    }
}
