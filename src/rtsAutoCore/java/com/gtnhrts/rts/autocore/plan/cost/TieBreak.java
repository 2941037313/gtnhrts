package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;

/**
 * Stable tie-break identity: (recipeId.canonical(), stageIndex, stageId, ResourceKey.canonical()).
 * Null recipe/resource components compare as empty strings.
 */
public final class TieBreak {
    private TieBreak() { }
    /** Pairwise comparison of two complete tie-break identities. */
    public static int compare(RecipeId leftRecipeId, int leftStageIndex, String leftStageId, ResourceKey leftResource,
            RecipeId rightRecipeId, int rightStageIndex, String rightStageId, ResourceKey rightResource) {
        return compareValues(canonicalRecipe(leftRecipeId), leftStageIndex, nullToEmpty(leftStageId),
                canonicalResource(leftResource), canonicalRecipe(rightRecipeId), rightStageIndex,
                nullToEmpty(rightStageId), canonicalResource(rightResource));
    }
    /**
     * Four-component form retained from the package synopsis: compares one tuple against the
     * canonical empty sentinel tuple. Pairwise sorting callers use the eight-argument overload or
     * compare key strings directly.
     */
    public static int compare(RecipeId recipeId, int stageIndex, String stageId, ResourceKey resource) {
        return compare(recipeId, stageIndex, stageId, resource, null, 0, "", null);
    }
    public static int compare(RouteCandidate left, RouteCandidate right) {
        if (left == null || right == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": candidate required");
        return compare(left.recipeId(), left.stageIndex(), left.stageId(), null,
                right.recipeId(), right.stageIndex(), right.stageId(), null);
    }
    public static String key(RecipeId recipeId, int stageIndex, String stageId, ResourceKey resource) {
        String r = canonicalRecipe(recipeId);
        String s = nullToEmpty(stageId);
        String k = canonicalResource(resource);
        StringBuilder out = new StringBuilder();
        out.append("r").append(r.length()).append(':').append(r);
        out.append("|i").append(stageIndex).append('|');
        out.append("s").append(s.length()).append(':').append(s);
        out.append("|k").append(k.length()).append(':').append(k);
        return out.toString();
    }
    static int compareValues(String lr, int li, String ls, String lk, String rr, int ri, String rs, String rk) {
        int c = lr.compareTo(rr);
        if (c != 0) return c;
        c = Integer.compare(li, ri);
        if (c != 0) return c;
        c = ls.compareTo(rs);
        if (c != 0) return c;
        return lk.compareTo(rk);
    }
    static String canonicalRecipe(RecipeId id) { return id == null ? "" : id.canonical(); }
    static String canonicalResource(ResourceKey key) { return key == null ? "" : key.canonical(); }
    private static String nullToEmpty(String value) { return value == null ? "" : value; }
}
