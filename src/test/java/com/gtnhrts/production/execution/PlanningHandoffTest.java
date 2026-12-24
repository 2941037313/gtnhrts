package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlanningHandoffTest {
    private static final ItemKey OAK = ItemKey.of("minecraft:planks", 0);
    private static final ItemKey FIR = ItemKey.of("minecraft:planks", 1);
    private static final ItemKey WOOD = ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META);
    private static final ItemKey TOOL = ItemKey.of("test:saw");
    private static final ItemKey PART = ItemKey.of("test:part");
    private static final ItemKey PRODUCT = ItemKey.of("test:assembly");
    private static final WorldStation TABLE = WorldStation.craftingStation(new BlockPos3(3, 64, 7), "table");

    private static PlannedStage step(int index, Map<ItemKey, Integer> inputs, List<ItemKey> tools) {
        var specs = new java.util.ArrayList<IngredientSpec>();
        inputs.forEach((key, n) -> specs.add(IngredientSpec.consumed(key, n)));
        tools.forEach(key -> specs.add(IngredientSpec.nonConsumedCatalyst(key)));
        var recipe = new RecipeStep("test:step" + index, RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, specs, null, true, index == 0 ? PART : PRODUCT, 1, List.of());
        return new PlannedStage(index, recipe, TABLE, 1, 1, inputs, tools, index == 0 ? Set.of() : Set.of(0));
    }

    private static boolean chain(PlannedStage first, PlannedStage second, Map<ItemKey, Integer> stock) {
        var plan = ProductionPlan.ok(PRODUCT, 1, List.of(first, second), Map.of(), stock, null);
        return ProductionJob.canChainNextCraftOnOpenStation(plan, new boolean[2], Set.of(), first, stock);
    }

    @Test void readinessCannotReuseAnExactStackForAWildcardOrACatalyst() {
        var first = step(0, Map.of(), List.of());
        var next = step(1, Map.of(PART, 1, WOOD, 1, OAK, 1), List.of());
        assertFalse(chain(first, next, Map.of(OAK, 1)));
        assertTrue(chain(first, next, Map.of(OAK, 1, FIR, 1)));
        var reused = step(1, Map.of(TOOL, 1), List.of(TOOL));
        assertFalse(chain(first, reused, Map.of(TOOL, 1)));
        assertTrue(chain(first, reused, Map.of(TOOL, 2)));
    }

    @Test void projectedStockConsumesExactVariantsBeforeBroadOnes() {
        Map<ItemKey, Integer> raw = new LinkedHashMap<>();
        raw.put(OAK, 1);
        raw.put(FIR, 1);
        Map<ItemKey, Integer> used = new LinkedHashMap<>();
        used.put(WOOD, 1);
        used.put(OAK, 1);
        var first = step(0, used, List.of());
        assertEquals(Map.of(PART, 1), ProductionJob.computeProjectedInventoryAfterStage(raw, first));
        assertFalse(chain(first, step(1, Map.of(FIR, 1), List.of()), raw));
        assertEquals(2, raw.size());
    }

    @Test void confirmedToolWearCarriesAcrossCraftsJustAsItDoesInThePlanner() {
        var first = step(0, Map.of(OAK, 1), List.of(TOOL));
        var next = step(1, Map.of(PART, 1), List.of(TOOL));
        assertFalse(chain(first, next, Map.of(OAK, 1, TOOL.withCraftUses(1), 1)));
        assertTrue(chain(first, next, Map.of(OAK, 1, TOOL.withCraftUses(2), 1)));
        assertTrue(chain(first, next, Map.of(OAK, 1, TOOL, 1)));
    }

    @Test void depositingAnIncompleteCraftDoesNotMakeItsConfirmedBatchesDueAgain() {
        var base = step(0, Map.of(OAK, 1), List.of());
        var stage = new PlannedStage(0, base.recipe, TABLE, 6, 6, Map.of(OAK, 6), List.of());
        var job = new ProductionJob(ProductionPlan.ok(PART, 6, List.of(stage), Map.of(), Map.of(), null));
        var order = new JobRecoveryManager.RecoverySnapshot(PART, 10, 2, true, List.of(), 1L);
        job.recordCraftReceipt(0, 3);
        job.recordCraftReceipt(0, 3);
        job.recordCraftReceipt(-1, 2);
        var snapshot = order.checkpointJob(null, true, job);
        assertEquals(3, snapshot.computeRemaining(2));
        assertEquals(3, snapshot.checkpointJob(null, true, job).computeRemaining(2));
        job.recordCraftReceipt(0, 5);
        assertEquals(1, snapshot.checkpointJob(null, true, job).computeRemaining(0));
    }

    @Test void fetchingPrefersAUsefulToolButDoesNotDropSplitSupplies() {
        var original = step(0, Map.of(OAK, 1), List.of(TOOL));
        var stage = new PlannedStage(0, original.recipe, TABLE, 4, 4, Map.of(OAK, 4), List.of(TOOL));
        var first = TABLE.pos.offset(1, 0, 0);
        var second = TABLE.pos.offset(2, 0, 0);
        var sources = new LinkedHashMap<BlockPos3, Map<ItemKey, Integer>>();
        sources.put(first, new LinkedHashMap<>(Map.of(TOOL.withCraftUses(2), 1, OAK, 4)));
        sources.put(second, new LinkedHashMap<>(Map.of(TOOL.withCraftUses(2), 1)));
        StageSupplies.preferUsableTools(sources, Map.of(TOOL, 1), stage);
        assertTrue(sources.get(first).containsKey(TOOL));
        assertTrue(sources.get(second).containsKey(TOOL));
        sources.put(second, new LinkedHashMap<>(Map.of(TOOL.withCraftUses(5), 1)));
        StageSupplies.preferUsableTools(sources, Map.of(TOOL, 1), stage);
        assertEquals(Map.of(OAK, 4), sources.get(first));
        assertTrue(sources.get(second).containsKey(TOOL));
    }

    @Test void storageAndPlannerAgreeForBulkWildcardStock() {
        var stock = Map.of(OAK, 1_000_000_000, FIR, 1_000_000_000, ItemKey.of("minecraft:planks", 2), 1_000_000_000);
        assertTrue(ProductionPlanner.plan(WOOD, 100, false, stock, List.of(), key -> List.of()).success);
        assertEquals(Integer.MAX_VALUE, StorageCapacity.countMatching(stock, WOOD));
    }

    @Test void reservationCannotHideAConsumedToolOrSpendTheOnlySpecificVariant() {
        var demand = new LinkedHashMap<ItemKey, Integer>();
        demand.put(WOOD, 1);
        demand.put(OAK, 1);
        demand.put(TOOL, 1);
        var future = new LinkedHashMap<ItemKey, Integer>();
        future.put(OAK, 1);
        future.put(FIR, 1);
        assertEquals(Map.of(TOOL, 2),
                FluidContainerReservationPolicy.computeNetExistingSolidReservations(demand, future, Map.of(TOOL, 1)));
        assertEquals(Map.of(TOOL, 1),
                FluidContainerReservationPolicy.computeLocalSolidReservationsAfterElsewhereStock(demand, future));
    }

    @Test void aNewAlternativeInStorageInvalidatesOnlyTheFailedPlan() {
        var first = step(0, Map.of(OAK, 1), List.of()).recipe;
        var other = new RecipeStep("birch", first.kind, first.machineId, 0, -1, 1,
                List.of(IngredientSpec.consumed(FIR, 3)), null, true, PART, 1, List.of());
        var blocked = ProductionPlanner.plan(PART, 1, true, Map.of(), List.of(TABLE),
                key -> key.equals(PART) ? List.of(first, other) : List.of());
        assertFalse(blocked.success);
        assertEquals(OAK, blocked.missing.get(0).item);
        assertTrue(CraftPlanning.stale(1, 1, Map.of(), Map.of(FIR, 3), Map.of(), Map.of(), blocked, null));
    }
}
