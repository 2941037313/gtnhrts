package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CraftGridLayoutTest {
    private final IngredientSpec gravel = IngredientSpec.consumed(new ItemKey("minecraft:gravel", 0), 1);

    @Test
    void shapelessFlintUsesThreeSeparateBackpackSlots() {
        List<IngredientSpec> recipe = Arrays.asList(gravel, gravel, gravel, null, null, null, null, null, null);
        assertEquals(Arrays.asList(gravel, gravel, gravel, null), CraftStationAction.layoutForGrid(recipe, false, 4));
        assertEquals(recipe, CraftStationAction.layoutForGrid(recipe, false, 9));
    }

    @Test
    void fourthShapelessIngredientFitsButFifthDoesNot() {
        IngredientSpec log = IngredientSpec.consumed(new ItemKey("minecraft:log", 0), 1);
        assertEquals(Arrays.asList(gravel, gravel, gravel, log),
                CraftStationAction.layoutForGrid(Arrays.asList(gravel, null, gravel, gravel, log), false, 4));
        assertNull(CraftStationAction.layoutForGrid(Arrays.asList(gravel, gravel, gravel, gravel, log), false, 4));
    }

    @Test
    void shapedRecipesKeepTheirRowAndColumnOffsets() {
        List<IngredientSpec> recipe = Arrays.asList(null, gravel, null, gravel, null, null, null, null, null);
        assertEquals(Arrays.asList(null, gravel, gravel, null), CraftStationAction.layoutForGrid(recipe, true, 4));
        assertNull(CraftStationAction.layoutForGrid(Arrays.asList(gravel, gravel, gravel), true, 4));
    }
}
