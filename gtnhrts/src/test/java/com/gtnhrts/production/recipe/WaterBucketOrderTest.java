package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WaterBucketOrderTest {
    private final ItemKey unfired = ItemKey.of("test:unfired_bucket");
    private final ItemKey paper = ItemKey.of("minecraft:paper");
    private final ItemKey pulp = ItemKey.of("test:pulp");
    private final ItemKey full = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater");
    private final ItemKey empty = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired");
    private final RecipeStep fill = new RecipeStep("water:clay_bucket", RecipeStep.Kind.WATER_FILL,
            "gtnhrts:water_source", 0, -1, 1, List.of(IngredientSpec.consumed(empty, 1)), List.of(),
            false, full, 1, List.of());

    private ProductionPlan plan(Map<ItemKey, Integer> stock, boolean returnsBucket) {
        RecipeStep craft = new RecipeStep("craft:paper", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(pulp, 8), IngredientSpec.consumed(full, 1)),
                List.of(), false, paper, 2, returnsBucket ? List.of(new RecipeStep.ItemAmount(empty, 1)) : List.of());
        RecipeStep fire = new RecipeStep("fire:bucket", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                List.of(IngredientSpec.consumed(unfired, 1)), List.of(), false, empty, 1, List.of());
        List<WorldStation> stations = List.of(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "工作台"),
                WorldStation.waterSource(new BlockPos3(2, 64, 0)), WorldStation.vanillaFurnace(new BlockPos3(3, 64, 0)));
        List<RecipeStep> recipes = stock.containsKey(unfired) ? List.of(craft, fill, fire) : List.of(craft, fill);
        Map<String, String> pins = new java.util.HashMap<>();
        pins.put(ProductionQueue.MANUAL_TREE_KEY, "1");
        for (RecipeStep recipe : recipes) pins.put(recipe.primaryOutput.canonicalKey(), PinnedRecipeSpec.encode(recipe));
        return ProductionPlanner.plan(paper, 32, true, stock, stations,
                key -> recipes.stream().filter(r -> r.primaryOutput.equals(key)).toList(), pins);
    }

    @Test
    void furnaceOnlyNeedsToMakeTheFirstBucket() {
        ProductionPlan plan = plan(Map.of(pulp, 128, unfired, 1), true);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.stages.stream().filter(s -> s.recipe.kind == RecipeStep.Kind.SMELTING)
                .mapToInt(s -> s.batches).sum());
    }

    @Test
    void manualTreeSeparatesWaterUsesFromPhysicalBucketShortage() {
        ProductionPlan plan = plan(Map.of(pulp, 128), true);
        assertFalse(plan.success);
        RecipeTreeNode water = plan.rootTree.children.stream().filter(n -> n.item.equals(full)).findFirst().orElseThrow();
        assertEquals(16, water.batches);
        assertEquals(1, water.children.get(0).requiredCount);
        assertEquals(1, plan.missing.stream().filter(m -> m.item.equals(empty)).findFirst().orElseThrow().missingCount);
        ProductionPlan consumed = plan(Map.of(pulp, 128), false);
        assertEquals(16, consumed.missing.stream().filter(m -> m.item.equals(empty)).findFirst().orElseThrow().missingCount);
    }

    @Test
    void onePhysicalBucketCanBeRefilledSixteenTimes() {
        ProductionPlan plan = plan(Map.of(pulp, 128, empty, 1), true);
        assertTrue(plan.success, plan.summary);
        assertEquals(1, plan.baseResourcesUsed.get(empty));
        assertEquals(16, plan.stages.stream().filter(s -> s.recipe.kind == RecipeStep.Kind.WATER_FILL)
                .mapToInt(s -> s.batches).sum());
        RecipeTreeNode water = plan.rootTree.children.stream().filter(n -> n.item.equals(full)).findFirst().orElseThrow();
        assertEquals(16, water.batches);
        assertEquals(1, water.children.get(0).requiredCount);
        ProductionPlan shortPulp = plan(Map.of(full, 1), true);
        assertFalse(shortPulp.success);
        assertTrue(shortPulp.missing.stream().noneMatch(m -> m.item.equals(empty)), shortPulp.summary);
    }
}
