package com.rtsforeman.legacy.ui.planner;

import com.rtsforeman.legacy.production.recipe.ItemKey;

import java.util.Locale;

/** The material transferred by a step. Filled cells in item slots are still items. */
public enum TreeMaterialKind {
    ITEM, LIQUID, GAS;

    public static TreeMaterialKind of(ItemKey key, Boolean gaseous) {
        if (key.isSmelteryFluid()) return LIQUID;
        if (!key.isFluid()) return ITEM;
        if (gaseous != null) return gaseous ? GAS : LIQUID;
        // Saved plans may reference fluids from an unavailable registry.
        return switch (key.getFluidName().toLowerCase(Locale.ROOT)) {
            case "oxygen", "nitrogen", "hydrogen", "air", "steam", "superheatedsteam",
                    "argon", "helium", "methane", "carbondioxide", "chlorine" -> GAS;
            default -> LIQUID;
        };
    }

    public String quantity(int count) {
        if (this == ITEM) return "×" + count;
        return count >= 1000 && count % 1000 == 0 ? count / 1000 + " B" : count + " mB";
    }
}
