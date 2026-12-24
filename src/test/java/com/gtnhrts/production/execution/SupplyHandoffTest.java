package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SupplyHandoffTest {
    static final ItemKey WATER = ItemKey.fluid("water");
    static final ItemKey CELL = ItemKey.of("IC2:itemCellEmpty", 1);
    static final ItemKey EMPTY = ItemKey.of("IC2:itemCellEmpty", 0);
    static final ItemKey PLATE = ItemKey.of("test:plate");
    static final ItemKey ORE = ItemKey.of("test:ore");
    static final ItemKey TOOL = ItemKey.of("test:file");

    private static PlannedStage stage(int index, int batches, ItemKey output, Map<ItemKey, Integer> inputs,
                                      List<ItemKey> tools, RecipeStep.ItemAmount... extras) {
        RecipeStep recipe = new RecipeStep("make-" + index, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(ORE, 1)), null, false, output, 1, List.of(extras));
        return new PlannedStage(index, recipe, null, batches, batches, inputs, tools);
    }

    private static JobReservations job(List<PlannedStage> stages, Map<Integer, ActiveMachineRun> running) {
        var last = stages.get(stages.size() - 1);
        var plan = ProductionPlan.ok(last.recipe.primaryOutput, last.expectedOutputCount, stages, Map.of(), Map.of(), null);
        return new JobReservations(plan, new boolean[stages.size()], running);
    }

    @Test void aliasAndConcreteDemandShareOnePoolRegardlessOfInsertionOrder() {
        ItemKey any = ItemKey.of("test:chip", ItemKey.WILDCARD_META);
        ItemKey exact = ItemKey.of("test:chip", 1);
        ItemKey second = ItemKey.of("test:chip", 2);
        var needs = new LinkedHashMap<ItemKey, Integer>();
        needs.put(any, 2);
        needs.put(exact, 1);
        var stock = new LinkedHashMap<>(Map.of(exact, 1, second, 1));
        assertEquals(Map.of(any, 1), StageSupplies.deficits(stock, needs, List.of(), 0));
        assertEquals(2, stock.size());
        stock.put(second, 2);
        assertTrue(StageSupplies.deficits(stock, needs, List.of(), 0).isEmpty());
    }

    @Test void partsAndFullToolIdentityAreAllocatedBeforeBareToolPatterns() {
        var plain = ItemKey.of("TConstruct:pickaxe", 0);
        var copper = ItemKey.of("TConstruct:pickaxe#tic=4,3", 0);
        var iron = ItemKey.of("TConstruct:pickaxe#tic=6,3", 0);
        var stock = new LinkedHashMap<ItemKey, Integer>();
        stock.put(copper, 1);
        stock.put(iron, 1);
        assertTrue(StageSupplies.deficits(stock, Map.of(copper, 1), List.of(plain), 0).isEmpty());
        assertEquals(Map.of(plain, 1), StageSupplies.deficits(Map.of(copper, 1),
                Map.of(copper, 1), List.of(plain), 0));
    }

    @Test void sameStackCannotServeAsBothConsumableAndToolAndWearIsChecked() {
        var stage = stage(0, 3, PLATE, Map.of(TOOL, 1), List.of(TOOL));
        assertEquals(Map.of(TOOL, 1), StageSupplies.deficits(Map.of(TOOL, 1), stage.consumedInputs, stage));
        assertEquals(Map.of(TOOL, 1), StageSupplies.deficits(Map.of(TOOL.withCraftUses(2), 1), Map.of(), stage));
        assertTrue(StageSupplies.deficits(Map.of(TOOL.withCraftUses(3), 1), Map.of(), stage).isEmpty());
        assertTrue(StageSupplies.deficits(Map.of(TOOL, 1), Map.of(), stage).isEmpty());
    }

    @Test void heldCellDoesNotReappearAsWaterWhenTheVirtualKeyDisappears() {
        var stage = stage(0, 1, PLATE, Map.of(CELL, 1, WATER, 1000), List.of());
        var reservations = job(List.of(stage), Map.of());
        var local = reservations.reserveCarriedInputs(Map.of(), stage);
        var adjusted = ProductionJob.FluidContainerReservationPolicy.adjustStockFluidForReservedContainers(
                Map.of(CELL, 1, WATER, 1000), local);
        assertEquals(Map.of(CELL, 1), local);
        assertEquals(1000, FluidContainers.countFluidEquivalentInInventory(Map.of(CELL, 1), "water"));
        assertEquals(0, adjusted.getOrDefault(WATER, 0));
        assertEquals(Map.of(WATER, 1000), StageSupplies.deficits(adjusted, stage.consumedInputs, stage));
        var enough = ProductionJob.FluidContainerReservationPolicy.adjustStockFluidForReservedContainers(
                Map.of(CELL, 2, WATER, 2000), local);
        assertTrue(StageSupplies.deficits(enough, stage.consumedInputs, stage).isEmpty());
    }

    @Test void carriedReservationsFollowActualMachineLoadingAndDoNotStackWithGlobalDemand() {
        var stage = stage(0, 4, PLATE, Map.of(CELL, 4), List.of(TOOL));
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.put(CELL, 2);
        run.catalystsToLoad.clear();
        var reservations = job(List.of(stage), Map.of(0, run));
        assertEquals(Map.of(CELL, 2), reservations.reserveCarriedInputs(Map.of(CELL, 1), stage));
        assertEquals(Map.of(CELL, 3), reservations.reserveCarriedInputs(Map.of(CELL, 3), stage));
        run.remainingItemsToLoad.clear();
        assertTrue(reservations.reserveCarriedInputs(Map.of(), stage).isEmpty());
    }

    @Test void futureVariantSatisfiesTheExactSlotBeforeTheWildcard() {
        ItemKey any = ItemKey.of("test:chip", ItemKey.WILDCARD_META);
        ItemKey exact = ItemKey.of("test:chip", 1);
        var inputs = new LinkedHashMap<ItemKey, Integer>();
        inputs.put(any, 1);
        inputs.put(exact, 1);
        var first = stage(0, 1, exact, Map.of(ORE, 1), List.of());
        var second = stage(1, 1, PLATE, inputs, List.of());
        assertEquals(Map.of(any, 1, ORE, 1), job(List.of(first, second), Map.of()).reservedSolidItems());
    }

    @Test void futureReturnsDoNotPayForTheInitialContainerOrDuplicateTheSharedTool() {
        var first = stage(0, 1, PLATE, Map.of(CELL, 1), List.of(TOOL), new RecipeStep.ItemAmount(CELL, 1));
        var second = stage(1, 1, EMPTY, Map.of(PLATE, 1), List.of(TOOL));
        var reservations = job(List.of(first, second), Map.of());
        assertEquals(Map.of(CELL, 1, TOOL, 1), reservations.reservedSolidItems());
        assertEquals(1, reservations.protectedIngredients().get(TOOL));
    }

    @Test void partialByproductReceiptsReduceOnlyFutureSupply() {
        var first = stage(0, 3, PLATE, Map.of(ORE, 3), List.of(), new RecipeStep.ItemAmount(CELL, 2));
        var second = stage(1, 1, EMPTY, Map.of(CELL, 7), List.of());
        var run = new ActiveMachineRun(first, 0);
        run.remainingItemsToLoad.clear();
        var reservations = job(List.of(first, second), Map.of(0, run));
        assertEquals(Map.of(CELL, 1), reservations.reservedSolidItems());
        run.receivedByproducts.put(CELL, 3);
        assertEquals(Map.of(CELL, 4), reservations.reservedSolidItems());
        run.receivedByproducts.put(CELL, 6);
        assertEquals(Map.of(CELL, 7), reservations.reservedSolidItems());
    }

    @Test void aPendingCatalystCanBeFetchedAfterInterruption() {
        var stage = stage(0, 1, PLATE, Map.of(ORE, 1), List.of(TOOL));
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.clear();
        var supplies = new StageSupplies(job(List.of(stage), Map.of(0, run)));
        assertEquals(Map.of(TOOL, 1), supplies.forCollection(null, run, Map.of()));
        run.catalystsToLoad.clear();
        assertTrue(supplies.forCollection(null, run, Map.of()).isEmpty());
    }

    @Test void oneWildcardReservationIsNeverChargedToEveryEmptyCellVariant() {
        var any = ItemKey.of("test:empty", ItemKey.WILDCARD_META);
        assertEquals(4, FluidContainers.usableCount(Map.of(ItemKey.of("test:empty", 1), 2,
                ItemKey.of("test:empty", 2), 3), Map.of(any, 1)));
    }
}
