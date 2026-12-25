package com.gtnhrts.production.recipe;

import gregtech.api.util.GTRecipe;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class BlastFurnaceHeatTest {
    @Test void industrialFurnaceReadsTheSameTemperatureAsValidateRecipe() {
        // 不初始化游戏配方注册表，只保留 GTRecipe 的真实字段。
        var recipe = mock(GTRecipe.class);
        recipe.mSpecialValue = 2700;
        assertEquals(2700, GtRecipeReader.requiredHeat("gt.recipe.blastfurnace", recipe));
        assertEquals(0, GtRecipeReader.requiredHeat("gt.recipe.primitiveblastfurnace", recipe));
    }
}
