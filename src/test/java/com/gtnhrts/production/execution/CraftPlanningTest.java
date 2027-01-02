package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.StationType;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CraftPlanningTest {
    private static final ItemKey PIPE = ItemKey.of("test:aluminium_pipe");
    private static final ItemKey PLATE = ItemKey.of("test:aluminium_plate");

    @Test void walkingPastAnotherMachineDoesNotInvalidateAnInFlightPlan() {
        var start = new BlockPos3(0, 64, 0);
        var a = new WorldStation(new BlockPos3(1, 64, 0), StationType.GT_SINGLEBLOCK, "press", "A", 1, 0, -1);
        var b = new WorldStation(new BlockPos3(-1, 64, 0), StationType.GT_SINGLEBLOCK, "press", "B", 1, 0, -1);
        var c = new WorldStation(new BlockPos3(10, 64, 0), StationType.GT_SINGLEBLOCK, "press", "C", 1, 0, -1);
        var before = new java.util.ArrayList<>(List.of(b, a, c));
        var after = new java.util.ArrayList<>(List.of(c, a, b));
        CraftPlanning.sortStations(before, start);
        CraftPlanning.sortStations(after, start);
        assertEquals(before, after);
        assertSame(c, after.get(2));
    }

    @Test void projectionUsesAvailableInventoryAndNeverRequestsAnEmptyBatch() {
        assertEquals(0, CraftPlanning.projectionBatch(1, 128, true));
        assertEquals(0, CraftPlanning.projectionBatch(0, 128, false));
        assertEquals(7, CraftPlanning.projectionBatch(7, 128, false));
        assertEquals(32, CraftPlanning.projectionBatch(64, 32, false));
    }

    @Test void invalidateBothMissingMaterialsAndNewlyAvailableIntermediates() {
        Map<ItemKey, Integer> oldStock = Map.of(PLATE, 2);
        Map<String, String> pin = Map.of("root", "table");
        assertFalse(CraftPlanning.stale(1, 1, oldStock, oldStock, pin, pin));
        assertTrue(CraftPlanning.stale(1, 2, oldStock, oldStock, pin, pin));
        assertTrue(CraftPlanning.stale(1, 1, oldStock, oldStock, pin, Map.of()));
        assertTrue(CraftPlanning.stale(1, 1, oldStock, Map.of(), pin, pin));
        assertTrue(CraftPlanning.stale(1, 1, Map.of(), oldStock, pin, pin));
    }

    @Test void failedOrderKeepsIdentityAndBaselineAfterSaveAndRetry(@TempDir Path dir) {
        ProductionQueue queue = new ProductionQueue();
        queue.addNewEntryWithPinnedRecipe(PIPE, null, 7, "grid");
        queue.addNewEntryWithPinnedRecipe(PIPE, null, 7, "machine");
        String id = queue.getEntries().get(1).entryId;
        var initial = new JobRecoveryManager.RecoverySnapshot(PIPE, 7, 10, true, List.of(), 100L,
                Map.of("pipe", "machine"), Map.of()).bind(id);
        var snap = initial.checkpoint(true, List.of(new BlockPos3(1, 2, 3)), 200L, Map.of("part", "bender"));
        var file = dir.resolve("order.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, snap);
        var restored = JobRecoveryManager.readSnapshot(file);
        assertNotNull(restored);
        assertEquals(1, queue.indexOfEntryId(restored.entryId));
        assertEquals(7, restored.computeRemaining(10));
        assertEquals(4, restored.computeRemaining(13));
        assertEquals(0, restored.computeRemaining(18));
        assertEquals(1, restored.inFlightMachines.size());
        assertEquals(Map.of("part", "bender"), restored.confirmedRecipes);
        assertEquals(6, restored.forEntry(9, Map.of()).computeRemaining(13));
        queue.discardEntry(id);
        assertEquals(-1, queue.indexOfEntryId(restored.entryId));
        assertEquals(1, queue.size());
    }

    @Test void completedPlanIgnoresSurplusAndOtherProductionButNotAMissingToolOrNewAlternative() {
        ItemKey tool = ItemKey.of("test:hammer");
        ItemKey alt = ItemKey.of("test:other_plate");
        ItemKey scrap = ItemKey.of("test:scrap");
        RecipeStep recipe = new RecipeStep("pipe", RecipeStep.Kind.CRAFTING_3X3, "craft", 0, -1, 1,
                List.of(IngredientSpec.consumedAny(List.of(PLATE, alt), 4, "plate"),
                        IngredientSpec.nonConsumedCatalyst(tool)), List.of(), false, PIPE, 1, List.of());
        ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1,
                Map.of(PLATE, 4), List.of(tool));
        Map<ItemKey, Integer> stock = Map.of(PLATE, 40, tool, 1);
        ProductionPlan plan = ProductionPlan.ok(PIPE, 1, List.of(stage), Map.of(PLATE, 4), stock, null);
        assertFalse(CraftPlanning.stale(1, 1, stock, Map.of(PLATE, 4, tool, 1, scrap, 99),
                Map.of(), Map.of(), plan, null));
        assertTrue(CraftPlanning.stale(1, 1, stock, Map.of(PLATE, 3, tool, 1), Map.of(), Map.of(), plan, null));
        assertTrue(CraftPlanning.stale(1, 1, stock, Map.of(PLATE, 40), Map.of(), Map.of(), plan, null));
        assertTrue(CraftPlanning.stale(1, 1, stock, Map.of(PLATE, 40, tool, 1, alt, 4),
                Map.of(), Map.of(), plan, null));
        assertTrue(CraftPlanning.stale(1, 2, stock, stock, Map.of(), Map.of(), plan, null));
        assertTrue(CraftPlanning.stale(1, 1, stock, stock, Map.of(), Map.of("pipe", "bender"), plan, null));
    }

    @Test void aToolDamagedInPlaceInvalidatesOnlyPlansWhichUseIt() {
        ItemKey file = ItemKey.of("test:file");
        ItemKey spare = ItemKey.of("test:other");
        RecipeStep recipe = new RecipeStep("pipe", RecipeStep.Kind.CRAFTING_2X2, "craft", 0, -1, 1,
                List.of(IngredientSpec.nonConsumedCatalyst(file), IngredientSpec.consumed(PLATE, 1)),
                List.of(), false, PIPE, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, null, 4, 4, Map.of(PLATE, 4), List.of(file));
        var before = Map.of(file.withCraftUses(4), 1, spare.withCraftUses(9), 1, PLATE, 4);
        var worn = Map.of(file.withCraftUses(3), 1, spare.withCraftUses(9), 1, PLATE, 4);
        var other = Map.of(file.withCraftUses(4), 1, spare.withCraftUses(1), 1, PLATE, 4);
        var plan = ProductionPlan.ok(PIPE, 4, List.of(stage), Map.of(PLATE, 4), before, null);
        assertTrue(CraftPlanning.stale(4, 4, before, worn, Map.of(), Map.of(), plan, null));
        assertFalse(CraftPlanning.stale(4, 4, before, other, Map.of(), Map.of(), plan, null));
    }

    @Test void aFullBucketCannotAlsoSupplyTheFluidInputWhenTheTankRunsDry() {
        ItemKey bucket = ItemKey.of("minecraft:water_bucket");
        ItemKey water = ItemKey.fluid("water");
        Map<ItemKey, Integer> stock = Map.of(bucket, 1, water, 3000);
        Map<ItemKey, Integer> inputs = Map.of(bucket, 1, water, 1000);
        RecipeStep recipe = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, "mixer", 1, -1, 1,
                List.of(IngredientSpec.consumed(bucket, 1), IngredientSpec.consumed(water, 1000)),
                List.of(), false, PIPE, 1, List.of());
        ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1, inputs, List.of());
        ProductionPlan plan = ProductionPlan.ok(PIPE, 1, List.of(stage), inputs, stock, null);
        assertFalse(CraftPlanning.stale(1, 1, stock, Map.of(bucket, 1, water, 2000), Map.of(), Map.of(), plan, null));
        assertTrue(CraftPlanning.stale(1, 1, stock, Map.of(bucket, 1, water, 1000), Map.of(), Map.of(), plan, null));
    }

    @Test void intermediateAndFluidCarriersRemainPartOfTheStartCheck() {
        ItemKey empty = ItemKey.of("test:empty");
        ItemKey water = ItemKey.fluid("water");
        ItemKey bucket = ItemKey.of("minecraft:water_bucket");
        Map<ItemKey, Integer> stock = Map.of(water, 2000, empty, 3, bucket, 1);
        RecipeStep recipe = new RecipeStep("mix", RecipeStep.Kind.GT_MACHINE, "mixer", 1, -1, 1,
                List.of(IngredientSpec.consumed(water, 1000), IngredientSpec.consumed(PLATE, 2)),
                List.of(), false, PIPE, 1, List.of());
        ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(0, recipe, null, 1, 1,
                Map.of(water, 1000, PLATE, 2), List.of());
        ProductionPlan plan = ProductionPlan.ok(PIPE, 1, List.of(stage), Map.of(water, 1000), stock, null);
        for (Map<ItemKey, Integer> changed : List.of(
                Map.of(water, 500, empty, 3, bucket, 1),
                Map.of(water, 2000, empty, 2, bucket, 1),
                Map.of(water, 2000, empty, 3),
                Map.of(water, 2000, empty, 3, bucket, 1, PLATE, 1))) {
            assertTrue(CraftPlanning.stale(1, 1, stock, changed, Map.of(), Map.of(), plan, empty));
        }
    }
}
