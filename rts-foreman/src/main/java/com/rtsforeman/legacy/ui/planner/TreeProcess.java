package com.rtsforeman.legacy.ui.planner;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.RecipeStep;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

/** A recipe map, not a physical station. Keep recipes with different circuits and inputs selectable. */
public record TreeProcess(RecipeStep.Kind kind, String map) {
    public static TreeProcess of(RecipeStep recipe) {
        return new TreeProcess(recipe.kind, recipe.machineId);
    }

    public static Map<TreeProcess, Integer> counts(List<RecipeStep> recipes) {
        Map<TreeProcess, Integer> result = new LinkedHashMap<>();
        for (var recipe : recipes) result.merge(of(recipe), 1, Integer::sum);
        return result;
    }

    public String name() {
        return switch (kind) {
            case CRAFTING_2X2 -> zhEn("背包合成", "Inventory");
            case CRAFTING_3X3 -> zhEn("工作台", "Crafting table");
            case SMELTING -> zhEn("熔炉", "Furnace");
            default -> RtsI18n.machineName(map);
        };
    }
}
