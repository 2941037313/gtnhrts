package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/** Validates the frozen C04 policy cost order; never substitutes defaults or reorders terms. */
public final class CostOrderValidator {
    public static final String TIE_BREAK_VERSION = "v1";
    private CostOrderValidator() { }
    public static void validate(PlanPolicy policy) {
        if (policy == null) throw unsupported("policy required");
        if (policy.mode() == null) throw unsupported("policy mode required");
        if (policy.costOrder() == null) throw unsupported("costOrder required");
        List<CostTerm> order = policy.costOrder();
        if (order.isEmpty()) throw unsupported("costOrder must not be empty");
        EnumSet<CostTerm> seen = EnumSet.noneOf(CostTerm.class);
        for (CostTerm term : order) {
            if (term == null) throw unsupported("null cost term");
            if (!seen.add(term)) throw unsupported("duplicate cost term: " + term);
        }
        if (order.get(order.size() - 1) != CostTerm.RECIPE_ID)
            throw unsupported("costOrder must end with RECIPE_ID");
        if (!TIE_BREAK_VERSION.equals(policy.tieBreakVersion()))
            throw unsupported("unsupported tieBreakVersion: " + policy.tieBreakVersion());
        if (policy.pins() == null) throw unsupported("pins required");
        for (Map.Entry<ResourceKey, RecipeId> pin : policy.pins().entrySet()) {
            if (pin.getKey() == null || pin.getValue() == null) throw unsupported("pin key and recipeId required");
        }
    }
    public static List<CostTerm> effectiveOrder(PlanPolicy policy) {
        validate(policy);
        return List.copyOf(policy.costOrder());
    }
    private static IllegalArgumentException unsupported(String detail) {
        return new IllegalArgumentException(CostCodes.UNSUPPORTED + ": " + detail);
    }
}
