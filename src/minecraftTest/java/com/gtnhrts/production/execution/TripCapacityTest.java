package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeStep.ItemAmount;
import com.gtnhrts.production.scheduling.SchedulingSnapshot.BagSpace;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TripCapacityTest {
    @Test void borrowOneSlotOnlyToCompleteTheFirstMachineBatch() {
        assertEquals(4, TripCapacity.firstBatchTopUp(0, 128, 2, 64, 0, 2, 6));
        assertEquals(4, TripCapacity.firstBatchTopUp(1, 128, 2, 64, 1, 2, 6));
        assertEquals(0, TripCapacity.firstBatchTopUp(0, 128, 1, 64, 0, 2, 6));
        assertEquals(0, TripCapacity.firstBatchTopUp(0, 128, 2, 1, 0, 0, 1));
        assertEquals(0, TripCapacity.firstBatchTopUp(0, 128, 2, 64, 0, 0, 65));
    }

    @Test void onlyTheNewLiquidAndUncollectedPortionCount() {
        var tank = new ActiveMachineRun.OutputTank(null, null, 576);
        assertEquals(0, tank.available(576, 1296));
        assertEquals(0, tank.available(144, 1296));
        assertEquals(1296, tank.available(1872, 1296));
        assertEquals(432, tank.available(1872, 432));
    }

    private static final ItemKey ROCK = ItemKey.of("test:rock_salt");
    private static final ItemKey SALT = ItemKey.of("test:salt");
    private static final ItemKey POWDER = ItemKey.of("test:powder");

    private static PlannedStage crush(int batches) {
        var recipe = new RecipeStep("crush", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator", 1, -1, 100,
                List.of(IngredientSpec.consumed(ROCK, 1)), List.of(), false, SALT, 4, List.of(
                        new ItemAmount(POWDER, 2), new ItemAmount(ItemKey.of("test:b"), 2),
                        new ItemAmount(ItemKey.of("test:c"), 1), new ItemAmount(ItemKey.of("test:d"), 2),
                        new ItemAmount(ItemKey.of("test:e"), 1)));
        var station = WorldStation.gtMachine(new BlockPos3(0, 60, 0), recipe.machineId, "Crusher", 1, 0, -1);
        return new PlannedStage(0, recipe, station, batches, 4 * batches, Map.of(ROCK, batches), List.of());
    }

    @Test void rockSaltReservesAllSixOutputsBeforeAnyOptionalPickups() {
        var stage = crush(128);
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        assertEquals(Map.of(ROCK, 128), capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 31));
        capacity.expect(stage, 128, null);
        assertEquals(24, capacity.slots(null));
        assertEquals(3, capacity.spare(31, 2, null));
        assertEquals(0, capacity.spare(28, 2, null));
        assertEquals(0, capacity.spare(9, 0, null));
    }

    @Test void smallBagTakesCompleteRecipesWithoutShrinkingTheOrderOrCountingUnsentInputsAsEmptySlots() {
        var stage = crush(128);
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        assertEquals(Map.of(ROCK, 32), capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 12));
        assertEquals(Map.of(ROCK, 32), capacity.firstLoad(stage, Map.of(ROCK, 32), stage.consumedInputs, 11));
        assertEquals(128, stage.consumedInputs.get(ROCK));
        assertEquals(512, stage.expectedOutputCount);
    }

    @Test void previousOutputsReduceTheTripWithoutCreditingStockOrReceipts() {
        var mc = mock(Minecraft.class);
        var prior = new ItemStack(new Item(), 64, 0);
        var stage = crush(128);
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        try (var tiles = mockStatic(GtMachineInspector.class); var adapter = mockStatic(ItemKeyAdapter.class)) {
            tiles.when(() -> GtMachineInspector.visibleSingleblockOutputs(mc.theWorld, stage.station.getTelemetryPos()))
                    .thenReturn(List.of(prior));
            adapter.when(() -> ItemKeyAdapter.fromStack(prior)).thenReturn(ItemKey.of("test:previous"));
            capacity.includePrevious(mc, stage);
            assertEquals(1, capacity.slots(null));
        }
        var run = new ActiveMachineRun(stage, 0);
        assertTrue(capacity.firstLoad(stage, Map.of(), stage.consumedInputs, 28).get(ROCK) < 128);
        assertEquals(0, run.collectedOutput);
        assertEquals(128, run.remainingItemsToLoad.get(ROCK));
    }

    @Test void topUpIncludesDeliveredButUncollectedBatchesAndHonorsBusCap() {
        var stage = crush(128);
        var run = new ActiveMachineRun(stage, 0);
        run.remainingItemsToLoad.put(ROCK, 96);
        run.loadedOnce = true;
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        assertEquals(32, TripCapacity.fed(run));
        assertTrue(capacity.refill(run, Map.of(), Map.of(ROCK, 96), 12).isEmpty());
        run.collectedOutput = 128;
        for (var extra : stage.recipe.extraOutputs) run.receivedByproducts.put(extra.item, 32 * extra.count);
        assertEquals(Map.of(ROCK, 32), capacity.refill(run, Map.of(), Map.of(ROCK, 96), 12));
        assertEquals(Map.of(ROCK, 16), capacity.refill(run, Map.of(), Map.of(ROCK, 16), 12));
        assertEquals(Map.of(ROCK, 24), capacity.refill(run, Map.of(ROCK, 8), Map.of(ROCK, 88), 12));
        assertEquals(96, run.remainingItemsToLoad.get(ROCK));
        assertEquals(512, run.stage.expectedOutputCount);
    }

    @Test void furnaceByproductsConsumeFortyEightSlotsAcrossEightWaves() {
        var hot = ItemKey.of("test:hot");
        var salt = ItemKey.of("test:magnesium_chloride");
        var recipe = new RecipeStep("heat", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace", 2, -1, 100,
                List.of(IngredientSpec.consumed(ROCK, 1)), List.of(), false, hot, 1, List.of(
                new ItemAmount(salt, 2), new ItemAmount(salt, 4)));
        var stage = new PlannedStage(0, recipe, crush(1).station, 64, 64, Map.of(ROCK, 64), List.of());
        var capacity = new TripCapacity(k -> new BagSpace(64, 0));
        for (int i = 1; i <= 8; i++) {
            capacity.expect(stage, 64, null);
            assertEquals(7 * i, capacity.slots(null));
        }
        assertEquals(0, capacity.spare(36, 0, null));
        var run = new ActiveMachineRun(stage, 0);
        run.receivedByproducts.put(salt, 128);
        var partial = new TripCapacity(k -> new BagSpace(64, 0));
        partial.expect(stage, 64, run);
        assertEquals(5, partial.slots(null), "same byproduct in two slots has only one receipt counter");
    }

    @Test void simultaneousReceiptsShareMergeSpaceOnceAndExcludeConfirmedQuantities() {
        var stage = crush(16);
        var capacity = new TripCapacity(k -> new BagSpace(k.equals(POWDER) ? 16 : 64, k.equals(SALT) ? 48 : 0));
        var run = new ActiveMachineRun(stage, 0);
        run.collectedOutput = 32;
        run.receivedByproducts.put(POWDER, 16);
        capacity.expect(stage, 16, run);
        assertEquals(5, capacity.slots(null));
        capacity.expect(stage, 16, run);
        assertEquals(7, capacity.slots(null));
        run.catalystsLoaded.add(ItemKey.of("test:mold"));
        var next = new TripCapacity(k -> new BagSpace(64, 0));
        next.expect(stage, 16, run);
        assertEquals(7, next.slots(null));
    }
}
