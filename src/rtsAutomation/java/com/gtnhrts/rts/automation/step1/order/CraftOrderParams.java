package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parsed immutable task params of one {@code step1.craft_order}. Task params are short strings
 * only; optional station/storage ids are omitted when empty.
 */
public record CraftOrderParams(RecipeId recipeId, String goalKey, int quantity, String stationId,
        String storageId, String planId) {

    public CraftOrderParams {
        if (recipeId == null) throw new IllegalArgumentException("recipeId");
        if (goalKey == null || goalKey.isEmpty()) throw new IllegalArgumentException("goalKey");
        if (quantity < OrderCodes.MIN_QUANTITY || quantity > OrderCodes.MAX_QUANTITY) {
            throw new IllegalArgumentException("quantity out of range");
        }
        stationId = stationId == null ? "" : stationId;
        storageId = storageId == null ? "" : storageId;
        planId = planId == null ? "" : planId;
    }

    /** Builds the persisted task param map (deterministic key order, no empty values). */
    public static Map<String, String> encode(RecipeId recipeId, String goalKey, int quantity,
            String stationId, String storageId, String planId) {
        if (recipeId == null || goalKey == null || goalKey.isEmpty()) {
            throw new IllegalArgumentException("recipe/goal required");
        }
        if (quantity < OrderCodes.MIN_QUANTITY || quantity > OrderCodes.MAX_QUANTITY) {
            throw new IllegalArgumentException("quantity out of range");
        }
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put(OrderCodes.PARAM_RECIPE_ID, recipeId.canonical());
        params.put(OrderCodes.PARAM_GOAL_KEY, goalKey);
        params.put(OrderCodes.PARAM_QUANTITY, Integer.toString(quantity));
        if (stationId != null && !stationId.isEmpty()) {
            params.put(OrderCodes.PARAM_STATION_ID, stationId);
        }
        if (storageId != null && !storageId.isEmpty()) {
            params.put(OrderCodes.PARAM_STORAGE_ID, storageId);
        }
        if (planId != null && !planId.isEmpty()) {
            params.put(OrderCodes.PARAM_PLAN_ID, planId);
        }
        return params;
    }

    /**
     * Parses persisted params. Unknown extra keys are ignored for forward compatibility; all known
     * keys are strictly validated. Returns null when required fields are missing or invalid.
     */
    public static CraftOrderParams parse(Map<String, String> params) {
        if (params == null) return null;
        try {
            String recipe = params.get(OrderCodes.PARAM_RECIPE_ID);
            String goal = params.get(OrderCodes.PARAM_GOAL_KEY);
            String qtyText = params.get(OrderCodes.PARAM_QUANTITY);
            if (recipe == null || recipe.isEmpty() || goal == null || goal.isEmpty()
                    || qtyText == null || !qtyText.matches("[0-9]{1,2}")) {
                return null;
            }
            int quantity = Integer.parseInt(qtyText);
            if (quantity < OrderCodes.MIN_QUANTITY || quantity > OrderCodes.MAX_QUANTITY) {
                return null;
            }
            return new CraftOrderParams(RecipeId.parse(recipe), goal, quantity,
                    params.getOrDefault(OrderCodes.PARAM_STATION_ID, ""),
                    params.getOrDefault(OrderCodes.PARAM_STORAGE_ID, ""),
                    params.getOrDefault(OrderCodes.PARAM_PLAN_ID, ""));
        } catch (RuntimeException invalid) {
            return null;
        }
    }
}
