package com.gtnhrts.features.bloodmagic;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AltarMealTest {
    @Test void ordinaryMealsFromVanillaAndPack() {
        assertTrue(AltarMeal.ordinary(ItemKey.of("minecraft:bread")));
        assertTrue(AltarMeal.ordinary(ItemKey.of("minecraft:cooked_porkchop")));
        assertTrue(AltarMeal.ordinary(ItemKey.of("harvestcraft:strawberrypieItem")));
        assertTrue(AltarMeal.ordinary(ItemKey.of("harvestcraft:strawberryyogurtItem")));
        assertTrue(AltarMeal.ordinary(ItemKey.of("harvestcraft:chickensandwichItem")));
        assertTrue(AltarMeal.ordinary(new ItemKey("gregtech:gt.metaitem.02", 14, "Toast", Set.of("foodToast"))));
    }

    @Test void rejectRawMeatToxicFoodAndRareItems() {
        assertFalse(AltarMeal.ordinary(ItemKey.of("minecraft:cooked_fish", 3)));
        for (String id : List.of("minecraft:beef", "minecraft:fish", "minecraft:chicken", "minecraft:rotten_flesh",
                "minecraft:spider_eye", "minecraft:poisonous_potato", "minecraft:golden_apple", "minecraft:golden_carrot",
                "harvestcraft:rawturkeyItem", "harvestcraft:muttonrawItem", "harvestcraft:epicbaconItem",
                "harvestcraft:poisonItem", "harvestcraft:anchovyItem", "harvestcraft:royaljellyItem",
                "harvestcraft:rawbeefsandwichItem", "unknown:foodItem")) assertFalse(AltarMeal.ordinary(ItemKey.of(id)), id);
    }

    @Test void waitForServerAndStopOnNoProgress() {
        assertEquals(AltarMeal.Result.WAIT, AltarMeal.progress(14, 14, 20, true));
        assertEquals(AltarMeal.Result.WAIT, AltarMeal.progress(14, 14, 35, false));
        assertEquals(AltarMeal.Result.ATE, AltarMeal.progress(14, 16, 38, false));
        assertEquals(AltarMeal.Result.ATE, AltarMeal.progress(16, 18, 34, false));
        assertEquals(AltarMeal.Result.BLOCKED, AltarMeal.progress(16, 16, 60, false));
        assertEquals(AltarMeal.Result.BLOCKED, AltarMeal.progress(16, 16, 120, true));
    }
}
