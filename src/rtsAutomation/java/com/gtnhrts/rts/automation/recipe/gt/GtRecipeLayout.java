package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

public record GtRecipeLayout(RecipeId recipeId, String mapKey, String machineGroup,
        RecipeKind machineKind, List<ItemKey> itemInputs, List<FluidKey> fluidInputs,
        int circuitConfig, GtSpecialSlotRule specialSlot, List<ItemKey> controllerSlot,
        List<ItemKey> outputs, long euT, int durationTicks) {
    public GtRecipeLayout {
        Objects.requireNonNull(recipeId, "recipeId");
        if (mapKey == null || mapKey.isBlank() || machineGroup == null || machineGroup.isBlank()) {
            throw new IllegalArgumentException("layout mapKey/machineGroup required");
        }
        Objects.requireNonNull(machineKind, "machineKind");
        itemInputs = keys(itemInputs, "itemInputs");
        fluidInputs = fluids(fluidInputs, "fluidInputs");
        if (circuitConfig < 0) throw new IllegalArgumentException("circuitConfig must be >= 0");
        Objects.requireNonNull(specialSlot, "specialSlot");
        controllerSlot = keys(controllerSlot, "controllerSlot");
        outputs = keys(outputs, "outputs");
        if (durationTicks <= 0) throw new IllegalArgumentException("durationTicks must be > 0");
    }
    private static <T> List<T> keys(List<T> source, String name) {
        Objects.requireNonNull(source, name);
        List<T> out = new ArrayList<>();
        for (T value : source) out.add(Objects.requireNonNull(value, name));
        return List.copyOf(out);
    }
    private static List<FluidKey> fluids(List<FluidKey> source, String name) { return keys(source, name); }
}
