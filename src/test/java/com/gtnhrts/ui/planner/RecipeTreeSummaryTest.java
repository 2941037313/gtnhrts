package com.gtnhrts.ui.planner;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class RecipeTreeSummaryTest {
    private static final ItemKey DEVICE = ItemKey.of("test:device");
    private static final ItemKey PART = ItemKey.of("test:part");
    private static final ItemKey WIRE = ItemKey.of("test:wire");
    private static final ItemKey COPPER = ItemKey.of("test:copper");
    private static final ItemKey TOOL = ItemKey.of("test:tool");

    private static final RecipeStep PRESS = new RecipeStep("press", RecipeStep.Kind.CRAFTING_2X2,
            "bench", 0, -1, 1, List.of(consumed(COPPER, 2)), List.of(), false, PART, 1,
            List.of(new RecipeStep.ItemAmount(WIRE, 1)));
    private static final RecipeStep ASSEMBLE = new RecipeStep("assembly", RecipeStep.Kind.CRAFTING_2X2,
            "bench", 0, -1, 1, List.of(consumed(PART, 1), consumed(WIRE, 3)), List.of(), false, DEVICE, 1, List.of());

    @Test
    void usesAllBatchesAndReusesToolAndByproduct() {
        var make = new ProductionPlan.PlannedStage(0, PRESS, null, 2, 2, Map.of(COPPER, 4), List.of(TOOL));
        var use = new ProductionPlan.PlannedStage(1, ASSEMBLE, null, 2, 2,
                Map.of(PART, 2, WIRE, 6), List.of(TOOL));
        RecipeTreeSummary summary = RecipeTreeSummary.from(ProductionPlan.ok(DEVICE, 2, List.of(make, use),
                Map.of(COPPER, 4, WIRE, 6), Map.of(COPPER, 4, WIRE, 4, TOOL, 1), null));
        assertEquals(Map.of(COPPER, 4, WIRE, 4, TOOL, 1), summary.materials);
        assertEquals(Map.of(PART, 2), summary.intermediates);
        assertEquals(Map.of(DEVICE, 2), summary.products);
        assertEquals(Map.of("bench", 4), summary.machines);
        assertTrue(summary.missing.isEmpty());
        assertEquals(1, summary.stations.size());
        var hand = summary.stations.get(0);
        assertFalse(hand.missing());
        assertEquals(0, hand.count());
        assertEquals(4, hand.batches());
    }

    @Test
    void countsPhysicalStationsInsteadOfCountingWorkBatchesOrRepeatedVisits() {
        var recipe = new RecipeStep("smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                List.of(consumed(COPPER, 1)), List.of(), false, PART, 1, List.of());
        var first = WorldStation.vanillaFurnace(new BlockPos3(4, 64, 8));
        var second = WorldStation.vanillaFurnace(new BlockPos3(5, 64, 8));
        var revisit = WorldStation.vanillaFurnace(new BlockPos3(4, 64, 8));
        var stages = List.of(
                new ProductionPlan.PlannedStage(0, recipe, first, 3, 3, Map.of(COPPER, 3), List.of()),
                new ProductionPlan.PlannedStage(1, recipe, second, 5, 5, Map.of(COPPER, 5), List.of()),
                new ProductionPlan.PlannedStage(2, recipe, revisit, 4, 4, Map.of(COPPER, 4), List.of()));
        var stock = Map.of(COPPER, 12);
        var summary = RecipeTreeSummary.from(ProductionPlan.ok(PART, 12, stages, stock, stock, null));
        assertEquals(1, summary.stations.size());
        var furnaces = summary.stations.get(0);
        assertSame(first, furnaces.station());
        assertEquals(2, furnaces.count());
        assertEquals(12, furnaces.batches());
        assertFalse(furnaces.missing());
    }

    @Test
    void anUninstalledMachineIsVisibleInAFailedPlanWithoutInflatingAvailableCount() {
        var recipe = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, "press", 2, -1, 80,
                List.of(consumed(COPPER, 1)), List.of(), false, PART, 1, List.of());
        var root = new RecipeTreeNode(PART, 6, 0, 6, recipe, null, 6, false, true, "", List.of());
        var summary = RecipeTreeSummary.from(ProductionPlan.fail(PART, 6, Map.of(), List.of(), root, ""));
        assertEquals(1, summary.stations.size());
        var press = summary.stations.get(0);
        assertTrue(press.missing());
        assertEquals(0, press.count());
        assertEquals(6, press.batches());
        assertSame(recipe, press.recipe());
    }

    @Test
    void diagnosticAddsKnownGapsToStockWithoutCountingEarlierOutputsAgain() {
        Map<ItemKey, List<RecipeStep>> recipes = Map.of(DEVICE, List.of(ASSEMBLE), PART, List.of(PRESS));
        ProductionPlan plan = ProductionPlanner.plan(DEVICE, 1, true, Map.of(WIRE, 1), List.of(),
                key -> recipes.getOrDefault(key, List.of()), Map.of(), null, null);
        assertFalse(plan.success);
        RecipeTreeSummary summary = RecipeTreeSummary.from(plan);
        assertEquals(Map.of(COPPER, 2, WIRE, 2), summary.materials);
        assertEquals(Map.of(COPPER, 2, WIRE, 1), summary.missing);
        assertEquals(Map.of(PART, 1), summary.intermediates);
        assertEquals(Map.of("bench", 2), summary.machines);
    }

    @Test
    void unselectedRootIsOnlyAProduct() {
        RecipeTreeNode root = RecipeTreeNode.missingLeaf(DEVICE, 2, 1, false, "待选择");
        RecipeTreeSummary summary = RecipeTreeSummary.from(
                ProductionPlan.fail(DEVICE, 2, Map.of(DEVICE, 1), List.of(), root, ""));
        assertEquals(Map.of(DEVICE, 2), summary.products);
        assertTrue(summary.materials.isEmpty());
        assertTrue(summary.missing.isEmpty());
    }
}
