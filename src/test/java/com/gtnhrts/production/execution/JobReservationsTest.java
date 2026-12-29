package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class JobReservationsTest {
    @Test void eachSimultaneousToolSlotNeedsItsOwnWithdrawal() {
        var hammer = ItemKey.of("gregtech:gt.metatool.01", 12);
        var tools = java.util.List.of(hammer, hammer);
        assertEquals(Map.of(hammer, 2), StageSupplies.deficits(Map.of(), Map.of(), tools, 1));
        assertEquals(Map.of(hammer, 1), StageSupplies.deficits(Map.of(hammer, 1), Map.of(), tools, 1));
        assertTrue(StageSupplies.deficits(Map.of(hammer, 2), Map.of(), tools, 1).isEmpty());
    }

    private static PlannedStage stage(int index, ItemKey input, int amount, ItemKey output) {
        RecipeStep recipe = new RecipeStep("craft-" + index, RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 1, Collections.singletonList(IngredientSpec.consumed(input, amount)),
                Collections.emptyList(), false, output, 1, Collections.emptyList());
        return new PlannedStage(index, recipe, null, 1, 1, Collections.singletonMap(input, amount),
                Collections.emptyList(), index == 0 ? Collections.emptySet() : Collections.singleton(0));
    }

    @Test
    void replaceWornMortarOnlyWithTheCompletedRecipeAndSpareMaterials() {
        ItemKey mortar = ItemKey.of("gregtech:gt.metatool.01", 24);
        ItemKey stone = ItemKey.of("minecraft:stone");
        ItemKey iron = ItemKey.of("minecraft:iron_ingot");
        ItemKey target = ItemKey.of("test:target");
        RecipeStep recipe = new RecipeStep("mortar", RecipeStep.Kind.CRAFTING_3X3, "craft", 0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(stone, 5), IngredientSpec.consumed(iron, 2)),
                Collections.emptyList(), false, mortar, 1, Collections.emptyList());
        PlannedStage make = new PlannedStage(0, recipe, null, 1, 1, Map.of(stone, 5, iron, 2), Collections.emptyList());
        ProductionPlan plan = ProductionPlan.ok(target, 1, Arrays.asList(make, stage(1, iron, 3, target)),
                Map.of(), Map.of(), null);
        boolean[] done = {false, false};
        JobReservations reservations = new JobReservations(plan, done, Map.of());
        Map<ItemKey, Integer> enough = Map.of(stone, 5, iron, 5);
        assertNull(reservations.replacementTool(mortar, enough));
        done[0] = true;
        assertSame(make, reservations.replacementTool(mortar, enough));
        assertNull(reservations.replacementTool(mortar, Map.of(stone, 5, iron, 4)));
        assertNull(reservations.replacementTool(mortar, Map.of(stone, 4, iron, 5)));
        assertNull(reservations.replacementTool(mortar, Map.of(stone, 5, iron, 5, mortar, 1)));
        assertNull(reservations.replacementTool(ItemKey.of("gregtech:gt.metatool.01", 12), enough));
    }

    @Test
    void futureOutputsOffsetDemandUntilTheirStageCompletes() {
        ItemKey plank = ItemKey.of("test:plank");
        ItemKey stick = ItemKey.of("test:stick");
        ItemKey handle = ItemKey.of("test:handle");
        ProductionPlan plan = ProductionPlan.ok(handle, 1, Arrays.asList(stage(0, plank, 2, stick),
                stage(1, stick, 3, handle)), Collections.emptyMap(), Collections.emptyMap(), null);
        boolean[] completed = {false, false};
        JobReservations reservations = new JobReservations(plan, completed, Collections.emptyMap());

        Map<ItemKey, Integer> initial = reservations.reservedSolidItems();
        assertEquals(2, initial.size());
        assertEquals(2, initial.get(plank).intValue());
        assertEquals(2, initial.get(stick).intValue());
        assertEquals(Collections.singletonMap(plank, 2), reservations.solidReservationsExcluding(1));

        completed[0] = true;
        assertEquals(Collections.singletonMap(stick, 3), reservations.reservedSolidItems());
        assertTrue(reservations.solidReservationsExcluding(1).isEmpty());

        completed[1] = true;
        assertEquals(Collections.singletonMap(handle, 1), reservations.reservedSolidItems());
        assertEquals(2, initial.get(stick).intValue());
    }

    @Test
    void stagingSurvivesAChangeOfDispatchAndRunningBatchesReleaseOnlySpentInputs() {
        var ore = ItemKey.of("test:ore");
        var plate = ItemKey.of("test:plate");
        var peer = ItemKey.of("test:peer");
        var batch = stage(0, ore, 96, plate);
        var plan = ProductionPlan.ok(plate, 1, Collections.singletonList(batch), Map.of(), Map.of(), null);
        var runs = new java.util.HashMap<Integer, ActiveMachineRun>();
        var bookings = new JobReservations(plan, new boolean[1], runs);
        bookings.queueStock(Map.of(), Map.of(peer, 4));
        assertTrue(bookings.loadingInputs(0).contains(ore));
        bookings.staged(0);
        assertTrue(bookings.loadingInputs(-1).contains(ore));
        var run = new ActiveMachineRun(batch, 0);
        runs.put(0, run);
        run.remainingItemsToLoad.put(ore, 32);
        assertTrue(bookings.loadingInputs(-1).contains(ore));
        run.remainingItemsToLoad.put(ore, 0);
        assertFalse(bookings.loadingInputs(0).contains(ore));
        assertTrue(bookings.loadingInputs().contains(peer));
    }

    @Test
    void partialCollectionReservesOnlyCollectedOutputsAndInputsStillToLoad() {
        ItemKey ore = ItemKey.of("test:ore");
        ItemKey ingot = ItemKey.of("test:ingot");
        WorldStation furnace = WorldStation.vanillaFurnace(new BlockPos3(0, 4, 0));
        RecipeStep recipe = new RecipeStep("smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(ore, 1)), Collections.emptyList(),
                false, ingot, 1, Collections.emptyList());
        PlannedStage smelt = new PlannedStage(0, recipe, furnace, 5, 5, Collections.singletonMap(ore, 5),
                Collections.emptyList());
        ProductionPlan plan = ProductionPlan.ok(ingot, 5, Collections.singletonList(smelt),
                Collections.emptyMap(), Collections.emptyMap(), null);
        ActiveMachineRun run = new ActiveMachineRun(smelt, 0);
        run.remainingItemsToLoad.put(ore, 1);
        run.collectedOutput = 2;
        JobReservations reservations = new JobReservations(plan, new boolean[1], Collections.singletonMap(0, run));

        Map<ItemKey, Integer> reserved = reservations.reservedSolidItems();
        assertEquals(2, reserved.size());
        assertEquals(1, reserved.get(ore).intValue());
        assertEquals(2, reserved.get(ingot).intValue());
        assertEquals(Collections.singletonMap(ingot, 2), reservations.solidReservationsExcluding(0));

        run.remainingItemsToLoad.clear();
        run.collectedOutput = 5;
        assertEquals(Collections.singletonMap(ingot, 5), reservations.reservedSolidItems());
    }

    @Test
    void distantCraftStationReturnsOnceOnlyIfAllInputsAreAvailableBackAtBase() {
        ItemKey plate = ItemKey.of("gregtech:gt.metaitem.01", 22305);
        ItemKey stick = ItemKey.of("gregtech:gt.metaitem.02", 22809);
        ItemKey rubber = ItemKey.of("gregtech:gt.metaitem.01", 17471);
        ItemKey shovel = ItemKey.of("cropsnh:reinforcedSpade");
        Map<ItemKey, Integer> inputs = Map.of(plate, 6, stick, 2, rubber, 4);
        RecipeStep recipe = new RecipeStep("reinforced", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(plate, 3), IngredientSpec.consumed(stick, 1),
                        IngredientSpec.consumed(rubber, 2)), Collections.emptyList(), false, shovel, 1, Collections.emptyList());
        PlannedStage last = new PlannedStage(0, recipe, null, 2, 2, inputs, Collections.emptyList());
        ProductionJob job = new ProductionJob(ProductionPlan.ok(shovel, 2, Collections.singletonList(last), inputs, inputs, null));
        BlockPos3 base = new BlockPos3(0, 64, 0);
        BlockPos3 bench = base.offset(60, 0, 0);
        Map<ItemKey, Integer> local = Map.of(stick, 1);
        assertFalse(job.startSupplyReturn(bench, base, inputs, inputs));
        assertFalse(job.startSupplyReturn(bench, base, local, Map.of(plate, 5, stick, 2, rubber, 4)));
        assertTrue(job.startSupplyReturn(bench, base, local, inputs));
        assertFalse(job.startSupplyReturn(bench, base, local, inputs));
        assertEquals(ProductionJob.State.RUNNING, job.getState());
    }

    @Test
    void terminalNeedsEnoughSpaceForTheWholeSelectedStack() {
        assertEquals(1, ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(0, 100, 64, 28));
        assertEquals(0, ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(0, 100, 64, 29));
        assertEquals(0, ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(0, 128, 64, 1));
        assertEquals(0, ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(0, 7, 1, 1));
        assertEquals(1, ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(-1, 0, 1, 1));
        assertEquals(3, ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(3, 0, 64, 64));
    }
}
