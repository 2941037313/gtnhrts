package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.MachineReading;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class MachineHandoffTest {
    static final ItemKey ORE = ItemKey.of("test:ore"), PLATE = ItemKey.of("test:plate");
    private static PlannedStage stage(int id, ItemKey input, int in, ItemKey out, int n) {
        var name = "gt.recipe.test" + id;
        var recipe = new RecipeStep(name, RecipeStep.Kind.GT_MACHINE, name, 1, -1, 20,
                List.of(consumed(input, in)), null, false, out, n, List.of());
        var station = WorldStation.gtMachine(new BlockPos3(id, 64, 0), name, name, 1, 101 + id, -1);
        return new PlannedStage(id, recipe, station, 1, n, Map.of(input, in), List.of(), id == 0 ? Set.of() : Set.of(0));
    }

    private static MachineReading.Sample sample(long time, ItemKey product, int amount) {
        var rows = amount == 0 ? List.<MachineReading.Content>of()
                : List.of(new MachineReading.Content(product, amount, null));
        return new MachineReading.Sample(new MachineReading(MachineReading.Source.WAILA, time, null,
                null, null, rows, List.of(), List.of()), null, false);
    }

    @Test void partialPickupAndDirectDeliverySplitOneBatchWithoutSpendingOrReceivingBagStockTwice() {
        for (var key : List.of(ItemKey.of("test:ingot"), ItemKey.fluid("oxygen"))) {
            var producer = new ActiveMachineRun(stage(0, ORE, 1, key, 10), 0);
            var receiver = new ActiveMachineRun(stage(1, key, 10, PLATE, 1), 0);
            var transfer = new MachineHandoff(key);
            producer.remainingItemsToLoad.put(ORE, 0);
            producer.loadedOnce = true;
            producer.collectedOutput = 2;
            transfer.observe(sample(1, key, 12), false);
            transfer.observe(sample(2, key, 20), true);
            transfer.observe(sample(3, key, 20), true);
            assertEquals(0, transfer.transfer(producer, receiver));
            producer.everSawActivity = true;
            assertEquals(8, transfer.transfer(producer, receiver));
            assertTrue(producer.isComplete());
            assertEquals(0, transfer.transfer(producer, receiver));
            assertEquals(2, (key.isFluid() ? receiver.remainingFluidsToLoad : receiver.remainingItemsToLoad).get(key));
            long before = ItemMovements.receivedTotal(key);
            var order = new ItemMovements.Order("machine-to-machine", PLATE);
            order.stages = List.of(producer.stage, receiver.stage);
            order.machineTransfer(producer, receiver, 8);
            assertEquals(before, ItemMovements.receivedTotal(key));
            assertEquals(0, order.downstreamLoads(0, key));
        }
    }

    @Test void fullDeliveryWithAnObservedEmptyInletSkipsFetchingButAnUnfedProducerCannotClaimIt() {
        var producer = new ActiveMachineRun(stage(0, ORE, 1, PLATE, 8), 0);
        var receiver = new ActiveMachineRun(stage(1, PLATE, 8, ORE, 1), 0);
        var track = new MachineHandoff(PLATE);
        var empty = new MachineReading(MachineReading.Source.LOCAL, 1, null, null, null, List.of(), List.of(), List.of());
        track.observe(new MachineReading.Sample(empty, null, false), false);
        var full = new MachineReading(MachineReading.Source.LOCAL, 2, null, null, null,
                List.of(new MachineReading.Content(PLATE, 8, null)), List.of(), List.of());
        track.observe(new MachineReading.Sample(full, empty, true), true);
        assertEquals(0, track.increase());
        track.observe(new MachineReading.Sample(full, empty, false), true);
        producer.everSawActivity = producer.loadedOnce = true;
        assertEquals(0, track.transfer(producer, receiver));
        assertFalse(receiver.loadedOnce);
        producer.remainingItemsToLoad.put(ORE, 0);
        assertEquals(8, track.transfer(producer, receiver));
        assertTrue(receiver.loadedOnce);
        assertFalse(receiver.hasRemainingInputsToLoad());
        assertTrue(receiver.getRemainingTopUpDeficits().isEmpty());
    }

    @Test void unknownInitialLevelAndReplayedSamplesDoNotCreateTransfers() {
        var track = new MachineHandoff(ORE);
        track.observe(sample(1, ORE, 0), false);
        track.observe(sample(2, ORE, 10), true);
        assertEquals(0, track.increase());
        track.observe(sample(3, ORE, 14), true);
        track.observe(sample(4, ORE, 0), true);
        track.observe(sample(5, ORE, 14), true);
        track.observe(sample(2, ORE, 100), true);
        assertEquals(4, track.increase());
    }

    @Test void onePhysicalRecipientMustMatchTheOrderDependency() {
        var a = stage(0, PLATE, 1, ORE, 8);
        var b = stage(1, ORE, 8, PLATE, 1);
        var c = stage(2, ORE, 8, PLATE, 1);
        assertSame(b, MachineHandoff.consumer(a, b.station, List.of(a,b), new boolean[2]));
        assertNull(MachineHandoff.consumer(a, c.station, List.of(a,b), new boolean[2]));
        assertNull(MachineHandoff.consumer(a, b.station, List.of(a,b,c), new boolean[3]));
    }
}
