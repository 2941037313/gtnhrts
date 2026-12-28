package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.policy.FetchCapacityPolicy;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AdjacentOutputTest {
    private static ActiveMachineRun oreProcessor(ItemKey ore) {
        var station = furnace(-38, List.of(new BlockPos3(-38, 65, 29)), new BlockPos3(-38, 65, 30));
        var recipe = new RecipeStep("ore", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(), List.of(), false, ItemKey.of("test:rutile"), 2, List.of(
                new RecipeStep.ItemAmount(ItemKey.of("test:ilmenite"), 4),
                new RecipeStep.ItemAmount(ItemKey.of("test:iron"), 2)));
        return new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station,
                96, 192, Map.of(ore, 96), List.of()), 0);
    }

    @Test void twoReservedSlotsStillAllowMergesAndOneWaveAtATime() {
        assertEquals(0, FetchCapacityPolicy.computeMaxFetchAmountForTrip(96, 2, 64, 1, 0, 0, 1));
        assertEquals(12, FetchCapacityPolicy.computeMaxFetchAmountForTrip(96, 2, 64, 1, 12, 0, 1));
        var slot = new SchedulingSnapshot.BagSpace(16, 3);
        assertEquals(19, slot.fit(96, 1));
        assertEquals(1, slot.slots(19));
        assertEquals(2, slot.slots(20));
        assertEquals(1, new SchedulingSnapshot.BagSpace(1, 0).fit(32, 1));
    }

    @Test void stoppedProcessorRequestsTheLast32BeforeAnEmptyOutputRetry() {
        var ore = ItemKey.of("test:ore");
        var run = oreProcessor(ore);
        var loads = new MultiblockProcessAction.BusLoadProgress();
        int first = FetchCapacityPolicy.computeMaxFetchAmountForTrip(96, 3, 64, 1, 0, 0, 1);
        assertEquals(64, loads.record(run.remainingItemsToLoad, ore, first, first, 0));
        run.collectedOutput = 128;
        run.emptyCollectVisits = 4;
        assertFalse(run.requestBusSupply(true, false));
        assertTrue(run.requestBusSupply(false, false));
        assertEquals(0, run.emptyCollectVisits);
        assertEquals(32, run.getRemainingTopUpDeficits().get(ore));
        assertTrue(run.busDiagnostic().contains("32"));
        assertFalse(run.requestBusSupply(false, true));
        int second = FetchCapacityPolicy.computeMaxFetchAmountForTrip(32, 3, 64, 1, 0, 0, 1);
        run.collectedOutput += 2 * loads.record(run.remainingItemsToLoad, ore, second, second, 0);
        assertEquals(192, run.collectedOutput);
        assertTrue(run.isComplete());
        assertFalse(run.requestBusSupply(false, false));
        assertTrue(run.getRemainingTopUpDeficits().isEmpty());
    }

    @Test void nineStacksOfByproductsCanClearTheBusWithoutCountingAsRutile() {
        var run = oreProcessor(ItemKey.of("test:ore"));
        run.collectedOutput = 128;
        run.emptyCollectVisits = 4;
        int slots = 0;
        for (var extra : run.expectedSolidByproducts().entrySet()) {
            int count = extra.getValue();
            while (count > 0) {
                int received = run.receivedByproducts.getOrDefault(extra.getKey(), 0);
                int take = Math.min(64, AdjacentOutput.available(count, 0, extra.getValue(), received));
                assertEquals(64, take);
                run.recordSolidByproduct(extra.getKey(), take);
                count -= take;
                slots++;
            }
        }
        assertEquals(9, slots);
        assertEquals(128, run.collectedOutput);
        assertEquals(0, run.emptyCollectVisits);
        assertEquals(run.expectedSolidByproducts(), run.receivedByproducts);
    }

    @Test void inputOnlyMachineTakesABaselineBeforeLoadingButAnExplicitOutputWins() {
        var box = new BlockPos3(20, 74, 30);
        var station = WorldStation.gtMachine(box.up(), "gt.recipe.assembler", "Assembler", 1, 1, -1);
        var recipe = new RecipeStep("cable", RecipeStep.Kind.GT_MACHINE, station.machineId, 1, -1, 20,
                List.of(), List.of(), false, ItemKey.of("test:cable"), 1, List.of());
        var run = new ActiveMachineRun(new ProductionPlan.PlannedStage(0, recipe, station, 1, 1, Map.of(), List.of()), 0);
        var input = ProductionLine.PortBinding.generic(box.offset(1, 1, 0), ProductionLine.PortRole.INPUT_PORT);
        var output = ProductionLine.PortBinding.generic(box.offset(-1, 1, 0), ProductionLine.PortRole.OUTPUT_PORT);
        run.boundLine = ProductionLine.singleMachineProxy("a", "Assembler", station.pos, List.of(input), List.of(), null);
        assertTrue(AdjacentOutput.inputProxy(run));
        assertEquals(0, AdjacentOutput.available(2, 2, 1, 0));
        assertEquals(1, AdjacentOutput.available(3, 2, 1, 0));
        assertEquals(0, AdjacentOutput.available(3, 2, 1, 1));
        run.boundLine = ProductionLine.singleMachineProxy("a", "Assembler", station.pos, List.of(input), List.of(output), null);
        assertFalse(AdjacentOutput.inputProxy(run));
    }

    @Test void stockAlreadyPresentIsExcludedBeforeCheckingTheRemainingYield() {
        assertEquals(3, AdjacentOutput.available(43, 40, 16, 13));
        assertEquals(3, AdjacentOutput.available(44, 40, 16, 13));
        assertEquals(0, AdjacentOutput.available(40, 40, 16, 16));
        assertEquals(Integer.MAX_VALUE - 1, AdjacentOutput.available(Integer.MAX_VALUE, 0, Integer.MAX_VALUE, 1));
    }

    @Test
    void cleanupRequiresMatchingChangesInBothInventories() {
        assertTrue(IdleOutputCleanup.transferConfirmed(36, 36, 36));
        assertTrue(IdleOutputCleanup.transferConfirmed(7, 7, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(0, 36, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(36, 0, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(35, 36, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(37, 37, 36));
        assertFalse(IdleOutputCleanup.transferConfirmed(0, 0, 36));
    }

    @Test void doubleChestRequiresPermissionOnBothSides(@TempDir Path dir) {
        var rules = StorageAccessConfig.createIsolatedForTest(dir.resolve("inventory.properties").toFile());
        var box = new BlockPos3(5, 65, 5);
        var partner = box.offset(1, 0, 0);
        rules.setFilterMode(StorageAccessConfig.StorageFilterMode.BLACKLIST);
        assertTrue(AdjacentOutput.readable(rules, box, null, box, partner));
        rules.setTransferMode(partner, StorageAccessConfig.TransferMode.DEPOSIT_ONLY);
        assertFalse(AdjacentOutput.readable(rules, box, null, box, partner));
        rules.setTransferMode(partner, StorageAccessConfig.TransferMode.FETCH_ONLY);
        assertTrue(AdjacentOutput.readable(rules, box, null, box, partner));
        rules.setFilterMode(StorageAccessConfig.StorageFilterMode.WHITELIST);
        assertFalse(AdjacentOutput.readable(rules, box, null, box, null));
    }

    private static WorldStation furnace(int x, List<BlockPos3> inputs, BlockPos3 output) {
        return WorldStation.gtMultiblock(new BlockPos3(x, 64, 0), "gt.recipe.blastfurnace", "EBF", 3, 1000,
                2801, false, List.of(), inputs, List.of(output), List.of(), List.of());
    }

    @Test void onlyDirectlySharedInputsCanSendProductsToDifferentBuses() {
        var feed = new BlockPos3(1, 64, 1);
        var otherFeed = feed.offset(2, 0, 0);
        var left = feed.offset(-2, 0, 0);
        var right = feed.offset(1, 0, 1);
        var first = furnace(0, List.of(feed), left);
        var second = furnace(2, List.of(feed, otherFeed), right);
        var third = furnace(4, List.of(otherFeed), feed.offset(4, 0, 0));
        var otherMachine = WorldStation.gtMultiblock(feed.offset(0, 0, 3), "gt.recipe.vacuumfreezer", "Freezer",
                3, 1002, 0, false, List.of(), List.of(feed), List.of(feed.offset(0, 0, 4)), List.of(), List.of());
        assertEquals(Map.of(left, first.pos, right, second.pos),
                AdjacentOutput.splitOutputs(first, List.of(first, second, third, otherMachine)));
        assertTrue(AdjacentOutput.splitOutputs(first, List.of(first, third, otherMachine)).isEmpty());
    }

    @Test void onePhysicalOutputKeepsTheStandardCollectionPath() {
        var feed = new BlockPos3(1, 64, 1);
        var shared = feed.offset(0, 0, 1);
        var first = furnace(0, List.of(feed), shared);
        var second = furnace(2, List.of(feed), shared);
        assertTrue(AdjacentOutput.splitOutputs(first, List.of(first, second)).isEmpty());
    }

    @Test void neverConsumesPreexistingStock() {
        assertEquals(0, AdjacentOutput.available(40, -1, 16, 0));
        assertEquals(0, AdjacentOutput.available(40, 40, 16, 0));
        assertEquals(0, AdjacentOutput.available(20, 40, 16, 0));
        assertEquals(3, AdjacentOutput.available(43, 40, 16, 0));
    }

    @Test void repeatedVisitsAndDirectPickupOnlyTakeTheRemainder() {
        assertEquals(6, AdjacentOutput.available(46, 40, 16, 4));
        assertEquals(0, AdjacentOutput.available(40, 40, 16, 10));
        assertEquals(6, AdjacentOutput.available(58, 40, 16, 10));
        assertEquals(0, AdjacentOutput.available(52, 40, 16, 16));
    }
}
